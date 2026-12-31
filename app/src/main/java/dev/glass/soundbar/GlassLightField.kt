package dev.glass.soundbar

import android.animation.ValueAnimator
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * A press lights the control under the finger and, more weakly, the controls around it. Dragging a slider
 * makes the end of its filled part glow and give off specks of light.
 *
 * It only watches touches and only draws over glass that is already there. Nothing runs without a press.
 * Everything here runs on the UI thread.
 */
internal object GlassLightField {
    private const val TAG = "GlassSoundbar"
    private const val HOLD_TIMEOUT_MS = 4_000L
    /** The light redraws its slider in every frame. One that stays silent this long is not on screen. */
    private const val SILENCE_MS = 40L
    private const val REACH_DP = 150f
    private const val LIGHT_HEIGHT_DP = 34f
    private const val RIM_DP = 2.2f

    private var root: WeakReference<View>? = null
    private var pressed: WeakReference<View>? = null
    /** Hosts near the press. They have to be redrawn while the light changes. */
    private val near = ArrayList<WeakReference<View>>()
    private var gestureActive = false
    private var held = false
    private var spreads = false
    private var sparkles = false
    private var dimmed = false
    private var downX = 0f
    private var downY = 0f
    private var fingerX = 0f
    private var fingerY = 0f
    private val lightX = TouchSpring(0.22f, 1f)
    private val lightY = TouchSpring(0.22f, 1f)
    private val level = TouchSpring(0.26f, 1f)

    // The slider that is being dragged, if any.
    private var slider: WeakReference<View>? = null
    private var sliderView: WeakReference<View>? = null
    private var gridSlider = false
    /** The fill of this slider turns translucent during a drag, so specks show on both sides of the edge. */
    private var fades = false
    /** Whether sliders should give off specks at all. */
    private var wanted = false
    /** The grid slider that the touch arrived at. */
    private var reached: WeakReference<View>? = null
    /** Hosts of slider tracks when the touch began. */
    private val tracks = WeakHashMap<View, Boolean>()
    /** Every stock slider that has been drawn. A view around one can be a surface too, but never draws specks. */
    private val bars = WeakHashMap<View, Boolean>()
    /** The stock sliders that were already on screen when the touch began, the touched one included. */
    private val present = ArrayList<WeakReference<View>>()
    /** Where the touched slider was. Its stand-in appears in the same place. */
    private val place = Rect()
    /**
     * Sliders that SystemUI lays over the home screen in place of the touched one. The shade's shared backdrop
     * goes away under them, so their glass has to use its own blur.
     */
    private val copies = WeakHashMap<View, Boolean>()
    /** When the slider that carries the light last drew itself. */
    private var lastDrawn = 0L
    /** Whether it has drawn itself at all since the touch began. */
    private var drawnOnce = false
    /** How many glass surfaces a stock slider drew last time: its track, and usually its fill apart from it. */
    private val barSurfaces = WeakHashMap<View, Int>()
    /** The stock slider that is drawing right now, and how many surfaces it has drawn so far. */
    private var drawingBar: View? = null
    private var drawnSurfaces = 0
    private val track = Rect()
    private var trackRadius = 0f
    private var edge = -1f
    private val specks = GlassSparkles()

    private var framePosted = false
    private var lastFrameNanos = 0L
    private val location = IntArray(2)
    private val visible = Rect()
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val holdTimeout = Runnable { release() }
    private val frame = Choreographer.FrameCallback(::onFrame)

    private var shader: RuntimeShader? = null
    private var shaderFailed = false
    // Screen instead of plus: on a bright backdrop, added light would burn out into a white or yellow patch.
    private val lightPaint by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = BlendMode.SCREEN } }
    private val speckPaint by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = BlendMode.PLUS } }
    private val glowPaint by lazy { Paint().apply { blendMode = BlendMode.SCREEN } }
    private val fadePaint by lazy { Paint().apply { blendMode = BlendMode.DST_IN } }
    private val clip = Path()

    /** Writes to the LSPosed log. The system log only keeps the last few seconds. */
    var logger: ((String) -> Unit)? = null
    private var notes = 0

    private fun note(message: String) {
        ModuleDebugLog.i(TAG, message)
        if (notes++ < 150) logger?.invoke(message)
    }

    private fun resting(): Boolean = !held && level.value <= 0.003f && specks.specks.isEmpty()

    fun onDispatch(view: ViewGroup, event: MotionEvent) {
        // Only the root has a non-View parent. Nested groups see the same event again.
        if (view.parent is View) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN && gestureActive) onReached(view)
            return
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onDown(view, event)
            MotionEvent.ACTION_MOVE -> if (gestureActive && root?.get() === view) onMove(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (root?.get() === view) {
                gestureActive = false
                release()
            }
        }
    }

    private fun onDown(view: ViewGroup, event: MotionEvent) {
        gestureActive = false
        release()
        val settings = PanelSettings.read(view.context)
        if (!settings.enabled || !settings.glassLightSpread && !settings.sliderSparkles) return
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val surfaces = NativeLiquidGlass.touchSurfaces(view).filter {
            it.scope == LiquidGlassScope.CONTROL_CENTER || it.scope == LiquidGlassScope.VOLUME
        } + NativeSystemUiGlass.plainTouchSurfaces(view)
        val hit = surfaces
            .filter { visibleBounds(it.host) && visible.contains(event.x.toInt(), event.y.toInt()) }
            .minByOrNull { it.host.width.toLong() * it.host.height }
        // Only the tile grid module's wide sliders are drawn by their frame. Around a tall one, the frame is
        // empty and as large as the slider, so the slider itself has to be looked up.
        // The grid keeps its other pages in place and just does not draw them, so a slider of another page can lie
        // under the finger as well. A tall one is the first guess. Whichever draws itself then takes over.
        val wideGrid = hit != null && NativeSystemUiGlass.isGridSlider(hit.host) && hit.host.width > hit.host.height
        val bar = barAt(view, event.x.toInt(), event.y.toInt())
        // A whole card or dialog is not a control.
        if (bar == null && (hit == null || hit.role == LiquidGlassSurfaceRole.PANEL &&
                (hit.scope == LiquidGlassScope.VOLUME || hit.host.height > view.height / 3))
        ) return

        finish()
        val host = bar ?: hit?.host ?: return
        val isSlider = bar != null || hit?.role == LiquidGlassSurfaceRole.SLIDER_TRACK ||
            hit?.role == LiquidGlassSurfaceRole.SLIDER_PROGRESS
        spreads = settings.glassLightSpread
        wanted = settings.sliderSparkles
        sparkles = wanted && isSlider
        reached = null
        tracks.clear()
        surfaces.forEach { if (it.role == LiquidGlassSurfaceRole.SLIDER_TRACK) tracks[it.host] = true }
        dimmed = settings.glassTouchGlow
        root = WeakReference(view)
        pressed = WeakReference(host)
        slider = if (isSlider) WeakReference(host) else null
        sliderView = bar?.let(::WeakReference)
        lastDrawn = SystemClock.uptimeMillis()
        drawnOnce = false
        gridSlider = wideGrid && bar == null
        fades = gridSlider || bar != null && bars[bar] == true
        present.clear()
        bars.keys.forEach {
            if (it.isAttachedToWindow && it.rootView === view && visibleBounds(it)) present.add(WeakReference(it))
        }
        place.setEmpty()
        if (bar != null && visibleBounds(bar)) place.set(visible)
        gestureActive = true
        held = true
        downX = event.x
        downY = event.y
        fingerX = event.x
        fingerY = event.y
        lightX.snapTo(event.x)
        lightY.snapTo(event.y)
        level.snapTo(0f)

        val reach = REACH_DP * density(host)
        visibleBounds(host)
        val area = Rect(visible).apply { inset(-reach.toInt(), -reach.toInt()) }
        near.add(WeakReference(host))
        if (hit != null && hit.host !== host) near.add(WeakReference(hit.host))
        if (sparkles) {
            // Every slider under the finger has to draw itself once, to show which of them is on screen.
            val under = bars.keys.filter { it.isAttachedToWindow && it.rootView === view } +
                surfaces.filter { it.role == LiquidGlassSurfaceRole.SLIDER_TRACK }.map { it.host }
            under.forEach {
                if (visibleBounds(it) && visible.contains(downX.toInt(), downY.toInt()) && near.none { known -> known.get() === it }) {
                    near.add(WeakReference(it))
                }
            }
            visibleBounds(host)
        }
        if (spreads) surfaces.forEach { surface ->
            if (surface.host !== host && visibleBounds(surface.host) && Rect.intersects(visible, area) &&
                near.none { it.get() === surface.host }
            ) near.add(WeakReference(surface.host))
        }
        note("Light spread: ${hit?.scope} ${hit?.role} ${hit?.host?.javaClass?.name} -> ${host.javaClass.name}, ${near.size} surfaces, slider=$isSlider grid=$gridSlider bar=${bar != null} of ${bars.size} fades=$fades")
        armTimeout()
        schedule()
    }

    /**
     * The touch arrived at [view]. The tile grid keeps the sliders of its other pages in place, and those even
     * redraw themselves out of sight, so of several sliders under the finger only this tells the one that shows.
     */
    private fun onReached(view: View) {
        if (!wanted || root?.get() !== view.rootView) return
        val frame = gridFrame(view) ?: return
        if (reached?.get() === frame) return
        reached = WeakReference(frame)
        val wide = frame.width > frame.height
        val bar = if (wide) null else bars.keys.firstOrNull { isInside(it, frame) }
        val next = if (wide) frame.takeIf { tracks.containsKey(it) } else bar
        if (next == null || slider?.get() === next && gridSlider == wide) return
        note("Light spread: the touch is on ${next.javaClass.name} ${next.width}x${next.height}, not on ${pressed?.get()?.javaClass?.name}")
        pressed = WeakReference(next)
        slider = WeakReference(next)
        sliderView = bar?.let(::WeakReference)
        gridSlider = wide
        fades = wide || bars[next] == true
        sparkles = true
        lastDrawn = SystemClock.uptimeMillis()
        drawnOnce = false
        place.setEmpty()
        if (bar != null && visibleBounds(bar)) place.set(visible)
        edge = -1f
        track.setEmpty()
        specks.clear()
        if (near.none { it.get() === next }) near.add(WeakReference(next))
        schedule()
    }

    /** The tile grid's own view around a slider, or null. */
    private fun gridFrame(view: View): View? =
        generateSequence(view) { it.parent as? View }.take(4).firstOrNull { NativeSystemUiGlass.isGridSlider(it) }

    /** A slider of the grid was picked by its place, but the touch went elsewhere: it is on a page that is not shown. */
    private fun dropUnreached() {
        val picked = slider?.get() ?: return
        val frame = gridFrame(picked) ?: return
        if (copies.containsKey(picked) || reached?.get() === frame) return
        note("Light spread: the touch never came to ${picked.javaClass.name} ${picked.width}x${picked.height}")
        slider = null
        sliderView = null
        gridSlider = false
        fades = false
        sparkles = false
        specks.clear()
    }

    private fun onMove(event: MotionEvent) {
        fingerX = event.x
        fingerY = event.y
        val host = pressed?.get() ?: return release()
        if (slider == null) {
            // The gesture became a scroll or a swipe.
            val slop = ViewConfiguration.get(host.context).scaledTouchSlop * 2
            if (hypot(event.x - downX, event.y - downY) > slop) {
                gestureActive = false
                return release()
            }
        } else held = true
        armTimeout()
        schedule()
    }

    private fun release() {
        if (!held) return
        held = false
        handler.removeCallbacks(holdTimeout)
        schedule()
    }

    private fun armTimeout() {
        handler.removeCallbacks(holdTimeout)
        handler.postDelayed(holdTimeout, HOLD_TIMEOUT_MS)
    }

    private fun schedule() {
        if (framePosted) return
        framePosted = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun onFrame(now: Long) {
        framePosted = false
        val dt = if (lastFrameNanos == 0L) 1f / 120f else ((now - lastFrameNanos) / 1e9f).coerceIn(0.001f, 0.05f)
        lastFrameNanos = now
        // The touch has gone all the way down before the next frame.
        if (sparkles) dropUnreached()
        var host = pressed?.get()
        // The slider went away. During a touch its stand-in is about to appear, and afterwards it comes back itself.
        if (!gridSlider && sliderView != null && (host == null || !visibleBounds(host))) {
            host = findStandIn(host)?.also(::moveTo)
            if (host == null) {
                if (!gestureActive || !held) return finish()
                lastFrameNanos = 0L
                return schedule()
            }
        }
        if (host == null || !host.isAttachedToWindow || !host.isShown) return finish()
        if (sparkles && slider != null && !drawnOnce && SystemClock.uptimeMillis() - lastDrawn > 150L) {
            // A slider of a page that is not shown. The finger is on something else.
            note("Light spread: ${host.javaClass.name} is not on screen")
            slider = null
            sliderView = null
            gridSlider = false
            sparkles = false
        }
        val target = if (held) 1f else 0f
        lightX.step(fingerX, dt)
        lightY.step(fingerY, dt)
        level.step(target, dt)
        if (sparkles) runCatching { stepSlider(host, dt) }.onFailure {
            specks.clear()
            note("Light spread: specks failed with $it")
        }
        if (!held && resting()) return finish()
        redraw()
        val still = held && !sparkles && level.restsAt(target, 0.003f, 0.02f) &&
            lightX.restsAt(fingerX, 0.3f, 5f) && lightY.restsAt(fingerY, 0.3f, 5f)
        if (still) lastFrameNanos = 0L else schedule()
    }

    private fun stepSlider(host: View, dt: Float) {
        val density = density(host)
        val fraction = progress(sliderView?.get() ?: host) ?: return noteUnread(host)
        if (!gridSlider) sliderView?.get()?.let(::locate)
        if (track.isEmpty) return
        val length = max(track.width(), track.height()) / density
        val thickness = min(track.width(), track.height()) / density
        val next = fraction * length
        val previous = if (edge < 0f) next else edge
        edge = next
        specks.step(dt, held, next, previous, length, thickness, confined = !fades)
    }

    /**
     * The slider itself, or the stock slider inside a view of the tile grid module. There it lies within a layout
     * of its own, so direct children are not enough.
     */
    private fun progress(view: View, depth: Int = 0): Float? {
        fraction(view)?.let {
            if (depth > 0) sliderView = WeakReference(view)
            return it
        }
        if (view is ViewGroup && depth < 4) for (i in 0 until view.childCount) {
            progress(view.getChildAt(i), depth + 1)?.let { return it }
        }
        return null
    }

    private var unread: WeakReference<View>? = null

    private fun noteUnread(host: View) {
        if (unread?.get() === host) return
        unread = WeakReference(host)
        note("Light spread: no progress in ${host.javaClass.name} ${host.width}x${host.height}")
    }

    private fun fraction(view: View): Float? = runCatching {
        val top = (Reflect.call(view, "getMax") as Number).toFloat()
        val value = (Reflect.call(view, "getProgress") as Number).toFloat()
        if (top > 0f) (value / top).coerceIn(0f, 1f) else null
    }.getOrNull()

    private fun redraw() {
        near.forEach { it.get()?.invalidate() }
        sliderView?.get()?.invalidate()
    }

    private fun finish() {
        redraw()
        near.clear()
        present.clear()
        pressed = null
        slider = null
        sliderView = null
        gridSlider = false
        fades = false
        sparkles = false
        held = false
        level.snapTo(0f)
        edge = -1f
        track.setEmpty()
        specks.clear()
        lastFrameNanos = 0L
        handler.removeCallbacks(holdTimeout)
    }

    /** Whether [host] may be lit right now. Every glass surface asks this in every draw, so it stays cheap. */
    fun reaches(host: View): Boolean =
        pressed != null && !(level.value <= 0.003f && specks.specks.isEmpty()) && root?.get() === host.rootView

    /**
     * Turns the filled part of a grid slider into light that runs out toward its start. Returns the canvas
     * state to restore, or -1 when the fill should look as usual.
     */
    fun beginFill(drawable: Drawable, host: View, canvas: Canvas): Int {
        val bar = drawingBar
        if (bar != null) {
            drawnSurfaces++
            // Only the fill fades. The glass of the track stays whole beneath it.
            return if (drawnSurfaces == 2 && fades && barSurfaces[bar] != 1 && level.value > 0.003f) canvas.saveLayer(null, null) else -1
        }
        if (!sparkles || !gridSlider || slider?.get() !== host) return -1
        if (!NativeSystemUiGlass.isGridSliderFill(host, drawable)) return -1
        val b = drawable.bounds
        return canvas.saveLayer(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), null)
    }

    fun endFill(drawable: Drawable, canvas: Canvas, saved: Int) {
        if (saved < 0) return
        val bar = drawingBar
        if (bar != null) {
            fadeBar(bar, canvas)
            canvas.restoreToCount(saved)
            return
        }
        if (!track.isEmpty && edge >= 0f) fadeFill(canvas, edgePixel())
        canvas.restoreToCount(saved)
    }

    /**
     * The same for a stock slider, whose icon is another view. Should it draw its track and its fill as one
     * surface, both fade together.
     * Call before and after the slider draws itself.
     */
    fun beginBar(view: View, canvas: Canvas): Int {
        bars[view] = true
        // Taken over before its first frame, so that the plain slider never shows in between.
        if (isStandIn(view) || isMissed(view)) moveTo(view)
        if (sliderView?.get() === view) drew()
        if (!lights(view)) return -1
        drawingBar = view
        drawnSurfaces = 0
        if (!fades || level.value <= 0.003f || barSurfaces[view] != 1) return -1
        return canvas.saveLayer(null, null)
    }

    fun endBar(view: View, canvas: Canvas, saved: Int) {
        if (drawingBar === view) {
            drawingBar = null
            val count = drawnSurfaces.coerceIn(1, 2)
            if (barSurfaces.put(view, count) != count) note("Slider surfaces: $drawnSurfaces ${view.javaClass.name}")
        }
        if (saved < 0) return
        fadeBar(view, canvas)
        canvas.restoreToCount(saved)
    }

    private fun fadeBar(view: View, canvas: Canvas) {
        locate(view)
        fraction(view)?.let { fadeFill(canvas, edgePixel(it * max(track.width(), track.height()))) }
    }

    /** Whether [host] belongs to a slider that SystemUI lays over the home screen while the shade goes away. */
    fun isCopy(host: View): Boolean = copies.isNotEmpty() &&
        (host in copies || copies.keys.any { isInside(it, host) || isInside(host, it) })

    /** The home screen is much brighter than the shade, so light over it is weaker. Changes along with the shade. */
    private fun overHome(host: View, inShade: Float, overHome: Float): Float =
        if (isCopy(host)) overHome + (inShade - overHome) * NativeSystemUiGlass.shadeAmount() else inShade

    /** The large slider also takes over from a small one, but it stays in the shade. */
    private fun isLargeSlider(view: View): Boolean =
        generateSequence(view.parent) { it.parent }.take(8).any { it.javaClass.simpleName.contains("Detail") }

    /** Bright at the edge and more and more translucent toward the start, as if the edge gave off the light. */
    private fun fadeFill(canvas: Canvas, at: Float) {
        val strength = level.value.coerceIn(0f, 1f)
        val flat = horizontal()
        val start = if (flat) track.left.toFloat() else track.bottom.toFloat()
        val length = if (flat) at - start else start - at
        if (length < 1f || strength <= 0.003f) return
        fun alpha(value: Float) = (255f * (1f - (1f - value) * strength)).toInt() shl 24
        val colors = intArrayOf(alpha(1f), alpha(0.72f), alpha(0.44f), alpha(0.34f))
        val stops = floatArrayOf(0f, 0.22f, 0.55f, 1f)
        if (flat) {
            fadePaint.shader = LinearGradient(at, 0f, start, 0f, colors, stops, Shader.TileMode.CLAMP)
            canvas.drawRect(start, track.top.toFloat(), at, track.bottom.toFloat(), fadePaint)
        } else {
            fadePaint.shader = LinearGradient(0f, at, 0f, start, colors, stops, Shader.TileMode.CLAMP)
            canvas.drawRect(track.left.toFloat(), at, track.right.toFloat(), start, fadePaint)
        }
    }

    /** Draws a surface of the ROM's own material and the light on it. With glass on, the glass does that. */
    fun aroundPlain(drawable: Drawable, canvas: Canvas, draw: () -> Any?): Any? {
        if (pressed == null) return draw()
        val plain = runCatching { NativeSystemUiGlass.plainSurface(drawable) }.getOrNull() ?: return draw()
        if (!reaches(plain.host) || drawable.alpha < 8) return draw()
        val fill = beginFill(drawable, plain.host, canvas)
        val result = try {
            draw()
        } finally {
            endFill(drawable, canvas, fill)
        }
        if (canvas.isHardwareAccelerated) runCatching {
            val radius = NativeLiquidGlass.stockRadius(plain.host, plain.config, drawable, plain.role)
            if (plainNoted?.get() !== pressed?.get()) {
                plainNoted = pressed
                note("Light spread: on the stock material, ${plain.host.javaClass.name} ${drawable.bounds.width()}x${drawable.bounds.height()} corner=$radius")
            }
            drawOver(drawable, plain.host, canvas, radius, LiquidGlassScope.CONTROL_CENTER, plain.role)
        }.onFailure { ModuleDebugLog.w(TAG, "Light over a stock surface failed", it) }
        return result
    }

    private var plainNoted: WeakReference<View>? = null

    /** Light over a glass surface that has just been drawn. */
    fun drawOver(drawable: Drawable, host: View, canvas: Canvas, radius: Float, scope: LiquidGlassScope, role: LiquidGlassSurfaceRole) {
        if (scope != LiquidGlassScope.CONTROL_CENTER && scope != LiquidGlassScope.VOLUME) return
        val bounds = drawable.bounds
        if (role == LiquidGlassSurfaceRole.SLIDER_TRACK && isMissedGrid(host)) {
            note("Light spread moves to the wide slider ${host.width}x${host.height}")
            pressed = WeakReference(host)
            slider = WeakReference(host)
            sliderView = null
            gridSlider = true
            fades = true
            edge = -1f
            track.setEmpty()
            specks.clear()
        }
        val isFill = role == LiquidGlassSurfaceRole.SLIDER_PROGRESS || gridSlider && slider?.get() === host &&
            NativeSystemUiGlass.isGridSliderFill(host, drawable)
        if (spreads && !isFill && !(drawingBar != null && drawnSurfaces >= 2)) drawLight(drawable, host, canvas, bounds, radius)
        if (!sparkles || !gridSlider || slider?.get() !== host) return
        // Track and fill are separate surfaces of one view, and the fill covers the track.
        drew()
        if (!isFill) {
            track.set(bounds)
            trackRadius = radius
        }
        drawSparkles(host, canvas, filledSide = isFill)
    }

    /** Light over a stock slider, which draws its track and its fill by itself. */
    fun drawOverSlider(view: View, canvas: Canvas) {
        if (view !in bars) bars[view] = false
        if (sliderView?.get() === view) drew()
        if (!lights(view)) return
        locate(view)
        drawSparkles(view, canvas, filledSide = null, fraction(view))
    }

    private fun lights(view: View): Boolean = sparkles && !gridSlider && sliderView?.get() === view &&
        !(level.value <= 0.003f && specks.specks.isEmpty())

    /** Finds the shape of a stock slider inside its view. */
    private fun locate(view: View) {
        track.setEmpty()
        val stock = runCatching { Reflect.call(view, "getBackgroundRect") as? Rect }.getOrNull()
        if (stock != null && !stock.isEmpty) track.set(stock)
        else runCatching { Reflect.call(view, "copyBackgroundRect", track) }
        if (track.isEmpty) track.set(0, 0, view.width, view.height)
        val capsule = min(track.width(), track.height()) * 0.5f
        trackRadius = runCatching { Reflect.call(view, "getCurBackgroundRadius") as? Float }.getOrNull()
            ?.takeIf { it > 0f }?.coerceAtMost(capsule) ?: capsule
    }

    private fun barAt(root: View, x: Int, y: Int): View? = bars.keys
        .filter { it.isAttachedToWindow && it.rootView === root && visibleBounds(it) && visible.contains(x, y) }
        .filterNot(::isInWideSlider)
        .minByOrNull { it.width.toLong() * it.height }

    /** A wide slider of the tile grid draws itself and never the stock slider inside, which stands upright in it. */
    private fun isInWideSlider(view: View): Boolean = generateSequence(view.parent as? View) { it.parent as? View }
        .take(4).any { it.width > it.height && NativeSystemUiGlass.isGridSlider(it) }

    /**
     * SystemUI shows another slider during the touch: a copy over the home screen for brightness, or a large
     * one after a long press. It is the one that was not there before. The panel's other sliders may still count
     * as visible while the panel fades, so they must not be taken for it.
     */
    private fun isStandIn(view: View): Boolean = gestureActive && held && !gridSlider && slider != null &&
        sliderView?.get() !== view && root?.get() === view.rootView && present.none { it.get() === view } &&
        visibleBounds(view)

    /**
     * A slider drawn under the finger while the one that should carry the light draws nothing. That one is hidden
     * in a way its own state does not tell, so the one on screen is the right one. The light redraws its slider in
     * every frame, which makes a short silence a sure sign.
     */
    private fun isMissed(view: View): Boolean {
        if (!gestureActive || !held || slider == null || !sparkles || reached != null) return false
        if (sliderView?.get() === view || root?.get() !== view.rootView) return false
        // The stock slider inside a wide one of the tile grid is not the slider that shows.
        if (slider?.get()?.let { isInside(view, it) } == true && gridSlider) return false
        if (SystemClock.uptimeMillis() - lastDrawn < SILENCE_MS) return false
        return visibleBounds(view) && visible.contains(downX.toInt(), downY.toInt())
    }

    /** The same for a wide slider of the tile grid. */
    private fun isMissedGrid(host: View): Boolean {
        if (!gestureActive || !held || gridSlider || slider == null || !sparkles || reached != null) return false
        if (host.width <= host.height) return false
        if (SystemClock.uptimeMillis() - lastDrawn < SILENCE_MS || !NativeSystemUiGlass.isGridSlider(host)) return false
        return root?.get() === host.rootView && visibleBounds(host) && visible.contains(downX.toInt(), downY.toInt())
    }

    private fun drew() {
        lastDrawn = SystemClock.uptimeMillis()
        drawnOnce = true
    }

    private fun findStandIn(old: View?): View? {
        val window = root?.get() ?: return null
        return bars.keys.firstOrNull {
            it !== old && it.isAttachedToWindow && it.rootView === window && visibleBounds(it) &&
                (Rect.intersects(visible, place) || present.none { known -> known.get() === it })
        }
    }

    private fun moveTo(next: View) {
        val old = sliderView?.get()
        // A copy of the same size carries on with the same specks. In a larger one they would be out of place.
        val same = old != null && abs(old.width - next.width) <= old.width / 8 && abs(old.height - next.height) <= old.height / 8
        pressed = WeakReference(next)
        slider = WeakReference(next)
        sliderView = WeakReference(next)
        drew()
        gridSlider = false
        fades = bars[next] == true
        if (same && present.none { it.get() === next } && !isLargeSlider(next)) copies[next] = true
        note("Light spread moves to ${next.javaClass.name} ${next.width}x${next.height}, same=$same copy=${next in copies}")
        near.add(WeakReference(next))
        if (!same) {
            specks.clear()
            edge = -1f
        }
        locate(next)
        schedule()
    }

    private fun drawLight(drawable: Drawable, host: View, canvas: Canvas, bounds: Rect, radius: Float) {
        val strength = level.value.coerceIn(0f, 1f)
        if (strength <= 0.003f) return
        val shader = obtainShader() ?: return
        val density = density(host)
        host.getLocationInWindow(location)
        val x = lightX.value - location[0] - bounds.left
        val y = lightY.value - location[1] - bounds.top
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val reach = REACH_DP * density
        if (hypot(max(max(-x, x - w), 0f), max(max(-y, y - h), 0f)) > reach) return
        val target = pressed?.get()
        val own = target === host || target != null && (isInside(target, host) || isInside(host, target))
        // The other touch light already brightens the pressed control itself.
        // A strong wash over a slider would drown its specks.
        val face = when {
            !own -> 0.42f
            slider != null -> overHome(host, 0.16f, 0.06f)
            dimmed -> 0.22f
            else -> 0.5f
        }
        shader.setFloatUniform("uSize", w, h)
        shader.setFloatUniform("uCorner", radius.coerceIn(0f, min(w, h) * 0.5f))
        shader.setFloatUniform("uLight", x, y, LIGHT_HEIGHT_DP * density)
        shader.setFloatUniform("uReach", reach)
        shader.setFloatUniform("uRim", RIM_DP * density)
        shader.setFloatUniform("uFace", face * strength)
        shader.setFloatUniform("uEdge", (if (own) 0.75f else 0.95f) * strength)
        lightPaint.shader = shader
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.drawRect(0f, 0f, w, h, lightPaint)
        canvas.restore()
    }

    private fun horizontal() = track.width() >= track.height()

    /** Where the filled part ends, in the slider's own pixels. Vertical sliders fill from the bottom. */
    private fun edgePixel(px: Float = edge * (slider?.get()?.let(::density) ?: 0f)): Float =
        if (horizontal()) track.left + px else track.bottom - px

    /** [filledSide] limits drawing to one side of the edge, or null for both. [now] is newer than the last step. */
    private fun drawSparkles(view: View, canvas: Canvas, filledSide: Boolean?, now: Float? = null) {
        if (track.isEmpty || edge < 0f) return
        val density = density(view)
        val at = if (now != null) edgePixel(now * max(track.width(), track.height())) else edgePixel()
        val strength = level.value.coerceIn(0f, 1f)
        val flat = horizontal()
        val saved = canvas.save()
        clip.rewind()
        clip.addRoundRect(
            track.left.toFloat(), track.top.toFloat(), track.right.toFloat(), track.bottom.toFloat(),
            trackRadius, trackRadius, Path.Direction.CW,
        )
        canvas.clipPath(clip)
        if (filledSide != null) {
            val before = if (flat) filledSide else !filledSide
            val cut = at.toInt()
            if (flat) canvas.clipRect(if (before) track.left else cut, track.top, if (before) cut else track.right, track.bottom)
            else canvas.clipRect(track.left, if (before) track.top else cut, track.right, if (before) cut else track.bottom)
        }
        if (strength > 0.003f) {
            // Strong light on a fill that is already white saturates into a band with a hard end.
            if (gridSlider) drawEdgeGlow(canvas, at, -34f * density, 0.55f * strength, flat)
            drawEdgeGlow(canvas, at, 24f * density, overHome(view, 0.28f, 0.16f) * strength, flat)
        }
        for (speck in specks.specks) {
            val along = speck.along * density
            val across = speck.across * density
            val x = if (flat) track.left + along else track.left + across
            val y = if (flat) track.top + across else track.bottom - along
            val alpha = (speck.alpha * 255f).toInt().coerceIn(0, 255)
            if (speck.size > 0.55f) {
                speckPaint.color = (alpha / 5 shl 24) or 0xFFFFFF
                canvas.drawCircle(x, y, speck.size * density * 2.2f, speckPaint)
            }
            speckPaint.color = (alpha shl 24) or 0xFFFFFF
            canvas.drawCircle(x, y, speck.size * density, speckPaint)
        }
        canvas.restoreToCount(saved)
    }

    /** [reach] is measured along the filling direction, so a negative one lies inside the filled part. */
    private fun drawEdgeGlow(canvas: Canvas, at: Float, reach: Float, alpha: Float, flat: Boolean) {
        val color = ((alpha * 255f).toInt().coerceIn(0, 255) shl 24) or 0xFFFFFF
        val end = if (flat) at + reach else at - reach
        val from = min(at, end)
        val to = max(at, end)
        if (flat) {
            glowPaint.shader = LinearGradient(at, 0f, end, 0f, color, 0xFFFFFF, Shader.TileMode.CLAMP)
            canvas.drawRect(from, track.top.toFloat(), to, track.bottom.toFloat(), glowPaint)
        } else {
            glowPaint.shader = LinearGradient(0f, at, 0f, end, color, 0xFFFFFF, Shader.TileMode.CLAMP)
            canvas.drawRect(track.left.toFloat(), from, track.right.toFloat(), to, glowPaint)
        }
    }

    private fun obtainShader(): RuntimeShader? {
        if (shader == null && !shaderFailed) shader = runCatching { RuntimeShader(GlassPointLightShader) }.onFailure {
            shaderFailed = true
            ModuleDebugLog.e(TAG, "Light spread shader compile failed", it)
        }.getOrNull()
        return shader
    }

    private fun density(view: View) = view.resources.displayMetrics.density.coerceAtLeast(1f)

    /** Fills [visible]. False for a view that nobody can see. */
    private fun visibleBounds(host: View): Boolean {
        if (!host.isShown || !host.getGlobalVisibleRect(visible)) return false
        var alpha = 1f
        var view: View? = host
        while (view != null) {
            // The tile grid hides its other pages with the transition alpha and leaves them where they are.
            alpha *= view.alpha * view.transitionAlpha
            view = view.parent as? View
        }
        return alpha > 0.05f
    }

    private fun isInside(view: View, ancestor: View): Boolean =
        generateSequence(view.parent) { it.parent }.any { it === ancestor }
}
