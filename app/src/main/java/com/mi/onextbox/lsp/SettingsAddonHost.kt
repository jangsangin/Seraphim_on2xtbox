package com.mi.onextbox.lsp

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.mi.onextbox.lsp.SettingsAddonContract as C
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernReflect
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Settings-process side of the ONextBox add-on: a stock Settings fragment opened in SubSettings with
 * [C.PAGE_ARG] gets its preference screen replaced by stock COUI preferences built from the app's rows.
 * Values, labels and side effects stay in the app (SettingsAddonProvider); this only renders and forwards.
 */
internal object SettingsAddonHost {
    private const val TAG = "ONextBox-SettingsAddon"
    private const val SUB_SETTINGS = "com.android.settings.SubSettings"
    private const val FRAGMENT_COMPAT = "androidx.preference.PreferenceFragmentCompat"

    /** Hosts tried in order: a plain COUI preference fragment first, then a small stock page. */
    internal val hostCandidates = listOf(
        "com.coui.appcompat.preference.COUIPreferenceFragment",
        "com.android.settings.gestures.PowerMenuSettings",
    )
    internal val categoryClasses = listOf("com.coui.appcompat.preference.COUIPreferenceCategory", "androidx.preference.PreferenceCategory")
    internal val switchClasses = listOf("com.coui.appcompat.preference.COUISwitchPreference", "androidx.preference.SwitchPreferenceCompat")
    internal val choiceClasses = listOf("com.coui.appcompat.preference.COUIMenuPreference", "androidx.preference.ListPreference")
    /** Stock COUI seek bar widget (the thick blue bar the app's sliders imitate); plain SeekBar only as a last resort. */
    internal val seekBarClasses = listOf("com.coui.appcompat.seekbar.COUISeekBar", "android.widget.SeekBar")
    internal val jumpClasses = listOf("com.coui.appcompat.preference.COUIJumpPreference",
        "com.oplus.settings.widget.preference.SettingsSimpleJumpPreference", "androidx.preference.Preference")
    internal val infoClasses = listOf("com.coui.appcompat.preference.COUIPreference", "androidx.preference.Preference")

    private class PageState(val page: String, var signature: List<String> = emptyList(), val rows: MutableList<Pair<Bundle, Any>> = mutableListOf()) {
        var started = false
        var scope: Bundle? = null
        var menuShown = false
    }

    private const val SCOPE_ITEM_ID = 0x0E0B
    private const val SLIDER_BOX = "onextbox_addon_slider"

    /** One slider row: heading in the title, "value+unit" and the reset icon in the summary, the bar below. */
    private class SliderSpec(var value: Int, val min: Int, val max: Int, val default: Int, val unit: String,
                             val format: String?, val special: Pair<Int, String>?, val enabled: Boolean,
                             val step: Int, val divisor: Int, val trim: Boolean, val reset: Int?, val labels: Array<String>?,
                             val commit: (Int) -> Unit) {
        /** The special label shows the stored "system" value until the bar is moved, like the app. */
        var moved = false
        /** Number as the app prints it: "1.5 s" for milliseconds shown in seconds (divisor 1000). */
        private fun number(): String = if (divisor > 1) (value / divisor.toFloat()).toString()
            .let { if (trim) it.removeSuffix(".0") else it } else value.toString()
        fun text() = labels?.getOrNull((value - min) / step) ?: special?.takeIf { it.first == value && !moved }?.second
            ?: format?.let { template ->
                // App templates take either the text ("현재 값: %1$s") or the bare number ("%1$d열", "%1$ddp").
                runCatching { if (Regex("%(1\\$)?d").containsMatchIn(template)) String.format(template, value) else String.format(template, number() + unit) }.getOrNull()
            } ?: (number() + unit)
    }
    private val sliders = WeakHashMap<Any, SliderSpec>()
    private val sliderViews = WeakHashMap<View, Boolean>()
    /** Card breaks marked compact (main list, before COUI), and the full height each shrunk row had. */
    private val gapCategories = WeakHashMap<Any, Boolean>()
    private val gapViews = WeakHashMap<View, Int>()
    @Volatile private var menuHooks = false

    private val pages = WeakHashMap<Any, PageState>()
    /** Image row waiting for the gallery's answer, per add-on fragment. */
    private val pendingArtwork = WeakHashMap<Any, Bundle>()
    private const val ARTWORK_REQUEST = 0x0E0C
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "onextbox-settings-addon").apply { isDaemon = true } }
    /** Row icons are read off the main thread (PackageManager + other apps' resources, ColorOS icon theming). */
    private val iconWorker = Executors.newSingleThreadExecutor { Thread(it, "onextbox-settings-addon-icons").apply { isDaemon = true } }
    /** Rasterised row icons by package list; Settings keeps its process, so later opens draw them at once. */
    private val iconCache = ConcurrentHashMap<String, android.graphics.Bitmap>()
    /** Packages with no icon (not installed and no fallback wanted). */
    private val noIcon = ConcurrentHashMap.newKeySet<String>()
    /** Main page rows fetched in the background while the Settings home is shown, so the tap needs no cross-process call. */
    @Volatile private var prefetched: Pair<Long, Bundle>? = null
    @Volatile private var prefetching = false
    private const val PREFETCH_TTL_MS = 60_000L
    @Volatile private var hostFragment: String? = null
    @Volatile private var hostLoader: ClassLoader? = null

    fun hook(loader: ClassLoader) {
        val prefix = "$TAG@${System.identityHashCode(loader)}:"
        runCatching {
            hostLoader = loader
            val compat = ModernReflect.findClass(FRAGMENT_COMPAT, loader)
            val onCreate = compat.getDeclaredMethod("onCreate", Bundle::class.java)
            ModernHookRegistry.installFast(prefix + "onCreate", onCreate, XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                chain.thisObject?.let { fragment ->
                    if (pageOf(fragment) != null) runCatching { build(fragment, loader) }
                        .onFailure { HookLog.w(TAG, "Could not build add-on page", it) }
                }
                result
            })
            val onStart = compat.declaredMethods.firstOrNull { it.name == "onStart" && it.parameterCount == 0 }
                ?: ModernReflect.findClass("androidx.fragment.app.Fragment", loader).getDeclaredMethod("onStart")
            ModernHookRegistry.installFast(prefix + "onStart", onStart, XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                chain.thisObject?.let { fragment ->
                    val state = pages[fragment] ?: return@let
                    // Values may have changed in a sub page or a permission screen.
                    if (state.started) runCatching { refresh(fragment, loader) }
                        .onFailure { HookLog.w(TAG, "Could not refresh add-on page", it) }
                    state.started = true
                    runCatching { fitUnderAppBar(fragment) }
                        .onFailure { HookLog.w(TAG, "Could not fit add-on list under the title bar", it) }
                    // No title bar menu came (activity without an action bar): show the scope button as a row.
                    (call(fragment, "getListView") as? View)?.postDelayed({
                        if (pages[fragment] === state && !state.menuShown) runCatching { addScopeRow(fragment, loader, state) }
                    }, 700)
                }
                result
            })
            hookScopeMenu(loader, prefix)
            hookSliderRows(loader, prefix)
            hookArtworkResult(loader, prefix)
            HookLog.i(TAG, "Settings add-on hooks installed; host=${host(loader)}; scopeMenu=$menuHooks")
        }.onFailure {
            ModernHookRegistry.unhookPrefix(prefix)
            HookLog.w(TAG, "Settings add-on unavailable; the entry keeps opening the ONextBox app", it)
        }
    }

    /** First usable host fragment, or null when this Settings build has none (caller falls back to the app). */
    fun host(loader: ClassLoader): String? {
        hostFragment?.let { return it }
        val fragmentClass = ModernReflect.findClassIfExists("androidx.fragment.app.Fragment", loader) ?: return null
        val found = hostCandidates.firstOrNull { name ->
            val type = ModernReflect.findClassIfExists(name, loader) ?: return@firstOrNull false
            fragmentClass.isAssignableFrom(type) && !Modifier.isAbstract(type.modifiers) &&
                runCatching { type.getConstructor() }.isSuccess
        }
        hostFragment = found
        return found
    }

    /** Intent that opens [page] inside Settings, or null if no host fragment is usable. */
    fun intent(loader: ClassLoader, page: String, title: String): Intent? {
        val fragment = host(loader) ?: return null
        return Intent().setComponent(ComponentName(C.SETTINGS_PACKAGE, SUB_SETTINGS))
            .putExtra(":settings:show_fragment", fragment)
            .putExtra(":settings:show_fragment_title", title)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(C.PAGE_ARG, page) })
    }

    /**
     * Called when the Settings home shows the entry: wakes the ONextBox process (for the sub pages) and reads the main
     * page's icons on the worker, so opening the entry decodes no icons on the main thread.
     */
    fun prefetch(context: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (prefetching || prefetched?.let { now - it.first < PREFETCH_TTL_MS } == true) return
        prefetching = true
        val app = context.applicationContext ?: context
        worker.execute {
            try {
                val started = android.os.SystemClock.elapsedRealtime()
                // The provider call also starts the ONextBox process, so the sub pages (which still ask the app) open quickly.
                val data = runCatching { providerCall(app, C.METHOD_PAGE, C.PAGE_MAIN) }
                    .onFailure { HookLog.w(TAG, "Add-on main prefetch failed", it) }.getOrNull() ?: localMain(app) ?: return@execute
                val fetched = android.os.SystemClock.elapsedRealtime()
                prefetched = fetched to data
                @Suppress("DEPRECATION")
                val rows = data.getParcelableArrayList<Bundle>(C.ROWS).orEmpty()
                val icons = rows.mapNotNull { it.getStringArray(C.ICONS) }.count { loadIcon(app, it) != null }
                HookLog.i(TAG, "Add-on main prefetched: ${rows.size} rows in ${fetched - started} ms, " +
                    "$icons icons in ${android.os.SystemClock.elapsedRealtime() - fetched} ms")
            } finally {
                prefetching = false
            }
        }
    }

    @Volatile private var localMainFailed = false

    /** The main page built in the Settings process ([SettingsAddonMain]); null (provider is used) if that fails. */
    private fun localMain(context: Context): Bundle? {
        if (localMainFailed) return null
        return runCatching {
            // The ONextBox APK's resources in the Settings process (made each time, so a language change applies).
            val module = context.createPackageContext(C.AUTHORITY.removeSuffix(".settingsaddon"), 0)
            SettingsAddonMain.bundle(module)
        }.onFailure {
            localMainFailed = true
            HookLog.w(TAG, "Add-on main could not be built in Settings; asking the ONextBox app", it)
        }.getOrNull()
    }

    private fun pageOf(fragment: Any): String? =
        (ModernReflect.callMethod(fragment, "getArguments") as? Bundle)?.getString(C.PAGE_ARG)

    private fun providerCall(context: Context, method: String, arg: String?, extras: Bundle? = null): Bundle? =
        context.contentResolver.call(Uri.parse("content://${C.AUTHORITY}"), method, arg, extras)

    private fun build(fragment: Any, loader: ClassLoader) {
        val page = pageOf(fragment) ?: return
        val context = call(fragment, "getContext") as? Context ?: return
        val started = android.os.SystemClock.elapsedRealtime()
        // The main page is fixed navigation: built here from the module's own code and resources, so the tap never
        // waits for the ONextBox app. A prefetched copy and the provider stay as fallbacks.
        val local = if (page == C.PAGE_MAIN) localMain(context) else null
        val cached = if (local == null && page == C.PAGE_MAIN && pages[fragment] == null) prefetched?.second else null
        val data = local ?: cached ?: runCatching { providerCall(context, C.METHOD_PAGE, page) }
            .onFailure { HookLog.w(TAG, "ONextBox did not answer for page $page", it) }.getOrNull()
        val fetched = android.os.SystemClock.elapsedRealtime()
        @Suppress("DEPRECATION")
        val rows = data?.getParcelableArrayList<Bundle>(C.ROWS) ?: emptyList()
        val manager = call(fragment, "getPreferenceManager") ?: return
        val screen = requireNotNull(call(manager, "createPreferenceScreen", context))
        val state = pages.getOrPut(fragment) { PageState(page) }
        state.rows.clear()
        state.scope = data?.takeIf { it.getString(C.SCOPE) != null }
        if (state.scope != null && menuHooks) runCatching { call(fragment, "setHasOptionsMenu", true) }
            .onFailure { HookLog.w(TAG, "Add-on scope menu unavailable", it) }
        var parent: Any = screen
        var order = 0
        if (rows.isEmpty()) create(infoClasses, loader, context)?.let { info ->
            call(info, "setTitle", "ONextBox")
            call(info, "setSummary", "ONextBox app did not respond. Open the app once and try again.")
            add(screen, info, order)
        }
        for (row in rows) {
            val type = row.getString(C.TYPE)
            val preference = when (type) {
                C.TYPE_CATEGORY -> create(categoryClasses, loader, context)
                C.TYPE_SWITCH -> create(switchClasses, loader, context)
                C.TYPE_CHOICE -> create(choiceClasses, loader, context)
                C.TYPE_SLIDER -> create(infoClasses, loader, context)
                C.TYPE_PAGE, C.TYPE_LINK, C.TYPE_ACTION, C.TYPE_INPUT, C.TYPE_COLOR, C.TYPE_ARTWORK -> create(jumpClasses, loader, context)
                C.TYPE_INFO -> create(infoClasses, loader, context)
                else -> null
            } ?: continue
            call(preference, "setPersistent", false)
            row.getString(C.KEY)?.let { call(preference, "setKey", "onextbox_addon_$it") }
            if (type == C.TYPE_CATEGORY) {
                // A heading-less card break: a blank title collapses the category and the cards touch, so keep a gap.
                call(preference, "setTitle", row.getString(C.TITLE).orEmpty().ifEmpty { " " })
                if (row.getBoolean(C.COMPACT)) gapCategories[preference] = true
                add(screen, preference, order++)
                parent = preference
                continue
            }
            add(parent, preference, order++)
            bind(fragment, loader, context, row, preference)
            state.rows += row to preference
        }
        state.signature = signature(rows)
        call(fragment, "setPreferenceScreen", screen)
        if (!menuHooks || state.started && !state.menuShown) runCatching { addScopeRow(fragment, loader, state) }
        data?.getString(C.TITLE)?.let { title -> (context as? Activity)?.title = title }
        runCatching { fitUnderAppBar(fragment) }
        HookLog.i(TAG, "Add-on page $page built with ${rows.size} rows in ${android.os.SystemClock.elapsedRealtime() - started} ms " +
            "(${when { local != null -> "in Settings ${fetched - started} ms"; cached != null -> "prefetched"; else -> "provider ${fetched - started} ms" }})")
        if (cached != null) refresh(fragment, loader)
        if (page == C.PAGE_MAIN && local == null && cached == null) data?.let { prefetched = fetched to it }
    }

    private fun refresh(fragment: Any, loader: ClassLoader) {
        val state = pages[fragment] ?: return
        val context = call(fragment, "getContext") as? Context ?: return
        worker.execute {
            val data = runCatching { providerCall(context, C.METHOD_PAGE, state.page) }.getOrNull() ?: return@execute
            @Suppress("DEPRECATION")
            val rows = data.getParcelableArrayList<Bundle>(C.ROWS) ?: return@execute
            main.post {
                if (pages[fragment] !== state) return@post
                runCatching {
                    if (signature(rows) != state.signature) { build(fragment, loader); return@runCatching }
                    // Same layout: update values in place so the list keeps its scroll position.
                    rows.filter { it.getString(C.TYPE) != C.TYPE_CATEGORY }.zip(state.rows.toList()).forEach { (row, old) ->
                        bind(fragment, loader, context, row, old.second)
                    }
                }.onFailure { HookLog.w(TAG, "Add-on refresh failed", it) }
            }
        }
    }

    /**
     * Scope (restart) button in the title bar, like the refresh button on the app's feature pages. The stock
     * fragment has no menu of its own, so the base Fragment menu callbacks are hooked and filtered to add-on pages.
     */
    private fun hookScopeMenu(loader: ClassLoader, prefix: String) {
        runCatching {
            val fragmentClass = ModernReflect.findClass("androidx.fragment.app.Fragment", loader)
            val create = fragmentClass.declaredMethods.first { it.name == "onCreateOptionsMenu" && it.parameterCount == 2 }
            val selected = fragmentClass.declaredMethods.first { it.name == "onOptionsItemSelected" && it.parameterCount == 1 }
            ModernHookRegistry.installFast(prefix + "scopeMenu", create, XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                val fragment = chain.thisObject
                val state = fragment?.let { pages[it] }
                val menu = chain.args.getOrNull(0) as? Menu
                val scope = state?.scope
                if (state != null && menu != null && scope != null && menu.findItem(SCOPE_ITEM_ID) == null) runCatching {
                    val context = call(fragment, "getContext") as Context
                    val item = menu.add(Menu.NONE, SCOPE_ITEM_ID, Menu.NONE, scope.getString(C.SCOPE_LABEL))
                    scopeIcon(context)?.let(item::setIcon)
                    item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    state.menuShown = true
                    HookLog.i(TAG, "Add-on scope button shown for ${state.page}")
                }.onFailure { HookLog.w(TAG, "Could not add the add-on scope button", it) }
                result
            })
            ModernHookRegistry.installFast(prefix + "scopeSelected", selected, XposedInterface.Hooker { chain ->
                val fragment = chain.thisObject
                val state = fragment?.let { pages[it] }
                val item = chain.args.getOrNull(0) as? MenuItem
                if (state?.scope != null && item?.itemId == SCOPE_ITEM_ID) {
                    confirmScope(fragment, loader, state)
                    true
                } else chain.proceed()
            })
            menuHooks = true
        }.onFailure { HookLog.w(TAG, "Add-on scope menu hooks unavailable; the scope button becomes a row", it) }
    }

    private fun confirmScope(fragment: Any, loader: ClassLoader, state: PageState) {
        val scope = state.scope ?: return
        val context = call(fragment, "getContext") as? Context ?: return
        // Same dialog as the app: message with the scope apps, a "기기 전체 재부팅" box, 취소 / 다시 시작.
        val reboot = scope.getString(C.SCOPE_REBOOT_LABEL)?.let { label -> stockCheck(context, loader, label) }
        val frame = reboot?.first
        StockDialog(context, loader).title(scope.getString(C.SCOPE_TITLE)).message(scope.getString(C.SCOPE_MESSAGE)).view(frame)
            .negative(context.getString(android.R.string.cancel), null)
            .positive(scope.getString(C.SCOPE_LABEL).orEmpty()) {
                val key = if (reboot?.second?.invoke() == true) scope.getString(C.SCOPE_REBOOT) else scope.getString(C.SCOPE)
                key?.let { action(fragment, loader, context, it) }
            }
            .show()
    }

    /** Settings' COUIEditText (the stock rounded input), else a plain EditText. */
    private fun stockEditText(context: Context, loader: ClassLoader): android.widget.EditText =
        ModernReflect.findClassIfExists("com.coui.appcompat.edittext.COUIEditText", loader)
            ?.let { runCatching { it.getConstructor(Context::class.java).newInstance(context) as android.widget.EditText }.getOrNull() }
            ?: android.widget.EditText(context)

    /**
     * A stock COUI check box with its label, padded like the app's "기기 전체 재부팅" row. Returns the view and a
     * reader for its state.
     */
    private fun stockCheck(context: Context, loader: ClassLoader, label: String): Pair<View, () -> Boolean> {
        val density = context.resources.displayMetrics.density
        val box = ModernReflect.findClassIfExists("com.coui.appcompat.checkbox.COUICheckBox", loader)
            ?.let { runCatching { it.getConstructor(Context::class.java).newInstance(context) as View }.getOrNull() }
        val row = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((24 * density).toInt(), (8 * density).toInt(), (24 * density).toInt(), (8 * density).toInt())
        }
        if (box == null) {
            val plain = android.widget.CheckBox(context).apply { text = label }
            row.addView(plain)
            return row to { plain.isChecked }
        }
        val text = android.widget.TextView(context).apply {
            this.text = label
            setPadding((12 * density).toInt(), 0, 0, 0)
            val colors = context.obtainStyledAttributes(intArrayOf(android.R.attr.textColorSecondary))
            try { colors.getColorStateList(0)?.let(::setTextColor) } finally { colors.recycle() }
        }
        row.addView(box)
        row.addView(text)
        fun checked(): Boolean = (box as? android.widget.CompoundButton)?.isChecked
            ?: runCatching { box.javaClass.getMethod("getState").invoke(box) as Int != 0 }.getOrDefault(false)
        fun toggle() {
            if (box is android.widget.CompoundButton) box.toggle()
            else runCatching { box.javaClass.getMethod("setState", Int::class.javaPrimitiveType).invoke(box, if (checked()) 0 else 2) }
        }
        row.setOnClickListener { toggle() }
        if (box !is android.widget.CompoundButton) box.setOnClickListener { toggle() }
        return row to ::checked
    }

    /**
     * Dialogs in the Settings process use the stock COUI dialog (the app's look: rounded glass panel at the bottom,
     * pill buttons). Settings' own COUIAlertDialogBuilder is built by reflection; the plain Android dialog is only a
     * fallback, since in Settings' theme it showed as a bare white box without buttons.
     */
    private class StockDialog(private val context: Context, loader: ClassLoader) {
        private val builder: Any
        private val stock: Boolean
        init {
            val type = listOf("com.coui.appcompat.dialog.COUIAlertDialogBuilder", "androidx.appcompat.app.AlertDialog\$Builder")
                .firstNotNullOfOrNull { ModernReflect.findClassIfExists(it, loader) }
            val style = listOf("COUIAlertDialog_Bottom", "COUIAlertDialog_BottomAssignment", "COUIAlertDialog_Center")
                .map { context.resources.getIdentifier(it, "style", context.packageName) }.firstOrNull { it != 0 }
            val created = type?.let { t ->
                runCatching { if (style != null) t.getConstructor(Context::class.java, Int::class.javaPrimitiveType).newInstance(context, style) else null }
                    .getOrNull() ?: runCatching { t.getConstructor(Context::class.java).newInstance(context) }.getOrNull()
            }
            stock = created != null
            builder = created ?: AlertDialog.Builder(context)
            HookLog.i(TAG, "Add-on dialog: ${builder.javaClass.name} style=$style")
        }
        private fun invoke(name: String, vararg args: Any?): StockDialog {
            val method = builder.javaClass.methods.firstOrNull { m -> m.name == name && m.parameterTypes.size == args.size &&
                m.parameterTypes.zip(args).all { (p, a) -> a == null || p.isInstance(a) || (p == CharSequence::class.java && a is String) } }
            runCatching { method?.invoke(builder, *args) }.onFailure { HookLog.w(TAG, "Dialog $name failed", it) }
            return this
        }
        fun title(text: String?) = invoke("setTitle", text as CharSequence?)
        fun message(text: String?) = invoke("setMessage", text as CharSequence?)
        fun view(view: View?) = if (view == null) this else invoke("setView", view)
        fun positive(label: String, run: () -> Unit) =
            invoke("setPositiveButton", label as CharSequence, DialogInterface.OnClickListener { _, _ -> run() })
        fun negative(label: String, run: (() -> Unit)?) =
            invoke("setNegativeButton", label as CharSequence, DialogInterface.OnClickListener { _, _ -> run?.invoke() })
        fun singleChoice(labels: Array<String>, checked: Int, pick: (DialogInterface, Int) -> Unit) =
            invoke("setSingleChoiceItems", labels.map { it as CharSequence }.toTypedArray(), checked,
                DialogInterface.OnClickListener { dialog, which -> pick(dialog, which) })
        fun show() { invoke("show") }
    }

    /** Fallback when the title bar takes no menu: the same button as the first row of the page. */
    private fun addScopeRow(fragment: Any, loader: ClassLoader, state: PageState) {
        val scope = state.scope ?: return
        val context = call(fragment, "getContext") as? Context ?: return
        val screen = call(fragment, "getPreferenceScreen") ?: return
        if (call(screen, "findPreference", "onextbox_addon_scope") != null) return
        val row = create(jumpClasses, loader, context) ?: return
        call(row, "setPersistent", false)
        call(row, "setKey", "onextbox_addon_scope")
        call(row, "setTitle", scope.getString(C.SCOPE_LABEL))
        scopeIcon(context)?.let { runCatching { call(row, "setIcon", it) } }
        onClick(row, loader) { confirmScope(fragment, loader, state) }
        add(screen, row, -1)
        HookLog.i(TAG, "Add-on scope button shown as a row for ${state.page}")
    }

    /** Refresh icon from the ONextBox APK, tinted like the title bar text. */
    private fun scopeIcon(context: Context): android.graphics.drawable.Drawable? = moduleIcon(context,
        com.mi.onextbox.R.drawable.ic_settings_addon_scope, android.R.attr.textColorPrimary)

    private fun moduleIcon(context: Context, id: Int, tint: Int): android.graphics.drawable.Drawable? = runCatching {
        val module = context.createPackageContext(C.AUTHORITY.removeSuffix(".settingsaddon"), 0)
        val icon = requireNotNull(module.getDrawable(id)).mutate()
        val colors = context.obtainStyledAttributes(intArrayOf(tint))
        try { colors.getColorStateList(0)?.let(icon::setTintList) } finally { colors.recycle() }
        icon
    }.onFailure { HookLog.w(TAG, "Add-on icon unavailable", it) }.getOrNull()

    /**
     * The SubSettings title bar floats over the list. A plain host fragment does not inset its list like the
     * stock pages do, so the first row sat under the title. Pad the list down to the bar's bottom edge.
     */
    private fun fitUnderAppBar(fragment: Any) {
        val list = call(fragment, "getListView") as? View ?: return
        list.post {
            val bar = findAppBar(list.rootView) ?: return@post
            val barAt = IntArray(2).also(bar::getLocationInWindow)
            val listAt = IntArray(2).also(list::getLocationInWindow)
            val needed = barAt[1] + bar.height - listAt[1]
            if (needed <= list.paddingTop) return@post
            list.setPadding(list.paddingLeft, needed, list.paddingRight, list.paddingBottom)
            (list as? ViewGroup)?.clipToPadding = false
            runCatching { call(list, "scrollToPosition", 0) }
            HookLog.i(TAG, "Add-on list padded under title bar: ${needed}px (${bar.javaClass.name})")
        }
    }

    private fun findAppBar(root: View): View? {
        val queue = ArrayDeque<View>().apply { add(root) }
        while (queue.isNotEmpty()) {
            val view = queue.removeFirst()
            var type: Class<*>? = view.javaClass
            while (type != null && type != View::class.java) {
                if (type.simpleName.contains("AppBarLayout") && view.isShown && view.height > 0) return view
                type = type.superclass
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) queue.add(view.getChildAt(index))
        }
        return null
    }

    private fun signature(rows: List<Bundle>) = rows.map { "${it.getString(C.TYPE)}|${it.getString(C.KEY)}|${it.getString(C.TARGET)}" }

    private fun bind(fragment: Any, loader: ClassLoader, context: Context, row: Bundle, preference: Any) {
        val title = row.getString(C.TITLE)
        title?.takeIf { it.isNotEmpty() }?.let { call(preference, "setTitle", it) }
        row.getString(C.SUMMARY)?.takeIf { it.isNotEmpty() }?.let { call(preference, "setSummary", it) }
        // Page rows (app icons in the 기능 list) and app-picker switches carry the app's icon.
        row.getStringArray(C.ICONS)?.let { packages -> rowIcon(preference, context, packages) }
        when (row.getString(C.TYPE)) {
            C.TYPE_SWITCH -> {
                call(preference, "setChecked", row.getBoolean(C.VALUE))
                call(preference, "setEnabled", row.getBoolean(C.ENABLED, true))
                onChange(preference, loader) { value -> change(fragment, loader, context, row.getString(C.KEY)!!, value) }
            }
            C.TYPE_CHOICE -> {
                val labels = row.getStringArray(C.LABELS) ?: emptyArray()
                val values = row.getStringArray(C.VALUES) ?: emptyArray()
                call(preference, "setEntries", labels.map { it as CharSequence }.toTypedArray() as Any)
                call(preference, "setEntryValues", values.map { it as CharSequence }.toTypedArray() as Any)
                runCatching { call(preference, "setDialogTitle", title) }
                val selected = row.getString(C.VALUE)
                call(preference, "setValue", selected)
                assign(preference, labels.getOrNull(values.indexOf(selected)))
                onChange(preference, loader) { value ->
                    assign(preference, labels.getOrNull(values.indexOf(value as? String)))
                    change(fragment, loader, context, row.getString(C.KEY)!!, value)
                }
            }
            C.TYPE_SLIDER -> {
                val key = row.getString(C.KEY)!!
                val value = row.getInt(C.VALUE)
                val special = row.getString(C.SPECIAL_LABEL)?.let { row.getInt(C.SPECIAL_VALUE) to it }
                sliders[preference] = SliderSpec(value, row.getInt(C.MIN), row.getInt(C.MAX), row.getInt(C.DEFAULT, value),
                    row.getString(C.UNIT).orEmpty(), row.getString(C.FORMAT), special, row.getBoolean(C.ENABLED, true),
                    row.getInt(C.STEP, 1).coerceAtLeast(1), row.getInt(C.DIVISOR, 1), row.getBoolean(C.TRIM),
                    if (row.containsKey(C.RESET)) row.getInt(C.RESET) else null, row.getStringArray(C.VALUE_LABELS)) {
                    change(fragment, loader, context, key, it)
                }
                call(preference, "setSummary", sliders[preference]!!.text())
                call(preference, "setSelectable", false)
            }
            C.TYPE_PAGE -> {
                val target = row.getString(C.TARGET) ?: return
                intent(loader, target, title.orEmpty())?.let { call(preference, "setIntent", it) }
            }
            C.TYPE_INPUT -> onClick(preference, loader) {
                val field = stockEditText(context, loader).apply {
                    setText(row.getString(C.VALUE).orEmpty())
                    hint = row.getString(C.HINT)
                    setSingleLine()
                    setSelection(text.length)
                }
                val pad = (24 * context.resources.displayMetrics.density).toInt()
                val frame = android.widget.FrameLayout(context).apply { setPadding(pad, pad / 2, pad, 0); addView(field) }
                StockDialog(context, loader).title(title).view(frame)
                    .negative(context.getString(android.R.string.cancel), null)
                    .positive(context.getString(android.R.string.ok)) {
                        change(fragment, loader, context, row.getString(C.KEY)!!, field.text.toString())
                    }
                    .show()
            }
            C.TYPE_COLOR -> {
                colorSwatch(context, row.getString(C.VALUE))?.let { runCatching { call(preference, "setIcon", it) } }
                onClick(preference, loader) { pickColor(fragment, loader, context, row, title) }
            }
            C.TYPE_LINK -> {
                @Suppress("DEPRECATION")
                (row.getParcelable<Intent>(C.INTENT))?.let { call(preference, "setIntent", it) }
            }
            C.TYPE_ACTION -> onClick(preference, loader) {
                val run = { action(fragment, loader, context, row.getString(C.KEY)!!) }
                val confirm = row.getString(C.CONFIRM)
                if (confirm == null) run() else StockDialog(context, loader).title(title).message(confirm)
                    .negative(context.getString(android.R.string.cancel), null)
                    .positive(context.getString(android.R.string.ok)) { run() }
                    .show()
            }
            C.TYPE_ARTWORK -> onClick(preference, loader) {
                if (row.getBoolean(C.ARTWORK_PICK)) pickArtwork(fragment, row)
                else row.getString(C.IMAGE_URI)?.let { cropArtwork(fragment, loader, context, row, Uri.parse(it), picked = false) }
            }
            C.TYPE_INFO -> call(preference, "setSelectable", false)
        }
    }

    /** The gallery, opened like the app's GetContent (any image); the answer comes to [hookArtworkResult]. */
    private fun pickArtwork(fragment: Any, row: Bundle) {
        val intent = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
        runCatching {
            pendingArtwork[fragment] = row
            call(fragment, "startActivityForResult", intent, ARTWORK_REQUEST)
            HookLog.i(TAG, "Add-on artwork picker opened for ${row.getString(C.KEY)}")
        }.onFailure {
            pendingArtwork.remove(fragment)
            HookLog.w(TAG, "Add-on artwork picker unavailable", it)
            (call(fragment, "getContext") as? Context)?.let { context ->
                Toast.makeText(context, row.getString(C.MESSAGE) ?: "ONextBox: failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * The gallery answers through Fragment.onActivityResult. Hooked on the base Fragment and on the host class's own
     * override (if any); the pending row is taken once, so a result is handled once.
     */
    private fun hookArtworkResult(loader: ClassLoader, prefix: String) {
        runCatching {
            val fragmentClass = ModernReflect.findClass("androidx.fragment.app.Fragment", loader)
            val targets = mutableSetOf<java.lang.reflect.Method>()
            fun declared(type: Class<*>) = type.declaredMethods.firstOrNull { m -> m.name == "onActivityResult" &&
                m.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java)) }
            declared(fragmentClass)?.let(targets::add)
            host(loader)?.let { ModernReflect.findClassIfExists(it, loader) }?.let { type ->
                var current: Class<*>? = type
                while (current != null && current != fragmentClass) { declared(current)?.let(targets::add); current = current.superclass }
            }
            check(targets.isNotEmpty()) { "no onActivityResult" }
            targets.forEachIndexed { index, method ->
                ModernHookRegistry.installFast(prefix + "artworkResult$index", method, XposedInterface.Hooker { chain ->
                    val fragment = chain.thisObject
                    if (fragment == null || chain.args.getOrNull(0) != ARTWORK_REQUEST) return@Hooker chain.proceed()
                    val row = pendingArtwork.remove(fragment) ?: return@Hooker chain.proceed()
                    val data = chain.args.getOrNull(2) as? Intent
                    val uri = data?.data
                    HookLog.i(TAG, "Add-on artwork picked: result=${chain.args.getOrNull(1)} image=${uri != null}")
                    val context = call(fragment, "getContext") as? Context
                    if (chain.args.getOrNull(1) == Activity.RESULT_OK && uri != null && context != null)
                        runCatching { cropArtwork(fragment, loader, context, row, uri, picked = true) }
                            .onFailure { HookLog.w(TAG, "Add-on crop editor failed", it) }
                    null
                })
            }
            HookLog.i(TAG, "Add-on artwork result hooks: ${targets.map { it.declaringClass.name }}")
        }.onFailure { HookLog.w(TAG, "Add-on artwork result hook unavailable", it) }
    }

    /** Card shape of the 장치 정보 OTA card, worked out like the app's editor (Settings' own dimensions). */
    private fun artworkRatio(context: Context, classic: Boolean): Float {
        val res = context.resources
        val width = res.configuration.screenWidthDp
        val classicRatio = (width - 32).coerceAtLeast(1) / 234f
        if (classic) return classicRatio
        return runCatching {
            fun dimension(name: String): Float {
                val id = res.getIdentifier(name, "dimen", context.packageName)
                check(id != 0) { name }
                return res.getDimension(id) / res.displayMetrics.density
            }
            (width - dimension("preference_card_margin_start") - dimension("preference_card_margin_end")) /
                dimension("about_device_ota_item_height")
        }.getOrDefault(classicRatio).coerceAtLeast(.1f)
    }

    /**
     * The app's crop editor in a stock COUI dialog: the image in the card's shape, drag to move, pinch to zoom
     * (1–4×). OK sends the crop (and the picked image) to the app, which saves it exactly as its own editor does.
     */
    private fun cropArtwork(fragment: Any, loader: ClassLoader, context: Context, row: Bundle, image: Uri, picked: Boolean) {
        val key = row.getString(C.KEY) ?: return
        val error = row.getString(C.MESSAGE) ?: "ONextBox: failed"
        val ratio = artworkRatio(context, row.getBoolean(C.ARTWORK_CLASSIC))
        var crop = OtaCrop(row.getFloat(C.CROP_X, .5f), row.getFloat(C.CROP_Y, .5f), row.getFloat(C.CROP_ZOOM, 1f))
        val preview = object : OtaArtworkView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = View.MeasureSpec.getSize(widthMeasureSpec)
                setMeasuredDimension(width, (width / ratio).toInt().coerceAtLeast(1))
            }
        }
        preview.crop = crop
        val density = context.resources.displayMetrics.density
        preview.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, 16 * density)
        }
        preview.clipToOutline = true
        var lastX = 0f; var lastY = 0f; var lastSpan = 0f
        fun focus(event: android.view.MotionEvent): Triple<Float, Float, Float> {
            val skip = if (event.actionMasked == android.view.MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
            var sx = 0f; var sy = 0f; var n = 0
            for (i in 0 until event.pointerCount) if (i != skip) { sx += event.getX(i); sy += event.getY(i); n++ }
            if (n == 0) return Triple(lastX, lastY, 0f)
            val cx = sx / n; val cy = sy / n
            var span = 0f
            if (n > 1) for (i in 0 until event.pointerCount) if (i != skip) span += kotlin.math.hypot(event.getX(i) - cx, event.getY(i) - cy)
            return Triple(cx, cy, if (n > 1) span / n else 0f)
        }
        preview.setOnTouchListener { view, event ->
            val (cx, cy, span) = focus(event)
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> view.parent?.requestDisallowInterceptTouchEvent(true)
                android.view.MotionEvent.ACTION_MOVE -> {
                    val d = preview.drawable
                    if (d != null && d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                        val delta = if (span > 0f && lastSpan > 0f) span / lastSpan else 1f
                        val next = (crop.zoom * delta).coerceIn(1f, 4f)
                        val change = next / crop.zoom
                        val scale = preview.displayScale(crop.zoom)
                        fun adjust(value: Float, extent: Int, source: Int, focusAt: Float, motion: Float): Float {
                            val oldExtra = (source * scale - extent).coerceAtLeast(0f)
                            val newExtra = source * scale * change - extent
                            if (newExtra <= 0f) return .5f
                            return ((value * oldExtra * change + focusAt * (change - 1f) - motion) / newExtra).coerceIn(0f, 1f)
                        }
                        crop = OtaCrop(adjust(crop.x, view.width, d.intrinsicWidth, cx, cx - lastX),
                            adjust(crop.y, view.height, d.intrinsicHeight, cy, cy - lastY), next)
                        preview.crop = crop
                    }
                }
            }
            lastX = cx; lastY = cy; lastSpan = span
            true
        }
        val pad = (24 * density).toInt()
        val frame = android.widget.FrameLayout(context).apply {
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(preview, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        worker.execute {
            val drawable = runCatching {
                OtaArtwork.decode(android.graphics.ImageDecoder.createSource(context.contentResolver, image), 960)
            }.onFailure { HookLog.w(TAG, "Add-on artwork could not be read ($key)", it) }.getOrNull()
            main.post {
                if (drawable != null) preview.setImageDrawable(drawable)
                else Toast.makeText(context, error, Toast.LENGTH_LONG).show()
            }
        }
        StockDialog(context, loader).title(row.getString(C.DIALOG_TITLE)).message(row.getString(C.DIALOG_MESSAGE)).view(frame)
            .negative(context.getString(android.R.string.cancel), null)
            .positive(context.getString(android.R.string.ok)) {
                if (preview.drawable == null) return@positive
                val chosen = crop
                worker.execute { saveArtwork(fragment, loader, context, key, chosen, if (picked) image else null) }
            }
            .show()
        HookLog.i(TAG, "Add-on crop editor shown for $key (picked=$picked, ratio=$ratio)")
    }

    /** Sends the crop, and for a new image an open descriptor of it (plus its URI, readable by the app as a fallback). */
    private fun saveArtwork(fragment: Any, loader: ClassLoader, context: Context, key: String, crop: OtaCrop, image: Uri?) {
        val extras = Bundle().apply {
            putFloat(C.CROP_X, crop.x); putFloat(C.CROP_Y, crop.y); putFloat(C.CROP_ZOOM, crop.zoom)
        }
        var descriptor: android.os.ParcelFileDescriptor? = null
        if (image != null) {
            extras.putString(C.IMAGE_URI, image.toString())
            runCatching {
                context.grantUriPermission(C.AUTHORITY.removeSuffix(".settingsaddon"), image, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.onFailure { HookLog.w(TAG, "Add-on artwork URI grant failed", it) }
            descriptor = runCatching { context.contentResolver.openFileDescriptor(image, "r") }
                .onFailure { HookLog.w(TAG, "Add-on artwork descriptor unavailable", it) }.getOrNull()
            descriptor?.let { extras.putParcelable(C.IMAGE_FD, it) }
        }
        val result = try {
            runCatching { providerCall(context, C.METHOD_ARTWORK, key, extras) }
                .recoverCatching { error ->
                    // A descriptor the binder would not carry: send the URI alone (granted above).
                    if (descriptor == null) throw error
                    HookLog.w(TAG, "ONextBox artwork $key with descriptor failed; retrying with the URI", error)
                    extras.remove(C.IMAGE_FD)
                    providerCall(context, C.METHOD_ARTWORK, key, extras)
                }
                .onFailure { HookLog.w(TAG, "ONextBox artwork $key failed", it) }.getOrNull()
        } finally {
            runCatching { descriptor?.close() }
        }
        HookLog.i(TAG, "artwork $key crop=$crop new=${image != null} ok=${result?.getBoolean(C.OK)}")
        main.post { report(fragment, loader, context, result) }
    }

    /** Round swatch of a #AARRGGBB colour, sized like a row icon; null when the row uses the default colour. */
    private fun colorSwatch(context: Context, value: String?): android.graphics.drawable.Drawable? {
        val color = value?.takeIf { it.isNotEmpty() }?.let { runCatching { android.graphics.Color.parseColor(it) }.getOrNull() } ?: return null
        val size = (24 * context.resources.displayMetrics.density).toInt()
        return android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(color)
            setStroke((context.resources.displayMetrics.density).toInt().coerceAtLeast(1), 0x33000000)
            setSize(size, size)
        }
    }

    /** The app's colour choices as a stock list dialog; "직접 입력" asks for a hex value. */
    private fun pickColor(fragment: Any, loader: ClassLoader, context: Context, row: Bundle, title: String?) {
        val labels = row.getStringArray(C.LABELS) ?: return
        val values = row.getStringArray(C.VALUES) ?: return
        val key = row.getString(C.KEY) ?: return
        StockDialog(context, loader).title(title)
            .singleChoice(labels, values.indexOf(row.getString(C.VALUE).orEmpty())) { dialog, which ->
                dialog.dismiss()
                val value = values[which]
                if (value != C.COLOR_CUSTOM) { change(fragment, loader, context, key, value); return@singleChoice }
                val field = stockEditText(context, loader).apply {
                    setText(row.getString(C.VALUE).orEmpty().ifEmpty { "#FF" })
                    hint = "#AARRGGBB"
                    setSingleLine()
                    setSelection(text.length)
                }
                val pad = (24 * context.resources.displayMetrics.density).toInt()
                val frame = android.widget.FrameLayout(context).apply { setPadding(pad, pad / 2, pad, 0); addView(field) }
                StockDialog(context, loader).title(labels[which]).view(frame)
                    .negative(context.getString(android.R.string.cancel), null)
                    .positive(context.getString(android.R.string.ok)) { change(fragment, loader, context, key, field.text.toString().trim()) }
                    .show()
            }
            .negative(context.getString(android.R.string.cancel), null)
            .show()
    }

    /** COUIMenuPreference shows the chosen label as its "assignment"; plain ListPreference uses the summary. */
    private fun assign(preference: Any, label: String?) {
        if (label == null) return
        runCatching { call(preference, "setAssignment", label) }
    }

    private fun change(fragment: Any, loader: ClassLoader, context: Context, key: String, value: Any?) {
        val extras = Bundle()
        when (value) {
            is Boolean -> extras.putBoolean(C.VALUE, value)
            is Int -> extras.putInt(C.VALUE, value)
            is String -> extras.putString(C.VALUE, value)
            else -> return
        }
        worker.execute {
            val result = runCatching { providerCall(context, C.METHOD_SET, key, extras) }
                .onFailure { HookLog.w(TAG, "ONextBox write $key failed", it) }.getOrNull()
            HookLog.i(TAG, "set $key=$value ok=${result?.getBoolean(C.OK)}")
            main.post { report(fragment, loader, context, result) }
        }
    }

    private fun action(fragment: Any, loader: ClassLoader, context: Context, key: String) {
        worker.execute {
            val result = runCatching { providerCall(context, C.METHOD_ACTION, key) }
                .onFailure { HookLog.w(TAG, "ONextBox action $key failed", it) }.getOrNull()
            HookLog.i(TAG, "action $key ok=${result?.getBoolean(C.OK)}")
            main.post { report(fragment, loader, context, result) }
        }
    }

    private fun report(fragment: Any, loader: ClassLoader, context: Context, result: Bundle?) {
        val message = result?.getString(C.MESSAGE) ?: if (result?.getBoolean(C.OK) == true) null else "ONextBox: failed"
        message?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        if (result == null || !result.getBoolean(C.OK) || result.getBoolean(C.REFRESH)) refresh(fragment, loader)
    }

    private fun onChange(preference: Any, loader: ClassLoader, handler: (Any?) -> Unit) {
        val type = ModernReflect.findClass("androidx.preference.Preference\$OnPreferenceChangeListener", loader)
        val listener = Proxy.newProxyInstance(loader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "onPreferenceChange" -> { handler(args?.getOrNull(1)); true }
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                else -> "OnextboxAddonChange"
            }
        }
        call(preference, "setOnPreferenceChangeListener", listener)
    }

    private fun onClick(preference: Any, loader: ClassLoader, handler: () -> Unit) {
        val type = ModernReflect.findClass("androidx.preference.Preference\$OnPreferenceClickListener", loader)
        val listener = Proxy.newProxyInstance(loader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "onPreferenceClick" -> { handler(); true }
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                else -> "OnextboxAddonClick"
            }
        }
        call(preference, "setOnPreferenceClickListener", listener)
    }

    /**
     * Slider rows look like the app's FeatureSliderRow: heading, value with a reset icon, then the stock COUI bar.
     * A plain COUIPreference row is used and the bar is added under its summary when the row is bound. Rows are
     * recycled, so a bound row that is not a slider gets its original summary back.
     */
    private fun hookSliderRows(loader: ClassLoader, prefix: String) {
        runCatching {
            val preference = ModernReflect.findClass("androidx.preference.Preference", loader)
            val bind = preference.declaredMethods.first { it.name == "onBindViewHolder" && it.parameterCount == 1 }
            ModernHookRegistry.installFast(prefix + "sliderBind", bind, XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                val holder = chain.args.getOrNull(0)
                val item = holder?.let { runCatching { it.javaClass.getField("itemView").get(it) as? View }.getOrNull() }
                if (item != null) runCatching { fitGap(item, chain.thisObject?.let { gapCategories[it] } == true) }
                if (item != null) {
                    val spec = chain.thisObject?.let { sliders[it] }
                    if (spec != null) runCatching { showSlider(item, spec, loader) }
                        .onFailure { HookLog.w(TAG, "Could not draw add-on slider", it) }
                    else if (sliderViews.containsKey(item)) runCatching { clearSlider(item) }
                }
                result
            })
        }.onFailure { HookLog.w(TAG, "Add-on slider rows unavailable", it) }
    }

    /**
     * A blank-titled category row keeps a whole heading's height. On the main list (노티패널 → COUI) that gap read
     * as too wide, so a compact break is halved once its height is known; a recycled row gets its height back.
     */
    private fun fitGap(item: View, gap: Boolean) {
        val lp = item.layoutParams ?: return
        if (!gap) {
            if (gapViews.remove(item) != null) { lp.height = ViewGroup.LayoutParams.WRAP_CONTENT; item.layoutParams = lp }
            return
        }
        val full = gapViews[item]
        if (full != null) { lp.height = full / 2; item.layoutParams = lp; return }
        item.post {
            val height = item.height
            if (height <= 0 || gapViews.containsKey(item)) return@post
            gapViews[item] = height
            lp.height = height / 2
            item.layoutParams = lp
        }
    }

    private fun showSlider(item: View, spec: SliderSpec, loader: ClassLoader) {
        val context = item.context
        val box = item.findViewWithTag<LinearLayout>(SLIDER_BOX) ?: wrapSummary(item, loader) ?: return
        val summary = box.getChildAt(0) as TextView
        val bar = box.getChildAt(1)
        summary.visibility = View.VISIBLE
        summary.text = spec.text()
        val dp = context.resources.displayMetrics.density
        resetIcon(context)?.let { icon ->
            val size = (20 * dp).toInt()
            icon.setBounds(0, 0, size, size)
            summary.setCompoundDrawablesRelative(null, null, icon, null)
            summary.compoundDrawablePadding = (6 * dp).toInt()
        }
        summary.setOnClickListener {
            spec.value = spec.default
            spec.moved = false
            setProgress(bar, spec)
            summary.text = spec.text()
            spec.commit(spec.reset ?: spec.value)
        }
        // The bar runs over step indices from 0 (a recycled bar may carry another row's min).
        if (hasIntSetter(bar.javaClass, "setMin")) call(bar, "setMin", 0)
        call(bar, "setMax", (spec.max - spec.min) / spec.step)
        setProgress(bar, spec)
        bar.isEnabled = spec.enabled
        summary.isEnabled = spec.enabled
        val setter = bar.javaClass.methods.first { it.name == "setOnSeekBarChangeListener" && it.parameterCount == 1 }
        val listener = Proxy.newProxyInstance(setter.parameterTypes[0].classLoader, arrayOf(setter.parameterTypes[0])) { proxy, method, args ->
            when (method.name) {
                "onProgressChanged" -> {
                    if (args?.getOrNull(2) == true) {
                        spec.value = (spec.min + (args[1] as Int) * spec.step).coerceIn(spec.min, spec.max)
                        spec.moved = true
                        summary.text = spec.text()
                    }
                    null
                }
                "onStopTrackingTouch" -> { spec.commit(spec.value); null }
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "OnextboxAddonSlider"
                else -> null
            }
        }
        setter.invoke(bar, listener)
        sliderViews[item] = true
    }

    private fun setProgress(bar: View, spec: SliderSpec) {
        call(bar, "setProgress", (spec.value - spec.min) / spec.step)
    }

    /** Puts the row's summary and a new seek bar in one vertical box in the summary's place. */
    private fun wrapSummary(item: View, loader: ClassLoader): LinearLayout? {
        val summary = item.findViewById<TextView>(android.R.id.summary) ?: return null
        val parent = summary.parent as? ViewGroup ?: return null
        val context = item.context
        val bar = createSeekBar(loader, context) ?: return null
        val index = parent.indexOfChild(summary)
        val params = summary.layoutParams.also { it.width = ViewGroup.LayoutParams.MATCH_PARENT }
        parent.removeViewAt(index)
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = SLIDER_BOX
            addView(summary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (12 * context.resources.displayMetrics.density).toInt()
            })
        }
        parent.addView(box, index, params)
        return box
    }

    /** A recycled slider row shown for another preference: put its summary back where it was. */
    private fun clearSlider(item: View) {
        val box = item.findViewWithTag<LinearLayout>(SLIDER_BOX) ?: return
        val parent = box.parent as? ViewGroup ?: return
        val summary = box.getChildAt(0) as TextView
        val index = parent.indexOfChild(box)
        val params = box.layoutParams
        box.removeView(summary)
        parent.removeViewAt(index)
        summary.setCompoundDrawablesRelative(null, null, null, null)
        summary.setOnClickListener(null)
        summary.isClickable = false
        parent.addView(summary, index, params)
        sliderViews.remove(item)
    }

    @Volatile private var seekBarClass: Class<*>? = null

    private fun createSeekBar(loader: ClassLoader, context: Context): View? {
        seekBarClass?.let { type -> return runCatching { ModernReflect.newInstance(type, context) as View }.getOrNull() }
        for (name in seekBarClasses) {
            val type = ModernReflect.findClassIfExists(name, loader) ?: continue
            val ok = hasIntSetter(type, "setMax") && hasIntSetter(type, "setProgress") &&
                type.methods.any { it.name == "setOnSeekBarChangeListener" && it.parameterCount == 1 }
            if (!ok) { HookLog.w(TAG, "Seek bar $name lacks setMax/setProgress/listener"); continue }
            val created = runCatching { ModernReflect.newInstance(type, context) as View }
                .onFailure { HookLog.w(TAG, "Seek bar $name could not be created", it) }.getOrNull() ?: continue
            seekBarClass = type
            HookLog.i(TAG, "Seek bar widget: $name")
            return created
        }
        return null
    }

    private fun hasIntSetter(type: Class<*>, name: String) =
        type.methods.any { it.name == name && it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType }

    /**
     * The app icon a 기능 entry shows in the app (first installed package), or the ONextBox icon for entries the app
     * draws a glyph for. Drawn at a fixed size so stock rows don't stretch full-size adaptive icons.
     * A cached icon is set at once; otherwise the row gets a blank icon of the same size (no layout jump) and the
     * icon is read on [iconWorker] and set when ready.
     */
    private fun rowIcon(preference: Any, context: Context, packages: Array<String>) {
        fun set(bitmap: android.graphics.Bitmap) = runCatching {
            call(preference, "setIcon", android.graphics.drawable.BitmapDrawable(context.resources, bitmap))
        }.onFailure { e -> HookLog.w(TAG, "Row icon not set", e) }
        pageIcon(context, packages)?.let { set(it); return }
        if (packages.joinToString(",") in noIcon) return
        val size = iconSize(context)
        runCatching { call(preference, "setIcon", blank(context, size)) }
        val app = context.applicationContext ?: context
        iconWorker.execute {
            val bitmap = loadIcon(app, packages) ?: return@execute
            main.post { set(bitmap) }
        }
    }

    /** The icon if it was already read (prefetch or an earlier open); never touches PackageManager. */
    private fun pageIcon(context: Context, packages: Array<String>): android.graphics.Bitmap? = iconCache[packages.joinToString(",")]

    private fun iconSize(context: Context) = (36 * context.resources.displayMetrics.density).toInt()

    private fun blank(context: Context, size: Int) = android.graphics.drawable.BitmapDrawable(context.resources,
        android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ALPHA_8))

    /** Reads and rasterises one row icon (any thread); cached by package list. */
    private fun loadIcon(context: Context, packages: Array<String>): android.graphics.Bitmap? {
        val key = packages.joinToString(",")
        iconCache[key]?.let { return it }
        val pm = context.packageManager
        val icon = packages.firstNotNullOfOrNull { name ->
            runCatching {
                if (name == C.MODULE_ICON) pm.getApplicationIcon(C.AUTHORITY.removeSuffix(".settingsaddon"))
                else pm.getApplicationIcon(name)
            }.getOrNull()
        } ?: if (packages.any { it != C.MODULE_ICON }) pm.defaultActivityIcon else { noIcon += key; return null }
        // Not installed: the app shows the system's default app icon for these entries, so do the same.
        val size = iconSize(context)
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, size, size)
        icon.draw(android.graphics.Canvas(bitmap))
        iconCache[key] = bitmap
        return bitmap
    }

    /** Reset icon from the ONextBox APK, tinted like secondary text (the app's history icon). */
    private fun resetIcon(context: Context): android.graphics.drawable.Drawable? = moduleIcon(context,
        com.mi.onextbox.R.drawable.ic_settings_addon_reset, android.R.attr.textColorSecondary)

    private fun create(candidates: List<String>, loader: ClassLoader, context: Context, needs: List<String> = emptyList()): Any? {
        for (name in candidates) {
            val type = ModernReflect.findClassIfExists(name, loader) ?: continue
            // A stock class without the expected int setters would silently show a wrong value.
            if (needs.any { need -> type.methods.none { it.name == need && it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType } }) continue
            val created = runCatching { ModernReflect.newInstance(type, context) }.getOrNull() ?: continue
            return created
        }
        HookLog.w(TAG, "No stock preference among $candidates")
        return null
    }

    private fun add(parent: Any, preference: Any, order: Int) {
        call(preference, "setOrder", order)
        check(call(parent, "addPreference", preference) == true) { "Could not add add-on row" }
    }

    private fun call(owner: Any, name: String, vararg args: Any?) = ModernReflect.callMethod(owner, name, *args)
}
