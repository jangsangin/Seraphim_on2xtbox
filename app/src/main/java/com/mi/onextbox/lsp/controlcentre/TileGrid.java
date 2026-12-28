package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.database.ContentObserver;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.view.animation.DecelerateInterpolator;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

final class TileGrid extends ViewGroup {
    private TileLayout layout = new TileLayout(TileLayout.COLUMNS, TileLayout.ROWS_PER_PAGE);
    private static final Typeface LABEL_FONT = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final int RESIZE_ACTION = View.generateViewId();
    private static final int REMOVE_ACTION = View.generateViewId();
    private static final long DROP_DWELL_MS = 35;
    private static final long FOLDER_DWELL_MS = 450;
    private static final int FOLDER_PREVIEW_COUNT = 7;
    private static final int FOLDER_FALLBACK_COLOR = 0xa632353c;
    /** Folder card columns in landscape: two portrait folder widths side by side, so it stays within the short screen. */
    private static final int LANDSCAPE_FOLDER_COLUMNS = 8;
    private static final int FOLDER_CAPACITY = 8;
    private static final String SYSTEM_STROKE = "system_material_stroke_enable";
    private static final long EDGE_PAGE_DELAY_MS = 420;
    private static final float HOVER_KEEP_RADIUS = .58f;
    private final Map<String, TileView> tiles = new LinkedHashMap<>();
    private final GridPreferences preferences;
    private final Consumer<String> remove;
    private final BooleanSupplier isDeviceLocked;
    private final Runnable requestUnlock;
    private boolean locked;
    /** ONextBox option: tiles act on the lock screen without asking to unlock first. */
    private boolean lockScreenActions;
    private final ResizeSpring.Api springApi;
    private final NativeReflow reflow;
    private final Object itemAnimator;
    private final Runnable finishResize = this::finishResize;
    private final Runnable turnDragPage = this::turnDragPage;
    private final Runnable previewOccupiedDrop = this::previewOccupiedDrop;
    private final Runnable settleDragMagnet = this::settleDragMagnet;
    private final Runnable armFolderDrop = this::armFolderDrop;
    private final List<TileView> views = new ArrayList<>();
    private final List<TileLayout.Cell> occupied = new ArrayList<>();
    private final Paint emptyCell = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF moveFrame = new RectF();
    private final RenderEffect[] dragBlur = new RenderEffect[9];
    private final Set<TileLayout.Cell> manuallyPlaced = new HashSet<>();
    private final boolean[] joinedRows = new boolean[TileLayout.MAX_SAVED_ROWS];
    private int gap;
    /** Stock size only: top of every row from the top of its page (rows with names are taller). */
    private int[] rowTops = new int[0];
    private final int stockTile, stockCell, stockNamedCell;
    private String lastStockSize;
    private final int resizeOvertravel;
    private final int touchSlop;
    private final RectF resizeStart = new RectF();
    private final RectF dragStart = new RectF();
    private final Map<TileLayout.Span, List<TileLayout.Cell>> resizeChoices = new LinkedHashMap<>();
    private boolean editing;
    private final java.util.Set<String> gripCornerLogged = new java.util.HashSet<>();
    private boolean listening;
    private boolean animateLayout;
    private int unit;
    private int pageStep, gridLeft, pageCount = 1;
    private int nativeSwipePage = -1;
    private int contentRows;
    private TileView gesture;
    private int pointer = -1;
    private float downX, downY;
    private float dragDx, dragDy;
    private int pagePointer = -1;
    private float pageFingerX, pageFingerY;
    private boolean secondFingerPaged;
    private boolean tileNames;
    private PanelSettings.Appearance appearance = PanelSettings.DEFAULT_APPEARANCE;
    private final int stockTileLabelLayout, stockTileLabelId;
    private final int tileNameTextSize, tileNameLineHeight, tileNameTop;
    private final StockLabelApi stockLabelApi;
    private float dragSpeed, lastFingerX, lastFingerY;
    private long lastFingerTime, lastFingerMotion;
    private int dragPageDirection;
    private boolean resizing, resizeMoved, removing, moving;
    private boolean settling;
    private TileLayout.Span snap;
    private int minWidth, minHeight, maxWidth, maxHeight;
    private TileLayout.Cell dropCell;
    private TileLayout.Cell hoverCell;
    private List<TileLayout.Cell> previewLayout;
    private List<TileLayout.Cell> resizeTargetLayout;
    private FullWidthResize lastFullWidthResize;
    private ResizeSpring spring;
    private List<TileSource> installedSources = List.of();
    private final Map<String, List<String>> folders;
    private final Map<String, TileLayout.Span> folderMemberSizes;
    private TileView folderHover;
    private boolean folderDropArmed;
    private TileView folderFlight;
    private FolderCreation pendingFolderCreation;

    private record FolderCreation(String id, RectF first, RectF second) {}
    private TileView presentedFolderTarget, presentedFolderDrag;
    private ValueAnimator folderHoverAnimator;
    private float folderHoverProgress;
    private final FrameLayout folderHost;
    private final FolderSpring.Api folderSpring;
    private FolderPanel openFolder;
    private TileLayout.Span folderSpan = TileLayout.Span.SMALL;
    private boolean folderStrokeEnabled = true;
    private final ContentObserver folderStrokeObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { updateFolderStrokeSetting(); }
    };

    /** SystemUI's class loader, for the stock tile press (PressFeedbackHelper). */
    private final ClassLoader stockClasses;
    private android.graphics.drawable.Drawable removeIcon;
    private boolean removeIconTried;
    private int removeIconSize;

    /** SystemUI's editor remove badge (DeformationFrameLayout's remove_icon_view image), or null. */
    private android.graphics.drawable.Drawable stockRemoveIcon() {
        if (removeIconTried) return removeIcon;
        removeIconTried = true;
        int id = stockResource("oplus_ic_qs_customizer_remove", "drawable");
        try {
            removeIcon = id == 0 ? null : getResources().getDrawable(id, getContext().getTheme());
        } catch (RuntimeException unavailable) {
            removeIcon = null;
        }
        removeIconSize = stockDimension("qs_edit_tile_add_remove_icon_size", 20);
        moduleLog(android.util.Log.INFO, removeIcon == null
                ? "Edit remove badge: stock drawable missing, drawing our own"
                : "Edit remove badge: stock oplus_ic_qs_customizer_remove, " + removeIconSize + " px");
        return removeIcon;
    }

    /** The stock editor's PressAnim values: pressed 920/1000, lifted 1100/1000 (folder members keep 1.08). */
    private static final float DRAG_PRESS_SCALE = .92f, DRAG_LIFT_SCALE = 1.1f;
    private static final android.view.animation.PathInterpolator PRESS_CURVE =
            new android.view.animation.PathInterpolator(.4f, 0f, .2f, 1f);
    private java.lang.reflect.Constructor<?> stockPressType;
    private boolean stockPressTried;

    private static void moduleLog(int priority, String message) {
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(priority, ControlCentreModule.TAG, message, null);
    }

    private static void moduleLog(int priority, String message, Throwable error) {
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(priority, ControlCentreModule.TAG, message, error);
    }

    /**
     * How far the press shrink of the grid tile around {@code inner} moves inner's top left corner from its resting
     * place, as {x, y} px, or null when inner is in no grid tile or its tile is not shrunk.
     */
    static float[] pressShift(View inner) {
        for (android.view.ViewParent parent = inner.getParent(); parent instanceof View view; parent = view.getParent()) {
            if (!(view instanceof TileView tile)) continue;
            View scaled = tile.material;
            float scaleX = scaled.getScaleX(), scaleY = scaled.getScaleY();
            if (scaleX == 1 && scaleY == 1) return null;
            android.graphics.Rect corner = new android.graphics.Rect();
            tile.material.offsetDescendantRectToMyCoords(inner, corner);
            return new float[]{(scaled.getPivotX() - corner.left) * (1 - scaleX),
                    (scaled.getPivotY() - corner.top) * (1 - scaleY)};
        }
        return null;
    }

    /** A new stock QsTilePressFeedback (a View.OnTouchListener) scaling {@code target}, or null. */
    private View.OnTouchListener stockPress(View target) {
        if (!stockPressTried) {
            stockPressTried = true;
            try {
                stockPressType = stockClasses.loadClass("com.oplus.systemui.qs.base.tile.PressFeedbackHelper$QsTilePressFeedback")
                        .getConstructor(View.class);
                moduleLog(android.util.Log.INFO, "Tile press: using SystemUI PressFeedbackHelper.QsTilePressFeedback");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                moduleLog(android.util.Log.WARN, "Tile press: stock feedback unavailable, using 0.92 scale", unavailable);
            }
        }
        if (stockPressType == null) return null;
        try {
            return (View.OnTouchListener) stockPressType.newInstance(target);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failed) {
            moduleLog(android.util.Log.WARN, "Tile press: unable to make the stock feedback", failed);
            return null;
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        cornerObserver = getViewTreeObserver();
        cornerObserver.addOnPreDrawListener(cornerGuard);
        getContext().getContentResolver().registerContentObserver(
                Settings.System.getUriFor(SYSTEM_STROKE), false, folderStrokeObserver);
        updateFolderStrokeSetting();
    }

    @Override protected void onDetachedFromWindow() {
        if (cornerObserver != null && cornerObserver.isAlive()) cornerObserver.removeOnPreDrawListener(cornerGuard);
        cornerObserver = null;
        getContext().getContentResolver().unregisterContentObserver(folderStrokeObserver);
        super.onDetachedFromWindow();
    }

    private void updateFolderStrokeSetting() {
        // Match ColorOS QSPersonalityRepository: the stroke is enabled only for value 1.
        folderStrokeEnabled = Settings.System.getInt(getContext().getContentResolver(), SYSTEM_STROKE, 0) == 1;
        for (TileView member : tiles.values()) {
            if (member.nativeView instanceof FolderPreview preview) preview.invalidate();
            if (member.inFolderPanel) member.material.invalidate();
        }
        if (openFolder != null && openFolder.preview != null) openFolder.preview.applyTileStrokes();
    }

    void setFolderSpan(TileLayout.Span span) {
        if (folderSpan.equals(span)) return;
        closeFolder();
        folderSpan = span;
    }

    boolean hasFolderTouch(MotionEvent event) {
        return openFolder != null && event.getActionMasked() != MotionEvent.ACTION_DOWN;
    }

    private record FullWidthResize(TileView tile, TileLayout.Span previousSize,
                                   List<TileLayout.Cell> before, List<TileLayout.Cell> after) {}

    TileGrid(Context context, GridPreferences preferences, Consumer<String> remove,
             ResizeSpring.Api springApi, NativeReflow reflow, Object itemAnimator,
             BooleanSupplier isDeviceLocked, Runnable requestUnlock, ClassLoader stockLoader, FrameLayout folderHost) {
        super(context);
        this.preferences = preferences;
        this.folderHost = folderHost;
        folderSpring = FolderSpring.Api.resolve(stockLoader);
        stockClasses = stockLoader;
        folders = preferences.folders();
        folderMemberSizes = preferences.folderMemberSizes();
        this.remove = remove;
        this.isDeviceLocked = isDeviceLocked;
        this.requestUnlock = requestUnlock;
        this.springApi = springApi;
        this.reflow = reflow;
        this.itemAnimator = itemAnimator;
        gap = dp(12);
        stockTile = stockPixels(stockLoader, StockRowMetrics.TILE_DP);
        stockCell = stockPixels(stockLoader, StockRowMetrics.CELL_DP);
        stockNamedCell = stockPixels(stockLoader, StockRowMetrics.NAMED_CELL_DP);
        stockTileLabelLayout = stockResource("oplus_separate_qs_tile_label", "layout");
        stockTileLabelId = stockResource("tile_label_text", "id");
        stockLabelApi = StockLabelApi.resolve(stockLoader);
        LabelMetrics metrics = stockLabelMetrics(stockLoader);
        tileNameTextSize = metrics.textSize();
        tileNameLineHeight = metrics.lineHeight();
        tileNameTop = stockDimension("qs_one_x_one_label_margin_top", 4);
        resizeOvertravel = dp(12);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        for (int i = 1; i < dragBlur.length; i++) {
            float radius = i * .5f * getResources().getDisplayMetrics().density;
            dragBlur[i] = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL);
        }
        setWillNotDraw(false);
        emptyCell.setStyle(Paint.Style.STROKE);
        emptyCell.setStrokeWidth(dp(1));
        setClipChildren(false);
        setClipToPadding(false);
        setPadding(dp(8), dp(6), dp(8), dp(12));
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
    }

    void submit(List<TileSource> sources) {
        // A tile removed from an open folder comes back as a new stock list: keep the card open when every
        // member it still shows is unchanged, as the stock editor does.
        if (openFolder == null || !openFolder.survives(sources)) closeFolder(false);
        submitGrid(sources);
    }

    private void submitGrid(List<TileSource> sources) {
        cancelFolderFlight();
        installedSources = List.copyOf(sources);
        List<TileSource> visibleSources = new ArrayList<>(sources);
        Set<String> grouped = new HashSet<>();
        for (var entry : folders.entrySet()) {
            List<String> members = entry.getValue().stream().filter(id -> !grouped.contains(id)
                    && sources.stream().anyMatch(source -> source.id().equals(id) && source instanceof NativeTile)).toList();
            boolean open = openFolder != null && openFolder.folder.source.id().equals(entry.getKey());
            if (!open && members.size() < 2) continue;
            grouped.addAll(members);
            TileView existing = tiles.get(entry.getKey());
            visibleSources.add(existing != null && existing.source instanceof FolderSource
                    ? existing.source : new FolderSource(entry.getKey()));
        }
        Map<String, TileSource> incoming = new LinkedHashMap<>();
        for (TileSource source : visibleSources) incoming.put(source.id(), source);
        if (!new ArrayList<>(tiles.keySet()).equals(new ArrayList<>(incoming.keySet()))) {
            cancelGesture();
        }
        for (String id : List.copyOf(tiles.keySet())) {
            TileView old = tiles.get(id);
            if (incoming.get(id) != old.source) {
                if (old == gesture) cancelGesture();
                old.stop();
                old.cancelMotion();
                old.releaseNativeView();
                removeView(old);
                tiles.remove(id);
            }
        }
        for (TileSource source : visibleSources) {
            if (tiles.containsKey(source.id())) continue;
            TileView view = new TileView(source);
            tiles.put(source.id(), view);
            addView(view);
            if (listening) view.start();
        }
        views.clear();
        for (TileView view : tiles.values()) {
            view.setVisibility(!view.inFolderPanel && grouped.contains(view.source.id()) ? GONE : VISIBLE);
        }
        for (String id : preferences.legacyOrder()) {
            TileView view = tiles.get(id);
            if (view != null && !grouped.contains(id) && !views.contains(view)) views.add(view);
        }
        for (TileSource source : visibleSources) {
            TileView view = tiles.get(source.id());
            if (!grouped.contains(source.id()) && !views.contains(view)) views.add(view);
            if (view.nativeView instanceof FolderPreview preview) preview.syncMembers();
        }
        if (layout.columns > TileLayout.COLUMNS) {
            applyLayout(reflowLandscape());
            return;
        }
        views.sort(java.util.Comparator.comparing(view -> view.cell == null));
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        for (TileView view : views) {
            sizes.add(view.cell == null ? savedSize(view.source) : view.cell.span());
            positions.add(view.cell == null ? preferences.position(view.source.id()) : view.cell.position());
        }
        List<TileLayout.Cell> restored = layout.restore(sizes, positions);
        for (int i = 0; i < views.size(); i++) views.get(i).cell = restored.get(i);
        if (views.isEmpty()) occupied.clear();
        else saveLayout();
        requestLayout();
    }

    /** Portrait tiles in the stock size or in the compact eight-row grid; does nothing when already so. */
    void setStockSize(boolean stockSize) {
        if (layout.columns == TileLayout.COLUMNS && layout.stockSize != stockSize) {
            setProfile(TileLayout.portrait(stockSize));
        }
    }

    void setProfile(TileLayout layout) {
        closeFolder();
        cancelGesture();
        lastFullWidthResize = null;
        this.layout = layout;
        rowTops = new int[0];
        // The stock grid starts right at the top of its area.
        setPadding(dp(8), layout.stockSize ? 0 : dp(6), dp(8), dp(12));
        if (layout.columns > TileLayout.COLUMNS) {
            applyLayout(reflowLandscape());
            return;
        }
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        for (TileView view : views) {
            sizes.add(savedSize(view.source));
            positions.add(preferences.position(view.source.id()));
            view.manuallyPlaced = preferences.manuallyPlaced(view.source.id());
        }
        applyLayout(layout.restore(sizes, positions));
    }

    private List<TileLayout.Cell> reflowLandscape() {
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        Set<Integer> controls = new HashSet<>();
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            sizes.add(savedSize(view.source));
            positions.add(preferences.position(view.source.id()));
            if (view.source instanceof NativeWidgets.Media || view.source instanceof NativeWidgets.Slider
                    || view.source instanceof NativeWidgets.SliderCard) {
                controls.add(i);
            }
        }
        return layout.reflowFromPortrait(sizes, positions, controls);
    }

    private void applyLayout(List<TileLayout.Cell> restored) {
        occupied.clear();
        manuallyPlaced.clear();
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            view.cancelMotion();
            view.cell = restored.get(i);
            occupied.add(view.cell);
            if (view.manuallyPlaced) manuallyPlaced.add(view.cell);
        }
        requestLayout();
    }

    private TileLayout.Span savedSize(TileSource source) {
        TileLayout.Span fallback = source.defaultSize();
        return source.allowedSize(source instanceof NativePluginTile
                ? preferences.pluginSize(source.id(), fallback)
                : preferences.size(source.id(), fallback));
    }

    void setListening(boolean enabled) {
        if (listening == enabled) return;
        listening = enabled;
        if (!enabled) {
            closeFolder();
            cancelGesture();
        }
        for (TileView view : tiles.values()) {
            if (enabled) view.start(); else view.stop();
        }
    }

    void setEditing(boolean enabled) {
        if (editing == enabled) return;
        cancelFolderFlight();
        closeFolder();
        cancelGesture();
        editing = enabled;
        for (TileView view : tiles.values()) {
            if (!enabled) view.cancelMotion();
            view.updateAccessibility();
            view.grip.setVisibility(gripVisibility(view));
            view.removeHandle.setVisibility(enabled && view.source.removable() ? VISIBLE : GONE);
            view.material.invalidate();
            view.caption.invalidate();
            view.invalidate();
        }
        requestLayout();
        invalidate();
    }

    void setLocked(boolean locked) {
        if (this.locked == locked) return;
        this.locked = locked;
        cancelPendingInputEvents();
        if (locked && !lockScreenActions) {
            closeFolder();
            cancelGesture();
        }
        for (TileView view : views) view.updateAccessibility();
    }

    void setLockScreenActions(boolean enabled) {
        if (lockScreenActions == enabled) return;
        lockScreenActions = enabled;
        cancelPendingInputEvents();
        if (!enabled && locked) closeFolder();
        for (TileView view : views) view.updateAccessibility();
    }

    /** True when the lock screen keeps {@code source} from acting (the stock unlock screen is asked for instead). */
    boolean keyguardBlocks(TileSource source) {
        return isDeviceLocked.getAsBoolean() && !lockScreenActions && !source.nativeTouchOnKeyguard();
    }

    boolean hasTiles() {
        return !views.isEmpty();
    }

    int pageCount() { return pageCount; }

    /** Bounds of the tiles on {@code page} in grid coordinates, or false when the page has none. */
    /**
     * The area a page covers with every cell filled (4x8 in portrait, 6x4 in landscape), whatever tiles it holds.
     * The panels shrink around this box, so a panel with few or off-centre tiles shrinks like a full one.
     */
    boolean fullPageBounds(int page, RectF out) {
        if (unit <= 0) return pageContentBounds(page, out);
        int left = pageOffset(page) + gridLeft;
        int top = getPaddingTop();
        out.set(left, top, left + spanPixels(layout.columns), top + pageHeight(page));
        return true;
    }

    boolean pageContentBounds(int page, RectF out) {
        boolean any = false;
        for (TileView view : views) {
            if (view.cell == null || layout.page(view.cell) != page || view.destination.isEmpty()) continue;
            if (!any) out.set(view.destination);
            else out.union(view.destination);
            any = true;
        }
        return any;
    }


    /**
     * The touch to hand to a stock tile: a finger lifted after a long press ends as a cancel, not as a tap. The stock
     * long press reports "not handled" when it comes within 600 ms of the last detail window, and a tile without a
     * long press action never handles it; Android then taps the tile on release, so holding it switched it on or off.
     */
    private static MotionEvent withoutHeldTap(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_UP || event.getEventTime() - event.getDownTime()
                < android.view.ViewConfiguration.getLongPressTimeout()) return event;
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        return cancel;
    }

    View dialogAnchor(String spec) {
        TileView tile = tiles.get(spec);
        if (tile != null && !tile.isShown()) {
            for (TileView view : views) {
                if (view.nativeView instanceof FolderPreview preview && preview.isShown()) {
                    View anchor = preview.quickAnchor(spec);
                    if (anchor != null && anchor.getGlobalVisibleRect(new Rect())) return anchor;
                }
            }
        }
        if (tile == null || !(tile.source instanceof NativeTile nativeTile) || tile.nativeView == null
                || !tile.isShown() || !tile.isAttachedToWindow()) return null;
        View anchor = nativeTile.dialogAnchor(tile.nativeView);
        return anchor != null && anchor.getGlobalVisibleRect(new Rect()) ? anchor : null;
    }

    void dispose() {
        setListening(false);
        for (TileView view : tiles.values()) {
            view.cancelMotion();
            view.pageContent.animate().cancel();
            view.releaseNativeView();
            // ColorOS can hold the native animation target until its next swipe.
            view.verticalContent.removeAllViews();
            view.pageContent.removeView(view.verticalContent);
        }
    }

    void setTileNames(boolean show) {
        if (tileNames == show) return;
        tileNames = show;
        for (TileView view : views) view.updateTileName();
        requestLayout();
    }

    /** SystemUI rebuilt its QS materials (control centre theme change): take them into the native tile views. */
    void refreshTileMaterials() {
        for (TileView view : tiles.values()) {
            if (view.source instanceof NativeTile tile) {
                for (View renderer : view.renderers) tile.refreshMaterial(renderer);
            } else if (view.source instanceof NativeWidgets.Media media) {
                media.refreshMaterial(view.nativeView);
            } else if (view.source instanceof NativeWidgets.Slider slider) {
                slider.refreshMaterial(view.nativeView);
            } else if (view.source instanceof NativeWidgets.SliderCard sliders) {
                sliders.refreshMaterial(view.nativeView);
            }
            if (view.nativeView instanceof FolderPreview preview) preview.refreshCompactMaterials();
        }
    }

    void setAppearance(PanelSettings.Appearance next) {
        if (appearance.equals(next)) return;
        appearance = next;
        // Every tile, not only the laid-out ones: folder previews and members hidden in a folder follow too.
        for (TileView view : tiles.values()) {
            if (view.nativeView instanceof FolderPreview preview) {
                preview.applyAppearance();
                preview.requestLayout();
            }
            view.requestLayout();
            view.material.invalidate();
            view.caption.invalidate();
        }
        if (openFolder != null) openFolder.drawProgress(openFolder.progress);
        requestLayout();
    }

    void refreshPluginHosts(boolean mounted, boolean stockEditing) {
        refreshPluginHosts(mounted, stockEditing, true);
    }

    /** {@code onScreen}: this grid's panel is the one shown, so its plug-in cards decide the plug-ins' sizes. */
    void refreshPluginHosts(boolean mounted, boolean stockEditing, boolean onScreen) {
        for (TileView view : views) {
            if (view.source instanceof NativePluginTile plugin) {
                plugin.onCardMounted(view.nativeView, () -> view.grip.setVisibility(gripVisibility(view)));
                plugin.refresh(view.nativeView, mounted, stockEditing, onScreen);
                view.grip.setVisibility(gripVisibility(view));
            }
        }
    }

    /**
     * The resize grip shows in edit mode on resizable tiles. A stock plug-in card (My Devices) only gets it once
     * the stock card is in the tile: it was drawn on an empty tile right after adding My Devices.
     */
    private int gripVisibility(TileView view) {
        if (!editing || view.source.resizeSizes().size() <= 1) return INVISIBLE;
        // My Devices has no resize grip anywhere: its size (2x1 or 4x1) is the one picked in the catalog, as stock.
        if (view.source instanceof NativePluginTile) return INVISIBLE;
        return VISIBLE;
    }

    private float configuredRadius(TileLayout.Span span, int width, int height) {
        float fraction = appearance.radiusFraction(span);
        return fraction < 0 ? -1 : Math.min(width, height) * .5f * fraction;
    }

    /**
     * The corner of the plain tiles (the 1x1 setting) for a tile row of this height, or -1 when it is not set.
     * Folders and the tiles in them take this one radius, so they match the tiles around them at every size.
     */
    private float tileRadius(float rowHeight) {
        float fraction = appearance.radiusFraction(TileLayout.Span.SMALL);
        return fraction < 0 ? -1 : rowHeight * .5f * fraction;
    }

    private float folderRadius(int width, int height) {
        float radius = tileRadius(unit);
        return radius < 0 ? configuredRadius(TileLayout.Span.LARGE, width, height)
                : Math.min(radius, Math.min(width, height) / 2f);
    }

    private final android.view.ViewTreeObserver.OnPreDrawListener cornerGuard = () -> {
        for (TileView view : tiles.values()) view.keepCorners();
        return true;
    };
    private android.view.ViewTreeObserver cornerObserver;

    /** The icon size setting scales the glyph inside a compact stock tile, never its material. */
    private void applyCompactIconScale(View icon, View renderer) {
        if (icon == null || icon == renderer) return;
        float scale = appearance.iconPercent() / 100f;
        icon.setScaleX(scale);
        icon.setScaleY(scale);
    }

    /** The grid's width in pixels once measured (0 before). */
    int contentWidth() { return unit > 1 ? spanPixels(layout.columns) : 0; }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = MeasureSpec.getSize(heightSpec);
        int viewport = getParent() instanceof Pager pager ? pager.viewportHeight() : height;
        int panelWidth = getParent() instanceof Pager pager ? pager.panelWidth() : width;
        // Cover the full distance a trailing row can move into either outside gutter.
        int pageGap = (int) Math.ceil(Pager.maximumPageLag(width)) + Math.max(0, panelWidth - width) + dp(4);
        pageStep = Math.max(1, width + pageGap);
        int sideSpace = layout.columns > TileLayout.COLUMNS ? dp(64) : 0;
        if (!layout.stockSize) gap = dp(12);
        int across = (width - sideSpace - getPaddingLeft() - getPaddingRight()
                - gap * (layout.columns - 1)) / layout.columns;
        int available = viewport - getPaddingTop() - getPaddingBottom() - Pager.indicatorSpace(this);
        if (layout.stockSize) {
            measureStockRows(width, available);
        } else {
            int down = (available - gap * (layout.rowsPerPage - 1)) / layout.rowsPerPage;
            unit = Math.max(1, Math.min(across, down));
        }
        gridLeft = (width - spanPixels(layout.columns)) / 2;
        int rows = 0;
        Arrays.fill(joinedRows, false);
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            TileLayout.Cell cell = previewLayout == null ? view.cell : previewLayout.get(i);
            int x = cellLeft(cell);
            int y = cellTop(cell);
            int w = spanPixels(cell.span().columns());
            int h = spanPixels(cell.span().rows());
            if (showsTileName(view, cell.span())) {
                // Reserve space beneath this button without changing row pitch or spanning tiles.
                int inset = compactLabelInset();
                x += inset / 2;
                w -= inset;
                h += compactLabelExtension();
            }
            view.destination.set(x, y, x + w, y + h);
            if (view != gesture) {
                view.syncRenderer(cell.span());
                view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
            rows = Math.max(rows, cell.row() + cell.span().rows());
            if (cell.span().rows() == 2) joinedRows[cell.row()] = true;
        }
        contentRows = rows;
        int savedRows = Math.max(rows, TileLayout.bottomRow(occupied));
        int visibleRows = editing ? Math.min(TileLayout.MAX_SAVED_ROWS, savedRows + 1) : savedRows;
        pageCount = Math.max(1, (visibleRows + layout.rowsPerPage - 1) / layout.rowsPerPage);
        setMeasuredDimension(pageOffset(pageCount - 1) + width, height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        for (TileView view : views) {
            if (view != gesture && view != folderFlight) view.place(view.destination, animateLayout);
        }
        animateLayout = false;
    }

    private void saveLayout() {
        Map<String, TileLayout.Cell> saved = new LinkedHashMap<>();
        Set<String> manual = new HashSet<>();
        occupied.clear();
        manuallyPlaced.clear();
        for (TileView view : views) {
            occupied.add(view.cell);
            String id = view.source.id();
            saved.put(id, view.cell);
            if (view.manuallyPlaced) {
                manuallyPlaced.add(view.cell);
                manual.add(id);
            }
        }
        preferences.saveLayout(saved, manual);
    }

    private int pitch() { return unit + gap; }

    /** Stock tile size and row tops. The rows stay put during a drag or resize, and settle after it. */
    private void measureStockRows(int width, int height) {
        int label = tileNames ? tileNameTop + tileNameLineHeight : 0;
        // Two dp stay clear between a name and the row below it.
        StockRowMetrics metrics = StockRowMetrics.fit(stockTile, stockCell, stockNamedCell, dp(4),
                label == 0 ? 0 : label + dp(2), layout.columns, layout.rowsPerPage, width, height);
        unit = metrics.unit();
        gap = metrics.gap();
        if (gesture != null && rowTops.length > 0) return;
        int rows = 0;
        for (TileView view : views) rows = Math.max(rows, view.cell.row() + 1);
        int pages = Math.max(1, (rows + layout.rowsPerPage - 1) / layout.rowsPerPage);
        // One page more than the tiles use: editing shows an empty row, possibly on a new page.
        boolean[] named = new boolean[(pages + 1) * layout.rowsPerPage];
        for (TileView view : views) if (showsTileName(view, view.cell.span())) named[view.cell.row()] = true;
        int extra = metrics.nameExtra(named, layout.rowsPerPage, label, height);
        rowTops = metrics.rowTops(named, layout.rowsPerPage, extra);
        String size = "tile " + unit + " gap " + gap + " name row +" + extra + ", area " + width + "x" + height
                + ", stock " + stockTile + "/" + stockCell + "/" + stockNamedCell;
        if (!size.equals(lastStockSize)) {
            lastStockSize = size;
            moduleLog(android.util.Log.INFO, "Grid stock size: " + size);
        }
    }

    /** SystemUI's own dp conversion for its grid (it ignores the display size setting), or ours. */
    private int stockPixels(ClassLoader loader, float value) {
        try {
            Object pixels = loader.loadClass("com.oplus.systemui.plugins.qs.CellCalculatorManager")
                    .getMethod("dpToPxWithInitialDensity", float.class, Context.class).invoke(null, value, getContext());
            if (pixels instanceof Integer size && size > 0) return size;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            moduleLog(android.util.Log.WARN, "Grid stock size: SystemUI cell sizes unavailable, using dp", unavailable);
        }
        return dp(value);
    }

    /** Top of a row from the top of its page. */
    private int rowTop(int row) {
        return layout.stockSize && row < rowTops.length ? rowTops[row] : row % layout.rowsPerPage * pitch();
    }

    private int pageHeight(int page) { return rowTop((page + 1) * layout.rowsPerPage - 1) + unit; }

    /** The row of {@code page}, with its fraction, at {@code y} from the page's top (outside it: whole rows on). */
    private float rowAt(int page, float y) {
        if (y < 0) return y / pitch();
        int first = page * layout.rowsPerPage, last = layout.rowsPerPage - 1;
        for (int row = 0; row < last; row++) {
            int top = rowTop(first + row), next = rowTop(first + row + 1);
            if (y < next) return row + (y - top) / (next - top);
        }
        return last + (y - rowTop(first + last)) / pitch();
    }
    private int pageOffset(int page) { return page * pageStep; }
    private int cellLeft(TileLayout.Cell cell) { return pageOffset(layout.page(cell)) + gridLeft + cell.column() * pitch(); }
    private int cellTop(TileLayout.Cell cell) { return getPaddingTop() + rowTop(cell.row()); }
    private int spanPixels(int span) { return span * pitch() - gap; }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private int stockResource(String name, String type) {
        return getResources().getIdentifier(name, type, "com.android.systemui");
    }

    private int stockDimension(String name, int fallbackDp) {
        int id = stockResource(name, "dimen");
        return id == 0 ? dp(fallbackDp) : getResources().getDimensionPixelSize(id);
    }

    private record LabelMetrics(int textSize, int lineHeight) {}

    private LabelMetrics stockLabelMetrics(ClassLoader loader) {
        try {
            Class<?> config = loader.loadClass("com.oplus.systemui.plugins.qs.customize.view.tile.TextSizeConfig");
            Object instance = config.getMethod("getInstance", Context.class).invoke(null, getContext());
            Object oneByOne = config.getMethod("getOneXOneConfig").invoke(instance);
            int size = ((Number) oneByOne.getClass().getMethod("getTextSize").invoke(oneByOne)).intValue();
            int lineHeight = ((Number) oneByOne.getClass().getMethod("getTextLineHeight").invoke(oneByOne)).intValue();
            if (size > 0 && lineHeight > 0) return new LabelMetrics(size, lineHeight);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            android.util.Log.d(ControlCentreModule.TAG, "Stock label metrics unavailable", unavailable);
        }
        return new LabelMetrics(stockDimension("qs_one_x_one_label_text_size", 10),
                stockDimension("qs_one_x_one_label_line_height", 12));
    }

    private boolean showsTileName(TileView view, TileLayout.Span span) {
        return tileNames && !view.inFolderPanel && view.source instanceof NativeTile
                && TileLayout.Span.SMALL.equals(span);
    }

    /** Stock name under a compact tile inside an open folder (the folder cell reserves the room itself). */
    private boolean showsFolderTileName(TileView view, TileLayout.Span span) {
        return tileNames && view.inFolderPanel && view.source instanceof NativeTile
                && TileLayout.Span.SMALL.equals(span);
    }

    private int compactLabelInset() {
        if (layout.stockSize) return 0; // The row below makes the room instead.
        return Math.min(unit / 4, Math.max(0, tileNameTop + tileNameLineHeight + dp(2) - gap));
    }

    private int compactLabelExtension() {
        return tileNameTop + tileNameLineHeight - compactLabelInset();
    }

    private int resizePixels(TileView view, TileLayout.Span span, int cells) {
        return spanPixels(cells) - (showsTileName(view, span) ? compactLabelInset() : 0);
    }

    private record StockLabelApi(Constructor<?> constructor, Method textView, Method updateColor, Method colorState) {
        static StockLabelApi resolve(ClassLoader loader) {
            try {
                Class<?> label = loader.loadClass("com.oplus.systemui.plugins.qs.customize.view.tile.QsLabelView");
                Class<?> colors = loader.loadClass("com.oplus.systemui.qs.base.util.QsColorUtil");
                return new StockLabelApi(label.getConstructor(Context.class), label.getMethod("getTextView"),
                        label.getMethod("updateColor", int.class, boolean.class, boolean.class),
                        colors.getMethod("getQsColorState"));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private record LabelView(View host, TextView text, boolean nativeColor) {}

    private LabelView createTileName(boolean useStock) {
        if (useStock && stockLabelApi != null) {
            try {
                View host = (View) stockLabelApi.constructor().newInstance(getContext());
                TextView text = (TextView) stockLabelApi.textView().invoke(host);
                return new LabelView(host, text, true);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                android.util.Log.d(ControlCentreModule.TAG, "Stock tile label unavailable", unavailable);
            }
        }
        TextView text = useStock ? makeTileName() : new TextView(getContext());
        return new LabelView(text, text, false);
    }

    private TextView makeTileName() {
        if (stockTileLabelLayout != 0 && stockTileLabelId != 0) {
            try {
                View labelLayout = LayoutInflater.from(getContext()).inflate(stockTileLabelLayout, this, false);
                TextView name = labelLayout.findViewById(stockTileLabelId);
                if (name != null && name.getParent() instanceof ViewGroup parent) {
                    parent.removeView(name);
                    return name;
                }
            } catch (RuntimeException ignored) {
                // Some SystemUI variants replace the stock label layout.
            }
        }
        TextView name = new TextView(getContext());
        int appearance = stockResource("couiTextAppearanceTag", "style");
        if (appearance != 0) name.setTextAppearance(appearance);
        name.setTextColor(0xfff5f5f5);
        return name;
    }
    private float sp(float value) { return value * getResources().getDisplayMetrics().scaledDensity; }

    /**
     * As the stock OplusQSRootViewComponent.getExtraAnimationViews: every visible tile is registered on its own
     * (the stock progressive helper staggers them slightly), and only the tiles starting in the page's last row form
     * the trailing group, which the stock moves together with its first view (with the bottom area). Before, every
     * lower tile was in that group, so they all moved as one block while the rest staggered and looked late.
     */
    PanelAnimation.SwipeTargets horizontalTargets(int page) {
        List<TileView> visible = new ArrayList<>();
        for (TileView view : views) {
            if (layout.page(view.cell) == page && view.isAttachedToWindow()
                    && view.getWidth() > 0 && view.getHeight() > 0
                    && view.getVisibility() == VISIBLE) visible.add(view);
        }
        visible.sort(Comparator.comparingInt(TileView::getTop).thenComparingInt(TileView::getLeft));
        int lastRow = -1;
        for (TileView view : visible) {
            lastRow = Math.max(lastRow, layout.pageRow(view.cell) + view.cell.span().rows() - 1);
        }
        List<View> all = new ArrayList<>(visible.size());
        List<View> trailing = new ArrayList<>();
        for (TileView view : visible) {
            all.add(view.verticalContent);
            if (layout.pageRow(view.cell) == lastRow) trailing.add(view.verticalContent);
        }
        return new PanelAnimation.SwipeTargets(all, trailing);
    }

    void resetHorizontalTargets() {
        for (TileView view : views) view.verticalContent.setTranslationX(0);
    }

    private void showOnlyNativeSwipePage(int page) {
        if (nativeSwipePage == page) return;
        nativeSwipePage = page;
        invalidate();
    }

    @Override protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
        if ((moving && child == gesture || child == folderFlight) && getParent() instanceof Pager) return false;
        return (nativeSwipePage < 0 || layout.page(((TileView) child).cell) == nativeSwipePage)
                && drawTileWithFolderHover(canvas, (TileView) child, drawingTime);
    }

    private boolean drawTileWithFolderHover(Canvas canvas, TileView tile, long drawingTime) {
        TileView target = presentedFolderTarget;
        boolean dragged = tile == presentedFolderDrag;
        if (target == null || folderHoverProgress == 0 || (tile != target && !dragged)) {
            return super.drawChild(canvas, tile, drawingTime);
        }
        boolean existing = target.source instanceof FolderSource;
        if (existing && dragged) return super.drawChild(canvas, tile, drawingTime);

        float progress = folderHoverProgress;
        float x = tile.getX() + tile.getWidth() / 2f;
        float y = tile.getY() + tile.material.getHeight() / 2f;
        float endScale = existing ? 1.08f : dragged ? .77f : .83f;
        float scale = 1 + (endScale - 1) * progress;
        int save = canvas.save();
        if (!existing) {
            float overlapOffset = unit * .15f;
            float endX = target.getX() + target.getWidth() / 2f + (dragged ? overlapOffset : -overlapOffset);
            float endY = target.getY() + target.material.getHeight() / 2f;
            canvas.translate((endX - x) * progress, (endY - y) * progress);
        }
        canvas.scale(scale, scale, x, y);
        boolean drawn = super.drawChild(canvas, tile, drawingTime);
        canvas.restoreToCount(save);
        return drawn;
    }

    private void drawDraggedTile(Canvas canvas, long drawingTime) {
        if (moving && gesture != null) drawTileWithFolderHover(canvas, gesture, drawingTime);
        if (folderFlight != null) super.drawChild(canvas, folderFlight, drawingTime);
    }

    private void updatePageAccessibility(int page) {
        for (TileView view : views) {
            int importance = layout.page(view.cell) == page
                    ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS;
            if (view.getImportantForAccessibility() != importance) view.setImportantForAccessibility(importance);
        }
    }

    private float pageLag;

    private float lagForRow(TileLayout.Cell cell) {
        float row = layout.pageRow(cell) / (float) (layout.rowsPerPage - 1);
        return pageLag * (.35f + .65f * row);
    }

    private void applyPageLag(float lag) {
        boolean repaint = pageLag != lag && editing;
        pageLag = lag;
        for (TileView view : views) {
            view.pageContent.setTranslationX(view == gesture && moving ? 0 : lagForRow(view.cell));
        }
        if (repaint) invalidate();
    }

    private record IndicatorPose(float bottom, float alpha, float horizontal) {}

    private IndicatorPose indicatorPose(int page) {
        TileView bottom = null;
        for (TileView view : views) {
            if (layout.page(view.cell) == page && (bottom == null || view.getBottom() > bottom.getBottom())) bottom = view;
        }
        if (bottom == null) {
            return new IndicatorPose(getPaddingTop() + pageHeight(page), 1, 0);
        }
        View row = bottom.verticalContent;
        float edge = bottom.getBottom() + bottom.getTranslationY() + row.getTranslationY()
                + (row.getScaleY() - 1) * (row.getHeight() - row.getPivotY());
        return new IndicatorPose(edge, row.getTransitionAlpha(), row.getTranslationX());
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return gesture != null;
        if (gesture != null) cancelGesture();
        if (!editing || isDeviceLocked.getAsBoolean()) return false;
        TileView view = at(event.getX(), event.getY());
        if (view == null) return false;
        gesture = view;
        view.cancelMotion();
        downX = event.getX();
        downY = event.getY();
        lastFingerX = event.getRawX();
        lastFingerY = event.getRawY();
        lastFingerTime = lastFingerMotion = event.getEventTime();
        dragSpeed = 0;
        pointer = event.getPointerId(0);
        float x = downX - view.getLeft();
        float y = downY - view.getTop();
        resizing = view.grip.hit(x, y);
        removing = view.source.removable() && Math.hypot(x - dp(10), y - dp(10)) <= dp(15);
        dragStart.set(view.getLeft(), view.getTop(), view.getRight(), view.getBottom());
        resizeStart.set(dragStart);
        resizeStart.bottom = view.getTop() + view.material.getBottom();
        snap = view.cell.span();
        lockGesture(true);
        if (resizing || removing) {
            view.setTranslationZ(dp(8));
        } else {
            // The stock editor's press: the tile under the finger sinks to 0.92 before it is lifted.
            view.animateDragScale(DRAG_PRESS_SCALE);
        }
        view.invalidate();
        if (resizing) {
            view.grip.setDragging(true);
            view.updateTileName();
            minWidth = maxWidth = resizePixels(view, snap, snap.columns());
            minHeight = maxHeight = resizePixels(view, snap, snap.rows());
            List<float[]> stops = new ArrayList<>();
            for (TileLayout.Span size : view.source.resizeSizes()) {
                if (!fits(view, size)) continue;
                List<TileLayout.Cell> layout = size.equals(snap) ? occupied : resizePlacement(view, size);
                if (layout == null) continue;
                int width = resizePixels(view, size, size.columns());
                int height = resizePixels(view, size, size.rows());
                minWidth = Math.min(minWidth, width);
                maxWidth = Math.max(maxWidth, width);
                minHeight = Math.min(minHeight, height);
                maxHeight = Math.max(maxHeight, height);
                resizeChoices.put(size, layout);
                stops.add(new float[]{width, height});
            }
            // My Devices has two fixed sizes and swaps its stock card on release: nothing springs while dragging.
            if (springApi != null && !(view.source instanceof NativePluginTile)) {
                spring = springApi.begin(resizeStart.width(), resizeStart.height(), stops, resizeOvertravel,
                        (w, h) -> drawResizeFrame(view, w, h), () -> post(finishResize), event);
            }
        }
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        TileView view = gesture;
        if (view == null) return false;
        int action = event.getActionMasked();
        int index = event.findPointerIndex(pointer);
        if (action == MotionEvent.ACTION_CANCEL && resizing && resizeMoved && !settling) {
            snap = view.cell.span();
            resizeTargetLayout = null;
            setPreview(null);
            if (settleResize(event)) return true;
        }
        if (isDeviceLocked.getAsBoolean() || action == MotionEvent.ACTION_CANCEL || index == -1
                || (action == MotionEvent.ACTION_POINTER_UP
                && event.getPointerId(event.getActionIndex()) == pointer)) {
            cancelGesture();
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN && moving && pagePointer == -1) {
            int added = event.getActionIndex();
            pagePointer = event.getPointerId(added);
            pageFingerX = event.getRawX(added);
            pageFingerY = event.getRawY(added);
            secondFingerPaged = false;
            removeCallbacks(turnDragPage);
            dragPageDirection = 0;
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pagePointer) {
            pagePointer = -1;
            return true;
        }
        float x = event.getX(index), y = event.getY(index);
        float dx = x - downX, dy = y - downY;
        boolean dragged = Math.hypot(dx, dy) > touchSlop;
        if (action == MotionEvent.ACTION_MOVE) {
            if (!resizing && !removing) updateDragSpeed(event, index);
            if (resizing) {
                resizeMoved |= dragged;
                updateSizeTarget(view, dx, dy);
                float travelX, travelY;
                if (view.source instanceof NativePluginTile) {
                    // Like the stock editor, My Devices is only ever 2x1 or 4x1: the tile keeps its size under the
                    // finger (a tick marks the other size) and the stock card swaps to it on release. Following the
                    // finger stretched the card between the two sizes, with a clip and rim of our own.
                    travelX = 0;
                    travelY = 0;
                } else {
                    travelX = resistedTravel(dx, resizeStart.width(), resizePixels(view, snap, snap.columns()));
                    travelY = resistedTravel(dy, resizeStart.height(), resizePixels(view, snap, snap.rows()));
                }
                if (spring == null || !spring.follow(event, travelX - dx, travelY - dy)) {
                    drawDirectResizeFrame(view, travelX, travelY);
                }
            } else if (!removing && (moving || dragged)) {
                if (!moving) {
                    moving = true;
                    view.updateTileName();
                    view.setTranslationZ(dp(8));
                    view.animateDragScale(DRAG_LIFT_SCALE);
                    // The stock editor hides the "−" while a tile is carried and shows it again after the drop.
                    view.removeHandle.animate().alpha(0).setDuration(120).start();
                    StockHaptics.perform(this, HapticFeedbackConstants.LONG_PRESS);
                }
                dragDx = dx;
                dragDy = dy;
                if (getParent() instanceof Pager pager && pager.isSettlingPage()) {
                    placeDraggedTile(view, null);
                } else {
                    moveDragTile(view);
                }
                if (pagePointer == -1) scheduleDragPage(x);
                else swipePageWithSecondFinger(event);
            }
        } else if (action == MotionEvent.ACTION_UP) {
            if (resizing && (dragged || resizeMoved)) {
                updateSizeTarget(view, dx, dy);
                TileLayout.Span allowed = view.source.allowedSize(snap);
                if (!snap.equals(allowed)) {
                    snap = allowed;
                    resizeTargetLayout = resizePlacement(view, allowed);
                    setPreview(null);
                }
                if (settleResize(event)) return true;
            } else if (resizing) {
                if (view.source instanceof NativePluginTile && resizeChoices.size() == 2) {
                    for (var choice : resizeChoices.entrySet()) {
                        if (choice.getKey().equals(view.cell.span())) continue;
                        snap = choice.getKey();
                        resizeTargetLayout = choice.getValue();
                        if (settleResize(event)) return true;
                        break;
                    }
                } else {
                    cycleSize(view);
                }
            } else if (removing && !dragged) {
                removeGridTile(view);
            } else if (moving) {
                if (getParent() instanceof Pager pager) {
                    dx += pageOffset(pager.currentPage()) - pager.getScrollX();
                }
                commitDrop(view, dx, dy);
            } else if (!dragged && view.source instanceof FolderSource) {
                showFolder(view);
            }
            cancelGesture();
        }
        return true;
    }

    private boolean settleResize(MotionEvent event) {
        settling = true;
        pointer = -1;
        if (spring == null || !spring.settle(event, resizePixels(gesture, snap, snap.columns()),
                resizePixels(gesture, snap, snap.rows()))) {
            return false;
        }
        lockGesture(false);
        postDelayed(finishResize, 850);
        return true;
    }

    private void lockGesture(boolean lock) {
        if (getParent() instanceof Pager pager) pager.setEditorGestureLocked(lock);
    }

    private TileView at(float x, float y) {
        for (TileView view : views) {
            if (view.grip.hit(x - view.getLeft(), y - view.getTop())) return view;
        }
        for (TileView view : views) {
            if (x >= view.getLeft() && x < view.getRight()
                    && y >= view.getTop() && y < view.getBottom()) return view;
        }
        return null;
    }

    private void updateSizeTarget(TileView view, float dx, float dy) {
        TileLayout.Span origin = view.cell.span();
        float columns = origin.columns() + dx / pitch(), rows = origin.rows() + dy / pitch();
        if (view.source instanceof NativeWidgets.Media) {
            columns = Math.max(1, Math.min(TileLayout.COLUMNS, columns));
            rows = Math.max(1, Math.min(2, rows));
        }
        TileLayout.Span requested = TileLayout.resizeDetent(snap, resizeChoices.keySet(), columns, rows);
        if (!requested.equals(snap)) {
            resizeTargetLayout = requested.equals(origin) ? null : resizeChoices.get(requested);
            snap = requested;
            if (requested.equals(view.source.allowedSize(requested))) {
                StockHaptics.perform(this, HapticFeedbackConstants.CLOCK_TICK);
            }
        }
    }

    private void drawDirectResizeFrame(TileView view, float dx, float dy) {
        drawResizeFrame(view, resistedSize(resizeStart.width() + dx, minWidth, maxWidth),
                resistedSize(resizeStart.height() + dy, minHeight, maxHeight));
    }

    private float resistedTravel(float delta, float originalSize, float detentSize) {
        float selected = detentSize - originalSize;
        float stretch = (delta - selected) * .22f;
        return selected + Math.max(-dp(10), Math.min(dp(10), stretch));
    }

    private float resistedSize(float size, int min, int max) {
        float bound = Math.max(min, Math.min(max, size));
        float excess = size - bound;
        return bound + resizeOvertravel * excess / (resizeOvertravel + Math.abs(excess));
    }

    private void drawResizeFrame(TileView view, float width, float height) {
        if (gesture != view || !Float.isFinite(width) || !Float.isFinite(height)) return;
        width = Math.max(minWidth - resizeOvertravel, Math.min(maxWidth + resizeOvertravel, width));
        // The plug-in lays out fixed-height native cards. Vertical spring travel clips their bottom edge.
        height = view.source instanceof NativePluginTile ? resizeStart.height()
                : Math.max(minHeight - resizeOvertravel, Math.min(maxHeight + resizeOvertravel, height));
        float targetWidth = resizePixels(view, snap, snap.columns());
        float targetHeight = resizePixels(view, snap, snap.rows());
        boolean vacated = (targetWidth >= resizeStart.width() || width <= targetWidth + gap / 2f)
                && (targetHeight >= resizeStart.height() || height <= targetHeight + gap / 2f);
        setPreview(vacated && !(view.source instanceof NativePluginTile) ? resizeTargetLayout : null);
        float widthProgress = (width - unit) / pitch();
        float heightProgress = (height - unit) / pitch();
        float widthPhase = widthProgress <= 1 ? widthProgress : (widthProgress - 1) / 2;
        float blur = Math.max(transitionPeak(widthPhase), transitionPeak(heightProgress));
        if (view.source instanceof NativeWidgets.Slider && view.nativeView != null) {
            view.source.resizeView(view.nativeView, snap);
        }
        view.blendResize(widthProgress, heightProgress, Math.round(blur * (dragBlur.length - 1)));
        moveFrame.set(resizeStart.left, resizeStart.top, resizeStart.left + width, resizeStart.top + height);
        view.place(moveFrame, false);
        view.placeActiveBadge();
    }

    private static float transitionPeak(float progress) {
        float distance = 1 - 2 * clampedProgress(progress);
        return 1 - distance * distance;
    }

    private static float clampedProgress(float progress) {
        return Math.max(0, Math.min(1, progress));
    }

    private static float blendProgress(float progress) {
        float value = clampedProgress(progress);
        return value * value * (3 - 2 * value);
    }

    private boolean fits(TileView view, TileLayout.Span size) {
        return layout.isWithinGrid(view.cell.resize(size));
    }

    private TileLayout.Cell findDrop(TileView view, float dx, float dy) {
        int page = getParent() instanceof Pager pager ? pager.currentPage() : layout.page(view.cell);
        float x = (dragStart.left + dx - pageOffset(page) - gridLeft) / pitch();
        float y = rowAt(page, dragStart.top + dy - getPaddingTop());
        int lastColumn = layout.columns - view.cell.span().columns();
        int lastRow = layout.rowsPerPage - view.cell.span().rows();
        if (x < -.85f || x > lastColumn + .85f || y < -.75f || y > lastRow + .75f) return null;
        int column = Math.max(0, Math.min(lastColumn, Math.round(x)));
        int row = page * layout.rowsPerPage + Math.max(0, Math.min(lastRow, Math.round(y)));
        TileLayout.Cell candidate = new TileLayout.Cell(new TileLayout.Position(column, row), view.cell.span());
        return layout.isWithinGrid(candidate) ? candidate : null;
    }

    private void moveDragTile(TileView view) {
        boolean folderTargetChanged = updateFolderHover(view);
        TileLayout.Cell target = dragTarget(view, dragDx, dragDy);
        placeDraggedTile(view, target);
        removeCallbacks(settleDragMagnet);
        if (target != null && dragSpeed > .002f) postOnAnimation(settleDragMagnet);
        if (!folderTargetChanged && Objects.equals(target, hoverCell)) return;
        removeCallbacks(previewOccupiedDrop);
        hoverCell = target;
        dropCell = null;
        setPreview(null);
        if (folderHover == null && target != null && !target.equals(view.cell)
                && !layout.isFree(target, occupied, view.cell)) {
            postDelayed(previewOccupiedDrop, DROP_DWELL_MS);
        }
        invalidate();
    }

    private TileLayout.Cell dragTarget(TileView view, float dx, float dy) {
        TileLayout.Cell target = findDrop(view, dx, dy);
        return target != null && hoverCell != null && nearDrop(hoverCell, dx, dy, HOVER_KEEP_RADIUS)
                ? hoverCell : target;
    }

    private void updateDragSpeed(MotionEvent event, int index) {
        long elapsed = event.getEventTime() - lastFingerTime;
        if (elapsed <= 0) return;
        float x = event.getRawX(index), y = event.getRawY(index);
        float speed = (float) Math.hypot(x - lastFingerX, y - lastFingerY) / (pitch() * elapsed);
        if (speed > .0001f) lastFingerMotion = event.getEventTime();
        dragSpeed += (speed - dragSpeed) * Math.min(1, elapsed / 32f);
        lastFingerX = x;
        lastFingerY = y;
        lastFingerTime = event.getEventTime();
    }

    private void settleDragMagnet() {
        if (!moving || gesture == null) return;
        TileLayout.Cell target = dragTarget(gesture, dragDx, dragDy);
        if (target == null) return;
        placeDraggedTile(gesture, target);
        if (SystemClock.uptimeMillis() - lastFingerMotion < 140) postOnAnimation(settleDragMagnet);
    }

    private void placeDraggedTile(TileView view, TileLayout.Cell target) {
        moveFrame.set(dragStart);
        moveFrame.offset(dragDx, dragDy);
        if (target != null) {
            float x = dropLeft(target) - moveFrame.left;
            float y = cellTop(target) - moveFrame.top;
            float distance = (float) Math.hypot(x, y) / pitch();
            float speed = dragSpeed * (1 - clampedProgress((SystemClock.uptimeMillis() - lastFingerMotion - 25) / 100f));
            float slow = 1 - blendProgress((speed - .0012f) / .0038f);
            float pull = slow * (1 - blendProgress((distance - .12f) / .43f));
            moveFrame.offset(x * pull, y * pull);
        }
        view.place(moveFrame, false);
        if (getParent() instanceof Pager pager) pager.invalidate();
    }

    private void clearDropHover() {
        removeCallbacks(previewOccupiedDrop);
        hoverCell = null;
        clearFolderHover();
    }

    private boolean nearDrop(TileLayout.Cell target, float dx, float dy, float radius) {
        float x = dropLeft(target);
        float y = cellTop(target);
        return Math.hypot(dragStart.left + dx - x, dragStart.top + dy - y) <= pitch() * radius;
    }

    private int dropLeft(TileLayout.Cell target) {
        return cellLeft(target) + (showsTileName(gesture, target.span()) ? compactLabelInset() / 2 : 0);
    }

    private TileView folderTarget(TileView dragged, float dx, float dy) {
        if (!(dragged.source instanceof NativeTile)) return null;
        float x = dragStart.centerX() + dx, y = dragStart.centerY() + dy;
        float fingerX = downX + dx, fingerY = downY + dy;
        if (folderHover != null && folderHover.source instanceof FolderSource
                && folderMembers(folderHover.source.id()).size() < FOLDER_CAPACITY
                && containsFolderPoint(folderHover, fingerX, fingerY, -gap / 2f)) return folderHover;
        for (TileView view : views) {
            if (view.source instanceof FolderSource && folderMembers(view.source.id()).size() < FOLDER_CAPACITY
                    && containsFolderPoint(view, fingerX, fingerY, 0)) return view;
        }
        for (TileView view : views) {
            if (view == dragged) continue;
            if (view.source instanceof FolderSource && folderMembers(view.source.id()).size() < FOLDER_CAPACITY
                    && containsFolderPoint(view, x, y, 0)) return view;
            if (view.source instanceof NativeTile && containsFolderPoint(view, x, y, unit * .18f)) return view;
        }
        return null;
    }

    private boolean containsFolderPoint(TileView view, float x, float y, float margin) {
        int left = cellLeft(view.cell), top = cellTop(view.cell);
        return x > left + margin && x < left + spanPixels(view.cell.span().columns()) - margin
                && y > top + margin && y < top + spanPixels(view.cell.span().rows()) - margin;
    }

    private boolean updateFolderHover(TileView dragged) {
        TileView target = folderTarget(dragged, dragDx, dragDy);
        if (target == folderHover) return false;
        clearFolderHover();
        folderHover = target;
        if (target != null) postDelayed(armFolderDrop, FOLDER_DWELL_MS);
        return true;
    }

    private void armFolderDrop() {
        if (gesture == null || !moving || folderHover == null
                || folderTarget(gesture, dragDx, dragDy) != folderHover) return;
        folderDropArmed = true;
        setPreview(null);
        if (presentedFolderTarget != folderHover || presentedFolderDrag != gesture) folderHoverProgress = 0;
        presentedFolderTarget = folderHover;
        presentedFolderDrag = gesture;
        animateFolderHover(1);
        StockHaptics.perform(this, HapticFeedbackConstants.CLOCK_TICK);
    }

    private void clearFolderHover() {
        removeCallbacks(armFolderDrop);
        if (folderDropArmed) animateFolderHover(0);
        folderHover = null;
        folderDropArmed = false;
    }

    private void animateFolderHover(float end) {
        if (folderHoverAnimator != null) folderHoverAnimator.cancel();
        folderHoverAnimator = ValueAnimator.ofFloat(folderHoverProgress, end);
        folderHoverAnimator.setDuration(150);
        folderHoverAnimator.setInterpolator(new DecelerateInterpolator());
        folderHoverAnimator.addUpdateListener(animation -> {
            folderHoverProgress = (float) animation.getAnimatedValue();
            if (animation.getAnimatedFraction() == 1) folderHoverAnimator = null;
            if (folderHoverProgress == 0 && end == 0) {
                presentedFolderTarget = null;
                presentedFolderDrag = null;
            }
            invalidate();
            if (getParent() instanceof Pager pager) pager.invalidate();
        });
        folderHoverAnimator.start();
    }

    private List<TileView> folderMembers(String id) {
        return folders.getOrDefault(id, List.of()).stream().map(tiles::get)
                .filter(view -> view != null && view.source instanceof NativeTile).toList();
    }

    private void groupTiles(TileView target, TileView dragged) {
        groupTiles(target, dragged, null, null);
    }

    private void groupTiles(TileView target, TileView dragged, RectF first, RectF second) {
        if (!editing || !views.contains(target) || !views.contains(dragged)) return;
        String id = target.source.id();
        if (target.source instanceof FolderSource) {
            List<String> members = new ArrayList<>(folders.get(id));
            if (members.size() >= FOLDER_CAPACITY || members.contains(dragged.source.id())) return;
            members.add(dragged.source.id());
            folders.put(id, members);
        } else {
            id = "folder:" + java.util.UUID.randomUUID();
            List<TileView> remaining = views.stream().filter(view -> view != dragged).toList();
            List<TileLayout.Cell> cells = remaining.stream().map(view -> view.cell).toList();
            List<TileLayout.Cell> placement = layout.createFolder(cells, target.cell, dragged.cell);
            if (placement == null) return;
            for (int i = 0; i < remaining.size(); i++) {
                if (remaining.get(i) == target) preferences.setFolderPosition(id, placement.get(i).position());
                else remaining.get(i).cell = placement.get(i);
            }
            folders.put(id, List.of(target.source.id(), dragged.source.id()));
            if (first != null && second != null) pendingFolderCreation = new FolderCreation(id, first, second);
        }
        preferences.saveFolders(folders);
        submit(installedSources);
        if (pendingFolderCreation != null) animateLayout = true;
    }

    private void removeGridTile(TileView view) {
        if (!(view.source instanceof FolderSource)) {
            remove.accept(view.source.id());
            return;
        }
        folders.remove(view.source.id());
        preferences.saveFolders(folders);
        post(() -> submit(installedSources));
    }

    private void extractFolderTile(String folderId, TileView member, TileLayout.Cell destination) {
        if (!editing || tiles.get(member.source.id()) != member) {
            diag("Folder drop: not extracted, editing=" + editing);
            return;
        }
        List<String> remaining = new ArrayList<>(folders.getOrDefault(folderId, List.of()));
        if (!remaining.remove(member.source.id())) return;
        if (remaining.size() < 2) folders.remove(folderId);
        else folders.put(folderId, remaining);
        preferences.saveFolders(folders);
        member.cell = null;
        submit(installedSources);
        if (destination == null || !views.contains(member)) {
            diag("Folder drop: " + member.source.id() + " placed by the grid, in grid=" + views.contains(member));
            return;
        }
        List<TileLayout.Cell> placements = layout.afterMove(occupied, member.cell, destination);
        diag("Folder drop: " + member.source.id() + " from " + member.cell + " to " + destination
                + (placements == null ? " has no room" : ""));
        if (placements == null) return;
        for (int i = 0; i < views.size(); i++) views.get(i).cell = placements.get(i);
        member.manuallyPlaced = true;
        saveLayout();
        animateLayout = true;
        requestLayout();
    }

    private static void diag(String text) {
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(android.util.Log.INFO, ControlCentreModule.TAG,
                text, null);
    }

    private void showFolder(TileView folder) {
        if ((locked || isDeviceLocked.getAsBoolean()) && !lockScreenActions) return;
        closeFolder();
        List<TileView> members = folderMembers(folder.source.id());
        if (members.size() < 2) return;
        openFolder = new FolderPanel(folder, members);
        folderHost.addView(openFolder, new FrameLayout.LayoutParams(-1, -1));
        openFolder.requestFocus();
        registerFolderBack();
    }

    private android.window.OnBackInvokedDispatcher folderBackDispatcher;
    /** Back with a folder open folds the folder first; the next back closes the control centre. */
    private final android.window.OnBackInvokedCallback folderBack = () -> {
        FolderPanel panel = openFolder;
        if (panel != null) panel.dismiss();
        else unregisterFolderBack();
    };

    private void registerFolderBack() {
        unregisterFolderBack();
        try {
            android.window.OnBackInvokedDispatcher dispatcher = folderHost.findOnBackInvokedDispatcher();
            if (dispatcher == null) return;
            dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                    folderBack);
            folderBackDispatcher = dispatcher;
        } catch (RuntimeException error) {
            android.util.Log.w(ControlCentreModule.TAG, "Unable to catch back for the folder", error);
        }
    }

    private void unregisterFolderBack() {
        android.window.OnBackInvokedDispatcher dispatcher = folderBackDispatcher;
        folderBackDispatcher = null;
        if (dispatcher == null) return;
        try {
            dispatcher.unregisterOnBackInvokedCallback(folderBack);
        } catch (RuntimeException ignored) {
            // The window is already gone.
        }
    }

    void closeFolder() {
        closeFolder(true);
    }

    /**
     * The control centre started to close (back gesture, swipe up). The folder card is attached to the
     * window root, so it would otherwise stay on screen until the panel is completely gone. Outside edit
     * mode it disappears at once; in edit mode it still folds away with its own animation.
     */
    void collapseFolderForPanelClose(boolean instant) {
        FolderPanel panel = openFolder;
        if (panel == null) return;
        if (instant) closeFolder();
        else panel.dismiss();
    }

    private void closeFolder(boolean refreshGrid) {
        FolderPanel panel = openFolder;
        if (panel == null) return;
        openFolder = null;
        unregisterFolderBack();
        panel.reset();
        if (panel.getParent() == folderHost) folderHost.removeView(panel);
        String id = panel.folder.source.id();
        boolean refresh = panel.removedMembers;
        if (folders.containsKey(id) && folders.get(id).size() < 2) {
            folders.remove(id);
            preferences.saveFolders(folders);
            refresh = true;
        }
        if (refreshGrid && refresh) submitGrid(installedSources);
    }

    private final class FolderPanel extends FrameLayout {
        private final TileView folder;
        // Unit tile edge: a tile of c columns and r rows is (c * side + (c - 1) * GAP) wide, likewise tall.
        private final int side;
        // Room under each compact member for its stock tile name (none in wide folders or with names off).
        private final int labelSpace;
        // Landscape packs members into twice the columns, so the card spreads sideways instead of off the screen.
        private final boolean landscape;
        private final int packColumns;
        private ValueAnimator sizeAnimation;
        private final Map<FrameLayout, Rect> previousCells = new LinkedHashMap<>();
        private float animatedWidth, animatedHeight;
        private final List<TileView> members;
        private final List<FrameLayout> cells = new ArrayList<>();
        private final LinearLayout contents;
        private PackedGrid grid;
        private final FrameLayout card;
        private final FrameLayout backdrop;
        private final FolderPreview preview;
        private final View surface;
        private final FolderSpring motion;
        private final Rect bounds = new Rect();
        private final RectF anchor = new RectF();
        private final RectF thumbnail = new RectF();
        private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] location = new int[2];
        private final Map<TileView, ResizeGrip> memberGrips = new HashMap<>();
        private TileView resizeTarget;
        private int resizeStartCols, resizeStartRows;
        private float resizeRoomRight;
        private final int[] origin = new int[2];
        private final float anchorAlpha;
        private final int anchorAccessibility;
        private float progress, downX, downY, offsetX, offsetY;
        private float closedRadius, backdropRadius;
        private int pointer = -1;
        private boolean started, closing;
        // The dragged member left the card: the folder folds back to its grid shape, like the launcher's.
        private boolean draggedOut, motionSettled;
        boolean removedMembers;
        private FrameLayout removingCell;
        private TileView candidate, dragged, removeTarget;
        private FrameLayout originalCell;
        private TileLayout.Cell drop;
        // While a member is carried past the pager's left or right edge, the grid turns to that page.
        private int edgeDirection;
        private boolean reordered;
        private final Runnable edgeTurn = this::turnEdgePage;

        FolderPanel(TileView folder, List<TileView> members) {
            super(TileGrid.this.getContext());
            this.folder = folder;
            labelSpace = tileNames ? tileNameTop + tileNameLineHeight : 0;
            this.members = new ArrayList<>(members);
            anchorAlpha = folder.verticalContent.getAlpha();
            anchorAccessibility = folder.getImportantForAccessibility();
            setTranslationZ(dp(64));
            setClipChildren(false);
            setClipToPadding(false);
            setFocusableInTouchMode(true);
            setClickable(true);
            setWillNotDraw(false);
            setAccessibilityPaneTitle(localized("Folder", "Папка"));
            motion = new FolderSpring(folderSpring, this::drawProgress, () -> {
                motionSettled = true;
                if (closing && openFolder == this) post(() -> {
                    if (openFolder == this) closeFolder();
                });
            });

            preview = folder.nativeView instanceof FolderPreview rendered ? rendered : null;
            if (preview != null) preview.finishCreation();
            surface = preview == null ? null : preview.surface;
            closedRadius = preview == null ? 0 : preview.radius;
            backdrop = new FrameLayout(getContext()) {
                private final Paint fallback = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(Canvas canvas) {
                    if (surface != null) return;
                    fallback.setColor(FOLDER_FALLBACK_COLOR);
                    canvas.drawRoundRect(0, 0, getWidth(), getHeight(), backdropRadius, backdropRadius, fallback);
                }
            };
            backdrop.setWillNotDraw(false);
            backdrop.setAlpha(0);
            if (surface != null) {
                preview.removeView(surface);
                backdrop.addView(surface, new FrameLayout.LayoutParams(-1, -1));
            }
            addView(backdrop, new FrameLayout.LayoutParams(0, 0));
            card = new FrameLayout(getContext());
            card.setPivotX(0);
            card.setPivotY(0);
            card.setClipChildren(false);
            card.setClickable(true);
            contents = new LinearLayout(getContext());
            contents.setOrientation(LinearLayout.VERTICAL);
            contents.setGravity(Gravity.CENTER_HORIZONTAL);
            contents.setPadding(dp(18), dp(18), dp(18), dp(18));
            contents.setClipChildren(false);
            contents.setClipToPadding(false);

            // Tiles of different sizes are packed into a four-column grid (eight in landscape, where the screen is
            // wide but short): the widest packed row and, in landscape, the screen height set the tile edge.
            landscape = folderHost.getWidth() > folderHost.getHeight()
                    || getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
            packColumns = landscape ? LANDSCAPE_FOLDER_COLUMNS : TileLayout.COLUMNS;
            int maxUnits = 1;
            int[][] packed = packUnits();
            for (int i = 0; i < packed[0].length; i++) {
                maxUnits = Math.max(maxUnits, packed[0][i] + spanOf(this.members.get(i)).columns());
            }
            int width = Math.max(dp(36), (folderHost.getWidth() - dp(64)) / maxUnits - dp(10));
            int fitted = Math.min(dp(70), width);
            if (landscape && folderHost.getHeight() > 0) {
                // The open card (rows, 10 dp gaps, names under compact tiles, 18 dp padding) must fit the screen height.
                int[] rows = rowCounts(packed[1]);
                if (rows[0] > 0) {
                    int room = folderHost.getHeight() - dp(48) - dp(36) - rows[0] * dp(10) - rows[1] * labelSpace;
                    fitted = Math.min(fitted, Math.max(dp(36), room / rows[0]));
                }
            }
            side = fitted;
            moduleLog(android.util.Log.INFO, "Folder open " + (landscape ? "landscape" : "portrait") + " columns=" + packColumns
                    + " units=" + maxUnits + " side=" + side + " host=" + folderHost.getWidth() + "x"
                    + folderHost.getHeight());
            for (int i = 0; i < members.size(); i++) {
                TileView member = members.get(i);
                TileGrid.this.removeView(member);
                // A renderer detached from its drawing surface must get fresh material layers.
                member.releaseNativeView();
                member.inFolderPanel = true;
                prepareMemberRenderer(member);
                member.setVisibility(VISIBLE);
                member.updateTileName();
                member.grip.setVisibility(INVISIBLE);
                // The member keeps the grid's own remove handle, so it travels with the tile when dragged.
                member.removeHandle.setVisibility(editing && member.source.removable() ? VISIBLE : GONE);
                FrameLayout cell = new FrameLayout(getContext());
                cell.setClipChildren(false);
                cells.add(cell);
                cell.addView(member, new FrameLayout.LayoutParams(-1, -1));
                if (editing) addEditorHandle(cell, member);
            }
            rebuildRows();
            card.addView(contents, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            int[] size = cardSize();
            addView(card, new FrameLayout.LayoutParams(size[0], size[1], Gravity.CENTER));
            card.setAlpha(0);
        }

        private TileLayout.Span spanOf(TileView member) {
            TileLayout.Span saved = folderMemberSizes.get(member.source.id());
            return saved != null && TileLayout.FOLDER_SIZES.contains(saved) ? saved : folderSpan;
        }

        private int tileWidth(TileLayout.Span span) { return span.columns() * side + (span.columns() - 1) * dp(10); }

        private int tileHeight(TileLayout.Span span) { return span.rows() * side + (span.rows() - 1) * dp(10); }

        /** Room under a compact member for its stock tile name; larger tiles draw it inside. */
        private int nameSpace(TileLayout.Span span) { return span.equals(TileLayout.Span.SMALL) && tileNames ? labelSpace : 0; }

        private int cellHeight(TileView member) {
            TileLayout.Span span = spanOf(member);
            return tileHeight(span) + nameSpace(span);
        }

        /**
         * Members are packed into a four-column grid in their saved order: each one takes the first free spot,
         * scanning row by row, where its columns and rows fit. A tall tile therefore keeps small tiles stacked
         * beside it (a 2x2 with two 2x1 on its right), and a later small tile fills a hole an earlier row left.
         * Returns the column and the row of every member, in grid units.
         */
        private int[][] packUnits() {
            int count = members.size();
            int[] col = new int[count], row = new int[count];
            List<boolean[]> taken = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                TileLayout.Span span = spanOf(members.get(i));
                int columns = Math.min(span.columns(), packColumns), rows = span.rows();
                placed:
                for (int r = 0; ; r++) {
                    while (taken.size() < r + rows) taken.add(new boolean[packColumns]);
                    for (int c = 0; c + columns <= packColumns; c++) {
                        boolean free = true;
                        for (int dr = 0; dr < rows && free; dr++) {
                            for (int dc = 0; dc < columns; dc++) {
                                if (taken.get(r + dr)[c + dc]) {
                                    free = false;
                                    break;
                                }
                            }
                        }
                        if (!free) continue;
                        for (int dr = 0; dr < rows; dr++) {
                            for (int dc = 0; dc < columns; dc++) taken.get(r + dr)[c + dc] = true;
                        }
                        col[i] = c;
                        row[i] = r;
                        break placed;
                    }
                }
            }
            return new int[][]{col, row};
        }

        /** The number of packed rows, and how many of them carry names under compact tiles. */
        private int[] rowCounts(int[] row) {
            int rows = 0;
            for (int i = 0; i < row.length; i++) rows = Math.max(rows, row[i] + spanOf(members.get(i)).rows());
            boolean[] named = new boolean[rows];
            int namedRows = 0;
            for (int i = 0; i < row.length; i++) {
                if (nameSpace(spanOf(members.get(i))) > 0 && !named[row[i]]) {
                    named[row[i]] = true;
                    namedRows++;
                }
            }
            return new int[]{rows, namedRows};
        }

        /** Top edge of every packed row, plus the total height as the last entry (each row ends in a 10 dp gap). */
        private int[] rowTops(int[] row) {
            int rows = 0;
            for (int i = 0; i < row.length; i++) rows = Math.max(rows, row[i] + spanOf(members.get(i)).rows());
            int[] heights = new int[rows];
            Arrays.fill(heights, side);
            // A compact tile carries its stock name under it, which makes its row taller.
            for (int i = 0; i < row.length; i++) {
                if (nameSpace(spanOf(members.get(i))) > 0) heights[row[i]] = side + labelSpace;
            }
            int[] tops = new int[rows + 1];
            for (int r = 0; r < rows; r++) tops[r + 1] = tops[r] + heights[r] + dp(10);
            return tops;
        }

        private void rebuildRows() {
            if (grid == null) {
                grid = new PackedGrid(getContext());
                contents.addView(grid, new LinearLayout.LayoutParams(-2, -2));
            }
            grid.removeAllViews();
            for (int i = 0; i < cells.size(); i++) {
                TileView member = members.get(i);
                grid.addView(cells.get(i), new ViewGroup.LayoutParams(tileWidth(spanOf(member)), cellHeight(member)));
            }
        }

        private int[] cardSize() {
            int[][] packed = packUnits();
            int columns = 0;
            for (int i = 0; i < packed[0].length; i++) {
                columns = Math.max(columns, packed[0][i] + spanOf(members.get(i)).columns());
            }
            int[] tops = rowTops(packed[1]);
            return new int[]{columns * (side + dp(10)) + dp(36), tops[tops.length - 1] + dp(36)};
        }

        /** Places the member cells at the spots {@link #packUnits()} gave them. */
        private final class PackedGrid extends ViewGroup {
            PackedGrid(android.content.Context context) {
                super(context);
                setClipChildren(false);
                setClipToPadding(false);
            }

            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int[][] packed = packUnits();
                int columns = 0;
                for (int i = 0; i < packed[0].length; i++) {
                    columns = Math.max(columns, packed[0][i] + spanOf(members.get(i)).columns());
                }
                int[] tops = rowTops(packed[1]);
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    int index = cells.indexOf(child);
                    if (index < 0 || index >= members.size()) continue;
                    child.measure(MeasureSpec.makeMeasureSpec(tileWidth(spanOf(members.get(index))), MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(cellHeight(members.get(index)), MeasureSpec.EXACTLY));
                }
                setMeasuredDimension(columns * (side + dp(10)), tops[tops.length - 1]);
            }

            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                int[][] packed = packUnits();
                int[] tops = rowTops(packed[1]);
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    int index = cells.indexOf(child);
                    if (index < 0 || index >= members.size()) continue;
                    int x = packed[0][index] * (side + dp(10)) + dp(5);
                    int y = tops[packed[1][index]] + dp(5);
                    child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
                }
            }
        }

        private void prepareMemberRenderer(TileView member) {
            TileLayout.Span span = spanOf(member);
            member.syncRenderer(span);
            if (span.equals(TileLayout.Span.SMALL)) return;
            View compact = member.obtainRenderer(TileLayout.SIZES.indexOf(TileLayout.Span.SMALL));
            if (compact != null) {
                compact.setLayoutParams(new FrameLayout.LayoutParams(side, side, Gravity.CENTER));
                compact.setClickable(false);
                compact.setLongClickable(false);
                compact.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            }
        }

        /** Tap on a member in edit mode: 1x1, 2x1, 2x2, 4x1, then back to 1x1. */
        private void cycleSize(TileView member) {
            List<TileLayout.Span> sizes = TileLayout.FOLDER_SIZES;
            applySize(member, sizes.get((sizes.indexOf(spanOf(member)) + 1) % sizes.size()));
        }

        private void applySize(TileView member, TileLayout.Span next) {
            if (members.indexOf(member) < 0 || closing || dragged != null || !previousCells.isEmpty()
                    || removingCell != null) return;
            resetReflow();
            rememberCellPositions(null);
            folderMemberSizes.put(member.source.id(), next);
            preferences.saveFolderMemberSizes(folderMemberSizes);
            member.releaseNativeView();
            prepareMemberRenderer(member);
            member.updateTileName();
            ResizeGrip handle = memberGrips.get(member);
            if (handle != null) {
                ((FrameLayout.LayoutParams) handle.getLayoutParams()).bottomMargin = nameSpace(next);
                handle.requestLayout();
            }
            rebuildRows();
            animateCardSize();
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            requestLayout();
        }

        private void addEditorHandle(FrameLayout cell, TileView member) {
            // Keeps the member's own click (toggle) from firing in edit mode; the remove handle is hit-tested
            // by the panel, the same way the grid does it.
            View shield = new View(getContext());
            shield.setClickable(true);
            shield.setOnClickListener(v -> cycleSize(member));
            shield.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            cell.addView(shield, new FrameLayout.LayoutParams(-1, -1));
            // The same corner handle the grid uses: drag it to resize this tile on its own.
            ResizeGrip handle = new ResizeGrip(getContext());
            FrameLayout.LayoutParams handleParams = new FrameLayout.LayoutParams(dp(30), dp(30),
                    Gravity.BOTTOM | Gravity.RIGHT);
            handleParams.bottomMargin = nameSpace(spanOf(member));
            cell.addView(handle, handleParams);
            memberGrips.put(member, handle);
            cell.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> followGrip(member));
        }

        private void followGrip(TileView member) {
            ResizeGrip handle = memberGrips.get(member);
            if (handle == null) return;
            TileLayout.Span span = spanOf(member);
            float w = tileWidth(span), h = tileHeight(span), pitch = side + dp(10);
            float widthProgress = Math.max(0, Math.min(1, (w - side) / pitch));
            float heightProgress = Math.max(0, Math.min(1, (h - side) / pitch));
            float corner = Math.min(w, h) * (.5f - .28f * Math.min(widthProgress, heightProgress));
            float requested = tileRadius(side);
            if (requested < 0) requested = configuredRadius(span, Math.round(w), Math.round(h));
            if (requested >= 0) corner = requested;
            handle.followCorner(Math.max(dp(2), corner));
        }

        private boolean hitsResizeGrip(TileView member, float x, float y) {
            ResizeGrip handle = memberGrips.get(member);
            if (handle == null || handle.getVisibility() != VISIBLE) return false;
            handle.getLocationOnScreen(location);
            return Math.hypot(x - (location[0] + handle.getWidth() / 2f), y - (location[1] + handle.getHeight() / 2f))
                    <= dp(24);
        }

        /**
         * The corner handle sets width and height separately: right and left change the columns, down and up the
         * rows, and the tile takes the closest of the four folder sizes.
         */
        private void resizeByDrag(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                ResizeGrip handle = memberGrips.get(resizeTarget);
                if (handle != null) handle.setDragging(false);
                resizeTarget = null;
                return;
            }
            int index = event.findPointerIndex(pointer);
            if (action != MotionEvent.ACTION_MOVE || index < 0 || closing || removingCell != null
                    || !previousCells.isEmpty()) return;
            float dx = event.getRawX(index) - downX, dy = event.getRawY(index) - downY;
            float columns = dx >= 0
                    ? resizeStartCols + (TileLayout.COLUMNS - resizeStartCols) * Math.min(1f, dx / resizeRoomRight)
                    : Math.max(1f, resizeStartCols + dx / (side + dp(10)));
            float rows = Math.max(1f, Math.min(2f, resizeStartRows + dy / (side + dp(10))));
            TileLayout.Span best = spanOf(resizeTarget);
            float bestDistance = Float.MAX_VALUE;
            for (TileLayout.Span candidate : TileLayout.FOLDER_SIZES) {
                float across = (columns - candidate.columns()) / (TileLayout.COLUMNS - 1f);
                float down = rows - candidate.rows();
                float distance = across * across + down * down;
                // On a tie the larger tile wins, so a pull outward always grows it.
                if (distance <= bestDistance + 1e-4f) {
                    best = candidate;
                    bestDistance = distance;
                }
            }
            if (!best.equals(spanOf(resizeTarget))) applySize(resizeTarget, best);
        }

        /**
         * Where the closed folder tile rests, in this panel's coordinates. Measured from the tile's layout position,
         * not its drawn one: the stock press shrinks the tile while it is touched, so the spot read when the folder
         * opened was a few pixels in and down-right. Closing landed there, and the folder then slid up-left into
         * its real place (리노, 12-10). Read again when closing, after the press has let go.
         */
        private void captureAnchor() {
            View anchorView = preview == null ? folder.material : preview;
            int x = 0, y = 0;
            View view = anchorView;
            while (view != folder && view.getParent() instanceof View parent) {
                x += view.getLeft() - parent.getScrollX();
                y += view.getTop() - parent.getScrollY();
                view = parent;
            }
            if (view != folder || !(folder.getParent() instanceof View host)) {
                anchorView.getLocationOnScreen(location);
            } else {
                host.getLocationOnScreen(location);
                // Its own move (page and row motion) counts; its press scale does not.
                location[0] += Math.round(folder.getLeft() + folder.getTranslationX()) - host.getScrollX() + x;
                location[1] += Math.round(folder.getTop() + folder.getTranslationY()) - host.getScrollY() + y;
            }
            getLocationOnScreen(origin);
            float left = location[0] - origin[0], top = location[1] - origin[1];
            RectF previous = new RectF(anchor);
            anchor.set(left, top, left + anchorView.getWidth(), top + anchorView.getHeight());
            if (!previous.isEmpty() && (Math.abs(previous.left - anchor.left) > .5f
                    || Math.abs(previous.top - anchor.top) > .5f)) {
                com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(android.util.Log.INFO,
                        ControlCentreModule.TAG, "Folder close: closed spot moved by "
                        + Math.round(anchor.left - previous.left) + ", " + Math.round(anchor.top - previous.top)
                        + " px since it opened", null);
            }
        }

        private void animateMotion(float target) {
            if (target < progress && started) captureAnchor();
            motionSettled = false;
            motion.animateTo(target);
        }

        private boolean hitsRemoveHandle(TileView member, float rawX, float rawY) {
            if (!editing || !member.source.removable() || member.removeHandle.getVisibility() != VISIBLE) return false;
            member.getLocationOnScreen(location);
            float scaleX = Math.max(.05f, member.getScaleX() * card.getScaleX());
            float scaleY = Math.max(.05f, member.getScaleY() * card.getScaleY());
            float x = (rawX - location[0]) / scaleX, y = (rawY - location[1]) / scaleY;
            return Math.hypot(x - dp(10), y - dp(10)) <= dp(15);
        }

        /** Every member still shown by the card keeps its tile, so a new stock list need not close it. */
        boolean survives(List<TileSource> sources) {
            if (closing || dragged != null || !editing) return false;
            for (TileView member : members) {
                TileSource source = member.source;
                if (tiles.get(source.id()) != member || sources.stream().noneMatch(next -> next == source)) return false;
            }
            return true;
        }

        /** The "−" on a member removes the tile from the control centre right away, like the stock editor. */
        private void removeMember(TileView member) {
            int index = members.indexOf(member);
            if (index < 0 || closing || dragged != null) return;
            FrameLayout cell = cells.get(index);
            resetReflow();
            String id = folder.source.id();
            List<String> remaining = new ArrayList<>(folders.getOrDefault(id, List.of()));
            remaining.remove(member.source.id());
            detachCell(cell, index, member);
            removedMembers = true;
            // Keep the open editor anchored until it is dismissed, even with one member.
            folders.put(id, remaining);
            Map<String, List<String>> saved = new LinkedHashMap<>(folders);
            if (remaining.size() < 2) saved.remove(id);
            preferences.saveFolders(saved);
            if (folder.nativeView instanceof FolderPreview preview) preview.syncMembers();
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            remove.accept(member.source.id());
            if (members.isEmpty()) dismiss();
            else animateCardSize();
        }

        private void detachCell(FrameLayout cell, int index, TileView member) {
            rememberCellPositions(cell);
            members.remove(index);
            cells.remove(index);
            restoreMemberToGrid(member);
            // Its old cell may now belong to the folder, so reserve the live grid first.
            member.cell = null;
            ((ViewGroup) cell.getParent()).removeView(cell);
            rebuildRows();
        }

        private void rememberCellPositions(FrameLayout removed) {
            previousCells.clear();
            for (FrameLayout cell : cells) {
                if (cell == removed) continue;
                getLocationOnScreen(origin);
                cell.getLocationOnScreen(location);
                previousCells.put(cell, new Rect(location[0] - origin[0], location[1] - origin[1], 0, 0));
            }
        }

        private void animateCardSize() {
            animatedWidth = card.getWidth();
            animatedHeight = card.getHeight();
            int[] size = cardSize();
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) card.getLayoutParams();
            params.width = size[0];
            params.height = size[1];
            card.setLayoutParams(params);
        }

        private void animateReflow() {
            getLocationOnScreen(origin);
            for (var entry : previousCells.entrySet()) {
                FrameLayout cell = entry.getKey();
                Rect delta = entry.getValue();
                cell.getLocationOnScreen(location);
                delta.left -= location[0] - origin[0];
                delta.top -= location[1] - origin[1];
            }
            float startWidth = animatedWidth, startHeight = animatedHeight;
            sizeAnimation = ValueAnimator.ofFloat(0f, 1f);
            sizeAnimation.setDuration(210);
            sizeAnimation.setInterpolator(new DecelerateInterpolator());
            sizeAnimation.addUpdateListener(animation -> {
                float fraction = (float) animation.getAnimatedValue();
                animatedWidth = startWidth + (card.getWidth() - startWidth) * fraction;
                animatedHeight = startHeight + (card.getHeight() - startHeight) * fraction;
                for (var entry : previousCells.entrySet()) {
                    entry.getKey().setTranslationX(entry.getValue().left * (1 - fraction));
                    entry.getKey().setTranslationY(entry.getValue().top * (1 - fraction));
                }
                if (fraction == 1) resetReflow();
                drawProgress(progress);
            });
            sizeAnimation.start();
        }

        private void resetReflow() {
            if (sizeAnimation != null) sizeAnimation.cancel();
            sizeAnimation = null;
            for (FrameLayout cell : previousCells.keySet()) {
                cell.setTranslationX(0);
                cell.setTranslationY(0);
            }
            previousCells.clear();
            animatedWidth = animatedHeight = 0;
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (!started) {
                started = true;
                captureAnchor();
                if (preview == null) closedRadius = Math.min(anchor.width(), anchor.height()) * .225f;
                folder.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                drawProgress(0);
                post(() -> { if (openFolder == this && !closing) animateMotion(1); });
            } else {
                if (!previousCells.isEmpty() && sizeAnimation == null && !closing) animateReflow();
                drawProgress(progress);
            }
        }

        private void drawProgress(float value) {
            progress = value;
            float p = Math.max(-.07f, Math.min(1.12f, value));
            float fraction = clampedProgress(p);
            float width = Math.max(1, card.getWidth());
            float height = Math.max(1, card.getHeight());
            float dx = (anchor.left - card.getLeft()) * (1 - p);
            float dy = (anchor.top - card.getTop()) * (1 - p);
            float sx = Math.max(.05f, anchor.width() / width * (1 - p) + p);
            float sy = Math.max(.05f, anchor.height() / height * (1 - p) + p);
            card.setTranslationX(dx);
            card.setTranslationY(dy);
            card.setScaleX(sx);
            card.setScaleY(sy);
            card.setAlpha(1);
            int x = Math.round(card.getLeft() + dx), y = Math.round(card.getTop() + dy);
            int w = Math.max(1, Math.round(width * sx)), h = Math.max(1, Math.round(height * sy));
            if (animatedWidth > 0 && !closing) {
                x += Math.round((w - animatedWidth) / 2);
                y += Math.round((h - animatedHeight) / 2);
                w = Math.round(animatedWidth);
                h = Math.round(animatedHeight);
            }
            if (backdrop.getWidth() != w || backdrop.getHeight() != h || backdrop.isLayoutRequested()) {
                backdrop.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
            backdrop.layout(x, y, x + w, y + h);
            backdrop.setAlpha(drop != null && !draggedOut ? .28f : 1);
            float closedSide = Math.max(1, Math.min(anchor.width(), anchor.height()));
            float requested = folderRadius(w, h);
            // The opened card is far larger than a tile: its corner opens up a little around the tiles inside.
            if (tileRadius(unit) >= 0) requested = Math.min(requested * (1 + .4f * fraction), Math.min(w, h) / 2f);
            backdropRadius = requested >= 0 ? requested : closedRadius * Math.min(w, h) / closedSide;
            if (surface != null) {
                preview.nativeTile.cornerRadius(surface, requested, backdropRadius, true);
            } else {
                backdrop.invalidate();
            }
            folder.verticalContent.setAlpha(0);
            if (folder.nativeView instanceof FolderPreview preview) {
                for (int i = 0; i < members.size(); i++) {
                    FrameLayout cell = cells.get(i);
                    TileView member = members.get(i);
                    if (member == dragged || cell.getWidth() == 0) continue;
                    View row = (View) cell.getParent();
                    preview.thumbnailBounds(i, thumbnail);
                    float left = contents.getLeft() + row.getLeft() + cell.getLeft();
                    float top = contents.getTop() + row.getTop() + cell.getTop();
                    float fromX = anchor.left + thumbnail.left - card.getLeft();
                    float fromY = anchor.top + thumbnail.top - card.getTop();
                    member.setPivotX(0);
                    member.setPivotY(0);
                    member.setTranslationX((fromX * (1 - p) + left * p - dx) / sx - left);
                    member.setTranslationY((fromY * (1 - p) + top * p - dy) / sy - top);
                    float scaleX = Math.max(.05f, thumbnail.width() / cell.getWidth() * (1 - p) + p);
                    // The cell is taller than the tile by the room for its name; the tile body is what meets the thumbnail.
                    float scaleY = Math.max(.05f, thumbnail.height() / tileHeight(spanOf(member)) * (1 - p) + p);
                    member.setScaleX(scaleX / sx);
                    member.setScaleY(scaleY / sy);
                    member.setAlpha(i < FOLDER_PREVIEW_COUNT ? 1 : blendProgress((fraction - .17f) / .67f));
                    // Names belong to the open card only: fade them out early while it folds into the thumbnails.
                    member.tileNameHost.setAlpha(blendProgress((fraction - .6f) / .4f));
                    if (!spanOf(member).equals(TileLayout.Span.SMALL)) {
                        float wideAlpha = blendProgress((fraction - .22f) / .60f);
                        View compact = member.renderers[0];
                        if (compact != null) {
                            // A 1x1 tile that grows from the thumbnail's size to its own, whatever the tile's size.
                            float compactSize = thumbnail.height() * (1 - p) + side * p;
                            compact.setScaleX(compactSize / (side * scaleX));
                            compact.setScaleY(compactSize / (side * scaleY));
                            compact.setAlpha(1 - wideAlpha);
                            compact.setVisibility(wideAlpha == 1 ? INVISIBLE : VISIBLE);
                            if (member.nativeView != null) member.nativeView.setAlpha(wideAlpha);
                        }
                        member.caption.setAlpha(wideAlpha);
                    }
                    member.removeHandle.setAlpha(blendProgress(fraction));
                }
            }
            // The corner resize grips live in the cells, not in the members, so nothing fades them with the
            // tiles: without this they stay fully drawn while the card folds and vanish only when it is removed.
            float gripAlpha = blendProgress(fraction);
            for (ResizeGrip grip : memberGrips.values()) grip.setAlpha(gripAlpha);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            scrim.setColor(Math.round((drop == null ? 95 : 18) * clampedProgress(progress)) << 24);
            canvas.drawRect(0, 0, getWidth(), getHeight(), scrim);
            if (drop != null) {
                TileGrid.this.getLocationOnScreen(location);
                getLocationOnScreen(origin);
                float x = location[0] - origin[0] + cellLeft(drop), y = location[1] - origin[1] + cellTop(drop);
                scrim.setColor(0x78b7ddfa);
                float corner = tileRadius(unit) < 0 ? unit / 2f : tileRadius(unit);
                canvas.drawRoundRect(x, y, x + unit, y + unit, corner, corner, scrim);
            }
        }

        private boolean contains(View view, float x, float y) {
            return view.getGlobalVisibleRect(bounds) && bounds.contains((int) x, (int) y);
        }

        /** LSPosed log aid: every member's id, type and on-screen rectangle, to see which one a tap lands on. */
        private String memberBounds() {
            StringBuilder text = new StringBuilder();
            Rect rect = new Rect();
            for (int i = 0; i < members.size(); i++) {
                TileView member = members.get(i);
                if (i > 0) text.append(" | ");
                text.append(i).append(' ').append(member.source.id()).append(' ')
                        .append(member.source.getClass().getSimpleName()).append(' ')
                        .append(spanOf(member).columns()).append('x').append(spanOf(member).rows()).append(' ')
                        .append(member.getGlobalVisibleRect(rect) ? rect.flattenToString() : "not visible");
            }
            return text.toString();
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (closing || removingCell != null || !previousCells.isEmpty()) return true;
            if (action == MotionEvent.ACTION_DOWN) {
                candidate = null;
                pointer = event.getPointerId(0);
                downX = event.getRawX();
                downY = event.getRawY();
                removeTarget = null;
                resizeTarget = null;
                if (!editing) diag("Folder touch: down " + Math.round(downX) + "," + Math.round(downY)
                        + " card " + (contains(card, downX, downY) ? bounds.flattenToString() : "missed")
                        + " members " + memberBounds());
                if (!contains(card, downX, downY)) return true;
                if (editing && progress > .96f) {
                    for (TileView member : members) {
                        if (hitsRemoveHandle(member, downX, downY)) {
                            removeTarget = member;
                            return true;
                        }
                    }
                    for (TileView member : members) {
                        if (hitsResizeGrip(member, downX, downY)) {
                            resizeTarget = member;
                            TileLayout.Span startSpan = spanOf(member);
                            resizeStartCols = startSpan.columns();
                            resizeStartRows = startSpan.rows();
                            // Reaching the folder's edge is the widest the tile can get, wherever it starts.
                            card.getLocationOnScreen(location);
                            resizeRoomRight = Math.max(dp(48), location[0] + card.getWidth() - downX);
                                        memberGrips.get(member).setDragging(true);
                            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                            return true;
                        }
                    }
                    for (TileView member : members) {
                        if (contains(member, downX, downY)) {
                            candidate = member;
                            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                            break;
                        }
                    }
                }
            }
            if (resizeTarget != null) return true;
            return super.onInterceptTouchEvent(event);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            int index = event.findPointerIndex(pointer);
            boolean handled;
            if (dragged != null) {
                handled = onTouchEvent(event);
            } else if (action == MotionEvent.ACTION_MOVE && candidate != null && index >= 0
                    && Math.hypot(event.getRawX(index) - downX, event.getRawY(index) - downY) > touchSlop) {
                TileView member = candidate;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                liftMember(member, event.getRawX(index), event.getRawY(index));
                handled = true;
            } else {
                handled = super.dispatchTouchEvent(event);
            }
            if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(false);
            }
            return handled;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (resizeTarget != null) {
                resizeByDrag(event);
                return true;
            }
            if (closing || removingCell != null || !previousCells.isEmpty()) return true;
            if (removeTarget != null) {
                TileView target = removeTarget;
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) removeTarget = null;
                if (action == MotionEvent.ACTION_UP
                        && Math.hypot(event.getRawX() - downX, event.getRawY() - downY) <= touchSlop) {
                    removeMember(target);
                }
                return true;
            }
            if (dragged != null) {
                int index = event.findPointerIndex(pointer);
                if (index >= 0 && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
                    moveMember(event.getRawX(index), event.getRawY(index));
                }
                if (action == MotionEvent.ACTION_UP && draggedOut) {
                    diag("Folder drop: out at " + event.getRawX() + "," + event.getRawY() + " -> " + drop);
                }
                if (action == MotionEvent.ACTION_UP && drop != null) {
                    removeCallbacks(edgeTurn);
                    TileView member = dragged;
                    TileLayout.Cell destination = drop;
                    closing = true;
                    post(() -> {
                        if (openFolder == this) extractFolderTile(folder.source.id(), member, destination);
                    });
                } else if (draggedOut && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                        || action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pointer)) {
                    // Dropped away from the grid: the tile goes back into the folder, which is already folded.
                    returnMember(-1);
                    closing = true;
                    if (motionSettled) closeFolder();
                    else animateMotion(0);
                } else if (action == MotionEvent.ACTION_UP && index >= 0) {
                    // The other members already made room while the finger moved: the empty slot is the drop.
                    returnMember(-1);
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                        || action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pointer) {
                    returnMember(-1);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP && !contains(card, downX, downY)
                    && Math.hypot(event.getRawX() - downX, event.getRawY() - downY) <= touchSlop) {
                dismiss();
            }
            return true;
        }

        private void liftMember(TileView member, float x, float y) {
            dragged = member;
            originalCell = (FrameLayout) member.getParent();
            member.getLocationOnScreen(location);
            offsetX = downX - location[0];
            offsetY = downY - location[1];
            int width = member.getWidth(), height = member.getHeight();
            originalCell.removeView(member);
            ResizeGrip liftedGrip = memberGrips.get(member);
            if (liftedGrip != null) liftedGrip.setVisibility(INVISIBLE);
            addView(member, new FrameLayout.LayoutParams(width, height, Gravity.TOP | Gravity.LEFT));
            member.setTranslationZ(dp(10));
            member.animateDragScale(1.08f);
            // Like the stock editor, the "−" is hidden while the tile moves and returns once it is dropped.
            member.removeHandle.animate().cancel();
            member.removeHandle.setAlpha(0);
            moveMember(x, y);
            StockHaptics.perform(this, HapticFeedbackConstants.LONG_PRESS);
        }

        private void moveMember(float x, float y) {
            getLocationOnScreen(origin);
            dragged.setTranslationX(x - origin[0] - offsetX);
            dragged.setTranslationY(y - origin[1] - offsetY);
            boolean overCard = contains(card, x, y);
            if (!overCard && !draggedOut) {
                draggedOut = true;
                animateMotion(0);
            }
            drop = overCard ? null : folderDrop(x, y);
            if (overCard && !draggedOut) reorderUnder(x, y);
            scheduleEdgePage(draggedOut ? x : -1);
            drawProgress(progress);
        }

        /** Inside the card the other members make room under the finger, like the launcher's folders. */
        private void reorderUnder(float x, float y) {
            if (originalCell == null) return;
            int from = cells.indexOf(originalCell);
            for (int i = 0; i < cells.size(); i++) {
                // Test against where each cell rests, not where its slide animation draws it: a cell sliding
                // away from under the finger would otherwise be hit again and swap straight back.
                if (i == from || !restsUnder(cells.get(i), x, y)) continue;
                Map<FrameLayout, int[]> before = new LinkedHashMap<>();
                for (FrameLayout cell : cells) {
                    int[] at = new int[2];
                    cell.getLocationOnScreen(at);
                    at[0] -= Math.round(cell.getTranslationX());
                    at[1] -= Math.round(cell.getTranslationY());
                    before.put(cell, at);
                }
                // The stock tile views stay as they are while the finger moves (re-binding them flashes);
                // they are bound again to their new places once the tile is dropped.
                swapMembers(from, i, false);
                reordered = true;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                contents.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                    @Override public boolean onPreDraw() {
                        contents.getViewTreeObserver().removeOnPreDrawListener(this);
                        for (var entry : before.entrySet()) {
                            FrameLayout cell = entry.getKey();
                            int[] now = new int[2];
                            cell.getLocationOnScreen(now);
                            now[0] -= Math.round(cell.getTranslationX());
                            now[1] -= Math.round(cell.getTranslationY());
                            float dx = entry.getValue()[0] - now[0] + cell.getTranslationX();
                            float dy = entry.getValue()[1] - now[1] + cell.getTranslationY();
                            if (dx == 0 && dy == 0) continue;
                            cell.animate().cancel();
                            cell.setTranslationX(dx);
                            cell.setTranslationY(dy);
                            cell.animate().translationX(0).translationY(0).setDuration(200)
                                    .setInterpolator(new DecelerateInterpolator()).start();
                        }
                        return true;
                    }
                });
                return;
            }
        }

        private boolean restsUnder(View cell, float x, float y) {
            cell.getLocationOnScreen(location);
            float left = location[0] - cell.getTranslationX(), top = location[1] - cell.getTranslationY();
            // A small inset keeps the edge between two cells from flipping them back and forth.
            float inset = Math.min(cell.getWidth(), cell.getHeight()) * .15f;
            return x >= left + inset && x < left + cell.getWidth() - inset
                    && y >= top + inset && y < top + cell.getHeight() - inset;
        }

        private void scheduleEdgePage(float x) {
            int direction = 0;
            if (x >= 0 && TileGrid.this.getParent() instanceof Pager pager) {
                pager.getLocationOnScreen(location);
                if (x < location[0] + dp(20)) direction = -1;
                else if (x > location[0] + pager.getWidth() - dp(20)) direction = 1;
            }
            if (direction == edgeDirection) return;
            removeCallbacks(edgeTurn);
            edgeDirection = direction;
            if (direction != 0) postDelayed(edgeTurn, EDGE_PAGE_DELAY_MS + 250);
        }

        private void turnEdgePage() {
            if (dragged == null || edgeDirection == 0 || !(TileGrid.this.getParent() instanceof Pager pager)) return;
            int next = pager.currentPage() + edgeDirection;
            if (next >= 0 && next < pageCount && !pager.isSettlingPage()) {
                pager.showPage(next, true);
                StockHaptics.perform(this, HapticFeedbackConstants.CLOCK_TICK);
                // The folded folder stays on its own page: it must not ride along over the next one.
                card.setVisibility(INVISIBLE);
                backdrop.setVisibility(INVISIBLE);
            }
            // Still at the edge: keep turning, one page at a time.
            postDelayed(edgeTurn, EDGE_PAGE_DELAY_MS + 300);
        }

        private TileLayout.Cell folderDrop(float x, float y) {
            if (!(TileGrid.this.getParent() instanceof Pager pager)) return null;
            pager.getLocationOnScreen(location);
            if (x < location[0] || x >= location[0] + pager.getWidth()
                    || y < location[1] || y >= location[1] + pager.viewportHeight()) return null;
            TileGrid.this.getLocationOnScreen(location);
            int page = pager.currentPage();
            int column = (int) ((x - location[0] - pageOffset(page) - gridLeft + gap / 2f) / pitch());
            int row = (int) rowAt(page, y - location[1] - TileGrid.this.getPaddingTop() + gap / 2f);
            if (column < 0 || column >= layout.columns || row < 0 || row >= layout.rowsPerPage) return null;
            TileLayout.Cell under = new TileLayout.Cell(
                    new TileLayout.Position(column, page * layout.rowsPerPage + row), TileLayout.Span.SMALL);
            if (layout.isFree(under, occupied, null)) return under;
            // Over a tile: the nearest empty cell of this page takes it, so nothing is pushed to another page.
            TileLayout.Cell best = null;
            int bestDistance = Integer.MAX_VALUE;
            for (int r = 0; r < layout.rowsPerPage; r++) {
                for (int c = 0; c < layout.columns; c++) {
                    TileLayout.Cell cell = new TileLayout.Cell(
                            new TileLayout.Position(c, page * layout.rowsPerPage + r), TileLayout.Span.SMALL);
                    int distance = Math.abs(c - column) + Math.abs(r - row);
                    if (distance < bestDistance && layout.isFree(cell, occupied, null)) {
                        best = cell;
                        bestDistance = distance;
                    }
                }
            }
            return best != null ? best : under;
        }

        private void returnMember(int target) {
            TileView member = dragged;
            FrameLayout cell = originalCell;
            if (member == null || cell == null) return;
            dragged = null;
            originalCell = null;
            candidate = null;
            drop = null;
            removeCallbacks(edgeTurn);
            edgeDirection = 0;
            removeView(member);
            resetMemberTransform(member);
            member.releaseNativeView();
            prepareMemberRenderer(member);
            cell.addView(member, 0, new FrameLayout.LayoutParams(-1, -1));
            ResizeGrip returnedGrip = memberGrips.get(member);
            if (returnedGrip != null) returnedGrip.setVisibility(VISIBLE);
            int from = cells.indexOf(cell);
            if (target >= 0 && target != from) swapMembers(from, target);
            if (reordered) {
                reordered = false;
                if (folder.nativeView instanceof FolderPreview preview) preview.syncMembers();
                for (TileView other : members) {
                    if (other == member) continue;
                    other.releaseNativeView();
                    prepareMemberRenderer(other);
                }
            }
            drawProgress(progress);
        }

        private void swapMembers(int from, int to) {
            swapMembers(from, to, true);
        }

        private void swapMembers(int from, int to, boolean refresh) {
            // Tiles differ in size, so the dragged one takes the other's place and the rest shift along.
            FrameLayout movedCell = cells.remove(from);
            TileView movedMember = members.remove(from);
            cells.add(to, movedCell);
            members.add(to, movedMember);
            rebuildRows();
            // The card follows the new row packing right away while a tile is being carried.
            int[] size = cardSize();
            FrameLayout.LayoutParams cardParams = (FrameLayout.LayoutParams) card.getLayoutParams();
            if (cardParams.width != size[0] || cardParams.height != size[1]) {
                cardParams.width = size[0];
                cardParams.height = size[1];
                card.setLayoutParams(cardParams);
            }
            for (int index : refresh ? new int[]{from, to} : new int[0]) {
                TileView member = members.get(index);
                if (member == dragged) continue;
                member.releaseNativeView();
                prepareMemberRenderer(member);
            }
            String id = folder.source.id();
            List<String> stored = new ArrayList<>(folders.get(id));
            List<String> ordered = members.stream().map(member -> member.source.id()).toList();
            int index = 0;
            for (int i = 0; i < stored.size(); i++) {
                if (ordered.contains(stored.get(i))) stored.set(i, ordered.get(index++));
            }
            folders.put(id, stored);
            preferences.saveFolders(folders);
            if (refresh && folder.nativeView instanceof FolderPreview preview) preview.syncMembers();
        }

        private void resetMemberTransform(TileView member) {
            member.pageContent.animate().cancel();
            member.pageContent.setScaleX(1);
            member.pageContent.setScaleY(1);
            member.setTranslationX(0);
            member.setTranslationY(0);
            member.setTranslationZ(0);
            member.setScaleX(1);
            member.setScaleY(1);
            member.setAlpha(1);
            member.caption.setAlpha(1);
            member.tileNameHost.setAlpha(1);
            member.removeHandle.animate().cancel();
            member.removeHandle.setAlpha(1);
            member.resetPivot();
        }

        private void dismiss() {
            if (closing || removingCell != null || !previousCells.isEmpty()) return;
            returnMember(-1);
            closing = true;
            animateMotion(0);
        }

        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            if (event.getKeyCode() != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event);
            if (event.getAction() == KeyEvent.ACTION_UP) dismiss();
            return true;
        }

        void reset() {
            closing = true;
            removeCallbacks(edgeTurn);
            edgeDirection = 0;
            dragged = null;
            originalCell = null;
            candidate = null;
            removeTarget = null;
            drop = null;
            motion.cancel();
            resetReflow();
            if (removingCell != null) {
                removingCell.animate().cancel();
                removingCell = null;
            }
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            if (surface != null) {
                backdrop.removeView(surface);
                preview.addView(surface, 0, new FrameLayout.LayoutParams(-1, -1));
                // The surface still has the open card's size until the next layout pass, and the stock
                // material clips its outline to that stale size: square corners, mostly on the right, for
                // a few frames while the card folds away. Give it the grid size before styling it.
                int width = preview.getWidth(), height = preview.getHeight();
                if (width > 0 && height > 0) {
                    surface.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
                    surface.layout(0, 0, width, height);
                }
                preview.applyAppearance();
                // Edit mode ends while the card is still folding: re-apply once the surface has its size back.
                preview.post(preview::applyAppearance);
            }
            folder.verticalContent.setAlpha(anchorAlpha);
            folder.setImportantForAccessibility(anchorAccessibility);
            for (TileView member : members) restoreMemberToGrid(member);
        }

        private void restoreMemberToGrid(TileView member) {
            if (member.getParent() instanceof ViewGroup parent) parent.removeView(member);
            resetMemberTransform(member);
            member.releaseNativeView();
            member.inFolderPanel = false;
            member.setVisibility(GONE);
            member.removeHandle.setVisibility(editing && member.source.removable() ? VISIBLE : GONE);
            member.grip.setVisibility(editing && member.source.resizeSizes().size() > 1 ? VISIBLE : INVISIBLE);
            TileGrid.this.addView(member);
        }
    }

    private final class FolderSource implements TileSource {
        private final String id;

        FolderSource(String id) { this.id = id; }
        @Override public String id() { return id; }
        @Override public TileLayout.Span defaultSize() { return TileLayout.Span.LARGE; }
        @Override public TileLayout.Span allowedSize(TileLayout.Span span) { return defaultSize(); }
        @Override public List<TileLayout.Span> resizeSizes() { return List.of(defaultSize()); }
        @Override public boolean reuseViewOnResize() { return true; }
        @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
        @Override public void start(Consumer<State> observer) {
            observer.accept(new State(localized("Folder", "Папка"), "", null, "", 0, 1, false, false));
        }
        @Override public void stop() {}
        @Override public void click(View view) { if (view instanceof TileView tile) showFolder(tile); }
        @Override public View createView(TileLayout.Span span) {
            return new FolderPreview(id);
        }
        @Override public void releaseView(View view) {
            if (view instanceof FolderPreview preview) preview.release();
        }
    }

    private final class FolderPreview extends FrameLayout {
        private final String id;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final NativeTile nativeTile;
        private final View surface;
        private final View expand;
        private final Map<String, Thumbnail> thumbnails = new LinkedHashMap<>();
        private final RectF miniBounds = new RectF();
        private float radius;
        private FolderCreation creation;
        private FolderSpring creationMotion;
        private float creationProgress = 1;

        private record Thumbnail(NativeTile tile, View view) {}

        void refreshCompactMaterials() {
            for (Thumbnail thumbnail : thumbnails.values()) {
                thumbnail.tile().refreshMaterial(thumbnail.view());
            }
        }
        // Exactly four members fill the preview as an even 2x2 instead of three tiles and one mini tile.
        private boolean fourFullTiles;

        FolderPreview(String id) {
            super(TileGrid.this.getContext());
            this.id = id;
            List<TileView> members = folderMembers(id).stream().limit(FOLDER_PREVIEW_COUNT).toList();
            nativeTile = members.isEmpty() ? null : (NativeTile) members.get(0).source;
            surface = nativeTile == null ? null : nativeTile.createSquareSurface();
            if (surface != null) addView(surface, new FrameLayout.LayoutParams(-1, -1));
            expand = new View(getContext());
            expand.setContentDescription(localized("Open folder", "Открыть папку"));
            expand.setOnClickListener(v -> {
                TileView folder = tiles.get(id);
                if (folder != null) showFolder(folder);
            });
            addView(expand, new FrameLayout.LayoutParams(0, 0));
            setClipChildren(false);
            setClipToPadding(false);
            syncMembers();
        }

        void syncMembers() {
            List<TileView> members = folderMembers(id).stream().limit(FOLDER_PREVIEW_COUNT).toList();
            fourFullTiles = members.size() == 4;
            for (String key : List.copyOf(thumbnails.keySet())) {
                Thumbnail current = thumbnails.get(key);
                if (members.stream().noneMatch(member -> member.source == current.tile())) {
                    thumbnails.remove(key);
                    current.tile().releaseView(current.view());
                    removeView(current.view());
                }
            }
            for (TileView member : members) {
                NativeTile tile = (NativeTile) member.source;
                if (thumbnails.containsKey(tile.id())) continue;
                View thumbnail = tile.createView(TileLayout.Span.SMALL);
                if (thumbnail != null) {
                    thumbnail.setPivotX(0);
                    thumbnail.setPivotY(0);
                    thumbnails.put(tile.id(), new Thumbnail(tile, thumbnail));
                    addView(thumbnail, new FrameLayout.LayoutParams(-1, -1));
                }
            }
            for (int i = 0; i < members.size(); i++) {
                Thumbnail thumbnail = thumbnails.get(members.get(i).source.id());
                if (thumbnail != null) {
                    thumbnail.view().setImportantForAccessibility(i < (fourFullTiles ? 4 : 3) ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                            : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                }
            }
            if (fourFullTiles) {
                // All four slots are tiles that run on a tap: the folder opens from what is left of the preview
                // around them, so the opener goes under the tiles and covers the whole preview.
                int under = surface == null ? 0 : 1;
                if (indexOfChild(expand) != under) {
                    removeView(expand);
                    addView(expand, under, new FrameLayout.LayoutParams(0, 0));
                }
            } else {
                // Three tiles and a mini cluster: the cluster in the fourth slot is the folder's opener.
                expand.bringToFront();
            }
            requestLayout();
        }

        private boolean touchesThumbnail;

        /** The tiles in a closed folder run on a tap only, like any other tile; its opener keeps every touch. */
        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) touchesThumbnail = onThumbnail(event.getX(), event.getY());
            MotionEvent passed = !editing && touchesThumbnail ? withoutHeldTap(event) : event;
            boolean handled = super.dispatchTouchEvent(passed);
            if (passed != event) passed.recycle();
            return handled;
        }

        private boolean onThumbnail(float x, float y) {
            RectF bounds = new RectF();
            for (int i = 0; i < Math.min(fourFullTiles ? 4 : 3, thumbnails.size()); i++) {
                thumbnailBounds(i, bounds);
                if (bounds.contains(x, y)) return true;
            }
            return false;
        }

        View quickAnchor(String spec) {
            List<TileView> members = folderMembers(id);
            for (int i = 0; i < Math.min(fourFullTiles ? 4 : 3, members.size()); i++) {
                if (!members.get(i).source.id().equals(spec)) continue;
                Thumbnail thumbnail = thumbnails.get(spec);
                return thumbnail == null ? null : thumbnail.tile().dialogAnchor(thumbnail.view());
            }
            return null;
        }

        void finishThumbnailFlight(String spec) {
            Thumbnail thumbnail = thumbnails.get(spec);
            if (thumbnail == null) return;
            View icon = thumbnail.view();
            icon.setAlpha(.35f);
            icon.animate().alpha(1).setDuration(100).start();
        }

        void updateThumbnail(String spec) {
            Thumbnail thumbnail = thumbnails.get(spec);
            if (thumbnail != null) thumbnail.tile().updateView(thumbnail.view());
        }

        void release() {
            finishCreation();
            if (surface != null) nativeTile.releaseSquareSurface(surface);
            for (Thumbnail thumbnail : thumbnails.values()) thumbnail.tile().releaseView(thumbnail.view());
            thumbnails.clear();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            int tileSize = MeasureSpec.makeMeasureSpec(Math.max(1, unit), MeasureSpec.EXACTLY);
            for (Thumbnail thumbnail : thumbnails.values()) thumbnail.view().measure(tileSize, tileSize);
        }

        private void applyAppearance() {
            if (surface != null && surface.getParent() != this) return;
            // Folders follow the plain tiles' corner (1x1 setting) when it is set.
            float requested = folderRadius(getWidth(), getHeight());
            radius = requested >= 0 ? requested : Math.min(getWidth(), getHeight()) * .225f;
            if (surface != null) {
                radius = nativeTile.cornerRadius(surface, requested, radius, true);
                surface.invalidate();
            }
            invalidate();
        }

        /** Puts the corners back on the thumbnails after a stock tile update rebuilt their outline. */
        void keepCorners() {
            if (appearance.radiusFraction(TileLayout.Span.SMALL) < 0) return;
            for (Thumbnail thumbnail : thumbnails.values()) {
                if (thumbnail.tile().cornerLost(thumbnail.view())) shapeThumbnail(thumbnail);
            }
        }

        private void shapeThumbnail(Thumbnail thumbnail) {
            int size = thumbnail.view().getWidth();
            thumbnail.tile().cornerRadius(thumbnail.view(), configuredRadius(TileLayout.Span.SMALL, size, size),
                    size / 2f, false);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            applyAppearance();
            List<TileView> members = folderMembers(id);
            float side = Math.min(getWidth(), getHeight()) * .37f;
            float expandX = getWidth() * .71f, expandY = getHeight() * .71f;
            if (fourFullTiles) expand.layout(0, 0, getWidth(), getHeight());
            else expand.layout(Math.round(expandX - side / 2), Math.round(expandY - side / 2),
                    Math.round(expandX + side / 2), Math.round(expandY + side / 2));
            for (int i = 0; i < members.size(); i++) {
                Thumbnail thumbnail = thumbnails.get(members.get(i).source.id());
                if (thumbnail == null) continue;
                View view = thumbnail.view();
                int tileSize = view.getMeasuredWidth();
                thumbnailBounds(i, miniBounds);
                int x = Math.round(miniBounds.left), y = Math.round(miniBounds.top);
                view.layout(x, y, x + tileSize, y + tileSize);
                float scale = miniBounds.width() / Math.max(1, tileSize);
                view.setScaleX(scale);
                view.setScaleY(scale);
                shapeThumbnail(thumbnail);
                applyCompactIconScale(thumbnail.tile().resizeContent(view), view);
            }
            if (creation != null) renderCreation(creationProgress);
            else startCreation();
        }

        private void startCreation() {
            if (pendingFolderCreation == null || !id.equals(pendingFolderCreation.id())) return;
            creation = pendingFolderCreation;
            pendingFolderCreation = null;
            creationMotion = new FolderSpring(folderSpring, this::renderCreation, this::finishCreation);
            renderCreation(0);
            post(() -> {
                if (creationMotion != null && isAttachedToWindow()) creationMotion.animateTo(1);
            });
        }

        private void renderCreation(float value) {
            if (creation == null) return;
            float p = Math.max(0, Math.min(1.08f, value));
            creationProgress = clampedProgress(p);
            int[] origin = new int[2];
            getLocationOnScreen(origin);
            List<TileView> members = folderMembers(id);
            int count = Math.min(2, members.size());
            for (int i = 0; i < count; i++) {
                Thumbnail thumbnail = thumbnails.get(members.get(i).source.id());
                if (thumbnail == null) continue;
                RectF from = i == 0 ? creation.first() : creation.second();
                thumbnailBounds(i, miniBounds);
                View icon = thumbnail.view();
                icon.setTranslationX((from.left - origin[0] - miniBounds.left) * (1 - p));
                icon.setTranslationY((from.top - origin[1] - miniBounds.top) * (1 - p));
                float scale = (from.width() + (miniBounds.width() - from.width()) * p)
                        / Math.max(1, icon.getWidth());
                icon.setScaleX(scale);
                icon.setScaleY(scale);
            }
            if (surface != null) {
                surface.setAlpha(creationProgress);
                float scale = .58f + .42f * p;
                surface.setScaleX(scale);
                surface.setScaleY(scale);
            }
            TileView owner = tiles.get(id);
            if (owner != null) owner.removeHandle.setAlpha(creationProgress);
            invalidate();
        }

        private void finishCreation() {
            renderCreation(1);
            if (creationMotion != null) creationMotion.cancel();
            creationMotion = null;
            creation = null;
        }

        private void thumbnailBounds(int i, RectF out) {
            float side = Math.min(getWidth(), getHeight()) * .37f;
            float centerX = getWidth() * (i == 1 || fourFullTiles && i == 3 ? .71f : .29f);
            float centerY = getHeight() * (i == 2 || fourFullTiles && i == 3 ? .71f : .29f);
            float shownSize = side;
            if (i >= 3 && !(fourFullTiles && i == 3)) {
                int index = Math.min(i, FOLDER_PREVIEW_COUNT - 1) - 3;
                float step = side / 2;
                centerX = getWidth() * .71f - side / 2 + (index % 2 + .5f) * step;
                centerY = getHeight() * .71f + (index / 2 - .5f) * step;
                shownSize = step * .82f;
            }
            float half = shownSize / 2;
            out.set(centerX - half, centerY - half, centerX + half, centerY + half);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            int width = getWidth(), height = getHeight();
            applyTileStrokes();
            if (surface == null) {
                paint.setColor(FOLDER_FALLBACK_COLOR);
                paint.setAlpha(Math.round((FOLDER_FALLBACK_COLOR >>> 24) * creationProgress));
                float insetX = width * .21f * (1 - creationProgress);
                float insetY = height * .21f * (1 - creationProgress);
                canvas.drawRoundRect(insetX, insetY, width - insetX, height - insetY, radius, radius, paint);
            }
            super.dispatchDraw(canvas);
            List<TileView> members = folderMembers(id);
            float size = Math.min(width, height) * .235f;
            for (int i = 0; i < Math.min(fourFullTiles ? 4 : 3, members.size()); i++) {
                TileView member = members.get(i);
                if (member.state == null || thumbnails.containsKey(member.source.id())) continue;
                thumbnailBounds(i, miniBounds);
                int save = canvas.save();
                canvas.translate(miniBounds.centerX() - size, miniBounds.centerY() - size);
                member.drawIcon(canvas, size * 2, size * 2, true, member.state.state() == 2);
                canvas.restoreToCount(save);
            }
        }

        private void applyTileStrokes() {
            if (surface != null && nativeTile != null) nativeTile.applyFolderStroke(surface, folderStrokeEnabled);
            for (Thumbnail thumbnail : thumbnails.values()) {
                thumbnail.tile().applyFolderStroke(thumbnail.view(), folderStrokeEnabled);
            }
        }
    }

    private void previewOccupiedDrop() {
        if (!moving || gesture == null || hoverCell == null || folderHover != null) return;
        List<TileLayout.Cell> displaced = layout.afterMove(occupied, gesture.cell, hoverCell);
        if (displaced == null) return;
        dropCell = hoverCell;
        setPreview(displaced);
        invalidate();
    }

    private void setPreview(List<TileLayout.Cell> cells) {
        if (previewLayout == cells) return;
        previewLayout = cells;
        animateLayout = true;
        requestLayout();
    }

    private RectF folderCreationBounds(TileView target, TileView tile) {
        int[] gridOrigin = new int[2];
        getLocationOnScreen(gridOrigin);
        boolean dragged = tile != target;
        float x = tile.getX() + tile.getWidth() / 2f;
        float y = tile.getY() + tile.material.getHeight() / 2f;
        float endX = target.getX() + target.getWidth() / 2f + unit * (dragged ? .15f : -.15f);
        float endY = target.getY() + target.material.getHeight() / 2f;
        float progress = folderHoverProgress;
        x += gridOrigin[0] + (endX - x) * progress;
        y += gridOrigin[1] + (endY - y) * progress;
        float scale = (1 - (dragged ? .23f : .17f) * progress) * tile.pageContent.getScaleX();
        float halfWidth = tile.material.getWidth() * scale / 2f;
        float halfHeight = tile.material.getHeight() * scale / 2f;
        return new RectF(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight);
    }

    private void commitDrop(TileView view, float dx, float dy) {
        if (folderDropArmed && folderHover != null && folderTarget(view, dx, dy) == folderHover) {
            TileView target = folderHover;
            if (target.nativeView instanceof FolderPreview preview) {
                int index = folderMembers(target.source.id()).size();
                RectF thumbnail = new RectF();
                preview.thumbnailBounds(index, thumbnail);
                folderFlight = view;
                float x = target.getX() + thumbnail.centerX() - view.getWidth() / 2f;
                float y = target.getY() + thumbnail.centerY() - view.getHeight() / 2f;
                float scale = Math.max(.1f, thumbnail.width() / view.getWidth());
                view.animate().x(x).y(y).scaleX(scale).scaleY(scale)
                        .alpha(index >= FOLDER_PREVIEW_COUNT ? 0 : .35f).setDuration(170)
                        .withEndAction(() -> {
                            if (folderFlight != view) return;
                            cancelFolderFlight();
                            groupTiles(target, view);
                            TileView folder = tiles.get(target.source.id());
                            if (folder != null && folder.nativeView instanceof FolderPreview updated) {
                                updated.finishThumbnailFlight(view.source.id());
                            }
                        }).start();
            } else {
                RectF first = folderCreationBounds(target, target);
                RectF second = folderCreationBounds(target, view);
                post(() -> groupTiles(target, view, first, second));
            }
            return;
        }
        TileLayout.Cell target = dragTarget(view, dx, dy);
        if (target == null || target.equals(view.cell)) return;
        if (layout.isFree(target, occupied, view.cell)) {
            view.cell = target;
        } else {
            List<TileLayout.Cell> placement = target.equals(dropCell) && previewLayout != null
                    ? previewLayout : layout.afterMove(occupied, view.cell, target);
            if (placement == null) return;
            for (int i = 0; i < views.size(); i++) views.get(i).cell = placement.get(i);
        }
        view.manuallyPlaced = true;
        saveLayout();
    }

    private void cancelFolderFlight() {
        TileView view = folderFlight;
        if (view == null) return;
        folderFlight = null;
        view.animate().cancel();
        view.setTranslationX(0);
        view.setTranslationY(0);
        view.setScaleX(1);
        view.setScaleY(1);
        view.setAlpha(1);
        requestLayout();
        if (getParent() instanceof Pager pager) pager.invalidate();
    }

    private void scheduleDragPage(float x) {
        if (!(getParent() instanceof Pager pager)) return;
        float viewportX = x - pager.getScrollX();
        int direction = 0;
        if (folderHover == null || !(folderHover.source instanceof FolderSource)) {
            if (viewportX < dp(32)) direction = -1;
            if (viewportX > pager.getWidth() - dp(32)) direction = 1;
        }
        if (direction == dragPageDirection) return;
        removeCallbacks(turnDragPage);
        dragPageDirection = direction;
        if (direction != 0) postDelayed(turnDragPage, EDGE_PAGE_DELAY_MS);
    }

    private void turnDragPage() {
        if (!moving || gesture == null || !(getParent() instanceof Pager pager)) return;
        moveToDragPage(pager, dragPageDirection);
    }

    private void swipePageWithSecondFinger(MotionEvent event) {
        if (secondFingerPaged || !(getParent() instanceof Pager pager) || pager.isSettlingPage()) return;
        int index = event.findPointerIndex(pagePointer);
        if (index < 0) return;
        float x = event.getRawX(index), y = event.getRawY(index);
        float dx = x - pageFingerX;
        if (Math.abs(dx) < Math.max(dp(44), touchSlop * 2)
                || Math.abs(dx) <= Math.abs(y - pageFingerY)) return;
        secondFingerPaged = true;
        moveToDragPage(pager, dx < 0 ? 1 : -1);
    }

    private void moveToDragPage(Pager pager, int direction) {
        int next = pager.currentPage() + direction;
        if (direction == 0 || next < 0 || next >= pageCount || pager.isSettlingPage()) return;
        clearDropHover();
        dropCell = null;
        setPreview(null);
        removeCallbacks(settleDragMagnet);
        pager.showPage(next, true);
    }

    private void onDragPageScroll(int delta, boolean atDestination) {
        if (!moving || gesture == null) return;
        dragDx += delta;
        if (atDestination) moveDragTile(gesture);
        else placeDraggedTile(gesture, null);
    }

    private void finishResize() {
        if (settling) cancelGesture();
    }

    private void cancelGesture() {
        if (gesture == null) return;
        TileView view = gesture;
        removeCallbacks(finishResize);
        removeCallbacks(turnDragPage);
        dragPageDirection = 0;
        pagePointer = -1;
        removeCallbacks(previewOccupiedDrop);
        removeCallbacks(settleDragMagnet);
        if (settling) changeSize(view, snap);
        if (spring != null) {
            spring.close();
            spring = null;
        }
        view.grip.setDragging(false);
        if (resizing) view.finishResizeVisual();
        // Back to full size after the stock press (0.92) or the lift (1.1).
        if (!resizing) view.animateDragScale(1f);
        if (moving) {
            view.removeHandle.animate().alpha(1).setDuration(160).start();
        }
        view.setTranslationZ(0);
        gesture = null;
        pointer = -1;
        moving = resizing = resizeMoved = removing = settling = false;
        view.updateTileName();
        previewLayout = null;
        resizeTargetLayout = null;
        resizeChoices.clear();
        hoverCell = null;
        clearFolderHover();
        dropCell = null;
        animateLayout = true;
        lockGesture(false);
        view.invalidate();
        invalidate();
        requestLayout();
    }

    private List<TileLayout.Cell> resizePlacement(TileView view, TileLayout.Span size) {
        if (lastFullWidthResize != null && lastFullWidthResize.tile() == view
                && lastFullWidthResize.previousSize().equals(size) && lastFullWidthResize.after().equals(occupied)) {
            return lastFullWidthResize.before();
        }
        return layout.afterResize(occupied, view.cell, size, manuallyPlaced);
    }

    private boolean changeSize(TileView view, TileLayout.Span size) {
        previewLayout = null;
        TileLayout.Span previousSize = view.cell.span();
        if (size.equals(previousSize) || !fits(view, size)) return false;
        List<TileLayout.Cell> resized = resizePlacement(view, size);
        if (resized == null) return false;
        lastFullWidthResize = size.columns() == TileLayout.COLUMNS && previousSize.columns() == TileLayout.COLUMNS
                ? new FullWidthResize(view, previousSize, List.copyOf(occupied), resized) : null;
        for (int i = 0; i < views.size(); i++) views.get(i).cell = resized.get(i);
        if (view.source instanceof NativePluginTile) preferences.setPluginSize(view.source.id(), size);
        saveLayout();
        animateLayout = true;
        requestLayout();
        return true;
    }

    private void cycleSize(TileView view) {
        List<TileLayout.Span> sizes = view.source.resizeSizes();
        for (int i = 1; i < sizes.size(); i++) {
            TileLayout.Span next = sizes.get((sizes.indexOf(view.cell.span()) + i) % sizes.size());
            if (next.equals(view.source.allowedSize(next)) && changeSize(view, next)) return;
        }
    }

    void mirrorVerticalRows(List<PanelAnimation.RowPose> nativeRows, float cascade) {
        PanelAnimation.RowPose firstPose = PanelAnimation.RowPose.REST;
        for (PanelAnimation.RowPose candidate : nativeRows) {
            if (candidate != null) {
                firstPose = candidate;
                break;
            }
        }
        PanelAnimation.RowPose pose = firstPose;
        float previousBottom = Float.NEGATIVE_INFINITY;
        for (int first = 0; first < contentRows; ) {
            int pageRow = first % layout.rowsPerPage;
            if (pageRow == 0) {
                previousBottom = Float.NEGATIVE_INFINITY;
                pose = firstPose;
            }
            int end = first + 1;
            while (end < contentRows && joinedRows[end - 1]) end++;
            if (!nativeRows.isEmpty()) {
                PanelAnimation.RowPose candidate = nativeRows.get(Math.min(pageRow, nativeRows.size() - 1));
                if (candidate != null) pose = candidate;
            }
            PanelAnimation.RowPose rowPose = pose.withCascade(firstPose, cascade);
            float bandTop = getPaddingTop() + rowTop(first);
            float pivot = clampedProgress(rowPose.pivot()) * unit;
            float proposedTop = bandTop + rowPose.offset() + pivot * (1 - rowPose.scale());
            // A tile spanning two rows makes both rows share a single native motion target.
            float clearance = Math.max(0, previousBottom - proposedTop);
            int labelOverhang = 0;
            for (TileView view : views) {
                if (view.cell.row() >= first && view.cell.row() < end) {
                    view.mirrorVerticalPose(rowPose, bandTop + pivot - view.getTop(), clearance);
                    if (view.cell.row() == end - 1 && view.tileNameHost.getVisibility() == VISIBLE) {
                        labelOverhang = compactLabelExtension();
                    }
                }
            }
            previousBottom = proposedTop + clearance + (rowTop(end - 1) + unit - rowTop(first) + labelOverhang) * rowPose.scale();
            first = end;
        }
    }

    void settleVerticalRows() {
        for (TileView view : views) {
            view.mirrorVerticalPose(PanelAnimation.RowPose.REST, view.getHeight() / 2f, 0);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!editing) return;
        Rect clip = canvas.getClipBounds();
        int padding = Math.round(Math.abs(pageLag));
        int firstPage = nativeSwipePage >= 0 ? nativeSwipePage : Math.max(0, (clip.left - padding) / pageStep);
        int lastPage = nativeSwipePage >= 0 ? nativeSwipePage
                : Math.min(pageCount - 1, Math.max(0, clip.right + padding - 1) / pageStep);
        List<TileLayout.Cell> placements = previewLayout == null ? occupied : previewLayout;
        for (int page = firstPage; page <= lastPage; page++) {
            int rowStart = page * layout.rowsPerPage;
            for (int row = rowStart; row < rowStart + layout.rowsPerPage; row++) {
                for (int col = 0; col < layout.columns; col++) {
                    TileLayout.Cell cell = new TileLayout.Cell(new TileLayout.Position(col, row), TileLayout.Span.SMALL);
                    if (layout.isFree(cell, placements, null)) drawCell(canvas, cell, 0x32dee7ef);
                }
            }
        }
        if (dropCell != null) drawCell(canvas, dropCell, 0xc3b7ddfa);
    }

    private void drawCell(Canvas canvas, TileLayout.Cell cell, int color) {
        float x = cellLeft(cell) + lagForRow(cell);
        float y = cellTop(cell);
        float inset = dp(2);
        emptyCell.setColor(color);
        canvas.drawRoundRect(x + inset, y + inset, x + spanPixels(cell.span().columns()) - inset,
                y + spanPixels(cell.span().rows()) - inset, dp(18), dp(18), emptyCell);
    }

    private String localized(String english, String russian) {
        return getResources().getConfiguration().getLocales().get(0).getLanguage().equals("ru")
                ? russian : english;
    }

    static final class Pager extends FrameLayout {
        private final int slop, maxVelocity;
        private final int pageTravel, flingTravel, flingVelocity;
        private VelocityTracker velocityTracker;
        private final Paint dots = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable followPage = this::followPage;
        private final Runnable fadeIndicator = this::fadeIndicator;
        private float downX, downY;
        private long downTime = -1;
        private boolean paging, catalogOpen, shadeSwipe, editorGestureLocked, nativeGesture;

        /** An extra rail panel's own pager: sideways slides page even when they start on a stock tile. */
        private boolean pagesOverTiles;
        /** This rail panel's slide was kept from the parents (requestDisallowInterceptTouchEvent) in this gesture. */
        private boolean slideClaimed;
        /** The cancel sent to the tiles when a slide starts: not this pager's own end of the slide. */
        private boolean cancellingChildren;

        void setPagesOverTiles(boolean pages) { pagesOverTiles = pages; }
        private int viewportHeight;
        private boolean draggableControl, controlGestureLocked;
        // A horizontal slide that starts on the ringer selector belongs to the selector alone: it must
        // neither page the grid nor reach the stock panel pager or the shade.
        private boolean ringerSliding;
        private NativeTile ringerSource;
        private View ringerAnchor;
        private int page, startScroll, laidOutPageStep;
        private ValueAnimator settle;
        private ValueAnimator indicatorFade;
        private float indicatorAlpha, delayedScroll;
        private long previousPageFrame;

        Pager(Context context) {
            super(context);
            setLayoutDirection(LAYOUT_DIRECTION_LTR);
            setClipChildren(false);
            setClipToPadding(false);
            setClickable(true);
            ViewConfiguration touch = ViewConfiguration.get(context);
            slop = touch.getScaledTouchSlop();
            maxVelocity = touch.getScaledMaximumFlingVelocity();
            pageTravel = pagingDimension("qs_noti_scrolltonext_min_displacement", 90);
            flingTravel = pagingDimension("qs_noti_min_fling_displacement", 30);
            flingVelocity = pagingDimension("qs_noti_min_fling_velocity", 250);
        }

        private TileGrid grid() { return (TileGrid) getChildAt(0); }

        /** Height of {@code rows} grid rows, for panels laid out on the grid's metrics. */
        int rowsHeight(int rows) { return getChildCount() == 0 ? 0 : grid().spanPixels(rows); }

        private int pagingDimension(String name, int defaultDp) {
            var resources = getResources();
            int id = resources.getIdentifier(name, "dimen", "com.android.systemui");
            return id == 0 ? Math.round(defaultDp * resources.getDisplayMetrics().density)
                    : resources.getDimensionPixelSize(id);
        }

        private boolean usesLandscapePaging() {
            return grid().layout.columns > TileLayout.COLUMNS;
        }

        private void clearPagingVelocity() {
            if (velocityTracker == null) return;
            velocityTracker.recycle();
            velocityTracker = null;
        }

        private View stockSettingsButton;
        private final Rect stockSettingsBounds = new Rect();

        void setStockSettingsButton(View view) {
            stockSettingsButton = view;
        }

        private static float maximumPageLag(int width) { return width * .16f; }

        private int panelWidth() {
            return getParent() instanceof View panel ? panel.getWidth() : getMeasuredWidth();
        }

        static int indicatorSpace(View view) {
            return Math.round(18 * view.getResources().getDisplayMetrics().density);
        }

        int currentPage() { return page; }

        int pageCount() { return getChildCount() == 0 ? 1 : grid().pageCount; }

        /** Scroll position in pages (1.5 = halfway between the second and third page). */
        float pageProgress() {
            int step = getChildCount() == 0 ? 0 : grid().pageStep;
            return step <= 0 ? page : getScrollX() / (float) step;
        }

        private Runnable pageScrollListener;
        private boolean railShown;

        /** Called whenever the pages scroll, for the page rail. */
        void setPageScrollListener(Runnable listener) { pageScrollListener = listener; }

        /** While the page rail is shown it replaces the dots under the grid. */
        void setRailShown(boolean shown) {
            if (railShown == shown) return;
            railShown = shown;
            invalidate();
        }

        @Override protected void onScrollChanged(int left, int top, int oldLeft, int oldTop) {
            super.onScrollChanged(left, top, oldLeft, oldTop);
            for (int i = 1; i < getChildCount(); i++) getChildAt(i).setTranslationX(left);
            if (pageScrollListener != null) pageScrollListener.run();
        }

        // ---- Page rail panels -------------------------------------------------------------------------
        // With the rail on, the panels are the main grid page, the media panel (when there is one) and the
        // extra grid pages. While the finger is on the rail the panel shrinks in the centre;
        // moving to another mark swaps the small panel for that one with a short vertical cross-fade (no
        // neighbours shown). The panel is drawn live from the real views each frame, so media progress keeps
        // moving. When the finger lifts, the chosen panel springs back to full size. Horizontal page swipes
        // are off in this mode: the rail replaces them.
        // About 74% of the screen's width, like the stock reference (was 63%, which 리노 found too small).
        private static final float STACK_SCALE = .74f;
        private int fromPanel, toPanel, swapDirection = 1;
        private float swap = 1;
        private ValueAnimator swapAnimator;
        private View mediaPage, showingView;
        /** Told whenever the panel on screen changes. */
        Runnable panelChanged;
        /** Told as soon as the rail heads for a panel (before it shows), with that panel's view or null for a grid page. */
        java.util.function.Consumer<View> panelTargeted;
        private final List<View> panelViews = new ArrayList<>();
        private boolean stackMode, stackDrawing;
        private float stackScale = 1, stackPosition;
        private int pendingPanel = -1;
        private ValueAnimator stackScaleAnimator;

        void setStackMode(boolean on) {
            if (stackMode == on) return;
            stackMode = on;
            if (!on) {
                cancelStack();
                showingView = null;
            }
            updatePanelTouch();
            invalidate();
        }

        void setMediaPage(View page) {
            if (mediaPage == page) return;
            if (mediaPage != null) removeView(mediaPage);
            mediaPage = page;
            if (page != null) {
                addView(page, new FrameLayout.LayoutParams(-1, -1));
                page.setTranslationX(getScrollX());
            }
            if (showingView != null && showingView != page && showingView == mediaPage) showingView = null;
            requestLayout();
            invalidate();
        }

        boolean hasMediaPanel() { return mediaPage != null; }

        private int mediaWidth, mediaRight;

        /** Landscape: the media player is {@code width} wide, {@code right} from the panel's right edge (0 width = whole panel). */
        void setMediaWidth(int width, int right) {
            int newWidth = Math.max(0, width);
            int newRight = newWidth > 0 ? Math.max(0, right) : 0;
            if (newWidth == mediaWidth && newRight == mediaRight) return;
            mediaWidth = newWidth;
            mediaRight = newRight;
            if (mediaPage != null) requestLayout();
        }

        /** Adds an independent extra panel after the others. */
        void addPanelView(View panel) {
            panelViews.add(panel);
            addView(panel, new FrameLayout.LayoutParams(-1, -1));
            panel.setTranslationX(getScrollX());
            requestLayout();
            invalidate();
        }

        void removePanelView(View panel) {
            if (!panelViews.remove(panel)) return;
            if (showingView == panel) {
                showingView = null;
                showPage(0, false);
            }
            removeView(panel);
            requestLayout();
            invalidate();
        }

        int panelCount() { return pageCount() + (mediaPage != null ? 1 : 0) + panelViews.size(); }

        /** Lets only the panel on screen take touches; the main grid gets them when no panel view is shown. */
        private void updatePanelTouch() {
            if (panelChanged != null) panelChanged.run();
            for (int i = 1; i < getChildCount(); i++) {
                View child = getChildAt(i);
                boolean on = stackMode && child == showingView;
                if (child instanceof RailPanel panel) panel.setTouchable(on);
                else if (child instanceof RailMediaPanel media) media.setTouchable(on);
            }
        }

        @Override public void onViewAdded(View child) {
            super.onViewAdded(child);
            updatePanelTouch();
        }

        /**
         * Panels in rail order: grid page 1, the media panel, the main grid's other pages, then the extra
         * panels. Returns the grid page of a panel, or -1 for a panel that is a view of its own.
         */
        int pageOfPanel(int panel) {
            if (panel <= 0) return 0;
            int rest = panel - 1;
            if (mediaPage != null) {
                if (rest == 0) return -1;
                rest--;
            }
            return rest < pageCount() - 1 ? rest + 1 : -1;
        }

        /** The view of a panel that is not a grid page, or null. */
        View viewOfPanel(int panel) {
            if (panel <= 0) return null;
            int rest = panel - 1;
            if (mediaPage != null) {
                if (rest == 0) return mediaPage;
                rest--;
            }
            rest -= pageCount() - 1;
            return rest >= 0 && rest < panelViews.size() ? panelViews.get(rest) : null;
        }

        int panelOfPage(int gridPage) {
            return mediaPage == null || gridPage == 0 ? gridPage : gridPage + 1;
        }

        int panelOfView(View view) {
            if (view == mediaPage) return 1;
            int index = panelViews.indexOf(view);
            return index < 0 ? -1 : (mediaPage != null ? 1 : 0) + pageCount() + index;
        }

        PageRail.Kind panelKind(int panel) {
            if (panel == 0 || pageOfPanel(panel) > 0) return PageRail.Kind.MAIN;
            return viewOfPanel(panel) == mediaPage && mediaPage != null ? PageRail.Kind.MEDIA : PageRail.Kind.PANEL;
        }

        /** True while a rail panel view (media or extra panel) is on screen instead of the main grid. */
        boolean showsPanelView() { return stackMode && showingView != null; }

        /**
         * The panel the rail is heading to while a swap runs or a release is pending, else the one on screen. Plug-in
         * cards are sized for this panel: sized for the panel still on screen, the main card took My Devices back
         * right after the rail panel had taken it (log 15:20, two moves 15 ms apart), and showed it squared.
         */
        int targetPanel() {
            if (pendingPanel >= 0) return pendingPanel;
            if (swapAnimator != null && swapAnimator.isRunning()) return toPanel;
            return currentPanel();
        }

        boolean switchingPanels() {
            return stackMode && (pendingPanel >= 0 || swapAnimator != null && swapAnimator.isRunning());
        }

        int currentPanel() { return showingView != null ? panelOfView(showingView) : panelOfPage(page); }

        /** Position in panels, for the rail's marks. */
        float panelProgress() {
            return stackActive() ? stackPosition : currentPanel();
        }

        private boolean stackActive() {
            return stackScale < 1 || stackScaleAnimator != null && stackScaleAnimator.isRunning();
        }

        /** The finger touched the rail: shrink the stack around the current panel. */
        void beginStack() {
            if (!stackMode || panelCount() == 0) return;
            pendingPanel = -1;
            if (!stackActive()) {
                if (swapAnimator != null) swapAnimator.cancel();
                fromPanel = toPanel = currentPanel();
                stackPosition = toPanel;
                swap = 1;
            }
            animateStackScale(STACK_SCALE, 260, new android.view.animation.PathInterpolator(.2f, 0, 0, 1));
        }

        /** The finger is over {@code panel}'s mark: swap the small panel for it. */
        void scrubToPanel(int panel) {
            if (!stackMode) return;
            panel = Math.max(0, Math.min(panelCount() - 1, panel));
            if (panel == toPanel) return;
            fromPanel = swap < .5f ? fromPanel : toPanel;
            toPanel = panel;
            swapDirection = toPanel >= fromPanel ? 1 : -1;
            stackPosition = panel;
            // Plug-in cards (My Devices) take their size from the panel on screen: let the coming panel size them
            // now, or its card showed at the other panel's size and grew once it had arrived (리노, 12-09).
            if (panelTargeted != null) panelTargeted.accept(viewOfPanel(panel));
            if (swapAnimator != null) swapAnimator.cancel();
            swapAnimator = ValueAnimator.ofFloat(0, 1);
            swapAnimator.setDuration(230);
            swapAnimator.setInterpolator(new android.view.animation.PathInterpolator(.3f, 0, .1f, 1));
            swapAnimator.addUpdateListener(frame -> {
                swap = (float) frame.getAnimatedValue();
                invalidate();
            });
            swap = 0;
            swapAnimator.start();
        }

        /** The finger lifted: bring {@code panel} to the centre and grow it back into place. */
        void endStack(int panel) {
            if (!stackMode) return;
            panel = Math.max(0, Math.min(panelCount() - 1, panel));
            scrubToPanel(panel);
            pendingPanel = panel;
            animateStackScale(1, 420, new android.view.animation.OvershootInterpolator(.9f));
        }

        private int panelAfterLayout = -1;
        private View panelViewAfterLayout;
        // The panel view that showViewAfterLayout() is about to show again. Until it is shown it is drawn in place
        // of the main grid: turning the phone reset the pager to the main grid's first page and showed the kept
        // panel only a frame or two later, so the main panel's tiles flashed in between (리노, 12-21 video).
        private View restoringView;

        /**
         * Shows the panel of {@code view} once the next layout is done. Its index is looked up only then: the
         * main grid's page count (which comes before the extra panels) can change meanwhile, as when the stock
         * catalog closes in edit mode, and an index taken earlier would show the panel next to it.
         */
        void showViewAfterLayout(View view) {
            panelViewAfterLayout = view;
            restoringView = view;
            invalidate();
            requestLayout();
        }

        /** Shows {@code panel} once the next layout has made it (a panel that was just added). */
        void showPanelAfterLayout(int panel) {
            panelAfterLayout = panel;
            requestLayout();
        }

        /** Shows {@code panel} at once (after adding or removing a panel). */
        void showPanel(int panel) {
            if (panelCount() == 0) return;
            panel = Math.max(0, Math.min(panelCount() - 1, panel));
            if (stackActive()) {
                endStack(panel);
                return;
            }
            commitPanel(panel);
        }

        private void commitPanel(int panel) {
            if (mediaPage instanceof RailMediaPanel media && media.usesStockCard()) { media.setTransitionAlpha(1f); media.setLayered(false); }
            View view = viewOfPanel(panel);
            showingView = view;
            updatePanelTouch();
            if (view == null) showPage(pageOfPanel(panel), false);
            stackPosition = panel;
            invalidate();
        }

        private void animateStackScale(float target, long duration, android.animation.TimeInterpolator curve) {
            if (stackScaleAnimator != null) stackScaleAnimator.cancel();
            if (stackScale == target) {
                finishStackIfDone();
                return;
            }
            stackScaleAnimator = ValueAnimator.ofFloat(stackScale, target);
            stackScaleAnimator.setDuration(duration);
            stackScaleAnimator.setInterpolator(curve);
            stackScaleAnimator.addUpdateListener(frame -> {
                // The release overshoots a little past full size, like a spring, before it settles.
                stackScale = (float) frame.getAnimatedValue();
                if (frame.getAnimatedFraction() >= 1) stackScale = target;
                invalidate();
                if (frame.getAnimatedFraction() >= 1) finishStackIfDone();
            });
            stackScaleAnimator.start();
        }

        private void finishStackIfDone() {
            if (stackScale < 1 || pendingPanel < 0) return;
            int panel = pendingPanel;
            pendingPanel = -1;
            if (swapAnimator != null) swapAnimator.end();
            commitPanel(panel);
        }

        private void cancelStack() {
            if (stackScaleAnimator != null) stackScaleAnimator.cancel();
            if (swapAnimator != null) swapAnimator.cancel();
            swap = 1;
            stackScale = 1;
            pendingPanel = -1;
            if (mediaPage instanceof RailMediaPanel media && media.usesStockCard()) { media.setTransitionAlpha(1f); media.setLayered(false); }
        }

        @Override protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
            if (!stackDrawing) {
                View shown = showingView == null && restoringView != null && restoringView.getParent() == this
                        ? restoringView : showingView;
                if (child == getChildAt(0)) {
                    if (stackMode && shown != null) return false;
                } else if (!stackMode || child != shown) {
                    return false;
                }
            }
            return super.drawChild(canvas, child, drawingTime);
        }

        private void drawStack(Canvas canvas, long drawingTime) {
            int width = getWidth(), viewport = viewportHeight();
            float density = getResources().getDisplayMetrics().density;
            float shrink = Math.max(0, Math.min(1, (1 - stackScale) / (1 - STACK_SCALE)));
            float shiftX = 0;
            float centerX = getScrollX() + width / 2f, centerY = viewport * .5f;
            // Small panels sit in the middle of the screen, across and down.
            getLocationOnScreen(screenOffset);
            android.util.DisplayMetrics display = getResources().getDisplayMetrics();
            screenCenterX = getScrollX() + display.widthPixels / 2f - screenOffset[0];
            screenCenterY = display.heightPixels / 2f - screenOffset[1];
            float travel = 36 * density;
            stackDrawing = true;
            // Only the tile area shows while panels shrink and swap: nothing spills over the header above it.
            int clip = canvas.save();
            // During the stock notification / control centre slide the tiles move sideways past the panel edge, as
            // on the main grid (dispatchDraw): keep them whole instead of cutting them at the panel's side.
            int spill = shadeSwipe ? getRootView().getWidth() : 0;
            canvas.clipRect(getScrollX() - spill, 0, getScrollX() + width + spill, getHeight());
            try {
                if (swap < 1) {
                    drawPanel(canvas, drawingTime, fromPanel, shiftX, -swapDirection * travel * swap,
                            1 - swap, centerX, centerY, width, viewport);
                }
                drawPanel(canvas, drawingTime, toPanel, shiftX, swapDirection * travel * (1 - swap),
                        swap, centerX, centerY, width, viewport);
            } finally {
                canvas.restoreToCount(clip);
                stackDrawing = false;
            }
            // Live content: the views keep updating (media progress and so on) while the panel is small.
            postInvalidateOnAnimation();
        }

        private final RectF contentBox = new RectF();
        private final int[] screenOffset = new int[2];
        private float screenCenterX, screenCenterY;

        /** Bounds of a panel's tiles in panel coordinates (0 at the panel's left edge). */
        private boolean contentBounds(View view, int gridPage, RectF out) {
            if (view instanceof RailPanel railPanel) return railPanel.contentBounds(out);
            if (view instanceof RailMediaPanel media) return media.contentBounds(out);
            if (view != null) return false;
            if (!grid().fullPageBounds(gridPage, out)) return false;
            out.offset(-grid().pageOffset(gridPage), 0);
            return true;
        }

        private void drawPanel(Canvas canvas, long drawingTime, int panel, float dx, float dy, float alpha,
                               float centerX, float centerY, int width, int viewport) {
            if (alpha <= 0 || panel < 0 || panel >= panelCount()) return;
            View view = viewOfPanel(panel);
            int gridPage = pageOfPanel(panel);
            if (view == null && gridPage < 0) return;
            float margin = 24 * getResources().getDisplayMetrics().density;
            // The small panel is centred sideways on its tiles and its top edge sits on the same line for every
            // panel (the top of the tile area); it grows back to its real place as it returns to full size.
            float shrink = Math.max(0, Math.min(1, (1 - stackScale) / (1 - STACK_SCALE)));
            if (shrink > 0 && contentBounds(view, gridPage, contentBox)) {
                // Centre the scaled tiles on the screen's centre.
                float scaledX = centerX + (getScrollX() + contentBox.centerX() - centerX) * stackScale;
                float scaledY = centerY + (contentBox.centerY() - centerY) * stackScale;
                dx += (screenCenterX - scaledX) * shrink;
                dy += (screenCenterY - scaledY) * shrink;
            }
            int save = canvas.save();
            canvas.translate(dx, dy);
            canvas.scale(stackScale, stackScale, centerX, centerY);
            canvas.clipRect(getScrollX() - margin, -margin, getScrollX() + width + margin, viewport + margin);
            boolean stockCard = view instanceof RailMediaPanel media && media.usesStockCard();
            if (stockCard && shrink <= 0 && alpha >= 1) {
                // At rest the stock card's glass samples what is behind it, as on the stock player.
                view.setTransitionAlpha(1f);
                ((RailMediaPanel) view).setLayered(false);
            } else if (stockCard) {
                // While the panels shrink and cross-fade, that glass sampled the window behind the shade and the
                // home screen showed through the panels. Draw the card into its own layer then, as the drawn
                // player was, so nothing behind the shade comes through. The artwork's blur band comes out as a
                // dark strip while the card is moved like this (only with artwork, video 12-09): hidden meanwhile.
                view.setTransitionAlpha(1f);
                ((RailMediaPanel) view).setLayered(true);
                canvas.saveLayerAlpha(getScrollX() - margin, -margin, getScrollX() + width + margin,
                        viewport + margin, Math.round(255 * alpha));
            } else if (alpha < 1) {
                canvas.saveLayerAlpha(getScrollX() - margin, -margin, getScrollX() + width + margin,
                        viewport + margin, Math.round(255 * alpha));
            }
            if (view != null) {
                drawChild(canvas, view, drawingTime);
            } else {
                canvas.translate(getScrollX() - grid().pageOffset(gridPage), 0);
                drawChild(canvas, grid(), drawingTime);
            }
            canvas.restoreToCount(save);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
            grid().measure(MeasureSpec.makeMeasureSpec(getMeasuredWidth(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(getMeasuredHeight(), MeasureSpec.EXACTLY));
            for (int i = 1; i < getChildCount(); i++) {
                View child = getChildAt(i);
                int childWidth = child == mediaPage && mediaWidth > 0
                        ? Math.min(mediaWidth, getMeasuredWidth()) : getMeasuredWidth();
                child.measure(MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(viewportHeight(), MeasureSpec.EXACTLY));
            }
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            TileGrid grid = grid();
            grid.layout(0, 0, grid.getMeasuredWidth(), grid.getMeasuredHeight());
            for (int i = 1; i < getChildCount(); i++) {
                View panel = getChildAt(i);
                // Landscape media page: as wide as asked, centred like the other rail panels.
                int panelLeft = panel == mediaPage && mediaWidth > 0
                        ? Math.max(0, (getMeasuredWidth() - panel.getMeasuredWidth()) / 2) : 0;
                panel.layout(panelLeft, 0, panelLeft + panel.getMeasuredWidth(), panel.getMeasuredHeight());
                panel.setTranslationX(getScrollX());
            }
            if (panelAfterLayout >= 0) {
                int panel = panelAfterLayout;
                panelAfterLayout = -1;
                post(() -> showPanel(panel));
            }
            if (panelViewAfterLayout != null) {
                View view = panelViewAfterLayout;
                panelViewAfterLayout = null;
                post(() -> {
                    if (restoringView == view) restoringView = null;
                    invalidate();
                    int panel = panelOfView(view);
                    RailPanel.trace("Rail: show panel view again at " + panel + " (pages " + pageCount()
                            + ", showing " + currentPanel() + ")");
                    if (panel >= 0) showPanel(panel);
                });
            }
            if (laidOutPageStep != grid.pageStep || page >= grid.pageCount) {
                laidOutPageStep = grid.pageStep;
                showPage(Math.min(page, grid.pageCount - 1), false);
            }
            else grid.updatePageAccessibility(page);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN && event.getY() >= viewportHeight()) {
                return false;
            }
            if (catalogOpen) return false;
            if (stackMode && stackActive()) return false;
            if (stackMode && showingView != null) {
                // Seekbars and tiles in the panel may lock the gesture against the shade and the panel pager.
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    draggableControl = true;
                    controlGestureLocked = false;
                }
                MotionEvent local = MotionEvent.obtain(event);
                local.offsetLocation(getScrollX() - showingView.getLeft() - showingView.getTranslationX(),
                        -showingView.getTop());
                boolean handled = showingView.dispatchTouchEvent(local);
                local.recycle();
                return handled;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                TileGrid grid = grid();
                clearPagingVelocity();
                if (usesLandscapePaging() && stockSettingsButton != null
                        && stockSettingsButton.getGlobalVisibleRect(stockSettingsBounds)
                        && stockSettingsBounds.contains((int) event.getRawX(), (int) event.getRawY())) {
                    return false;
                }
                if (settle != null && settle.isRunning()) showPage(page, false);
                downX = event.getRawX();
                downY = event.getRawY();
                downTime = event.getDownTime();
                slideClaimed = false;
                startScroll = getScrollX();
                paging = false;
                nativeGesture = false;
                editorGestureLocked = false;
                controlGestureLocked = false;
                TileView tile = grid().at(event.getX() + getScrollX(), event.getY());
                draggableControl = !grid.editing && tile != null
                        && !grid.keyguardBlocks(tile.source)
                        && (tile.source instanceof NativeWidgets.Slider || tile.source instanceof NativeWidgets.SliderCard
                        || tile.source instanceof NativeWidgets.Media && tile.cell.span().rows() > 1);
                endRingerSlide();
                if (!grid.editing && tile != null && tile.nativeView != null
                        && !grid.keyguardBlocks(tile.source)
                        && tile.source instanceof NativeTile ringer && ringer.isThreeStageView(tile.nativeView)) {
                    ringerSource = ringer;
                    ringerAnchor = tile.nativeView;
                }
                resetPageLag();
                if (usesLandscapePaging() && grid.pageCount > 1) velocityTracker = VelocityTracker.obtain();
            }
            if (velocityTracker != null) {
                // The pager can move under the pointer during a native shade transition.
                MotionEvent raw = MotionEvent.obtain(event);
                raw.offsetLocation(event.getRawX() - event.getX(), event.getRawY() - event.getY());
                velocityTracker.addMovement(raw);
                raw.recycle();
            }
            if (pagesOverTiles && !slideClaimed && !editorGestureLocked && ringerSource == null
                    && (paging || startsPageSlide(event)) && getParent() != null) {
                // On a tile the stock tile itself keeps the parents off the slide; on an empty spot nothing does,
                // and a parent took the slide. Keep the parents off it here.
                slideClaimed = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                RailPanel.trace("Rail: extra panel claims the sideways slide on page " + page);
            }
            if (pagesOverTiles && !paging && !editorGestureLocked && !controlGestureLocked && ringerSource == null
                    && event.getActionMasked() == MotionEvent.ACTION_MOVE && wantsPageSwipe(event)) {
                if (!slideClaimed && getParent() != null) {
                    slideClaimed = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                // A stock tile under the finger asks its parents not to intercept, so onInterceptTouchEvent never
                // sees the slide outside edit mode. Take the sideways slide here: the tile gets a cancel, and the
                // rest of the gesture comes to onTouchEvent.
                paging = true;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                // With no tile under the finger (an empty spot) the cancel comes back to this pager's own
                // onTouchEvent, which ended the slide at once: every move snapped back to the page it started on.
                cancellingChildren = true;
                try {
                    super.dispatchTouchEvent(cancel);
                } finally {
                    cancellingChildren = false;
                }
                cancel.recycle();
                movePage(event);
                return true;
            }
            boolean handled = super.dispatchTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                clearPagingVelocity();
                endRingerSlide();
                downTime = -1;
                editorGestureLocked = false;
                controlGestureLocked = false;
            }
            return handled;
        }

        @Override public void requestDisallowInterceptTouchEvent(boolean disallow) {
            // Regular tile descendants can request a lock before the swipe axis is known.
            if (editorGestureLocked || paging || ringerSliding || disallow && !draggableControl) return;
            controlGestureLocked = disallow;
            super.requestDisallowInterceptTouchEvent(disallow);
        }

        private void setEditorGestureLocked(boolean lock) {
            editorGestureLocked = lock;
            if (!paging && getParent() != null) getParent().requestDisallowInterceptTouchEvent(lock);
        }

        /**
         * A sideways slide that can turn this panel's page has begun (not yet past the slop). On an empty spot no
         * stock tile keeps the parents off it, and the stock shade pager takes sideways slides at its own, shorter
         * slop: a rail panel claims the slide from the start, either way.
         */
        boolean startsPageSlide(MotionEvent event) {
            if (catalogOpen || downTime != event.getDownTime() || nativeGesture) return false;
            if (paging) return true;
            if (event.getActionMasked() != MotionEvent.ACTION_MOVE || event.getPointerCount() != 1) return false;
            float x = event.getRawX() - downX, y = event.getRawY() - downY;
            if (Math.abs(x) < slop / 3f || Math.abs(x) < Math.abs(y)) return false;
            return x < 0 ? page + 1 < grid().pageCount : page > 0;
        }

        boolean wantsPageSwipe(MotionEvent event) {
            if (catalogOpen || downTime != event.getDownTime()) return false;
            int action = event.getActionMasked();
            if (ringerSource != null) {
                if (ringerSliding) return true;
                if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1 && !paging) {
                    float slideX = event.getRawX() - downX, slideY = event.getRawY() - downY;
                    if (Math.abs(slideX) > slop && Math.abs(slideX) > Math.abs(slideY)) {
                        startRingerSlide();
                        return true;
                    }
                }
            }
            if (editorGestureLocked && (action == MotionEvent.ACTION_POINTER_DOWN
                    || action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_MOVE)) return true;
            if (action != MotionEvent.ACTION_MOVE || event.getPointerCount() != 1) return false;
            if (paging || controlGestureLocked) return true;
            if (nativeGesture) return false;
            float x = event.getRawX() - downX;
            float y = event.getRawY() - downY;
            float startSlop = usesLandscapePaging() ? slop * 1.6f : slop;
            if (Math.max(Math.abs(x), Math.abs(y)) <= startSlop) return false;
            // With the rail, the main panel still pages sideways through its own pages.
            if ((!stackMode || showingView == null) && Math.abs(x) > Math.abs(y)
                    && (x < 0 ? page + 1 < grid().pageCount : page > 0)) return true;
            nativeGesture = true;
            return false;
        }

        private void startRingerSlide() {
            ringerSliding = true;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            if (ringerSource != null) ringerSource.beginSliding(ringerAnchor);
        }

        private void endRingerSlide() {
            if (ringerSource != null) ringerSource.endSliding(ringerAnchor);
            ringerSource = null;
            ringerAnchor = null;
            ringerSliding = false;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (ringerSource != null) {
                // Lets wantsPageSwipe() notice the slide, but the pager itself never takes it over.
                wantsPageSwipe(event);
                return false;
            }
            if (editorGestureLocked || controlGestureLocked || !wantsPageSwipe(event)) return false;
            paging = true;
            movePage(event);
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (cancellingChildren) return true;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE -> {
                    if (!paging && !editorGestureLocked && !controlGestureLocked && ringerSource == null
                            && wantsPageSwipe(event)) {
                        paging = true;
                    }
                    if (paging) movePage(event);
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (paging) {
                        float travel = downX - event.getRawX();
                        int next = event.getActionMasked() == MotionEvent.ACTION_UP
                                && shouldTurnPage(travel, event.getPointerId(0))
                                ? page + (travel > 0 ? 1 : -1) : page;
                        paging = false;
                        showPage(Math.max(0, Math.min(grid().pageCount - 1, next)), true);
                    }
                }
            }
            return true;
        }

        private boolean shouldTurnPage(float travel, int pointerId) {
            float distance = Math.abs(travel);
            if (!usesLandscapePaging()) return distance > Math.max(slop * 2, getWidth() * .18f);
            float forwardVelocity = 0;
            if (velocityTracker != null) {
                velocityTracker.computeCurrentVelocity(1000, maxVelocity);
                forwardVelocity = -velocityTracker.getXVelocity(pointerId) * Math.signum(travel);
            }
            return forwardVelocity >= 0 && (distance >= pageTravel
                    || distance >= flingTravel && forwardVelocity >= flingVelocity);
        }

        private void movePage(MotionEvent event) {
            int x = startScroll + Math.round(downX - event.getRawX());
            trackPageScroll(Math.max(0, Math.min(grid().pageOffset(grid().pageCount - 1), x)));
            revealIndicator();
        }

        boolean showPage(int next, boolean animate) {
            if (next < 0 || next >= grid().pageCount) return false;
            if (settle != null) settle.cancel();
            page = next;
            grid().updatePageAccessibility(next);
            int target = grid().pageOffset(next);
            if (!animate || target == getScrollX()) {
                scrollTo(target, 0);
                resetPageLag();
                invalidate();
                return true;
            }
            settle = ValueAnimator.ofInt(getScrollX(), target);
            settle.setDuration(235);
            settle.setInterpolator(new DecelerateInterpolator());
            settle.addUpdateListener(frame -> {
                trackPageScroll((int) frame.getAnimatedValue());
            });
            settle.start();
            revealIndicator();
            return true;
        }

        private boolean isSettlingPage() {
            return settle != null && settle.isRunning();
        }

        private void trackPageScroll(int x) {
            int previous = getScrollX();
            scrollTo(x, 0);
            grid().onDragPageScroll(getScrollX() - previous, x == grid().pageOffset(page));
            if (previousPageFrame == 0) {
                previousPageFrame = SystemClock.uptimeMillis();
                postOnAnimation(followPage);
            }
            updatePageVisibility();
            invalidate();
        }

        private void followPage() {
            long now = SystemClock.uptimeMillis();
            long delta = Math.max(1, Math.min(32, now - previousPageFrame));
            previousPageFrame = now;
            float target = getScrollX();
            delayedScroll += (target - delayedScroll) * (1 - (float) Math.exp(-delta / 55f));
            float lag = target - delayedScroll;
            if (Math.abs(lag) < .5f && !paging && (settle == null || !settle.isRunning())) {
                resetPageLag();
                return;
            }
            float max = maximumPageLag(getWidth());
            grid().applyPageLag(Math.max(-max, Math.min(max, lag)));
            postOnAnimation(followPage);
        }

        private void resetPageLag() {
            removeCallbacks(followPage);
            delayedScroll = getScrollX();
            previousPageFrame = 0;
            grid().applyPageLag(0);
            updatePageVisibility();
        }

        private void revealIndicator() {
            removeCallbacks(fadeIndicator);
            if (indicatorFade != null) indicatorFade.cancel();
            indicatorAlpha = 1;
            postDelayed(fadeIndicator, 850);
            invalidate();
        }

        private void fadeIndicator() {
            indicatorFade = ValueAnimator.ofFloat(indicatorAlpha, 0);
            indicatorFade.setDuration(180);
            indicatorFade.addUpdateListener(frame -> {
                indicatorAlpha = (float) frame.getAnimatedValue();
                invalidate();
            });
            indicatorFade.start();
        }

        void onVerticalPoseChanged() {
            if (indicatorAlpha > 0) invalidate();
        }

        void resetPosition() {
            clearPagingVelocity();
            downTime = -1;
            paging = false;
            controlGestureLocked = false;
            editorGestureLocked = false;
            removeCallbacks(fadeIndicator);
            if (indicatorFade != null) indicatorFade.cancel();
            indicatorAlpha = 0;
            cancelStack();
            showingView = null;
            restoringView = null;
            updatePanelTouch();
            showPage(0, false);
        }

        void setCatalogOpen(boolean open) {
            if (catalogOpen == open) return;
            catalogOpen = open;
            if (open) grid().closeFolder();
            if (open) showPage(page, false);
            clearPagingVelocity();
            downTime = -1;
            paging = false;
            controlGestureLocked = false;
            editorGestureLocked = false;
            setImportantForAccessibility(open ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            invalidate();
        }

        void setHorizontalSwipe(boolean active) {
            if (shadeSwipe == active) return;
            shadeSwipe = active;
            updatePageVisibility();
            invalidate();
        }

        int viewportHeight() {
            return viewportHeight > 0 ? viewportHeight : getMeasuredHeight();
        }

        void setViewportHeight(int height) {
            if (viewportHeight == height) return;
            viewportHeight = height;
            // The media panel sizes its player from the viewport: one measured before the viewport was known (after a
            // rotation) kept that taller size until something else touched it.
            if (mediaPage != null) mediaPage.requestLayout();
            requestLayout();
        }

        private boolean pageInMotion() {
            return paging || previousPageFrame != 0 || settle != null && settle.isRunning();
        }

        private void updatePageVisibility() {
            grid().showOnlyNativeSwipePage(shadeSwipe && !pageInMotion() ? page : -1);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            if (stackMode && stackActive() && getChildCount() > 0) {
                drawStack(canvas, getDrawingTime());
                return;
            }
            int save = canvas.save();
            int left = getScrollX();
            int right = left + getWidth();
            boolean moving = pageInMotion();
            if (shadeSwipe && !moving) {
                left -= getRootView().getWidth();
                right += getRootView().getWidth();
            } else {
                left -= getLeft();
                right += Math.max(0, panelWidth() - getRight());
            }
            Rect clip = canvas.getClipBounds();
            canvas.clipRect(left, clip.top, right, catalogOpen ? viewportHeight() : clip.bottom);
            super.dispatchDraw(canvas);
            int pages = grid().pageCount;
            if (pages > 1 && !catalogOpen && (!railShown || showingView == null) && indicatorAlpha > 0 && getWidth() > 0) {
                float step = Math.min(indicatorSpace(this) * .46f, getWidth() / (float) pages);
                float progress = getScrollX() / (float) grid().pageStep;
                IndicatorPose anchor = grid().indicatorPose(0);
                IndicatorPose pose = shadeSwipe && !moving ? grid().indicatorPose(page) : anchor;
                float start = getScrollX() + (getWidth() - step * (pages - 1)) / 2
                        + (shadeSwipe ? pose.horizontal() : 0);
                float y = anchor.bottom() + indicatorSpace(this) * .47f;
                for (int i = 0; i < pages; i++) {
                    float selected = 1 - clampedProgress(Math.abs(progress - i));
                    int alpha = Math.round((96 + (238 - 96) * selected) * indicatorAlpha * pose.alpha());
                    dots.setColor((alpha << 24) | 0xffffff);
                    canvas.drawCircle(start + step * i, y, Math.min(step * .26f, indicatorSpace(this) * .14f), dots);
                }
            }
            canvas.restoreToCount(save);
            TileGrid grid = grid();
            if (grid.moving || grid.folderFlight != null) {
                int dragged = canvas.save();
                canvas.translate(grid.getLeft() - grid.getScrollX(), grid.getTop() - grid.getScrollY());
                grid.drawDraggedTile(canvas, getDrawingTime());
                canvas.restoreToCount(dragged);
            }
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setScrollable(grid().pageCount > 1);
            if (page > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
            if (page + 1 < grid().pageCount) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return showPage(page + 1, true);
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return showPage(page - 1, true);
            return super.performAccessibilityAction(action, arguments);
        }
    }

    private final class TileView extends FrameLayout {
        final TileSource source;
        final RectF destination = new RectF();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        String[] folderLabel;
        String folderLabelText;
        int folderLabelWidth;
        final RectF surface = new RectF();
        final FrameLayout pageContent, verticalContent;
        final FrameLayout material;
        final View caption, removeHandle;
        final TextView tileName;
        final View tileNameHost;
        final boolean nativeTileNameColor;
        final ResizeGrip grip;
        final View[] renderers = new View[TileLayout.SIZES.size()];
        final View[] rendererContent = new View[renderers.length];
        final View[] rendererBadges = new View[renderers.length];
        final Rect badgeBounds = new Rect();
        final boolean[] rendererTried = new boolean[renderers.length];
        TileLayout.Cell cell;
        TileSource.State state;
        Object motion;
        int blurStep;
        int morphGlyphVisibility;
        boolean observing, manuallyPlaced, blending, activeMorph, inFolderPanel;
        float widthBlend, heightBlend, fullWidthBlend;
        float morphGlyphX, morphGlyphY, morphGlyphSize;
        View nativeView;
        TileLayout.Span renderedSpan;

        TileView(TileSource source) {
            super(TileGrid.this.getContext());
            this.source = source;
            manuallyPlaced = preferences.manuallyPlaced(source.id());
            setClipChildren(false);
            setClipToPadding(false);
            verticalContent = new FrameLayout(getContext());
            verticalContent.setClipChildren(false);
            pageContent = new FrameLayout(getContext());
            pageContent.setClipChildren(false);
            pageContent.addView(verticalContent, new FrameLayout.LayoutParams(-1, -1));
            addView(pageContent, new FrameLayout.LayoutParams(-1, -1));
            material = new FrameLayout(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    if (nativeView == null) drawFallback(canvas);
                }
                @Override protected void dispatchDraw(Canvas canvas) {
                    if (inFolderPanel && source instanceof NativeTile tile) {
                        for (View renderer : renderers) tile.applyFolderStroke(renderer, folderStrokeEnabled);
                    }
                    super.dispatchDraw(canvas);
                }
            };
            material.setWillNotDraw(false);
            verticalContent.addView(material, new FrameLayout.LayoutParams(-1, -1));
            caption = new View(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    drawMaterialContent(canvas);
                }
            };
            caption.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            verticalContent.addView(caption, new FrameLayout.LayoutParams(-1, -1));
            LabelView name = createTileName(source instanceof NativeTile);
            tileName = name.text();
            tileNameHost = name.host();
            nativeTileNameColor = name.nativeColor();
            tileName.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            tileName.setSingleLine();
            tileName.setIncludeFontPadding(false);
            tileName.setTextSize(TypedValue.COMPLEX_UNIT_PX, tileNameTextSize);
            tileName.setEllipsize(TextUtils.TruncateAt.END);
            tileNameHost.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            tileNameHost.setVisibility(source instanceof NativeTile ? INVISIBLE : GONE);
            if (!nativeTileNameColor) {
                int sideInset = stockDimension("qs_label_view_padding", 4);
                tileName.setPadding(sideInset, 0, sideInset, 0);
            }
            verticalContent.setClipToPadding(false);
            verticalContent.addView(tileNameHost, new FrameLayout.LayoutParams(-1, tileNameLineHeight, Gravity.BOTTOM));
            if (source instanceof NativeTile nativeTile) tileName.setText(nativeTile.currentLabel());
            grip = new ResizeGrip(getContext());
            // A stock plug-in card shows its grip once the stock card is mounted (refreshPluginHosts).
            grip.setVisibility(editing && source.resizeSizes().size() > 1 && !(source instanceof NativePluginTile)
                    ? VISIBLE : INVISIBLE);
            FrameLayout.LayoutParams gripParams = new FrameLayout.LayoutParams(dp(30), dp(30),
                    Gravity.BOTTOM | Gravity.RIGHT);
            verticalContent.addView(grip, gripParams);
            removeHandle = new View(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    drawRemoveHandle(canvas);
                }
            };
            removeHandle.setWillNotDraw(false);
            removeHandle.setVisibility(editing && source.removable() ? VISIBLE : GONE);
            removeHandle.setTranslationZ(dp(1));
            removeHandle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            verticalContent.addView(removeHandle, new FrameLayout.LayoutParams(-1, -1));
            setFocusable(true);
            setOnClickListener(v -> {
                if (keyguardBlocks(source)) {
                    requestUnlock.run();
                } else if (isDeviceLocked.getAsBoolean() && source.nativeTouchOnKeyguard()) {
                    // Native-touch widgets (brightness) handle the lock screen themselves.
                } else if (!editing && state != null && state.state() != 0) {
                    source.click(nativeView != null && source instanceof NativeTile ? nativeView : v);
                }
            });
            setOnLongClickListener(v -> {
                if (keyguardBlocks(source)) {
                    requestUnlock.run();
                    return true;
                }
                if (isDeviceLocked.getAsBoolean() && source.nativeTouchOnKeyguard()) return true;
                if (editing || state == null || !state.longClick()) return false;
                source.longClick(nativeView != null && source instanceof NativeTile ? nativeView : v);
                return true;
            });
            updateAccessibility();
        }

        void syncRenderer(TileLayout.Span next) {
            if (next.equals(renderedSpan) && !blending) return;
            endActiveMorph();
            if (source.reuseViewOnResize() && nativeView != null) {
                source.resizeView(nativeView, next);
                renderedSpan = next;
                updateTileName();
                blending = false;
                updateAccessibility();
                return;
            }
            int slot = TileLayout.SIZES.indexOf(next);
            View replacement = obtainRenderer(slot);
            for (int i = 0; i < renderers.length; i++) {
                if (i != slot) releaseRenderer(i);
            }
            renderedSpan = next;
            updateTileName();
            nativeView = replacement;
            if (nativeView != null) nativeView.setAlpha(1);
            blending = false;
            updateAccessibility();
            material.invalidate();
            caption.invalidate();
        }

        void updateTileName() {
            if (!(source instanceof NativeTile)) return;
            boolean visible = (showsTileName(this, renderedSpan) || showsFolderTileName(this, renderedSpan))
                    && (this != gesture || !moving && !resizing);
            tileNameHost.setVisibility(visible ? VISIBLE : INVISIBLE);
            if (visible) {
                int tileState = state == null ? 1 : state.state();
                if (state != null && !TextUtils.equals(tileName.getText(), state.label())) {
                    tileName.setText(state.label());
                }
                if (nativeTileNameColor) {
                    try {
                        int colorState = (int) stockLabelApi.colorState().invoke(null);
                        stockLabelApi.updateColor().invoke(tileNameHost, colorState,
                                tileState == 0 || tileState == 101, false);
                        return;
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                        android.util.Log.d(ControlCentreModule.TAG, "Stock label color unavailable", unavailable);
                    }
                }
                tileName.setTextColor(tileState == 0 ? 0x99ffffff : 0xe6ffffff);
            }
        }

        private View obtainRenderer(int slot) {
            if (rendererTried[slot]) return renderers[slot];
            rendererTried[slot] = true;
            View renderer = source.createView(TileLayout.SIZES.get(slot));
            if (renderer != null) {
                renderers[slot] = renderer;
                rendererContent[slot] = source.resizeContent(renderer);
                if (source instanceof NativeTile tile) rendererBadges[slot] = tile.resizeBadge(renderer);
                if (blurStep != 0 && rendererContent[slot] != null) {
                    rendererContent[slot].setRenderEffect(dragBlur[blurStep]);
                }
                renderer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                material.addView(renderer, new FrameLayout.LayoutParams(-1, -1));
            }
            return renderer;
        }

        void releaseNativeView() {
            endActiveMorph();
            for (int i = 0; i < renderers.length; i++) releaseRenderer(i);
            nativeView = null;
            renderedSpan = null;
        }

        private void releaseRenderer(int slot) {
            View renderer = renderers[slot];
            if (renderer != null) {
                if (rendererContent[slot] != null) {
                    rendererContent[slot].setRenderEffect(null);
                    rendererContent[slot] = null;
                }
                material.removeView(renderer);
                source.releaseView(renderer);
                renderers[slot] = null;
                rendererBadges[slot] = null;
            }
            rendererTried[slot] = false;
        }

        void blendResize(float width, float height, int blur) {
            if (nativeView instanceof MediaTileLayout media) {
                media.setResizing(true);
                return;
            }
            blending = true;
            widthBlend = blendProgress(width);
            heightBlend = blendProgress(height);
            fullWidthBlend = source instanceof NativeWidgets.Media ? blendProgress((width - 1) / 2) : 0;
            if (!activeMorph && nativeView != null && source instanceof NativeTile tile && !tile.isThreeStageRinger()
                    && state != null && state.state() == 2) {
                View compact = obtainRenderer(0);
                if (compact != null) {
                    activeMorph = true;
                    compact.setLayoutParams(new FrameLayout.LayoutParams(unit, unit, Gravity.TOP | Gravity.LEFT));
                    compact.setPivotX(0);
                    compact.setPivotY(0);
                    View glyph = rendererContent[0];
                    if (glyph != null) {
                        morphGlyphVisibility = glyph.getVisibility();
                        glyph.setRenderEffect(null);
                        glyph.setVisibility(INVISIBLE);
                    }
                }
            }
            if (nativeView != null && !source.reuseViewOnResize()) {
                for (int i = 0; i < renderers.length; i++) {
                    TileLayout.Span span = TileLayout.SIZES.get(i);
                    float alpha = renderWeight(span);
                    View renderer = alpha > .005f ? obtainRenderer(i) : renderers[i];
                    if (renderer != null) renderer.setAlpha(activeMorph && i == 0 ? 1 : alpha);
                    if (activeMorph && i != 0 && rendererBadges[i] != null) rendererBadges[i].setAlpha(0);
                }
                if (activeMorph && material.getChildAt(material.getChildCount() - 1) != renderers[0]) {
                    renderers[0].bringToFront();
                }
            }
            setResizeBlur(blur);
            material.invalidate();
            caption.invalidate();
        }

        private float renderWeight(TileLayout.Span span) {
            float x = switch (span.columns()) {
                case 4 -> fullWidthBlend;
                case 2 -> widthBlend - fullWidthBlend;
                default -> 1 - widthBlend;
            };
            float y = span.rows() == 2 ? heightBlend : 1 - heightBlend;
            return x * y;
        }

        void placeActiveBadge() {
            if (!activeMorph) return;
            float compactWeight = renderWeight(TileLayout.Span.SMALL);
            float width = Math.min(unit, getWidth()) * compactWeight;
            float height = Math.min(unit, getHeight()) * compactWeight;
            float centerX = width / 2, centerY = height / 2;
            View glyph = rendererContent[0];
            float glyphSize = glyph == null ? 0 : glyph.getWidth() * compactWeight
                    * appearance.iconPercent() / 100f;
            for (int slot = 1; slot < rendererBadges.length; slot++) {
                TileLayout.Span span = TileLayout.SIZES.get(slot);
                float weight = renderWeight(span);
                if (weight == 0) continue;
                float diameter = unit * .67f;
                float x = dp(15) + diameter / 2f;
                float y = span.rows() == 1 ? unit / 2f : x;
                View badge = rendererBadges[slot];
                if (badge != null && badge.getWidth() > 0) {
                    badge.getDrawingRect(badgeBounds);
                    material.offsetDescendantRectToMyCoords(badge, badgeBounds);
                    diameter = Math.min(badgeBounds.width(), badgeBounds.height());
                    x = badgeBounds.exactCenterX();
                    y = badgeBounds.exactCenterY()
                            - (span.rows() == 1 ? (getHeight() - unit) / 2f : 0);
                }
                centerX += x * weight;
                centerY += y * weight;
                width += diameter * weight;
                height += diameter * weight;
                View targetGlyph = rendererContent[slot];
                glyphSize += weight * (targetGlyph != null && targetGlyph.getWidth() > 0
                        ? targetGlyph.getWidth() : diameter * .54f);
            }
            View compact = renderers[0];
            float xScale = width / unit, yScale = height / unit;
            compact.setScaleX(xScale);
            compact.setScaleY(yScale);
            compact.setTranslationX(centerX - width / 2);
            compact.setTranslationY(centerY - height / 2);
            morphGlyphX = centerX;
            morphGlyphY = centerY;
            morphGlyphSize = glyphSize;
            caption.invalidate();
        }

        private void endActiveMorph() {
            if (!activeMorph) return;
            activeMorph = false;
            View compact = renderers[0];
            compact.setTranslationX(0);
            compact.setTranslationY(0);
            compact.setScaleX(1);
            compact.setScaleY(1);
            compact.resetPivot();
            compact.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
            if (rendererContent[0] != null) {
                rendererContent[0].setVisibility(morphGlyphVisibility);
            }
            for (int i = 1; i < rendererBadges.length; i++) {
                if (rendererBadges[i] != null) rendererBadges[i].setAlpha(1);
            }
        }

        void finishResizeVisual() {
            if (nativeView instanceof MediaTileLayout media) media.setResizing(false);
            if (source instanceof NativeWidgets.Slider && nativeView != null) source.resizeView(nativeView, cell.span());
            if (source instanceof NativePluginTile plugin) plugin.finishResize(nativeView, cell.span());
            setResizeBlur(0);
            syncRenderer(cell.span());
            material.invalidate();
            caption.invalidate();
        }

        private void setResizeBlur(int step) {
            if (blurStep == step) return;
            blurStep = step;
            caption.setRenderEffect(dragBlur[step]);
            for (int i = 0; i < rendererContent.length; i++) {
                View content = rendererContent[i];
                if (content != null && !(activeMorph && i == 0)) content.setRenderEffect(dragBlur[step]);
            }
        }

        boolean usesNativeTouch() {
            return nativeView != null && source.nativeTouch(renderedSpan)
                    && !(source instanceof NativeTile && renderedSpan.equals(TileLayout.Span.LARGE));
        }

        void updateAccessibility() {
            boolean restricted = locked && !lockScreenActions && !source.nativeTouchOnKeyguard();
            boolean wrapped = !editing && !restricted && usesNativeTouch();
            setImportantForAccessibility(wrapped ? IMPORTANT_FOR_ACCESSIBILITY_NO : IMPORTANT_FOR_ACCESSIBILITY_YES);
            pageContent.setImportantForAccessibility(restricted ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            if (nativeView != null) nativeView.setImportantForAccessibility(wrapped
                    ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            return keyguardBlocks(source)
                    || !usesNativeTouch() || super.onInterceptTouchEvent(event);
        }

        void start() {
            if (observing) return;
            observing = true;
            source.start(next -> {
                if (!observing) return;
                state = next;
                for (View renderer : renderers) {
                    if (renderer != null) source.updateView(renderer);
                }
                setContentDescription(next.label());
                updateTileName();
                setStateDescription(next.status());
                material.invalidate();
                caption.invalidate();
                for (var entry : folders.entrySet()) {
                    if (!entry.getValue().contains(source.id())) continue;
                    TileView folder = tiles.get(entry.getKey());
                    if (folder != null && folder.nativeView instanceof FolderPreview preview) {
                        preview.updateThumbnail(source.id());
                        preview.invalidate();
                    }
                }
            });
        }

        void stop() {
            if (!observing) return;
            observing = false;
            source.stop();
        }

        void place(RectF target, boolean animate) {
            if (animate && !isLaidOut()) animate = false;
            if (target == destination && !animate && isLaidOut() && !isLayoutRequested() && getLeft() == target.left
                    && getTop() == target.top && getRight() == target.right && getBottom() == target.bottom) return;
            float x = getX(), y = getY();
            cancelMotion();
            layoutAt(target.left, target.top, target.right, target.bottom);
            if (animate && (Math.abs(x - target.left) > 1 || Math.abs(y - target.top) > 1)) {
                if (reflow != null) motion = reflow.move(itemAnimator, this, x - target.left, y - target.top);
            }
        }

        void cancelMotion() {
            if (motion != null) {
                reflow.cancel(motion);
                motion = null;
                setTranslationX(0);
                setTranslationY(0);
            }
        }

        void animateDragScale(float scale) {
            pageContent.animate().scaleX(scale).scaleY(scale).setDuration(140).start();
        }

        private void layoutAt(float left, float top, float right, float bottom) {
            int x = Math.round(left), y = Math.round(top);
            int r = Math.round(right), b = Math.round(bottom);
            if (isLayoutRequested() || getMeasuredWidth() != r - x || getMeasuredHeight() != b - y) {
                measure(MeasureSpec.makeMeasureSpec(r - x, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(b - y, MeasureSpec.EXACTLY));
            }
            layout(x, y, r, b);
            invalidate();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int reservedForLabel = (showsTileName(this, renderedSpan) || showsFolderTileName(this, renderedSpan))
                    && (this != gesture || !resizing)
                    ? tileNameTop + tileNameLineHeight : 0;
            ((FrameLayout.LayoutParams) material.getLayoutParams()).bottomMargin = reservedForLabel;
            ((FrameLayout.LayoutParams) caption.getLayoutParams()).bottomMargin = reservedForLabel;
            ((FrameLayout.LayoutParams) grip.getLayoutParams()).bottomMargin = reservedForLabel;
            if (nativeView instanceof MediaTileLayout media) {
                media.setGridMetrics(unit, pitch());
            } else if (nativeView != null && source.reuseViewOnResize()) {
                // The native slider resolves its corner radius during measurement.
                float widthProgress = clampedProgress((MeasureSpec.getSize(widthSpec) - unit) / (float) pitch());
                source.updateShape(nativeView, widthProgress);
            }
            super.onMeasure(widthSpec, heightSpec);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            applyTileCorners();
        }

        /**
         * Before every draw: a stock tile rebuilds its outline (as a circle or a capsule) on its own updates, which
         * can come after our last layout. A 4x1 tile went back to a capsule that way as soon as a resize ended.
         */
        void keepCorners() {
            if (!isAttachedToWindow() || getWidth() <= 0) return;
            if (nativeView instanceof FolderPreview preview) {
                preview.keepCorners();
                return;
            }
            if (source instanceof NativeWidgets.Media media && nativeView != null) {
                if (appearance.radiusFraction(TileLayout.Span.SMALL) >= 0 && media.cornerLost(nativeView)) {
                    applyTileCorners();
                }
                return;
            }
            if (!(source instanceof NativeTile tile)) return;
            boolean lost = false;
            for (int i = 0; i < renderers.length && !lost; i++) {
                lost = renderers[i] != null && rendererFraction(TileLayout.SIZES.get(i)) >= 0
                        && tile.cornerLost(renderers[i]);
            }
            if (lost) applyTileCorners();
            for (int i = 1; i < renderers.length; i++) {
                tile.iconCorner(renderers[i], appearance.radiusFraction(TileLayout.Span.SMALL));
            }
        }

        /** The corner setting of one renderer; every tile in an open folder follows the plain tiles. */
        private float rendererFraction(TileLayout.Span span) {
            float small = appearance.radiusFraction(TileLayout.Span.SMALL);
            return inFolderPanel && small >= 0 ? small : appearance.radiusFraction(span);
        }

        private float rendererRadius(TileLayout.Span span, int width, int height) {
            if (!inFolderPanel || tileRadius(1) < 0) return configuredRadius(span, width, height);
            return tileRadius((height - (span.rows() - 1) * dp(10)) / (float) span.rows());
        }

        private void applyTileCorners() {
            float widthProgress = clampedProgress((getWidth() - unit) / (float) pitch());
            int bodyHeight = material.getHeight();
            float heightProgress = clampedProgress((bodyHeight - unit) / (float) pitch());
            float corner = Math.min(getWidth(), bodyHeight)
                    * (.5f - .28f * Math.min(widthProgress, heightProgress));
            // The tile's own outline at its size: a circle at 1x1, a capsule when wide or tall, and the stock square
            // corner at 2x2. It moves with the finger while resizing.
            final float shapeCorner = corner;
            TileLayout.Span current = this == gesture && resizing ? snap : renderedSpan;
            // The media card, like a folder, takes the plain tiles' corner.
            float requested = source instanceof FolderSource || source instanceof NativeWidgets.Media
                    ? folderRadius(getWidth(), bodyHeight)
                    : current == null ? -1 : rendererRadius(current, getWidth(), bodyHeight);
            if (source instanceof NativeTile tile) {
                for (int i = 0; i < renderers.length; i++) {
                    View renderer = renderers[i];
                    if (renderer == null) continue;
                    TileLayout.Span span = TileLayout.SIZES.get(i);
                    // The 1x1 renderer that a folder member folds into (and a resize grows from) is smaller than the
                    // tile around it: with the tile's size a 2x2 member got twice the radius and folded as a circle.
                    boolean ownSize = i == 0 && renderer.getWidth() > 0 && renderer.getHeight() > 0;
                    float radius = rendererRadius(span, ownSize ? renderer.getWidth() : getWidth(),
                            ownSize ? renderer.getHeight() : bodyHeight);
                    float applied = tile.cornerRadius(renderer, radius, corner, span.equals(TileLayout.Span.LARGE));
                    if (renderer == nativeView) corner = applied;
                }
                applyCompactIconScale(rendererContent[0], renderers[0]);
                // The radius a stock renderer reports can be its 1x1 circle one: the grip then sat inside a 2x2
                // tile and, while the tile grew, reached the corner only late (리노, 12-10; immo PR 25). Never place
                // it further in than the tile's own outline.
                if (corner > shapeCorner + .5f) {
                    logGripCorner(current, corner, shapeCorner);
                    corner = shapeCorner;
                }
            } else if (source instanceof NativeWidgets.Media media && nativeView != null) {
                corner = media.cornerRadius(nativeView, requested, corner);
            } else if (source instanceof NativeWidgets.SliderCard card && nativeView != null) {
                card.setRadius(nativeView, requested, false);
            } else if (source instanceof NativeWidgets.Slider slider && nativeView != null) {
                float fraction = appearance.radiusFraction(current);
                slider.setRadius(nativeView, requested, current.equals(TileLayout.Span.TALL)
                        && fraction >= 0 && fraction < 1);
            } else if (source instanceof NativePluginTile plugin && nativeView != null) {
                plugin.setCornerFraction(nativeView, appearance.radiusFraction(current), gap);
            }
            if (requested >= 0) corner = requested;
            grip.followCorner(Math.max(dp(2), corner));
        }

        /** LSPosed log, once per tile size, when the stock radius would have put the resize grip inside the tile. */
        private void logGripCorner(TileLayout.Span span, float reported, float shape) {
            if (!editing || !gripCornerLogged.add(String.valueOf(span))) return;
            com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(android.util.Log.INFO, ControlCentreModule.TAG,
                    "Resize grip: " + span + " stock radius " + Math.round(reported) + " px is past the tile outline ("
                    + Math.round(shape) + " px); grip follows the outline", null);
        }

        /** SystemUI's own tile press (PressFeedbackHelper.QsTilePressFeedback) on this tile's surface. */
        private View.OnTouchListener press;
        private int pressWidth, pressHeight;
        private boolean pressDown;
        private static boolean spotLightLogged;

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            spotLight(event);
            if (action == MotionEvent.ACTION_DOWN) {
                // Folder members keep no press scale (immo PR 19: it fought the lift when a member was taken out).
                // No press scale on stock plug-in cards (My Devices): the stock press is a view animation kept after
                // it ends (fillAfter), and with it the card was clipped to its cell and its right side went square.
                pressDown = !editing && !inFolderPanel && openFolder == null && !keyguardBlocks(source)
                        && !(source instanceof NativePluginTile);
                if (pressDown) pressFeedback(true);
                if (!spotLightLogged && !editing && nativeView != null && usesNativeTouch()) logSpotLight(nativeView);
            } else if (pressDown && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                pressDown = false;
                pressFeedback(false);
            }
            // The three-way ringer selector is slid and held; its release still has to land.
            MotionEvent passed = !editing && source instanceof NativeTile tile && !tile.isThreeStageView(nativeView)
                    ? withoutHeldTap(event) : event;
            boolean handled = super.dispatchTouchEvent(passed);
            if (passed != event) passed.recycle();
            return handled;
        }

        void cancelPress() {
            if (!pressDown) return;
            pressDown = false;
            pressFeedback(false);
        }

        private boolean spotLightOn;
        private static java.lang.reflect.Method spotLightTouch;
        private static boolean spotLightTried;

        /**
         * The stock light under the finger (SharedSpotLightEffect). The stock tile view only draws it: its parent in
         * the stock grid, DeformationFrameLayout, hands it every touch through SharedSpotLightEffect.onTouchEvent.
         * Our grid is that parent here, so it does the same with the event in the tile view's own coordinates
         * (리노 12-09: no light on our tiles; log: support true, OplusQSResizeableTileViewOneXOne).
         */
        private void spotLight(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                spotLightOn = !editing && nativeView != null && !keyguardBlocks(source)
                        && !(source instanceof NativePluginTile);
            }
            if (!spotLightOn) return;
            if (!spotLightTried) {
                spotLightTried = true;
                try {
                    spotLightTouch = stockClasses.loadClass("com.oplus.systemui.qs.base.spotlight.SharedSpotLightEffect")
                            .getMethod("onTouchEvent", View.class, MotionEvent.class);
                    moduleLog(android.util.Log.INFO, "Tile spotlight: forwarding touches to SharedSpotLightEffect");
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                    moduleLog(android.util.Log.WARN, "Tile spotlight: SharedSpotLightEffect unavailable", unavailable);
                }
            }
            if (spotLightTouch == null) {
                spotLightOn = false;
                return;
            }
            View target = nativeView;
            MotionEvent local = MotionEvent.obtain(event);
            try {
                if (!toLocal(target, local)) return;
                spotLightTouch.invoke(null, target, local);
            } catch (ReflectiveOperationException | RuntimeException failed) {
                spotLightOn = false;
                spotLightTouch = null;
                moduleLog(android.util.Log.WARN, "Tile spotlight: touch forwarding failed, turned off", failed);
            } finally {
                local.recycle();
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) spotLightOn = false;
            }
        }

        /** Maps {@code event} from this tile's coordinates into {@code target}'s, through every view in between. */
        private boolean toLocal(View target, MotionEvent event) {
            java.util.ArrayList<View> chain = new java.util.ArrayList<>();
            View view = target;
            while (view != this) {
                chain.add(0, view);
                if (!(view.getParent() instanceof View parent)) return false;
                view = parent;
            }
            android.graphics.Matrix inverse = new android.graphics.Matrix();
            View parent = this;
            for (View child : chain) {
                event.offsetLocation(parent.getScrollX() - child.getLeft(), parent.getScrollY() - child.getTop());
                if (!child.getMatrix().isIdentity() && child.getMatrix().invert(inverse)) event.transform(inverse);
                parent = child;
            }
            return true;
        }

        /**
         * The stock tile also lights up under the finger (SharedSpotLightEffect, drawn by the stock tile view itself
         * when it gets the touch). Logs once whether SystemUI has it on and whether this tile view takes part.
         */
        private void logSpotLight(View stock) {
            spotLightLogged = true;
            String support;
            try {
                support = String.valueOf(stockClasses.loadClass("com.oplus.systemui.qs.base.res.BaseQSResPool")
                        .getMethod("isSupportSpotLight").invoke(null));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                support = "unknown (" + unavailable.getClass().getSimpleName() + ")";
            }
            boolean config;
            try {
                config = stockClasses.loadClass("com.android.systemui.plugins.qs.IQSSpotLightConfig").isInstance(stock);
            } catch (ClassNotFoundException | LinkageError unavailable) {
                config = false;
            }
            moduleLog(android.util.Log.INFO, "Tile spotlight: SystemUI support " + support + ", stock tile view "
                    + stock.getClass().getSimpleName() + (config ? " lights itself on touch" : " has no spotlight"));
        }

        private void pressFeedback(boolean down) {
            View target = material;
            if (press == null || pressWidth != target.getWidth() || pressHeight != target.getHeight()) {
                if (!down) {
                    target.animate().scaleX(1).scaleY(1).setDuration(340).setInterpolator(PRESS_CURVE).start();
                    return;
                }
                press = stockPress(target);
                pressWidth = target.getWidth();
                pressHeight = target.getHeight();
            }
            if (press != null) {
                MotionEvent event = MotionEvent.obtain(0, 0, down ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP, 0, 0, 0);
                try {
                    press.onTouch(target, event);
                    if (!down) {
                        // The stock press leaves its finished animation on the view (fillAfter); take it off once
                        // the tile is back at full size so nothing keeps drawing through it.
                        target.postDelayed(() -> { if (!pressDown) target.clearAnimation(); }, 450);
                    }
                    return;
                } catch (RuntimeException failed) {
                    press = null;
                    moduleLog(android.util.Log.WARN, "Tile press: stock feedback failed, using the fallback", failed);
                } finally {
                    event.recycle();
                }
            }
            // The stock values when the stock helper is missing: 0.92 in 200 ms, back in 340 ms.
            target.setPivotX(target.getWidth() / 2f);
            target.setPivotY(target.getHeight() / 2f);
            float scale = down ? .92f : 1f;
            target.animate().scaleX(scale).scaleY(scale).setDuration(down ? 200 : 340).setInterpolator(PRESS_CURVE).start();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            // A tile inside an open folder has no grid cell; it is judged by the size it is drawn at.
            TileLayout.Span touchSpan = cell != null ? cell.span() : renderedSpan;
            if (!keyguardBlocks(source) && !editing && state != null && state.secondary()
                    && TileLayout.Span.WIDE.equals(touchSpan)
                    && event.getActionMasked() == MotionEvent.ACTION_UP
                    && event.getX() >= getWidth() * .52f && isPressed()) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.onTouchEvent(cancel);
                cancel.recycle();
                source.secondaryClick(nativeView != null && source instanceof NativeTile ? nativeView : this);
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(editing ? View.class.getName() : android.widget.Button.class.getName());
            if (editing) {
                if (source.resizeSizes().size() > 1) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(RESIZE_ACTION,
                            localized("Change size", "Изменить размер")));
                }
                if (source.removable()) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(REMOVE_ACTION,
                            localized("Remove", "Удалить")));
                }
            }
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            if (isDeviceLocked.getAsBoolean() && (action == RESIZE_ACTION || action == REMOVE_ACTION)) return false;
            if (editing && action == RESIZE_ACTION) {
                cycleSize(this);
                return true;
            }
            if (editing && action == REMOVE_ACTION && source.removable()) {
                removeGridTile(this);
                return true;
            }
            return super.performAccessibilityAction(action, arguments);
        }

        private void drawFallback(Canvas canvas) {
            float w = material.getWidth(), h = material.getHeight();
            if (w == 0 || h == 0) return;
            float radius = Math.min(w, h) * (.49f - .17f * Math.min(
                    Math.max(0, (w - unit) / pitch()), Math.max(0, (h - unit) / pitch())));
            float requested = configuredRadius(renderedSpan, (int) w, (int) h);
            if (requested >= 0) radius = requested;
            boolean compact = state != null && w < unit + gap * 1.7f && h < unit + gap * 1.7f;
            boolean active = state != null && (state.state() == 2 || state.state() == 101);
            surface.set(0.7f, 0.7f, w - .7f, h - .7f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(active ? (compact ? 0xfff2f6ff : 0xb632547d) : 0x7b243447);
            canvas.drawRoundRect(surface, radius, radius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(editing ? 0x88e4eeff : 0x40e4eeff);
            canvas.drawRoundRect(surface, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        void mirrorVerticalPose(PanelAnimation.RowPose pose, float pivot, float clearance) {
            verticalContent.setPivotX(getWidth() / 2f);
            verticalContent.setPivotY(pivot);
            verticalContent.setScaleX(pose.scale());
            verticalContent.setScaleY(pose.scale());
            verticalContent.setTranslationY(pose.offset() + clearance);
            verticalContent.setTransitionAlpha(pose.alpha());
        }

        private void drawMaterialContent(Canvas canvas) {
            float w = caption.getWidth(), h = caption.getHeight();
            if (w == 0 || h == 0 || state == null || renderedSpan == null) return;
            if (nativeView == null) {
                boolean compact = w < unit + gap * 1.7f && h < unit + gap * 1.7f;
                drawIcon(canvas, w, h, compact, state.state() == 2 || state.state() == 101);
                drawCaptions(canvas, w, h);
            } else if (source instanceof NativeTile tile) {
                float captionAlpha = 1;
                if (blending && tile.isThreeStageView(renderers[TileLayout.SIZES.indexOf(TileLayout.Span.WIDE)])) {
                    captionAlpha -= renderWeight(TileLayout.Span.WIDE);
                } else if (!blending && tile.isThreeStageView(nativeView)) {
                    captionAlpha = 0;
                }
                drawCaptions(canvas, w, h, captionAlpha);
                if (activeMorph) drawMorphGlyph(canvas);
            } else if (!source.reuseViewOnResize()) {
                float customAlpha = blending ? 1 - renderWeight(TileLayout.Span.LARGE)
                        - renderWeight(TileLayout.Span.FULL_WIDE) - renderWeight(TileLayout.Span.FULL_LARGE)
                        : usesNativeTouch() ? 0 : 1;
                if (customAlpha > .005f) {
                    int layer = customAlpha < 1
                            ? canvas.saveLayerAlpha(0, 0, w, h, Math.round(255 * customAlpha))
                            : canvas.save();
                    drawIcon(canvas, w, h, renderedSpan.equals(TileLayout.Span.SMALL), false);
                    drawCaptions(canvas, w, h);
                    canvas.restoreToCount(layer);
                }
            }
        }

        private void drawMorphGlyph(Canvas canvas) {
            View glyph = rendererContent[0];
            if (glyph == null || morphGlyphSize <= 0 || glyph.getWidth() == 0) return;
            float scale = morphGlyphSize / glyph.getWidth();
            int save = canvas.save();
            canvas.translate(morphGlyphX - morphGlyphSize / 2,
                    morphGlyphY - glyph.getHeight() * scale / 2);
            canvas.scale(scale, scale);
            glyph.draw(canvas);
            canvas.restoreToCount(save);
        }

        private void drawCaptions(Canvas canvas, float w, float h) {
            drawCaptions(canvas, w, h, 1);
        }

        private void drawCaptions(Canvas canvas, float w, float h, float alphaMultiplier) {
            float wide = blending ? widthBlend : renderedSpan.columns() >= 2 ? 1 : 0;
            float tall = blending ? heightBlend : renderedSpan.rows() == 2 ? 1 : 0;
            float visible = (1 - (1 - tall) * (1 - wide)) * alphaMultiplier;
            if (visible < .005f) return;
            float start = Math.min(dp(65), w * .46f);
            float left = start + (dp(14) - start) * tall;
            float middle = h / 2 - dp(3);
            float baseline = middle + (h - dp(34) - middle) * tall;
            float maxWidth = w - left - dp(12);
            int alpha = Math.round(255 * visible) << 24;
            CharSequence status = state.status();
            if (inFolderPanel && tall < .005f) {
                drawFolderCaptions(canvas, w, h, left, maxWidth, alpha, status, visible);
                return;
            }
            NativeTile.WideCaptions stock = layout.stockSize && !inFolderPanel ? stockCaptions() : null;
            if (stock != null) {
                drawStockCaptions(canvas, stock, w, h, tall, baseline, alpha, status, visible);
                return;
            }
            drawText(canvas, state.label(), left, baseline, maxWidth, sp(14),
                    alpha | 0xf5f5f5, LABEL_FONT);
            drawText(canvas, status, left, baseline + dp(17), maxWidth, sp(12),
                    (Math.round(255 * visible * .8f) << 24) | 0xe9edf2,
                    Typeface.DEFAULT);
        }

        /** Text layout of the stock one-row view behind this tile, or null when there is none. */
        private NativeTile.WideCaptions stockCaptions() {
            if (!(source instanceof NativeTile tile)) return null;
            View renderer = renderers[TileLayout.SIZES.indexOf(TileLayout.Span.WIDE)];
            if (renderer == null) renderer = renderers[TileLayout.SIZES.indexOf(TileLayout.Span.FULL_WIDE)];
            return tile.wideCaptions(renderer);
        }

        /**
         * Name and status in the stock 2x1 size, start and font, centred together on the tile. Towards a two-row
         * tile ({@code tall} 1, at {@code tallBaseline}) they move to that tile's own text layout.
         */
        private void drawStockCaptions(Canvas canvas, NativeTile.WideCaptions stock, float w, float h, float tall,
                                       float tallBaseline, int alpha, CharSequence status, float visible) {
            NativeTile.CaptionStyle name = stock.name(), detail = stock.status();
            float start = Math.min(stock.left(), w * .46f);
            float left = start + (dp(14) - start) * tall;
            float maxWidth = w - left - dp(12);
            float top = (h - name.lineHeight() - (TextUtils.isEmpty(status) ? 0 : detail.lineHeight())) / 2;
            float first = top + baselineInLine(name);
            float second = top + name.lineHeight() + baselineInLine(detail);
            first += (tallBaseline - first) * tall;
            second += (tallBaseline + dp(17) - second) * tall;
            drawText(canvas, state.label(), left, first, maxWidth, name.size() + (sp(14) - name.size()) * tall,
                    alpha | 0xf5f5f5, name.font());
            drawText(canvas, status, left, second, maxWidth, detail.size() + (sp(12) - detail.size()) * tall,
                    (Math.round(255 * visible * .8f) << 24) | 0xe9edf2, detail.font());
        }

        private float baselineInLine(NativeTile.CaptionStyle style) {
            text.setTextSize(style.size());
            text.setTypeface(style.font());
            Paint.FontMetrics metrics = text.getFontMetrics();
            return (style.lineHeight() - metrics.ascent - metrics.descent) / 2;
        }

        /**
         * Wide folder tiles are narrow: the name takes up to two lines (see {@link FolderLabelWrap})
         * and the name plus status block is centred vertically on what is actually shown.
         */
        private void drawFolderCaptions(Canvas canvas, float w, float h, float left, float maxWidth,
                                        int alpha, CharSequence status, float visible) {
            String[] lines = folderLabelLines(state.label(), maxWidth);
            text.setTextSize(sp(14));
            text.setTypeface(LABEL_FONT);
            Paint.FontMetrics label = text.getFontMetrics();
            float step = text.getFontSpacing();
            float extra = lines.length > 1 ? step : 0;
            boolean hasStatus = !TextUtils.isEmpty(status);
            float bottom;
            if (hasStatus) {
                text.setTextSize(sp(12));
                text.setTypeface(Typeface.DEFAULT);
                bottom = (lines.length > 0 ? extra + dp(17) : 0) + text.getFontMetrics().descent;
            } else {
                bottom = extra + label.descent;
            }
            float top = lines.length > 0 ? label.ascent : text.getFontMetrics().ascent;
            float first = h / 2 - (top + bottom) / 2;
            for (int i = 0; i < lines.length; i++) {
                drawText(canvas, lines[i], left, first + step * i, maxWidth, sp(14),
                        alpha | 0xf5f5f5, LABEL_FONT);
            }
            drawText(canvas, status, left, lines.length > 0 ? first + extra + dp(17) : first, maxWidth, sp(12),
                    (Math.round(255 * visible * .8f) << 24) | 0xe9edf2,
                    Typeface.DEFAULT);
        }

        private String[] folderLabelLines(CharSequence label, float maxWidth) {
            String name = label == null ? "" : label.toString();
            int width = (int) maxWidth;
            if (folderLabel != null && folderLabelWidth == width && name.equals(folderLabelText)) return folderLabel;
            text.setTextSize(sp(14));
            text.setTypeface(LABEL_FONT);
            folderLabel = FolderLabelWrap.lines(name, width, text::measureText);
            folderLabelText = name;
            folderLabelWidth = width;
            return folderLabel;
        }

        private void drawIcon(Canvas canvas, float w, float h, boolean compact, boolean active) {
            float iconSize = Math.min(unit * .37f, dp(36));
            if (compact) iconSize *= appearance.iconPercent() / 100f;
            float horizontal = Math.max(0, Math.min(1, (w - unit) / pitch()));
            float vertical = Math.max(0, Math.min(1, (h - unit) / pitch()));
            float ix = w / 2 + (dp(27) - w / 2) * horizontal;
            float iy = h / 2 + (dp(28) - h / 2) * vertical;
            int iconColor = active && compact ? state.tint() : Color.WHITE;
            if (state.state() == 0) iconColor = 0xff99a3ae;
            if (state.icon() != null) {
                state.icon().setTint(iconColor);
                state.icon().setBounds(Math.round(ix - iconSize / 2), Math.round(iy - iconSize / 2),
                        Math.round(ix + iconSize / 2), Math.round(iy + iconSize / 2));
                state.icon().draw(canvas);
            } else {
                text.setColor(iconColor);
                text.setTextSize(iconSize);
                text.setTypeface(Typeface.DEFAULT);
                text.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(state.glyph(), ix, iy - (text.ascent() + text.descent()) / 2, text);
            }
        }

        private void drawText(Canvas canvas, CharSequence content, float left, float baseline, float maxWidth,
                              float size, int color, Typeface font) {
            if (TextUtils.isEmpty(content) || maxWidth <= 0) return;
            text.setColor(color);
            text.setTextSize(size);
            text.setTypeface(font);
            text.setTextAlign(Paint.Align.LEFT);
            CharSequence line = TextUtils.ellipsize(content, text, maxWidth, TextUtils.TruncateAt.END);
            canvas.drawText(line, 0, line.length(), left, baseline, text);
        }

        private void drawRemoveHandle(Canvas canvas) {
            if (!source.removable()) return;
            android.graphics.drawable.Drawable stock = stockRemoveIcon();
            if (stock != null) {
                // SystemUI's own editor "−" (oplus_ic_qs_customizer_remove at qs_edit_tile_add_remove_icon_size),
                // centred where the touch target is.
                int half = removeIconSize / 2;
                stock.setBounds(dp(10) - half, dp(10) - half, dp(10) - half + removeIconSize, dp(10) - half + removeIconSize);
                stock.draw(canvas);
                return;
            }
            paint.setColor(0xffe6edf9);
            canvas.drawCircle(dp(10), dp(10), dp(9), paint);
            paint.setColor(0xff304258);
            paint.setStrokeWidth(dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(dp(6), dp(10), dp(14), dp(10), paint);
        }
    }
}
