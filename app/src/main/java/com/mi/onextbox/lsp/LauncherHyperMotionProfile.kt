package com.mi.onextbox.lsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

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
        val blur: Float = 0f, val alpha: Float = 1f)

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

    /**
     * @param depth 0 = front card, 1 = the card right behind it, negative = being pushed away
     * @param spread 0 = collapsed (cards behind are hidden), 1 = fanned out
     * @param amount strength of tilt and distance, 1 = original
     */
    fun stackPose(layout: List<Pose>, depth: Float, spread: Float, amount: Float): Pose {
        // A card that is swiped away fades out once it is half way.
        if (depth <= 0f) return Pose(alpha = 1f - smooth(.45f, .95f, -depth))
        val index = if (depth <= 1f) 0 else 1
        val from = layout[index]
        val to = layout[index + 1]
        val t = (depth - index).coerceAtMost(1f)
        val shown = spread.coerceIn(0f, 1f)
        var alpha = mix(from.alpha, to.alpha, t) * mix(1f, shown, depth.coerceAtMost(1f))
        if (depth > 2f) alpha *= (3f - depth).coerceAtLeast(0f)
        return Pose(
            x = mix(from.x, to.x, t) * spread * amount,
            y = mix(from.y, to.y, t) * spread * amount,
            tilt = mix(from.tilt, to.tilt, t) * spread * amount,
            scale = 1f - (1f - mix(from.scale, to.scale, t)) * spread,
            blur = mix(from.blur, to.blur, t) * shown,
            alpha = alpha,
        )
    }

    private fun mix(from: Float, to: Float, t: Float) = from + (to - from) * t

    private fun smooth(from: Float, to: Float, value: Float): Float {
        val t = ((value - from) / (to - from)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
