package com.mi.onextbox.lsp

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.appwidget.AppWidgetHostView
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.os.SystemClock
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.mi.onextbox.lsp.LauncherCategoryPageRules.Direction
import com.mi.onextbox.lsp.LspConfig.LauncherFeature
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.HookActivationScope
import com.mi.onextbox.lsp.compat.HotReloadLifecycle
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.ModernReflect
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

// Native app category entry beyond the rightmost home page.
internal object LauncherCategoryPageHooker {
    private const val TAG = "LauncherCategoryPage"
    private val pendingPaletteJobs = AtomicInteger()
    @Volatile private var panelView: (View) -> Boolean = { false }

    /** Whether [view] belongs to the iOS style library and not to the stock drawer. */
    fun ownsView(view: View): Boolean = panelView(view)

    /** Cards that currently have a landscape size, with the top padding they had before. */
    private val landscapeCards: MutableMap<View, Int> = Collections.synchronizedMap(WeakHashMap())

    /** App stores that belong to a library page; the native drawer has its own. */
    private val panelStores: MutableMap<Any, Boolean> = Collections.synchronizedMap(WeakHashMap())
    fun isLibraryStore(store: Any?): Boolean = store != null && panelStores[store] == true

    /** Undo the landscape size: cards share a pool with the native drawer, which never resets these values. */
    private fun restoreLandscapeCard(card: View) {
        val paddingTop = landscapeCards.remove(card) ?: return
        (card.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.width = ViewGroup.LayoutParams.MATCH_PARENT
            it.rightMargin = 0
            card.layoutParams = it
        }
        if (card.paddingTop == 0 && paddingTop != 0) {
            card.setPadding(card.paddingLeft, paddingTop, card.paddingRight, card.paddingBottom)
        }
        card.scaleX = 1f
        card.scaleY = 1f
        LauncherLandscapeCategories.refit(card)
    }

    /** The bind hook is gone once the page is switched off, so every card is restored when a landscape page closes. */
    private fun restoreLandscapeCards() {
        val cards = synchronized(landscapeCards) { landscapeCards.keys.toList() }
        cards.forEach { card ->
            runCatching { restoreLandscapeCard(card) }
                .onFailure { HookLog.w(TAG, "Landscape library: card size could not be restored", it) }
        }
        if (cards.isNotEmpty()) HookLog.i(TAG, "Landscape library: restored ${cards.size} cards")
    }

    fun hook(loader: ClassLoader) {
        var idle: () -> Boolean = { true }
        SystemUiHookActivation.installReversible(
            "launcher:category-page", setOf(LauncherFeature.RightmostCategories.key),
            enabled = { LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.RightmostCategories) },
            canDeactivate = { idle() },
        ) {
            HookActivationScope.current?.own { idle = { true } }
            installPage(loader) { idle = it }
        }
    }

    private fun installPage(loader: ClassLoader, onIdle: (() -> Boolean) -> Unit) {
        runCatching {
            val api = NativeApi(loader)
            val sessions = ConcurrentHashMap<Activity, Session>()
            HotReloadLifecycle.register("launcher:category-page",
                canReload = { pendingPaletteJobs.get() == 0 && sessions.values.all { it.canReload } },
                detach = {
                    sessions.values.toList().forEach { it.dispose() }
                    sessions.clear()
                })
            fun isPanelView(view: Any?): Boolean = view is View && sessions.values.any { it.isPanelView(view) }
            panelView = { isPanelView(it) }
            fun isActivePanelView(view: Any?): Boolean = view is View && sessions.values.any { it.hasActivePanel && it.isPanelView(view) }
            fun libraryList(match: (LauncherLibraryList) -> Boolean): LauncherLibraryList? =
                sessions.values.firstNotNullOfOrNull { session -> session.libraryList?.takeIf(match) }
            val unavailable = WeakHashMap<Activity, Boolean>()
            val failedGestures = WeakHashMap<Activity, Boolean>()
            onIdle {
                pendingPaletteJobs.get() == 0 &&
                    sessions.none { (activity, session) -> session.ownsGesture && activity.hasWindowFocus() } &&
                    failedGestures.none { (activity, claimed) -> claimed && activity.hasWindowFocus() }
            }
            val reordering = ThreadLocal<Session>()
            fun install(method: Method, callback: (XposedInterface.Chain) -> Any?) {
                ModernHookRegistry.installFast("$TAG:${method.toGenericString()}", method, XposedInterface.Hooker(callback))
            }
            val standardLoader = ModernReflect.findClass("com.android.launcher3.model.OplusStandardLoaderResults", loader)
            val baseLoader = ModernReflect.findClass("com.android.launcher3.model.OplusBaseLoaderResults", loader)
            install(baseLoader.getDeclaredMethod("shouldBindAllAppsForTaskbar")) { chain ->
                // Standard mode binds taskbar data by default; categories need the full app list.
                LauncherCategoryPageRules.shouldBindApps(
                    LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.RightmostCategories),
                    chain.thisObject?.javaClass === standardLoader, chain.proceed() as Boolean,
                )
            }
            install(standardLoader.getDeclaredMethod("preBindAllApps")) { chain ->
                val result = chain.proceed()
                if (chain.thisObject?.javaClass === standardLoader &&
                    LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.RightmostCategories)
                ) {
                    runCatching { api.prepareStandardCategories(chain.thisObject!!) }
                        .onFailure { HookLog.w(TAG, "Failed to prepare standard-mode category data", it) }
                }
                result
            }
            install(api.launcher.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)) { chain ->
                val activity = chain.thisObject as? Activity ?: return@install chain.proceed()
                val event = chain.getArg(0) as? MotionEvent ?: return@install chain.proceed()
                if (!LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.RightmostCategories)) {
                    val claimed = failedGestures.remove(activity) == true || sessions[activity]?.ownsGesture == true
                    runCatching { sessions.remove(activity)?.dispose() }
                        .onFailure { HookLog.w(TAG, "Failed to close category entry", it) }
                    if (claimed && event.actionMasked != MotionEvent.ACTION_DOWN) {
                        if (event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL) {
                            failedGestures[activity] = true
                        }
                        return@install true
                    }
                    return@install chain.proceed()
                }
                failedGestures[activity]?.let { claimed ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) failedGestures.remove(activity)
                    else {
                        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                            failedGestures.remove(activity)
                        }
                        return@install if (claimed) true else chain.proceed()
                    }
                }
                if (unavailable[activity] == true) return@install chain.proceed()
                var session = sessions[activity]
                val handled = try {
                    if (session == null) {
                        session = Session(activity, api)
                        sessions[activity] = session
                    }
                    session.handle(event) {
                        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        try { chain.proceed(arrayOf(cancel)) } finally { cancel.recycle() }
                    }
                } catch (error: Throwable) {
                    val claimed = session?.ownsGesture == true
                    runCatching { session?.abort() }
                        .onFailure { HookLog.w(TAG, "Failed to restore native state", it) }
                    runCatching { session?.dispose() }
                    sessions.remove(activity)
                    if (error is NoSuchMethodException || error is NoSuchFieldException || error is LinkageError) {
                        unavailable[activity] = true
                    }
                    failedGestures[activity] = claimed
                    HookLog.w(TAG, "Category entry unavailable, keeping native gestures", error)
                    claimed
                }
                if (!handled) runCatching { session?.traceTap(event) }
                    .onFailure { HookLog.w(TAG, "Library tap trace unavailable", it) }
                if (handled) true else chain.proceed()
            }
            install(api.launcher.getDeclaredMethod("onBackPressed")) { chain ->
                val session = sessions[chain.thisObject]
                val handled = runCatching { session?.handleBack() == true }.getOrElse { error ->
                    runCatching { session?.abort() }
                    HookLog.w(TAG, "Category back gesture unavailable", error)
                    false
                }
                if (handled) null else chain.proceed()
            }
            val activation = HookActivationScope.current
            fun reopenAfterRotation(activity: Activity) {
                val workspace = ModernReflect.callMethod(activity, "getWorkspace") as? View ?: return
                val listener = object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(view: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, oR: Int, ob: Int) {
                        if (r - l == oR - ol && b - t == ob - ot) return
                        view.removeOnLayoutChangeListener(this)
                        view.post {
                            if (activity.isDestroyed || unavailable[activity] == true) return@post
                            // The page may have been switched off while the screen was turning.
                            if (activation?.active == false || HotReloadLifecycle.isRetiring ||
                                !LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.RightmostCategories)
                            ) return@post
                            val session = sessions[activity] ?: Session(activity, api).also { sessions[activity] = it }
                            if (session.ownsGesture || session.hasActivePanel) return@post
                            runCatching { session.reopen() }
                                .onSuccess { HookLog.i(TAG, "Category page reopened after rotation: $it") }
                                .onFailure { error ->
                                    runCatching { session.abort(closeLibrary = true) }
                                    sessions.remove(activity)
                                    HookLog.w(TAG, "Category page could not reopen after rotation", error)
                                }
                        }
                    }
                }
                workspace.addOnLayoutChangeListener(listener)
                workspace.postDelayed({ workspace.removeOnLayoutChangeListener(listener) }, 1500L)
            }
            for (name in listOf("onPause", "onDestroy", "onConfigurationChanged")) {
                val method = if (name == "onConfigurationChanged") {
                    api.launcher.getDeclaredMethod(name, Configuration::class.java)
                } else api.launcher.getDeclaredMethod(name)
                install(method) { chain ->
                    val activity = chain.thisObject as? Activity
                    if (activity != null) {
                        val rotated = name == "onConfigurationChanged" && LauncherLandscapeLayout.enabled() &&
                            sessions[activity]?.reopensAfter(chain.getArg(0) as? Configuration) == true
                        if (name == "onConfigurationChanged") sessions[activity]?.let {
                            HookLog.i(TAG, "Category configuration changed: open=${it.hasActivePanel}, reopen=$rotated")
                        }
                        if (rotated) runCatching { reopenAfterRotation(activity) }
                            .onFailure { HookLog.w(TAG, "Category page rotation listener unavailable", it) }
                        if (name == "onPause") sessions[activity]?.onPaused()
                        runCatching {
                            sessions[activity]?.abort(restoreState = name != "onDestroy", closeLibrary = name == "onConfigurationChanged")
                            if (name != "onPause") sessions[activity]?.dispose(restoreState = name != "onDestroy")
                        }
                            .onFailure { HookLog.w(TAG, "Failed to restore category transition", it) }
                        if (name != "onPause") {
                            sessions.remove(activity)
                            unavailable.remove(activity)
                            failedGestures.remove(activity)
                        }
                    }
                    chain.proceed()
                }
            }
            install(api.stateManager.getDeclaredMethod("onStateTransitionStart", api.baseState)) { chain ->
                val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                session?.let {
                    runCatching { session.onNativeStateChange(chain.getArg(0)) }
                        .onFailure { HookLog.w(TAG, "Failed to release category gesture", it) }
                }
                if (session?.isPanelDestination(chain.getArg(0)) == true) api.panelModeScope.withDrawer { chain.proceed() }
                else chain.proceed()
            }
            install(api.stateManager.getDeclaredMethod("onStateTransitionEnd", api.baseState)) { chain ->
                val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                val result = if (session?.isPanelDestination(chain.getArg(0)) == true)
                    api.panelModeScope.withDrawer { chain.proceed() } else chain.proceed()
                session?.let {
                    runCatching { session.onNativeStateComplete(chain.getArg(0)) }
                        .onFailure { HookLog.w(TAG, "Failed to restore drawer entry", it) }
                }
                result
            }
            install(api.stateManager.getDeclaredMethod("getStateHandlers")) { chain ->
                val handlers = chain.proceed()
                sessions.values.firstOrNull { it.manager === chain.thisObject }?.remapHandlers(handlers) ?: handlers
            }
            install(api.stateManager.getDeclaredMethod(
                "goToState", api.baseState, Boolean::class.javaPrimitiveType, Long::class.javaPrimitiveType,
                Animator.AnimatorListener::class.java,
            )) { chain ->
                val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                if (session?.shouldReturnToPanel(chain.getArg(0)) == true) {
                    val args = chain.args.toTypedArray()
                    args[0] = api.state("ALL_APPS")
                    HookLog.d(TAG, "Category app return target: ALL_APPS")
                    session.keepReturnState()
                    return@install api.panelModeScope.withDrawer { chain.proceed(args) }
                }
                val horizontalExit = chain.getArg(1) == true && runCatching { session?.handleHomeDestination(
                        chain.getArg(0), chain.getArg(3) as? Animator.AnimatorListener,
                    ) == true }.getOrElse {
                        runCatching { session?.abort() }
                        HookLog.w(TAG, "Category home transition unavailable", it)
                        false
                    }
                if (horizontalExit) null
                else if (session?.isPanelDestination(chain.getArg(0)) == true) api.panelModeScope.withDrawer { chain.proceed() }
                else chain.proceed()
            }
            install(api.stateManager.getDeclaredMethod("getRestState")) { chain ->
                val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                if (session?.retainsAppReturn == true) api.state("ALL_APPS") else chain.proceed()
            }
            for (method in api.stateManager.declaredMethods.filter { it.name in setOf(
                "createAnimationToNewWorkspace", "createAnimationToNewWorkspaceInternal", "goToStateAnimated",
                "goToToggleStateWithSpringStart",
            ) }) {
                install(method) { chain ->
                    val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                    if (session?.shouldReturnToPanel(chain.getArg(0)) != true) {
                        return@install if (session?.isPanelDestination(chain.getArg(0)) == true)
                            api.panelModeScope.withDrawer { chain.proceed() } else chain.proceed()
                    }
                    val args = chain.args.toTypedArray()
                    args[0] = api.state("ALL_APPS")
                    HookLog.d(TAG, "Category app return animation: ${method.name}")
                    session.keepReturnState()
                    api.panelModeScope.withDrawer { chain.proceed(args) }
                }
            }
            // Select the return target before the gesture to avoid briefly showing the home page.
            runCatching {
                val type = ModernReflect.findClassIfExists("com.android.quickstep.r3", loader)
                    ?: LauncherDexResolver.type(loader, "category-home-return") { dex ->
                        dex.findMethod { matcher { usingStrings("resetFullscreenProgress, state =")
                            paramTypes("com.android.launcher3.BaseQuickstepLauncher"); returnType = "void" } }.single().className
                    }
                val homeTarget = type.declaredMethods.single {
                    !it.isBridge && it.parameterTypes.singleOrNull()?.name ==
                        "com.android.quickstep.GestureState\$GestureEndTarget" &&
                        api.baseState.isAssignableFrom(it.returnType)
                }
                val getActivity = type.declaredMethods.single {
                    it.parameterCount == 0 && Modifier.isStatic(it.modifiers) &&
                        Activity::class.java.isAssignableFrom(it.returnType)
                }.apply { isAccessible = true }
                install(homeTarget) { chain ->
                    if ((chain.getArg(0) as? Enum<*>)?.name != "HOME") return@install chain.proceed()
                    val activity = getActivity.invoke(null)
                    if (sessions[activity]?.retainsAppReturn == true) api.state("ALL_APPS") else chain.proceed()
                }
            }.onFailure { HookLog.w(TAG, "Category gesture return target unavailable", it) }
            val injector = ModernReflect.findClass("com.android.launcher3.statemanager.StateManagerInjector", loader)
            install(injector.getDeclaredMethod("injectReapplyState")) { chain ->
                val activity = ModernReflect.getObjectField(chain.thisObject!!, "mActivity")
                if (sessions[activity]?.shouldRetainPanelState() != true) chain.proceed()
                // Keep the standalone page when native checks reset standard-mode ALL_APPS to NORMAL.
                else api.panelModeScope.withDrawer { chain.proceed() }
            }
            val drawerGuard = ModernReflect.findClass("com.android.launcher3.allapps.OplusDrawerCanBeBlockedUtilsKt", loader)
            install(drawerGuard.declaredMethods.single { it.name == "isDrawerOpenGestureAtCollapsedProgress" }) { chain ->
                // Horizontal pages do not use the native vertical drawer expansion progress.
                if (sessions[chain.getArg(0)]?.hasActivePanel == true) false else chain.proceed()
            }
            for (name in listOf(
                "com.android.launcher3.uioverrides.touchcontrollers.OplusPortraitStatesTouchController",
                "com.android.launcher3.uioverrides.touchcontrollers.PortraitStatesTouchController",
                "com.android.launcher3.touch.AllAppsSwipeController",
            )) {
                val touchController = ModernReflect.findClassIfExists(name, loader) ?: continue
                install(touchController.getDeclaredMethod("canInterceptTouch\$2", MotionEvent::class.java)) { chain ->
                    val activity = ModernReflect.getObjectField(chain.thisObject!!, "mLauncher")
                    // Disable only the standalone drawer toggle; retain native RecyclerView scrolling.
                    if (sessions[activity]?.hasActivePanel == true) false else chain.proceed()
                }
            }
            for (name in listOf(
                "com.android.launcher3.uioverrides.touchcontrollers.NavBarToHomeTouchController",
                "com.android.launcher3.uioverrides.touchcontrollers.OplusPortraitStatesTouchController",
            )) {
                val touchController = ModernReflect.findClass(name, loader)
                install(touchController.getDeclaredMethod("onControllerInterceptTouchEvent", MotionEvent::class.java)) { chain ->
                    val activity = ModernReflect.getObjectField(chain.thisObject!!, "mLauncher")
                    if (sessions[activity]?.hasActivePanel == true) false else chain.proceed()
                }
            }
            val appsClass = ModernReflect.findClass("com.android.launcher3.allapps.OplusLauncherAllAppsContainerView", loader)
            install(appsClass.getDeclaredMethod("resetToMainPageWhenSupportCategory")) { chain ->
                if (isPanelView(chain.thisObject)) null else chain.proceed()
            }
            appsClass.declaredMethods.first { it.name == "getAppsList" }.let { method ->
                install(method) { chain ->
                    if (api.creatingPanel.get() == true) chain.getArg(1)?.let { api.panelStores[it] = true }
                    chain.proceed()
                }
            }
            val appsList = ModernReflect.findClass("com.android.launcher3.allapps.LauncherAlphabeticalAppsList", loader)
            for (name in listOf("refillCategoryAdapterItemsPredictedApps", "refillCategoryAdapterItemsRecentAddApps")) {
                install(appsList.getDeclaredMethod(name)) { chain ->
                    if (api.isPanelStore(ModernReflect.getObjectField(chain.thisObject!!, "mAllAppsStore"))) null else chain.proceed()
                }
            }
            val baseList = ModernReflect.findClass("com.android.launcher3.allapps.OplusAlphabeticalAppsList", loader)
            install(baseList.declaredMethods.first { it.name == "getTargetPredictedApps" }) { chain ->
                if (api.isPanelStore(chain.getArg(0))) emptyList<Any>() else chain.proceed()
            }
            val utils = ModernReflect.findClass("com.android.launcher3.allapps.AllAppsUtils", loader)
            install(utils.declaredMethods.single { it.name == "isNeedRefillPredictionsApps" }) { chain ->
                val list = chain.getArg(2)
                if (list != null && api.isPanelStore(ModernReflect.getObjectField(list, "mAllAppsStore"))) false
                else chain.proceed()
            }
            val categoryDrag = ModernReflect.findClass("com.android.launcher3.allapps.OplusCategoryItemTouchHelperCallback", loader)
            install(categoryDrag.declaredMethods.single { it.name == "onSelectedChanged" }) { chain ->
                val recycler = ModernReflect.getObjectField(chain.thisObject!!, "mRecyclerView") as? View
                val session = sessions.values.firstOrNull { recycler != null && it.isPanelView(recycler) }
                if (session == null) return@install chain.proceed()
                session.onCategoryDragChanged(chain.getArg(1) == 2)
                api.panelModeScope.withDrawer { chain.proceed() }
            }
            install(categoryDrag.declaredMethods.single { it.name == "onViewReleased" }) { chain ->
                val recycler = ModernReflect.getObjectField(chain.thisObject!!, "mRecyclerView") as? View
                val session = sessions.values.firstOrNull { recycler != null && it.isPanelView(recycler) }
                val result = chain.proceed()
                session?.commitCategoryOrder()
                result
            }
            val baseAdapter = ModernReflect.findClass("com.android.launcher3.allapps.BaseAllAppsAdapter", loader)
            install(baseAdapter.getDeclaredMethod("swapPosition", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)) { chain ->
                val list = ModernReflect.getObjectField(chain.thisObject!!, "mApps")!!
                val store = ModernReflect.getObjectField(list, "mAllAppsStore")
                val session = sessions.values.firstOrNull { it.isPanelStore(store) } ?: return@install chain.proceed()
                val previous = reordering.get()
                reordering.set(session)
                try { api.panelModeScope.withDrawer { chain.proceed() } }
                finally { if (previous == null) reordering.remove() else reordering.set(previous) }
            }
            val categoryType = ModernReflect.findClass("com.android.launcher3.allapps.appcategory.AppCategoryType", loader)
            install(categoryType.declaredMethods.single { it.name == "saveItemsOrder" }) { chain ->
                val session = reordering.get() ?: return@install chain.proceed()
                // Save standalone ordering without changing the normal drawer category order.
                session.saveCategoryOrder(chain.getArg(0) as List<*>)
                null
            }
            install(baseList.declaredMethods.single { it.name == "notifyCategoryPageUpdate" }) { chain ->
                val store = ModernReflect.getObjectField(chain.thisObject!!, "mAllAppsStore")
                val session = sessions.values.firstOrNull { it.isPanelStore(store) } ?: return@install chain.proceed()
                session.restoreCategoryOrder(chain.getArg(1))
                val result = chain.proceed()
                ModernReflect.callMethod(chain.thisObject, "syncCategoryPageFingerprintAfterFolderReorder")
                result
            }
            val storeClass = ModernReflect.findClass("com.android.launcher3.allapps.AllAppsStore", loader)
            install(storeClass.getDeclaredMethod("notifyUpdate")) { chain ->
                val result = chain.proceed()
                sessions.values.toList().forEach { session ->
                    runCatching { session.syncStore(chain.thisObject!!) }
                        .onFailure { HookLog.w(TAG, "Failed to refresh category app list", it) }
                }
                result
            }
            val nativeStore = ModernReflect.findClass("com.android.launcher3.allapps.OplusAllAppsStore", loader)
            install(nativeStore.declaredMethods.single { it.name == "addOrUpdateApps" }) { chain ->
                // Standard mode has no drawer index; the standalone page still needs full app binding.
                if (api.isPanelStore(chain.thisObject)) api.panelModeScope.withDrawer { chain.proceed() }
                else chain.proceed()
            }
            install(nativeStore.declaredMethods.single { it.name == "setApps" && it.parameterCount == 4 }) { chain ->
                val result = chain.proceed()
                sessions.values.toList().forEach { session ->
                    runCatching { session.syncStore(chain.thisObject!!) }
                        .onFailure { HookLog.w(TAG, "Failed to bind category app list", it) }
                }
                result
            }
            val adapter = ModernReflect.findClass("com.android.launcher3.allapps.LauncherAllAppsGridAdapter", loader)
            install(adapter.getDeclaredMethod("getItemCount")) { chain ->
                val list = ModernReflect.getObjectField(chain.thisObject!!, "mApps")!!
                if (!api.isPanelStore(ModernReflect.getObjectField(list, "mAllAppsStore"))) chain.proceed()
                // Keep each adapter's own list and match search animation counts to bound items.
                else api.panelModeScope.withDrawer { chain.proceed() }
            }
            for (name in listOf(
                "com.android.launcher3.allapps.OplusAllAppsGridAdapter",
                "com.android.launcher3.allapps.search.OplusAllAppsSearchAdapter",
            )) {
                val headerAdapter = ModernReflect.findClass(name, loader)
                install(headerAdapter.getDeclaredMethod("getEmptyHeaderHeight")) { chain ->
                    val list = ModernReflect.getObjectField(chain.thisObject!!, "mApps")!!
                    if (api.isPanelStore(ModernReflect.getObjectField(list, "mAllAppsStore"))) 0 else chain.proceed()
                }
            }
            val taskbar = ModernReflect.findClass("com.android.launcher3.taskbar.TaskbarUtils", loader)
            install(taskbar.declaredMethods.single { it.name == "getScreenWidth" }) { chain ->
                api.searchRowWidth.get()?.takeIf { it > 0 } ?: chain.proceed()
            }
            val search = ModernReflect.findClass("com.android.launcher3.allapps.search.LauncherAppsSearchContainerLayout", loader)
            install(api.mode.drawer) { chain ->
                if (api.panelModeScope.active) true else chain.proceed()
            }
            install(api.mode.standard) { chain ->
                if (api.panelModeScope.active) false else chain.proceed()
            }
            val inflateSearch = listOf("inflateSearchViewAnimate\$1", "inflateSearchViewAnimate").first { candidate ->
                search.declaredMethods.any { it.name == candidate && it.parameterCount == 0 }
            }
            for (name in listOf("setupColorFilter", "resetColorFilter", inflateSearch, "onLayout", "resetSearchBoxToOriginalWidthInNonColorMode")) {
                val method = search.declaredMethods.first { it.name == name }
                // Native width queries may be inlined; retain the standalone row width.
                if (name == "resetColorFilter" || name == "resetSearchBoxToOriginalWidthInNonColorMode") {
                    if (!ModernHookRuntime.requireModule().deoptimize(method)) HookLog.w(TAG, "Search width caller deoptimization unavailable")
                }
                install(method) { chain ->
                    if (api.creatingPanel.get() != true && !isPanelView(chain.thisObject)) return@install chain.proceed()
                    // Enable the native palette only during standalone search setup, without changing desktop mode.
                    val row = chain.thisObject as View
                    val result = api.withSearchRow(row) { api.panelModeScope.withDrawer { chain.proceed() } }
                    if (name == "resetColorFilter" || name == "resetSearchBoxToOriginalWidthInNonColorMode") {
                        sessions.values.firstOrNull { it.landscapePanel && it.isPanelView(row) }?.let { session ->
                            runCatching { session.fixLandscapeSearchWidths(row) }
                                .onFailure { HookLog.w(TAG, "Landscape search width unavailable", it) }
                        }
                    }
                    result
                }
            }
            val onStartingActivity = generateSequence<Class<*>>(appsClass) { it.superclass }
                .firstNotNullOf { type -> type.declaredMethods.singleOrNull { it.name == "onStartingActivity" && it.parameterCount == 1 } }
            install(onStartingActivity) { chain ->
                // Native closing animations use these fields to find the original category icon.
                if (!isActivePanelView(chain.thisObject)) return@install chain.proceed()
                val session = sessions.values.firstOrNull { it.hasActivePanel && it.isPanelView(chain.thisObject as View) }
                runCatching { session?.onStartingPanelActivity(chain.getArg(0) as? View) }
                    .onFailure { HookLog.w(TAG, "Category app return destination unavailable", it) }
                val result = api.panelModeScope.withDrawer { chain.proceed() }
                session?.recordIconGeometry("launch", chain.getArg(0) as? View)
                result
            }
            val categoryFolder = ModernReflect.findClass("com.android.launcher3.allapps.categoryfolder.CategoryFolder", loader)
            install(categoryFolder.getDeclaredMethod("closeQuitAllApp", Boolean::class.javaPrimitiveType)) { chain ->
                val folder = chain.thisObject as ViewGroup
                val session = sessions.values.firstOrNull { it.isPanelFolder(folder) }
                // Retain the standalone folder on app return instead of closing the entire drawer.
                if (session?.shouldKeepExpandedFolder(folder) == true) {
                    HookLog.d(TAG, "Category folder retained for app return")
                    null
                } else chain.proceed()
            }
            install(categoryFolder.getDeclaredMethod("closeComplete", Boolean::class.javaPrimitiveType)) { chain ->
                val folder = chain.thisObject as ViewGroup
                val session = sessions.values.firstOrNull { it.isPanelFolder(folder) }
                    ?: return@install chain.proceed()
                val nodes = runCatching { session.folderAnimationNodes(folder) }.getOrElse { emptyList() }
                val result = api.panelModeScope.withDrawer { chain.proceed() }
                runCatching { session.releaseClosedFolder(folder, nodes) }
                    .onFailure { HookLog.w(TAG, "Category folder close cleanup unavailable", it) }
                result
            }
            val baseLauncher = ModernReflect.findClass("com.android.launcher3.Launcher", loader)
            // Home callbacks may inline folder closing; retain the standalone return-state check.
            for (caller in listOf(baseLauncher, api.launcher).flatMap { type ->
                type.declaredMethods.filter { it.name == "onNewIntent" || it.name == "closeOpenFolder" }
            }) {
                if (!ModernHookRuntime.requireModule().deoptimize(caller)) HookLog.w(TAG, "Category folder close caller deoptimization unavailable")
            }
            install(baseLauncher.getDeclaredMethod("isBackToAllApps")) { chain ->
                if (sessions[chain.thisObject]?.retainsAppReturn == true) true else chain.proceed()
            }
            val nativeSearchBar = ModernReflect.findClass("com.coui.appcompat.searchview.COUISearchBar", loader)
            val backgroundBounds = nativeSearchBar.getDeclaredField("mBackgroundRect").apply { isAccessible = true }
            install(nativeSearchBar.getDeclaredMethod("onLayout", Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            )) { chain ->
                val result = chain.proceed()
                val bar = chain.thisObject as View
                sessions.values.firstOrNull { it.isPanelView(bar) }?.syncSearchBackground(bar, backgroundBounds.get(bar) as Rect)
                result
            }
            val appCloseTarget = api.launcher.declaredMethods.single { it.name == "getFirstMatchForAppClose" }
            if (!ModernHookRuntime.requireModule().deoptimize(appCloseTarget)) HookLog.w(TAG, "Category app close caller deoptimization unavailable")
            install(appCloseTarget) { chain ->
                val session = sessions[chain.thisObject]
                if (session?.hasActivePanel != true) return@install chain.proceed()
                session.prepareIconReturn()
                val result = api.panelModeScope.withDrawer { chain.proceed() }
                session.recordIconGeometry("return", result as? View)
                result
            }
            val nativeController = ModernReflect.findClass("com.android.launcher3.allapps.OplusAllAppsTransitionController", loader)
            for (name in listOf("uninterested", "setState", "setStateWithAnimation")) {
                for (method in nativeController.declaredMethods.filter { it.name == name && !it.isBridge }) {
                    install(method) { chain ->
                        val session = sessions.values.firstOrNull { it.isPanelController(chain.thisObject) }
                        // Skip vertical drawer motion for horizontal transitions; let native code commit the final state.
                        if (name == "setStateWithAnimation" && session?.ownsGesture == true) null
                        else if (session != null) api.panelModeScope.withDrawer { chain.proceed() }
                        else chain.proceed()
                    }
                }
            }
            install(search.getDeclaredMethod("onSearchBarClick")) { chain ->
                if (isActivePanelView(chain.thisObject)) api.panelModeScope.withDrawer { chain.proceed() }
                else chain.proceed()
            }
            val searchBase = ModernReflect.findClass("com.android.launcher3.allapps.search.LauncherTaskbarAppsSearchContainerLayout", loader)
            install(searchBase.declaredMethods.single { it.name == "onSearchResult" }) { chain ->
                if (!isActivePanelView(chain.thisObject)) return@install chain.proceed()
                val result = api.panelModeScope.withDrawer { chain.proceed() }
                val matched = chain.args.firstNotNullOfOrNull { it as? List<*> }?.size ?: 0
                HookLog.d(TAG, "Category search results: matches=$matched")
                result
            }
            val searchLists = ModernReflect.findClass("com.android.launcher3.allapps.search.SearchListUtils", loader)
            install(searchLists.declaredMethods.single { it.name == "getSearchListTargetTranslateY" }) { chain ->
                // Align standalone results at the top without the normal drawer's bottom offset.
                if (isPanelView(chain.getArg(1))) 0f else chain.proceed()
            }
            // Taps in the library must not be dropped by a launcher transition flag that stayed set.
            runCatching {
                val gate = ModernReflect.findClass("com.android.launcher3.allapps.OplusExitDrawerCanBeBlockedUtils", loader)
                    .declaredMethods.single { it.name == "isInterceptClickForFolderOrIcon" }
                install(gate) { chain ->
                    val blocked = chain.proceed() as Boolean
                    val session = sessions[chain.getArg(0)]
                    if (blocked && session?.isSettledPanel == true) {
                        HookLog.i(TAG, "Library click: native gate released")
                        false
                    } else blocked
                }
                val handler = ModernReflect.findClass("com.android.launcher3.touch.OplusItemClickHandler", loader)
                val click = handler.declaredMethods.single {
                    it.name == "onClick" && !it.isBridge && it.parameterTypes.singleOrNull() == View::class.java
                }
                // The gate is small enough to be inlined into the click handler.
                if (!ModernHookRuntime.requireModule().deoptimize(click)) HookLog.w(TAG, "Library click deoptimization unavailable")
                install(click) { chain ->
                    val view = chain.getArg(0) as? View
                    if (view != null) runCatching { sessions.values.forEach { it.prepareLibraryClick(view) } }
                        .onFailure { HookLog.w(TAG, "Library click check unavailable", it) }
                    chain.proceed()
                }
            }.onFailure { HookLog.w(TAG, "Library click fix unavailable", it) }
            HookLog.i(TAG, "Library tap trace ready")
            // Landscape library. Any missing piece only turns this part off; the portrait page keeps working.
            fun landscapeSession(view: Any?): Session? =
                (view as? View)?.let { sessions.values.firstOrNull { session -> session.landscapePanel && session.isPanelView(it) } }
            fun optional(part: String, block: () -> Unit) {
                runCatching(block).onFailure { HookLog.w(TAG, "Landscape library: $part unavailable", it) }
            }
            optional("search button") {
                val palette = ModernReflect.findClass("com.android.launcher3.allapps.colorfilter.OplusColorFilterContainerView", loader)
                install(palette.getDeclaredMethod("handleMainButtonClicked")) { chain ->
                    val session = landscapeSession(chain.thisObject) ?: return@install chain.proceed()
                    session.openLandscapeSearch()
                    null
                }
            }
            optional("card list") {
                val grid = ModernReflect.findClass("androidx.recyclerview.widget.GridLayoutManager", loader)
                val place = generateSequence<Class<*>>(grid) { it.superclass }.flatMap { it.declaredMethods.asSequence() }
                    .first { it.name == "layoutDecoratedWithMargins" && it.parameterCount == 5 }
                grid.declaredMethods.filter { it.name == "layoutChunk" }.forEach { ModernHookRuntime.requireModule().deoptimize(it) }
                install(place) { chain ->
                    val session = sessions.values.firstOrNull { it.ownsLayoutManager(chain.thisObject) }
                    val top = session?.landscapeCardTop(chain.getArg(0) as View, chain.getArg(2) as Int)
                    if (top == null) chain.proceed()
                    else {
                        val args = chain.args.toTypedArray()
                        args[2] = top
                        args[4] = top + (chain.getArg(4) as Int) - (chain.getArg(2) as Int)
                        chain.proceed(args)
                    }
                }
                val gridAdapter = ModernReflect.findClass("com.android.launcher3.allapps.OplusAllAppsGridAdapter", loader)
                for (bind in gridAdapter.declaredMethods.filter { it.name == "onBindViewHolder" && !it.isBridge }) {
                    install(bind) { chain ->
                        val result = chain.proceed()
                        val list = ModernReflect.getObjectField(chain.thisObject!!, "mApps")
                        val store = list?.let { ModernReflect.getObjectField(it, "mAllAppsStore") }
                        val session = sessions.values.firstOrNull { it.landscapePanel && it.isPanelStore(store) }
                        val card = ModernReflect.getObjectField(chain.getArg(0)!!, "itemView") as View
                        if (session != null && ModernReflect.getObjectField(list!!, "mIsCategoryPage") == true) {
                            landscapeCards.putIfAbsent(card, card.paddingTop)
                            session.bindLandscapeCard(card)
                        } else restoreLandscapeCard(card)
                        result
                    }
                }
            }
            optional("card drag lock") {
                val drag = ModernReflect.findClass("com.android.launcher3.allapps.OplusCategoryItemTouchHelperCallback", loader)
                install(drag.declaredMethods.single { it.name == "getMovementFlags" }) { chain ->
                    val holder = chain.args.firstNotNullOf { it }
                    // Cards are reordered in portrait only.
                    if (landscapeSession(ModernReflect.getObjectField(holder, "itemView")) != null) 0 else chain.proceed()
                }
            }
            fun part(name: String, block: () -> Unit) {
                runCatching(block).onFailure { HookLog.w(TAG, "Library $name unavailable", it) }
            }
            part("list steady position") {
                val grid = ModernReflect.findClass("androidx.recyclerview.widget.GridLayoutManager", loader)
                val linear = ModernReflect.findClass("androidx.recyclerview.widget.LinearLayoutManager", loader)
                linear.declaredMethods.filter { it.name == "onLayoutChildren" }
                    .forEach { ModernHookRuntime.requireModule().deoptimize(it) }
                install(grid.declaredMethods.single { it.name == "findReferenceChild" && !it.isBridge }) { chain ->
                    val chosen = chain.proceed() as? View ?: return@install null
                    val list = libraryList { it.ownsManager(chain.thisObject) } ?: return@install chosen
                    runCatching { list.keepAnchor(chosen) }
                        .onFailure { HookLog.w(TAG, "Library list position unavailable", it) }.getOrDefault(chosen)
                }
            }
            part("list updates after scrolling") {
                val base = ModernReflect.findClass("androidx.recyclerview.widget.RecyclerView", loader)
                val drawerList = ModernReflect.findClass("com.android.launcher3.allapps.OplusAllAppsRecyclerView", loader)
                val updated = baseList.getDeclaredMethod("onAppsUpdated").apply { isAccessible = true }
                val state = drawerList.getDeclaredMethod("onScrollStateChanged", Int::class.javaPrimitiveType)
                // The end of the scroll must be seen, or a delayed update would never run.
                base.declaredMethods.filter { it.name == "setScrollState" || it.name == "dispatchOnScrollStateChanged" }
                    .forEach { ModernHookRuntime.requireModule().deoptimize(it) }
                install(state) { chain ->
                    val result = chain.proceed()
                    libraryList { it.owns(chain.thisObject) }?.onScrollState(chain.getArg(0) as Int)
                    result
                }
                ModernHookRuntime.requireModule().deoptimize(storeClass.getDeclaredMethod("notifyUpdate"))
                install(updated) { chain ->
                    val apps = chain.thisObject!!
                    if (ModernReflect.getObjectField(apps, "mIsCategoryPage") != true) return@install chain.proceed()
                    val store = ModernReflect.getObjectField(apps, "mAllAppsStore")
                    val list = sessions.values.firstOrNull { it.isPanelStore(store) }?.libraryList
                    // Nothing is taken over yet at this point, so the list on screen stays consistent while it waits.
                    if (list?.defer("app update") { api.panelModeScope.withDrawer { updated.invoke(apps) } } == true) null
                    else chain.proceed()
                }
            }
            part("list log") {
                val base = ModernReflect.findClass("androidx.recyclerview.widget.RecyclerView", loader)
                val grid = ModernReflect.findClass("androidx.recyclerview.widget.GridLayoutManager", loader)
                install(base.getDeclaredMethod("requestLayout")) { chain ->
                    libraryList { it.owns(chain.thisObject) }?.noteRequest()
                    chain.proceed()
                }
                install(grid.declaredMethods.single { it.name == "onLayoutChildren" && !it.isBridge }) { chain ->
                    val list = libraryList { it.ownsManager(chain.thisObject) } ?: return@install chain.proceed()
                    list.traceLayout { chain.proceed() }
                }
                for (name in listOf("onItemsAdded", "onItemsRemoved", "onItemsMoved", "onItemsUpdated", "onItemsChanged")) {
                    install(grid.declaredMethods.single { it.name == name && !it.isBridge }) { chain ->
                        libraryList { it.ownsManager(chain.thisObject) }?.logUpdate(name, chain.args.toList())
                        chain.proceed()
                    }
                }
            }
            part("return content") {
                // Native code picks the home page as the content of an app return; the library stays in front instead.
                val content = generateSequence<Class<*>>(api.launcher) { it.superclass }
                    .firstNotNullOf { type -> type.declaredMethods.firstOrNull { it.name == "getContentViewAnimManager" && !it.isBridge } }
                    .returnType
                val instance = content.declaredMethods.filter { it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) }
                val start = instance.single {
                    it.parameterCount == 3 && !it.parameterTypes[0].isPrimitive &&
                        it.parameterTypes[1] == Boolean::class.javaPrimitiveType && !it.parameterTypes[2].isPrimitive
                }
                val config = start.parameterTypes[2]
                // A start that is swiped away early or shrinks into a capsule has its own entry with one more target.
                val starts = listOf(start) + instance.filter {
                    it.parameterCount == 4 && it.parameterTypes[0] == start.parameterTypes[0] && it.parameterTypes[3] == config
                }
                val owner = content.declaredFields.single { Activity::class.java.isAssignableFrom(it.type) }.apply { isAccessible = true }
                var libraryContent: Field? = null
                for (method in starts) install(method) { chain ->
                    val session = sessions[owner.get(chain.thisObject)]
                    if (session?.retainsAppReturn == true) runCatching {
                        session.keepReturnState()
                        val settings = chain.getArg(method.parameterCount - 1)
                        val flag = libraryContent ?: settings?.let(::libraryContentFlag)?.also { libraryContent = it }
                        if (settings != null && flag != null && !flag.getBoolean(settings)) {
                            flag.setBoolean(settings, true)
                            HookLog.i(TAG, "Library kept in front of the app animation: " +
                                "entry=${method.parameterCount}, flag=${chain.getArg(method.parameterCount - 2)}")
                        }
                    }.onFailure { HookLog.w(TAG, "Library return content unavailable", it) }
                    chain.proceed()
                }
            }
            part("icon landing") {
                val floating = ModernReflect.findClass("com.android.launcher3.views.FloatingIconView", loader)
                install(floating.declaredMethods.single { it.name == "getLocationBoundsForView" && Modifier.isStatic(it.modifiers) }) { chain ->
                    val result = chain.proceed()
                    val view = chain.getArg(1) as? View
                    val target = chain.getArg(3) as? RectF
                    val icon = chain.getArg(4) as? Rect
                    // The third argument is true for opening; that one already includes every scale.
                    if (chain.getArg(2) == false && view != null && target != null && icon != null && view.isAttachedToWindow) {
                        sessions.values.firstOrNull { it.isPanelView(view) }?.fitLanding(view, target, icon)
                    }
                    result
                }
            }
            part("launch after landscape return") {
                // The launcher holds app starts for up to 2.5 s until a landscape app has turned back to a portrait home.
                // A launcher that is itself in landscape never turns back, so the first taps were lost.
                val wait = LauncherDexResolver.method(loader, "landscape-launch-wait") { dex ->
                    dex.findMethod { matcher {
                        usingStrings("startActivitySafely: Wait for special scene exit.")
                        returnType = "boolean"
                        paramCount = 4
                    } }.single()
                }
                val deadline = wait.declaringClass.declaredFields.single {
                    it.type == Long::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers)
                }.apply { isAccessible = true }
                install(wait) { chain ->
                    val activity = chain.getArg(0) as? Activity
                    if (activity != null && LauncherLandscapeLayout.landscape(activity)) {
                        val left = deadline.getLong(chain.thisObject) - SystemClock.uptimeMillis()
                        if (left > 0) {
                            deadline.setLong(chain.thisObject, 0L)
                            HookLog.i(TAG, "App start no longer waits for rotation: left=${left}ms")
                        }
                    }
                    chain.proceed()
                }
            }
            part("start result") {
                val launcher = ModernReflect.findClass("com.android.launcher3.Launcher", loader)
                install(launcher.declaredMethods.single {
                    it.name == "startActivitySafely" && !it.isBridge && !Modifier.isStatic(it.modifiers) && it.parameterCount == 3
                }) { chain ->
                    val result = chain.proceed()
                    val session = sessions[chain.thisObject]
                    if (session?.hasActivePanel == true) runCatching { session.logStart(result) }
                    result
                }
            }
            part("folder fade") {
                // Icons flying back to a card near the top edge passed through the open folder's edge fade.
                val list = ModernReflect.findClass("com.android.launcher3.allapps.categoryfolder.CategoryFolderRecyclerView", loader)
                val fade = list.declaredMethods.single { it.name == "drawFadeLayer" }
                val shader = fade.parameterTypes.indexOf(LinearGradient::class.java)
                check(shader >= 0) { "Folder fade shader missing" }
                val clear by lazy { LinearGradient(0f, 0f, 0f, 1f, Color.TRANSPARENT, Color.TRANSPARENT, Shader.TileMode.CLAMP) }
                list.declaredMethods.filter { it.name == "draw" }.forEach { ModernHookRuntime.requireModule().deoptimize(it) }
                install(fade) { chain ->
                    val folder = generateSequence(chain.thisObject as View) { it.parent as? View }
                        .firstOrNull { categoryFolder.isInstance(it) } as? ViewGroup
                    if (folder == null || ModernReflect.getObjectField(folder, "mIsAnimatingClosed") != true ||
                        sessions.values.none { it.isPanelFolder(folder) }
                    ) return@install chain.proceed()
                    val args = chain.args.toTypedArray()
                    args[shader] = clear
                    chain.proceed(args)
                }
            }
            part("folder landing") {
                val animations = ModernReflect.findClass("com.android.launcher3.allapps.categoryfolder.CategoryFolderManager", loader)
                install(animations.declaredMethods.single { it.name == "showCategoryAnimation" && it.parameterCount == 2 }) { chain ->
                    val animation = chain.thisObject!!
                    val folder = ModernReflect.getObjectField(animation, "mFolder") as? ViewGroup
                    val session = folder?.let { sessions.values.firstOrNull { session -> session.isPanelFolder(it) } }
                        ?: return@install chain.proceed()
                    // The second argument means that the whole drawer closes.
                    val closing = ModernReflect.getObjectField(animation, "mIsOpening") == false && chain.getArg(1) == false
                    session.animateFolder(folder, animation, closing) { chain.proceed() }
                }
            }
            val imeCallback = ModernReflect.findClass("com.android.launcher3.allapps.search.TranslateInsetsAnimationCallback", loader)
            fun isPanelIme(callback: Any?): Boolean = callback != null &&
                isActivePanelView(ModernReflect.getObjectField(callback, "view"))
            for (name in listOf("onPrepare", "onStart", "onProgress", "onEnd")) {
                install(imeCallback.declaredMethods.single { it.name == name }) { chain ->
                    if (isPanelIme(chain.thisObject)) api.panelModeScope.withDrawer { chain.proceed() }
                    else chain.proceed()
                }
            }
            install(imeCallback.declaredMethods.single { it.name == "updateTranslateY" }) { chain ->
                if (!isPanelIme(chain.thisObject)) return@install chain.proceed()
                // Launcher updates reorder these parameters, so clear the offsets by type instead of position.
                val args = LauncherCategoryPageRules.withoutTranslation(chain.args)
                api.panelModeScope.withDrawer { chain.proceed(args) }
            }
            install(imeCallback.declaredMethods.single { it.name == "startSearchViewAndRecyclerViewAnim" }) { chain ->
                if (!isPanelIme(chain.thisObject)) return@install chain.proceed()
                val view = ModernReflect.getObjectField(chain.thisObject!!, "view") as View
                val margin = view.resources.getIdentifier("all_apps_category_search_container_margin_bottom_search", "dimen", "com.android.launcher")
                require(margin != 0) { "Native search margin missing" }
                // Cancel the native bottom search bar offset while retaining animation completion and search updates.
                val offset = view.paddingBottom - view.resources.getDimensionPixelSize(margin)
                api.panelModeScope.withDrawer { chain.proceed(arrayOf(offset, chain.getArg(1))) }
            }
            val holder = ModernReflect.findClass("com.android.launcher3.allapps.BaseAllAppsContainerView\$AdapterHolder", loader)
            val applyPadding = holder.getDeclaredMethod("applyPadding").apply { isAccessible = true }
            install(applyPadding) { chain ->
                val view = ModernReflect.getObjectField(chain.thisObject!!, "mRecyclerView") as? View
                val list = libraryList { it.owns(view) }
                val target = chain.thisObject
                // Native padding is replaced right after it is set, but each change lays the list out again.
                if (list?.defer("native padding") { applyPadding.invoke(target) } == true) return@install null
                val before = view?.paddingTop ?: 0
                val result = chain.proceed()
                if (view != null) list?.logPadding("launcher", before, view.paddingTop)
                sessions.values.firstOrNull { view != null && it.isPanelView(view) }?.applyPanelLayout()
                result
            }
            val recycler = ModernReflect.findClass("com.android.launcher3.allapps.OplusAllAppsRecyclerView", loader)
            val colorPages = ModernReflect.findClass("com.android.launcher3.allapps.colorfilter.OplusColorFilterPagedView", loader)
            for (name in listOf("updateLayoutForPage", "updateListLayoutParam", "updateTitleLayoutParam", "updateSwitchPageAnimParam")) {
                val method = colorPages.declaredMethods.single { it.name == name }
                install(method) { chain ->
                    val target = if (Modifier.isStatic(method.modifiers)) chain.getArg(0) else chain.thisObject
                    val result = chain.proceed()
                    sessions.values.firstOrNull { target is View && it.isPanelView(target) }?.applyPanelLayout()
                    result
                }
            }
            install(ModernReflect.findMethodExact(recycler, "shouldInterceptBeyondTopAndBottom", arrayOf(MotionEvent::class.java))) { chain ->
                if (isPanelView(chain.thisObject)) false else chain.proceed()
            }
            for (name in listOf("getTopFadeHeightLimit", "getBottomFadeLimit")) {
                install(recycler.declaredMethods.single { it.name == name }) { chain ->
                    val view = chain.thisObject as View
                    val session = sessions.values.firstOrNull { it.isPanelView(view) }
                    if (session == null) chain.proceed()
                    else if (name == "getTopFadeHeightLimit") session.fadeBounds(view)?.end ?: 0 else view.height
                }
            }
            install(recycler.getDeclaredMethod("draw", Canvas::class.java)) { chain ->
                val view = chain.thisObject as View
                val session = sessions.values.firstOrNull { it.isPanelView(view) } ?: return@install chain.proceed()
                // Align the top fade with standalone search and remove the old drawer's solid bottom overlay.
                session.fadeBounds(view)?.let { api.preparePanelFade(view, it) }
                val canvas = chain.getArg(0) as Canvas
                val checkpoint = canvas.save()
                canvas.clipRect(view.scrollX, view.scrollY, view.scrollX + view.width, view.scrollY + view.height)
                try { chain.proceed() } finally { canvas.restoreToCount(checkpoint) }
            }
            val allAppsState = loader.loadClass("com.android.launcher3.uioverrides.states.OplusAllAppsState")
            val scrimColor = allAppsState.getMethod("getWorkspaceScrimColor", baseLauncher)
            install(scrimColor) { chain ->
                if (sessions[chain.getArg(0)]?.hasActivePanel == true) Color.TRANSPARENT else chain.proceed()
            }
            val baseApps = ModernReflect.findClass("com.android.launcher3.allapps.BaseAllAppsContainerView", loader)
            install(baseApps.getDeclaredMethod("drawOnScrim", Canvas::class.java)) { chain ->
                if (isPanelView(chain.thisObject)) null else chain.proceed()
            }
            val pager = ModernReflect.findClass("com.android.launcher3.allapps.OplusCategoryPagedView", loader)
            for (name in listOf("onInterceptTouchEvent", "onTouchEvent")) {
                install(ModernReflect.findMethodExact(pager, name, arrayOf(MotionEvent::class.java))) { chain ->
                    if (pager.isInstance(chain.thisObject) && sessions.values.any { it.isPanelView(chain.thisObject as View) }) false
                    else chain.proceed()
                }
            }
            HookLog.i(TAG, "Rightmost category page hooks installed")
        }.onFailure {
            ModernHookRegistry.unhookPrefix("$TAG:")
            HookLog.w(TAG, "Rightmost category page hooks unavailable", it)
        }
    }

    /**
     * Finds "isAllAppState" in the content animation settings; its real name is obfuscated and the class has no
     * constructor left, so the settings of the running animation are tried and put back.
     */
    internal fun libraryContentFlag(settings: Any): Field = settings.javaClass.declaredFields
        .filter { it.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers) }
        .single { field ->
            field.isAccessible = true
            val value = field.getBoolean(settings)
            try {
                field.setBoolean(settings, true)
                val on = settings.toString().contains("isAllAppState=true")
                field.setBoolean(settings, false)
                on && settings.toString().contains("isAllAppState=false")
            } finally { field.setBoolean(settings, value) }
        }

    private class NativeApi(loader: ClassLoader) {
        val creatingPanel = ThreadLocal<Boolean>()
        val panelModeScope = LauncherCategoryModeScope()
        val searchRowWidth = ThreadLocal<Int>()
        fun <T> withSearchRow(view: View, block: () -> T): T {
            val previous = searchRowWidth.get()
            val width = view.layoutParams?.width?.takeIf { it > 0 } ?: view.width
            if (width > 0) searchRowWidth.set(width)
            try { return block() }
            finally { if (previous == null) searchRowWidth.remove() else searchRowWidth.set(previous) }
        }
        val panelStores get() = LauncherCategoryPageHooker.panelStores
        fun isPanelStore(store: Any?): Boolean = isLibraryStore(store)
        val launcher = ModernReflect.findClass("com.android.launcher.Launcher", loader)
        val stateManager = ModernReflect.findClass("com.android.launcher3.statemanager.StateManager", loader)
        val baseState = ModernReflect.findClass("com.android.launcher3.statemanager.BaseState", loader)
        val state = ModernReflect.findClass("com.android.launcher3.LauncherState", loader)
        val config = ModernReflect.findClass("com.android.launcher3.states.StateAnimationConfig", loader)
        val mode = LauncherModeApi(loader)
        val overviewState = ModernReflect.findClassIfExists("com.android.launcher3.uioverrides.states.OverviewState", loader)
        private val floating = ModernReflect.findClass("com.android.launcher3.AbstractFloatingView", loader)
        private val activityContext = ModernReflect.findClass("com.android.launcher3.views.ActivityContext", loader)
        private val playback = ModernReflect.findClass("com.android.launcher3.anim.AnimatorPlaybackController", loader)
        val createAnimation = stateManager.getDeclaredMethod("createAnimationToNewWorkspace", baseState, config)
        val goToState = stateManager.getDeclaredMethod("goToState", baseState, Boolean::class.javaPrimitiveType)
        val getState = stateManager.getDeclaredMethod("getState")
        val reapply = LauncherCategoryStateReapply(stateManager)
        val setFraction = playback.getDeclaredMethod("setPlayFraction", Float::class.javaPrimitiveType)
        val dispatchStart = playback.getDeclaredMethod("dispatchOnStart")
        val dispatchCancel = playback.getDeclaredMethod("dispatchOnCancel")
        val dispatchEnd = playback.getDeclaredMethod("dispatchOnEnd")
        private val topView = floating.getDeclaredMethod("getTopOpenView", activityContext)
        private val appClosing = runCatching {
            ModernReflect.findClass("com.android.launcher3.anim.engine.helper.AnimStateQueryUtil", loader)
                .getDeclaredMethod("isAppClosing", ModernReflect.findClass("com.android.launcher3.Launcher", loader))
        }.onFailure { HookLog.w(TAG, "Category return animation query unavailable", it) }.getOrNull()
        private var touchQueryWarningShown = false
        private val recentsGesture = ModernReflect.findClassIfExists("com.android.quickstep.views.OplusRecentsViewImpl", loader)
            ?.methods?.firstOrNull { it.name == "isGustureActive" && it.parameterCount == 0 }
        private val appAnimation = appClosing?.let { query ->
            runCatching { query.declaringClass.getDeclaredMethod("isAppAnimRunning", query.parameterTypes[0]) }.getOrNull()
        }

        fun isPanelTouch(activity: Activity): Boolean {
            if (!activity.hasWindowFocus()) return false
            return runCatching {
                LauncherCategoryPageRules.isPanelTouch(true,
                    ModernReflect.callMethod(activity, "isResumed") as? Boolean,
                    appClosing?.invoke(null, activity) as? Boolean,
                    if (recentsGesture != null) recentsGesture.invoke(ModernReflect.callMethod(activity, "getOverviewPanel")) as? Boolean
                    else appAnimation?.invoke(null, activity) as? Boolean,
                )
            }.getOrElse {
                // Retain the return target if a state query fails instead of closing the category page.
                if (!touchQueryWarningShown) {
                    touchQueryWarningShown = true
                    HookLog.w(TAG, "Category return touch query unavailable", it)
                }
                false
            }
        }

        fun prepareStandardCategories(results: Any) {
            val appState = requireNotNull(ModernReflect.getObjectField(results, "mApp"))
            val context = requireNotNull(ModernReflect.callMethod(appState, "getContext"))
            val appList = requireNotNull(ModernReflect.getObjectField(results, "mBgAllAppsList"))
            val installed = ModernReflect.getObjectField(appList, "data") as ArrayList<*>
            val loader = results.javaClass.classLoader
            // Use native category data and icon color parsing on the launcher loading thread.
            val categoryMove = ModernReflect.findClass("com.android.launcher3.allapps.categoryfolder.CategoryMoveHelper", loader)
            ModernReflect.callStaticMethod(categoryMove, "loadCategoryMapFromDatabase", context, false)
            val legacyAssets = ModernReflect.findClassIfExists("s2.l", loader)
            if (legacyAssets != null) {
                ModernReflect.callMethod(ModernReflect.callStaticMethod(legacyAssets, "q", context), "z", installed)
            } else {
                val assets = LauncherDynamicTargets.assets(loader)
                val instance = assets.declaredMethods.single { Modifier.isStatic(it.modifiers) &&
                    it.returnType == assets && it.parameterTypes.contentEquals(arrayOf(Context::class.java)) }
                LauncherDynamicTargets.updateAssets(loader).invoke(instance.invoke(null, context), installed)
            }
            HookLog.d(TAG, "Standard loader prepared: apps=${installed.size}")
            val palette = ModernReflect.findClass("com.android.launcher3.allapps.colorfilter.DrawerIconPalette", loader)
            val executor = LauncherDynamicTargets.executor(loader).get(null) as Executor
            pendingPaletteJobs.incrementAndGet()
            try {
                executor.execute {
                    try {
                        if (HotReloadLifecycle.isRetiring) return@execute
                        runCatching {
                            ModernReflect.callStaticMethod(palette, "parseAllColorDatas")
                            HookLog.d(TAG, "Standard palette ready=${ModernReflect.callStaticMethod(palette, "loadFinished")}")
                        }.onFailure { HookLog.w(TAG, "Failed to parse standard-mode icon colors", it) }
                    } finally { pendingPaletteJobs.decrementAndGet() }
                }
            } catch (error: Throwable) {
                pendingPaletteJobs.decrementAndGet()
                throw error
            }
        }

        fun topView(activity: Activity): Any? = topView.invoke(null, activity)
        private val fades = WeakHashMap<View, Pair<LauncherCategoryPageRules.Fade, LinearGradient>>()
        fun preparePanelFade(view: View, fade: LauncherCategoryPageRules.Fade) {
            val cached = fades[view]
            if (cached?.first == fade && ModernReflect.getObjectField(view, "mTopFadeShader") === cached.second &&
                ModernReflect.getObjectField(view, "mNeedRefreshFadeHeight") == false &&
                ModernReflect.getObjectField(view, "mBottomFadeHeight") == 0
            ) return
            val shader = if (cached?.first == fade) cached.second else {
                val start = if (fade.end > 0) fade.start.toFloat() / fade.end else 0f
                LinearGradient(0f, 0f, 0f, 1f,
                    intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                    floatArrayOf(0f, start.coerceIn(0f, 0.9999f), 1f), Shader.TileMode.CLAMP,
                ).also { fades[view] = fade to it }
            }
            val top = ModernReflect.getObjectField(view, "mCustomTopFadeHeight") as IntArray
            top[0] = fade.start
            top[1] = 0
            top[2] = fade.end - fade.start
            (ModernReflect.getObjectField(view, "mCustomBottomFadeHeight") as IntArray).fill(0)
            ModernReflect.setObjectField(view, "mTopFadeHeight", fade.end)
            ModernReflect.setObjectField(view, "mTopFadeShader", shader)
            ModernReflect.setObjectField(view, "mBottomFadeHeight", 0)
            ModernReflect.setObjectField(view, "mNeedRefreshFadeHeight", false)
            view.isVerticalFadingEdgeEnabled = false
        }
        fun state(name: String): Any = state.getDeclaredField(name).get(null)!!
        fun supportsMode(): Boolean {
            val instance = mode.instance.invoke(null)
            return LauncherCategoryPageRules.supportsMode(
                mode.standard.invoke(instance) == true,
                mode.drawer.invoke(instance) == true,
            )
        }

        fun animationConfig(): Any = config.getDeclaredConstructor().newInstance().also {
            config.getDeclaredField("duration").setLong(it, 360L)
            config.getDeclaredField("userControlled").setBoolean(it, true)
        }
    }

    private class Session(private val activity: Activity, private val api: NativeApi) {
        val manager = requireNotNull(ModernReflect.callMethod(activity, "getStateManager"))
        private val workspace = ModernReflect.callMethod(activity, "getWorkspace") as ViewGroup
        private val drawer = ModernReflect.callMethod(activity, "getAppsView") as ViewGroup
        private val drawerController = requireNotNull(ModernReflect.callMethod(activity, "getAllAppsController"))
        private val desktopTouchSetter = runCatching {
            ModernReflect.findMethodExact(activity.javaClass, "setTouchInProgress", arrayOf(Boolean::class.javaPrimitiveType!!))
        }.getOrNull()
        private var panel: LauncherCategoryPanel? = null
        private val apps: ViewGroup get() = panel?.takeIf { it.active }?.apps ?: drawer
        private val controller: Any get() = panel?.takeIf { it.active }?.controller ?: drawerController
        private val content: View get() = ModernReflect.callMethod(controller, "getAllAppContent") as View
        private val translate: View get() = if (content.resourceName() == "b_level_apps_view_translate") content
            else nativeView("apps_view_translate") ?: content
        private val hotseat = ModernReflect.callMethod(activity, "getHotseat") as View
        private val indicator = ModernReflect.callMethod(workspace, "getPageIndicator") as? View
        private val desktopExtras = listOfNotNull(hotseat, indicator)
        private val normal = api.state("NORMAL")
        private val allApps = api.state("ALL_APPS")
        private val configuration = ViewConfiguration.get(activity)
        private val interpolator = ModernReflect.callMethod(workspace, "getMDefaultInterpolator") as TimeInterpolator
        private val slop = configuration.scaledTouchSlop.toFloat()
        private val flingThreshold = runCatching {
            (ModernReflect.getObjectField(workspace, "mFlingThresholdVelocity") as Int).toFloat()
        }.getOrDefault(configuration.scaledMinimumFlingVelocity.toFloat())
        private var candidate: Direction? = null
        private var direction: Direction? = null
        private var downX = 0f
        private var downY = 0f
        private var pointer = -1
        private var tracker: VelocityTracker? = null
        private var playback: Any? = null
        private var animator: ValueAnimator? = null
        private var snapshots = emptyList<ViewState>()
        private var normalSurfaces = emptyList<ViewState>()
        private var openedFromEdge = false
        private var fraction = 0f
        private var viewport = 0f
        private var changingState = false
        private var discardUntilUp = false
        private var entryPage = -1
        private var startingFraction = 0f
        private var verticalExit = false
        private var waitingForEdge = false
        private var nativeHomeExit = false
        private var settlingComplete = false
        private var categoryDragging = false
        private var launchedFromPanel = false
        private var launchedAt = 0L
        private var pausedSinceLaunch = false
        private var returningFolder: ViewGroup? = null
        private var transitionApps: ViewGroup? = null
        private var transitionContent: View? = null
        private var transitionTranslate: View? = null
        private var appsBaselineX = 0f
        private var contentBaselineAlpha = 1f
        val ownsGesture: Boolean get() = direction != null || discardUntilUp || animator != null
        val canReload: Boolean get() = !ownsGesture && tracker == null && !categoryDragging &&
            !launchedFromPanel && !changingState && !hasActivePanel
        val hasActivePanel: Boolean get() = panel?.active == true
        val retainsAppReturn: Boolean get() = LauncherCategoryPageRules.retainAppReturn(
            hasActivePanel, openedFromEdge, launchedFromPanel, changingState || direction != null,
        )

        fun handle(event: MotionEvent, cancelOriginal: () -> Unit): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) discardUntilUp = false
            if (discardUntilUp) {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    discardUntilUp = false
                }
                return true
            }
            if (animator != null) {
                val pending = direction
                if (event.actionMasked == MotionEvent.ACTION_DOWN && pending != null &&
                    LauncherCategoryPageRules.handOffDesktopTouch(pending, settlingComplete)
                ) {
                    // A new press during exit belongs to the desktop; preserve the long-press start.
                    animator?.end()
                } else {
                    if (nativeHomeExit) return true
                    if (event.actionMasked != MotionEvent.ACTION_DOWN) return true
                    val running = animator
                    animator = null
                    running?.removeAllListeners()
                    running?.removeAllUpdateListeners()
                    running?.cancel()
                    startingFraction = fraction
                    downX = event.rawX
                    downY = event.rawY
                    releaseTracker()
                    pointer = event.getPointerId(0)
                    tracker = VelocityTracker.obtain().apply { addMovement(event) }
                    return true
                }
            }
            if (categoryDragging && direction == null) {
                candidate = null
                releaseTracker()
                return false
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // App return gestures also dispatch desktop touches; do not clear the return target early.
                    if (launchedFromPanel && hasActivePanel && api.getState.invoke(manager) === allApps &&
                        // A second tap while the app is still opening must keep the way back.
                        (pausedSinceLaunch || SystemClock.uptimeMillis() - launchedAt > 3000L) &&
                        api.isPanelTouch(activity)
                    ) {
                        launchedFromPanel = false
                        returningFolder = null
                        HookLog.i(TAG, "Category app return released by panel touch")
                        if (libraryFaded()) recoverLibrary()
                    }
                    if (launchedFromPanel && hasActivePanel) {
                        // This touch belongs to the opening app or its return gesture. Taken as a swipe out of the
                        // library it sent the app to the home page and kept the faded-out library afterwards.
                        candidate = null
                        releaseTracker()
                        HookLog.i(TAG, "Library swipe ignored during app start or return")
                        return false
                    }
                    releaseTracker()
                    startingFraction = 0f
                    verticalExit = isHomeGestureStart(event)
                    candidate = candidateAt(event)
                    if (verticalExit) candidate = Direction.Exit
                    waitingForEdge = candidate == Direction.Enter && !atEntryEdge()
                    if (candidate != null) {
                        downX = event.rawX
                        downY = event.rawY
                        pointer = event.getPointerId(0)
                        tracker = VelocityTracker.obtain().apply { addMovement(event) }
                    }
                    return false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    candidate = null
                    releaseTracker()
                    if (direction != null) {
                        settle(false, 0f)
                        discardUntilUp = true
                        return true
                    }
                    return false
                }
            }
            tracker?.addMovement(event)
            val dx = if (verticalExit) downY - event.rawY else event.rawX - downX
            val dy = if (verticalExit) event.rawX - downX else event.rawY - downY
            if ((event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_UP) && direction == null) {
                val pending = candidate ?: return false
                if (!LauncherCategoryPageRules.canClaimSwipe(categoryDragging, event.eventTime - event.downTime,
                        ViewConfiguration.getLongPressTimeout())) {
                    candidate = null
                    releaseTracker()
                    return false
                }
                if (abs(dy) > slop * 1.5f && abs(dy) >= abs(dx) ||
                    LauncherCategoryPageRules.forwardDistance(dx, pending) < -slop * 1.5f
                ) {
                    candidate = null
                    releaseTracker()
                    return false
                }
                if (waitingForEdge) {
                    if (atEntryEdge()) {
                        // Count dragging only after reaching the last page, excluding the previous page transition.
                        waitingForEdge = false
                        downX = event.rawX
                        downY = event.rawY
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        candidate = null
                        releaseTracker()
                    }
                    return false
                }
                if (!LauncherCategoryPageRules.canStart(dx, dy, pending, slop)) {
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        candidate = null
                        releaseTracker()
                    }
                    return false
                }
                if (!canBegin(pending)) {
                    candidate = null
                    releaseTracker()
                    return false
                }
                direction = pending
                cancelOriginal()
                begin(pending)
            }
            val active = direction ?: run {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    candidate = null
                    releaseTracker()
                }
                return false
            }
            val effectiveDx = LauncherCategoryPageRules.continuedDelta(dx, startingFraction, viewport, active)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> render(LauncherCategoryPageRules.progress(effectiveDx, viewport, active))
                MotionEvent.ACTION_UP -> {
                    render(LauncherCategoryPageRules.progress(effectiveDx, viewport, active))
                    tracker?.computeCurrentVelocity(1000, configuration.scaledMaximumFlingVelocity.toFloat())
                    val velocity = if (verticalExit) -(tracker?.getYVelocity(pointer) ?: 0f)
                        else tracker?.getXVelocity(pointer) ?: 0f
                    settle(LauncherCategoryPageRules.shouldComplete(effectiveDx, viewport, velocity, active, flingThreshold), velocity)
                    releaseTracker()
                }
                MotionEvent.ACTION_CANCEL -> {
                    settle(false, 0f)
                    releaseTracker()
                }
            }
            return true
        }

        private fun isHomeGestureStart(event: MotionEvent): Boolean {
            if (!hasActivePanel || !openedFromEdge || api.getState.invoke(manager) !== allApps ||
                api.topView(activity) != null || isSearching() || !api.supportsMode() ||
                ModernReflect.callMethod(activity, "isAllAppsViewInSelectState") == true ||
                ModernReflect.callMethod(ModernReflect.callMethod(activity, "getDragController"), "isDragging") == true
            ) return false
            val location = IntArray(2)
            apps.getLocationOnScreen(location)
            val bottom = location[1] + apps.height
            val inset = ViewCompat.getRootWindowInsets(apps)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            val region = maxOf(inset, (48f * apps.resources.displayMetrics.density).toInt())
            return event.rawY >= bottom - region && event.rawY <= bottom
        }

        private fun atEntryEdge(): Boolean {
            if (entryPage < 0) return false
            val edge = ModernReflect.callMethod(workspace, "getScrollForPage", entryPage) as Int
            return LauncherCategoryPageRules.isAtEntryEdge(workspace.scrollX, edge, slop.toInt())
        }

        private fun candidateAt(event: MotionEvent): Direction? {
            if (!api.supportsMode() || api.topView(activity) != null ||
                ModernReflect.callMethod(activity, "isWorkspaceLoading") == true ||
                ModernReflect.callMethod(activity, "isAllAppsViewInSelectState") == true ||
                ModernReflect.callMethod(ModernReflect.callMethod(activity, "getDragController"), "isDragging") == true
            ) return null
            val state = api.getState.invoke(manager)
            if (state === normal) {
                if (ModernReflect.callMethod(workspace, "isSwitchingState") == true) return null
                val page = ModernReflect.callMethod(workspace, "getCurrentPage") as Int
                val next = ModernReflect.callMethod(workspace, "getNextPage") as Int
                val count = ModernReflect.callMethod(workspace, "getPageCount") as Int
                val panels = ModernReflect.callMethod(workspace, "getPanelCount") as Int
                val rtl = workspace.layoutDirection == View.LAYOUT_DIRECTION_RTL
                entryPage = LauncherCategoryPageRules.entryPage(page, next, count, panels, rtl)
                if (entryPage < 0 ||
                    (ModernReflect.callMethod(workspace, "getScreenIdForPageIndex", entryPage) as Int) < 0 ||
                    !workspace.contains(event) || nestedTouchTarget(workspace, event, skipPager = false)
                ) return null
                return Direction.Enter
            }
            if (state === allApps && openedFromEdge && !isSearching() &&
                showingCategoryTab()
            ) {
                val category = ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? View ?: return null
                // Sideways cards: swipe back to the first card before the page itself can leave.
                if (landscapePanel && category.canScrollHorizontally(-1)) return null
                if (category.contains(event) && !nestedTouchTarget(category, event, skipPager = true)) return Direction.Exit
            }
            return null
        }

        private fun canBegin(pending: Direction): Boolean {
            if (categoryDragging || api.topView(activity) != null || !api.supportsMode() ||
                ModernReflect.callMethod(activity, "isAllAppsViewInSelectState") == true ||
                ModernReflect.callMethod(ModernReflect.callMethod(activity, "getDragController"), "isDragging") == true
            ) return false
            if (pending == Direction.Exit) return api.getState.invoke(manager) === allApps && openedFromEdge && !isSearching()
            val page = ModernReflect.callMethod(workspace, "getCurrentPage") as Int
            val next = ModernReflect.callMethod(workspace, "getNextPage") as Int
            val count = ModernReflect.callMethod(workspace, "getPageCount") as Int
            val panels = ModernReflect.callMethod(workspace, "getPanelCount") as Int
            return api.getState.invoke(manager) === normal && atEntryEdge() &&
                (LauncherCategoryPageRules.entryPage(page, next, count, panels, workspace.layoutDirection == View.LAYOUT_DIRECTION_RTL) >= 0 ||
                    LauncherCategoryPageRules.isRightmostPage(entryPage, count, panels, workspace.layoutDirection == View.LAYOUT_DIRECTION_RTL)) &&
                ModernReflect.callMethod(drawer, "needShowCategoryTab") == true
        }

        private fun begin(pending: Direction) {
            viewport = workspace.width.toFloat().coerceAtLeast(1f)
            if (pending == Direction.Enter) {
                normalSurfaces = listOfNotNull(workspace, hotseat, indicator).map(::ViewState)
                ModernReflect.callMethod(workspace, "snapToPageImmediately", entryPage)
                if (panel == null) panel = LauncherCategoryPanel(
                    activity, manager, drawer, drawerController, api.creatingPanel,
                    { api.panelStores[it] = true }, { api.panelStores.remove(it) }, api.panelModeScope, ::syncDesktop,
                )
                panel!!.activate()
                panel!!.prepareHorizontalEntry()
            } else panel?.finishClosingFolders()
            transitionApps = apps
            transitionContent = content
            transitionTranslate = translate
            appsBaselineX = transitionApps!!.translationX
            contentBaselineAlpha = transitionContent!!.alpha
            snapshots = listOfNotNull(workspace, transitionApps, transitionContent, transitionTranslate, hotseat, indicator)
                .distinct().map(::ViewState)
            changingState = true
            try {
                playback = api.createAnimation.invoke(manager, if (pending == Direction.Enter) allApps else normal, api.animationConfig())
                api.dispatchStart.invoke(playback)
                if (pending == Direction.Enter) {
                    ModernReflect.callMethod(apps, "updateCategoryTabVisibility", true, false)
                    ModernReflect.callMethod(apps, "switchToTab", 1)
                }
                render(0f)
            } finally {
                changingState = false
            }
            HookLog.d(TAG, "Horizontal category transition: $pending")
        }

        private fun render(progress: Float) {
            fraction = progress
            api.setFraction.invoke(playback, progress)
            val active = direction ?: return
            val offsets = LauncherCategoryPageRules.offsets(progress, viewport, active)
            val baseline = normalSurfaces.firstOrNull { it.view === workspace } ?: return
            baseline.restore()
            workspace.visibility = View.VISIBLE
            workspace.translationX = baseline.x + offsets.workspace
            val open = if (active == Direction.Enter) progress else 1f - progress
            for (view in desktopExtras) {
                val original = normalSurfaces.first { it.view === view }
                original.restore()
                view.translationX = original.x + offsets.workspace
                view.alpha = original.alpha * (1f - open)
            }
            val apps = transitionApps ?: return
            val content = transitionContent ?: return
            val translate = transitionTranslate ?: return
            apps.translationX = appsBaselineX + offsets.apps
            if (apps.translationY != 0f) apps.translationY = 0f
            if (apps.alpha != 1f) apps.alpha = 1f
            if (apps.visibility != View.VISIBLE) apps.visibility = View.VISIBLE
            drawer.visibility = View.INVISIBLE
            translate.translationY = 0f
            translate.alpha = 1f
            translate.visibility = View.VISIBLE
            content.translationY = 0f
            content.scaleX = 1f
            content.scaleY = 1f
            content.alpha = if (active == Direction.Enter) 1f else contentBaselineAlpha
        }

        private fun settle(complete: Boolean, velocity: Float, completion: Animator.AnimatorListener? = null) {
            val active = direction ?: return
            candidate = null
            settlingComplete = complete
            val target = if (complete) 1f else 0f
            val distance = viewport * abs(target - fraction)
            val nativeDuration = if (abs(velocity) >= flingThreshold) {
                ModernReflect.callMethod(workspace, "calculateScrollDuration", distance, velocity.toInt()) as Int
            } else runCatching { ModernReflect.getObjectField(workspace, "mPageSnapAnimationDuration") as Int }.getOrDefault(360)
            val animation = ValueAnimator.ofFloat(fraction, target)
            animation.duration = LauncherCategoryPageRules.settleDuration(nativeDuration)
            animation.interpolator = interpolator
            animation.addUpdateListener {
                runCatching { render(it.animatedValue as Float) }.onFailure { error ->
                    HookLog.w(TAG, "Category animation interrupted", error)
                    abort()
                }
            }
            animation.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return
                    animator = null
                    runCatching { finish(active, complete) }.onFailure {
                        HookLog.w(TAG, "Failed to complete category transition", it)
                        abort(closeLibrary = true)
                    }
                    runCatching { completion?.onAnimationEnd(animation) }
                        .onFailure { HookLog.w(TAG, "Category home completion unavailable", it) }
                }
            })
            if (completion != null) animation.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationStart(animation: Animator) {
                    runCatching { completion.onAnimationStart(animation) }
                        .onFailure { HookLog.w(TAG, "Category home start unavailable", it) }
                }
                override fun onAnimationCancel(animation: Animator) {
                    runCatching { completion.onAnimationCancel(animation) }
                        .onFailure { HookLog.w(TAG, "Category home cancellation unavailable", it) }
                }
            })
            animator = animation
            animation.start()
        }

        private fun finish(active: Direction, complete: Boolean) {
            val showCategories = LauncherCategoryPageRules.showCategories(active, complete)
            changingState = true
            try {
                restoreViews()
                if (!complete) api.dispatchCancel.invoke(playback)
                api.dispatchEnd.invoke(playback)
                playback = null
                api.goToState.invoke(manager, if (showCategories) allApps else normal, false)
                api.reapply.invoke(manager)
                check(api.getState.invoke(manager) === if (showCategories) allApps else normal) {
                    "Native launcher rejected category destination"
                }
                if (showCategories) {
                    ModernReflect.callMethod(apps, "updateCategoryTabVisibility", true, false)
                    ModernReflect.callMethod(apps, "switchToTab", 1)
                    panel?.ensureCategories()
                    panel?.applyLayout()
                } else {
                    panel?.deactivate()
                    launchedFromPanel = false
                    returningFolder = null
                    releaseDesktopTouch()
                    normalSurfaces = emptyList()
                }
                openedFromEdge = showCategories
                HookLog.d(TAG, "Horizontal category settled: visible=$showCategories")
            } finally {
                direction = null
                startingFraction = 0f
                verticalExit = false
                waitingForEdge = false
                nativeHomeExit = false
                transitionApps = null
                transitionContent = null
                transitionTranslate = null
                changingState = false
                releaseTracker()
            }
        }

        fun handleBack(): Boolean {
            if (!openedFromEdge || ownsGesture || api.getState.invoke(manager) !== allApps || isSearching() ||
                api.topView(activity) != null || !showingCategoryTab()
            ) return false
            direction = Direction.Exit
            begin(Direction.Exit)
            settle(true, 0f)
            return true
        }

        fun handleHomeDestination(state: Any?, listener: Animator.AnimatorListener?): Boolean {
            if (state !== normal || !hasActivePanel || !openedFromEdge || changingState || ownsGesture ||
                api.getState.invoke(manager) !== allApps || api.topView(activity) != null
            ) return false
            direction = Direction.Exit
            nativeHomeExit = true
            begin(Direction.Exit)
            settle(true, 0f, listener)
            return true
        }

        fun onNativeStateChange(state: Any?) {
            if (changingState) return
            if (hasActivePanel) HookLog.d(TAG, "Category native state start: state=$state, return=$launchedFromPanel")
            if (ownsGesture) abort(restoreState = false)
        }

        fun onNativeStateComplete(state: Any?) {
            if (hasActivePanel && !changingState) HookLog.d(TAG, "Category native state end: state=$state, return=$launchedFromPanel")
            if (!changingState && state === normal && retainsAppReturn) {
                // Completion may still target NORMAL; restore the standalone page in the same frame.
                changingState = true
                try {
                    api.goToState.invoke(manager, allApps, false)
                    api.reapply.invoke(manager)
                    panel?.prepareIconReturn()
                } finally { changingState = false }
                return
            }
            if (!changingState && (state === normal || state === api.state("OVERVIEW")) && !retainsAppReturn) {
                categoryDragging = false
                candidate = null
                releaseTracker()
                if (hasActivePanel) HookLog.i(TAG, "Category page closed by state=$state, launched=$launchedFromPanel")
                panel?.deactivate()
                openedFromEdge = false
                normalSurfaces = emptyList()
            }
        }

        fun onStartingPanelActivity(view: View?) {
            launchedFromPanel = true
            launchedAt = SystemClock.uptimeMillis()
            pausedSinceLaunch = false
            returningFolder = panelFolderFor(view)
            ModernReflect.callMethod(manager, "setRestState", allApps)
            HookLog.d(TAG, "Category app return armed: folder=${returningFolder != null}")
        }

        /** Overview states remember that they came from the library; native code clears that when the gesture ends. */
        fun keepReturnState() {
            if (!retainsAppReturn) return
            val state = api.getState.invoke(manager) ?: return
            if (api.overviewState?.isInstance(state) == true) ModernReflect.callMethod(state, "setIsLastStateAllApps", true)
        }

        private val editingStates by lazy {
            listOf("SPRING_LOADED", "TOGGLE_BAR", "PAGE_PREVIEW").mapNotNull { runCatching { api.state(it) }.getOrNull() }
        }
        private var desktopHidden = false

        /**
         * Keeps the home page out of sight from an app start in the library until the app is back there. The separate
         * transition alpha leaves the alpha values of the native animations untouched.
         */
        fun syncDesktop() {
            val hide = retainsAppReturn && editingStates.none { it === api.getState.invoke(manager) } &&
                ModernReflect.callMethod(ModernReflect.callMethod(activity, "getDragController"), "isDragging") != true
            showDesktop(!hide)
            watchFadedLibrary()
        }

        private fun showDesktop(show: Boolean) {
            if (show && !desktopHidden) return
            val alpha = if (show) 1f else 0f
            for (view in desktopExtras + workspace) if (view.transitionAlpha != alpha) view.transitionAlpha = alpha
            if (desktopHidden == show) HookLog.i(TAG, "Home behind the library: visible=$show")
            desktopHidden = !show
        }

        fun animateFolder(folder: ViewGroup, animation: Any, closing: Boolean, native: () -> Any?): Any? =
            when (val library = panel) {
                null -> native()
                else -> library.animateFolder(folder, animation, closing, native)
            }

        fun onPaused() { pausedSinceLaunch = true }

        /** The native app start fades the page inside the drawer; an interrupted return can leave it that way. */
        private fun libraryFaded(): Boolean {
            // An open folder fades only the inner page; an app start fades the outermost layer.
            var view: View? = content.takeIf { it.parent === apps } ?: content.parent as? View
            while (view != null && view !== apps) {
                if (view.alpha < 1f) return true
                view = view.parent as? View
            }
            return false
        }

        private var recoveryPending = false

        /** Looks again after a moment, because a normal animation passes through the same values. */
        private fun watchFadedLibrary(tries: Int = 10) {
            if (recoveryPending || !isSettledPanel || !libraryFaded()) return
            recoveryPending = true
            apps.postDelayed({
                recoveryPending = false
                runCatching {
                    if (!isSettledPanel || !libraryFaded()) return@runCatching
                    if (api.isPanelTouch(activity)) recoverLibrary() else if (tries > 1) watchFadedLibrary(tries - 1)
                }.onFailure { HookLog.w(TAG, "Library fade check unavailable", it) }
            }, 300L)
        }

        private fun recoverLibrary() {
            if (isSearching() || api.topView(activity) != null ||
                ModernReflect.getObjectField(controller, "mAllAppsViewAnim") != null
            ) return
            ModernReflect.callMethod(apps, "resetAllAppsView")
            HookLog.i(TAG, "Library shown again after an interrupted app return")
        }

        fun shouldReturnToPanel(state: Any?): Boolean = state === normal && retainsAppReturn
        fun shouldKeepExpandedFolder(folder: ViewGroup): Boolean =
            LauncherCategoryPageRules.retainExpandedFolder(retainsAppReturn, returningFolder === folder)
        private fun panelFolderFor(view: View?): ViewGroup? {
            var current = view
            while (current != null) {
                if (current is ViewGroup && current.javaClass.name == "com.android.launcher3.allapps.categoryfolder.CategoryFolder" &&
                    isPanelFolder(current)
                ) return current
                current = current.parent as? View
            }
            return null
        }
        fun isPanelFolder(folder: ViewGroup): Boolean = panel?.ownsFolder(folder) == true
        fun folderAnimationNodes(folder: ViewGroup): List<View> = panel?.folderAnimationNodes(folder).orEmpty()
        fun releaseClosedFolder(folder: ViewGroup, nodes: List<View>) {
            panel?.releaseClosedFolder(folder, nodes)
            if (returningFolder === folder) {
                returningFolder = null
                launchedFromPanel = false
            }
        }

        /** The library is open and no swipe or animation of ours is running. */
        val isSettledPanel: Boolean get() = hasActivePanel && !ownsGesture && api.getState.invoke(manager) === allApps

        fun prepareLibraryClick(view: View) {
            if (!hasActivePanel || (!isPanelView(view) && panelFolderFor(view) == null)) return
            val switching = ModernReflect.callMethod(workspace, "isSwitchingState") == true
            val transition = runCatching { ModernReflect.callMethod(manager, "isInTransition") }.getOrNull()
            HookLog.i(TAG, "Library click: view=${view.javaClass.simpleName}, settled=$isSettledPanel, " +
                "switching=$switching, transition=$transition")
            if (switching && isSettledPanel) ModernReflect.setObjectField(workspace, "mIsSwitchingState", false)
        }
        private var starts = 0

        /** Numbered, so that the log keeps quick repeats: a tap without this line never reached the app start. */
        fun logStart(result: Any?) {
            HookLog.i(TAG, "Library app start ${++starts}: result=$result, state=${api.getState.invoke(manager)}, " +
                "resumed=${ModernReflect.callMethod(activity, "isResumed")}")
        }

        /** Records which view is under a finger in the open library and whether the touch reaches it. */
        fun traceTap(event: MotionEvent) {
            if (event.actionMasked != MotionEvent.ACTION_DOWN || !hasActivePanel) return
            val x = event.rawX.toInt()
            val y = event.rawY.toInt()
            val decor = activity.window.decorView
            val target = clickableAt(decor, x, y)
            if (target == null) {
                HookLog.i(TAG, "Library tap: x=$x, y=$y, no clickable view")
                return
            }
            val path = generateSequence(target) { it.parent as? View }.take(8)
                .joinToString(" < ") { "${it.javaClass.simpleName}/${it.resourceName()}" }
            decor.postDelayed({
                HookLog.i(TAG, "Library tap: x=$x, y=$y, inPanel=${isPanelView(target)}, enabled=${target.isEnabled}, " +
                    "listener=${target.hasOnClickListeners()}, pressed=${target.isPressed}, path=$path")
            }, 60L)
        }

        /** The frontmost visible clickable view at a screen point. */
        private fun clickableAt(view: View, x: Int, y: Int): View? {
            if (view.visibility != View.VISIBLE) return null
            val bounds = Rect()
            if (!view.getGlobalVisibleRect(bounds) || !bounds.contains(x, y)) return null
            if (view is ViewGroup) for (index in view.childCount - 1 downTo 0) {
                clickableAt(view.getChildAt(index), x, y)?.let { return it }
            }
            return view.takeIf { it.isClickable }
        }
        fun syncStore(source: Any) { panel?.syncStore(source) }
        val libraryList: LauncherLibraryList? get() = panel?.list
        val landscapePanel: Boolean get() = panel?.landscape == true
        fun ownsLayoutManager(manager: Any?): Boolean = panel?.ownsLayoutManager(manager) == true
        fun fitLanding(view: View, target: RectF, icon: Rect) { panel?.fitLanding(view, target, icon) }

        fun landscapeCardTop(card: View, top: Int): Int? = panel?.landscapeCardTop(card, top)
        fun bindLandscapeCard(view: View) { panel?.bindLandscapeCard(view) }
        fun openLandscapeSearch() { panel?.openLandscapeSearch() }
        fun fixLandscapeSearchWidths(row: View) { panel?.fixLandscapeSearchWidths(row) }
        private val openedOrientation = activity.resources.configuration.orientation
        fun reopensAfter(next: Configuration?): Boolean = next != null && next.orientation != openedOrientation &&
            hasActivePanel && openedFromEdge && !ownsGesture

        /** Rotation closes the page with the old profile; show it again with the new one. */
        fun reopen(): Boolean {
            val count = ModernReflect.callMethod(workspace, "getPageCount") as Int
            val panels = ModernReflect.callMethod(workspace, "getPanelCount") as Int
            val rtl = workspace.layoutDirection == View.LAYOUT_DIRECTION_RTL
            entryPage = LauncherCategoryPageRules.entryPage(if (rtl) 0 else count - panels, -1, count, panels, rtl)
            if (entryPage < 0 || api.getState.invoke(manager) !== normal || api.topView(activity) != null || !api.supportsMode()) return false
            direction = Direction.Enter
            begin(Direction.Enter)
            finish(Direction.Enter, true)
            return true
        }

        fun isPanelStore(value: Any?): Boolean = panel?.ownsStore(value) == true
        fun onCategoryDragChanged(dragging: Boolean) {
            categoryDragging = dragging
            if (dragging) {
                candidate = null
                releaseTracker()
            }
        }
        fun saveCategoryOrder(items: List<*>) { panel?.saveCategoryOrder(items) }
        fun commitCategoryOrder() { panel?.commitCategoryOrder() }
        fun restoreCategoryOrder(items: Any?) { panel?.restoreCategoryOrder(items) }
        fun applyPanelLayout() { panel?.applyLayout() }
        fun fadeBounds(view: View): LauncherCategoryPageRules.Fade? = panel?.fadeBounds(view)
        fun prepareIconReturn() { panel?.prepareIconReturn(returningFolder) }
        fun syncSearchBackground(view: View, bounds: Rect) {
            val row = ModernReflect.callMethod(panel?.apps, "getSearchView") as? View ?: return
            api.withSearchRow(row) { panel?.syncSearchBackground(view, bounds) }
        }
        fun recordIconGeometry(event: String, view: View?) {
            if (view == null) { HookLog.d(TAG, "Category icon $event: target=false"); return }
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            val ancestors = mutableListOf<String>()
            var parent = view.parent as? View
            while (parent != null && isPanelView(parent)) {
                ancestors.add("${parent.resourceName()}:y=${parent.translationY},s=${parent.scaleY}")
                parent = parent.parent as? View
            }
            HookLog.d(TAG, "Category icon $event: panel=${isPanelView(view)}, folder=${panelFolderFor(view) != null}, x=${location[0]}, y=${location[1]}, parents=$ancestors")
        }
        fun remapHandlers(handlers: Any?): Any? = panel?.remapHandlers(handlers) ?: handlers
        fun shouldRetainPanelState(): Boolean = hasActivePanel && api.getState.invoke(manager) === allApps
        fun isPanelDestination(state: Any?): Boolean = hasActivePanel && state === allApps
        fun isPanelController(value: Any?): Boolean = hasActivePanel && panel?.controller === value
        fun isPanelView(view: View): Boolean {
            val root = panel?.root ?: return false
            var current: View? = view
            while (current != null && current !== root) current = current.parent as? View
            return current === root
        }

        fun dispose(restoreState: Boolean = true) {
            val landscape = landscapePanel
            try {
                abort(restoreState, closeLibrary = true)
                panel?.dispose()
                panel = null
            } finally {
                showDesktop(true)
                if (landscape) restoreLandscapeCards()
            }
        }

        fun abort(restoreState: Boolean = true, closeLibrary: Boolean = false) {
            candidate = null
            releaseTracker()
            val active = direction
            val running = animator
            animator = null
            running?.removeAllListeners()
            running?.removeAllUpdateListeners()
            running?.cancel()
            restoreViews()
            changingState = true
            try {
                if (playback != null) {
                    api.dispatchCancel.invoke(playback)
                    api.dispatchEnd.invoke(playback)
                }
                playback = null
                if (restoreState && (active != null || closeLibrary && (openedFromEdge || hasActivePanel))) {
                    val restoreDesktop = active == Direction.Enter || closeLibrary
                    api.goToState.invoke(manager, if (restoreDesktop) normal else allApps, false)
                    if (restoreDesktop) panel?.deactivate()
                    else ModernReflect.callMethod(apps, "switchToTab", 1)
                    api.reapply.invoke(manager)
                }
                if (active == Direction.Enter || closeLibrary) {
                    panel?.deactivate()
                    if (restoreState) releaseDesktopTouch()
                    normalSurfaces = emptyList()
                    openedFromEdge = false
                    launchedFromPanel = false
                    returningFolder = null
                }
            } finally {
                if (active != null) discardUntilUp = true
                direction = null
                startingFraction = 0f
                verticalExit = false
                waitingForEdge = false
                nativeHomeExit = false
                categoryDragging = false
                transitionApps = null
                transitionContent = null
                transitionTranslate = null
                changingState = false
            }
        }

        private fun restoreViews() {
            snapshots.forEach { it.restore() }
            snapshots = emptyList()
        }

        private fun releaseTracker() {
            tracker?.recycle()
            tracker = null
            pointer = -1
        }

        private fun releaseDesktopTouch() {
            ModernReflect.callMethod(workspace, "resetTouchState")
            workspace.requestDisallowInterceptTouchEvent(false)
            desktopTouchSetter?.invoke(activity, false)
        }

        private fun isSearching(): Boolean = ModernReflect.callMethod(apps, "hasEnterSearchMode") == true

        private fun showingCategoryTab() = ModernReflect.callMethod(apps, "needShowCategoryTab") == true &&
            ModernReflect.callMethod(apps, "isPersonalTab") == false

        private fun nativeView(name: String): View? {
            val id = apps.resources.getIdentifier(name, "id", "com.android.launcher")
            return if (id == 0) null else apps.findViewById(id)
        }
    }

    private class ViewState(val view: View) {
        val x = view.translationX
        private val y = view.translationY
        val alpha = view.alpha
        private val scaleX = view.scaleX
        private val scaleY = view.scaleY
        private val visibility = view.visibility

        fun restore() {
            view.translationX = x
            view.translationY = y
            view.alpha = alpha
            view.scaleX = scaleX
            view.scaleY = scaleY
            view.visibility = visibility
        }
    }

    private fun View.resourceName(): String? = runCatching { resources.getResourceEntryName(id) }.getOrNull()

    private fun View.contains(event: MotionEvent): Boolean =
        Rect().let { getGlobalVisibleRect(it) && it.contains(event.rawX.toInt(), event.rawY.toInt()) }

    private fun nestedTouchTarget(view: View, event: MotionEvent, skipPager: Boolean, root: Boolean = true): Boolean {
        if (!view.contains(event)) return false
        if (view is AppWidgetHostView) return true
        val containerPager = view.javaClass.name.endsWith("AllAppsPagedView")
        if (!root && (!skipPager || !containerPager) && (view.canScrollHorizontally(-1) || view.canScrollHorizontally(1))) return true
        if (view is ViewGroup) {
            for (index in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(index)
                if (child.contains(event) && nestedTouchTarget(child, event, skipPager, root = false)) return true
            }
        }
        return false
    }
}
