package com.yusuaois.stillalive.di

import com.yusuaois.stillalive.core.common.AppDispatchers
import com.yusuaois.stillalive.core.common.DefaultAppDispatchers
import com.yusuaois.stillalive.core.common.time.SystemClock
import com.yusuaois.stillalive.core.common.time.SystemWallTimeSource
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.scripting.JsEngineProbe
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Process-wide bindings; session-scoped objects (realm, virtual clock, …) come from the runtime. */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideClock(): Clock = SystemClock()

    @Provides
    @Singleton
    fun provideWallTimeSource(): WallTimeSource = SystemWallTimeSource()

    @Provides
    @Singleton
    fun provideDispatchers(): AppDispatchers = DefaultAppDispatchers()

    @Provides
    fun provideJsEngineProbe(wallTime: WallTimeSource): JsEngineProbe = JsEngineProbe(wallTime)
}
