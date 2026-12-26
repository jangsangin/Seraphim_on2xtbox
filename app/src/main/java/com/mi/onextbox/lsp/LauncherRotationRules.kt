package com.mi.onextbox.lsp

import kotlin.math.roundToInt

/**
 * 가로 화면 위치 계산 (안드로이드 없이 시험 가능).
 *
 * 폰을 왼쪽으로 눕히면 세로 화면의 오른쪽 변이 위, 아래쪽 변이 오른쪽이 됨. 모든 항목은 세로 화면의
 * 물리적 위치에 그대로 두고 그림만 90도 세움: 가로 x = 세로 y, 가로 y = 화면 짧은 변 - 세로 x.
 */
internal object LauncherRotationRules {
    data class Cell(val x: Int, val y: Int, val spanX: Int, val spanY: Int)
    data class Box(val left: Int, val top: Int, val width: Int, val height: Int) {
        val right get() = left + width
        val bottom get() = top + height
    }

    /** 세로 화면 상자 → 가로 화면의 같은 물리적 자리. [shortSide] 는 화면 짧은 변. */
    fun turn(box: Box, shortSide: Int) = Box(box.top, shortSide - box.right, box.height, box.width)

    /** 세로 칸 → 가로 칸. [columns] 는 세로 열 수. 폭과 높이 칸 수도 서로 바뀜. */
    fun turn(cell: Cell, columns: Int) = Cell(cell.y, columns - cell.x - cell.spanX, cell.spanY, cell.spanX)

    fun turnBack(cell: Cell, columns: Int) = Cell(columns - cell.y - cell.spanY, cell.x, cell.spanY, cell.spanX)

    /** 모양을 세워 두어야 하는 위젯을 [area] 안에 같은 비율로 맞춰 가운데에 둠. 커지지는 않음. */
    fun fitInside(width: Int, height: Int, area: Box): Pair<Float, Box> {
        val scale = minOf(1f, area.width.toFloat() / width, area.height.toFloat() / height)
        val w = (width * scale).roundToInt()
        val h = (height * scale).roundToInt()
        return scale to Box(area.left + (area.width - w) / 2, area.top + (area.height - h) / 2, w, h)
    }

    /**
     * 세로 한 페이지 → 가로 한 페이지. 결과는 입력 순서.
     * 정사각형 항목(아이콘, 폴더)만 있으면 제자리에서 돌림. 가로·세로 칸 수가 다른 항목(위젯)이 있으면 넓은 위젯을
     * 왼쪽 위부터 칸 수 그대로 놓고, 나머지는 세로에서 읽는 순서대로 위젯 옆 빈칸부터 채운 뒤 아래로 내려감.
     * 원래 크기로 다 들어가지 않으면 null.
     */
    fun arrange(items: List<Cell>, portraitCols: Int, portraitRows: Int): List<Cell>? {
        if (items.all { it.spanX == it.spanY }) return items.map { turn(it, portraitCols) }
        val reading = items.indices.sortedWith(compareBy({ items[it].y }, { items[it].x }))
        val (wide, rest) = reading.partition { items[it].spanX > 2 }
        val orders = listOf(wide + rest, wide + rest.sortedByDescending { items[it].spanX * items[it].spanY })
        // 폴더는 위젯 옆이나 아래 중 한쪽에만 둠. 그렇게 다 안 들어가는 페이지에서만 위젯 아래 선에 걸치는 자리도 씀.
        return listOf(false, true).firstNotNullOfOrNull { straddle ->
            orders.firstNotNullOfOrNull { pack(items, it, portraitRows, portraitCols, straddle) }
        }
    }

    private fun pack(items: List<Cell>, order: List<Int>, columns: Int, rows: Int, straddle: Boolean): List<Cell>? {
        val used = Array(rows) { BooleanArray(columns) }
        val result = arrayOfNulls<Cell>(items.size)
        val lines = HashSet<Int>()
        for (index in order) {
            val item = items[index]
            val spot = (0..rows - item.spanY).filter { y -> straddle || lines.none { it > y && it < y + item.spanY } }.firstNotNullOfOrNull { y ->
                (0..columns - item.spanX).firstOrNull { x ->
                    (y until y + item.spanY).all { r -> (x until x + item.spanX).none { used[r][it] } }
                }?.let { item.copy(x = it, y = y) }
            } ?: return null
            for (r in spot.y until spot.y + spot.spanY) used[r].fill(true, spot.x, spot.x + spot.spanX)
            if (item.spanX > 2) lines += spot.y + spot.spanY
            result[index] = spot
        }
        return result.map { it!! }
    }

    /**
     * 이름 글자가 아래로 내려오므로 필요한 만큼만 아래로 옮김. 위로 [safeTop], 아래로 [safeBottom] 을 지키고
     * 둘 다 지킬 수 없으면 null (비율을 줄여야 함).
     */
    fun shift(top: Int, bottom: Int, safeTop: Int, safeBottom: Int): Int? {
        if (bottom - top > safeBottom - safeTop) return null
        return when {
            top < safeTop -> safeTop - top
            bottom > safeBottom -> safeBottom - bottom
            else -> 0
        }
    }

    /** 세로일 때 잰 홈 화면. 원점은 첫 칸의 왼쪽 위(화면 좌표), 칸 크기와 칸 수도 세로 기준. */
    data class Home(
        val shortSide: Int, val originX: Int, val originY: Int,
        val cellWidth: Int, val cellHeight: Int, val columns: Int, val rows: Int,
    )

    /** 항목 하나의 자리(화면 좌표, 줄이기 전 크기)와 가운데 기준 비율. */
    data class Placement(val left: Int, val top: Int, val width: Int, val height: Int, val scale: Float)

    /**
     * 가로 칸 [slot] 에 놓을 세로 항목 [item] 의 자리. 항목 크기는 세로 때와 같음.
     * 가로 열 간격 = 세로 줄 높이, 가로 줄 간격 = 세로 칸 너비. 아이콘 그림의 중심이 세로 때의 물리적 자리에 남음.
     * [content] = 아이콘+이름 높이, [icon] = 아이콘 크기.
     */
    fun place(home: Home, item: Cell, slot: Cell, content: Int, icon: Int, safeTop: Int, margin: Int): Placement {
        val padding = (home.cellHeight - content).coerceAtLeast(0) / 2f
        val iconCenter = padding + icon / 2f
        val firstRow = home.shortSide - home.originX - home.cellWidth * home.columns + home.cellWidth / 2f - iconCenter
        val top = (firstRow + padding).roundToInt()
        val bottom = (firstRow + padding + home.cellWidth * (home.columns - 1) + content).roundToInt()
        val shift = shift(top, bottom, safeTop, home.shortSide - margin)
            ?: (home.shortSide - margin - bottom).coerceAtLeast(0)
        val width = home.cellWidth * item.spanX
        val height = home.cellHeight * item.spanY
        val centerX = home.originY + home.cellHeight * slot.x + iconCenter + home.cellHeight * (slot.spanX - 1) / 2f
        // 여러 줄 항목은 이름이 다음 줄을 침범하지 않게 조금 올림.
        val lift = (slot.spanY - 1) * (home.cellHeight - home.cellWidth) * 0.7f
        val natural = home.cellHeight * slot.spanY / 2f
        val centerY = firstRow + shift + home.cellWidth * slot.y - lift + natural
        val scale = minOf(
            1f,
            home.cellHeight * slot.spanX / width.toFloat(),
            (home.cellWidth * slot.spanY + 4) / (height - 2 * padding),
        )
        return Placement((centerX - width / 2f).roundToInt(), (centerY - height / 2f).roundToInt(), width, height, scale)
    }

    /** 세로 하단 바 → 가로 오른쪽 하단 바. 크기는 그대로, 상태 표시줄을 피할 만큼만 내려감. */
    fun dock(portrait: Box, shortSide: Int, safeTop: Int, margin: Int): Box {
        val turned = turn(portrait, shortSide)
        val lowest = (shortSide - margin - turned.height).coerceAtLeast(0)
        return turned.copy(top = maxOf(turned.top, safeTop).coerceAtMost(lowest))
    }

    /** 하단 바 안의 간격. [length] = 줄인 뒤 길이, [gap] = 아이콘 사이와 양 끝의 간격, [pitch] = 아이콘 한 개가 쓰는 길이. */
    data class DockSpacing(val length: Int, val gap: Float, val pitch: Float) {
        /** 위에서 [row] 번째 아이콘의 가운데. */
        fun center(row: Int) = gap + (pitch - gap) / 2 + pitch * row
    }

    /**
     * 세로 하단 바([length])는 아이콘 사이가 끝 여백의 두 배. 가로에서는 사이도 끝 여백과 같게 하고 그만큼 막대를 줄임.
     * 아이콘이 4개보다 적어도 간격은 4개일 때와 같음.
     */
    fun dockSpacing(length: Int, icon: Int, count: Int): DockSpacing {
        val items = count.coerceAtLeast(1)
        val gap = ((length / maxOf(items, 4).toFloat() - icon) / 2).coerceAtLeast(0f)
        return DockSpacing((items * icon + (items + 1) * gap).roundToInt().coerceAtMost(length), gap, icon + gap)
    }

    /** 하단 바 안에서 세로의 [index] 번째(왼쪽부터) 아이콘이 가는 가로 줄. 맨 오른쪽이 맨 위. */
    fun dockRow(index: Int, count: Int) = count - 1 - index

    // ── 가로에서 직접 옮긴 자리 ──

    private fun fits(cell: Cell, columns: Int, rows: Int) =
        cell.x >= 0 && cell.y >= 0 && cell.x + cell.spanX <= columns && cell.y + cell.spanY <= rows

    fun overlaps(a: Cell, b: Cell) =
        a.x < b.x + b.spanX && b.x < a.x + a.spanX && a.y < b.y + b.spanY && b.y < a.y + a.spanY

    /** [item] 크기의 빈자리 중 [from] 에서 가장 가까운 곳. 같은 거리면 읽는 순서로 먼저인 곳. */
    private fun nearestFree(item: Cell, from: Cell, taken: List<Cell>, columns: Int, rows: Int): Cell? =
        (0..rows - item.spanY).flatMap { y -> (0..columns - item.spanX).map { x -> item.copy(x = x, y = y) } }
            .filter { spot -> taken.none { overlaps(it, spot) } }
            .minByOrNull { (it.x - from.x) * (it.x - from.x) + (it.y - from.y) * (it.y - from.y) }

    /** 아이콘 하나가 들어갈 빈칸. 없으면 null. */
    fun freeCell(taken: List<Cell>, columns: Int, rows: Int): Cell? = nearestFree(Cell(0, 0, 1, 1), Cell(0, 0, 1, 1), taken, columns, rows)

    /** 가로 칸 [slot] 에 놓은 아이콘이 세로에서 가질 칸: 같은 물리적 자리, 이미 있으면 가장 가까운 빈칸. */
    fun portraitCell(items: List<Cell>, slot: Cell, columns: Int, rows: Int): Cell? =
        nearestFree(Cell(0, 0, 1, 1), turnBack(slot, columns), items, columns, rows)

    /**
     * 기본 자리 [slots] 에 가로에서 옮겨 저장한 자리 [saved] (x, y, 없으면 null)를 입힘. [columns]×[rows] 는 가로 칸 수.
     * 저장된 자리가 우선이고, 나머지는 기본 자리가 비었으면 그대로, 아니면 가장 가까운 빈자리로 감. 다 못 놓으면 기본 자리.
     */
    fun withSaved(slots: List<Cell>, saved: List<Pair<Int, Int>?>, columns: Int, rows: Int): List<Cell> {
        if (saved.all { it == null }) return slots
        val result = arrayOfNulls<Cell>(slots.size)
        val taken = ArrayList<Cell>()
        fun put(index: Int, cell: Cell): Boolean {
            if (!fits(cell, columns, rows) || taken.any { overlaps(it, cell) }) return false
            result[index] = cell
            return taken.add(cell)
        }
        slots.forEachIndexed { index, slot -> saved.getOrNull(index)?.let { put(index, slot.copy(x = it.first, y = it.second)) } }
        val rest = slots.indices.filter { result[it] == null }.filterNot { put(it, slots[it]) }
        for (index in rest.sortedByDescending { slots[it].spanX * slots[it].spanY }) {
            put(index, nearestFree(slots[index], slots[index], taken, columns, rows) ?: return slots)
        }
        return result.map { it!! }
    }

    /** [index] 항목을 (x, y) 로 옮긴 배치. 그 자리에 있던 항목은 가까운 빈자리로 비켜 줌. 비켜 줄 수 없으면 null. */
    fun moveSlot(slots: List<Cell>, index: Int, x: Int, y: Int, columns: Int, rows: Int): List<Cell>? {
        val moved = slots[index].copy(x = x, y = y)
        if (!fits(moved, columns, rows)) return null
        val result = slots.toMutableList().also { it[index] = moved }
        val displaced = slots.indices.filter { it != index && overlaps(slots[it], moved) }
        val taken = slots.indices.filter { it !in displaced && it != index }.mapTo(ArrayList()) { slots[it] }.also { it += moved }
        for (other in displaced.sortedByDescending { slots[it].spanX * slots[it].spanY }) {
            val spot = nearestFree(slots[other], slots[other], taken, columns, rows) ?: return null
            result[other] = spot
            taken += spot
        }
        return result
    }

    /** 가로에서 옮긴 항목 하나: 저장할 때의 세로 칸과 가로 칸. */
    data class SavedSlot(val id: Int, val portraitX: Int, val portraitY: Int, val x: Int, val y: Int)

    fun formatSlots(slots: List<SavedSlot>): String =
        slots.joinToString(";") { "${it.id},${it.portraitX},${it.portraitY},${it.x},${it.y}" }

    fun parseSlots(text: String): Map<Int, SavedSlot> = text.split(';').mapNotNull { part ->
        val values = part.split(',').map { it.toIntOrNull() ?: return@mapNotNull null }
        if (values.size != 5) null else SavedSlot(values[0], values[1], values[2], values[3], values[4])
    }.associateBy { it.id }

    /**
     * 가로에서 연 폴더의 안쪽 높이. [rows] 줄이 다 보이게 하고 [available] 을 넘지 않음.
     * [above] = 첫 줄 위 여백, [below] = 마지막 줄 아래 여백.
     */
    fun folderContent(rows: Int, cellHeight: Int, above: Int, below: Int, available: Int): Int =
        (above + rows * cellHeight + below).coerceAtMost(available)

    /** 연 폴더의 위쪽 자리: 가운데, 단 되도록 상태 표시줄 아래. */
    fun folderTop(height: Int, screen: Int, safeTop: Int): Int {
        val room = (screen - height).coerceAtLeast(0)
        return maxOf(room / 2, minOf(safeTop, room))
    }

    /** 새 시계가 흰색에서 배경에 맞춘 색으로 바뀌는 데 걸리는 시간 (12-26 영상: 약 450 ms) 과 여유. */
    private const val CLOCK_HOLD_MS = 650L
    private const val CLOCK_SETTLE_MS = 150L
    const val CLOCK_MAX_MS = 1_500L
    private const val CLOCK_PORTRAIT_HOLD_MS = 400L
    private const val CLOCK_PORTRAIT_MAX_MS = 600L
    /**
     * 시계 플러그인(12-26 확인)은 흰색에서 배경에 맞춘 색으로 600 ms 동안 바뀌고, 실시간 배경이 바뀌면 100 ms 뒤에 다시 600 ms 동안
     * 바뀜. 덮은 그림이 이미 새 방향의 색이면 더 두어도 티가 나지 않으므로 이만큼 더 기다려 다 바뀐 시계를 보여 줌.
     */
    const val CLOCK_TURNED_MS = 350L
    /** 가로로 도는 애니메이션이 끝나 뒤에 진짜 배경만 남는 때. 이때 배경을 새로 받음. */
    const val CLOCK_REFRESH_MS = 450L
    /** 이보다 어두우면 배경이 아니라 비어 있는 그림. */
    const val CLOCK_BLACK_LUMA = 8f
    /** 가로 시계에 넘기는 배경의 밝기와 그때 순정이 더하는 밝기 (12-26 로그: 24 에 114). 리노가 폰에서 보고 괜찮다고 한 색이 나온 값. */
    const val CLOCK_GLASS_LUMA = 24f
    const val CLOCK_GLASS_LIFT = 114f
    /** 세로에서 순정이 더하는 밝기 (12-26 로그). 돌릴 때마다 다시 잼. */
    const val CLOCK_PORTRAIT_LIFT = 68f
    private const val CLOCK_SHOWN_LIFT = 80f

    /**
     * 방향을 바꾼 뒤 새 시계를 보여 주기까지 더 기다릴 시간(ms), 0 이면 지금. [elapsed] = 새 시계가 처음 그려진 뒤 지난 시간.
     * [turned] = 덮은 그림이 이미 새 방향의 색. [live] = 움직이는 배경화면의 색을 받는 중. 이때는 새 방향의 배경을 받은 지([sinceMatch]) 조금 지나야 색이 맞음.
     */
    fun clockWait(elapsed: Long, landscape: Boolean, live: Boolean, sinceMatch: Long?, turned: Boolean = false): Long {
        // 세로는 새 시계가 흰색에서 유리로 바뀌는 동안(약 0.4초)만 기다림. 가로는 배경을 새로 받은 뒤까지 기다림.
        val extra = if (turned) CLOCK_TURNED_MS else 0L
        val limit = extra + (if (landscape) CLOCK_MAX_MS else CLOCK_PORTRAIT_MAX_MS) - elapsed
        val hold = extra + (if (landscape) CLOCK_HOLD_MS else CLOCK_PORTRAIT_HOLD_MS) - elapsed
        val settle = when {
            !live -> 0L
            sinceMatch == null -> 50L
            else -> CLOCK_SETTLE_MS - sinceMatch
        }
        return maxOf(hold, settle).coerceAtMost(limit).coerceAtLeast(0L)
    }

    fun luma(color: Int): Float =
        0.299f * (color shr 16 and 0xff) + 0.587f * (color shr 8 and 0xff) + 0.114f * (color and 0xff)

    /** 시계 뒤 밝기가 [luma] 인 배경을 순정이 유리로 그리는 밝기 [glass] 까지 어둡게 하는 비율. 이미 어두우면 1. */
    fun clockDim(luma: Float, glass: Float): Float = if (luma <= glass) 1f else glass / luma

    class ClockTone(val gain: Float, val add: Float)

    /**
     * [dim] 만큼 어둡게 넘긴 배경에 순정이 [lift] 를 더해 그린 유리를, 원래 배경보다 조금 밝은 유리로 바꾸는 값(색 * gain + add).
     * 아주 밝은 배경에서는 조금 어두운 유리로 해서 보이게 함. 어둡게 하지 않았으면 순정 그대로이므로 null.
     */
    fun clockTone(dim: Float, luma: Float, lift: Float): ClockTone? {
        if (dim >= 1f) return null
        return ClockTone(1f / dim, clockShown(luma, luma * dim, lift) - lift / dim)
    }

    /** 가로에서 시계가 뒤 배경보다 밝아 보이는 정도. [glass] 보다 어두운 배경은 순정이 [lift] 를 더한 그대로. */
    fun clockShown(luma: Float, glass: Float, lift: Float): Float = when {
        luma <= glass -> lift
        luma > 165f -> -CLOCK_SHOWN_LIFT
        else -> CLOCK_SHOWN_LIFT
    }
}
