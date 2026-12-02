package com.github.djbigmuh.minutewatcher.core.data

import android.content.Context
import com.github.djbigmuh.minutewatcher.core.android.util.OperatorResolver
import com.github.djbigmuh.minutewatcher.core.common.di.IoDispatcher
import com.github.djbigmuh.minutewatcher.core.common.util.PermissionManager
import com.github.djbigmuh.minutewatcher.core.common.util.firstWithTimeout
import com.github.djbigmuh.minutewatcher.core.data.util.SimIdentityUtils
import com.github.djbigmuh.minutewatcher.core.domain.InvalidSlotException
import com.github.djbigmuh.minutewatcher.core.domain.SimIdentityRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimLimitsRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageAdjustmentRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageResetRepository
import com.github.djbigmuh.minutewatcher.core.domain.UsageUseCase
import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.github.djbigmuh.minutewatcher.core.model.Constants.SimConstants
import com.github.djbigmuh.minutewatcher.core.model.util.UnitConversionUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of [UsageUseCase] providing business logic for usage management.
 *
 * Safe to call from any coroutine context.
 */
@Singleton
class UsageUseCaseImpl
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val simIdentityRepository: SimIdentityRepository,
        private val simUsageRepository: SimUsageRepository,
        private val simUsageAdjustmentRepository: SimUsageAdjustmentRepository,
        private val simLimitsRepository: SimLimitsRepository,
        private val simUsageResetRepository: SimUsageResetRepository,
        private val trafficTracker: TrafficTracker,
        private val permissionManager: PermissionManager,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher =
            com.github.djbigmuh.minutewatcher.core.common.di.IoDispatcherFallback.io,
    ) : UsageUseCase {
        private val adjustmentMutex = Mutex()

        /**
         * Refreshes carrier names and MCC/MNC codes for all active SIMs.
         *
         * Safe to call from any coroutine context.
         * @throws java.io.IOException if DataStore write fails.
         * @throws CancellationException if the process is canceled.
         */
        override suspend fun refreshOperatorInfo() =
            withContext(ioDispatcher) {
                OperatorResolver.preload(context)
                val activeList = permissionManager.getActiveSubscriptions()
                val resolvedSims =
                    simIdentityRepository.observeActiveSims().firstWithTimeout()
                        ?: throw IOException("Timeout reading active SIM identities")

                for (info in activeList) {
                    val slot = info.simSlotIndex
                    if (slot in SimConstants.SUPPORTED_SLOT_INDICES) {
                        // SubscriptionInfo and the identity cache may be refreshed at different times.
                        // Match both subscription ID and slot before assigning operator metadata.
                        val activeSim =
                            resolvedSims.firstOrNull { sim ->
                                sim.slotIndex == slot && sim.subscriptionId == info.subscriptionId
                            }
                        if (activeSim != null) {
                            val identity = activeSim.identity.stableId
                            val displayName = info.displayName?.toString().orEmpty()
                            val carrierName = info.carrierName?.toString().orEmpty()

                            val candidates = SimIdentityUtils.mccMncCandidates(info)

                            val resolution =
                                OperatorResolver.resolve(
                                    context,
                                    displayName.ifEmpty { carrierName },
                                    candidates,
                                    slot,
                                )
                            simIdentityRepository.setSimOperator(identity, resolution.displayName, resolution.brandKey)
                        }
                    }
                }
            }

        /**
         * Adjusts manual minutes correction to match remaining minutes for current billing period.
         * Used for one-time balance synchronization following events that do not change the tariff plan
         * (e.g. minute purchases/sales, bonuses, SIM usage in another device).
         * Permanent plan changes must be made via limits instead of adjustments.
         * See [com.github.djbigmuh.minutewatcher.core.model.SimUsage.manualAdjustment].
         *
         * @param slot SIM slot index.
         * @param remainingMinutes User-specified remaining minutes.
         * Safe to call from any coroutine context.
         * @throws java.io.IOException if DataStore operations fail or read times out.
         * @throws InvalidSlotException if slot is invalid.
         * @throws CancellationException if canceled.
         */
        override suspend fun adjustMinutes(
            slot: Int,
            remainingMinutes: Int,
        ) = adjustMinutesForIdentity(simIdentityRepository.getIdentity(slot), remainingMinutes)

        override suspend fun adjustMinutesForIdentity(
            identity: String,
            remainingMinutes: Int,
        ) {
            adjustmentMutex.withLock {
                val limit =
                    simLimitsRepository.getMonthlyLimit(identity).firstWithTimeout()
                        ?: throw IOException("Timeout reading monthly limit for $identity")
                val usage =
                    simUsageRepository.getSimUsage(identity).firstWithTimeout()
                        ?: throw IOException("Timeout reading current usage for $identity")

                val safeUsed = usage.minutesUsed.coerceIn(0, Constants.MAX_MINUTES_LIMIT)
                val safeRemaining =
                    remainingMinutes.coerceIn(0, Constants.MAX_MINUTES_LIMIT - safeUsed)
                val hasAdjustmentOnlyLimit = limit <= 0 && usage.manualAdjustment != 0
                val newUsed: Int
                val newAdjustment: Int
                when {
                    limit > 0 && safeRemaining <= limit -> {
                        newUsed = limit - safeRemaining
                        newAdjustment = 0
                    }

                    limit > 0 -> {
                        newUsed = safeUsed
                        newAdjustment = (safeUsed + safeRemaining - limit).coerceIn(0, Constants.MAX_MINUTES_LIMIT - limit)
                    }

                    hasAdjustmentOnlyLimit -> {
                        newUsed = safeUsed
                        newAdjustment = safeUsed + safeRemaining
                    }

                    else -> {
                        newUsed = safeUsed
                        newAdjustment = 0
                    }
                }

                simUsageAdjustmentRepository.updateSimStats(
                    identity = identity,
                    minutesUsed = newUsed,
                    trafficUsedMb = usage.trafficUsedMb,
                    manualAdjustment = newAdjustment,
                )
            }
        }

        /**
         * Adjusts manual traffic correction in GB to match remaining traffic for current billing period.
         * Used for one-time balance synchronization following events that do not change the tariff plan
         * (e.g. traffic purchases/sales, bonuses, SIM usage in another device).
         * Permanent plan changes must be made via limits instead of adjustments.
         * See [com.github.djbigmuh.minutewatcher.core.model.SimUsage.manualAdjustment].
         *
         * @param slot SIM slot index.
         * @param remainingGb User-specified remaining traffic in GB.
         * Safe to call from any coroutine context.
         * @throws IOException if DataStore operations fail or read times out.
         * @throws com.github.djbigmuh.minutewatcher.core.domain.InvalidSlotException if slot is invalid.
         * @throws CancellationException if canceled.
         */
        override suspend fun adjustTraffic(
            slot: Int,
            remainingGb: Float,
        ) = adjustTrafficForIdentity(simIdentityRepository.getIdentity(slot), remainingGb)

        override suspend fun adjustTrafficForIdentity(
            identity: String,
            remainingGb: Float,
        ) {
            adjustmentMutex.withLock {
                val limitMb =
                    simLimitsRepository.getTrafficLimit(identity).firstWithTimeout()
                        ?: throw IOException("Timeout reading traffic limit for $identity")
                val usage =
                    simUsageRepository.getSimUsage(identity).firstWithTimeout()
                        ?: throw IOException("Timeout reading current traffic usage for $identity")

                val limitGb = UnitConversionUtils.mbToGb(limitMb.toFloat())
                val usedGb = UnitConversionUtils.mbToGb(usage.trafficUsedMb)
                val safeUsedGb = usedGb.coerceIn(0f, Constants.MAX_TRAFFIC_LIMIT_GB)
                val safeRemainingGb =
                    remainingGb.coerceIn(0f, (Constants.MAX_TRAFFIC_LIMIT_GB - safeUsedGb).coerceAtLeast(0f))
                val hasAdjustmentOnlyLimit = limitGb <= 0f && usage.trafficAdjustmentGb != 0f
                val newUsedMb: Float
                val newTrafficAdjustmentGb: Float
                when {
                    limitGb > 0f && safeRemainingGb <= limitGb -> {
                        newUsedMb =
                            ((limitGb - safeRemainingGb) * Constants.MB_PER_GB).coerceIn(0f, limitMb.toFloat())
                        newTrafficAdjustmentGb = 0f
                    }

                    limitGb > 0f -> {
                        newUsedMb = usage.trafficUsedMb
                        newTrafficAdjustmentGb =
                            (safeUsedGb + safeRemainingGb - limitGb)
                                .coerceIn(0f, Constants.MAX_TRAFFIC_LIMIT_GB - limitGb)
                    }

                    hasAdjustmentOnlyLimit -> {
                        newUsedMb = usage.trafficUsedMb
                        newTrafficAdjustmentGb = safeUsedGb + safeRemainingGb
                    }

                    else -> {
                        newUsedMb = usage.trafficUsedMb
                        newTrafficAdjustmentGb = 0f
                    }
                }

                simUsageAdjustmentRepository.updateSimStats(
                    identity = identity,
                    minutesUsed = usage.minutesUsed,
                    trafficUsedMb = newUsedMb,
                    manualAdjustment = usage.manualAdjustment,
                )
                simUsageAdjustmentRepository.setTrafficAdjustment(identity, newTrafficAdjustmentGb)
            }
        }

        /**
         * Resets all usage counters and baselines for the specified SIM slot.
         *
         * Safe to call from any coroutine context.
         * @throws java.io.IOException if DataStore operations fail.
         * @throws com.github.djbigmuh.minutewatcher.core.domain.InvalidSlotException if slot is invalid.
         * @throws kotlinx.coroutines.CancellationException if canceled.
         */
        override suspend fun resetCounters(slot: Int) =
            resetCountersForIdentity(simIdentityRepository.getIdentity(slot))

        override suspend fun resetCountersForIdentity(identity: String) {
            simUsageResetRepository.resetSimUsageManual(identity)
            trafficTracker.resetBaseline(identity, incrementRetryOnFailure = true)
        }
    }
