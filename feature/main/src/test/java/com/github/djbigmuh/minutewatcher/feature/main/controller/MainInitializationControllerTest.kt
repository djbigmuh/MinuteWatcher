package com.github.djbigmuh.minutewatcher.feature.main.controller

import com.github.djbigmuh.minutewatcher.core.common.util.TimeProvider
import com.github.djbigmuh.minutewatcher.core.domain.RefreshResult
import com.github.djbigmuh.minutewatcher.core.model.GlobalSnapshot
import com.github.djbigmuh.minutewatcher.core.model.SchemaVersion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class MainInitializationControllerTest {
    private val refreshController: MainSimRefreshController = mock()
    private val autoResetScheduler: AutoResetScheduler = mock()
    private val timeProvider: TimeProvider = mock()
    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private lateinit var controller: MainInitializationController

    @Before
    fun setup() {
        controller =
            MainInitializationController(
                refreshController = refreshController,
                autoResetScheduler = autoResetScheduler,
                timeProvider = timeProvider,
                ioDispatcher = testDispatcher,
            )
    }

    @Test
    fun `initializeApp retries when refresh returns SkippedAlreadyInProgress`() =
        testScope.runTest {
            whenever(refreshController.refreshSimCardsInternal())
                .thenReturn(MainSimRefreshController.RefreshOutcome.SkippedAlreadyInProgress)
                .thenReturn(
                    MainSimRefreshController.RefreshOutcome.Completed(
                        RefreshResult.Success(GlobalSnapshot(SchemaVersion(1, 0, 0), 0L, emptyList(), emptyList())),
                    ),
                )

            controller.initializeApp(
                scope = this,
                lastRefreshAt = 0L,
                onUpdateLastRefreshAt = {},
            )

            advanceUntilIdle()

            verify(refreshController, times(2)).refreshSimCardsInternal()
            assertEquals(InitializationState.Completed, controller.initializationState.value)
        }

    @Test
    fun `initializeApp retries when refresh returns Failure`() =
        testScope.runTest {
            val snapshot = GlobalSnapshot(SchemaVersion(1, 0, 0), 0L, emptyList(), emptyList())
            whenever(refreshController.refreshSimCardsInternal())
                .thenReturn(
                    MainSimRefreshController.RefreshOutcome.Completed(
                        RefreshResult.Failure(snapshot, RuntimeException("Failure")),
                    ),
                ).thenReturn(
                    MainSimRefreshController.RefreshOutcome.Completed(
                        RefreshResult.Success(snapshot),
                    ),
                )

            controller.initializeApp(
                scope = this,
                lastRefreshAt = 0L,
                onUpdateLastRefreshAt = {},
            )

            advanceUntilIdle()

            verify(refreshController, times(2)).refreshSimCardsInternal()
            assertEquals(InitializationState.Completed, controller.initializationState.value)
        }

    @Test
    fun `initializeApp fails if refresh always returns SkippedAlreadyInProgress`() =
        testScope.runTest {
            whenever(refreshController.refreshSimCardsInternal())
                .thenReturn(MainSimRefreshController.RefreshOutcome.SkippedAlreadyInProgress)

            controller.initializeApp(
                scope = this,
                lastRefreshAt = 0L,
                onUpdateLastRefreshAt = {},
            )

            advanceUntilIdle()

            verify(refreshController, times(3)).refreshSimCardsInternal()
            assertEquals(InitializationState.Failed, controller.initializationState.value)
        }

    @Test
    fun `test concurrent initializeApp only starts once`() =
        testScope.runTest {
            whenever(refreshController.refreshSimCardsInternal())
                .thenReturn(
                    MainSimRefreshController.RefreshOutcome.Completed(
                        RefreshResult.Success(GlobalSnapshot(SchemaVersion(1, 0, 0), 0L, emptyList(), emptyList())),
                    ),
                )

            // Simulate concurrent calls
            repeat(5) {
                controller.initializeApp(
                    scope = this,
                    lastRefreshAt = 0L,
                    onUpdateLastRefreshAt = {},
                )
            }

            advanceUntilIdle()

            // Only 1 initialization (1 refresh call, or up to 3 retries if failed, but here it succeeds)
            verify(refreshController, times(1)).refreshSimCardsInternal()
            assertEquals(InitializationState.Completed, controller.initializationState.value)
        }

    @Test
    fun `test concurrent initializeApp after failure only starts once`() =
        testScope.runTest {
            // 1. Fail first initialization
            whenever(refreshController.refreshSimCardsInternal())
                .thenReturn(MainSimRefreshController.RefreshOutcome.SkippedAlreadyInProgress)

            controller.initializeApp(scope = this, lastRefreshAt = 0L, onUpdateLastRefreshAt = {})
            advanceUntilIdle()
            assertEquals(InitializationState.Failed, controller.initializationState.value)

            // 2. Mock success for retry
            whenever(refreshController.refreshSimCardsInternal())
                .thenReturn(
                    MainSimRefreshController.RefreshOutcome.Completed(
                        RefreshResult.Success(GlobalSnapshot(SchemaVersion(1, 0, 0), 0L, emptyList(), emptyList())),
                    ),
                )

            // 3. Concurrent retry calls
            repeat(5) {
                controller.initializeApp(
                    scope = this,
                    lastRefreshAt = 0L,
                    onUpdateLastRefreshAt = {},
                )
            }

            advanceUntilIdle()

            // One refresh for 1st attempt (failed after 3 retries), one refresh for 2nd attempt (succeeded)
            // Total should be 3 (failed) + 1 (success) = 4
            verify(refreshController, times(4)).refreshSimCardsInternal()
            assertEquals(InitializationState.Completed, controller.initializationState.value)
        }

    @Test
    fun `initializeApp resets state to Failed when cancelled during retry delay`() =
        testScope.runTest {
            whenever(refreshController.refreshSimCardsInternal())
                .thenReturn(MainSimRefreshController.RefreshOutcome.SkippedAlreadyInProgress)

            val initializationScope = CoroutineScope(SupervisorJob() + testDispatcher)
            controller.initializeApp(
                scope = initializationScope,
                lastRefreshAt = 0L,
                onUpdateLastRefreshAt = {},
            )

            runCurrent()
            assertEquals(InitializationState.InProgress, controller.initializationState.value)

            initializationScope.cancel()
            runCurrent()

            assertEquals(InitializationState.Failed, controller.initializationState.value)
            verify(refreshController, times(1)).refreshSimCardsInternal()
        }
}
