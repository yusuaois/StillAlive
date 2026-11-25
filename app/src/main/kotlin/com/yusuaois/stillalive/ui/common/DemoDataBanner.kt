package com.yusuaois.stillalive.ui.common

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yusuaois.stillalive.R

/**
 * Everything that comes from a replay — the replayed day and its demo history — is labelled as demo data;
 * [details] (scenario, time) follow the label.
 */
@Composable
fun DemoDataBanner(vararg details: String?, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.demo_data)
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.tertiaryContainer, modifier = modifier.testTag("demoBanner")) {
        Text(
            (listOf(label) + details.filterNotNull().filter { it.isNotBlank() && it != label }).joinToString(" · "),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}
