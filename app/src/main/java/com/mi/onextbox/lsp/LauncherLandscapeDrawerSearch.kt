package com.mi.onextbox.lsp

import android.graphics.Canvas
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import com.mi.onextbox.lsp.LspConfig.LauncherFeature
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.ModernReflect
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * App search in the stock app drawer in landscape.
 *
 * With an empty search field the launcher moves a second list of suggested apps in, crossfading it with the drawer.
 * In landscape there is no room for it between the search bar and the keyboard: its icons showed up cut off behind the
 * bar, stayed for about half a second and vanished. That list is now left out until something is typed.
 */
internal object LauncherLandscapeDrawerSearch {
    private const val TAG = "LauncherLandscapeSearch"
    private const val LIST = "com.android.launcher3.allapps.OplusAllAppsRecyclerView"
    private val listNames = setOf("apps_list_view_search", "apps_list_view_search_animate")

    private val searchLists = WeakHashMap<View, Boolean>()
    private val inputs = WeakHashMap<View, WeakReference<EditText>>()
    private var failed = false

    fun hook(loader: ClassLoader) {
        SystemUiHookActivation.installReversible(
            "launcher:landscape-drawer-search", setOf(LauncherFeature.HomeRotation.key),
            enabled = { LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.HomeRotation) },
            legacyTarget = { false },
        ) {
            runCatching {
                val draw = ModernReflect.findClass(LIST, loader).getDeclaredMethod("draw", Canvas::class.java)
                ModernHookRegistry.installFast("$TAG:draw", draw, XposedInterface.Hooker { chain ->
                    val list = chain.thisObject as View
                    if (!failed && LauncherLandscapeLayout.landscape(list) && hidden(list)) null else chain.proceed()
                })
                ModernHookRuntime.requireModule().deoptimize(draw)
                HookLog.i(TAG, "Landscape drawer search ready")
            }.onFailure { HookLog.w(TAG, "Landscape drawer search unavailable", it) }
        }
    }

    private fun hidden(list: View): Boolean = runCatching {
        val searchList = searchLists.getOrPut(list) {
            list.id != View.NO_ID && list.resources.getResourceEntryName(list.id) in listNames
        }
        // The iOS style library places its own search list below the bar.
        if (!searchList || LauncherCategoryPageHooker.ownsView(list)) return false
        // The launcher creates the field when search opens, so a missing one is looked up again.
        val input = inputs[list]?.get() ?: findInput(list)?.also { inputs[list] = WeakReference(it) } ?: return false
        input.text.isNullOrEmpty().also { if (it) HookLog.i(TAG, "Suggested apps left out while the search is empty") }
    }.onFailure {
        failed = true
        HookLog.w(TAG, "Landscape drawer search stopped", it)
    }.getOrDefault(false)

    private fun findInput(list: View): EditText? {
        val id = list.resources.getIdentifier("search_container_all_apps", "id", "com.android.launcher")
        val row = generateSequence(list.parent as? ViewGroup) { it.parent as? ViewGroup }
            .firstNotNullOfOrNull { it.findViewById<View>(id) } ?: return null
        val bar = ModernReflect.getObjectField(row, "mSearchViewAnimate") ?: return null
        val input = ModernReflect.callMethod(bar, "getSearchEditText") as? EditText ?: return null
        val target = WeakReference(list)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable?) { target.get()?.invalidate() }
        })
        return input
    }
}
