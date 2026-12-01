package com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.data.util.DataStoreRetryHelper
import com.github.djbigmuh.minutewatcher.core.domain.AppSettingsRepository
import com.github.djbigmuh.minutewatcher.core.domain.DataChangeNotifier
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageRepository
import com.github.djbigmuh.minutewatcher.core.model.AppSettings
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException

class CallTrackingSettingsHandlerTest {
    private val appSettingsRepository: AppSettingsRepository = mock()
    private val simUsageRepository: SimUsageRepository = mock()
    private val dataChangeNotifier: DataChangeNotifier = mock()
    private val retryHelper = DataStoreRetryHelper()

    private lateinit var handler: CallTrackingSettingsHandler

    @Before
    fun setup() {
        handler =
            CallTrackingSettingsHandler(
                appSettingsRepository = appSettingsRepository,
                simUsageRepository = simUsageRepository,
                dataChangeNotifier = dataChangeNotifier,
                retryHelper = retryHelper,
            )
    }

    @Test
    fun `isCallTrackingEnabled returns false when settings say false`() =
        runTest {
            whenever(appSettingsRepository.getAppSettings()).thenReturn(
                flowOf(AppSettings(callTrackingEnabled = false, isLoaded = true)),
            )

            val result = handler.isCallTrackingEnabled()

            assertFalse(result)
        }

    @Test
    fun `isCallTrackingEnabled throws IOException on timeout`() =
        runTest {
            // Mock timeout: flow that never emits
            whenever(appSettingsRepository.getAppSettings()).thenReturn(MutableSharedFlow())

            val result = runCatching { handler.isCallTrackingEnabled() }
            assertTrue(result.exceptionOrNull() is IOException)
        }

    @Test
    fun `writeCallDuration with notify and fallback increments inaccurate count and notifies data changed`() =
        runTest {
            whenever(simUsageRepository.incrementMinutesUsedForCall("id_1", 5, "1000|2000"))
                .thenReturn(true)

            handler.writeCallDuration(
                identity = "id_1",
                durationMinutes = 5,
                isFallbackUsed = true,
                notify = true,
                callSignature = "1000|2000",
            )

            verify(dataChangeNotifier, times(1)).notifyDataChanged()
            verify(appSettingsRepository, times(1)).recordInaccurateCallAttribution("1000|2000")
        }

    @Test
    fun `writeCallDuration retries fallback counter after usage was already committed`() =
        runTest {
            whenever(simUsageRepository.incrementMinutesUsedForCall("id_1", 5, "1000|2000"))
                .thenReturn(true, false)
            whenever(appSettingsRepository.recordInaccurateCallAttribution("1000|2000"))
                .thenAnswer { throw IOException("temporary settings failure") }
                .thenAnswer { Unit }

            val firstAttempt =
                runCatching {
                    handler.writeCallDuration(
                        identity = "id_1",
                        durationMinutes = 5,
                        isFallbackUsed = true,
                        notify = true,
                        callSignature = "1000|2000",
                    )
                }
            assertTrue(firstAttempt.exceptionOrNull() is IOException)

            handler.writeCallDuration(
                identity = "id_1",
                durationMinutes = 5,
                isFallbackUsed = true,
                notify = true,
                callSignature = "1000|2000",
            )

            verify(simUsageRepository, times(2)).incrementMinutesUsedForCall("id_1", 5, "1000|2000")
            verify(appSettingsRepository, times(2)).recordInaccurateCallAttribution("1000|2000")
            verify(dataChangeNotifier).notifyDataChanged()
            verify(appSettingsRepository, never()).updateAppSettings(any())
        }

    @Test
    fun `writeCallDuration without notify and without fallback does not notify or update settings`() =
        runTest {
            whenever(simUsageRepository.incrementMinutesUsedForCall("id_1", 5, "1000|2000"))
                .thenReturn(true)

            handler.writeCallDuration(
                identity = "id_1",
                durationMinutes = 5,
                isFallbackUsed = false,
                notify = false,
                callSignature = "1000|2000",
            )

            verify(dataChangeNotifier, never()).notifyDataChanged()
            verify(appSettingsRepository, never()).recordInaccurateCallAttribution(any())
            verify(appSettingsRepository, never()).updateAppSettings(any())
        }

    @Test
    fun `duplicate signature still notifies data observers`() =
        runTest {
            whenever(simUsageRepository.incrementMinutesUsedForCall("id_1", 5, "1000|2000"))
                .thenReturn(false)

            handler.writeCallDuration(
                identity = "id_1",
                durationMinutes = 5,
                isFallbackUsed = true,
                notify = true,
                callSignature = "1000|2000",
            )

            verify(dataChangeNotifier).notifyDataChanged()
            verify(appSettingsRepository).recordInaccurateCallAttribution("1000|2000")
            verify(appSettingsRepository, never()).updateAppSettings(any())
        }

age com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.data.util.DataStoreRetryHelper
import com.github.djbigmuh.minutewatcher.core.domain.AppSettingsRepository
import com.github.djbigmuh.minutewatcher.core.domain.DataChangeNotifier
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageRepository
import com.github.djbigmuh.minutewatcher.core.model.AppSettings
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException

class CallTrackingSettingsHandlerTest {
    private val appSettingsRepository: AppSettingsRepository = mock()
    private val simUsageRepository: SimUsageRepository = mock()
    private val dataChangeNotifier: DataChangeNotifier = mock()
    private val retryHelper = DataStoreRetryHelper()

    private lateinit var handler: CallTrackingSettingsHandler

    @Before
    fun setup() {
        handler =
            CallTrackingSettingsHandler(
                appSettingsRepository = appSettingsRepository,
                simUsageRepository = simUsageRepository,
                dataChangeNotifier = dataChangeNotifier,
                retryHelper = retryHelper,
            )
    }

    @Test
    fun `isCallTrackingEnabled returns false when settings say false`() =
        runTest {
            whenever(appSettingsRepository.getAppSettings()).thenReturn(
                flowOf(AppSettings(callTrackingEnabled = false, isLoaded = true)),
            )

            val result = handler.isCallTrackingEnabled()

            assertFalse(result)
        }

    @Test
    fun `isCallTrackingEnabled throws IOException on timeout`() =
        runTest {
            // Mock timeout: flow that never emits
            whenever(appSettingsRepository.getAppSettings()).thenReturn(MutableSharedFlow())

            val result = runCatching { handler.isCallTrackingEnabled() }
            assertTrue(result.exceptionOrNull() is IOException)
        }

    @Test
    fun `writeCallDuration with notify and fallback increments inaccurate count and notifies data changed`() =
        runTest {
            whenever(simUsageRepository.incrementMinutesUsedForCall("id_1", 5, "1000|2000"))
                .thenReturn(true)

            handler.writeCallDuration(
                identity = "id_1",
                durationMinutes = 5,
                isFallbackUsed = true,
                notify = true,
                callSignature = "1000|2000",
            )

            verify(dataChangeNotifier, times(1)).notifyDataChanged()
            verify(appSettingsRepository, times(1)).recordInaccurateCallAttribution("1000|2000")
        }

    @Test
    fun `writeCallDuration retries fallback counter after usage was already committed`() =
        runTest {
            whenever(simUsageRepository.incrementMinutesUsedForCall("id_1", 5, "1000|2000"))
                .thenReturn(true, false)
            whenever(appSettingsRepository.recordInaccurateCallAttribution("1000|2000"))
                .thenAnswer { throw IOException("temporary settings failure") }
                .thenAnswer { Unit }

            val firstAttempt =
                runCatching {
                    handler.writeCallDuration(
                        identity = "id_1",
                        durationMinutes = 5,
                        isFallbackUsed = true,
                        notify = true,
                        callSignature = "1000|2000",
                    )
                }
            assertTrue(firstAttempt.exceptionOrNull() is IOException)

            handler.writeCallDuration(
                identity = "id_1",
                durationMinutes = 5,
                isFallbackUsed = true,
                notify = true,
                callSignature = "1000|2000",
            )

            verify(simUsageRepository, times(2)).incrementMinutesUsedForCall("id_1", 5, "1000|2000")
            verify(appSettingsRepository, times(2)).recordInaccurateCallAttribution("1000|2000")
            verify(dataChangeNotifier).notifyDataChanged()
            verify(appSettingsRepository, never()).updateAppSettings(any())
        }

    @Test
    fun `writeCallDuration without notify and without fallback does not notify or update settings`() =
        runTest {
            whenever(simUsageRepository.incrementMinutesUsedForCall("id_1", 5, "1000|2000"))
                .thenReturn(true)

            handler.writeCallDuration(
                identity = "id_1",
                durationMinutes = 5,
                isFallbackUsed = false,
                notify = false,
                callSignature = "1000|2000",
            )

            verify(dataChangeNotifier, never()).notifyDataChanged()
            verify(appSettingsRepository, never()).recordInaccurateCallAttribution(any())
            verify(appSettingsRepository, never()).updateAppSettings(any())
        }

    @Test
    fun `duplicate signature still notifies data observers`() =
        runTest {
            whenever(simUsageRepository.incrementMinutesUsedForCall("id_1", 5, "1000|2000"))
                .thenReturn(false)

            handler.writeCallDuration(
                identity = "id_1",
                durationMinutes = 5,
                isFallbackUsed = true,
                notify = true,
                callSignature = "1000|2000",
            )

            verify(dataChangeNotifier).notifyDataChanged()
            verify(appSettingsRepository).recordInaccurateCallAttribution("1000|2000")
            verify(appSettingsRepository, never()).updateAppSettings(any())
        }

    @Test
    fun `duplicate signature retries notification after previous notifier failure`() =
        runTest {
            whenever(simUsageRepository.incrementMinutesUsedForCall("id_1", 5, "1000|2000"))
                .thenReturn(true, false)
            whenever(dataChangeNotifier.notifyDataChanged())
                .thenAnswer { throw IOException("temporary notifier failure") }
                .thenReturn(true)

            val firstAttempt =
                runCatching {
                    handler.writeCallDuration(
                        identity = "id_1",
                        durationMinutes = 5,
                        isFallbackUsed = false,
                        notify = true,
                        callSignature = "1000|2000",
                    )
                }
            assertTrue(firstAttempt.exceptionOrNull() is IOException)

            handler.writeCallDuration(
                identity = "id_1",
                durationMinutes = 5,
                isFallbackUsed = false,
                notify = true,
                callSignature = "1000|2000",
            )

            verify(simUsageRepository, times(2)).incrementMinutesUsedForCall("id_1", 5, "1000|2000")
            verify(dataChangeNotifier, times(2)).notifyDataChanged()
        }
}
