package com.yusuaois.stillalive.feature.export

import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.FieldSpec
import com.yusuaois.stillalive.core.model.data.FieldType
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.Resolution
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StateValue
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.data.ValueType
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.PluginManifest

/** Manifest of the exporter: its backlog metric, status state, sent event and settings. */
object ExportManifest {
    val ID = PluginId("export")
    private fun t(en: String, de: String, zh: String) = LocalizedText.of(en, de, zh)

    val manifest = PluginManifest(
        id = ID,
        displayName = t("Company dashboard export", "Export an das Firmen-Dashboard", "企业看板导出"),
        version = "1.0.0",
        description = t(
            "Off by default. When switched on, sends totals per time bucket — steps, walking and sedentary minutes, drinks, reminder rounds and the goal completion — to the company's ThingsBoard over MQTT. Never raw sensor data, the current activity, single drinks or your name.",
            "Standardmäßig aus. Eingeschaltet sendet er Summen pro Zeitabschnitt – Schritte, Geh- und Sitzminuten, Getrunkenes, Erinnerungsrunden und die Zielerreichung – per MQTT an das ThingsBoard der Firma. Nie Sensor-Rohdaten, die aktuelle Aktivität, einzelne Getränke oder deinen Namen.",
            "默认关闭。开启后按时间段通过 MQTT 向公司的 ThingsBoard 发送汇总数据——步数、行走和久坐分钟数、喝水量、提醒轮次和目标完成度。绝不发送原始传感器数据、当前活动、单次喝水记录或你的名字。",
        ),
        kind = PluginKind.EXPORTER,
        requiredCapabilities = setOf(Capability.NETWORK),
        metrics = listOf(
            MetricDescriptor(
                ExportIds.BACKLOG, t("Export queue", "Export-Warteschlange", "导出队列"),
                t("Closed time buckets not yet acknowledged by the server", "Abgeschlossene Zeitabschnitte, die der Server noch nicht bestätigt hat", "已结束但服务器尚未确认的时间段"),
                Units.COUNT, ValueType.GAUGE, setOf(Aggregation.LAST, Aggregation.MAX), Aggregation.LAST, Resolution.PerEvent, MetricSource.Points, ID,
            ),
        ),
        states = listOf(
            StateDescriptor(
                ExportIds.STATUS, t("Export", "Export", "导出"), t("State of the company dashboard export", "Zustand des Exports an das Firmen-Dashboard", "企业看板导出的状态"),
                listOf(
                    StateValue(ExportStatus.OFF.name, t("Off", "Aus", "关闭"), colorHint = "neutral"),
                    StateValue(ExportStatus.NOT_SET_UP.name, t("Server, token or department missing", "Server, Token oder Abteilung fehlt", "缺少服务器、令牌或部门"), colorHint = "warning"),
                    StateValue(ExportStatus.CONNECTING.name, t("Connecting — data wait in the queue", "Verbinde – Daten warten in der Warteschlange", "正在连接——数据在队列中等待"), colorHint = "warning"),
                    StateValue(ExportStatus.CONNECTED.name, t("Connected", "Verbunden", "已连接")),
                ),
                owner = ID,
            ),
        ),
        events = listOf(
            EventDescriptor(
                ExportIds.BATCH_SENT, t("Export sent", "Export gesendet", "已发送导出"), t("The server acknowledged a message with time buckets", "Der Server hat eine Nachricht mit Zeitabschnitten bestätigt", "服务器确认了一条包含时间段的消息"),
                listOf(FieldSpec("from", FieldType.LONG, Units.EPOCH_MILLISECOND), FieldSpec("to", FieldType.LONG, Units.EPOCH_MILLISECOND), FieldSpec("buckets", FieldType.INT, Units.COUNT)),
                ID,
            ),
        ),
        settings = ExportSettings.schema,
    )
}
