package com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.common.util.AppLogger
import com.github.djbigmuh.minutewatcher.core.common.util.TimeProvider
import com.github.djbigmuh.minutewatcher.core.common.util.firstWithTimeout
import com.github.djbigmuh.minutewatcher.core.domain.CallSessionRepository
import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.github.djbigmuh.minutewatcher.core.model.TrackingStatus
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException

@Singleton
internal class CallSessionCleaner
    @Inject
    constructor(
        private val callSessionRepository: CallSessionRepository,
        private val attributionResolver: CallAttributionResolver,
        private val timeProvider: TimeProvider,
    ) {
        suspend fun cleanupCounters(
            subId: Int,
            context: CallTrackingContext,
        ) {
            // Operation must complete without propagating exception for call session counter
            // cleanup; a stale session must not block subsequent cleanup cycles.
            @Suppress("TooGenericExceptionCaught")
            try {
                callSessionRepository.clearCallSession(subId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("Session cleanup failed for subId $subId", e)
                context.updateStatus(
                    TrackingStatus.Error(
                        TrackingStatus.ErrorType.DATABASE_ERROR,
                        "Session cleanup failed: ${e.message}",
                    ),
                )
                throw e
            } finally {
                attributionResolver.clearFailures(subId)
            }
        }

        suspend fun clearAllSessions() {
            callSessionRepository.clearAllCallSessions()
            attributionResolver.clearAllFailures()
        }

        @Suppress("TooGenericExceptionCaught", "ThrowsCount")
        suspend fun clearStaleSessions(context: CallTrackingContext): Int {
            val activeSubIds =
                try {
                    callSessionRepository.getActiveCallSubIds()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    context.updateStatus(
                        TrackingStatus.Error(
                            TrackingStatus.ErrorType.DATABASE_ERROR,
                            "Failed to read active call sessions: " + e.message,
                        ),
                        force = true,
                    )
                    throw IOException("Failed to read active call sessions", e)
                }
            if (activeSubIds == null) {
                AppLogger.e("CallSessionCleaner: getActiveCallSubIds returned null")
                context.updateStatus(
                    TrackingStatus.Error(
                        TrackingStatus.ErrorType.UNKNOWN,
                        "Active call subIds read timed out or failed",
                        TrackingStatus.ErrorCode.TIMEOUT,
                    ),
                )
                throw IOException("Active call subIds read timed out or failed")
            }

            var clearedCount = 0
            var cleanupFailed = false
            val now = timeProvider.now()
            val currentRealtime = timeProvider.elapsedRealtime()

            for (subId in activeSubIds) {
                when (processSubId(subId, context, now, currentRealtime)) {
                    SessionCleanupResult.CLEARED -> clearedCount++
                    SessionCleanupResult.FAILED -> cleanupFailed = true
                    SessionCleanupResult.PRESERVED -> Unit
                }
            }

            if (cleanupFailed) {
                throw IOException("One or more call sessions could not be cleaned")
            }

            return clearedCount
        }

        private suspend fun processSubId(
            subId: Int,
            context: CallTrackingContext,
            now: Long,
            currentRealtime: Long,
        ): SessionCleanupResult {
            val startTime = readStartTime(subId)
            val elapsedRealtime = readElapsedRealtime(subId)
            if (startTime == null || elapsedRealtime == null) {
                context.updateStatus(
                    TrackingStatus.Error(
                        TrackingStatus.ErrorType.UNKNOWN,
                        "Failed to read call session data for subId " + subId,
                        TrackingStatus.ErrorCode.TIMEOUT,
                    ),
                    force = true,
                )
                return SessionCleanupResult.FAILED
            }

            val shouldClear =
                isIncompleteRecord(startTime, elapsedRealtime) ||
                    isElapsedRealtimeInFuture(elapsedRealtime, currentRealtime) ||
                    isEpochDriftExceeded(startTime, elapsedRealtime, now, currentRealtime)

            return if (shouldClear) {
                val cleared =
                    clearSessionSafely(
                        subId,
                        context,
                        getStaleCriterion(startTime, elapsedRealtime, currentRealtime),
                    )
                if (cleared) {
                    SessionCleanupResult.CLEARED
                } else {
                    SessionCleanupResult.FAILED
                }
            } else {
                AppLogger.d("CallSessionCleaner: preserving valid session for subId $subId")
                SessionCleanupResult.PRESERVED
            }
        }

        private fun getStaleCriterion(
            startTime: Long,
            elapsedRealtime: Long,
            currentRealtime: Long,
        ): String =
            when {
                isIncompleteRecord(startTime, elapsedRealtime) -> "incomplete record"
                isElapsedRealtimeInFuture(elapsedRealtime, currentRealtime) -> "elapsedRealtime in future"
                else -> "epoch drift exceeded"
            }

        private suspend fun readStartTime(subId: Int): Long? =
            // Operation must complete without propagating exception for reading session start time;
            // unreadable session data must not block cleanup.
            @Suppress("TooGenericExceptionCaught")
            try {
                callSessionRepository
                    .getCallStartTime(subId)
                    .firstWithTimeout(Constants.Flow.SHORT_TIMEOUT_MS.milliseconds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w("CallSessionCleaner: failed to read startTime for subId $subId", e)
                null
            }

        private suspend fun readElapsedRealtime(subId: Int): Long? =
            // Operation must complete without propagating exception for reading elapsed realtime;
            // unreadable session data must not block cleanup.
            @Suppress("TooGenericExceptionCaught")
            try {
                callSessionRepository
                    .getElapsedRealtime(subId)
                    .firstWithTimeout(Constants.Flow.SHORT_TIMEOUT_MS.milliseconds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w("CallSessionCleaner: failed to read elapsedRealtime for subId $subId", e)
                null
            }

        private suspend fun clearSessionSafely(
            subId: Int,
            context: CallTrackingContext,
            criterion: String,
        ): Boolean =
            // Operation must complete without propagating exception for session clearing;
            // failure to clear one session must not block the rest.
            @Suppress("TooGenericExceptionCaught")
            try {
                callSessionRepository.clearCallSession(subId)
                attributionResolver.clearFailures(subId)
                AppLogger.d("CallSessionCleaner: cleared stale session for subId $subId due to $criterion")
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("CallSessionCleaner: failed to clear session for subId $subId", e)
                context.updateStatus(
                    TrackingStatus.Error(
                        TrackingStatus.ErrorType.DATABASE_ERROR,
                        "Failed to clear session for subId $subId: ${e.message}",
                    ),
                )
                false
            }

        private enum class SessionCleanupResult {
            CLEARED,
            PRESERVED,
            FAILED,
        }

        /**
         * Checks if the call session record is incomplete (`startTime <= 0` or `elapsedRealtime <= 0`).
         */
        private fun isIncompleteRecord(
            startTime: Long,
            elapsedRealtime: Long,
        ): Boolean = startTime <= 0L || elapsedRealtime <= 0L

        /**
         * Checks if `elapsedRealtime` exceeds the current device `elapsedRealtime`, violating
         * the monotonicity invariant of `elapsedRealtime` within a single device boot session.
         */
        private fun isElapsedRealtimeInFuture(
            elapsedRealtime: Long,
            currentElapsedRealtime: Long,
        ): Boolean = elapsedRealtime > currentElapsedRealtime

        /**
         * Checks if the calculated device boot epoch differs from the current wall-clock epoch
         * minus `elapsedRealtime` by more than [Constants.Calls.BOOT_EPOCH_TOLERANCE_MS], indicating
         * a stale session from a previous boot session where wall-clock time shifted significantly.
         *
         * Invariant: `elapsedRealtime` is strictly monotonic within a boot session.
         */
        private fun isEpochDriftExceeded(
            startTime: Long,
            elapsedRealtime: Long,
            now: Long,
            currentElapsedRealtime: Long,
        ): Boolean {
            val currentBootEpoch = now - currentElapsedRealtime
            val sessionBootEpoch = startTime - elapsedRealtime
            return abs(currentBootEpoch - sessionBootEpoch) > Constants.Calls.BOOT_EPOCH_TOLERANCE_MS
        }
    }
