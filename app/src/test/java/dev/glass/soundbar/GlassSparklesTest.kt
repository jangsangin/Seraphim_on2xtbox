package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GlassSparklesTest {
    private val dt = 1f / 120f

    @Test fun settingsAreOffByDefaultAndRoundTrip() {
        val defaults = PanelSettings()
        assertFalse(defaults.glassLightSpread || defaults.sliderSparkles || defaults.planeFlight)
        val on = defaults.copy(glassLightSpread = true, sliderSparkles = true, planeFlight = true)
        assertEquals(on, PanelSettings.fromPreferences(
            on.toValues().mapKeys { PanelSettings.PREFIX + it.key } + (PanelSettings.MASTER_KEY to true),
        ))
    }

    @Test fun specksAreBornAtTheWallsAndHeadForTheEdge() {
        for (direction in listOf(-2f, 2f)) {
            val sparkles = GlassSparkles(Random(3))
            var edge = 100f - direction * 20f
            val born = HashMap<GlassSparkles.Speck, Float>()
            repeat(40) {
                sparkles.step(dt, true, edge + direction, edge, 200f, 60f, confined = false)
                edge += direction
                sparkles.specks.forEach { speck -> born.getOrPut(speck) { speck.along } }
            }
            assertTrue(born.values.all { it <= 36f || it >= 164f })
            assertTrue(born.values.any { it <= 36f } && born.values.any { it >= 164f })
            repeat(40) { sparkles.step(dt, true, edge, edge, 200f, 60f, confined = false) }
            val watched = sparkles.specks.filter { it in born }
            assertTrue(watched.isNotEmpty())
            val before = watched.map { kotlin.math.abs(born.getValue(it) - edge) }.average()
            val after = watched.map { kotlin.math.abs(it.along - edge) }.average()
            assertTrue("$before -> $after", after < before * 0.6)
        }
    }

    @Test fun movingGivesOffMoreThanResting() {
        val still = GlassSparkles(Random(1))
        val moving = GlassSparkles(Random(1))
        var edge = 180f
        repeat(60) {
            still.step(dt, true, 180f, 180f, 200f, 60f, confined = false)
            moving.step(dt, true, edge - 2f, edge, 200f, 60f, confined = false)
            edge -= 2f
        }
        assertTrue(still.specks.isNotEmpty())
        assertTrue(moving.specks.size > still.specks.size * 4)
    }

    @Test fun theWallFollowsTheRoundEnd() {
        assertEquals(0f, GlassSparkles.wallInset(30f, 60f, 200f), 0.001f)
        assertEquals(30f, GlassSparkles.wallInset(0f, 60f, 200f), 0.001f)
        assertEquals(30f, GlassSparkles.wallInset(60f, 60f, 200f), 0.001f)
    }

    @Test fun specksStayInsideAndEnd() {
        for (confined in listOf(true, false)) {
            val sparkles = GlassSparkles(Random(2))
            var edge = 0f
            repeat(2_000) {
                val phase = it % 200
                val next = if (phase < 100) phase * 2f else 400f - phase * 2f
                sparkles.step(dt, true, next, edge, 200f, 60f, confined)
                edge = next
                assertTrue(sparkles.specks.size <= GlassSparkles.MAX)
                assertTrue(sparkles.specks.all { s -> s.along in 0f..200f && s.across in 0f..60f && s.alpha in 0f..1f })
                if (confined) assertTrue(sparkles.specks.all { s -> s.along >= edge })
            }
            repeat(300) { sparkles.step(dt, false, edge, edge, 200f, 60f, confined) }
            assertTrue(sparkles.specks.isEmpty())
        }
    }
}
