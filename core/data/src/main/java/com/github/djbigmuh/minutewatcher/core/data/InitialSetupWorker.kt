package com.github.djbigmuh.minutewatcher.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.github.djbigmuh.minutewatcher.core.common.util.AppLogger
import com.github.djbigmuh.minutewatcher.core.common.util.firstWithTimeout
import com.github.djbigmuh.minutewatcher.core.domain.RefreshResult
import com.github.djbigmuh.minutewatcher.core.model.ActiveSimInfo
import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.github.djbigmuh.minutewatcher.core.model.MigrationSkipReason
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds

@HiltWorker
class InitialSetupWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted workerParams: WorkerParameters,
        private val deps: InitialSetupWorkerDependencies,
    ) : CoroutineWorker(appContext, workerParams) {
        /**
         * Orchestrates initial setup and migrations after boot or app update.
         *
         * **Reliability criteria:**
         * The worker always completes within [WORKER_TIMEOUT_MS] to avoid blocking
         * the unique setup work chain. Exceeding this budget is treated as temporary
         * storage degradation and triggers [Result.retry].
         *
         * @throws CancellationException if the work is canceled by WorkManager.
         */
        override suspend fun doWork(): Result =
            withTimeoutOrNull(WORKER_TIMEOUT_MS.milliseconds) {
                executeWork()
            } ?: run {
                AppLogger.e("InitialSetupWorker: timed out after ${WORKER_TIMEOUT_MS}ms")
                Result.retry()
            }

        private suspend fun executeWork(): Result =
            @Suppress("TooGenericExceptionCaught")
            try {
                performSetupSteps()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                AppLogger.w("InitialSetupWorker: Network or storage error, retrying. ${e.message}")
                Result.retry()
            } catch (e: Exception) {
                // Operation must complete without propagating exception for worker result.
                AppLogger.e("InitialSetupWorker failed due to unexpected error", e)
                Result.failure()
            }

        private enum class MigrationDecision {
            PROCEED,
            RETRY,
        }

        private suspend fun performSetupSteps(): Result {
            withTimeoutOrNull(REFRESH_OPERATOR_TIMEOUT_MS.milliseconds) {
                deps.usageUseCase.refreshOperatorInfo()
            } ?: AppLogger.w("InitialSetupWorker: refreshOperatorInfo timed out after ${REFRESH_OPERATOR_TIMEOUT_MS}ms")

            if (inputData.getBoolean(EXTRA_TRIGGERED_BY_BOOT, false)) {
                withTimeoutOrNull(BOOT_CLEANUP_TIMEOUT_MS.milliseconds) {
                    deps.callTracker.onBootAwaited()
                } ?: AppLogger.e("InitialSetupWorker: boot session cleanup timed out")
            }

            val migrationResult =
                when (checkAndPerformMigrations()) {
                    MigrationDecision.RETRY -> Result.retry()
                    MigrationDecision.PROCEED -> null
                }
            if (migrationResult != null) return migrationResult

            performCleanupSafe {
                if (!deps.autoResetUseCase.performAutoReset(shouldNotify = false)) {
                    AppLogger.w("InitialSetupWorker: Auto-reset partially failed")
                }
            }
            performTrafficUpdate()?.let { return it }
            refreshUsageSnapshot()?.let { return it }
            deps.dataChangeNotifier.notifyDataChanged(updateWidget = true, force = true)

            @Suppress("TooGenericExceptionCaught")
            try {
                deps.workScheduler
                    .schedulePeriodicUsageCheck()
                    .result
                    .await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Converts unexpected exception to IOException for retry handling.
                throw IOException("Periodic check scheduling failed", e)
            }

            // UsageCheckWorker handles its own permissions dynamically during execution.
            deps.migrationFlagsRepository.setInitialSetupCompleted(true)

            return Result.success()
        }

        private suspend fun performTrafficUpdate(): Result? =
            when (deps.trafficTracker.updateTrafficUsage()) {
                TrafficUpdateOutcome.Completed,
                TrafficUpdateOutcome.Skipped,
                -> null

                is TrafficUpdateOutcome.TimedOut -> {
                    AppLogger.w("InitialSetupWorker: traffic update timed out, retrying setup")
                    Result.retry()
                }

                is TrafficUpdateOutcome.Failed -> {
                    AppLogger.w("InitialSetupWorker: traffic update failed, retrying setup")
                    Result.retry()
                }
            }

        private suspend fun refreshUsageSnapshot(): Result? =
            when (val refreshResult = deps.usageStateRepository.refresh()) {
                is RefreshResult.Success -> null
                is RefreshResult.Timeout -> {
                    if (refreshResult.snapshot.timestamp == Constants.Data.EMPTY_TIMESTAMP) {
                        AppLogger.w(
                            "InitialSetupWorker: usage data refresh timed out before data was loaded, retrying setup",
                        )
                        Result.retry()
                    } else {
                        AppLogger.w(
                            "InitialSetupWorker: usage data refresh timed out, continuing with last known snapshot",
                        )
                        null
                    }
                }
                is RefreshResult.Failure -> {
                    AppLogger.w("InitialSetupWorker: usage data refresh failed, retrying setup", refreshResult.cause)
                    Result.retry()
                }
            }

        private suspend fun performCleanupSafe(block: suspend () -> Unit) {
            @Suppress("TooGenericExceptionCaught")
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Operation must complete without propagating exception for cleanup phase.
                AppLogger.w("InitialSetupWorker: cleanup step failed", e)
            }
        }

        private suspend fun checkAndPerformMigrations(): MigrationDecision {
            val v1Completed = fetchFlag("migrationV1") { deps.migrationFlagsRepository.isMigrationV1Completed() }
            val stabilityCompleted =
                fetchFlag("stability") { deps.migrationFlagsRepository.isMigrationIdentityStabilityCompleted() }

            if (v1Completed && stabilityCompleted) {
                when (deps.migrationService.hasLegacyData()) {
                    false -> {
                        // Re-audit installs upgraded from schema 2: earlier workers could mark
                        // migration complete after only a partial SIM snapshot.
                        deps.migrationService.markSchemaCurrent()
                        return MigrationDecision.PROCEED
                    }

                    null -> {
                        if (hasMigrationAttemptsRemaining()) return MigrationDecision.RETRY
                        markMigrationDeferredAfterProbeFailure()
                        return MigrationDecision.PROCEED
                    }

                    true -> {
                        AppLogger.w("InitialSetupWorker: legacy data found despite completed migration flags; rechecking")
                    }
                }
            }

            return if (!deps.permissionManager.hasPhoneStatePermission()) {
                handleMigrationWithoutPermission(v1Completed)
            } else {
                handleMigrationWithPermission(v1Completed)
            }
        }

        private suspend fun fetchFlag(
            name: String,
            provider: () -> Flow<Boolean>,
        ): Boolean =
            try {
                provider().firstWithTimeout()
            } catch (e: IOException) {
                AppLogger.e("InitialSetupWorker: Critical error reading $name flag", e)
                throw IOException("Failed to read $name flag", e)
            } ?: throw IOException("DataStore timeout reading $name flag")

        private suspend fun handleMigrationWithoutPermission(v1Completed: Boolean): MigrationDecision {
            val hasLegacyData =
                deps.migrationService.hasLegacyData() ?: return if (hasMigrationAttemptsRemaining()) {
                    MigrationDecision.RETRY
                } else {
                    markMigrationDeferredAfterProbeFailure()
                    MigrationDecision.PROCEED
                }

            if (!hasLegacyData) {
                if (!v1Completed) {
                    deps.migrationFlagsRepository.setMigrationV1Completed(completed = true)
                    deps.migrationFlagsRepository.setMigrationV1Skipped(MigrationSkipReason.NO_LEGACY_DATA)
                }
                deps.migrationFlagsRepository.setMigrationIdentityStabilityCompleted(completed = true)
                deps.migrationService.markSchemaCurrent()
            } else {
                // Old schema-2 builds could have incorrectly marked both flags complete while
                // legacy data remained. Keep setup pending so discovery can retry once permission returns.
                deps.migrationFlagsRepository.setMigrationV1Completed(completed = false)
                deps.migrationFlagsRepository.setMigrationIdentityStabilityCompleted(completed = false)
            }
            return MigrationDecision.PROCEED
        }

        private suspend fun handleMigrationWithPermission(v1Completed: Boolean): MigrationDecision {
            val activeSims = getActiveSimsWithRetry()

            val activeIdentities = activeSims.mapTo(mutableSetOf()) { it.identity.stableId }
            val hasLegacyData = deps.migrationService.hasLegacyData(activeIdentities)

            return when {
                hasLegacyData == null -> {
                    if (hasMigrationAttemptsRemaining()) {
                        MigrationDecision.RETRY
                    } else {
                        markMigrationDeferredAfterProbeFailure()
                        MigrationDecision.PROCEED
                    }
                }

                activeSims.isEmpty() -> {
                    if (hasLegacyData) {
                        // An empty SIM snapshot after bounded discovery is not proof that the
                        // device has no SIMs: discovery may still be initializing. Never mark
                        // migration complete while legacy records may exist but no SIM target
                        // was available to migrate them to.
                        if (hasMigrationAttemptsRemaining()) {
                            AppLogger.w(
                                "InitialSetupWorker: legacy data exists but no active SIMs were discovered; retrying",
                            )
                            MigrationDecision.RETRY
                        } else {
                            AppLogger.e(
                                "InitialSetupWorker: migration deferred because legacy data exists " +
                                    "but no active SIM target was discovered after maximum attempts",
                            )
                            leaveMigrationPending(MigrationSkipReason.MIGRATION_PARTIAL_FAILURE)
                            MigrationDecision.PROCEED
                        }
                    } else {
                        if (!v1Completed) {
                            deps.migrationFlagsRepository.setMigrationV1Completed(completed = true)
                            deps.migrationFlagsRepository.setMigrationV1Skipped(MigrationSkipReason.NO_LEGACY_DATA)
                        }
                        deps.migrationFlagsRepository.setMigrationIdentityStabilityCompleted(completed = true)
                        deps.migrationService.markSchemaCurrent()
                        MigrationDecision.PROCEED
                    }
                }

                else -> performActualMigration(activeSims, activeIdentities)
            }
        }

        private fun hasMigrationAttemptsRemaining(): Boolean = runAttemptCount + 1 < MAX_MIGRATION_ATTEMPTS

        private suspend fun markMigrationDeferredAfterProbeFailure() {
            leaveMigrationPending(MigrationSkipReason.LEGACY_DATA_CHECK_FAILED)
            AppLogger.e(
                "InitialSetupWorker: legacy data availability could not be determined " +
                    "after $MAX_MIGRATION_ATTEMPTS attempts; migration remains pending for a future setup run",
            )
            // A failed probe is not evidence that no legacy data exists. Keep both
            // completion flags unset so a later setup run can retry the migration.
            deps.migrationFlagsRepository.setMigrationV1Skipped(MigrationSkipReason.LEGACY_DATA_CHECK_FAILED)
        }

        private suspend fun leaveMigrationPending(reason: MigrationSkipReason) {
            deps.migrationFlagsRepository.setMigrationV1Completed(completed = false)
            deps.migrationFlagsRepository.setMigrationIdentityStabilityCompleted(completed = false)
            deps.migrationFlagsRepository.setMigrationV1Skipped(reason)
        }

        /**
         * Performs actual migration for active SIMs.
         * On partial failure, completion flags are intentionally not set so that
         * migration retries on the next worker run.
         */
        private suspend fun performActualMigration(
            activeSims: List<ActiveSimInfo>,
            activeIdentities: Set<String>,
        ): MigrationDecision =
            try {
                var totalFailures = 0
                activeSims.forEach { info ->
                    val outcome = deps.migrationService.migrateLegacyData(info.identity)
                    totalFailures += outcome.failures
                }

                if (totalFailures > 0) {
                    if (hasMigrationAttemptsRemaining()) {
                        return MigrationDecision.RETRY
                    }
                    AppLogger.e(
                        "InitialSetupWorker: Max migration attempts reached with $totalFailures failures. " +
                            "Completion flags are intentionally not set so that " +
                            "migration retries on the next worker run.",
                    )
                    leaveMigrationPending(MigrationSkipReason.MIGRATION_PARTIAL_FAILURE)
                    return MigrationDecision.PROCEED
                }

                verifyNoLegacyDataRemains(activeIdentities)
            } catch (e: IOException) {
                if (hasMigrationAttemptsRemaining()) {
                    AppLogger.w("InitialSetupWorker: Actual migration failed due to IO error, retrying", e)
                    MigrationDecision.RETRY
                } else {
                    AppLogger.e(
                        "InitialSetupWorker: Max migration attempts reached after IO failures. " +
                            "Migration remains pending for a future setup run.",
                        e,
                    )
                    deps.migrationFlagsRepository.setMigrationV1Skipped(MigrationSkipReason.MIGRATION_PARTIAL_FAILURE)
                    MigrationDecision.PROCEED
                }
            }

        /**
         * Marks migration complete only after a post-migration probe confirms no legacy keys remain.
         * A partial SIM snapshot must not make data belonging to an undiscovered SIM unreachable.
         */
        private suspend fun verifyNoLegacyDataRemains(activeIdentities: Set<String>): MigrationDecision =
            when (deps.migrationService.hasLegacyData(activeIdentities)) {
                false -> {
                    deps.migrationFlagsRepository.setMigrationV1Completed(completed = true)
                    deps.migrationFlagsRepository.setMigrationIdentityStabilityCompleted(completed = true)
                    deps.migrationService.markSchemaCurrent()
                    MigrationDecision.PROCEED
                }

                true -> {
                    if (hasMigrationAttemptsRemaining()) {
                        AppLogger.w(
                            "InitialSetupWorker: legacy data remains after migrating the discovered SIMs; retrying",
                        )
                        MigrationDecision.RETRY
                    } else {
                        AppLogger.e(
                            "InitialSetupWorker: legacy data remains after maximum attempts; " +
                                "migration stays pending for a later complete SIM snapshot",
                        )
                        deps.migrationFlagsRepository.setMigrationV1Skipped(
                            MigrationSkipReason.MIGRATION_PARTIAL_FAILURE,
                        )
                        MigrationDecision.PROCEED
                    }
                }

                null -> {
                    if (hasMigrationAttemptsRemaining()) {
                        MigrationDecision.RETRY
                    } else {
                        markMigrationDeferredAfterProbeFailure()
                        MigrationDecision.PROCEED
                    }
                }
            }

        /**
         * Fetches active SIM cards with a bounded wait for the first non-empty list.
         *
         * On a cold start, the discovery process may take some time. This method waits
         * up to [INITIAL_SETUP_RETRY_TIMEOUT_MS] for at least one SIM
         * to be discovered. If the timeout expires, it returns the current (potentially empty)
         * list, which is correct for devices without SIM cards.
         *
         * @return List of active SIM cards.
         */
        private suspend fun getActiveSimsWithRetry(): List<ActiveSimInfo> {
            val flow = deps.simIdentityRepository.observeActiveSims()
            return withTimeoutOrNull(INITIAL_SETUP_RETRY_TIMEOUT_MS.milliseconds) {
                flow.first { it.isNotEmpty() }
            } ?: flow.firstWithTimeout(SHORT_TIMEOUT_MS) ?: emptyList()
        }

        companion object {
            const val EXTRA_TRIGGERED_BY_BOOT = "triggered_by_boot"
            private const val MAX_MIGRATION_ATTEMPTS = 3
            private const val WORKER_TIMEOUT_MS = 120_000L
            private const val REFRESH_OPERATOR_TIMEOUT_MS = 30_000L
            private const val BOOT_CLEANUP_TIMEOUT_MS = 10_000L
            private const val INITIAL_SETUP_RETRY_TIMEOUT_MS = 15_000L
            private const val SHORT_TIMEOUT_MS = 5_000L
        }
    }
