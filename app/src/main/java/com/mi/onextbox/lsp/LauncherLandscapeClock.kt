package com.mi.onextbox.lsp

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.HardwareRenderer
import android.graphics.Rect
import android.graphics.RenderNode
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.mi.onextbox.lsp.compat.HookCall
import com.mi.onextbox.lsp.compat.HookInterceptor
import com.mi.onextbox.lsp.compat.ModernHookBridge
import com.mi.onextbox.lsp.compat.ModernReflect

/**
 * 화면을 돌릴 때 홈 화면 시계 위젯이 깜빡이지 않게 함.
 *
 * 순정은 폰에서 방향이 바뀌면 홈 화면 항목을 모두 새로 만듦(rebindCallbacks). 시계(InspirationClock)도 새로 만들어져서
 * 흰 글자로 시작 → 예전 방향 배경에 맞춘 어두운 색 → 새 배경에 맞춘 색 순서로 바뀌는 과정이 그대로 보임 (12-26 영상, 약 0.45초).
 * 돌리기 직전의 시계 모습을 새 시계 자리에 그대로 두고, 새 시계의 색이 정해진 뒤 부드럽게 바꿔 줌.
 */
internal object LauncherLandscapeClock {
    private const val TAG = "ONextBox-Launcher"
    private const val CLOCK = "com.android.launcher3.inspirationclock.InspirationClock"
    private const val CONTROLLER = "com.android.launcher3.inspirationclock.InspirationClockController"
    private const val LAUNCHER = "com.android.launcher3.Launcher"
    private const val FADE_MS = 220L
    /** 이 시간 안에 새 시계가 나오지 않으면 보관한 모습을 버림. */
    private const val EXPIRE_MS = 2_000L

    private class Snapshot(val id: Int?, val bitmap: Bitmap, val orientation: Int, val at: Long)

    // 모두 메인 스레드에서만 사용.
    private var snapshots = emptyList<Snapshot>()
    private val covers = HashMap<View, Cover>()
    private var clockClass: Class<*>? = null

    fun install(loader: ClassLoader): Int {
        val clock = ModernReflect.findClassIfExists(CLOCK, loader) ?: return 0
        clockClass = clock
        val rotate = ModernHookBridge.hookAllMethods(ModernReflect.findClass(LAUNCHER, loader), "onConfigurationChanged",
            HookInterceptor(before = { call -> guarded("capture") { beforeRotation(call) } }))
        val attach = ModernHookBridge.hookAllMethods(clock, "onAttachedToWindow",
            HookInterceptor(after = { call -> guarded("cover") { onAttached(call.thisObject as? ViewGroup) } }))
        val wallpaper = ModernReflect.findClassIfExists(CONTROLLER, loader)?.let { type ->
            ModernHookBridge.hookAllMethods(type, "setLiveWallpaperBitmap",
                HookInterceptor(after = { call -> (call.argOrNull(0) as? Bitmap)?.let(::onLiveWallpaper) }))
        }.orEmpty()
        if (rotate.isEmpty() || attach.isEmpty() || wallpaper.isEmpty()) {
            HookLog.w(TAG, "Rotation clock: rotate=${rotate.size}, attach=${attach.size}, wallpaper=${wallpaper.size}")
        }
        return rotate.size + attach.size + wallpaper.size
    }

    private inline fun guarded(step: String, block: () -> Unit) {
        runCatching(block).onFailure { HookLog.w(TAG, "Rotation clock: $step failed; stock clock shown", it) }
    }

    /** 순정이 방향 변경을 처리하기 전. 지금 보이는 시계의 모습을 보관함. */
    private fun beforeRotation(call: HookCall) {
        val launcher = call.thisObject as? Activity ?: return
        val next = (call.argOrNull(0) as? Configuration)?.orientation ?: return
        val previous = (ModernReflect.getObjectField(launcher, "mOldConfig") as? Configuration)?.orientation ?: return
        if (next == previous || !LauncherLandscapeLayout.enabled() || launcher.isInMultiWindowMode) return
        val workspace = ModernReflect.callMethod(launcher, "getWorkspace") as? ViewGroup ?: return
        val now = SystemClock.uptimeMillis()
        val clocks = ArrayList<View>().also { collect(workspace, it) }
        val taken = clocks.mapNotNull { clock ->
            val bitmap = capture(clock)
            // 그리는 동안 렌더러가 정리되면서 그림 목록이 비워질 수 있으므로 다시 그리게 함.
            invalidateAll(clock)
            bitmap?.let { Snapshot(widgetId(clock), it, next, now) }
        }
        snapshots = taken
        if (clocks.isEmpty()) return
        HookLog.i(TAG, "Rotation clock: kept ${taken.size}/${clocks.size} in ${SystemClock.uptimeMillis() - now} ms")
        workspace.postDelayed({ if (snapshots === taken) snapshots = emptyList() }, EXPIRE_MS)
    }

    private fun collect(parent: ViewGroup, into: MutableList<View>) {
        for (index in 0 until parent.childCount) {
            val child = parent.getChildAt(index)
            when {
                clockClass?.isInstance(child) == true ->
                    if (child.width > 0 && child.height > 0 && child.isShown && child.getGlobalVisibleRect(Rect())) into += child
                child is ViewGroup -> collect(child, into)
            }
        }
    }

    /** 시계의 유리 효과(셰이더, RenderEffect)는 GPU 로만 그려지므로 하드웨어로 그려서 보관함. 비어 있으면 null. */
    private fun capture(clock: View): Bitmap? {
        if (!clock.isHardwareAccelerated) return null
        val node = RenderNode("ONextBoxClock")
        node.setPosition(0, 0, clock.width, clock.height)
        val canvas = node.beginRecording(clock.width, clock.height)
        try {
            clock.draw(canvas)
        } finally {
            node.endRecording()
        }
        val bitmap = ModernReflect.callStaticMethod(HardwareRenderer::class.java, "createHardwareBitmap",
            node, clock.width, clock.height) as? Bitmap
        if (bitmap == null || !visible(bitmap)) {
            HookLog.w(TAG, "Rotation clock: picture is ${if (bitmap == null) "missing" else "empty"}")
            return null
        }
        return bitmap
    }

    private fun visible(bitmap: Bitmap): Boolean {
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return false
        val row = IntArray(copy.width)
        val found = (0 until copy.height step 4).any { y ->
            copy.getPixels(row, 0, copy.width, 0, y, copy.width, 1)
            row.any { it ushr 24 > 16 }
        }
        copy.recycle()
        return found
    }

    private fun invalidateAll(view: View) {
        view.invalidate()
        if (view is ViewGroup) for (index in 0 until view.childCount) invalidateAll(view.getChildAt(index))
    }

    private fun widgetId(clock: View): Int? = runCatching {
        ModernReflect.callMethod(clock, "getItemInfo")?.let { ModernReflect.getIntField(it, "appWidgetId") }
    }.getOrNull()

    private fun onAttached(clock: ViewGroup?) {
        if (clock == null || snapshots.isEmpty() || covers.containsKey(clock)) return
        val now = SystemClock.uptimeMillis()
        val orientation = clock.resources.configuration.orientation
        val id = widgetId(clock)
        val snapshot = snapshots.firstOrNull {
            it.id == id && it.orientation == orientation && now - it.at < EXPIRE_MS
        } ?: return
        covers[clock] = Cover(clock, snapshot).also(Cover::start)
    }

    private fun onLiveWallpaper(bitmap: Bitmap) {
        if (covers.isEmpty()) return
        val landscape = bitmap.width > bitmap.height
        for (cover in covers.values) cover.onWallpaper(landscape)
    }

    /** 새 시계 위에 예전 모습을 두고, 새 시계는 색이 정해질 때까지 가려 둠. */
    private class Cover(private val clock: ViewGroup, snapshot: Snapshot) :
        ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private val landscape = snapshot.orientation == Configuration.ORIENTATION_LANDSCAPE
        private val picture = BitmapDrawable(clock.resources, snapshot.bitmap)
        private var firstDraw = 0L
        private var liveAt = 0L
        private var matchedAt = 0L
        private var progress = 0f
        private var animator: ValueAnimator? = null
        private var finished = false
        private val check = Runnable { step() }

        fun start() {
            clock.addOnAttachStateChangeListener(this)
            clock.viewTreeObserver.addOnPreDrawListener(this)
            clock.overlay.add(picture)
            apply()
        }

        fun onWallpaper(bitmapLandscape: Boolean) {
            val now = SystemClock.uptimeMillis()
            liveAt = now
            if (bitmapLandscape == landscape && matchedAt == 0L) matchedAt = now
        }

        override fun onPreDraw(): Boolean {
            if (firstDraw == 0L) {
                firstDraw = SystemClock.uptimeMillis()
                step()
            }
            apply()
            return true
        }

        private fun apply() {
            if (finished) return
            picture.setBounds(0, 0, clock.width, clock.height)
            picture.alpha = ((1f - progress) * 255).toInt()
            for (index in 0 until clock.childCount) {
                val child = clock.getChildAt(index)
                if (child.transitionAlpha != progress) child.transitionAlpha = progress
            }
        }

        private fun step() {
            if (finished || animator != null) return
            val now = SystemClock.uptimeMillis()
            val wait = LauncherRotationRules.clockWait(now - firstDraw, live = liveAt != 0L,
                sinceMatch = if (matchedAt == 0L) null else now - matchedAt)
            if (wait > 0) {
                clock.postDelayed(check, wait)
                return
            }
            HookLog.i(TAG, "Rotation clock: new clock shown after ${now - firstDraw} ms, " +
                "live=${liveAt != 0L}, wallpaper turned after ${if (matchedAt == 0L) "never" else "${matchedAt - firstDraw} ms"}")
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = FADE_MS
                addUpdateListener {
                    progress = it.animatedValue as Float
                    apply()
                    if (progress >= 1f) finish()
                }
                start()
            }
        }

        private fun finish() {
            if (finished) return
            finished = true
            clock.removeCallbacks(check)
            clock.removeOnAttachStateChangeListener(this)
            clock.viewTreeObserver.removeOnPreDrawListener(this)
            clock.overlay.remove(picture)
            for (index in 0 until clock.childCount) clock.getChildAt(index).transitionAlpha = 1f
            covers.remove(clock)
        }

        override fun onViewAttachedToWindow(view: View) = Unit

        override fun onViewDetachedFromWindow(view: View) {
            animator?.cancel()
            finish()
        }
    }
}
