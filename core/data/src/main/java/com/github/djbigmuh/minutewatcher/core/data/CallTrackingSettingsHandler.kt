package com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.common.util.AppLogger
import com.github.djbigmuh.minutewatcher.core.data.util.DataStoreRetryHelper
import com.github.djbigmuh.minutewatcher.core.domain.AppSettingsRepository
import com.github.djbigmuh.minutewatcher.core.domain.DataChangeNotifier
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageRepository
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class CallTrackingSettingsHandler
    @Inject
    constructor(
        private val appSettingsRepository: AppSettingsRepository,
        private val simUsageRepository: SimUsageRepository,
        private val dataChangeNotifier: DataChangeNotifier,
        private val retryHelper: DataStoreRetryHelper,
    ) {
        suspend fun isCallTrackingEnabled(): Boolean {
            val settings =
                retryHelper
                    .readWithRetry(
                        label = "isCallTrackingEnabled",
                    ) {
                        appSettingsRepository.getAppSettings()
                    }.getOrThrow()
            return settings.callTrackingEnabled
        }

        /**
         * Writes call duration for the specified SIM identity.
         *
         * The call signature prevents duplicate usage increments. The fallback-attribution diagnostic is
         * independently idempotent and is still attempted for duplicate signatures to recover from a
         * previous partial failure.
         */
        suspend fun writeCallDuration(
            identity: String,
            durationMinutes: Int,
            isFallbackUsed: Boolean,
            notify: Boolean,
            callSignature: String,
        ) {
            val incremented = simUsageRepository.incrementMinutesUsedForCall(identity, durationMinutes, callSignature)
            // This write is independently idempotent. Run it even when the minutes update
            // reports a duplicate: the previous attempt may have committed minutes and then
            // failed before recording the fallback-attribution diagnostic.
            if (isFallbackUsed) {
                appSettingsRepository.recordInaccurateCallAttribution(callSignature)
            }
            // Notification is a separate side effect from the idempotent usage increment.
            // Retry it even when the call signature was already counted: a previous attempt
            // may have committed usage and then failed before notifying observers.
            if (notify) {
                dataChangeNotifier.notifyDataChanged()
            }
            AppLogger.d(
                "Call recorded: $durationMinutes min for $identity " +
                    "(signature=$callSignature, fallback=$isFallbackUsed)",
            )
        }
    }
