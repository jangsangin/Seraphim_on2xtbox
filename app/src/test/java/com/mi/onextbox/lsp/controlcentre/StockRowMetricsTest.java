package com.mi.onextbox.lsp.controlcentre;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/** Numbers from the 1272x2772 stock screen at 3.5 px per dp: 217 px tiles, 266 px cells, 308 px named cells. */
public class StockRowMetricsTest {
    private static final int LABEL = 63, ROWS = 7;

    private static StockRowMetrics fit(int width, int height) {
        return StockRowMetrics.fit(217, 266, 308, 14, LABEL, 4, ROWS, width, height);
    }

    @Test public void tilesKeepTheStockSizeAndNamedRowsTheStockPitch() {
        StockRowMetrics metrics = fit(1048, 2100);
        assertEquals(217, metrics.unit());
        assertEquals(49, metrics.gap());
        boolean[] named = {true, false, false, true, true, true, true};
        int extra = metrics.nameExtra(named, ROWS, LABEL, 2100);
        assertEquals(56, extra);
        assertArrayEquals(new int[]{0, 322, 588, 854, 1176, 1498, 1820}, metrics.rowTops(named, ROWS, extra));
    }

    @Test public void everyPageFitsEvenWhenAllRowsHaveNames() {
        boolean[] named = new boolean[14];
        Arrays.fill(named, true);
        for (int height = 1200; height <= 2300; height += 7) {
            StockRowMetrics metrics = fit(1048, height);
            int extra = metrics.nameExtra(named, ROWS, LABEL, height);
            int[] tops = metrics.rowTops(named, ROWS, extra);
            assertTrue(extra + metrics.gap() >= LABEL);
            assertEquals(0, tops[7]);
            assertTrue("height " + height, tops[6] + metrics.unit() + LABEL <= height);
            assertTrue(metrics.unit() <= 217);
        }
    }

    @Test public void narrowPanelShrinksTilesToItsWidth() {
        StockRowMetrics metrics = fit(900, 2100);
        assertTrue(4 * (metrics.unit() + metrics.gap()) - metrics.gap() <= 900);
    }

    @Test public void eighthRowMovesToTheNextPageAndTilesNeverCrossPages() {
        TileLayout stock = TileLayout.portrait(true);
        List<TileLayout.Cell> cells = stock.restore(
                List.of(TileLayout.Span.SMALL, TileLayout.Span.TALL),
                List.of(new TileLayout.Position(0, 7), new TileLayout.Position(1, 6)));
        assertEquals(1, stock.page(cells.get(0)));
        assertEquals(0, stock.pageRow(cells.get(0)));
        assertTrue(stock.isWithinGrid(cells.get(1)));
        assertEquals(8, TileLayout.portrait(false).rowsPerPage);
    }
}
