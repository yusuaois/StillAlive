package com.yusuaois.stillalive.di

import android.content.Context
import com.yusuaois.stillalive.core.common.AppDispatchers
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.database.ConfigStores
import com.yusuaois.stillalive.core.database.Databases
import com.yusuaois.stillalive.core.database.RoomRealmStoresFactory
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.isUsable
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.permissions.AndroidPermissionManager
import com.yusuaois.stillalive.core.permissions.PermissionManager
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.diagnostics.DeviceCheck
import com.yusuaois.stillalive.core.platform.diagnostics.LongRunTest
import com.yusuaois.stillalive.core.platform.notify.AndroidNotificationPresenter
import com.yusuaois.stillalive.core.platform.recording.ContextSignalSource
import com.yusuaois.stillalive.core.platform.recording.CuePlayer
import com.yusuaois.stillalive.core.platform.recording.ProtocolStore
import com.yusuaois.stillalive.core.platform.recording.RecordingManager
import com.yusuaois.stillalive.core.platform.sensors.AndroidSensorSource
import com.yusuaois.stillalive.core.platform.service.ServiceNotifications
import com.yusuaois.stillalive.core.platform.work.WorkManagerWakeupScheduler
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.runtime.DashboardService
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeEnvironment
import com.yusuaois.stillalive.core.runtime.ScriptService
import com.yusuaois.stillalive.core.runtime.StoredRecognitionSettings
import com.yusuaois.stillalive.core.runtime.history.SyntheticHistorySimulator
import com.yusuaois.stillalive.infra.AssetModels
import com.yusuaois.stillalive.infra.AssetReplayCatalog
import com.yusuaois.stillalive.infra.LogcatLogger
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.time.ZoneId
import java.util.UUID
import javax.inject.Qualifier
import javax.inject.Singleton

/** Process-wide scope for work that must outlive screens (realm switches, the runtime). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

/** Wires the domain runtime to its Android adapters. */
@Module
@InstallIn(SingletonComponent::class)
object RuntimeModule {

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun provideLogger(): Logger = LogcatLogger()

    @Provides
    @Singleton
    fun provideConfigStores(@ApplicationContext context: Context, @ApplicationScope scope: CoroutineScope, dispatchers: AppDispatchers) =
        ConfigStores(context, scope, dispatchers.serial("script-log"))

    @Provides
    @Singleton
    fun provideAssetModels(@ApplicationContext context: Context) = AssetModels(context.assets)

    @Provides
    @Singleton
    fun provideAppState(@ApplicationContext context: Context) = AppState(context)

    @Provides
    @Singleton
    fun providePresenter(@ApplicationContext context: Context, logger: Logger) = AndroidNotificationPresenter(context, logger)

    @Provides
    @Singleton
    fun providePermissionManager(@ApplicationContext context: Context, presenter: AndroidNotificationPresenter): PermissionManager =
        AndroidPermissionManager(context, presenter::notificationsEnabled) { AndroidNotificationPresenter.canUseFullScreenIntent(context) }

    @Provides
    @Singleton
    fun provideSensorSource(@ApplicationContext context: Context, clock: Clock, logger: Logger, permissions: PermissionManager) =
        AndroidSensorSource(context, clock, logger) { permissions.status.value[Capability.ACTIVITY_RECOGNITION]?.isUsable == true }

    @Provides
    @Singleton
    fun provideServiceNotifications(@ApplicationContext context: Context) = ServiceNotifications(context)

    @Provides
    @Singleton
    fun provideRecordingManager(
        @ApplicationContext context: Context,
        controller: RuntimeController,
        clock: Clock,
        source: AndroidSensorSource,
        wallTime: WallTimeSource,
        logger: Logger,
        @ApplicationScope scope: CoroutineScope,
    ) = RecordingManager(context, controller, clock, source, CuePlayer(context, logger), ContextSignalSource(context, clock, wallTime, logger), logger, scope)

    @Provides
    @Singleton
    fun provideProtocolStore(@ApplicationContext context: Context, logger: Logger) = ProtocolStore(context, logger)

    @Provides
    @Singleton
    fun provideDeviceCheck(@ApplicationContext context: Context, clock: Clock, wallTime: WallTimeSource, logger: Logger) =
        DeviceCheck(context, clock, wallTime, logger)

    @Provides
    @Singleton
    fun provideLongRunTest(
        @ApplicationContext context: Context,
        controller: RuntimeController,
        clock: Clock,
        appState: AppState,
        deviceCheck: DeviceCheck,
        logger: Logger,
        @ApplicationScope scope: CoroutineScope,
    ) = LongRunTest(context, controller, clock, appState, deviceCheck, logger, scope)

    @Provides
    @Singleton
    fun provideEnvironment(
        @ApplicationContext context: Context,
        @ApplicationScope scope: CoroutineScope,
        plugins: Set<@JvmSuppressWildcards PluginFactory>,
        config: ConfigStores,
        models: AssetModels,
        appState: AppState,
        presenter: AndroidNotificationPresenter,
        permissions: PermissionManager,
        clock: Clock,
        dispatchers: AppDispatchers,
        wallTime: WallTimeSource,
        logger: Logger,
    ): RuntimeEnvironment = Databases.settings(context, scope).let { settingsStore ->
      val recognition = StoredRecognitionSettings(settingsStore, scope)
      RuntimeEnvironment(
        storage = RoomRealmStoresFactory(context),
        plugins = { plugins.sortedBy { it.manifest.id.value } },
        settingsStore = settingsStore,
        dashboard = config.dashboard,
        enablement = config.enablement,
        capabilities = permissions.status,
        presenter = presenter,
        liveClock = clock,
        zone = ZoneId::systemDefault,
        pipelineFactory = { realm -> models.pipeline(realm, recognition) },
        modelId = models::modelId,
        replayCatalog = AssetReplayCatalog(context.assets),
        dispatchers = dispatchers,
        wallTime = wallTime,
        logger = logger,
        idGenerator = { UUID.randomUUID().toString() },
        liveWakeup = WorkManagerWakeupScheduler(context, clock) { appState.sensingEnabled.value },
        scripts = config.scripts,
        scriptLogs = config.scriptLogs,
        historySimulator = SyntheticHistorySimulator(),
        contacts = com.yusuaois.stillalive.core.platform.contact.SmsContactChannel(context, logger, wallTime),
      )
    }

    @Provides
    @Singleton
    fun provideRuntimeController(env: RuntimeEnvironment, @ApplicationScope scope: CoroutineScope) = RuntimeController(env, scope)

    @Provides
    @Singleton
    fun provideScriptService(env: RuntimeEnvironment, controller: RuntimeController) = ScriptService(env, controller)

    @Provides
    @Singleton
    fun provideDashboardService(config: ConfigStores, controller: RuntimeController, @ApplicationScope scope: CoroutineScope) =
        DashboardService(config.dashboard, controller, scope)
}
