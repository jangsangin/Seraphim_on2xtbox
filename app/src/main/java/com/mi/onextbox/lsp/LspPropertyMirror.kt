package com.mi.onextbox.lsp

/**
 * Cleans up the retired system-property mirrors (persist.sys.oost.* and oost.*).
 *
 * Settings used to be copied into system properties for every toggle, defaults included. Each
 * name stays in the shared property area until reboot and persist.* names return on every boot,
 * so the mirrors grew with the feature list and could exhaust the area. Nothing writes or reads
 * them any more: OosLspModuleEntry dispatches feature hooks only once HookConfigSnapshot (API 102
 * remote preferences) is available, and the snapshot answers every key, using the default for an
 * absent one. Settings.Global copies are kept only where hooks read them (LspSettingsGlobalMirror);
 * the flag files are still written for the remaining fallbacks.
 *
 * The boot sync runs [sweepCommand] once per sync: a single getprop listing, and a delete only for
 * names that are still present, so after the first cleanup it costs one getprop call. Deleting
 * needs resetprop (Magisk, KernelSU or APatch); without it the value is emptied, which readers
 * treat as absent. Freed space becomes usable after the next reboot.
 */
internal object LspPropertyMirror {
    private val RESETPROP_BINARIES = listOf(
        "resetprop",
        "/data/adb/magisk/resetprop",
        "/data/adb/ksu/bin/resetprop",
        "/data/adb/ap/bin/resetprop",
    )

    /** Removes every remaining oost mirror, including those of retired features. */
    fun sweepCommand(): String =
        "getprop | sed -nE 's/^\\[((persist\\.sys\\.)?oost\\.[^]]+)\\]: \\[.+\\]\$/\\1/p' | " +
            "while read -r key; do ${deleteCommand("\"\$key\"")}; done"

    private fun deleteCommand(key: String): String {
        // -p also drops the record from /data/property; it is harmless for non-persistent names.
        val attempts = RESETPROP_BINARIES.joinToString(" || ") { "$it -p -d $key >/dev/null 2>&1" }
        return "$attempts || setprop $key ''"
    }
}
