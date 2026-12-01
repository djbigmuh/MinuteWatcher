package com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.common.util.FixedTimeProvider
import com.github.djbigmuh.minutewatcher.core.common.util.initTestLogger
import com.github.djbigmuh.minutewatcher.core.domain.DataChangeNotifier
import com.github.djbigmuh.minutewatcher.core.domain.SimIdentityRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageResetRepository
import com.github.djbigmuh.minutewatcher.core.model.ActiveSimInfo
import com.github.djbigmuh.minutewatcher.core.model.IdentitySource
import com.github.djbigmuh.minutewatcher.core.model.SimIdentity
import com.github.djbigmuh.minutewatcher.core.model.SimUsage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ResetManagerCancellationTest {
    private val simIdentityRepository: SimIdentityRepository = mock()
    private val simUsageRepository: SimUsageRepository = mock()
    private val simUsageResetRepository: SimUsageResetRepository = mock()
    private val trafficTracker: TrafficTracker = mock()
    private val dataChangeNotifier: DataChangeNotifier = mock()
    private val timeProvider = FixedTimeProvider()

    private lateinit var resetManager: ResetManager
    private val testDispatcher = StandardTestDispatcher()

    companion object {
        private const val TEST_IDENTITY = "sim_1"
    }

    @Before
    fun setup() {
        initTestLogger()
        resetManager =
            ResetManager(
                simIdentityRepository,
                simUsageRepository,
                simUsageResetRepository,
                trafficTracker,
                dataChangeNotifier,
                timeProvider,
            )
    }

    @Test
    fun `performAutoReset cancellation updates cooldown and preserves state consistency`() =
        runTest(testDispatcher) {
            val identity = TEST_IDENTITY
            val simInfo = createSimInfo()
            val usage = createSimUsage()

            whenever(simIdentityRepository.observeActiveSims()).thenReturn(flowOf(listOf(simInfo)))

            val reachedCheck = CompletableDeferred<Unit>()
            var usageFetchCount = 0
            whenever(simUsageRepository.getSimUsage(identity)).thenAnswer {
                usageFetchCount++
                if (usageFetchCount == 1) {
                    flow {
                        reachedCheck.complete(Unit)
                        awaitCancellation()
                    }
                } else {
                    flowOf(usage)
                }
            }

            // 1. Suspend the first usage fetch, then cancel while the check is in progress.
            val job =
                launch {
                    resetManager.performAutoReset(false)
                }

            withTimeoutOrNull(30.seconds) { reachedCheck.await() }
                ?: throw AssertionError("Timed out waiting for reachedCheck")
            runCurrent()
            job.cancelAndJoin()

            assertEquals("Should have fetched usage once", 1, usageFetchCount)

            // 2. An immediate retry must be skipped because cancellation preserves cooldown.
            resetManager.performAutoReset(false)
            runCurrent()
            assertEquals("Should NOT have fetched usage again due to cooldown", 1, usageFetchCount)

            // 3. After cooldown expires, the next check should fetch usage again.
            timeProvider.advance(46 * 60 * 1000) // 46 minutes

            resetManager.performAutoReset(false)
            runCurrent()
            assertEquals("Should have fetched usage again after cooldown", 2, usageFetchCount)
        }

    @Test
    fun `performAutoReset timeout clears cooldown so failed check can retry immediately`() =
        runTest(testDispatcher) {
            val identity = TEST_IDENTITY
            val simInfo = createSimInfo()
            val usage = createSimUsage()

            whenever(simIdentityRepository.observeActiveSims()).thenReturn(flowOf(listOf(simInfo)))

            val reachedCheck = CompletableDeferred<Unit>()
            var usageFetchCount = 0
            whenever(simUsageRepository.getSimUsage(identity)).thenAnswer {
                usageFetchCount++
                if (usageFetchCount == 1) {
                    flow {
                        reachedCheck.complete(Unit)
                        awaitCancellation()
                    }
                } else {
                    flowOf(usage)
                }
            }

            val job =
                launch {
                    resetManager.performAutoReset(false)
                }

            withTimeoutOrNull(30.seconds) { reachedCheck.await() }
                ?: throw AssertionError("Timed out waiting for reachedCheck")
            runCurrent()

            // The coordinator's 30-second timeout is an incomplete check, not caller cancellation.
            advanceTimeBy(31.seconds)
            runCurrent()
            job.join()

            assertEquals("Timed-out check should fetch usage once", 1, usageFetchCount)

            // The timeout must release the cooldown, allowing an immediate retry.
            resetManager.performAutoReset(false)
            runCurrent()
            assertEquals("Should retry usage fetch immediately after timeout", 2, usageFetchCount)
        }

    private fun createSimInfo() =
        ActiveSimInfo(
            identity = SimIdentity(TEST_IDENTITY, 1, 0, IdentitySource.ICCID, true),
            subscriptionId = 1,
            slotIndex = 0,
            iccId = TEST_IDENTITY,
            displayName = "SIM",
            carrierName = "Carrier",
            isDefaultData = true,
            isDefaultVoice = true,
        )

    private fun createSimUsage() =
        SimUsage(
            identity = TEST_IDENTITY,
            slotIndex = 0,
            subscriptionId = 1,
            operator = "MTS",
            minutesUsed = 0,
            minutesLimit = 100,
            trafficUsedMb = 0f,
            trafficLimitMb = 1000,
            manualAdjustment = 0,
            trafficAdjustmentGb = 0f,
            autoReset = true,
            autoResetDay = 1,
            lastResetDate = 0L,
        )
}
