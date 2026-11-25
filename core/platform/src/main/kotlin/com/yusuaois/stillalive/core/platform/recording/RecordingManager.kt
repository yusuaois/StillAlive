package com.yusuaois.stillalive.core.platform.recording

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.platform.sensors.AndroidSensorSource
import com.yusuaois.stillalive.core.runtime.FrameTap
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.sensing.recording.ContextTimeline
import com.yusuaois.stillalive.core.sensing.recording.FrameHoldback
import com.yusuaois.stillalive.core.sensing.recording.LabelTimeline
import com.yusuaois.stillalive.core.sensing.recording.PhoneLocation
import com.yusuaois.stillalive.core.sensing.recording.ProtocolCue
import com.yusuaois.stillalive.core.sensing.recording.ProtocolProgress
import com.yusuaois.stillalive.core.sensing.recording.ProtocolRunner
import com.yusuaois.stillalive.core.sensing.recording.ProtocolSegment
import com.yusuaois.stillalive.core.sensing.recording.RecordingLabels
import com.yusuaois.stillalive.core.sensing.recording.RecordingMetadata
import com.yusuaois.stillalive.core.sensing.recording.RecordingMode
import com.yusuaois.stillalive.core.sensing.recording.RecordingProtocol
import com.yusuaois.stillalive.core.sensing.recording.RecordingSidecar
import com.yusuaois.stillalive.core.sensing.recording.RecordingWriter
import com.yusuaois.stillalive.core.sensing.recording.SidecarDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedWriter
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A recording on disk: the CSV of frames and its JSON sidecar. */
data class RecordingFile(val csv: File, val sidecar: File) {
    val name: String get() = csv.nameWithoutExtension
    val sizeBytes: Long get() = csv.length()
}

data class ActiveRecording(
    val file: RecordingFile,
    val startedAt: Long,
    val rows: Long,
    val labels: RecordingLabels,
    val mode: RecordingMode,
    val metadata: RecordingMetadata?,
    val protocol: RecordingProtocol?,
    val progress: ProtocolProgress?,
)

/** The last finished recording (summary on the recording page). */
data class FinishedRecording(val file: RecordingFile, val mode: RecordingMode, val rows: Long, val protocolCompleted: Boolean?, val segments: List<ProtocolSegment>)

/**
 * Writes the LIVE session's frames with labels and context signals to app-private CSV files, only while the user
 * records: free (labels set by hand) or guided by a [ProtocolRunner] with [CuePlayer] cues.
 */
class RecordingManager(
    private val context: Context,
    private val controller: RuntimeController,
    private val clock: Clock,
    private val source: AndroidSensorSource,
    private val player: CuePlayer,
    private val contextSignals: ContextSignalSource,
    private val logger: Logger,
    private val scope: CoroutineScope,
) {
    private val dir = File(context.filesDir, "recordings")
    private val lock = Any()
    private val state = MutableStateFlow<ActiveRecording?>(null)
    private val finishedState = MutableStateFlow<FinishedRecording?>(null)
    private val filesState = MutableStateFlow(listFiles())
    private var writer: BufferedWriter? = null
    private var recordingWriter: RecordingWriter? = null
    private var holdback = FrameHoldback(HOLDBACK_MS)
    private var runner: ProtocolRunner? = null
    private var driver: Job? = null
    private var contextLine = ContextTimeline()
    private var contextJob: Job? = null
    private var screenOffTimeoutMs: Long? = null

    @Volatile
    private var session: RuntimeSession? = null
    private var labels = LabelTimeline()

    val active: StateFlow<ActiveRecording?> = state.asStateFlow()
    val finished: StateFlow<FinishedRecording?> = finishedState.asStateFlow()
    val files: StateFlow<List<RecordingFile>> = filesState.asStateFlow()

    init {
        scope.launch {
            controller.session.collect { current -> if (session != null && current !== session) stop() }
        }
    }

    /**
     * Starts recording on the current LIVE session: guided when [protocol] is given, otherwise free. False if there is
     * no LIVE session.
     */
    fun start(metadata: RecordingMetadata?, protocol: RecordingProtocol? = null, voice: Boolean = true): Boolean {
        val cues = synchronized(lock) {
            if (state.value != null) return true
            val live = controller.session.value?.takeIf { it.realm == Realm.LIVE } ?: return false
            dir.mkdirs()
            val startedAt = clock.now()
            val name = "rec-" + FILE_TIME.format(Instant.ofEpochMilli(startedAt).atZone(clock.zone))
            val file = RecordingFile(File(dir, "$name.csv"), File(dir, "$name.json"))
            val out = file.csv.bufferedWriter()
            recordingWriter = RecordingWriter(out).also { it.writeHeader() }
            writer = out
            labels = LabelTimeline((protocol?.transitionSeconds?.toLong() ?: 3L) * 1000)
            holdback = FrameHoldback(maxOf(HOLDBACK_MS, labels.transitionMs + 1_000))
            session = live
            contextLine = ContextTimeline()
            screenOffTimeoutMs = contextSignals.screenOffTimeoutMs()
            contextJob = contextSignals.start(contextLine, live.hub, scope)
            val mode = if (protocol != null) RecordingMode.PROTOCOL else RecordingMode.FREE
            lastCompleted = null
            state.value = ActiveRecording(file, startedAt, 0, RecordingLabels.NONE, mode, metadata, protocol, null)
            live.sensing.frameTap = FrameTap { frames, steps, screenOn ->
                synchronized(lock) {
                    val w = recordingWriter ?: return@synchronized
                    for (p in holdback.push(FrameHoldback.Pending(frames, steps, screenOn), clock.now())) {
                        w.write(p.frames, p.stepCounter, p.screenOn, labels::frameAt, contextLine::valuesAt)
                        contextLine.prune(p.frames.end)
                    }
                    state.value = state.value?.copy(rows = w.rows)
                }
            }
            val startCues = if (protocol != null) {
                player.open(voice)
                ProtocolRunner(protocol, labels).also { runner = it }.start(startedAt)
            } else emptyList()
            refreshLocked()
            logger.info(TAG, "Recording started: ${file.csv.name} (${mode.name.lowercase()}${protocol?.let { ", ${it.id}" } ?: ""})")
            startCues
        }
        onCues(cues)
        restartDriver()
        return true
    }

    /** Free recording: the labels apply from now on (also to frames the sensor hardware delivers later). */
    fun setLabels(activity: ActivityClass?, location: PhoneLocation?) = synchronized(lock) {
        val current = state.value ?: return@synchronized
        if (runner != null) return@synchronized
        labels.set(clock.now(), RecordingLabels(activity, location))
        state.value = current.copy(labels = labels.current())
        writeSidecarLocked(endedAt = null)
    }

    fun pause() = control { it.pause(clock.now()) }
    fun resume() = control { it.resume(clock.now()) }
    fun skip() = control { it.skip(clock.now()) }
    fun redo() = control { it.redo(clock.now()) }

    fun stop() {
        val cues = synchronized(lock) {
            val current = state.value ?: return
            val now = clock.now()
            val stopCues = runner?.stop(now).orEmpty()
            stopCues.filterIsInstance<ProtocolCue.Finished>().firstOrNull()?.let { lastCompleted = it.completed }
            driver?.cancel()
            driver = null
            labels.set(now, RecordingLabels.NONE)
            session?.sensing?.frameTap = null
            val w = recordingWriter
            if (w != null) for (p in holdback.drain()) w.write(p.frames, p.stepCounter, p.screenOn, labels::frameAt, contextLine::valuesAt)
            contextJob?.cancel()
            contextJob = null
            val rows = w?.rows ?: 0
            writer?.close()
            writer = null
            recordingWriter = null
            session = null
            state.value = current.copy(rows = rows)
            writeSidecarLocked(endedAt = now)
            val r = runner
            finishedState.value = FinishedRecording(current.file, current.mode, rows, if (r != null) lastCompleted ?: false else null, r?.segments().orEmpty())
            runner = null
            state.value = null
            filesState.value = listFiles()
            logger.info(TAG, "Recording stopped: ${current.file.csv.name}, $rows rows")
            stopCues
        }
        cues.forEach(player::play)
        player.closeWhenIdle()
    }

    fun delete(file: RecordingFile) {
        if (state.value?.file == file) return
        file.csv.delete()
        file.sidecar.delete()
        filesState.value = listFiles()
    }

    /** Share sheet with the CSV and its sidecar. */
    fun shareIntent(file: RecordingFile): Intent {
        val uris = arrayListOf<Uri>(uriOf(file.csv), uriOf(file.sidecar))
        val send = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setType("text/csv")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .putExtra(Intent.EXTRA_SUBJECT, file.csv.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, file.csv.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private var lastCompleted: Boolean? = null

    private fun control(action: (ProtocolRunner) -> List<ProtocolCue>) {
        val cues = synchronized(lock) {
            val r = runner ?: return
            action(r).also { refreshLocked() }
        }
        onCues(cues)
        restartDriver()
    }

    /** Waits for the runner's next deadline on the injected clock (the wake lock keeps the timers on time). */
    private fun restartDriver() {
        synchronized(lock) {
            driver?.cancel()
            driver = scope.launch {
                while (isActive) {
                    val deadline = synchronized(lock) { runner?.nextDeadline() } ?: break
                    clock.awaitUntil(deadline)
                    val cues = synchronized(lock) { runner?.advance(clock.now())?.also { refreshLocked() } } ?: break
                    onCues(cues)
                }
            }
        }
    }

    private fun onCues(cues: List<ProtocolCue>) {
        if (cues.isEmpty()) return
        cues.forEach(player::play)
        val finished = cues.filterIsInstance<ProtocolCue.Finished>().firstOrNull()
        if (finished != null) {
            lastCompleted = finished.completed
            if (finished.completed) scope.launch { stopAfterFinish() }
        }
    }

    /** The protocol ran out: stop the recording (the runner already said "complete"). */
    private fun stopAfterFinish() {
        synchronized(lock) { runner?.let { if (!it.finished) return } }
        stop()
    }

    private fun refreshLocked() {
        val current = state.value ?: return
        state.value = current.copy(labels = labels.current(), progress = runner?.progress(clock.now()))
        writeSidecarLocked(endedAt = null)
    }

    private fun uriOf(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    private fun listFiles(): List<RecordingFile> =
        dir.listFiles { f -> f.extension == "csv" }.orEmpty().sortedByDescending { it.name }
            .map { RecordingFile(it, File(it.parentFile, it.nameWithoutExtension + ".json")) }

    private fun writeSidecarLocked(endedAt: Long?) {
        val current = state.value ?: return
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val r = runner
        val sidecar = RecordingSidecar(
            appVersion = info,
            device = SidecarDevice(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT),
            sensors = source.sensorInfo(),
            zone = clock.zone.id,
            startedAt = current.startedAt,
            endedAt = endedAt,
            rows = recordingWriter?.rows ?: current.rows,
            mode = current.mode,
            transitionMs = labels.transitionMs,
            metadata = current.metadata,
            protocol = current.protocol,
            segments = r?.segments().orEmpty(),
            labelChanges = RecordingSidecar.changesOf(labels.changes()),
            protocolCompleted = if (r != null && r.finished) lastCompleted else null,
            screenOffTimeoutMs = screenOffTimeoutMs,
            contextSources = contextSignals.sources(),
        )
        current.file.sidecar.writeText(sidecar.encode())
    }

    private companion object {
        const val TAG = "recording"
        /** Longer than the transition margin, so that a change by hand still reaches the frames before it. */
        const val HOLDBACK_MS = 4_000L
        val FILE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)
    }
}
