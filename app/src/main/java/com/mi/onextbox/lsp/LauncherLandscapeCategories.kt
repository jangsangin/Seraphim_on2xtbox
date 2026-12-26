package com.mi.onextbox.lsp

import android.view.View
import android.view.ViewGroup
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * 가로모드 순정 앱 보관함의 카테고리 탭 (런처 17.6.5 기준).
 * - 카테고리 폴더는 세로처럼 아이콘 4개(2×2)에 맞는 크기. 한 줄에 몇 개인지는 그 크기로 정해짐 (리노 폰은 4개).
 * - 추천 앱은 한 줄에 8개.
 * - 탭과 목록 전체를 위로 올려, 탭 위 간격을 검색창 아래 간격과 같게 함 (모두 탭도 같이).
 * iOS 스타일 앱 보관함도 같은 클래스를 쓰므로, 그 페이지의 목록은 건드리지 않음.
 */
internal object LauncherLandscapeCategories {
    private const val TAG = "ONextBox-Launcher"
    private const val ALLAPPS = "com.android.launcher3.allapps."
    const val SUGGESTIONS = 8
    /** 순정이 세로에서 보여 주는 추천 앱 수. */
    const val PORTRAIT_SUGGESTIONS = 4
    /** 목록 항목 종류: 카테고리 폴더, 추천. */
    private const val FOLDER = 1
    private const val PREDICTION = 32

    private fun landscape() = LauncherLandscapeLayout.launcherLandscape()

    /** 순정 열 수 (세로로 돌아갔을 때 되돌릴 값). */
    private val spans = WeakHashMap<Any, Int>()
    /** 좌우 여백을 준 카드와 그 여백. */
    private val fitted: MutableMap<View, Int> = Collections.synchronizedMap(WeakHashMap())
    private val watched = WeakHashMap<View, Boolean>()
    /** 여백을 계산할 때의 목록 너비. */
    private var fittedWidth = 0
    private var list = WeakReference<ViewGroup>(null)
    /** 열 수를 마지막으로 맞춘 화면 방향. */
    private var synced: Boolean? = null

    fun install(loader: ClassLoader) {
        var count = 0
        fun hook(name: String, method: String, before: ((HookCall) -> Unit)? = null, after: ((HookCall) -> Unit)? = null) {
            val type = ModernReflect.findClassIfExists(ALLAPPS + name, loader)
            val handles = type?.let { ModernHookBridge.hookAllMethods(it, method, HookInterceptor(before, after)) }.orEmpty()
            if (handles.isEmpty()) HookLog.w(TAG, "Landscape categories: $name.$method not found")
            count += handles.size
        }
        // 한 줄에 폴더 4개. 회전하면 순정이 이 함수로 열 수를 다시 정함.
        hook("OplusAllAppsGridAdapter", "setAppsPerRow", after = { call -> widen(call.thisObject) })
        hook("AllAppsGridAdapter\$GridSpanSizer", "getSpanSize", after = { call -> fullWidthSuggestion(call) })
        hook("OplusAllAppsGridAdapter", "onBindViewHolder",
            before = { call -> cardOf(call)?.let(::release) }, after = { call -> fitBound(call) })
        // 추천 8개. 폴더(2×2)의 값은 그대로 둠.
        hook("OplusCategoryIconContainer", "getColumn", after = { call -> eightSuggestions(call) })
        hook("OplusCategoryIconContainer", "getMaxChildCount", after = { call -> eightSuggestions(call) })
        hook("OplusCategoryIconContainer", "bind", before = { call -> bindSuggestions(call) })
        // 회전할 때 목록을 다시 만들지 않으므로 항상 8개를 담아 두고, 세로에서는 앞의 4개만 넘김.
        hook("LauncherAlphabeticalAppsList", "getCategoryPredictedAppsCount", after = { call ->
            if (LauncherLandscapeLayout.enabled()) call.result = SUGGESTIONS
        })
        HookLog.i(TAG, "Landscape categories: hooks ok ($count)")
    }

    /** 세로에서는 짧은 변에 폴더가 2개이므로, 그 크기 그대로 긴 변에 들어가는 개수. */
    fun columns(shortSide: Int, longSide: Int, padding: Int): Int {
        val card = (shortSide - padding) / 2
        return if (card <= 0) 2 else ((longSide - padding) / card).coerceAtLeast(2)
    }

    /** 폴더 한 칸의 좌우 여백: 폴더를 늘리지 않고 칸 가운데에 둠. */
    fun cardMargin(listWidth: Int, padding: Int, cardWidth: Int, columns: Int): Int =
        if (listWidth <= padding || cardWidth <= 0) 0 else (((listWidth - padding) / columns - cardWidth) / 2).coerceAtLeast(0)

    // ── 열 수 ──

    /** 순정 앱 보관함의 카테고리 목록인지. */
    private fun ownsAdapter(adapter: Any): Boolean {
        val apps = ModernReflect.getObjectField(adapter, "mApps") ?: return false
        return ModernReflect.getObjectField(apps, "mIsCategoryPage") == true &&
            !LauncherCategoryPageHooker.isLibraryStore(ModernReflect.getObjectField(apps, "mAllAppsStore"))
    }

    private fun widen(adapter: Any?) {
        if (adapter == null || !landscape()) return
        runCatching {
            if (ownsAdapter(adapter)) setColumns(requireNotNull(ModernReflect.getObjectField(adapter, "mGridLayoutMgr")), true)
        }.onFailure { HookLog.w(TAG, "Landscape categories: columns unavailable", it) }
    }

    private fun landscapeColumns(): Int {
        val launcher = LauncherLandscapeLayout.launcher() ?: return 2
        val window = launcher.window.decorView
        val metrics = launcher.resources.displayMetrics
        val width = window.width.takeIf { it > 0 } ?: metrics.widthPixels
        val height = window.height.takeIf { it > 0 } ?: metrics.heightPixels
        val id = launcher.resources.getIdentifier("category_page_padding_start", "dimen", launcher.packageName)
        val padding = if (id != 0) launcher.resources.getDimensionPixelSize(id) * 2 else 0
        return columns(minOf(width, height), maxOf(width, height), padding)
    }

    /** 바뀌었으면 true. */
    private fun setColumns(manager: Any, landscape: Boolean): Boolean {
        val current = ModernReflect.callMethod(manager, "getSpanCount") as Int
        val wanted = if (landscape) landscapeColumns() else spans.remove(manager) ?: return false
        if (current == wanted) return false
        if (landscape) spans.putIfAbsent(manager, current)
        ModernReflect.callMethod(manager, "setSpanCount", wanted)
        LauncherLandscapeLayout.logOnce("categorySpan:$current:$wanted", "Landscape categories: columns $current -> $wanted")
        return true
    }

    private fun fullWidthSuggestion(call: HookCall) {
        if (!landscape()) return
        runCatching {
            val adapter = ModernReflect.getObjectField(call.thisObject ?: return, "this\$0") ?: return
            if (ModernReflect.callMethod(adapter, "getItemViewType", call.args[0]) != PREDICTION || !ownsAdapter(adapter)) return
            val manager = ModernReflect.getObjectField(adapter, "mGridLayoutMgr") ?: return
            call.result = ModernReflect.callMethod(manager, "getSpanCount") as Int
        }.onFailure { HookLog.w(TAG, "Landscape categories: suggestion span unavailable", it) }
    }

    // ── 추천 ──

    private fun isSuggestion(view: Any) = runCatching { ModernReflect.getIntField(view, "mDisplay") == 0 }.getOrDefault(false)

    private fun eightSuggestions(call: HookCall) {
        val view = call.thisObject ?: return
        if (landscape() && isSuggestion(view)) call.result = SUGGESTIONS
    }

    private fun bindSuggestions(call: HookCall) {
        val view = call.thisObject as? ViewGroup ?: return
        if (!isSuggestion(view)) return
        runCatching {
            val max = ModernReflect.callMethod(view, "getMaxChildCount") as Int
            // 순정은 내용이 같으면 다시 그리지 않으므로, 아이콘 수가 달라졌으면 이전 내용을 잊게 함.
            if (view.childCount != max) ModernReflect.setObjectField(view, "mOldItem", null)
            val item = call[1] ?: return
            val apps = ModernReflect.getObjectField(item, "itemInfoList") as? ArrayList<*> ?: return
            if (landscape()) {
                LauncherLandscapeLayout.logOnce("categorySuggestions:${apps.size}:$max",
                    "Landscape categories: suggestions ${apps.size}, shown up to $max")
            } else if (max == PORTRAIT_SUGGESTIONS && apps.size > max) {
                // 원본은 목록이 계속 쓰므로 사본을 넘김.
                val short = ModernReflect.newInstance(item.javaClass, ModernReflect.getIntField(item, "viewType"),
                    ModernReflect.getObjectField(item, "enumType"))
                ModernReflect.setIntField(short, "categoryFolderOrder", ModernReflect.getIntField(item, "categoryFolderOrder"))
                ModernReflect.setObjectField(short, "itemInfoList", ArrayList(apps.take(max)))
                call[1] = short
            }
        }.onFailure { HookLog.w(TAG, "Landscape categories: suggestions left as is", it) }
    }

    // ── 폴더 너비 ──

    private fun cardOf(call: HookCall): View? =
        call.argOrNull(0)?.let { runCatching { ModernReflect.getObjectField(it, "itemView") as? View }.getOrNull() }

    private fun release(card: View) {
        if (fitted.remove(card) != null) setMargins(card, 0)
    }

    private fun setMargins(card: View, margin: Int) {
        val params = card.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        if (params.leftMargin == margin && params.rightMargin == margin) return
        params.leftMargin = margin
        params.rightMargin = margin
        card.layoutParams = params
    }

    /** 폴더와 추천에 같은 여백을 주어 양 끝을 맞춤. 추천은 한 줄을 모두 쓰므로 그만큼 넓음. */
    private fun fitBound(call: HookCall) {
        if (!landscape()) return
        val card = cardOf(call) ?: return
        runCatching {
            val type = ModernReflect.callMethod(call[0], "getItemViewType")
            if (type != FOLDER && type != PREDICTION) return
            val adapter = call.thisObject ?: return
            if (!ownsAdapter(adapter)) return
            val manager = ModernReflect.getObjectField(adapter, "mGridLayoutMgr") ?: return
            val width = ModernReflect.callMethod(manager, "getWidth") as Int
            val padding = ModernReflect.callMethod(manager, "getPaddingLeft") as Int +
                ModernReflect.callMethod(manager, "getPaddingRight") as Int
            fit(card, width, padding, ModernReflect.callMethod(manager, "getSpanCount") as Int)
        }.onFailure { HookLog.w(TAG, "Landscape categories: card left as is", it) }
    }

    private fun fit(card: View, listWidth: Int, listPadding: Int, columns: Int) {
        val icons = card.findViewById<View>(card.resources.getIdentifier("category", "id", card.context.packageName)) ?: return
        val id = card.resources.getIdentifier("category_folder_padding_start", "dimen", card.context.packageName)
        val inset = if (id != 0) card.resources.getDimensionPixelSize(id) else 0
        val cardWidth = ModernReflect.getIntField(icons, "mIconWidth") * 2 + icons.paddingLeft + icons.paddingRight + inset
        val margin = cardMargin(listWidth, listPadding, cardWidth, columns)
        fittedWidth = listWidth
        fitted[card] = margin
        setMargins(card, margin)
        LauncherLandscapeLayout.logOnce("categoryCard:$listWidth:$listPadding:$cardWidth",
            "Landscape categories: list $listWidth padding $listPadding, columns $columns, card $cardWidth, side margin $margin")
    }

    /** iOS 스타일 앱 보관함이 함께 쓰는 카드를 되돌리면서 여백을 지웠을 때 다시 줌. */
    fun refit(card: View) {
        fitted[card]?.let { setMargins(card, it) }
    }

    // ── 회전 ──

    /** 이미 만들어진 목록은 회전해도 열 수를 다시 묻지 않을 수 있으므로, 그리기 전에 확인해서 맞춤. */
    fun watch(dragLayer: ViewGroup) {
        if (watched.put(dragLayer, true) != null) return
        synced = null
        var failed = false
        dragLayer.viewTreeObserver.addOnPreDrawListener {
            if (!failed) runCatching { sync() }.onFailure {
                failed = true
                HookLog.w(TAG, "Landscape categories: list check stopped", it)
            }
            true
        }
    }

    /** 탭 위 간격이 검색창 아래 간격과 같아지도록 올릴 거리. */
    fun raiseBy(tabTop: Int, tabRow: Int, tab: Int, searchBottom: Int, searchInset: Int): Int =
        (tabTop + (tabRow - tab) / 2 - searchBottom - searchInset).coerceAtLeast(0)

    /**
     * 탭과 두 목록을 함께 담은 all_apps_content 의 위 여백만 음수로 줌. 아래 끝은 그대로라 목록이 그만큼 길어지고,
     * 검색창은 이 안에 없으므로 움직이지 않음.
     */
    private fun raise(apps: View, landscape: Boolean) {
        runCatching {
            val resources = apps.resources
            val owner = apps.context.packageName
            fun size(name: String) = resources.getDimensionPixelSize(resources.getIdentifier(name, "dimen", owner))
            val content = apps.findViewById<View>(resources.getIdentifier("all_apps_content", "id", owner)) ?: return
            val params = content.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            val distance = if (!landscape) 0 else raiseBy(size("all_apps_category_tab_margin_top"),
                size("all_apps_category_tab_layout_height"), size("all_apps_category_tab_min_height"),
                size("all_apps_category_search_container_padding_bottom_gesture"), size("all_apps_search_inline_padding"))
            if (params.topMargin == -distance) return
            params.topMargin = -distance
            content.layoutParams = params
            LauncherLandscapeLayout.logOnce("drawerRaise:$distance", "Landscape categories: drawer content raised by $distance")
        }.onFailure { HookLog.w(TAG, "Landscape categories: drawer content not raised", it) }
    }

    private fun sync() {
        val now = landscape()
        if (synced != now) {
            val apps = ModernReflect.callMethod(LauncherLandscapeLayout.launcher() ?: return, "getAppsView") as? View ?: return
            val recycler = ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup ?: return
            val adapter = ModernReflect.callMethod(recycler, "getAdapter") ?: return
            // iOS 스타일 앱 보관함이 열려 있으면 닫힌 뒤에 확인함.
            if (!ownsAdapter(adapter)) return
            synced = now
            raise(apps, now)
            list = WeakReference(recycler)
            val manager = ModernReflect.callMethod(recycler, "getLayoutManager") ?: return
            // 폴더 너비와 추천 수도 바뀌므로 순정이 회전할 때처럼 목록을 다시 그림.
            if (setColumns(manager, now)) ModernReflect.callMethod(recycler, "swapAdapter", adapter, true)
        }
        if (!now) return
        // 목록 크기가 정해지기 전에 만든 카드는 여백을 다시 계산함.
        val recycler = list.get() ?: return
        if (recycler.width <= 0 || recycler.width == fittedWidth || recycler.childCount == 0) return
        val columns = ModernReflect.callMethod(ModernReflect.callMethod(recycler, "getLayoutManager"), "getSpanCount") as Int
        for (index in 0 until recycler.childCount) {
            val card = recycler.getChildAt(index)
            if (fitted.containsKey(card)) fit(card, recycler.width, recycler.paddingLeft + recycler.paddingRight, columns)
        }
    }
}
