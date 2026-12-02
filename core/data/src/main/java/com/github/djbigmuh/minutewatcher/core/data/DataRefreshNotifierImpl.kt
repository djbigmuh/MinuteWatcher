package com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.domain.DataRefreshNotifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of [DataRefreshNotifier] for broadcasting UI refresh events.
 *
 * Uses [MutableStateFlow] to retain the latest event before subscription and atomically
 * sequence concurrent notifications.
 * Safe to call from any coroutine context.
 */
@Singleton
class DataRefreshNotifierImpl
    @Inject
    constructor() : DataRefreshNotifier {
        private val _refreshFlow =
            MutableStateFlow(
                DataRefreshNotifier.RefreshEvent(eventId = INITIAL_EVENT_ID),
            )

        override val refreshFlow = _refreshFlow.asStateFlow()

        /**
         * Notifies subscribers of a data refresh event.
         *
         * @param isManual True if the refresh was triggered by the user.
         * @param suppressWidgetUpdate True if widget update should be skipped.
         * Safe to call from any coroutine context.
         */
        override suspend fun notifyRefresh(
            isManual: Boolean,
            suppressWidgetUpdate: Boolean,
        ) {
            _refreshFlow.update { current ->
                DataRefreshNotifier.RefreshEvent(
                    isManual = isManual,
                    suppressWidgetUpdate = suppressWidgetUpdate,
                    eventId = current.eventId + 1L,
                )
            }
        }

        private companion object {
            const val INITIAL_EVENT_ID = 1L
        }
    }
