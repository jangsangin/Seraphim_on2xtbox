package com.mi.onextbox.lsp

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/** 가로 홈 화면의 독 검색바: 평소에는 G 원형 버튼, 누르면 아래로 늘어남. */
internal object LauncherLandscapeSearch {
    private const val TAG = "ONextBox-Launcher"
    private const val GOOGLE = "com.google.android.googlequicksearchbox"
    private var ref: WeakReference<Bar>? = null

    private const val NATIVE_BAR = "com.android.launcher.bottomsearch.BottomSearchBoxContainerView"

    private fun mode() = LspConfig.getLauncherSearchBarModeXposed()

    /**
     * 순정 도크 검색창. ONextBox 기능이 켜져 있고 홈 화면 설정의 도크 검색도 켜져 있을 때만 런처가 만들어 둠.
     * 없으면 가로 버튼도 없음.
     */
    fun nativeBar(layer: ViewGroup?): View? {
        if (layer == null || mode() == LspConfig.LAUNCHER_SEARCH_BAR_MODE_OFF) return null
        return (0 until layer.childCount).map(layer::getChildAt)
            .firstOrNull { it.javaClass.name == NATIVE_BAR && it.visibility != View.GONE }
    }

    /** ONextBox 의 검색창 너비 설정 → 세로 버튼에서는 버튼 굵기. */
    fun scale(): Float {
        val key = if (mode() == LspConfig.LAUNCHER_SEARCH_BAR_MODE_CHINA) LauncherSearchWidth.CHINA else LauncherSearchWidth.GOOGLE
        val percent = HookConfigSnapshot.int(key, LauncherSearchWidth.DEFAULT) ?: LauncherSearchWidth.DEFAULT
        return percent.coerceIn(LauncherSearchWidth.MIN, LauncherSearchWidth.MAX) / 100f
    }

    /** 드래그 레이어 배치 뒤에 호출. 좌표는 드래그 레이어 안쪽. */
    fun sync(layer: ViewGroup, dock: View, left: Int, top: Int, width: Int, height: Int) {
        val native = nativeBar(layer) ?: return remove()
        var bar = ref?.get()
        if (bar == null || bar.parent !== layer) {
            remove()
            bar = Bar(layer.context, dock).also { ref = WeakReference(it) }
            val added = bar
            layer.post {
                if (ref?.get() === added && added.parent == null) {
                    layer.addView(added, layer.indexOfChild(dock) + 1, FrameLayout.LayoutParams(width, height))
                    layer.requestLayout()
                }
            }
        }
        bar.native = native
        bar.invalidate()
        bar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        bar.layout(left, top, left + width, top + height)
    }

    fun remove() {
        val bar = ref?.get() ?: return
        ref = null
        bar.post { (bar.parent as? ViewGroup)?.removeView(bar) }
    }

    /** 검색바 바깥을 누르면 접음. */
    fun onLayerTouch(event: MotionEvent) {
        val bar = ref?.get() ?: return
        if (event.actionMasked != MotionEvent.ACTION_DOWN || !bar.expanded) return
        val at = IntArray(2).also { bar.getLocationOnScreen(it) }
        val inside = event.rawX >= at[0] && event.rawX <= at[0] + bar.width &&
            event.rawY >= at[1] && event.rawY <= at[1] + bar.height
        if (!inside) bar.toggle(false)
    }

    private class Bar(context: Context, private val dock: View) : View(context) {
        var expanded = false
            private set
        private var progress = 0f
        var native: View? = null
        private var animator: ValueAnimator? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = RectF()

        /** 독이 흐려지거나 움직이면 같이 따라감 (앱 서랍, 최근 앱 화면). */
        private val follow = ViewTreeObserver.OnPreDrawListener {
            val shown = dock.visibility == VISIBLE && dock.alpha > 0.01f
            val want = if (shown) VISIBLE else INVISIBLE
            if (visibility != want) { visibility = want; if (!shown) toggle(false) }
            if (alpha != dock.alpha) alpha = dock.alpha
            if (translationX != dock.translationX) translationX = dock.translationX
            if (translationY != dock.translationY) translationY = dock.translationY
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

        fun toggle(open: Boolean) {
            if (expanded == open) return
            expanded = open
            animator?.cancel()
            animator = ValueAnimator.ofFloat(progress, if (open) 1f else 0f).apply {
                duration = 260L
                addUpdateListener { progress = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        private fun currentBottom() = width + (height - width) * progress

        /** 순정 검색창 위젯에 지금 보이는 아이콘 (왼쪽부터: 로고, 마이크, 렌즈 …). */
        private fun nativeIcons(): List<ImageView> {
            val root = native as? ViewGroup ?: return emptyList()
            val found = ArrayList<Pair<Int, ImageView>>()
            fun visit(view: View, left: Int) {
                if (view !== root && view.visibility != VISIBLE) return
                if (view is ImageView) {
                    // 검색창 배경처럼 가로로 긴 그림은 아이콘이 아님.
                    if (view.drawable != null && view.width > 0 && view.height > 0 && view.width <= root.height * 1.5f) {
                        found.add(left + view.width / 2 to view)
                    }
                } else if (view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        val child = view.getChildAt(index)
                        visit(child, left + child.left - view.scrollX)
                    }
                }
            }
            visit(root, 0)
            var last = Int.MIN_VALUE / 2
            return found.sortedBy { it.first }.filter { (x, view) ->
                (x - last > view.width / 2).also { if (it) last = x }
            }.map { it.second }.take(4)
        }

        /** 아이콘 가운데 높이: G, 그 아래로 위젯의 나머지 아이콘 (바로가기, 마이크, 렌즈). 읽지 못하면 3개. */
        private fun centers(icons: List<ImageView>): FloatArray {
            val rows = if (icons.size >= 2) icons.size - 1 else 3
            return FloatArray(rows + 1) { if (it == 0) width / 2f else height - width * (0.5f + 1.05f * (rows - it)) }
        }

        /** [view] 의 가로 위치 (순정 검색창 안). */
        private fun leftInBar(view: View): Int {
            var x = 0
            var current = view
            while (current !== native) {
                val parent = current.parent as? View ?: break
                x += current.left - parent.scrollX
                current = parent
            }
            return x
        }

        /** 위젯 배경의 색과 투명도: 로고와 다음 아이콘 사이의 빈 점 하나를 그려 봄. 읽지 못하면 null. */
        private fun widgetColor(icons: List<ImageView>): Int? {
            val bar = native ?: return null
            if (icons.size < 2) return null
            val x = (leftInBar(icons[0]) + icons[0].width + leftInBar(icons[1])) / 2
            return runCatching {
                val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(pixel)
                canvas.translate(-x.toFloat(), -bar.height / 2f)
                bar.draw(canvas)
                pixel.getPixel(0, 0).also { pixel.recycle() }
            }.getOrNull()?.takeIf { it ushr 24 != 0 }
        }

        /** 위젯의 아이콘을 그대로 그려서 테마와 바로가기 설정을 따라감. */
        private fun drawIcon(canvas: Canvas, icon: ImageView, y: Float) {
            val contentWidth = (icon.width - icon.paddingLeft - icon.paddingRight).coerceAtLeast(1)
            val contentHeight = (icon.height - icon.paddingTop - icon.paddingBottom).coerceAtLeast(1)
            val scale = width * 0.46f / maxOf(contentWidth, contentHeight)
            canvas.save()
            canvas.translate(width / 2f, y)
            canvas.scale(scale, scale)
            canvas.translate(-(icon.paddingLeft + contentWidth / 2f), -(icon.paddingTop + contentHeight / 2f))
            runCatching { icon.draw(canvas) }
            canvas.restore()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                if (event.y > currentBottom()) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_UP && event.y in 0f..currentBottom()) {
                performClick()
                val centers = centers(nativeIcons())
                val index = centers.indices.minBy { kotlin.math.abs(centers[it] - event.y) }
                when {
                    !expanded -> { toggle(true); invalidate() }
                    event.y <= width -> toggle(false)
                    kotlin.math.abs(centers[index] - event.y) < width * 0.55f -> { open(index); toggle(false) }
                }
            }
            return true
        }

        override fun performClick(): Boolean = super.performClick()

        /** [view] 를 눌렀을 때 순정이 반응하는 뷰. 위젯의 클릭 동작을 그대로 씀. */
        private fun clickable(view: View?): View? {
            var current = view
            while (current != null) {
                if (current.hasOnClickListeners()) return current
                if (current === native) return null
                current = current.parent as? View
            }
            return null
        }

        private fun open(index: Int) {
            val icons = nativeIcons()
            // 위젯 아이콘이 있으면 그 아이콘을, 없으면 검색창 자체를 누름.
            val fromWidget = icons.size >= 2
            val target = if (fromWidget) clickable(icons.getOrNull(index)) else if (index == 1) clickable(native) else null
            if (target != null && runCatching { target.performClick() }.getOrDefault(false)) return
            // 위젯이 아직 안 올라온 경우의 대체 동작. 위젯의 바로가기는 종류를 알 수 없으므로 대신 열지 않음.
            if (fromWidget) return HookLog.w(TAG, "Landscape search: widget button $index did not respond")
            val intents = when (index) {
                1 -> listOf(Intent("android.search.action.GLOBAL_SEARCH"), Intent(Intent.ACTION_WEB_SEARCH))
                2 -> listOf(Intent("android.intent.action.VOICE_COMMAND"), Intent("android.speech.action.VOICE_SEARCH_HANDS_FREE"))
                else -> listOf(Intent(Intent.ACTION_VIEW, Uri.parse("googleapp://lens")))
            }
            val google = mode() == LspConfig.LAUNCHER_SEARCH_BAR_MODE_INTERNATIONAL
            val started = intents.any {
                if (google) it.setPackage(GOOGLE)
                runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            }
            if (!started) HookLog.w(TAG, "Landscape search: no entry for button $index")
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            paint.shader = null
            paint.style = Paint.Style.FILL
            val icons = nativeIcons()
            paint.color = widgetColor(icons) ?: 0xBFBEC8DF.toInt()
            box.set(0f, 0f, w, currentBottom())
            canvas.drawRoundRect(box, w / 2, w / 2, paint)
            val s = (w * 0.17f).roundToInt().toFloat()
            val c = centers(icons)
            val logo = icons.firstOrNull()
            if (logo != null) drawIcon(canvas, logo, c[0]) else {
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.BUTT
                paint.strokeWidth = s * 0.55f
                paint.color = -1
                paint.shader = LinearGradient(w / 2 - s * 1.4f, c[0] - s, w / 2 + s * 1.4f, c[0] + s,
                    intArrayOf(0xFF9DB4E8.toInt(), -1, 0xFFE3D3F5.toInt()), null, Shader.TileMode.CLAMP)
                box.set(w / 2 - s * 1.35f, c[0] - s * 1.35f, w / 2 + s * 1.35f, c[0] + s * 1.35f)
                canvas.drawArc(box, 0f, 315f, false, paint)
                canvas.drawLine(w / 2, c[0], w / 2 + s * 1.6f, c[0], paint)
            }
            if (progress <= 0f) return
            canvas.save()
            canvas.clipRect(0f, w, w, currentBottom())
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.color = 0xFFD6E3FF.toInt()
            paint.strokeWidth = s * 0.3f
            paint.strokeCap = Paint.Cap.ROUND
            if (icons.size >= 2) {
                for (index in 1 until icons.size) drawIcon(canvas, icons[index], c[index])
            } else {
                val x = w / 2
                // 검색
                canvas.drawCircle(x - s * 0.2f, c[1] - s * 0.2f, s * 0.7f, paint)
                canvas.drawLine(x + s * 0.3f, c[1] + s * 0.3f, x + s, c[1] + s, paint)
                // 마이크
                box.set(x - s * 0.35f, c[2] - s, x + s * 0.35f, c[2] + s * 0.25f)
                canvas.drawRoundRect(box, s * 0.35f, s * 0.35f, paint)
                box.set(x - s * 0.75f, c[2] - s * 0.7f, x + s * 0.75f, c[2] + s * 0.6f)
                canvas.drawArc(box, 0f, 180f, false, paint)
                canvas.drawLine(x, c[2] + s * 0.6f, x, c[2] + s, paint)
                // 렌즈
                box.set(x - s, c[3] - s * 0.8f, x + s, c[3] + s * 0.9f)
                canvas.drawRoundRect(box, s * 0.45f, s * 0.45f, paint)
                canvas.drawCircle(x, c[3] + s * 0.05f, s * 0.32f, paint)
            }
            canvas.restore()
        }
    }
}
