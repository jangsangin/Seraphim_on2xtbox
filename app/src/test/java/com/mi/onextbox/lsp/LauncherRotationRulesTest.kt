package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.LauncherRotationRules.Box
import com.mi.onextbox.lsp.LauncherRotationRules.Cell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherRotationRulesTest {
    // 리노의 폰에서 잰 값 (1272 x 2772).
    private val home = LauncherRotationRules.Home(1272, 56, 169, 290, 318, 4, 6)
    private val icon = 196
    private val content = 265
    /** The status bar is hidden in landscape; only a small margin stays free. */
    private val safeTop = 48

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
            val place = LauncherRotationRules.place(home, Cell(0, 0, 1, 1), Cell(x, y, 1, 1), content, icon, safeTop, 8)
            assertEquals(1f, place.scale)
            val top = place.top + (home.cellHeight - content) / 2
            assertTrue("top=$top", top >= safeTop)
            assertTrue("bottom=${top + content}", top + content <= 1272 - 8 + 1)
            assertTrue(place.left >= 0)
        }
    }

    @Test
    fun widgetKeepsItsSizeWhenItFits() {
        val place = LauncherRotationRules.place(home, Cell(0, 0, 4, 2), Cell(0, 0, 4, 2), content, icon, safeTop, 8)
        assertEquals(1160, place.width)
        assertEquals(636, place.height)
        assertTrue("scale=${place.scale}", place.scale > 0.95f)
    }

    @Test
    fun dockKeepsItsSizeOnTheRight() {
        val dock = LauncherRotationRules.dock(Box(58, 2241, 1156, 270), 1272, safeTop, 8)
        assertEquals(2241, dock.left)
        assertEquals(270, dock.width)
        assertEquals(1156, dock.height)
        assertTrue(dock.top == 58 && dock.bottom <= 1264)
        assertEquals(listOf(3, 2, 1, 0), (0..3).map { LauncherRotationRules.dockRow(it, 4) })
    }

    @Test
    fun dockIconsAreAsFarApartAsFromTheEnds() {
        val four = LauncherRotationRules.dockSpacing(1156, icon, 4)
        // The space at the ends stays as it was with four equal cells.
        assertEquals((1156 / 4f - icon) / 2, four.gap, 0.01f)
        assertEquals(four.gap, four.center(0) - icon / 2f, 0.01f)
        assertEquals(four.gap, four.center(1) - four.center(0) - icon, 0.01f)
        assertEquals(four.gap, four.length - four.center(3) - icon / 2f, 1f)
        assertEquals(four.gap, LauncherRotationRules.dockSpacing(1156, icon, 2).gap, 0.01f)
        val five = LauncherRotationRules.dockSpacing(1156, icon, 5)
        assertTrue(five.length <= 1156 && five.gap > 0)
    }

    @Test
    fun iconFromTheDockGetsAFreePortraitCell() {
        val slot = Cell(5, 0, 1, 1)
        assertEquals(slot, LauncherRotationRules.turn(requireNotNull(LauncherRotationRules.portraitCell(emptyList(), slot, 4, 6)), 4))
        val taken = listOf(LauncherRotationRules.turnBack(slot, 4))
        assertFalse(requireNotNull(LauncherRotationRules.portraitCell(taken, slot, 4, 6)) in taken)
        assertNull(LauncherRotationRules.portraitCell((0 until 24).map { Cell(it % 4, it / 4, 1, 1) }, slot, 4, 6))
    }

    @Test
    fun movedIconPushesTheOthersToTheNearestFreeCell() {
        val slots = listOf(Cell(0, 0, 1, 1), Cell(1, 0, 1, 1), Cell(2, 0, 2, 2))
        val swapped = requireNotNull(LauncherRotationRules.moveSlot(slots, 0, 1, 0, 6, 4))
        assertEquals(Cell(1, 0, 1, 1), swapped[0])
        assertFalse(overlap(swapped))
        val folder = requireNotNull(LauncherRotationRules.moveSlot(slots, 2, 0, 0, 6, 4))
        assertEquals(Cell(0, 0, 2, 2), folder[2])
        assertFalse(overlap(folder))
        assertNull(LauncherRotationRules.moveSlot(slots, 2, 5, 0, 6, 4))
        // A full page can still swap two icons.
        val full = (0 until 24).map { Cell(it % 6, it / 6, 1, 1) }
        val moved = requireNotNull(LauncherRotationRules.moveSlot(full, 0, 5, 3, 6, 4))
        assertEquals(Cell(0, 0, 1, 1), moved[23])
        assertFalse(overlap(moved))
    }

    @Test
    fun savedPlacesWinAndTheRestFillsIn() {
        val slots = listOf(Cell(0, 0, 1, 1), Cell(1, 0, 1, 1), Cell(2, 0, 2, 2))
        assertEquals(slots, LauncherRotationRules.withSaved(slots, listOf(null, null, null), 6, 4))
        val moved = LauncherRotationRules.withSaved(slots, listOf(1 to 0, null, null), 6, 4)
        assertEquals(Cell(1, 0, 1, 1), moved[0])
        assertFalse(overlap(moved))
        // Outside the page: ignored.
        assertEquals(slots, LauncherRotationRules.withSaved(slots, listOf(9 to 9, null, null), 6, 4))
        // What was dropped comes back exactly.
        val dropped = requireNotNull(LauncherRotationRules.moveSlot(slots, 2, 0, 0, 6, 4))
        assertEquals(dropped, LauncherRotationRules.withSaved(slots, dropped.map { it.x to it.y }, 6, 4))
    }

    @Test
    fun savedPlacesSurviveStorage() {
        val saved = listOf(LauncherRotationRules.SavedSlot(7, 0, 5, 3, 2), LauncherRotationRules.SavedSlot(12, 1, 1, 0, 0))
        assertEquals(saved, LauncherRotationRules.parseSlots(LauncherRotationRules.formatSlots(saved)).values.toList())
        assertTrue(LauncherRotationRules.parseSlots("").isEmpty())
        assertTrue(LauncherRotationRules.parseSlots("a,b;1,2").isEmpty())
    }

    @Test
    fun openFolderShowsThreeRows() {
        // 가로 화면 1272, 칸 높이 345 → 300, 이름 91, 위 여백 56.
        val content = LauncherRotationRules.folderContent(3, 345 * 87 / 100, 56, 49, 1272 - 91)
        assertEquals(56 + 3 * 300 + 49, content)
        assertTrue(LauncherRotationRules.folderTop(content + 91, 1272, 100) >= 100)
        assertTrue(LauncherRotationRules.folderTop(content + 91, 1272, 100) + content + 91 <= 1272)
        assertEquals(0, LauncherRotationRules.folderTop(1400, 1272, 100))
    }

    @Test
    fun libraryCardsUseTwoRowsThatFit() {
        val cards = LauncherCategoryPageRules.landscapeCards(1272, 1272, safeTop, 56, 56)
        assertEquals(580, cards.cardWidth)
        // Same distance sideways as downwards.
        assertEquals(cards.rowPitch, cards.cardWidth + cards.columnGap)
        val scale = LauncherCategoryPageRules.landscapeCardScale(cards, 586)
        assertTrue("scale=$scale", scale in 0.99f..1f)
        val upper = LauncherCategoryPageRules.landscapeCardTop(cards, 1)
        val lower = LauncherCategoryPageRules.landscapeCardTop(cards, 0)
        assertEquals(safeTop, upper)
        assertTrue(upper + 586 * scale < lower)
        assertTrue(lower + 586 * scale <= 1272)
        assertNotNull(cards)
    }

    /** 리노, 12-26: the clock widget must not flicker while turning. */
    @Test
    fun newClockWaitsForItsColour() {
        fun wait(elapsed: Long, live: Boolean, sinceMatch: Long?, landscape: Boolean = true) =
            LauncherRotationRules.clockWait(elapsed, landscape, live, sinceMatch)
        assertEquals(650L, wait(0, live = false, sinceMatch = null))
        assertEquals(0L, wait(650, live = false, sinceMatch = null))
        // A live wallpaper has to arrive in the new direction first, but never for longer than 1.5 s.
        assertTrue(wait(700, live = true, sinceMatch = null) > 0)
        assertEquals(100L, wait(700, live = true, sinceMatch = 50))
        assertEquals(0L, wait(700, live = true, sinceMatch = 300))
        assertEquals(0L, wait(1500, live = true, sinceMatch = null))
        // The landscape wallpaper is asked for again before the clock is shown.
        assertTrue(LauncherRotationRules.CLOCK_REFRESH_MS < wait(0, live = true, sinceMatch = null))
        // Portrait only hides stock's fade from white to glass.
        assertEquals(400L, wait(0, live = true, sinceMatch = null, landscape = false))
        assertEquals(0L, wait(600, live = true, sinceMatch = null, landscape = false))
        // A picture already in the new colours stays until stock's 600 ms colour animation is over.
        for (landscape in listOf(true, false)) {
            assertTrue(LauncherRotationRules.clockWait(0, landscape, live = false, sinceMatch = null, turned = true) >= 700L)
        }
        assertEquals(0L, LauncherRotationRules.clockWait(950, landscape = false, live = true, sinceMatch = null, turned = true))
    }

    /** Colours behind the clock on 리노's phone, 12-26: portrait 113,76,42, landscape 139,102,59. */
    @Test
    fun landscapeGlassFollowsTheWallpaperBehindIt() {
        val wallpaper = listOf(139, 102, 59)
        val luma = LauncherRotationRules.luma((139 shl 16) or (102 shl 8) or 59)
        val dim = LauncherRotationRules.clockDim(luma, 70f)
        assertEquals(70f, luma * dim, 0.01f)
        for (lift in listOf(40f, 62f, 107f)) {
            val tone = LauncherRotationRules.clockTone(dim, luma, lift)!!
            // Whatever stock added, the glass ends up as the real wallpaper, a little lighter.
            for (channel in wallpaper) assertEquals(channel + 80f, (channel * dim + lift) * tone.gain + tone.add, 0.01f)
        }
        // The picture shown while turning uses the same brightness.
        assertEquals(80f, LauncherRotationRules.clockShown(luma, 70f, 127f), 0f)
        assertEquals(127f, LauncherRotationRules.clockShown(50f, 70f, 127f), 0f)
        assertEquals(-80f, LauncherRotationRules.clockShown(200f, 70f, 127f), 0f)
        // A dark wallpaper stays entirely stock.
        assertEquals(1f, LauncherRotationRules.clockDim(50f, 70f), 0f)
        assertNull(LauncherRotationRules.clockTone(1f, 50f, 62f))
        // On a very bright one the glass is darker than what is behind it.
        val bright = LauncherRotationRules.clockTone(0.35f, 200f, 62f)!!
        assertEquals(120f, (200f * 0.35f + 62f) * bright.gain + bright.add, 0.01f)
    }
}
