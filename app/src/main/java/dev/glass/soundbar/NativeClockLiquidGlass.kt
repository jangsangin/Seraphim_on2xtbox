package dev.glass.soundbar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.PowerManager
import android.view.SurfaceControl
import android.view.View
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Renders ColorOS 17 lock screen clock digits (MyCustomizedTextView) as
 * real-time iOS 26 / iOS 27 AGSL Liquid Glass:
 * - 1:1 native-resolution ALPHA_8 glyph mask (zero jaggies)
 * - Exact 2D Euclidean Distance Transform (EDT) bevel SDF + unit outward normals
 * - Cylindrical lens `circleMap` edge refraction + edge-only chromatic dispersion + crisp specular rim
 */
internal object NativeClockLiquidGlass {
    private const val MAX_BEVEL_DIM = 320
    private const val MAX_BEVEL_DP = 28f

    private data class MaskKey(
        val text: String,
        val textSize: Float,
        val width: Int,
        val height: Int,
        val typefaceHash: Int,
    )

    private class DigitState {
        val node = RenderNode("SoundbarClockGlass")
        var blurDrawable: Drawable? = null
        var surfaceControl: SurfaceControl? = null
        var maskKey: MaskKey? = null
        var maskBitmap: Bitmap? = null
        var maskShader: BitmapShader? = null
        var bevelBitmap: Bitmap? = null
        var bevelShader: BitmapShader? = null
        val bevelMatrix = Matrix()
        var maxBevelPx = 84f
        var runtimeShader: RuntimeShader? = null
        var shaderFailed = false
        var lastBlurRadiusPx = -1
        var warmupFrames = 0
    }

    private val states = WeakHashMap<View, DigitState>()
    private val drawing = ThreadLocal<Boolean>()
    private val downsamplePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    @Volatile private var systemUiClassLoader: ClassLoader? = null
    @Volatile private var appContextRef: java.lang.ref.WeakReference<Context>? = null

    fun initClassLoader(loader: ClassLoader) {
        systemUiClassLoader = loader
    }

    private fun resolveAppContext(fallback: Context?): Context? {
        appContextRef?.get()?.let { return it }
        return runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            (activityThread.getDeclaredMethod("currentApplication").invoke(null) as? Context)?.also {
                appContextRef = java.lang.ref.WeakReference(it)
            }
        }.getOrNull() ?: fallback
    }

    private fun isClockTimeText(text: String): Boolean {
        if (text.isEmpty() || text.length > 8) return false
        for (i in text.indices) {
            val c = text[i]
            if (c !in '0'..'9' && c != ':' && c != ' ') return false
        }
        return true
    }

    fun onDraw(view: View, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        if (drawing.get() == true) return false
        if (view !is TextView) return false
        if (!canvas.isHardwareAccelerated || view.width <= 4 || view.height <= 4 || view.alpha <= 0.05f) {
            return false
        }
        val text = view.text?.toString()?.trim()
        if (text.isNullOrEmpty() || !isClockTimeText(text)) return false

        val appContext = resolveAppContext(view.context) ?: return false
        val settings = PanelSettings.read(appContext)
        if (!settings.enabled || !settings.lockscreenLiquidGlass || !settings.lockscreenClockLiquidGlass) return false

        // Keep AOD native to avoid dark blur or burn-in while screen is dozing.
        val pm = runCatching { appContext.getSystemService(PowerManager::class.java) }.getOrNull()
        if (pm != null && !pm.isInteractive) return false

        val state = states.getOrPut(view) { DigitState() }
        if (state.shaderFailed) return false

        // Clear ColorOS clock native effects:
        // - MyCustomizedTextView / DigitalTimeView: any blend layer or RenderEffect
        // - MyCustomizedFrameLayout (clockTimeViewMount): ColorOS 17 GlassEffectHelper (es0)
        //   attaches a region-ID RuntimeShader RenderEffect here that expects grayscale-encoded
        //   text pixels and corrupts full-color AGSL glass into red/white contours.
        // Preserve DigitalTimeContainer's RenderEffect so depth-effect occlusion keeps working.
        clearNativeClockEffects(view)
        var ancestor = view.parent as? View
        var depth = 0
        while (ancestor != null && depth < 8) {
            val simpleName = ancestor.javaClass.simpleName
            if (simpleName == "DigitalTimeView" || simpleName == "MyCustomizedFrameLayout") {
                clearNativeClockEffects(ancestor)
            }
            if (simpleName == "ClockViewRoot") break
            ancestor = ancestor.parent as? View
            depth++
        }

        val surfaceControl = resolveSurfaceControl(view) ?: return false
        val density = view.resources.displayMetrics.density.coerceAtLeast(1f)
        val lockscreenSettings = settings.forFeature(LiquidGlassFeature.LOCKSCREEN)
        val optics = lockscreenSettings.effectiveOpticalParams()
        val blurDrawable = ensureBlurDrawable(view, appContext, state, surfaceControl, optics.blurRadius) ?: return false

        val w = view.width
        val h = view.height
        if (!ensureGlyphShaders(view, state, text, w, h, density, drawOriginal)) return false
        val maskShader = state.maskShader ?: return false
        val bevelShader = state.bevelShader ?: return false

        val shader = state.runtimeShader ?: runCatching {
            RuntimeShader(CLOCK_LIQUID_GLASS_AGSL).also { state.runtimeShader = it }
        }.onFailure {
            state.shaderFailed = true
            ModuleDebugLog.e("GlassSoundbar", "Clock LiquidGlass shader compile failed", it)
        }.getOrNull() ?: return false

        return runCatching {
            val node = state.node
            node.setPosition(0, 0, w, h)
            val rec = node.beginRecording(w, h)
            val prev = drawing.get()
            drawing.set(true)
            try {
                blurDrawable.setBounds(0, 0, w, h)
                blurDrawable.draw(rec)
            } finally {
                drawing.set(prev)
                node.endRecording()
            }

            val isIos27 = settings.glassStyle == LiquidGlassStyle.IOS27
            val tint = computeClockTint(view.currentTextColor, isIos27, lockscreenSettings.shadeOverlayOpacity)
            val minDim = min(w, h).toFloat()
            val bevelPx = (if (isIos27) 14f else 18f) * density
            val refractionPx = (if (isIos27) 18f else 24f) * density * (minDim / (110f * density)).coerceIn(0.55f, 1.25f)

            shader.setInputShader("uMask", maskShader)
            shader.setInputShader("uBevel", bevelShader)
            shader.setFloatUniform("uSize", w.toFloat(), h.toFloat())
            shader.setFloatUniform("uDensity", density)
            shader.setFloatUniform("uMaxBevelPx", state.maxBevelPx)
            shader.setFloatUniform("uBevelPx", bevelPx.coerceAtMost(state.maxBevelPx))
            shader.setFloatUniform("uRefractionPx", refractionPx)
            shader.setFloatUniform("uDispersion", settings.dispersion.coerceIn(0f, 1f))
            shader.setFloatUniform("uSaturation", optics.effectiveSaturation)
            shader.setFloatUniform("uTint", tint[0], tint[1], tint[2], tint[3])
            shader.setFloatUniform("uHighlight", if (settings.borderHighlight) 1f else 0f)
            shader.setFloatUniform("uStyle", if (isIos27) 1f else 0f)

            node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
            canvas.drawRenderNode(node)
            val ready = runCatching {
                Reflect.field(blurDrawable, "hasReceivedFirstUpdate") as? Boolean
            }.getOrNull()
            if (state.warmupFrames < 40 && (ready != true || state.warmupFrames < 4)) {
                state.warmupFrames++
                view.postInvalidateOnAnimation()
            }
            true
        }.onFailure { error ->
            state.shaderFailed = true
            ModuleDebugLog.e("GlassSoundbar", "Clock LiquidGlass draw failed", error)
        }.getOrDefault(false)
    }

    private fun clearNativeClockEffects(target: View) {
        if (target.layerType != View.LAYER_TYPE_NONE) {
            target.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        val currentEffect = runCatching { Reflect.field(target, "mRenderNode")?.let { Reflect.call(it, "hasRenderEffect") } }.getOrNull()
        if (currentEffect != false) {
            runCatching { target.setRenderEffect(null) }
        }
    }

    private fun computeClockTint(textColor: Int, isIos27: Boolean, opacityScale: Float): FloatArray {
        val r = Color.red(textColor) / 255f
        val g = Color.green(textColor) / 255f
        val b = Color.blue(textColor) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val chroma = maxC - minC
        val scale = opacityScale.coerceIn(0f, 2f)
        val baseAlpha = (if (isIos27) 0.10f else 0.14f) * scale
        return if (chroma > 0.22f) {
            floatArrayOf(r, g, b, (baseAlpha + 0.08f).coerceAtMost(0.32f))
        } else {
            floatArrayOf(0.985f, 0.985f, 0.985f, baseAlpha.coerceIn(0f, 0.30f))
        }
    }

    private fun ensureBlurDrawable(
        view: View,
        appContext: Context,
        state: DigitState,
        surfaceControl: SurfaceControl,
        targetRadius: Int,
    ): Drawable? {
        val existing = state.blurDrawable
        if (existing != null && state.surfaceControl === surfaceControl && state.lastBlurRadiusPx == targetRadius) {
            return existing
        }
        return runCatching {
            val loader = systemUiClassLoader ?: view.javaClass.classLoader
            val blurDrawableClass = Class.forName("com.oplus.posteffect.BlurDrawable", false, loader)
            val blurDrawable = blurDrawableClass.getConstructor(
                Context::class.java,
                SurfaceControl::class.java,
            ).newInstance(appContext, surfaceControl) as Drawable
            val blurParamClass = Class.forName("com.oplus.posteffect.BlurParam", false, loader)
            val blurParam = runCatching {
                blurParamClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            }.getOrElse {
                blurParamClass.getConstructor(
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                ).newInstance(targetRadius, 0)
            }
            Reflect.call(blurParam, "setBlurRadius", targetRadius)
            val blurTypeKawase = runCatching {
                blurParamClass.getField("BLUR_TYPE_QUALITY_KAWASE").getInt(null)
            }.getOrDefault(2)
            Reflect.call(blurParam, "setBlurType", blurTypeKawase)
            runCatching {
                val blendParam = Reflect.call(blurParam, "getBlendParam")
                if (blendParam != null) {
                    val modeNone = runCatching {
                        blurParamClass.getField("BLUR_BLEND_MODE_NONE").getInt(null)
                    }.getOrDefault(0)
                    runCatching { Reflect.call(blendParam, "setBlendMode", modeNone) }
                    runCatching { Reflect.call(blendParam, "setMixColor", 0) }
                    runCatching { Reflect.call(blendParam, "setBlendColor", 0) }
                }
            }
            Reflect.call(blurDrawable, "setBlurParams", blurParam)
            runCatching { Reflect.call(blurDrawable, "setPlaceHolderColor", 0) }
            runCatching { Reflect.call(blurDrawable, "setShaderBlendParams", ArrayList<Any>()) }
            runCatching { Reflect.call(blurDrawable, "setGradientStrokeLineParams", null) }
            runCatching { Reflect.call(blurDrawable, "setInnerShadowParams", null) }
            runCatching { Reflect.call(blurDrawable, "setOpticsParams", null) }
            runCatching { Reflect.call(blurDrawable, "setEnableShader", false) }
            blurDrawable.alpha = 255
            // BaseDrawable.getWindowOwnerView() expects callback to be the host View itself.
            blurDrawable.callback = view
            blurDrawable.setVisible(true, false)
            state.blurDrawable = blurDrawable
            state.surfaceControl = surfaceControl
            state.lastBlurRadiusPx = targetRadius
            state.warmupFrames = 0
            blurDrawable
        }.onFailure {
            ModuleDebugLog.w("GlassSoundbar", "Create clock BlurDrawable failed", it)
        }.getOrNull()
    }

    private fun ensureGlyphShaders(
        view: TextView,
        state: DigitState,
        text: String,
        w: Int,
        h: Int,
        density: Float,
        drawOriginal: (Canvas) -> Unit,
    ): Boolean {
        val key = MaskKey(
            text = text,
            textSize = view.textSize,
            width = w,
            height = h,
            typefaceHash = view.typeface?.hashCode() ?: 0,
        )
        if (state.maskShader != null && state.bevelShader != null && state.maskKey == key) {
            return true
        }

        // 1) Full 1:1 native-resolution ALPHA_8 mask for razor-sharp, anti-aliased glyph edges.
        val fullMask = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val maskCanvas = Canvas(fullMask)
        val savedShadowR = view.shadowRadius
        val savedShadowDx = view.shadowDx
        val savedShadowDy = view.shadowDy
        val savedShadowColor = view.shadowColor
        val savedColor = view.currentTextColor
        val prev = drawing.get()
        drawing.set(true)
        try {
            if (savedShadowR > 0f) {
                view.setShadowLayer(0f, 0f, 0f, 0)
            }
            if (Color.alpha(savedColor) < 255) {
                view.paint.alpha = 255
            }
            drawOriginal(maskCanvas)
        } finally {
            if (savedShadowR > 0f) {
                view.setShadowLayer(savedShadowR, savedShadowDx, savedShadowDy, savedShadowColor)
            }
            view.paint.alpha = Color.alpha(savedColor)
            drawing.set(prev)
        }

        // 2) Downsample ALPHA_8 mask for fast exact 2D Euclidean Distance Transform (EDT).
        val scale = min(1f, MAX_BEVEL_DIM.toFloat() / max(w, h).toFloat())
        val bw = max(12, (w * scale).roundToInt())
        val bh = max(12, (h * scale).roundToInt())
        val smallArgb = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val smallCanvas = Canvas(smallArgb)
        smallCanvas.scale(bw.toFloat() / w.toFloat(), bh.toFloat() / h.toFloat())
        smallCanvas.drawBitmap(fullMask, 0f, 0f, downsamplePaint)

        val size = bw * bh
        val pixels = IntArray(size)
        smallArgb.getPixels(pixels, 0, bw, 0, 0, bw, bh)
        smallArgb.recycle()

        // Compute exact 2D squared Euclidean distance to the nearest exterior pixel.
        val inf = 1e12f
        val distSq = FloatArray(size) { i ->
            val a = (pixels[i] ushr 24) and 0xFF
            if (a >= 128) inf else 0f
        }
        edt2d(distSq, bw, bh)

        // Convert to full-resolution pixels and lightly smooth once for silk-smooth bevel normals.
        val pxPerBevelUnit = w.toFloat() / bw.toFloat()
        val distPx = FloatArray(size) { i -> sqrt(max(0f, distSq[i])) * pxPerBevelUnit }
        val smoothDist = FloatArray(size)
        smooth3x3(distPx, smoothDist, bw, bh)

        val maxBevelPx = MAX_BEVEL_DP * density
        val bevelOut = IntArray(size)
        for (y in 0 until bh) {
            val yUp = max(0, y - 1) * bw
            val yMid = y * bw
            val yDn = min(bh - 1, y + 1) * bw
            for (x in 0 until bw) {
                val xL = max(0, x - 1)
                val xR = min(bw - 1, x + 1)
                // Outward normal points from high interior distance toward 0 exterior boundary.
                val gx = (smoothDist[yUp + xL] + 2f * smoothDist[yMid + xL] + smoothDist[yDn + xL]) -
                    (smoothDist[yUp + xR] + 2f * smoothDist[yMid + xR] + smoothDist[yDn + xR])
                val gy = (smoothDist[yUp + xL] + 2f * smoothDist[yUp + x] + smoothDist[yUp + xR]) -
                    (smoothDist[yDn + xL] + 2f * smoothDist[yDn + x] + smoothDist[yDn + xR])
                val len = hypot(gx, gy)
                val nx = if (len > 0.0001f) gx / len else 0f
                val ny = if (len > 0.0001f) gy / len else -1f

                val depthNorm = (distPx[yMid + x] / maxBevelPx).coerceIn(0f, 1f)
                val rByte = (depthNorm * 255f).roundToInt()
                val gByte = ((nx * 0.5f + 0.5f).coerceIn(0f, 1f) * 255f).roundToInt()
                val bByte = ((ny * 0.5f + 0.5f).coerceIn(0f, 1f) * 255f).roundToInt()
                bevelOut[yMid + x] = (0xFF shl 24) or (rByte shl 16) or (gByte shl 8) or bByte
            }
        }

        state.maskBitmap?.recycle()
        state.bevelBitmap?.recycle()

        val bevelBitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        bevelBitmap.setPixels(bevelOut, 0, bw, 0, 0, bw, bh)

        val maskShader = BitmapShader(fullMask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val bevelShader = BitmapShader(bevelBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        state.bevelMatrix.setScale(w.toFloat() / bw.toFloat(), h.toFloat() / bh.toFloat())
        bevelShader.setLocalMatrix(state.bevelMatrix)

        state.maskBitmap = fullMask
        state.maskShader = maskShader
        state.bevelBitmap = bevelBitmap
        state.bevelShader = bevelShader
        state.maxBevelPx = maxBevelPx
        state.maskKey = key
        return true
    }

    /** Exact linear-time 2D Squared Euclidean Distance Transform (Felzenszwalb & Huttenlocher). */
    private fun edt2d(grid: FloatArray, w: Int, h: Int) {
        val maxDim = max(w, h)
        val f = FloatArray(maxDim)
        val d = FloatArray(maxDim)
        val v = IntArray(maxDim)
        val z = FloatArray(maxDim + 1)

        // Pass 1: horizontal rows
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) f[x] = grid[row + x]
            edt1d(f, d, v, z, w)
            for (x in 0 until w) grid[row + x] = d[x]
        }
        // Pass 2: vertical columns
        for (x in 0 until w) {
            for (y in 0 until h) f[y] = grid[y * w + x]
            edt1d(f, d, v, z, h)
            for (y in 0 until h) grid[y * w + x] = d[y]
        }
    }

    private fun edt1d(f: FloatArray, d: FloatArray, v: IntArray, z: FloatArray, n: Int) {
        var k = 0
        v[0] = 0
        z[0] = -1e20f
        z[1] = 1e20f
        for (q in 1 until n) {
            val fq = f[q]
            var s = ((fq + q * q) - (f[v[k]] + v[k] * v[k])) / (2f * (q - v[k]))
            while (s <= z[k]) {
                k--
                s = ((fq + q * q) - (f[v[k]] + v[k] * v[k])) / (2f * (q - v[k]))
            }
            k++
            v[k] = q
            z[k] = s
            z[k + 1] = 1e20f
        }
        k = 0
        for (q in 0 until n) {
            while (z[k + 1] < q) k++
            val dx = q - v[k]
            d[q] = dx * dx + f[v[k]]
        }
    }

    private fun smooth3x3(src: FloatArray, dst: FloatArray, w: Int, h: Int) {
        for (y in 0 until h) {
            val yUp = max(0, y - 1) * w
            val yMid = y * w
            val yDn = min(h - 1, y + 1) * w
            for (x in 0 until w) {
                val xL = max(0, x - 1)
                val xR = min(w - 1, x + 1)
                dst[yMid + x] = (
                    src[yUp + xL] + 2f * src[yUp + x] + src[yUp + xR] +
                        2f * src[yMid + xL] + 4f * src[yMid + x] + 2f * src[yMid + xR] +
                        src[yDn + xL] + 2f * src[yDn + x] + src[yDn + xR]
                    ) * (1f / 16f)
            }
        }
    }

    private fun resolveSurfaceControl(view: View): SurfaceControl? = runCatching {
        val rootView = view.rootView ?: return@runCatching null
        if (!rootView.isAttachedToWindow) return@runCatching null
        val viewRootImpl = runCatching { Reflect.call(rootView, "getViewRootImpl") }.getOrNull()
            ?: runCatching {
                val loader = systemUiClassLoader ?: view.javaClass.classLoader
                val wrapperClass = Class.forName("com.oplus.wrapper.view.View", false, loader)
                val wrapper = wrapperClass.getConstructor(View::class.java).newInstance(rootView)
                Reflect.call(wrapper, "getViewRootImpl")
            }.getOrNull()
            ?: return@runCatching null
        Reflect.call(viewRootImpl, "getSurfaceControl") as? SurfaceControl
    }.getOrNull()

    private const val CLOCK_LIQUID_GLASS_AGSL = """
        uniform shader content;
        uniform shader uMask;
        uniform shader uBevel;
        uniform float2 uSize;
        uniform float uDensity;
        uniform float uMaxBevelPx;
        uniform float uBevelPx;
        uniform float uRefractionPx;
        uniform float uDispersion;
        uniform float uSaturation;
        uniform float4 uTint;
        uniform float uHighlight;
        uniform float uStyle;

        half4 sampleClamped(float2 p) {
            float2 lo = float2(min(1.5, uSize.x * 0.25), min(1.5, uSize.y * 0.25));
            float2 hi = max(uSize - lo, lo);
            return content.eval(clamp(p, lo, hi));
        }

        half4 main(float2 coord) {
            float alpha = float(uMask.eval(coord).a);
            if (alpha <= 0.002) {
                return half4(0.0);
            }

            half4 bv = uBevel.eval(coord);
            float insetPx = float(bv.r) * uMaxBevelPx;
            float2 nRaw = float2(bv.g, bv.b) * 2.0 - 1.0;
            float2 normal = length(nRaw) > 0.001 ? normalize(nRaw) : float2(0.0, -1.0);

            // True iOS 26 / iOS 27 cylindrical lens bevel refraction:
            // Flat & crystal-clear center, optical bending concentrated in the carved edge bevel.
            float bevel = max(uBevelPx, 1.0);
            float rise = 1.0 - clamp(insetPx / bevel, 0.0, 1.0);
            float depth = uRefractionPx * (1.0 - sqrt(max(1.0 - rise * rise, 0.0)));
            float2 shift = -normal * depth;

            half4 base = sampleClamped(coord + shift);
            if (uDispersion > 0.001 && depth > 0.05) {
                float k = uDispersion * mix(0.65, 0.48, uStyle);
                base.r = sampleClamped(coord + shift * (1.0 + k)).r;
                base.b = sampleClamped(coord + shift * (1.0 - k)).b;
            }

            float baseA = float(base.a);
            float3 color = baseA > 0.001 ? float3(base.rgb) / baseA : float3(base.rgb);

            float luma = dot(color, float3(0.2126, 0.7152, 0.0722));
            color = clamp(mix(float3(luma), color, uSaturation), 0.0, 1.0);
            color = mix(color, uTint.rgb, clamp(uTint.a, 0.0, 1.0));

            if (uHighlight > 0.5) {
                float insetDp = insetPx / max(uDensity, 1.0);
                // Dual opposing diagonal specular glints matching LiquidGlassIos27Shader.
                float diag = abs(dot(normal, normalize(float2(-0.68, -0.73))));
                float spec = pow(max(diag, 0.0001), mix(1.9, 2.3, uStyle));

                // Razor-thin crystalline outer hairline + directional rim highlight.
                float rimWidthDp = mix(2.0, 1.5, uStyle);
                float rimMask = smoothstep(rimWidthDp, 0.2, insetDp);
                float hairline = mix(0.16, 0.12, uStyle);
                float rimStrength = mix(0.72, 0.58, uStyle);
                float rimIntensity = (hairline + rimStrength * (0.12 + 0.88 * spec)) * rimMask;

                // Soft inner bevel sheen just inside the hairline.
                float bevelBand = smoothstep(bevel * 0.42, 1.0, insetPx) *
                    (1.0 - smoothstep(1.3 * uDensity, 0.0, insetPx));
                float bevelGlow = mix(0.22, 0.16, uStyle) * (0.20 + 0.80 * spec) * bevelBand;

                float3 rimColor = mix(float3(1.0), uTint.rgb, 0.25);
                color = clamp(color + max(rimColor - color * 0.62, float3(0.0)) * (rimIntensity + bevelGlow), 0.0, 1.0);

                // Subtle bottom-inner optical depth shadow for sculpted 3D glass thickness.
                float shadowDir = max(dot(normal, normalize(float2(0.45, 0.89))), 0.0);
                float innerLip = shadowDir * smoothstep(bevel * 0.35, 0.5 * uDensity, insetPx) * 0.10;
                color = clamp(color - float3(innerLip), 0.0, 1.0);
            }

            return half4(half3(color * alpha), half(alpha));
        }
    """
}
