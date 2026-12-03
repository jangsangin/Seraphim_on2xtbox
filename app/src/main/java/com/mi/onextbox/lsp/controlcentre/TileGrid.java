package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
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
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.util.TypedValue;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import android.view.animation.DecelerateInterpolator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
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
        Map<String, TileSource> incoming = new LinkedHashMap<>();
        for (TileSource source : sources) incoming.put(source.id(), source);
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
        requestLayout();
    }

    void setProfile(TileLayout layout, GridPreferences preferences) {
        cancelGesture();
        lastFullWidthResize = null;
        this.layout = layout;
        this.preferences = preferences;
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        for (TileView view : views) {
            sizes.add(view.source.allowedSize(preferences.size(view.source.id(), view.initialSize)));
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
        if (!enabled) cancelGesture();
        for (TileView view : tiles.values()) {
            if (enabled) view.start(); else view.stop();
        }
    }

    void setEditing(boolean enabled) {
        if (editing == enabled) return;
        cancelGesture();
        editing = enabled;
        for (TileView view : tiles.values()) {
            if (!enabled) view.cancelMotion();
            view.updateAccessibility();
            view.grip.setVisibility(enabled ? VISIBLE : INVISIBLE);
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
        if (locked) cancelGesture();
        for (TileView view : views) view.updateAccessibility();
    }

    boolean hasTiles() {
        return !views.isEmpty();
    }

    void dispose() {
        removeCallbacks(restoreAncestorClipping);
        lifted = null;
        restoreAncestorClipping();
        setListening(false);
        for (TileView view : views) {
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
        if (child == lifted && !liftedPass && liftsGesture()) return false;
        return (nativeSwipePage < 0 || layout.page(((TileView) child).cell) == nativeSwipePage)
                && super.drawChild(canvas, child, drawingTime);
    }

    private final List<Runnable> clipRestorers = new ArrayList<>();
    private final Runnable restoreAncestorClipping = this::restoreAncestorClipping;
    private static final long CLIP_RESTORE_DELAY_MS = 450;
    private boolean liftedPass;
    private View lifted;

    private boolean liftsGesture() {
        return lifted != null && lifted.getParent() == this && getParent() instanceof Pager;
    }

    void drawLiftedTile(Canvas canvas, long drawingTime) {
        if (!liftsGesture()) return;
        liftedPass = true;
        try {
            super.drawChild(canvas, lifted, drawingTime);
        } finally {
            liftedPass = false;
        }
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
        if (gesture != null) return;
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
        resizing = view.grip.hit(x, y);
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
                float travelX = resistedTravel(dx, resizeStart.width(), spanPixels(snap.columns()));
                float travelY = resistedTravel(dy, resizeStart.height(), spanPixels(snap.rows()));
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
                cycleSize(view);
            } else if (removing && !dragged) {
                remove.accept(view.source.id());
            } else if (moving) {
                commitDrop(view, dx, dy);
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
        height = Math.max(minHeight - resizeOvertravel, Math.min(maxHeight + resizeOvertravel, height));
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
            postDelayed(previewOccupiedDrop, DROP_DWELL_MS);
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
        if (!moving || gesture == null || hoverCell == null) return;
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
        if (!editing) return;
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
        return getResources().getConfiguration().getLocales().get(0).getLanguage().equals("ru")
                ? russian : english;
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

        TileView(TileSource source) {
            super(TileGrid.this.getContext());
            this.source = source;
            initialSize = source.allowedSize(preferences.size(source.id(), source.defaultSize()));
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
            int size = compactCircle();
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
                        localized("Change size", "Изменить размер")));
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
                remove.accept(source.id());
                return true;
            }
            return super.performAccessibilityAction(action, arguments);
        }

        private void drawFallback(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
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
            boolean show = tileNames && source instanceof NativeTile && nativeView != null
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
