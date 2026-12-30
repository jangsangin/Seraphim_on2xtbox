package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.math.sqrt

class GlassTouchMotionTest {
    private fun settle(motion: GlassTouchMotion, w: Float, h: Float): Int {
        for (frame in 1..600) if (motion.step(1f / 120f, w, h)) return frame
        error("Motion never settled")
    }

    @Test fun effectsAreOffByDefaultAndRoundTrip() {
        val defaults = PanelSettings()
        assertFalse(defaults.glassContinuousCorners || defaults.glassTouchGlow || defaults.glassPressDeform)
        assertFalse(defaults.effectiveOpticalParams().continuousCorners)
        val on = defaults.copy(glassContinuousCorners = true, glassTouchGlow = true, glassPressDeform = true)
        assertEquals(on, PanelSettingsJson.decode(PanelSettingsJson.encode(on)).getOrThrow())
        for (feature in LiquidGlassFeature.entries) {
            assertTrue(on.forFeature(feature).effectiveOpticalParams().continuousCorners)
        }
        assertFalse(on.effectiveOpticalParams().encode().contains("ontinuous"))
    }

    @Test fun pressSettlesThenReturnsToRest() {
        val motion = GlassTouchMotion(3f, glowEnabled = true, deformEnabled = true)
        motion.press(150f, 30f, 180f, 180f)
        settle(motion, 180f, 180f)
        assertEquals(GlassTouchMotion.PRESSED_SCALE, motion.pressScale, 0.001f)
        assertTrue(motion.offsetX > 0f && motion.offsetY < 0f)
        val glow = motion.glow(night = false)
        assertEquals(150f, glow.x, 0.5f)
        assertEquals(30f, glow.y, 0.5f)
        assertTrue(glow.strength > motion.glow(night = true).strength)
        motion.release()
        settle(motion, 180f, 180f)
        assertEquals(1f, motion.pressScale, 0.001f)
        assertEquals(0f, motion.offsetX, 0.1f)
        assertSame(GlassGlow.NONE, motion.glow(night = false))
    }

    @Test fun disabledPartsStayStill() {
        val glowOnly = GlassTouchMotion(3f, glowEnabled = true, deformEnabled = false)
        glowOnly.press(10f, 10f, 200f, 100f)
        settle(glowOnly, 200f, 100f)
        assertEquals(1f, glowOnly.pressScale, 0f)
        val deformOnly = GlassTouchMotion(3f, glowEnabled = false, deformEnabled = true)
        deformOnly.press(10f, 10f, 200f, 100f)
        settle(deformOnly, 200f, 100f)
        assertSame(GlassGlow.NONE, deformOnly.glow(night = true))
    }

    @Test fun shiftStaysInsideTheParent() {
        assertEquals(3f, GlassTouchMotion.fitShift(9f, 200f, 0.97f, 0f, 0f), 0.001f)
        assertEquals(-3f, GlassTouchMotion.fitShift(-9f, 200f, 0.97f, 0f, 0f), 0.001f)
        assertEquals(9f, GlassTouchMotion.fitShift(9f, 200f, 0.97f, 20f, 20f), 0.001f)
        assertEquals(0f, GlassTouchMotion.fitShift(9f, 200f, 1.1f, 0f, 0f), 0.001f)
    }

    @Test fun continuousCornerStaysWithinTheArcAndMeetsItOnTheDiagonal() {
        val r = 84f
        val (extent, n) = LiquidGlassParams.continuousCorner(900f, 600f, r)
        assertEquals(r * 1.528f, extent, 0.01f)
        val diagonal = extent * (1f - 2f.pow(-1f / n))
        assertEquals(r * (1f - sqrt(0.5f)), diagonal, 0.05f)
        for (step in 0..100) {
            // Distance from the top edge at a given distance from the side edge.
            val x = extent * step / 100f
            val curve = extent * (1f - (1f - (1f - x / extent).pow(n)).pow(1f / n))
            val arc = if (x >= r) 0f else r - sqrt(r * r - (r - x) * (r - x))
            assertTrue("x=$x curve=$curve arc=$arc", curve >= arc - 0.05f)
        }
    }

    @Test fun capsulesAndCirclesKeepThePlainArc() {
        for ((w, h, r) in listOf(Triple(180f, 180f, 90f), Triple(600f, 120f, 60f), Triple(100f, 100f, 0f))) {
            assertEquals(0f, LiquidGlassParams.continuousCorner(w, h, r)[0], 0f)
        }
    }
}
