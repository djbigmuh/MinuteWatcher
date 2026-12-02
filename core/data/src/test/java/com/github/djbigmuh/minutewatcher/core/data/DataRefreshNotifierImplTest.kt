package com.github.djbigmuh.minutewatcher.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DataRefreshNotifierImplTest {
    @Test
    fun `concurrent notifications preserve the latest event sequence`() =
        runTest {
            val notifier = DataRefreshNotifierImpl()
            val notificationCount = 10_000

            coroutineScope {
                repeat(notificationCount) { index ->
                    launch(Dispatchers.Default) {
                        notifier.notifyRefresh(
                            isManual = index % 2 == 0,
                            suppressWidgetUpdate = index % 3 == 0,
                        )
                    }
                }
            }

            val latestEvent = notifier.refreshFlow.first()
            assertEquals(1L + notificationCount, latestEvent.eventId)
        }
}
