package dev.glass.soundbar

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
    const val OUT_MS = 320f
    const val IN_MS = 520f
    const val TOTAL_MS = OUT_MS + IN_MS

    /** Whether a tile is the airplane mode tile, by its name in the tile list or else by its label. */
    fun isPlane(name: String, label: String): Boolean =
        name.contains("airplane", ignoreCase = true) || name.contains("flight", ignoreCase = true) ||
            LABELS.any { label.contains(it, ignoreCase = true) }

    private val LABELS = listOf("airplane", "aeroplane", "flight mode", "비행기", "飞行", "飛行", "飛航", "機内", "máy bay", "полёт", "полет")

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

    private val specs = WeakHashMap<View, String>()
    /** The last state that was off (1) or on (2). ColorOS may show the tile as unavailable (0) in between. */
    private val states = WeakHashMap<View, Int>()
    private val flying = WeakHashMap<View, Animator>()
    /** Writes to the LSPosed log. */
    var logger: ((String) -> Unit)? = null
    private var notes = 0

    private fun note(message: String) {
        ModuleDebugLog.i(TAG, message)
        if (notes++ < 140) logger?.invoke(message)
    }

    fun onInit(view: View, tile: Any?) {
        if (tile == null) return
        val spec = runCatching { Reflect.call(tile, "getTileSpec") as? String }.getOrNull()
        // The name in the tile list and the tile's class, whichever of them tells.
        specs[view] = "$spec ${tile.javaClass.simpleName}"
        // A recycled view may belong to another tile now.
        states.remove(view)
    }

    /** Whether the plane was off or on last, read before the stock view takes over the next one. */
    fun lastState(view: View): Int? = states[view]

    /**
     * Called after the stock view took over [state]. Only a change between off and on starts a flight. The stock
     * methods may call each other, so [before] comes from the outermost one.
     */
    fun onState(view: View, state: Any?, animated: Boolean, before: Int?) {
        if (state == null || !isPlane(view, state)) return
        val value = (Reflect.fieldOrNull(state, "state") as? Int) ?: return
        if (value in 1..2) states[view] = value
        if (before == value && value != 0) return
        val settings = PanelSettings.read(view.context)
        val on = settings.lightAllowed && settings.planeFlight
        note("Plane flight: $before -> $value animated=$animated on=$on shown=${view.isShown} ${view.width}x${view.height} ${view.javaClass.simpleName}")
        if (!animated || before == null || value !in 1..2 || !on || !ValueAnimator.areAnimatorsEnabled()) return
        if (!view.isShown || view.width <= 0) return
        // The tile gives its icon holder, and the holder its image. The second hook starts at the holder.
        val first = runCatching { Reflect.call(view, "getIconView") as? View }.getOrNull()
        val second = first?.let { runCatching { Reflect.call(it, "getIconView") as? View }.getOrNull() }
        val holder = if (second != null) first else view
        val icon = second ?: first ?: return note("Plane flight: no icon view in ${view.javaClass.name}")
        fly(view, holder, icon)
    }

    private val seen = HashSet<String>()

    private fun isPlane(view: View, state: Any): Boolean {
        val label = Reflect.fieldOrNull(state, "label")?.toString().orEmpty()
        val name = "${specs[view]} ${Reflect.fieldOrNull(state, "spec")}"
        val plane = PlaneFlightPath.isPlane(name, label)
        if (seen.size < 40 && seen.add(name)) note("Plane flight: tile $name label=$label plane=$plane")
        return plane
    }

    private fun fly(tile: View, holder: View, icon: View) {
        // A second tap during a flight lets the first one finish.
        if (flying[icon] != null) return
        if (icon.width <= 0 || icon.height <= 0) return note("Plane flight: icon has no size")
        // The icon's own holder has the size of the round button. If it is no larger than the icon, the tile is.
        val round = if (min(holder.width, holder.height) > max(icon.width, icon.height) * 5 / 4) holder else tile
        if (round !is ViewGroup) return note("Plane flight: ${round.javaClass.name} holds no icon")
        val place = Rect(0, 0, icon.width, icon.height)
        if (runCatching { round.offsetDescendantRectToMyCoords(icon, place) }.isFailure) return
        // The stock icon shrinks and grows again meanwhile, so its scale has to be read anew in every frame.
        fun scale() = icon.scaleX.takeIf { it > 0.05f } ?: 1f
        val restY = icon.translationY
        val radius = min(round.width, round.height) * 0.5f
        val centerX = round.width * 0.5f - place.exactCenterX()
        val centerY = round.height * 0.5f - place.exactCenterY()
        val ahead = radius - centerY + icon.height * 0.5f
        val behind = radius + centerY + icon.height * 0.5f
        var shift = 0f

        // The round button cuts the plane off. Seen from the icon, the button moves the other way.
        val stockProvider = icon.outlineProvider
        val stockClip = icon.clipToOutline
        icon.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val scale = scale()
                val x = view.width * 0.5f + centerX / scale
                val y = view.height * 0.5f + (centerY - shift) / scale
                val r = radius / scale
                outline.setRoundRect((x - r).toInt(), (y - r).toInt(), (x + r).toInt(), (y + r).toInt(), r)
            }
        }
        icon.clipToOutline = true
        val parents = generateSequence(icon.parent as? ViewGroup) { if (it === tile) null else it.parent as? ViewGroup }
            .take(6).map { Triple(it, it.clipChildren, it.clipToPadding) }.toList()
        // The holder keeps the icon in its middle with padding, and would cut the plane off there.
        parents.forEach { (parent) ->
            parent.clipChildren = false
            parent.clipToPadding = false
        }

        val animator = ValueAnimator.ofFloat(0f, PlaneFlightPath.TOTAL_MS)
        animator.duration = PlaneFlightPath.TOTAL_MS.toLong()
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener {
            val at = PlaneFlightPath.at(it.animatedValue as Float)
            shift = if (at < 0f) at * ahead else at * behind
            // An animation matrix does not move this icon on ColorOS.
            icon.translationY = restY + shift
            icon.invalidateOutline()
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                flying.remove(icon)
                icon.translationY = restY
                icon.outlineProvider = stockProvider
                icon.clipToOutline = stockClip
                parents.forEach { (parent, children, padding) ->
                    parent.clipChildren = children
                    parent.clipToPadding = padding
                }
            }
        })
        flying[icon] = animator
        note("Plane flight: takes off, icon=${icon.width}x${icon.height} ${icon.javaClass.simpleName} scale=${scale()} button=${round.width}x${round.height}")
        animator.start()
    }
}
