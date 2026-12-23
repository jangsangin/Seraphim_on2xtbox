package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.LauncherRotationRules.Box
import com.mi.onextbox.lsp.LauncherRotationRules.Cell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherRotationRulesTest {
    // 리노의 폰에서 잰 값 (1272 x 2772).
    private val home = LauncherRotationRules.Home(1272, 56, 169, 290, 318, 4, 6)
    private val icon = 196
    private val content = 265
    private val statusBar = 100

    private fun overlap(cells: List<Cell>): Boolean {
        val used = HashSet<Pair<Int, Int>>()
        return cells.any { cell ->
            (cell.x until cell.x + cell.spanX).any { x -> (cell.y until cell.y + cell.spanY).any { y -> !used.add(x to y) } }
        }
    }

    @Test
    fun iconsKeepTheirPhysicalPlace() {
        // 세로 오른쪽 위 → 가로 왼쪽 위, 세로 왼쪽 아래 → 가로 오른쪽 아래.
        assertEquals(Cell(0, 0, 1, 1), LauncherRotationRules.turn(Cell(3, 0, 1, 1), 4))
        assertEquals(Cell(5, 3, 1, 1), LauncherRotationRules.turn(Cell(0, 5, 1, 1), 4))
        for (x in 0..3) for (y in 0..5) {
            val cell = Cell(x, y, 1, 1)
            assertEquals(cell, LauncherRotationRules.turnBack(LauncherRotationRules.turn(cell, 4), 4))
        }
    }

    @Test
    fun pageWithoutWidgetIsTurnedInPlace() {
        val items = listOf(Cell(0, 0, 2, 2), Cell(2, 0, 1, 1), Cell(3, 1, 1, 1))
        assertEquals(items.map { LauncherRotationRules.turn(it, 4) }, LauncherRotationRules.arrange(items, 4, 6))
    }

    @Test
    fun widgetGoesTopLeftAndTheRestFillsBesideItFirst() {
        // 시계 4x2, 폴더 2x2 두 개, 아이콘 네 개.
        val items = listOf(
            Cell(0, 0, 4, 2), Cell(0, 2, 2, 2), Cell(2, 2, 2, 2),
            Cell(0, 4, 1, 1), Cell(1, 4, 1, 1), Cell(2, 4, 1, 1), Cell(3, 4, 1, 1),
        )
        val result = requireNotNull(LauncherRotationRules.arrange(items, 4, 6))
        assertEquals(Cell(0, 0, 4, 2), result[0])
        assertEquals(Cell(4, 0, 2, 2), result[1])
        assertEquals(Cell(0, 2, 2, 2), result[2])
        assertTrue(result.all { it.x + it.spanX <= 6 && it.y + it.spanY <= 4 })
        assertTrue(!overlap(result))
    }

    @Test
    fun folderThatDoesNotFitBesideTheWidgetGoesBelow() {
        // 옆 두 칸을 아이콘이 먼저 차지하면 폴더는 원래 크기 그대로 아래로.
        val items = listOf(Cell(0, 0, 4, 2), Cell(0, 2, 1, 1), Cell(1, 2, 1, 1), Cell(0, 3, 2, 2))
        val result = requireNotNull(LauncherRotationRules.arrange(items, 4, 6))
        assertEquals(Cell(4, 0, 1, 1), result[1])
        assertEquals(Cell(0, 2, 2, 2), result[3])
    }

    @Test
    fun threeWideWidgetsDoNotFit() {
        assertNull(LauncherRotationRules.arrange(listOf(Cell(0, 0, 4, 2), Cell(0, 2, 4, 2), Cell(0, 4, 4, 2)), 4, 6))
    }

    @Test
    fun iconsKeepFullSizeAndStayBetweenStatusBarAndBottom() {
        for (y in 0..3) for (x in 0..5) {
            val place = LauncherRotationRules.place(home, Cell(0, 0, 1, 1), Cell(x, y, 1, 1), content, icon, statusBar, 8)
            assertEquals(1f, place.scale)
            val top = place.top + (home.cellHeight - content) / 2
            assertTrue("top=$top", top >= statusBar)
            assertTrue("bottom=${top + content}", top + content <= 1272 - 8 + 1)
            assertTrue(place.left >= 0)
        }
    }

    @Test
    fun widgetKeepsItsSizeWhenItFits() {
        val place = LauncherRotationRules.place(home, Cell(0, 0, 4, 2), Cell(0, 0, 4, 2), content, icon, statusBar, 8)
        assertEquals(1160, place.width)
        assertEquals(636, place.height)
        assertTrue("scale=${place.scale}", place.scale > 0.95f)
    }

    @Test
    fun dockKeepsItsSizeOnTheRight() {
        val dock = LauncherRotationRules.dock(Box(58, 2241, 1156, 270), 1272, statusBar, 8)
        assertEquals(2241, dock.left)
        assertEquals(270, dock.width)
        assertEquals(1156, dock.height)
        assertTrue(dock.top in 58..statusBar && dock.bottom <= 1264)
        assertEquals(listOf(3, 2, 1, 0), (0..3).map { LauncherRotationRules.dockRow(it, 4) })
    }

    @Test
    fun smallIconsTurnWithThePhone() {
        // 세로 [0 1 / 2 3] → 가로 [1 3 / 0 2].
        assertEquals(listOf(1 to 0, 0 to 0, 1 to 1, 0 to 1), (0..3).map { LauncherRotationRules.turnSlot(it, 2, 2) })
        assertEquals(9, (0..8).map { requireNotNull(LauncherRotationRules.turnSlot(it, 3, 3)) }.toSet().size)
        assertNull(LauncherRotationRules.turnSlot(0, 3, 2))
        assertNull(LauncherRotationRules.turnSlot(9, 3, 3))
        // 크게 그린 첫 아이콘(왼쪽 아래 2x2)과 나머지가 겹치지 않음.
        val big = setOf(1 to 0, 1 to 1, 2 to 0, 2 to 1)
        val rest = (1..5).map { requireNotNull(LauncherRotationRules.turnSlot(LauncherRotationRules.highlightSlot(it), 3, 3)) }
        assertTrue(rest.none(big::contains))
        assertEquals(5, rest.toSet().size)
    }

    @Test
    fun libraryCardsUseTwoRowsThatFit() {
        val cards = LauncherCategoryPageRules.landscapeCards(1272, 1272, statusBar, 56, 56)
        assertEquals(580, cards.cardWidth)
        assertEquals(663, cards.cardWidth + cards.columnGap)
        val scale = LauncherCategoryPageRules.landscapeCardScale(cards, 586)
        assertTrue("scale=$scale", scale in 0.9f..1f)
        val upper = LauncherCategoryPageRules.landscapeCardTop(cards, 1)
        val lower = LauncherCategoryPageRules.landscapeCardTop(cards, 0)
        assertEquals(statusBar, upper)
        assertTrue(upper + 586 * scale < lower)
        assertTrue(lower + 586 * scale <= 1272)
        assertNotNull(cards)
    }
}
