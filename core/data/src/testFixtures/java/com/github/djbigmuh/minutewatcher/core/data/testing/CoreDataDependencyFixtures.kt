package com.github.djbigmuh.minutewatcher.core.data.testing

import android.content.Context
import android.telephony.SubscriptionManager
import com.github.djbigmuh.minutewatcher.core.common.util.PermissionManager
import com.github.djbigmuh.minutewatcher.core.common.util.TimeProvider
import com.github.djbigmuh.minutewatcher.core.data.CallTracker
import com.github.djbigmuh.minutewatcher.core.data.IdentityMigrationService
import com.github.djbigmuh.minutewatcher.core.data.InitialSetupWorkerDependencies
import com.github.djbigmuh.minutewatcher.core.data.NotificationHelper
import com.github.djbigmuh.minutewatcher.core.data.SimDiscoveryDependencies
import com.github.djbigmuh.minutewatcher.core.data.TrafficBaselineManager
import com.github.djbigmuh.minutewatcher.core.data.TrafficDeltaCalculator
import com.github.djbigmuh.minutewatcher.core.data.TrafficPermissionChecker
import com.github.djbigmuh.minutewatcher.core.data.TrafficSimChangeHandler
import com.github.djbigmuh.minutewatcher.core.data.TrafficTargetResolver
import com.github.djbigmuh.minutewatcher.core.data.TrafficTracker
import com.github.djbigmuh.minutewatcher.core.data.TrafficTrackerDependencies
import com.github.djbigmuh.minutewatcher.core.data.UsageRepositoryDependencies
import com.github.djbigmuh.minutewatcher.core.data.UsageWorkerDependencies
import com.github.djbigmuh.minutewatcher.core.data.WorkScheduler
import com.github.djbigmuh.minutewatcher.core.data.semantic.SemanticCapabilities
import com.github.djbigmuh.minutewatcher.core.data.semantic.SemanticVersion
import com.github.djbigmuh.minutewatcher.core.domain.AppSettingsRepository
import com.github.djbigmuh.minutewatcher.core.domain.AutoResetUseCase
import com.github.djbigmuh.minutewatcher.core.domain.DataChangeNotifier
import com.github.djbigmuh.minutewatcher.core.domain.DataRefreshNotifier
import com.github.djbigmuh.minutewatcher.core.domain.MigrationFlagsRepository
import com.github.djbigmuh.minutewatcher.core.domain.PermissionStateNotifier
import com.github.djbigmuh.minutewatcher.core.domain.SimIdentityRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimNotificationFlagsRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageRepository
import com.github.djbigmuh.minutewatcher.core.domain.SimUsageResetRepository
import com.github.djbigmuh.minutewatcher.core.domain.UsageStateRepository
import com.github.djbigmuh.minutewatcher.core.domain.UsageUseCase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.mockito.kotlin.mock

@OptIn(ExperimentalCoroutinesApi::class)
fun createSimDiscoveryDependencies(
    context: Context = mock(),
    subscriptionManager: SubscriptionManager? = mock(),
    permissionManager: PermissionManager = mock(),
    permissionStateNotifier: PermissionStateNotifier = mock(),
    mainDispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(),
): SimDiscoveryDependencies =
    SimDiscoveryDependencies(
        context = context,
        subscriptionManager = subscriptionManager,
        permissionManager = permissionManager,
        permissionStateNotifier = permissionStateNotifier,
        mainDispatcher = mainDispatcher,
    )

fun createUsageRepositoryDependencies(
    simIdentityRepository: SimIdentityRepository = FakeSimIdentityRepository(),
    simUsageRepository: SimUsageRepository = FakeSimUsageRepository(),
    semanticCapabilities: SemanticCapabilities = mock(),
    semanticVersion: SemanticVersion = SemanticVersion(),
    dataRefreshNotifier: DataRefreshNotifier = FakeDataRefreshNotifier(),
    timeProvider: TimeProvider = createFixedTimeProvider(),
): UsageRepositoryDependencies =
    UsageRepositoryDependencies(
        simIdentityRepository = simIdentityRepository,
        simUsageRepository = simUsageRepository,
        semanticCapabilities = semanticCapabilities,
        semanticVersion = semanticVersion,
        dataRefreshNotifier = dataRefreshNotifier,
        timeProvider = timeProvider,
    )

fun createTrafficTrackerDependencies(
    simIdentityRepository: SimIdentityRepository = FakeSimIdentityRepository(),
    simUsageRepository: SimUsageRepository = FakeSimUsageRepository(),
    simUsageResetRepository: SimUsageResetRepository = FakeSimUsageResetRepository(),
    permissionManager: PermissionManager = mock(),
    baselineManager: TrafficBaselineManager = mock(),
    deltaCalculator: TrafficDeltaCalculator = TrafficDeltaCalculator(simUsageResetRepository),
    simChangeHandler: TrafficSimChangeHandler = mock(),
    targetResolver: TrafficTargetResolver = TrafficTargetResolver(permissionManager),
    permissionChecker: TrafficPermissionChecker = TrafficPermissionChecker(permissionManager),
    permissionStateNotifier: PermissionStateNotifier = mock(),
    dataChangeNotifier: DataChangeNotifier = FakeDataChangeNotifier(),
    timeProvider: TimeProvider = createFixedTimeProvider(),
): TrafficTrackerDependencies =
    TrafficTrackerDependencies(
        simIdentityRepository = simIdentityRepository,
        simUsageRepository = simUsageRepository,
        simUsageResetRepository = simUsageResetRepository,
        permissionManager = permissionManager,
        baselineManager = baselineManager,
        deltaCalculator = deltaCalculator,
        simChangeHandler = simChangeHandler,
        targetResolver = targetResolver,
        permissionChecker = permissionChecker,
        permissionStateNotifier = permissionStateNotifier,
        dataChangeNotifier = dataChangeNotifier,
        timeProvider = timeProvider,
    )

fun createInitialSetupWorkerDependencies(
    callTracker: CallTracker = mock(),
    trafficTracker: TrafficTracker = mock(),
    simIdentityRepository: SimIdentityRepository = FakeSimIdentityRepository(),
    migrationFlagsRepository: MigrationFlagsRepository = FakeMigrationFlagsRepository(),
    usageStateRepository: UsageStateRepository = FakeUsageStateRepository(),
    autoResetUseCase: AutoResetUseCase = mock(),
    usageUseCase: UsageUseCase = mock(),
    migrationService: IdentityMigrationService = mock(),
    dataChangeNotifier: DataChangeNotifier = FakeDataChangeNotifier(),
    workScheduler: WorkScheduler = mock(),
    permissionManager: PermissionManager = mock(),
): InitialSetupWorkerDependencies =
    InitialSetupWorkerDependencies(
        callTracker = callTracker,
        trafficTracker = trafficTracker,
        simIdentityRepository = simIdentityRepository,
        migrationFlagsRepository = migrationFlagsRepository,
        usageStateRepository = usageStateRepository,
        autoResetUseCase = autoResetUseCase,
        usageUseCase = usageUseCase,
        migrationService = migrationService,
        dataChangeNotifier = dataChangeNotifier,
        workScheduler = workScheduler,
        permissionManager = permissionManager,
    )

fun createUsageWorkerDependencies(
    simNotificationFlagsRepository: SimNotificationFlagsRepository = FakeSimNotificationFlagsRepository(),
    appSettingsRepository: AppSettingsRepository = FakeAppSettingsRepository(),
    autoResetUseCase: AutoResetUseCase = mock(),
    trafficTracker: TrafficTracker = mock(),
    notificationHelper: NotificationHelper = mock(),
    dataChangeNotifier: DataChangeNotifier = FakeDataChangeNotifier(),
    usageStateRepository: UsageStateRepository = FakeUsageStateRepository(),
    usageUseCase: UsageUseCase = mock(),
    timeProvider: TimeProvider = createFixedTimeProvider(),
): UsageWorkerDependencies =
    UsageWorkerDependencies(
        simNotificationFlagsRepository = simNotificationFlagsRepository,
        appSettingsRepository = appSettingsRepository,
        autoResetUseCase = autoResetUseCase,
        trafficTracker = trafficTracker,
        notificationHelper = notificationHelper,
        dataChangeNotifier = dataChangeNotifier,
        usageStateRepository = usageStateRepository,
        usageUseCase = usageUseCase,
        timeProvider = timeProvider,
    )
