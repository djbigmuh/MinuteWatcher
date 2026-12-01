package com.github.djbigmuh.minutewatcher.controller

import androidx.work.Operation
import com.github.djbigmuh.minutewatcher.core.common.util.PermissionManager
import com.github.djbigmuh.minutewatcher.core.common.util.initTestLogger
import com.github.djbigmuh.minutewatcher.core.data.WorkScheduler
import com.github.djbigmuh.minutewatcher.core.model.AppSettings
import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class MainPermissionControllerTest {
    private val permissionManager: PermissionManager = mock()
    private val workScheduler: WorkScheduler = mock()
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var controller: MainPermissionController

    private val appSettingsFlow = MutableStateFlow(AppSettings(isLoaded = false))
    private val isInitialSetupCompletedFlow = MutableStateFlow(false)

    @Before
    fun setup() {
        initTestLogger()
        controller = MainPermissionController(permissionManager, workScheduler, testDispatcher)
        whenever(permissionManager.hasPhoneStatePermission()).thenReturn(false)

        val enqueueOperation: Operation = mock()
        val enqueueFuture =
            SettableFuture.create<Operation.State.SUCCESS>().apply {
                set(Operation.SUCCESS)
            }
        whenever(enqueueOperation.result).thenReturn(enqueueFuture)
        whenever(workScheduler.scheduleInitialSetup(any(), any(), any())).thenReturn(enqueueOperation)
    }

    @Test
    fun `checkPermissionsAndInit waits for isLoaded before requesting phone permission`() =
        runTest(testDispatcher) {
            var phoneRequested = false

            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = isInitialSetupCompletedFlow,
                appSettingsLoaded = appSettingsFlow,
                lastPermissionState = -1,
                onShowUsageAccessDialog = {},
                onRequestPhonePermission = { phoneRequested = true },
                onCheckNotifications = {},
            )

            runCurrent()
            assertFalse("Should not request until loaded", phoneRequested)

            // Load settings
            appSettingsFlow.value = AppSettings(isLoaded = true, wasPhonePermissionRequestedBefore = false)
            runCurrent()

            assertTrue("Should request phone permission when loaded and not requested before", phoneRequested)
        }

    @Test
    fun `checkPermissionsAndInit schedules setup if phone permission already granted`() =
        runTest(testDispatcher) {
            whenever(permissionManager.hasPhoneStatePermission()).thenReturn(true)
            whenever(permissionManager.hasUsageStatsPermission()).thenReturn(true)

            var notificationAutoRequest = true
            appSettingsFlow.value = AppSettings(isLoaded = true)

            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = isInitialSetupCompletedFlow,
                appSettingsLoaded = appSettingsFlow,
                lastPermissionState = -1,
                onShowUsageAccessDialog = {},
                onRequestPhonePermission = {},
                onCheckNotifications = { notificationAutoRequest = it },
            )

            advanceUntilIdle()
            verify(workScheduler).scheduleInitialSetup(any(), any(), any())
            assertFalse("Startup must not automatically request notification permission", notificationAutoRequest)
        }

    @Test
    fun `checkPermissionsAndInit retries setup after phone permission is granted`() =
        runTest(testDispatcher) {
            whenever(permissionManager.hasPhoneStatePermission()).thenReturn(true)
            whenever(permissionManager.hasUsageStatsPermission()).thenReturn(true)
            appSettingsFlow.value = AppSettings(isLoaded = true)
            isInitialSetupCompletedFlow.value = true

            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = isInitialSetupCompletedFlow,
                appSettingsLoaded = appSettingsFlow,
                // Phone-state permission was denied during the previous setup run.
                lastPermissionState = 0,
                onShowUsageAccessDialog = {},
                onRequestPhonePermission = {},
                onCheckNotifications = {},
            )

            advanceUntilIdle()

            verify(workScheduler).scheduleInitialSetup(eq(false), eq(false), eq(false))
        }

    @Test
    fun `checkPermissionsAndInit handles asynchronous setup enqueue failure`() =
        runTest(testDispatcher) {
            whenever(permissionManager.hasPhoneStatePermission()).thenReturn(true)
            whenever(permissionManager.hasUsageStatsPermission()).thenReturn(true)
            appSettingsFlow.value = AppSettings(isLoaded = true)

            val failedFuture =
                SettableFuture.create<Operation.State.SUCCESS>().apply {
                    setException(IllegalStateException("WorkManager database failure"))
                }
            val failedOperation: Operation = mock()
            whenever(failedOperation.result).thenReturn(failedFuture)
            whenever(workScheduler.scheduleInitialSetup(any(), any(), any())).thenReturn(failedOperation)

            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = isInitialSetupCompletedFlow,
                appSettingsLoaded = appSettingsFlow,
                lastPermissionState = -1,
                onShowUsageAccessDialog = {},
                onRequestPhonePermission = {},
                onCheckNotifications = {},
            )

            advanceUntilIdle()
            verify(workScheduler).scheduleInitialSetup(any(), any(), any())
        }

    @Test
    fun `checkPermissionsAndInit handles appSettings timeout`() =
        runTest(testDispatcher) {
            var phoneRequested = false
            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = isInitialSetupCompletedFlow,
                appSettingsLoaded = MutableStateFlow(AppSettings(isLoaded = false)),
                lastPermissionState = 0,
                onShowUsageAccessDialog = {},
                onRequestPhonePermission = { phoneRequested = true },
                onCheckNotifications = {},
            )

            // Wait for LONG_TIMEOUT_MS
            advanceTimeBy(Constants.Flow.LONG_TIMEOUT_MS.milliseconds + 100.milliseconds)
            runCurrent()

            assertFalse("Phone permission should not be requested on timeout", phoneRequested)
        }

    @Test
    fun `checkPermissionsAndInit handles initialSetupCompleted timeout`() =
        runTest(testDispatcher) {
            whenever(permissionManager.hasPhoneStatePermission()).thenReturn(true)
            whenever(permissionManager.hasUsageStatsPermission()).thenReturn(true)
            appSettingsFlow.value = AppSettings(isLoaded = true)

            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = flow { awaitCancellation() },
                appSettingsLoaded = appSettingsFlow,
                lastPermissionState = 0,
                onShowUsageAccessDialog = {},
                onRequestPhonePermission = {},
                onCheckNotifications = {},
            )

            advanceTimeBy(Constants.Flow.LONG_TIMEOUT_MS.milliseconds + 100.milliseconds)
            advanceUntilIdle()

            // Should schedule setup because check timed out (null result)
            verify(workScheduler).scheduleInitialSetup(eq(false), eq(false), eq(false))
        }

    @Test
    fun `checkPermissionsAndInit shows usage access dialog when phone granted, usage not granted`() =
        runTest(testDispatcher) {
            whenever(permissionManager.hasPhoneStatePermission()).thenReturn(true)
            whenever(permissionManager.hasUsageStatsPermission()).thenReturn(false)
            appSettingsFlow.value = AppSettings(isLoaded = true, usageAccessDialogShown = false)

            var showDialog = false
            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = isInitialSetupCompletedFlow,
                appSettingsLoaded = appSettingsFlow,
                lastPermissionState = -1,
                onShowUsageAccessDialog = { showDialog = it },
                onRequestPhonePermission = {},
                onCheckNotifications = {},
            )

            runCurrent()
            assertTrue("Usage access dialog should be shown", showDialog)
        }

    @Test
    fun `checkPermissionsAndInit does not show usage access dialog when already shown`() =
        runTest(testDispatcher) {
            whenever(permissionManager.hasPhoneStatePermission()).thenReturn(true)
            whenever(permissionManager.hasUsageStatsPermission()).thenReturn(false)
            appSettingsFlow.value = AppSettings(isLoaded = true, usageAccessDialogShown = true)

            var showDialog = false
            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = isInitialSetupCompletedFlow,
                appSettingsLoaded = appSettingsFlow,
                lastPermissionState = -1,
                onShowUsageAccessDialog = { showDialog = it },
                onRequestPhonePermission = {},
                onCheckNotifications = {},
            )

            runCurrent()
            assertFalse("Usage access dialog should not be shown when already shown", showDialog)
        }

    @Test
    fun `checkPermissionsAndInit does not show usage access dialog on timeout`() =
        runTest(testDispatcher) {
            whenever(permissionManager.hasPhoneStatePermission()).thenReturn(true)
            whenever(permissionManager.hasUsageStatsPermission()).thenReturn(false)
            appSettingsFlow.value = AppSettings(isLoaded = false)

            var showDialog = false
            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = isInitialSetupCompletedFlow,
                appSettingsLoaded = appSettingsFlow,
                lastPermissionState = -1,
                onShowUsageAccessDialog = { showDialog = it },
                onRequestPhonePermission = {},
                onCheckNotifications = {},
            )

            advanceTimeBy(Constants.Flow.LONG_TIMEOUT_MS.milliseconds + 100.milliseconds)
            runCurrent()
            assertFalse("Usage access dialog should not be shown on timeout", showDialog)
        }

    @Test
    fun `checkPermissionsAndInit cancels previous job when new job is launched`() =
        runTest(testDispatcher) {
            val flow1 = MutableStateFlow(AppSettings(isLoaded = false))
            val flow2 = MutableStateFlow(AppSettings(isLoaded = false))

            var requested1 = false
            var requested2 = false

            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = isInitialSetupCompletedFlow,
                appSettingsLoaded = flow1,
                lastPermissionState = -1,
                onShowUsageAccessDialog = {},
                onRequestPhonePermission = { requested1 = true },
                onCheckNotifications = {},
            )

            controller.checkPermissionsAndInit(
                scope = this,
                isInitialSetupCompleted = isInitialSetupCompletedFlow,
                appSettingsLoaded = flow2,
                lastPermissionState = -1,
                onShowUsageAccessDialog = {},
                onRequestPhonePermission = { requested2 = true },
                onCheckNotifications = {},
            )

            // Emit on flow1, should be ignored because job was canceled
            flow1.value = AppSettings(isLoaded = true, wasPhonePermissionRequestedBefore = false)
            runCurrent()
            assertFalse(requested1)

            // Emit on flow2, should trigger request2
            flow2.value = AppSettings(isLoaded = true, wasPhonePermissionRequestedBefore = false)
            runCurrent()
            assertTrue(requested2)
        }

    @Test
    fun `checkNotifications requests permission when not granted and settings loaded`() =
        runTest(testDispatcher) {
            whenever(permissionManager.hasNotificationPermission()).thenReturn(false)
            var notificationRequested = false

            controller.checkNotifications(
                scope = this,
                appSettingsLoaded =
                    MutableStateFlow(
                        AppSettings(isLoaded = true, notificationPermissionRequested = false),
                    ),
                autoRequest = true,
                onRequest = { notificationRequested = true },
            )

            runCurrent()
            assertTrue(notificationRequested)
        }
}
