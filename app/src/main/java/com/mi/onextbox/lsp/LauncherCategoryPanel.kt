package com.mi.onextbox.lsp

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.RelativeLayout
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.reflect.Modifier
import org.json.JSONArray

// Standalone native view for last-page categories.
internal class LauncherCategoryPanel(
    private val activity: Activity,
    private val manager: Any,
    val drawer: ViewGroup,
    val drawerController: Any,
    private val creating: ThreadLocal<Boolean>,
    private val registerStore: (Any) -> Unit,
    private val unregisterStore: (Any) -> Unit,
    private val modeScope: LauncherCategoryModeScope,
    /** Runs before every frame, also while the page is closed. */
    private val beforeFrame: () -> Unit = {},
) {
    lateinit var apps: ViewGroup
        private set
    val root: ViewGroup? get() = if (::apps.isInitialized) apps else null
    lateinit var controller: Any
        private set
    lateinit var store: Any
        private set
    val drawerStore = requireNotNull(ModernReflect.callMethod(drawer, "getAppsStore"))
    var active = false
        private set
    /** Fixed for the life of the panel: rotating closes this panel and opens a new one. */
    val landscape = LauncherLandscapeLayout.landscape(activity) && drawer.layoutDirection != View.LAYOUT_DIRECTION_RTL
    private var cards: LauncherCategoryPageRules.LandscapeCards? = null
    /** How many more times the list may be moved to its start. */
    private var pinStart = 0
    private var cardHeight = 0
    private var searchOpen: Boolean? = null
    private var buttonHidden = false
    private var disposed = false
    /** Portrait category list: steady position, delayed changes and logs. Landscape has its own layout. */
    var list: LauncherLibraryList? = null
        private set
    private var synchronizing = false
    private var drawerVisibility = View.INVISIBLE
    private var navigationColor = 0
    private var navigationDividerColor = 0
    private var navigationContrast = false
    private val resourceIds = mutableMapOf<String, Int>()
    private val drawerListeners = listeners().filter { ownsView(it, drawer) }
    private val panelListeners = mutableListOf<Any>()
    private val searchBackgroundBounds = Rect()
    private var topBlur: LauncherCategoryTopBlur? = null
    private var contentTop = 0
    private var statusTop = 0
    private var layoutDirty = true
    private var layingOut = false
    private var lastWidth = -1
    private var lastHeight = -1
    private var lastStatus = -1
    private var lastNavigation = -1
    private var lastIme = -1
    private var verticalParents = emptyList<ViewGroup>()
    private val dimensions = mutableMapOf<String, Int>()
    private val orderPrefs by lazy { activity.getSharedPreferences("onextbox_category_page", Activity.MODE_PRIVATE) }
    private var savedOrder: List<String>? = null
    private var orderChanged = false
    private var finishingFolders = false
    private val bubbleClass = ModernReflect.findClass("com.android.launcher3.BubbleTextView", drawer.javaClass.classLoader)
    private val globalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener { layoutDirty = true }
    private val layoutListener = ViewTreeObserver.OnPreDrawListener {
        runCatching(beforeFrame).onFailure { HookLog.w("LauncherCategoryPage", "Home behind the library unavailable", it) }
        runCatching { list?.onFrame() }.onFailure { HookLog.w("LauncherCategoryPage", "Library list check unavailable", it) }
        if (active) runCatching {
            clampVerticalTransforms()
            val insets = ViewCompat.getRootWindowInsets(apps)
            if (layoutDirty || apps.width != lastWidth || apps.height != lastHeight ||
                (insets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: -1) != lastStatus ||
                (insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0) != lastNavigation ||
                (insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0) != lastIme
            ) applyLayout()
            if (landscape) {
                (ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup)?.let(::pinLandscapeStart)
                syncLandscapeSearch()
                scaleLandscapeCards()
            }
        }.onFailure { HookLog.w("LauncherCategoryPage", "Category layout unavailable", it) }
        true
    }

    fun prepare() {
        if (::apps.isInitialized) return
        val before = listeners().toList()
        creating.set(true)
        try {
            val parent = drawer.parent as ViewGroup
            val layout = drawer.resources.getIdentifier("all_apps", "layout", "com.android.launcher")
            require(layout != 0) { "Native apps layout missing" }
            apps = activity.layoutInflater.inflate(layout, parent, false) as ViewGroup
            apps.id = View.generateViewId()
            apps.visibility = View.INVISIBLE
            apps.isSaveEnabled = false
            verticalParents = listOfNotNull(
                view("b_level_apps_view_translate") as? ViewGroup,
                view("apps_view_translate") as? ViewGroup,
                view("all_apps_content") as? ViewGroup,
            )
            val contentParent = view("apps_view_translate") as? ViewGroup
            if (contentParent != null) {
                topBlur = LauncherCategoryTopBlur(activity)
                contentParent.addView(topBlur, RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
            }
            store = requireNotNull(ModernReflect.callMethod(apps, "getAppsStore"))
            registerStore(store)
            controller = ModernReflect.newInstance(drawerController.javaClass, activity)
            val nativeTranslate = ModernReflect.getObjectField(drawerController, "mTranslateAppsView") as View
            ModernReflect.setObjectField(controller, "mTranslateAppsView", requireNotNull(apps.findViewById<View>(nativeTranslate.id)))
            val scrim = requireNotNull(ModernReflect.getObjectField(drawerController, "mScrimView"))
            val scrimVisibility = (scrim as View).visibility
            try { ModernReflect.callMethod(controller, "setupViews", scrim, apps) }
            finally { scrim.visibility = scrimVisibility }
            // Search attachment callbacks register their own data listener through the launcher entry.
            ModernReflect.setObjectField(activity, "mAppsView", apps)
            ModernReflect.setObjectField(activity, "mAllAppsController", controller)
            try { parent.addView(apps, parent.indexOfChild(drawer) + 1) }
            finally {
                ModernReflect.setObjectField(activity, "mAppsView", drawer)
                ModernReflect.setObjectField(activity, "mAllAppsController", drawerController)
            }
            val insets = Rect(ModernReflect.getObjectField(drawer, "mInsets") as Rect)
            ModernReflect.callMethod(apps, "setInsets", insets)
            panelListeners.addAll(listeners().filter { listener -> before.none { it === listener } })
            panelListeners.forEach { listeners().remove(it) }
            if (!landscape) list = (ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup)?.let(::LauncherLibraryList)
            syncStore(drawerStore)
            ModernReflect.callMethod(apps, "updateCategoryTabVisibility", true, false)
            ModernReflect.callMethod(apps, "switchToTab", 1)
            applyLayout()
            apps.viewTreeObserver.addOnPreDrawListener(layoutListener)
            apps.viewTreeObserver.addOnGlobalLayoutListener(globalLayoutListener)
            apps.requestLayout()
        } catch (error: Throwable) {
            panelListeners.addAll(listeners().filter { listener -> before.none { it === listener } && panelListeners.none { it === listener } })
            dispose()
            throw error
        } finally {
            creating.remove()
        }
    }

    fun activate() {
        prepare()
        if (active) return
        drawerVisibility = drawer.visibility
        syncStore(drawerStore)
        active = true
        layoutDirty = true
        navigationColor = activity.window.navigationBarColor
        navigationDividerColor = activity.window.navigationBarDividerColor
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            navigationContrast = activity.window.isNavigationBarContrastEnforced
        }
        activity.window.navigationBarColor = android.graphics.Color.TRANSPARENT
        activity.window.navigationBarDividerColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.window.isNavigationBarContrastEnforced = false
        }
        ModernReflect.setObjectField(activity, "mAppsView", apps)
        ModernReflect.setObjectField(activity, "mAllAppsController", controller)
        drawerListeners.forEach { listeners().remove(it) }
        panelListeners.forEach { if (listeners().none { listener -> listener === it }) listeners().add(it) }
        drawer.visibility = View.INVISIBLE
        ensureCategories()
    }

    fun deactivate() {
        if (!active) return
        finishClosingFolders(force = true)
        // Restore the entry first so subsequent state handling uses the normal drawer.
        ModernReflect.setObjectField(activity, "mAppsView", drawer)
        ModernReflect.setObjectField(activity, "mAllAppsController", drawerController)
        active = false
        activity.window.navigationBarColor = navigationColor
        activity.window.navigationBarDividerColor = navigationDividerColor
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.window.isNavigationBarContrastEnforced = navigationContrast
        }
        panelListeners.forEach { listeners().remove(it) }
        drawerListeners.forEach { if (listeners().none { listener -> listener === it }) listeners().add(it) }
        apps.visibility = View.INVISIBLE
        apps.translationX = 0f
        apps.translationY = 0f
        drawer.visibility = drawerVisibility
        remapHandlers(ModernReflect.getObjectField(manager, "mStateHandlers"))
    }

    fun ownsFolder(folder: ViewGroup): Boolean {
        if (!active) return false
        var icon = ModernReflect.getObjectField(folder, "mFolderIcon") as? View
        while (icon != null && icon !== apps) icon = icon.parent as? View
        return icon === apps
    }

    fun folderAnimationNodes(folder: ViewGroup): List<View> {
        val nodes = mutableListOf<View>()
        fun collect(view: View) {
            if (bubbleClass.isInstance(view)) nodes.add(view)
            if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
        }
        collect(folder)
        val extension = ModernReflect.getObjectField(folder, "sOPlusFolderExtV2")
        val animation = extension?.let { ModernReflect.getObjectField(it, "mFolderAninatorManager") }
        if (animation != null) {
            nodes.addAll((ModernReflect.getObjectField(animation, "mAllAnimIconBubbleTextView") as? List<*>)
                .orEmpty().filterIsInstance<View>())
        }
        return nodes.distinct()
    }

    fun releaseClosedFolder(folder: ViewGroup, nodes: List<View>) {
        stopLanding(folder)
        // Folder render nodes do not hide with their parent; detach them before exit.
        for (node in nodes) {
            ModernReflect.callMethod(node, "setMultiNodeEnable", false, false, false)
            ModernReflect.callMethod(node, "setOriginFancyDrawable", null)
        }
        (folder.parent as? ViewGroup)?.removeView(folder)
        val background = ModernReflect.getObjectField(apps, "mBackgroundAnimationManager")
        if (background != null) {
            ModernReflect.callMethod(background, "resetFolderAnimState")
            ModernReflect.callMethod(background, "cancelFolderCloseSearchRelatedAnimAndResetToClosedState")
            ModernReflect.setObjectField(background, "mBlur", 0f)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view("apps_view_translate")?.setRenderEffect(null)
        }
        verticalParents.forEach { it.alpha = 1f }
        val categories = ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup
        // The cleanup above stops the zoom of the cards behind the folder; finish it instead of leaving a size step.
        val page = view("all_apps_content")
        val cards = categories?.let { list -> (0 until list.childCount).count { list.getChildAt(it).scaleX != 1f } } ?: 0
        if (page != null && (page.scaleX != 1f || page.scaleY != 1f)) {
            HookLog.i("LauncherCategoryPage", "Folder closed during zoom: page=${page.scaleX}, cards=$cards, landscape=$landscape")
            page.animate().scaleX(1f).scaleY(1f).setDuration(150L).start()
        }
        if (categories != null) for (index in 0 until categories.childCount) {
            categories.getChildAt(index).apply { alpha = 1f; scaleX = 1f; scaleY = 1f }
        }
        // Give the cards their landscape size back in the same frame.
        if (landscape) scaleLandscapeCards()
        layoutDirty = true
        if (landscape && categories != null) {
            // 가로에서는 닫힌 뒤에도 카드의 작은 아이콘이 반투명하게 남음 → 지금 한 번, 애니메이션이 끝난 뒤 한 번 되돌림.
            restoreFadedIcons(categories)
            categories.postDelayed({
                if (!disposed && !hasOpenFolder()) restoreFadedIcons(categories)
            }, 500)
        }
    }

    /** The folder that is shrinking onto its smaller landscape card. */
    private var landing: Pair<ViewGroup, ValueAnimator>? = null

    private fun stopLanding(folder: ViewGroup? = null) {
        val (view, animator) = landing ?: return
        if (folder != null && folder !== view) return
        landing = null
        animator.cancel()
        view.scaleX = 1f
        view.scaleY = 1f
        view.resetPivot()
    }

    /**
     * The native close animation aims at the full icon size, but landscape cards are drawn smaller. Without this the
     * icons land too big and beside their place, then jump once the folder is gone.
     */
    fun animateFolder(folder: ViewGroup, animation: Any, closing: Boolean, native: () -> Any?): Any? {
        stopLanding()
        view("all_apps_content")?.animate()?.cancel()
        val icons = ModernReflect.getObjectField(folder, "mFolderIcon") as? ViewGroup
        val card = generateSequence(icons as? View) { it.parent as? View }.takeWhile { it !== apps }.firstOrNull(::isCard)
        val scale = card?.scaleX ?: 1f
        val shrink = closing && landscape && icons != null && card != null && scale > 0f && scale < 1f
        val result = if (shrink) {
            // Large icons are measured one by one; read them at full size so one common scale fits all of them.
            card.scaleX = 1f
            card.scaleY = 1f
            try { native() } finally {
                card.scaleX = scale
                card.scaleY = scale
            }
        } else native()
        // The edge fade is baked into the last drawing of the list.
        (ModernReflect.getObjectField(animation, "mCategoryRecyclerView") as? View)?.invalidate()
        if (shrink) runCatching { land(folder, animation, card, icons, scale) }
            .onFailure { HookLog.w("LauncherCategoryPage", "Folder landing size unavailable", it) }
        return result
    }

    private fun land(folder: ViewGroup, animation: Any, card: View, icons: ViewGroup, scale: Float) {
        if (folder.parent == null || ModernReflect.getObjectField(folder, "mIsAnimatingClosed") != true) return
        // The reduced animation scales the folder itself.
        if ((ModernReflect.getObjectField(animation, "mLowAnimationForFolder") as? List<*>)?.isNotEmpty() == true) return
        val contents = ModernReflect.getObjectField(ModernReflect.getObjectField(folder, "mInfo")!!, "contents") as List<*>
        val stacked = contents.size > ModernReflect.callMethod(icons, "getMaxChildCount") as Int
        val screen = IntArray(2)
        val x: Float
        val y: Float
        if (stacked) {
            x = ModernReflect.callMethod(folder, "getCategoryIconLocationX") as Float
            y = ModernReflect.callMethod(folder, "getCategoryIconLocationY") as Float
        } else {
            card.getLocationOnScreen(screen)
            x = screen[0] + card.pivotX * scale
            y = screen[1] + card.pivotY * scale
        }
        folder.getLocationOnScreen(screen)
        folder.pivotX = x - screen[0]
        folder.pivotY = y - screen[1]
        val animator = ValueAnimator.ofFloat(1f, scale)
        animator.duration = 350L
        animator.interpolator = DecelerateInterpolator()
        animator.addUpdateListener {
            folder.scaleX = it.animatedValue as Float
            folder.scaleY = it.animatedValue as Float
        }
        landing = folder to animator
        animator.start()
        HookLog.i("LauncherCategoryPage", "Folder lands at card size: scale=$scale, stacked=$stacked")
    }

    private fun hasOpenFolder(): Boolean {
        val dragLayer = ModernReflect.callMethod(activity, "getDragLayer") as ViewGroup
        return (0 until dragLayer.childCount).map(dragLayer::getChildAt).any {
            it.javaClass.name == "com.android.launcher3.allapps.categoryfolder.CategoryFolder" && folderOpen(it)
        }
    }

    private fun restoreFadedIcons(view: View) {
        val transition = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) view.transitionAlpha else 1f
        val icon = (view as? android.widget.TextView)?.compoundDrawables?.get(1)
        if (view.alpha < 1f || transition < 1f || (icon != null && icon.alpha < 255)) {
            HookLog.i("LauncherCategoryPage", "Faded after folder close: ${view.javaClass.simpleName} " +
                "alpha=${view.alpha}, transition=$transition, icon=${icon?.alpha}")
            view.alpha = 1f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) view.transitionAlpha = 1f
            icon?.alpha = 255
            view.invalidate()
        }
        if (view is ViewGroup) for (index in 0 until view.childCount) restoreFadedIcons(view.getChildAt(index))
    }

    /** 런처 17.5.4 의 CategoryFolder 에는 isOpen() 이 없음 → 필드를 먼저 보고, 없어도 보관함은 열리게 함. */
    private fun folderOpen(folder: View): Boolean =
        runCatching { ModernReflect.getObjectField(folder, "mIsOpen") as? Boolean }.getOrNull()
            ?: runCatching { ModernReflect.callMethod(folder, "isOpen") as? Boolean }.getOrNull()
            ?: false

    fun finishClosingFolders(force: Boolean = false) {
        if (!active || finishingFolders) return
        val dragLayer = ModernReflect.callMethod(activity, "getDragLayer") as ViewGroup
        val folders = (0 until dragLayer.childCount).map { dragLayer.getChildAt(it) }
            .filterIsInstance<ViewGroup>().filter {
                it.javaClass.name == "com.android.launcher3.allapps.categoryfolder.CategoryFolder" && ownsFolder(it) &&
                    (force || !folderOpen(it))
            }
        finishingFolders = true
        try {
            modeScope.withDrawer {
                for (folder in folders) {
                    val nodes = folderAnimationNodes(folder)
                    ModernReflect.callMethod(folder, "resetFolderAnimator")
                    if (folder.parent != null) ModernReflect.callMethod(folder, "close", false)
                    releaseClosedFolder(folder, nodes)
                }
            }
        } finally { finishingFolders = false }
    }

    fun remapHandlers(handlers: Any?): Any? {
        if (handlers == null || !::controller.isInitialized) return handlers
        for (index in 0 until java.lang.reflect.Array.getLength(handlers)) {
            val handler = java.lang.reflect.Array.get(handlers, index)
            if (handler === drawerController || handler === controller) {
                java.lang.reflect.Array.set(handlers, index, if (active) controller else drawerController)
            }
        }
        return handlers
    }

    @Synchronized
    fun syncStore(source: Any) {
        if (!::store.isInitialized || disposed || synchronizing || (source !== store && source !== drawerStore)) return
        val target = if (source === store) drawerStore else store
        synchronizing = true
        try {
            // Use the original bound list when the normal drawer has no index.
            val apps = ModernReflect.callMethod(source, if (source === drawerStore) "getAllApps" else "getApps") as Array<*>
            val targetApps = ModernReflect.callMethod(target, "getAllApps") as Array<*>
            val count = apps.size
            val flags = ModernReflect.getObjectField(source, "mModelFlags") as Int
            val targetFlags = ModernReflect.getObjectField(target, "mModelFlags") as Int
            if (LauncherCategoryPageRules.sameAppSnapshot(apps, targetApps, flags, targetFlags)) return
            // Sync installed apps only, not suggestions, queries, scroll position, or filter state.
            if (target === store) modeScope.withDrawer { ModernReflect.callMethod(target, "setApps", apps, 0, count, flags) }
            else ModernReflect.callMethod(target, "setApps", apps, 0, count, flags)
        } finally {
            synchronizing = false
        }
    }

    fun ensureCategories() {
        if (!::store.isInitialized || disposed) return
        val list = requireNotNull(ModernReflect.callMethod(apps, "getAppsForCategory"))
        val items = ModernReflect.callMethod(list, "getCategoryAdapterItems") as List<*>
        val installed = ModernReflect.callMethod(store, "getApps") as Array<*>
        if (items.isEmpty() && installed.isNotEmpty()) {
            // Bind on first entry without waiting for delayed normal drawer notifications.
            ModernReflect.callMethod(list, "invalidateCategoryDataFingerprint")
            ModernReflect.setObjectField(list, "isNeedAnimation", false)
            modeScope.withDrawer { ModernReflect.callMethod(list, "onAppsUpdated") }
        }
        HookLog.d("LauncherCategoryPage", "Category content: apps=${installed.size}, groups=${items.size}")
    }

    fun applyLayout() {
        if (!::apps.isInitialized || disposed || layingOut) return
        layingOut = true
        try {
            applyFullLayout()
            val insets = ViewCompat.getRootWindowInsets(apps)
            lastWidth = apps.width
            lastHeight = apps.height
            lastStatus = insets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: -1
            lastNavigation = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            lastIme = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            layoutDirty = false
        } finally { layingOut = false }
    }

    fun prepareHorizontalEntry() {
        applyLayout()
        // Bring the palette in with search instead of waiting for the native vertical drawer to finish.
        modeScope.withDrawer { ModernReflect.callMethod(controller, "initColorFilter", 0f) }
    }

    private fun clampVerticalTransforms() {
        for (parent in verticalParents) {
            if (parent.translationY != 0f) parent.translationY = 0f
            if (parent.scaleX != 1f) parent.scaleX = 1f
            if (parent.scaleY != 1f) parent.scaleY = 1f
        }
        view("search_container_all_apps")?.let { if (it.translationY != 0f) it.translationY = 0f }
    }

    private fun applyFullLayout() {
        // Remove the normal drawer tab space; start the standalone page below the status bar.
        resetVerticalPadding(apps)
        apps.clipChildren = true
        for (parent in verticalParents) {
                resetVerticalPadding(parent)
                if (active) {
                    // Keep standalone icon targets independent of native vertical drawer offsets and scaling.
                    parent.translationY = 0f
                    parent.scaleX = 1f
                    parent.scaleY = 1f
                }
                val params = parent.layoutParams as? ViewGroup.MarginLayoutParams
                if (params != null && (params.topMargin != 0 || params.bottomMargin != 0)) {
                    params.topMargin = 0
                    params.bottomMargin = 0
                    parent.layoutParams = params
                }
        }
        view("all_apps_bg_layer")?.let { if (it.background != null) it.background = null }
        for (name in listOf("drawer_tab_view", "category_tab_header", "category_tab", "all_apps_menu", "all_apps_header")) {
            view(name)?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        }
        val search = view("search_container_all_apps") ?: return
        val params = search.layoutParams as? RelativeLayout.LayoutParams ?: return
        // In landscape the open search bar keeps its portrait width.
        val parentWidth = if (landscape) minOf(apps.width, apps.height) else apps.width
        val rowWidth = LauncherCategoryPageRules.searchRowWidth(parentWidth, dimension("category_folder_padding_start"))
        if (rowWidth > 0 && params.width != rowWidth) {
            params.width = rowWidth
            params.removeRule(RelativeLayout.ALIGN_PARENT_START)
            params.removeRule(RelativeLayout.ALIGN_PARENT_END)
            params.removeRule(RelativeLayout.ALIGN_PARENT_LEFT)
            params.removeRule(RelativeLayout.ALIGN_PARENT_RIGHT)
            params.addRule(RelativeLayout.CENTER_HORIZONTAL)
            params.leftMargin = 0
            params.rightMargin = 0
            params.marginStart = 0
            params.marginEnd = 0
            search.layoutParams = params
            ModernReflect.callMethod(search, "resetColorFilter", false)
        }
        val insets = ViewCompat.getRootWindowInsets(apps)
        val status = insets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: (ModernReflect.getObjectField(apps, "mInsets") as Rect).top
        val navigation = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        val ime = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        val rootTop = windowTop(apps)
        val rowHeight = maxOf(
            dimension("all_apps_search_content_height"),
            view("drawer_search_container_bg")?.measuredHeight ?: 0,
            view("color_filter_container_view")?.measuredHeight ?: 0,
        )
        val density = apps.resources.displayMetrics.density
        // The row has 6 dp of air above the bar, and landscape has no height to spare: start the bar near the top edge.
        val safeTop = if (landscape) LauncherLandscapeLayout.safeTop(apps) - (14 * density).toInt() else status
        val layout = LauncherCategoryPageRules.layout(safeTop, rootTop, rowHeight, navigation, ime, apps.resources.displayMetrics.density)
        contentTop = layout.contentTop
        statusTop = (status - rootTop).coerceAtLeast(0)
        topBlur?.let { blur ->
            val blurParams = blur.layoutParams as RelativeLayout.LayoutParams
            if (blurParams.height != contentTop) {
                blurParams.height = contentTop
                blur.layoutParams = blurParams
            }
            blur.updateFade(statusTop)
        }
        val rowTop = (layout.searchTop - (windowTop(search.parent as View) - rootTop)).coerceAtLeast(0)
        if (params.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) != 0 ||
            params.getRule(RelativeLayout.ALIGN_PARENT_TOP) == 0 || params.topMargin != rowTop || params.bottomMargin != 0
        ) {
            params.removeRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
            params.addRule(RelativeLayout.ALIGN_PARENT_TOP)
            params.topMargin = rowTop
            params.bottomMargin = 0
            search.layoutParams = params
        }
        if (search.paddingBottom != 0) search.setPadding(search.paddingLeft, search.paddingTop, search.paddingRight, 0)
        if (search.translationY != 0f) search.translationY = 0f
        for (name in listOf("all_apps_tabs_view_pager", "all_apps_search", "all_apps_color_filter_paged_view")) {
            val container = view(name) ?: continue
            if (container is ViewGroup) {
                resetVerticalPadding(container)
                container.clipChildren = true
                container.clipToPadding = true
            }
            val containerParams = container.layoutParams as? RelativeLayout.LayoutParams ?: continue
            // Use a full-screen viewport so content can scroll behind search without a hard clip below it.
            val top = 0
            // Draw into the gesture area and use list padding for the bottom safe inset.
            val bottom = LauncherCategoryPageRules.listImeInset(name == "all_apps_search", ime)
            if (containerParams.topMargin != top || containerParams.bottomMargin != bottom ||
                containerParams.getRule(RelativeLayout.BELOW) != 0
            ) {
                containerParams.removeRule(RelativeLayout.BELOW)
                containerParams.topMargin = top
                containerParams.bottomMargin = bottom
                container.layoutParams = containerParams
            }
        }
        // Remove list padding reserved for the old tabs and bottom search bar.
        val recyclers = listOfNotNull(
            ModernReflect.callMethod(apps, "getCategoryRecyclerView"),
            ModernReflect.callMethod(apps, "getMainRecyclerView"),
            view("apps_list_view_search"), view("apps_list_view_search_animate"),
        )
        val category = ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup
        if (landscape && category != null) layoutLandscapeCards(category)
        for (recycler in recyclers) {
            val view = recycler as? ViewGroup ?: continue
            if (landscape && view === category) continue
            val isSearch = view.id == resourceId("apps_list_view_search") || view.id == resourceId("apps_list_view_search_animate")
            val bottomPadding = if (isSearch) layout.bottomInset - ime.coerceAtLeast(0)
                else navigation.coerceAtLeast(0) + (8 * apps.resources.displayMetrics.density).toInt()
            val topPadding = LauncherCategoryPageRules.contentPadding(layout.contentTop, layoutTop(view))
            if (view.paddingTop != topPadding || view.paddingBottom != bottomPadding) {
                val owner = list?.takeIf { it.owns(view) }
                // New padding lays the list out again; while it scrolls, keep the old one and measure again afterwards.
                if (owner?.defer("padding") { if (!disposed) applyLayout() } != true) {
                    val before = view.paddingTop
                    view.setPadding(view.paddingLeft, topPadding, view.paddingRight, bottomPadding)
                    owner?.logPadding("page layout", before, topPadding)
                }
            }
            view.clipChildren = true
            view.clipToPadding = false
        }
        val colors = view("all_apps_color_filter_paged_view") as? ViewGroup ?: return
        for (index in 0 until colors.childCount) {
            val page = colors.getChildAt(index) as? ViewGroup ?: continue
            val recycler = page.findViewById<ViewGroup>(resourceId("apps_list_view_color_filter")) ?: continue
            val title = page.findViewById<View>(resourceId("title_color_filter")) ?: continue
            val titleParams = title.layoutParams as? FrameLayout.LayoutParams ?: continue
            val titleHeight = titleParams.height.takeIf { it > 0 } ?: title.measuredHeight
            val pageTop = layoutTop(page)
            val colorLayout = LauncherCategoryPageRules.colorLayout(layout.contentTop, titleHeight, apps.resources.displayMetrics.density)
            val titleTop = LauncherCategoryPageRules.contentPadding(colorLayout.titleTop, pageTop)
            if (titleParams.gravity != (Gravity.TOP or Gravity.START) || titleParams.topMargin != titleTop || titleParams.bottomMargin != 0) {
                titleParams.gravity = Gravity.TOP or Gravity.START
                titleParams.topMargin = titleTop
                titleParams.bottomMargin = 0
                title.layoutParams = titleParams
            }
            val listParams = recycler.layoutParams as? FrameLayout.LayoutParams ?: continue
            if (listParams.height != ViewGroup.LayoutParams.MATCH_PARENT || listParams.gravity != Gravity.TOP ||
                listParams.topMargin != 0 || listParams.bottomMargin != 0
            ) {
                listParams.height = ViewGroup.LayoutParams.MATCH_PARENT
                listParams.gravity = Gravity.TOP
                listParams.topMargin = 0
                listParams.bottomMargin = 0
                recycler.layoutParams = listParams
            }
            val topPadding = LauncherCategoryPageRules.contentPadding(colorLayout.listTop, pageTop)
            val bottomPadding = navigation.coerceAtLeast(0) + (8 * apps.resources.displayMetrics.density).toInt()
            if (recycler.paddingTop != topPadding || recycler.paddingBottom != bottomPadding) {
                recycler.setPadding(recycler.paddingLeft, topPadding, recycler.paddingRight, bottomPadding)
            }
            recycler.clipToPadding = false
            recycler.clipChildren = true
            // Keep the native color-switch spring and align its pivot with the top palette.
            val pivot = layout.searchTop + rowHeight / 2f - pageTop
            ModernReflect.setObjectField(colors, "serachContainerCenterHeight", page.height - pivot)
            page.pivotY = pivot
        }
    }

    // ── Landscape ──

    private fun layoutLandscapeCards(recycler: ViewGroup) {
        if (apps.width <= 0 || apps.height <= 0) return
        val next = LauncherCategoryPageRules.landscapeCards(
            minOf(apps.width, apps.height), recycler.height.takeIf { it > 0 } ?: apps.height,
            (LauncherLandscapeLayout.safeTop(apps) - windowTop(recycler)).coerceAtLeast(0),
            dimension("category_page_padding_start"), dimension("category_folder_padding_start"),
        )
        if (recycler.paddingLeft != next.left || recycler.paddingRight != next.right || recycler.paddingTop != 0 || recycler.paddingBottom != 0) {
            recycler.setPadding(next.left, 0, next.right, 0)
        }
        recycler.clipToPadding = false
        recycler.clipChildren = false
        val manager = ModernReflect.callMethod(recycler, "getLayoutManager") ?: return
        // 0 = HORIZONTAL
        if (ModernReflect.callMethod(manager, "getOrientation") != 0) ModernReflect.callMethod(manager, "setOrientation", 0)
        if (cards == next) return
        cards = next
        pinStart = 8
        // Cards bound before the list had its size used estimated gaps.
        for (index in 0 until recycler.childCount) bindLandscapeCard(recycler.getChildAt(index))
        HookLog.i("LauncherCategoryPage", "Landscape library: $next, page=${apps.width}x${apps.height}")
        recycler.requestLayout()
    }

    fun ownsLayoutManager(manager: Any?): Boolean = landscape && ::apps.isInitialized && cards != null &&
        manager === ModernReflect.callMethod(ModernReflect.callMethod(apps, "getCategoryRecyclerView"), "getLayoutManager")

    /** Top of a card in the sideways list, or null for the empty header and footer. */
    fun landscapeCardTop(card: View, top: Int): Int? {
        val cards = cards ?: return null
        if (!isCard(card)) return null
        val height = card.measuredHeight
        if (height > 0 && (cardHeight == 0 || height < cardHeight)) cardHeight = height
        return LauncherCategoryPageRules.landscapeCardTop(cards, if (top > 0) 1 else 0)
    }

    private fun isCard(view: View) = view.javaClass.name == "com.android.launcher3.allapps.OplusCategoryLayout"

    /** Give a bound row the width it had in portrait instead of the full page. */
    fun bindLandscapeCard(view: View) {
        val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val short = minOf(activity.window.decorView.width, activity.window.decorView.height).takeIf { it > 0 } ?: return
        val sizes = cards ?: LauncherCategoryPageRules.landscapeCards(short, short, LauncherLandscapeLayout.safeTop(apps),
            dimension("category_page_padding_start"), dimension("category_folder_padding_start"))
        // Header and footer only reserve vertical space in portrait.
        val width = if (isCard(view)) sizes.cardWidth else 1
        val gap = if (isCard(view)) sizes.columnGap else 0
        if (isCard(view) && view.paddingTop != 0) view.setPadding(view.paddingLeft, 0, view.paddingRight, view.paddingBottom)
        if (params.width == width && params.rightMargin == gap) return
        params.width = width
        params.rightMargin = gap
        view.layoutParams = params
    }

    /**
     * Where the icon of a closing app lands. Native code leaves out every scale, because the page may still be zooming,
     * but the scale of a landscape card stays: without it the icon landed too big and beside its place, then jumped.
     */
    fun fitLanding(view: View, target: RectF, icon: Rect) {
        val cards = cards ?: return
        if (!landscape || target.isEmpty || icon.isEmpty) return
        val scale = LauncherCategoryPageRules.landscapeCardScale(cards, cardHeight)
        if (scale == 1f) return
        var x = target.left - icon.left
        var y = target.top - icon.top
        var card = view
        while (!isCard(card)) {
            val parent = card.parent as? View ?: return
            if (parent === apps) return
            x -= card.left - parent.scrollX
            y -= card.top - parent.scrollY
            card = parent
        }
        val pivotX = x + card.width / 2f
        val before = target.toShortString()
        target.set(LauncherCategoryPageRules.scaledEdge(target.left, pivotX, scale),
            LauncherCategoryPageRules.scaledEdge(target.top, y, scale),
            LauncherCategoryPageRules.scaledEdge(target.right, pivotX, scale),
            LauncherCategoryPageRules.scaledEdge(target.bottom, y, scale))
        HookLog.i("LauncherCategoryPage", "App icon lands at card size: scale=$scale, $before -> ${target.toShortString()}")
    }

    private fun scaleLandscapeCards() {
        val cards = cards ?: return
        val scale = LauncherCategoryPageRules.landscapeCardScale(cards, cardHeight)
        if (scale == 1f) return
        val recycler = ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup ?: return
        for (index in 0 until recycler.childCount) {
            val card = recycler.getChildAt(index)
            // Any other value belongs to a running native animation.
            if (!isCard(card) || card.scaleX != 1f || card.scaleY != 1f) continue
            card.pivotX = card.width / 2f
            card.pivotY = 0f
            card.scaleX = scale
            card.scaleY = scale
        }
    }

    /**
     * The list was first laid out with the portrait padding, and RecyclerView keeps the first card where it was when the
     * padding grows: the cards then start under the round button. Hold the list at its start until it is first dragged.
     */
    private fun pinLandscapeStart(recycler: ViewGroup) {
        if (pinStart <= 0 || recycler.childCount == 0) return
        if (ModernReflect.callMethod(recycler, "getScrollState") != 0) {
            pinStart = 0
            return
        }
        if (!recycler.canScrollHorizontally(-1)) return
        pinStart--
        HookLog.i("LauncherCategoryPage", "Landscape library: moved to its start, first=${recycler.getChildAt(0).left}, padding=${recycler.paddingLeft}")
        ModernReflect.callMethod(recycler, "scrollToPosition", 0)
    }

    /** How far the list has moved from its start, as far as it matters for the button (then the button is off screen). */
    private fun landscapeScroll(): Int {
        val recycler = ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup ?: return 0
        if (recycler.childCount == 0 || !recycler.canScrollHorizontally(-1)) return 0
        val first = (0 until recycler.childCount).map(recycler::getChildAt)
            .firstOrNull { ModernReflect.callMethod(recycler, "getChildAdapterPosition", it) == 0 } ?: return recycler.paddingLeft
        return (recycler.paddingLeft - first.left).coerceIn(0, recycler.paddingLeft)
    }

    /** Only the round button stays (top left); the search bar appears centred while searching. */
    private fun syncLandscapeSearch() {
        val row = view("search_container_all_apps") ?: return
        val bar = view("drawer_search_container_bg") ?: return
        val button = view("color_filter_container_view") ?: return
        if (row.width <= 0) return
        val hasButton = ModernReflect.callMethod(button, "getColorFilterEnabled") == true
        val searching = !hasButton || ModernReflect.callMethod(apps, "hasEnterSearchMode") == true
        if (searching != searchOpen) {
            val opened = searchOpen == false && searching
            searchOpen = searching
            row.animate().cancel()
            row.alpha = if (opened) 0f else 1f
            if (opened) row.animate().alpha(1f).setDuration(200).start()
            HookLog.i("LauncherCategoryPage", "Landscape search open=$searching, button=$hasButton")
        }
        val size = ModernReflect.callMethod(button, "getMainBtnWidth") as Int
        val rest = (cards?.buttonLeft ?: return) - (row.left + button.right - button.paddingRight - size)
        // The button belongs to the strip before the first card and moves away with it, so it never covers a card.
        val rowX = if (searching) 0f else (rest - landscapeScroll()).toFloat()
        val barX = if (searching) 0f else -2f * row.width
        if (row.translationX != rowX) row.translationX = rowX
        if (bar.translationX != barX) bar.translationX = barX
        if (hasButton && searching && button.visibility == View.VISIBLE) {
            button.visibility = View.INVISIBLE
            buttonHidden = true
        } else if (!searching && buttonHidden) {
            if (button.visibility == View.INVISIBLE) button.visibility = View.VISIBLE
            buttonHidden = false
        }
        val blur = if (searching) View.VISIBLE else View.INVISIBLE
        topBlur?.let { if (it.visibility != blur) it.visibility = blur }
    }

    /** Launcher 17.6.5 computes these widths from the whole screen; the landscape row is narrower. */
    fun fixLandscapeSearchWidths(row: View) {
        if (!landscape) return
        val width = row.layoutParams?.width?.takeIf { it > 0 } ?: return
        val button = view("color_filter_container_view") ?: return
        if (ModernReflect.callMethod(button, "getColorFilterEnabled") != true) {
            ModernReflect.callMethod(row, "setSearchViewWidth", width)
            return
        }
        val size = ModernReflect.callMethod(button, "getColorFilterHeight") as Int
        val gap = ModernReflect.callMethod(button, "getColorFilterSearchBoxGapWidth") as Int
        val margin = ModernReflect.getObjectField(row, "mCurColorFilterMarginHorizontal") as Float
        val palette = width - 2 * margin
        ModernReflect.setObjectField(row, "mCurColorFilterTotalWidth", palette)
        ModernReflect.callMethod(button, "setColorFilterTotalWidthAndInvalidate", palette)
        ModernReflect.setObjectField(row, "mSearchBoxOrginalWidthInColorMode", width)
        ModernReflect.setObjectField(row, "mSearchBoxExpandedWidthInColorMode", (width - size - gap).coerceAtLeast(0))
        ModernReflect.setObjectField(row, "mSearchBoxCollapsedWidthInColorMode", (width - palette.toInt() - gap).coerceAtLeast(0))
        ModernReflect.callMethod(row, "resetSearchBoxToExpandState", true)
    }

    fun openLandscapeSearch() {
        val row = view("search_container_all_apps") ?: return
        val bar = ModernReflect.getObjectField(row, "mSearchViewAnimate")
        val input = bar?.let { ModernReflect.callMethod(it, "getSearchEditText") } as? android.widget.EditText
        // Keep the page visible: no full-screen keyboard editor in landscape.
        input?.let {
            it.imeOptions = it.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
        }
        ModernReflect.callMethod(row, "onSearchBarClick")
    }

    fun syncSearchBackground(searchBar: View, bounds: Rect) {
        if (!::apps.isInitialized || disposed || bounds.isEmpty || searchBackgroundBounds == bounds) return
        val background = view("drawer_search_container_bg") ?: return
        // COUI width changes do not update background bounds; update the native blur clipping too.
        searchBackgroundBounds.set(bounds)
        (ModernReflect.getObjectField(searchBar, "mBackgroundRect") as Rect).set(bounds)
        // Launcher 17.6.3 moved the background view first: setSearchbgBounds(View, int, int, int, int).
        runCatching { ModernReflect.callMethod(apps, "setSearchbgBounds", background, bounds.left, bounds.top, bounds.right, bounds.bottom) }
            .recoverCatching { ModernReflect.callMethod(apps, "setSearchbgBounds", bounds.left, bounds.top, bounds.right, bounds.bottom, background) }
            .getOrThrow()
        background.invalidateOutline()
    }

    fun prepareIconReturn(folder: ViewGroup? = null) {
        applyLayout()
        if (!active) return
        // Finish layout before return animations query targets; retain expanded folders' own viewports.
        for (root in listOfNotNull(apps, folder)) {
            if (!root.isAttachedToWindow || !root.isLayoutRequested || root.width <= 0 || root.height <= 0) continue
            root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
            root.layout(root.left, root.top, root.right, root.bottom)
        }
    }

    fun fadeBounds(view: View): LauncherCategoryPageRules.Fade =
        // Sideways cards never pass under the status bar.
        if (landscape && view === ModernReflect.callMethod(apps, "getCategoryRecyclerView")) LauncherCategoryPageRules.Fade(0, 0)
        else LauncherCategoryPageRules.topFade(statusTop, contentTop, layoutTop(view), view.height)

    fun ownsStore(value: Any?): Boolean = ::store.isInitialized && store === value

    private fun categoryOrder(): List<String> = savedOrder ?: runCatching {
        val values = JSONArray(orderPrefs.getString("folder_order", "[]"))
        List(values.length()) { values.getString(it) }
    }.getOrDefault(emptyList()).also { savedOrder = it }

    fun saveCategoryOrder(items: List<*>) {
        savedOrder = items.filterNotNull().filter { ModernReflect.getObjectField(it, "viewType") == 1 }
            .map { ModernReflect.getObjectField(it, "enumType") as String }
        orderChanged = true
    }

    fun commitCategoryOrder() {
        if (!orderChanged) return
        orderPrefs.edit().putString("folder_order", JSONArray(categoryOrder()).toString()).apply()
        orderChanged = false
    }

    @Suppress("UNCHECKED_CAST")
    fun restoreCategoryOrder(value: Any?) {
        val order = categoryOrder()
        if (order.isEmpty()) return
        val items = value as? MutableList<Any> ?: return
        val slots = items.indices.filter { ModernReflect.getObjectField(items[it], "viewType") == 1 }
        val folders = slots.map { items[it] }
        val aliases = folders.map { ModernReflect.getObjectField(it, "enumType") as String }
        val sorted = LauncherCategoryPageRules.categoryOrder(aliases, order)
        val byAlias = aliases.zip(folders).toMap()
        if (sorted.size != slots.size) return
        for (index in slots.indices) {
            val folder = byAlias.getValue(sorted[index])
            ModernReflect.setObjectField(folder, "categoryFolderOrder", index + 1)
            items[slots[index]] = folder
        }
    }

    private fun resetVerticalPadding(view: View) {
        if (view.paddingTop != 0 || view.paddingBottom != 0) view.setPadding(view.paddingLeft, 0, view.paddingRight, 0)
    }

    /** Resting place: app return animations scale the whole page, and the layout must not follow them. */
    private fun windowTop(view: View): Int {
        var current: View? = view
        var top = 0
        while (current != null) {
            val parent = current.parent as? View
            top += current.top - (parent?.scrollY ?: 0)
            current = parent
        }
        return top
    }

    private fun layoutTop(view: View): Int {
        var current = view
        var top = 0
        while (current !== apps) {
            top += current.top
            current = current.parent as? View ?: break
        }
        return top
    }

    fun dispose() {
        if (disposed) return
        commitCategoryOrder()
        deactivate()
        disposed = true
        list?.clear()
        stopLanding()
        if (::apps.isInitialized) {
            if (apps.viewTreeObserver.isAlive) {
                apps.viewTreeObserver.removeOnPreDrawListener(layoutListener)
                apps.viewTreeObserver.removeOnGlobalLayoutListener(globalLayoutListener)
            }
            // Use this page during both attachment and removal to preserve the normal drawer search listener.
            ModernReflect.setObjectField(activity, "mAppsView", apps)
            ModernReflect.setObjectField(activity, "mAllAppsController", if (::controller.isInitialized) controller else drawerController)
            try { (apps.parent as? ViewGroup)?.removeView(apps) }
            finally {
                ModernReflect.setObjectField(activity, "mAppsView", drawer)
                ModernReflect.setObjectField(activity, "mAllAppsController", drawerController)
            }
            runCatching { ModernReflect.callMethod(activity, "removeOnDeviceProfileChangeListener", apps) }
        }
        panelListeners.forEach { listeners().remove(it) }
        if (::controller.isInitialized) runCatching { ModernReflect.callMethod(activity, "removeOnDeviceProfileChangeListener", controller) }
        if (::store.isInitialized) unregisterStore(store)
    }

    private fun view(name: String): View? {
        val id = resourceId(name)
        return if (id == 0) null else apps.findViewById(id)
    }

    private fun resourceId(name: String): Int =
        resourceIds.getOrPut(name) { apps.resources.getIdentifier(name, "id", "com.android.launcher") }

    private fun dimension(name: String): Int = dimensions.getOrPut(name) {
        val id = apps.resources.getIdentifier(name, "dimen", "com.android.launcher")
        if (id == 0) 0 else apps.resources.getDimensionPixelSize(id)
    }

    @Suppress("UNCHECKED_CAST")
    private fun listeners(): MutableList<Any> = ModernReflect.getObjectField(manager, "mListeners") as MutableList<Any>

    private fun ownsView(listener: Any, root: View): Boolean = listener.javaClass.declaredFields.any { field ->
        if (Modifier.isStatic(field.modifiers) || !View::class.java.isAssignableFrom(field.type)) false
        else runCatching {
            field.isAccessible = true
            var view = field.get(listener) as? View
            while (view != null && view !== root) view = view.parent as? View
            view === root
        }.getOrDefault(false)
    }
}
