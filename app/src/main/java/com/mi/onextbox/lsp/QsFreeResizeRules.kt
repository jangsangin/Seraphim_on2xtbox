package com.mi.onextbox.lsp

/**
 * Control Center tile resizing in edit mode (ColorOS 17 SystemUI, "septiles" editor).
 *
 * OEM state: resizing exists but is hidden. The personal area enables it only with the debug property
 * debug.qs.tile.resize, the main tile area passes a hard-coded false, and most tiles list a single size in
 * septiles_contain_allsystem_config.json, so they never show a resize handle.
 */
internal object QsFreeResizeRules {
    data class Size(val col: Int, val row: Int)

    private val ONE_X_ONE = Size(1, 1)
    private val TWO_X_ONE = Size(2, 1)
    private val SMALL_SIZES = listOf(ONE_X_ONE, TWO_X_ONE)

    /** OEM edit mode gives the top (personal) area exactly 4 rows; the free layout gives it 6. The OEM caps
     * both areas together at 8 rows, so the lower area keeps 2 rows while editing: tiles can still be dragged
     * up from it, and the add-tile panel (sized to the lower area) still has room. */
    const val OEM_EDIT_ROWS = 4
    const val FREE_EDIT_ROWS = 6

    fun editRows(requested: Int, enteringEditMode: Boolean): Int =
        if (enteringEditMode && requested == OEM_EDIT_ROWS) FREE_EDIT_ROWS else requested

    /** Outside edit mode the lower area is hidden once every tile has moved to the top area. */
    fun hideLowerArea(editMode: Boolean, lowerTiles: Int?): Boolean = !editMode && lowerTiles == 0

    /**
     * New valid sizes for a tile, or null to keep the OEM list. Only single-size 1x1/2x1 tiles gain
     * the other small size; tiles that already offer several sizes (media, etc.) and larger blocks
     * (sliders) are left as the OEM defined them.
     */
    fun expandedSizes(current: Size?, valid: List<Size>?): List<Size>? {
        if (current !in SMALL_SIZES) return null
        if (valid != null && valid.distinct().size > 1) return null
        if (valid != null && valid.isNotEmpty() && valid.any { it !in SMALL_SIZES }) return null
        return SMALL_SIZES
    }
}
