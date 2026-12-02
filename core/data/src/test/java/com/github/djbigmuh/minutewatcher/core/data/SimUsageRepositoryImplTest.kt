package com.github.djbigmuh.minutewatcher.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.github.djbigmuh.minutewatcher.core.common.testing.InMemoryPreferencesDataStore
import com.github.djbigmuh.minutewatcher.core.common.testing.MainDispatcherRule
import com.github.djbigmuh.minutewatcher.core.common.util.FixedTimeProvider
import com.github.djbigmuh.minutewatcher.core.common.util.initTestLogger
import com.github.djbigmuh.minutewatcher.core.data.di.DataStoreKeys
import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.github.djbigmuh.minutewatcher.core.model.util.BillingPeriodCalculator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SimUsageRepositoryImplTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var repository: SimUsageRepositoryImpl
    private val timeProvider = FixedTimeProvider(currentTime = 1704067200000L)

    @Before
    fun setup() {
        initTestLogger()
        dataStore = InMemoryPreferencesDataStore()

        repository =
            SimUsageRepositoryImpl(
                dataStore = dataStore,
                timeProvider = timeProvider,
                mapper = SimUsageMapper(),
                resetLogic = SimUsageResetLogic(),
            )
    }

    @Test
    fun `adjustMinutesRemaining atomically preserves traffic usage and adjustment`() =
        runTest {
            val identity = "adjust_minutes"
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.monthlyLimitKey(identity)] = 500
                prefs[DataStoreKeys.minutesUsedKey(identity)] = 100
                prefs[DataStoreKeys.manualAdjustmentKey(identity)] = 100
                prefs[DataStoreKeys.trafficUsedKey(identity)] = 2048f
                prefs[DataStoreKeys.trafficAdjustmentKey(identity)] = 2f
            }

            repository.adjustMinutesRemaining(identity, 550)

            val usage = repository.getSimUsage(identity).first()
            assertEquals(100, usage.minutesUsed)
            assertEquals(150, usage.manualAdjustment)
            assertEquals(2048f, usage.trafficUsedMb, 0f)
            assertEquals(2f, usage.trafficAdjustmentGb, 0f)
        }

    @Test
    fun `adjustMinutesRemaining recalculates adjustment-only balance`() =
        runTest {
            val identity = "minutes_rollover"
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.minutesUsedKey(identity)] = 20
                prefs[DataStoreKeys.manualAdjustmentKey(identity)] = 100
            }

            repository.adjustMinutesRemaining(identity, 50)

            val usage = repository.getSimUsage(identity).first()
            assertEquals(20, usage.minutesUsed)
            assertEquals(70, usage.manualAdjustment)
        }

    @Test
    fun `adjustTrafficRemaining atomically preserves minutes usage and adjustment`() =
        runTest {
            val identity = "adjust_traffic"
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.trafficLimitKey(identity)] = 10240
                prefs[DataStoreKeys.trafficUsedKey(identity)] = 2048f
                prefs[DataStoreKeys.trafficAdjustmentKey(identity)] = 5f
                prefs[DataStoreKeys.minutesUsedKey(identity)] = 12
                prefs[DataStoreKeys.manualAdjustmentKey(identity)] = 35
            }

            repository.adjustTrafficRemaining(identity, 12f)

            val usage = repository.getSimUsage(identity).first()
            assertEquals(2048f, usage.trafficUsedMb, 0f)
            assertEquals(4f, usage.trafficAdjustmentGb, 0f)
            assertEquals(12, usage.minutesUsed)
            assertEquals(35, usage.manualAdjustment)
        }

    @Test
    fun `adjustTrafficRemaining recalculates adjustment-only balance`() =
        runTest {
            val identity = "traffic_rollover"
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.trafficUsedKey(identity)] = 2048f
                prefs[DataStoreKeys.trafficAdjustmentKey(identity)] = 5f
                prefs[DataStoreKeys.manualAdjustmentKey(identity)] = 35
            }

            repository.adjustTrafficRemaining(identity, 2f)

            val usage = repository.getSimUsage(identity).first()
            assertEquals(2048f, usage.trafficUsedMb, 0f)
            assertEquals(4f, usage.trafficAdjustmentGb, 0f)
            assertEquals(35, usage.manualAdjustment)
        }

    @Test
    fun `adjustMinutesRemaining clamps negative and excessive balances`() =
        runTest {
            val identity = "minutes_clamp"
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.monthlyLimitKey(identity)] = 100
                prefs[DataStoreKeys.minutesUsedKey(identity)] = 0
            }

            repository.adjustMinutesRemaining(identity, -50)
            var usage = repository.getSimUsage(identity).first()
            assertEquals(100, usage.minutesUsed)
            assertEquals(0, usage.manualAdjustment)

            repository.adjustMinutesRemaining(identity, Constants.MAX_MINUTES_LIMIT + 1000)
            usage = repository.getSimUsage(identity).first()
            assertEquals(100, usage.minutesUsed)
            assertEquals(Constants.MAX_MINUTES_LIMIT - 100, usage.manualAdjustment)
        }

    @Test
    fun `adjustTrafficRemaining clamps negative balance`() =
        runTest {
            val identity = "traffic_clamp"
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.trafficLimitKey(identity)] = 10240
            }

            repository.adjustTrafficRemaining(identity, -1f)

            val usage = repository.getSimUsage(identity).first()
            assertEquals(10240f, usage.trafficUsedMb, 0f)
            assertEquals(0f, usage.trafficAdjustmentGb, 0f)
        }

    @Test
    fun `incrementMinutesUsedForCall is idempotent based on signature`() =
        runTest {
            val identity = "test_sim"
            val signature = "1000|5000"

            // 1. First call - should increment
            val firstResult = repository.incrementMinutesUsedForCall(identity, 10, signature)
            assertTrue("First call should succeed", firstResult)

            val usageAfterFirst = repository.getSimUsage(identity).first()
            assertEquals(10, usageAfterFirst.minutesUsed)

            // 2. Second call with SAME signature - should NOT increment
            val secondResult = repository.incrementMinutesUsedForCall(identity, 10, signature)
            assertFalse("Second call with same signature should be ignored", secondResult)

            val usageAfterSecond = repository.getSimUsage(identity).first()
            assertEquals(10, usageAfterSecond.minutesUsed) // Still 10

            // 3. Third call with DIFFERENT signature - should increment
            val thirdResult = repository.incrementMinutesUsedForCall(identity, 5, "1001|5000")
            assertTrue("Third call with different signature should succeed", thirdResult)

            val usageAfterThird = repository.getSimUsage(identity).first()
            assertEquals(15, usageAfterThird.minutesUsed) // 10 + 5 = 15
        }

    @Test
    fun `incrementMinutesUsedForCall clamps large deltas without integer overflow`() =
        runTest {
            val identity = "test_sim"

            val result = repository.incrementMinutesUsedForCall(identity, Int.MAX_VALUE, "large-call")

            assertTrue(result)
            val usage = repository.getSimUsage(identity).first()
            assertEquals(Constants.MAX_MINUTES_LIMIT, usage.minutesUsed)
        }

    @Test
    fun `legacy numeric call marker is removed after successful call recording`() =
        runTest {
            val identity = "test_sim"
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.lastCountedCallMarkerKey(identity)] = 9999L
            }

            val result = repository.incrementMinutesUsedForCall(identity, 10, "1000|5000")
            assertTrue(result)

            val prefs = dataStore.data.first()
            assertNull(prefs[DataStoreKeys.lastCountedCallMarkerKey(identity)])
            assertEquals("1000|5000", prefs[DataStoreKeys.lastCountedCallSignatureKey(identity)])
        }

    @Test
    fun `pre existing legacy numeric marker does not affect call recording with new string signature`() =
        runTest {
            val identity = "test_sim"
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.lastCountedCallMarkerKey(identity)] = 5000L
            }

            val result = repository.incrementMinutesUsedForCall(identity, 10, "1000|5000")
            assertTrue("Call with new string signature should succeed despite legacy marker", result)

            val usage = repository.getSimUsage(identity).first()
            assertEquals(10, usage.minutesUsed)
        }

    @Test
    fun `incrementMinutesUsedForCall returns false for blank identity without writing to storage`() =
        runTest {
            val emptyResult = repository.incrementMinutesUsedForCall("", 10, "1000|5000")
            assertFalse("Empty identity should return false", emptyResult)

            val blankResult = repository.incrementMinutesUsedForCall("   ", 10, "1000|5000")
            assertFalse("Blank identity should return false", blankResult)

            val repeatResult = repository.incrementMinutesUsedForCall("   ", 10, "1000|5000")
            assertFalse("Repeated call with blank identity should return false", repeatResult)

            val prefs = dataStore.data.first()
            assertTrue("Storage should contain no keys for blank identity", prefs.asMap().isEmpty())
        }

    @Test
    fun `resetSimUsageIfDue returns false when nowMillis is less than MIN_VALID_TIMESTAMP`() =
        runTest {
            val identity = "test_sim"
            val invalidNow = 1000000L // Below MIN_VALID_TIMESTAMP (1577836800000L)
            repository.updateSimStats(identity, minutesUsed = 50, trafficUsedMb = 0f, manualAdjustment = 0)

            val result = repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = invalidNow)

            assertFalse("Should return false for un-synchronized device timestamp", result)
            val usage = repository.getSimUsage(identity).first()
            assertEquals("Last reset date should remain unset", Constants.Data.EMPTY_TIMESTAMP, usage.lastResetDate)
        }

    @Test
    fun `resetSimUsageIfDue initializes window when date is missing`() =
        runTest {
            val identity = "test_sim"
            val now = 1704067200000L
            repository.updateSimStats(identity, minutesUsed = 50, trafficUsedMb = 0f, manualAdjustment = 0)
            repository.setLastTotalBytes(identity, 4321L, Constants.Data.EMPTY_TIMESTAMP)

            // First call - should NOT reset but initialize date
            val result = repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = now)

            assertFalse("Should not reset on first initialization", result)
            assertEquals(-1L, repository.getLastTotalBytes(identity).first())
            val usage = repository.getSimUsage(identity).first()
            assertEquals("Minutes should be preserved", 50, usage.minutesUsed)

            val lastReset = usage.lastResetDate
            assertEquals("Last reset date should be set to now", now, lastReset)
        }

    @Test
    fun `resetSimUsageIfDue skips reset in same period after initialization`() =
        runTest {
            val identity = "test_sim"
            val now = 1704067200000L // Assume this is day 10
            repository.updateSimStats(identity, minutesUsed = 50, trafficUsedMb = 0f, manualAdjustment = 0)

            // 1. Initialize
            repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = now)

            // 2. Second call in same period (e.g., day 15)
            val laterSamePeriod = now + 5 * 24 * 3600 * 1000L
            repository.updateSimStats(identity, minutesUsed = 60, trafficUsedMb = 0f, manualAdjustment = 0)
            val result = repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = laterSamePeriod)

            assertFalse("Should not reset in same period", result)
            val usage = repository.getSimUsage(identity).first()
            assertEquals(60, usage.minutesUsed)
        }

    @Test
    fun `delayed auto reset keeps billing boundary so following month is not skipped`() =
        runTest {
            val identity = "delayed_reset_sim"
            val initialReset = 1704067200000L // 2024-01-01 00:00 UTC
            val delayedReset = 1706875200000L // 2024-02-02 12:00 UTC
            repository.updateSimStats(identity, minutesUsed = 50, trafficUsedMb = 0f, manualAdjustment = 0)

            assertFalse(repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = initialReset))

            // The worker can run a day after the billing boundary.
            assertTrue(repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = delayedReset))
            val usageAfterDelayedReset = repository.getSimUsage(identity).first()
            val expectedBoundary =
                BillingPeriodCalculator.calculate(1, delayedReset, timeProvider.zoneId()).startDate
            assertEquals(expectedBoundary, usageAfterDelayedReset.lastResetDate)

            // A check after the next month's boundary must reset again. Storing delayedReset
            // instead of expectedBoundary would incorrectly skip this entire billing period.
            val nextPeriodCheck =
                BillingPeriodCalculator.calculate(1, delayedReset, timeProvider.zoneId()).endDate +
                    24L * 60L * 60L * 1000L
            assertTrue(
                "The next billing period must reset even when the previous reset ran late",
                repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = nextPeriodCheck),
            )
        }

    @Test
    fun `resetSimUsageIfDue performs reset in next period`() =
        runTest {
            val identity = "test_sim"
            val now = 1704067200000L // Day 1
            repository.updateSimStats(identity, minutesUsed = 50, trafficUsedMb = 0f, manualAdjustment = 0)

            // 1. Initialize
            repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = now)
            val initialUsage = repository.getSimUsage(identity).first()
            repository.setLastTotalBytes(identity, 12345L, initialUsage.lastResetDate)

            // 2. Next month
            val nextMonth = now + 32 * 24 * 3600 * 1000L
            val result = repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = nextMonth)

            assertTrue("Should perform reset in next period", result)
            val usage = repository.getSimUsage(identity).first()
            assertEquals(0, usage.minutesUsed)
            assertEquals(-1L, repository.getLastTotalBytes(identity).first())

            val lastReset = usage.lastResetDate
            assertEquals(1706745600000L, lastReset) // 2024-02-01 billing boundary
        }

    @Test
    fun `resetSimUsageIfDue respects rollover in next period`() =
        runTest {
            val identity = "test_sim"
            val now = 1704067200000L
            repository.updateSimStats(identity, minutesUsed = 50, trafficUsedMb = 0f, manualAdjustment = 0)

            // Set limit and enable rollover
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.monthlyLimitKey(identity)] = 100
                prefs[DataStoreKeys.rolloverEnabledKey(identity)] = true
            }

            // 1. Initialize
            repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = now)

            // 2. Next month
            val nextMonth = now + 32 * 24 * 3600 * 1000L
            val result = repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = nextMonth)

            assertTrue(result)
            val usage = repository.getSimUsage(identity).first()
            assertEquals(0, usage.minutesUsed)
            assertEquals("Rollover minutes should be 50 (100 - 50)", 50, usage.manualAdjustment)
        }

    @Test
    fun `resetSimUsageIfDue discards manual adjustment in next period when rollover is disabled`() =
        runTest {
            val identity = "test_sim"
            val now = 1704067200000L
            repository.updateSimStats(identity, minutesUsed = 50, trafficUsedMb = 0f, manualAdjustment = 0)

            dataStore.edit { prefs ->
                prefs[DataStoreKeys.monthlyLimitKey(identity)] = 100
                prefs[DataStoreKeys.manualAdjustmentKey(identity)] = 30
                prefs[DataStoreKeys.rolloverEnabledKey(identity)] = false
            }

            // 1. Initialize window
            repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = now)

            // 2. Next month
            val nextMonth = now + 32 * 24 * 3600 * 1000L
            val result = repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = nextMonth)

            assertTrue(result)
            val usage = repository.getSimUsage(identity).first()
            assertEquals(0, usage.minutesUsed)
            assertEquals("Manual adjustment should be discarded without rollover", 0, usage.manualAdjustment)
        }

    @Test
    fun `resetSimUsageIfDue includes manual adjustment in carried over balance when rollover is enabled`() =
        runTest {
            val identity = "test_sim"
            val now = 1704067200000L
            repository.updateSimStats(identity, minutesUsed = 50, trafficUsedMb = 0f, manualAdjustment = 0)

            dataStore.edit { prefs ->
                prefs[DataStoreKeys.monthlyLimitKey(identity)] = 100
                prefs[DataStoreKeys.manualAdjustmentKey(identity)] = 30
                prefs[DataStoreKeys.rolloverEnabledKey(identity)] = true
            }

            // 1. Initialize window
            repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = now)

            // 2. Next month
            val nextMonth = now + 32 * 24 * 3600 * 1000L
            val result = repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = nextMonth)

            assertTrue(result)
            val usage = repository.getSimUsage(identity).first()
            assertEquals(0, usage.minutesUsed)
            assertEquals("Rollover should include adjustment (100 + 30 - 50 = 80)", 80, usage.manualAdjustment)
        }

    @Test
    fun `rollover logic accumulates remaining traffic`() =
        runTest {
            val limitsRepo = SimLimitsRepositoryImpl(dataStore)
            val identity = "test_sim"
            val initialTime = 1704067200000L

            // 1. Setup limit, initialize tracking window
            limitsRepo.updateSimLimits(identity, 100, 1024, rolloverEnabled = true)
            repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = initialTime)

            // 2. Setup usage (1GB limit = 1024MB), 0.5GB used, 0.5GB remaining
            repository.updateSimStats(identity, minutesUsed = 0, trafficUsedMb = 512f, manualAdjustment = 0)

            // 3. Perform reset for next period
            val nextPeriodTime = initialTime + 32 * 24 * 60 * 60 * 1000L
            repository.resetSimUsageIfDue(identity, autoResetDay = 1, nowMillis = nextPeriodTime)

            // 4. Verify rollover
            val usage = repository.getSimUsage(identity).first()
            assertEquals(0f, usage.trafficUsedMb, 0.001f)
            assertEquals(0.5f, usage.trafficAdjustmentGb, 0.001f)
            assertEquals(1.5f, (usage.trafficLimitMb / 1024f) + usage.trafficAdjustmentGb, 0.001f)
        }

    @Test
    fun `manual reset clears everything even with rollover`() =
        runTest {
            val limitsRepo = SimLimitsRepositoryImpl(dataStore)
            val identity = "test_sim"

            // 1. Setup limit, usage and rollover
            limitsRepo.updateSimLimits(identity, 100, 1024, rolloverEnabled = true)
            repository.updateSimStats(identity, minutesUsed = 80, trafficUsedMb = 512f, manualAdjustment = 0)
            val beforeReset = repository.getSimUsage(identity).first()
            repository.setLastTotalBytes(identity, 98765L, beforeReset.lastResetDate)

            // 2. Perform MANUAL reset
            repository.resetSimUsageManual(identity)

            // 3. Verify EVERYTHING is cleared, including the previous window's byte baseline
            val usage = repository.getSimUsage(identity).first()
            assertEquals(-1L, repository.getLastTotalBytes(identity).first())
            assertEquals(0, usage.minutesUsed)
            assertEquals(0f, usage.trafficUsedMb, 0.001f)
            assertEquals(0, usage.manualAdjustment)
            assertEquals(0f, usage.trafficAdjustmentGb, 0.001f)
        }

    @Test
    fun `manual reset with invalid clock does not trigger a second reset after time sync`() =
        runTest {
            val identity = "invalid_clock_sim"
            val invalidTimeProvider =
                FixedTimeProvider(currentTime = Constants.Data.MIN_VALID_TIMESTAMP - 1000L)
            val invalidClockRepository =
                SimUsageRepositoryImpl(
                    dataStore = dataStore,
                    timeProvider = invalidTimeProvider,
                    mapper = SimUsageMapper(),
                    resetLogic = SimUsageResetLogic(),
                )

            invalidClockRepository.updateSimStats(identity, minutesUsed = 0, trafficUsedMb = 0f, manualAdjustment = 0)
            invalidClockRepository.resetSimUsageManual(identity)
            invalidClockRepository.updateSimStats(identity, minutesUsed = 5, trafficUsedMb = 10f, manualAdjustment = 0)

            val validNow = 1704067200000L
            val validClockRepository =
                SimUsageRepositoryImpl(
                    dataStore = dataStore,
                    timeProvider = FixedTimeProvider(currentTime = validNow),
                    mapper = SimUsageMapper(),
                    resetLogic = SimUsageResetLogic(),
                )

            val resetPerformed =
                validClockRepository.resetSimUsageIfDue(
                    identity = identity,
                    autoResetDay = 1,
                    nowMillis = validNow,
                )

            assertFalse("A manual reset already opened the accounting window", resetPerformed)
            val usage = validClockRepository.getSimUsage(identity).first()
            assertEquals(5, usage.minutesUsed)
            assertEquals(10f, usage.trafficUsedMb, 0.001f)
            assertEquals(validNow, usage.lastResetDate)
        }

    @Test
    fun `stale traffic write after manual reset with unsynchronized clock is rejected`() =
        runTest {
            val identity = "stale_window_sim"
            val expectedResetDate = 1704067200000L
            repository.updateSimStats(identity, minutesUsed = 0, trafficUsedMb = 20f, manualAdjustment = 0)
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.lastResetDateKey(identity)] = expectedResetDate
                prefs[DataStoreKeys.lastTotalBytesKey(identity)] = 1234L
            }

            val invalidClockRepository =
                SimUsageRepositoryImpl(
                    dataStore = dataStore,
                    timeProvider = FixedTimeProvider(currentTime = Constants.Data.MIN_VALID_TIMESTAMP - 1000L),
                    mapper = SimUsageMapper(),
                    resetLogic = SimUsageResetLogic(),
                )
            invalidClockRepository.resetSimUsageManual(identity)

            val staleWriteApplied =
                repository.incrementTrafficAndSetBaseline(
                    identity = identity,
                    deltaMb = 10f,
                    totalBytes = 5000L,
                    expectedLastResetDate = expectedResetDate,
                )

            assertFalse("A pre-reset traffic update must not enter the new accounting window", staleWriteApplied)
            val usage = repository.getSimUsage(identity).first()
            assertEquals(0f, usage.trafficUsedMb, 0.001f)
            assertEquals(Constants.Data.EMPTY_TIMESTAMP, usage.lastResetDate)
            assertEquals(-1L, repository.getLastTotalBytes(identity).first())
        }

    @Test
    fun `tracking window initialization waits for synchronized device time`() =
        runTest {
            val identity = "invalid_clock_initialization"
            val invalidRepository =
                SimUsageRepositoryImpl(
                    dataStore = dataStore,
                    timeProvider = FixedTimeProvider(currentTime = Constants.Data.MIN_VALID_TIMESTAMP - 1000L),
                    mapper = SimUsageMapper(),
                    resetLogic = SimUsageResetLogic(),
                )

            assertFalse(invalidRepository.ensureTrackingWindowInitialized(identity))
            assertEquals(
                Constants.Data.EMPTY_TIMESTAMP,
                invalidRepository.getSimUsage(identity).first().lastResetDate,
            )
            assertEquals(-1L, invalidRepository.getLastTotalBytes(identity).first())

            val validNow = 1704067200000L
            val validRepository =
                SimUsageRepositoryImpl(
                    dataStore = dataStore,
                    timeProvider = FixedTimeProvider(currentTime = validNow),
                    mapper = SimUsageMapper(),
                    resetLogic = SimUsageResetLogic(),
                )

            assertTrue(validRepository.ensureTrackingWindowInitialized(identity))
            assertEquals(validNow, validRepository.getSimUsage(identity).first().lastResetDate)
            assertEquals(0L, validRepository.getLastTotalBytes(identity).first())
        }

    @Test
    fun `auto reset opens a new window without clearing usage after legacy invalid reset date`() =
        runTest {
            val identity = "legacy_invalid_reset_date"
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.lastResetDateKey(identity)] =
                    Constants.Data.MIN_VALID_TIMESTAMP - 1000L
                prefs[DataStoreKeys.lastTotalBytesKey(identity)] = 12345L
                prefs[DataStoreKeys.minutesUsedKey(identity)] = 5
                prefs[DataStoreKeys.trafficUsedKey(identity)] = 10f
            }

            val validNow = 1704067200000L
            val validRepository =
                SimUsageRepositoryImpl(
                    dataStore = dataStore,
                    timeProvider = FixedTimeProvider(currentTime = validNow),
                    mapper = SimUsageMapper(),
                    resetLogic = SimUsageResetLogic(),
                )

            val resetPerformed =
                validRepository.resetSimUsageIfDue(
                    identity = identity,
                    autoResetDay = 1,
                    nowMillis = validNow,
                )

            assertFalse(resetPerformed)
            val usage = validRepository.getSimUsage(identity).first()
            assertEquals(5, usage.minutesUsed)
            assertEquals(10f, usage.trafficUsedMb, 0.001f)
            assertEquals(validNow, usage.lastResetDate)
            assertEquals(-1L, validRepository.getLastTotalBytes(identity).first())
        }

    @Test
    fun `incrementTrafficAndSetBaseline clamps traffic to MAX_TRAFFIC_LIMIT_MB and updates baseline`() =
        runTest {
            val identity = "test_sim"
            repository.ensureTrackingWindowInitialized(identity)
            val usage0 = repository.getSimUsage(identity).first()
            repository.incrementTrafficAndSetBaseline(
                identity,
                Constants.MAX_TRAFFIC_LIMIT_MB.toFloat() + 1000f,
                99999L,
                usage0.lastResetDate,
            )

            val usage = repository.getSimUsage(identity).first()
            assertEquals(Constants.MAX_TRAFFIC_LIMIT_MB.toFloat(), usage.trafficUsedMb, 0.001f)

            val baseline = repository.getLastTotalBytes(identity).first()
            assertEquals(99999L, baseline)
        }

    @Test
    fun `incrementTrafficAndSetBaseline applies when expectedLastResetDate matches and skips when mismatched`() =
        runTest {
            val identity = "test_sim"
            repository.ensureTrackingWindowInitialized(identity)
            val initialUsage = repository.getSimUsage(identity).first()
            val correctDate = initialUsage.lastResetDate
            val wrongDate = correctDate + 1000L

            val appliedWrong = repository.incrementTrafficAndSetBaseline(identity, 10f, 1000L, wrongDate)
            assert(!appliedWrong)
            val usageAfterWrong = repository.getSimUsage(identity).first()
            assertEquals(0f, usageAfterWrong.trafficUsedMb, 0.001f)

            val appliedCorrect = repository.incrementTrafficAndSetBaseline(identity, 10f, 1000L, correctDate)
            assert(appliedCorrect)
            val usageAfterCorrect = repository.getSimUsage(identity).first()
            assertEquals(10f, usageAfterCorrect.trafficUsedMb, 0.001f)
        }

    @Test
    fun `setLastTotalBytes applies when expectedLastResetDate matches and skips when mismatched`() =
        runTest {
            val identity = "test_sim"
            repository.ensureTrackingWindowInitialized(identity)
            val initialUsage = repository.getSimUsage(identity).first()
            val correctDate = initialUsage.lastResetDate
            val wrongDate = correctDate + 1000L

            val appliedWrong = repository.setLastTotalBytes(identity, 5000L, wrongDate)
            assert(!appliedWrong)

            val appliedCorrect = repository.setLastTotalBytes(identity, 5000L, correctDate)
            assert(appliedCorrect)
            val baseline = repository.getLastTotalBytes(identity).first()
            assertEquals(5000L, baseline)
        }

    @Test
    fun `isWindowCompatible behavior with matching dates, EMPTY_TIMESTAMP and mismatches`() =
        runTest {
            val identity = "test_sim"
            val expectedDate = 1000L
            repository.ensureTrackingWindowInitialized(identity)
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.lastResetDateKey(identity)] = expectedDate
            }

            // 1. Matching dates -> should apply
            val appliedMatching = repository.setLastTotalBytes(identity, 500L, expectedDate)
            assertTrue(appliedMatching)

            // 2. An empty expected date must not act as a wildcard for a newer window.
            val appliedEmptyExpected = repository.setLastTotalBytes(identity, 600L, Constants.Data.EMPTY_TIMESTAMP)
            assertFalse(appliedEmptyExpected)

            // 3. An empty current date must reject writes from an older window.
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.lastResetDateKey(identity)] = Constants.Data.EMPTY_TIMESTAMP
            }
            val appliedEmptyCurrent = repository.setLastTotalBytes(identity, 700L, expectedDate + 500L)
            assertFalse(appliedEmptyCurrent)

            // 4. Mismatched dates -> should NOT apply
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.lastResetDateKey(identity)] = expectedDate
            }
            val appliedMismatch = repository.setLastTotalBytes(identity, 800L, expectedDate + 100L)
            assertFalse(appliedMismatch)
        }

    @Test
    fun `DataStore key string names remain unchanged`() {
        assertEquals("last_total_bytes_sim1", DataStoreKeys.lastTotalBytesKey("sim1").name)
        assertEquals("notified_low_minutes_sim1", DataStoreKeys.notifiedLowMinutesKey("sim1").name)
        assertEquals("monthly_limit_sim1", DataStoreKeys.monthlyLimitKey("sim1").name)
        assertEquals("boot_time_1", DataStoreKeys.bootTimeKey(1).name)
        assertEquals("call_start_time_1", DataStoreKeys.callStartTimeKey(1).name)
    }

    @Test
    fun incrementMinutesWithNegativeDeltaNoUpdateOccursAndMinutesAreClampedToLimits() =
        runTest {
            val identity = "test_sim"
            val resultNegative = repository.incrementMinutesUsedForCall(identity, -5, "1000|1")
            assertFalse(resultNegative)

            val usageZero = repository.getSimUsage(identity).first()
            assertEquals(0, usageZero.minutesUsed)

            repository.incrementMinutesUsedForCall(identity, Constants.MAX_MINUTES_LIMIT + 1000, "1000|2")
            val usageMax = repository.getSimUsage(identity).first()
            assertEquals(Constants.MAX_MINUTES_LIMIT, usageMax.minutesUsed)
        }

    @Test
    fun `setLastTotalBytes stores subscriptionId when subId is provided`() =
        runTest {
            val identity = "test_sim"
            repository.ensureTrackingWindowInitialized(identity)
            val initialUsage = repository.getSimUsage(identity).first()
            val correctDate = initialUsage.lastResetDate

            val applied = repository.setLastTotalBytes(identity, 5000L, correctDate, subId = 2)
            assertTrue(applied)

            val prefs = dataStore.data.first()
            assertEquals(2, prefs[DataStoreKeys.subscriptionIdKey(identity)])
        }

    @Test
    fun rolloverExecutedRemainingAdjustmentsAreClampedToMaxLimits() =
        runTest {
            val identity = "test_sim"
            repository.ensureTrackingWindowInitialized(identity)
            val now = 1704067200000L
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.lastResetDateKey(identity)] = now - 40L * 24L * 60L * 60L * 1000L
                prefs[DataStoreKeys.rolloverEnabledKey(identity)] = true
                prefs[DataStoreKeys.monthlyLimitKey(identity)] = Constants.MAX_MINUTES_LIMIT
                // Exercise the full Int range: narrowing the rollover total before clamping
                // used to overflow and turn this positive balance into zero.
                prefs[DataStoreKeys.manualAdjustmentKey(identity)] = Int.MAX_VALUE
                prefs[DataStoreKeys.minutesUsedKey(identity)] = 0
                prefs[DataStoreKeys.trafficLimitKey(identity)] = Constants.MAX_TRAFFIC_LIMIT_MB
                prefs[DataStoreKeys.trafficAdjustmentKey(identity)] = 1000f
                prefs[DataStoreKeys.trafficUsedKey(identity)] = 0f
            }

            val resetPerformed = repository.resetSimUsageIfDue(identity, 1, now)
            assertTrue(resetPerformed)

            val usage = repository.getSimUsage(identity).first()
            assertEquals(Constants.MAX_MINUTES_LIMIT, usage.manualAdjustment)
            assertEquals(Constants.MAX_TRAFFIC_LIMIT_GB, usage.trafficAdjustmentGb, 0.001f)
        }
}
