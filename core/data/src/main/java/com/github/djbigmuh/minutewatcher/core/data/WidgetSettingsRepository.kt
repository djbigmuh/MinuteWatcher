package com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.common.util.AppLogger
import com.github.djbigmuh.minutewatcher.core.common.util.PermissionManager
import com.github.djbigmuh.minutewatcher.core.common.util.firstWithTimeout
import com.github.djbigmuh.minutewatcher.core.domain.AppFunctionAvailability
import com.github.djbigmuh.minutewatcher.core.domain.AppSettingsRepository
import com.github.djbigmuh.minutewatcher.core.domain.DataChangeNotifier
import com.github.djbigmuh.minutewatcher.core.domain.InvalidSlotException
import com.github.djbigmuh.minutewatcher.core.domain.SeedUnavailableException
import com.github.djbigmuh.minutewatcher.core.domain.SimIdentityRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimNotFoundException
import com.github.djbigmuh.minutewatcher.core.domain.SimWidgetVisibilityRepository
import com.github.djbigmuh.minutewatcher.core.domain.WidgetSettingsLoader
import com.github.djbigmuh.minutewatcher.core.model.ActiveSimInfo
import com.github.djbigmuh.minutewatcher.core.model.AppSettings
import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.github.djbigmuh.minutewatcher.core.model.SimSettingsState
import com.github.djbigmuh.minutewatcher.core.model.WidgetSettingsState
import com.github.djbigmuh.minutewatcher.core.model.resolveShowSim
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Repository for managing unified widget settings, aggregating app and SIM settings.
 *
 * Implementation of [WidgetSettingsLoader].
 * Safe to call from any coroutine context.
 */
@Singleton
class WidgetSettingsRepository
    @Inject
    constructor(
        private val appSettingsRepository: AppSettingsRepository,
        private val simIdentityRepository: SimIdentityRepository,
        private val simWidgetVisibilityRepository: SimWidgetVisibilityRepository,
        private val appFunctionAvailability: AppFunctionAvailability,
        private val permissionManager: PermissionManager,
        private val dataChangeNotifier: dagger.Lazy<DataChangeNotifier>? = null,
    ) : WidgetSettingsLoader {
        /**
         * Loads the current unified widget settings state.
         *
         * Aggregates general app settings and SIM-specific visibility settings for currently active SIMs.
         * Uses [Constants.Flow.LONG_TIMEOUT_MS] for DataStore operations.
         *
         * @return [WidgetSettingsState] containing the aggregated widget settings.
         *
         * **Thread Safety:** Safe to call from any coroutine context.
         * @throws kotlinx.coroutines.CancellationException if the operation is canceled.
         */
        override suspend fun load(): WidgetSettingsState =
            coroutineScope {
                val settings =
                    appSettingsRepository
                        .getAppSettings()
                        .firstWithTimeout(Constants.Flow.LONG_TIMEOUT_MS)

                if (settings == null) {
                    AppLogger.e("WidgetSettingsRepository: failed to load app settings")
                    return@coroutineScope getFallbackWidgetSettings(AppSettings())
                }

                if (isPhonePermissionMissing()) {
                    return@coroutineScope getSimListUnavailableFallback(
                        settings,
                        "READ_PHONE_STATE permission missing",
                    )
                }

                val activeSims =
                    simIdentityRepository
                        .observeResolvedActiveSims()
                        .filterNotNull()
                        .firstWithTimeout(Constants.Flow.LONG_TIMEOUT_MS)

                if (activeSims == null) {
                    // If no SIMs found (timeout),
                    // return fallback to avoid infinite loops.
                    return@coroutineScope getFallbackWidgetSettings(
                        settings,
                        settingsLoadFailed = false,
                        simListLoadFailed = true,
                    )
                }

                // Permission may be revoked between the initial check and SIM discovery.
                if (isPhonePermissionMissing()) {
                    return@coroutineScope getSimListUnavailableFallback(
                        settings,
                        "READ_PHONE_STATE permission was revoked during SIM loading",
                    )
                }

                val simStates =
                    loadSimStatesInternal(activeSims)
                        ?: return@coroutineScope getFallbackWidgetSettings(
                            settings,
                            settingsLoadFailed = false,
                            simListLoadFailed = true,
                        )

                WidgetSettingsState(
                    layoutMode = settings.widgetLayoutMode,
                    simArrangement = settings.widgetSimArrangement,
                    transparency = settings.widgetTransparency,
                    fontSize = settings.widgetFontSize,
                    backgroundColor = settings.widgetBackgroundColor,
                    notifyLowMinutes = settings.notifyLowMinutes,
                    notifyLowTraffic = settings.notifyLowTraffic,
                    aodSummaryEnabled = settings.aodSummaryEnabled,
                    callTrackingEnabled = settings.callTrackingEnabled,
                    assistantAccessEnabled = settings.assistantAccessEnabled,
                    simStates = simStates,
                    widgetLimitExceeded = settings.widgetLimitExceeded,
                    settingsLoadFailed = false,
                    simListLoadFailed = false,
                )
            }

        private fun isPhonePermissionMissing(): Boolean =
            permissionManager.isTelephonySupported() && !permissionManager.hasPhoneStatePermission()

        private fun getSimListUnavailableFallback(
            settings: AppSettings,
            reason: String,
        ): WidgetSettingsState {
            AppLogger.w("WidgetSettingsRepository: $reason")
            return getFallbackWidgetSettings(
                settings,
                settingsLoadFailed = false,
                simListLoadFailed = true,
            )
        }

        private suspend fun loadSimStatesInternal(activeSims: List<ActiveSimInfo>): Map<Int, SimSettingsState>? {
            val allIdentities = activeSims.map { it.identity.stableId }

            val batchSettings =
                if (activeSims.isEmpty()) {
                    emptyMap()
                } else {
                    simWidgetVisibilityRepository
                        .getSimSettingsBatch(allIdentities)
                        .firstWithTimeout(Constants.Flow.LONG_TIMEOUT_MS)
                }

            return batchSettings?.let { batch ->
                activeSims.associate { info ->
                    val identity = info.identity.stableId
                    val settings = batch[identity]

                    if (settings == null) {
                        AppLogger.w(
                            "WidgetSettingsRepository: settings not found for slot " +
                                "${info.slotIndex} (identity: $identity)",
                        )
                    }

                    info.slotIndex to (settings ?: SimSettingsState()).copy(lastKnownIdentity = identity)
                }
            }
        }

        private fun getFallbackWidgetSettings(
            appSettings: AppSettings,
            settingsLoadFailed: Boolean = true,
            simListLoadFailed: Boolean = true,
        ): WidgetSettingsState =
            WidgetSettingsState(
                layoutMode = appSettings.widgetLayoutMode,
                simArrangement = appSettings.widgetSimArrangement,
                transparency = appSettings.widgetTransparency,
                fontSize = appSettings.widgetFontSize,
                backgroundColor = appSettings.widgetBackgroundColor,
                notifyLowMinutes = appSettings.notifyLowMinutes,
                notifyLowTraffic = appSettings.notifyLowTraffic,
                aodSummaryEnabled = appSettings.aodSummaryEnabled,
                callTrackingEnabled = appSettings.callTrackingEnabled,
                assistantAccessEnabled = appSettings.assistantAccessEnabled,
                widgetLimitExceeded = appSettings.widgetLimitExceeded,
                settingsLoadFailed = settingsLoadFailed,
                simListLoadFailed = simListLoadFailed,
            )

        /**
         * Saves general widget settings (layout, transparency, etc.) to DataStore.
         * Additionally applies assistant access state to system AppFunctions.
         *
         * @param state The state containing general widget settings to save.
         *
         * **Thread Safety:** Safe to call from any coroutine context.
         * @throws java.io.IOException if DataStore write fails.
         * @throws kotlinx.coroutines.CancellationException if the operation is canceled.
         */
        override suspend fun saveGeneralSettings(state: WidgetSettingsState) {
            val visibleSimCount = state.simStates.values.count { it.resolveShowSim(state.simListLoadFailed) }
            val hideBlock = visibleSimCount < 2

            appSettingsRepository.updateAppSettings { current ->
                current.copy(
                    widgetLayoutMode = if (hideBlock) current.widgetLayoutMode else state.layoutMode,
                    widgetSimArrangement = if (hideBlock) current.widgetSimArrangement else state.simArrangement,
                    widgetTransparency = state.transparency,
                    widgetFontSize = state.fontSize,
                    widgetBackgroundColor = state.backgroundColor,
                    notifyLowMinutes = state.notifyLowMinutes,
                    notifyLowTraffic = state.notifyLowTraffic,
                    aodSummaryEnabled = state.aodSummaryEnabled,
                    callTrackingEnabled = state.callTrackingEnabled,
                    assistantAccessEnabled = state.assistantAccessEnabled,
                )
            }
            appFunctionAvailability.setAssistantAccessEnabled(state.assistantAccessEnabled)
            dataChangeNotifier?.get()?.notifyDataChanged(updateWidget = true, force = true)
        }

        /**
         * Saves SIM-specific visibility settings to DataStore.
         *
         * Resolves SIM identities for all provided SIM states and updates the visibility settings in batch.
         *
         * @param state The state containing SIM-specific settings to save.
         * @return List of slot indices that failed to save due to identity resolution errors.
         *
         * **Thread Safety:** Safe to call from any coroutine context.
         * @throws java.io.IOException if DataStore write fails.
         * @throws kotlinx.coroutines.CancellationException if the operation is canceled.
         */
        override suspend fun saveSimSettings(state: WidgetSettingsState): List<Int> {
            val simSettingsMap = mutableMapOf<String, SimSettingsState>()
            val failedSlots = mutableListOf<Int>()
            for ((slot, simSettings) in state.simStates) {
                mapSlotToSettings(slot, simSettings, simSettingsMap, failedSlots)
            }
            if (simSettingsMap.isNotEmpty()) {
                simWidgetVisibilityRepository.setSimSettingsBatch(simSettingsMap)
                dataChangeNotifier?.get()?.notifyDataChanged(updateWidget = true, force = true)
            } else if (state.simStates.isNotEmpty() && failedSlots.isEmpty()) {
                // If we have states to save but none could be mapped to an identity (and no exceptions were caught)
                // this is also a failure.
                failedSlots.addAll(state.simStates.keys)
            }
            return failedSlots
        }

        /**
         * Maps a slot index to its settings using the SIM identity.
         *
         * **Attribution logic:**
         * Widget settings are attributed by SIM identity. Slot-scoped keys are avoided
         * to prevent legacy data migration from incorrectly transferring settings
         * between different SIM cards in the same slot.
         */
        private suspend fun mapSlotToSettings(
            slot: Int,
            simSettings: SimSettingsState,
            simSettingsMap: MutableMap<String, SimSettingsState>,
            failedSlots: MutableList<Int>,
        ) {
            try {
                val identity = simIdentityRepository.getIdentity(slot)
                val expectedIdentity = simSettings.lastKnownIdentity
                if (!expectedIdentity.isNullOrBlank() && expectedIdentity != identity) {
                    AppLogger.w(
                        "saveSimSettings: SIM identity changed in slot $slot; skipping stale settings " +
                            "for $expectedIdentity",
                    )
                    failedSlots.add(slot)
                } else {
                    simSettingsMap[identity] = simSettings
                }
            } catch (e: SeedUnavailableException) {
                AppLogger.w(
                    "saveSimSettings: seed unavailable for slot $slot. " +
                        "Saving with last known identity if available.",
                    e,
                )
                simSettings.lastKnownIdentity?.let { lastId ->
                    simSettingsMap[lastId] = simSettings
                } ?: failedSlots.add(slot)
            } catch (e: SimNotFoundException) {
                AppLogger.w(
                    "saveSimSettings: SIM not found in slot $slot. Saving with last known identity if available.",
                    e,
                )
                simSettings.lastKnownIdentity?.let { lastId ->
                    simSettingsMap[lastId] = simSettings
                } ?: failedSlots.add(slot)
            } catch (e: InvalidSlotException) {
                AppLogger.w("saveSimSettings: invalid slot $slot", e)
                failedSlots.add(slot)
            }
        }
    }
