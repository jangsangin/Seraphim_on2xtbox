package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.HookCall
import android.content.Context
import android.database.ContentObserver
import android.os.Bundle
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.ModernReflect as Reflect
import java.lang.reflect.Method

/** Launcher builds with bottom-search initialization inlined into LauncherSharedPrefs. */
internal object LauncherDockSearch17 {
    private const val PACKAGE = "com.android.launcher.bottomsearch."
    private const val TAG = "ONextBox-Launcher"
    private const val LAYOUT_CATEGORY = "category_launcher_layout"
    private const val DOMESTIC_ENTRY = "launcher_search_style_setting_entry"
    private const val GLOBAL_ENTRY = "key_dock_search_settings"

    fun resolve(loader: ClassLoader): LauncherDockSearchTargets? =
        runCatching { LauncherDockSearchTargets(loader) }
            .onFailure { HookLog.w(TAG, "Inlined dock search targets unavailable", it) }.getOrNull()

    private fun hook(method: Method, before: Boolean = false, body: (HookCall) -> Unit) {
        ModernHookRegistry.installFast("dockSearch:" + method.toGenericString(), method, HookInterceptor(
            before = fun(param: HookCall) { if (before) body(param) },
            after = fun(param: HookCall) { if (!before && param.throwable == null) body(param) },
        ))
    }

    // R8 inlined the constructors into their callers. Run the same Object constructor
    // and populate all non-default fields before publishing the proxy to the launcher.
    private fun allocate(type: Class<*>): Any = ModernHookRuntime.requireModule()
        .getInvoker(Any::class.java.getDeclaredConstructor()).newInstanceSpecial(type)

    fun install(targets: LauncherDockSearchTargets, mode: Int) {
        val loader = targets.loader
        val international = mode == LspConfig.LAUNCHER_SEARCH_BAR_MODE_INTERNATIONAL
        val proxy = targets.proxy
        val selected = if (international) targets.export else targets.domestic
        val support = targets.support(selected)
        val init = loader.loadClass("com.android.common.util.LauncherSharedPrefs")
            .getDeclaredMethod("initOtaVersionUpdate", Context::class.java)
        val region = targets.region
        fun selectProxy(context: Context) {
            if (selected.isInstance(proxy.get(null))) return
            val instance = allocate(selected)
            val mutexField = targets.mutex(selected)
            val mutex = mutexField.type.getDeclaredConstructor().newInstance()
            mutexField.set(instance, mutex)
            if (international) {
                targets.cached(true).setInt(instance, -1)
                targets.exportComponent.set(instance, targets.defaultComponent())
                targets.exportTag.set(instance, "ExportBottomSearch")
                val key = "selected_search_engine_aga"
                targets.engineChanged.invoke(targets.engineOwner.get(null), Settings.Secure.getString(context.contentResolver, key))
                context.contentResolver.registerContentObserver(Settings.Secure.getUriFor(key), true,
                    targets.exportObserver().get(null) as ContentObserver)
            } else {
                val interpolator = targets.domesticInterpolator()
                interpolator.set(instance, interpolator.type.getDeclaredConstructor().newInstance())
                targets.cached(false).setInt(instance, -1)
            }
            proxy.set(null, instance)
        }
        hook(init, before = true) { param ->
            if (region.getBoolean(null) != international) selectProxy(param[0] as Context)
        }
        val launcher = loader.loadClass("com.android.launcher.Launcher")
        hook(launcher.getDeclaredMethod("onCreate", Bundle::class.java), before = true) { param ->
            selectProxy(param.thisObject as Context)
            HookLog.i(TAG, "Dock search mode=$mode, active=" + proxy.get(null)?.javaClass?.name)
        }
        if (international) {
            val probe = targets.exportProbe
            val cached = targets.cached(true)
            hook(support, before = true) { param ->
                val context = param[0] as? Context ?: return@hook
                if (cached.getInt(param.thisObject) == -1) runCatching { probe.invoke(param.thisObject, context) }
                // The Google flag probe fails on firmware whose Google app never received the
                // OEM dock flag, which hid the bar and locked the entry. The widget only needs the app.
                param.result = cached.getInt(param.thisObject) == 1 || LauncherSearchEntryGuard.hasGoogleApp(context)
            }
            hook(targets.barEnabled, before = true) { param ->
                val impl = proxy.get(null) ?: return@hook
                param.result = support.invoke(impl, param[0]) == true &&
                    targets.switchedOn.invoke(null, param[0]) == true
            }
            runCatching { hookContainerTouch(loader) }
                .onFailure { HookLog.w(TAG, "Google bar touch handling unavailable", it) }
            hook(targets.saveSwitch) { param ->
                if (param[2] == true && !region.getBoolean(null)) {
                    val launcher = Reflect.callStaticMethod(loader.loadClass("com.android.launcher3.taskbar.TaskbarUtils"), "getOplusLauncher")
                    val impl = proxy.get(null)
                    if (launcher != null && selected.isInstance(impl)) targets.refreshBar.invoke(impl, launcher, false)
                }
            }
        } else {
            val providerSupported = targets.domesticProbe
            val cached = targets.cached(false)
            hook(support, before = true) { param ->
                val context = param[0] as? Context ?: targets.applicationContext.get(null) as? Context ?: return@hook
                if (cached.getInt(param.thisObject) == -1) providerSupported.invoke(param.thisObject, context)
                param.result = cached.getInt(param.thisObject) == 1
            }
            // The same product filter was also inlined in the widget scheduling path.
            // Dispatch the launcher's own job; it owns the switch, widget host and removal.
            val baseLauncher = loader.loadClass("com.android.launcher3.Launcher")
            val job = loader.loadClass(PACKAGE + "DomesticBottomSearch\$addOrDeleteBottomSearchWidget\$2")
                .declaredConstructors.single { it.parameterCount == 4 &&
                    it.parameterTypes.take(3) == listOf(selected, baseLauncher, java.lang.Boolean.TYPE) }
                .apply { isAccessible = true }
            val scope = targets.coroutineScope
            val dispatch = targets.dispatch
            hook(targets.domesticAllowed(), before = true) { param ->
                param.result = support.invoke(param.thisObject, param[0])
            }
            hook(targets.domesticSchedule, before = true) { param ->
                val activity = param[0] as Context
                if (param[1] == true || support.invoke(param.thisObject, activity) == true) {
                    val lifecycle = Reflect.callMethod(activity, "getLifecycle")
                    val block = job.newInstance(param.thisObject, activity, param[1], null)
                    dispatch.invoke(null, scope.invoke(null, lifecycle), null, null, block, 3)
                }
                param.result = null
            }
        }
        runCatching { installSettings(loader, international, targets) }
            .onFailure { HookLog.w(TAG, "Native search settings adapter unavailable", it) }
    }

    /**
     * On a domestic region the bar's container owns taps until the widget content arrives and sends them to the
     * browser search. The export build leaves every tap to the Google widget; do the same for the Google bar.
     */
    private fun hookContainerTouch(loader: ClassLoader) {
        val container = loader.loadClass(PACKAGE + "BottomSearchBoxContainerView")
        hook(container.getDeclaredMethod("onInterceptTouchEvent", MotionEvent::class.java), before = true) { param ->
            param.result = false
        }
        val constructor = container.getDeclaredConstructor(Context::class.java, AttributeSet::class.java)
        ModernHookRegistry.installFast("dockSearch:container", constructor) { chain ->
            val result = chain.proceed()
            (chain.thisObject as? View)?.setOnClickListener(null)
            result
        }
    }

    private fun installSettings(loader: ClassLoader, international: Boolean, targets: LauncherDockSearchTargets) {
        val fragment = loader.loadClass(LauncherDockSearchTargets.SETTINGS_FRAGMENT)
        val preference = loader.loadClass("androidx.preference.Preference")
        val category = loader.loadClass("androidx.preference.PreferenceCategory")
        // The launcher drops the unused entry from the screen but keeps it in a field. Field names
        // move between builds, the preference keys do not.
        val fields = fragment.declaredFields.filter { preference.isAssignableFrom(it.type) }.onEach { it.isAccessible = true }
        fun find(owner: Any, key: String): Any? = fields.firstNotNullOfOrNull { field ->
            field.get(owner)?.takeIf { Reflect.callMethod(it, "getKey") == key }
        }
        val nativeListener = if (international) runCatching { targets.nativeListener }
            .onFailure { HookLog.w(TAG, "Native search settings page unavailable", it) }.getOrNull() else null
        val retained = java.util.WeakHashMap<Any, Boolean>()
        fun update(owner: Any) {
            val group = find(owner, LAYOUT_CATEGORY) ?: return
            val entry = find(owner, if (international) GLOBAL_ENTRY else DOMESTIC_ENTRY) ?: return
            retained[entry] = true
            val other = find(owner, if (international) DOMESTIC_ENTRY else GLOBAL_ENTRY)
            if (other != null && Reflect.callMethod(other, "getParent") === group) Reflect.callMethod(group, "j", other)
            if (Reflect.callMethod(entry, "getParent") !== group) Reflect.callMethod(group, "g", entry)
            LauncherSearchEntryGuard.keepEnabled(entry, loader)
            if (nativeListener != null && Reflect.callMethod(entry, "getOnPreferenceClickListener") == null) {
                val listener = allocate(nativeListener)
                nativeListener.declaredFields.single {
                    !java.lang.reflect.Modifier.isStatic(it.modifiers) && (it.type == fragment || it.type == Any::class.java)
                }.apply { isAccessible = true }.set(listener, owner)
                Reflect.callMethod(entry, "setOnPreferenceClickListener", listener)
            }
        }
        for (method in listOf("onCreatePreferences", "onResume")) {
            hook(fragment.getDeclaredMethod(method)) { param -> param.thisObject?.let(::update) }
        }
        // Layout compatibility callbacks can remove the entry after onResume.
        val remove = category.methods.single {
            it.name in setOf("removePreference", "j") && it.returnType == java.lang.Boolean.TYPE &&
                it.parameterTypes.contentEquals(arrayOf(preference))
        }
        hook(remove, before = true) { param ->
            if (retained[param[0]] == true) param.result = false
        }
    }
}
