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
import com.mi.onextbox.ui.settings.SettingsDivider
import com.mi.onextbox.ui.settings.SettingsToggleRow
import com.mi.onextbox.ui.settings.SettingsWindowDropdownPreference
import com.mi.onextbox.lsp.controlcentre.PanelSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ControlCentreGridRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(ControlCentreGridSettings.enabled(context)) }
    var tileNames by remember { mutableStateOf(ControlCentreGridSettings.tileNames(context)) }
    var wideFolders by remember { mutableStateOf(ControlCentreGridSettings.wideFolders(context)) }
    var lockScreenActions by remember { mutableStateOf(ControlCentreGridSettings.lockScreenActions(context)) }
    var pageRail by remember { mutableStateOf(ControlCentreGridSettings.pageRail(context)) }
    var railIcons by remember { mutableStateOf(ControlCentreGridSettings.pageRailIcons(context)) }
    SettingsToggleRow(
        title = stringResource(R.string.control_centre_grid_title),
        summary = stringResource(R.string.control_centre_grid_summary),
        checked = enabled,
        onCheckedChange = { on ->
            enabled = on
            scope.launch { withContext(Dispatchers.IO) { ControlCentreGridSettings.set(context, on) } }
        },
        hasDividerBelow = true,
    )
    SettingsDivider()
    SettingsToggleRow(
        title = stringResource(R.string.control_centre_grid_tile_names_title),
        summary = stringResource(R.string.control_centre_grid_tile_names_summary),
        checked = tileNames,
        onCheckedChange = { on ->
            tileNames = on
            scope.launch { withContext(Dispatchers.IO) { ControlCentreGridSettings.setTileNames(context, on) } }
        },
        hasDividerAbove = true,
        hasDividerBelow = true,
    )
    SettingsDivider()
    SettingsToggleRow(
        title = stringResource(R.string.control_centre_grid_wide_folders_title),
        summary = stringResource(R.string.control_centre_grid_wide_folders_summary),
        checked = wideFolders,
        onCheckedChange = { on ->
            wideFolders = on
            scope.launch { withContext(Dispatchers.IO) { ControlCentreGridSettings.setWideFolders(context, on) } }
        },
        hasDividerAbove = true,
        hasDividerBelow = true,
    )
    SettingsDivider()
    SettingsToggleRow(
        title = stringResource(R.string.control_centre_grid_lock_screen_actions_title),
        summary = stringResource(R.string.control_centre_grid_lock_screen_actions_summary),
        checked = lockScreenActions,
        onCheckedChange = { on ->
            lockScreenActions = on
            scope.launch { withContext(Dispatchers.IO) { ControlCentreGridSettings.setLockScreenActions(context, on) } }
        },
        hasDividerAbove = true,
        hasDividerBelow = true,
    )
    SettingsDivider()
    SettingsToggleRow(
        title = stringResource(R.string.control_centre_grid_page_rail_title),
        summary = stringResource(R.string.control_centre_grid_page_rail_summary),
        checked = pageRail,
        onCheckedChange = { on ->
            pageRail = on
            scope.launch { withContext(Dispatchers.IO) { ControlCentreGridSettings.setPageRail(context, on) } }
        },
        hasDividerAbove = true,
    )
    if (pageRail) {
        val iconLabels = PanelSettings.RAIL_ICONS.map { stringResource(railIconLabel(it)) }
        railIcons.forEachIndexed { page, icon ->
            SettingsDivider()
            SettingsWindowDropdownPreference(
                items = iconLabels,
                selectedIndex = PanelSettings.RAIL_ICONS.indexOf(icon),
                title = if (page == 0) stringResource(R.string.control_centre_grid_page_rail_icon_main)
                else stringResource(R.string.control_centre_grid_page_rail_icon_title, page),
                onSelectedIndexChange = { index ->
                    val updated = railIcons.toMutableList().also { it[page] = PanelSettings.RAIL_ICONS[index] }
                    railIcons = updated
                    scope.launch { withContext(Dispatchers.IO) { ControlCentreGridSettings.setPageRailIcons(context, updated) } }
                },
            )
        }
    }
}

private fun railIconLabel(icon: String): Int = when (icon) {
    "heart" -> R.string.control_centre_grid_page_rail_icon_heart
    "music" -> R.string.control_centre_grid_page_rail_icon_music
    "signal" -> R.string.control_centre_grid_page_rail_icon_signal
    "star" -> R.string.control_centre_grid_page_rail_icon_star
    "home" -> R.string.control_centre_grid_page_rail_icon_home
    else -> R.string.control_centre_grid_page_rail_icon_dot
}
