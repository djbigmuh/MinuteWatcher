package com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.common.util.AppLogger
import com.github.djbigmuh.minutewatcher.core.data.util.DataStoreTimeoutException
import com.github.djbigmuh.minutewatcher.core.model.TrackingStatus
import kotlinx.coroutines.CancellationException
import java.io.IOException

internal object CallSessionFailureHandler {
    suspend fun handleReadSessionDataFailure(
        subId: Int,
        error: Throwable?,
        context: CallTrackingContext,
    ) {
        if (error is CancellationException) {
            throw error
        }

        val isTimeout = error is DataStoreTimeoutException
        val message =
            if (isTimeout) {
                "Timeout reading session data for subId $subId"
            } else {
                "Failed to read session data for subId $subId"
            }

        AppLogger.e(message, error)

        val code = if (isTimeout) TrackingStatus.ErrorCode.TIMEOUT else null
        val statusMessage = error?.message ?: message

        context.updateStatus(
            TrackingStatus.Error(
                type = TrackingStatus.ErrorType.UNKNOWN,
                message = statusMessage,
                code = code,
            ),
        )
        throw (error as? IOException ?: IOException(statusMessage, error))
    }
}
