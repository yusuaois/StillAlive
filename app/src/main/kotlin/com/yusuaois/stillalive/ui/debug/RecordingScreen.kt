package com.yusuaois.stillalive.ui.debug

import com.yusuaois.stillalive.core.ui.layout.EqualWidthRows
import com.yusuaois.stillalive.core.ui.layout.ChipLabel
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.platform.recording.ActiveRecording
import com.yusuaois.stillalive.core.platform.recording.FinishedRecording
import com.yusuaois.stillalive.core.sensing.recording.PhoneLocation
import com.yusuaois.stillalive.core.sensing.recording.PhoneTop
import com.yusuaois.stillalive.core.sensing.recording.PocketSide
import com.yusuaois.stillalive.core.sensing.recording.ProtocolPhase
import com.yusuaois.stillalive.core.sensing.recording.RecordingMode
import com.yusuaois.stillalive.core.sensing.recording.ScreenFacing
import com.yusuaois.stillalive.core.sensing.recording.SegmentStatus
import java.util.Locale

/**
 * Recording page: guided recording by protocol (labels, vibration and speech from the protocol) or free recording with
 * labels tapped by hand. Metadata are asked first; while a protocol runs, controls must be held (pocket-safe).
 */
@Composable
fun RecordingScreen(viewModel: RecordingViewModel = hiltViewModel()) {
    val active by viewModel.active.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    val scroll = rememberScrollState()
    LaunchedEffect(active?.file?.name) { scroll.animateScrollTo(0) }
    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val current = active
            when {
                current == null -> {
                    FinishedCard(viewModel)
                    SetupCard(viewModel)
                }
                current.mode == RecordingMode.PROTOCOL -> GuidedCard(viewModel, current)
                else -> FreeCard(viewModel, current)
            }
            FilesCard(viewModel)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun Section(title: Int? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            title?.let { Text(stringResource(it), style = MaterialTheme.typography.titleMedium) }
            content()
        }
    }
}

@Composable
private fun language(): String = LocalConfiguration.current.locales[0].toLanguageTag()

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupCard(viewModel: RecordingViewModel) {
    val form by viewModel.form.collectAsStateWithLifecycle()
    val protocols by viewModel.protocols.collectAsStateWithLifecycle()
    val canRecord by viewModel.canRecord.collectAsStateWithLifecycle()
    val language = language()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::import) }
    Section(R.string.recording_setup) {
        Text(stringResource(R.string.recording_hint), style = MaterialTheme.typography.bodySmall)
        EqualWidthRows {
            FilterChip(form.guided, { viewModel.edit { it.copy(guided = true) } }, { ChipLabel(stringResource(R.string.recording_mode_guided)) }, Modifier.testTag("modeGuided"))
            FilterChip(!form.guided, { viewModel.edit { it.copy(guided = false) } }, { ChipLabel(stringResource(R.string.recording_mode_free)) }, Modifier.testTag("modeFree"))
        }
        if (form.guided) {
            Text(stringResource(R.string.recording_protocol), style = MaterialTheme.typography.labelLarge)
            EqualWidthRows {
                protocols.forEach { entry ->
                    val p = entry.protocol
                    FilterChip(
                        selected = p.id == form.protocolId, onClick = { viewModel.edit { it.copy(protocolId = p.id) } },
                        label = { ChipLabel("${p.name.resolve(language)}${if (entry.builtIn) "" else " ·  " + stringResource(R.string.recording_imported)}") },
                        modifier = Modifier.testTag("protocol_${p.id}"),
                    )
                }
            }
            protocols.firstOrNull { it.protocol.id == form.protocolId }?.protocol?.let { p ->
                Text(
                    (p.description?.resolve(language)?.let { "$it " } ?: "") +
                        pluralStringResource(R.plurals.recording_protocol_size, p.steps.size, p.steps.size, (p.totalSeconds + 59) / 60),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { importer.launch(arrayOf("application/json", "text/plain", "*/*")) }, modifier = Modifier.testTag("importProtocol")) {
                Text(stringResource(R.string.recording_import))
            }
        }
        HorizontalDivider()
        Text(stringResource(R.string.recording_metadata), style = MaterialTheme.typography.labelLarge)
        val needsPocket = viewModel.needsPocket(form)
        Text(stringResource(R.string.recording_subject), style = MaterialTheme.typography.bodyMedium)
        EqualWidthRows {
            listOf("P1", "P2").forEach { code ->
                FilterChip(form.subject == code, { viewModel.edit { it.copy(subject = code) } }, { ChipLabel(code) }, Modifier.testTag("subject_$code"))
            }
        }
        if (needsPocket) {
            Choice(R.string.recording_pocket_side, PocketSide.entries, form.pocketSide, { viewModel.edit { f -> f.copy(pocketSide = it) } }) {
                stringResource(if (it == PocketSide.LEFT) R.string.recording_left else R.string.recording_right)
            }
            Choice(R.string.recording_screen_facing, ScreenFacing.entries, form.screenFacing, { viewModel.edit { f -> f.copy(screenFacing = it) } }) {
                stringResource(if (it == ScreenFacing.THIGH) R.string.recording_towards_thigh else R.string.recording_outward)
            }
            Choice(R.string.recording_phone_top, PhoneTop.entries, form.phoneTop, { viewModel.edit { f -> f.copy(phoneTop = it) } }) {
                stringResource(if (it == PhoneTop.UP) R.string.recording_top_up else R.string.recording_top_down)
            }
            FreeText(R.string.recording_trousers, form.trousers, listOf("jeans", "chinos", "sweatpants", "suit trousers"), "trousers") { v -> viewModel.edit { it.copy(trousers = v) } }
        }
        FreeText(R.string.recording_chair, form.chair, listOf("office chair", "dining chair", "sofa"), "chair") { v -> viewModel.edit { it.copy(chair = v) } }
        if (viewModel.usesDesk(form)) {
            FreeText(R.string.recording_desk, form.desk, listOf("office desk", "home desk", "dining table", "library desk"), "desk") { v -> viewModel.edit { it.copy(desk = v) } }
        }
        OutlinedTextField(
            value = form.notes, onValueChange = { v -> viewModel.edit { it.copy(notes = v) } }, label = { Text(stringResource(R.string.recording_notes)) },
            modifier = Modifier.fillMaxWidth().testTag("notes"), singleLine = true,
        )
        if (form.guided) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(form.voice, { v -> viewModel.edit { it.copy(voice = v) } }, Modifier.testTag("voice"))
                Text(stringResource(R.string.recording_voice), style = MaterialTheme.typography.bodyMedium)
            }
        }
        val complete = form.complete(needsPocket)
        Button(onClick = viewModel::start, enabled = canRecord && complete, modifier = Modifier.fillMaxWidth().testTag("recordingStart")) {
            Text(stringResource(if (form.guided) R.string.recording_start_guided else R.string.recording_start))
        }
        when {
            !canRecord -> Text(stringResource(R.string.recording_needs_live), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            !complete -> Text(stringResource(if (needsPocket) R.string.recording_form_incomplete else R.string.recording_form_incomplete_desk), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choice(label: Int, values: List<T>, selected: T?, onSelect: (T) -> Unit, text: @Composable (T) -> String) {
    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
    EqualWidthRows {
        values.forEach { v -> FilterChip(v == selected, { onSelect(v) }, { ChipLabel(text(v)) }, Modifier.testTag("choice_$v")) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FreeText(label: Int, value: String, suggestions: List<String>, tag: String, onChange: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = onChange, label = { Text(stringResource(label)) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag(tag))
    EqualWidthRows {
        suggestions.forEach { s -> FilterChip(value == s, { onChange(s) }, { ChipLabel(s) }) }
    }
}

/** The running protocol: step, countdown, next step; controls must be held. */
@Composable
private fun GuidedCard(viewModel: RecordingViewModel, current: ActiveRecording) {
    val now by viewModel.now.collectAsStateWithLifecycle()
    val language = language()
    val protocol = current.protocol ?: return
    val progress = current.progress ?: return
    val step = protocol.steps[progress.stepIndex]
    val next = protocol.steps.getOrNull(progress.stepIndex + 1)
    val remaining = progress.phaseEnd?.let { (it - now).coerceAtLeast(0) } ?: progress.remainingMs
    Section {
        Text(
            stringResource(R.string.recording_step_of, progress.stepIndex + 1, protocol.steps.size) +
                (if (progress.phase == ProtocolPhase.PREPARE) " · " + stringResource(R.string.recording_get_ready) else "") +
                (if (progress.paused) " · " + stringResource(R.string.recording_paused) else ""),
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("guidedStep"),
        )
        LinearProgressIndicator(progress = { (progress.stepIndex + 1f) / protocol.steps.size }, modifier = Modifier.fillMaxWidth())
        Text(step.label.resolve(language), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("guidedTitle"))
        Text(
            String.format(Locale.ROOT, "%d:%02d", remaining / 60_000, remaining / 1000 % 60),
            style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth().testTag("guidedCountdown"), textAlign = TextAlign.Center,
        )
        Text(step.instruction.resolve(language), style = MaterialTheme.typography.bodyLarge)
        val labels = listOfNotNull(step.activity?.let { stringResource(activityLabel(it)) }, stringResource(locationLabel(step.location)), step.countSteps?.let { pluralStringResource(R.plurals.recording_count_steps, it, it) })
        Text(labels.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (step.conditions.isNotEmpty()) {
            Text(
                step.conditions.filterKeys { it != "scenario" }.values.joinToString(" · ") { it.lowercase().replace('_', ' ') },
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.testTag("guidedConditions"),
            )
        }
        if (step.optional) Text(stringResource(R.string.recording_optional), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        next?.let { Text(stringResource(R.string.recording_next, it.label.resolve(language)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("guidedNext")) }
        HorizontalDivider()
        Text(stringResource(R.string.recording_hold_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (progress.paused) {
                Button(onClick = viewModel::resume, modifier = Modifier.weight(1f).testTag("guidedResume")) { Text(stringResource(R.string.debug_resume)) }
            } else {
                HoldButton(stringResource(R.string.debug_pause), "guidedPause", Modifier.weight(1f), viewModel::pause)
            }
            HoldButton(stringResource(R.string.recording_skip), "guidedSkip", Modifier.weight(1f), viewModel::skip)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            HoldButton(stringResource(R.string.recording_redo), "guidedRedo", Modifier.weight(1f), viewModel::redo)
            HoldButton(stringResource(R.string.recording_stop_short), "guidedStop", Modifier.weight(1f), viewModel::stop)
        }
        Text(pluralStringResource(R.plurals.recording_active, current.rows.toInt(), current.file.name, current.rows.toInt()), style = MaterialTheme.typography.labelSmall)
    }
}

/** A control that acts only on a long press (a phone in the pocket must not trigger it). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HoldButton(text: String, tag: String, modifier: Modifier = Modifier, onHold: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.testTag(tag).combinedClickable(onClick = {}, onLongClick = onHold, onLongClickLabel = text),
    ) {
        Text(
            stringResource(R.string.recording_hold, text), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FreeCard(viewModel: RecordingViewModel, current: ActiveRecording) {
    Section(R.string.recording_title) {
        Text(
            pluralStringResource(R.plurals.recording_active, current.rows.toInt(), current.file.name, current.rows.toInt()),
            modifier = Modifier.testTag("recordingStatus"),
        )
        Button(onClick = viewModel::stop, modifier = Modifier.testTag("recordingStop")) { Text(stringResource(R.string.recording_stop)) }
        Text(stringResource(R.string.recording_activity), style = MaterialTheme.typography.labelLarge)
        EqualWidthRows {
            (ActivityClass.MODEL_V1 + listOf<ActivityClass?>(null)).forEach { cls ->
                FilterChip(
                    selected = current.labels.activity == cls, onClick = { viewModel.label(cls, current.labels.location) },
                    label = { ChipLabel(stringResource(activityLabel(cls))) }, modifier = Modifier.testTag("label_${cls?.name ?: "NONE"}"),
                )
            }
        }
        Text(stringResource(R.string.recording_location), style = MaterialTheme.typography.labelLarge)
        EqualWidthRows {
            (PhoneLocation.entries + listOf<PhoneLocation?>(null)).forEach { location ->
                FilterChip(
                    selected = current.labels.location == location, onClick = { viewModel.label(current.labels.activity, location) },
                    label = { ChipLabel(stringResource(locationLabel(location))) }, modifier = Modifier.testTag("location_${location?.name ?: "NONE"}"),
                )
            }
        }
    }
}

@Composable
private fun FinishedCard(viewModel: RecordingViewModel) {
    val finished by viewModel.finished.collectAsStateWithLifecycle()
    val f: FinishedRecording = finished ?: return
    Section(R.string.recording_finished) {
        Text("${f.file.name} · ${f.rows} rows", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("finishedFile"))
        f.protocolCompleted?.let {
            Text(stringResource(if (it) R.string.recording_protocol_complete else R.string.recording_protocol_stopped), style = MaterialTheme.typography.bodyMedium)
        }
        if (f.segments.isNotEmpty()) {
            val counts = f.segments.groupingBy { it.status }.eachCount()
            Text(
                SegmentStatus.entries.mapNotNull { s -> counts[s]?.let { "${s.name.lowercase()} $it" } }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("finishedSegments"),
            )
        }
        Button(onClick = { viewModel.share(f.file) }) { Text(stringResource(R.string.recording_share)) }
    }
}

@Composable
private fun FilesCard(viewModel: RecordingViewModel) {
    val files by viewModel.files.collectAsStateWithLifecycle()
    if (files.isEmpty()) return
    Section(R.string.recording_files) {
        files.forEach { file ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.recording_size, file.name, (file.sizeBytes / 1024).toInt()), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { viewModel.share(file) }, modifier = Modifier.testTag("share_${file.name}")) { Text(stringResource(R.string.recording_share)) }
                TextButton(onClick = { viewModel.delete(file) }) { Text(stringResource(R.string.recording_delete)) }
            }
        }
    }
}

internal fun activityLabel(cls: ActivityClass?): Int = when (cls) {
    ActivityClass.SITTING -> R.string.label_sitting
    ActivityClass.STANDING -> R.string.label_standing
    ActivityClass.WALKING -> R.string.label_walking
    ActivityClass.LYING -> R.string.label_lying
    ActivityClass.WALKING_UPSTAIRS -> R.string.label_upstairs
    ActivityClass.WALKING_DOWNSTAIRS -> R.string.label_downstairs
    else -> R.string.recording_none
}

internal fun locationLabel(location: PhoneLocation?): Int = when (location) {
    PhoneLocation.POCKET -> R.string.location_pocket
    PhoneLocation.DESK -> R.string.location_desk
    PhoneLocation.HAND -> R.string.location_hand
    null -> R.string.recording_none
}
