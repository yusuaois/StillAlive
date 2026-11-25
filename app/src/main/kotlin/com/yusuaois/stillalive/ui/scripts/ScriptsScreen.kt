package com.yusuaois.stillalive.ui.scripts

import com.yusuaois.stillalive.core.ui.layout.EqualWidthRows
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.pluginhost.PluginState
import com.yusuaois.stillalive.core.pluginhost.PluginStatus
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.ScriptService
import com.yusuaois.stillalive.core.runtime.scriptPluginId
import com.yusuaois.stillalive.core.scripting.ScriptLimits
import com.yusuaois.stillalive.core.scripting.ScriptRecord
import com.yusuaois.stillalive.di.ApplicationScope
import com.yusuaois.stillalive.navigation.ScriptEditorRoute
import com.yusuaois.stillalive.ui.plugins.pluginStateLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Hands an imported file from the list to the editor (process memory only; never stored before the user saves). */
@Singleton
class ScriptDrafts @Inject constructor() {
    @Volatile
    private var pending: String? = null

    fun put(source: String) {
        pending = source
    }

    fun take(): String? = pending.also { pending = null }
}

data class ScriptItem(val record: ScriptRecord, val status: PluginStatus?)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ScriptsViewModel @Inject constructor(
    private val service: ScriptService,
    controller: RuntimeController,
    @ApplicationContext context: Context,
    private val drafts: ScriptDrafts,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    val items: StateFlow<List<ScriptItem>> = combine(
        service.scripts,
        controller.session.flatMapLatest { it?.host?.plugins ?: flowOf(emptyList()) },
    ) { records, statuses ->
        records.map { r -> ScriptItem(r, statuses.firstOrNull { it.manifest.id == scriptPluginId(r.id) }) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val examples: List<String> = context.assets.list(EXAMPLES).orEmpty().filter { it.endsWith(".js") }.map { it.removeSuffix(".js") }.sorted()

    fun setEnabled(scriptId: String, enabled: Boolean) {
        appScope.launch { service.setEnabled(scriptId, enabled) }
    }

    /** Returns false if the file is too large to be a script. */
    fun import(source: String): Boolean {
        if (source.length > ScriptLimits.MAX_SOURCE_CHARS) return false
        drafts.put(source)
        return true
    }

    companion object {
        const val EXAMPLES = "scripts"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScriptsScreen(onOpen: (ScriptEditorRoute) -> Unit, viewModel: ScriptsViewModel = hiltViewModel()) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val tooLarge = stringResource(R.string.scripts_import_too_large, ScriptLimits.MAX_SOURCE_CHARS / 1024)
    val importFailed = stringResource(R.string.scripts_import_failed)
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }.getOrNull()
        when {
            text == null -> scope.launch { snackbar.showSnackbar(importFailed) }
            !viewModel.import(text) -> scope.launch { snackbar.showSnackbar(tooLarge) }
            else -> onOpen(ScriptEditorRoute(draft = true))
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize().testTag("scriptList")) {
            item(key = "intro") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.scripts_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    EqualWidthRows(maxPerRow = 2) {
                        FilledTonalButton(onClick = { onOpen(ScriptEditorRoute(template = BLANK)) }, modifier = Modifier.testTag("newScript")) {
                            Text(stringResource(R.string.scripts_new))
                        }
                        OutlinedButton(onClick = { importer.launch(arrayOf("text/javascript", "application/javascript", "application/x-javascript", "text/plain", "application/octet-stream")) }, modifier = Modifier.testTag("importScript")) {
                            Text(stringResource(R.string.scripts_import))
                        }
                    }
                    if (viewModel.examples.isNotEmpty()) {
                        Text(stringResource(R.string.scripts_examples), style = MaterialTheme.typography.labelLarge)
                        EqualWidthRows(maxPerRow = 3) {
                            viewModel.examples.forEach { name ->
                                OutlinedButton(onClick = { onOpen(ScriptEditorRoute(template = name)) }, modifier = Modifier.testTag("example_$name")) {
                                    Text(name, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
            }
            if (items.isEmpty()) {
                item(key = "empty") { Text(stringResource(R.string.scripts_empty), style = MaterialTheme.typography.bodyLarge) }
            }
            items(items, key = { it.record.id }) { item -> ScriptRow(item, language, onOpen, viewModel) }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun ScriptRow(item: ScriptItem, language: String, onOpen: (ScriptEditorRoute) -> Unit, viewModel: ScriptsViewModel) {
    val status = item.status
    val id = item.record.id
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth().clickable { onOpen(ScriptEditorRoute(scriptId = id)) }.testTag("script_$id"),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(status?.manifest?.displayName?.resolve(language) ?: id, style = MaterialTheme.typography.titleMedium)
                    Text("user.$id · ${status?.manifest?.version ?: "–"}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = status?.state != PluginState.DISABLED,
                    onCheckedChange = { viewModel.setEnabled(id, it) },
                    modifier = Modifier.testTag("scriptEnabled_$id"),
                )
            }
            status?.let { Text(stringResource(pluginStateLabel(it.state)), style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("scriptState_$id")) }
            status?.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 3) }
        }
    }
}

const val BLANK = "_blank"
