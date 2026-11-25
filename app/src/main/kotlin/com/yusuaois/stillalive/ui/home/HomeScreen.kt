package com.yusuaois.stillalive.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.widget.WidgetButton
import com.yusuaois.stillalive.core.model.widget.WidgetPresets
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.model.widget.WidgetValidation
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.runtime.DashboardItem
import com.yusuaois.stillalive.core.runtime.DashboardService
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.runtime.SessionState
import com.yusuaois.stillalive.core.ui.format.ValueFormat
import com.yusuaois.stillalive.core.ui.widget.WidgetBody
import com.yusuaois.stillalive.core.ui.widget.WidgetCard
import com.yusuaois.stillalive.core.ui.widget.WidgetResolver
import com.yusuaois.stillalive.core.ui.widget.WidgetState
import com.yusuaois.stillalive.di.ApplicationScope
import com.yusuaois.stillalive.ui.common.DemoDataBanner
import com.yusuaois.stillalive.ui.plugins.pluginStateLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.ZoneId
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/** The current session as the dashboard sees it: a resolver bound to its reader and clock. */
class DashboardSession(val session: RuntimeSession, val resolver: WidgetResolver) {
    val id: Int get() = session.id
    val zone: ZoneId get() = session.clock.zone
    val demo: LocalizedText? get() = if (session.realm == Realm.REPLAY) session.replay?.scenario?.name ?: RuntimeSession.DEMO_DATA else null
}

/** A dashboard entry validated against the session's catalog (null while no session runs). */
data class DashboardCard(val item: DashboardItem, val validation: WidgetValidation?)

/** The demo history being generated: [progress] 0..1 over [days] days. */
data class PreRollInfo(val progress: Float, val days: Int)

/** Dashboard: persisted layout, live widgets, edit mode, actions routed to the owning plugin. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val dashboard: DashboardService,
    private val controller: RuntimeController,
    private val wallTime: WallTimeSource,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    val session: StateFlow<DashboardSession?> = controller.session
        .map { s -> s?.let { DashboardSession(it, WidgetResolver(it.hub, it.clock, wallTime)) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val cards: StateFlow<List<DashboardCard>> = controller.session.flatMapLatest { s ->
        combine(dashboard.items, s?.catalog?.version ?: flowOf(0)) { items, _ ->
            items.map { item -> DashboardCard(item, s?.let { WidgetPresets.validate(item.entry.spec, it.catalog) }) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val now: StateFlow<Long?> = controller.session.flatMapLatest { s ->
        if (s == null) flowOf(null) else flow<Long?> {
            while (true) {
                emit(s.clock.now())
                wallTime.sleep(1.seconds)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val preRoll: StateFlow<PreRollInfo?> = controller.session.flatMapLatest { s ->
        if (s == null) {
            flowOf(null)
        } else {
            combine(s.state, s.preRollProgress) { state, progress ->
                if (state == SessionState.PRE_ROLL) PreRollInfo(progress, s.demoHistory?.days ?: 0) else null
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val editingState = MutableStateFlow(false)
    val editing: StateFlow<Boolean> = editingState.asStateFlow()

    private val messageFlow = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = messageFlow

    fun toggleEditing() = editingState.update { !it }

    fun invoke(owner: PluginId, button: WidgetButton) {
        appScope.launch {
            val host = controller.session.value?.host ?: return@launch
            val result = host.invokeAction(owner, PluginAction(button.action, button.args, ActionOrigin.WIDGET))
            if (result is ActionResult.Failed) messageFlow.tryEmit(result.message)
        }
    }

    fun remove(item: DashboardItem) {
        appScope.launch { dashboard.remove(item.entry.owner, item.entry.spec.id) }
    }

    /** Moves an entry to the place of [target], a neighbour on the same page (positions are global across pages). */
    fun move(item: DashboardItem, target: DashboardItem) {
        appScope.launch { dashboard.move(item.entry.owner, item.entry.spec.id, target.entry.position) }
    }

    /** The widget state of [card]; [day] is the day a `day_summary` card shows, relative to today. */
    fun stateOf(session: DashboardSession, card: DashboardCard, day: Int): Flow<WidgetState>? =
        (card.validation as? WidgetValidation.Valid)?.let { session.resolver.resolve(it.widget, day) }
}

/**
 * One dashboard page: Home, Activity, Hydration or Statistics — the widgets whose spec names [page], in
 * the persisted order, with the same edit mode on every page.
 */
@Composable
fun HomeScreen(page: String, onAddWidget: (String) -> Unit, viewModel: HomeViewModel = hiltViewModel()) {
    val session by viewModel.session.collectAsStateWithLifecycle()
    val allCards by viewModel.cards.collectAsStateWithLifecycle()
    val cards = remember(allCards, page) { allCards.filter { it.item.entry.spec.page == page } }
    val rows = remember(cards) { packedRows(cards.map { it.item.entry.spec.span }) }
    val editing by viewModel.editing.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val preRoll by viewModel.preRoll.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    val language = LocalConfiguration.current.locales[0].toLanguageTag()

    Box(Modifier.fillMaxSize()) {
        val s = session
        val history = preRoll
        if (s == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
        } else if (history != null) {
            Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Header(s.demo?.resolve(language), null, editing, viewModel::toggleEditing, onAddWidget = { onAddWidget(page) })
                PreRollCard(history)
            }
        } else Column(Modifier.fillMaxSize()) {
            Header(
                s.demo?.resolve(language), now?.let { ValueFormat.clockTime(it, s.zone) }, editing, viewModel::toggleEditing, { onAddWidget(page) },
                Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
            )
            LazyColumn(
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f).testTag("dashboard"),
            ) {
                if (cards.isEmpty()) {
                    item(key = "empty") {
                        Text(stringResource(if (page == WidgetSpec.HOME) R.string.home_empty else R.string.home_empty_page), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(8.dp))
                    }
                }
                items(rows, key = { row -> row.joinToString("+") { cardKey(cards[it]) } }) { row ->
                    val rowModifier = Modifier.fillMaxWidth().animateItem().let { if (row.size > 1) it.height(IntrinsicSize.Min) else it }
                    Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { index ->
                            DashboardCardView(
                                cards[index], s, editing, language, viewModel, Modifier.weight(1f).fillMaxHeight(),
                                previous = cards.getOrNull(index - 1)?.item, next = cards.getOrNull(index + 1)?.item,
                            )
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * Header above the scrolling dashboard, so replay data never show without their "Demo data" label. "Add widget" lives
 * in edit mode, not in a floating button that would cover the cards.
 */
@Composable
private fun Header(demo: String?, time: String?, editing: Boolean, onToggleEditing: () -> Unit, onAddWidget: () -> Unit, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = modifier.fillMaxWidth()) {
        if (demo != null) DemoDataBanner(demo, time, modifier = Modifier.weight(1f, fill = false)) else Spacer(Modifier.weight(1f))
        if (editing) {
            TextButton(onClick = onAddWidget, modifier = Modifier.testTag("addWidget")) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.home_add_widget))
            }
        }
        TextButton(onClick = onToggleEditing, modifier = Modifier.testTag("editDashboard")) {
            Text(stringResource(if (editing) R.string.home_done else R.string.home_edit))
        }
    }
}

/** While the demo history is generated the dashboard is hidden: its values would race through the past days. */
@Composable
private fun PreRollCard(info: PreRollInfo, modifier: Modifier = Modifier) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = modifier.fillMaxWidth().testTag("preRoll")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.home_history_title), style = MaterialTheme.typography.titleMedium)
            Text(
                pluralStringResource(R.plurals.home_history_body, info.days, info.days),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinearProgressIndicator(progress = { info.progress }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun DashboardCardView(
    card: DashboardCard, session: DashboardSession, editing: Boolean, language: String,
    viewModel: HomeViewModel, modifier: Modifier, previous: DashboardItem?, next: DashboardItem?,
) {
    val entry = card.item.entry
    val validation = card.validation
    var day by rememberSaveable(entry.owner.value, entry.spec.id) {
        mutableIntStateOf((validation as? WidgetValidation.Valid)?.widget?.options?.day ?: -1)
    }
    val body: WidgetBody = when {
        !card.item.ownerAvailable -> WidgetBody.Unavailable(
            stringResource(R.string.home_owner_unavailable, card.item.ownerState?.let { stringResource(pluginStateLabel(it)) } ?: "–"),
        )
        validation is WidgetValidation.Invalid -> WidgetBody.Invalid(validation.errors)
        validation is WidgetValidation.Valid -> {
            val flow = remember(session.id, validation.widget, day) { viewModel.stateOf(session, card, day) }
            val state by (flow ?: flowOf(WidgetState.Loading)).collectAsStateWithLifecycle(WidgetState.Loading)
            WidgetBody.Live(validation.widget, state)
        }
        else -> WidgetBody.Unavailable("–")
    }
    WidgetCard(
        title = entry.spec.title.resolve(language),
        body = body,
        zone = session.zone,
        modifier = modifier.testTag("widget_${entry.spec.id}"),
        onAction = { viewModel.invoke(entry.owner, it) },
        onDay = { day = it },
        controls = if (!editing) null else {
            {
                IconButton(onClick = { previous?.let { viewModel.move(card.item, it) } }, enabled = previous != null) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = stringResource(R.string.home_move_up))
                }
                IconButton(onClick = { next?.let { viewModel.move(card.item, it) } }, enabled = next != null) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(R.string.home_move_down))
                }
                IconButton(onClick = { viewModel.remove(card.item) }, modifier = Modifier.testTag("remove_${entry.spec.id}")) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.home_remove))
                }
            }
        },
    )
}

private fun cardKey(card: DashboardCard): String = "${card.item.entry.owner.value}/${card.item.entry.spec.id}"
