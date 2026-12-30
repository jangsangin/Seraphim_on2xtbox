package com.mi.onextbox.lsp.controlcentre;

import android.view.View;

/** Tells the glass engine which containers belong to this grid. Release builds shorten their class names. */
public final class GridViews {
    private GridViews() {}

    public static boolean owns(View view) {
        return view instanceof TileGrid || view instanceof TileGrid.TileView || view instanceof TileGrid.Pager
                || view instanceof RailPanel || view instanceof RailMediaPanel || view instanceof StockExpandedPlayer;
    }
}
