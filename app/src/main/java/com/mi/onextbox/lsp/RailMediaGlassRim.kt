package com.mi.onextbox.lsp

import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.util.Log
import android.view.View
import com.mi.onextbox.lsp.SoftLightGlassSettings.Parameter
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.SafeModeRuntime

/**
 * The Backdrop glass rim on the rail's stock media card (리노, 12-14: "앨범아트 위에 글라스 테두리만").
 * The card keeps its own artwork background; near its edge the card's own pixels are refracted the way
 * Kyant AndroidLiquidGlass lens(12dp, 24dp, depthEffect, chromaticAberration) does, with its
 * Highlight.Default rim on top. Only with the Backdrop glass style and the control centre scene selected.
 */
internal object RailMediaGlassRim {
    private const val TAG = "ControlCentreGrid"
    private const val KEY = 0x6f6e6267 // View tag key for the layout listener.
    @Volatile private var logged = false

    private const val SHADER = """
uniform shader content;
uniform float2 size;
uniform float2 origin;
uniform float radius;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float2 light;
uniform float highlight;
uniform float rimWidth;

float sdRoundedRect(float2 coord, float2 halfSize, float r) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(r));
    return length(max(cornerCoord, 0.0)) - r + min(max(cornerCoord.x, cornerCoord.y), 0.0);
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float r) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(r));
    float2 side = float2(coord.x < 0.0 ? -1.0 : 1.0, coord.y < 0.0 ? -1.0 : 1.0);
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        float2 c = max(cornerCoord, 0.0);
        float l = length(c);
        return side * (l > .0001 ? c / l : (cornerCoord.x >= cornerCoord.y ? float2(1, 0) : float2(0, 1)));
    }
    return side * (cornerCoord.x >= cornerCoord.y ? float2(1, 0) : float2(0, 1));
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centered = coord - origin - halfSize;
    float r = min(radius, min(halfSize.x, halfSize.y));
    float sd = sdRoundedRect(centered, halfSize, r);
    half4 base = content.eval(coord);
    if (sd > 0.0 || -sd >= max(refractionHeight, rimWidth * 2.0)) return base;
    float gradRadius = min(r * 1.5, min(halfSize.x, halfSize.y));
    float2 normal = gradSdRoundedRect(centered, halfSize, gradRadius);
    half4 color = base;
    if (-sd < refractionHeight && refractionAmount > 0.0) {
        float x = 1.0 - -sd / refractionHeight;
        float d = (1.0 - sqrt(max(0.0, 1.0 - x * x))) * refractionAmount;
        float lc = length(centered);
        float2 grad = normal + (lc > .0001 ? centered / lc : float2(0.0));
        float lg = length(grad);
        grad = lg > .0001 ? grad / lg : normal;
        float2 refracted = coord - d * grad;
        float2 dispersed = -d * grad * ((centered.x * centered.y) / (halfSize.x * halfSize.y));
        half4 red = content.eval(refracted + dispersed);
        half4 orange = content.eval(refracted + dispersed * (2.0 / 3.0));
        half4 yellow = content.eval(refracted + dispersed * (1.0 / 3.0));
        half4 green = content.eval(refracted);
        half4 cyan = content.eval(refracted - dispersed * (1.0 / 3.0));
        half4 blue = content.eval(refracted - dispersed * (2.0 / 3.0));
        half4 purple = content.eval(refracted - dispersed);
        color = half4(
            (red.r + orange.r + yellow.r) / 3.5 + purple.r / 7.0,
            orange.g / 7.0 + (yellow.g + green.g + cyan.g) / 3.5,
            (cyan.b + blue.b + purple.b) / 3.0,
            0.0);
        // Keep the card's own coverage (its rounded corners), as the refracted samples lie inside it.
        color.rgb *= base.a / max(.001, (red.a + orange.a + yellow.a + green.a + cyan.a + blue.a + purple.a) / 7.0);
        color.a = base.a;
    }
    float rim = 1.0 - smoothstep(rimWidth * .5, rimWidth * 1.5 + .5, -sd);
    float intensity = pow(abs(dot(normal, light)), 2.0);
    color.rgb += half3(.5 * intensity * rim * highlight) * color.a;
    return color;
}
"""

    private class Config(val height: Float, val amount: Float, val shine: Float, val lightX: Float, val lightY: Float)

    private fun config(view: View): Config? {
        if (SafeModeRuntime.blocked || !SoftLightGlassSettings.enabledXposed()) return null
        val profile = SoftLightGlassSettings.Profile("com.android.systemui")
        if (profile.materialStyle != SoftLightGlassSettings.BACKDROP || !profile.selected(SoftLightGlassSettings.Scene.CONTROL)) return null
        val strength = profile[Parameter.STRENGTH]
        if (strength <= 0f) return null
        val density = view.resources.displayMetrics.density
        var lx = -.4f + profile.lampX
        var ly = -.6f + profile.lampY
        val l = kotlin.math.hypot(lx, ly)
        if (l > .0001f) { lx /= l; ly /= l } else { lx = -.7071f; ly = -.7071f }
        // The card is full of controls: use the catalog's button lens (12dp, 24dp), not the panel one.
        return Config(12f * density * profile[Parameter.WIDTH], 24f * density * profile[Parameter.REFRACTION] * strength,
            profile[Parameter.SHINE] * strength, lx, ly)
    }

    private fun radius(view: View): Float {
        val outline = Outline()
        runCatching { view.outlineProvider?.getOutline(view, outline) }
        val r = outline.radius
        return if (r > 0f) r else 32f * view.resources.displayMetrics.density
    }

    /** The card's drawn shape: on device (12-14) the stock card's surface is a child inset in the item view. */
    private class Shape(val left: Float, val top: Float, val width: Float, val height: Float, val radius: Float, val owner: String)

    private fun shape(card: View): Shape {
        val origin = IntArray(2).also(card::getLocationInWindow)
        var best: View? = null
        var bestArea = 0
        val candidates = StringBuilder()
        fun visit(view: View) {
            if (view !== card && view.background != null && view.isShown && view.width >= card.width * .7f) {
                val area = view.width * view.height
                candidates.append(view.javaClass.simpleName).append(' ').append(view.width).append('x').append(view.height).append("; ")
                if (area > bestArea) { best = view; bestArea = area }
            }
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(card)
        val surface = best ?: return Shape(0f, 0f, card.width.toFloat(), card.height.toFloat(), radius(card), "item")
        val at = IntArray(2).also(surface::getLocationInWindow)
        if (!logged) ModernHookRuntime.log(Log.INFO, TAG, "Rail media: glass rim surfaces $candidates", null)
        return Shape((at[0] - origin[0]).toFloat(), (at[1] - origin[1]).toFloat(), surface.width.toFloat(),
            surface.height.toFloat(), radius(surface), surface.javaClass.simpleName)
    }

    /** Applies or clears the rim on the stock card, following its size. */
    @JvmStatic fun attach(card: View) {
        if (card.getTag(KEY) == null) {
            val listener = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or_, ob ->
                if (r - l != or_ - ol || b - t != ob - ot) update(v)
            }
            card.setTag(KEY, listener)
            card.addOnLayoutChangeListener(listener)
        }
        update(card)
    }

    /** Re-reads the glass settings (call when the panel shows). */
    @JvmStatic fun update(card: View) {
        try {
            val c = config(card)
            if (c == null || card.width <= 0 || card.height <= 0) {
                card.setRenderEffect(null)
                return
            }
            val shape = shape(card)
            val short = minOf(shape.width, shape.height) * .5f
            val shader = RuntimeShader(SHADER)
            shader.setFloatUniform("size", shape.width, shape.height)
            shader.setFloatUniform("origin", shape.left, shape.top)
            shader.setFloatUniform("radius", shape.radius)
            shader.setFloatUniform("refractionHeight", minOf(c.height, short))
            shader.setFloatUniform("refractionAmount", minOf(c.amount, short))
            shader.setFloatUniform("light", c.lightX, c.lightY)
            shader.setFloatUniform("highlight", c.shine)
            shader.setFloatUniform("rimWidth", .5f * card.resources.displayMetrics.density)
            card.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
            if (!logged) {
                logged = true
                ModernHookRuntime.log(Log.INFO, TAG, "Rail media: Backdrop glass rim applied to the stock card " +
                    "${card.width}x${card.height}: ${shape.owner} at ${shape.left},${shape.top} ${shape.width}x${shape.height}, radius ${shape.radius}", null)
            }
        } catch (error: RuntimeException) {
            card.setRenderEffect(null)
            ModernHookRuntime.log(Log.WARN, TAG, "Rail media: Backdrop glass rim unavailable", error)
        }
    }
}
