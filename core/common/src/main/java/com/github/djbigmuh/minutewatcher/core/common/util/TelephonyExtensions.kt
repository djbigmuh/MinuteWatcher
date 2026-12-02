package com.github.djbigmuh.minutewatcher.core.common.util

import android.os.Build
import android.telephony.SubscriptionInfo

/**
 * Compatibility extension for [SubscriptionInfo.getMccString].
 *
 * On API 29+, some carrier implementations expose an empty MCC/MNC string while
 * the deprecated integer accessor still contains a valid value. Prefer the
 * string API, but retain the legacy value as a fallback when it is unavailable.
 */
val SubscriptionInfo.mccStringCompat: String
    get() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mccString?.takeIf { it.isNotBlank() }?.let { return it }
        }
        // @Suppress("DEPRECATION") preserves compatibility when the string API is empty.
        @Suppress("DEPRECATION")
        val legacyMcc = mcc
        return if (legacyMcc == Integer.MAX_VALUE) "" else legacyMcc.toString().padStart(3, '0')
    }

/**
 * Compatibility extension for [SubscriptionInfo.getMncString].
 *
 * Prefer the string API (which preserves leading zeroes), falling back to the
 * legacy integer accessor only when the string is unavailable.
 */
val SubscriptionInfo.mncStringCompat: String
    get() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mncString?.takeIf { it.isNotBlank() }?.let { return it }
        }
        // @Suppress("DEPRECATION") preserves compatibility when the string API is empty.
        @Suppress("DEPRECATION")
        val legacyMnc = mnc
        return if (legacyMnc == Integer.MAX_VALUE) "" else legacyMnc.toString()
    }
