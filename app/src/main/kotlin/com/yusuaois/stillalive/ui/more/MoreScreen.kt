package com.yusuaois.stillalive.ui.more

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.yusuaois.stillalive.R

/** One entry of the More page. */
enum class MoreEntry(@param:StringRes val title: Int, @param:StringRes val description: Int, val icon: ImageVector) {
    PLUGINS(R.string.nav_plugins, R.string.more_plugins, Icons.Filled.Build),
    SCRIPTS(R.string.nav_scripts, R.string.more_scripts, Icons.Filled.Edit),
    DATA(R.string.nav_data, R.string.more_data, Icons.AutoMirrored.Filled.List),
    SAFETY(R.string.nav_safety, R.string.more_safety, Icons.Filled.Favorite),
    EXPORT(R.string.nav_export, R.string.more_export, Icons.Filled.Share),
    DEBUG(R.string.nav_debug, R.string.more_debug, Icons.Outlined.Info),
}

/** More page: Plugins, Scripts, Data, Safety check, the company dashboard export and Debug. */
@Composable
fun MoreScreen(onOpen: (MoreEntry) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        MoreEntry.entries.forEach { entry ->
            ListItem(
                headlineContent = { Text(stringResource(entry.title)) },
                supportingContent = { Text(stringResource(entry.description)) },
                leadingContent = { Icon(entry.icon, contentDescription = null) },
                modifier = Modifier.clickable { onOpen(entry) }.testTag("more_${entry.name.lowercase()}"),
            )
            HorizontalDivider()
        }
    }
}
