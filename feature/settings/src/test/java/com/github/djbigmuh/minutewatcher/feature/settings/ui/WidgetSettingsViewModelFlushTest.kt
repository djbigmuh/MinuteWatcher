package com.github.djbigmuh.minutewatcher.feature.settings.ui

import com.github.djbigmuh.minutewatcher.core.domain.WidgetSettingsLoader
import com.github.djbigmuh.minutewatcher.core.domain.WidgetUpdater
import com.github.djbigmuh.minutewatcher.core.model.WidgetSettingsState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetSettingsViewModelFlushTest : BaseWidgetSettingsViewModelFixture() {
    @Test
    fun `emergency flush respects its ten second timeout`() =
        runTest {
            val blockingLoader =
                object : WidgetSettingsLoader {
                    override suspend fun load(): WidgetSettingsState = WidgetSettingsState()

                    override suspend fun saveGeneralSettings(state: WidgetSettingsState) {
                        delay(20.seconds)
                    }

                    override suspend fun saveSimSettings(state: WidgetSettingsState): List<Int> = emptyList()
                }
            val emergencySaver =
                WidgetSettingsSaver(
                    loader = blockingLoader,
                    widgetUpdater = mock<WidgetUpdater>(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    scope = backgroundScope,
                )
            val emergencyViewModel =
                WidgetSettingsViewModel(
                    loader = loader,
                    saver = emergencySaver,
                    appSettingsRepository = appSettingsRepository,
                    appScope = backgroundScope,
                    usageStateRepository = usageStateRepository,
                    aodSummaryAvailability = aodSummaryAvailability,
                )
            advanceUntilIdle()

            val startTime = testScheduler.currentTime
            emergencyViewModel.performEmergencySave(WidgetSettingsState(transparency = 75))

            assertEquals(10.seconds.inWholeMilliseconds, testScheduler.currentTime - startTime)
        }

    @Test
    fun `onCleared flushes unsaved changes when no prior save occurred`() =
        runTest {
            whenever(saver.save(any(), any())).thenReturn(SaveResult.Failed(SaveFailureReason.GENERAL))
            initViewModel()

            viewModel.updateSettings { it.copy(transparency = 75) }
            runCurrent()

            clearViewModel()
            testScheduler.advanceTimeBy(1.seconds)
            runCurrent()
            advanceUntilIdle()

            verify(saver).save(argThat { transparency == 75 }, any())
        }

    @Test
    fun `onCleared skips flush when settings have no changes`() =
        runTest {
            initViewModel()

            clearViewModel()
            advanceUntilIdle()

            verify(saver, never()).save(any(), any())
        }

    @Test
    fun `onCleared skips flush when changes were already saved`() =
        runTest {
            initViewModel()

            viewModel.updateSettings { it.copy(transparency = 75) }
            advanceTimeBy(3.seconds)
            runCurrent()

            verify(saver, times(1)).save(argThat { transparency == 75 }, any())

            clearViewModel()
            advanceUntilIdle()

            verify(saver, times(1)).save(any(), any())
        }

    @Test
    fun `onCleared flushes new changes after previous successful save`() =
        runTest {
            initViewModel()

            viewModel.updateSettings { it.copy(transparency = 40) }
            advanceTimeBy(3.seconds)
            runCurrent()

            verify(saver, times(1)).save(argThat { transparency == 40 }, any())

            viewModel.updateSettings { it.copy(transparency = 90) }
            runCurrent()

            clearViewModel()
            testScheduler.advanceTimeBy(1.seconds)
            runCurrent()
            advanceUntilIdle()

            verify(saver).save(argThat { transparency == 90 }, any())
        }
}
