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

    /** 하단 바 안에서 세로의 [index] 번째(왼쪽부터) 아이콘이 가는 가로 줄. 맨 오른쪽이 맨 위. */
    fun dockRow(index: Int, count: Int) = count - 1 - index

    /** 폴더 속 [index] 번째 작은 아이콘의 새 (줄, 칸). 정사각형 격자가 아니면 null (그대로 둠). */
    fun turnSlot(index: Int, columns: Int, rows: Int): Pair<Int, Int>? {
        if (columns <= 1 || columns != rows || index !in 0 until columns * rows) return null
        return (columns - 1 - index % columns) to (index / columns)
    }

    /** 첫 아이콘을 2×2 로 크게 그리는 3×3 폴더: 표시 순서 → 원래 칸 번호. */
    fun highlightSlot(index: Int): Int = when (index) {
        0 -> 0
        1 -> 2
        else -> index + 3
    }
}
