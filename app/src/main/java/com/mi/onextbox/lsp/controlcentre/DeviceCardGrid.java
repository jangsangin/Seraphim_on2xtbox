package com.mi.onextbox.lsp.controlcentre;

import android.graphics.Rect;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Puts the cards of an active My Devices tile on the grid's own columns. With devices connected the plug-in shows
 * several cards in a row (a 2x1 watch, 1x1 earbuds, the 1x1 entrance) laid out for the stock grid, whose tile and
 * gap sizes differ from ours: on a 842x185 px row they were 172 px tiles with 41 px gaps that ended 30 px early.
 * Scaling the whole row cannot line them up, so each card gets its cells' exact bounds.
 */
final class DeviceCardGrid {
    private record Placed(View card, View inner, int span, int left) {}

    private final Map<ViewGroup, boolean[]> unclipped = new LinkedHashMap<>();
    private String lastTrace;
    private int traces;

    /**
     * Before every draw; only touches cards that are off their cells.
     *
     * @param width the tile's width in the grid, over {@code columns} cells with {@code gap} between them
     */
    void update(ViewGroup tile, int width, int height, int columns, int gap) {
        float scale = tile.getScaleX();
        if (width <= 0 || height <= 0 || !(scale > 0)) return;
        List<View> found = new ArrayList<>(4);
        DeviceCardCorners.find(tile, found);
        List<Placed> cards = new ArrayList<>(found.size());
        int cells = 0;
        Rect bounds = new Rect();
        for (View card : found) {
            if (card.getWidth() <= 0 || !visible(card, tile)) continue;
            View inner = DeviceCardCorners.innerOf(card);
            if (inner == null || inner.getWidth() <= 0) inner = card;
            int span = DeviceCardCorners.columns(card);
            bounds.set(0, 0, 0, 0);
            tile.offsetDescendantRectToMyCoords(card, bounds);
            cards.add(new Placed(card, inner, span, bounds.left));
            cells += span;
        }
        // One card already fills the tile. More cells than the tile has: two card sets overlap in a transition, or
        // the row scrolls; both are the plug-in's own business.
        if (cards.size() < 2 || cells > columns) return;
        cards.sort(Comparator.comparingInt(Placed::left));
        ViewGroup row = commonParent(cards, tile);
        if (row == null) return;

        float cell = (width - gap * (columns - 1)) / (float) columns;
        Rect rowBounds = new Rect();
        tile.offsetDescendantRectToMyCoords(row, rowBounds);
        int column = 0, moved = 0;
        for (Placed placed : cards) {
            // The card's cells in the grid tile, then in the scaled stock layout.
            float left = column * (cell + gap), right = left + placed.span() * cell + (placed.span() - 1) * gap;
            column += placed.span();
            int l = Math.round((left - tile.getTranslationX()) / scale) - rowBounds.left;
            int r = Math.round((right - tile.getTranslationX()) / scale) - rowBounds.left;
            int t = Math.round(-tile.getTranslationY() / scale) - rowBounds.top;
            int b = Math.round((height - tile.getTranslationY()) / scale) - rowBounds.top;
            if (place(placed, row, l, t, r, b)) moved++;
        }
        for (ViewGroup current = row; ; current = (ViewGroup) current.getParent()) {
            unclip(current);
            if (current == tile) break;
        }
        if (moved > 0) trace(cards, width, height, scale);
    }

    /** Lets the stock layout have its clipping back; its next layout pass puts the cards back by itself. */
    void restore() {
        for (Map.Entry<ViewGroup, boolean[]> entry : unclipped.entrySet()) {
            entry.getKey().setClipChildren(entry.getValue()[0]);
            entry.getKey().setClipToPadding(entry.getValue()[1]);
            entry.getKey().requestLayout();
        }
        unclipped.clear();
    }

    private void unclip(ViewGroup group) {
        if (unclipped.containsKey(group)) return;
        unclipped.put(group, new boolean[]{group.getClipChildren(), group.getClipToPadding()});
        group.setClipChildren(false);
        group.setClipToPadding(false);
    }

    private static boolean visible(View view, View root) {
        for (View current = view; current != root; current = (View) current.getParent()) {
            if (current.getVisibility() != View.VISIBLE || current.getAlpha() == 0) return false;
            if (!(current.getParent() instanceof View)) return false;
        }
        return true;
    }

    private static ViewGroup commonParent(List<Placed> cards, ViewGroup tile) {
        for (Object current = cards.get(0).card().getParent(); current instanceof ViewGroup group;
             current = group.getParent()) {
            boolean all = true;
            for (Placed placed : cards) all &= contains(group, placed.card());
            if (all) return group;
            if (group == tile) return null;
        }
        return null;
    }

    private static boolean contains(ViewGroup group, View view) {
        for (Object current = view.getParent(); current instanceof View parent; current = parent.getParent()) {
            if (parent == group) return true;
        }
        return false;
    }

    /** Lays the card (and the wrappers between it and the row) out so that its visible plate fills the bounds. */
    private static boolean place(Placed placed, ViewGroup row, int left, int top, int right, int bottom) {
        View card = placed.card(), inner = placed.inner();
        Rect plate = new Rect(0, 0, inner.getWidth(), inner.getHeight());
        if (inner != card) ((ViewGroup) card).offsetDescendantRectToMyCoords(inner, plate);
        // Keep the card's own insets around its plate.
        left -= plate.left;
        top -= plate.top;
        right += card.getWidth() - plate.right;
        bottom += card.getHeight() - plate.bottom;
        int width = right - left, height = bottom - top;
        if (width <= 0 || height <= 0) return false;
        Rect now = new Rect();
        row.offsetDescendantRectToMyCoords(card, now);
        if (Math.abs(now.left - left) <= 1 && Math.abs(now.top - top) <= 1
                && Math.abs(card.getWidth() - width) <= 1 && Math.abs(card.getHeight() - height) <= 1) return false;

        List<View> chain = new ArrayList<>(3);
        for (View current = card; current != row; current = (View) current.getParent()) chain.add(0, current);
        for (int i = 0; i < chain.size(); i++) {
            View view = chain.get(i);
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            if (i == 0) view.layout(left, top, right, bottom);
            else view.layout(0, 0, width, height);
        }
        return true;
    }

    private void trace(List<Placed> cards, int width, int height, float scale) {
        if (traces >= 20) return;
        StringBuilder text = new StringBuilder("My Devices cards on the grid: tile ").append(width).append('x')
                .append(height).append(" scale ").append(scale);
        for (Placed placed : cards) {
            text.append(" [").append(placed.card().getClass().getSimpleName()).append(' ').append(placed.span())
                    .append(" col, stock left ").append(placed.left()).append(", now ")
                    .append(placed.card().getWidth()).append('x').append(placed.card().getHeight()).append(']');
        }
        String message = text.toString();
        if (message.equals(lastTrace)) return;
        lastTrace = message;
        traces++;
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG, message, null);
    }
}
