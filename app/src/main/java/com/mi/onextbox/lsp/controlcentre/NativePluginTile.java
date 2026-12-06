package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.HardwareRenderer;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RenderNode;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

final class NativePluginTile implements TileSource {
    static final String DEVICE_SPEC = "innerFake_device";
    private static final Set<Object> MOUNTED_HOLDERS = Collections.newSetFromMap(new WeakHashMap<>());

    static boolean isMounted(Object holder) {
        return MOUNTED_HOLDERS.contains(holder);
    }

    record Api(Class<?> plugin, Method spec, Method label, Method itemId, Method size,
               Method columns, Method rows, Class<?> holder, Method container,
               Method findHolder, Method holderId, Method recommended, Method isEditing, Method setEditing,
               Method personalSize, Sizing sizing, CardMetrics cardMetrics) {
        static Api resolve(ClassLoader loader, Class<?> gridData) {
            try {
                Class<?> plugin = loader.loadClass("com.android.systemui.plugins.qs.QsPanelPlugin");
                Class<?> holder = loader.loadClass(
                        "com.oplus.systemui.plugins.qs.customize.view.viewholder.EditablePluginViewHolder");
                Class<?> recycler = loader.loadClass("androidx.recyclerview.widget.RecyclerView");
                Method size = gridData.getMethod("getSize");
                Method recommended = null;
                try {
                    recommended = loader.loadClass("com.oplusos.systemui.common.feature.FeatureOption")
                            .getMethod("isSupportMyDevice");
                } catch (ReflectiveOperationException | LinkageError unavailable) {
                    // The tile renderer can work even when the feature flag has another name.
                }
                Method container = holder.getDeclaredMethod("getRealPluginContainer");
                container.setAccessible(true);
                Method isEditing = null;
                Method setEditing = null;
                try {
                    Method read = holder.getMethod("isEditMode");
                    setEditing = holder.getMethod("setEditMode", boolean.class);
                    isEditing = read;
                } catch (NoSuchMethodException unavailable) {
                    // Other firmwares can keep their own editor appearance.
                }
                Method personalSize = null;
                try {
                    personalSize = loader.loadClass("com.oplus.systemui.plugins.qs.customize.data.algorithm.DataConvertorKt")
                            .getMethod("revertToTwoCols", size.getReturnType());
                } catch (ReflectiveOperationException | LinkageError unavailable) {
                    Log.d(ControlCentreModule.TAG, "No separate personal tile sizing conversion", unavailable);
                }
                return new Api(plugin, plugin.getMethod("getSpec"), plugin.getMethod("getLabel"),
                        gridData.getMethod("getUniqueId"), size, size.getReturnType().getMethod("getColSpan"),
                        size.getReturnType().getMethod("getRowSpan"), holder, container,
                        recycler.getMethod("findViewHolderForItemId", long.class), holder.getMethod("getItemId"),
                        recommended, isEditing, setEditing, personalSize, Sizing.resolve(loader, plugin, gridData),
                        CardMetrics.resolve(loader, holder));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.d(ControlCentreModule.TAG, "Stock plug-in tile host unavailable", unavailable);
                return null;
            }
        }

        boolean supportsRecommended() {
            try {
                return recommended != null && Boolean.TRUE.equals(recommended.invoke(null));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return false;
            }
        }
    }

    private record CardMetrics(Constructor<?> size, Method layout, Method width, Method height, Method top, Method card) {
        static CardMetrics resolve(ClassLoader loader, Class<?> holder) {
            try {
                Class<?> size = loader.loadClass("com.android.systemui.plugins.qs.SpanSizeInPlugin");
                Method layout = holder.getMethod("getLayoutInfo", size);
                Class<?> constraints = layout.getReturnType();
                Method top;
                try {
                    top = constraints.getMethod("getLayoutMarginTop");
                } catch (NoSuchMethodException missingOnOlderFirmware) {
                    top = null;
                }
                return new CardMetrics(size.getConstructor(int.class, int.class), layout,
                        constraints.getMethod("getCapsuleWidth"), constraints.getMethod("getCapsuleHeight"),
                        top, holder.getMethod("getAnimatorView", int.class));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private record Sizing(Method validSizes, Method apply, Constructor<?> span) {
        static Sizing resolve(ClassLoader loader, Class<?> plugin, Class<?> gridData) {
            try {
                Class<?> span = loader.loadClass("com.android.systemui.plugins.qs.SpanSizeInPlugin");
                return new Sizing(gridData.getMethod("getAllValidSize"), plugin.getMethod("setNewSize", span),
                        span.getConstructor(int.class, int.class));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }
    }

    static NativePluginTile catalogDevice(Api api, View recycler, Object model, Object info)
            throws ReflectiveOperationException {
        if (api == null) return null;
        Object size = api.size().invoke(info);
        int width = (int) api.columns().invoke(size);
        if (width != 2 && width != 4) return null;
        return restoreCatalogDevice(api, recycler, model, new TileLayout.Span(width, 1));
    }

    static NativePluginTile restoreCatalogDevice(Api api, View recycler, Object model, TileLayout.Span size)
            throws ReflectiveOperationException {
        Class<?> modelType = model.getClass();
        Object interactor = ControlCentreModule.field(modelType, "panelPluginInteractor").get(model);
        Method getFlow = interactor.getClass().getMethod("getDataFlow");
        Object flow = getFlow.invoke(interactor);
        Object value = getFlow.getReturnType().getMethod("getValue").invoke(flow);
        if (!(value instanceof Iterable<?> plugins)) return null;
        for (Object plugin : plugins) {
            if (!api.plugin().isInstance(plugin) || !DEVICE_SPEC.equals(api.spec().invoke(plugin))) continue;
            ClassLoader loader = modelType.getClassLoader();
            Class<?> info = api.size().getDeclaringClass();
            Class<?> span = api.size().getReturnType();
            Constructor<?> spans = span.getConstructor(int.class, int.class);
            List<?> available = List.of(spans.newInstance(4, 1), spans.newInstance(2, 1));
            Object data = info.getConstructor(long.class, span, Object.class, List.class, boolean.class)
                    .newInstance(0L, spans.newInstance(size.columns(), 1), plugin, available, true);
            Class<?> cellInfo = loader.loadClass("com.oplusos.systemui.common.viewholder.CellInfo");
            LocalHolder contract = new LocalHolder(
                    api.holder().getConstructor(Context.class, ViewGroup.class, modelType),
                    api.holder().getMethod("bindData", info),
                    api.holder().getMethod("setCellInfo", cellInfo),
                    api.holder().getMethod("setListening", boolean.class),
                    api.plugin().getMethod("injectHostAbility",
                            loader.loadClass("com.android.systemui.plugins.qs.IHostAbility")));
            return new NativePluginTile(api, recycler, data, plugin, false, model, contract);
        }
        return null;
    }

    private record LocalHolder(Constructor<?> constructor, Method bind, Method setCellInfo,
                               Method listen, Method inject) {}

    private final Api api;
    private final Context context;
    private final View recycler;
    private final Object plugin;
    private final Object gridData;
    private final String id;
    private final long itemId;
    private final TileLayout.Span span;
    private final List<TileLayout.Span> sizes;
    private final Object model;
    private final LocalHolder local;

    NativePluginTile(Api api, View recycler, Object data, Object plugin, boolean personal)
            throws ReflectiveOperationException {
        this(api, recycler, data, plugin, personal, null, null);
    }

    private NativePluginTile(Api api, View recycler, Object data, Object plugin, boolean personal,
                             Object model, LocalHolder local) throws ReflectiveOperationException {
        this.api = api;
        this.model = model;
        this.local = local;
        this.recycler = recycler;
        this.plugin = plugin;
        gridData = data;
        context = recycler.getContext();
        id = (String) api.spec().invoke(plugin);
        itemId = (long) api.itemId().invoke(data);
        Object size = api.size().invoke(data);
        if (personal && api.personalSize() != null) size = api.personalSize().invoke(null, size);
        span = readSpan(size);
        List<TileLayout.Span> supported = List.of(span);
        if (api.sizing() != null && (span.equals(TileLayout.Span.WIDE) || span.equals(TileLayout.Span.FULL_WIDE))) {
            List<?> validSizes = (List<?>) api.sizing().validSizes().invoke(data);
            if (validSizes != null) {
                boolean wide = false, full = false;
                for (Object item : validSizes) {
                    TileLayout.Span valid = readSpan(item);
                    wide |= valid.equals(TileLayout.Span.WIDE);
                    full |= valid.equals(TileLayout.Span.FULL_WIDE);
                }
                if (wide && full) supported = List.of(TileLayout.Span.WIDE, TileLayout.Span.FULL_WIDE);
            }
        }
        sizes = supported;
    }

    private TileLayout.Span readSpan(Object size) throws ReflectiveOperationException {
        int columns = (int) api.columns().invoke(size);
        int rows = (int) api.rows().invoke(size);
        return new TileLayout.Span(columns >= 4 ? 4 : columns >= 2 ? 2 : 1, rows >= 2 ? 2 : 1);
    }

    boolean wraps(Object current, View list, Object data) {
        return plugin == current && recycler == list && gridData.equals(data);
    }
    @Override public String id() { return id; }
    @Override public TileLayout.Span defaultSize() { return span; }
    @Override public TileLayout.Span allowedSize(TileLayout.Span proposed) {
        return sizes.contains(proposed) ? proposed : span;
    }
    @Override public List<TileLayout.Span> resizeSizes() { return sizes; }
    @Override public boolean nativeTouch(TileLayout.Span size) { return true; }
    @Override public View createView(TileLayout.Span size) { return new Host(size); }
    @Override public boolean reuseViewOnResize() { return true; }
    @Override public void resizeView(View view, TileLayout.Span size) {
        if (view instanceof Host host) {
            host.requestedSize = size;
            host.syncSize();
        }
    }
    void previewResize(View view, float width, int compactWidth, int expandedWidth, TileLayout.Span original) {
        if (!(view instanceof Host host) || host.tile == null || compactWidth == expandedWidth) return;
        int originalWidth = original.equals(TileLayout.Span.WIDE) ? compactWidth : expandedWidth;
        if (host.resizePreview == null && Math.abs(width - originalWidth) >= 1) {
            TileLayout.Span destination = original.equals(TileLayout.Span.WIDE)
                    ? TileLayout.Span.FULL_WIDE : TileLayout.Span.WIDE;
            int destinationWidth = destination.equals(TileLayout.Span.WIDE) ? compactWidth : expandedWidth;
            host.startPreview(originalWidth, destination, destinationWidth);
        }
        if (host.resizePreview != null) {
            ResizePreview preview = host.resizePreview;
            float fraction = (width - preview.startWidth()) / (preview.endWidth() - preview.startWidth());
            float t = Math.max(0, Math.min(1, (fraction - .32f) / .36f));
            host.resizeMix = t * t * (3 - 2 * t);
            host.invalidate();
        }
    }

    void finishResize(View view, TileLayout.Span size) {
        if (!(view instanceof Host host)) return;
        if (host.resizePreview == null) return;
        host.resizePreview = null;
        host.requestedSize = size;
        host.beginFadeGuard();
        host.syncSize();
        host.keepOpaque(400);
        host.requestLayout();
        host.invalidate();
    }

    @Override public void stop() {}

    @Override public void start(Consumer<State> observer) {
        try {
            observer.accept(new State((CharSequence) api.label().invoke(plugin), null, null, "", 0, 1, false, false));
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.d(ControlCentreModule.TAG, "Plug-in tile label unavailable", unavailable);
        }
    }

    void refresh(View view, boolean mounted, boolean editing) {
        if (view instanceof Host host) {
            host.editing = editing;
            if (mounted) host.mount();
            else host.restore();
        }
    }

    private record ResizePreview(Bitmap previous, int startWidth, int endWidth) {}

    private final class Host extends FrameLayout {
        private View tile;
        private ViewGroup home;
        private ViewGroup.LayoutParams params;
        private Object owner;
        private int index;
        private float stockScaleX, stockScaleY, stockPivotX, stockPivotY, stockTranslationX, stockTranslationY;
        private int actualCardRight, actualCardBottom;
        private boolean editing;
        private final Paint snapshotPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Path pillClip = new Path();
        private ResizePreview resizePreview;
        private float resizeMix;
        // Fade guard: alpha of every view in the stock card right before setNewSize(), plus the
        // views that were actually seen fading afterwards. Only those views are held in place.
        private final Map<View, Float> alphaBaseline = new WeakHashMap<>();
        private final Set<View> fadedViews = Collections.newSetFromMap(new WeakHashMap<>());
        private int guardWindows;
        // The only view the stock plug-in was seen fading (logcat: com.android.systemui:id/row_layout).
        // Resolved by name, never by number, so it survives firmware updates. If the name cannot be
        // resolved, every view that fades is held instead.
        private Integer fadeViewId;
        private TileLayout.Span requestedSize;
        // Unknown until the first mount: the stock plug-in may still hold another size (for example a
        // 4x1 layout from before), so the requested size is always applied once when it is mounted.
        private TileLayout.Span appliedSize;

        Host(TileLayout.Span size) {
            super(context);
            requestedSize = size;
            setClipChildren(false);
        }

        private void startPreview(int originalWidth, TileLayout.Span destination, int destinationWidth) {
            if (getWidth() <= 0 || getHeight() <= 0) return;
            RenderNode previous = new RenderNode("My Devices resize");
            previous.setPosition(0, 0, getWidth(), getHeight());
            Canvas canvas = previous.beginRecording();
            try {
                canvas.translate(tile.getX(), tile.getY());
                canvas.scale(tile.getScaleX(), tile.getScaleY());
                tile.draw(canvas);
            } catch (RuntimeException unavailable) {
                Log.d(ControlCentreModule.TAG, "Unable to record the outgoing My Devices layout", unavailable);
                resizePreview = new ResizePreview(null, originalWidth, destinationWidth);
                return;
            } finally {
                previous.endRecording();
            }
            Bitmap snapshot = renderSnapshot(previous, getWidth(), getHeight());
            if (snapshot == null) {
                resizePreview = new ResizePreview(null, originalWidth, destinationWidth);
                return;
            }
            resizePreview = new ResizePreview(snapshot, originalWidth, destinationWidth);
            resizeMix = 0;
            requestedSize = destination;
            beginFadeGuard();
            syncSize();
            keepOpaque(400);
        }

        /**
         * The stock plug-in fades some of its views out and back in when setNewSize() changes the
         * layout. Remember the alpha of every view before the resize, then watch which views the
         * plug-in actually fades and hold only those at their original alpha for a short window.
         * Views that never change alpha are not touched. Call right before the size change.
         */
        private void beginFadeGuard() {
            if (tile == null) return;
            if (guardWindows == 0) {
                alphaBaseline.clear();
                fadedViews.clear();
            }
            recordAlpha(tile);
        }

        private void recordAlpha(View view) {
            // putIfAbsent: a view already recorded by a running window may be mid-fade now.
            alphaBaseline.putIfAbsent(view, view.getAlpha());
            if (view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) recordAlpha(group.getChildAt(i));
            }
        }

        private String resourceName(View view) {
            if (view.getId() == View.NO_ID) return "none";
            try {
                return view.getResources().getResourcePackageName(view.getId()) + ":id/"
                        + view.getResources().getResourceEntryName(view.getId());
            } catch (RuntimeException unavailable) {
                return "?";
            }
        }

        private int fadeViewId() {
            if (fadeViewId == null) {
                fadeViewId = tile == null ? 0 : tile.getResources().getIdentifier(
                        "row_layout", "id", "com.android.systemui");
            }
            return fadeViewId;
        }

        private void holdFadedViews(View view) {
            // A view that appeared after the snapshot has no baseline; assume it is meant to be opaque.
            Float recorded = alphaBaseline.get(view);
            float expected = recorded != null ? recorded : 1f;
            int target = fadeViewId();
            if ((target == 0 || view.getId() == target) && view.getAlpha() != expected) {
                if (fadedViews.add(view)) {
                    Log.d(ControlCentreModule.TAG, "Stock plug-in fades " + view.getClass().getName()
                            + " (id=" + view.getId() + ", name=" + resourceName(view) + ") from " + expected);
                }
                view.setAlpha(expected);
            }
            if (view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) holdFadedViews(group.getChildAt(i));
            }
        }

        private void keepOpaque(long millis) {
            if (tile == null) return;
            final long until = android.os.SystemClock.uptimeMillis() + millis;
            guardWindows++;
            getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    if (tile == null || android.os.SystemClock.uptimeMillis() > until) {
                        android.view.ViewTreeObserver observer = getViewTreeObserver();
                        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
                        if (--guardWindows <= 0) {
                            guardWindows = 0;
                            alphaBaseline.clear();
                            fadedViews.clear();
                        }
                        return true;
                    }
                    holdFadedViews(tile);
                    return true;
                }
            });
            invalidate();
        }

        private Bitmap renderSnapshot(RenderNode content, int width, int height) {
            try (ImageReader reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2,
                    HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)) {
                HardwareRenderer renderer = new HardwareRenderer();
                try {
                    renderer.setOpaque(false);
                    renderer.setSurface(reader.getSurface());
                    renderer.setContentRoot(content);
                    renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
                    try (Image image = reader.acquireNextImage()) {
                        if (image == null) return null;
                        try (HardwareBuffer buffer = image.getHardwareBuffer()) {
                            return buffer == null ? null : Bitmap.wrapHardwareBuffer(buffer, null);
                        }
                    }
                } finally {
                    renderer.destroy();
                }
            } catch (RuntimeException unavailable) {
                Log.d(ControlCentreModule.TAG, "Unable to retain the outgoing My Devices layout", unavailable);
                return null;
            }
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            ResizePreview preview = resizePreview;
            if (preview == null || !canvas.isHardwareAccelerated()) {
                super.dispatchDraw(canvas);
                return;
            }
            int clip = canvas.save();
            // Match the tile's pill shape so the right edge stays round while the size changes.
            float radius = Math.min(getWidth(), getHeight()) / 2f;
            pillClip.reset();
            pillClip.addRoundRect(0, 0, getWidth(), getHeight(), radius, radius, Path.Direction.CW);
            canvas.clipPath(pillClip);
            if (preview.previous() == null) {
                fitPreview(canvas, preview.startWidth());
                super.dispatchDraw(canvas);
                canvas.restoreToCount(clip);
                return;
            }
            if (resizeMix < 1) {
                Bitmap previous = preview.previous();
                int saved = canvas.save();
                fitPreview(canvas, previous.getWidth());
                snapshotPaint.setAlpha(Math.round((1 - resizeMix) * 255));
                canvas.drawBitmap(previous, 0f, 0f, snapshotPaint);
                canvas.restoreToCount(saved);
            }
            if (resizeMix > 0) {
                int layer = canvas.saveLayerAlpha(0, 0, getWidth(), getHeight(), Math.round(resizeMix * 255));
                fitPreview(canvas, preview.endWidth());
                super.dispatchDraw(canvas);
                canvas.restoreToCount(layer);
            }
            canvas.restoreToCount(clip);
        }

        private void fitPreview(Canvas canvas, int contentWidth) {
            float scale = Math.min(1, getWidth() / (float) Math.max(1, contentWidth));
            canvas.translate(0, (1 - scale) * getHeight() / 2);
            canvas.scale(scale, scale);
        }

        private int previewViewportWidth(int width) {
            if (resizePreview == null) return width;
            return resizePreview.previous() == null ? resizePreview.startWidth() : resizePreview.endWidth();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            if (tile == null) return;
            int width = previewViewportWidth(getMeasuredWidth());
            int height = getMeasuredHeight();
            int nativeWidth = Math.max(width, actualCardRight);
            int nativeHeight = Math.max(height, actualCardBottom);
            CardMetrics metrics = api.cardMetrics();
            if (metrics != null && owner != null) {
                try {
                    Object nativeSize = metrics.size().newInstance(requestedSize.columns(), requestedSize.rows());
                    Object constraints = metrics.layout().invoke(owner, nativeSize);
                    if (constraints != null) {
                        nativeWidth = Math.max(nativeWidth, (int) metrics.width().invoke(constraints));
                        int top = metrics.top() == null ? 0 : Math.max(0, (int) metrics.top().invoke(constraints));
                        nativeHeight = Math.max(nativeHeight, (int) metrics.height().invoke(constraints) + top);
                    }
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    // The mounted contents still provide a fallback for a missing metrics contract.
                }
            }
            if (resizePreview == null && tile instanceof ViewGroup container) {
                for (int i = 0; i < container.getChildCount(); i++) {
                    View child = container.getChildAt(i);
                    if (child.getVisibility() == GONE) continue;
                    int childWidth = child.getMeasuredWidth(), childHeight = child.getMeasuredHeight();
                    if (child.getLayoutParams() instanceof MarginLayoutParams margins) {
                        childWidth += Math.max(0, margins.leftMargin) + Math.max(0, margins.rightMargin);
                        childHeight += Math.max(0, margins.topMargin) + Math.max(0, margins.bottomMargin);
                    }
                    nativeWidth = Math.max(nativeWidth, childWidth);
                    nativeHeight = Math.max(nativeHeight, childHeight);
                }
            }
            // Keep the stock card's own aspect ratio (the 4x1 card is a wide pill) and centre it,
            // rather than stretching X and Y independently, which squashes its contents.
            float scale = Math.min(width / (float) Math.max(1, nativeWidth),
                    height / (float) Math.max(1, nativeHeight));
            if (!(scale > 0) || Float.isInfinite(scale)) scale = 1;
            tile.measure(MeasureSpec.makeMeasureSpec(nativeWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(nativeHeight, MeasureSpec.EXACTLY));
            tile.setPivotX(0);
            tile.setPivotY(0);
            tile.setScaleX(scale);
            tile.setScaleY(scale);
            tile.setTranslationX(Math.max(0f, (width - nativeWidth * scale) / 2f));
            tile.setTranslationY(Math.max(0f, (height - nativeHeight * scale) / 2f));
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            CardMetrics metrics = api.cardMetrics();
            if (tile == null || owner == null || metrics == null) return;
            try {
                Object result = metrics.card().invoke(owner, 0);
                if (!(result instanceof View child)) return;
                int measuredRight = child.getWidth(), measuredBottom = child.getHeight();
                View current = child;
                while (current != tile && current.getParent() instanceof View parent) {
                    measuredRight += Math.round(current.getX());
                    measuredBottom += Math.round(current.getY());
                    current = parent;
                }
                if (current != tile) return;
                int viewportWidth = previewViewportWidth(getWidth());
                boolean wider = measuredRight > tile.getMeasuredWidth() && measuredRight < viewportWidth * 2;
                boolean taller = measuredBottom > tile.getMeasuredHeight() && measuredBottom < getHeight() * 2;
                if (wider) actualCardRight = measuredRight;
                if (taller) actualCardBottom = measuredBottom;
                if (wider || taller) post(this::requestLayout);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                // The size reported by the stock holder remains available.
            }
        }

        private void syncSize() {
            if (tile == null || requestedSize.equals(appliedSize) || api.sizing() == null) return;
            applySize(requestedSize);
            actualCardRight = actualCardBottom = 0;
            requestLayout();
        }

        private void applySize(TileLayout.Span size) {
            try {
                Sizing sizing = api.sizing();
                sizing.apply().invoke(plugin, sizing.span().newInstance(size.columns(), size.rows()));
                appliedSize = size;
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                Log.w(ControlCentreModule.TAG, "Unable to resize the stock plug-in tile", unavailable);
            }
        }

        void mount() {
            if (!isAttachedToWindow()) return;
            try {
                if (local != null) {
                    if (tile == null) mountLocal();
                    return;
                }
                Object holder = api.findHolder().invoke(recycler, itemId);
                if (!api.holder().isInstance(holder)) {
                    restore();
                    return;
                }
                View nativeView = (View) api.container().invoke(holder);
                if (nativeView != null && nativeView == tile && tile.getParent() == this) return;
                restore();
                if (nativeView != null && nativeView.getParent() instanceof ViewGroup parent) {
                    home = parent;
                    owner = holder;
                    params = nativeView.getLayoutParams();
                    index = parent.indexOfChild(nativeView);
                    stockScaleX = nativeView.getScaleX();
                    stockScaleY = nativeView.getScaleY();
                    stockPivotX = nativeView.getPivotX();
                    stockPivotY = nativeView.getPivotY();
                    stockTranslationX = nativeView.getTranslationX();
                    stockTranslationY = nativeView.getTranslationY();
                    tile = nativeView;
                    parent.removeView(nativeView);
                    addView(nativeView, new FrameLayout.LayoutParams(-1, -1));
                    MOUNTED_HOLDERS.add(holder);
                    if (api.isEditing() != null && Boolean.TRUE.equals(api.isEditing().invoke(holder))) {
                        api.setEditing().invoke(holder, false);
                    }
                    syncSize();
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                if (local != null && owner != null) {
                    Log.w(ControlCentreModule.TAG, "Unable to mount My Devices", unavailable);
                }
                restore();
            }
        }

        private void mountLocal() throws ReflectiveOperationException {
            Object adapter = recycler.getClass().getMethod("getAdapter").invoke(recycler);
            if (adapter == null) return;
            Object cellInfo = adapter.getClass().getMethod("getCellInfo").invoke(adapter);
            if (cellInfo == null) return;
            owner = local.constructor().newInstance(context, recycler, model);
            local.setCellInfo().invoke(owner, cellInfo);
            local.bind().invoke(owner, gridData);
            View nativeView = (View) api.container().invoke(owner);
            if (nativeView == null) return;
            if (nativeView.getParent() instanceof ViewGroup parent) parent.removeView(nativeView);
            tile = nativeView;
            stockScaleX = nativeView.getScaleX();
            stockScaleY = nativeView.getScaleY();
            stockPivotX = nativeView.getPivotX();
            stockPivotY = nativeView.getPivotY();
            stockTranslationX = nativeView.getTranslationX();
            stockTranslationY = nativeView.getTranslationY();
            addView(nativeView, new FrameLayout.LayoutParams(-1, -1));
            local.listen().invoke(owner, true);
            syncSize();
        }

        void restore() {
            if (tile == null && owner == null) return;
            View nativeView = tile;
            resizePreview = null;
            guardWindows = 0;
            alphaBaseline.clear();
            fadedViews.clear();
            if (local != null) {
                try {
                    if (owner != null) local.listen().invoke(owner, false);
                    local.inject().invoke(plugin, new Object[]{null});
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    Log.d(ControlCentreModule.TAG, "Unable to detach My Devices", unavailable);
                }
            }
            if (nativeView == null) {
                owner = null;
                return;
            }
            tile = null;
            actualCardRight = actualCardBottom = 0;
            nativeView.setScaleX(stockScaleX);
            nativeView.setScaleY(stockScaleY);
            nativeView.setPivotX(stockPivotX);
            nativeView.setPivotY(stockPivotY);
            nativeView.setTranslationX(stockTranslationX);
            nativeView.setTranslationY(stockTranslationY);
            MOUNTED_HOLDERS.remove(owner);
            if (nativeView.getParent() == this) removeView(nativeView);
            try {
                if (nativeView.getParent() == null && home != null && owner != null
                        && (long) api.holderId().invoke(owner) == itemId) {
                    if (appliedSize != null && !appliedSize.equals(span)) applySize(span);
                    home.addView(nativeView, Math.min(Math.max(0, index), home.getChildCount()), params);
                    if (editing && api.setEditing() != null) api.setEditing().invoke(owner, true);
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                Log.d(ControlCentreModule.TAG, "Stock plug-in holder changed before restore", unavailable);
            }
            home = null;
            params = null;
            owner = null;
            appliedSize = null;
        }

        @Override protected void onDetachedFromWindow() {
            restore();
            super.onDetachedFromWindow();
        }
    }
}
