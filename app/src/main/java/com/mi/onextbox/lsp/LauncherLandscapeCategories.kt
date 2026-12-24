package com.mi.onextbox.lsp

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect
import java.util.WeakHashMap

/**
 * 가로모드 앱 보관함의 카테고리 화면 (런처 17.6.5 기준).
 * - 카테고리 카드는 속 아이콘 2×2, 한 줄에 4개.
 * - 추천은 화면 전체 폭 한 줄에 8개.
 */
internal object LauncherLandscapeCategories {
    private const val TAG = "ONextBox-Launcher"
    private const val ALLAPPS = "com.android.launcher3.allapps."
    private const val COLUMNS = 4
    private const val SUGGESTIONS = 8
    /** 옆으로 넘기는 보관함 페이지의 줄 수. */
    private const val SIDEWAYS_ROWS = 2
    /** BaseAllAppsAdapter.CategoryAdapterItem 의 추천 항목 종류. */
    private const val PREDICTION = 32
    /** OplusCategoryIconContainer.mDisplay: 1 = 카테고리 카드, 0 = 추천. */
    private const val CARD = 1

    private fun landscape() = LauncherLandscapeLayout.launcherLandscape()

    /** 세로로 돌아갔을 때 되돌릴 값. */
    private val iconWidths = WeakHashMap<View, Int>()
    private val spans = WeakHashMap<Any, Int>()
    private val watched = WeakHashMap<View, Boolean>()

    fun install(loader: ClassLoader) {
        var count = 0
        fun hook(name: String, method: String, before: ((HookCall) -> Unit)? = null, after: ((HookCall) -> Unit)? = null) {
            val type = ModernReflect.findClassIfExists(ALLAPPS + name, loader)
            val handles = type?.let { ModernHookBridge.hookAllMethods(it, method, HookInterceptor(before, after)) }.orEmpty()
            if (handles.isEmpty()) HookLog.w(TAG, "Landscape categories: $name.$method not found")
            count += handles.size
        }
        // 한 줄에 카드 4개.
        hook("TabletDrawerNewLayoutConfig", "getCategoryFolderColumn", after = { call ->
            if (landscape()) call.result = COLUMNS
        })
        // 추천은 한 줄 전체.
        hook("AllAppsGridAdapter\$GridSpanSizer", "getSpanSize", after = { call -> fullWidthSuggestion(call) })
        // 카드는 2열 4개, 추천은 8열 8개.
        hook("OplusCategoryIconContainer", "getColumn", after = { call ->
            val view = call.thisObject as? View
            if (view != null && landscape()) call.result = if (isCard(view)) 2 else SUGGESTIONS
        })
        hook("OplusCategoryIconContainer", "getMaxChildCount", after = { call ->
            val view = call.thisObject as? View
            if (view != null && landscape()) call.result = if (isCard(view)) 4 else SUGGESTIONS
        })
        // 추천 목록은 8개를 담아 둠. 세로에서는 순정이 앞의 4개만 그림.
        hook("LauncherAlphabeticalAppsList", "getCategoryPredictedAppsCount", after = { call ->
            if (LauncherLandscapeLayout.enabled()) call.result = SUGGESTIONS
        })
        hook("OplusCategoryIconContainer", "bind", before = { call -> rebindSuggestion(call) })
        hook("OplusCategoryIconContainer", "onMeasure", before = { call -> fitCard(call) })
        HookLog.i(TAG, "Landscape categories: hooks ok ($count)")
    }

    private fun isCard(view: View) = runCatching { ModernReflect.getIntField(view, "mDisplay") == CARD }.getOrDefault(true)

    private fun fullWidthSuggestion(call: HookCall) {
        runCatching {
            val adapter = ModernReflect.getObjectField(call.thisObject ?: return, "this\$0") ?: return
            if (ModernReflect.callMethod(adapter, "getItemViewType", call.args[0]) != PREDICTION) return
            val manager = ModernReflect.getObjectField(adapter, "mGridLayoutMgr") ?: return
            call.result = ModernReflect.callMethod(manager, "getSpanCount") as Int
        }.onFailure { HookLog.w(TAG, "Landscape categories: suggestion span unavailable", it) }
    }

    /** 순정은 내용이 같으면 다시 그리지 않으므로, 아이콘 칸 수가 달라졌으면 이전 내용을 잊게 함. */
    private fun rebindSuggestion(call: HookCall) {
        val view = call.thisObject as? ViewGroup ?: return
        if (isCard(view)) return
        runCatching {
            val max = ModernReflect.callMethod(view, "getMaxChildCount") as Int
            if (view.childCount != max) ModernReflect.setObjectField(view, "mOldItem", null)
        }.onFailure { HookLog.w(TAG, "Landscape categories: suggestion left as is", it) }
    }

    /**
     * 순정 카드는 속 아이콘을 왼쪽부터 놓음. 4열에서는 칸 너비가 세로와 달라지므로
     * 카드 너비를 내용에 맞추고 칸 가운데에 둠. 칸이 더 좁으면 아이콘 칸을 줄임.
     */
    private fun fitCard(call: HookCall) {
        val view = call.thisObject as? ViewGroup ?: return
        if (!isCard(view)) return
        runCatching {
            val params = view.layoutParams as? LinearLayout.LayoutParams ?: return
            if (!landscape()) {
                iconWidths.remove(view)?.let {
                    ModernReflect.setIntField(view, "mIconWidth", it)
                    params.gravity = -1
                }
                return
            }
            val stock = iconWidths.getOrPut(view) { ModernReflect.getIntField(view, "mIconWidth") }
            val id = view.resources.getIdentifier("category_folder_padding_start", "dimen", view.context.packageName)
            val inner = if (id != 0) view.resources.getDimensionPixelSize(id) else 0
            val extra = view.paddingLeft + view.paddingRight + inner
            val available = View.MeasureSpec.getSize(call.args[0] as Int)
            if (stock <= 0 || available <= extra) return
            val icon = minOf(stock, (available - extra) / 2)
            ModernReflect.setIntField(view, "mIconWidth", icon)
            params.gravity = Gravity.CENTER_HORIZONTAL
            call[0] = View.MeasureSpec.makeMeasureSpec(icon * 2 + extra, View.MeasureSpec.EXACTLY)
            LauncherLandscapeLayout.logOnce("categoryCard:$available:$icon",
                "Landscape categories: card $available -> ${icon * 2 + extra}, icon $stock -> $icon")
        }.onFailure { HookLog.w(TAG, "Landscape categories: card left as is", it) }
    }

    /** 회전해도 런처가 열 수를 다시 묻지 않을 수 있으므로, 그리기 전에 확인해서 맞춤. */
    fun watch(dragLayer: ViewGroup) {
        if (watched.put(dragLayer, true) != null) return
        var failed = false
        dragLayer.viewTreeObserver.addOnPreDrawListener {
            if (!failed) runCatching { sync() }.onFailure {
                failed = true
                HookLog.w(TAG, "Landscape categories: columns unavailable", it)
            }
            true
        }
    }

    private fun sync() {
        val apps = ModernReflect.callMethod(LauncherLandscapeLayout.launcher(), "getAppsView") as? View ?: return
        val list = ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup ?: return
        if (!list.isShown) return
        val manager = ModernReflect.callMethod(list, "getLayoutManager") ?: return
        val current = ModernReflect.callMethod(manager, "getSpanCount") as Int
        // 옆으로 넘기는 목록에서 span 수는 줄 수임. 4로 바꾸면 카드가 겹치고 터치 영역이 잘림.
        val sideways = ModernReflect.callMethod(manager, "getOrientation") == 0
        val wanted = if (sideways) {
            spans.remove(manager)
            if (current == SIDEWAYS_ROWS) return
            SIDEWAYS_ROWS
        } else if (landscape()) {
            if (current == COLUMNS) return
            spans[manager] = current
            COLUMNS
        } else {
            spans.remove(manager) ?: return
        }
        list.post {
            runCatching {
                ModernReflect.callMethod(manager, "setSpanCount", wanted)
                // 카드 안의 칸 수도 바뀌므로 목록을 다시 그림.
                val adapter = ModernReflect.callMethod(list, "getAdapter")
                if (adapter != null) ModernReflect.callMethod(list, "swapAdapter", adapter, true)
                LauncherLandscapeLayout.logOnce("categorySpan:$wanted", "Landscape categories: columns $current -> $wanted")
            }.onFailure { HookLog.w(TAG, "Landscape categories: columns unchanged", it) }
        }
    }
}
