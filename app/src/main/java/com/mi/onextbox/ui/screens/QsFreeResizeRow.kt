package com.mi.onextbox.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.mi.onextbox.R
import com.mi.onextbox.lsp.QsFreeResizeSettings
import com.mi.onextbox.ui.settings.SettingsToggleRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun QsFreeResizeRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(QsFreeResizeSettings.enabled(context)) }
    SettingsToggleRow(
        title = stringResource(R.string.qs_free_resize_title),
        summary = stringResource(R.string.qs_free_resize_summary),
        checked = enabled,
        onCheckedChange = { on ->
            enabled = on
            scope.launch { withContext(Dispatchers.IO) { QsFreeResizeSettings.set(context, on) } }
        },
    )
}
