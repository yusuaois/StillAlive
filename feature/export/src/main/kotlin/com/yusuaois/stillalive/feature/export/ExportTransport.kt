package com.yusuaois.stillalive.feature.export

import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.future.await
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Where and as whom to connect; ThingsBoard authenticates a device by its access token as the MQTT user name. */
data class BrokerConfig(val host: String, val port: Int, val token: String)

/**
 * The exporter's broker connection. Implementations reconnect by themselves with a backoff; [publish] reports
 * whether the broker acknowledged the message (QoS 1).
 */
interface ExportTransport {
    val connected: StateFlow<Boolean>

    /** Starts connecting to [config] (replaces an earlier connection). */
    suspend fun connect(config: BrokerConfig)

    /** Publishes with QoS 1; true once the broker acknowledged it, false if the connection failed meanwhile. */
    suspend fun publish(topic: String, payload: String): Boolean

    suspend fun disconnect()
}

/**
 * MQTT 3.1.1 over plain TCP with the HiveMQ client: QoS 1, clean session, keep-alive 60 s, reconnect backoff 1 s to
 * 2 min. No TLS on the local network; a real deployment uses MQTTS on port 8883. The backoff runs on wall time inside
 * the client, as transport infrastructure rather than business timing.
 */
class HiveMqTransport : ExportTransport {
    private val state = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = state.asStateFlow()

    @Volatile
    private var client: Mqtt3AsyncClient? = null

    override suspend fun connect(config: BrokerConfig) {
        disconnect()
        val holder = arrayOfNulls<Mqtt3AsyncClient>(1)
        val c = MqttClient.builder()
            .useMqttVersion3()
            .identifier("stillalive-${UUID.randomUUID()}")
            .serverHost(config.host)
            .serverPort(config.port)
            .automaticReconnect().initialDelay(1, TimeUnit.SECONDS).maxDelay(120, TimeUnit.SECONDS).applyAutomaticReconnect()
            .addConnectedListener { if (client === holder[0]) state.value = true }
            .addDisconnectedListener { ctx ->
                if (client === holder[0]) state.value = false
                else ctx.reconnector.reconnect(false)
            }
            .simpleAuth().username(config.token).applySimpleAuth()
            .buildAsync()
        holder[0] = c
        client = c
        c.connectWith().cleanSession(true).keepAlive(60).send()
    }

    override suspend fun publish(topic: String, payload: String): Boolean {
        val c = client ?: return false
        return try {
            c.publishWith().topic(topic).qos(MqttQos.AT_LEAST_ONCE).payload(payload.toByteArray(Charsets.UTF_8)).send().await()
            true
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun disconnect() {
        val c = client ?: return
        client = null
        state.value = false
        try {
            c.disconnect().await()
        } catch (e: Exception) {
        }
    }
}
