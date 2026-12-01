package com.github.djbigmuh.minutewatcher.feature.main

import com.github.djbigmuh.minutewatcher.core.model.AppSettings
import com.github.djbigmuh.minutewatcher.core.model.AppTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelSettingsTest : MainViewModelTestFixtures() {
    @Test
    fun `setTheme calls settingsUseCase`() =
        testScope.runTest {
            val viewModel = createViewModel(backgroundScope)
            val theme = AppTheme.DARK

            viewModel.setTheme(theme)
            runCurrent()
            advanceUntilIdle()

            verify(settingsUseCase).setTheme(theme)
        }

    @Test
    fun `dismissSwipeHint persists dismissal through settings controller`() =
        testScope.runTest {
            val viewModel = createViewModel(backgroundScope)

            viewModel.dismissSwipeHint()
            runCurrent()
            advanceUntilIdle()

            verify(appSettingsRepository).updateAppSettings(org.mockito.kotlin.any())
        }

    @Test
    fun `isSwipeHintDismissed restores persisted setting`() =
        testScope.runTest {
            val settings =
                MutableStateFlow(
                    AppSettings(
                        onboardingCompleted = true,
                        swipeHintDismissed = true,
                        isLoaded = true,
                    ),
                )
            whenever(appSettingsRepository.observeAppSettings()).thenReturn(settings)

            val viewModel = createViewModel(backgroundScope)

            assertTrue(viewModel.isSwipeHintDismissed.value)
        }
}
