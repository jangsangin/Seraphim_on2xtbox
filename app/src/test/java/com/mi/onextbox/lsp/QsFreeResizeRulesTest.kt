package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.QsFreeResizeRules.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QsFreeResizeRulesTest {
    private val small = listOf(Size(1, 1), Size(2, 1))

    @Test fun singleSizeSmallTilesGainTheOtherSmallSize() {
        assertEquals(small, QsFreeResizeRules.expandedSizes(Size(1, 1), null))
        assertEquals(small, QsFreeResizeRules.expandedSizes(Size(1, 1), listOf(Size(1, 1))))
        assertEquals(small, QsFreeResizeRules.expandedSizes(Size(2, 1), emptyList()))
    }

    @Test fun oemMultiSizeTilesAndLargeBlocksAreKept() {
        assertNull(QsFreeResizeRules.expandedSizes(Size(2, 2), listOf(Size(2, 2), Size(4, 2)))) // media
        assertNull(QsFreeResizeRules.expandedSizes(Size(2, 1), listOf(Size(4, 1), Size(2, 1))))
        assertNull(QsFreeResizeRules.expandedSizes(Size(2, 2), listOf(Size(2, 2))))            // sliders
        assertNull(QsFreeResizeRules.expandedSizes(Size(1, 2), null))
        assertNull(QsFreeResizeRules.expandedSizes(null, null))
    }
}

class QsFreeResizeRowsTest {
    @Test fun onlyTheOemEditRowCountIsRaised() {
        assertEquals(8, QsFreeResizeRules.editRows(4))
        assertEquals(3, QsFreeResizeRules.editRows(3))   // rows actually used outside edit mode
        assertEquals(6, QsFreeResizeRules.editRows(6))
    }
}
