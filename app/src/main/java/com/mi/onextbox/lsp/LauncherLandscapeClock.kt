package com.mi.onextbox.lsp

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderNode
import android.graphics.Shader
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

/**
 * 화면을 돌릴 때 홈 화면 시계 위젯이 깜빡이지 않게 함.
 *
 * 순정은 폰에서 방향이 바뀌면 홈 화면 항목을 모두 새로 만듦(rebindCallbacks). 시계(InspirationClock)도 새로 만들어져서
 * 흰 글자로 시작 → 예전 방향 배경에 맞춘 어두운 색 → 새 배경에 맞춘 색 순서로 바뀌는 과정이 그대로 보임 (12-26 영상, 약 0.45초).
 * 돌리기 직전의 시계 모습을 새 시계 자리에 그대로 두고, 새 시계의 색이 정해진 뒤 부드럽게 바꿔 줌.
 *
 * 순정은 시계를 새로 만들 때 늦게 읽은 배경을 "움직이지 않는 배경"으로 다시 넘김(setWallpaperBitmap). 그 뒤에 배경 화면이
 * 새로 들어오지 않으면 가로에서 시계가 불투명한 회색으로 남음 (12-26 11:41 영상). 그래서 바로 실시간 배경을 다시 넘겨 주고,
 * 가로로 다 돌아간 뒤에는 배경을 새로 한 번 받게 함.
 *
 * 시계의 유리 재질은 순정 시계가 넘겨받은 배경 그림으로 그림. 배경이 밝으면 글자를 거의 흰색으로 채워서 유리 느낌이 사라짐
 * (12-26 12:32 사진). 그래서 가로에서는 세로일 때 시계 뒤에 있던 배경을 같은 자리에 놓은 그림을 넘겨서, 순정이 세로와 똑같은
 * 유리로 그리게 함. 세로 배경이 아직 없으면(가로에서 런처가 새로 뜬 경우 등) 글자를 조금 비치게만 함.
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
    /** 움직이는 배경화면의 밝기를 다시 재는 간격. */
    private const val MEASURE_MS = 5_000L

    /** 세로 배경은 화면이 안정된 뒤에 보관함. */
    private const val KEEP_DELAY_MS = 800L
    private const val MOVE_DELAY_MS = 150L

    private class Snapshot(val id: Int?, val bitmap: Bitmap, val orientation: Int, val at: Long)

    // 모두 메인 스레드에서만 사용.
    private var snapshots = emptyList<Snapshot>()
    private val covers = HashMap<View, Cover>()
    private val glasses = WeakHashMap<View, Glass>()
    /** 위젯 번호별 세로 배경. */
    private val portraits = HashMap<Int?, Portrait>()
    private val feeds = WeakHashMap<View, Feed>()
    private val moves = WeakHashMap<View, Runnable>()
    private var keepPending = false
    private var portraitColors: Any? = null
    private var clockClass: Class<*>? = null
    private var managerClass: Class<*>? = null

    /** 가로에서 시계가 비치는 정도(1 = 순정 그대로)와 잰 시각. */
    private class Glass(val alpha: Float, val at: Long)

    /** 세로일 때의 배경, 그 위 시계 자리, 화면 크기. */
    private class Portrait(val bitmap: Bitmap, val x: Int, val y: Int, val screenWidth: Int, val screenHeight: Int, val at: Long)

    /** 가로 시계에 넘긴 그림과 그때의 시계 자리. */
    private class Feed(val bitmap: Bitmap, val source: Portrait, val x: Int, val y: Int)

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
                HookInterceptor(before = { call -> guarded("glass") { feedPortrait(call) } },
                    after = { call -> guarded("live wallpaper") { onLiveWallpaper(call) } })) +
                ModernHookBridge.hookAllMethods(type, "setWallpaperBitmap",
                    HookInterceptor(before = { call -> guarded("still glass") { beforeStillWallpaper(call) } },
                        after = { call -> guarded("still wallpaper") { onStillWallpaper(call) } })) +
                ModernHookBridge.hookAllMethods(type, "setClockPosition",
                    HookInterceptor(after = { call -> guarded("position") { onPosition(call.thisObject) } }))
        }.orEmpty()
        ModernReflect.findClassIfExists(OBSERVER, loader)?.let { type ->
            ModernHookBridge.hookAllMethods(type, "onWallpaperChanged", HookInterceptor(after = {
                portraits.clear()
                feeds.clear()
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
        val clocks = ArrayList<View>().also { collect(workspace, it) }
        if (next == Configuration.ORIENTATION_LANDSCAPE) guarded("keep") { clocks.forEach { keepPortrait(it, force = true) } }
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

    private fun clockOf(controller: Any?): ViewGroup? =
        (controller?.let { ModernReflect.getObjectField(it, "clockViewRef") } as? WeakReference<*>)?.get() as? ViewGroup

    private fun isLandscape(view: View) = view.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun onLiveWallpaper(call: HookCall) {
        val bitmap = call.argOrNull(0) as? Bitmap ?: return
        if (bitmap.isRecycled) return
        val clock = clockOf(call.thisObject) ?: return
        if (feeds.containsKey(clock)) {
            if (glasses.remove(clock) != null && !covers.containsKey(clock)) setChildAlpha(clock, 1f)
        } else {
            measureGlass(clock, bitmap)
        }
        if (!isLandscape(clock) && !keepPending && LauncherLandscapeLayout.enabled()) {
            keepPending = true
            clock.postDelayed({
                keepPending = false
                guarded("keep") { if (clock.isAttachedToWindow && !isLandscape(clock)) keepPortrait(clock, force = false) }
            }, KEEP_DELAY_MS)
        }
        covers[clock]?.onWallpaper(bitmap.width > bitmap.height)
    }

    /** 순정이 시계를 "움직이지 않는 배경"으로 되돌린 직후. 실시간 배경이 있으면 바로 다시 넘김. */
    private fun onStillWallpaper(call: HookCall) {
        if (!LauncherLandscapeLayout.enabled()) return
        val clock = clockOf(call.thisObject) ?: return
        val live = liveBitmap()
        if (live == null) {
            (call.argOrNull(0) as? Bitmap)?.takeUnless(Bitmap::isRecycled)?.let { measureGlass(clock, it) }
            return
        }
        if ((live.width > live.height) != isLandscape(clock) && !(isLandscape(clock) && portraits.containsKey(widgetId(clock)))) return
        ModernReflect.callMethod(call.thisObject, "setLiveWallpaperBitmap", live, 0)
        if (covers.containsKey(clock)) HookLog.i(TAG, "Rotation clock: live wallpaper given again after the still one")
    }

    private fun beforeStillWallpaper(call: HookCall) {
        if (!LauncherLandscapeLayout.enabled()) return
        val clock = clockOf(call.thisObject) ?: return
        if (!isLandscape(clock)) {
            portraitColors = call.argOrNull(1)
            return
        }
        // 실시간 배경이 있을 때만. 없으면 순정이 움직이지 않는 배경의 자리를 따로 계산함.
        if (liveBitmap() == null) return
        feedPortrait(call)
        if (feeds.containsKey(clock)) portraitColors?.let { call[1] = it }
    }

    private fun liveBitmap(): Bitmap? =
        (manager()?.let { ModernReflect.callMethod(it, "getBlurredLiveWallpaper") } as? Bitmap)?.takeUnless(Bitmap::isRecycled)

    private fun positionOf(controller: Any): IntArray? =
        (ModernReflect.getObjectField(controller, "mLastSentClockPosition") as? IntArray)?.takeIf { it.size >= 2 }

    /** 세로 배경과 그 위 시계 자리를 보관함. */
    private fun keepPortrait(clock: View, force: Boolean) {
        if (covers.containsKey(clock)) return
        val id = widgetId(clock)
        val now = SystemClock.uptimeMillis()
        val last = portraits[id]
        if (!force && last != null && now - last.at < MEASURE_MS) return
        val controller = ModernReflect.callMethod(clock, "getClockController") ?: return
        // 편집, 끌기 등으로 자리가 잠시 바뀐 동안은 제외.
        if (ModernReflect.getObjectField(controller, "mNormalPositionRestorePending") == true) return
        val position = positionOf(controller) ?: return
        val live = liveBitmap()?.takeIf { it.height > it.width } ?: return
        val screen = clock.rootView
        val width = minOf(screen.width, screen.height)
        val height = maxOf(screen.width, screen.height)
        if (width <= 0) return
        val copy = live.copy(Bitmap.Config.ARGB_8888, false) ?: return
        portraits[id] = Portrait(copy, position[0], position[1], width, height, now)
        if (last == null) {
            HookLog.i(TAG, "Rotation clock: portrait wallpaper kept ${copy.width}x${copy.height}, clock at " +
                "${position[0]},${position[1]} in ${SystemClock.uptimeMillis() - now} ms")
        }
    }

    /** 가로 시계에 넘어가는 배경을, 세로일 때 시계 뒤에 있던 배경이 지금 시계 자리에 오도록 옮긴 그림으로 바꿈. */
    private fun feedPortrait(call: HookCall) {
        val given = call.argOrNull(0) as? Bitmap ?: return
        val controller = call.thisObject ?: return
        val clock = clockOf(controller) ?: return
        val source = portraits[widgetId(clock)]
        if (source == null || !isLandscape(clock) || !LauncherLandscapeLayout.enabled()) {
            feeds.remove(clock)
            return
        }
        val position = positionOf(controller)
        val x = position?.get(0) ?: source.x
        val y = position?.get(1) ?: source.y
        val width = maxOf(given.width, given.height)
        val height = minOf(given.width, given.height)
        val last = feeds[clock]
        val feed = last?.takeIf {
            it.source === source && it.x == x && it.y == y && it.bitmap.width == width && it.bitmap.height == height
        } ?: Feed(movePortrait(source, x, y, width, height), source, x, y).also {
            feeds[clock] = it
            HookLog.i(TAG, "Rotation clock: portrait glass ${width}x$height, clock ${source.x},${source.y} to $x,$y")
        }
        call[0] = feed.bitmap
    }

    private fun movePortrait(source: Portrait, x: Int, y: Int, width: Int, height: Int): Bitmap {
        val place = LauncherRotationRules.clockWallpaper(source.bitmap.width, source.screenWidth, width, source.screenHeight,
            x - source.x, y - source.y)
        val moved = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val shader = BitmapShader(source.bitmap, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
        shader.setLocalMatrix(Matrix().apply {
            setScale(place.scale, place.scale)
            postTranslate(place.dx, place.dy)
        })
        Canvas(moved).drawPaint(Paint(Paint.FILTER_BITMAP_FLAG).also { it.shader = shader })
        // 순정이 넘기는 실시간 배경과 같은 종류로 맞춤.
        return moved.copy(Bitmap.Config.HARDWARE, false) ?: moved
    }

    /** 가로에서 시계 자리가 정해지거나 바뀌면 그림도 그 자리로 다시 옮김. */
    private fun onPosition(controller: Any?) {
        val clock = clockOf(controller ?: return) ?: return
        val feed = feeds[clock] ?: return
        val position = positionOf(controller) ?: return
        if (position[0] == feed.x && position[1] == feed.y) return
        moves.remove(clock)?.let(clock::removeCallbacks)
        val move = Runnable {
            moves.remove(clock)
            guarded("move") { feedAgain(clock) }
        }
        moves[clock] = move
        clock.postDelayed(move, MOVE_DELAY_MS)
    }

    private fun feedAgain(clock: View): Boolean {
        val feed = feeds[clock] ?: return false
        if (!isLandscape(clock)) return false
        val controller = ModernReflect.callMethod(clock, "getClockController") ?: return false
        ModernReflect.callMethod(controller, "setLiveWallpaperBitmap", feed.bitmap, 0)
        return true
    }

    private fun manager(): Any? = managerClass?.getDeclaredField("instance")?.apply { isAccessible = true }?.get(null)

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

    private fun glassOf(clock: View): Float = if (isLandscape(clock)) glasses[clock]?.alpha ?: 1f else 1f

    /** 시계 뒤 배경의 밝기를 재서, 순정이 글자를 흰색으로 채우는 밝은 배경이면 그만큼 비치게 함. 세로는 순정 그대로. */
    private fun measureGlass(clock: ViewGroup, bitmap: Bitmap, retry: Boolean = true) {
        if (!isLandscape(clock) || !LauncherLandscapeLayout.enabled()) return
        val now = SystemClock.uptimeMillis()
        val last = glasses[clock]
        if (last != null && now - last.at < MEASURE_MS) return
        if (!clock.isLaidOut) {
            if (retry) clock.post { guarded("glass") { measureGlass(clock, bitmap, retry = false) } }
            return
        }
        if (bitmap.isRecycled) return
        val screen = clock.rootView
        if (screen.width <= 0 || screen.height <= 0) return
        // 옆 페이지에 있는 시계도 그 페이지를 펼쳤을 때의 자리로 잼.
        val origin = IntArray(2).also(clock::getLocationInWindow)
        val left = Math.floorMod(origin[0], screen.width)
        val area = Rect(left, origin[1], left + clock.width, origin[1] + clock.height)
        val color = averageColor(bitmap, area, screen) ?: return
        val alpha = LauncherRotationRules.clockGlass(Color.red(color), Color.green(color), Color.blue(color))
        glasses[clock] = Glass(alpha, now)
        if (last?.alpha != alpha) {
            HookLog.i(TAG, "Rotation clock: wallpaper behind is #${Integer.toHexString(color).drop(2)}, glass $alpha")
        }
        if (!covers.containsKey(clock)) setChildAlpha(clock, alpha)
    }

    /** 시계 자리의 평균 색. 배경이 화면과 같은 방향이 아니면 전체 평균. */
    private fun averageColor(bitmap: Bitmap, area: Rect, screen: View): Int? {
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        try {
            val whole = Rect(0, 0, copy.width, copy.height)
            val part = if ((copy.width > copy.height) == (screen.width > screen.height)) Rect(
                area.left * copy.width / screen.width, area.top * copy.height / screen.height,
                area.right * copy.width / screen.width, area.bottom * copy.height / screen.height,
            ) else Rect(whole)
            if (!part.intersect(whole) || part.isEmpty) part.set(whole)
            var red = 0L; var green = 0L; var blue = 0L; var count = 0
            for (row in 0 until 12) for (column in 0 until 24) {
                val pixel = copy.getPixel(part.left + column * part.width() / 24, part.top + row * part.height() / 12)
                red += Color.red(pixel); green += Color.green(pixel); blue += Color.blue(pixel); count++
            }
            return Color.rgb((red / count).toInt(), (green / count).toInt(), (blue / count).toInt())
        } finally {
            copy.recycle()
        }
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
        private val picture = BitmapDrawable(clock.resources, snapshot.bitmap)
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
                if (feedAgain(clock)) return@Runnable
                refreshed = refreshLiveWallpaper()
                if (refreshed) {
                    // 돌아가는 도중에 받은 배경은 버리고, 새로 받은 배경으로 다시 판단함.
                    matchedAt = 0L
                    glasses.remove(clock)
                }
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
            setChildAlpha(clock, maxOf(progress * glassOf(clock), HIDDEN_ALPHA))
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
            HookLog.i(TAG, "Rotation clock: new clock shown after ${now - firstDraw} ms, " +
                "live=${liveAt != 0L}, refreshed=$refreshed, portrait=${feeds.containsKey(clock)}, glass=${glassOf(clock)}, wallpaper turned after ${if (matchedAt == 0L) "never" else "${matchedAt - firstDraw} ms"}")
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
            clock.removeOnAttachStateChangeListener(this)
            clock.viewTreeObserver.removeOnPreDrawListener(this)
            clock.overlay.remove(picture)
            setChildAlpha(clock, glassOf(clock))
            covers.remove(clock)
        }

        override fun onViewAttachedToWindow(view: View) = Unit

        override fun onViewDetachedFromWindow(view: View) {
            animator?.cancel()
            finish()
        }
    }
}
