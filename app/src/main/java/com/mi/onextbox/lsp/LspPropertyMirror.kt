package com.mi.onextbox.lsp

/**
 * Shell commands for the legacy system-property mirrors (persist.sys.oost.* / oost.*).
 *
 * Every property name stays in the shared property area until reboot, and persist.* names come
 * back on every boot, so the mirrors must not grow with the feature list:
 * - persist.* keys are written only for a value other than "0" or "", and are deleted otherwise.
 *   Every Hook-side reader falls back to Settings.Global or the Xposed preferences, which still
 *   carry the real value, so an absent property reads the same as the old "0".
 * - The non-persistent oost.* duplicates are no longer written; a stale one is cleared so it
 *   cannot shadow the fallback chain.
 * Deleting needs resetprop (Magisk, KernelSU or APatch); without it the value is emptied, which
 * readers treat as absent.
 */
internal object LspPropertyMirror {
    private const val PERSIST_PREFIX = "persist.sys.oost."
    private val RESETPROP_BINARIES = listOf(
        "resetprop",
        "/data/adb/magisk/resetprop",
        "/data/adb/ksu/bin/resetprop",
        "/data/adb/ap/bin/resetprop",
    )

    fun isClearedValue(value: String): Boolean = value.isEmpty() || value == "0"

    fun commands(propertyKeys: List<String>, value: String): List<String> =
        propertyKeys.map { key ->
            if (key.startsWith("persist.") && !isClearedValue(value)) {
                "setprop $key ${LspMirrorCommands.quote(value)}"
            } else {
                deleteIfPresent(key)
            }
        }

    /** Removes a property only when it currently holds a value, so repeated syncs stay cheap. */
    fun deleteIfPresent(key: String): String =
        "if [ -n \"$(getprop $key)\" ]; then ${deleteCommand(key)}; fi"

    /**
     * One-shot sweep for mirrors no sync call names any more (retired features): every
     * persist.sys.oost.* holding "0" or "" is deleted, every non-persistent oost.* is cleared.
     */
    fun sweepCommand(): String =
        "getprop | sed -nE 's/^\\[((persist\\.sys\\.)?oost\\.[^]]+)\\]: \\[(.*)\\]\$/\\1 \\3/p' | " +
            "while read -r key value; do " +
            "case \"\$key\" in $PERSIST_PREFIX*) [ -z \"\$value\" ] || [ \"\$value\" = 0 ] || continue;; " +
            "*) [ -n \"\$value\" ] || continue;; esac; " +
            "${deleteCommand("\"\$key\"")}; done"

    private fun deleteCommand(key: String): String {
        // -p also drops the record from /data/property; it is harmless for non-persistent names.
        val attempts = RESETPROP_BINARIES.joinToString(" || ") { "$it -p -d $key >/dev/null 2>&1" }
        return "$attempts || setprop $key ''"
    }
}
