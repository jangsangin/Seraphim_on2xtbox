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
import com.mi.onextbox.lsp.ControlCentreGridSettings
import com.mi.onextbox.ui.settings.SettingsToggleRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ControlCentreGridRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(ControlCentreGridSettings.enabled(context)) }
    SettingsToggleRow(
        title = stringResource(R.string.control_centre_grid_title),
        summary = stringResource(R.string.control_centre_grid_summary),
        checked = enabled,
        onCheckedChange = { on ->
            enabled = on
            scope.launch { withContext(Dispatchers.IO) { ControlCentreGridSettings.set(context, on) } }
        },
    )
}
