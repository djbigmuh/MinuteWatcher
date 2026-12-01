package com.github.djbigmuh.minutewatcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.github.djbigmuh.minutewatcher.core.common.di.AppDataStore
import com.github.djbigmuh.minutewatcher.core.common.di.SimDataStore
import com.github.djbigmuh.minutewatcher.core.common.testing.MainDispatcherRule
import com.github.djbigmuh.minutewatcher.core.data.WorkScheduler
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Tests verify that goAsync() contract is respected:
 * - finish() is called exactly once
 * - finish() is called even if work throws exception
 * - finish() is called after all async work completes
 *
 * This is strict Android lifecycle compliance, not optional.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@OptIn(ExperimentalCoroutinesApi::class)
class BootReceiverTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var context: Context
    private lateinit var workManager: WorkManager

    @Before
    fun setup() {
        hiltRule.inject()
        context = ApplicationProvider.getApplicationContext()

        val lifecycle = ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        // Use a configuration that doesn't fail on missing Hilt worker factory
        val config =
            Configuration
                .Builder()
                .setMinimumLoggingLevel(Log.DEBUG)
                .setWorkerFactory(
                    object : WorkerFactory() {
                        override fun createWorker(
                            appContext: Context,
                            workerClassName: String,
                            workerParameters: WorkerParameters,
                        ): ListenableWorker? = null // Let it use default or fail gracefully
                    },
                ).build()

        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        workManager = WorkManager.getInstance(context)
    }

    @Test
    fun `onReceive enqueues work`() =
        runTest {
            val mockPendingResult = mock(BroadcastReceiver.PendingResult::class.java)
            val receiver =
                object : BootReceiver() {
                    override fun acquirePendingResult() = mockPendingResult

                    override fun asyncDispatcher(): CoroutineDispatcher = mainDispatcherRule.testDispatcher
                }

            val intent = Intent(Intent.ACTION_BOOT_COMPLETED)

            receiver.onReceive(context, intent)

            // Wait for coroutines to finish
            advanceUntilIdle()
            ShadowLooper.idleMainLooper()

            val workInfos =
                workManager
                    .getWorkInfosForUniqueWork("INITIAL_SETUP")
                    .get(1, TimeUnit.SECONDS)

            assertTrue("Work INITIAL_SETUP should be enqueued", workInfos.isNotEmpty())
            verify(mockPendingResult, org.mockito.Mockito.times(1)).finish()
        }

    @Test
    fun `onReceive calls pendingResult finish after work completes`() =
        runTest {
            val mockPendingResult = mock(BroadcastReceiver.PendingResult::class.java)
            val receiver =
                object : BootReceiver() {
                    override fun acquirePendingResult() = mockPendingResult

                    override fun asyncDispatcher(): CoroutineDispatcher = mainDispatcherRule.testDispatcher
                }

            val intent = Intent(Intent.ACTION_BOOT_COMPLETED)

            receiver.onReceive(context, intent)

            advanceUntilIdle()
            ShadowLooper.idleMainLooper()

            verify(mockPendingResult, org.mockito.Mockito.times(1)).finish()
        }

    @Test
    fun `onReceive calls pendingResult finish even on exception`() =
        runTest {
            val mockPendingResult = mock(BroadcastReceiver.PendingResult::class.java)
            val receiver =
                object : BootReceiver() {
                    override fun acquirePendingResult() = mockPendingResult

                    override fun asyncDispatcher(): CoroutineDispatcher = mainDispatcherRule.testDispatcher
                }

            // Use real context but mock workScheduler to throw
            receiver.workScheduler = mock(WorkScheduler::class.java)
            whenever(receiver.workScheduler.scheduleInitialSetup(anyBoolean(), anyBoolean(), anyBoolean()))
                .thenThrow(RuntimeException("Intentional failure"))

            val intent = Intent(Intent.ACTION_BOOT_COMPLETED)

            receiver.onReceive(context, intent)

            advanceUntilIdle()
            ShadowLooper.idleMainLooper()

            verify(mockPendingResult, org.mockito.Mockito.times(1)).finish()
        }

    @Test
    fun `DataStore instances provided by DI are singletons`() {
        val entryPoint =
            dagger.hilt.android.EntryPointAccessors.fromApplication(
                context,
                DataStoreEntryPoint::class.java,
            )
        val appDs1 = entryPoint.appDataStore()
        val appDs2 = entryPoint.appDataStore()
        org.junit.Assert.assertSame(appDs1, appDs2)

        val simDs1 = entryPoint.simDataStore()
        val simDs2 = entryPoint.simDataStore()
        org.junit.Assert.assertSame(simDs1, simDs2)
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface DataStoreEntryPoint {
    @AppDataStore
    fun appDataStore(): DataStore<Preferences>

    @SimDataStore
    fun simDataStore(): DataStore<Preferences>
}
