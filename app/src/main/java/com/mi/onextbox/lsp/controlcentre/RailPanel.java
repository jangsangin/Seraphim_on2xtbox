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
    void refreshTileMaterials() { grid.refreshTileMaterials(); }

    /** This panel's own view of a tile, for the stock detail window to grow from and shrink to. */
    View dialogAnchor(String spec) { return grid.dialogAnchor(spec); }

    private final TileGrid.Pager pager;
    private final TextView addTiles, emptyHint;
    private final Consumer<List<String>> save;
    private final Map<String, TileSource> sources = new HashMap<>();
    private final java.util.function.Function<String, TileSource> mediaFactory;
    private final List<String> ids;
    private Map<String, NativeTile> available = Map.of();
    private boolean editing, wideProfile;

    RailPanel(Context context, SharedPreferences layout, List<String> ids, Consumer<List<String>> save,
              java.util.function.Function<String, TileSource> mediaFactory,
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
        // Outside edit mode the stock tiles keep the slide from the pager; this pager takes sideways slides itself.
        pager.setPagesOverTiles(true);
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
        // A stock QS capsule (SmoothCornersGradientDrawable, round type), the shape of the stock pills.
        addTiles.setBackground(StockSurface.capsule(context, 0x33ffffff));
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

    /**
     * True when a sideways slide on this panel turns its pages. The stock shade pager above (notifications and
     * control centre side by side) asks this before taking a sideways slide for itself, as it does for the main
     * panel; without it the stock pager could take the slide and the panel would not turn its page.
     */
    boolean wantsPageSwipe(android.view.MotionEvent event) {
        return touchable && !touchesBlocked && (pager.startsPageSlide(event) || pager.wantsPageSwipe(event));
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        return touchable && !touchesBlocked && super.dispatchTouchEvent(event);
    }

    List<String> ids() { return List.copyOf(ids); }

    /** This panel's visible tiles, one by one, for the stock notification and control centre sideways slide. */
    PanelAnimation.SwipeTargets horizontalTargets() {
        return grid.horizontalTargets(pager.currentPage());
    }

    void resetHorizontalTargets() { grid.resetHorizontalTargets(); }

    /** The stock notification / control centre slide is running: the pager must not cut the sliding tiles. */
    void setHorizontalSwipe(boolean active) { pager.setHorizontalSwipe(active); }

    void refreshPluginHosts(boolean mounted, boolean stockEditing) { grid.refreshPluginHosts(mounted, stockEditing); }
    void refreshPluginHosts(boolean mounted, boolean stockEditing, boolean onScreen) {
        grid.refreshPluginHosts(mounted, stockEditing, onScreen);
    }

    /** Takes the saved tile list over when it differs (another catalog pass may have saved it). */
    boolean syncIds(List<String> saved) {
        if (saved.equals(ids)) return false;
        trace("Rail panel: list " + ids + " replaced by saved " + saved);
        ids.clear();
        ids.addAll(saved);
        return true;
    }

    /**
     * New stock tile list: {@code stock} maps each tile id on the control centre to its stock tile source.
     * Tiles of this panel that the control centre no longer has are kept in the list but not shown.
     */
    void refresh(Map<String, NativeTile> stock) {
        available = stock;
        List<TileSource> shown = new ArrayList<>();
        for (String id : ids) {
            if (isCard(id)) {
                // Media, brightness, volume and My Devices are views of their own.
                TileSource source = sources.get(id);
                if (source == null && mediaFactory != null) {
                    source = mediaFactory.apply(id);
                    if (source != null) sources.put(id, source);
                }
                if (source != null) shown.add(source);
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

    /** Whether the tile is a stock-only card (a view of its own) and not a stock quick tile. */
    static boolean isCard(String id) {
        return SystemControls.MEDIA_SPEC.equals(id) || SystemControls.SLIDER_IDS.contains(id)
                || NativePluginTile.DEVICE_SPEC.equals(id);
    }

    /** The tiles a stock catalog entry stands for: brightness and volume are two, as on the main panel. */
    static List<String> tileIds(String spec) {
        return SystemControls.SLIDER_SPEC.equals(spec) ? SystemControls.SLIDER_IDS : List.of(spec);
    }

    /** The catalog entries this panel already has in full; with one slider missing its entry can still be tapped. */
    java.util.Set<String> catalogSpecs() {
        java.util.Set<String> specs = new java.util.HashSet<>(ids);
        if (ids.containsAll(SystemControls.SLIDER_IDS)) specs.add(SystemControls.SLIDER_SPEC);
        return specs;
    }

    void sync(PanelSettings.Appearance appearance, TileLayout.Span folderSpan, boolean tileNames, boolean locked,
              boolean lockScreenActions, boolean editing, boolean listening, TileLayout profile,
              boolean stockTileSize) {
        grid.setAppearance(appearance);
        grid.setFolderSpan(folderSpan);
        grid.setTileNames(tileNames);
        grid.setLockScreenActions(lockScreenActions);
        grid.setLocked(locked);
        grid.setEditing(editing && !locked && profile == null);
        grid.setListening(listening);
        // Landscape uses the main grid's 6x4 layout, so an extra panel's tiles are laid out like the main panel's.
        if ((profile != null) != wideProfile) {
            wideProfile = profile != null;
            grid.setProfile(wideProfile ? profile : TileLayout.portrait(stockTileSize));
        }
        grid.setStockSize(stockTileSize);
        if (this.editing != editing) {
            this.editing = editing;
            if (!editing) hideSheet();
            // Tiles are added with the stock "+" and its catalog, which now targets this panel.
            addTiles.setVisibility(GONE);
            emptyHint.setVisibility(!grid.hasTiles() && !editing ? VISIBLE : GONE);
        }
    }

    void setViewportHeight(int height) { pager.setViewportHeight(height); }

    /** Follows the stock rows' pull and rebound motion, like the main panel's grid. */
    void mirrorVerticalRows(List<PanelAnimation.RowPose> rows, float cascade) { grid.mirrorVerticalRows(rows, cascade); }
    void settleVerticalRows() { grid.settleVerticalRows(); }

    /** Bounds of this panel's tiles in panel coordinates, or false when it has none. */
    boolean contentBounds(android.graphics.RectF out) {
        if (!grid.fullPageBounds(pager.currentPage(), out)) return false;
        out.offset(grid.getLeft() - pager.getScrollX() + pager.getLeft(), grid.getTop() + pager.getTop());
        return true;
    }

    /** Adds a tile picked in the stock catalog. */
    private boolean touchesBlocked;

    /** While the stock catalog is open over this panel, touches go past it to the catalog. */
    void setTouchesBlocked(boolean blocked) {
        if (touchesBlocked == blocked) return;
        touchesBlocked = blocked;
        if (blocked) {
            // End any gesture the panel was in the middle of.
            long now = android.os.SystemClock.uptimeMillis();
            android.view.MotionEvent cancel = android.view.MotionEvent.obtain(now, now,
                    android.view.MotionEvent.ACTION_CANCEL, 0, 0, 0);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
        }
    }

    /** Logs to the LSPosed module log with where the call came from (kept for diagnosing lost tiles). */
    static void trace(String message) {
        StringBuilder where = new StringBuilder();
        StackTraceElement[] stack = new Throwable().getStackTrace();
        for (int i = 1; i < Math.min(stack.length, 9); i++) {
            where.append(" < ").append(stack[i].getClassName().replaceAll(".*\\.", "")).append('.')
                    .append(stack[i].getMethodName()).append(':').append(stack[i].getLineNumber());
        }
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(android.util.Log.INFO, ControlCentreModule.TAG,
                message + where, null);
    }

    void addTile(String id, Map<String, NativeTile> stock) {
        for (String tile : tileIds(id)) if (!ids.contains(tile)) ids.add(tile);
        refresh(stock);
    }

    private void remove(String id) {
        trace("Rail panel: remove " + id + " from " + ids);
        if (!ids.remove(id)) return;
        save.accept(ids());
        refresh(available);
    }

    private FrameLayout sheet;

    /**
     * The add sheet, like the stock one: a glass sheet from the bottom with "tap a tile to add" and each tile
     * that is not in this panel yet as its round icon and name. Tapping adds it to this panel only.
     */
    private void showPicker(View anchor) {
        if (sheet != null) return;
        Context context = getContext();
        float density = getResources().getDisplayMetrics().density;
        boolean ko = "ko".equals(getResources().getConfiguration().getLocales().get(0).getLanguage());
        sheet = new FrameLayout(context);
        sheet.setClickable(true);
        sheet.setOnClickListener(view -> hideSheet());
        sheet.setBackgroundColor(0x33000000);

        android.widget.LinearLayout body = new android.widget.LinearLayout(context);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        body.setClickable(true);
        // The stock smooth corners (OplusQsSmoothRoundUtil at the stock 32 dp design radius). They go round
        // all four corners, so the sheet reaches past the screen's bottom edge by one corner.
        float corner = 32 * density;
        body.setBackground(StockSurface.rounded(context, 32, 0xe6303034));
        int pad = Math.round(18 * density);
        body.setPadding(pad, Math.round(22 * density), pad, Math.round(12 * density + corner));

        TextView heading = new TextView(context);
        heading.setText(ko ? "추가할 타일을 탭하세요" : "Tap a tile to add it");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        heading.setGravity(Gravity.CENTER);
        body.addView(heading, new android.widget.LinearLayout.LayoutParams(-1, -2));

        android.widget.ScrollView scroll = new android.widget.ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        android.widget.GridLayout tiles = new android.widget.GridLayout(context);
        tiles.setColumnCount(4);
        tiles.setPadding(0, Math.round(14 * density), 0, 0);
        scroll.addView(tiles, new android.widget.ScrollView.LayoutParams(-1, -2));
        android.widget.LinearLayout.LayoutParams scrollParams = new android.widget.LinearLayout.LayoutParams(-1, 0, 1);
        body.addView(scroll, scrollParams);
        fillSheet(tiles, density);

        LayoutParams bodyParams = new LayoutParams(-1, Math.round(getHeight() * .62f + corner), Gravity.BOTTOM);
        bodyParams.bottomMargin = -Math.round(corner);
        sheet.addView(body, bodyParams);
        addView(sheet, new LayoutParams(-1, -1));
        body.setTranslationY(getHeight() * .62f);
        body.animate().translationY(0).setDuration(320)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(2)).start();
    }

    private void fillSheet(android.widget.GridLayout tiles, float density) {
        tiles.removeAllViews();
        List<String> choices = new ArrayList<>();
        if (mediaFactory != null && !ids.contains(SystemControls.MEDIA_SPEC)) choices.add(SystemControls.MEDIA_SPEC);
        List<String> stock = new ArrayList<>();
        Map<String, CharSequence> labels = new HashMap<>();
        for (String id : available.keySet()) {
            if (ids.contains(id)) continue;
            CharSequence label = available.get(id).currentLabel();
            labels.put(id, label == null || label.length() == 0 ? id : label);
            stock.add(id);
        }
        stock.sort((a, b) -> labels.get(a).toString().compareToIgnoreCase(labels.get(b).toString()));
        choices.addAll(stock);
        int size = Math.round(62 * density);
        for (String id : choices) {
            android.widget.LinearLayout cell = new android.widget.LinearLayout(getContext());
            cell.setOrientation(android.widget.LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            int cellPad = Math.round(6 * density);
            cell.setPadding(0, cellPad, 0, cellPad);
            android.widget.ImageView icon = new android.widget.ImageView(getContext());
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(0x33ffffff);
            icon.setBackground(circle);
            int inset = Math.round(18 * density);
            icon.setPadding(inset, inset, inset, inset);
            android.graphics.drawable.Drawable drawable = SystemControls.MEDIA_SPEC.equals(id)
                    ? musicIcon(density) : available.get(id).currentIcon();
            if (drawable != null) {
                drawable.setTint(Color.WHITE);
                icon.setImageDrawable(drawable);
            }
            cell.addView(icon, new android.widget.LinearLayout.LayoutParams(size, size));
            TextView name = new TextView(getContext());
            name.setText(SystemControls.MEDIA_SPEC.equals(id) ? label("rail_panel_media") : labels.get(id));
            name.setTextColor(0xccffffff);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            name.setGravity(Gravity.CENTER);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            android.widget.LinearLayout.LayoutParams nameParams = new android.widget.LinearLayout.LayoutParams(-1, -2);
            nameParams.topMargin = Math.round(6 * density);
            cell.addView(name, nameParams);
            cell.setOnClickListener(view -> {
                StockHaptics.perform(view, android.view.HapticFeedbackConstants.CONTEXT_CLICK);
                if (!ids.contains(id)) ids.add(id);
                save.accept(ids());
                refresh(available);
                fillSheet(tiles, density);
            });
            android.widget.GridLayout.LayoutParams params = new android.widget.GridLayout.LayoutParams(
                    android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED),
                    android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f));
            params.width = 0;
            tiles.addView(cell, params);
        }
    }

    private static android.graphics.drawable.Drawable musicIcon(float density) {
        android.graphics.drawable.ShapeDrawable note = new android.graphics.drawable.ShapeDrawable(
                new android.graphics.drawable.shapes.Shape() {
                    @Override public void draw(android.graphics.Canvas canvas, android.graphics.Paint paint) {
                        float w = getWidth(), h = getHeight();
                        paint.setStyle(android.graphics.Paint.Style.FILL);
                        canvas.drawOval(w * .12f, h * .66f, w * .44f, h * .92f, paint);
                        canvas.drawOval(w * .58f, h * .56f, w * .9f, h * .82f, paint);
                        canvas.drawRect(w * .36f, h * .14f, w * .44f, h * .8f, paint);
                        canvas.drawRect(w * .82f, h * .06f, w * .9f, h * .7f, paint);
                        android.graphics.Path beam = new android.graphics.Path();
                        beam.moveTo(w * .36f, h * .14f);
                        beam.lineTo(w * .9f, h * .04f);
                        beam.lineTo(w * .9f, h * .2f);
                        beam.lineTo(w * .36f, h * .3f);
                        beam.close();
                        canvas.drawPath(beam, paint);
                    }
                });
        int size = Math.round(26 * density);
        note.setIntrinsicWidth(size);
        note.setIntrinsicHeight(size);
        return note;
    }

    private void hideSheet() {
        if (sheet == null) return;
        View closing = sheet;
        sheet = null;
        removeView(closing);
    }

    void dispose() {
        grid.setListening(false);
        grid.dispose();
    }
}
