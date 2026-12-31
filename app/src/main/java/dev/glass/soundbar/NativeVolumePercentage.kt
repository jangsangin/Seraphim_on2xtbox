package dev.glass.soundbar

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import kotlin.math.roundToInt

/**
 * Draws a compact translucent percentage pill at the top inside each vertical
 * OplusVolumeSeekBar (volume panel) and OplusQsVerticalSeekBar (Control Center).
 */
internal object NativeVolumePercentage {
    internal enum class ControlCenterSliderKind { VOLUME, BRIGHTNESS }

    private const val THIN_WIDTH_DP = 16f
    private const val FULL_WIDTH_DP = 36f
    private const val THIN_MIN_SCALE = 0.80f
    private const val THIN_MIN_ALPHA_FACTOR = 0.70f
    private const val BASE_TEXT_SIZE_DP = 11f
    private const val MIN_TEXT_SIZE_DP = 8.5f
    private const val TOP_INSET_DP = 7f
    private const val HORIZONTAL_MARGIN_DP = 2f
    private const val PILL_PAD_H_DP = 5.5f
    private const val PILL_PAD_V_DP = 2.5f
    private const val PILL_BG_ALPHA = 122
    private const val TEXT_ALPHA = 235

    private val tmpRect by lazy(LazyThreadSafetyMode.NONE) { Rect() }
    private val pillRect by lazy(LazyThreadSafetyMode.NONE) { RectF() }
    private val fontMetrics by lazy(LazyThreadSafetyMode.NONE) { Paint.FontMetrics() }
    private val pillPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
    }
    private val textPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
        }
    }

    internal fun computePercent(progress: Int, max: Int): Int? {
        if (max <= 0) return null
        val clamped = progress.coerceIn(0, max)
        return ((clamped.toLong() * 100L) / max.toLong()).toInt().coerceIn(0, 100)
    }

    internal fun thinProgress(capsuleWidthPx: Float, density: Float): Float {
        if (density <= 0f) return 1f
        val widthDp = capsuleWidthPx / density
        return ((FULL_WIDTH_DP - widthDp) / (FULL_WIDTH_DP - THIN_WIDTH_DP)).coerceIn(0f, 1f)
    }

    internal fun pillScale(capsuleWidthPx: Float, density: Float): Float =
        1f - (1f - THIN_MIN_SCALE) * thinProgress(capsuleWidthPx, density)

    internal fun effectiveAlpha(capsuleWidthPx: Float, density: Float, opacity: Float): Float =
        (1f - (1f - THIN_MIN_ALPHA_FACTOR) * thinProgress(capsuleWidthPx, density)) * opacity.coerceIn(0f, 1f)

    internal fun clampedPillCenterX(
        targetCenterX: Float,
        pillWidth: Float,
        minX: Float,
        maxX: Float,
    ): Float {
        val half = pillWidth * 0.5f
        val minCx = minX + half
        val maxCx = maxX - half
        return if (minCx > maxCx) {
            (minX + maxX) * 0.5f
        } else {
            targetCenterX.coerceIn(minCx, maxCx)
        }
    }

    private fun isExpandedSlider(slider: View): Boolean {
        val activeRoot = NativePanelLayout.activeRoot
        var parent = slider.parent
        var depth = 0
        while (parent != null && depth < 10) {
            if (activeRoot != null && parent === activeRoot) return true
            if (parent is ViewGroup &&
                parent.javaClass.name.contains("RecyclerView") &&
                parent.childCount > 1
            ) {
                return true
            }
            parent = parent.parent
            depth++
        }
        return false
    }

    internal fun classifyControlCenterSlider(vararg hints: String?): ControlCenterSliderKind? {
        for (hint in hints) {
            if (hint.isNullOrBlank()) continue
            when {
                hint.contains("volume", ignoreCase = true) -> return ControlCenterSliderKind.VOLUME
                hint.contains("brightness", ignoreCase = true) -> return ControlCenterSliderKind.BRIGHTNESS
            }
        }
        return null
    }

    private fun resolveControlCenterKind(slider: View): ControlCenterSliderKind? {
        classifyControlCenterSlider(slider.contentDescription?.toString())?.let { return it }
        var parent = slider.parent
        var depth = 0
        while (parent is ViewGroup && depth < 6) {
            val toggleViewName = runCatching { Reflect.field(parent, "toggleView")?.javaClass?.name }.getOrNull()
            val logTag = runCatching { Reflect.field(parent, "logTag") as? String }.getOrNull()
            classifyControlCenterSlider(
                toggleViewName,
                logTag,
                parent.contentDescription?.toString(),
                parent.javaClass.name,
            )?.let { return it }
            for (i in 0 until parent.childCount) {
                val child = parent.getChildAt(i) ?: continue
                if (child === slider) continue
                classifyControlCenterSlider(child.javaClass.name, child.contentDescription?.toString())
                    ?.let { return it }
            }
            parent = parent.parent
            depth++
        }
        return null
    }

    internal fun resolvePillTextColor(customColor: Int?, alpha: Float): Int {
        val clamped = alpha.coerceIn(0f, 1f)
        return if (customColor == null) {
            val a = (TEXT_ALPHA * clamped).roundToInt().coerceIn(0, 255)
            (a shl 24) or 0x00FFFFFF
        } else {
            val baseA = (customColor ushr 24) and 0xFF
            val a = (baseA * clamped).roundToInt().coerceIn(0, 255)
            (a shl 24) or (customColor and 0x00FFFFFF)
        }
    }

    fun drawAfter(slider: View, canvas: Canvas) {
        if (!slider.isShown || slider.width <= 0 || slider.height <= 0) return
        val settings = PanelSettings.read(slider.context)
        if (!settings.enabled) return
        val enabled = if (isExpandedSlider(slider)) {
            settings.showExpandedVolumePercentage
        } else {
            settings.showCollapsedVolumePercentage
        }
        if (!enabled) return

        val percent = readPercent(slider) ?: return
        resolveVisualRect(slider, tmpRect)
        if (tmpRect.isEmpty) return

        drawPill(
            slider,
            canvas,
            tmpRect,
            percent,
            settings.volumePercentageOpacity,
            settings.volumePercentageColor,
        )
    }

    fun drawControlCenterSlider(slider: View, canvas: Canvas, drawOriginal: () -> Unit) {
        val settings = PanelSettings.read(slider.context)
        if (!settings.enabled && !settings.lightsWanted) {
            drawOriginal()
            return
        }
        val sliderOpacity = if (settings.enabled) settings.controlCenterSliderOpacity.coerceIn(0f, 1f) else 1f
        val fade = GlassLightField.beginBar(slider, canvas)
        try {
            if (sliderOpacity < 0.999f) {
                val layerAlpha = (sliderOpacity * 255f).roundToInt().coerceIn(0, 255)
                val saveCount = canvas.saveLayerAlpha(null, layerAlpha)
                try {
                    drawOriginal()
                } finally {
                    canvas.restoreToCount(saveCount)
                }
            } else {
                drawOriginal()
            }
        } finally {
            GlassLightField.endBar(slider, canvas, fade)
        }
        GlassLightField.drawOverSlider(slider, canvas)
        drawAfterControlCenterSlider(slider, canvas, settings)
    }

    internal fun drawAfterControlCenterSlider(slider: View, canvas: Canvas, settings: PanelSettings) {
        if (!slider.isShown || slider.width <= 0 || slider.height <= 0) return
        if (!settings.enabled) return
        if (!settings.showControlCenterVolumePercentage && !settings.showControlCenterBrightnessPercentage) return

        val kind = resolveControlCenterKind(slider) ?: return
        val enabled = when (kind) {
            ControlCenterSliderKind.VOLUME -> settings.showControlCenterVolumePercentage
            ControlCenterSliderKind.BRIGHTNESS -> settings.showControlCenterBrightnessPercentage
        }
        if (!enabled) return

        val percent = readPercent(slider) ?: return
        resolveControlCenterRect(slider, tmpRect)
        if (tmpRect.isEmpty) return

        drawPill(
            slider,
            canvas,
            tmpRect,
            percent,
            settings.controlCenterPercentageOpacity,
            settings.controlCenterPercentageColor,
        )
    }

    private fun readPercent(slider: View): Int? {
        val max = (Reflect.call(slider, "getMax") as? Int)
            ?: (Reflect.field(slider, "mMax") as? Int)
            ?: return null
        val progress = (Reflect.call(slider, "getProgress") as? Int)
            ?: (Reflect.field(slider, "mProgress") as? Int)
            ?: return null
        return computePercent(progress, max)
    }

    private fun drawPill(
        slider: View,
        canvas: Canvas,
        rect: Rect,
        percent: Int,
        opacity: Float,
        customTextColor: Int?,
    ) {
        val density = slider.resources.displayMetrics.density.coerceAtLeast(1f)
        val capsuleWidthPx = rect.width().toFloat()
        val scale = pillScale(capsuleWidthPx, density)
        val alpha = effectiveAlpha(capsuleWidthPx, density, opacity)
        if (alpha <= 0.02f) return

        val label = "$percent%"
        val margin = HORIZONTAL_MARGIN_DP * density
        val minX = minOf(0, rect.left) + margin
        val maxX = maxOf(slider.width, rect.right) - margin
        val maxPillWidth = (maxX - minX).coerceAtLeast(0f)
        if (maxPillWidth <= 0f) return

        val padH = PILL_PAD_H_DP * density * scale
        val padV = PILL_PAD_V_DP * density * scale
        var textSizePx = BASE_TEXT_SIZE_DP * density * scale
        textPaint.textSize = textSizePx
        var textWidth = textPaint.measureText(label)
        val availableTextWidth = (maxPillWidth - 2f * padH).coerceAtLeast(0f)
        if (textWidth > availableTextWidth && textWidth > 0f) {
            textSizePx = (textSizePx * (availableTextWidth / textWidth))
                .coerceAtLeast(MIN_TEXT_SIZE_DP * density * scale)
            textPaint.textSize = textSizePx
            textWidth = textPaint.measureText(label)
        }

        textPaint.getFontMetrics(fontMetrics)
        val textHeight = fontMetrics.descent - fontMetrics.ascent
        val pillWidth = (textWidth + 2f * padH).coerceAtMost(maxPillWidth)
        val pillHeight = textHeight + 2f * padV
        val topInset = TOP_INSET_DP * density * scale
        if (rect.height() < pillHeight + topInset * 2f + 24f * density) return

        val cx = clampedPillCenterX(rect.exactCenterX(), pillWidth, minX, maxX)
        val top = rect.top + topInset
        pillRect.set(
            cx - pillWidth * 0.5f,
            top,
            cx + pillWidth * 0.5f,
            top + pillHeight,
        )
        val radius = pillHeight * 0.5f
        val baseline = pillRect.centerY() - (fontMetrics.ascent + fontMetrics.descent) * 0.5f

        pillPaint.color = Color.argb((PILL_BG_ALPHA * alpha).roundToInt().coerceIn(0, 255), 0, 0, 0)
        textPaint.color = resolvePillTextColor(customTextColor, alpha)

        canvas.drawRoundRect(pillRect, radius, radius, pillPaint)
        canvas.drawText(label, cx, baseline, textPaint)
    }

    private fun resolveControlCenterRect(slider: View, out: Rect) {
        out.setEmpty()
        val rect = runCatching { Reflect.call(slider, "getBackgroundRect") as? Rect }.getOrNull()
            ?: runCatching { Reflect.field(slider, "backgroundRect") as? Rect }.getOrNull()
        if (rect != null && !rect.isEmpty) {
            out.set(rect)
        } else {
            out.set(0, 0, slider.width, slider.height)
        }
    }

    private fun resolveVisualRect(slider: View, out: Rect) {
        out.setEmpty()
        val host = Reflect.field(slider, "mMaterialHost")
        val profile = DeviceProfile.current
        if (host != null && profile != null) {
            runCatching { Reflect.call(host, profile.visualBoundsMethod, out) }
        }
        if (out.isEmpty) {
            runCatching { Reflect.call(slider, "copyBackgroundRect", out) }
        }
        if (out.isEmpty) {
            out.set(0, 0, slider.width, slider.height)
        }
    }
}
