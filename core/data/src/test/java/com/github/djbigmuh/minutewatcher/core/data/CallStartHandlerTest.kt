package com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.common.util.TimeProvider
import com.github.djbigmuh.minutewatcher.core.common.util.initTestLogger
import com.github.djbigmuh.minutewatcher.core.data.util.DataStoreReadTimeoutException
import com.github.djbigmuh.minutewatcher.core.data.util.DataStoreRetryHelper
import com.github.djbigmuh.minutewatcher.core.data.util.DataStoreWriteTimeoutException
import com.github.djbigmuh.minutewatcher.core.domain.CallSessionRepository
import com.github.djbigmuh.minutewatcher.core.model.TrackingStatus
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException

class CallStartHandlerTest {
    private val callSessionRepository: CallSessionRepository = mock()
    private val timeProvider: TimeProvider = mock()
    private val attributionResolver: CallAttributionResolver = mock()
    private val sessionCleaner: CallSessionCleaner = mock()
    private val settingsHandler: CallTrackingSettingsHandler = mock()
    private val context: CallTrackingContext = mock()
    private val retryHelper = DataStoreRetryHelper()
    private val mutexHolder = CallMutexHolder()

    private lateinit var handler: CallStartHandler

    @Before
    fun setup() {
        initTestLogger()
        handler =
            CallStartHandler(
                callSessionRepository,
                timeProvider,
                retryHelper,
                attributionResolver,
                mutexHolder,
                sessionCleaner,
                settingsHandler,
            )
    }

    @Test
    fun `executeCallStart with stable SIM identity saves session with stableId`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(flowOf(0L))
            whenever(callSessionRepository.getElapsedRealtime(1)).thenReturn(flowOf(0L))
            whenever(callSessionRepository.getCallIdentity(1)).thenReturn(flowOf("id_1"))
            whenever(attributionResolver.resolveIdentity(1)).thenReturn("id_1")
            whenever(timeProvider.now()).thenReturn(1000L)
            whenever(timeProvider.elapsedRealtime()).thenReturn(5000L)
            whenever(timeProvider.uptimeMillis()).thenReturn(3000L)

            handler.executeCallStart(1, -1L, context)

            verify(callSessionRepository).saveCallSession(
                subId = eq(1),
                startTime = eq(1000L),
                elapsedRealtime = eq(5000L),
                uptime = eq(3000L),
                identity = eq("id_1"),
            )
        }

    @Test
    fun `executeCallStart with unstable SIM identity saves session with null identity`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(flowOf(0L))
            whenever(callSessionRepository.getElapsedRealtime(1)).thenReturn(flowOf(0L))
            whenever(callSessionRepository.getCallIdentity(1)).thenReturn(flowOf(null))
            whenever(attributionResolver.resolveIdentity(1)).thenReturn(null)
            whenever(timeProvider.now()).thenReturn(1000L)
            whenever(timeProvider.elapsedRealtime()).thenReturn(5000L)
            whenever(timeProvider.uptimeMillis()).thenReturn(3000L)

            handler.executeCallStart(1, -1L, context)

            verify(callSessionRepository).saveCallSession(
                subId = eq(1),
                startTime = eq(1000L),
                elapsedRealtime = eq(5000L),
                uptime = eq(3000L),
                identity = eq(null),
            )
        }

    @Test
    fun `executeCallStart cleans up session when call tracking disabled`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(false)

            handler.executeCallStart(1, -1L, context)

            verify(sessionCleaner).cleanupCounters(eq(1), eq(context))
        }

    @Test
    fun `executeCallStart refreshes status when targetSubId is unresolvable`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(-1)

            handler.executeCallStart(1, -1L, context)

            verify(context).refreshStatus(false)
        }

    @Test
    fun `executeCallStart handles non-timeout read failure`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(
                flow { throw IOException("Read error") },
            )

            val error = runCatching { handler.executeCallStart(1, -1L, context) }.exceptionOrNull()

            assertTrue(error is IOException)
            verify(context).updateStatus(
                eq(TrackingStatus.Error(TrackingStatus.ErrorType.DATABASE_ERROR, "Read error", code = null)),
                eq(false),
            )
            verify(sessionCleaner, org.mockito.kotlin.never()).cleanupCounters(eq(1), eq(context))
        }

    @Test
    fun `executeCallStart handles timeout read failure`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            val timeoutException = DataStoreReadTimeoutException("getCallStartTime")
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(
                flow { throw timeoutException },
            )

            val error = runCatching { handler.executeCallStart(1, -1L, context) }.exceptionOrNull()

            assertTrue(error is IOException)
            verify(context).updateStatus(
                eq(
                    TrackingStatus.Error(
                        TrackingStatus.ErrorType.DATABASE_ERROR,
                        timeoutException.message,
                        code = TrackingStatus.ErrorCode.TIMEOUT,
                    ),
                ),
                eq(false),
            )
            verify(sessionCleaner, org.mockito.kotlin.never()).cleanupCounters(eq(1), eq(context))
        }

    @Test
    fun `executeCallStart retries when active session elapsedRealtime read fails`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(flowOf(1000L))
            whenever(callSessionRepository.getElapsedRealtime(1)).thenReturn(
                flow { throw IOException("Read elapsedRealtime error") },
            )
            whenever(callSessionRepository.getCallIdentity(1)).thenReturn(flowOf("id_1"))
            whenever(attributionResolver.resolveIdentity(1)).thenReturn("id_1")

            val error = runCatching { handler.executeCallStart(1, -1L, context) }.exceptionOrNull()

            assertTrue(error is IOException)
            verify(context).updateStatus(
                eq(TrackingStatus.Error(TrackingStatus.ErrorType.DATABASE_ERROR, "Read elapsedRealtime error")),
                eq(false),
            )
            verify(sessionCleaner, org.mockito.kotlin.never()).cleanupCounters(eq(1), eq(context))
        }

    @Test
    fun `executeCallStart replaces session with missing elapsedRealtime`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(flowOf(1000L))
            whenever(callSessionRepository.getElapsedRealtime(1)).thenReturn(flowOf(0L))
            whenever(callSessionRepository.getCallIdentity(1)).thenReturn(flowOf("old_identity"))
            whenever(attributionResolver.resolveIdentity(1)).thenReturn("new_identity")
            whenever(timeProvider.now()).thenReturn(2000L)
            whenever(timeProvider.uptimeMillis()).thenReturn(1500L)

            handler.executeCallStart(1, 5000L, context)

            verify(sessionCleaner).cleanupCounters(eq(1), eq(context))
            verify(callSessionRepository).saveCallSession(
                subId = eq(1),
                startTime = eq(2000L),
                elapsedRealtime = eq(5000L),
                uptime = eq(1500L),
                identity = eq("new_identity"),
            )
            verify(attributionResolver).clearFailures(1)
        }

    @Test
    fun `executeCallStart replaces previous session for a newer OFFHOOK event`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(flowOf(1000L))
            whenever(callSessionRepository.getElapsedRealtime(1)).thenReturn(flowOf(3000L))
            whenever(callSessionRepository.getCallIdentity(1)).thenReturn(flowOf("old_identity"))
            whenever(attributionResolver.resolveIdentity(1)).thenReturn("new_identity")
            whenever(timeProvider.now()).thenReturn(2000L)
            whenever(timeProvider.uptimeMillis()).thenReturn(1500L)

            handler.executeCallStart(1, 5000L, context)

            verify(sessionCleaner).cleanupCounters(eq(1), eq(context))
            verify(callSessionRepository).saveCallSession(
                subId = eq(1),
                startTime = eq(2000L),
                elapsedRealtime = eq(5000L),
                uptime = eq(1500L),
                identity = eq("new_identity"),
            )
        }

    @Test
    fun `executeCallStart ignores retry of same OFFHOOK event`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(flowOf(1000L))
            whenever(callSessionRepository.getElapsedRealtime(1)).thenReturn(flowOf(5000L))
            whenever(callSessionRepository.getCallIdentity(1)).thenReturn(flowOf("id_1"))
            whenever(attributionResolver.resolveIdentity(1)).thenReturn("id_1")

            handler.executeCallStart(1, 5000L, context)

            verify(sessionCleaner, org.mockito.kotlin.never()).cleanupCounters(eq(1), eq(context))
            verify(callSessionRepository, org.mockito.kotlin.never()).saveCallSession(
                subId = eq(1),
                startTime = any(),
                elapsedRealtime = any(),
                uptime = any(),
                identity = any(),
            )
        }

    @Test
    fun `executeCallStart replaces session with non-positive wall-clock start`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(flowOf(-1L))
            whenever(callSessionRepository.getElapsedRealtime(1)).thenReturn(flowOf(3000L))
            whenever(callSessionRepository.getCallIdentity(1)).thenReturn(flowOf("old_identity"))
            whenever(attributionResolver.resolveIdentity(1)).thenReturn("new_identity")
            whenever(timeProvider.now()).thenReturn(2000L)
            whenever(timeProvider.uptimeMillis()).thenReturn(1500L)

            handler.executeCallStart(1, 5000L, context)

            verify(callSessionRepository).saveCallSession(
                subId = eq(1),
                startTime = eq(2000L),
                elapsedRealtime = eq(5000L),
                uptime = eq(1500L),
                identity = eq("new_identity"),
            )
        }

    @Test
    fun `executeCallStart handles write timeout failure setting TIMEOUT error code`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(flowOf(0L))
            whenever(callSessionRepository.getElapsedRealtime(1)).thenReturn(flowOf(0L))
            whenever(callSessionRepository.getCallIdentity(1)).thenReturn(flowOf("id_1"))
            whenever(attributionResolver.resolveIdentity(1)).thenReturn("id_1")
            whenever(timeProvider.now()).thenReturn(1000L)
            whenever(timeProvider.elapsedRealtime()).thenReturn(5000L)
            whenever(timeProvider.uptimeMillis()).thenReturn(3000L)

            val timeoutException = DataStoreWriteTimeoutException("saveCallSession")
            whenever(
                callSessionRepository.saveCallSession(
                    subId = eq(1),
                    startTime = eq(1000L),
                    elapsedRealtime = eq(5000L),
                    uptime = eq(3000L),
                    identity = eq("id_1"),
                ),
            ).thenAnswer { throw timeoutException }

            runCatching {
                handler.executeCallStart(1, -1L, context)
            }

            verify(context).updateStatus(
                eq(
                    TrackingStatus.Error(
                        TrackingStatus.ErrorType.DATABASE_ERROR,
                        timeoutException.message,
                        code = TrackingStatus.ErrorCode.TIMEOUT,
                    ),
                ),
                eq(false),
            )
        }

    @Test
    fun `successful new session clears previous attribution failures`() =
        runTest {
            whenever(context.checkPermissions()).thenReturn(true)
            whenever(attributionResolver.resolveTargetSubId(1)).thenReturn(1)
            whenever(settingsHandler.isCallTrackingEnabled()).thenReturn(true)
            whenever(callSessionRepository.getCallStartTime(1)).thenReturn(flowOf(0L))
            whenever(callSessionRepository.getElapsedRealtime(1)).thenReturn(flowOf(0L))
            whenever(callSessionRepository.getCallIdentity(1)).thenReturn(flowOf(null))
            whenever(attributionResolver.resolveIdentity(1)).thenReturn("id_1")
            whenever(timeProvider.now()).thenReturn(1000L)
            whenever(timeProvider.elapsedRealtime()).thenReturn(5000L)
            whenever(timeProvider.uptimeMillis()).thenReturn(3000L)

            handler.executeCallStart(1, -1L, context)

            verify(callSessionRepository).saveCallSession(
                subId = eq(1),
                startTime = eq(1000L),
                elapsedRealtime = eq(5000L),
                uptime = eq(3000L),
                identity = eq("id_1"),
            )
            verify(attributionResolver).clearFailures(1)
        }
}
