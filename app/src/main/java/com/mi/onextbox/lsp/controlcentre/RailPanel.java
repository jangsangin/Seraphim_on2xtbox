package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * An extra panel of the page rail, independent of the main grid: it has its own tile list, its own layout
 * (positions, sizes and folders in its own preferences) and its own grid. A tile in it is its own
 * {@link NativeTile} over the same stock tile, so the same tile can be on the main grid and on any number of
 * rail panels at once. The media player can be added too: each panel gets a stock media player of its own,
 * so it can sit on the main grid, the media panel and any rail panel at the same time. In the stock edit mode the panel shows "+ Add tiles", a list of the stock tiles to put
 * in or take out; the remove handle takes a tile out of this panel only.
 */
final class RailPanel extends FrameLayout {
    private final TileGrid grid;
    private final TileGrid.Pager pager;
    private final TextView addTiles, emptyHint;
    private final Consumer<List<String>> save;
    private final Map<String, TileSource> sources = new HashMap<>();
    private final java.util.function.Supplier<TileSource> mediaFactory;
    private final List<String> ids;
    private Map<String, NativeTile> available = Map.of();
    private boolean editing;

    RailPanel(Context context, SharedPreferences layout, List<String> ids, Consumer<List<String>> save,
              java.util.function.Supplier<TileSource> mediaFactory,
              ResizeSpring.Api springApi, BooleanSupplier isLocked, Runnable requestUnlock,
              ClassLoader stockLoader, FrameLayout folderHost) {
        super(context);
        this.ids = new ArrayList<>(ids);
        this.save = save;
        this.mediaFactory = mediaFactory;
        setClipChildren(false);
        setClipToPadding(false);
        grid = new TileGrid(context, new GridPreferences(layout), this::remove, springApi, null, null,
                isLocked, requestUnlock, stockLoader, folderHost);
        pager = new TileGrid.Pager(context);
        pager.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        addView(pager, new LayoutParams(-1, -1));

        float density = getResources().getDisplayMetrics().density;
        addTiles = new TextView(context);
        addTiles.setText(label("rail_panel_add_tiles"));
        addTiles.setTextColor(Color.WHITE);
        addTiles.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        addTiles.setGravity(Gravity.CENTER);
        int padH = Math.round(18 * density), padV = Math.round(9 * density);
        addTiles.setPadding(padH, padV, padH, padV);
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(100 * density);
        pill.setColor(0x33ffffff);
        addTiles.setBackground(pill);
        addTiles.setOnClickListener(this::showPicker);
        addTiles.setVisibility(GONE);
        LayoutParams chip = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        chip.bottomMargin = Math.round(24 * density);
        addView(addTiles, chip);

        emptyHint = new TextView(context);
        emptyHint.setText(label("rail_panel_empty"));
        emptyHint.setTextColor(0x99ffffff);
        emptyHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        emptyHint.setGravity(Gravity.CENTER);
        addView(emptyHint, new LayoutParams(-1, -2, Gravity.CENTER));
    }

    /** Texts follow the system language: Korean, Chinese or English. */
    private CharSequence label(String key) {
        String language = getResources().getConfiguration().getLocales().get(0).getLanguage();
        boolean ko = "ko".equals(language), zh = "zh".equals(language);
        return switch (key) {
            case "rail_panel_add_tiles" -> ko ? "+ 타일 추가" : zh ? "+ 添加磁贴" : "+ Add tiles";
            case "rail_panel_media" -> ko ? "미디어 플레이어" : zh ? "媒体播放器" : "Media player";
            default -> ko ? "편집에서 타일을 추가하세요" : zh ? "在编辑中添加磁贴" : "Add tiles in edit mode";
        };
    }

    private boolean touchable;

    /**
     * Only the panel on screen takes touches. Rail panels sit above the main grid in the pager, so a hidden
     * one must not swallow touches meant for the main grid's tiles.
     */
    void setTouchable(boolean touchable) { this.touchable = touchable; }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        return touchable && super.dispatchTouchEvent(event);
    }

    List<String> ids() { return List.copyOf(ids); }

    /**
     * New stock tile list: {@code stock} maps each tile id on the control centre to its stock tile source.
     * Tiles of this panel that the control centre no longer has are kept in the list but not shown.
     */
    void refresh(Map<String, NativeTile> stock) {
        available = stock;
        List<TileSource> shown = new ArrayList<>();
        for (String id : ids) {
            if (SystemControls.MEDIA_SPEC.equals(id)) {
                TileSource media = sources.get(id);
                if (media == null && mediaFactory != null) {
                    media = mediaFactory.get();
                    if (media != null) sources.put(id, media);
                }
                if (media != null) shown.add(media);
                continue;
            }
            NativeTile main = stock.get(id);
            if (main == null) continue;
            TileSource own = sources.get(id);
            if (!(own instanceof NativeTile tile) || !tile.wraps(main.stockTile())) {
                own = main.copy(getContext());
                if (own == null) continue;
                sources.put(id, own);
            }
            shown.add(own);
        }
        sources.keySet().retainAll(ids);
        grid.submit(shown);
        emptyHint.setVisibility(shown.isEmpty() && !editing ? VISIBLE : GONE);
    }

    void sync(PanelSettings.Appearance appearance, boolean wideFolders, boolean tileNames, boolean locked,
              boolean editing, boolean listening, TileLayout profile) {
        grid.setAppearance(appearance);
        grid.setWideFolders(wideFolders);
        grid.setTileNames(tileNames);
        grid.setLocked(locked);
        grid.setEditing(editing && !locked);
        grid.setListening(listening);
        if (this.editing != editing) {
            this.editing = editing;
            addTiles.setVisibility(editing && !locked ? VISIBLE : GONE);
            emptyHint.setVisibility(!grid.hasTiles() && !editing ? VISIBLE : GONE);
        }
    }

    void setViewportHeight(int height) { pager.setViewportHeight(height); }

    /** Bounds of this panel's tiles in panel coordinates, or false when it has none. */
    boolean contentBounds(android.graphics.RectF out) {
        if (!grid.pageContentBounds(pager.currentPage(), out)) return false;
        out.offset(grid.getLeft() - pager.getScrollX() + pager.getLeft(), grid.getTop() + pager.getTop());
        return true;
    }

    private void remove(String id) {
        if (!ids.remove(id)) return;
        save.accept(ids());
        refresh(available);
    }

    private void showPicker(View anchor) {
        List<String> choices = new ArrayList<>(available.keySet());
        Map<String, CharSequence> labels = new LinkedHashMap<>();
        for (String id : choices) {
            CharSequence label = available.get(id).currentLabel();
            labels.put(id, label == null || label.length() == 0 ? id : label);
        }
        choices.sort((a, b) -> labels.get(a).toString().compareToIgnoreCase(labels.get(b).toString()));
        if (mediaFactory != null) {
            // The media player first: it is not a stock quick tile, but each panel can have its own.
            choices.add(0, SystemControls.MEDIA_SPEC);
            labels.put(SystemControls.MEDIA_SPEC, label("rail_panel_media"));
        }
        // A popup of our own: the SystemUI theme gives PopupMenu white text on a white sheet.
        Context context = getContext();
        float density = getResources().getDisplayMetrics().density;
        android.widget.ListPopupWindow popup = new android.widget.ListPopupWindow(context);
        android.graphics.drawable.GradientDrawable sheet = new android.graphics.drawable.GradientDrawable();
        sheet.setColor(0xf0262628);
        sheet.setCornerRadius(22 * density);
        sheet.setStroke(Math.max(1, Math.round(density / 2)), 0x33ffffff);
        popup.setBackgroundDrawable(sheet);
        popup.setAnchorView(anchor);
        popup.setModal(true);
        popup.setWidth(Math.round(240 * density));
        popup.setHeight(Math.round(Math.min(choices.size() * 52 + 16, 420) * density));
        popup.setAdapter(new android.widget.BaseAdapter() {
            @Override public int getCount() { return choices.size(); }
            @Override public Object getItem(int position) { return choices.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convert, android.view.ViewGroup parent) {
                TextView row = convert instanceof TextView text ? text : new TextView(context);
                if (convert == null) {
                    row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                    row.setSingleLine(true);
                    row.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    int pad = Math.round(18 * density);
                    row.setPadding(pad, 0, pad, 0);
                    row.setMinHeight(Math.round(52 * density));
                    row.setCompoundDrawablePadding(Math.round(10 * density));
                }
                String id = choices.get(position);
                boolean added = ids.contains(id);
                row.setText(labels.get(id));
                row.setTextColor(added ? 0xffffffff : 0xccffffff);
                row.setCompoundDrawablesRelative(null, null, added ? checkMark(density) : null, null);
                return row;
            }
        });
        popup.setOnItemClickListener((parent, view, position, rowId) -> {
            String id = choices.get(position);
            if (ids.contains(id)) ids.remove(id);
            else ids.add(id);
            save.accept(ids());
            refresh(available);
            // Stays open so several tiles can be picked in one go.
            ((android.widget.BaseAdapter) parent.getAdapter()).notifyDataSetChanged();
        });
        popup.show();
        if (popup.getListView() != null) {
            popup.getListView().setDivider(null);
            popup.getListView().setSelector(new android.graphics.drawable.ColorDrawable(0x1affffff));
        }
    }

    private static android.graphics.drawable.Drawable checkMark(float density) {
        int size = Math.round(20 * density);
        android.graphics.drawable.ShapeDrawable mark = new android.graphics.drawable.ShapeDrawable(
                new android.graphics.drawable.shapes.Shape() {
                    @Override public void draw(android.graphics.Canvas canvas, android.graphics.Paint paint) {
                        paint.setColor(0xff4c8dff);
                        paint.setStyle(android.graphics.Paint.Style.FILL);
                        float r = getWidth() / 2f;
                        canvas.drawCircle(r, r, r, paint);
                        paint.setColor(0xffffffff);
                        paint.setStyle(android.graphics.Paint.Style.STROKE);
                        paint.setStrokeWidth(r * 0.22f);
                        paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                        paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
                        android.graphics.Path tick = new android.graphics.Path();
                        tick.moveTo(r * 0.55f, r * 1.02f);
                        tick.lineTo(r * 0.88f, r * 1.35f);
                        tick.lineTo(r * 1.48f, r * 0.7f);
                        canvas.drawPath(tick, paint);
                    }
                });
        mark.setBounds(0, 0, size, size);
        mark.setIntrinsicWidth(size);
        mark.setIntrinsicHeight(size);
        return mark;
    }

    void dispose() {
        grid.setListening(false);
        grid.dispose();
    }
}
