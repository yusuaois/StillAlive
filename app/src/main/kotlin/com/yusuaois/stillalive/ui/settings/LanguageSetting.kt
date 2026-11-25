package com.yusuaois.stillalive.ui.settings

import androidx.compose.ui.text.style.TextAlign
import com.yusuaois.stillalive.core.ui.layout.EqualWidthRows
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.model.text.AppLanguage
import com.yusuaois.stillalive.core.platform.locale.AppLocales

/**
 * The app language: follow the system, or Chinese, English or German. Applied at once: on Android 13+ the system
 * recreates the page (and shows the same choice under "App languages"), before that the page is recreated here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LanguageSetting() {
    val context = LocalContext.current
    var chosen by remember { mutableStateOf(AppLocales.chosen(context)) }
    val options: List<Pair<AppLanguage?, String>> = listOf(
        null to stringResource(R.string.settings_language_system),
        AppLanguage.CHINESE to stringResource(R.string.language_chinese),
        AppLanguage.ENGLISH to stringResource(R.string.language_english),
        AppLanguage.GERMAN to stringResource(R.string.language_german),
    )
    Column(Modifier.fillMaxWidth().testTag("settings_language")) {
        Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.bodyLarge)
        EqualWidthRows {
            options.forEach { (language, label) ->
                FilterChip(
                    selected = chosen == language,
                    onClick = {
                        if (chosen == language) return@FilterChip
                        chosen = language
                        AppLocales.choose(context, language)
                        if (Build.VERSION.SDK_INT < 33) context.findActivity()?.recreate()
                    },
                    label = { Text(label, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.fillMaxWidth()) },
                    modifier = Modifier.testTag("settings_language_${language?.code ?: "system"}"),
                )
            }
        }
        Text(stringResource(R.string.settings_language_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}


private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
