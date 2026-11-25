package com.yusuaois.stillalive.core.permissions

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Android [PermissionManager]. Notification and full-screen state come from `:core:platform`, the only module that
 * talks to the notification manager; request bookkeeping (times asked, permanent denial) lives in private prefs.
 */
class AndroidPermissionManager(
    private val context: Context,
    private val notificationsEnabled: () -> Boolean,
    private val fullScreenAllowed: () -> Boolean = { true },
) : PermissionManager {

    private val prefs = context.getSharedPreferences("permissions", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(PermissionLogic.status(facts()))

    override val status: StateFlow<Map<Capability, CapabilityStatus>> = state.asStateFlow()

    override fun refresh() {
        state.value = PermissionLogic.status(facts())
    }

    override fun rationale(capability: Capability): LocalizedText = RATIONALES.getValue(capability)

    override fun request(capability: Capability): CapabilityRequest = PermissionLogic.request(capability, facts())

    override fun onRequesting(permission: String, activity: Activity) {
        prefs.edit {
            putInt(askedKey(permission), prefs.getInt(askedKey(permission), 0) + 1)
            putBoolean(rationaleKey(permission), ActivityCompat.shouldShowRequestPermissionRationale(activity, permission))
        }
    }

    override fun onPermissionResult(permission: String, granted: Boolean, activity: Activity) {
        val permanent = PermissionLogic.isPermanentDenial(
            granted = granted,
            timesAsked = prefs.getInt(askedKey(permission), 1),
            rationaleBefore = prefs.getBoolean(rationaleKey(permission), false),
            rationaleAfter = ActivityCompat.shouldShowRequestPermissionRationale(activity, permission),
        )
        prefs.edit { putBoolean(permanentKey(permission), permanent) }
        refresh()
    }

    override fun settingsIntent(screen: SettingsScreen): Intent = when (screen) {
        SettingsScreen.APP_NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        SettingsScreen.APP_DETAILS -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        SettingsScreen.BATTERY_OPTIMIZATION -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        SettingsScreen.FULL_SCREEN_INTENT ->
            if (Build.VERSION.SDK_INT >= 34) Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", context.packageName, null))
            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun facts(): PermissionFacts {
        val sdk = Build.VERSION.SDK_INT
        val postNotifications = sdk < 33 || granted(PermissionLogic.POST_NOTIFICATIONS)
        val activityRecognition = sdk < 29 || granted(PermissionLogic.ACTIVITY_RECOGNITION)
        return PermissionFacts(
            sdk = sdk,
            postNotificationsGranted = postNotifications,
            notificationsEnabled = notificationsEnabled(),
            activityRecognitionGranted = activityRecognition,
            ignoringBatteryOptimizations = context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true,
            notificationsPermanentlyDenied = !postNotifications && prefs.getBoolean(permanentKey(PermissionLogic.POST_NOTIFICATIONS), false),
            activityRecognitionPermanentlyDenied = !activityRecognition && prefs.getBoolean(permanentKey(PermissionLogic.ACTIVITY_RECOGNITION), false),
            sendSmsGranted = granted(PermissionLogic.SEND_SMS),
            sendSmsPermanentlyDenied = !granted(PermissionLogic.SEND_SMS) && prefs.getBoolean(permanentKey(PermissionLogic.SEND_SMS), false),
            hasTelephony = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING) ||
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY),
            fullScreenIntentAllowed = fullScreenAllowed(),
        )
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun askedKey(p: String) = "asked.$p"
    private fun rationaleKey(p: String) = "rationale.$p"
    private fun permanentKey(p: String) = "permanent.$p"

    companion object {
        val RATIONALES: Map<Capability, LocalizedText> = mapOf(
            Capability.NOTIFICATIONS to LocalizedText.of(
                "StillAlive reminds you to take breaks and to drink through notifications. Without them, reminders are only recorded, not shown.",
                "StillAlive erinnert dich per Benachrichtigung an Pausen und ans Trinken. Ohne Benachrichtigungen werden Erinnerungen nur protokolliert, aber nicht angezeigt.",
                "StillAlive 通过通知提醒你休息和喝水。没有通知权限时，提醒只会被记录，不会显示。",
            ),
            Capability.ACTIVITY_RECOGNITION to LocalizedText.of(
                "StillAlive recognises from the motion sensors whether you sit, stand or walk — Android calls this physical activity. It is also needed to keep sensing running while the app is closed. Raw sensor data never leave your phone.",
                "StillAlive erkennt mit den Bewegungssensoren, ob du sitzt, stehst oder gehst – Android nennt das körperliche Aktivität. Die Berechtigung ist auch nötig, damit die Erfassung bei geschlossener App weiterläuft. Rohdaten der Sensoren verlassen nie dein Smartphone.",
                "StillAlive 通过运动传感器识别你是坐、站还是走——Android 把这称为“身体活动”。关闭 App 后让检测继续运行也需要这项权限。原始传感器数据绝不会离开你的手机。",
            ),
            Capability.BACKGROUND_SENSING to LocalizedText.of(
                "Sensing runs as a foreground service with a permanent notification, so that sitting time is measured while the app is closed.",
                "Die Erfassung läuft als Vordergrunddienst mit dauerhafter Benachrichtigung, damit die Sitzzeit auch bei geschlossener App gemessen wird.",
                "检测作为前台服务运行，并显示一条常驻通知，这样关闭 App 后也能统计坐着的时间。",
            ),
            Capability.IGNORE_BATTERY_OPTIMIZATIONS to LocalizedText.of(
                "Optional: exempt StillAlive from battery optimisation so that reminders arrive on time.",
                "Optional: Nimm StillAlive von der Akkuoptimierung aus, damit Erinnerungen pünktlich ankommen.",
                "可选：让 StillAlive 不受电池优化限制，以便提醒按时送达。",
            ),
            Capability.HEALTH_CONNECT_HYDRATION to LocalizedText.of("Not available yet.", "Noch nicht verfügbar.", "暂不可用。"),
            Capability.SEND_ALERTS to LocalizedText.of(
                "Only for the safety check with the demo mode off: if you do not answer, StillAlive sends one SMS to your emergency contact — the time of your last sign of activity, nothing else.",
                "Nur für den Sicherheitscheck ohne Demomodus: Antwortest du nicht, schickt StillAlive eine SMS an deinen Notfallkontakt – die Zeit deines letzten Lebenszeichens, sonst nichts.",
                "仅用于关闭演示模式的安全确认：如果你没有回应，StillAlive 会给你的紧急联系人发一条短信——只包含你最后一次活动迹象的时间，没有别的内容。",
            ),
            Capability.FULL_SCREEN_ALERTS to LocalizedText.of(
                "Lets the safety check show its alarm over the lock screen. Without it, the alarm is a loud notification.",
                "Erlaubt dem Sicherheitscheck, seinen Alarm über dem Sperrbildschirm zu zeigen. Ohne diese Erlaubnis ist der Alarm eine laute Benachrichtigung.",
                "允许安全确认在锁屏上显示报警。没有这项权限时，报警是一条响亮的通知。",
            ),
            Capability.NETWORK to LocalizedText.of(
                "Only the company dashboard export uses the network, and only while you have switched it on. It sends totals per time bucket, never raw sensor data.",
                "Nur der Export an das Firmen-Dashboard nutzt das Netzwerk, und nur solange du ihn eingeschaltet hast. Er sendet Summen pro Zeitabschnitt, nie Sensor-Rohdaten.",
                "只有企业看板导出会使用网络，而且只在你开启它的时候。它按时间段发送汇总数据，绝不发送原始传感器数据。",
            ),
        )
    }
}
