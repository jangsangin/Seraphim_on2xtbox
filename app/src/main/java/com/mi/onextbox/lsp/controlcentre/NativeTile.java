package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibratorManager;
import android.text.TextUtils;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.WeakHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class NativeTile implements TileSource {
    private static final String RINGER_MODE = "ringermode";

    static final class Api {
        final Class<?> callback, toggleState;
        final Method addCallback, removeCallback, getState, getLabel, listening;
        final Method click, longClick, secondaryClick, fromView, iconDrawable;
        final Constructor<?> iconView, compactView, wideView, largeView;
        private final RingerViews ringer;
        final Method spanSize, init, setStateImmediately, onStateChanged, onRecycle;
        /** Rebuild a tile view's material after a theme change (Yamada 1.0.180); null when unavailable. */
        final Method tileViewSize, drawableUpdate;
        final Method tileIcon, iconImage, clickExpandable, expandableView;
        final SquareMaterial squareMaterial;
        final NativeOutline outline;
        final FolderTileStroke folderStroke;
        final Object expandableFactory;
        final Object spans;
        final Field label, importantLabel, secondary, stateDescription, vendorDescription, state, icon, iconSupplier;
        final Field tint, toggleable, dualTarget, handlesSecondaryClick, handlesLongClick, wideLabels, largeLabels;

        Api(ClassLoader loader) throws ReflectiveOperationException {
            String name = "com.android.systemui.plugins.qs.QSTile";
            Class<?> tile = loader.loadClass(name);
            Class<?> tileState = loader.loadClass(name + "$State");
            Class<?> expandable = loader.loadClass("com.android.systemui.animation.Expandable");
            callback = loader.loadClass(name + "$Callback");
            toggleState = loader.loadClass(name + "$BooleanState");
            addCallback = tile.getMethod("addCallback", callback);
            removeCallback = tile.getMethod("removeCallback", callback);
            getState = tile.getMethod("getState");
            getLabel = tile.getMethod("getTileLabel");
            listening = tile.getMethod("setListening", Object.class, boolean.class);
            click = tile.getMethod("click", expandable);
            longClick = tile.getMethod("longClick", expandable);
            secondaryClick = tile.getMethod("secondaryClick", expandable);
            expandableFactory = expandable.getField("Companion").get(null);
            fromView = expandableFactory.getClass().getMethod("fromView", View.class);
            iconDrawable = loader.loadClass(name + "$Icon").getMethod("getDrawable", Context.class);
            label = tileState.getField("label");
            importantLabel = tileState.getField("importantLabel");
            secondary = tileState.getField("secondaryLabel");
            stateDescription = tileState.getField("stateDescription");
            vendorDescription = tileState.getField("labelDesc");
            state = tileState.getField("state");
            icon = tileState.getField("icon");
            iconSupplier = tileState.getField("iconSupplier");
            tint = tileState.getField("colorfulConfig");
            Field toggle;
            try {
                toggle = tileState.getField("toggleable");
            } catch (NoSuchFieldException olderTile) {
                toggle = null;
            }
            toggleable = toggle;
            dualTarget = tileState.getField("dualTarget");
            handlesSecondaryClick = tileState.getField("handlesSecondaryClick");
            handlesLongClick = tileState.getField("handlesLongClick");

            String ui = "com.oplus.systemui.plugins.qs.customize.view.tile.";
            Class<?> span = loader.loadClass("com.oplusos.systemui.common.model.SpanSize");
            Class<?> spanCache = loader.loadClass("com.oplusos.systemui.common.model.SpanCache");
            spans = spanCache.getField("INSTANCE").get(null);
            spanSize = spanCache.getMethod("spanSize", int.class, int.class);
            Class<?> base = loader.loadClass(ui + "OplusQSResizeableTileView");
            Class<?> iconType = loader.loadClass("com.android.systemui.plugins.qs.QSIconView");
            Class<?> labelType = loader.loadClass(ui + "QsLabelView");
            Class<?> iconClass = loader.loadClass(ui + "OplusQSIconView");
            Constructor<?> iconConstructor;
            try {
                iconConstructor = iconClass.getConstructor(Context.class, span, boolean.class);
            } catch (NoSuchMethodException olderIcon) {
                iconConstructor = iconClass.getConstructor(Context.class, span);
            }
            iconView = iconConstructor;
            tileIcon = base.getMethod("getIconView");
            clickExpandable = base.getMethod("getClickExpandView");
            expandableView = expandable.getMethod("getView");
            iconImage = iconClass.getMethod("getIconView");
            compactView = loader.loadClass(base.getName() + "OneXOne").getConstructor(Context.class, iconType, labelType);
            Class<?> wide = loader.loadClass(base.getName() + "TwoXOne");
            wideView = wide.getConstructor(Context.class, iconType, labelType);
            wideLabels = ControlCentreModule.field(wide, "labelContainer");
            Class<?> large = loader.loadClass(base.getName() + "TwoXTwo");
            largeView = large.getConstructor(Context.class, iconType, labelType);
            largeLabels = ControlCentreModule.field(large, "labelContainer");
            RingerViews threeStage = null;
            try {
                Class<?> modeIcon = loader.loadClass(ui + "OplusQSThreeStageIconView");
                Class<?> modeView = loader.loadClass(ui + "OplusQSResizeableThreeStageView");
                Class<?> modeLayout = loader.loadClass(ui + "OplusQSThreeStageLayout");
                threeStage = new RingerViews(modeIcon.getConstructor(Context.class),
                        modeView.getConstructor(Context.class, iconType, labelType),
                        modeIcon.getMethod("getIconView"), modeLayout.getMethod("setTranslationXAndScale"));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.d(ControlCentreModule.TAG, "Native three-stage ringer view is unavailable", unavailable);
            }
            ringer = threeStage;
            outline = NativeOutline.resolve(loader, base);
            folderStroke = FolderTileStroke.resolve(loader);
            squareMaterial = SquareMaterial.resolve(loader, base);
            init = base.getMethod("init", tile);
            setStateImmediately = base.getMethod("setStateImmediately", tileState);
            onStateChanged = base.getMethod("onStateChanged", tileState);
            onRecycle = base.getMethod("onRecycle");
            Method size = null;
            Method drawableUpdate = null;
            try {
                size = base.getMethod("getTileViewSize");
                drawableUpdate = base.getMethod("onDrawableUpdate", java.util.List.class, boolean.class);
            } catch (NoSuchMethodException unavailable) {
                Log.d(ControlCentreModule.TAG, "Compact tile material refresh is unavailable", unavailable);
            }
            tileViewSize = size;
            this.drawableUpdate = drawableUpdate;
        }

        private static Method resolveMaterialBuilder(Class<?> builder) throws NoSuchMethodException {
            try {
                return builder.getMethod("build", View.class, boolean.class, Integer.class);
            } catch (NoSuchMethodException unavailable) {
                return builder.getMethod("build", View.class, boolean.class);
            }
        }

        View createTemplate(Context context, TileLayout.Span span) throws ReflectiveOperationException {
            boolean compact = span.equals(TileLayout.Span.SMALL);
            Constructor<?> layout = compact ? compactView : span.rows() == 1 ? wideView : largeView;
            Object stockSize = spanSize.invoke(spans, compact ? 1 : 2, span.rows());
            Object icon = iconView.getParameterCount() == 2 ? iconView.newInstance(context, stockSize)
                    : iconView.newInstance(context, stockSize, !compact);
            View view = (View) layout.newInstance(context, icon, null);
            if (!compact) {
                Field labels = span.rows() == 2 ? largeLabels : wideLabels;
                ((View) labels.get(view)).setAlpha(0f);
            }
            return view;
        }

        View resizeContent(View view) {
            try {
                Object icon = tileIcon.invoke(view);
                Method image = ringer != null && ringer.tile().getDeclaringClass().isInstance(view)
                        ? ringer.image() : iconImage;
                return (View) image.invoke(icon);
            } catch (ReflectiveOperationException | IllegalArgumentException error) {
                Log.w(ControlCentreModule.TAG, "Unable to find the native tile icon", error);
                return null;
            }
        }

        View dialogAnchor(View renderer) {
            try {
                if (!clickExpandable.getDeclaringClass().isInstance(renderer)) return renderer;
                Object expandable = clickExpandable.invoke(renderer);
                return expandable == null ? renderer : (View) expandableView.invoke(expandable);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return renderer;
            }
        }
    }

    private record RingerViews(Constructor<?> icon, Constructor<?> tile, Method image, Method positionIndicator) {
        View create(Context context) throws ReflectiveOperationException {
            Object iconView = icon.newInstance(context);
            View view = (View) tile.newInstance(context, iconView, null);
            View segments = (View) image.invoke(iconView);
            // ColorOS normally lays out this selector once at its final width.
            segments.addOnLayoutChangeListener((child, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                if (r - l == oldR - oldL) return;
                try {
                    positionIndicator.invoke(child);
                } catch (ReflectiveOperationException error) {
                    Log.w(ControlCentreModule.TAG, "Unable to position the ringer selector", error);
                }
            });
            return view;
        }
    }

    private final Api api;
    private final String id;
    private final Context context;
    private final Object tile;
    private final boolean threeStageRinger;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Consumer<State> observer;
    private Object callback;
    private int generation;
    private record SquareMaterial(
            Method transitionDrawable, Method pathProvider, Method setPathProvider, Method invalidatePath,
            Method mediaRadius, Method mediaValue, Object mediaOutline, Object mediaBackground,
            Object mediaTheme, Method buildMaterial, Method backgroundView, Method backgroundLayer,
            Method themeLayer) {
        Drawable material(Object builder, View host, boolean background) throws ReflectiveOperationException {
            return (Drawable) (buildMaterial.getParameterCount() == 3
                    ? buildMaterial.invoke(builder, host, background, null)
                    : buildMaterial.invoke(builder, host, background));
        }

        static SquareMaterial resolve(ClassLoader loader, Class<?> base) {
            try {
                Method transitionDrawable = base.getMethod("getTransitionDrawable");
                Class<?> outline = loader.loadClass("com.oplusos.systemui.common.outline.CornerOutlineProvider");
                Class<?> background = transitionDrawable.getReturnType();
                Method pathProvider = background.getMethod("getPathProvider");
                Method setPathProvider = background.getMethod("setPathProvider", outline);
                Method invalidatePath = background.getMethod("invalidatePath");
                Method mediaRadius = outline.getMethod("getCornerRadius", Drawable.class);
                Class<?> pool = loader.loadClass("com.oplus.systemui.qs.base.res.SepQSResPool");
                Object resources = pool.getField("INSTANCE").get(null);
                Method outlineFlow = pool.getMethod("getMediaPanelOutline");
                Method mediaValue = outlineFlow.getReturnType().getMethod("getValue");
                Object mediaOutline = outlineFlow.invoke(resources);
                Object mediaBackground = pool.getMethod("getMediaPanelDrawable").invoke(resources);
                Object mediaTheme = pool.getMethod("getMediaPanelThemeDrawable").invoke(resources);
                Class<?> builder = loader.loadClass("com.oplus.systemui.qs.base.res.model.QSDrawableBuilder");
                Method buildMaterial = Api.resolveMaterialBuilder(builder);
                Method backgroundView = base.getMethod("getBg");
                Method backgroundLayer = base.getMethod("getBgDrawable");
                Method themeLayer = base.getMethod("getThemeDrawable");
                return new SquareMaterial(transitionDrawable, pathProvider, setPathProvider, invalidatePath,
                        mediaRadius, mediaValue, mediaOutline, mediaBackground, mediaTheme, buildMaterial,
                        backgroundView, backgroundLayer, themeLayer);
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.d(ControlCentreModule.TAG, "Using the stock square tile material", unavailable);
                return null;
            }
        }
    }

    private record MediaMaterial(Object base, Object theme, Drawable baseLayer, Drawable themeLayer) {}
    private final Map<View, MediaMaterial> squareMaterials = new IdentityHashMap<>();

    static final class NativeOutline {
        private record Override(Object stock, Object custom, float radius) {}

        private final Method transition, backgroundView, getPath, setPath, invalidatePath, radius, weight;
        private final Method mediaCornerParams;
        private final Object mediaOutlineFlow;
        private final Method outlineValue;
        private final Constructor<?> rounded;
        private final Map<Drawable, Override> overrides = new WeakHashMap<>();
        private final Map<Drawable, Object> synchronizedPaths = new WeakHashMap<>();

        private NativeOutline(ClassLoader loader, Class<?> base) throws ReflectiveOperationException {
            transition = base.getMethod("getTransitionDrawable");
            backgroundView = base.getMethod("getBg");
            Class<?> outline = loader.loadClass("com.oplusos.systemui.common.outline.CornerOutlineProvider");
            Class<?> pathDrawable = loader.loadClass("com.oplusos.systemui.common.outline.PathCornerDrawable");
            getPath = pathDrawable.getMethod("getPathProvider");
            setPath = pathDrawable.getMethod("setPathProvider", outline);
            invalidatePath = pathDrawable.getMethod("invalidatePath");
            radius = outline.getMethod("getCornerRadius", Drawable.class);
            weight = outline.getMethod("getCornerWeight", Drawable.class);
            rounded = loader.loadClass("com.oplusos.systemui.common.outline.RoundRectOutlineProvider")
                    .getConstructor(float.class, Float.class);
            Method cornerParams = null;
            try {
                cornerParams = loader.loadClass("com.oplus.systemui.qs.media.multilight.OplusQsMediaBackgroundDrawable")
                        .getMethod("setCornerParams", float.class, Float.class);
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                // Some releases update the artwork light from the path provider itself.
            }
            mediaCornerParams = cornerParams;
            Object mediaOutline = null;
            Method value = null;
            try {
                Class<?> pool = loader.loadClass("com.oplus.systemui.qs.base.res.SepQSResPool");
                Method getter = pool.getMethod("getMediaPanelOutline");
                mediaOutline = getter.invoke(pool.getField("INSTANCE").get(null));
                value = getter.getReturnType().getMethod("getValue");
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                // A fixed-radius provider is available even without the media resource pool.
            }
            mediaOutlineFlow = mediaOutline;
            outlineValue = value;
        }

        static NativeOutline resolve(ClassLoader loader, Class<?> base) {
            try {
                return new NativeOutline(loader, base);
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.d(ControlCentreModule.TAG, "Native tile radius is unavailable", unavailable);
                return null;
            }
        }

        float apply(Object drawable, float requested, float fallback) throws ReflectiveOperationException {
            return apply(drawable, requested, fallback, false);
        }

        float apply(Object drawable, float requested, float fallback, boolean square)
                throws ReflectiveOperationException {
            if (!(drawable instanceof Drawable target)) return fallback;
            Object current = persistentPath(target);
            Override saved = overrides.get(target);
            Object stock = saved != null && saved.custom() == current ? saved.stock() : current;
            if (requested < 0 && square) {
                float half = Math.min(target.getBounds().width(), target.getBounds().height()) / 2f;
                float nativeRadius = stock == null ? 0 : (float) radius.invoke(stock, target);
                if (half > 0 && (nativeRadius <= 0 || nativeRadius >= half - .5f)) {
                    Object media = outlineValue == null ? null : outlineValue.invoke(mediaOutlineFlow);
                    float mediaRadius = media == null ? 0 : (float) radius.invoke(media, target);
                    requested = mediaRadius > 0 && mediaRadius < half - .5f ? mediaRadius : fallback;

                }
            }
            if (requested < 0) {
                overrides.remove(target);
                if (stock != current) set(target, stock);
                else if (stock != null && synchronizedPaths.get(target) != stock) synchronize(target, stock);
                return stock == null ? fallback : (float) radius.invoke(stock, target);
            }
            if (saved != null && saved.custom() == current && Math.abs(saved.radius() - requested) < .1f) {
                return requested;
            }
            Float smoothness = stock == null ? null : (Float) weight.invoke(stock, target);
            // A stock capsule's weight (1) draws a capsule whatever the radius is, so a smaller corner never keeps it.
            if (smoothness == null || smoothness <= 1f && requested
                    < Math.min(target.getBounds().width(), target.getBounds().height()) / 2f - .5f) smoothness = 3f;
            Object custom = rounded.newInstance(requested, smoothness);
            set(target, custom);
            // The stock setter can keep an equal provider it already had: remember the one that is really there.
            overrides.put(target, new Override(stock, persistentPath(target), requested));
            return requested;
        }

        /** Per drawable class: the field with its path delegate and that delegate's lasting path; empty if it has none. */
        private final Map<Class<?>, Field[]> lastingPaths = new WeakHashMap<>();

        /** The drawable's lasting path. getPathProvider() can be the temporary one of a press or deform animation. */
        private Object persistentPath(Drawable target) throws ReflectiveOperationException {
            Field[] fields = lastingPaths.get(target.getClass());
            if (fields == null) {
                fields = new Field[0];
                try {
                    Field delegate = inherited(target.getClass(), "delegate");
                    Object value = delegate.get(target);
                    if (value != null) fields = new Field[]{delegate, inherited(value.getClass(), "pathProvider")};
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    Log.d(ControlCentreModule.TAG, "No separate lasting tile path", unavailable);
                }
                lastingPaths.put(target.getClass(), fields);
            }
            if (fields.length == 2) {
                Object value = fields[0].get(target);
                if (fields[1].getDeclaringClass().isInstance(value)) return fields[1].get(value);
            }
            return getPath.invoke(target);
        }

        private static Field inherited(Class<?> type, String name) throws NoSuchFieldException {
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                try {
                    return ControlCentreModule.field(current, name);
                } catch (NoSuchFieldException notHere) {
                    // Declared further up.
                }
            }
            throw new NoSuchFieldException(type.getName() + "." + name);
        }

        /** The plate behind a tile icon; a negative radius puts the stock circle back. */
        void shapePlate(Drawable plate, float requested, float half) throws ReflectiveOperationException {
            apply(plate, requested, half, false);
        }

        /** Whether the stock tile has put its own outline back over ours (or never got ours). */
        boolean lost(Drawable target) throws ReflectiveOperationException {
            Object lasting = persistentPath(target);
            if (getPath.invoke(target) != lasting) return false; // mid-animation: checked again when it ends
            Override saved = overrides.get(target);
            return saved == null || saved.custom() != lasting;
        }

        private record Clip(ViewOutlineProvider stock, ViewOutlineProvider custom, Drawable drawable, Object path) {}
        private final Map<View, Clip> clips = new WeakHashMap<>();

        /** A stock view that also clips itself to its own outline has to clip to the drawable's corner instead. */
        void clipTo(View view, Object drawable, boolean custom) throws ReflectiveOperationException {
            if (view == null) return;
            Clip previous = clips.get(view);
            boolean owned = previous != null && view.getOutlineProvider() == previous.custom();
            if (!custom || !(drawable instanceof Drawable shape)) {
                clips.remove(view);
                if (owned) view.setOutlineProvider(previous.stock());
                return;
            }
            if (!view.getClipToOutline()) return;
            Object path = persistentPath(shape);
            if (owned && previous.drawable() == shape && previous.path() == path) return;
            ViewOutlineProvider stock = owned ? previous.stock() : view.getOutlineProvider();
            ViewOutlineProvider provider = new ViewOutlineProvider() {
                @java.lang.Override public void getOutline(View target, Outline outline) {
                    try {
                        if (getPath.invoke(shape) instanceof ViewOutlineProvider current) {
                            current.getOutline(target, outline);
                            return;
                        }
                    } catch (ReflectiveOperationException | RuntimeException unavailable) {
                        // Without its path the view keeps its stock outline.
                    }
                    if (stock != null) stock.getOutline(target, outline);
                }
            };
            view.setOutlineProvider(provider);
            clips.put(view, new Clip(stock, provider, shape, path));
        }

        boolean handles(Drawable drawable) { return setPath.getDeclaringClass().isInstance(drawable); }

        private void set(Drawable target, Object provider) throws ReflectiveOperationException {
            setPath.invoke(target, provider);
            synchronize(target, provider);
        }

        private void synchronize(Drawable target, Object provider) throws ReflectiveOperationException {
            invalidatePath.invoke(target);
            if (provider != null && mediaCornerParams != null
                    && mediaCornerParams.getDeclaringClass().isInstance(target)) {
                mediaCornerParams.invoke(target, radius.invoke(provider, target), weight.invoke(provider, target));
            }
            synchronizedPaths.put(target, provider);
            target.invalidateSelf();
        }
    }

    NativeTile(Api api, String id, Context context, Object tile) {
        this.api = api;
        this.id = id;
        this.context = context;
        this.tile = tile;
        VibratorManager vibration = RINGER_MODE.equals(id) && api.ringer != null
                ? context.getSystemService(VibratorManager.class) : null;
        threeStageRinger = vibration != null && vibration.getDefaultVibrator().hasVibrator();
    }

    boolean wraps(Object candidate) { return tile == candidate; }
    @Override public String id() { return id; }
    @Override public TileLayout.Span allowedSize(TileLayout.Span span) {
        if (span.equals(TileLayout.Span.FULL_WIDE)) return span;
        return span.equals(TileLayout.Span.TALL) ? TileLayout.Span.SMALL
                : TileSource.super.allowedSize(span);
    }
    /** The stock sizes plus the full-width 4x1 strip. */
    @Override public List<TileLayout.Span> resizeSizes() { return TileLayout.SIZES.subList(0, 5); }
    @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
    @Override public View resizeContent(View view) { return api.resizeContent(view); }

    View dialogAnchor(View view) { return api.dialogAnchor(view); }

    boolean isThreeStageRinger() { return threeStageRinger; }

    private volatile View slidingAnchor;
    private int lastRingerMode = -1;

    private int ringerMode() {
        AudioManager audio = context.getSystemService(AudioManager.class);
        return audio == null ? -1 : audio.getRingerMode();
    }

    /** The user started sliding the ringer selector: tick each time the selected option changes. */
    void beginSliding(View anchor) {
        if (!threeStageRinger || anchor == null) return;
        lastRingerMode = ringerMode();
        slidingAnchor = anchor;
    }

    /** The mode can still change right after the finger lifts, so the tick stays armed a moment longer. */
    void endSliding(View anchor) {
        if (anchor == null) return;
        main.postDelayed(() -> {
            if (slidingAnchor == anchor) slidingAnchor = null;
        }, 400);
    }

    private void tickIfRingerModeChanged() {
        View anchor = slidingAnchor;
        if (anchor == null || !threeStageRinger) return;
        int mode = ringerMode();
        if (mode == lastRingerMode) return;
        lastRingerMode = mode;
        anchor.post(() -> StockHaptics.perform(anchor, Build.VERSION.SDK_INT >= 34
                ? HapticFeedbackConstants.SEGMENT_TICK : HapticFeedbackConstants.CLOCK_TICK));
    }

    boolean isThreeStageView(View view) {
        return threeStageRinger && api.ringer.tile().getDeclaringClass().isInstance(view);
    }

    /** Takes SystemUI's rebuilt tile material (control centre theme change) into a grid tile view. */
    void refreshMaterial(View renderer) {
        if (renderer == null || api.drawableUpdate == null
                || !api.drawableUpdate.getDeclaringClass().isInstance(renderer)) return;
        try {
            api.drawableUpdate.invoke(renderer, java.util.List.of(api.tileViewSize.invoke(renderer)), false);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.d(ControlCentreModule.TAG, "Unable to refresh compact tile material", unavailable);
        }
    }

    /** One line of the stock 2x1 text: its size, line height and font. */
    record CaptionStyle(float size, int lineHeight, android.graphics.Typeface font) {}

    /** The stock 2x1 name and status text; {@code left} is where they start in the renderer. */
    record WideCaptions(int left, CaptionStyle name, CaptionStyle status) {}

    /** Text layout of a stock 2x1 (or 4x1) tile view, or null before its layout and on other views. */
    WideCaptions wideCaptions(View renderer) {
        if (!(renderer instanceof android.view.ViewGroup root)
                || !api.wideLabels.getDeclaringClass().isInstance(renderer) || renderer.getWidth() == 0) return null;
        try {
            List<android.widget.TextView> lines = new ArrayList<>();
            collectSwitchers((View) api.wideLabels.get(renderer), lines);
            if (lines.size() < 2 || lines.get(0).getWidth() == 0) return null;
            android.widget.TextView name = lines.get(0);
            Rect bounds = new Rect();
            root.offsetDescendantRectToMyCoords(name, bounds);
            return new WideCaptions(bounds.left + name.getTotalPaddingLeft(), style(name), style(lines.get(1)));
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to read the stock 2x1 text layout", error);
            return null;
        }
    }

    private static void collectSwitchers(View view, List<android.widget.TextView> out) {
        if (view instanceof android.widget.TextSwitcher switcher) {
            if (switcher.getCurrentView() instanceof android.widget.TextView text) out.add(text);
        } else if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collectSwitchers(group.getChildAt(i), out);
        }
    }

    private static CaptionStyle style(android.widget.TextView text) {
        return new CaptionStyle(text.getTextSize(), text.getLineHeight(), text.getPaint().getTypeface());
    }

    View resizeBadge(View renderer) {
        try {
            return (View) api.tileIcon.invoke(renderer);
        } catch (ReflectiveOperationException | IllegalArgumentException error) {
            return null;
        }
    }

    float cornerRadius(View renderer, float requested, float fallback, boolean square) {
        if (api.outline == null) return requested < 0 ? fallback : requested;
        try {
            Drawable shape = (Drawable) api.outline.transition.invoke(renderer);
            View background = (View) api.outline.backgroundView.invoke(renderer);
            if (background.getWidth() > 0 && background.getHeight() > 0) {
                // A renderer moved between parents keeps the bounds of its previous size (a folder surface
                // handed back from the open card), which would clip the outline to square corners.
                Rect bounds = shape.getBounds();
                if (bounds.isEmpty() || bounds.width() != background.getWidth()
                        || bounds.height() != background.getHeight()) {
                    shape.setBounds(0, 0, background.getWidth(), background.getHeight());
                }
                if (square) fallback = updateSquareMaterial(renderer, fallback);
            }
            return api.outline.apply(shape, requested, fallback, square);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return requested < 0 ? fallback : requested;
        }
    }

    /** Folder tiles show the stock material stroke only while ColorOS has it switched on. */
    /** The stock tile rebuilds its outline on its own updates, after our layout: true when ours has to go back on. */
    boolean cornerLost(View renderer) {
        if (renderer == null || api.outline == null || renderer.getWidth() <= 0) return false;
        try {
            return api.outline.lost((Drawable) api.outline.transition.invoke(renderer));
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    private final TileIconCorners iconCorners = new TileIconCorners();

    /** The round plate behind the icon of a wide or large tile, in the tile's shape; negative is the stock circle. */
    void iconCorner(View renderer, float fraction) {
        if (renderer == null || api.outline == null || isThreeStageView(renderer)) return;
        try {
            if (api.tileIcon.invoke(renderer) instanceof View icon) {
                iconCorners.apply(icon, resizeContent(renderer), api.outline, fraction);
            }
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.d(ControlCentreModule.TAG, "Tile icon plate unavailable", unavailable);
        }
    }

    void applyFolderStroke(View renderer, boolean enabled) {
        if (renderer == null || api.outline == null || api.folderStroke == null) return;
        try {
            api.folderStroke.apply((Drawable) api.outline.transition.invoke(renderer), enabled);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.d(ControlCentreModule.TAG, "Folder tile material unavailable", unavailable);
        }
    }

    View createSquareSurface() {
        if (api.squareMaterial == null || api.outline == null) return null;
        try {
            View surface = api.createTemplate(context, TileLayout.Span.LARGE);
            Object icon = api.tileIcon.invoke(surface);
            if (icon instanceof View view) view.setVisibility(View.INVISIBLE);
            surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            return surface;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.d(ControlCentreModule.TAG, "Stock folder surface unavailable", unavailable);
            return null;
        }
    }

    void releaseSquareSurface(View surface) { squareMaterials.remove(surface); }

    private float updateSquareMaterial(View renderer, float fallbackRadius) {
        SquareMaterial style = api.squareMaterial;
        if (style == null) return fallbackRadius;
        try {
            Object outline = style.mediaValue.invoke(style.mediaOutline);
            Object base = style.mediaValue.invoke(style.mediaBackground);
            Object theme = style.mediaValue.invoke(style.mediaTheme);
            Drawable drawable = (Drawable) style.transitionDrawable.invoke(renderer);
            DrawableWrapper bg = (DrawableWrapper) style.backgroundLayer.invoke(renderer);
            DrawableWrapper fg = (DrawableWrapper) style.themeLayer.invoke(renderer);
            MediaMaterial material = squareMaterials.get(renderer);
            if (material == null || material.base() != base || material.theme() != theme
                    || bg.getDrawable() != material.baseLayer() || fg.getDrawable() != material.themeLayer()) {
                View host = (View) style.backgroundView.invoke(renderer);
                Drawable nextBase = style.material(base, host, true);
                Drawable nextTheme = style.material(theme, host, false);
                if (nextBase != null) {
                    bg.setDrawable(nextBase);
                    fg.setDrawable(nextTheme);
                    squareMaterials.put(renderer, new MediaMaterial(base, theme, nextBase, nextTheme));
                }
            }
            if (style.pathProvider.invoke(drawable) != outline) {
                style.setPathProvider.invoke(drawable, outline);
                style.invalidatePath.invoke(drawable);
                renderer.invalidate();
            }
            return (float) style.mediaRadius.invoke(outline, drawable);
        } catch (ReflectiveOperationException error) {
            Log.w(ControlCentreModule.TAG, "Unable to update the square tile material", error);
            return fallbackRadius;
        }
    }

    @Override public View createView(TileLayout.Span span) {
        try {
            View view;
            if (threeStageRinger && (span.equals(TileLayout.Span.WIDE) || span.equals(TileLayout.Span.FULL_WIDE))) {
                view = api.ringer.create(context);
            } else {
                view = api.createTemplate(context, span);
            }
            api.init.invoke(view, tile);
            Object state = api.getState.invoke(tile);
            if (state != null) api.setStateImmediately.invoke(view, state);
            return view;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to create the stock tile view", error);
            return null;
        }
    }

    @Override public void updateView(View view) {
        try {
            Object state = api.getState.invoke(tile);
            if (state != null) api.onStateChanged.invoke(view, state);
        } catch (ReflectiveOperationException error) {
            Log.w(ControlCentreModule.TAG, "Unable to update the stock tile view", error);
        }
    }

    @Override public void releaseView(View view) {
        squareMaterials.remove(view);
        try {
            api.onRecycle.invoke(view);
        } catch (ReflectiveOperationException error) {
            Log.w(ControlCentreModule.TAG, "Unable to release the stock tile view", error);
        }
    }

    @Override public void start(Consumer<State> consumer) {
        observer = consumer;
        int token = ++generation;
        callback = Proxy.newProxyInstance(api.callback.getClassLoader(), new Class<?>[]{api.callback},
                (proxy, method, args) -> switch (method.getName()) {
                    case "onStateChanged" -> {
                        main.post(() -> update(token));
                        yield null;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "ControlCentre tile state listener";
                    default -> null;
                });
        try {
            api.addCallback.invoke(tile, callback);
            api.listening.invoke(tile, this, true);
            update(token);
        } catch (ReflectiveOperationException | RuntimeException error) {
            stop();
            Log.w(ControlCentreModule.TAG, "Unable to observe tile state", error);
        }
    }

    @Override public void stop() {
        ++generation;
        observer = null;
        if (callback == null) return;
        try {
            api.removeCallback.invoke(tile, callback);
        } catch (ReflectiveOperationException error) {
            Log.w(ControlCentreModule.TAG, "Unable to remove tile callback", error);
        } finally {
            callback = null;
            try {
                api.listening.invoke(tile, this, false);
            } catch (ReflectiveOperationException error) {
                Log.w(ControlCentreModule.TAG, "Unable to stop tile listening", error);
            }
        }
    }

    private void update(int token) {
        if (token != generation || observer == null) return;
        try {
            Object state = api.getState.invoke(tile);
            if (state == null) return;
            CharSequence label = readLabel(state);
            tickIfRingerModeChanged();
            int value = api.state.getInt(state);
            boolean toggle = (api.toggleable != null && api.toggleable.getBoolean(state))
                    || api.toggleState.isInstance(state);
            boolean active = value == 2 || value == 101;
            CharSequence status = (CharSequence) api.secondary.get(state);
            // Like the stock panel: an off toggle shows no caption. labelDesc and stateDescription are
            // accessibility strings, so they are only a fallback while the tile is on or not a toggle.
            if (TextUtils.isEmpty(status) && (active || !toggle)) {
                status = (CharSequence) api.vendorDescription.get(state);
                if (TextUtils.isEmpty(status)) status = (CharSequence) api.stateDescription.get(state);
            }
            if (TextUtils.isEmpty(status)) {
                if (value == 0) status = unavailableText(context);
                else if (active && toggle) status = onText(context);
                // An off toggle stays empty.
            }
            // Some system tiles hand over a bare on/off word (often English, or "켬" while the tile is
            // off). Replace it by the tile's real state: "On" in the device language, or nothing.
            if (!TextUtils.isEmpty(status) && value != 0) {
                String word = status.toString().trim().toLowerCase(java.util.Locale.ROOT);
                if (PLAIN_ON_OFF.contains(word)) status = active ? onText(context) : "";
            }
            // Stock behaviour for every on/off tile: nothing while it is off, whatever text the system
            // supplied. (Unavailable tiles, state 0, and non-toggle tiles keep their own text.)
            if (toggle && value != 0 && !active) status = "";
            Log.d(ControlCentreModule.TAG, "Tile status: label=" + label + " state=" + value
                    + " toggle=" + toggle + " secondary=" + api.secondary.get(state)
                    + " labelDesc=" + api.vendorDescription.get(state)
                    + " stateDescription=" + api.stateDescription.get(state) + " shown=" + status);
            Object icon = api.icon.get(state);
            Supplier<?> supplier = (Supplier<?>) api.iconSupplier.get(state);
            if (supplier != null) {
                Object dynamic = supplier.get();
                if (dynamic != null) icon = dynamic;
            }
            Drawable drawable = icon == null ? null : (Drawable) api.iconDrawable.invoke(icon, context);
            if (drawable != null) {
                Drawable.ConstantState original = drawable.getConstantState();
                if (original != null) drawable = original.newDrawable(context.getResources());
                drawable = drawable.mutate();
            }
            observer.accept(new State(label, status, drawable, "•", api.tint.getInt(state), value,
                    api.dualTarget.getBoolean(state) || api.handlesSecondaryClick.getBoolean(state),
                    api.handlesLongClick.getBoolean(state)));
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to read tile state", error);
        }
    }

    /** The tile's current stock icon, for the rail panel's add sheet; null when it cannot be read. */
    Drawable currentIcon() {
        try {
            Object state = api.getState.invoke(tile);
            Object icon = state == null ? null : api.icon.get(state);
            Supplier<?> supplier = state == null ? null : (Supplier<?>) api.iconSupplier.get(state);
            if (supplier != null) {
                Object dynamic = supplier.get();
                if (dynamic != null) icon = dynamic;
            }
            Drawable drawable = icon == null ? null : (Drawable) api.iconDrawable.invoke(icon, context);
            if (drawable == null) return null;
            Drawable.ConstantState original = drawable.getConstantState();
            if (original != null) drawable = original.newDrawable(context.getResources());
            return drawable.mutate();
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }

    CharSequence currentLabel() {
        try {
            return readLabel(api.getState.invoke(tile));
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }

    /** The tile's fixed name (the one the stock tile catalog shows), not its changing state label. */
    java.util.List<CharSequence> catalogLabels() {
        java.util.List<CharSequence> labels = new java.util.ArrayList<>();
        try {
            CharSequence fixed = (CharSequence) api.getLabel.invoke(tile);
            if (!TextUtils.isEmpty(fixed)) labels.add(fixed);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            // Only the state label below.
        }
        CharSequence current = currentLabel();
        if (!TextUtils.isEmpty(current)) labels.add(current);
        return labels;
    }

    /** A source of its own over the same stock tile (its own callback and listening owner). */
    NativeTile copy(Context context) {
        try {
            return new NativeTile(api, id, context, tile);
        } catch (RuntimeException | LinkageError error) {
            Log.w(ControlCentreModule.TAG, "Unable to copy tile " + id + " for a rail panel", error);
            return null;
        }
    }

    /** The stock tile object this source wraps, so a rail panel can show the same tile on its own. */
    Object stockTile() { return tile; }

    private CharSequence readLabel(Object state) throws ReflectiveOperationException {
        if (state != null) {
            CharSequence label = (CharSequence) api.importantLabel.get(state);
            if (TextUtils.isEmpty(label)) label = (CharSequence) api.label.get(state);
            if (!TextUtils.isEmpty(label)) return label;
        }
        return (CharSequence) api.getLabel.invoke(tile);
    }

    @Override public void click(View view) { invoke(api.click, view); }
    @Override public void longClick(View view) { invoke(api.longClick, view); }
    @Override public void secondaryClick(View view) { invoke(api.secondaryClick, view); }

    private void invoke(Method action, View view) {
        try {
            Object anchor = api.clickExpandable.getDeclaringClass().isInstance(view)
                    ? api.clickExpandable.invoke(view) : null;
            action.invoke(tile, anchor != null ? anchor : api.fromView.invoke(api.expandableFactory, view));
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "System tile action failed", error);
        }
    }

    /** Bare on/off captions the system may supply; they are replaced by the tile's real state. */
    private static final java.util.Set<String> PLAIN_ON_OFF = java.util.Set.of(
            "on", "off", "켬", "끔", "켜짐", "꺼짐", "вкл.", "вкл", "выкл.", "выкл",
            "开", "关", "开启", "关闭", "オン", "オフ");

    private static String language(Context context) {
        return context.getResources().getConfiguration().getLocales().get(0).getLanguage();
    }

    /** "On" caption for an active toggle: a built-in table first, then the system's own string. */
    private static String onText(Context context) {
        switch (language(context)) {
            case "ko": return "켬";
            case "ru": return "Вкл.";
            case "en": return "On";
            default: break;
        }
        android.content.res.Resources resources = context.getResources();
        String[][] candidates = {
                {"android", "switch_bar_on"},
                {context.getPackageName(), "switch_bar_on"},
                {"android", "capital_on"},
        };
        for (String[] candidate : candidates) {
            int id = resources.getIdentifier(candidate[1], "string", candidate[0]);
            if (id == 0) continue;
            try {
                String text = resources.getString(id);
                if (!TextUtils.isEmpty(text)) return text;
            } catch (android.content.res.Resources.NotFoundException missing) {
                // Try the next candidate.
            }
        }
        return "On";
    }

    private static String unavailableText(Context context) {
        switch (language(context)) {
            case "ko": return "사용할 수 없음";
            case "ru": return "Недоступно";
            default: return "Unavailable";
        }
    }

    static String localized(Context context, String english, String russian) {
        return context.getResources().getConfiguration().getLocales().get(0).getLanguage().equals("ru")
                ? russian : english;
    }
}
