package com.yusuaois.stillalive.ui.debug

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.recording.ActiveRecording
import com.yusuaois.stillalive.core.platform.recording.FinishedRecording
import com.yusuaois.stillalive.core.platform.recording.ProtocolEntry
import com.yusuaois.stillalive.core.platform.recording.ProtocolStore
import com.yusuaois.stillalive.core.platform.recording.RecordingFile
import com.yusuaois.stillalive.core.platform.recording.RecordingManager
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.sensing.recording.PhoneLocation
import com.yusuaois.stillalive.core.sensing.recording.PhoneTop
import com.yusuaois.stillalive.core.sensing.recording.PocketSide
import com.yusuaois.stillalive.core.sensing.recording.RecordingMetadata
import com.yusuaois.stillalive.core.sensing.recording.ScreenFacing
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

/** What is asked before every recording; remembered between recordings. */
data class RecordingForm(
    val guided: Boolean = true,
    val protocolId: String = ProtocolStore.DEFAULT_ID,
    val subject: String = "",
    val pocketSide: PocketSide? = null,
    val screenFacing: ScreenFacing? = null,
    val phoneTop: PhoneTop? = null,
    val trousers: String = "",
    val chair: String = "",
    val desk: String = "",
    val notes: String = "",
    val voice: Boolean = true,
) {
    /**
     * The subject code is always needed; the pocket details whenever the phone goes into a pocket ([needsPocket]:
     * free recordings and protocols with pocket steps — not the desk protocol).
     */
    fun complete(needsPocket: Boolean): Boolean =
        SUBJECT.matches(subject) && (!needsPocket || (pocketSide != null && screenFacing != null && phoneTop != null))

    fun metadata(needsPocket: Boolean) = RecordingMetadata(
        subject = subject,
        pocketSide = pocketSide.takeIf { needsPocket }, screenFacing = screenFacing.takeIf { needsPocket }, phoneTop = phoneTop.takeIf { needsPocket },
        trousers = trousers.trim().ifEmpty { null }, chair = chair.trim().ifEmpty { null }, desk = desk.trim().ifEmpty { null },
        notes = notes.trim().ifEmpty { null },
    )

    companion object {
        val SUBJECT = Regex("P[0-9]{1,2}")
    }
}

/** Guided and free recording: only with live sensing, only while switched on. */
@HiltViewModel
class RecordingViewModel @Inject constructor(
    private val recording: RecordingManager,
    private val protocolStore: ProtocolStore,
    controller: RuntimeController,
    appState: AppState,
    private val clock: Clock,
    private val wallTime: WallTimeSource,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val prefs = context.getSharedPreferences("recording_form", Context.MODE_PRIVATE)
    private val formState = MutableStateFlow(loadForm())

    val form: StateFlow<RecordingForm> = formState.asStateFlow()
    val active: StateFlow<ActiveRecording?> = recording.active
    val finished: StateFlow<FinishedRecording?> = recording.finished
    val files: StateFlow<List<RecordingFile>> = recording.files
    val protocols: StateFlow<List<ProtocolEntry>> = protocolStore.protocols
    val canRecord: StateFlow<Boolean> = combine(controller.session, appState.sensingEnabled) { session, sensing -> session?.realm == Realm.LIVE && sensing }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val now: StateFlow<Long> = flow {
        while (true) {
            emit(clock.now())
            wallTime.sleep(500.milliseconds)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), clock.now())

    private val messageFlow = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages: SharedFlow<String> = messageFlow

    fun edit(change: (RecordingForm) -> RecordingForm) {
        formState.update(change)
        saveForm(formState.value)
    }

    /** Whether the chosen mode puts the phone into a pocket (pocket details asked). */
    fun needsPocket(f: RecordingForm): Boolean =
        !f.guided || protocolStore.find(f.protocolId)?.steps?.any { it.location == PhoneLocation.POCKET } != false

    /** Whether the chosen mode puts the phone on a desk (the desk is asked). */
    fun usesDesk(f: RecordingForm): Boolean =
        !f.guided || protocolStore.find(f.protocolId)?.steps?.any { it.location == PhoneLocation.DESK } == true

    fun start() {
        val f = formState.value
        val pocket = needsPocket(f)
        if (!f.complete(pocket)) return
        val protocol = if (f.guided) protocolStore.find(f.protocolId) ?: return else null
        recording.start(f.metadata(pocket), protocol, f.voice)
    }

    fun stop() = recording.stop()
    fun pause() = recording.pause()
    fun resume() = recording.resume()
    fun skip() = recording.skip()
    fun redo() = recording.redo()
    fun label(activity: ActivityClass?, location: PhoneLocation?) = recording.setLabels(activity, location)
    fun share(file: RecordingFile) = context.startActivity(recording.shareIntent(file))
    fun delete(file: RecordingFile) = recording.delete(file)

    fun import(uri: Uri) {
        protocolStore.import(uri)
            .onSuccess { p -> edit { it.copy(guided = true, protocolId = p.id) } }
            .onFailure { messageFlow.tryEmit(it.message ?: "Invalid protocol") }
    }

    private fun loadForm() = RecordingForm(
        guided = prefs.getBoolean("guided", true),
        protocolId = prefs.getString("protocol", null) ?: ProtocolStore.DEFAULT_ID,
        subject = prefs.getString("subject", "") ?: "",
        pocketSide = prefs.getString("pocketSide", null)?.let { runCatching { PocketSide.valueOf(it) }.getOrNull() },
        screenFacing = prefs.getString("screenFacing", null)?.let { runCatching { ScreenFacing.valueOf(it) }.getOrNull() },
        phoneTop = prefs.getString("phoneTop", null)?.let { runCatching { PhoneTop.valueOf(it) }.getOrNull() },
        trousers = prefs.getString("trousers", "") ?: "",
        chair = prefs.getString("chair", "") ?: "",
        desk = prefs.getString("desk", "") ?: "",
        voice = prefs.getBoolean("voice", true),
    )

    private fun saveForm(f: RecordingForm) = prefs.edit {
        putBoolean("guided", f.guided)
        putString("protocol", f.protocolId)
        putString("subject", f.subject)
        putString("pocketSide", f.pocketSide?.name)
        putString("screenFacing", f.screenFacing?.name)
        putString("phoneTop", f.phoneTop?.name)
        putString("trousers", f.trousers)
        putString("chair", f.chair)
        putString("desk", f.desk)
        putBoolean("voice", f.voice)
    }
}
