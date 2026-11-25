package com.yusuaois.stillalive.core.platform.contact

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.common.time.within
import com.yusuaois.stillalive.core.platform.locale.AppLocales
import com.yusuaois.stillalive.core.pluginapi.ContactChannel
import com.yusuaois.stillalive.core.pluginapi.ContactMessage
import com.yusuaois.stillalive.core.pluginapi.ContactResult
import kotlinx.coroutines.channels.Channel
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * Safety-check contact channel: sends one SMS through the default SIM. Returns [ContactResult.Sent] only when every
 * part's `sentIntent` reports RESULT_OK within [CONFIRM_TIMEOUT]; otherwise, or without permission or telephony,
 * [ContactResult.Unavailable].
 */
class SmsContactChannel(private val context: Context, private val logger: Logger, private val wallTime: WallTimeSource) : ContactChannel {
    override suspend fun send(message: ContactMessage): ContactResult {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return ContactResult.Unavailable("permission missing")
        }
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING)) return ContactResult.Unavailable("no SMS on this device")
        val action = "${context.packageName}.SMS_SENT.${UUID.randomUUID()}"
        val codes = Channel<Int>(Channel.UNLIMITED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                codes.trySend(resultCode)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        return try {
            val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
            val parts = sms.divideMessage(message.text.resolve(AppLocales.languageTag))
            val confirmations = ArrayList(
                parts.indices.map { i ->
                    PendingIntent.getBroadcast(
                        context, action.hashCode() + i, Intent(action).setPackage(context.packageName),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
                    )
                },
            )
            sms.sendMultipartTextMessage(message.phone, null, parts, confirmations, null)
            // The sent confirmation arrives in wall time, not in the session clock's time (a replay may run at 60x).
            val results = wallTime.within(CONFIRM_TIMEOUT) { List(parts.size) { codes.receive() } }
            when {
                results == null -> {
                    logger.warn(TAG, "SMS to the emergency contact not confirmed within ${CONFIRM_TIMEOUT.inWholeSeconds} s (blocked or no network?)")
                    ContactResult.Unavailable("not confirmed")
                }
                results.all { it == Activity.RESULT_OK } -> {
                    logger.info(TAG, "SMS to the emergency contact sent (${parts.size} part(s), confirmed)")
                    ContactResult.Sent
                }
                else -> {
                    val code = results.first { it != Activity.RESULT_OK }
                    logger.warn(TAG, "SMS to the emergency contact failed: result code $code")
                    ContactResult.Unavailable("send failed: code $code")
                }
            }
        } catch (e: Exception) {
            logger.warn(TAG, "SMS failed", e)
            ContactResult.Unavailable("send failed: ${e.javaClass.simpleName}")
        } finally {
            context.unregisterReceiver(receiver)
            codes.close()
        }
    }

    private companion object {
        const val TAG = "contact"

        /** Network sending takes seconds; ColorOS' confirmation dialog cancels itself after about 10 s. */
        val CONFIRM_TIMEOUT = 60.seconds
    }
}
