package com.mi.onextbox.lsp.controlcentre;

/**
 * Sizes of the stock control centre grid (SystemUI CellCalculatorManager), fitted to the grid's own area.
 * The stock tile is 62 dp in a 76 dp cell; a row with tile names is 88 dp plus the height left over.
 */
record StockRowMetrics(int unit, int gap, int minNameExtra, int maxNameExtra) {
    static final float TILE_DP = 62, CELL_DP = 76, NAMED_CELL_DP = 88;

    /**
     * @param labelHeight room a name takes under its tile, 0 when names are off
     * @param spread      height a named row may take on top of the stock minimum when there is room
     */
    static StockRowMetrics fit(int tile, int cell, int namedCell, int spread, int labelHeight,
                               int columns, int rows, int width, int height) {
        int gap = cell - tile;
        // A page full of named rows must fit, so the tile size never depends on which tiles are on the page.
        int minExtra = labelHeight == 0 ? 0 : Math.max(0, labelHeight - gap);
        int across = columns * cell - gap;
        int down = rows * cell - gap;
        int downRoom = height - labelHeight - minExtra * (rows - 1);
        float scale = Math.min(1f, Math.min(width / (float) across, downRoom / (float) down));
        if (scale < 1) {
            // Shrink the tiles only: the gap keeps the room the names were given.
            tile = Math.min((width - gap * (columns - 1)) / columns, (downRoom - gap * (rows - 1)) / rows);
        }
        int maxExtra = labelHeight == 0 ? 0 : Math.max(minExtra, namedCell - cell + spread);
        return new StockRowMetrics(Math.max(1, tile), gap, minExtra, maxExtra);
    }

    /** Extra height under each named row so that every page fits; {@code named} holds all rows of all pages. */
    int nameExtra(boolean[] named, int rowsPerPage, int labelHeight, int height) {
        int extra = maxNameExtra;
        for (int first = 0; first < named.length; first += rowsPerPage) {
            int last = Math.min(named.length, first + rowsPerPage) - 1;
            int count = 0;
            for (int row = first; row < last; row++) if (named[row]) count++;
            if (count == 0) continue;
            int room = height - (last - first + 1) * (unit + gap) + gap - (named[last] ? labelHeight : 0);
            extra = Math.min(extra, room / count);
        }
        return Math.max(minNameExtra, extra);
    }

    /** Top of every row from the top of its page. */
    int[] rowTops(boolean[] named, int rowsPerPage, int extra) {
        int[] tops = new int[named.length];
        for (int row = 0; row < tops.length; row++) {
            tops[row] = row % rowsPerPage == 0 ? 0 : tops[row - 1] + unit + gap + (named[row - 1] ? extra : 0);
        }
        return tops;
    }
}
