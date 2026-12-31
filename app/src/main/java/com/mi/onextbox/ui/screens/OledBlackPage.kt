package com.mi.onextbox.ui.screens

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mi.onextbox.R
import com.mi.onextbox.lsp.LspPreferenceStore
import com.mi.onextbox.lsp.OledBlackRules
import com.mi.onextbox.lsp.OledBlackSettings
import com.mi.onextbox.ui.settings.FeatureSettingWriteQueue
import com.mi.onextbox.ui.settings.SettingsCardRow
import com.mi.onextbox.ui.settings.SettingsDivider
import com.mi.onextbox.ui.settings.SettingsGroup
import com.mi.onextbox.ui.settings.SettingsToggleRow
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** OLED 블랙: 켜기, 모두 선택/해제, 다시 시작, 그 아래에 적용할 앱 목록 */
@Composable
internal fun OledBlackPage(modifier: Modifier, backdrop: LayerBackdrop?, onBack: () -> Unit) {
    PackageSelectionPage(modifier, backdrop, onBack, R.string.oled_black_title,
        OledBlackSettings.PACKAGES, OledBlackSettings::packages, OledBlackSettings::setPackages,
        accepts = { !OledBlackRules.isExcluded(it) }) { OledBlackHeader() }
}

/** The apps the page lists, for "select all" here and in the Settings add-on. Call off the main thread. */
internal fun oledBlackListedPackages(context: Context, locale: Locale): Set<String> =
    ManageableAppCatalog.load(context, locale).mapTo(mutableSetOf()) { it.packageName }

@Composable
private fun OledBlackHeader() {
    val app = LocalContext.current.applicationContext
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(OledBlackSettings.enabled(app)) }
    var saving by remember { mutableStateOf(false) }
    var restartTargets by remember { mutableStateOf<List<String>?>(null) }
    DisposableEffect(app) {
        val prefs = LspPreferenceStore.prefs(app)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (!saving && (key == null || key == OledBlackSettings.ENABLED)) enabled = OledBlackSettings.enabled(app)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun write(action: () -> Unit) {
        if (saving) return
        saving = true
        val pending = FeatureSettingWriteQueue.application.enqueue(action)
        scope.launch {
            try { pending.await() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { Toast.makeText(app, R.string.enabled_features_save_failed, Toast.LENGTH_LONG).show() }
            finally { saving = false; enabled = OledBlackSettings.enabled(app) }
        }
    }

    SettingsGroup {
        SettingsToggleRow(
            title = stringResource(R.string.oled_black_enable),
            summary = stringResource(R.string.oled_black_enable_summary),
            checked = enabled,
            interactionEnabled = !saving,
            hasDividerBelow = true,
            onCheckedChange = { next -> if (!saving) { enabled = next; write { OledBlackSettings.setEnabled(app, next) } } },
        )
        SettingsDivider()
        SettingsCardRow(
            title = stringResource(R.string.oled_black_select_all),
            summary = stringResource(R.string.oled_black_select_all_summary),
            hasDividerAbove = true,
            hasDividerBelow = true,
            onClick = {
                write {
                    if (!OledBlackSettings.selectScoped(app, oledBlackListedPackages(app, locale))) scope.launch {
                        Toast.makeText(app, R.string.oled_black_no_lsposed, Toast.LENGTH_LONG).show()
                    }
                }
            },
        )
        SettingsDivider()
        SettingsCardRow(
            title = stringResource(R.string.oled_black_select_none),
            summary = "",
            hasDividerAbove = true,
            hasDividerBelow = true,
            onClick = { write { OledBlackSettings.setPackages(app, emptySet()) } },
        )
        SettingsDivider()
        SettingsCardRow(
            title = stringResource(R.string.oled_black_restart),
            summary = stringResource(R.string.oled_black_restart_summary),
            showArrow = true,
            hasDividerAbove = true,
            onClick = {
                val selected = OledBlackSettings.packages(app).toList()
                if (selected.isEmpty()) Toast.makeText(app, R.string.oled_black_none_selected, Toast.LENGTH_SHORT).show()
                else restartTargets = selected
            },
        )
    }
    Text(
        text = stringResource(R.string.oled_black_notice),
        style = COUITheme.textStyles.footnote1.copy(fontSize = 12.sp, lineHeight = 18.sp),
        color = COUITheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, bottom = 16.dp),
    )
    FeatureRestartConfirmDialog(
        show = restartTargets != null,
        title = stringResource(R.string.oled_black_restart),
        targets = restartTargets.orEmpty(),
        onDismissRequest = { restartTargets = null },
    )
}
