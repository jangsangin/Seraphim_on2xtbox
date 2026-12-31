package dev.glass.soundbar

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.min

/** Where the plane is during its flight. */
internal object PlaneFlightPath {
    const val OUT_MS = 270f
    const val IN_MS = 520f
    const val TOTAL_MS = OUT_MS + IN_MS

    /**
     * 0 is the middle of the tile, -1 just out of sight ahead and 1 just out of sight behind. The plane takes
     * off slowly, leaves ahead, and glides in from behind.
     */
    fun at(ms: Float): Float {
        if (ms <= 0f || ms >= TOTAL_MS) return 0f
        if (ms < OUT_MS) {
            val t = ms / OUT_MS
            return -(t * t * (0.6f + 0.4f * t))
        }
        val left = 1f - (ms - OUT_MS) / IN_MS
        return left * left * left
    }
}

/**
 * Lets the plane of the airplane mode tile fly through its tile when the mode changes. The icon points up on
 * ColorOS, so it flies up. It only moves the stock icon view, which keeps drawing itself.
 */
internal object GlassPlaneFlight {
    private const val TAG = "GlassSoundbar"
    private const val SPEC = "airplane"

    private val specs = WeakHashMap<View, String>()
    private val states = WeakHashMap<View, Int>()
    private val flying = WeakHashMap<View, Animator>()
    private var reported = false

    fun onInit(view: View, tile: Any?) {
        val spec = tile?.let { runCatching { Reflect.call(it, "getTileSpec") as? String }.getOrNull() } ?: return
        specs[view] = spec
        // A recycled view may belong to another tile now.
        states.remove(view)
    }

    /** The state a view showed last, read before the stock view takes over the next one. */
    fun lastState(view: View): Int? = states[view]

    /**
     * Called after the stock view took over [state]. Only a change between off and on starts a flight. The stock
     * methods may call each other, so [before] comes from the outermost one.
     */
    fun onState(view: View, state: Any?, animated: Boolean, before: Int?) {
        if (state == null || !isPlane(view, state)) return
        val value = (Reflect.fieldOrNull(state, "state") as? Int) ?: return
        states[view] = value
        if (!animated || before == null || before == value || before !in 1..2 || value !in 1..2) return
        val settings = PanelSettings.read(view.context)
        if (!settings.enabled || !settings.planeFlight || !ValueAnimator.areAnimatorsEnabled()) return
        if (!view.isShown || view.width <= 0) return
        val holder = runCatching { Reflect.call(view, "getIconView") as? View }.getOrNull() ?: return
        val icon = runCatching { Reflect.call(holder, "getIconView") as? View }.getOrNull() ?: return
        fly(view, holder, icon)
    }

    private fun isPlane(view: View, state: Any): Boolean {
        val spec = specs[view] ?: (Reflect.fieldOrNull(state, "spec") as? String) ?: return false
        return spec == SPEC || spec.startsWith("$SPEC,") || spec.startsWith("$SPEC(")
    }

    private fun fly(tile: View, holder: View, icon: View) {
        // A second tap during a flight lets the first one finish.
        if (flying[icon] != null || icon.width <= 0 || icon.height <= 0) return
        // The icon's own holder has the size of the round button. If it is no larger than the icon, the tile is.
        val round = if (min(holder.width, holder.height) > max(icon.width, icon.height) * 5 / 4) holder else tile
        if (round !is ViewGroup) return
        val place = Rect(0, 0, icon.width, icon.height)
        if (runCatching { round.offsetDescendantRectToMyCoords(icon, place) }.isFailure) return
        val scale = icon.scaleX.takeIf { it > 0.05f } ?: 1f
        val radius = min(round.width, round.height) * 0.5f
        val centerX = round.width * 0.5f - place.exactCenterX()
        val centerY = round.height * 0.5f - place.exactCenterY()
        val ahead = radius - centerY + icon.height * scale * 0.5f
        val behind = radius + centerY + icon.height * scale * 0.5f
        var shift = 0f

        // The round button cuts the plane off. Seen from the icon, the button moves the other way.
        val stockProvider = icon.outlineProvider
        val stockClip = icon.clipToOutline
        icon.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val x = view.width * 0.5f + centerX / scale
                val y = view.height * 0.5f + (centerY - shift) / scale
                val r = radius / scale
                outline.setRoundRect((x - r).toInt(), (y - r).toInt(), (x + r).toInt(), (y + r).toInt(), r)
            }
        }
        icon.clipToOutline = true
        val parents = generateSequence(icon.parent as? ViewGroup) { if (it === tile) null else it.parent as? ViewGroup }
            .take(6).filter { it.clipChildren }.toList()
        parents.forEach { it.clipChildren = false }

        val matrix = Matrix()
        val animator = ValueAnimator.ofFloat(0f, PlaneFlightPath.TOTAL_MS)
        animator.duration = PlaneFlightPath.TOTAL_MS.toLong()
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener {
            val at = PlaneFlightPath.at(it.animatedValue as Float)
            shift = if (at < 0f) at * ahead else at * behind
            matrix.setTranslate(0f, shift)
            icon.setAnimationMatrix(matrix)
            icon.invalidateOutline()
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                flying.remove(icon)
                icon.setAnimationMatrix(null)
                icon.outlineProvider = stockProvider
                icon.clipToOutline = stockClip
                parents.forEach { it.clipChildren = true }
            }
        })
        flying[icon] = animator
        if (!reported) {
            reported = true
            ModuleDebugLog.i(TAG, "Plane flight: ${tile.javaClass.name} icon=${icon.width}x${icon.height} button=${round.width}x${round.height}")
        }
        animator.start()
    }
}
