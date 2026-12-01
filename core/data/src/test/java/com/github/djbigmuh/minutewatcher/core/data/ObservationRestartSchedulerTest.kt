package com.github.djbigmuh.minutewatcher.core.data

import com.github.djbigmuh.minutewatcher.core.model.TrackingStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.atomicfu.atomic
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class ObservationRestartSchedulerTest {
    @Test
    fun `stale delayed restart does not reset or restart a recovered generation`() =
        runTest {
            val stateMutex = Mutex()
            val oldObservation = Job().apply { complete() }
            val newObservation = Job()
            val currentObservation = AtomicReference<Job?>(oldObservation)
            var generation = 1L
            var restartCount = 0
            var degradedCycles = 0
            var resetCount = 0
            var startCount = 0

            val scheduler =
                ObservationRestartScheduler(
                    scope = backgroundScope,
                    stateMutex = stateMutex,
                    currentObservationJob = currentObservation,
                    getObservationGeneration = { generation },
                    transitionStatus = { _: TrackingStatus, _: Boolean -> },
                    ensureObservationStarted = { startCount++ },
                    getObservationRestartCount = { restartCount },
                    setObservationRestartCount = { restartCount = it },
                    getDegradedCycleCount = { degradedCycles },
                    setDegradedCycleCount = { degradedCycles = it },
                    resetRestartState = { resetCount++ },
                )

            scheduler.launchMonitoringJob(oldObservation, generation)
            runCurrent()

            // The old monitor is now waiting for its backoff delay. Recovery replaces
            // its observation and resets the counters before that delay expires.
            generation = 2L
            currentObservation.set(newObservation)
            restartCount = 0
            degradedCycles = 0

            advanceTimeBy(5_001)
            runCurrent()

            assertEquals(0, restartCount)
            assertEquals(0, degradedCycles)
            assertEquals(0, resetCount)
            assertEquals(0, startCount)
            assertFalse(oldObservation.isActive)
        }
}
