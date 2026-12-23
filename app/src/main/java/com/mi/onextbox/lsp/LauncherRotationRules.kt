package com.mi.onextbox.lsp

import kotlin.math.roundToInt

/**
 * 홈 화면 가로 배치 계산 (안드로이드 없이 시험 가능).
 *
 * 세로 4×6칸을 위 4줄과 아래 2줄로 나누어, 위 4줄은 그대로 왼쪽에, 아래 2줄은 2×2 묶음 두 개로
 * 오른쪽 2칸에 옮김. 묶음 안의 자리, 크기, 빈칸은 세로와 같음. 칸은 가로세로 같은 비율로만 줄임.
 */
internal object LauncherRotationRules {
    const val PORTRAIT_COLS = 4
    const val PORTRAIT_ROWS = 6

    data class Cell(val x: Int, val y: Int, val spanX: Int, val spanY: Int)

    /** 세로 화면에서 잰 값 (px). contentTop/contentHeight 는 칸 안의 아이콘 위 끝과 이름 아래 끝. */
    data class Portrait(
        val cellWidth: Int, val cellHeight: Int, val iconSize: Int,
        val contentHeight: Int, val dockThickness: Int,
    )

    data class Frame(
        val scale: Float, val left: Int, val top: Int, val cellWidth: Int, val cellHeight: Int,
        val iconSize: Int, val dockLeft: Int, val dockTop: Int, val dockRight: Int, val dockBottom: Int,
        val dockIconTops: List<Int>,
    )

    /** 세로 칸 → 가로 6×4칸. 입력 순서대로 돌려주고, 자리가 없는 항목은 null. */
    fun arrange(items: List<Cell>): List<Cell?> {
        val rigid = items.map(::moveRigid)
        if (rigid.all { it != null }) return rigid
        return firstFit(items)
    }

    private fun moveRigid(cell: Cell): Cell? {
        if (cell.y + cell.spanY <= PORTRAIT_COLS) return cell
        if (cell.y < PORTRAIT_COLS) return null
        val half = cell.x / 2
        if ((cell.x + cell.spanX - 1) / 2 != half) return null
        return cell.copy(x = PORTRAIT_COLS + cell.x % 2, y = half * 2 + cell.y - PORTRAIT_COLS)
    }

    /** 위 규칙으로 나눌 수 없는 페이지: 읽는 순서(위→아래, 왼→오른)대로 첫 빈자리에 채움. */
    private fun firstFit(items: List<Cell>): List<Cell?> {
        val cols = PORTRAIT_ROWS
        val rows = PORTRAIT_COLS
        val used = Array(rows) { BooleanArray(cols) }
        val result = arrayOfNulls<Cell>(items.size)
        items.indices.sortedWith(compareBy({ items[it].y }, { items[it].x })).forEach { index ->
            val item = items[index]
            val spot = (0..rows - item.spanY).firstNotNullOfOrNull { y ->
                (0..cols - item.spanX).firstOrNull { x ->
                    (y until y + item.spanY).all { r -> (x until x + item.spanX).none { used[r][it] } }
                }?.let { x -> x to y }
            } ?: return@forEach
            val (x, y) = spot
            for (r in y until y + item.spanY) for (c in x until x + item.spanX) used[r][c] = true
            result[index] = item.copy(x = x, y = y)
        }
        return result.toList()
    }

    /**
     * [statusBar] 아래부터 [bottomSafe] 위까지 4줄과 하단 바가 모두 들어가는 가장 큰 비율을 구함.
     * 하단 바 아이콘은 각 줄의 아이콘과 같은 높이, 양옆 [side] 는 카메라 구멍을 피하는 여백.
     */
    fun frame(screenWidth: Int, screenHeight: Int, p: Portrait, statusBar: Int, bottomSafe: Int, side: Int): Frame {
        val dockPad = (p.dockThickness - p.iconSize) / 2f
        val extent = dockPad + (PORTRAIT_COLS - 1) * p.cellHeight + p.contentHeight
        val scale = minOf(1f, (screenHeight - statusBar - bottomSafe) / extent)
        val cellW = (p.cellWidth * scale).roundToInt()
        val cellH = (p.cellHeight * scale).roundToInt()
        val icon = (p.iconSize * scale).roundToInt()
        val pad = (dockPad * scale).roundToInt()
        val firstIcon = statusBar + pad
        val top = firstIcon - ((p.cellHeight - p.contentHeight) / 2f * scale).roundToInt()
        val dockRight = screenWidth - side
        val icons = List(PORTRAIT_COLS) { firstIcon + it * cellH }
        return Frame(
            scale, side, top, cellW, cellH, icon,
            dockRight - icon - 2 * pad, statusBar, dockRight, icons.last() + icon + pad, icons,
        )
    }
}
