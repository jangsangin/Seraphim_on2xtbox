package com.mi.onextbox.lsp

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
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
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/** 가로 홈 화면의 독 검색바: 평소에는 G 원형 버튼, 누르면 아래로 늘어남. */
internal object LauncherLandscapeSearch {
    private const val TAG = "ONextBox-Launcher"
    private const val GOOGLE = "com.google.android.googlequicksearchbox"
    private var ref: WeakReference<Bar>? = null

    fun enabled() = LspConfig.getLauncherSearchBarModeXposed() != LspConfig.LAUNCHER_SEARCH_BAR_MODE_OFF

    /** 드래그 레이어 배치 뒤에 호출. 좌표는 드래그 레이어 안쪽. */
    fun sync(layer: ViewGroup, dock: View, left: Int, top: Int, width: Int, height: Int) {
        if (!enabled()) return remove()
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

        /** 아이콘 가운데 높이: G, 검색, 마이크, 렌즈. */
        private fun centers() = floatArrayOf(width / 2f, height - width * 2.6f, height - width * 1.55f, height - width * 0.5f)

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                if (event.y > currentBottom()) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_UP && event.y in 0f..currentBottom()) {
                performClick()
                val index = centers().indices.minBy { kotlin.math.abs(centers()[it] - event.y) }
                when {
                    !expanded -> toggle(true)
                    event.y <= width -> toggle(false)
                    kotlin.math.abs(centers()[index] - event.y) < width * 0.6f -> { open(index); toggle(false) }
                }
            }
            return true
        }

        override fun performClick(): Boolean = super.performClick()

        private fun open(index: Int) {
            val intents = when (index) {
                1 -> listOf(Intent("android.search.action.GLOBAL_SEARCH"), Intent(Intent.ACTION_WEB_SEARCH))
                2 -> listOf(Intent("android.intent.action.VOICE_COMMAND"), Intent("android.speech.action.VOICE_SEARCH_HANDS_FREE"))
                else -> listOf(Intent(Intent.ACTION_VIEW, Uri.parse("googleapp://lens")))
            }
            val started = intents.any {
                runCatching { context.startActivity(it.setPackage(GOOGLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            }
            if (!started) HookLog.w(TAG, "Landscape search: no Google entry for button $index")
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = 0xDA303038.toInt()
            box.set(0f, 0f, w, currentBottom())
            canvas.drawRoundRect(box, w / 2, w / 2, paint)
            val s = (w * 0.17f).roundToInt().toFloat()
            val c = centers()
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.BUTT
            paint.strokeWidth = s * 0.55f
            paint.color = -1
            paint.shader = LinearGradient(w / 2 - s * 1.4f, c[0] - s, w / 2 + s * 1.4f, c[0] + s,
                intArrayOf(0xFF9DB4E8.toInt(), -1, 0xFFE3D3F5.toInt()), null, Shader.TileMode.CLAMP)
            box.set(w / 2 - s * 1.35f, c[0] - s * 1.35f, w / 2 + s * 1.35f, c[0] + s * 1.35f)
            canvas.drawArc(box, 0f, 315f, false, paint)
            canvas.drawLine(w / 2, c[0], w / 2 + s * 1.6f, c[0], paint)
            if (progress <= 0f) return
            canvas.save()
            canvas.clipRect(0f, w, w, currentBottom())
            paint.shader = null
            paint.color = 0xFFD6E3FF.toInt()
            paint.strokeWidth = s * 0.3f
            paint.strokeCap = Paint.Cap.ROUND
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
            canvas.restore()
        }
    }
}
