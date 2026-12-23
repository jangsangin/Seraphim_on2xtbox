package com.mi.onextbox.lsp

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

class SettingsAddonContractTest {
    private fun mainFile(path: String): File = listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.isFile }
    private fun source(name: String) = mainFile("java/com/mi/onextbox/$name.kt").readText()

    @Test fun providerIsDeclaredAndOnlySettingsMayCallIt() {
        val manifest = mainFile("AndroidManifest.xml").readText()
        val block = manifest.substringAfter("android:name=\".lsp.SettingsAddonProvider\"").substringBefore("/>")
        assertTrue(block.contains("android:authorities=\"\${applicationId}.settingsaddon\""))
        assertTrue(block.contains("android:exported=\"true\""))
        val contract = source("lsp/SettingsAddonContract")
        assertTrue(contract.contains("const val AUTHORITY = \"com.mi.onextbox.settingsaddon\""))
        val provider = source("lsp/SettingsAddonProvider")
        assertTrue(provider.contains("getPackageUid(C.SETTINGS_PACKAGE, 0)"))
        assertTrue(provider.contains("throw SecurityException"))
    }

    @Test fun hostDrawsStockPreferencesAndKeepsLsposedLogs() {
        val host = source("lsp/SettingsAddonHost")
        listOf("COUISwitchPreference", "COUIMenuPreference", "COUIPreferenceCategory", "COUIJumpPreference",
            "com.coui.appcompat.seekbar.COUISeekBar", "com.android.settings.SubSettings", ":settings:show_fragment_args").forEach {
            assertTrue(it, host.contains(it))
        }
        assertTrue(host.contains("HookLog.i(TAG, \"Settings add-on hooks installed"))
        assertTrue(host.contains("HookLog.i(TAG, \"Add-on page \$page built"))
        assertTrue(host.contains("ModernHookRegistry.unhookPrefix(prefix)"))
        // Settings only renders: no root shells or app settings code in the Settings process.
        listOf("RootShell", "LspPreferenceStore", "Prefs.get", "restartScopePackages").forEach { assertFalse(it, host.contains(it)) }
        // Writes and actions never block the Settings main thread.
        assertTrue(host.substringAfter("private fun change(").substringBefore("private fun action(").contains("worker.execute"))
    }

    @Test fun entryFallsBackToTheAppWithoutAUsableHost() {
        val hooks = source("lsp/SettingsHomeEntryHooker")
        assertTrue(hooks.contains("SettingsAddonHost.hook(loader)"))
        assertTrue(hooks.contains("SettingsAddonHost.intent(loader, SettingsAddonContract.PAGE_MAIN, \"ONextBox\") else null)"))
        assertTrue(hooks.contains("?: Intent.makeMainActivity(ComponentName(MODULE, \"\$MODULE.MainActivity\"))"))
        assertTrue(hooks.contains("extras.getBoolean(ADDON_META) == SettingsHomeEntrySettings.addonXposed()"))
        val settings = source("lsp/SettingsHomeEntrySettings")
        assertTrue(settings.contains("ADDON_KEY = \"settings_home_entry_addon\""))
        assertTrue(settings.contains("val keys = setOf(LEGACY_KEY, POSITION_KEY, ICON_STYLE_KEY, ADDON_KEY)"))
    }

    @Test fun pilotPagesUseTheAppSettingObjects() {
        val pages = source("lsp/SettingsAddonPages")
        listOf("C.PAGE_CONTROL_CENTRE -> controlCentre(context)", "C.PAGE_CORE_PATCH -> corePatch(context)",
            "C.PAGE_BADGES -> badges(context)", "C.PAGE_NOTI_PANEL -> notiPanel(context)").forEach { assertTrue(it, pages.contains(it)) }
        assertTrue(pages.contains("ControlCentreGridSettings.set(context"))
        assertTrue(pages.contains("CorePatchSettings.set(context, option"))
        assertTrue(pages.contains("LauncherFeatureItems.badges"))
        assertTrue(pages.contains("LspConfig.setLauncherFeatureEnabled(context, item.feature"))
        assertTrue(pages.contains("OverlayService.start(context)"))
        assertTrue(pages.contains("Settings.canDrawOverlays(context)"))
    }

    @Test fun addonStringsExistInEnglishAndKorean() {
        val keys = Regex("R\\.string\\.((?:settings_addon|setting_settings_home_entry_addon)[a-z_]*)")
            .findAll(source("lsp/SettingsAddonPages") + source("lsp/SettingsAddonMain") + source("ui/settings/SettingsHomeEntrySettingsGroup"))
            .map { it.groupValues[1] }.toSet()
        assertTrue(keys.size >= 6)
        listOf("values", "values-ko").forEach { locale ->
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(mainFile("res/$locale/strings.xml")).getElementsByTagName("string")
            val names = (0 until nodes.length).map { nodes.item(it).attributes.getNamedItem("name").nodeValue }
            keys.forEach { key -> assertEquals("$locale: $key", 1, names.count { it == key }) }
        }
    }

    @Test fun mainFollowsTheAppNavigationAndPagesShowEveryOptionWithAScopeButton() {
        val pages = source("lsp/SettingsAddonPages")
        // Same 기능 entries, hub pages and words as the app (one shared list, not a copy).
        assertTrue(source("lsp/SettingsAddonMain").contains("featureNavMain()"))
        assertTrue(pages.contains("featureNavChildren(mode)"))
        val features = source("ui/screens/FeaturesScreen")
        assertTrue(features.contains("FeaturePageMode.Desktop -> desktopCategoryLinks().nav()"))
        assertTrue(source("ui/screens/FeatureCategoriesPage").contains("FeatureCategoryLinks(entries = systemUiCategoryLinks(), onOpen = onOpen)"))
        assertTrue(source("lsp/SettingsAddonHost").contains("pageIcon(context, packages)"))
        assertTrue(pages.contains("EnabledFeatureCatalog.entries.filter { it.page == mode"))
        assertTrue(pages.contains("featureRestartPackages(mode)"))
        assertTrue(pages.contains("putString(C.SCOPE, ACTION_SCOPE + mode.name)"))
        val host = source("lsp/SettingsAddonHost")
        assertTrue(host.contains("\"onCreateOptionsMenu\""))
        assertTrue(host.contains("HookLog.i(TAG, \"Add-on scope button shown"))
        assertTrue(mainFile("res/drawable/ic_settings_addon_scope.xml").isFile)
    }

    @Test fun slidersMatchTheAppSliderRow() {
        val pages = source("lsp/SettingsAddonPages")
        assertTrue(pages.contains("s(spec.title) + (spec.sub?.let { \" · \" + s(it) } ?: \"\")"))
        assertTrue(pages.contains("spec.unit, defaultOf(spec.key))"))
        val host = source("lsp/SettingsAddonHost")
        assertTrue(host.contains("\"onBindViewHolder\""))
        assertTrue(host.contains("HookLog.i(TAG, \"Seek bar widget: \$name\")"))
        assertTrue(mainFile("res/drawable/ic_settings_addon_reset.xml").isFile)
    }

    @Test fun openingTheEntryDoesNotWaitForTheAppOrIconsOnTheMainThread() {
        val host = source("lsp/SettingsAddonHost")
        // The Settings home reads the main page in the background (also waking the ONextBox process).
        assertTrue(source("lsp/SettingsHomeEntryHooker").contains("SettingsAddonHost::prefetch"))
        assertTrue(host.substringAfter("fun prefetch(").substringBefore("private fun pageOf(").contains("worker.execute"))
        assertTrue(host.contains("prefetched?.second"))
        // PackageManager icon reads only on the icon worker; bind uses the cache or a blank placeholder.
        val rowIcon = host.substringAfter("private fun rowIcon(").substringBefore("private fun iconSize(")
        assertTrue(rowIcon.contains("iconWorker.execute"))
        assertFalse(host.substringAfter("private fun bind(").substringBefore("private fun pickArtwork(").contains("getApplicationIcon"))
        // The main page is built in the Settings process from the module's resources; the app is only a fallback.
        val main = source("lsp/SettingsAddonMain")
        listOf("AppLogStore", "LspPreferenceStore", "RootShell", "runBlocking").forEach { assertFalse(it, main.contains(it)) }
        assertTrue(host.contains("SettingsAddonMain.bundle(module)"))
        assertTrue(host.contains("createPackageContext(C.AUTHORITY.removeSuffix(\".settingsaddon\"), 0)"))
        assertTrue(source("lsp/SettingsAddonPages").contains("SettingsAddonMain.rows(context)"))
        // Timing stays visible in the LSPosed log.
        assertTrue(host.contains("HookLog.i(TAG, \"Add-on main prefetched"))
    }

    /** A launcher switch added to the app must reach the add-on too: 12-23 the home rotation switch was missing there. */
    @Test fun everyLauncherFeatureGroupIsOnAnAddonPage() {
        val groups = Regex("""LauncherFeatureRows\(LauncherFeatureItems\.(\w+)""")
            .findAll(source("ui/screens/DesktopFeaturesPage") + source("ui/screens/LauncherFeatureRows")).map { it.groupValues[1] }.toSet()
        assertTrue("layout" in groups && "dock" in groups)
        val pages = source("lsp/SettingsAddonPages")
        (groups - "badges").forEach { assertTrue(it, pages.contains("launcherFeatures(context, LauncherFeatureItems.$it)")) }
        assertTrue(pages.contains("rows += badges(context)"))
    }
}
