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

    private val size = Profile.StackSize(160f, 160f, 900f)

    @Test fun restingFrontCardIsNeverChangedAndClosedPileShowsOnlyIt() {
        for ((x, y) in sizes) for (count in 2..5) {
            val layout = Profile.stackLayout(x, y)
            val rest = Profile.Shuffle().apply { reset(1) }
            for (spread in listOf(0f, .5f, 1f)) {
                val front = Profile.stackPose(layout, size, rest, 1, count, spread)
                assertEquals(Pose(), front.pose)
                assertEquals(0, front.rank)
            }
            for (card in 0 until count) if (card != 1)
                assertEquals(0f, Profile.stackPose(layout, size, rest, card, count, 0f).pose.alpha, 0f)
        }
    }

    @Test fun swipingDownDrawsTheCardBehindOutAndPutsTheOldFrontCardLast() {
        val layout = Profile.stackLayout(2, 2)
        val shuffle = Profile.Shuffle().apply { reset(0) }
        shuffle.follow(-.4f, 4)
        val previous = Profile.stackPose(layout, size, shuffle, 3, 4, 1f)
        val front = Profile.stackPose(layout, size, shuffle, 0, 4, 1f)
        assertTrue(previous.pose.y < -60f && previous.pose.alpha == 1f && previous.rank == 1)
        assertTrue(front.pose.y > 0f && front.pose.y < 40f && front.rank == 0)
        // Once they trade places the drawn card lies on top.
        shuffle.follow(-.6f, 4)
        assertEquals(0, Profile.stackPose(layout, size, shuffle, 3, 4, 1f).rank)
        assertEquals(3, Profile.stackPose(layout, size, shuffle, 0, 4, 1f).rank)
        shuffle.follow(-1f, 4)
        assertEquals(3, shuffle.front)
        assertEquals(Pose(), Profile.stackPose(layout, size, shuffle, 3, 4, 1f).pose)
    }

    @Test fun shuffleFollowsTheWrappingScrollPosition() {
        for (count in 2..5) for (direction in listOf(1, -1)) {
            val shuffle = Profile.Shuffle()
            for (index in 1..count * 100) {
                val turn = (direction * index / 100f).mod(count.toFloat())
                shuffle.follow(turn, count)
                assertTrue(abs(shuffle.shift) < 1f)
            }
            assertEquals(0f, abs(shuffle.shift) % 1f, .01f)
            assertEquals(direction, shuffle.direction)
        }
    }

    @Test fun cardsMoveWithoutJumps() {
        for ((x, y) in sizes) for (count in 2..5) for (direction in listOf(1, -1)) {
            val layout = Profile.stackLayout(x, y)
            val shuffle = Profile.Shuffle()
            shuffle.follow(direction * .001f, count)
            shuffle.follow(direction * .003f, count)
            var previous = (0 until count).map { Profile.stackPose(layout, size, shuffle, it, count, 1f).pose }
            for (index in 4..2500) {
                shuffle.follow((direction * index / 1000f).mod(count.toFloat()), count)
                val poses = (0 until count).map { Profile.stackPose(layout, size, shuffle, it, count, 1f).pose }
                poses.zip(previous).forEach { (now, last) ->
                    assertTrue(abs(now.x - last.x) < .5f && abs(now.y - last.y) < 2f)
                    assertTrue(abs(now.tilt - last.tilt) < .2f && abs(now.scale - last.scale) < .01f)
                    assertTrue(abs(now.alpha - last.alpha) < .02f && now.alpha in 0f..1f)
                }
                previous = poses
            }
        }
    }
}
