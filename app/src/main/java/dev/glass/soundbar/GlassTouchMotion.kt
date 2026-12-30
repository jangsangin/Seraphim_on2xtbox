// The spring, press deformation and glow curves in this file are adapted from mochi-compose
// (https://github.com/feice11/mochi-compose), Copyright 2026 mochi-compose contributors,
// Apache License 2.0: MochiElastic.kt, MochiPressDeform.kt and MochiGlow.kt. They were rewritten
// for plain Android views: no Compose state, coroutines or modifiers. See NOTICE.

package dev.glass.soundbar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/** One spring axis described the way iOS does it: response in seconds plus a damping ratio. */
internal class TouchSpring(var response: Float, var damping: Float, initial: Float = 0f) {
    var value = initial
        private set
    var velocity = 0f
        private set

    fun snapTo(next: Float) {
        value = next
        velocity = 0f
    }

    fun step(target: Float, dt: Float): Float {
        val omega = 2f * PI.toFloat() / response
        val steps = (dt * 240f).toInt().coerceAtLeast(1)
        val h = dt / steps
        repeat(steps) {
            velocity += ((target - value) * omega * omega - 2f * damping * omega * velocity) * h
            value += velocity * h
        }
        return value
    }

    fun restsAt(target: Float, distance: Float, speed: Float): Boolean =
        abs(value - target) < distance && abs(velocity) < speed
}

/** Glow values handed to the shader. Position is in the glass surface's own pixels. */
internal data class GlassGlow(val x: Float, val y: Float, val radius: Float, val strength: Float) {
    companion object {
        val NONE = GlassGlow(0f, 0f, 0f, 0f)
    }
}

/** Animates one touched surface. Coordinates are pixels inside the deformed view. */
internal class GlassTouchMotion(
    private val density: Float,
    private val glowEnabled: Boolean,
    private val deformEnabled: Boolean,
) {
    private val glowX = TouchSpring(0.32f, 0.78f)
    private val glowY = TouchSpring(0.32f, 0.78f)
    private val glowRadius = TouchSpring(0.6f, 1f)
    private val glowLevel = TouchSpring(0.2f, 1f)
    private val scale = TouchSpring(0.24f, 0.62f, 1f)
    private val shiftX = TouchSpring(0.3f, 0.7f)
    private val shiftY = TouchSpring(0.3f, 0.7f)

    private var fingerX = 0f
    private var fingerY = 0f
    var held = false
        private set

    val pressScale: Float get() = scale.value
    val offsetX: Float get() = shiftX.value
    val offsetY: Float get() = shiftY.value

    fun press(x: Float, y: Float, width: Float, height: Float) {
        fingerX = x
        fingerY = y
        held = true
        if (glowLevel.value <= 0.001f) {
            glowX.snapTo(x)
            glowY.snapTo(y)
            glowRadius.snapTo(glowRadius(width, height, density) * 0.35f)
        }
    }

    fun move(x: Float, y: Float) {
        fingerX = x
        fingerY = y
    }

    fun release() {
        held = false
    }

    /** Advances every spring. Returns true once nothing moves any more. */
    fun step(dt: Float, width: Float, height: Float): Boolean {
        val radius = glowRadius(width, height, density)
        val level = if (held && glowEnabled) 1f else 0f
        glowX.step(fingerX, dt)
        glowY.step(fingerY, dt)
        glowRadius.step(radius, dt)
        glowLevel.step(level, dt)

        val pressed = held && deformEnabled
        val follow = FOLLOW_DP * density
        val targetScale = if (pressed) PRESSED_SCALE else 1f
        val targetX = if (pressed) follow * tanh(fingerX / max(width * 0.5f, 1f) - 1f) else 0f
        val targetY = if (pressed) follow * tanh(fingerY / max(height * 0.5f, 1f) - 1f) else 0f
        scale.step(targetScale, dt)
        shiftX.step(targetX, dt)
        shiftY.step(targetY, dt)

        val glowRests = glowLevel.restsAt(level, 0.002f, 0.02f) && (!held ||
            glowX.restsAt(fingerX, 0.3f, 5f) && glowY.restsAt(fingerY, 0.3f, 5f) &&
            glowRadius.restsAt(radius, 0.5f, 5f))
        return glowRests && scale.restsAt(targetScale, 0.0005f, 0.01f) &&
            shiftX.restsAt(targetX, 0.05f, 1f) && shiftY.restsAt(targetY, 0.05f, 1f)
    }

    fun glow(night: Boolean): GlassGlow {
        val level = glowLevel.value.coerceIn(0f, 1f)
        if (!glowEnabled || level <= 0.002f) return GlassGlow.NONE
        return GlassGlow(
            glowX.value, glowY.value, glowRadius.value.coerceAtLeast(1f),
            level * 0.85f * if (night) 0.22f else 0.30f,
        )
    }

    companion object {
        const val PRESSED_SCALE = 0.97f
        const val FOLLOW_DP = 3f

        /** Mostly the short edge, so a wide row is not lit from end to end. Tighter than mochi, which lights a whole tile. */
        fun glowRadius(width: Float, height: Float, density: Float): Float =
            (min(width, height) * 0.8f + max(width, height) * 0.1f).coerceIn(40f * density, 160f * density)

        /** Keeps a scaled and shifted edge pair inside the space the parent does not clip. */
        fun fitShift(shift: Float, size: Float, scale: Float, before: Float, after: Float): Float {
            val inset = size * (1f - scale) * 0.5f
            val low = min(-(before + inset), 0f)
            val high = max(after + inset, 0f)
            return shift.coerceIn(low, high)
        }
    }
}
