package com.github.djbigmuh.minutewatcher.core.domain

import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Repository for manual adjustments to SIM usage.
 *
 * All methods are safe to call from any coroutine context.
 * Implementation must comply with AOSP DataStore best practices.
 * Timeout bounding for repository operations is the responsibility of callers
 * (e.g. DataStoreRetryHelper, withTimeoutOrNull).
 */
interface SimUsageAdjustmentRepository {
    /**
     * Sets the manual minutes adjustment for the given identity.
     *
     * @throws IOException if storage access fails.
     * @throws CancellationException if the coroutine is canceled.
     */
    suspend fun setManualAdjustment(
        identity: String,
        value: Int,
    )

    /**
     * Sets the traffic adjustment in GB for the given identity.
     *
     * @throws IOException if storage access fails.
     * @throws CancellationException if the coroutine is canceled.
     */
    suspend fun setTrafficAdjustment(
        identity: String,
        valueGb: Float,
    )

    /**
     * Updates multiple SIM statistics at once.
     *
     * @throws IOException if storage access fails.
     * @throws CancellationException if the coroutine is canceled.
     */
    suspend fun updateSimStats(
        identity: String,
        minutesUsed: Int,
        trafficUsedMb: Float,
        manualAdjustment: Int,
    )

    /**
     * Atomically adjusts the remaining minutes using the current limit and usage values.
     * Updates only minute-related keys, preserving traffic usage and adjustments.
     *
     * @throws IOException if storage access fails.
     * @throws CancellationException if the coroutine is canceled.
     */
    suspend fun adjustMinutesRemaining(
        identity: String,
        remainingMinutes: Int,
    )

    /**
     * Atomically adjusts the remaining traffic using the current limit and usage values.
     * Updates only traffic-related keys, preserving minute usage and adjustments.
     *
     * @throws IOException if storage access fails.
     * @throws CancellationException if the coroutine is canceled.
     */
    suspend fun adjustTrafficRemaining(
        identity: String,
        remainingGb: Float,
    )
}
