package com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.android.util.SimCardMapper
import com.github.djbigmuh.minutewatcher.core.common.di.ApplicationScope
import com.github.djbigmuh.minutewatcher.core.common.util.AppLogger
import com.github.djbigmuh.minutewatcher.core.common.util.observeWithRetry
import com.github.djbigmuh.minutewatcher.core.domain.MigrationFlagsRepository
import com.github.djbigmuh.minutewatcher.core.domain.SeedResolutionResult
import com.github.djbigmuh.minutewatcher.core.domain.SimIdentitySeedRepository
import com.github.djbigmuh.minutewatcher.core.domain.TrackingStatusProvider
import com.github.djbigmuh.minutewatcher.core.model.ActiveSimInfo
import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.github.djbigmuh.minutewatcher.core.model.SimDiscoveryFailureReason
import com.github.djbigmuh.minutewatcher.core.model.SimDiscoveryResult
import com.github.djbigmuh.minutewatcher.core.model.TrackingKey
import com.github.djbigmuh.minutewatcher.core.model.TrackingStatus
import com.github.djbigmuh.minutewatcher.core.model.TrackingStatusMachine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.milliseconds

/**
 * Observer for SIM identities.
 *
 * **Security:** Seed values are secrets and must never be output to logs.
 */
@Singleton
internal class SimIdentityObserver
    @Inject
    constructor(
        discovery: SimIdentityDiscovery,
        private val seedRepository: SimIdentitySeedRepository,
        fetcher: ActiveSimsFetcher,
        private val migrationService: IdentityMigrationService,
        @ApplicationScope private val scope: CoroutineScope,
        private val cache: SimIdentityCache,
        private val migrationFlagsRepository: MigrationFlagsRepository,
        private val workScheduler: WorkScheduler,
    ) : TrackingStatusProvider {
        override val key: TrackingKey = TrackingKey.SIM_DISCOVERY

        private val statusMachine = TrackingStatusMachine()
        override val status: StateFlow<TrackingStatus> = statusMachine.status

        /**
         * Updates the tracker status using canonical prioritized rules.
         */
        private fun transitionStatus(
            newStatus: TrackingStatus,
            force: Boolean = false,
        ) {
            statusMachine.transition(newStatus, force)
        }

        private val generalAttempt = AtomicLong(0)
        private val isObservationInitialized = AtomicBoolean(false)
        private val manualTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        private val recoveryJob = AtomicReference<Job?>(null)

        private val lastSeedRef = AtomicReference<SeedResult?>(null)
        private val lastEphemeralSeed = AtomicReference<String?>(null)
        private val migrationTriggered = AtomicBoolean(false)
        private val migrationGeneration = AtomicLong(0)
        private val latestMigrationSims = AtomicReference<List<ActiveSimInfo>>(emptyList())
        private val migratedEphemeralIdentities = ConcurrentHashMap.newKeySet<String>()
        private val pendingMigrationSetupScheduled = AtomicBoolean(false)
        private val migrationRetryJob = AtomicReference<Job?>(null)

        override suspend fun recover() {
            if (!isObservationInitialized.get()) {
                AppLogger.w("SimIdentityObserver: recover() called before observation was initialized, ignoring")
                return
            }
            generalAttempt.set(0)
            transitionStatus(TrackingStatus.Idle, force = true)

            scope.launch {
                manualTrigger.emit(Unit)
            }
        }

        private fun scheduleDiscoveryRecovery(reason: String) {
            val previous = recoveryJob.getAndSet(null)
            previous?.cancel()
            val newJob =
                scope.launch {
                    delay(DISCOVERY_RECOVERY_COOLDOWN_MS.milliseconds)
                    generalAttempt.set(0)
                    AppLogger.d("SimIdentityObserver: auto-recovery after stop ($reason)")
                    manualTrigger.emit(Unit)
                }
            if (!recoveryJob.compareAndSet(null, newJob)) {
                newJob.cancel()
            }
        }

        private fun cancelRecovery() {
            recoveryJob.getAndSet(null)?.cancel()
        }

        private fun toSeedResult(result: SeedResolutionResult): SeedResult =
            when (result) {
                is SeedResolutionResult.Persistent -> SeedResult.Real(result.seed, isStable = true)
                is SeedResolutionResult.Ephemeral -> SeedResult.Fallback(result.seed)
            }

        /**
         * Flow of the SIM identity seed resolution result.
         *
         * [SeedResult.Fallback] is emitted only for Ephemeral seeds (storage unavailable).
         * This flow ensures that all components use the same seed for identity derivation.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        val seedFlow: Flow<SeedResult> =
            manualTrigger
                .onStart { emit(Unit) }
                .flatMapLatest {
                    val repoFlow =
                        seedRepository.seedFlow
                            .filter { it.isNotEmpty() }
                            .map { SeedResult.Real(it, isStable = true) }
                            .retryWhen { cause, attempt ->
                                if (cause is CancellationException) {
                                    false
                                } else {
                                    val backoff =
                                        INITIAL_BACKOFF_MS *
                                            (1 shl minOf(attempt.toInt(), MAX_BACKOFF_EXPONENT))
                                    AppLogger.e(
                                        "SimIdentityObserver: repoFlow failed " +
                                            "(attempt ${attempt + 1}), reconnecting in ${backoff}ms",
                                        cause,
                                    )
                                    delay(backoff.milliseconds)
                                    true
                                }
                            }

                    val retryFlow =
                        flow {
                            // 1. Initial attempt to resolve seed (persistent or ephemeral).
                            var resolution = generateSeedWithRetry()
                            if (resolution is SeedResolutionResult.Ephemeral) {
                                lastEphemeralSeed.set(resolution.seed)
                            }
                            emit(toSeedResult(resolution))

                            // 2. If resolution fell back to ephemeral (storage failed),
                            // start a background loop to periodically retry persistent resolution.
                            while (resolution is SeedResolutionResult.Ephemeral) {
                                delay(DISCOVERY_RECOVERY_COOLDOWN_MS.milliseconds)
                                AppLogger.d("SimIdentityObserver: periodic persistent seed retry")
                                resolution = generateSeedWithRetry()
                                if (resolution is SeedResolutionResult.Ephemeral) {
                                    lastEphemeralSeed.set(resolution.seed)
                                }
                                emit(toSeedResult(resolution))
                            }
                        }.catch { e ->
                            if (e is CancellationException) throw e
                            AppLogger.e("SimIdentityObserver: seed resolution loop error", e)
                        }

                    // Merge both flows: reactive updates from DataStore and periodic manual retries.
                    merge(retryFlow, repoFlow)
                }.distinctUntilChanged()
                .shareIn(
                    scope,
                    SharingStarted.Eagerly,
                    replay = 1,
                )

        /**
         * Flow of physical active SIMs derived from discovery.
         *
         * Invariant: An empty list emitted on failure is always accompanied by a non-Active status.
         */
        @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
        private val physicalActiveSims: Flow<List<ActiveSimInfo>> =
            seedFlow
                .onEach {
                    // Reset status to Idle when seed changes, clearing transient errors.
                    // This is safe to run on each seed update as it only clears non-permission errors.
                    val current = statusMachine.current
                    if (current is TrackingStatus.Error &&
                        current.type != TrackingStatus.ErrorType.PERMISSION_MISSING
                    ) {
                        transitionStatus(TrackingStatus.Idle)
                    }
                }.flatMapLatest { seed ->
                    val lastKnownGood = AtomicReference<List<ActiveSimInfo>?>(null)
                    merge(
                        discovery.observeSubscriptionChanges(),
                        manualTrigger,
                    ).debounce(Constants.Flow.DEBOUNCE_MS.milliseconds)
                        .flatMapLatest {
                            flow {
                                var shouldContinue = true
                                var loopAttempts = 0
                                while (shouldContinue && loopAttempts < MAX_DISCOVERY_LOOP_ATTEMPTS) {
                                    loopAttempts++
                                    @Suppress("TooGenericExceptionCaught")
                                    try {
                                        val result = fetcher.fetchActiveSimsWithRetry(seed)
                                        if (result is SimDiscoveryResult.Available) {
                                            lastKnownGood.set(result.sims)
                                            checkAndTriggerMigration(seed, result.sims)
                                            schedulePendingMigrationSetup(result.sims)
                                        }
                                        val shouldRetry = handleDiscoveryResult(result, lastKnownGood)
                                        shouldContinue = shouldRetry
                                    } catch (e: SecurityException) {
                                        AppLogger.w("Permission denied for SIM discovery: ${e.message}")
                                        transitionStatus(
                                            TrackingStatus.Error(
                                                TrackingStatus.ErrorType.PERMISSION_MISSING,
                                                "SIM permission denied",
                                            ),
                                        )
                                        shouldContinue = false
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: IOException) {
                                        throw e
                                    } catch (e: Exception) {
                                        // Operation must complete without propagating exception for discovery loop.
                                        AppLogger.e("SimIdentityObserver: fetchActiveSimsWithRetry failed", e)
                                        transitionStatus(
                                            TrackingStatus.Error(
                                                TrackingStatus.ErrorType.UNKNOWN,
                                                e.message ?: "Unknown error",
                                            ),
                                        )
                                        shouldContinue = false
                                    }
                                }

                                if (loopAttempts >= MAX_DISCOVERY_LOOP_ATTEMPTS) {
                                    enterTerminalDiscoveryFailure(
                                        message = "SIM discovery loop safety limit reached",
                                        reasonForRecovery = "LOOP_LIMIT",
                                        emitEmpty = false,
                                    )
                                }
                            }.retryWhen { cause, _ ->
                                if (cause is CancellationException) return@retryWhen false
                                if (cause !is IOException) return@retryWhen false

                                val currentAttempt = generalAttempt.incrementAndGet()
                                if (currentAttempt > MAX_GENERAL_ATTEMPTS) {
                                    enterTerminalDiscoveryFailure(
                                        message = "SIM recovery stopped after $currentAttempt consecutive IO failures",
                                        reasonForRecovery = "IO_FAILURE",
                                        emitEmpty = false,
                                    )
                                    return@retryWhen false
                                }

                                val backoff =
                                    INITIAL_BACKOFF_MS * (1 shl minOf(currentAttempt.toInt(), MAX_BACKOFF_EXPONENT))
                                AppLogger.e(
                                    "SimIdentityObserver: physicalActiveSims IO failure " +
                                        "(attempt $currentAttempt), restarting in ${backoff}ms",
                                    cause,
                                )
                                delay(backoff.milliseconds)
                                true
                            }.catch { cause ->
                                if (cause is CancellationException) throw cause
                                if (cause is SecurityException) {
                                    AppLogger.w("SimIdentityObserver: Permission denied in flow: ${cause.message}")
                                    transitionStatus(
                                        TrackingStatus.Error(
                                            TrackingStatus.ErrorType.PERMISSION_MISSING,
                                            "SIM permission denied",
                                        ),
                                    )
                                    emit(emptyList())
                                    return@catch
                                }
                                AppLogger.e("SimIdentityObserver: physicalActiveSims flow error", cause)

                                if (cause !is IOException) {
                                    transitionStatus(
                                        TrackingStatus.Error(
                                            TrackingStatus.ErrorType.UNKNOWN,
                                            cause.message ?: "Unexpected flow error",
                                        ),
                                    )
                                }
                                emit(emptyList())
                            }
                        }
                }.distinctUntilChanged()

        /**
         * Re-runs initial setup when SIM discovery recovers while legacy migration is pending.
         *
         * APPEND_OR_REPLACE is important here: discovery can recover while the original setup
         * worker is still running with an empty SIM snapshot. In that case the retry must be
         * queued behind the current worker rather than discarded by KEEP.
         */
        private fun schedulePendingMigrationSetup(sims: List<ActiveSimInfo>) {
            if (sims.isEmpty() || !pendingMigrationSetupScheduled.compareAndSet(false, true)) return

            scope.launch {
                try {
                    val migrationPending =
                        withTimeoutOrNull(Constants.Flow.LONG_TIMEOUT_MS.milliseconds) {
                            val v1Completed = migrationFlagsRepository.isMigrationV1Completed().first()
                            val stabilityCompleted =
                                migrationFlagsRepository.isMigrationIdentityStabilityCompleted().first()
                            !v1Completed || !stabilityCompleted
                        }

                    if (migrationPending == true) {
                        workScheduler.scheduleInitialSetup(appendIfRunning = true)
                        AppLogger.d("SimIdentityObserver: queued setup retry after SIM discovery for pending migration")
                    }
                    // Allow a later SIM topology change to schedule another retry if this run
                    // still cannot complete migration.
                    pendingMigrationSetupScheduled.set(false)
                } catch (e: CancellationException) {
                    pendingMigrationSetupScheduled.set(false)
                    throw e
                } catch (e: IOException) {
                    pendingMigrationSetupScheduled.set(false)
                    AppLogger.e("SimIdentityObserver: failed to read migration flags after SIM discovery", e)
                } catch (e: IllegalStateException) {
                    pendingMigrationSetupScheduled.set(false)
                    AppLogger.e("SimIdentityObserver: failed to enqueue setup retry after SIM discovery", e)
                }
            }
        }

        private suspend fun FlowCollector<List<ActiveSimInfo>>.enterTerminalDiscoveryFailure(
            message: String,
            reasonForRecovery: String,
            emitEmpty: Boolean,
        ) {
            AppLogger.e(message)
            transitionStatus(
                TrackingStatus.Error(
                    TrackingStatus.ErrorType.UNKNOWN,
                    message,
                ),
            )
            scheduleDiscoveryRecovery(reasonForRecovery)
            if (emitEmpty) {
                emit(emptyList())
            }
        }

        private suspend fun FlowCollector<List<ActiveSimInfo>>.handleDiscoveryResult(
            result: SimDiscoveryResult,
            lastKnownGood: AtomicReference<List<ActiveSimInfo>?>,
        ): Boolean {
            var shouldRetry = false
            when (result) {
                is SimDiscoveryResult.Available -> {
                    generalAttempt.set(0)
                    cancelRecovery()
                    transitionStatus(TrackingStatus.Active, force = true)
                    emit(result.sims)
                }

                is SimDiscoveryResult.PermissionMissing -> {
                    handlePermissionMissing()
                }

                is SimDiscoveryResult.Unsupported -> {
                    transitionStatus(
                        TrackingStatus.Error(
                            TrackingStatus.ErrorType.NOT_SUPPORTED,
                            "SIM discovery unsupported",
                            code = TrackingStatus.ErrorCode.SERVICE_UNAVAILABLE,
                        ),
                    )
                    emit(emptyList())
                }

                is SimDiscoveryResult.Failed -> {
                    shouldRetry = handleDiscoveryFailure(result.reason, lastKnownGood)
                }
            }
            return shouldRetry
        }

        private suspend fun FlowCollector<List<ActiveSimInfo>>.handlePermissionMissing() {
            generalAttempt.set(0)
            transitionStatus(
                TrackingStatus.Error(
                    TrackingStatus.ErrorType.PERMISSION_MISSING,
                    "Permission missing",
                ),
            )
            emit(emptyList())
        }

        private suspend fun FlowCollector<List<ActiveSimInfo>>.handleDiscoveryFailure(
            reason: SimDiscoveryFailureReason,
            lastKnownGood: AtomicReference<List<ActiveSimInfo>?>,
        ): Boolean {
            val currentAttempt = generalAttempt.incrementAndGet()
            return if (currentAttempt > MAX_GENERAL_ATTEMPTS) {
                enterTerminalDiscoveryFailure(
                    message = "SIM discovery stopped after $currentAttempt failures: $reason",
                    reasonForRecovery = "LOGICAL_FAILURE: $reason",
                    emitEmpty = true,
                )
                false
            } else {
                val knownGood = lastKnownGood.get()
                if (knownGood == null) {
                    // A new seed starts a new identity generation with no valid snapshot yet.
                    // Do not leave the previous generation's Active status visible alongside an
                    // empty list while discovery for the new generation is failing.
                    transitionStatus(TrackingStatus.Idle)
                }
                val backoff =
                    INITIAL_BACKOFF_MS * (1 shl minOf(currentAttempt.toInt(), MAX_BACKOFF_EXPONENT))
                AppLogger.e(
                    "SimIdentityObserver: physicalActiveSims discovery logical failure " +
                        "(attempt $currentAttempt): $reason, retrying in ${backoff}ms",
                )
                emit(knownGood.orEmpty())
                delay(backoff.milliseconds)
                true
            }
        }

        /**
         * StateFlow of resolved active SIMs (null until the first discovery completes).
         */
        val resolvedActiveSimsCache: StateFlow<List<ActiveSimInfo>?> =
            physicalActiveSims
                .distinctUntilChanged()
                .observeWithRetry(
                    label = "SimIdentityObserver: activeSims",
                    logThreshold = 5,
                    onPersistentFailure = { cause ->
                        transitionStatus(
                            TrackingStatus.Error(
                                TrackingStatus.ErrorType.UNKNOWN,
                                cause.message ?: "SIM observation degraded",
                            ),
                        )
                    },
                    onRecovered = {
                        transitionStatus(TrackingStatus.Active, force = true)
                    },
                    onSourceCompleted = {},
                ).onEach { cleanupCache(it) }
                .onStart { isObservationInitialized.set(true) }
                .stateIn(
                    scope,
                    SharingStarted.Eagerly,
                    null,
                )

        /**
         * StateFlow of active SIMs for consumers expecting a non-null list (defaults to emptyList()).
         */
        val activeSimsCache: StateFlow<List<ActiveSimInfo>> =
            resolvedActiveSimsCache
                .map { it ?: emptyList() }
                .stateIn(
                    scope,
                    SharingStarted.Eagerly,
                    emptyList(),
                )

        private fun cleanupCache(sims: List<ActiveSimInfo>) {
            val activeSlots = sims.asSequence().map { it.slotIndex }.toSet()
            cache.cleanupManual(activeSlots)
            SimCardMapper.cleanupSlots(activeSlots)
        }

        /**
         * Checks if a transition from Fallback (ephemeral) seed to Real (persistent) seed
         * has occurred and triggers identity migration if needed.
         *
         * **Migration Guard:** The migration is triggered when transitioning from Fallback to Real,
         * or if discovery emits while in Real state and a previous migration attempt failed.
         * If the system returns to Fallback state, the trigger is reset.
         */
        private fun checkAndTriggerMigration(
            currentSeed: SeedResult,
            sims: List<ActiveSimInfo>,
        ) {
            val lastSeed = lastSeedRef.getAndSet(currentSeed)
            if (currentSeed is SeedResult.Fallback) {
                handleFallbackSeed(currentSeed, lastSeed)
                return
            }

            val realSeed = currentSeed as? SeedResult.Real ?: return
            latestMigrationSims.set(sims)
            triggerPendingIdentityMigration(realSeed, lastSeed, sims)
        }

        private fun handleFallbackSeed(
            currentSeed: SeedResult.Fallback,
            lastSeed: SeedResult?,
        ) {
            // A different ephemeral seed represents a different set of legacy identities.
            val previousSeed = lastEphemeralSeed.getAndSet(currentSeed.seed)
            if (previousSeed != currentSeed.seed) {
                migratedEphemeralIdentities.clear()
                migrationRetryJob.getAndSet(null)?.cancel()
            }
            if (lastSeed !is SeedResult.Fallback || previousSeed != currentSeed.seed) {
                // Invalidate any in-flight migration from an older seed generation.
                migrationGeneration.incrementAndGet()
                migrationTriggered.set(false)
            }
        }

        private fun triggerPendingIdentityMigration(
            currentSeed: SeedResult.Real,
            lastSeed: SeedResult?,
            sims: List<ActiveSimInfo>,
        ) {
            // An empty Available result can be transient while telephony initializes.
            if (sims.isEmpty()) {
                migrationTriggered.set(false)
                return
            }

            // Migrate only identities not yet handled for this ephemeral seed.
            val pendingSims = sims.filter { it.identity.stableId !in migratedEphemeralIdentities }
            if (pendingSims.isEmpty() || !migrationTriggered.compareAndSet(false, true)) return
            migrationRetryJob.getAndSet(null)?.cancel()

            val fallbackSeed = (lastSeed as? SeedResult.Fallback)?.seed ?: lastEphemeralSeed.get()
            if (fallbackSeed == null) {
                migrationTriggered.set(false)
                return
            }

            launchIdentityMigration(currentSeed, fallbackSeed, pendingSims, migrationGeneration.get())
        }

        private fun launchIdentityMigration(
            currentSeed: SeedResult.Real,
            fallbackSeed: String,
            pendingSims: List<ActiveSimInfo>,
            generation: Long,
        ) {
            AppLogger.d("SimIdentityObserver: triggering migration from ephemeral seed to persistent seed")
            scope.launch {
                @Suppress("TooGenericExceptionCaught")
                try {
                    val outcome = migrationService.migrateFromEphemeralSeed(fallbackSeed, pendingSims)
                    AppLogger.d(
                        "SimIdentityObserver: migration from ephemeral seed finished. " +
                            "Outcome: migrated=${outcome.migrated}, conflicts=${outcome.conflicts}, " +
                            "failures=${outcome.failures}",
                    )
                    handleIdentityMigrationOutcome(currentSeed, fallbackSeed, pendingSims, generation, outcome)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    AppLogger.e("SimIdentityObserver: migration failed with unexpected error, will retry", e)
                    if (migrationGeneration.get() == generation) {
                        migrationTriggered.set(false)
                        scheduleMigrationRetry(currentSeed, fallbackSeed, generation)
                    }
                }
            }
        }

        private fun scheduleMigrationRetry(
            currentSeed: SeedResult.Real,
            fallbackSeed: String,
            generation: Long,
        ) {
            val retryJob =
                scope.launch {
                    delay(DISCOVERY_RECOVERY_COOLDOWN_MS.milliseconds)
                    if (migrationGeneration.get() != generation || lastEphemeralSeed.get() != fallbackSeed) {
                        return@launch
                    }
                    val latestSeed = lastSeedRef.get() as? SeedResult.Real ?: return@launch
                    if (latestSeed.value == currentSeed.value) {
                        checkAndTriggerMigration(latestSeed, latestMigrationSims.get())
                    }
                }
            migrationRetryJob.getAndSet(retryJob)?.cancel()
        }

        private fun handleIdentityMigrationOutcome(
            currentSeed: SeedResult.Real,
            fallbackSeed: String,
            pendingSims: List<ActiveSimInfo>,
            generation: Long,
            outcome: IdentityMigrationService.MigrationOutcome,
        ) {
            if (migrationGeneration.get() != generation || lastEphemeralSeed.get() != fallbackSeed) return
            if (outcome.failures > 0 || outcome.partialFailure) {
                AppLogger.e("SimIdentityObserver: migration had ${outcome.failures} failures, will retry")
                migrationTriggered.set(false)
                scheduleMigrationRetry(currentSeed, fallbackSeed, generation)
                return
            }

            migratedEphemeralIdentities.addAll(pendingSims.map { it.identity.stableId })
            migrationTriggered.set(false)

            // A topology update may have arrived while migration was running; re-check it.
            val latestSeed = lastSeedRef.get()
            if (latestSeed is SeedResult.Real && latestSeed.value == currentSeed.value) {
                checkAndTriggerMigration(latestSeed, latestMigrationSims.get())
            }
        }

        /**
         * Generates seed identity with bounded timeout attempts and deterministic fallback.
         * Total execution time is bounded by approximately 2 * SEED_GENERATION_TIMEOUT_MS.
         */
        private suspend fun generateSeedWithRetry(): SeedResolutionResult {
            repeat(2) {
                @Suppress("TooGenericExceptionCaught")
                try {
                    val result =
                        withTimeoutOrNull(Constants.Flow.SEED_GENERATION_TIMEOUT_MS.milliseconds) {
                            seedRepository.getOrCreateSeedOrEphemeralFallback { UUID.randomUUID().toString() }
                        }
                    if (result != null) return result
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Operation must complete without propagating exception for seed resolution retry.
                    AppLogger.e("SimIdentityObserver: seed resolution attempt failed", e)
                }
            }
            AppLogger.e("SimIdentityObserver: seed resolution failed, using ephemeral seed")
            val ephemeralSeed =
                seedRepository.getOrCreateEphemeralSeed {
                    UUID.randomUUID().toString()
                }
            return SeedResolutionResult.Ephemeral(ephemeralSeed)
        }

        companion object {
            private const val MAX_BACKOFF_EXPONENT = 4
            private const val INITIAL_BACKOFF_MS = 1000L
            private const val MAX_GENERAL_ATTEMPTS = 5
            private const val MAX_DISCOVERY_LOOP_ATTEMPTS = 10
            private const val DISCOVERY_RECOVERY_COOLDOWN_MS = 15 * 60_000L
        }
    }
