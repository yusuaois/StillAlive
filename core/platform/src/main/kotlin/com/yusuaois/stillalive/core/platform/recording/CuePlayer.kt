package com.yusuaois.stillalive.core.platform.recording

import android.content.Context
import android.content.res.Configuration
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.platform.R
import com.yusuaois.stillalive.core.platform.locale.AppLocales
import com.yusuaois.stillalive.core.sensing.recording.ProtocolCue
import com.yusuaois.stillalive.core.sensing.recording.ProtocolStep
import java.util.Locale

/**
 * Plays protocol cues as vibration (alarm usage, so it works with the screen off and in silent mode) and optional
 * speech in the app language, falling back to English without a matching voice and to vibration only without TTS.
 */
class CuePlayer(private val context: Context, private val logger: Logger) {
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var closing = false
    private val pending = java.util.concurrent.atomic.AtomicInteger(0)
    private var voice = true

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    }

    @Volatile private var speech: Context = AppLocales.localized(context)
    private val language: String get() = speech.resources.configuration.locales[0].toLanguageTag()

    @Synchronized
    fun open(voiceEnabled: Boolean) {
        voice = voiceEnabled
        closing = false
        if (!voiceEnabled || tts != null) return
        speech = AppLocales.localized(context)
        tts = TextToSpeech(context) { status ->
            val engine = tts ?: return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) {
                logger.warn(TAG, "No text-to-speech engine: vibration only")
                return@TextToSpeech
            }
            val result = engine.setLanguage(Locale.forLanguageTag(language))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                logger.info(TAG, "No voice for $language: cues in English")
                engine.setLanguage(Locale.ENGLISH)
                speech = context.createConfigurationContext(Configuration().apply { setLocale(Locale.ENGLISH) })
            }
            engine.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { pending.decrementAndGet(); if (closing) shutdownIfIdle() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { pending.decrementAndGet(); if (closing) shutdownIfIdle() }
            })
            ttsReady = true
            logger.info(TAG, "Text-to-speech ready (${engine.voice?.locale})")
        }
    }

    /** Releases the voice once the last announcement has been spoken. */
    fun closeWhenIdle() {
        closing = true
        shutdownIfIdle()
    }

    @Synchronized
    private fun shutdownIfIdle() {
        val engine = tts ?: return
        if (!closing || (ttsReady && pending.get() > 0)) return
        ttsReady = false
        engine.shutdown()
        tts = null
    }

    fun play(cue: ProtocolCue) {
        vibrate(
            when (cue) {
                is ProtocolCue.Start -> longArrayOf(0, 250, 150, 250)
                is ProtocolCue.Prepare -> longArrayOf(0, 500)
                is ProtocolCue.Upcoming -> longArrayOf(0, 120)
                ProtocolCue.Paused, ProtocolCue.Resumed -> longArrayOf(0, 120, 120, 120)
                is ProtocolCue.Finished -> longArrayOf(0, 300, 150, 300, 150, 300)
            },
        )
        if (voice) speak(text(cue), flush = cue is ProtocolCue.Start || cue is ProtocolCue.Finished)
    }

    private fun text(cue: ProtocolCue): String {
        val r = speech.resources
        return when (cue) {
            is ProtocolCue.Prepare -> r.getQuantityString(R.plurals.cue_prepare, cue.seconds, title(cue.step), cue.step.instruction.resolve(language), cue.seconds)
            is ProtocolCue.Start -> buildString {
                append(r.getString(R.string.cue_start, title(cue.step)))
                if (cue.step.prepareSeconds == 0) append(' ').append(cue.step.instruction.resolve(language))
                append(' ').append(duration(cue.step))
            }
            is ProtocolCue.Upcoming -> r.getQuantityString(R.plurals.cue_upcoming, cue.inSeconds, cue.inSeconds, title(cue.step))
            ProtocolCue.Paused -> r.getString(R.string.cue_paused)
            ProtocolCue.Resumed -> r.getString(R.string.cue_resumed)
            is ProtocolCue.Finished -> r.getString(if (cue.completed) R.string.cue_finished else R.string.cue_stopped)
        }
    }

    private fun title(step: ProtocolStep) = step.label.resolve(language)

    private fun duration(step: ProtocolStep): String {
        val r = speech.resources
        val count = step.countSteps
        return when {
            count != null -> r.getQuantityString(R.plurals.cue_count_steps, count, count)
            step.seconds % 60 == 0 -> r.getQuantityString(R.plurals.cue_minutes, step.seconds / 60, step.seconds / 60)
            else -> r.getQuantityString(R.plurals.cue_seconds, step.seconds, step.seconds)
        }
    }

    private fun speak(text: String, flush: Boolean) {
        val engine = tts?.takeIf { ttsReady } ?: return
        // a flush drops queued utterances without onDone: count only what can still finish
        if (flush) pending.set(0)
        pending.incrementAndGet()
        if (engine.speak(text, if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "cue-${System.identityHashCode(text)}") != TextToSpeech.SUCCESS) {
            pending.decrementAndGet()
        }
    }

    private fun vibrate(pattern: LongArray) {
        val v = vibrator?.takeIf { it.hasVibrator() } ?: return
        val effect = VibrationEffect.createWaveform(pattern, -1)
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            }
        } catch (e: RuntimeException) {
            logger.warn(TAG, "Vibration failed", e)
        }
    }

    private companion object {
        const val TAG = "recording"
    }
}
