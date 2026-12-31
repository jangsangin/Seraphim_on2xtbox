package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaneFlightPathTest {
    @Test fun leavesAheadAndReturnsFromBehind() {
        assertEquals(0f, PlaneFlightPath.at(0f), 0f)
        assertEquals(-1f, PlaneFlightPath.at(PlaneFlightPath.OUT_MS - 0.01f), 0.001f)
        assertEquals(1f, PlaneFlightPath.at(PlaneFlightPath.OUT_MS), 0.001f)
        assertEquals(0f, PlaneFlightPath.at(PlaneFlightPath.TOTAL_MS), 0f)
    }

    @Test fun knowsTheTileByNameOrLabel() {
        assertTrue(PlaneFlightPath.isPlane("airplane AirplaneModeTile null", ""))
        assertTrue(PlaneFlightPath.isPlane("null null null", "비행기 모드"))
        assertTrue(!PlaneFlightPath.isPlane("wifi OplusWifiTile wifi", "WLAN"))
    }

    @Test fun neverTurnsBack() {
        var before = 0f
        var ms = 1f
        while (ms < PlaneFlightPath.TOTAL_MS) {
            val at = PlaneFlightPath.at(ms)
            // The jump from ahead to behind happens out of sight.
            assertTrue(at <= before || before < -0.95f && at > 0.95f)
            before = at
            ms += 1f
        }
    }
}
