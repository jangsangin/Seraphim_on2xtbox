package com.mi.onextbox.lsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Cases from OruviaX's LauncherTest (AGPL-3.0, see third_party/oruviax). */
class LauncherFolderDissolveTest {
    @Test fun allFourSpansRestoreToOneCellIncludingRtl() {
        for (x in 1..2) for (y in 1..2) for (rtl in listOf(false, true)) {
            val start = floatArrayOf(if (x == 1 && y == 1) .25f else .61f, 42f, 62f)
            val target = LauncherFolderDissolve.restoreTarget(start, start.copyOf(), x, y, 196f, 36, 40,
                280 * x - 36, 334 * y - 60, 280 * x, 334 * y, rtl)
            assertArrayEquals(floatArrayOf(1f, if (rtl) 280 * x - 232f else 36f, 40f), target, 0f)
        }
    }

    @Test fun workingOrUnknownAnimationsAreLeftAlone() {
        val start = floatArrayOf(.54f, 30f, 40f)
        fun target(end: FloatArray = start, span: Int = 2, size: Float = 188f, top: Int = 22) =
            LauncherFolderDissolve.restoreTarget(start, end, span, 1, size, 18, top, 504, 262, 544, 304, false)
        assertNull(target(floatArrayOf(1f, 18f, 22f)))
        assertNull(target(floatArrayOf(.54f, 31f, 40f)))
        assertNull(target(floatArrayOf(Float.NaN, 30f, 40f)))
        assertNull(target(floatArrayOf(.54f)))
        assertNull(target(span = 3))
        assertNull(target(size = Float.NaN))
        assertNull(target(top = -1))
    }
}
