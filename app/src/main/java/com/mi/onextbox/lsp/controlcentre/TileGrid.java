package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Path;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.ViewOutlineProvider;
import android.widget.TextView;
import android.util.TypedValue;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import android.view.animation.DecelerateInterpolator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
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
    private static final long DROP_DWELL_MS = 70;
    private static final long EDGE_PAGE_DELAY_MS = 420;
    private static final float HOVER_RADIUS = .34f;
    private static final float PREVIEW_RELEASE_RADIUS = .49f;
    private final Map<String, TileView> tiles = new LinkedHashMap<>();
    private GridPreferences preferences;
    private final Consumer<String> remove;
    private final BooleanSupplier isDeviceLocked;
    private final Runnable requestUnlock;
    private boolean locked;
    private final ResizeSpring.Api springApi;
    private final NativeReflow reflow;
    private final Object itemAnimator;
    private final Runnable finishResize = this::finishResize;
    private final Runnable turnDragPage = this::turnDragPage;
    private final Runnable previewOccupiedDrop = this::previewOccupiedDrop;
    private final Runnable settleDragMagnet = this::settleDragMagnet;
    private final List<TileView> views = new ArrayList<>();
    private final List<TileLayout.Cell> occupied = new ArrayList<>();
    private final Paint emptyCell = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF moveFrame = new RectF();
    private final RenderEffect[] dragBlur = new RenderEffect[9];
    private final Set<TileLayout.Cell> manuallyPlaced = new HashSet<>();
    private final boolean[] joinedRows = new boolean[TileLayout.MAX_SAVED_ROWS];
    private final int gap;
    private static final float SMALL_LABEL_BASELINE_DP = 9;
    private static final float SMALL_LABEL_SIZE_SP = 8;
    private static final String STOCK_TILE_UI = "com.oplus.systemui.plugins.qs.customize.view.tile.";
    // ColorOS 순정 1×1 타일 이름 뷰(QsLabelView)와 그 치수
    private Constructor<?> stockLabel;
    private Method stockLabelText;
    private int tileNameTextSize, tileNameLineHeight, tileNameTop;
    private boolean tileNames = true;
    private static final float TILE_NAME_SLACK_DP = 4;
    private final int resizeOvertravel;
    private final int touchSlop;
    private final RectF resizeStart = new RectF();
    private final RectF dragStart = new RectF();
    private final Map<TileLayout.Span, List<TileLayout.Cell>> resizeChoices = new LinkedHashMap<>();
    private boolean editing;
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
    private float dragSpeed, lastFingerX, lastFingerY;
    private long lastFingerTime, lastFingerMotion;
    private int dragPageDirection;
    private float hoverDx, hoverDy;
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

    private record FullWidthResize(TileView tile, TileLayout.Span previousSize,
                                   List<TileLayout.Cell> before, List<TileLayout.Cell> after) {}

    TileGrid(Context context, GridPreferences preferences, Consumer<String> remove,
             ResizeSpring.Api springApi, NativeReflow reflow, Object itemAnimator,
             BooleanSupplier isDeviceLocked, Runnable requestUnlock) {
        super(context);
        this.preferences = preferences;
        this.remove = remove;
        this.isDeviceLocked = isDeviceLocked;
        this.requestUnlock = requestUnlock;
        this.springApi = springApi;
        this.reflow = reflow;
        this.itemAnimator = itemAnimator;
        gap = dp(12);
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
        // 펼친 폴더 안에서 타일을 지우면 목록이 다시 오므로, 끝난 뒤 같은 폴더를 바로 다시 펼친다.
        String reopen = openFolder != null && !openFolder.closing && gesture == null
                ? openFolder.folder.source.id() : null;
        closeFolder();
        Map<String, TileSource> incoming = new LinkedHashMap<>();
        for (TileSource source : sources) incoming.put(source.id(), source);
        if (!new ArrayList<>(tiles.keySet()).equals(new ArrayList<>(incoming.keySet()))) {
            cancelGesture();
        }
        for (String id : List.copyOf(tiles.keySet())) {
            TileView old = tiles.get(id);
            if (incoming.get(id) != old.source) {
                if (old == gesture) cancelGesture();
                if (openFolder != null && openFolder.members.contains(old)) closeFolder();
                old.stop();
                old.cancelMotion();
                old.releaseNativeView();
                if (old.getParent() instanceof ViewGroup parent) parent.removeView(old);
                for (List<TileView> members : folderMembers.values()) members.remove(old);
                old.owner = null;
                tiles.remove(id);
            }
        }
        for (TileSource source : sources) {
            if (tiles.containsKey(source.id())) continue;
            TileView view = new TileView(source);
            tiles.put(source.id(), view);
            addView(view);
            if (listening) view.start();
        }
        views.clear();
        for (String id : preferences.legacyOrder()) {
            TileView view = tiles.get(id);
            if (view != null && !views.contains(view)) views.add(view);
        }
        for (TileSource source : sources) {
            TileView view = tiles.get(source.id());
            if (!views.contains(view)) views.add(view);
        }
        // 혹시 숨겨진 채 남은 타일이 없게 투명도를 되돌린다.
        for (TileView view : tiles.values()) {
            if (view != gesture && view.getAlpha() < 1f) {
                view.animate().cancel();
                view.setAlpha(1f);
            }
        }
        // 폴더에 들어 있는 타일은 views에서 빼고 폴더 타일로 대신한다.
        restoreFolders();
        views.sort(java.util.Comparator.comparing(view -> view.cell == null));
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        for (TileView view : views) {
            sizes.add(view.cell == null ? view.initialSize : view.cell.span());
            positions.add(view.cell == null ? preferences.position(view.source.id()) : view.cell.position());
        }
        List<TileLayout.Cell> restored = layout.restore(sizes, positions);
        for (int i = 0; i < views.size(); i++) views.get(i).cell = restored.get(i);
        if (views.isEmpty()) occupied.clear();
        else saveLayout();
        saveFolders();
        requestLayout();
        if (reopen != null) {
            TileView folder = folderViews.get(reopen);
            if (folder != null && views.contains(folder)
                    && folderMembers.getOrDefault(folder, List.of()).size() >= 2) openFolder(folder, true);
        }
    }

    private TileLayout.Span savedSize(TileSource source, TileLayout.Span fallback) {
        return source instanceof NativePluginTile
                ? preferences.pluginSize(source.id(), fallback)
                : preferences.size(source.id(), fallback);
    }

    void refreshPluginHosts(boolean mounted, boolean stockEditing) {
        for (TileView view : views) {
            if (view.source instanceof NativePluginTile plugin) {
                plugin.refresh(view.nativeView, mounted, stockEditing);
            }
        }
    }

    void setProfile(TileLayout layout, GridPreferences preferences) {
        cancelGesture();
        lastFullWidthResize = null;
        this.layout = layout;
        this.preferences = preferences;
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        for (TileView view : views) {
            sizes.add(view.source.allowedSize(savedSize(view.source, view.initialSize)));
            positions.add(preferences.position(view.source.id()));
            view.manuallyPlaced = preferences.manuallyPlaced(view.source.id());
        }
        List<TileLayout.Cell> restored = layout.restore(sizes, positions);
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

    void setListening(boolean enabled) {
        if (listening == enabled) return;
        listening = enabled;
        if (!enabled) {
            cancelGesture();
            closeFolder();
        }
        for (TileView view : tiles.values()) {
            if (enabled) view.start(); else view.stop();
        }
        for (TileView folder : folderViews.values()) {
            if (enabled) folder.start(); else folder.stop();
        }
    }

    // 편집 중 순정 "타일 추가" 목록: 스크롤되는 위아래 가장자리를 딱 잘리지 않고 서서히 흐려지게 한다.
    private android.view.ViewTreeObserver.OnGlobalLayoutListener addSheetWatcher;
    private View addSheetRoot;
    private boolean addSheetScanPosted;
    private final Runnable scanAddSheet = () -> {
        addSheetScanPosted = false;
        if (editing && addSheetRoot != null) softenScrollingEdges(addSheetRoot);
    };

    private void watchAddSheet(boolean enabled) {
        if (addSheetWatcher != null && addSheetRoot != null) {
            addSheetRoot.getViewTreeObserver().removeOnGlobalLayoutListener(addSheetWatcher);
        }
        addSheetWatcher = null;
        addSheetRoot = null;
        removeCallbacks(scanAddSheet);
        addSheetScanPosted = false;
        if (!enabled) return;
        addSheetRoot = getRootView();
        addSheetWatcher = () -> {
            if (addSheetScanPosted) return;
            addSheetScanPosted = true;
            postDelayed(scanAddSheet, 250);
        };
        addSheetRoot.getViewTreeObserver().addOnGlobalLayoutListener(addSheetWatcher);
        postDelayed(scanAddSheet, 400);
    }

    private void softenScrollingEdges(View view) {
        if (view == this || view.getVisibility() != VISIBLE) return;
        if (view instanceof ViewGroup group) {
            String name = view.getClass().getName();
            boolean list = name.contains("RecyclerView") || name.contains("ScrollView")
                    || view instanceof android.widget.AbsListView;
            if (list && !view.isVerticalFadingEdgeEnabled()
                    && (view.canScrollVertically(1) || view.canScrollVertically(-1))) {
                view.setVerticalFadingEdgeEnabled(true);
                view.setFadingEdgeLength(Math.round(dp(36)));
                view.invalidate();
            }
            for (int i = 0; i < group.getChildCount(); i++) softenScrollingEdges(group.getChildAt(i));
        }
    }

    void setEditing(boolean enabled) {
        if (editing == enabled) return;
        cancelGesture();
        editing = enabled;
        watchAddSheet(enabled);
        if (openFolder != null) {
            // 펼친 상태에서 편집으로 바뀌면 닫지 않고 그대로 편집(− 표시, 끌어서 빼기)으로 전환한다.
            openFolder.requestLayout();
            openFolder.invalidate();
        }
        List<TileView> everything = new ArrayList<>(tiles.values());
        everything.addAll(folderViews.values());
        for (TileView view : everything) {
            boolean inFolder = view.owner != null;
            if (!enabled) view.cancelMotion();
            view.updateAccessibility();
            view.grip.setVisibility(enabled && !inFolder && !isFolder(view) ? VISIBLE : INVISIBLE);
            view.removeHandle.setVisibility(enabled && (!inFolder || view.expanded) && view.source.removable()
                    ? VISIBLE : GONE);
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
        if (locked) cancelGesture();
        for (TileView view : views) view.updateAccessibility();
    }

    boolean hasTiles() {
        return !views.isEmpty();
    }

    void dispose() {
        watchAddSheet(false);
        removeCallbacks(restoreAncestorClipping);
        lifted = null;
        restoreAncestorClipping();
        setListening(false);
        closeFolder();
        List<TileView> everything = new ArrayList<>(tiles.values());
        everything.addAll(folderViews.values());
        for (TileView view : everything) {
            view.cancelMotion();
            view.pageContent.animate().cancel();
            view.releaseNativeView();
            // ColorOS can hold the native animation target until its next swipe.
            view.verticalContent.removeAllViews();
            view.pageContent.removeView(view.verticalContent);
        }
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = MeasureSpec.getSize(heightSpec);
        int panelWidth = getParent() instanceof Pager pager ? pager.panelWidth() : width;
        // Cover the full distance a trailing row can move into either outside gutter.
        int pageGap = (int) Math.ceil(Pager.maximumPageLag(width)) + Math.max(0, panelWidth - width) + dp(4);
        pageStep = Math.max(1, width + pageGap);
        int across = (width - getPaddingLeft() - getPaddingRight() - gap * (layout.columns - 1)) / layout.columns;
        int down = (height - getPaddingTop() - getPaddingBottom() - Pager.indicatorSpace(this)
                - gap * (layout.rowsPerPage - 1)) / layout.rowsPerPage;
        unit = Math.max(1, Math.min(across, down));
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
            view.destination.set(x, y, x + w, y + h);
            if (view != gesture) {
                view.syncRenderer(cell.span());
                view.applyCompactInset();
                view.updateTileName();
                view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            } else {
                view.updateTileName();
            }
            rows = Math.max(rows, cell.row() + cell.span().rows());
            if (cell.span().rows() == 2) joinedRows[cell.row()] = true;
        }
        contentRows = rows;
        // 폴더 안 타일은 1×1로 렌더링하고 크기는 폴더가 정한다.
        for (List<TileView> members : folderMembers.values()) {
            for (TileView member : members) {
                member.syncRenderer(TileLayout.Span.SMALL);
                member.applyCompactInset();
                ViewGroup.LayoutParams params = member.getLayoutParams();
                if (params != null && (params.width != unit || params.height != unit)) {
                    params.width = unit;
                    params.height = unit;
                    member.setLayoutParams(params);
                }
            }
        }
        if (openFolder != null && openFolder.getParent() == this) {
            openFolder.measure(MeasureSpec.makeMeasureSpec(Math.max(1, width), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.max(1, height), MeasureSpec.EXACTLY));
        }
        int savedRows = Math.max(rows, TileLayout.bottomRow(occupied));
        int visibleRows = editing ? Math.min(TileLayout.MAX_SAVED_ROWS, savedRows + 1) : savedRows;
        pageCount = Math.max(1, (visibleRows + layout.rowsPerPage - 1) / layout.rowsPerPage);
        setMeasuredDimension(pageOffset(pageCount - 1) + width, height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        for (TileView view : views) {
            if (view != gesture) view.place(view.destination, animateLayout);
        }
        animateLayout = false;
        if (openFolder != null && openFolder.getParent() == this) {
            int page = getParent() instanceof Pager pager ? pager.currentPage() : 0;
            int x = pageOffset(page);
            openFolder.layout(x, 0, x + openFolder.getMeasuredWidth(), openFolder.getMeasuredHeight());
        }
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
    private int pageOffset(int page) { return page * pageStep; }
    private int cellLeft(TileLayout.Cell cell) { return pageOffset(layout.page(cell)) + gridLeft + cell.column() * pitch(); }
    private int cellTop(TileLayout.Cell cell) { return getPaddingTop() + layout.pageRow(cell) * pitch(); }
    private int spanPixels(int span) { return span * pitch() - gap; }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private float sp(float value) { return value * getResources().getDisplayMetrics().scaledDensity; }

    PanelAnimation.SwipeTargets horizontalTargets(int page, Predicate<String> inLowerPanel) {
        List<TileView> visible = new ArrayList<>();
        for (TileView view : views) {
            if (layout.page(view.cell) == page && view.isAttachedToWindow()
                    && view.getWidth() > 0 && view.getHeight() > 0
                    && view.getVisibility() == VISIBLE) visible.add(view);
        }
        visible.sort(Comparator.comparingInt(TileView::getTop).thenComparingInt(TileView::getLeft));
        List<View> all = new ArrayList<>(visible.size());
        List<View> trailing = new ArrayList<>();
        for (TileView view : visible) {
            all.add(view.verticalContent);
            if (inLowerPanel.test(view.source.id())) trailing.add(view.verticalContent);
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
        // 끄는(크기 조절하는) 타일은 Pager가 잘라내기 바깥에서 맨 위에 따로 그린다.
        if (!liftedPass && ((child == lifted && liftsGesture()) || (child == liftedFolder && liftsChild(liftedFolder)))) {
            return false;
        }
        if (!(child instanceof TileView tile) || tile.cell == null) return super.drawChild(canvas, child, drawingTime);
        return (nativeSwipePage < 0 || layout.page(tile.cell) == nativeSwipePage)
                && super.drawChild(canvas, child, drawingTime);
    }

    private final List<Runnable> clipRestorers = new ArrayList<>();
    private final Runnable restoreAncestorClipping = this::restoreAncestorClipping;
    private static final long CLIP_RESTORE_DELAY_MS = 450;
    private boolean liftedPass;
    private View lifted;

    // 펼친 폴더 카드: 타일 영역보다 넓어서(와이파이 상세 카드처럼) 페이지 잘라내기 바깥에서 그린다.
    private View liftedFolder;

    private boolean liftsGesture() {
        return liftsChild(lifted);
    }

    private boolean liftsChild(View child) {
        return child != null && child.getParent() == this && getParent() instanceof Pager;
    }

    void drawLiftedTile(Canvas canvas, long drawingTime) {
        boolean folder = liftsChild(liftedFolder), tile = liftsGesture();
        if (!folder && !tile) return;
        liftedPass = true;
        try {
            if (folder) super.drawChild(canvas, liftedFolder, drawingTime);
            if (tile && lifted != liftedFolder) super.drawChild(canvas, lifted, drawingTime);
        } finally {
            liftedPass = false;
        }
    }

    private void liftFolder(View panel) {
        removeCallbacks(restoreAncestorClipping);
        liftedFolder = panel;
        if (clipRestorers.isEmpty()) {
            ViewParent parent = getParent();
            while (parent instanceof ViewGroup group) {
                unclip(group);
                parent = group.getParent();
            }
        }
        invalidate();
        if (getParent() instanceof View parentView) parentView.invalidate();
    }

    // 끌거나 크기를 바꾸는 타일이 패널 테두리 밖으로 나가도 보이도록 상위 뷰들의 잘라내기를 잠시 끈다.
    private void releaseAncestorClipping() {
        removeCallbacks(restoreAncestorClipping);
        lifted = gesture;
        invalidate();
        if (getParent() instanceof View parentView) parentView.invalidate();
        if (!clipRestorers.isEmpty()) return;
        ViewParent parent = getParent();
        while (parent instanceof ViewGroup group) {
            unclip(group);
            parent = group.getParent();
        }
    }

    private void unclip(ViewGroup group) {
        boolean children = group.getClipChildren();
        boolean padding = group.getClipToPadding();
        boolean outline = group.getClipToOutline();
        Rect bounds = group.getClipBounds();
        if (!children && !padding && !outline && bounds == null) return;
        group.setClipChildren(false);
        group.setClipToPadding(false);
        group.setClipToOutline(false);
        group.setClipBounds(null);
        group.invalidate();
        clipRestorers.add(() -> {
            group.setClipChildren(children);
            group.setClipToPadding(padding);
            group.setClipToOutline(outline);
            group.setClipBounds(bounds);
            group.invalidate();
        });
    }

    private void restoreAncestorClipping() {
        if (gesture != null || openFolder != null) return;
        for (int i = clipRestorers.size() - 1; i >= 0; i--) {
            try {
                clipRestorers.get(i).run();
            } catch (RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Unable to restore panel clipping", error);
            }
        }
        clipRestorers.clear();
        lifted = null;
        invalidate();
        if (getParent() instanceof View parentView) parentView.invalidate();
    }

    private void updatePageAccessibility(int page) {
        for (TileView view : views) {
            int importance = layout.page(view.cell) == page
                    ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS;
            if (view.getImportantForAccessibility() != importance) view.setImportantForAccessibility(importance);
        }
    }

    private void applyPageLag(float lag) {
        for (TileView view : views) {
            float row = layout.pageRow(view.cell) / (float) (layout.rowsPerPage - 1);
            view.pageContent.setTranslationX(lag * (.35f + .65f * row));
        }
    }

    private record IndicatorPose(float bottom, float alpha, float horizontal) {}

    private IndicatorPose indicatorPose(int page) {
        TileView bottom = null;
        for (TileView view : views) {
            if (layout.page(view.cell) == page && (bottom == null || view.getBottom() > bottom.getBottom())) bottom = view;
        }
        if (bottom == null) {
            return new IndicatorPose(getPaddingTop() + spanPixels(layout.rowsPerPage), 1, 0);
        }
        View row = bottom.verticalContent;
        float edge = bottom.getBottom() + bottom.getTranslationY() + row.getTranslationY()
                + (row.getScaleY() - 1) * (row.getHeight() - row.getPivotY());
        return new IndicatorPose(edge, row.getTransitionAlpha(), row.getTranslationX());
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (openFolder != null) return false;
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return gesture != null;
        if (gesture != null) cancelGesture();
        if (!editing || isDeviceLocked.getAsBoolean()) return false;
        TileView view = at(event.getX(), event.getY());
        if (view == null) return false;
        gesture = view;
        releaseAncestorClipping();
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
        resizing = !isFolder(view) && view.grip.hit(x, y);
        removing = view.source.removable() && Math.hypot(x - dp(10), y - dp(10)) <= dp(15);
        resizeStart.set(view.getLeft(), view.getTop(), view.getRight(), view.getBottom());
        dragStart.set(resizeStart);
        snap = view.cell.span();
        lockGesture(true);
        if (resizing || removing) {
            view.setTranslationZ(dp(8));
        }
        view.invalidate();
        if (resizing) {
            view.grip.setDragging(true);
            minWidth = maxWidth = spanPixels(snap.columns());
            minHeight = maxHeight = spanPixels(snap.rows());
            List<float[]> stops = new ArrayList<>();
            for (TileLayout.Span size : view.source.resizeSizes()) {
                if (!fits(view, size)) continue;
                List<TileLayout.Cell> layout = size.equals(snap) ? occupied : resizePlacement(view, size);
                if (layout == null) continue;
                int width = spanPixels(size.columns()), height = spanPixels(size.rows());
                minWidth = Math.min(minWidth, width);
                maxWidth = Math.max(maxWidth, width);
                minHeight = Math.min(minHeight, height);
                maxHeight = Math.max(maxHeight, height);
                resizeChoices.put(size, layout);
                stops.add(new float[]{width, height});
            }
            if (springApi != null) {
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
        float x = event.getX(index), y = event.getY(index);
        float dx = x - downX, dy = y - downY;
        boolean dragged = Math.hypot(dx, dy) > touchSlop;
        if (action == MotionEvent.ACTION_MOVE) {
            if (!resizing && !removing) updateDragSpeed(event);
            if (resizing) {
                resizeMoved |= dragged;
                updateSizeTarget(view, dx, dy);
                float travelX, travelY;
                if (view.source instanceof NativePluginTile && minWidth < maxWidth) {
                    travelX = resistedSize(resizeStart.width() + dx, minWidth, maxWidth) - resizeStart.width();
                    travelY = 0;
                } else {
                    travelX = resistedTravel(dx, resizeStart.width(), spanPixels(snap.columns()));
                    travelY = resistedTravel(dy, resizeStart.height(), spanPixels(snap.rows()));
                }
                if (spring == null || !spring.follow(event, travelX - dx, travelY - dy)) {
                    drawDirectResizeFrame(view, travelX, travelY);
                }
            } else if (!removing && (moving || dragged)) {
                if (!moving) {
                    view.setTranslationZ(dp(8));
                    view.animateDragScale(1.08f);
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                }
                moving = true;
                view.updateTileName();
                dragDx = dx;
                dragDy = dy;
                moveDragTile(view);
                scheduleDragPage(x);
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
                remove.accept(view.source.id());
            } else if (moving) {
                commitDrop(view, dx, dy);
            } else if (!dragged && isFolder(view)) {
                cancelGesture();
                openFolder(view);
                return true;
            }
            cancelGesture();
        }
        return true;
    }

    private boolean settleResize(MotionEvent event) {
        settling = true;
        pointer = -1;
        if (spring == null || !spring.settle(event, spanPixels(snap.columns()), spanPixels(snap.rows()))) {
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
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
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
        // 중간 크기(3칸)가 없는 플러그인 카드는 두 크기 사이를 짧은 구간에서 빠르게 넘어간다.
        // 어정쩡한 폭에서 카드가 축소돼 보이거나 손잡이가 허공에 뜨는 일을 줄인다.
        if (view.source instanceof NativePluginTile && minWidth < maxWidth) {
            width = stepBetweenSizes(width, minWidth, maxWidth);
        }
        float targetWidth = spanPixels(snap.columns()), targetHeight = spanPixels(snap.rows());
        boolean vacated = (targetWidth >= resizeStart.width() || width <= targetWidth + gap / 2f)
                && (targetHeight >= resizeStart.height() || height <= targetHeight + gap / 2f);
        setPreview(vacated ? resizeTargetLayout : null);
        float widthProgress = (width - unit) / pitch();
        float heightProgress = (height - unit) / pitch();
        float widthPhase = widthProgress <= 1 ? widthProgress : (widthProgress - 1) / 2;
        float blur = Math.max(transitionPeak(widthPhase), transitionPeak(heightProgress));
        if (view.source instanceof NativeWidgets.Slider && view.nativeView != null) {
            view.source.resizeView(view.nativeView, snap);
        }
        if (minWidth < maxWidth && view.source instanceof NativePluginTile plugin) {
            plugin.previewResize(view.nativeView, width, minWidth, maxWidth, view.cell.span());
        }
        view.blendResize(widthProgress, heightProgress, Math.round(blur * (dragBlur.length - 1)));
        moveFrame.set(resizeStart.left, resizeStart.top, resizeStart.left + width, resizeStart.top + height);
        view.place(moveFrame, false);
        view.placeActiveBadge();
    }

    /** 두 크기 사이 구간의 가운데 40%에서만 폭이 바뀌고, 나머지는 각 크기에 머문다. */
    private static float stepBetweenSizes(float width, float min, float max) {
        if (width <= min || width >= max) return width;
        float t = (width - min) / (max - min);
        float e = clampedProgress((t - .3f) / .4f);
        return min + (max - min) * e * e * (3 - 2 * e);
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
        float y = (dragStart.top + dy - getPaddingTop()) / pitch();
        int lastColumn = layout.columns - view.cell.span().columns();
        int lastRow = layout.rowsPerPage - view.cell.span().rows();
        if (x < -.85f || x > lastColumn + .85f || y < -.75f || y > lastRow + .75f) return null;
        int column = Math.max(0, Math.min(lastColumn, Math.round(x)));
        int row = page * layout.rowsPerPage + Math.max(0, Math.min(lastRow, Math.round(y)));
        TileLayout.Cell candidate = new TileLayout.Cell(new TileLayout.Position(column, row), view.cell.span());
        return layout.isWithinGrid(candidate) ? candidate : null;
    }

    private void moveDragTile(TileView view) {
        TileLayout.Cell target = findDrop(view, dragDx, dragDy);
        placeDraggedTile(view, target);
        removeCallbacks(settleDragMagnet);
        if (target != null && dragSpeed > .002f) postOnAnimation(settleDragMagnet);
        // 다른 1×1 타일 가운데나 폴더 위에 있으면 밀어내지 않고, 잠깐 뒤 폴더로 묶을 준비를 한다.
        updateMergeTarget(view);
        if (mergeTarget != null) {
            removeCallbacks(previewOccupiedDrop);
            setPreview(null);
            hoverCell = null;
            dropCell = null;
            invalidate();
            return;
        }
        // 칸 경계에서 손가락이 조금 흔들려도 미리보기가 왔다 갔다 하지 않도록 지금 칸을 유지한다.
        if (hoverCell != null && !Objects.equals(target, hoverCell)
                && nearDrop(hoverCell, dragDx, dragDy, PREVIEW_RELEASE_RADIUS)) {
            target = hoverCell;
        }
        if (Objects.equals(target, hoverCell)) {
            invalidate();
            return;
        }
        removeCallbacks(previewOccupiedDrop);
        hoverCell = target;
        dropCell = null;
        if (target == null || target.equals(view.cell)) {
            setPreview(null);
        } else if (layout.isFree(target, occupied, view.cell)) {
            setPreview(null);
            dropCell = target;
        } else {
            // 다른 타일 위에 올라가면 잠깐 뒤 그 타일들을 크기에 맞게 밀어내 자리를 비운다.
            // 폴더로 묶을 수 있는 타일 위라면 가운데까지 갈 시간을 주려고 더 오래 기다린다.
            postDelayed(previewOccupiedDrop, mergeableAt(view, target) ? MERGEABLE_DWELL_MS : DROP_DWELL_MS);
        }
        invalidate();
    }

    private void updateDragSpeed(MotionEvent event) {
        long elapsed = event.getEventTime() - lastFingerTime;
        if (elapsed <= 0) return;
        float x = event.getRawX(), y = event.getRawY();
        float speed = (float) Math.hypot(x - lastFingerX, y - lastFingerY) / (pitch() * elapsed);
        if (speed > .0001f) lastFingerMotion = event.getEventTime();
        dragSpeed += (speed - dragSpeed) * Math.min(1, elapsed / 32f);
        lastFingerX = x;
        lastFingerY = y;
        lastFingerTime = event.getEventTime();
    }

    private void settleDragMagnet() {
        if (!moving || gesture == null) return;
        TileLayout.Cell target = findDrop(gesture, dragDx, dragDy);
        if (target == null) return;
        placeDraggedTile(gesture, target);
        if (SystemClock.uptimeMillis() - lastFingerMotion < 140) postOnAnimation(settleDragMagnet);
    }

    private void placeDraggedTile(TileView view, TileLayout.Cell target) {
        moveFrame.set(dragStart);
        moveFrame.offset(dragDx, dragDy);
        if (target != null) {
            float x = cellLeft(target) - moveFrame.left;
            float y = cellTop(target) - moveFrame.top;
            float distance = (float) Math.hypot(x, y) / pitch();
            float speed = dragSpeed * (1 - clampedProgress((SystemClock.uptimeMillis() - lastFingerMotion - 25) / 100f));
            float slow = 1 - blendProgress((speed - .0012f) / .0038f);
            float pull = slow * (1 - blendProgress((distance - .12f) / .43f));
            moveFrame.offset(x * pull, y * pull);
        }
        view.place(moveFrame, false);
    }

    private void clearDropHover() {
        removeCallbacks(previewOccupiedDrop);
        hoverCell = null;
    }

    private boolean nearDrop(TileLayout.Cell target, float dx, float dy, float radius) {
        float x = cellLeft(target);
        float y = cellTop(target);
        return Math.hypot(dragStart.left + dx - x, dragStart.top + dy - y) <= pitch() * radius;
    }

    private void previewOccupiedDrop() {
        if (!moving || gesture == null || hoverCell == null || mergeTarget != null) return;
        List<TileLayout.Cell> displaced = layout.afterMove(occupied, gesture.cell, hoverCell);
        if (displaced == null) {
            Log.w(ControlCentreModule.TAG, "No room to move " + gesture.source.id() + " to " + hoverCell
                    + " (tracked=" + occupied.contains(gesture.cell) + ")");
            return;
        }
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

    private void commitDrop(TileView view, float dx, float dy) {
        if (mergeTarget != null) {
            TileView target = mergeTarget;
            boolean ready = mergeReady;
            clearMergeTarget();
            if (ready) mergeInto(target, view);
            return;
        }
        TileLayout.Cell target = hoverCell != null ? hoverCell : findDrop(view, dx, dy);
        if (target == null || target.equals(view.cell)) return;
        if (layout.isFree(target, occupied, view.cell)) {
            view.cell = target;
        } else {
            List<TileLayout.Cell> placement = target.equals(dropCell) && previewLayout != null
                    ? previewLayout : layout.afterMove(occupied, view.cell, target);
            if (placement == null) {
                Log.w(ControlCentreModule.TAG, "Drop rejected for " + view.source.id() + " at " + target);
                return;
            }
            for (int i = 0; i < views.size(); i++) views.get(i).cell = placement.get(i);
        }
        view.manuallyPlaced = true;
        saveLayout();
    }

    private void scheduleDragPage(float x) {
        if (!(getParent() instanceof Pager pager)) return;
        float viewportX = x - pager.getScrollX();
        int direction = viewportX < dp(32) ? -1 : viewportX > pager.getWidth() - dp(32) ? 1 : 0;
        if (direction == dragPageDirection) return;
        removeCallbacks(turnDragPage);
        dragPageDirection = direction;
        if (direction != 0) postDelayed(turnDragPage, EDGE_PAGE_DELAY_MS);
    }

    private void turnDragPage() {
        if (!moving || gesture == null || !(getParent() instanceof Pager pager)) return;
        int previous = pager.getScrollX();
        if (!pager.showPage(pager.currentPage() + dragPageDirection, false)) return;
        dragDx += pager.getScrollX() - previous;
        clearDropHover();
        setPreview(null);
        moveDragTile(gesture);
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
        removeCallbacks(previewOccupiedDrop);
        removeCallbacks(settleDragMagnet);
        clearMergeTarget();
        if (settling) changeSize(view, snap);
        if (spring != null) {
            spring.close();
            spring = null;
        }
        view.grip.setDragging(false);
        if (resizing) view.finishResizeVisual();
        if (moving) view.animateDragScale(1f);
        view.setTranslationZ(0);
        gesture = null;
        pointer = -1;
        moving = resizing = resizeMoved = removing = settling = false;
        previewLayout = null;
        resizeTargetLayout = null;
        resizeChoices.clear();
        hoverCell = null;
        dropCell = null;
        animateLayout = true;
        lockGesture(false);
        // 제자리로 돌아가는 애니메이션이 끝난 뒤 원래 잘라내기를 되돌린다.
        removeCallbacks(restoreAncestorClipping);
        postDelayed(restoreAncestorClipping, CLIP_RESTORE_DELAY_MS);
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

    // ---- 폴더 (홈 화면 폴더처럼 1×1 타일을 2×2 칸에 묶는다) ------------------------------------

    private static final long MERGE_DWELL_MS = 380;
    // 묶을 수 있는 타일 위에서는 밀어내기 전에 이만큼 기다린다(가운데로 가면 폴더로 묶임).
    private static final long MERGEABLE_DWELL_MS = 420;
    private static final int FOLDER_BIG = 4;
    private static final int FOLDER_VISIBLE = 7;
    private final Map<String, TileView> folderViews = new LinkedHashMap<>();
    private final Map<TileView, List<TileView>> folderMembers = new java.util.HashMap<>();
    private final Runnable armMerge = this::armMerge;
    private TileView mergeTarget;
    private boolean mergeReady;
    private FolderPanel openFolder;

    private final class FolderSource implements TileSource {
        private final String id;

        FolderSource(String id) {
            this.id = id;
        }

        @Override public String id() { return id; }
        @Override public TileLayout.Span defaultSize() { return TileLayout.Span.LARGE; }
        @Override public TileLayout.Span allowedSize(TileLayout.Span proposed) { return TileLayout.Span.LARGE; }
        @Override public List<TileLayout.Span> resizeSizes() { return List.of(TileLayout.Span.LARGE); }
        @Override public boolean removable() { return false; }
        @Override public void stop() {}

        @Override public void start(Consumer<TileSource.State> observer) {
            observer.accept(new TileSource.State(localized("Folder", "Папка", "폴더"), "", null, null, 0, 1, false, false));
        }

        @Override public void click(View view) {
            TileView folder = folderViews.get(id);
            if (folder != null) openFolder(folder);
        }
    }

    private boolean isFolder(TileView view) {
        return view != null && view.source instanceof FolderSource;
    }

    private TileView createFolderView(String id) {
        TileView folder = new TileView(new FolderSource(id));
        folderViews.put(id, folder);
        folderMembers.put(folder, new ArrayList<>());
        addView(folder);
        folder.grip.setVisibility(INVISIBLE);
        if (listening) folder.start();
        return folder;
    }

    private String newFolderId() {
        int next = 1;
        while (folderViews.containsKey("folder:" + next)) next++;
        return "folder:" + next;
    }

    /** 타일을 폴더 안으로 옮긴다(그리드 배치 목록에서는 빠진다). */
    private void attachMember(TileView folder, TileView member) {
        member.cancelMotion();
        member.pageContent.animate().cancel();
        if (member.getParent() instanceof ViewGroup parent) parent.removeView(member);
        member.owner = folder;
        member.expanded = false;
        resetMemberTransforms(member);
        member.grip.setVisibility(INVISIBLE);
        member.removeHandle.setVisibility(GONE);
        int index = folder.verticalContent.indexOfChild(folder.caption);
        folder.verticalContent.addView(member, Math.max(0, index),
                new FrameLayout.LayoutParams(Math.max(1, unit), Math.max(1, unit)));
        member.applyCompactInset();
        member.updateTileName();
        member.updateAccessibility();
        // 다음 레이아웃까지 1×1 크기로 겹쳐 보이지 않게 바로 폴더 안 자리로 옮긴다.
        layoutFolderMembers(folder);
        folder.requestLayout();
    }

    /** 폴더에서 꺼내 그리드로 돌려놓는다. */
    private void detachMember(TileView member) {
        if (member.getParent() instanceof ViewGroup parent) parent.removeView(member);
        member.owner = null;
        member.expanded = false;
        resetMemberTransforms(member);
        member.setVisibility(VISIBLE);
        member.grip.setVisibility(editing ? VISIBLE : INVISIBLE);
        member.removeHandle.setVisibility(editing && member.source.removable() ? VISIBLE : GONE);
        addView(member);
        member.applyCompactInset();
        member.updateTileName();
        member.updateAccessibility();
    }

    private void resetMemberTransforms(TileView member) {
        member.setAlpha(1);
        if (member.tileNameHost != null) member.tileNameHost.setAlpha(1);
        member.setRenderEffect(null);
        member.setTranslationX(0);
        member.setTranslationY(0);
        member.setTranslationZ(0);
        member.setScaleX(1);
        member.setScaleY(1);
        member.pageContent.setScaleX(1);
        member.pageContent.setScaleY(1);
        member.pageContent.setTranslationX(0);
        member.verticalContent.setScaleX(1);
        member.verticalContent.setScaleY(1);
        member.verticalContent.setTranslationY(0);
        member.verticalContent.setTransitionAlpha(1);
    }

    /**
     * 폴더 안 배치: 4개 이하면 큰 원 4개, 5개 이상이면 큰 원 3개 + 오른쪽 아래 칸에 작은 원 4개.
     * 타일은 1×1 크기로 둔 채 크기·위치만 바꿔 순정 타일 뷰를 그대로 쓴다.
     */
    private void layoutFolderMembers(TileView folder) {
        List<TileView> members = folderMembers.get(folder);
        if (members == null || unit <= 0) return;
        float w = folder.getWidth();
        if (w <= 0) return;
        // 바깥 여백·원 사이 간격·작은 원 사이 간격을 모두 같은 값으로 둔다.
        float pad = w * .06f;
        float inner = pad;
        float big = (w - 2 * pad - inner) / 2f;
        boolean overflow = members.size() > FOLDER_BIG;
        float miniGap = inner;
        float mini = (big - miniGap) / 2f;
        for (int i = 0; i < members.size(); i++) {
            TileView member = members.get(i);
            if (member.getParent() != folder.verticalContent) continue;
            float x, y, size;
            if (!overflow || i < FOLDER_BIG - 1) {
                x = pad + (i % 2) * (big + inner);
                y = pad + (i / 2) * (big + inner);
                size = big;
            } else if (i < FOLDER_VISIBLE) {
                int k = i - (FOLDER_BIG - 1);
                x = pad + big + inner + (k % 2) * (mini + miniGap);
                y = pad + big + inner + (k / 2) * (mini + miniGap);
                size = mini;
            } else {
                member.setVisibility(INVISIBLE);
                continue;
            }
            member.setVisibility(VISIBLE);
            member.setPivotX(0);
            member.setPivotY(0);
            member.setScaleX(size / unit);
            member.setScaleY(size / unit);
            member.setTranslationX(x - member.getLeft());
            member.setTranslationY(y - member.getTop());
        }
    }

    /** 작은 원 4개가 있는 오른쪽 아래 칸(누르면 폴더가 펼쳐짐). */
    private boolean inFolderOverflow(TileView folder, float x, float y) {
        List<TileView> members = folderMembers.get(folder);
        return members != null && members.size() > FOLDER_BIG
                && x >= folder.getWidth() / 2f && y >= folder.getHeight() / 2f;
    }

    private Map<String, List<String>> folderIds() {
        Map<String, List<String>> saved = new LinkedHashMap<>();
        for (Map.Entry<String, TileView> entry : folderViews.entrySet()) {
            List<String> ids = new ArrayList<>();
            for (TileView member : folderMembers.getOrDefault(entry.getValue(), List.of())) ids.add(member.source.id());
            if (ids.size() >= 2) saved.put(entry.getKey(), ids);
        }
        return saved;
    }

    private void saveFolders() {
        preferences.saveFolders(folderIds());
    }

    /** 저장된 폴더를 지금 있는 타일로 다시 만든다. submit()에서 views를 만든 뒤 호출. */
    private void restoreFolders() {
        Map<String, List<String>> saved = preferences.folders();
        Set<TileView> claimed = new HashSet<>();
        Map<TileView, List<TileView>> wanted = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : saved.entrySet()) {
            List<TileView> members = new ArrayList<>();
            for (String id : entry.getValue()) {
                TileView member = tiles.get(id);
                if (member != null && !claimed.contains(member)) members.add(member);
            }
            if (members.size() < 2) continue;
            claimed.addAll(members);
            TileView folder = folderViews.get(entry.getKey());
            if (folder == null) folder = createFolderView(entry.getKey());
            wanted.put(folder, members);
        }
        // 없어진 폴더는 풀어서 남은 타일을 그리드로 돌린다.
        for (TileView folder : List.copyOf(folderViews.values())) {
            if (wanted.containsKey(folder)) continue;
            for (TileView member : folderMembers.getOrDefault(folder, List.of())) {
                if (member.owner == folder && tiles.containsValue(member)) detachMember(member);
            }
            removeFolderView(folder);
        }
        for (Map.Entry<TileView, List<TileView>> entry : wanted.entrySet()) {
            TileView folder = entry.getKey();
            List<TileView> members = folderMembers.get(folder);
            for (TileView old : List.copyOf(members)) {
                if (!entry.getValue().contains(old) && old.owner == folder && tiles.containsValue(old)) detachMember(old);
            }
            members.clear();
            members.addAll(entry.getValue());
            int index = -1;
            for (TileView member : members) {
                int at = views.indexOf(member);
                if (at >= 0 && (index < 0 || at < index)) index = at;
                views.remove(member);
                if (member.owner != folder || member.getParent() != folder.verticalContent) attachMember(folder, member);
            }
            if (!views.contains(folder)) views.add(Math.max(0, Math.min(index < 0 ? views.size() : index, views.size())), folder);
        }
    }

    private void removeFolderView(TileView folder) {
        if (openFolder != null && openFolder.folder == folder) closeFolder();
        folder.stop();
        folder.cancelMotion();
        views.remove(folder);
        panelMaterials.remove(folder);
        folderMembers.remove(folder);
        folderViews.values().remove(folder);
        if (folder.getParent() instanceof ViewGroup parent) parent.removeView(folder);
    }

    // ---- 끌어서 폴더 만들기·넣기 ----

    /** 끄는 1×1 타일이 다른 1×1 타일 가운데나 폴더 위에 있으면 그 대상을 돌려준다. */
    private TileView mergeCandidate(TileView dragged) {
        if (!(dragged.source instanceof NativeTile) || !TileLayout.Span.SMALL.equals(dragged.cell.span())) return null;
        float cx = dragStart.centerX() + dragDx;
        float cy = dragStart.centerY() + dragDy;
        for (TileView view : views) {
            if (view == dragged) continue;
            RectF frame = view.destination;
            if (isFolder(view)) {
                if (frame.contains(cx, cy)) return view;
            } else if (view.source instanceof NativeTile && TileLayout.Span.SMALL.equals(view.cell.span())
                    && Math.hypot(cx - frame.centerX(), cy - frame.centerY()) < pitch() * .38f) {
                return view;
            }
        }
        return null;
    }

    /** 끄는 타일이 놓일 칸에 폴더로 묶을 수 있는 타일(1×1 순정 타일이나 폴더)이 있는지. */
    private boolean mergeableAt(TileView dragged, TileLayout.Cell target) {
        if (target == null || !(dragged.source instanceof NativeTile)
                || !TileLayout.Span.SMALL.equals(dragged.cell.span())) return false;
        for (TileView view : views) {
            if (view == dragged || view.cell == null) continue;
            boolean overlaps = view.cell.column() < target.column() + target.span().columns()
                    && target.column() < view.cell.column() + view.cell.span().columns()
                    && view.cell.row() < target.row() + target.span().rows()
                    && target.row() < view.cell.row() + view.cell.span().rows();
            if (!overlaps) continue;
            if (isFolder(view)) return true;
            if (view.source instanceof NativeTile && TileLayout.Span.SMALL.equals(view.cell.span())) return true;
        }
        return false;
    }

    private void updateMergeTarget(TileView dragged) {
        TileView candidate = mergeCandidate(dragged);
        if (candidate == mergeTarget) return;
        removeCallbacks(armMerge);
        if (mergeTarget != null && mergeReady) mergeTarget.animateDragScale(1f);
        mergeTarget = candidate;
        mergeReady = false;
        if (candidate != null) postDelayed(armMerge, MERGE_DWELL_MS);
    }

    private void armMerge() {
        if (!moving || gesture == null || mergeTarget == null) return;
        mergeReady = true;
        mergeTarget.animateDragScale(isFolder(mergeTarget) ? 1.05f : 1.14f);
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    private void clearMergeTarget() {
        removeCallbacks(armMerge);
        if (mergeTarget != null && mergeReady) mergeTarget.animateDragScale(1f);
        mergeTarget = null;
        mergeReady = false;
    }

    /** 끈 타일을 대상 타일과 묶어 새 폴더를 만들거나, 대상 폴더에 넣는다. */
    private boolean mergeInto(TileView target, TileView dragged) {
        if (isFolder(target)) {
            List<TileView> members = folderMembers.get(target);
            if (members == null) return false;
            views.remove(dragged);
            members.add(dragged);
            attachMember(target, dragged);
            saveLayout();
            saveFolders();
            animateLayout = true;
            requestLayout();
            return true;
        }
        int index = views.indexOf(target);
        if (index < 0) return false;
        TileView folder = createFolderView(newFolderId());
        folder.cell = target.cell;
        folder.manuallyPlaced = true;
        views.set(index, folder);
        views.remove(dragged);
        folderMembers.get(folder).addAll(List.of(target, dragged));
        attachMember(folder, target);
        attachMember(folder, dragged);
        saveLayout();
        List<TileLayout.Cell> grown = layout.afterResize(occupied, folder.cell, TileLayout.Span.LARGE, manuallyPlaced);
        if (grown == null || !layout.isWithinGrid(grown.get(views.indexOf(folder)))) {
            grown = null;
            TileLayout.Cell free = firstFreeCell(TileLayout.Span.LARGE, folder.cell);
            if (free != null) {
                grown = new ArrayList<>(occupied);
                grown.set(views.indexOf(folder), free);
            }
        }
        if (grown == null) {
            // 2×2 자리가 없으면 폴더를 만들지 않고 되돌린다.
            Log.w(ControlCentreModule.TAG, "No room for a folder");
            for (TileView member : List.of(target, dragged)) detachMember(member);
            views.set(views.indexOf(folder), target);
            dragged.cell = firstFreeCell(TileLayout.Span.SMALL, null);
            if (dragged.cell == null) dragged.cell = target.cell;
            views.add(dragged);
            removeFolderView(folder);
            saveLayout();
            requestLayout();
            return false;
        }
        for (int i = 0; i < views.size(); i++) views.get(i).cell = grown.get(i);
        saveLayout();
        saveFolders();
        animateLayout = true;
        requestLayout();
        return true;
    }

    private TileLayout.Cell firstFreeCell(TileLayout.Span span, TileLayout.Cell except) {
        for (int row = 0; row < TileLayout.MAX_SAVED_ROWS; row++) {
            for (int column = 0; column + span.columns() <= layout.columns; column++) {
                TileLayout.Cell candidate = new TileLayout.Cell(new TileLayout.Position(column, row), span);
                if (layout.isWithinGrid(candidate) && layout.isFree(candidate, occupied, except)) return candidate;
            }
        }
        return null;
    }

    // ---- 폴더 펼치기 ----
    // 순정 와이파이 상세처럼: 나머지 타일은 흐려지며 사라지고, 폴더가 그 자리에서 큰 카드로 커진다.

    private static final long FOLDER_OPEN_MS = 340;
    private static final long FOLDER_CLOSE_MS = 260;

    private void openFolder(TileView folder) {
        openFolder(folder, false);
    }

    private void openFolder(TileView folder, boolean instant) {
        if (openFolder != null) closeFolder();
        List<TileView> members = folderMembers.get(folder);
        if (members == null || members.isEmpty()) return;
        cancelGesture();
        // 폴더 안에서 보이던 위치(그리드 좌표)를 펼침 애니메이션 시작점으로 기억한다.
        RectF startBox = new RectF(folder.getLeft(), folder.getTop(), folder.getRight(), folder.getBottom());
        Map<TileView, RectF> starts = new java.util.HashMap<>();
        RectF lastVisible = null;
        for (TileView member : members) {
            RectF from;
            if (member.getParent() == folder.verticalContent && member.getVisibility() == VISIBLE) {
                float size = unit * member.getScaleX();
                float x = folder.getLeft() + member.getLeft() + member.getTranslationX();
                float y = folder.getTop() + member.getTop() + member.getTranslationY();
                from = new RectF(x, y, x + size, y + size);
                lastVisible = from;
            } else if (lastVisible != null) {
                from = new RectF(lastVisible.centerX(), lastVisible.centerY(), lastVisible.centerX(), lastVisible.centerY());
            } else {
                from = new RectF(startBox.centerX(), startBox.centerY(), startBox.centerX(), startBox.centerY());
            }
            starts.put(member, from);
        }
        openFolder = new FolderPanel(folder, members, startBox, starts);
        // 음악·와이파이 상세처럼 화면 가운데에 펼쳐지도록 컨트롤 센터 창 맨 위에 전체 화면으로 붙인다.
        if (getRootView() instanceof ViewGroup root && root != this) {
            root.addView(openFolder, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            openFolder.setTranslationZ(dp(48));
        } else {
            addView(openFolder);
            openFolder.setTranslationZ(dp(24));
            liftFolder(openFolder);
        }
        lockGesture(true);
        requestLayout();
        // 첫 화면 배치를 기다리지 않고 바로 카드 자리를 계산해 펼치기 시작한다.
        openFolder.computeGeometry();
        if (instant) {
            openFolder.applyProgress(1f);
        } else {
            openFolder.animateTo(1f, FOLDER_OPEN_MS, null);
        }
    }

    /** 애니메이션과 함께 닫는다(바깥을 눌렀을 때). */
    private void requestCloseFolder() {
        FolderPanel panel = openFolder;
        if (panel == null || panel.closing) return;
        panel.closing = true;
        // 줄어들기 시작할 때 − 버튼은 바로 숨긴다(카드와 같이 줄어들며 사라지면 어색함).
        for (TileView member : panel.members) member.removeHandle.setVisibility(GONE);
        panel.animateTo(0f, FOLDER_CLOSE_MS, this::closeFolder);
    }

    /** 제어 센터가 닫히기 시작할 때(스와이프·홈 등) 펼친 폴더 카드를 애니메이션 없이 바로 걷어낸다. */
    void collapseFolderForPanelClose() {
        if (openFolder != null) closeFolder();
    }

    private boolean folderHiddenForDialog;

    /** 꾹 눌러 순정 상세 창(팝업)이 열릴 때: 펼친 폴더 카드를 닫지 않고 잠깐 숨긴다. */
    void hideFolderForDialog() {
        FolderPanel panel = openFolder;
        if (panel == null || panel.closing || panel.retired) return;
        folderHiddenForDialog = true;
        panel.animate().cancel();
        panel.animate().alpha(0f).setDuration(120).withEndAction(() -> {
            if (folderHiddenForDialog && openFolder == panel) panel.setVisibility(INVISIBLE);
        }).start();
    }

    /** 상세 창이 닫히면 숨겼던 폴더 카드를 다시 보여준다. */
    void showFolderAfterDialog() {
        if (!folderHiddenForDialog) return;
        folderHiddenForDialog = false;
        FolderPanel panel = openFolder;
        if (panel == null || panel.retired) return;
        panel.animate().cancel();
        panel.setVisibility(VISIBLE);
        panel.animate().alpha(1f).setDuration(240).start();
    }

    /** 바로 닫는다(목록 갱신·편집 전환 등). */
    void closeFolder() {
        FolderPanel panel = openFolder;
        if (panel == null) return;
        openFolder = null;
        folderHiddenForDialog = false;
        panel.cancelAnimation();
        setFolderBackdrop(panel.folder, 0f);
        setRenderEffect(null);
        for (TileView member : List.copyOf(panel.members)) {
            if (member.owner == panel.folder && folderMembers.containsKey(panel.folder)) {
                member.animate().cancel();
                attachMember(panel.folder, member);
            }
        }
        // 닫힌 패널이 (손을 뗄 때까지 남아 있어도) 폴더로 돌아간 타일 위치를 다시 건드리지 않게 한다.
        panel.members.clear();
        panel.retired = true;
        if (panel.forwarding && panel.getParent() != this) {
            // 끌어낸 타일의 터치가 아직 이 패널로 오므로, 손을 뗄 때까지 숨겨 두고 그리드로 넘긴다.
            panel.setVisibility(INVISIBLE);
            panel.pendingRemove = true;
        } else {
            detachPanel(panel);
        }
        if (gesture == null) {
            lockGesture(false);
            removeCallbacks(restoreAncestorClipping);
            restoreAncestorClipping();
        }
        requestLayout();
        invalidate();
    }

    private void detachPanel(FolderPanel panel) {
        // 그리드 안에 있던 패널을 떼면 터치가 그리드로 바로 넘어간다.
        panel.detached = true;
        if (panel.getParent() instanceof ViewGroup parent) parent.removeView(panel);
        panelMaterials.remove(panel);
        if (liftedFolder == panel) liftedFolder = null;
        if (folderMembers.containsKey(panel.folder)) {
            layoutFolderMembers(panel.folder);
            panel.folder.requestLayout();
            panel.folder.invalidate();
        }
    }

    /** 펼친 패널의 (0,0)이 그리드 좌표로 어디인지. */
    private float[] panelOrigin(View panel) {
        if (panel.getParent() == this) return new float[]{panel.getLeft(), panel.getTop()};
        int[] a = new int[2], b = new int[2];
        panel.getLocationOnScreen(a);
        getLocationOnScreen(b);
        return new float[]{a[0] - b[0], a[1] - b[1]};
    }

    /** 펼친 정도(0~1)에 따라 나머지 타일을 흐리게·작게·투명하게 한다. */
    // 폴더·펼친 카드에 입힌 순정 패널 재질(뷰마다)
    private final Map<View, NativeTile.PanelMaterial> panelMaterials = new IdentityHashMap<>();
    private final Path materialClip = new Path();
    private final Rect materialBounds = new Rect();

    private NativeTile anyNativeTile() {
        for (TileView view : views) if (view.source instanceof NativeTile tile) return tile;
        for (List<TileView> members : folderMembers.values()) {
            for (TileView member : members) if (member.source instanceof NativeTile tile) return tile;
        }
        return null;
    }

    /**
     * 순정 패널(미디어 카드)과 같은 재질로 둥근 바탕을 그린다. 배경화면 색에 맞춰 바뀐다.
     * 재질을 못 만들면 false(직접 그린 유리로 대신함).
     */
    private boolean drawPanelMaterial(Canvas canvas, View host, RectF rect, float radius, float alpha) {
        NativeTile tile = anyNativeTile();
        if (tile == null || rect.width() <= 0 || rect.height() <= 0) return false;
        NativeTile.PanelMaterial material = tile.panelMaterial(host, panelMaterials.get(host));
        if (material == null) return false;
        panelMaterials.put(host, material);
        int save = canvas.save();
        try {
            materialClip.reset();
            materialClip.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.clipPath(materialClip);
            materialBounds.set(Math.round(rect.left), Math.round(rect.top), Math.round(rect.right),
                    Math.round(rect.bottom));
            int a = Math.round(255 * Math.max(0f, Math.min(1f, alpha)));
            material.baseLayer().setBounds(materialBounds);
            material.baseLayer().setAlpha(a);
            material.baseLayer().draw(canvas);
            if (material.themeLayer() != null) {
                material.themeLayer().setBounds(materialBounds);
                material.themeLayer().setAlpha(a);
                material.themeLayer().draw(canvas);
            }
        } catch (RuntimeException error) {
            panelMaterials.remove(host);
            canvas.restoreToCount(save);
            return false;
        }
        canvas.restoreToCount(save);
        return true;
    }

    /** 폴더 모서리 둥글기(순정 2×2 미디어 타일처럼 크게) */
    private static final float FOLDER_ROUND = .27f;

    /**
     * 순정 타일과 같은 연속 곡률 모서리(스쿼클). 직선에서 곡선으로 부드럽게 이어진다.
     * smoothing 0 = 일반 둥근 사각형, 0.6 = iOS·순정 느낌.
     */
    static void squirclePath(Path out, RectF rect, float radius, float smoothing) {
        out.reset();
        float w = rect.width(), h = rect.height();
        if (w <= 0 || h <= 0) return;
        float r = Math.max(0f, Math.min(radius, Math.min(w, h) / 2f));
        if (r <= 0) {
            out.addRect(rect, Path.Direction.CW);
            return;
        }
        float limit = Math.min(w, h) / 2f / r - 1f;
        float sm = Math.max(0f, Math.min(smoothing, limit));
        float p = (1 + sm) * r;
        double arcMeasure = 90 * (1 - sm);
        float arcSection = (float) (Math.sin(Math.toRadians(arcMeasure / 2)) * r * Math.sqrt(2));
        double angleAlpha = (90 - arcMeasure) / 2;
        float p3p4 = (float) (r * Math.tan(Math.toRadians(angleAlpha / 2)));
        double angleBeta = 45 * sm;
        float c = (float) (p3p4 * Math.cos(Math.toRadians(angleBeta)));
        float d = (float) (c * Math.tan(Math.toRadians(angleBeta)));
        float b = (p - arcSection - c - d) / 3f;
        float a = 2 * b;
        // 시계 방향: 오른쪽 위, 오른쪽 아래, 왼쪽 아래, 왼쪽 위
        float[][] corners = {
                {rect.right, rect.top, 1, 0, 0, 1},
                {rect.right, rect.bottom, 0, 1, -1, 0},
                {rect.left, rect.bottom, -1, 0, 0, -1},
                {rect.left, rect.top, 0, -1, 1, 0}};
        RectF oval = new RectF();
        out.moveTo(rect.left + p, rect.top);
        for (float[] k : corners) {
            float kx = k[0], ky = k[1], ux = k[2], uy = k[3], vx = k[4], vy = k[5];
            float sx = kx - ux * p, sy = ky - uy * p;
            out.lineTo(sx, sy);
            float p1x = sx + ux * (a + b + c) + vx * d, p1y = sy + uy * (a + b + c) + vy * d;
            out.cubicTo(sx + ux * a, sy + uy * a, sx + ux * (a + b), sy + uy * (a + b), p1x, p1y);
            float cx = kx - ux * r + vx * r, cy = ky - uy * r + vy * r;
            oval.set(cx - r, cy - r, cx + r, cy + r);
            float start = (float) Math.toDegrees(Math.atan2(p1y - cy, p1x - cx));
            out.arcTo(oval, start, (float) arcMeasure, false);
            float p2x = kx + vx * (p - (a + b + c)) - ux * d, p2y = ky + vy * (p - (a + b + c)) - uy * d;
            out.cubicTo(p2x + ux * d + vx * c, p2y + uy * d + vy * c,
                    p2x + ux * d + vx * (b + c), p2y + uy * d + vy * (b + c),
                    kx + vx * p, ky + vy * p);
        }
        out.close();
    }

    private static java.lang.reflect.Field outlinePathField;

    /** 외곽선 제공자가 만든 모양을 Path로 꺼낸다(테두리 빛을 같은 곡선으로 그리기 위해). */
    private static boolean outlinePath(View view, ViewOutlineProvider provider, Path out) {
        Outline outline = new Outline();
        try {
            provider.getOutline(view, outline);
        } catch (RuntimeException error) {
            return false;
        }
        try {
            if (outlinePathField == null) {
                outlinePathField = Outline.class.getDeclaredField("mPath");
                outlinePathField.setAccessible(true);
            }
            Object path = outlinePathField.get(outline);
            if (path instanceof Path shape && !shape.isEmpty()) {
                out.set(shape);
                return true;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // 숨은 필드를 못 읽으면 아래 둥근 사각형으로
        }
        Rect rect = new Rect();
        if (outline.getRect(rect) && outline.getRadius() >= 0) {
            out.reset();
            out.addRoundRect(new RectF(rect), outline.getRadius(), outline.getRadius(), Path.Direction.CW);
            return true;
        }
        return false;
    }

    private static void squircleOutline(View view, Outline outline, float radius) {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            Path path = new Path();
            squirclePath(path, new RectF(0, 0, view.getWidth(), view.getHeight()), radius, .6f);
            if (!path.isEmpty()) {
                outline.setPath(path);
                return;
            }
        }
        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
    }

    /** 폴더 모양을 그대로 따라가는 은은한 테두리 빛(왼쪽 위가 밝고 아래로 갈수록 옅게). */
    private void drawSoftRim(Canvas canvas, RectF rect, float radius, Paint paint, float strength) {
        if (rect.width() <= 0 || rect.height() <= 0) return;
        Shader previous = paint.getShader();
        paint.setAntiAlias(true);
        paint.setStyle(Paint.Style.STROKE);
        float stroke = dp(1);
        paint.setStrokeWidth(stroke);
        int bright = Math.min(255, Math.round(64 * strength));
        int faint = Math.min(255, Math.round(14 * strength));
        int lower = Math.min(255, Math.round(30 * strength));
        paint.setShader(new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                new int[]{Color.argb(bright, 255, 255, 255), Color.argb(faint, 255, 255, 255),
                        Color.argb(faint, 255, 255, 255), Color.argb(lower, 255, 255, 255)},
                new float[]{0f, .4f, .75f, 1f}, Shader.TileMode.CLAMP));
        float inset = stroke / 2f;
        RectF line = new RectF(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset);
        squirclePath(rimPath, line, Math.max(0, radius - inset), .6f);
        canvas.drawPath(rimPath, paint);
        paint.setShader(previous);
        paint.setStyle(Paint.Style.FILL);
    }

    private final Path rimPath = new Path();
    private final Rect materialPadding = new Rect();

    private static Drawable stackedMaterial(NativeTile.PanelMaterial material) {
        return material.themeLayer() == null ? material.baseLayer()
                : new LayerDrawable(new Drawable[]{material.baseLayer(), material.themeLayer()});
    }

    /**
     * 순정 재질 바탕을 뷰 전체가 꽉 차게 그린다. 재질은 자기 테두리 안쪽으로 조금 들여 그리므로
     * 여백만큼(최소 8dp) 바깥으로 키워 그리고, 넘친 부분은 뷰의 외곽선이 잘라 낸다.
     */
    private void drawMaterialFilled(Canvas canvas, Drawable drawable, float width, float height) {
        if (drawable == null || width <= 0 || height <= 0) return;
        materialPadding.setEmpty();
        drawable.getPadding(materialPadding);
        android.graphics.Insets optical = drawable.getOpticalInsets();
        int extra = dp(8);
        int left = Math.max(extra, Math.max(materialPadding.left, optical.left));
        int top = Math.max(extra, Math.max(materialPadding.top, optical.top));
        int right = Math.max(extra, Math.max(materialPadding.right, optical.right));
        int bottom = Math.max(extra, Math.max(materialPadding.bottom, optical.bottom));
        drawable.setBounds(-left, -top, Math.round(width) + right, Math.round(height) + bottom);
        drawable.draw(canvas);
    }

    /** 주어진 모양 그대로 은은한 테두리 빛(바깥 절반은 외곽선에 잘리므로 2배 굵기). */
    private void drawRimPath(Canvas canvas, Path shape, RectF bounds, Paint paint, float strength) {
        Shader previous = paint.getShader();
        paint.setAntiAlias(true);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2));
        int bright = Math.min(255, Math.round(64 * strength));
        int faint = Math.min(255, Math.round(14 * strength));
        int lower = Math.min(255, Math.round(30 * strength));
        paint.setShader(new LinearGradient(bounds.left, bounds.top, bounds.right, bounds.bottom,
                new int[]{Color.argb(bright, 255, 255, 255), Color.argb(faint, 255, 255, 255),
                        Color.argb(faint, 255, 255, 255), Color.argb(lower, 255, 255, 255)},
                new float[]{0f, .4f, .75f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawPath(shape, paint);
        paint.setShader(previous);
        paint.setStyle(Paint.Style.FILL);
    }
    private int backdropBlurRadius;
    private RenderEffect backdropBlur;

    private void setFolderBackdrop(TileView folder, float progress) {
        int radius = Math.round(progress * dp(18));
        if (radius != backdropBlurRadius) {
            backdropBlurRadius = radius;
            backdropBlur = radius >= 1 ? RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL) : null;
        }
        // 펼친 카드가 창 맨 위 레이어에 있으면 그리드 전체를 한 번에 흐린다(타일마다 흐리면 느림).
        // 끌어낸 타일은 Pager가 그리드 바깥에서 따로 그리므로 흐려지지 않는다.
        boolean whole = openFolder == null || openFolder.getParent() != this;
        setRenderEffect(whole ? backdropBlur : null);
        RenderEffect blur = whole ? null : backdropBlur;
        for (TileView view : views) {
            if (view == gesture) continue;
            if (view == folder) {
                view.setAlpha(progress > 0 ? 0f : 1f);
                continue;
            }
            view.setAlpha(1 - progress);
            float scale = 1 - .06f * progress;
            view.setScaleX(scale);
            view.setScaleY(scale);
            view.setRenderEffect(blur);
        }
    }

    /**
     * 펼친 폴더에서 끌던 타일이 카드 밖으로 나가면(홈 화면 폴더처럼) 폴더를 닫고,
     * 그 타일은 그리드에서 그대로 계속 끌어 원하는 칸·다른 타일·폴더 위에 놓게 한다.
     */
    private boolean handOffDrag(FolderPanel panel, TileView member, float gridX, float gridY, MotionEvent event) {
        TileView folder = member.owner;
        List<TileView> members = folderMembers.get(folder);
        if (folder == null || members == null || gesture != null) return false;
        TileLayout.Cell home = firstFreeCell(TileLayout.Span.SMALL, null);
        if (home == null) return false;
        // 손가락이 타일의 어느 지점을 잡고 있었는지 1×1 크기 기준으로 옮긴다.
        float visual = Math.max(1f, unit * member.getScaleX());
        float[] origin = panelOrigin(panel);
        float left = origin[0] + member.getLeft() + member.getTranslationX();
        float top = origin[1] + member.getTop() + member.getTranslationY();
        float fx = Math.max(0f, Math.min(1f, (gridX - left) / visual));
        float fy = Math.max(0f, Math.min(1f, (gridY - top) / visual));

        members.remove(member);
        panel.members.remove(member);
        panel.dragging = null;
        panel.forwarding = true;
        detachMember(member);
        member.cell = home;
        member.manuallyPlaced = true;
        views.add(member);
        saveLayout();

        gesture = member;
        moving = true;
        resizing = removing = settling = resizeMoved = false;
        pointer = event.getPointerId(0);
        downX = gridX;
        downY = gridY;
        lastFingerX = event.getRawX();
        lastFingerY = event.getRawY();
        lastFingerTime = lastFingerMotion = event.getEventTime();
        dragSpeed = 0;
        dragDx = dragDy = 0;
        dragStart.set(gridX - fx * unit, gridY - fy * unit, gridX - fx * unit + unit, gridY - fy * unit + unit);
        resizeStart.set(dragStart);
        snap = home.span();
        releaseAncestorClipping();
        member.setTranslationZ(dp(8));
        member.pageContent.setScaleX(1.08f);
        member.pageContent.setScaleY(1.08f);
        member.updateTileName();
        lockGesture(true);
        moveDragTile(member);

        if (members.size() < 2) dissolveFolder(folder);
        else requestCloseFolder();
        saveFolders();
        animateLayout = true;
        requestLayout();
        return true;
    }

    /** 펼친 폴더의 − 버튼: 일반 편집 화면처럼 타일을 바로 삭제한다. */
    private void deleteFromFolder(FolderPanel panel, TileView member) {
        if (!member.source.removable()) return;
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        // 미리 투명하게 숨기지 않는다: 순정 삭제가 거부되면 타일이 목록엔 남은 채 안 보이게 될 수 있음.
        // 순정 목록이 갱신되면(submit) 그때 실제로 빠진다.
        remove.accept(member.source.id());
    }

    /** 타일이 하나만 남으면 폴더를 풀고 그 타일을 폴더 자리 왼쪽 위에 둔다. */
    private void dissolveFolder(TileView folder) {
        List<TileView> members = new ArrayList<>(folderMembers.getOrDefault(folder, List.of()));
        if (openFolder != null && openFolder.folder == folder) {
            openFolder.members.clear();
            closeFolder();
        }
        int index = views.indexOf(folder);
        TileLayout.Cell base = folder.cell;
        removeFolderView(folder);
        saveLayout();
        for (TileView member : members) {
            if (member.owner != null) detachMember(member);
            TileLayout.Cell home = base == null ? null
                    : new TileLayout.Cell(base.position(), TileLayout.Span.SMALL);
            member.cell = home != null && layout.isFree(home, occupied, null) ? home : firstFreeCell(TileLayout.Span.SMALL, null);
            if (member.cell == null) member.cell = home;
            views.add(Math.max(0, Math.min(index < 0 ? views.size() : index, views.size())), member);
            saveLayout();
        }
    }

    /** 그리드 좌표에 있는 빈 1×1 칸(지금 보이는 페이지 기준). */
    private TileLayout.Cell cellAt(float x, float y) {
        if (Float.isNaN(x) || Float.isNaN(y)) return null;
        int page = getParent() instanceof Pager pager ? pager.currentPage() : 0;
        int column = (int) Math.floor((x - pageOffset(page) - gridLeft + gap / 2f) / pitch());
        int row = (int) Math.floor((y - getPaddingTop() + gap / 2f) / pitch());
        if (column < 0 || column >= layout.columns || row < 0 || row >= layout.rowsPerPage) return null;
        TileLayout.Cell cell = new TileLayout.Cell(new TileLayout.Position(column, page * layout.rowsPerPage + row),
                TileLayout.Span.SMALL);
        return layout.isWithinGrid(cell) && layout.isFree(cell, occupied, null) ? cell : null;
    }

    /** 펼친 폴더: 폴더 자리에서 큰 카드로 커지고, 안의 타일이 1×1 크기로 4줄 배치된다. */
    private final class FolderPanel extends FrameLayout {
        final TileView folder;
        final List<TileView> members;
        final RectF startBox;
        final Map<TileView, RectF> starts;
        final RectF endBox = new RectF();
        final RectF box = new RectF();
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint hint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        ValueAnimator animator;
        float progress;
        // 펼친 카드 안 한 줄에 놓는 타일 수. 타일 크기·간격은 그리드의 1×1과 똑같이 두고 줄 수만 맞춘다.
        int cols = 1;
        boolean closing;
        TileView dragging;
        float downX, downY;
        // 끌기 시작한 칸의 왼쪽 위(순서가 바뀌어도 손가락을 따라가도록 고정)
        float dragOriginX, dragOriginY;
        boolean dragged;
        // 카드 밖으로 끌어낸 뒤: 이 패널로 오는 터치를 그리드로 넘긴다.
        boolean forwarding;
        boolean detached;
        boolean pendingRemove;
        // 닫힌 뒤(더 이상 그리지도 배치하지도 않음)
        boolean retired;
        // 카드와 똑같은 크기의 바탕 뷰: 순정 패널 재질은 붙은 뷰 크기를 기준으로 그려지므로 따로 둔다.
        final View cardBackground;
        NativeTile.PanelMaterial cardMaterial;
        boolean cardMaterialTried;
        float cardRadius;
        boolean cardStock;

        FolderPanel(TileView folder, List<TileView> members, RectF startBox, Map<TileView, RectF> starts) {
            super(TileGrid.this.getContext());
            this.folder = folder;
            this.members = new ArrayList<>(members);
            this.startBox = startBox;
            this.starts = starts;
            setWillNotDraw(false);
            setClipChildren(false);
            setClipToPadding(false);
            hint.setTextAlign(Paint.Align.CENTER);
            hint.setTypeface(LABEL_FONT);
            for (TileView member : this.members) {
                if (member.getParent() instanceof ViewGroup parent) parent.removeView(member);
                resetMemberTransforms(member);
                // 펼친 상태에서는 그리드의 1×1 타일처럼 작은 원 + 이름으로 보인다.
                member.expanded = true;
                // − 버튼은 그리드와 똑같이 타일 자신의 버튼을 쓴다(타일과 함께 움직이고 커짐).
                member.removeHandle.setVisibility(editing && member.source.removable() ? VISIBLE : GONE);
                member.applyCompactInset();
                member.updateTileName();
                member.setVisibility(VISIBLE);
                member.setPivotX(0);
                member.setPivotY(0);
                addView(member, new FrameLayout.LayoutParams(Math.max(1, unit), Math.max(1, unit)));
            }
            cardBackground = new View(getContext()) {
                private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
                private final RectF bounds = new RectF();

                @Override protected boolean verifyDrawable(Drawable who) {
                    return super.verifyDrawable(who) || (cardMaterial != null && who == cardMaterial.baseLayer());
                }

                @Override protected void onDraw(Canvas canvas) {
                    if (cardStock) return;
                    if (cardMaterial != null) drawMaterialFilled(canvas, cardMaterial.baseLayer(), getWidth(), getHeight());
                    bounds.set(.7f, .7f, getWidth() - .7f, getHeight() - .7f);
                    drawSoftRim(canvas, bounds, cardRadius, rim, 1f);
                }
            };
            cardBackground.setWillNotDraw(false);
            cardBackground.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    squircleOutline(view, outline, cardRadius);
                }
            });
            cardBackground.setClipToOutline(true);
            cardBackground.setVisibility(GONE);
            cardBackground.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(cardBackground, 0, new FrameLayout.LayoutParams(0, 0));
        }

        // 뒤로가기: 먼저 펼친 폴더만 접고, 한 번 더 누르면 제어 센터가 닫힌다.
        private android.window.OnBackInvokedDispatcher backDispatcher;
        private final android.window.OnBackInvokedCallback backCallback = () -> {
            if (!closing && !retired && openFolder == this) requestCloseFolder();
        };

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            try {
                backDispatcher = findOnBackInvokedDispatcher();
                if (backDispatcher != null) {
                    backDispatcher.registerOnBackInvokedCallback(
                            android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, backCallback);
                }
            } catch (RuntimeException error) {
                android.util.Log.w(ControlCentreModule.TAG, "Folder back handler unavailable", error);
                backDispatcher = null;
            }
        }

        @Override protected void onDetachedFromWindow() {
            if (backDispatcher != null) {
                try {
                    backDispatcher.unregisterOnBackInvokedCallback(backCallback);
                } catch (RuntimeException ignored) {
                    // 이미 해제된 경우
                }
                backDispatcher = null;
            }
            super.onDetachedFromWindow();
        }

        // 콜백이 꺼진 창에서는 예전 방식의 뒤로가기 키로 온다.
        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && !retired && openFolder == this) {
                if (event.getAction() == KeyEvent.ACTION_UP && !closing) requestCloseFolder();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        /** 바탕 뷰를 카드 자리·크기에 맞추고 순정 패널 재질을 입힌다(못 입히면 직접 그린 유리 사용). */
        private void updateCardBackground(float t) {
            if (!cardMaterialTried) {
                cardMaterialTried = true;
                NativeTile tile = anyNativeTile();
                cardMaterial = tile == null ? null : tile.panelMaterial(cardBackground, null);
                ViewOutlineProvider stock = tile == null ? null : tile.panelOutline();
                if (cardMaterial != null && stock != null) {
                    // 순정 외곽선 + 바탕·테마 층 그대로(접힌 폴더·미디어 타일과 같은 재질)
                    cardStock = true;
                    cardBackground.setOutlineProvider(stock);
                    cardBackground.setBackground(stackedMaterial(cardMaterial));
                }
                if (cardMaterial != null) {
                    cardBackground.setClipToOutline(true);
                    cardBackground.setVisibility(VISIBLE);
                }
            }
            if (cardMaterial == null) return;
            cardRadius = lerp(startBox.width() * FOLDER_ROUND, dp(36), Math.max(0f, Math.min(1f, t)));
            cardBackground.layout(Math.round(box.left), Math.round(box.top), Math.round(box.right),
                    Math.round(box.bottom));
            cardBackground.invalidateOutline();
            cardBackground.invalidate();
        }

        void animateTo(float target, long duration, Runnable end) {
            cancelAnimation();
            animator = ValueAnimator.ofFloat(progress, target);
            animator.setDuration(duration);
            animator.setInterpolator(target > progress
                    ? new android.view.animation.PathInterpolator(.2f, .9f, .25f, 1.04f)
                    : new android.view.animation.PathInterpolator(.4f, 0f, .6f, 1f));
            animator.addUpdateListener(a -> applyProgress((float) a.getAnimatedValue()));
            animator.addListener(new android.animation.AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override public void onAnimationCancel(android.animation.Animator animation) {
                    cancelled = true;
                }

                @Override public void onAnimationEnd(android.animation.Animator animation) {
                    if (!cancelled && end != null) end.run();
                }
            });
            animator.start();
        }

        void cancelAnimation() {
            if (animator != null) animator.cancel();
            animator = null;
        }

        // 타일 묶음 왼쪽(카드 안에서 가로 가운데)
        float contentLeft;

        private float pad() {
            // 와이파이 상세 카드와 비슷한 안쪽 여백
            return dp(22);
        }

        // 편집 안내 문구 자리: 편집 여부와 관계없이 늘 같은 높이로 비워 두어
        // 편집으로 바뀔 때 카드·타일 위치가 달라지지 않게 한다.
        // 좌우 안쪽 여백(위아래는 pad())
        private float padX() {
            return dp(18);
        }

        private int headerHeight() {
            return dp(8);
        }

        private float lerp(float a, float b, float t) {
            return a + (b - a) * t;
        }

        /** 펼친 상태의 i번째 타일 왼쪽 위(패널 좌표). */
        // 펼친 카드 안 타일 간격(그리드보다 넓게, 카드 폭에 맞춤)
        float stepX, stepY;

        private float endX(int i) {
            return contentLeft + (i % cols) * stepX;
        }

        private float endY(int i) {
            return endBox.top + pad() + headerHeight() + (i / cols) * stepY;
        }

        private float tileSize() {
            return unit;
        }

        void applyProgress(float value) {
            if (retired) return;
            progress = value;
            float t = Math.max(0f, Math.min(1.08f, value));
            float[] origin = panelOrigin(this);
            float shift = origin[0];
            float top = origin[1];
            box.set(lerp(startBox.left - shift, endBox.left, t), lerp(startBox.top - top, endBox.top, t),
                    lerp(startBox.right - shift, endBox.right, t), lerp(startBox.bottom - top, endBox.bottom, t));
            updateCardBackground(t);
            for (int i = 0; i < members.size(); i++) {
                TileView member = members.get(i);
                if (member == dragging) continue;
                RectF from = starts.get(member);
                // 접힌 폴더 안에서는 동그라미가 칸 전체를 채우고, 펼치면 그리드 1×1처럼 이름 자리만큼 작아진다.
                // 두 상태의 동그라미 지름·중심을 그대로 이어서 움직여 열고 닫을 때 크기가 튀지 않게 한다.
                float circleBase = compactCircle() > 0 ? compactCircle() : unit;
                float endDiameter = circleBase;
                float endCx = endX(i) + unit / 2f;
                float endCy = endY(i) + circleBase / 2f;
                float fromSize = from == null ? 0 : from.width();
                float fromCx = from == null ? endCx : from.centerX() - shift;
                float fromCy = from == null ? endCy : from.centerY() - top;
                float k = Math.min(1f, t);
                float diameter = lerp(fromSize, endDiameter, k);
                float scale = Math.max(.01f, diameter / circleBase);
                float cx = lerp(fromCx, endCx, t);
                float cy = lerp(fromCy, endCy, t);
                member.setScaleX(scale);
                member.setScaleY(scale);
                member.setTranslationX(cx - scale * unit / 2f - member.getLeft());
                member.setTranslationY(cy - scale * circleBase / 2f - member.getTop());
                member.setAlpha(fromSize <= 0 ? Math.min(1f, t * 1.6f) : 1f);
                // 이름은 카드가 거의 펼쳐졌을 때 서서히 나타나고, 닫힐 때 먼저 서서히 사라진다.
                if (member.tileNameHost != null) {
                    member.tileNameHost.setAlpha(Math.max(0f, Math.min(1f, (t - .55f) / .4f)));
                }
            }
            setFolderBackdrop(folder, Math.min(1f, Math.max(0f, value)));
            invalidate();
            TileGrid.this.invalidate();
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (retired) return;
            computeGeometry();
            applyProgress(progress);
        }

        /** 펼친 카드 위치·크기. 순정 와이파이·미디어 상세처럼 화면 양옆 같은 여백, 세로는 화면 가운데. */
        void computeGeometry() {
            android.util.DisplayMetrics metricsForColumns = getResources().getDisplayMetrics();
            // 카드는 기본 폭에서 필요하면 화면 가장자리 12dp까지 넓히고, 좌우 안쪽 여백을 줄여
            // 그리드와 같은 크기·간격으로 한 줄에 4개가 들어가게 한다. 그래도 안 되면 줄 수를 줄인다.
            float maxCardWidth = metricsForColumns.widthPixels - 2 * dp(12);
            cols = Math.max(1, Math.min(layout.columns, (int) ((maxCardWidth - 2 * padX() + gap) / pitch())));
            int columns = cols;
            int rows = Math.max(1, (members.size() + columns - 1) / columns);
            // 패널의 화면 위치: 아직 배치 전이면 붙은 부모의 위치(패널은 부모 왼쪽 위에 놓인다).
            int[] screen = new int[2];
            if (isLaidOut()) {
                getLocationOnScreen(screen);
            } else if (getParent() instanceof View host) {
                host.getLocationOnScreen(screen);
            }
            android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
            int screenWidth = metrics.widthPixels;
            int screenHeight = Math.max(metrics.heightPixels, getHeight());
            float baseWidth = screenWidth * (1f - 2 * .068f);
            float width = Math.min(maxCardWidth, Math.max(baseWidth, cols * pitch() - gap + 2 * padX()));
            float margin = (screenWidth - width) / 2f;
            float tile = unit;
            stepX = pitch();
            stepY = pitch();
            float nameRoom = tileNames ? gap + dp(4) : 0;
            float height = (rows - 1) * stepY + tile + nameRoom + 2 * pad() + headerHeight();
            float x = margin - screen[0];
            float y = (screenHeight - height) / 2f - screen[1];
            if (getParent() == TileGrid.this) {
                // (창 맨 위에 못 붙은 경우) 타일을 누를 수 있도록 타일 영역 안에 둔다.
                y = Math.max(dp(4), Math.min(y, getHeight() - height - dp(4)));
            }
            endBox.set(x, y, x + width, y + height);
            int usedColumns = Math.max(1, Math.min(columns, members.size()));
            contentLeft = x + (width - (usedColumns - 1) * stepX - tile) / 2f;
        }

        @Override protected void onDraw(Canvas canvas) {
            float t = Math.max(0f, Math.min(1f, progress));
            float radius = lerp(startBox.width() * FOLDER_ROUND, dp(36), t);
            if (getParent() != TileGrid.this) {
                // 화면 전체를 살짝 어둡게(순정 상세 화면처럼 뒤가 가라앉게)
                canvas.drawColor(Color.argb(Math.round(70 * t), 0, 0, 0));
            }
            if (cardMaterial == null) drawGlass(canvas, box, radius, fill, t, false);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            // 안내 문구는 바탕 뷰 위에 그린다.
            float t = Math.max(0f, Math.min(1f, progress));
            if (editing && t > .6f) {
                hint.setColor((Math.round(204 * (t - .6f) / .4f) << 24) | 0xffffff);
                hint.setTextSize(sp(12));
                canvas.drawText(localized("Drag to reorder or out of the folder · − removes",
                        "Перетащите внутри или наружу · − удаляет", "끌어서 순서 바꾸기·밖으로 빼기 · −는 삭제"),
                        box.centerX(), box.top + dp(20), hint);
            }
        }

        /** − 버튼 중심(그리드 타일과 같은 자리: 타일 왼쪽 위에서 10dp). */
        private void handleCenter(TileView member, float[] out) {
            out[0] = member.getLeft() + member.getTranslationX() + dp(10) * member.getScaleX();
            out[1] = member.getTop() + member.getTranslationY() + dp(10) * member.getScaleY();
        }

        private int lerpColor(int a, int b, float t) {
            int alpha = Math.round(lerp(a >>> 24, b >>> 24, t));
            int red = Math.round(lerp((a >> 16) & 0xff, (b >> 16) & 0xff, t));
            int green = Math.round(lerp((a >> 8) & 0xff, (b >> 8) & 0xff, t));
            int blue = Math.round(lerp(a & 0xff, b & 0xff, t));
            return (alpha << 24) | (red << 16) | (green << 8) | blue;
        }

        private TileView memberAt(float x, float y) {
            for (TileView member : members) {
                float left = member.getLeft() + member.getTranslationX();
                float top = member.getTop() + member.getTranslationY();
                float size = tileSize();
                if (x >= left && x < left + size && y >= top && y < top + size) return member;
            }
            return null;
        }

        private TileView removeHandleAt(float x, float y) {
            if (!editing) return null;
            float[] at = new float[2];
            for (TileView member : members) {
                if (!member.source.removable()) continue;
                handleCenter(member, at);
                if (Math.hypot(x - at[0], y - at[1]) <= dp(16)) return member;
            }
            return null;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            // 편집 중에는 타일을 끌어 꺼내거나 −를 누를 수 있도록 패널이 터치를 받는다.
            return editing || closing;
        }

        /** 펼친 카드 안 손가락 위치의 칸 번호(카드 밖이면 -1). */
        private int slotAt(float x, float y) {
            if (!box.contains(x, y) || members.isEmpty()) return -1;
            float half = (stepX - tileSize()) / 2f;
            int column = (int) Math.floor((x - endX(0) + half) / stepX);
            int row = (int) Math.floor((y - endY(0) + (stepY - tileSize()) / 2f) / stepY);
            column = Math.max(0, Math.min(cols - 1, column));
            row = Math.max(0, row);
            return Math.min(members.size() - 1, row * cols + column);
        }

        /** 폴더 안에서 순서를 바꾸고 나머지 타일은 새 자리로 미끄러지게 한다. */
        private void reorder(TileView member, int to) {
            int from = members.indexOf(member);
            if (from < 0 || from == to) return;
            members.remove(from);
            members.add(to, member);
            List<TileView> saved = folderMembers.get(folder);
            if (saved != null && saved.remove(member)) saved.add(Math.min(to, saved.size()), member);
            saveFolders();
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            for (int i = 0; i < members.size(); i++) {
                TileView other = members.get(i);
                if (other == member) continue;
                other.animate().translationX(endX(i) - other.getLeft()).translationY(endY(i) - other.getTop())
                        .setDuration(180).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            }
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (forwarding) {
                // 떼어지는 중에 오는 취소는 무시(그리드가 이어서 받는다).
                if (detached) return true;
                float[] origin = panelOrigin(this);
                MotionEvent copy = MotionEvent.obtain(event);
                copy.offsetLocation(origin[0], origin[1]);
                try {
                    TileGrid.this.onTouchEvent(copy);
                } finally {
                    copy.recycle();
                }
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    forwarding = false;
                    if (pendingRemove) TileGrid.this.post(() -> detachPanel(this));
                }
                return true;
            }
            float x = event.getX(), y = event.getY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    downX = x;
                    downY = y;
                    dragged = false;
                    // 끄는 동안 페이지 넘김·패널 닫기가 가로채지 않게 한다.
                    lockGesture(true);
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    dragging = editing && !closing && removeHandleAt(x, y) == null ? memberAt(x, y) : null;
                    if (dragging != null) {
                        int index = members.indexOf(dragging);
                        dragOriginX = endX(index);
                        dragOriginY = endY(index);
                        dragging.animate().cancel();
                        dragging.setTranslationZ(dp(8));
                        dragging.animateDragScale(1.08f);
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (dragging == null) return true;
                    float dx = x - downX, dy = y - downY;
                    if (!dragged && Math.hypot(dx, dy) > touchSlop) {
                        dragged = true;
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    }
                    if (!dragged) return true;
                    TileView member = dragging;
                    member.setTranslationX(dragOriginX + dx - member.getLeft());
                    member.setTranslationY(dragOriginY + dy - member.getTop());
                    if (!box.contains(x, y)) {
                        // 카드 밖: 폴더를 닫고 그리드에서 계속 끈다.
                        member.setTranslationZ(0);
                        float[] origin = panelOrigin(this);
                        if (handOffDrag(this, member, origin[0] + x, origin[1] + y, event)) return true;
                        member.setTranslationZ(dp(8));
                    } else {
                        int slot = slotAt(x, y);
                        if (slot >= 0) reorder(member, slot);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    TileView member = dragging;
                    dragging = null;
                    if (member != null) {
                        member.setTranslationZ(0);
                        member.animateDragScale(1f);
                    }
                    boolean up = event.getActionMasked() == MotionEvent.ACTION_UP;
                    TileView handle = up && editing && !dragged ? removeHandleAt(x, y) : null;
                    if (handle != null) {
                        deleteFromFolder(this, handle);
                    } else if (up && !dragged && !box.contains(x, y)) {
                        requestCloseFolder();
                    }
                    if (openFolder == this) {
                        requestLayout();
                        applyProgress(progress);
                    }
                    return true;
                }
                default -> {
                    return true;
                }
            }
        }
    }

    /**
     * 패널·순정 타일과 같은 무채색 반투명 유리(뒤 배경색이 그대로 비침).
     * 위쪽이 조금 더 밝고, 테두리는 위가 밝고 아래로 갈수록 옅어진다. expand: 펼친 카드(0~1)는 조금 더 짙게.
     */
    private void drawGlass(Canvas canvas, RectF rect, float radius, Paint paint, float expand, boolean edit) {
        if (rect.width() <= 0 || rect.height() <= 0) return;
        Shader previous = paint.getShader();
        paint.setStyle(Paint.Style.FILL);
        // 아래 깔리는 옅은 어둠(밝은 배경에서도 카드가 떠 보이게)
        paint.setShader(null);
        // 무채색 짙은 회색 유리(예전 파란 회색과 같은 진하기, 색만 뺌)
        paint.setColor(Color.argb(Math.round(118 - 78 * expand), 40, 40, 40));
        canvas.drawRoundRect(rect, radius, radius, paint);
        int topAlpha = Math.round(38 + 12 * expand), bottomAlpha = Math.round(12 + 14 * expand);
        // 바탕: 왼쪽 위가 조금 더 밝은 유리
        paint.setShader(new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                Color.argb(topAlpha, 255, 255, 255), Color.argb(bottomAlpha, 255, 255, 255), Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radius, radius, paint);
        // 위쪽 안쪽의 은은한 빛
        paint.setShader(new LinearGradient(0, rect.top, 0, rect.top + Math.min(rect.height(), dp(56)),
                Color.argb(Math.round(22 + 10 * expand), 255, 255, 255), Color.argb(0, 255, 255, 255),
                Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radius, radius, paint);
        // 테두리: 순정 카드처럼 왼쪽 위·오른쪽 아래가 빛을 받아 밝고 나머지는 옅게
        paint.setStyle(Paint.Style.STROKE);
        float stroke = dp(1.4f);
        paint.setStrokeWidth(stroke);
        int bright = edit ? 210 : 190, faint = edit ? 90 : 34, lower = edit ? 150 : 120;
        paint.setShader(new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                new int[]{Color.argb(bright, 255, 255, 255), Color.argb(faint, 255, 255, 255),
                        Color.argb(faint, 255, 255, 255), Color.argb(lower, 255, 255, 255)},
                new float[]{0f, .35f, .7f, 1f}, Shader.TileMode.CLAMP));
        float inset = stroke / 2f;
        RectF rim = new RectF(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset);
        canvas.drawRoundRect(rim, Math.max(0, radius - inset), Math.max(0, radius - inset), paint);
        paint.setShader(previous);
        paint.setStyle(Paint.Style.FILL);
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
            float bandTop = getPaddingTop() + pageRow * pitch();
            float pivot = clampedProgress(rowPose.pivot()) * unit;
            float proposedTop = bandTop + rowPose.offset() + pivot * (1 - rowPose.scale());
            // A tile spanning two rows makes both rows share a single native motion target.
            float clearance = Math.max(0, previousBottom - proposedTop);
            for (TileView view : views) {
                if (view.cell.row() >= first && view.cell.row() < end) {
                    view.mirrorVerticalPose(rowPose, bandTop + pivot - view.getTop(), clearance);
                }
            }
            previousBottom = proposedTop + clearance + spanPixels(end - first) * rowPose.scale();
            first = end;
        }
    }

    void setTileNames(boolean show) {
        if (tileNames == show) return;
        tileNames = show;
        for (TileView view : views) view.caption.invalidate();
        requestLayout();
    }

    private int compactCircle() {
        return tileNames ? unit - compactLabelInset() : -1;
    }

    // ColorOS가 1×1 타일 이름에 쓰는 순정 이름 뷰와 글자 크기·줄 높이·위 여백을 가져온다.
    void useStockLabels(ClassLoader loader) {
        tileNameTextSize = Math.round(sp(SMALL_LABEL_SIZE_SP));
        tileNameLineHeight = dp(14);
        try {
            Class<?> config = loader.loadClass(STOCK_TILE_UI + "TextSizeConfig");
            Object instance;
            try {
                instance = config.getMethod("getInstance", Context.class).invoke(null, getContext());
            } catch (ReflectiveOperationException | NullPointerException notStatic) {
                Object holder = config.getField("Companion").get(null);
                instance = holder.getClass().getMethod("getInstance", Context.class).invoke(holder, getContext());
            }
            Object compact = instance.getClass().getMethod("getOneXOneConfig").invoke(instance);
            tileNameTextSize = ((Number) compact.getClass().getMethod("getTextSize").invoke(compact)).intValue();
            tileNameLineHeight = ((Number) compact.getClass().getMethod("getTextLineHeight").invoke(compact)).intValue();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.d(ControlCentreModule.TAG, "Stock label metrics unavailable", error);
            tileNameTextSize = stockDimension("qs_one_x_one_label_text_size", tileNameTextSize);
            tileNameLineHeight = stockDimension("qs_one_x_one_label_line_height", tileNameLineHeight);
        }
        if (tileNameTextSize < dp(6) || tileNameTextSize > dp(24)) tileNameTextSize = Math.round(sp(SMALL_LABEL_SIZE_SP));
        if (tileNameLineHeight < tileNameTextSize) tileNameLineHeight = Math.round(tileNameTextSize * 1.3f);
        tileNameTop = stockDimension("qs_one_x_one_label_margin_top", dp(4));
        try {
            Class<?> label = loader.loadClass(STOCK_TILE_UI + "QsLabelView");
            stockLabel = label.getConstructor(Context.class);
            stockLabelText = label.getMethod("getTextView");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.d(ControlCentreModule.TAG, "Stock tile label unavailable", error);
            stockLabel = null;
            stockLabelText = null;
        }
        requestLayout();
    }

    private int stockDimension(String name, int fallback) {
        try {
            int id = getResources().getIdentifier(name, "dimen", getContext().getPackageName());
            return id != 0 ? getResources().getDimensionPixelSize(id) : fallback;
        } catch (RuntimeException missing) {
            return fallback;
        }
    }

    // 이름 줄 높이만큼 동그라미를 줄인다. 칸 사이 여백도 이름 자리로 함께 쓴다.
    private int compactLabelInset() {
        int needed = tileNameTop + tileNameLineHeight - gap + dp(2);
        return Math.max(0, Math.min(unit / 4, needed));
    }

    void settleVerticalRows() {
        for (TileView view : views) {
            view.mirrorVerticalPose(PanelAnimation.RowPose.REST, view.getHeight() / 2f, 0);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        // 폴더를 펼친 동안에는 빈칸 테두리가 카드 뒤로 비치지 않게 그리지 않는다.
        if (!editing || openFolder != null && openFolder.progress > .05f) return;
        Rect clip = canvas.getClipBounds();
        int firstPage = nativeSwipePage >= 0 ? nativeSwipePage : Math.max(0, clip.left / pageStep);
        int lastPage = nativeSwipePage >= 0 ? nativeSwipePage
                : Math.min(pageCount - 1, Math.max(0, clip.right - 1) / pageStep);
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
        float x = cellLeft(cell);
        float y = cellTop(cell);
        float inset = dp(2);
        emptyCell.setColor(color);
        canvas.drawRoundRect(x + inset, y + inset, x + spanPixels(cell.span().columns()) - inset,
                y + spanPixels(cell.span().rows()) - inset, dp(18), dp(18), emptyCell);
    }

    private String localized(String english, String russian) {
        return localized(english, russian, null);
    }

    private String localized(String english, String russian, String korean) {
        String language = getResources().getConfiguration().getLocales().get(0).getLanguage();
        if (korean != null && language.equals("ko")) return korean;
        return language.equals("ru") ? russian : english;
    }

    static final class Pager extends FrameLayout {
        private final int slop;
        private final Paint dots = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable followPage = this::followPage;
        private final Runnable fadeIndicator = this::fadeIndicator;
        private float downX, downY;
        private long downTime = -1;
        private boolean paging, catalogOpen, shadeSwipe, editorGestureLocked, nativeGesture;
        private boolean draggableControl, controlGestureLocked;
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
            slop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        private TileGrid grid() { return (TileGrid) getChildAt(0); }

        private static float maximumPageLag(int width) { return width * .16f; }

        private int panelWidth() {
            return getParent() instanceof View panel ? panel.getWidth() : getMeasuredWidth();
        }

        static int indicatorSpace(View view) {
            return Math.round(18 * view.getResources().getDisplayMetrics().density);
        }

        int currentPage() { return page; }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
            grid().measure(MeasureSpec.makeMeasureSpec(getMeasuredWidth(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(getMeasuredHeight(), MeasureSpec.EXACTLY));
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            TileGrid grid = grid();
            grid.layout(0, 0, grid.getMeasuredWidth(), grid.getMeasuredHeight());
            if (laidOutPageStep != grid.pageStep || page >= grid.pageCount) {
                laidOutPageStep = grid.pageStep;
                showPage(Math.min(page, grid.pageCount - 1), false);
            }
            else grid.updatePageAccessibility(page);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (catalogOpen) return false;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                TileGrid grid = grid();
                if (grid.layout.columns > TileLayout.COLUMNS
                        && (event.getX() < grid.gridLeft
                        || event.getX() >= grid.gridLeft + grid.spanPixels(grid.layout.columns))) {
                    return false;
                }
                if (settle != null && settle.isRunning()) showPage(page, false);
                downX = event.getRawX();
                downY = event.getRawY();
                downTime = event.getDownTime();
                startScroll = getScrollX();
                paging = false;
                nativeGesture = false;
                editorGestureLocked = false;
                controlGestureLocked = false;
                TileView tile = grid().at(event.getX() + getScrollX(), event.getY());
                draggableControl = !grid.editing && !grid.isDeviceLocked.getAsBoolean() && tile != null
                        && (tile.source instanceof NativeWidgets.Slider
                        || tile.source instanceof NativeWidgets.Media && tile.cell.span().rows() > 1);
                // 벨소리 3단 선택 타일은 좌우로 밀어서 모드를 바꾸므로 페이지 넘김·패널 전환이 가로채지 않게 잠근다.
                if (!grid.editing && !grid.isDeviceLocked.getAsBoolean() && tile != null
                        && tile.source instanceof NativeTile nativeTile && nativeTile.isThreeStageView(tile.nativeView)) {
                    draggableControl = true;
                    controlGestureLocked = true;
                }
                resetPageLag();
            }
            boolean handled = super.dispatchTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                downTime = -1;
                editorGestureLocked = false;
                controlGestureLocked = false;
            }
            return handled;
        }

        @Override public void requestDisallowInterceptTouchEvent(boolean disallow) {
            // Regular tile descendants can request a lock before the swipe axis is known.
            if (editorGestureLocked || paging || disallow && !draggableControl) return;
            controlGestureLocked = disallow;
            super.requestDisallowInterceptTouchEvent(disallow);
        }

        private void setEditorGestureLocked(boolean lock) {
            editorGestureLocked = lock;
            if (!paging && getParent() != null) getParent().requestDisallowInterceptTouchEvent(lock);
        }

        boolean wantsPageSwipe(MotionEvent event) {
            if (catalogOpen || downTime != event.getDownTime() || event.getActionMasked() != MotionEvent.ACTION_MOVE
                    || event.getPointerCount() != 1) return false;
            if (paging || editorGestureLocked || controlGestureLocked) return true;
            if (nativeGesture) return false;
            float x = event.getRawX() - downX;
            float y = event.getRawY() - downY;
            if (Math.max(Math.abs(x), Math.abs(y)) <= slop) return false;
            if (Math.abs(x) > Math.abs(y) && (x < 0 ? page + 1 < grid().pageCount : page > 0)) return true;
            nativeGesture = true;
            return false;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (editorGestureLocked || controlGestureLocked || !wantsPageSwipe(event)) return false;
            paging = true;
            movePage(event);
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE -> {
                    if (!paging && !editorGestureLocked && !controlGestureLocked && wantsPageSwipe(event)) {
                        paging = true;
                    }
                    if (paging) movePage(event);
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (paging) {
                        float travel = downX - event.getRawX();
                        int next = event.getActionMasked() == MotionEvent.ACTION_UP
                                && Math.abs(travel) > Math.max(slop * 2, getWidth() * .18f)
                                ? page + (travel > 0 ? 1 : -1) : page;
                        paging = false;
                        showPage(Math.max(0, Math.min(grid().pageCount - 1, next)), true);
                    }
                }
            }
            return true;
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

        private void trackPageScroll(int x) {
            scrollTo(x, 0);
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
            downTime = -1;
            paging = false;
            controlGestureLocked = false;
            editorGestureLocked = false;
            removeCallbacks(fadeIndicator);
            if (indicatorFade != null) indicatorFade.cancel();
            indicatorAlpha = 0;
            showPage(0, false);
        }

        void setCatalogOpen(boolean open) {
            if (catalogOpen == open) return;
            catalogOpen = open;
            if (open) showPage(page, false);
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

        private boolean pageInMotion() {
            return paging || previousPageFrame != 0 || settle != null && settle.isRunning();
        }

        private void updatePageVisibility() {
            grid().showOnlyNativeSwipePage(shadeSwipe && !pageInMotion() ? page : -1);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            int save = canvas.save();
            int left = getScrollX();
            int right = left + getWidth();
            boolean moving = pageInMotion();
            if (shadeSwipe && !moving) {
                left -= getRootView().getWidth();
                right += getRootView().getWidth();
            } else if (moving) {
                left -= getLeft();
                right += Math.max(0, panelWidth() - getRight());
            }
            canvas.clipRect(left, 0, right, getHeight());
            super.dispatchDraw(canvas);
            canvas.restoreToCount(save);
            save = canvas.save();
            // 끄는 타일만 페이지 잘라내기 바깥에서 맨 위에 다시 그린다.
            TileGrid lifting = grid();
            int lifted = canvas.save();
            canvas.translate(lifting.getLeft() - lifting.getScrollX(), lifting.getTop() - lifting.getScrollY());
            lifting.drawLiftedTile(canvas, getDrawingTime());
            canvas.restoreToCount(lifted);
            int pages = grid().pageCount;
            if (pages > 1 && !catalogOpen && indicatorAlpha > 0 && getWidth() > 0) {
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
        final RectF surface = new RectF();
        final TileLayout.Span initialSize;
        final FrameLayout pageContent, verticalContent;
        final FrameLayout material;
        final View caption, removeHandle;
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
        boolean observing, manuallyPlaced, blending, activeMorph;
        float widthBlend, heightBlend, fullWidthBlend;
        float morphGlyphX, morphGlyphY, morphGlyphSize;
        View nativeView;
        TileLayout.Span renderedSpan;
        // 폴더 안에 들어 있으면 그 폴더(아니면 null)
        TileView owner;
        // 펼친 폴더 카드에 있을 때(그리드처럼 작은 원 + 이름)
        boolean expanded;

        TileView(TileSource source) {
            super(TileGrid.this.getContext());
            this.source = source;
            initialSize = source.allowedSize(savedSize(source, source.defaultSize()));
            manuallyPlaced = preferences.manuallyPlaced(source.id());
            setClipChildren(false);
            setClipToPadding(false);
            // 투명도 애니메이션 중에 별도 레이어로 그리면 칸 밖(아래 여백)에 그린 1×1 타일 이름이
            // 레이어 경계에서 잘려 열릴 때 늦게 나타나고 닫힐 때 먼저 사라진다. 레이어 없이 그리게 한다.
            verticalContent = new FrameLayout(getContext()) {
                @Override public boolean hasOverlappingRendering() { return false; }
            };
            verticalContent.setClipChildren(false);
            pageContent = new FrameLayout(getContext()) {
                @Override public boolean hasOverlappingRendering() { return false; }
            };
            pageContent.setClipChildren(false);
            pageContent.addView(verticalContent, new FrameLayout.LayoutParams(-1, -1));
            addView(pageContent, new FrameLayout.LayoutParams(-1, -1));
            material = new FrameLayout(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    if (nativeView == null) drawFallback(canvas);
                }

                // 직접 그리는 순정 재질이 바뀌면(배경 색 변화 등) 다시 그리게 한다.
                @Override protected boolean verifyDrawable(Drawable who) {
                    return super.verifyDrawable(who) || (folderMaterial != null && who == folderMaterial.baseLayer());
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
            grip = new ResizeGrip(getContext());
            grip.setVisibility(editing ? VISIBLE : INVISIBLE);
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
                if (isDeviceLocked.getAsBoolean()) requestUnlock.run();
                else if (!editing && state != null && state.state() != 0) source.click(v);
            });
            setOnLongClickListener(v -> {
                if (isDeviceLocked.getAsBoolean()) {
                    requestUnlock.run();
                    return true;
                }
                if (editing || state == null || !state.longClick()) return false;
                source.longClick(v);
                return true;
            });
            updateAccessibility();
        }

        @Override public boolean hasOverlappingRendering() {
            return false;
        }

        void syncRenderer(TileLayout.Span next) {
            if (next.equals(renderedSpan) && !blending) return;
            endActiveMorph();
            if (source.reuseViewOnResize() && nativeView != null) {
                source.resizeView(nativeView, next);
                renderedSpan = next;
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
            nativeView = replacement;
            if (nativeView != null) nativeView.setAlpha(1);
            blending = false;
            updateAccessibility();
            material.invalidate();
            caption.invalidate();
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
                if (slot == 0) applyCompactInset();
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
            float glyphSize = glyph == null ? 0 : glyph.getWidth() * compactWeight;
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

        void applyCompactInset() {
            View compact = renderers[0];
            if (compact == null || activeMorph) return;
            int size = owner != null && !expanded ? -1 : compactCircle();
            ViewGroup.LayoutParams current = compact.getLayoutParams();
            int want = size > 0 ? size : -1;
            if (current != null && current.width == want && current.height == want) return;
            compact.setLayoutParams(size > 0
                    ? new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.CENTER_HORIZONTAL)
                    : new FrameLayout.LayoutParams(-1, -1));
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
            applyCompactInset();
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
            boolean wrapped = !editing && !locked && usesNativeTouch();
            setImportantForAccessibility(wrapped ? IMPORTANT_FOR_ACCESSIBILITY_NO : IMPORTANT_FOR_ACCESSIBILITY_YES);
            pageContent.setImportantForAccessibility(locked ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            if (nativeView != null) nativeView.setImportantForAccessibility(wrapped
                    ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (source instanceof FolderSource) {
                // 큰 원은 안의 타일이 직접 받고, 작은 원 칸은 폴더가 받아 펼친다.
                return isDeviceLocked.getAsBoolean() || inFolderOverflow(this, event.getX(), event.getY());
            }
            return isDeviceLocked.getAsBoolean() || !usesNativeTouch() || super.onInterceptTouchEvent(event);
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
                setStateDescription(next.status());
                material.invalidate();
                caption.invalidate();
                updateTileName();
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
            float widthProgress = clampedProgress((getWidth() - unit) / (float) pitch());
            float heightProgress = clampedProgress((getHeight() - unit) / (float) pitch());
            float corner = Math.min(getWidth(), getHeight())
                    * (.5f - .28f * Math.min(widthProgress, heightProgress));
            if (source instanceof NativeTile tile) {
                float round = Math.min(getWidth(), getHeight()) / 2f;
                float radius = corner;
                for (int i = 0; i < renderers.length; i++) {
                    if (renderers[i] != null && TileLayout.SIZES.get(i).rows() == 2) {
                        radius = tile.updateSquareMaterial(renderers[i], radius);
                    }
                }
                corner = round + (radius - round) * Math.min(widthProgress, heightProgress);
            } else if (source instanceof NativeWidgets.Media media && nativeView != null) {
                corner = media.cornerRadius(nativeView, corner);
            }
            grip.followCorner(Math.max(dp(2), corner));
            if (source instanceof FolderSource) layoutFolderMembers(this);
        }

        private int ringerSegment = -1;
        private final int[] ringerLocation = new int[2];

        // 벨소리 3단 선택: 모드 변경은 순정처럼 손을 뗄 때 하고,
        // 끄는 동안 손가락이 다른 칸으로 넘어갈 때마다 진동만 준다.
        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (editing || isDeviceLocked.getAsBoolean() || !(source instanceof NativeTile tile)
                    || !tile.isThreeStageView(nativeView)) {
                ringerSegment = -1;
                return super.dispatchTouchEvent(event);
            }
            int action = event.getActionMasked();
            int segment = ringerSegmentAt(event);
            if (action == MotionEvent.ACTION_DOWN) {
                ringerSegment = segment;
            } else if (action == MotionEvent.ACTION_MOVE && segment >= 0 && ringerSegment >= 0
                    && segment != ringerSegment) {
                ringerSegment = segment;
                performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                ringerSegment = -1;
            }
            return super.dispatchTouchEvent(event);
        }

        private int ringerSegmentAt(MotionEvent event) {
            int slot = renderedSpan == null ? -1 : TileLayout.SIZES.indexOf(renderedSpan);
            View segments = slot >= 0 ? rendererContent[slot] : null;
            if (segments == null || segments.getWidth() <= 0) return -1;
            segments.getLocationOnScreen(ringerLocation);
            float x = (event.getRawX() - ringerLocation[0]) / segments.getWidth();
            return Math.max(0, Math.min(2, (int) Math.floor(x * 3)));
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isDeviceLocked.getAsBoolean() && !editing && state != null && state.secondary()
                    && cell.span().equals(TileLayout.Span.WIDE)
                    && event.getActionMasked() == MotionEvent.ACTION_UP
                    && event.getX() >= getWidth() * .52f && isPressed()) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.onTouchEvent(cancel);
                cancel.recycle();
                source.secondaryClick(this);
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(editing ? View.class.getName() : android.widget.Button.class.getName());
            if (editing) {
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(RESIZE_ACTION,
                        localized("Change size", "Изменить размер", "크기 변경")));
                if (source.removable()) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(REMOVE_ACTION,
                            localized("Remove", "Удалить", "삭제")));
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
                remove.accept(source.id());
                return true;
            }
            return super.performAccessibilityAction(action, arguments);
        }

        private boolean folderMaterialTried;
        private NativeTile.PanelMaterial folderMaterial;
        // 순정 미디어 타일 모서리(있으면 폴더도 똑같은 곡선)
        private ViewOutlineProvider stockOutline;
        private boolean stockLayers;
        private final Path stockRim = new Path();

        /**
         * 폴더 바탕에 순정 패널 재질을 입힌다. 재질을 바탕 뷰 자체에 붙이고 그 뷰의 둥근 외곽선으로
         * 자르므로 모서리가 매끄럽고, 재질의 테두리 빛도 같은 모양을 따라간다.
         */
        private boolean installFolderMaterial() {
            if (!folderMaterialTried) {
                NativeTile tile = anyNativeTile();
                if (tile == null) return false;
                folderMaterialTried = true;
                stockOutline = tile.panelOutline();
                if (stockOutline != null) {
                    material.setOutlineProvider(stockOutline);
                } else material.setOutlineProvider(new ViewOutlineProvider() {
                    @Override public void getOutline(View view, Outline outline) {
                        squircleOutline(view, outline, Math.min(view.getWidth(), view.getHeight()) * FOLDER_ROUND);
                    }
                });
                folderMaterial = tile.panelMaterial(material, null);
                if (folderMaterial != null) {
                    material.setClipToOutline(true);
                    if (stockOutline != null) {
                        // 순정 미디어 타일과 같은 외곽선이면 바탕 층 + 테마 층(겉면 유리·빛)을 그대로 겹쳐
                        // 미디어 타일과 똑같이 보이게 한다.
                        stockLayers = true;
                        material.setBackground(stackedMaterial(folderMaterial));
                    }
                }
            }
            return folderMaterial != null;
        }

        private void drawFallback(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            if (source instanceof FolderSource) {
                // 폴더 바탕: 순정 2×2 타일과 같은 둥글기
                float round = Math.min(w, h) * FOLDER_ROUND;
                surface.set(0.7f, 0.7f, w - .7f, h - .7f);
                if (installFolderMaterial()) {
                    if (stockLayers) {
                        // 순정 재질이 겉면과 빛(테두리)까지 그린다. 편집 중에도 테두리를 더 얹지 않는다:
                        // 순정 테두리와 곡률이 달라 모서리에서 선이 이중으로 겹쳐 보이기 때문.
                    } else {
                        drawMaterialFilled(canvas, folderMaterial.baseLayer(), w, h);
                        drawSoftRim(canvas, surface, round, paint, 1f);
                    }
                } else {
                    drawGlass(canvas, surface, round, paint, 0f, editing);
                }
                return;
            }
            float radius = Math.min(w, h) * (.49f - .17f * Math.min(
                    Math.max(0, (w - unit) / pitch()), Math.max(0, (h - unit) / pitch())));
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
            float w = getWidth(), h = getHeight();
            if (w == 0 || h == 0 || state == null || renderedSpan == null) return;
            if (source instanceof FolderSource) return;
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
            float wide = blending ? widthBlend : renderedSpan.columns() == 2 ? 1 : 0;
            float tall = blending ? heightBlend : renderedSpan.rows() == 2 ? 1 : 0;
            float visible = (1 - (1 - tall) * (1 - wide)) * alphaMultiplier;
            if (visible < .005f) return;
            float start = Math.min(dp(65), w * .46f);
            float left = start + (dp(14) - start) * tall;
            float middle = h / 2 - dp(3);
            float baseline = middle + (h - dp(34) - middle) * tall;
            float maxWidth = w - left - dp(12);
            int alpha = Math.round(255 * visible) << 24;
            drawText(canvas, state.label(), left, baseline, maxWidth, sp(14),
                    alpha | 0xf5f5f5, LABEL_FONT);
            drawText(canvas, state.status(), left, baseline + dp(17), maxWidth, sp(12),
                    (Math.round(255 * visible * .8f) << 24) | 0xe9edf2,
                    Typeface.DEFAULT);
        }

        private void drawIcon(Canvas canvas, float w, float h, boolean compact, boolean active) {
            float iconSize = Math.min(unit * .37f, dp(36));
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

        View tileNameHost;
        TextView tileName;

        // 1×1 타일 이름: ColorOS 순정 QsLabelView를 동그라미 아래에 붙인다(안 되면 일반 TextView).
        void updateTileName() {
            boolean show = tileNames && (owner == null || expanded) && source instanceof NativeTile && nativeView != null
                    && TileLayout.Span.SMALL.equals(renderedSpan) && !blending
                    && !(gesture == this && (moving || resizing))
                    && state != null && !TextUtils.isEmpty(state.label());
            if (!show) {
                if (tileNameHost != null && tileNameHost.getVisibility() != GONE) tileNameHost.setVisibility(GONE);
                return;
            }
            if (tileNameHost == null) createTileName();
            if (tileNameHost == null) return;
            int width = unit + gap;
            // 칸 높이보다 아래로 나가므로 높이를 직접 정해야 FrameLayout이 남은 높이로 잘라내지 않는다.
            int height = tileNameLineHeight + 2 * dp(TILE_NAME_SLACK_DP);
            // 다음 줄 위쪽에서 순정 위 여백만큼 띄운 자리에 이름 줄을 둔다(동그라미 쪽으로 붙임).
            int top = unit + gap - tileNameTop - tileNameLineHeight - dp(TILE_NAME_SLACK_DP);
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) tileNameHost.getLayoutParams();
            if (params.width != width || params.height != height || params.topMargin != top) {
                params.width = width;
                params.height = height;
                params.topMargin = top;
                tileNameHost.setLayoutParams(params);
            }
            if (!TextUtils.equals(tileName.getText(), state.label())) tileName.setText(state.label());
            tileName.setTextColor(state.state() == 0 ? 0x99ffffff : 0xe6ffffff);
            if (tileNameHost.getVisibility() != VISIBLE) tileNameHost.setVisibility(VISIBLE);
        }

        private void createTileName() {
            // 순정 QsLabelView는 자체 측정·말줄임 규칙 때문에 칸 밖에서 "…"로 줄어들어,
            // 글꼴만 순정 뷰에서 가져오고 표시는 일반 TextView로 한다.
            TextView label = new TextView(getContext());
            label.setTypeface(LABEL_FONT);
            if (stockLabel != null) {
                try {
                    View stock = (View) stockLabel.newInstance(getContext());
                    TextView stockText = (TextView) stockLabelText.invoke(stock);
                    if (stockText.getTypeface() != null) label.setTypeface(stockText.getTypeface());
                    label.setLetterSpacing(stockText.getLetterSpacing());
                } catch (ReflectiveOperationException | RuntimeException error) {
                    Log.d(ControlCentreModule.TAG, "Stock tile label unavailable", error);
                }
            }
            View host = label;
            label.setTextSize(TypedValue.COMPLEX_UNIT_PX, tileNameTextSize);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setGravity(Gravity.CENTER);
            label.setIncludeFontPadding(false);
            host.setPadding(0, 0, 0, 0);
            if (host instanceof ViewGroup group) {
                group.setClipChildren(false);
                group.setClipToPadding(false);
            }
            if (label != host) {
                ViewGroup.LayoutParams inner = label.getLayoutParams();
                if (inner != null) {
                    inner.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    label.setLayoutParams(inner);
                }
            }
            host.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            host.setClickable(false);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(unit + gap,
                    tileNameLineHeight + 2 * dp(TILE_NAME_SLACK_DP), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            verticalContent.addView(host, params);
            tileNameHost = host;
            tileName = label;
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
            paint.setColor(0xffe6edf9);
            canvas.drawCircle(dp(10), dp(10), dp(9), paint);
            paint.setColor(0xff304258);
            paint.setStrokeWidth(dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(dp(6), dp(10), dp(14), dp(10), paint);
        }
    }
}
