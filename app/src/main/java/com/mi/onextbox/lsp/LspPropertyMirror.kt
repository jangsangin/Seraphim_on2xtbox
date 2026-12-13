package com.mi.onextbox.lsp

/**
 * Retires the legacy system-property mirrors (persist.sys.oost.* and oost.*).
 *
 * Settings used to be copied into system properties for every toggle, defaults included. Each
 * name stays in the shared property area until reboot and persist.* names return on every boot,
 * so the mirrors grew with the feature list and could exhaust the area. They are not needed:
 * OosLspModuleEntry dispatches feature hooks only once HookConfigSnapshot (API 102 remote
 * preferences) is available, and the snapshot then answers every key, using the default for an
 * absent one, so a Hook read never reaches the property step. Settings.Global and the flag files
 * are still written by the same sync for the remaining fallbacks.
 *
 * Nothing here writes a property. A sync only removes mirrors that still hold a value; deleting
 * needs resetprop (Magisk, KernelSU or APatch), and without it the value is emptied, which
 * readers treat as absent. Freed space becomes usable after the next reboot.
 */
internal object LspPropertyMirror {
    private val RESETPROP_BINARIES = listOf(
        "resetprop",
        "/data/adb/magisk/resetprop",
        "/data/adb/ksu/bin/resetprop",
        "/data/adb/ap/bin/resetprop",
    )

    /** The sync commands for [propertyKeys]: removal only, whatever the setting's value. */
    fun commands(propertyKeys: List<String>): List<String> = propertyKeys.map(::deleteIfPresent)

    /** Removes a property only when it currently holds a value, so repeated syncs stay cheap. */
    fun deleteIfPresent(key: String): String =
        "if [ -n \"$(getprop $key)\" ]; then ${deleteCommand(key)}; fi"

    /** Removes every remaining oost mirror, including those of retired features no sync names. */
    fun sweepCommand(): String =
        "getprop | sed -nE 's/^\\[((persist\\.sys\\.)?oost\\.[^]]+)\\]: \\[.+\\]\$/\\1/p' | " +
            "while read -r key; do ${deleteCommand("\"\$key\"")}; done"

    private fun deleteCommand(key: String): String {
        // -p also drops the record from /data/property; it is harmless for non-persistent names.
        val attempts = RESETPROP_BINARIES.joinToString(" || ") { "$it -p -d $key >/dev/null 2>&1" }
        return "$attempts || setprop $key ''"
    }
}
