package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.os.Handler;
import android.os.Looper;
import android.os.VibratorManager;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class NativeTile implements TileSource {
    private static final String RINGER_MODE = "ringermode";
    /** Bare on/off captions the system may supply; they are replaced by the tile's real state. */
    private static final java.util.Set<String> PLAIN_ON_OFF = java.util.Set.of(
            "on", "off", "켬", "끔", "켜짐", "꺼짐", "вкл.", "вкл", "выкл.", "выкл",
            "开", "关", "开启", "关闭", "オン", "オフ");

    static final class Api {
        final Class<?> callback, toggleState;
        final Method addCallback, removeCallback, getState, getLabel, listening;
        final Method click, longClick, secondaryClick, fromView, iconDrawable;
        final Constructor<?> iconView, compactView, wideView, largeView;
        private final RingerViews ringer;
        final Method spanSize, init, setStateImmediately, onStateChanged, onRecycle;
        final Method tileIcon, iconImage;
        final SquareMaterial squareMaterial;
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
            squareMaterial = SquareMaterial.resolve(loader, base);
            init = base.getMethod("init", tile);
            setStateImmediately = base.getMethod("setStateImmediately", tileState);
            onStateChanged = base.getMethod("onStateChanged", tileState);
            onRecycle = base.getMethod("onRecycle");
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
    record SquareMaterial(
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

    /** 순정 패널(미디어 카드) 재질: 배경화면 색에 맞춰 바뀌는 바탕 + 테마 층. */
    record PanelMaterial(Object base, Object theme, Drawable baseLayer, Drawable themeLayer) {}

    /** 순정 미디어 타일이 쓰는 모서리 모양(외곽선). 없으면 null. */
    android.view.ViewOutlineProvider panelOutline() {
        SquareMaterial style = api.squareMaterial;
        if (style == null) return null;
        try {
            Object outline = style.mediaValue.invoke(style.mediaOutline);
            return outline instanceof android.view.ViewOutlineProvider provider ? provider : null;
        } catch (ReflectiveOperationException | RuntimeException error) {
            return null;
        }
    }

    /** 아무 뷰(폴더·펼친 카드)에 순정 패널 재질을 만든다. 테마가 그대로면 이전 것을 그대로 쓴다. */
    PanelMaterial panelMaterial(View host, PanelMaterial previous) {
        SquareMaterial style = api.squareMaterial;
        if (style == null) return null;
        try {
            Object base = style.mediaValue.invoke(style.mediaBackground);
            Object theme = style.mediaValue.invoke(style.mediaTheme);
            if (previous != null && previous.base() == base && previous.theme() == theme) return previous;
            Drawable baseLayer = style.material(base, host, true);
            if (baseLayer == null) return null;
            Drawable themeLayer = style.material(theme, host, false);
            baseLayer.setCallback(host);
            if (themeLayer != null) themeLayer.setCallback(host);
            return new PanelMaterial(base, theme, baseLayer, themeLayer);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to build the panel material", error);
            return null;
        }
    }
    private final Map<View, MediaMaterial> squareMaterials = new IdentityHashMap<>();
    private int generation;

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
        return span.equals(TileLayout.Span.TALL) ? TileLayout.Span.SMALL
                : TileSource.super.allowedSize(span);
    }
    @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
    @Override public View resizeContent(View view) { return api.resizeContent(view); }

    boolean isThreeStageRinger() { return threeStageRinger; }

    boolean isThreeStageView(View view) {
        return threeStageRinger && api.ringer.tile().getDeclaringClass().isInstance(view);
    }

    View resizeBadge(View renderer) {
        try {
            return (View) api.tileIcon.invoke(renderer);
        } catch (ReflectiveOperationException | IllegalArgumentException error) {
            return null;
        }
    }

    float updateSquareMaterial(View renderer, float fallbackRadius) {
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
            if (threeStageRinger && span.equals(TileLayout.Span.WIDE)) {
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
            CharSequence label = (CharSequence) api.importantLabel.get(state);
            if (TextUtils.isEmpty(label)) label = (CharSequence) api.label.get(state);
            if (TextUtils.isEmpty(label)) label = (CharSequence) api.getLabel.invoke(tile);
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

    @Override public void click(View view) { invoke(api.click, view); }
    @Override public void longClick(View view) { invoke(api.longClick, view); }
    @Override public void secondaryClick(View view) { invoke(api.secondaryClick, view); }

    private void invoke(Method action, View view) {
        try {
            action.invoke(tile, api.fromView.invoke(api.expandableFactory, view));
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "System tile action failed", error);
        }
    }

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
