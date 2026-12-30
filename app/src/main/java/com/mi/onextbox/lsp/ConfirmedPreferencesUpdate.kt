package com.mi.onextbox.lsp

import android.content.SharedPreferences

/** Writes a group of values locally and to the framework, or restores both stores to what they held. */
internal fun commitConfirmedPreferences(
    local: SharedPreferences,
    remote: SharedPreferences,
    values: Map<String, Any?>,
    put: (SharedPreferences.Editor, String, Any?) -> Unit,
    prepareRemote: (SharedPreferences.Editor) -> Unit = {},
    isCurrent: () -> Boolean,
) {
    check(isCurrent()) { "Xposed service changed before saving" }
    fun held(preferences: SharedPreferences) = preferences.all.let { all -> values.keys.associateWith { all[it] } }
    fun write(preferences: SharedPreferences, content: Map<String, Any?>): Boolean {
        val editor = preferences.edit()
        content.forEach { (key, value) -> put(editor, key, value) }
        if (preferences === remote) prepareRemote(editor)
        return editor.commit()
    }
    val previousLocal = held(local)
    val previousRemote = held(remote)
    try {
        check(write(local, values)) { "Local preference commit failed" }
        check(isCurrent()) { "Xposed service disconnected before syncing" }
        check(write(remote, values)) { "Framework preference commit failed" }
        check(isCurrent() && held(remote) == values) { "Framework did not confirm the preferences" }
    } catch (error: Throwable) {
        fun restore(preferences: SharedPreferences, content: Map<String, Any?>) =
            check(write(preferences, content)) { "Could not restore the previous preferences" }
        runCatching { restore(local, previousLocal) }.exceptionOrNull()?.let(error::addSuppressed)
        runCatching { if (isCurrent()) restore(remote, previousRemote) }.exceptionOrNull()?.let(error::addSuppressed)
        throw error
    }
}
