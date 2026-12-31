package dev.glass.soundbar

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws Control Center surfaces with the mochi glass optics. The shade backdrop is reduced once into
 * smaller and smoother levels. Each surface hands its part of them to one shader. RenderNodes with
 * an effect keep their own texture, so an unchanged surface costs nothing but the final copy.
 */
internal object MochiGlassEngine {
    private const val TAG = "GlassSoundbar"
    /** How long the last shared picture may stand in while the shade fades out or changes pages. */
    private const val HOLD_MS = 400L
    /** How long a tile may wait for the shade's first blurred frame. It normally takes about 50 ms. */
    private const val WAIT_MS = 250L
    /** By then a surface's own blur has certainly appeared. It took three frames on a OnePlus 15. */
    private const val OWN_BLUR_MS = 70L
    // The shade backdrop is already blurred, so one texel per dp is enough.
    private const val SCALE = 1f
    /** The most that any surface asks for, so that no larger tile makes them all be recorded again. */
    private const val KEPT_LODS = 6

    /** Everything about a surface that the caller already resolved. Lengths are pixels. */
    data class Surface(
        val width: Float,
        val height: Float,
        val radius: Float,
        val density: Float,
        val dark: Boolean,
        val thickness: Float,
        val strength: Float,
        val look: MochiLook,
        val tint: FloatArray,
        val amount: Float,
        val glow: GlassGlow,
        val adaptive: Boolean = false,
        val lightLabels: Boolean = false,
        val milky: Boolean = false,
        val cornerWeight: Float = 0f,
        val tiltLight: Boolean = false,
        val materialize: Boolean = false,
    ) {
        fun with(look: MochiLook = this.look, amount: Float = this.amount) =
            copy(look = look, amount = amount)
    }

    private class Nodes {
        val glass = RenderNode("MochiGlass")
        val direct = RenderNode("MochiDirect")
        var directInput: MochiGlassInput? = null
        var lastShared = 0L
        var host: WeakReference<android.view.View>? = null
        var missingSince = 0L
        var lastMissing = 0L
        var ownSince = 0L
        var lastOwn = 0L
        val matrix = Matrix()
        var captured = false
        var input: MochiGlassInput? = null
        var levelKey: List<Int>? = null
        /** The size of the glass texture. It may be larger than the surface, see [MochiGlassOptics.textureSize]. */
        var textureWidth = 0
        var textureHeight = 0

        fun discard() {
            glass.discardDisplayList()
            direct.discardDisplayList()
            directInput = null
            captured = false
            input = null
            levelKey = null
            textureWidth = 0
            textureHeight = 0
        }
    }

    private val nodes = WeakHashMap<Drawable, Nodes>()
    private val scrimMatrix = Matrix()
    private val scrimRect = RectF()
    @Volatile private var failed = false
    private val reported = HashSet<String>()

    private val downShader by lazy { RuntimeShader(MochiDownShader) }
    private val glassShader by lazy { RuntimeShader(MochiGlassShader) }
    private val directShader by lazy { RuntimeShader(MochiGlassDirectShader) }

    fun prewarm() {
        runCatching { downShader; glassShader; directShader }.onFailure(::fail)
    }

    private fun fail(error: Throwable) {
        failed = true
        ModuleDebugLog.e(TAG, "Mochi glass engine disabled; using the ColorGlass engine", error)
    }

    @Volatile private var shadeAmount = 1f

    /** In 24 steps, so that a slow drag does not rebuild every tile for changes nobody can see. */
    private fun materialized(amount: Float): Float {
        val t = (amount / 0.7f).coerceIn(0f, 1f)
        return (t * t * (3f - 2f * t) * 24f).roundToInt() / 24f
    }

    /** The shade opens or closes. Tiles do not always redraw for that by themselves. */
    fun onShadeAmount(amount: Float, redraw: Boolean) {
        val changed = materialized(amount) != materialized(shadeAmount)
        shadeAmount = amount
        if (redraw && changed) invalidateShown()
    }

    /** Redraws every visible surface that looked into the shade backdrop recently. */
    fun invalidateShown() = nodes.values.forEach { state ->
        if (state.captured) state.host?.get()?.takeIf { it.isShown }?.postInvalidateOnAnimation()
    }

    /**
     * Returns false when the caller should draw with the regular engine. Shade surfaces look into the
     * shared backdrop. Others, such as the volume panel, only have their own blur, which [drawOwnBlur] draws.
     */
    fun draw(
        drawable: Drawable, canvas: Canvas, host: android.view.View, bounds: Rect, scope: LiquidGlassScope,
        surface: Surface, drawOwnBlur: (Canvas) -> Unit,
    ): Boolean {
        if (failed) return false
        if (scope == LiquidGlassScope.CONTROL_CENTER && GlassLightField.isCopy(host)) {
            return drawOverHome(drawable, canvas, host, bounds, scope, surface, drawOwnBlur)
        }
        val backdrop = if (scope.usesCapturedScrim) {
            NativeSystemUiGlass.capturedBackdrop(host, bounds, scope, scrimMatrix, scrimRect)
        } else null
        if (scope == LiquidGlassScope.CONTROL_CENTER) GlassFrameLog.attach(host)
        if (backdrop == null && scope == LiquidGlassScope.CONTROL_CENTER) NativeSystemUiGlass.recoverScrimBackdrop(host)
        val state = nodes.getOrPut(drawable) { Nodes() }
        if (state.host?.get() !== host) state.host = WeakReference(host)
        val shared = if (surface.materialize) materialized(shadeAmount) else 1f
        if (surface.tiltLight && backdrop != null) GlassTiltLight.request(host)
        return runCatching {
            // The tile's own blur amount sinks to zero and then reads as full, which would flash at the end.
            // The shared picture already fades with the shade, so the optics stay constant here.
            val drawn = backdrop != null && drawGlass(state, canvas, bounds, surface.with(amount = shared), backdrop) ||
                backdrop == null && scope.usesCapturedScrim && drawHeld(state, canvas, bounds, host)
            if (backdrop != null && drawn) state.lastShared = SystemClock.uptimeMillis()
            // With the shade open, a surface without its backdrop is a card in a window of its own, such as the
            // torch control growing out of its tile. Waiting would hide the whole animation.
            if (!drawn && scope == LiquidGlassScope.CONTROL_CENTER && !NativeSystemUiGlass.isShadeBackdropShown() &&
                waitsForShade(state)
            ) {
                // Keep drawing, so that a shade without a backdrop still gets its tiles.
                host.postInvalidateDelayed(32L)
                return@runCatching true
            }
            if (!drawn) drawDirect(state, canvas, bounds, surface, drawOwnBlur)
            val report = "$scope ${if (drawn) "shared backdrop" else "own blur"}"
            if (reported.add(report)) ModuleDebugLog.i(TAG, "Mochi glass drawing: $report ${bounds.width()}x${bounds.height()}")
            true
        }.onFailure(::fail).getOrDefault(false)
    }

    /**
     * A slider that stays over the home screen while the shade goes away under it. Its own blur takes some frames
     * to appear, so it is drawn from the start. The shared picture lies on top and leaves together with the shade.
     */
    private fun drawOverHome(
        drawable: Drawable, canvas: Canvas, host: android.view.View, bounds: Rect, scope: LiquidGlassScope,
        surface: Surface, drawOwnBlur: (Canvas) -> Unit,
    ): Boolean = runCatching {
        val state = nodes.getOrPut(drawable) { Nodes() }
        if (state.host?.get() !== host) state.host = WeakReference(host)
        val now = SystemClock.uptimeMillis()
        if (now - state.lastOwn > 300L) state.ownSince = now
        state.lastOwn = now
        drawDirect(state, canvas, bounds, surface, drawOwnBlur)
        val ready = now - state.ownSince >= OWN_BLUR_MS
        if (!ready) host.postInvalidateOnAnimation()
        val t = ((NativeSystemUiGlass.shadeAmount() - 0.3f) / 0.65f).coerceIn(0f, 1f)
        val share = if (ready) t * t * (3f - 2f * t) else 1f
        if (share > 0.01f) {
            val backdrop = NativeSystemUiGlass.capturedBackdrop(host, bounds, scope, scrimMatrix, scrimRect)
            val saved = if (share > 0.995f) canvas.save() else canvas.saveLayerAlpha(
                bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(),
                (share * 255f).roundToInt(),
            )
            try {
                if (backdrop != null && drawGlass(state, canvas, bounds, surface.with(amount = 1f), backdrop)) state.lastShared = now
                else drawHeld(state, canvas, bounds, host)
            } finally {
                canvas.restoreToCount(saved)
            }
        }
        true
    }.onFailure(::fail).getOrDefault(false)

    /**
     * When the shade opens, its first frames have no backdrop yet. The tile's own blur would appear there at
     * full strength and then jump to the shared one, which is still almost transparent.
     */
    private fun waitsForShade(state: Nodes): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - state.lastMissing > 150L) state.missingSince = now
        state.lastMissing = now
        return now - state.missingSince < WAIT_MS
    }

    /**
     * The shade drops its backdrop slightly before the tiles are gone. Changing to the tile's own blur for
     * those last frames is a visible flicker, so the previous picture is drawn once more.
     */
    private fun drawHeld(state: Nodes, canvas: Canvas, bounds: Rect, host: android.view.View): Boolean {
        if (!state.captured || !state.glass.hasDisplayList()) return false
        if (SystemClock.uptimeMillis() - state.lastShared > HOLD_MS) return false
        // Nothing else may ask for another frame once the shade stands still.
        host.postInvalidateDelayed(HOLD_MS)
        val node = state.glass
        node.setPosition(bounds.left, bounds.top, bounds.left + node.width, bounds.top + node.height)
        canvas.save()
        canvas.clipRect(bounds)
        canvas.drawRenderNode(node)
        canvas.restore()
        return true
    }

    /**
     * The node holds the surface's own blur at its real size and place, exactly like the regular engine.
     * ColorOS reads the blur position from there, so it must not sit in a scaled or nested node.
     */
    private fun drawDirect(state: Nodes, canvas: Canvas, bounds: Rect, surface: Surface, drawOwnBlur: (Canvas) -> Unit) {
        // A custom blur radius already applies to the surface's own blur.
        val s = if (surface.look.blur == null) surface else surface.with(look = surface.look.copy(blur = 0.5f))
        val node = state.direct
        node.setPosition(bounds.left, bounds.top, bounds.right, bounds.bottom)
        val target = node.beginRecording(bounds.width(), bounds.height())
        try {
            target.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
            drawOwnBlur(target)
        } finally {
            node.endRecording()
        }
        val input = directInput(s)
        if (state.directInput != input) {
            node.setRenderEffect(directEffect(input))
            state.directInput = input
        }
        canvas.drawRenderNode(node)
    }

    private fun directInput(s: Surface) = input(
        s, left = 0f, top = 0f, backWidth = ceil(s.width).toInt(), backHeight = ceil(s.height).toInt(),
        validWidth = s.width, validHeight = s.height,
        maxLod = MochiGlassOptics.maxLod(min(s.width, s.height) / s.density, s.thickness, s.density), scale = s.density,
        seesOutside = false,
    )

    private fun directEffect(input: MochiGlassInput): RenderEffect {
        for ((name, values) in MochiGlassOptics.uniforms(input)) directShader.setFloatUniform(name, values)
        return RenderEffect.createRuntimeShaderEffect(directShader, "content")
    }

    /** Glass for a view whose blurred background arrives as the effect's input, such as app drawer buttons. */
    fun contentEffect(surface: Surface): RenderEffect? {
        if (failed) return null
        val s = if (surface.look.blur == null) surface else surface.with(look = surface.look.copy(blur = 0.5f))
        return runCatching {
            directEffect(directInput(s)).also {
                if (reported.add("content effect")) {
                    ModuleDebugLog.i(TAG, "Mochi glass drawing: view background ${s.width.toInt()}x${s.height.toInt()}")
                }
            }
        }.onFailure(::fail).getOrNull()
    }

    private fun input(
        s: Surface, left: Float, top: Float, backWidth: Int, backHeight: Int,
        validWidth: Float, validHeight: Float, maxLod: Int, scale: Float, seesOutside: Boolean = true,
    ): MochiGlassInput {
        val density = s.density
        val glowScale = 0.85f * if (s.dark) 0.22f else 0.30f
        return MochiGlassInput(
            width = s.width / density, height = s.height / density, radius = s.radius / density, density = density,
            dark = s.dark, thickness = s.thickness, strength = s.strength, tint = s.tint.toList(), amount = s.amount,
            originX = left / density, originY = top / density,
            backWidth = backWidth, backHeight = backHeight, validWidth = validWidth, validHeight = validHeight,
            maxLod = maxLod, scale = scale,
            pressX = s.glow.x / density, pressY = s.glow.y / density,
            press = (s.glow.strength / glowScale).coerceIn(0f, 1f),
            look = s.look, seesOutside = seesOutside, adaptive = s.adaptive,
            lightLabels = s.lightLabels,
            milky = s.milky,
            cornerWeight = s.cornerWeight,
            lightX = if (s.tiltLight) GlassTiltLight.x else MochiGlassInput.LIGHT_X,
            lightY = if (s.tiltLight) GlassTiltLight.y else MochiGlassInput.LIGHT_Y,
        )
    }

    private fun drawGlass(state: Nodes, canvas: Canvas, bounds: Rect, s: Surface, backdrop: RenderNode): Boolean {
        val density = s.density
        val shortEdge = min(s.width, s.height) / density
        val pad = MochiGlassOptics.reach(shortEdge, s.look.refraction) * density
        // Never look past the backdrop. Empty pixels there would turn into black edges.
        val left = max(-pad, scrimRect.left)
        val top = max(-pad, scrimRect.top)
        val right = min(s.width + pad, scrimRect.right)
        val bottom = min(s.height + pad, scrimRect.bottom)
        val toTexel = SCALE / density
        val validWidth = (right - left) * toTexel
        val validHeight = (bottom - top) * toTexel
        if (validWidth < 4f || validHeight < 4f) return false

        val maxLod = MochiGlassOptics.maxLod(shortEdge, s.thickness, SCALE, s.look.blur)
        val align = 1 shl maxLod
        val backWidth = (ceil(validWidth).toInt() + align - 1) / align * align
        val backHeight = (ceil(validHeight).toInt() + align - 1) / align * align

        val input = input(s, left, top, backWidth, backHeight, validWidth, validHeight, maxLod, SCALE)
        capture(state, input, left, top, toTexel, backdrop)

        if (state.input != input || !state.glass.hasDisplayList()) {
            for ((name, values) in MochiGlassOptics.uniforms(input)) glassShader.setFloatUniform(name, values)
            state.glass.setRenderEffect(RenderEffect.createRuntimeShaderEffect(glassShader, "content"))
            state.input = input
        }
        state.glass.setPosition(
            bounds.left, bounds.top, bounds.left + state.textureWidth, bounds.top + state.textureHeight,
        )
        canvas.save()
        canvas.clipRect(bounds)
        canvas.drawRenderNode(state.glass)
        canvas.restore()
        return true
    }

    private fun capture(state: Nodes, g: MochiGlassInput, left: Float, top: Float, toTexel: Float, backdrop: RenderNode) {
        scrimMatrix.postTranslate(-left, -top)
        scrimMatrix.postScale(toTexel, toTexel)
        val shared = shared.getOrPut(backdrop) { SharedLevels() }
        val rebuilt = shared.prepare(backdrop, toTexel, g.maxLod)
        val key = listOf(g.backWidth, g.backHeight, g.maxLod, shared.generation)
        // Changes inside the backdrop reach this node by themselves. Only its placement needs a new recording.
        if (!rebuilt && state.captured && state.levelKey == key && state.matrix == scrimMatrix && state.glass.hasDisplayList()) return
        // The detail window grows out of its tile and changes size in every frame. The shader ends at the surface,
        // so spare room in the texture is never seen, and most of those frames can use the same texture again.
        val width = MochiGlassOptics.textureSize(
            max(ceil(g.width * g.density).toInt(), MochiGlassOptics.atlasWidth(g.backWidth, g.maxLod)), state.textureWidth,
        )
        val height = MochiGlassOptics.textureSize(
            max(ceil(g.height * g.density).toInt(), MochiGlassOptics.atlasHeight(g.backHeight)), state.textureHeight,
        )
        GlassFrameLog.onRecorded(width, height, width != state.textureWidth || height != state.textureHeight)
        state.textureWidth = width
        state.textureHeight = height
        val canvas = state.glass.beginRecording(width, height)
        try {
            canvas.save()
            canvas.clipRect(0, 0, g.backWidth, g.backHeight)
            canvas.concat(scrimMatrix)
            canvas.drawRenderNode(backdrop)
            canvas.restore()
            var x = 0f
            for (i in 1..g.maxLod) {
                val size = (1 shl i).toFloat()
                canvas.save()
                canvas.translate(x, g.backHeight + 2f)
                canvas.clipRect(0, 0, g.backWidth shr i, g.backHeight shr i)
                // From a shared level to the backdrop, to this surface, and down to the surface's own level.
                levelMatrix.setScale(size / toTexel, size / toTexel)
                levelMatrix.postConcat(scrimMatrix)
                levelMatrix.postScale(1f / size, 1f / size)
                canvas.concat(levelMatrix)
                canvas.drawRenderNode(shared.levels[i])
                canvas.restore()
                x += (g.backWidth shr i) + 2f
            }
        } finally {
            state.glass.endRecording()
        }
        state.matrix.set(scrimMatrix)
        state.captured = true
        state.levelKey = key
    }

    private val levelMatrix = Matrix()
    private val shared = WeakHashMap<RenderNode, SharedLevels>()

    /**
     * The whole backdrop at one texel per dp, and its smaller and smoother levels. Every surface takes its part
     * from here. Building these for each tile meant well over a hundred render passes in every frame that moves.
     */
    private class SharedLevels {
        /** Index 0 is the full size. These keep their picture, so drawing one many times costs only the copy. */
        val levels = ArrayList<RenderNode>()
        private val filters = ArrayList<RenderNode>()
        private var width = 0
        private var height = 0
        private var scale = 0f
        var generation = 0
            private set

        /** Returns whether the levels were recorded again. */
        fun prepare(backdrop: RenderNode, toTexel: Float, maxLod: Int): Boolean {
            val same = width == backdrop.width && height == backdrop.height && scale == toTexel
            if (same && levels.size > maxLod && levels.all { it.hasDisplayList() } && filters.all { it.hasDisplayList() }) return false
            discard()
            width = backdrop.width
            height = backdrop.height
            scale = toTexel
            generation++
            val count = max(maxLod, KEPT_LODS)
            val align = 1 shl count
            val fullWidth = width * toTexel
            val fullHeight = height * toTexel
            val w = (ceil(fullWidth).toInt() + align - 1) / align * align
            val h = (ceil(fullHeight).toInt() + align - 1) / align * align
            while (levels.size <= count) {
                levels.add(RenderNode("MochiLevel${levels.size}").apply { setUseCompositingLayer(true, null) })
                filters.add(RenderNode("MochiFilter${filters.size}").apply { setUseCompositingLayer(true, null) })
            }
            record(levels[0], w, h) {
                it.scale(toTexel, toTexel)
                it.drawRenderNode(backdrop)
            }
            // The first filter is never drawn. It only keeps the two lists alike.
            record(filters[0], 1, 1) {}
            for (i in 1..count) {
                record(filters[i], w shr i, h shr i) {
                    it.scale(0.5f, 0.5f)
                    it.drawRenderNode(levels[i - 1])
                }
                // Pixels past the backdrop are empty. The first level replaces them with the last valid ones.
                val validX = if (i == 1) floor(fullWidth * 0.5f) else (w shr i).toFloat()
                val validY = if (i == 1) floor(fullHeight * 0.5f) else (h shr i).toFloat()
                downShader.setFloatUniform("uValid", max(0.5f, validX - 0.5f), max(0.5f, validY - 0.5f))
                filters[i].setRenderEffect(RenderEffect.createRuntimeShaderEffect(downShader, "content"))
                // An effect may run again for every clip it is drawn with. A plain layer around it never does.
                record(levels[i], w shr i, h shr i) { it.drawRenderNode(filters[i]) }
            }
            return true
        }

        fun discard() {
            levels.forEach { it.discardDisplayList() }
            filters.forEach { it.discardDisplayList() }
        }

        private inline fun record(node: RenderNode, w: Int, h: Int, draw: (Canvas) -> Unit) {
            node.setPosition(0, 0, w, h)
            val canvas = node.beginRecording(w, h)
            try {
                draw(canvas)
            } finally {
                node.endRecording()
            }
        }
    }

    private var backdropShader: RuntimeShader? = null
    private var backdropFailed = false

    /** Glass as the backdrop effect of a ColorOS node, or null when the regular engine should draw it. */
    fun backdropEffect(s: Surface): RenderEffect? {
        if (backdropFailed) return null
        return runCatching {
            val shader = backdropShader ?: RuntimeShader(MochiGlassBackdropShader).apply {
                // Stock materials start from identity; the ROM supplies the real values.
                setFloatUniform("uMatrix", floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
                setFloatUniform("uMatrixParams", 1f, 1f, 0f, 0f)
            }.also { backdropShader = it }
            // The ROM image has the size of the window, but it is black outside the node.
            for ((name, values) in MochiGlassOptics.uniforms(directInput(s))) shader.setFloatUniform(name, values)
            RenderEffect.createRuntimeShaderEffect(shader, PlatformBackdropInput).also {
                if (reported.add("backdrop node")) {
                    ModuleDebugLog.i(TAG, "Mochi glass drawing: backdrop node ${s.width.toInt()}x${s.height.toInt()}")
                }
            }
        }.onFailure {
            backdropFailed = true
            ModuleDebugLog.e(TAG, "Mochi backdrop glass disabled; using the ColorGlass engine", it)
        }.getOrNull()
    }

    fun release(drawable: Drawable) {
        nodes.remove(drawable)?.discard()
    }

    fun discardDisplayLists() {
        nodes.values.forEach { it.discard() }
        shared.values.forEach { it.discard() }
    }
}
