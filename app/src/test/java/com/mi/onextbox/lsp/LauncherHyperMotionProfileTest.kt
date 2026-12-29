package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.LauncherHyperMotionProfile.Direction
import com.mi.onextbox.lsp.LauncherHyperMotionProfile.Pose
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import com.mi.onextbox.lsp.LauncherHyperMotionProfile as Profile

class LauncherHyperMotionProfileTest {
    private val sizes = listOf(2 to 1, 2 to 2, 2 to 3, 4 to 1, 4 to 2, 4 to 4, 3 to 3)

    @Test fun onlyHomeAndAppRoutesAreChanged() {
        assertEquals(Direction.Opening, Profile.direction("LAUNCH_FROM_HOME"))
        assertEquals(Direction.Closing, Profile.direction("SWIPE_TO_HOME"))
        for (name in listOf("SWIPE_TO_RECENTS", "LAUNCH_FROM_RECENTS", "SWIPE_TO_CAPSULE", "SWIPE_BREAK_LAUNCH"))
            assertNull(name, Profile.direction(name))
    }

    @Test fun windowSpringsKeepAlphaAndRotationStock() {
        assertNull(Profile.window("ALPHA", Direction.Opening, .5, 100))
        assertNull(Profile.window("ROTATION", Direction.Closing, .5, 100))
        val opening = requireNotNull(Profile.window("RECT_WIDTH", Direction.Opening, .5, 100))
        assertEquals(438.6f, opening.stiffness, .1f)
        assertEquals(1.1f, opening.damping, .001f)
        val fast = requireNotNull(Profile.window("RECT_WIDTH", Direction.Opening, .5, 200))
        assertEquals(opening.stiffness * 4, fast.stiffness, .5f)
    }

    @Test fun springReachesItsTargetAndStops() {
        val spring = Profile.Spring(.85, .3)
        var position = 0f
        var velocity = 0f
        repeat(180) {
            val next = spring.position(1 / 60f, position, 1f, velocity)
            velocity = spring.velocity(1 / 60f, position, 1f, velocity)
            position = next
        }
        assertEquals(1f, position, .0001f)
        assertEquals(0f, velocity, .001f)
    }

    @Test fun frontCardIsNeverChangedAndClosedPileShowsOnlyIt() {
        for ((x, y) in sizes) {
            val layout = Profile.stackLayout(x, y)
            for (spread in listOf(0f, .5f, 1f)) assertEquals(Pose(), Profile.stackPose(layout, 0f, spread, 1f))
            for (depth in listOf(1f, 2f)) assertEquals(0f, Profile.stackPose(layout, depth, 0f, 1f).alpha, 0f)
        }
    }

    @Test fun cardsMoveWithoutJumps() {
        for ((x, y) in sizes) {
            val layout = Profile.stackLayout(x, y)
            var previous = Profile.stackPose(layout, -1.2f, 1f, 1f)
            for (index in 1..4400) {
                val pose = Profile.stackPose(layout, -1.2f + index / 1000f, 1f, 1f)
                assertTrue(abs(pose.x - previous.x) < .1f && abs(pose.y - previous.y) < .1f)
                assertTrue(abs(pose.tilt - previous.tilt) < .05f && abs(pose.scale - previous.scale) < .001f)
                assertTrue(abs(pose.alpha - previous.alpha) < .01f && pose.alpha in 0f..1f)
                previous = pose
            }
        }
    }
}
