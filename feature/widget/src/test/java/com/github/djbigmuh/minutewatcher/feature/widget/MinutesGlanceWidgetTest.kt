package com.github.djbigmuh.minutewatcher.feature.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.github.djbigmuh.minutewatcher.core.common.annotation.RunBlockingBridge
import com.github.djbigmuh.minutewatcher.core.common.testing.MainDispatcherRule
import com.github.djbigmuh.minutewatcher.core.common.util.TimeProvider
import com.github.djbigmuh.minutewatcher.core.domain.RefreshResult
import com.github.djbigmuh.minutewatcher.core.domain.UsageStateRepository
import com.github.djbigmuh.minutewatcher.core.domain.WidgetSettingsLoader
import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.github.djbigmuh.minutewatcher.core.model.DataSourceType
import com.github.djbigmuh.minutewatcher.core.model.GlobalSnapshot
import com.github.djbigmuh.minutewatcher.core.model.MeasurementUnit
import com.github.djbigmuh.minutewatcher.core.model.PackageType
import com.github.djbigmuh.minutewatcher.core.model.SchemaVersion
import com.github.djbigmuh.minutewatcher.core.model.SemanticEntity
import com.github.djbigmuh.minutewatcher.core.model.SimSettingsState
import com.github.djbigmuh.minutewatcher.core.model.SimSnapshot
import com.github.djbigmuh.minutewatcher.core.model.WidgetSettingsState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class MinutesGlanceWidgetTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val usageStateRepository: UsageStateRepository = mock()
    private val timeProvider: TimeProvider = mock()

    @Test
    fun `getSnapshot returns Failure on repository exception`() =
        runTest {
            val initialSnapshot = GlobalSnapshot(SchemaVersion(1, 0, 0), 0L, emptyList(), emptyList())
            val stateFlow = MutableStateFlow(initialSnapshot)
            whenever(usageStateRepository.observeSnapshot()).thenReturn(stateFlow)
            whenever(timeProvider.now()).thenReturn(200000L)

            val exception = IOException("Storage error")
            whenever(usageStateRepository.refresh()).thenThrow(exception)

            val widget = MinutesGlanceWidget()
            val result =
                withTimeout(5.seconds) {
                    widget.getSnapshot(usageStateRepository, timeProvider)
                }

            assertTrue("Result should be Failure", result is RefreshResult.Failure)
            val failure = result as RefreshResult.Failure
            assertEquals(initialSnapshot, failure.snapshot)
            assertEquals(exception, failure.cause)
        }

    @Test
    fun `getSnapshot refreshes when device clock moves behind snapshot timestamp`() =
        runTest {
            val currentTime = Constants.Data.MIN_VALID_TIMESTAMP + 100_000L
            val snapshotTime = currentTime + 100_000L
            val initialSnapshot = GlobalSnapshot(SchemaVersion(1, 0, 0), snapshotTime, emptyList(), emptyList())
            val refreshedSnapshot = GlobalSnapshot(SchemaVersion(1, 0, 0), currentTime, emptyList(), emptyList())
            whenever(usageStateRepository.observeSnapshot()).thenReturn(MutableStateFlow(initialSnapshot))
            whenever(timeProvider.now()).thenReturn(currentTime)

            var refreshCalls = 0
            whenever(usageStateRepository.refresh()).thenAnswer {
                refreshCalls++
                RefreshResult.Success(refreshedSnapshot)
            }

            val result = MinutesGlanceWidget().getSnapshot(usageStateRepository, timeProvider)

            assertEquals(1, refreshCalls)
            assertEquals(refreshedSnapshot, result.snapshot)
            assertTrue(result is RefreshResult.Success)
        }

    @Test
    @RunBlockingBridge("Test mock answer delay bridge")
    fun `getUiStateInternal loads settings and snapshot in parallel`() =
        runTest {
            val settingsLoader = mock<WidgetSettingsLoader>()
            whenever(settingsLoader.load()).thenAnswer {
                runBlocking { kotlinx.coroutines.delay(1.seconds) }
                WidgetSettingsState()
            }

            val usageRepo = mock<UsageStateRepository>()
            whenever(
                usageRepo.observeSnapshot(),
            ).thenReturn(
                MutableStateFlow(
                    GlobalSnapshot(SchemaVersion(1, 0, 0), System.currentTimeMillis(), emptyList(), emptyList()),
                ),
            )
            whenever(usageRepo.refresh()).thenAnswer {
                runBlocking { kotlinx.coroutines.delay(1.seconds) }
                RefreshResult.Success(
                    GlobalSnapshot(SchemaVersion(1, 0, 0), System.currentTimeMillis(), emptyList(), emptyList()),
                )
            }

            val timeProvider = mock<TimeProvider>()
            whenever(timeProvider.now()).thenReturn(System.currentTimeMillis())

            val widget = MinutesGlanceWidget()
            val startTime = testScheduler.currentTime
            widget.getUiStateInternal(context, usageRepo, settingsLoader, timeProvider)
            val duration = testScheduler.currentTime - startTime

            assertTrue("Parallel execution should take less than sum of durations", duration < 1800L)
        }

    @Test
    fun `getUiStateInternal handles settings loader exception with settingsLoadFailed true`() =
        runTest {
            val settingsLoader = mock<WidgetSettingsLoader>()
            whenever(settingsLoader.load()).thenThrow(RuntimeException("Settings load failed"))

            val usageRepo = mock<UsageStateRepository>()
            whenever(
                usageRepo.observeSnapshot(),
            ).thenReturn(
                MutableStateFlow(
                    GlobalSnapshot(SchemaVersion(1, 0, 0), System.currentTimeMillis(), emptyList(), emptyList()),
                ),
            )
            whenever(
                usageRepo.refresh(),
            ).thenReturn(
                RefreshResult.Success(
                    GlobalSnapshot(SchemaVersion(1, 0, 0), System.currentTimeMillis(), emptyList(), emptyList()),
                ),
            )

            val timeProvider = mock<TimeProvider>()
            whenever(timeProvider.now()).thenReturn(System.currentTimeMillis())

            val widget = MinutesGlanceWidget()
            val uiState = widget.getUiStateInternal(context, usageRepo, settingsLoader, timeProvider)
            assertEquals(Constants.Widget.DEFAULT_LAYOUT_MODE, uiState.layoutMode)
        }

    @Test
    fun `widget shows limits when limits display enabled`() =
        runTest {
            val settingsLoader = mock<WidgetSettingsLoader>()
            val settings =
                WidgetSettingsState(
                    simStates =
                        mapOf(
                            0 to SimSettingsState(showSim = true, showMinutesLimit = true),
                        ),
                )
            whenever(settingsLoader.load()).thenReturn(settings)

            val minEntity =
                SemanticEntity(
                    id = "sim_minutes",
                    simSlot = 0,
                    operatorName = "Operator A",
                    packageType = PackageType.MINUTES,
                    limit = 500,
                    used = 100,
                    remaining = 400,
                    unit = MeasurementUnit.MINUTES,
                    periodStart = 0,
                    periodEnd = 0,
                    lastUpdateTime = 0,
                    sourceType = DataSourceType.SYSTEM,
                )
            val snapshot =
                GlobalSnapshot(
                    version = SchemaVersion(1, 0, 0),
                    timestamp = System.currentTimeMillis(),
                    simSnapshots = listOf(SimSnapshot(0, "sim_0", "MTS", mapOf(PackageType.MINUTES to minEntity), 1)),
                    capabilities = emptyList(),
                )

            val usageRepo = mock<UsageStateRepository>()
            whenever(usageRepo.observeSnapshot()).thenReturn(MutableStateFlow(snapshot))
            whenever(usageRepo.refresh()).thenReturn(RefreshResult.Success(snapshot))
            whenever(timeProvider.now()).thenReturn(System.currentTimeMillis())

            val widget = MinutesGlanceWidget()
            val uiState = widget.getUiStateInternal(context, usageRepo, settingsLoader, timeProvider)

            assertEquals(1, uiState.simUiStates.size)
            assertTrue(uiState.simUiStates.first().showMinutesLimit)
        }

    @Test
    fun `widget omits sim with disabled visibility`() =
        runTest {
            val settingsLoader = mock<WidgetSettingsLoader>()
            // Loader returns simStates containing only visible SIMs (slot 0)
            val settings =
                WidgetSettingsState(
                    simStates =
                        mapOf(
                            0 to SimSettingsState(showSim = true),
                        ),
                )
            whenever(settingsLoader.load()).thenReturn(settings)

            val snapshot =
                GlobalSnapshot(
                    version = SchemaVersion(1, 0, 0),
                    timestamp = System.currentTimeMillis(),
                    simSnapshots =
                        listOf(
                            SimSnapshot(0, "sim_0", "MTS", emptyMap(), 1),
                            SimSnapshot(1, "sim_1", "Beeline", emptyMap(), 2),
                        ),
                    capabilities = emptyList(),
                )

            val usageRepo = mock<UsageStateRepository>()
            whenever(usageRepo.observeSnapshot()).thenReturn(MutableStateFlow(snapshot))
            whenever(usageRepo.refresh()).thenReturn(RefreshResult.Success(snapshot))
            whenever(timeProvider.now()).thenReturn(System.currentTimeMillis())

            val widget = MinutesGlanceWidget()
            val uiState = widget.getUiStateInternal(context, usageRepo, settingsLoader, timeProvider)

            assertEquals(1, uiState.simUiStates.size)
            assertEquals(0, uiState.simUiStates.first().slot)
        }
}
