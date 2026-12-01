package com.github.djbigmuh.minutewatcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.telephony.TelephonyManager
import androidx.annotation.VisibleForTesting
import androidx.work.BackoffPolicy
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkManager
import com.github.djbigmuh.minutewatcher.UsageMonitorReceiver.Companion.UNIQUE_WORK_NAME
import com.github.djbigmuh.minutewatcher.core.common.util.AppLogger
import com.github.djbigmuh.minutewatcher.core.data.CallEventWorker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.guava.await
import java.util.concurrent.TimeUnit

open class UsageMonitorReceiver : BroadcastReceiver() {
    @Suppress("TooGenericExceptionCaught")
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val action = intent.action

        if (action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) {
            return
        }

        val eventElapsedRealtime = captureEventElapsedRealtime()
        val enqueueResult: Result<Operation?> =
            try {
                Result.success(enqueuePhoneStateChange(context.applicationContext, intent, eventElapsedRealtime))
            } catch (e: Exception) {
                Result.failure(e)
            }

        goAsyncWithScope(context, acquirePendingResult(), dispatcher = asyncDispatcher()) {
            val operation =
                enqueueResult.getOrElse { error ->
                    AppLogger.e("UsageMonitorReceiver: Failed to enqueue CallEventWorker", error)
                    throw error
                }
            operation?.result?.await()
        }
    }

    @VisibleForTesting
    protected open fun acquirePendingResult(): PendingResult = goAsync()

    @VisibleForTesting
    protected open fun asyncDispatcher(): CoroutineDispatcher? = null

    @VisibleForTesting
    protected open fun captureEventElapsedRealtime(): Long = SystemClock.elapsedRealtime()

    /**
     * Enqueues a [CallEventWorker] synchronously so the unique-work chain follows broadcast order.
     *
     * - Work is enqueued synchronously in [onReceive] into a single global unique chain
     *   [UNIQUE_WORK_NAME] using [ExistingWorkPolicy.APPEND_OR_REPLACE], preserving broadcast order
     *   before any asynchronous dispatcher can reorder independent receiver coroutines.
     * - Event timestamp is captured synchronously in [onReceive] before dispatching async work,
     *   ensuring scheduling delay or retries do not distort call duration calculations.
     * - On [androidx.work.ListenableWorker.Result.retry], enqueued subsequent events wait for the
     *   current worker to complete, preserving processing order.
     * - If a worker finishes with [androidx.work.ListenableWorker.Result.failure], WorkManager cancels
     *   enqueued dependents of that work chain. Events enqueued AFTER the chain transitions to a terminal
     *   state start a new chain.
     * - Orphaned call sessions are cleaned up upon device reboot and when a stale session is detected
     *   by the next call start event.
     */
    private fun enqueuePhoneStateChange(
        appContext: Context,
        intent: Intent,
        eventElapsedRealtime: Long,
    ): Operation? {
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)

        if (state == null) {
            AppLogger.w("UsageMonitorReceiver: EXTRA_STATE is null, skipping")
            return null
        }

        if (state == TelephonyManager.EXTRA_STATE_RINGING) {
            AppLogger.d("UsageMonitorReceiver: EXTRA_STATE_RINGING ignored, skipping")
            return null
        }

        // Extract subId only from the documented AOSP extra "subscription"
        // (corresponds to AOSP PhoneConstants.SUBSCRIPTION_KEY).
        // If the key is missing, subId defaults to -1, which is handled downstream by standard attribution.
        val subId = intent.getIntExtra(EXTRA_SUBSCRIPTION, -1)

        val data =
            Data
                .Builder()
                .putString(CallEventWorker.EXTRA_STATE, state)
                .putInt(CallEventWorker.EXTRA_SUB_ID, subId)
                .putLong(CallEventWorker.EXTRA_EVENT_ELAPSED_REALTIME, eventElapsedRealtime)
                .build()

        val workRequest =
            OneTimeWorkRequestBuilder<CallEventWorker>()
                .setInputData(data)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, CALL_EVENT_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()

        val operation =
            WorkManager
                .getInstance(appContext)
                .enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.APPEND_OR_REPLACE,
                    workRequest,
                )
        AppLogger.d("UsageMonitorReceiver: CallEventWorker enqueued for state=$state, subId=$subId")
        return operation
    }

    companion object {
        /**
         * Documented AOSP extra key for subscription ID in [TelephonyManager.ACTION_PHONE_STATE_CHANGED] broadcasts.
         * Corresponds to AOSP `PhoneConstants.SUBSCRIPTION_KEY`.
         */
        const val EXTRA_SUBSCRIPTION = "subscription"

        private const val UNIQUE_WORK_NAME = "CALL_EVENT_CHAIN"
        private const val CALL_EVENT_BACKOFF_SECONDS = 30L
    }
}
