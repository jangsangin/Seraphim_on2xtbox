package com.mi.onextbox.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.mi.onextbox.R
import com.mi.onextbox.lsp.ColorGlassImport
import com.mi.onextbox.lsp.ColorGlassPages
import com.mi.onextbox.lsp.ColorGlassSettings
import com.mi.onextbox.lsp.GlassRow
import com.mi.onextbox.ui.common.CouiConfirmDialog
import com.mi.onextbox.ui.settings.SettingsCardRow
import com.mi.onextbox.ui.settings.SettingsColorPicker
import com.mi.onextbox.ui.settings.SettingsSection
import com.mi.onextbox.ui.settings.SettingsToggleRow
import com.mi.onextbox.ui.settings.SettingsWindowDropdownPreference
import dev.glass.soundbar.PanelSettings
import io.github.suqi8.coui.kmp.basic.TextField as CouiTextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import kotlin.math.roundToInt

/** Draws any [ColorGlassPages] page. The rows appear once the master switch is on. */
@Composable
internal fun ColorGlassPage(mode: FeaturePageMode, onOpen: (FeaturePageMode) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val glass = rememberCustomization(setOf(ColorGlassSettings.ENABLED), ColorGlassSettings::enabled)
    val editor = rememberCustomization(ColorGlassSettings.keys, ColorGlassSettings::read)
    LaunchedEffect(app) {
        if (ColorGlassSettings.enabled(app)) ColorGlassSettings.requestInstalledScopes(app)
    }
    if (mode == FeaturePageMode.SoftLightGlass || !glass.state) FeatureAnimatedGroup(animateChanges = true) {
        row(ColorGlassSettings.ENABLED) { above, below ->
            SettingsToggleRow(title = stringResource(R.string.soft_light_glass_title),
                summary = stringResource(R.string.soft_light_glass_summary),
                checked = glass.state, interactionEnabled = glass.savingKey == null,
                hasDividerAbove = above, hasDividerBelow = below,
                onCheckedChange = { next ->
                    glass.save(ColorGlassSettings.ENABLED, next) { ColorGlassSettings.setEnabled(app, next) }
                })
        }
    }
    if (!glass.state) return

    // The activity context follows the app language and night mode.
    val rows = remember(mode, editor.state, LocalConfiguration.current) { ColorGlassPages(context, editor.state).rows(mode) }
    val idle = editor.savingKey == null
    var dragged by remember(mode) { mutableStateOf<Pair<String, Int>?>(null) }
    var confirming by remember(mode) { mutableStateOf<GlassRow.Action?>(null) }
    var importing by remember(mode) { mutableStateOf<GlassRow.Import?>(null) }
    var typing by remember(mode) { mutableStateOf<GlassRow.TextInput?>(null) }
    fun save(key: String, next: PanelSettings) = editor.save(key, next) { ColorGlassSettings.save(app, next) }
    val sendTest = rememberHeadsUpTest()

    val groups = rows.fold(mutableListOf(null as String? to mutableListOf<GlassRow>())) { all, row ->
        if (row is GlassRow.Section) all += row.title to mutableListOf() else all.last().second += row
        all
    }.filter { it.second.isNotEmpty() }
    groups.forEachIndexed { index, (title, content) ->
        key(title ?: index) {
            title?.let { SettingsSection(title = it) }
            FeatureAnimatedGroup(animateChanges = false) {
                content.forEach { row -> when (row) {
                    is GlassRow.Section -> Unit
                    is GlassRow.Toggle -> row(row.key) { above, below ->
                        SettingsToggleRow(title = row.title, summary = row.summary, checked = row.checked,
                            interactionEnabled = idle, hasDividerAbove = above, hasDividerBelow = below,
                            onRowClick = row.page?.let { page -> { onOpen(page) } },
                            onCheckedChange = { save(row.key, row.update(it)) })
                    }
                    is GlassRow.Slider -> row(row.key) { above, below ->
                        val value = dragged?.takeIf { it.first == row.key }?.second ?: row.value
                        val text = when {
                            row.zeroIsDefault && value == 0 -> stringResource(R.string.cg_default)
                            row.divisor > 1 -> "%.2f".format(value / row.divisor.toFloat()) + row.unit
                            else -> "$value${row.unit}"
                        }
                        FeatureSliderRow(heading = row.title,
                            currentValue = if (row.summary.isEmpty()) text else "$text\n${row.summary}",
                            value = value.toFloat(), valueRange = row.range.first.toFloat()..row.range.last.toFloat(), steps = 0,
                            enabled = row.enabled, interactionEnabled = row.enabled && idle,
                            onValueChange = { dragged = row.key to it.roundToInt() },
                            onValueChangeFinished = {
                                dragged?.takeIf { it.first == row.key }?.let { save(row.key, row.update(it.second)) }
                                dragged = null
                            },
                            onReset = { dragged = null; save(row.key, row.update(row.reset)) },
                            hasDividerAbove = above, hasDividerBelow = below)
                    }
                    is GlassRow.Choice -> row(row.key) { _, _ ->
                        SettingsWindowDropdownPreference(title = row.title, items = row.labels, selectedIndex = row.selected,
                            interactionEnabled = idle, onSelectedIndexChange = { save(row.key, row.update(it)) })
                    }
                    is GlassRow.Color -> row(row.key) { above, below ->
                        SettingsColorPicker(title = row.title, selectedColor = row.color?.let { it.toLong() and 0xffffffffL },
                            onColorChange = { save(row.key, row.update(it?.toInt())) },
                            interactionEnabled = idle, hasDividerAbove = above, hasDividerBelow = below)
                    }
                    is GlassRow.Page -> row(row.mode.name) { above, below ->
                        SettingsCardRow(title = row.title, summary = row.summary, showArrow = true,
                            onClick = { onOpen(row.mode) }, hasDividerAbove = above, hasDividerBelow = below)
                    }
                    is GlassRow.Action -> row(row.key) { above, below ->
                        SettingsCardRow(title = row.title, summary = "", hasDividerAbove = above, hasDividerBelow = below,
                            onClick = { if (idle) { if (row.confirm == null) save(row.key, row.update()) else confirming = row } })
                    }
                    is GlassRow.TextInput -> row(row.key) { above, below ->
                        SettingsCardRow(title = row.title, summary = "", showArrow = true,
                            hasDividerAbove = above, hasDividerBelow = below, onClick = { if (idle) typing = row })
                    }
                    is GlassRow.HeadsUpTest -> row("heads-up-test") { above, below ->
                        SettingsCardRow(title = row.title, summary = "", hasDividerAbove = above, hasDividerBelow = below, onClick = sendTest)
                    }
                    is GlassRow.Import -> row(row.key) { above, below ->
                        SettingsCardRow(title = row.title, summary = row.summary, hasDividerAbove = above, hasDividerBelow = below,
                            onClick = { if (idle) importing = row })
                    }
                } }
            }
        }
    }

    // The dialogs keep their last text while they animate out.
    var lastAction by remember { mutableStateOf<GlassRow.Action?>(null) }
    confirming?.let { lastAction = it }
    CouiConfirmDialog(show = confirming != null, title = lastAction?.title.orEmpty(), summary = lastAction?.confirm.orEmpty(),
        negativeText = stringResource(android.R.string.cancel), positiveText = stringResource(android.R.string.ok),
        onDismissRequest = { confirming = null },
        onPositive = { confirming?.let { save(it.key, it.update()) }; confirming = null })
    var lastImport by remember { mutableStateOf<GlassRow.Import?>(null) }
    importing?.let { lastImport = it }
    CouiConfirmDialog(show = importing != null, title = lastImport?.title.orEmpty(), summary = lastImport?.confirm.orEmpty(),
        negativeText = stringResource(android.R.string.cancel), positiveText = stringResource(android.R.string.ok),
        onDismissRequest = { importing = null },
        // The page shows the copied values once the write is over.
        onPositive = { importing?.let { row -> editor.save(row.key, editor.state) { ColorGlassImport.run(app, row.fromFile) } }; importing = null })
    var lastInput by remember { mutableStateOf<GlassRow.TextInput?>(null) }
    typing?.let { lastInput = it }
    val input = rememberTextFieldState()
    LaunchedEffect(typing) { if (typing != null) input.clearText() }
    CouiConfirmDialog(show = typing != null, title = lastInput?.title.orEmpty(), summary = "",
        negativeText = stringResource(android.R.string.cancel), positiveText = stringResource(android.R.string.ok),
        onDismissRequest = { typing = null },
        onPositive = {
            val name = input.text.toString().trim()
            if (name.isNotEmpty()) {
                typing?.let { save(it.key, it.update(name)) }
                typing = null
            }
        },
        content = {
            CouiTextField(state = input, modifier = Modifier.fillMaxWidth(), backgroundMode = TextFieldMode.Line,
                label = lastInput?.hint.orEmpty(), lineLimits = TextFieldLineLimits.SingleLine, showClearButton = true)
        })
}

@Composable
private fun rememberHeadsUpTest(): () -> Unit {
    val context = LocalContext.current
    fun denied() = Toast.makeText(context, R.string.cg_heads_up_test_denied, Toast.LENGTH_LONG).show()
    fun send() { if (!ColorGlassSettings.sendHeadsUpTest(context)) denied() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) send() else denied() }
    return {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) send()
        else permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
