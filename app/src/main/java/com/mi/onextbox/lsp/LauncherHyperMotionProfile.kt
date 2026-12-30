package com.mi.onextbox.lsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Numbers and formulas ported from OpenMiuiHome (https://github.com/NEORUAA/OpenMiuiHome),
 * Copyright its contributors, GNU AGPL v3.0. This file stays under AGPL v3.0.
 */
internal object LauncherHyperMotionProfile {
    data class SpringSpec(val stiffness: Float, val damping: Float)

    enum class Direction { Opening, Closing }

    /** Only animations between the home screen and an app. Recents and capsules keep the stock motion. */
    fun direction(typeName: String): Direction? = when (typeName) {
        "LAUNCH_FROM_HOME", "PRE_START3_LAUNCH", "LAUNCH_FROM_INTEGRATION" -> Direction.Opening
        "REMOTE_CLOSE_TO_HOME", "PREDICTIVE_BACK_TO_HOME", "REMOTE_CLOSE_TO_INTEGRATION",
        "SWIPE_TO_HOME", "SWIPE_TO_CLIENT_HOME" -> Direction.Closing
        else -> null
    }

    /** Response time in seconds → the stiffness used by the launcher's springs. */
    fun stiffness(response: Double): Float = (2.0 * PI / response).let { (it * it).toFloat() }

    /**
     * @param channel name of the launcher's SpringChannel
     * @param targetY where the icon sits on the screen, 0 = top and 1 = bottom
     * @return null for channels that keep the stock spring (alpha and rotation)
     */
    fun window(channel: String, direction: Direction, targetY: Double, speed: Int): SpringSpec? {
        val center = channel == "RECT_CENTER_X" || channel == "RECT_Y"
        val shape = channel == "RECT_RADIO" || channel == "RECT_RADIUS"
        if (!center && !shape && channel != "RECT_WIDTH") return null
        val y = targetY.coerceIn(0.0, 1.0)
        val (response, damping) = when {
            direction == Direction.Opening -> .30 to 1.1
            shape -> .375 - .025 * y to 1.0
            center -> .45 + .05 * y to .95 - .13 * y
            else -> .45 + .05 * y to .9
        }
        return SpringSpec(stiffness(response / rate(speed)), damping.toFloat())
    }

    fun depthScaleSpring(speed: Int) = SpringSpec(stiffness(.50 / rate(speed)), 1.2f)

    fun depthBlurSpring(direction: Direction, speed: Int) =
        SpringSpec(stiffness((if (direction == Direction.Opening) .30 else .45) / rate(speed)), .95f)

    private fun rate(speed: Int) = speed.coerceIn(50, 200) / 100.0

    /** Exact solution of a damped spring, given its damping ratio and response time. */
    class Spring(damping: Double, response: Double) {
        private val frequency = 2.0 * PI / response
        private val decay = frequency * damping
        private val discriminant = decay * decay - frequency * frequency
        private val rate = sqrt(abs(discriminant))

        fun position(seconds: Float, start: Float, end: Float, velocity: Float): Float =
            start + (end - start) * progress(seconds) + velocity * impulse(seconds)

        fun velocity(seconds: Float, start: Float, end: Float, velocity: Float): Float {
            val impulse = impulse(seconds)
            return (end - start) * (frequency * frequency * impulse).toFloat() +
                velocity * (1f - progress(seconds) - (2 * decay * impulse).toFloat())
        }

        private fun impulse(seconds: Float): Float {
            val t = seconds.toDouble()
            return when {
                rate < 1e-5 -> t * exp(-decay * t)
                discriminant < 0 -> exp(-decay * t) * sin(rate * t) / rate
                else -> (exp((-decay + rate) * t) - exp((-decay - rate) * t)) / (2 * rate)
            }.toFloat()
        }

        private fun progress(seconds: Float): Float {
            val t = seconds.toDouble()
            val remaining = when {
                rate < 1e-5 -> exp(-decay * t) * (1 + decay * t)
                discriminant < 0 -> exp(-decay * t) * (cos(rate * t) + decay / rate * sin(rate * t))
                else -> {
                    val slow = decay - rate
                    val fast = decay + rate
                    (fast * exp(-slow * t) - slow * exp(-fast * t)) / (fast - slow)
                }
            }
            return (1.0 - remaining).toFloat()
        }
    }

    /** One card of the widget stack. Offsets are in dp, tilt in degrees. */
    data class Pose(val x: Float = 0f, val y: Float = 0f, val tilt: Float = 0f, val scale: Float = 1f,
        val blur: Float = 0f, val alpha: Float = 1f) {
        fun toward(end: Pose, t: Float) = Pose(mix(x, end.x, t), mix(y, end.y, t), mix(tilt, end.tilt, t),
            mix(scale, end.scale, t), mix(blur, end.blur, t), mix(alpha, end.alpha, t))
    }

    /** Sizes in dp. [amount] is the strength of tilt and distance, 1 = original. */
    data class StackSize(val width: Float, val height: Float, val screenHeight: Float, val amount: Float = 1f)

    /** A card, and its place in the pile for the drawing order (0 = front). */
    data class PlacedPose(val pose: Pose, val rank: Int)

    /** Second and third card for each widget size. */
    private val front = Pose()
    private fun cards(second: Pose, third: Pose) = listOf(front, second, third)
    private val size2x1 = cards(Pose(2.82f, -5.4f, 3f, .95f, 3f), Pose(-21.27f, 2.22f, -3f, .8f, 5f, .6f))
    private val size2x2 = cards(Pose(6f, -10f, 3f, .95f, 3f), Pose(-12f, 3f, -5f, .91f, 5f, .6f))
    private val size2x3 = cards(Pose(7f, -5f, 3f, .95f, 3f), Pose(-13f, 5f, -5f, .91f, 5f, .6f))
    private val size4x1 = cards(Pose(8.45f, -4.7f, 3f, .95f, 3f), Pose(-44f, -.76f, -3f, .8f, 5f, .6f))
    private val size4x2 = cards(Pose(14.39f, -6f, 3f, .95f, 3f), Pose(-24.48f, 0f, -3f, .91f, 5f, .6f))
    private val size4x4 = cards(Pose(12f, 1.6f, 3f, .94f, 3f), Pose(-17f, 4f, -5f, .9f, 5f, .6f))
    private val otherSize = cards(Pose(22f, -12f, 3f, .95f, 3f), Pose(-13f, 2f, -5f, .91f, 5f, .6f))

    fun stackLayout(spanX: Int, spanY: Int): List<Pose> = when (spanX to spanY) {
        2 to 1 -> size2x1
        2 to 2 -> size2x2
        2 to 3 -> size2x3
        4 to 1 -> size4x1
        4 to 2 -> size4x2
        4 to 4 -> size4x4
        else -> otherSize
    }

    /** Follows the stock scroll position and tells which card lies in front. */
    class Shuffle {
        var front = 0
            private set
        /** How far the front card has been swiped: 0 = resting, 1 = next card, -1 = previous card. */
        var shift = 0f
            private set
        /** 1 = the next card lies right behind the front card, -1 = the previous one does. */
        var direction = 1
            private set

        fun reset(card: Int) { front = card; shift = 0f }

        /** @param position stock scroll position in cards; it wraps around at [count] */
        fun follow(position: Float, count: Int) {
            var step = (position - front - shift) % count
            if (step > count / 2f) step -= count
            if (step < -count / 2f) step += count
            shift += step
            while (abs(shift) >= 1f) {
                direction = if (shift > 0f) 1 else -1
                front = (front + direction).mod(count)
                shift -= direction
            }
            if (abs(shift) < .002f) shift = 0f
            if (shift != 0f) direction = if (shift > 0f) 1 else -1
        }
    }

    /**
     * The pile while it is shuffled. First the front card and the one behind it move apart, then they trade places:
     * the card from behind comes down to the front and the old front card goes to the back of the pile.
     */
    fun stackPose(layout: List<Pose>, size: StackSize, state: Shuffle, card: Int, count: Int, spread: Float): PlacedPose {
        val before = ((card - state.front) * state.direction).mod(count)
        val progress = abs(state.shift)
        val apart = -state.direction * size.height * .9f
        val shown = spread.coerceIn(0f, 1f)
        fun visible(pose: Pose, rank: Int) = if (rank == 0) pose else pose.copy(alpha = pose.alpha * shown)
        if (progress <= LIFT) {
            val pose = restingPose(layout, size, before, apart * progress / LIFT, spread)
            return PlacedPose(visible(pose, before), before)
        }
        val trade = (progress - LIFT) / (1f - LIFT)
        val after = (before - 1).mod(count)
        val offset = apart * (1f - trade)
        val pose = visible(restingPose(layout, size, before, offset, spread), before)
            .toward(visible(restingPose(layout, size, after, offset, spread), after), trade)
        return PlacedPose(pose, after)
    }

    /** Part of a swipe in which the two cards move apart. */
    private const val LIFT = .45f

    /** @param offset how far the front card is pulled, negative = up */
    private fun restingPose(layout: List<Pose>, size: StackSize, rank: Int, offset: Float, spread: Float): Pose {
        if (rank > 2) return Pose(scale = .82f, alpha = 0f)
        val pull = friction(offset, size.screenHeight)
        if (rank == 0) {
            // Up, the front card follows. Down, it only gives way a little while the card behind is drawn out.
            val upward = (.5f - offset / 10f).coerceIn(0f, 1f)
            return Pose(y = pull * (.2f + .8f * upward) + 0f) // + 0f turns -0 into 0
        }
        val style = layout[rank]
        val drawn = when {
            rank == 1 && pull > 0f -> -pull * .8f
            rank == 1 -> pull * .1f
            else -> pull * .01f
        }
        val arm = minOf(size.width, size.height).coerceAtLeast(1f)
        val progress = (abs(pull) / size.height.coerceAtLeast(1f)).coerceAtMost(1.2f)
        val tilt = Math.toDegrees(atan2(arm * tan(Math.toRadians(style.tilt.toDouble())), arm * (1.0 - .095 * progress))).toFloat()
        return Pose(
            x = style.x * spread * size.amount,
            y = style.y * spread * size.amount + drawn,
            tilt = tilt * spread * size.amount,
            scale = 1f - (1f - style.scale) * spread,
            blur = (style.blur - abs(pull) / if (rank == 1) 2000f else 1000f).coerceAtLeast(0f) * spread.coerceIn(0f, 1f),
            alpha = style.alpha,
        )
    }

    private fun friction(distance: Float, extent: Float): Float {
        val limit = extent.coerceAtLeast(1f)
        val part = (distance / limit).coerceIn(-1f, 1f)
        return limit * part * (1f - abs(part) + part * part / 3f)
    }

    private fun mix(from: Float, to: Float, t: Float) = from + (to - from) * t
}
