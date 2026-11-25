package com.yusuaois.stillalive.ui.common

import com.yusuaois.stillalive.core.ui.layout.EqualWidthRows
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.permissions.PermissionManager
import com.yusuaois.stillalive.core.permissions.SettingsScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Battery optimisation status (optional capability IGNORE_BATTERY_OPTIMIZATIONS) and the way to the vendor switches
 * that no public API reaches (auto-start, background activity).
 */
@HiltViewModel
class BackgroundViewModel @Inject constructor(
    private val permissions: PermissionManager,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val unrestricted: StateFlow<Boolean> = permissions.status.map { it[Capability.IGNORE_BATTERY_OPTIMIZATIONS] == CapabilityStatus.GRANTED }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun openBatterySettings() = context.startActivity(permissions.settingsIntent(SettingsScreen.BATTERY_OPTIMIZATION))
    fun openAppDetails() = context.startActivity(permissions.settingsIntent(SettingsScreen.APP_DETAILS))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackgroundRunningCard(modifier: Modifier = Modifier, viewModel: BackgroundViewModel = hiltViewModel()) {
    val unrestricted by viewModel.unrestricted.collectAsStateWithLifecycle()
    Card(modifier = modifier.fillMaxWidth().testTag("backgroundRunning")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.background_title), style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (unrestricted) Icons.Filled.CheckCircle else Icons.Filled.Warning, contentDescription = null,
                    tint = if (unrestricted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(if (unrestricted) R.string.background_unrestricted else R.string.background_optimized),
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("batteryOptimizationStatus"),
                )
            }
            Text(stringResource(R.string.background_vendor_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            EqualWidthRows(maxPerRow = 2) {
                if (!unrestricted) {
                    OutlinedButton(onClick = viewModel::openBatterySettings, modifier = Modifier.testTag("batteryOptimizationOpen")) {
                        Text(stringResource(R.string.background_allow))
                    }
                }
                OutlinedButton(onClick = viewModel::openAppDetails, modifier = Modifier.testTag("appDetailsOpen")) {
                    Text(stringResource(R.string.background_app_details))
                }
            }
        }
    }
}
