package com.yusuaois.stillalive.feature.export

import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.EnumOption
import com.yusuaois.stillalive.core.pluginapi.SessionRealm
import com.yusuaois.stillalive.core.pluginapi.SettingField
import com.yusuaois.stillalive.core.pluginapi.SettingsSchema
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** IDs of the export namespace. */
object ExportIds {
    val STATUS = StateId("export.status")
    val BACKLOG = MetricId("export.backlog")
    val BATCH_SENT = EventType("export.batch_sent")
    const val ACTION_CLEAR = "clear_queue"

    /** Topics of the ThingsBoard MQTT device API. */
    const val TELEMETRY_TOPIC = "v1/devices/me/telemetry"
    const val ATTRIBUTES_TOPIC = "v1/devices/me/attributes"
}

/** Values of the `export.status` state. */
enum class ExportStatus { OFF, NOT_SET_UP, CONNECTING, CONNECTED }

/** Default values of the exporter, defined in one place. */
object ExportDefaults {
    const val ENABLED = false
    /** The development machine as seen from the Android emulator. */
    const val BROKER_HOST = "10.0.2.2"
    const val BROKER_PORT = 1883
    const val BUCKET_MINUTES = "15"
    val BUCKET_OPTIONS = listOf("1", "5", "15", "30", "60")

    val MAX_BACKLOG: Duration = 7.days
    const val MAX_BUCKETS_PER_MESSAGE = 60
    val TICK: Duration = 1.minutes
    const val SCHEMA = 1
}

object ExportSettings {
    const val ENABLED = "enabled"
    const val BROKER_HOST = "broker_host"
    const val BROKER_PORT = "broker_port"
    const val ACCESS_TOKEN = "access_token"
    const val DEMO_ACCESS_TOKEN = "demo_access_token"
    const val DEPARTMENT = "department"
    const val BUCKET = "bucket_minutes"

    private fun t(en: String, de: String, zh: String) = LocalizedText.of(en, de, zh)

    val schema = SettingsSchema(
        listOf(
            SettingField.BoolField(
                ENABLED, t("Send to the company dashboard", "An das Firmen-Dashboard senden", "发送到企业看板"),
                help = t("Off by default. Turning it off stops sending and clears the queue.", "Standardmäßig aus. Ausschalten beendet das Senden und leert die Warteschlange.", "默认关闭。关闭后停止发送并清空队列。"),
                default = ExportDefaults.ENABLED,
            ),
            SettingField.TextField(
                BROKER_HOST, t("Server (MQTT broker)", "Server (MQTT-Broker)", "服务器（MQTT broker）"),
                help = t("Host name or IP address of the company's ThingsBoard.", "Hostname oder IP-Adresse des ThingsBoard der Firma.", "公司 ThingsBoard 的主机名或 IP 地址。"),
                default = ExportDefaults.BROKER_HOST, maxLength = 253, pattern = "[A-Za-z0-9.-]{1,253}",
            ),
            SettingField.IntField(BROKER_PORT, t("Port", "Port", "端口"), default = ExportDefaults.BROKER_PORT, min = 1, max = 65_535),
            SettingField.TextField(
                ACCESS_TOKEN, t("Device access token", "Zugangstoken des Geräts", "设备访问令牌"),
                help = t("From the company; identifies this phone by its code (e.g. P1), not by your name.", "Von der Firma; kennzeichnet dieses Handy mit seinem Code (z. B. P1), nicht mit deinem Namen.", "由公司提供；用代号（例如 P1）标识这部手机，而不是你的名字。"),
                default = "", maxLength = 64, pattern = "[A-Za-z0-9_-]{0,64}", secret = true,
            ),
            SettingField.TextField(
                DEMO_ACCESS_TOKEN, t("Access token of the demo device", "Zugangstoken des Demo-Geräts", "演示设备的访问令牌"),
                help = t("Used while a replay runs, so that demo data never reach your own device.", "Gilt während einer Wiedergabe, damit Demodaten nie auf dein eigenes Gerät gelangen.", "回放期间使用，这样演示数据绝不会发到你自己的设备。"),
                default = "", maxLength = 64, pattern = "[A-Za-z0-9_-]{0,64}", secret = true,
            ),
            SettingField.TextField(
                DEPARTMENT, t("Department", "Abteilung", "部门"),
                help = t("Sent as a device attribute; the dashboard shows departments only.", "Wird als Geräteattribut gesendet; das Dashboard zeigt nur Abteilungen.", "作为设备属性发送；看板只显示部门。"),
                default = "", maxLength = 32, pattern = "[A-Za-z0-9 _-]{0,32}",
            ),
            SettingField.EnumField(
                BUCKET, t("Time bucket", "Zeitabschnitt", "时间段"),
                help = t("One message after each bucket; 1 min is for demonstrations.", "Eine Nachricht nach jedem Abschnitt; 1 min ist für Vorführungen.", "每个时间段结束后发送一条消息；1 分钟用于演示。"),
                default = ExportDefaults.BUCKET_MINUTES,
                options = ExportDefaults.BUCKET_OPTIONS.map { EnumOption(it, t("$it min", "$it min", "$it 分钟")) },
            ),
        ),
    )

    fun config(v: SettingsValues) = ExportConfig(
        enabled = v.bool(ENABLED),
        host = v.string(BROKER_HOST),
        port = v.int(BROKER_PORT),
        token = v.string(ACCESS_TOKEN),
        demoToken = v.string(DEMO_ACCESS_TOKEN),
        department = v.string(DEPARTMENT).trim(),
        bucket = v.string(BUCKET).toInt().minutes,
    )
}

data class ExportConfig(
    val enabled: Boolean = ExportDefaults.ENABLED,
    val host: String = ExportDefaults.BROKER_HOST,
    val port: Int = ExportDefaults.BROKER_PORT,
    val token: String = "",
    val demoToken: String = "",
    val department: String = "",
    val bucket: Duration = ExportDefaults.BUCKET_MINUTES.toInt().minutes,
) {
    /** Returns the device token for [realm]; live and replay data go to different ThingsBoard devices. */
    fun tokenFor(realm: SessionRealm): String = if (realm == SessionRealm.REPLAY) demoToken else token

    /** True when host, token for [realm] and department are filled in. */
    fun isSetUp(realm: SessionRealm): Boolean = host.isNotBlank() && tokenFor(realm).isNotBlank() && department.isNotBlank()
}
