package com.mi.onextbox.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.mi.onextbox.R
import com.mi.onextbox.lsp.LauncherHyperMotionSettings as Motion
import com.mi.onextbox.ui.settings.SettingsGroup
import com.mi.onextbox.ui.settings.SettingsSection
import com.mi.onextbox.ui.settings.SettingsToggleRow
import kotlin.math.roundToInt

@Composable
internal fun LauncherHyperMotionPage() {
    val context = LocalContext.current.applicationContext
    val editor = rememberCustomization(Motion.defaults.keys + Motion.numbers.map { it.key }) { Motion.state(it) }
    val enabled = editor.state.enabled(Motion.ENABLED)
    val stack = enabled && editor.state.enabled(Motion.STACK)
    val depth = enabled && editor.state.enabled(Motion.DEPTH)
    val window = enabled && editor.state.enabled(Motion.WINDOW)

    fun number(number: Motion.Number, value: Int) = editor.save(
        number.key,
        editor.state.copy(values = editor.state.values + (number.key to value)),
    ) { Motion.set(context, number, value) }

    @Composable
    fun Switch(key: String, title: Int, summary: Int, above: Boolean = false, below: Boolean = false) {
        SettingsToggleRow(
            title = stringResource(title),
            summary = stringResource(summary),
            checked = editor.state.enabled(key),
            enabled = key == Motion.ENABLED || enabled,
            interactionEnabled = editor.savingKey == null,
            onCheckedChange = { value ->
                editor.save(key, editor.state.copy(switches = editor.state.switches + (key to value))) {
                    Motion.set(context, key, value)
                }
            },
            hasDividerAbove = above,
            hasDividerBelow = below,
        )
    }

    @Composable
    fun Slider(value: Motion.Number, title: Int, above: Boolean, below: Boolean) {
        val selected = editor.state.value(value)
        FeatureSliderRow(
            heading = stringResource(title),
            currentValue = "$selected%",
            value = selected.toFloat(),
            valueRange = value.min.toFloat()..value.max.toFloat(),
            steps = value.max - value.min - 1,
            interactionEnabled = enabled && editor.savingKey == null,
            onValueChange = {
                editor.state = editor.state.copy(values = editor.state.values + (value.key to it.roundToInt()))
            },
            onValueChangeFinished = { number(value, editor.state.value(value)) },
            onReset = { number(value, value.default) },
            hasDividerAbove = above,
            hasDividerBelow = below,
        )
    }

    SettingsGroup {
        Switch(Motion.ENABLED, R.string.launcher_hyper_motion_enable, R.string.launcher_hyper_motion_summary)
    }

    SettingsSection(title = stringResource(R.string.launcher_hyper_stack_group))
    FeatureAnimatedGroup {
        row(Motion.STACK) { above, below ->
            Switch(Motion.STACK, R.string.launcher_hyper_stack, R.string.launcher_hyper_stack_summary, above, below)
        }
        row(Motion.STACK_BLUR, visible = stack) { above, below ->
            Switch(Motion.STACK_BLUR, R.string.launcher_hyper_stack_blur, R.string.launcher_hyper_stack_blur_summary, above, below)
        }
        row(Motion.stackAmount.key, visible = stack) { above, below ->
            Slider(Motion.stackAmount, R.string.launcher_hyper_stack_amount, above, below)
        }
    }

    SettingsSection(title = stringResource(R.string.launcher_hyper_app_group))
    FeatureAnimatedGroup {
        row(Motion.DEPTH) { above, below ->
            Switch(Motion.DEPTH, R.string.launcher_hyper_depth, R.string.launcher_hyper_depth_summary, above, below)
        }
        row(Motion.depthScale.key, visible = depth) { above, below ->
            Slider(Motion.depthScale, R.string.launcher_hyper_depth_scale, above, below)
        }
        row(Motion.WINDOW) { above, below ->
            Switch(Motion.WINDOW, R.string.launcher_hyper_window, R.string.launcher_hyper_window_summary, above, below)
        }
        row(Motion.speed.key, visible = depth || window) { above, below ->
            Slider(Motion.speed, R.string.launcher_hyper_speed, above, below)
        }
    }
}
