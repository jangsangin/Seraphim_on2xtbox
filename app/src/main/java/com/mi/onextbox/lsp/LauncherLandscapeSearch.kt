package com.mi.onextbox.lsp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Outline
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 가로 홈 화면의 도크 검색: 순정 검색창의 위젯을 그대로 세로로 다시 배치함.
 * 평소에는 G 원형, 누르면 아래로 늘어남. 색, 투명도, 아이콘, 누르기 동작은 모두 위젯의 것.
 * 홈 화면에 직접 올린 위젯은 건드리지 않음.
 */
internal object LauncherLandscapeSearch {
    private const val TAG = "ONextBox-Launcher"
    private const val NATIVE_BAR = "com.android.launcher.bottomsearch.BottomSearchBoxContainerView"
    private var ref: WeakReference<Gate>? = null

    private fun mode() = LspConfig.getLauncherSearchBarModeXposed()

    /**
     * 순정 도크 검색창. ONextBox 기능과 홈 화면 설정의 도크 검색이 켜져 있을 때 런처가 만들어 둠.
     */
    fun nativeBar(layer: ViewGroup?): View? {
        if (layer == null || mode() == LspConfig.LAUNCHER_SEARCH_BAR_MODE_OFF) return null
        return (0 until layer.childCount).map(layer::getChildAt)
            .firstOrNull { it.javaClass.name == NATIVE_BAR && it.visibility != View.GONE }
    }

    /** ONextBox 의 검색창 너비 설정 → 세로 모양에서는 굵기. */
    fun scale(): Float {
        val key = if (mode() == LspConfig.LAUNCHER_SEARCH_BAR_MODE_CHINA) LauncherSearchWidth.CHINA else LauncherSearchWidth.GOOGLE
        val percent = HookConfigSnapshot.int(key, LauncherSearchWidth.DEFAULT) ?: LauncherSearchWidth.DEFAULT
        return percent.coerceIn(LauncherSearchWidth.MIN, LauncherSearchWidth.MAX) / 100f
    }

    /** 드래그 레이어 배치 뒤에 호출. 좌표는 드래그 레이어 안쪽. */
    fun sync(layer: ViewGroup, dock: View, left: Int, top: Int, width: Int, height: Int) {
        val native = nativeBar(layer) as? ViewGroup ?: return remove()
        var gate = ref?.get()
        if (gate == null || gate.parent !== layer || gate.native !== native) {
            remove()
            gate = Gate(layer.context, dock, native).also { ref = WeakReference(it) }
            val added = gate
            layer.post {
                if (ref?.get() === added && added.parent == null) {
                    layer.addView(added, layer.indexOfChild(native) + 1, FrameLayout.LayoutParams(width, height))
                    layer.requestLayout()
                }
            }
        }
        gate.place(left, top, width, height)
    }

    /** 순정 모양으로 되돌림. */
    fun remove() {
        val gate = ref?.get() ?: return
        ref = null
        // 게이트가 붙기 전에 없앨 수도 있으므로, 이미 화면에 붙어 있는 검색창에 예약함.
        gate.native.post {
            gate.restore()
            (gate.parent as? ViewGroup)?.removeView(gate)
        }
    }

    /** 검색창 바깥을 누르면 접음. */
    fun onLayerTouch(event: MotionEvent) {
        val gate = ref?.get() ?: return
        if (event.actionMasked != MotionEvent.ACTION_DOWN || !gate.expanded) return
        val at = IntArray(2).also { gate.getLocationOnScreen(it) }
        val inside = event.rawX >= at[0] && event.rawX <= at[0] + gate.width &&
            event.rawY >= at[1] && event.rawY <= at[1] + gate.height
        if (!inside) gate.toggle(false)
    }

    /**
     * 검색창 위에 놓는 투명한 뷰. 접혀 있을 때와 G 를 누를 때만 터치를 받고,
     * 펼친 상태의 나머지 터치는 아래의 위젯이 직접 받음.
     */
    private class Gate(context: Context, private val dock: View, val native: ViewGroup) : View(context) {
        var expanded = false
            private set
        private var progress = 0f
        private var animator: ValueAnimator? = null
        private val target = IntArray(4)

        /** 로고, 바로가기, 마이크, 렌즈 순서. 위젯이 새로 만들어지면 다시 찾음. */
        private var icons = emptyList<ImageView>()
        private val iconSizes = WeakHashMap<View, Pair<Int, Int>>()
        private val scaleTypes = WeakHashMap<ImageView, ImageView.ScaleType>()
        /** 손대기 전의 (검색창 안 가로 위치, 너비). */
        private val origin = WeakHashMap<View, Pair<Int, Int>>()
        /** 아이콘 순서별 칸의 처음 (가로 위치, 너비). */
        private var cells = emptyList<Pair<Int, Int>>()

        private val oldOutline = native.outlineProvider
        private val oldClip = native.clipToOutline
        private val capsule = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val width = view.width
                val bottom = (width + (view.height - width) * progress).toInt()
                outline.setRoundRect(0, 0, width, bottom, width / 2f)
            }
        }

        private val follow = ViewTreeObserver.OnPreDrawListener {
            if (translationX != dock.translationX) translationX = dock.translationX
            if (translationY != dock.translationY) translationY = dock.translationY
            if (native.translationX != dock.translationX) native.translationX = dock.translationX
            if (native.translationY != dock.translationY) native.translationY = dock.translationY
            val shown = native.visibility == VISIBLE && native.alpha > 0.01f && dock.alpha > 0.01f
            val want = if (shown) VISIBLE else INVISIBLE
            if (visibility != want) { visibility = want; if (!shown) toggle(false) }
            runCatching { apply() }.onFailure { HookLog.w(TAG, "Landscape search: widget left as is", it) }
            true
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnPreDrawListener(follow)
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnPreDrawListener(follow)
            super.onDetachedFromWindow()
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (!hasWindowFocus) toggle(false)
        }

        fun place(left: Int, top: Int, width: Int, height: Int) {
            target[0] = left
            target[1] = top
            target[2] = width
            target[3] = height
            measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            layout(left, top, left + width, top + height)
            runCatching { apply() }.onFailure { HookLog.w(TAG, "Landscape search: widget left as is", it) }
        }

        fun toggle(open: Boolean) {
            if (expanded == open) return
            expanded = open
            animator?.cancel()
            animator = ValueAnimator.ofFloat(progress, if (open) 1f else 0f).apply {
                duration = 260L
                addUpdateListener { progress = it.animatedValue as Float; native.invalidateOutline() }
                start()
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                if (expanded && event.y > width) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_UP && event.y in 0f..width.toFloat()) {
                performClick()
                toggle(!expanded)
            }
            return true
        }

        override fun performClick(): Boolean = super.performClick()

        private fun inBar(view: View): Boolean = generateSequence(view.parent) { it.parent }.any { it === native }

        /** 문제 확인용: 위젯의 구조, 자리, 누르기 동작과 그림 정보. */
        private fun tree(view: View): String {
            var own = "${view.javaClass.simpleName}[${view.left},${view.top},${view.width}x${view.height}]" +
                "v${view.visibility}a${view.alpha}"
            if (view.hasOnClickListeners()) own += "click"
            view.background?.let { own += "bg=${it.javaClass.simpleName}/${it.alpha}" }
            if (view is ImageView) view.drawable?.let {
                own += "img=${it.javaClass.simpleName}/${it.intrinsicWidth}x${it.intrinsicHeight}/${view.imageAlpha}/${view.scaleType}"
            }
            if (view !is ViewGroup) return own
            return own + (0 until view.childCount).joinToString(",", "(", ")") { tree(view.getChildAt(it)) }
        }

        private fun remember(view: View, left: Int) {
            origin[view] = left to view.width
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                remember(child, left + child.left - view.scrollX)
            }
        }

        /** 아이콘 하나만 든 가장 바깥 뷰의 처음 자리. */
        private fun cellOf(icon: View): Pair<Int, Int> {
            var cell = icon
            while (true) {
                val parent = cell.parent as? View ?: break
                if (parent === native || count(parent) != 1) break
                cell = parent
            }
            return origin[cell] ?: (0 to 0)
        }

        private fun findIcons(): List<ImageView> {
            val found = ArrayList<Pair<Int, ImageView>>()
            fun visit(view: View, left: Int) {
                if (view !== native && view.visibility != VISIBLE) return
                if (view is ImageView) {
                    // 검색창 배경처럼 가로로 긴 그림은 아이콘이 아님.
                    if (view.drawable != null && view.width > 0 && view.height > 0 && view.width <= native.measuredHeight * 1.5f) {
                        found.add(left + view.width / 2 to view)
                    }
                } else if (view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        val child = view.getChildAt(index)
                        visit(child, left + child.left - view.scrollX)
                    }
                }
            }
            visit(native, 0)
            var last = Int.MIN_VALUE / 2
            return found.sortedBy { it.first }.filter { (x, view) ->
                (x - last > view.width / 2).also { if (it) last = x }
            }.map { it.second }.take(4)
        }

        private fun count(view: View): Int =
            if (view is ImageView && view in icons) 1
            else if (view is ViewGroup) (0 until view.childCount).sumOf { count(view.getChildAt(it)) }
            else 0

        private fun put(view: View, left: Int, top: Int, width: Int, height: Int) {
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            view.layout(left, top, left + width, top + height)
        }

        /** 순정 검색창을 세로 자리로 옮기고 속을 다시 배치. 런처나 위젯이 되돌리면 다음 그리기 전에 다시 함. */
        private fun apply() {
            val (left, top, width, height) = target
            if (width <= 0 || height <= 0) return
            if (icons.isNotEmpty() && icons.any { !inBar(it) }) {
                // 위젯이 새로 만들어짐: 순정 배치를 한 번 거친 뒤 아이콘을 다시 찾음.
                icons = emptyList()
                forceLayout(native)
                native.requestLayout()
                return
            }
            if (icons.size < 2) {
                icons = findIcons()
                if (icons.size >= 2) {
                    origin.clear()
                    remember(native, 0)
                    cells = icons.map(::cellOf)
                    tree(native).chunked(3000).forEachIndexed { part, text ->
                        LauncherLandscapeLayout.logOnce("searchTree:${native.measuredWidth}:${icons.size}:$part",
                            "Landscape search: widget $part $text")
                    }
                }
                icons.forEach { iconSizes.getOrPut(it) { it.width to it.height } }
                if (icons.size < 2) {
                    LauncherLandscapeLayout.logOnce("searchIcons:${native.measuredWidth}",
                        "Landscape search: widget icons not found yet (${icons.size})")
                }
            }
            // 바깥 뷰는 측정을 다시 하지 않음: 위젯이 좁은 크기용 모양으로 바뀌지 않게.
            if (native.left != left || native.top != top || native.width != width || native.height != height) {
                native.layout(left, top, left + width, top + height)
            }
            if (native.outlineProvider !== capsule) {
                native.outlineProvider = capsule
                native.clipToOutline = true
            }
            if (icons.size >= 2) arrange(native, width, height)
        }

        /** 위에서부터 [order] 번째 칸의 위쪽. */
        private fun slotTop(order: Int, width: Int, height: Int): Int {
            val center = if (order == 0) width / 2f else height - width * (0.5f + 1.05f * (icons.size - 1 - order))
            return (center - width / 2f).toInt()
        }

        /** 아이콘 밑에 따로 깔린 빈 누르는 칸이면 그 아이콘 순서, 아니면 -1. */
        private fun touchCell(view: View): Int {
            if (view is ImageView || (view is ViewGroup && view.childCount > 0)) return -1
            val (left, width) = origin[view] ?: return -1
            return cells.indexOfFirst { width > 0 && it.second == width && kotlin.math.abs(it.first - left) <= 2 }
        }

        private fun arrange(group: ViewGroup, width: Int, height: Int) {
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                if (child.visibility == GONE) continue
                val inside = count(child)
                val order = if (inside == 1) icons.indexOfFirst { it === child || (child is ViewGroup && inBarOf(it, child)) } else -1
                if (order >= 0) {
                    // 아이콘 하나만 든 가장 바깥 뷰가 누르는 칸.
                    val y = slotTop(order, width, height)
                    if (child === icons[order]) centerIcon(icons[order], 0, y, width)
                    else {
                        put(child, 0, y, width, width)
                        centerInUnit(child as ViewGroup, icons[order], width)
                    }
                } else if (inside > 0 || wide(child)) {
                    if (child is ImageView) {
                        scaleTypes.getOrPut(child) { child.scaleType }
                        if (child.scaleType != ImageView.ScaleType.FIT_XY) child.scaleType = ImageView.ScaleType.FIT_XY
                    }
                    if (child.left != 0 || child.top != 0 || child.width != width || child.height != height) {
                        put(child, 0, 0, width, height)
                    }
                    if (child is ViewGroup) arrange(child, width, height)
                } else if (touchCell(child) >= 0) {
                    val y = slotTop(touchCell(child), width, height)
                    if (child.left != 0 || child.top != y || child.width != width || child.height != width) {
                        put(child, 0, y, width, width)
                    }
                } else if (child.width != 0) {
                    child.layout(0, 0, 0, 0)
                }
            }
        }

        /**
         * 배경처럼 가로를 채우는 뷰인지. 손대기 전 너비로 판단함: 바깥 뷰를 다시 측정하면
         * 속의 measuredWidth 는 이미 좁아져 있음.
         */
        private fun wide(view: View) = (origin[view]?.second ?: 0) >= native.measuredWidth / 2

        private fun inBarOf(view: View, ancestor: View) =
            generateSequence(view.parent) { it.parent }.any { it === ancestor }

        private fun centerInUnit(unit: ViewGroup, icon: ImageView, size: Int) {
            var current: View = icon
            val path = ArrayList<View>()
            while (current !== unit) {
                path.add(current)
                current = current.parent as? View ?: return
            }
            for (view in path.asReversed()) {
                if (view === icon) centerIcon(icon, 0, 0, size) else put(view, 0, 0, size, size)
            }
        }

        /** 아이콘은 원래 크기를 지키고 칸 가운데에 둠. */
        private fun centerIcon(icon: ImageView, left: Int, top: Int, size: Int) {
            val (w, h) = iconSizes[icon] ?: return
            val width = w.coerceAtMost(size)
            val height = h.coerceAtMost(size)
            put(icon, left + (size - width) / 2, top + (size - height) / 2, width, height)
        }

        private fun forceLayout(view: View) {
            view.forceLayout()
            if (view is ViewGroup) for (index in 0 until view.childCount) forceLayout(view.getChildAt(index))
        }

        fun restore() {
            animator?.cancel()
            native.outlineProvider = oldOutline
            native.clipToOutline = oldClip
            native.translationX = 0f
            native.translationY = 0f
            scaleTypes.forEach { (view, type) -> view.scaleType = type }
            forceLayout(native)
            native.requestLayout()
        }
    }
}
