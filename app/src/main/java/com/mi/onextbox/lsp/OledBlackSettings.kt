package com.mi.onextbox.lsp

import android.content.Context
import com.mi.onextbox.lsp.compat.HookConfigSnapshot

/** OLED 블랙(jangsangin/oledblack): 고른 앱에서 검정에 가까운 단색 배경을 완전 검정으로 그린다. */
internal object OledBlackSettings {
    const val ENABLED = "oled_black_enabled"
    const val PACKAGES = "oled_black_packages"

    fun enabled(context: Context) = LspPreferenceStore.prefs(context).getBoolean(ENABLED, false)

    fun packages(context: Context): Set<String> = normalize(
        LspPreferenceStore.prefs(context).getStringSet(PACKAGES, emptySet()).orEmpty())

    fun setEnabled(context: Context, enabled: Boolean) {
        check(LspPreferenceStore.prefs(context).edit().putBoolean(ENABLED, enabled).commit())
        LspConfig.syncReadableState(context)
        if (enabled) requestScopes(packages(context))
    }

    /** Apps outside the LSPosed scope never load the module, so a new choice also asks for its scope. */
    fun setPackages(context: Context, packages: Set<String>) {
        val added = normalize(packages) - packages(context)
        check(LspPreferenceStore.prefs(context).edit().putStringSet(PACKAGES, normalize(packages)).commit())
        LspConfig.syncReadableState(context)
        if (enabled(context)) requestScopes(added)
    }

    /**
     * Chooses the listed apps that are already in the LSPosed scope; it never widens the scope, so banking apps
     * the user kept out stay out. False when LSPosed is not connected.
     */
    fun selectScoped(context: Context, listed: Set<String>): Boolean {
        val scopes = LspFrameworkService.readSnapshot()?.scopes ?: return false
        setPackages(context, packages(context) + listed.intersect(scopes))
        return true
    }

    fun selectedXposed(packageName: String): Boolean =
        HookConfigSnapshot.boolean(ENABLED, false) == true && !OledBlackRules.isExcluded(packageName) &&
            packageName in HookConfigSnapshot.stringSet(PACKAGES, emptySet()).orEmpty()

    private fun normalize(packages: Set<String>) =
        FluidCloudMediaRules.normalize(packages).filterNotTo(sortedSetOf(), OledBlackRules::isExcluded)

    private fun requestScopes(packages: Set<String>) {
        if (packages.isNotEmpty()) LspFrameworkService.requestScopes(packages)
    }
}
