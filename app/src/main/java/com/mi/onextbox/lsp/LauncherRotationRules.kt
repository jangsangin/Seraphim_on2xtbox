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
     * 가로로 넓은 위젯은 칸 수와 모양을 그대로 둠 (4×2 는 가로에서도 4×2). 눕힌 자리에 가장 가까운
     * 빈자리를 찾고, [others] 를 옮겨야만 들어가면 null.
     */
    fun placeUpright(widget: Cell, others: List<Cell>, portraitCols: Int, portraitRows: Int): Cell? {
        val home = turn(widget, portraitCols)
        val free = { x: Int, y: Int ->
            others.none { x < it.x + it.spanX && it.x < x + widget.spanX && y < it.y + it.spanY && it.y < y + widget.spanY }
        }
        return (0..portraitCols - widget.spanY).flatMap { y -> (0..portraitRows - widget.spanX).map { x -> x to y } }
            .filter { (x, y) -> free(x, y) }
            .minByOrNull { (x, y) -> kotlin.math.abs(x - home.x) * 10 + kotlin.math.abs(y - home.y) }
            ?.let { (x, y) -> widget.copy(x = x, y = y) }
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
}
