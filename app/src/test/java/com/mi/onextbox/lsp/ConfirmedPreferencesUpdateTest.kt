package com.mi.onextbox.lsp

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ConfirmedPreferencesUpdateTest {
    private class Store(initial: Map<String, Any?>) {
        var data = initial
        var commits = 0
        var succeed: (Int) -> Boolean = { true }
        val preferences = proxy<SharedPreferences> { _, name, _ ->
            when (name) {
                "getAll" -> data
                "edit" -> editor()
                else -> error(name)
            }
        }

        private fun editor(): SharedPreferences.Editor {
            val next = data.toMutableMap()
            return proxy { self, name, args ->
                when (name) {
                    "putString" -> self.also { next[args[0] as String] = args[1] }
                    "remove" -> self.also { next.remove(args[0]) }
                    "commit" -> succeed(++commits).also { if (it) data = next }
                    else -> error(name)
                }
            }
        }

        private inline fun <reified T : Any> proxy(crossinline action: (Any, String, Array<out Any?>) -> Any?): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { self, method, args ->
                action(self, method.name, args ?: emptyArray())
            } as T
    }

    private fun save(local: Store, remote: Store, values: Map<String, Any?>, current: () -> Boolean = { true }) =
        commitConfirmedPreferences(local.preferences, remote.preferences, values,
            { editor, key, value -> if (value == null) editor.remove(key) else editor.putString(key, value as String) }, isCurrent = current)

    private val before = mapOf("a" to "old", "b" to "keep", "c" to "gone")
    private val change = mapOf("a" to "new", "c" to null)

    @Test fun writesTheWholeGroupInOneCommitPerStore() {
        val local = Store(before); val remote = Store(before)
        save(local, remote, change)
        assertEquals(mapOf("a" to "new", "b" to "keep"), local.data)
        assertEquals(local.data, remote.data)
        assertEquals(1, local.commits)
        assertEquals(1, remote.commits)
    }

    @Test fun failedFrameworkCommitRestoresEveryValue() {
        val local = Store(before); val remote = Store(before)
        remote.succeed = { it > 1 }
        assertThrows(IllegalStateException::class.java) { save(local, remote, change) }
        assertEquals(before, local.data)
        assertEquals(before, remote.data)
    }

    @Test fun lostServiceWritesNothing() {
        val local = Store(before); val remote = Store(before)
        assertThrows(IllegalStateException::class.java) { save(local, remote, change) { false } }
        assertEquals(0, local.commits + remote.commits)
    }
}
