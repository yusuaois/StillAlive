package com.yusuaois.stillalive.ui.onboarding

import android.app.Activity
import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.capability.isUsable
import com.yusuaois.stillalive.core.permissions.CapabilityRequest
import com.yusuaois.stillalive.core.permissions.PermissionManager
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.service.SensingService
import com.yusuaois.stillalive.core.sensing.replay.ReplaySpeed
import com.yusuaois.stillalive.demo.DemoReplays
import com.yusuaois.stillalive.di.ApplicationScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class OnboardingStep { WELCOME, ABOUT, NOTIFICATIONS, ACTIVITY, START }

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val permissions: PermissionManager,
    private val appState: AppState,
    private val demoReplays: DemoReplays,
    private val logger: Logger,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    private val current = MutableStateFlow(OnboardingStep.WELCOME)
    val step: StateFlow<OnboardingStep> = current.asStateFlow()
    val status: StateFlow<Map<Capability, CapabilityStatus>> = permissions.status

    fun next() {
        current.value = OnboardingStep.entries.getOrElse(current.value.ordinal + 1) { OnboardingStep.START }
    }

    fun back() {
        current.value = OnboardingStep.entries.getOrElse(current.value.ordinal - 1) { OnboardingStep.WELCOME }
    }

    fun request(capability: Capability): CapabilityRequest = permissions.request(capability)
    fun rationale(capability: Capability, language: String): String = permissions.rationale(capability).resolve(language)
    fun onRequesting(permission: String, activity: Activity) = permissions.onRequesting(permission, activity)
    fun onResult(permission: String, granted: Boolean, activity: Activity) = permissions.onPermissionResult(permission, granted, activity)
    fun settings(request: CapabilityRequest.Settings) = permissions.settingsIntent(request.screen)

    /** Switches live sensing on and starts the foreground service (allowed: the app is in the foreground). */
    fun startSensing(context: Context) {
        appState.setSensingEnabled(true)
        appState.setOnboardingDone(true)
        SensingService.start(context, logger)
    }

    /** Starts the replay demo: an office day at 60× in the REPLAY realm, after the configured demo history. */
    fun startDemo(context: Context) {
        appState.setOnboardingDone(true)
        appScope.launch {
            demoReplays.start("office_day", ReplaySpeed.X60)
            SensingService.start(context, logger)
        }
    }

    fun finishLater() = appState.setOnboardingDone(true)
}

/** Onboarding: welcome → what the app does → notifications → activity recognition → start. */
@Composable
fun OnboardingScreen(onFinished: (openDemo: Boolean) -> Unit, viewModel: OnboardingViewModel = hiltViewModel()) {
    val step by viewModel.step.collectAsStateWithLifecycle()
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        LinearProgressIndicator(progress = { (step.ordinal + 1f) / OnboardingStep.entries.size }, modifier = Modifier.fillMaxWidth())
        when (step) {
            OnboardingStep.WELCOME -> InfoStep(R.string.onboarding_title, R.string.onboarding_body, onNext = viewModel::next)
            OnboardingStep.ABOUT -> {
                InfoStep(R.string.onboarding_about_title, R.string.onboarding_about_body, onNext = viewModel::next, onBack = viewModel::back)
                Text(stringResource(R.string.onboarding_not_medical), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OnboardingStep.NOTIFICATIONS -> PermissionStep(Capability.NOTIFICATIONS, R.string.onboarding_notifications_title, viewModel)
            OnboardingStep.ACTIVITY -> PermissionStep(Capability.ACTIVITY_RECOGNITION, R.string.onboarding_activity_title, viewModel)
            OnboardingStep.START -> StartStep(
                viewModel = viewModel,
                onSensing = { viewModel.startSensing(context); onFinished(false) },
                onDemo = { viewModel.startDemo(context); onFinished(true) },
                onLater = { viewModel.finishLater(); onFinished(false) },
            )
        }
    }
}

@Composable
private fun InfoStep(title: Int, body: Int, onNext: () -> Unit, onBack: (() -> Unit)? = null) {
    Text(stringResource(title), style = MaterialTheme.typography.headlineMedium)
    Text(stringResource(body), style = MaterialTheme.typography.bodyLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        onBack?.let { TextButton(onClick = it) { Text(stringResource(R.string.action_back)) } }
        Button(onClick = onNext, modifier = Modifier.testTag("onboardingNext")) { Text(stringResource(R.string.onboarding_next)) }
    }
}

@Composable
private fun PermissionStep(capability: Capability, title: Int, viewModel: OnboardingViewModel) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    val statuses by viewModel.status.collectAsStateWithLifecycle()
    val status = statuses[capability] ?: CapabilityStatus.DENIED
    var pending by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val permission = pending
        if (permission != null && activity != null) viewModel.onResult(permission, granted, activity)
        pending = null
    }
    val request = remember(status) { viewModel.request(capability) }

    Text(stringResource(title), style = MaterialTheme.typography.headlineMedium)
    Text(viewModel.rationale(capability, language), style = MaterialTheme.typography.bodyLarge)
    Text(
        stringResource(statusLabel(status)),
        style = MaterialTheme.typography.titleSmall,
        color = if (status.isUsable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag("permissionStatus"),
    )
    when (request) {
        is CapabilityRequest.Runtime -> Button(
            onClick = {
                if (activity != null) {
                    pending = request.permission
                    viewModel.onRequesting(request.permission, activity)
                    launcher.launch(request.permission)
                }
            },
            modifier = Modifier.testTag("permissionAllow"),
        ) { Text(stringResource(R.string.permission_allow)) }
        is CapabilityRequest.Settings -> {
            Text(stringResource(R.string.permission_settings_hint), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { context.startActivity(viewModel.settings(request)) }, modifier = Modifier.testTag("permissionSettings")) {
                Text(stringResource(R.string.permission_open_settings))
            }
        }
        CapabilityRequest.None, CapabilityRequest.Unavailable -> Unit
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = viewModel::back) { Text(stringResource(R.string.action_back)) }
        OutlinedButton(onClick = viewModel::next, modifier = Modifier.testTag("onboardingNext")) {
            Text(stringResource(if (status.isUsable) R.string.onboarding_next else R.string.onboarding_skip))
        }
    }
}

@Composable
private fun StartStep(viewModel: OnboardingViewModel, onSensing: () -> Unit, onDemo: () -> Unit, onLater: () -> Unit) {
    val statuses by viewModel.status.collectAsStateWithLifecycle()
    val canSense = statuses[Capability.BACKGROUND_SENSING]?.isUsable == true
    Text(stringResource(R.string.onboarding_start_title), style = MaterialTheme.typography.headlineMedium)
    Text(stringResource(R.string.onboarding_start_body), style = MaterialTheme.typography.bodyLarge)
    Button(onClick = onSensing, enabled = canSense, modifier = Modifier.fillMaxWidth().testTag("startSensing")) {
        Text(stringResource(R.string.onboarding_start_sensing))
    }
    if (!canSense) {
        Text(stringResource(R.string.onboarding_sensing_needs_permission), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    OutlinedButton(onClick = onDemo, modifier = Modifier.fillMaxWidth().testTag("startDemo")) { Text(stringResource(R.string.onboarding_start_demo)) }
    TextButton(onClick = onLater, modifier = Modifier.testTag("startLater")) { Text(stringResource(R.string.onboarding_later)) }
    Text(stringResource(R.string.onboarding_not_medical), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

fun statusLabel(status: CapabilityStatus): Int = when (status) {
    CapabilityStatus.GRANTED -> R.string.permission_granted
    CapabilityStatus.DENIED -> R.string.permission_denied
    CapabilityStatus.PERMANENTLY_DENIED -> R.string.permission_permanently_denied
    CapabilityStatus.NOT_APPLICABLE -> R.string.permission_not_applicable
}
