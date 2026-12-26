package com.mi.onextbox.lsp

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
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
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * 화면을 돌릴 때 홈 화면 시계 위젯이 깜빡이지 않게 함.
 *
 * 순정은 폰에서 방향이 바뀌면 홈 화면 항목을 모두 새로 만듦(rebindCallbacks). 시계(InspirationClock)도 새로 만들어져서
 * 흰 글자로 시작 → 예전 방향 배경에 맞춘 어두운 색 → 새 배경에 맞춘 색 순서로 바뀌는 과정이 그대로 보임 (12-26 영상, 약 0.45초).
 * 돌리기 직전의 시계 모습을 새 시계 자리에 그대로 두고, 새 시계의 색이 정해진 뒤 부드럽게 바꿔 줌.
 *
 * 순정은 시계를 새로 만들 때 늦게 읽은 배경을 "움직이지 않는 배경"으로 다시 넘기고(setWallpaperBitmap), 실시간 배경은 가끔
 * 새까만 그림으로 옴(12-26 로그 #020202). 그러면 시계가 배경과 상관없는 회색으로 남으므로, 바로 실시간 배경을 다시 넘기고
 * 새까만 그림 대신 마지막으로 제대로 받은 가로 배경을 씀.
 *
 * 시계의 유리 재질은 순정 시계(플러그인)가 넘겨받은 배경에 밝기를 더해서 그림. 배경이 밝으면 거의 흰색이 될 때까지 더해서 유리
 * 느낌과 배경색이 사라짐(12-26 12:32 사진). 더하는 밝기는 넘긴 배경이 바뀔 때마다 달라짐(12-26 14:28 로그: 68 또는 127).
 * 돌아가는 동안 오는 배경은 어두워졌다 밝아지므로 넘기지 않고, 지난번 가로 배경이나 다 돌아간 뒤의 배경만 씀.
 * 그래서 가로에서는 실제 가로 배경을 어둡게 해서 넘겨 유리로 그리게 하고([Feed]),
 * 그려진 유리를 그만큼 다시 밝게 해서([applyTone]) 배경색을 따라가면서 잘 보이게 함. 더해진 밝기는 그려진 시계에서 재서 맞춤.
 */
internal object LauncherLandscapeClock {
    private const val TAG = "ONextBox-Launcher"
    private const val CLOCK = "com.android.launcher3.inspirationclock.InspirationClock"
    private const val CONTROLLER = "com.android.launcher3.inspirationclock.InspirationClockController"
    private const val OBSERVER = "com.android.launcher3.inspirationclock.ClockWallpaperObserver"
    private const val MANAGER = "com.android.launcher3.inspirationclock.InspirationClocksManager"
    private const val LAUNCHER = "com.android.launcher3.Launcher"
    private const val FADE_MS = 220L
    /** 이 시간 안에 새 시계가 나오지 않으면 보관한 모습을 버림. */
    private const val EXPIRE_MS = 2_000L
    /** 0 이면 화면에 없는 것으로 취급되어 시계가 색을 맞추지 않을 수 있으므로 아주 조금 남겨 둠. 눈에는 안 보임. */
    private const val HIDDEN_ALPHA = 0.01f
    /** 배경 그림을 다시 만드는 최소 간격. */
    private const val FEED_MS = 1_000L
    private const val MOVE_DELAY_MS = 150L
    /** 시계 색이 다 바뀐 뒤 더해진 밝기를 재는 때. */
    private const val MEASURE_MS = 800L
    private const val MEASURE_STEP_MS = 80L
    /** 배경을 받은 순정 시계의 색이 다 바뀌는 데 걸리는 시간 (12-26 영상). */
    private const val COLOUR_MS = 450L
    /** 다 돌아간 뒤의 배경이 더 바뀌지 않는지 보는 간격과 한도. */
    private const val SETTLE_STEP_MS = 60L
    private const val SETTLE_LIMIT_MS = 700L
    /** 배경이 갑자기 어두워지면 잠깐인지 보고 나서 따라감. */
    private const val DARK_MS = 500L

    private class Snapshot(val id: Int?, val bitmap: Bitmap, val tone: ColorFilter?, val orientation: Int, val at: Long)

    // 모두 메인 스레드에서만 사용.
    private var snapshots = emptyList<Snapshot>()
    private val covers = HashMap<View, Cover>()
    private val feeds = WeakHashMap<View, Feed>()
    private val again = WeakHashMap<View, Runnable>()
    /** 마지막으로 제대로 받은 가로 배경. */
    private var lastLandscape: Bitmap? = null
    private var darkSince = 0L
    private var turnedAt = -10_000L
    private var portraitColors: Any? = null
    /** 순정이 유리로 그리는 배경 밝기와 그때 더하는 밝기. 그려진 시계를 보고 맞춰 감. */
    private var glassLuma = LauncherRotationRules.CLOCK_GLASS_LUMA
    private var glassLift = LauncherRotationRules.CLOCK_GLASS_LIFT
    private var clockClass: Class<*>? = null
    private var managerClass: Class<*>? = null

    /**
     * 가로 시계에 넘긴 배경. [source] = 원래 배경, [pixels] = [dim] 만큼 어둡게 한 것, [bitmap] = 실제로 넘긴 것.
     * [luma] = 원래 배경의 시계 자리 밝기, [x], [y] = 시계 자리, [still] = 움직이지 않는 배경.
     */
    private class Feed(val source: Bitmap, val bitmap: Bitmap, val pixels: Bitmap, val dim: Float, val luma: Float,
        val x: Int, val y: Int, val still: Boolean, val at: Long)

    fun install(loader: ClassLoader): Int {
        val clock = ModernReflect.findClassIfExists(CLOCK, loader) ?: return 0
        clockClass = clock
        managerClass = ModernReflect.findClassIfExists(MANAGER, loader)
        val rotate = ModernHookBridge.hookAllMethods(ModernReflect.findClass(LAUNCHER, loader), "onConfigurationChanged",
            HookInterceptor(before = { call -> guarded("capture") { beforeRotation(call) } }))
        val attach = ModernHookBridge.hookAllMethods(clock, "onAttachedToWindow",
            HookInterceptor(after = { call -> guarded("cover") { onAttached(call.thisObject as? ViewGroup) } }))
        val wallpaper = ModernReflect.findClassIfExists(CONTROLLER, loader)?.let { type ->
            ModernHookBridge.hookAllMethods(type, "setLiveWallpaperBitmap",
                HookInterceptor(before = { call -> guarded("glass") { feed(call, still = false) } },
                    after = { call -> guarded("live wallpaper") { onLiveWallpaper(call) } })) +
                ModernHookBridge.hookAllMethods(type, "setWallpaperBitmap",
                    HookInterceptor(before = { call -> guarded("still glass") { beforeStillWallpaper(call) } },
                        after = { call -> guarded("still wallpaper") { onStillWallpaper(call) } })) +
                ModernHookBridge.hookAllMethods(type, "setClockPosition",
                    HookInterceptor(after = { call -> guarded("position") { onPosition(call.thisObject) } }))
        }.orEmpty()
        ModernReflect.findClassIfExists(OBSERVER, loader)?.let { type ->
            ModernHookBridge.hookAllMethods(type, "onWallpaperChanged", HookInterceptor(after = {
                lastLandscape = null
                portraitColors = null
            }))
        }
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
        turnedAt = now
        val clocks = ArrayList<View>().also { collect(workspace, it) }
        val taken = clocks.mapNotNull { clock ->
            val feed = feeds[clock]?.takeIf { previous == Configuration.ORIENTATION_LANDSCAPE }
            // applyTone 을 뺀 순정 그대로를 담고, 그 그림에 맞는 색을 따로 입힘.
            if (feed != null) setEffect(clock as ViewGroup, null)
            val bitmap = capture(clock)
            if (feed != null) applyTone(clock as ViewGroup, feed)
            val tone = if (feed == null || bitmap == null) null else {
                val lift = bitmap.copy(Bitmap.Config.ARGB_8888, false)?.let { liftOf(it, feed, clock.rootView, 0, 0).lift }
                LauncherRotationRules.clockTone(feed.dim, feed.luma, lift ?: glassLift)?.let(::toneFilter)
            }
            // 그리는 동안 렌더러가 정리되면서 그림 목록이 비워질 수 있으므로 다시 그리게 함.
            invalidateAll(clock)
            bitmap?.let { Snapshot(widgetId(clock), it, tone, next, now) }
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

    private fun clockOf(controller: Any?): ViewGroup? =
        (controller?.let { ModernReflect.getObjectField(it, "clockViewRef") } as? WeakReference<*>)?.get() as? ViewGroup

    private fun isLandscape(view: View) = view.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun onLiveWallpaper(call: HookCall) {
        val bitmap = call.argOrNull(0) as? Bitmap ?: return
        if (bitmap.isRecycled) return
        val clock = clockOf(call.thisObject) ?: return
        val feed = feeds[clock]
        if (feed != null) applyTone(clock, feed)
        // 가로에서 아직 제대로 된 배경을 못 받았으면 기다림.
        if (!isLandscape(clock) || feed != null) covers[clock]?.onWallpaper(bitmap.width > bitmap.height)
    }

    private fun beforeStillWallpaper(call: HookCall) {
        if (!LauncherLandscapeLayout.enabled()) return
        val clock = clockOf(call.thisObject) ?: return
        if (!isLandscape(clock)) {
            portraitColors = call.argOrNull(1)
            return
        }
        feed(call, still = liveBitmap() == null && !liveExpected())
        if (feeds.containsKey(clock)) portraitColors?.let { call[1] = it }
    }

    /** 순정이 시계를 "움직이지 않는 배경"으로 되돌린 직후. 실시간 배경이 있으면 바로 다시 넘김. */
    private fun onStillWallpaper(call: HookCall) {
        if (!LauncherLandscapeLayout.enabled()) return
        val clock = clockOf(call.thisObject) ?: return
        val live = liveBitmap()
        if (live == null) {
            feeds[clock]?.let { applyTone(clock, it) }
            return
        }
        if ((live.width > live.height) != isLandscape(clock)) return
        ModernReflect.callMethod(call.thisObject, "setLiveWallpaperBitmap", live, 0)
    }

    private fun manager(): Any? = managerClass?.getDeclaredField("instance")?.apply { isAccessible = true }?.get(null)

    private fun observer(): Any? = manager()?.let { ModernReflect.getObjectField(it, "clockWallpaperObserver") }

    /** 실시간 배경을 받기로 되어 있음. 새로 받는 동안에는 잠시 그림이 없음. */
    private fun liveExpected(): Boolean =
        observer()?.let { ModernReflect.getObjectField(it, "isBlurBitmapListenerRegistered") } == true

    private fun liveBitmap(): Bitmap? =
        (manager()?.let { ModernReflect.callMethod(it, "getBlurredLiveWallpaper") } as? Bitmap)?.takeUnless(Bitmap::isRecycled)

    /** 가로로 다 돌아간 뒤의 배경을 새로 받게 함(순정이 홈 화면을 떠났다가 돌아올 때 쓰는 방법). 요청했으면 true. */
    private fun refreshLiveWallpaper(): Boolean {
        val manager = manager() ?: return false
        val observer = ModernReflect.getObjectField(manager, "clockWallpaperObserver") ?: return false
        if (ModernReflect.getObjectField(manager, "isLauncherActivityResumed") != true ||
            ModernReflect.getObjectField(observer, "isBlurBitmapListenerRegistered") != true) return false
        ModernReflect.callMethod(observer, "unregisterLiveWallpaperBitmapFactory", false)
        ModernReflect.callMethod(observer, "registerLiveWallpaperBitmapFactory")
        return true
    }

    private fun positionOf(controller: Any): IntArray? =
        (ModernReflect.getObjectField(controller, "mLastSentClockPosition") as? IntArray)?.takeIf { it.size >= 2 }

    /** 가로 시계에 넘어가는 배경을, 순정이 유리로 그리는 밝기로 어둡게 한 같은 배경으로 바꿈. 세로는 순정 그대로. */
    private fun feed(call: HookCall, still: Boolean) {
        val given = (call.argOrNull(0) as? Bitmap)?.takeUnless(Bitmap::isRecycled) ?: return
        val controller = call.thisObject ?: return
        val clock = clockOf(controller) ?: return
        if (!LauncherLandscapeLayout.enabled()) return
        if (!isLandscape(clock)) {
            // 세로로 돌면서 곧 없어질 가로 시계. 배경을 그대로 넘기면 마지막 모습이 하얗게 바뀜.
            if (feeds.containsKey(clock)) call.result = null
            return
        }
        val now = SystemClock.uptimeMillis()
        val last = feeds[clock]
        val cover = covers[clock]
        val turning = if (cover != null) !cover.settled else now - turnedAt < LauncherRotationRules.CLOCK_MAX_MS
        val source = when {
            still -> given.copy(Bitmap.Config.ARGB_8888, false) ?: return
            // 아직 넘길 배경이 없으면 순정이 잘못된 색을 정하지 않게 이번 것은 건너뜀.
            turning -> lastLandscape ?: run {
                call.result = null
                if (cover == null && clock.isAttachedToWindow && !again.containsKey(clock)) feedLater(clock, LauncherRotationRules.CLOCK_MAX_MS)
                return
            }
            last != null && !last.still && last.source === lastLandscape && now - last.at < FEED_MS -> {
                call[0] = last.bitmap
                // 마지막에 온 배경을 놓치지 않게 조금 뒤에 다시 넘김.
                if (!again.containsKey(clock)) feedLater(clock, FEED_MS - (now - last.at) + 10L)
                return
            }
            else -> landscapeOf(given, clock, now) ?: return
        }
        val position = positionOf(controller)
        val area = areaOf(clock, position)
        val luma = luma(source, area, clock)
        if (last != null && last.still == still && (last.source === source || similar(last.source, source)) && abs(last.luma - luma) < 4f) {
            call[0] = last.bitmap
            return
        }
        val dim = LauncherRotationRules.clockDim(luma, glassLuma)
        val pixels = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        Canvas(pixels).drawBitmap(source, 0f, 0f, Paint().apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(dim, dim, dim, 1f) })
        })
        // 순정이 넘기는 실시간 배경과 같은 종류로 맞춤.
        val next = Feed(source, pixels.copy(Bitmap.Config.HARDWARE, false) ?: pixels, pixels, dim, luma, area.left, area.top, still, now)
        feeds[clock] = next
        if (last == null || abs(last.luma - luma) > 5f) {
            HookLog.i(TAG, "Rotation clock: wallpaper brightness behind ${luma.toInt()}, dimmed to $dim, " +
                "${source.width}x${source.height}, still=$still, turning=$turning")
        }
        // 돌리지 않고 가로에서 바로 만들어진 시계.
        if (last == null && !covers.containsKey(clock)) measureLater(clock)
        call[0] = next.bitmap
    }

    /** 받은 실시간 배경을 확인해서 가로 배경으로 기억함. 새까맣거나 갑자기 어두워진 그림이면 지난번 것을 씀. */
    private fun landscapeOf(given: Bitmap, clock: View, now: Long): Bitmap? {
        val copy = given.copy(Bitmap.Config.ARGB_8888, false) ?: return lastLandscape
        val old = lastLandscape
        val whole = Rect()
        val luma = luma(copy, whole, clock)
        if (copy.width <= copy.height || luma < LauncherRotationRules.CLOCK_BLACK_LUMA) return old
        if (old != null && luma < 0.6f * luma(old, whole, clock)) {
            if (darkSince == 0L) darkSince = now
            if (now - darkSince < DARK_MS) {
                if (!again.containsKey(clock)) feedLater(clock, DARK_MS + 20L)
                return old
            }
        }
        darkSince = 0L
        if (old != null && similar(old, copy)) return old
        lastLandscape = copy
        return copy
    }

    /** 눈에 띄게 다르지 않은 배경. 같은 그림을 계속 넘겨야 순정이 더하는 밝기가 흔들리지 않음. */
    private fun similar(first: Bitmap, second: Bitmap): Boolean {
        if (first.width != second.width || first.height != second.height) return false
        var difference = 0f
        for (row in 0 until 9) for (column in 0 until 20) {
            val x = column * first.width / 20
            val y = row * first.height / 9
            difference += abs(LauncherRotationRules.luma(first.getPixel(x, y)) - LauncherRotationRules.luma(second.getPixel(x, y)))
        }
        return difference / (9 * 20) < 4f
    }

    /** 순정이 시계에 알려 준 자리(없으면 실제 자리). 옆 페이지에 있어도 그 페이지를 펼쳤을 때의 자리. */
    private fun areaOf(clock: View, position: IntArray?): Rect {
        val origin = position ?: IntArray(2).also(clock::getLocationInWindow).also {
            it[0] = Math.floorMod(it[0], clock.rootView.width.coerceAtLeast(1))
        }
        return Rect(origin[0], origin[1], origin[0] + clock.width, origin[1] + clock.height)
    }

    /** 시계 자리의 평균 밝기. 배경이 화면과 같은 방향이 아니면 전체 평균. */
    private fun luma(pixels: Bitmap, area: Rect, clock: View): Float {
        val screen = clock.rootView
        val whole = Rect(0, 0, pixels.width, pixels.height)
        val part = Rect(whole)
        if (screen.width > 0 && screen.height > 0 && !area.isEmpty &&
            (pixels.width > pixels.height) == (screen.width > screen.height)) {
            part.set(area.left * pixels.width / screen.width, area.top * pixels.height / screen.height,
                area.right * pixels.width / screen.width, area.bottom * pixels.height / screen.height)
            if (!part.intersect(whole) || part.isEmpty) part.set(whole)
        }
        var sum = 0f
        for (row in 0 until 12) for (column in 0 until 24) {
            sum += LauncherRotationRules.luma(pixels.getPixel(part.left + column * part.width() / 24, part.top + row * part.height() / 12))
        }
        return sum / (12 * 24)
    }

    /** 어둡게 넘긴 만큼 그려진 유리를 다시 밝게 함. */
    private fun applyTone(clock: ViewGroup, feed: Feed) {
        val tone = LauncherRotationRules.clockTone(feed.dim, feed.luma, glassLift)
        setEffect(clock, tone?.let { RenderEffect.createColorFilterEffect(toneFilter(it)) })
    }

    private fun setEffect(clock: ViewGroup, effect: RenderEffect?) {
        for (index in 0 until clock.childCount) clock.getChildAt(index).setRenderEffect(effect)
    }

    private fun toneFilter(tone: LauncherRotationRules.ClockTone) = ColorMatrixColorFilter(floatArrayOf(
        tone.gain, 0f, 0f, 0f, tone.add,
        0f, tone.gain, 0f, 0f, tone.add,
        0f, 0f, tone.gain, 0f, tone.add,
        0f, 0f, 0f, 1f, 0f,
    ))

    /** [lift] = 순정이 더한 밝기(잴 수 없으면 null), [white] = 글자가 흰색으로 참. */
    private class Lift(val lift: Float?, val white: Boolean)

    /** 순정이 그린 그림과 넘긴 배경을 비교함. [left], [top] = 시계 안에서 그림의 자리. */
    private fun liftOf(drawn: Bitmap, feed: Feed, screen: View, left: Int, top: Int): Lift {
        // 방향이 막 바뀌는 중에도 맞도록 가로 화면 크기로 계산.
        val width = maxOf(screen.width, screen.height).coerceAtLeast(1)
        val height = minOf(screen.width, screen.height).coerceAtLeast(1)
        var added = 0L
        var white = 0
        var count = 0
        for (y in 0 until drawn.height step 5) for (x in 0 until drawn.width step 5) {
            val color = drawn.getPixel(x, y)
            // 가장자리와 빨간 숫자는 제외.
            if (Color.alpha(color) < 250 || Color.red(color) - Color.green(color) > 110) continue
            val behind = feed.pixels.getPixel(
                ((feed.x + left + x) * feed.pixels.width / width).coerceIn(0, feed.pixels.width - 1),
                ((feed.y + top + y) * feed.pixels.height / height).coerceIn(0, feed.pixels.height - 1))
            added += Color.red(color) + Color.green(color) + Color.blue(color) - Color.red(behind) - Color.green(behind) - Color.blue(behind)
            if (Color.red(color) >= 250 && Color.green(color) >= 250) white++
            count++
        }
        drawn.recycle()
        return if (count < 50) Lift(null, false) else Lift((added / 3f / count).coerceIn(0f, 200f), white > count / 2)
    }

    private fun measureLater(clock: ViewGroup) {
        clock.postDelayed({ guarded("measure") { measureGlass(clock, final = true) } }, MEASURE_MS)
    }

    /**
     * 순정이 유리에 더한 밝기를 그려진 시계에서 재서 [applyTone] 에 씀. 잰 값을 돌려줌.
     * [final] 이면 색이 다 바뀐 뒤이므로, 그래도 흰색으로 찼으면 배경을 더 어둡게 해서 다시 넘김.
     */
    private fun measureGlass(clock: ViewGroup, final: Boolean): Float? {
        val feed = feeds[clock] ?: return null
        if (feed.still || !isLandscape(clock) || !clock.isAttachedToWindow || !clock.isShown) return null
        val child = (0 until clock.childCount).map(clock::getChildAt).filter { it.isShown }.maxByOrNull { it.width * it.height } ?: return null
        if (child.width <= 0 || child.height <= 0) return null
        // child 를 직접 그리면 가려 둔 투명도와 applyTone 이 빠진 순정 그대로의 그림이 나옴.
        val drawn = capture(child)?.copy(Bitmap.Config.ARGB_8888, false)
        invalidateAll(child)
        val measured = liftOf(drawn ?: return null, feed, clock.rootView, child.left - clock.paddingLeft, child.top - clock.paddingTop)
        val lift = measured.lift ?: return null
        if (measured.white) {
            if (!final) return lift
            HookLog.i(TAG, "Rotation clock: stock filled the digits white at $glassLuma (added ${lift.toInt()})")
            if (glassLuma > 25f) {
                glassLuma *= 0.7f
                feeds.remove(clock)
                feedAgain(clock)
                measureLater(clock)
            }
            return lift
        }
        if (abs(lift - glassLift) >= 4f) {
            if (final) HookLog.i(TAG, "Rotation clock: stock added ${lift.toInt()} to the glass, was ${glassLift.toInt()}")
            glassLift = lift
            applyTone(clock, feed)
        }
        return lift
    }

    /** 가로에서 시계 자리가 바뀌면 배경 밝기도 그 자리에서 다시 잼. */
    private fun onPosition(controller: Any?) {
        val clock = clockOf(controller ?: return) ?: return
        if (feeds[clock]?.still == false && !again.containsKey(clock)) feedLater(clock, MOVE_DELAY_MS)
    }

    private fun feedLater(clock: View, delay: Long) {
        val next = Runnable {
            again.remove(clock)
            guarded("feed again") { feedAgain(clock) }
        }
        again[clock] = next
        clock.postDelayed(next, delay)
    }

    private fun feedAgain(clock: View) {
        if (!isLandscape(clock) || !clock.isAttachedToWindow) return
        val source = liveBitmap() ?: lastLandscape ?: return
        val controller = ModernReflect.callMethod(clock, "getClockController") ?: return
        ModernReflect.callMethod(controller, "setLiveWallpaperBitmap", source, 0)
    }

    private fun setChildAlpha(clock: ViewGroup, alpha: Float) {
        for (index in 0 until clock.childCount) {
            val child = clock.getChildAt(index)
            if (child.transitionAlpha != alpha) child.transitionAlpha = alpha
        }
    }

    /** 새 시계 위에 예전 모습을 두고, 새 시계는 색이 정해질 때까지 가려 둠. */
    private class Cover(private val clock: ViewGroup, snapshot: Snapshot) :
        ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private val landscape = snapshot.orientation == Configuration.ORIENTATION_LANDSCAPE
        private val picture = BitmapDrawable(clock.resources, snapshot.bitmap).apply { colorFilter = snapshot.tone }
        /** 다 돌아간 뒤의 배경을 확인함. 그 전에 오는 배경은 시계에 넘기지 않음. */
        var settled = false
            private set
        private var settleFrom = 0L
        private var settling: Bitmap? = null
        private var same = 0
        private var lift: Float? = null
        private var firstDraw = 0L
        private var liveAt = 0L
        private var matchedAt = 0L
        private var progress = 0f
        private var animator: ValueAnimator? = null
        private var finished = false
        private var refreshed = false
        private val check = Runnable { step() }
        private val refresh = Runnable {
            guarded("refresh") {
                refreshed = refreshLiveWallpaper()
                settleFrom = SystemClock.uptimeMillis()
                clock.postDelayed(settle, SETTLE_STEP_MS)
            }
        }

        private val settle = Runnable { guarded("settle") { settleStep() } }

        /** 배경이 세 번 이어서 같으면 다 돌아간 것으로 봄. 지난번보다 많이 어두우면 끝까지 기다림. */
        private fun settleStep() {
            if (finished || settled) return
            val now = liveBitmap()?.takeIf { it.width > it.height }?.copy(Bitmap.Config.ARGB_8888, false)
                ?.takeIf { luma(it, Rect(), clock) >= LauncherRotationRules.CLOCK_BLACK_LUMA }
            val before = settling
            val late = SystemClock.uptimeMillis() - settleFrom > SETTLE_LIMIT_MS
            val old = lastLandscape
            val dark = now != null && old != null && luma(now, Rect(), clock) < 0.6f * luma(old, Rect(), clock)
            settling = now
            same = if (now != null && before != null && similar(before, now)) same + 1 else 0
            if (now != null && (late || same >= 2 && !dark)) {
                val changed = old == null || !similar(old, now)
                if (changed) lastLandscape = now
                settled = true
                HookLog.i(TAG, "Rotation clock: wallpaper settled after ${SystemClock.uptimeMillis() - firstDraw} ms, changed=$changed, late=$late")
                if (changed) feedAgain(clock)
            } else if (late) {
                settled = true
            } else {
                clock.postDelayed(settle, SETTLE_STEP_MS)
            }
        }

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
                if (landscape) clock.postDelayed(refresh, LauncherRotationRules.CLOCK_REFRESH_MS)
                step()
            }
            apply()
            return true
        }

        private fun apply() {
            if (finished) return
            picture.setBounds(0, 0, clock.width, clock.height)
            picture.alpha = ((1f - progress) * 255).toInt()
            setChildAlpha(clock, maxOf(progress, HIDDEN_ALPHA))
        }

        private fun step() {
            if (finished || animator != null) return
            val now = SystemClock.uptimeMillis()
            val wait = LauncherRotationRules.clockWait(now - firstDraw, landscape, live = liveAt != 0L,
                sinceMatch = if (matchedAt == 0L) null else now - matchedAt)
            if (wait > 0) {
                clock.postDelayed(check, wait)
                return
            }
            // 순정이 더하는 밝기가 더 바뀌지 않을 때까지 조금 더 기다림.
            if (landscape && now - firstDraw < LauncherRotationRules.CLOCK_MAX_MS) {
                val feed = feeds[clock]
                val since = feed?.let { now - it.at }
                if (if (since == null) liveExpected() else since < COLOUR_MS) {
                    clock.postDelayed(check, MEASURE_STEP_MS)
                    return
                }
                val measured = runCatching { measureGlass(clock, final = false) }.getOrNull()
                val before = lift
                lift = measured
                if (measured != null && (before == null || abs(measured - before) >= 4f)) {
                    clock.postDelayed(check, MEASURE_STEP_MS)
                    return
                }
            }
            HookLog.i(TAG, "Rotation clock: new clock shown after ${now - firstDraw} ms, " +
                "live=${liveAt != 0L}, refreshed=$refreshed, dim=${feeds[clock]?.dim}, added=${lift?.toInt()}, wallpaper turned after ${if (matchedAt == 0L) "never" else "${matchedAt - firstDraw} ms"}")
            if (landscape) measureLater(clock)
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
            clock.removeCallbacks(refresh)
            clock.removeCallbacks(settle)
            clock.removeOnAttachStateChangeListener(this)
            clock.viewTreeObserver.removeOnPreDrawListener(this)
            clock.overlay.remove(picture)
            setChildAlpha(clock, 1f)
            covers.remove(clock)
        }

        override fun onViewAttachedToWindow(view: View) = Unit

        override fun onViewDetachedFromWindow(view: View) {
            animator?.cancel()
            finish()
        }
    }
}
