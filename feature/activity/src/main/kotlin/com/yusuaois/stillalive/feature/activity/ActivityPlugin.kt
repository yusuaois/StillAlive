package com.yusuaois.stillalive.feature.activity

import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.pluginapi.PluginContext
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import com.yusuaois.stillalive.core.pluginapi.StillAlivePlugin
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object ActivityPluginFactory : PluginFactory {
    override val manifest: PluginManifest = ActivityManifest.manifest
    override fun create(): StillAlivePlugin = ActivityPlugin()
}

/**
 * Derives `activity.motion`, `activity.intensity` and `activity.recent_steps` from the live step points.
 * Re-evaluates on each new point and arms one clock deadline (walking window falling below the threshold, or the
 * per-minute refresh while there are recent steps), so a still phone causes no work.
 */
internal class ActivityPlugin : StillAlivePlugin {
    override val manifest: PluginManifest = ActivityManifest.manifest

    private lateinit var ctx: PluginContext
    private var config = ActivityConfig()
    private val points = ArrayDeque<MetricPoint>()
    private val lock = Mutex()
    private var motion: Motion? = null
    private var intensity: Intensity? = null
    private var lastRecent: Double? = null
    private var deadline: Job? = null

    override suspend fun start(ctx: PluginContext) {
        this.ctx = ctx
        config = ActivitySettings.config(ctx.settings.values.value)
        seed()
        ctx.scope.launch { ctx.data.pointFlow(ActivityIds.STEPS).collect(::onSteps) }
        ctx.scope.launch {
            ctx.settings.values.collect {
                val updated = ActivitySettings.config(it)
                if (updated != config) {
                    config = updated
                    evaluate()
                }
            }
        }
        ctx.scope.launch { ctx.data.state(ActivityIds.SENSING).collect { evaluate() } }
    }

    /** Loads the steps of the last intensity window in minute buckets after a (re)start. */
    private suspend fun seed() {
        val now = ctx.clock.now()
        val from = now - config.intensityWindow.inWholeMilliseconds - MINUTE
        val minutes = ctx.data.query(MetricQuery(ActivityIds.STEPS, TimeRange.Absolute(from, now + 1), bucket = Bucket.MINUTE, agg = Aggregation.SUM))
        minutes.buckets.forEach { b -> b.value?.takeIf { it > 0 }?.let { points.addLast(MetricPoint(ActivityIds.STEPS, b.start, it)) } }
    }

    private suspend fun onSteps(point: MetricPoint) {
        lock.withLock {
            val index = points.indexOfLast { it.at <= point.at } + 1
            points.add(index, point)
        }
        evaluate()
    }

    private suspend fun evaluate() = lock.withLock {
        val now = ctx.clock.now()
        val walkFrom = now - config.walkingWindow.inWholeMilliseconds
        val intensityFrom = now - config.intensityWindow.inWholeMilliseconds
        while (points.isNotEmpty() && points.first().at < minOf(walkFrom, intensityFrom)) points.removeFirst()
        val walkSteps = points.filter { it.at in walkFrom..now }.sumOf { it.value }
        val recentSteps = points.filter { it.at in intensityFrom..now }.sumOf { it.value }

        val sensing = ctx.data.state(ActivityIds.SENSING).value.value == SENSING_RUNNING
        val newMotion = if (!sensing && walkSteps == 0.0) null else ActivityRules.motion(walkSteps, config)
        if (newMotion != motion) {
            ctx.states.set(ActivityIds.MOTION, newMotion?.name, now)
            motion = newMotion
        }
        val newIntensity = ActivityRules.intensity(recentSteps, config)
        if (newIntensity != intensity) {
            ctx.states.set(ActivityIds.INTENSITY, newIntensity.name, now)
            intensity = newIntensity
        }
        if (recentSteps != lastRecent) {
            ctx.metrics.push(ActivityIds.RECENT_STEPS, recentSteps, now)
            lastRecent = recentSteps
        }
        rearm(now, walkFrom, walkSteps, recentSteps)
    }

    private fun rearm(now: Long, walkFrom: Long, walkSteps: Double, recentSteps: Double) {
        deadline?.cancel()
        deadline = null
        val candidates = mutableListOf<Long>()
        if (motion == Motion.WALKING) {
            var left = walkSteps
            for (p in points) {
                if (p.at < walkFrom) continue
                left -= p.value
                if (left < config.walkingMinSteps) {
                    candidates += p.at + config.walkingWindow.inWholeMilliseconds + 1
                    break
                }
            }
        }
        if (recentSteps > 0) candidates += now + ActivityDefaults.INTENSITY_REFRESH.inWholeMilliseconds
        val next = candidates.filter { it > now }.minOrNull() ?: return
        deadline = ctx.scope.launch {
            ctx.clock.awaitUntil(next)
            deadline = null
            evaluate()
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val SENSING_RUNNING = "RUNNING"
    }
}

/** Self-registration: adding this module as a dependency of :app is enough for the host to discover the plugin. */
@Module
@InstallIn(SingletonComponent::class)
object ActivityPluginModule {
    @Provides
    @IntoSet
    fun provideActivityPluginFactory(): PluginFactory = ActivityPluginFactory
}
