package com.yusuaois.stillalive.core.platform.notify

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.yusuaois.stillalive.core.platform.R
import com.yusuaois.stillalive.core.platform.locale.AppLocales

/**
 * Full-screen safety-check alarm over the lock screen: loops the alarm sound and vibration itself until answered, and
 * closes when its notification is gone. The button sends the "I'm OK" action to [ReminderActionReceiver]. Plain views.
 */
class SafetyAlertActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val watch = object : Runnable {
        override fun run() {
            if (!notificationShown()) finish() else handler.postDelayed(this, WATCH_MS)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocales.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        render(intent)
        ring()
        handler.postDelayed(watch, WATCH_MS)
    }

    override fun onDestroy() {
        handler.removeCallbacks(watch)
        silence()
        super.onDestroy()
    }

    /** The alarm's notification is still there: the check is still waiting for an answer. */
    private fun notificationShown(): Boolean {
        val id = intent.getIntExtra(ReminderActionReceiver.EXTRA_NOTIFICATION_ID, -1)
        if (id == -1) return true
        return getSystemService(NotificationManager::class.java)?.activeNotifications?.any { it.id == id } ?: true
    }

    private fun ring() {
        val alarm = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        player = uri?.let {
            runCatching {
                MediaPlayer().apply {
                    setAudioAttributes(alarm)
                    setDataSource(this@SafetyAlertActivity, it)
                    isLooping = true
                    prepare()
                    start()
                }
            }.getOrNull()
        }
        vibrator = (if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java)?.defaultVibrator else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java))
            ?.takeIf { it.hasVibrator() }
            ?.also { @Suppress("DEPRECATION") it.vibrate(VibrationEffect.createWaveform(VIBRATION, 0), alarm) }
    }

    private fun silence() {
        player?.runCatching { stop(); release() }
        player = null
        vibrator?.cancel()
        vibrator = null
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        render(intent)
    }

    private fun render(intent: Intent) {
        val pad = (24 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(0xFFB3261E.toInt())
        }
        layout.addView(
            TextView(this).apply {
                text = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.safety_alert_title)
                textSize = 34f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFFFFFFFF.toInt())
                gravity = Gravity.CENTER
            },
        )
        layout.addView(
            TextView(this).apply {
                text = intent.getStringExtra(EXTRA_BODY).orEmpty()
                textSize = 20f
                setTextColor(0xFFFFFFFF.toInt())
                gravity = Gravity.CENTER
                setPadding(0, pad, 0, pad * 2)
            },
        )
        layout.addView(
            Button(this).apply {
                text = intent.getStringExtra(EXTRA_BUTTON) ?: getString(R.string.safety_alert_ok)
                textSize = 28f
                tag = "safety_alert_ok"
                setOnClickListener { answer(intent) }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (96 * resources.displayMetrics.density).toInt()),
        )
        setContentView(layout)
    }

    private fun answer(source: Intent) {
        val broadcast = Intent(this, ReminderActionReceiver::class.java)
            .setAction(ReminderActionReceiver.ACTION_INVOKE)
            .putExtra(ReminderActionReceiver.EXTRA_REMINDER_ID, source.getStringExtra(ReminderActionReceiver.EXTRA_REMINDER_ID))
            .putExtra(ReminderActionReceiver.EXTRA_ACTION_ID, source.getStringExtra(ReminderActionReceiver.EXTRA_ACTION_ID))
            .putExtra(ReminderActionReceiver.EXTRA_REALM, source.getStringExtra(ReminderActionReceiver.EXTRA_REALM))
            .putExtra(ReminderActionReceiver.EXTRA_NOTIFICATION_ID, source.getIntExtra(ReminderActionReceiver.EXTRA_NOTIFICATION_ID, -1))
        silence()
        sendBroadcast(broadcast)
        finish()
    }

    companion object {
        const val EXTRA_TITLE = "title"
        const val EXTRA_BODY = "body"
        const val EXTRA_BUTTON = "button"
        private const val WATCH_MS = 1_000L
        private val VIBRATION = longArrayOf(0, 800, 400, 800, 400)
    }
}
