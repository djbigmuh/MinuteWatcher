package com.github.djbigmuh.minutewatcher.core.data

import android.content.Context
import android.telephony.SubscriptionManager
import com.github.djbigmuh.minutewatcher.core.common.di.MainImmediateDispatcher
import com.github.djbigmuh.minutewatcher.core.common.util.PermissionManager
import com.github.djbigmuh.minutewatcher.core.domain.PermissionStateNotifier
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bundles dependencies required for SIM discovery and subscription monitoring.
 * This helps reduce the number of parameters in [SimIdentityRepositoryImpl].
 */
@Singleton
class SimDiscoveryDependencies
    @Inject
    constructor(
        @ApplicationContext val context: Context,
        val subscriptionManager: SubscriptionManager?,
        val permissionManager: PermissionManager,
        val permissionStateNotifier: PermissionStateNotifier,
        @MainImmediateDispatcher val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    )
