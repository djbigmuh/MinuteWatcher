package com.github.djbigmuh.minutewatcher.core.data.util

import android.telephony.SubscriptionInfo
import com.github.djbigmuh.minutewatcher.core.common.util.mccStringCompat
import com.github.djbigmuh.minutewatcher.core.common.util.mncStringCompat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class SimIdentityUtilsTest {
    @Test
    @Config(sdk = [28]) // behavior-specific SDK
    fun `mccStringCompat and mncStringCompat on API 28 normalize MCC and return raw MNC`() {
        val info: SubscriptionInfo = mock()
        setLegacyMccMnc(info, 250, 1)

        assertEquals("250", info.mccStringCompat)
        assertEquals("1", info.mncStringCompat)
    }

    @Test
    @Config(sdk = [28]) // behavior-specific SDK
    fun `mccMncCandidates on API 28 returns raw and padded variations`() {
        val info: SubscriptionInfo = mock()
        setLegacyMccMnc(info, 250, 1)

        val candidates = SimIdentityUtils.mccMncCandidates(info)
        // mcc=250, mncRaw=1 -> 2501, 25001, 250001
        assertEquals(listOf("2501", "25001", "250001"), candidates)
    }

    @Test
    @Config(sdk = [28]) // behavior-specific SDK
    fun `mccMncCandidates on API 28 removes duplicates when padding matches raw`() {
        val info: SubscriptionInfo = mock()
        setLegacyMccMnc(info, 250, 10) // 2 digits raw

        val candidates = SimIdentityUtils.mccMncCandidates(info)
        // mcc=250, mncRaw=10 -> 25010, 25010 (padded 2), 250010 (padded 3) -> 25010, 250010
        assertEquals(listOf("25010", "250010"), candidates)
    }

    @Test
    @Config(sdk = [28]) // behavior-specific SDK
    fun `mccMncCandidates on API 28 returns empty when mcc is unavailable`() {
        val info: SubscriptionInfo = mock()
        setLegacyMccMnc(info, Integer.MAX_VALUE, 1)

        val candidates = SimIdentityUtils.mccMncCandidates(info)
        assertEquals(emptyList<String>(), candidates)
    }

    @Test
    @Config(sdk = [28]) // behavior-specific SDK
    fun `mccMncCandidates on API 28 returns empty when mnc is unavailable`() {
        val info: SubscriptionInfo = mock()
        setLegacyMccMnc(info, 250, Integer.MAX_VALUE)

        val candidates = SimIdentityUtils.mccMncCandidates(info)
        assertEquals(emptyList<String>(), candidates)
    }

    @Test
    @Config(sdk = [34]) // behavior-specific SDK (API 29+)
    fun `mccMncCandidates on API 29 plus returns single canonical candidate`() {
        val info: SubscriptionInfo = mock()
        whenever(info.mccString).thenReturn("250")
        whenever(info.mncString).thenReturn("01")

        val candidates = SimIdentityUtils.mccMncCandidates(info)
        assertEquals(listOf("25001"), candidates)
    }

    @Test
    @Config(sdk = [34]) // behavior-specific SDK (API 29+)
    fun `mccMncCandidates on API 29 plus falls back to legacy MNC when string is empty`() {
        val info: SubscriptionInfo = mock()
        whenever(info.mccString).thenReturn("250")
        whenever(info.mncString).thenReturn("")
        setLegacyMccMnc(info, 250, 1)

        assertEquals(listOf("2501", "25001", "250001"), SimIdentityUtils.mccMncCandidates(info))
    }

    @Test
    @Config(sdk = [34]) // behavior-specific SDK (API 29+)
    fun `mccMncCandidates on API 29 plus returns empty when MNC is unavailable`() {
        val info: SubscriptionInfo = mock()
        whenever(info.mccString).thenReturn("250")
        whenever(info.mncString).thenReturn("")
        setLegacyMccMnc(info, 250, Integer.MAX_VALUE)

        assertEquals(emptyList<String>(), SimIdentityUtils.mccMncCandidates(info))
    }

    @Test
    @Config(sdk = [34]) // behavior-specific SDK (API 29+)
    fun `mccMncCandidates on API 29 plus returns empty when MNC is null and unavailable`() {
        val info: SubscriptionInfo = mock()
        whenever(info.mccString).thenReturn("250")
        whenever(info.mncString).thenReturn(null)
        setLegacyMccMnc(info, 250, Integer.MAX_VALUE)

        assertEquals(emptyList<String>(), SimIdentityUtils.mccMncCandidates(info))
    }

    @Test
    fun `identity key is invariant to mutable slot index operator name and subscription id`() {
        val seed = "test_seed_123"
        val iccid = "897010000000000001"

        val simInSlot0: SubscriptionInfo =
            mock {
                on { simSlotIndex }.thenReturn(0)
                on { subscriptionId }.thenReturn(10)
                on { iccId }.thenReturn(iccid)
                on { displayName }.thenReturn("Operator A")
                on { carrierName }.thenReturn("Carrier A")
            }

        val simInSlot1: SubscriptionInfo =
            mock {
                on { simSlotIndex }.thenReturn(1)
                on { subscriptionId }.thenReturn(99)
                on { iccId }.thenReturn(iccid)
                on { displayName }.thenReturn("Renamed Operator")
                on { carrierName }.thenReturn("Renamed Carrier")
            }

        val identity0 = SimIdentityUtils.createIdentityFromInfo(simInSlot0, seed)
        val identity1 = SimIdentityUtils.createIdentityFromInfo(simInSlot1, seed)

        assertEquals(identity0.stableId, identity1.stableId)
    }

    private fun setLegacyMccMnc(
        info: SubscriptionInfo,
        mcc: Int,
        mnc: Int,
    ) {
        // Deprecated SubscriptionInfo.getMcc() replaced by SubscriptionInfo.getMccString()
        @Suppress("DEPRECATION")
        whenever(info.mcc).thenReturn(mcc)
        // Deprecated SubscriptionInfo.getMnc() replaced by SubscriptionInfo.getMncString()
        @Suppress("DEPRECATION")
        whenever(info.mnc).thenReturn(mnc)
    }
}
