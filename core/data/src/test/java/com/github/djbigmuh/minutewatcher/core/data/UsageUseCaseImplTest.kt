package com.github.djbigmuh.minutewatcher.core.data

import android.content.Context
import android.telephony.SubscriptionInfo
import com.github.djbigmuh.minutewatcher.core.common.util.PermissionManager
import com.github.djbigmuh.minutewatcher.core.domain.InvalidSlotException
import com.github.djbigmuh.minutewatcher.core.domain.SimIdentityRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageAdjustmentRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageResetRepository
import com.github.djbigmuh.minutewatcher.core.model.ActiveSimInfo
import com.github.djbigmuh.minutewatcher.core.model.IdentitySource
import com.github.djbigmuh.minutewatcher.core.model.SimIdentity
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException

class UsageUseCaseImplTest {
    private val context: Context = mock()
    private val simIdentityRepository: SimIdentityRepository = mock()
    private val simUsageAdjustmentRepository: SimUsageAdjustmentRepository = mock()
    private val simUsageResetRepository: SimUsageResetRepository = mock()
    private val trafficTracker: TrafficTracker = mock()
    private val permissionManager: PermissionManager = mock()
    private lateinit var usageUseCase: UsageUseCaseImpl

    @Before
    fun setup() {
        usageUseCase =
            UsageUseCaseImpl(
                context,
                simIdentityRepository,
                simUsageAdjustmentRepository,
                simUsageResetRepository,
                trafficTracker,
                permissionManager,
            )
    }

    @Test
    fun `refreshOperatorInfo updates sim info for active subscriptions`() =
        runTest {
            val subInfo = mock<SubscriptionInfo>()
            whenever(subInfo.simSlotIndex).thenReturn(0)
            whenever(subInfo.subscriptionId).thenReturn(1)
            whenever(subInfo.displayName).thenReturn("Operator A")
            whenever(permissionManager.getActiveSubscriptions()).thenReturn(listOf(subInfo))
            whenever(simIdentityRepository.observeActiveSims()).thenReturn(
                flowOf(
                    listOf(
                        ActiveSimInfo(
                            identity = SimIdentity("sim_0", 1, 0, IdentitySource.ICCID, isStable = true),
                            slotIndex = 0,
                            subscriptionId = 1,
                            iccId = "icc-1",
                            displayName = "Operator A",
                            carrierName = "Carrier A",
                            isDefaultData = true,
                            isDefaultVoice = true,
                        ),
                    ),
                ),
            )

            usageUseCase.refreshOperatorInfo()

            verify(simIdentityRepository).setSimOperator(eq("sim_0"), any(), eq(null))
        }

    @Test
    fun `refreshOperatorInfo selects carrierName for both slots when displayName is generic SIM label`() =
        runTest {
            val subInfo1 = mock<SubscriptionInfo>()
            whenever(subInfo1.simSlotIndex).thenReturn(0)
            whenever(subInfo1.subscriptionId).thenReturn(1)
            whenever(subInfo1.displayName).thenReturn("SIM 1")
            whenever(subInfo1.carrierName).thenReturn("MGTS")

            val subInfo2 = mock<SubscriptionInfo>()
            whenever(subInfo2.simSlotIndex).thenReturn(1)
            whenever(subInfo2.subscriptionId).thenReturn(2)
            whenever(subInfo2.displayName).thenReturn("SIM 2")
            whenever(subInfo2.carrierName).thenReturn("t2")

            whenever(permissionManager.getActiveSubscriptions()).thenReturn(listOf(subInfo1, subInfo2))
            whenever(simIdentityRepository.observeActiveSims()).thenReturn(
                flowOf(
                    listOf(
                        ActiveSimInfo(
                            identity = SimIdentity("sim_0", 1, 0, IdentitySource.ICCID, isStable = true),
                            slotIndex = 0,
                            subscriptionId = 1,
                            iccId = "icc-1",
                            displayName = "SIM 1",
                            carrierName = "MGTS",
                            isDefaultData = true,
                            isDefaultVoice = true,
                        ),
                        ActiveSimInfo(
                            identity = SimIdentity("sim_1", 2, 1, IdentitySource.ICCID, isStable = true),
                            slotIndex = 1,
                            subscriptionId = 2,
                            iccId = "icc-2",
                            displayName = "SIM 2",
                            carrierName = "t2",
                            isDefaultData = false,
                            isDefaultVoice = false,
                        ),
                    ),
                ),
            )

            usageUseCase.refreshOperatorInfo()

            verify(simIdentityRepository).setSimOperator(eq("sim_0"), eq("MGTS"), any())
            verify(simIdentityRepository).setSimOperator(eq("sim_1"), eq("t2"), any())
        }

    @Test
    fun `refreshOperatorInfo skips subscription whose slot identity has changed`() =
        runTest {
            val subInfo = mock<SubscriptionInfo>()
            whenever(subInfo.simSlotIndex).thenReturn(0)
            whenever(subInfo.subscriptionId).thenReturn(2)
            whenever(subInfo.displayName).thenReturn("Replacement Operator")
            whenever(permissionManager.getActiveSubscriptions()).thenReturn(listOf(subInfo))
            whenever(simIdentityRepository.observeActiveSims()).thenReturn(
                flowOf(
                    listOf(
                        ActiveSimInfo(
                            identity = SimIdentity("current-sim", 1, 0, IdentitySource.ICCID, isStable = true),
                            slotIndex = 0,
                            subscriptionId = 1,
                            iccId = "icc-current",
                            displayName = "Current Operator",
                            carrierName = "Current Carrier",
                            isDefaultData = true,
                            isDefaultVoice = true,
                        ),
                    ),
                ),
            )

            usageUseCase.refreshOperatorInfo()

            verify(simIdentityRepository, never()).setSimOperator(any(), any(), any())
        }

    @Test
    fun `adjustMinutes keeps limit unchanged and recalculates used balance`() =
        runTest {
            val identity = "sim_0"
            whenever(simIdentityRepository.getIdentity(0)).thenReturn(identity)

            usageUseCase.adjustMinutes(0, 450)

            verify(simUsageAdjustmentRepository).adjustMinutesRemaining(identity, 450)
        }

    @Test
    fun `adjustTraffic keeps limit unchanged and recalculates used traffic`() =
        runTest {
            val identity = "sim_0"
            whenever(simIdentityRepository.getIdentity(0)).thenReturn(identity)

            usageUseCase.adjustTraffic(0, 5f)

            verify(simUsageAdjustmentRepository).adjustTrafficRemaining(identity, 5f)
        }

    @Test
    fun `adjustMinutes rethrows InvalidSlotException from repository`() =
        runTest {
            whenever(simIdentityRepository.getIdentity(99)).thenThrow(InvalidSlotException(99))

            val result = runCatching { usageUseCase.adjustMinutes(99, 100) }
            assertTrue(result.exceptionOrNull() is InvalidSlotException)
        }

    @Test
    fun `resetCounters rethrows IOException from repository`() =
        runTest {
            val identity = "sim_0"
            whenever(simIdentityRepository.getIdentity(0)).thenReturn(identity)
            whenever(simUsageResetRepository.resetSimUsageManual(identity)).thenAnswer {
                throw IOException("Storage error")
            }

            val result = runCatching { usageUseCase.resetCounters(0) }
            assertTrue(result.exceptionOrNull() is IOException)
        }

    @Test
    fun `refreshOperatorInfo rethrows IOException from repository`() =
        runTest {
            val subInfo = mock<SubscriptionInfo>()
            whenever(subInfo.simSlotIndex).thenReturn(0)
            whenever(subInfo.subscriptionId).thenReturn(1)
            whenever(subInfo.displayName).thenReturn("Operator A")
            whenever(subInfo.mccString).thenReturn("250")
            whenever(subInfo.mncString).thenReturn("01")
            whenever(permissionManager.getActiveSubscriptions()).thenReturn(listOf(subInfo))
            whenever(simIdentityRepository.observeActiveSims()).thenReturn(
                flowOf(
                    listOf(
                        ActiveSimInfo(
                            identity = SimIdentity("sim_0", 1, 0, IdentitySource.ICCID, isStable = true),
                            slotIndex = 0,
                            subscriptionId = 1,
                            iccId = "icc-1",
                            displayName = "Operator A",
                            carrierName = "Carrier A",
                            isDefaultData = true,
                            isDefaultVoice = true,
                        ),
                    ),
                ),
            )
            whenever(simIdentityRepository.setSimOperator(any(), any(), eq(null))).thenAnswer {
                throw IOException("Write error")
            }

            val result = runCatching { usageUseCase.refreshOperatorInfo() }
            assertTrue(result.exceptionOrNull() is IOException)
        }

    @Test
    fun `adjustMinutes propagates repository write failure`() =
        runTest {
            val identity = "sim_0"
            whenever(simIdentityRepository.getIdentity(0)).thenReturn(identity)
            whenever(simUsageAdjustmentRepository.adjustMinutesRemaining(identity, 450)).thenAnswer {
                throw IOException("Write error")
            }

            val result = runCatching { usageUseCase.adjustMinutes(0, 450) }

            assertTrue(result.exceptionOrNull() is IOException)
        }

    @Test
    fun `adjustTraffic propagates repository write failure`() =
        runTest {
            val identity = "sim_0"
            whenever(simIdentityRepository.getIdentity(0)).thenReturn(identity)
            whenever(simUsageAdjustmentRepository.adjustTrafficRemaining(identity, 5f)).thenAnswer {
                throw IOException("Write error")
            }

            val result = runCatching { usageUseCase.adjustTraffic(0, 5f) }

            assertTrue(result.exceptionOrNull() is IOException)
        }
}
