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
     * 넓은 위젯(3칸 이상)이 없으면 제자리에서 돌림. 있으면 위젯을 왼쪽 위부터 칸 수 그대로 놓고, 나머지는
     * 세로에서 읽는 순서대로 위젯 옆 빈칸부터 채운 뒤 아래로 내려감. 다 들어가지 않으면 null.
     */
    fun arrange(items: List<Cell>, portraitCols: Int, portraitRows: Int): List<Cell>? {
        if (items.none { it.spanX > 2 }) return items.map { turn(it, portraitCols) }
        val reading = items.indices.sortedWith(compareBy({ items[it].y }, { items[it].x }))
        val (wide, rest) = reading.partition { items[it].spanX > 2 }
        return pack(items, wide + rest, portraitRows, portraitCols)
            ?: pack(items, wide + rest.sortedByDescending { items[it].spanX * items[it].spanY }, portraitRows, portraitCols)
    }

    private fun pack(items: List<Cell>, order: List<Int>, columns: Int, rows: Int): List<Cell>? {
        val used = Array(rows) { BooleanArray(columns) }
        val result = arrayOfNulls<Cell>(items.size)
        for (index in order) {
            val item = items[index]
            val spot = (0..rows - item.spanY).firstNotNullOfOrNull { y ->
                (0..columns - item.spanX).firstOrNull { x ->
                    (y until y + item.spanY).all { r -> (x until x + item.spanX).none { used[r][it] } }
                }?.let { item.copy(x = it, y = y) }
            } ?: return null
            for (r in spot.y until spot.y + spot.spanY) used[r].fill(true, spot.x, spot.x + spot.spanX)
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
}
