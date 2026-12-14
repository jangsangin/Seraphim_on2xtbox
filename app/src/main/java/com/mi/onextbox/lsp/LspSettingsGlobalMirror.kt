package com.mi.onextbox.lsp

/**
 * Settings.Global copies (oost_*) of ONextBox settings.
 *
 * Every toggle used to be copied into Settings.Global through a root shell, on each change and
 * again on every boot sync. Hooks answer settings from HookConfigSnapshot (API 102 remote
 * preferences), the same reason the system-property mirrors were retired (see [LspPropertyMirror]),
 * so the copies are only kept for the keys that hooks still read straight from Settings.Global:
 * the refresh-rate hookers observe their two switches with a ContentObserver.
 *
 * Keys that other code writes on purpose (eSIM diagnostics, the permission allow-list request and
 * result) are not mirrors and are never deleted by [sweepCommand].
 */
internal object LspSettingsGlobalMirror {
    /** Settings.Global keys that hooks read directly; these are still written on every change. */
    val READ_KEYS: Set<String> = setOf(
        SettingsFixedRefreshRateRules.TOGGLE_KEY,
        LspConfig.SETTINGS_KEY_SETTINGS_FORCE_GLOBAL_EXTREME_REFRESH_RATE,
    )

    /** oost_* keys that are written outside the setting mirror and must survive the sweep. */
    private val OWNED_KEYS: Set<String> = setOf(
        EsimDiagnosticsStore.SETTINGS_KEY_SNAPSHOT,
        PermissionStartAllowList.REQUEST_KEY,
        PermissionStartAllowList.RESULT_KEY,
    )

    fun keeps(key: String): Boolean = key in READ_KEYS

    /**
     * Deletes every oost_* Settings.Global entry that is neither read nor owned, retired features
     * included. After the first cleanup it costs a single `settings list global` per boot sync.
     */
    fun sweepCommand(): String {
        val kept = (READ_KEYS + OWNED_KEYS).sorted().joinToString("|")
        return "settings list global | sed -n 's/^\\(oost_[^=]*\\)=.*/\\1/p' | " +
            "while read -r key; do case \"\$key\" in $kept) ;; " +
            "*) settings delete global \"\$key\" >/dev/null 2>&1 || true ;; esac; done"
    }
}
