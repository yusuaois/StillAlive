package com.yusuaois.stillalive.feature.export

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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import com.yusuaois.stillalive.core.model.data.ExportPeriod
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

class ExportPluginFactory(
    private val transport: () -> ExportTransport = ::HiveMqTransport,
    private val appVersion: String = ExportManifest.manifest.version,
) : PluginFactory {
    override val manifest: PluginManifest = ExportManifest.manifest
    override fun create(): StillAlivePlugin = ExportPlugin(transport, appVersion)
}

/**
 * Publishes every closed, epoch-aligned time bucket read through the export reader to ThingsBoard with QoS 1.
 * Only the cursor (end of the last acknowledged bucket) is stored; later buckets are recomputed from local data, up to
 * [ExportDefaults.MAX_BACKLOG]. One pump coroutine does the work, woken by clock ticks, settings and connection changes.
 */
internal class ExportPlugin(
    private val newTransport: () -> ExportTransport,
    private val appVersion: String,
) : StillAlivePlugin {
    override val manifest: PluginManifest = ExportManifest.manifest

    private lateinit var ctx: PluginContext
    private var config = ExportConfig()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private var transport: ExportTransport? = null
    private var broker: BrokerConfig? = null
    private var connectionJob: Job? = null
    private var tickJob: Job? = null
    private var attributesSent: String? = null

    private var cursor: Long? = null
    private val pending = ArrayDeque<ExportBucket>()
    private var status: ExportStatus? = null
    private var backlog: Int? = null

    override suspend fun start(ctx: PluginContext) {
        this.ctx = ctx
        config = ExportSettings.config(ctx.settings.values.value)
        cursor = (ctx.storage.get(CURSOR) as? JsonPrimitive)?.longOrNull
        ctx.scope.launch {
            ctx.settings.values.collect {
                config = ExportSettings.config(it)
                wake.trySend(Unit)
            }
        }
        ctx.scope.launch { ctx.export.changes().collect { wake.trySend(Unit) } }
        ctx.scope.launch { for (signal in wake) step() }
        wake.trySend(Unit)
    }

    override suspend fun stop() {
        transport?.disconnect()
    }

    private suspend fun step() {
        val c = config
        if (!c.enabled) {
            turnOff()
            return
        }
        if (!c.isSetUp(ctx.realm)) {
            closeConnection()
            setStatus(ExportStatus.NOT_SET_UP)
            return
        }
        if (tickJob == null) tickJob = ctx.scope.launch { ctx.clock.ticks(ExportDefaults.TICK).collect { wake.trySend(Unit) } }
        computeClosedBuckets(c)
        val t = ensureConnection(BrokerConfig(c.host, c.port, c.tokenFor(ctx.realm)))
        if (!t.connected.value) {
            setStatus(ExportStatus.CONNECTING)
            publishBacklog()
            return
        }
        setStatus(ExportStatus.CONNECTED)
        val attributes = ExportMessages.attributesJson(c, ctx.realm, appVersion)
        if (attributesSent != attributes && t.publish(ExportIds.ATTRIBUTES_TOPIC, attributes)) attributesSent = attributes
        sendAlerts(t)
        while (pending.isNotEmpty() && t.connected.value && config.enabled) {
            val batch = pending.take(ExportDefaults.MAX_BUCKETS_PER_MESSAGE)
            if (!t.publish(ExportIds.TELEMETRY_TOPIC, ExportMessages.telemetryJson(batch))) break
            if (pending.firstOrNull() !== batch.first()) break
            repeat(batch.size) { pending.removeFirst() }
            setCursor(batch.last().to)
            ctx.events.emit(
                ExportIds.BATCH_SENT,
                buildJsonObject {
                    put("from", batch.first().from)
                    put("to", batch.last().to)
                    put("buckets", batch.size)
                },
            )
        }
        publishBacklog()
    }

    /** Sends change-period alert values (e.g. `safetyAlertSince`) at once when they differ from the last acknowledged. */
    private suspend fun sendAlerts(t: ExportTransport) {
        for (m in ctx.export.metrics().filter { it.period == ExportPeriod.CHANGE }) {
            val value = ctx.export.current(m.id) ?: continue
            val key = ALERT_PREFIX + m.key
            if ((ctx.storage.get(key) as? JsonPrimitive)?.doubleOrNull == value) continue
            if (t.publish(ExportIds.TELEMETRY_TOPIC, ExportMessages.alertJson(ctx.clock.now(), m.key, value))) ctx.storage.set(key, JsonPrimitive(value))
        }
    }

    /** Appends every bucket that closed since the last one in the queue (or since the cursor). */
    private suspend fun computeClosedBuckets(c: ExportConfig) {
        val now = ctx.clock.now()
        val size = c.bucket.inWholeMilliseconds
        val closedUntil = floor(now, size)
        val oldest = floor(now - ExportDefaults.MAX_BACKLOG.inWholeMilliseconds, size)
        var start = cursor ?: closedUntil
        if (start % size != 0L) start = floor(start, size) + size
        if (start < oldest) start = oldest
        if (start != cursor) setCursor(start)
        while (pending.isNotEmpty() && pending.first().from < start) pending.removeFirst()
        if (pending.isNotEmpty() && (pending.first().from != start || pending.first().to - pending.first().from != size)) pending.clear()
        val metrics = ctx.export.metrics()
        var next = pending.lastOrNull()?.to ?: start
        while (next + size <= closedUntil) {
            pending += ExportMessages.read(ctx.export, next, next + size, ctx.clock.zone, metrics)
            next += size
        }
    }

    private suspend fun ensureConnection(target: BrokerConfig): ExportTransport {
        val current = transport
        if (current != null && broker == target) return current
        closeConnection()
        val t = newTransport()
        transport = t
        broker = target
        connectionJob = ctx.scope.launch { t.connected.collect { wake.trySend(Unit) } }
        t.connect(target)
        return t
    }

    private suspend fun closeConnection() {
        connectionJob?.cancel()
        connectionJob = null
        transport?.disconnect()
        transport = null
        broker = null
        attributesSent = null
    }

    /** Stops ticks and the connection and clears cursor, queue and sent alert values. */
    private suspend fun turnOff() {
        tickJob?.cancel()
        tickJob = null
        closeConnection()
        pending.clear()
        if (cursor != null) {
            cursor = null
            ctx.storage.set(CURSOR, null)
            ctx.export.metrics().filter { it.period == ExportPeriod.CHANGE }.forEach { ctx.storage.set(ALERT_PREFIX + it.key, null) }
        }
        setStatus(ExportStatus.OFF)
        publishBacklog()
    }

    private suspend fun setCursor(value: Long) {
        cursor = value
        ctx.storage.set(CURSOR, JsonPrimitive(value))
    }

    private suspend fun setStatus(value: ExportStatus) {
        if (status == value) return
        status = value
        ctx.states.set(ExportIds.STATUS, value.name, ctx.clock.now())
    }

    private suspend fun publishBacklog() {
        if (backlog == pending.size) return
        backlog = pending.size
        ctx.metrics.push(ExportIds.BACKLOG, pending.size.toDouble())
    }

    internal companion object {
        const val CURSOR = "cursor"
        const val ALERT_PREFIX = "alert_sent_"
        fun floor(t: Long, size: Long) = t - Math.floorMod(t, size)
    }
}

/** Self-registration: adding this module as a dependency of :app is enough for the host to discover the plugin. */
@Module
@InstallIn(SingletonComponent::class)
object ExportPluginModule {
    @Provides
    @IntoSet
    fun provideExportPluginFactory(): PluginFactory = ExportPluginFactory()
}
