package com.mi.onextbox.lsp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.mi.onextbox.R
import com.mi.onextbox.lsp.SettingsAddonContract as C
import com.mi.onextbox.ui.screens.FeatureNavEntry
import com.mi.onextbox.ui.screens.FeaturePageMode
import com.mi.onextbox.ui.screens.featureNavMain
import com.mi.onextbox.ui.screens.featurePageTitle

/**
 * The add-on main page (the app's 기능 navigation) and the row wire format. Kept apart from [SettingsAddonPages] so
 * the Settings process can build the main page itself from the module's code and resources: it is fixed navigation,
 * so opening the entry needs no call to the ONextBox app (and never waits for its process to start).
 * Nothing here reads app preferences, uses root or writes logs to the app log store.
 */
internal object SettingsAddonMain {
    /** Whole main page as the provider would send it ([C.TITLE], [C.ROWS]); [context] must carry the module's resources. */
    fun bundle(context: Context): Bundle = Bundle().apply {
        putString(C.TITLE, context.getString(R.string.app_name))
        putParcelableArrayList(C.ROWS, ArrayList(rows(context).map(::toBundle)))
    }

    /**
     * Same as the app's 기능 screen: its grid entries in order (with the same app icons) as a list, then the
     * COUI / 도구 / 더보기 rows. Each opens the same page the app opens.
     */
    fun rows(context: Context): List<SettingsAddonRow> {
        val (entries, auxiliary) = featureNavMain()
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(context.getString(R.string.tab_features)))
        rows += entries.map { navRow(context, it) }
        if (auxiliary.isNotEmpty()) {
            rows += SettingsAddonRow.Category("", compact = true)
            rows += auxiliary.map { SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + it.name, featurePageTitle(context, it), "") }
        }
        return rows + module(context)
    }

    fun navRow(context: Context, entry: FeatureNavEntry): SettingsAddonRow.Page {
        // The app titles the installer entry by what is installed; featurePageTitle does the same.
        val title = if (entry.page == FeaturePageMode.AppInstaller) featurePageTitle(context, entry.page) else context.getString(entry.title)
        return SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + entry.page.name, title,
            if (entry.summary == 0) "" else context.getString(entry.summary),
            entry.iconPackages.ifEmpty { if (entry.summary == 0) listOf(C.MODULE_ICON) else emptyList() })
    }

    fun module(context: Context): List<SettingsAddonRow> = listOf(
        SettingsAddonRow.Category(context.getString(R.string.settings_addon_module)),
        SettingsAddonRow.Link(context.getString(R.string.settings_addon_open_app), context.getString(R.string.settings_addon_open_app_summary),
            appIntent(context)),
    )

    fun appIntent(context: Context) = Intent.makeMainActivity(ComponentName(context.packageName, "${context.packageName}.MainActivity"))

    fun toBundle(row: SettingsAddonRow): Bundle = Bundle().apply {
        when (row) {
            is SettingsAddonRow.Category -> {
                putString(C.TYPE, C.TYPE_CATEGORY); putString(C.TITLE, row.title)
                if (row.compact) putBoolean(C.COMPACT, true)
            }
            is SettingsAddonRow.Switch -> {
                putString(C.TYPE, C.TYPE_SWITCH); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putBoolean(C.VALUE, row.checked); putBoolean(C.ENABLED, row.enabled)
                if (row.icons.isNotEmpty()) putStringArray(C.ICONS, row.icons.toTypedArray())
            }
            is SettingsAddonRow.Input -> {
                putString(C.TYPE, C.TYPE_INPUT); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putString(C.VALUE, row.value); putString(C.HINT, row.hint)
            }
            is SettingsAddonRow.Color -> {
                putString(C.TYPE, C.TYPE_COLOR); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putString(C.VALUE, row.value)
                putStringArray(C.LABELS, row.choices.map { it.first }.toTypedArray())
                putStringArray(C.VALUES, row.choices.map { it.second }.toTypedArray())
            }
            is SettingsAddonRow.Choice -> {
                putString(C.TYPE, C.TYPE_CHOICE); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putStringArray(C.LABELS, row.labels.toTypedArray())
                putStringArray(C.VALUES, row.values.toTypedArray()); putString(C.VALUE, row.selected)
            }
            is SettingsAddonRow.Slider -> {
                putString(C.TYPE, C.TYPE_SLIDER); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putInt(C.MIN, row.min); putInt(C.MAX, row.max); putInt(C.VALUE, row.value)
                putString(C.UNIT, row.unit); putInt(C.DEFAULT, row.default); putBoolean(C.ENABLED, row.enabled)
                putInt(C.STEP, row.step); putInt(C.DIVISOR, row.divisor); putBoolean(C.TRIM, row.trim)
                row.reset?.let { putInt(C.RESET, it) }
                row.labels?.let { putStringArray(C.VALUE_LABELS, it.toTypedArray()) }
                row.format?.let { putString(C.FORMAT, it) }
                row.special?.let { (value, label) -> putInt(C.SPECIAL_VALUE, value); putString(C.SPECIAL_LABEL, label) }
            }
            is SettingsAddonRow.Page -> {
                putString(C.TYPE, C.TYPE_PAGE); putString(C.TARGET, row.target); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary)
                if (row.icons.isNotEmpty()) putStringArray(C.ICONS, row.icons.toTypedArray())
            }
            is SettingsAddonRow.Link -> {
                putString(C.TYPE, C.TYPE_LINK); putString(C.TITLE, row.title); putString(C.SUMMARY, row.summary)
                putParcelable(C.INTENT, row.intent)
            }
            is SettingsAddonRow.Action -> {
                putString(C.TYPE, C.TYPE_ACTION); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); row.confirm?.let { putString(C.CONFIRM, it) }
            }
            is SettingsAddonRow.Artwork -> {
                putString(C.TYPE, C.TYPE_ARTWORK); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putBoolean(C.ARTWORK_PICK, row.pick); row.image?.let { putString(C.IMAGE_URI, it) }
                putFloat(C.CROP_X, row.crop.x); putFloat(C.CROP_Y, row.crop.y); putFloat(C.CROP_ZOOM, row.crop.zoom)
                putBoolean(C.ARTWORK_CLASSIC, row.classic); putString(C.MESSAGE, row.error)
                putString(C.DIALOG_TITLE, row.dialogTitle); putString(C.DIALOG_MESSAGE, row.help)
            }
            is SettingsAddonRow.Info -> {
                putString(C.TYPE, C.TYPE_INFO); putString(C.TITLE, row.title); putString(C.SUMMARY, row.summary)
                if (row.icons.isNotEmpty()) putStringArray(C.ICONS, row.icons.toTypedArray())
            }
        }
    }
}
