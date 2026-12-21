package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.util.Log;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.ViewOutlineProvider;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import io.github.libxposed.api.XposedInterface.HookHandle;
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
    private static final int MOUNT_RETRY_FRAMES = 90;
    private static final Set<Object> MOUNTED_HOLDERS = Collections.newSetFromMap(new WeakHashMap<>());
    /**
     * The size each stock plug-in last got through setNewSize(). One plug-in (My Devices) can have a card on the
     * main panel and on an extra rail panel: the size is the plug-in's own, so the card set last decides it for
     * both, and the other card is drawn in the wrong width (a 2x1 card with a 4x1 layout cut off square).
     */
    private static final java.util.Map<Object, TileLayout.Span> PLUGIN_SIZES = new WeakHashMap<>();
    /**
     * The stock plug-in keeps ONE live panel: every onCreateView() (EditablePluginViewHolder.attachPluginViewIfNeeded)
     * destroys the panel in the previous container and builds it in the new one, and setNewSize() only rebuilds that
     * last container (SystemUI.apk: SysUiPluginService.onCreateView / FixedSeparateModelPanel.setNewSize). So the
     * card on screen must own the live panel, or a resize lands in the other panel's card: the main 2x1 card kept a
     * stale 4x1 layout cut off square, and the extra panel's card showed small, then grew (리노, 12-09).
     */
    private static final java.util.Map<Object, Object> LIVE_HOST = new WeakHashMap<>();
    /**
     * The plug-in draws one live panel, so a card of it that is not the live one has nothing to show (empty, or a card
     * of the other size). Such a card shows the last picture taken of the live card of its size instead.
     */
    private static final java.util.Map<Object, java.util.Map<TileLayout.Span, android.graphics.Bitmap>> SNAPSHOTS =
            new WeakHashMap<>();

    /**
     * The stock My Devices entrance card (no device yet) decides its tap from its subtitle: the "add device"
     * line visible means the device type sheet, anything else the My Devices app home. The subtitle is hidden
     * by a posted width check ({@code FontSizeUtils.isTextLengthExceedLimit}) that reads the text view's width
     * before the card has been laid out when the live panel was just rebuilt in another card (a resize or a
     * move between panels): the width is then 0, the line stays hidden, and taps opened the app home page
     * instead of the type sheet. The tap now follows the panel state the card itself picks the line from.
     */
    static void installEntranceTap(ControlCentreModule module, ClassLoader loader, List<HookHandle> hooks) {
        String base = "com.oplus.deviceplugin.sdk.ui.view.separatecardview.";
        Class<?> panelState;
        java.lang.reflect.Field state;
        Method discovery;
        try {
            panelState = loader.loadClass("com.oplus.deviceplugin.sdk.entity.PanelState");
            state = null;
            for (java.lang.reflect.Field candidate : loader.loadClass("com.oplus.deviceplugin.sdk.ui.panel.m")
                    .getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(candidate.getModifiers()) && candidate.getType() == panelState) {
                    state = candidate;
                    break;
                }
            }
            discovery = loader.loadClass(base + "d").getDeclaredMethod("e");
            if (state == null || discovery.getReturnType() != void.class) throw new NoSuchFieldException("PanelState");
            state.setAccessible(true);
            discovery.setAccessible(true);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            module.log(Log.INFO, ControlCentreModule.TAG, "My Devices: entrance tap fix unavailable (" + unavailable + ")");
            return;
        }
        Object privacy = null;
        for (Object constant : panelState.getEnumConstants()) {
            if ("PRIVACY".equals(((Enum<?>) constant).name())) privacy = constant;
        }
        Object privacyState = privacy;
        java.lang.reflect.Field panelStateField = state;
        int hooked = 0;
        for (String name : new String[]{"NoDeviceEntranceCardView", "RectangleEntranceCardView"}) {
            try {
                Class<?> card = loader.loadClass(base + name);
                Method click = card.getDeclaredMethod("a", card);
                if (!java.lang.reflect.Modifier.isStatic(click.getModifiers())) continue;
                java.lang.reflect.Field subtitle = card.getDeclaredField("x");
                subtitle.setAccessible(true);
                hooks.add(module.hook(click).intercept(chain -> {
                    Object view = chain.getArg(0);
                    try {
                        Object current = panelStateField.get(null);
                        View line = (View) subtitle.get(view);
                        if (current != null && current != privacyState && line != null
                                && line.getVisibility() != View.VISIBLE) {
                            RailPanel.trace("My Devices: " + name + " tap with its add-device line hidden (width "
                                    + line.getWidth() + " px, state " + current + "); opening the device type sheet");
                            discovery.invoke(view);
                            return null;
                        }
                    } catch (ReflectiveOperationException | RuntimeException failed) {
                        RailPanel.trace("My Devices: entrance tap fix failed, stock handling (" + failed + ")");
                    }
                    return chain.proceed();
                }));
                hooked++;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                module.log(Log.INFO, ControlCentreModule.TAG, "My Devices: no entrance tap in " + name + " (" + unavailable + ")");
            }
        }
        module.log(Log.INFO, ControlCentreModule.TAG, "My Devices: entrance tap fix on " + hooked + " card types");
    }

    /**
     * The span the stock holder hands to the plug-in when it builds the live panel in a card is its grid data size
     * (doubled for the personal area): {@code EditablePluginViewHolder.attachPluginViewIfNeeded} ->
     * {@code BaseEditableViewHolder.getCurrRealSize}. My Devices builds its 2x1 text card for a 2x1 span and the 4x1
     * icon card for anything else (SysUiPluginService / FixedSeparateModelPanel.onCreatePanel). A card of ours whose
     * grid data does not carry that size made the panel start as the 4x1 icon card in a 2x1 cell. While we move the
     * live panel into a card, that holder now reports the size the card is supposed to have.
     */
    private static final ThreadLocal<Object[]> ATTACH_SPAN = new ThreadLocal<>();

    static void installAttachSize(ControlCentreModule module, ClassLoader loader, List<HookHandle> hooks) {
        try {
            Class<?> base = loader.loadClass("com.oplus.systemui.plugins.qs.customize.view.viewholder.BaseEditableViewHolder");
            Method real = base.getDeclaredMethod("getCurrRealSize");
            Class<?> spanType = real.getReturnType();
            Class<?> cache = loader.loadClass("com.oplusos.systemui.common.model.SpanCache");
            Object instance = cache.getField("INSTANCE").get(null);
            Method make = cache.getMethod("spanSize", int.class, int.class);
            hooks.add(module.hook(real).intercept(chain -> {
                Object[] wanted = ATTACH_SPAN.get();
                if (wanted != null && wanted[0] == chain.getThisObject()) {
                    try {
                        Object forced = make.invoke(instance, wanted[1], wanted[2]);
                        if (spanType.isInstance(forced)) return forced;
                    } catch (ReflectiveOperationException | RuntimeException failed) {
                        RailPanel.trace("My Devices: cannot force the panel size (" + failed + ")");
                    }
                }
                return chain.proceed();
            }));
            module.log(Log.INFO, ControlCentreModule.TAG, "My Devices: panel size at attach hooked");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            module.log(Log.INFO, ControlCentreModule.TAG, "My Devices: panel size at attach unavailable (" + unavailable + ")");
        }
    }

    /** Set while one of our cards resizes the plug-in itself (setNewSize): that size is meant, never corrected. */
    private static boolean applyingSize;

    /**
     * The plug-in rebuilds its panel by itself too (FixedSeparateModelPanel.onCreatePanel, panel class
     * {@code com.oplus.deviceplugin.sdk.ui.panel.m}), and then with a size of its own choosing: in a 2x1 card on a rail
     * that never moved it came back as the 4x1 icon card every time the control centre was shown, and our card swapped
     * it back to the 2x1 text card 150 ms later (LSPosed log 12-21 06:33, "4x1 icon card shown in a 2x1 cell" about
     * every 2 s; 리노: "하나만 있어도 깜빡여"). onCreatePanel picks the card from its span argument (2x1 = text card,
     * anything else = icon card), so a panel built inside one of our cards is now built at that card's size.
     */
    static void installPanelSize(ControlCentreModule module, ClassLoader loader, List<HookHandle> hooks) {
        try {
            Class<?> panel = loader.loadClass("com.oplus.deviceplugin.sdk.ui.panel.m");
            Class<?> spanType = loader.loadClass("com.android.systemui.plugins.qs.SpanSizeInPlugin");
            Method create = null;
            for (Method method : panel.getDeclaredMethods()) {
                Class<?>[] types = method.getParameterTypes();
                if ("onCreatePanel".equals(method.getName()) && types.length == 3 && types[2] == spanType) create = method;
            }
            if (create == null) throw new NoSuchMethodException("onCreatePanel");
            Constructor<?> make = spanType.getConstructor(int.class, int.class);
            Method columns = spanType.getMethod("getColSpan"), rows = spanType.getMethod("getRowSpan");
            hooks.add(module.hook(create).intercept(chain -> {
                if (chain.getArg(0) instanceof ViewGroup parent) dropOldPanels(parent, panel);
                if (applyingSize || !(chain.getArg(0) instanceof View container) || chain.getArg(2) == null) {
                    return stopCardSwapAnimation(chain.getArg(0), chain.proceed());
                }
                Host host = null;
                for (Object current = container; current instanceof View view; current = view.getParent()) {
                    if (current instanceof Host found) {
                        host = found;
                        break;
                    }
                }
                if (host == null || host.requestedSize == null || host.resizePreview != null) return chain.proceed();
                try {
                    TileLayout.Span wanted = host.pluginSize(host.requestedSize);
                    int asked = (int) columns.invoke(chain.getArg(2)), askedRows = (int) rows.invoke(chain.getArg(2));
                    if (asked != wanted.columns() || askedRows != wanted.rows()) {
                        RailPanel.trace("My Devices: plug-in rebuilt its panel as " + asked + "x" + askedRows + " in a "
                                + wanted.columns() + "x" + wanted.rows() + " card; built at the card's size");
                        host.appliedSize = wanted;
                        PLUGIN_SIZES.put(host.plugin(), wanted);
                        return stopCardSwapAnimation(container, chain.proceed(new Object[]{chain.getArg(0),
                                chain.getArg(1), make.newInstance(wanted.columns(), wanted.rows())}));
                    }
                } catch (ReflectiveOperationException | RuntimeException failed) {
                    RailPanel.trace("My Devices: cannot keep the panel size (" + failed + ")");
                }
                return stopCardSwapAnimation(container, chain.proceed());
            }));
            module.log(Log.INFO, ControlCentreModule.TAG, "My Devices: plug-in panel builds follow the card size");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            module.log(Log.INFO, ControlCentreModule.TAG, "My Devices: panel build size unavailable (" + unavailable + ")");
        }
    }

    /**
     * Each rebuild (onCreateView, which the stock holder runs once but takeLivePanel runs on every rail switch) makes
     * a new panel and adds it to the card's container; the plug-in only destroys the old panel and leaves its view
     * there. The old panels piled up under the new one: 리노's log of 12-21 13:51 showed up to ten NoDeviceEntrance
     * cards stacked in one 4x1 card, each with its own blur background, and the card below showed through while the
     * new one was still empty. The stock holder clears its container the same way when it binds another plug-in.
     */
    private static void dropOldPanels(ViewGroup container, Class<?> panelType) {
        int dropped = 0;
        for (int i = container.getChildCount() - 1; i >= 0; i--) {
            View child = container.getChildAt(i);
            if (panelType.isInstance(child)) {
                container.removeViewAt(i);
                dropped++;
            }
        }
        if (dropped > 0) RailPanel.trace("My Devices: removed " + dropped + " old panel(s) before the rebuild");
    }

    /**
     * The stock My Devices panel (FixedSeparateModelPanel) shows its card in a RecyclerView that keeps the default
     * item animator, so when its data lands after a rebuild the card swap runs through DiffUtil and the old and new
     * card cross-fade for about a quarter of a second (two cards in the log at once). The stock ClassicModePanel turns
     * its item animator off; this panel now does the same. The list is looked up in the built view by its
     * setItemAnimator method: reading the panel's fields by type found nothing on the device (log 12-21 13:51).
     */
    private static Object stopCardSwapAnimation(Object container, Object built) {
        View root = built instanceof View view ? view : container instanceof View view ? view : null;
        if (root == null) return built;
        java.util.ArrayDeque<View> pending = new java.util.ArrayDeque<>();
        pending.add(root);
        while (!pending.isEmpty()) {
            View view = pending.poll();
            Method animator = itemAnimatorSetter(view.getClass());
            if (animator != null) {
                try {
                    animator.invoke(view, new Object[]{null});
                    RailPanel.trace("My Devices: card swap animation off (" + view.getClass().getName() + ")");
                } catch (ReflectiveOperationException | RuntimeException failed) {
                    RailPanel.trace("My Devices: cannot turn the card swap animation off (" + failed + ")");
                }
                return built;
            }
            if (view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) pending.add(group.getChildAt(i));
            }
        }
        RailPanel.trace("My Devices: card list not found in " + root.getClass().getName() + ", swap animation stays");
        return built;
    }

    private static Method itemAnimatorSetter(Class<?> type) {
        for (Method method : type.getMethods()) {
            if ("setItemAnimator".equals(method.getName()) && method.getParameterCount() == 1
                    && !method.getParameterTypes()[0].isPrimitive()) return method;
        }
        return null;
    }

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

    /** The width (2 or 4 columns) picked for the My Devices entry in the stock catalog, or 0. */
    static int catalogWidth(Api api, Object info) throws ReflectiveOperationException {
        if (api == null || info == null) return 0;
        int width = (int) api.columns().invoke(api.size().invoke(info));
        return width == 2 || width == 4 ? width : 0;
    }

    static NativePluginTile restoreCatalogDevice(Api api, View recycler, Object model, TileLayout.Span size)
            throws ReflectiveOperationException {
        Class<?> modelType = model.getClass();
        Object interactor = ControlCentreModule.field(modelType, "panelPluginInteractor").get(model);
        Method getFlow = interactor.getClass().getMethod("getDataFlow");
        Object flow = getFlow.invoke(interactor);
        Object value = getFlow.getReturnType().getMethod("getValue").invoke(flow);
        if (!(value instanceof Iterable<?> plugins)) {
            RailPanel.trace("My Devices: plug-in list is " + (value == null ? null : value.getClass().getName()));
            return null;
        }
        StringBuilder seen = new StringBuilder();
        for (Object plugin : plugins) {
            try {
                seen.append(api.plugin().isInstance(plugin) ? api.spec().invoke(plugin) : plugin.getClass().getSimpleName())
                        .append(' ');
            } catch (ReflectiveOperationException | RuntimeException unreadable) {
                seen.append("? ");
            }
        }
        RailPanel.trace("My Devices: stock plug-ins [" + seen.toString().trim() + "]");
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
    /** My Devices on an extra panel keeps the size picked in the catalog (2x1 or 4x1); it is not resized there. */
    boolean inExtraPanel() { return local != null; }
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
        host.previewFixedWidth = Math.max(compactWidth, expandedWidth);
        if (host.resizePreview == null && Math.abs(width - originalWidth) >= 1) {
            TileLayout.Span destination = original.equals(TileLayout.Span.WIDE)
                    ? TileLayout.Span.FULL_WIDE : TileLayout.Span.WIDE;
            int destinationWidth = destination.equals(TileLayout.Span.WIDE) ? compactWidth : expandedWidth;
            host.startPreview(originalWidth, destination, destinationWidth);
        }
        if (host.resizePreview != null) {
            // Re-measure the live native view against the current drag bounds. Android
            // coalesces these requests into the next frame; no bitmap or scale animation.
            host.requestLayout();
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
        // Keep the capsule clip through the resync so the stock card never flashes a square
        // edge while it switches from the 4x1 to the 2x1 layout.
        host.postDelayed(() -> {
            if (host.resizePreview == null) host.setClipToOutline(false);
        }, 250);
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
        refresh(view, mounted, editing, true);
    }

    /** {@code sizeOwner}: this card is on the panel on screen, so the plug-in takes its size again if needed. */
    void refresh(View view, boolean mounted, boolean editing, boolean sizeOwner) {
        if (view instanceof Host host) {
            host.editing = editing;
            host.wantMounted = mounted;
            host.sizeOwner = sizeOwner;
            if (mounted) {
                host.mount();
                if (sizeOwner) host.claimSize();
            }
            else {
                host.cancelMountRetry();
                host.restore();
            }
        }
    }

    /** Whether the stock card is in this tile's view yet (the resize grip waits for it). */
    boolean hasCard(View view) {
        return view instanceof Host host && host.tile != null;
    }

    /** Runs {@code listener} once the stock card lands in this tile's view after a later frame. */
    void onCardMounted(View view, Runnable listener) {
        if (view instanceof Host host) host.cardMounted = listener;
    }

    /** The corner setting for this card's size, 0..1 of half its height; negative keeps the stock capsule. */
    void setCornerFraction(View view, float fraction, int gap) {
        if (view instanceof Host tile) tile.gridGap = gap;
        if (!(view instanceof Host host) || host.cornerFraction == fraction) return;
        host.cornerFraction = fraction;
        host.invalidateOutline();
        host.invalidate();
    }

    private record ResizePreview(int startWidth, int endWidth) {}

    private final class Host extends FrameLayout {
        private View tile;
        private ViewGroup home;
        private ViewGroup.LayoutParams params;
        private Object owner;
        private int index;
        private float stockScaleX, stockScaleY, stockPivotX, stockPivotY, stockTranslationX, stockTranslationY;
        private int actualCardRight, actualCardBottom;
        private String lastGeometry, lastFit;
        private boolean editing;
        private ResizePreview resizePreview;
        private float cornerFraction = -1;
        private int gridGap;
        private final DeviceCardCorners corners = new DeviceCardCorners();
        private final DeviceCardGrid cardGrid = new DeviceCardGrid();
        private android.view.ViewTreeObserver cornerObserver;
        private final android.view.ViewTreeObserver.OnPreDrawListener cornerUpdate = () -> {
            if (tile instanceof ViewGroup cards && resizePreview == null) {
                cardGrid.update(cards, getWidth(), getHeight(), Host.this.requestedSize.columns(), gridGap);
            }
            corners.update(tile, cornerFraction);
            return true;
        };
        private float previewScale = 1f, previewOffsetX, previewOffsetY;
        private int previewFixedWidth;
        // Fade guard: alpha of every view in the stock card right before setNewSize(), plus the
        // views that were actually seen fading afterwards. Only those views are held in place.
        private final Map<View, Float> alphaBaseline = new WeakHashMap<>();
        private final Set<View> fadedViews = Collections.newSetFromMap(new WeakHashMap<>());
        private int guardWindows;
        // The only view the stock plug-in was seen fading (logcat: com.android.systemui:id/row_layout).
        // Resolved by name, never by number, so it survives firmware updates. If the name cannot be
        // resolved, every view that fades is held instead.
        private Integer fadeViewId;
        // Where the stock capsule sits inside the card layout (native px), so the clip and rim
        // follow the stock capsule edge instead of the Host bounds. cardHeight 0 = unknown.
        private float cardInsetX, cardInsetY, cardHeight;
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rimBounds = new RectF();
        private TileLayout.Span requestedSize;
        private long lastSnapshot;
        // When this card took the plug-in's live panel. Until the panel has rebuilt into this card's own size the
        // card keeps showing its picture: scrolling from a rail with a 2x1 My Devices card to one with a 4x1 card
        // showed the 2x1 text card in the 4x1 cell for a few frames, then the icon card (리노, 12-21 video).
        private long liveSince;
        private static final long LIVE_HOLD_MS = 700;
        private boolean capturing;
        private final Runnable snapshotTask = this::captureNow;
        // A card added from the stock catalog comes before the stock adapter has bound its holder (or before
        // this view is attached): mount() found nothing and only the next panel refresh mounted it, so the grip
        // showed on an empty tile for a while. It now retries on the following frames.
        private boolean wantMounted, sizeOwner = true, retryPosted;
        private int mountRetries;
        private Runnable cardMounted;
        private final Runnable retryMount = this::retryMount;
        // Unknown until the first mount: the stock plug-in may still hold another size (for example a
        // 4x1 layout from before), so the requested size is always applied once when it is mounted.
        private TileLayout.Span appliedSize;
        // Dragging a 2x1 text card ("내 기기 / 탭하여 추가"): it is laid out at the live width and keeps its own card
        // until the finger lifts, instead of being rebuilt into the 4x1 card at the start of the drag.
        private boolean previewTextCard;
        // Card width at the last add-device line check, per card: checked again only when the card width changed.
        private final Map<View, Integer> subtitleChecked = new WeakHashMap<>();

        Host(TileLayout.Span size) {
            super(context);
            requestedSize = size;
            setClipChildren(false);
            // Clip through the outline (applied to the whole render node, so blur and
            // backdrop layers inside the stock card are rounded too). Only enabled while
            // resizing; it uses the stock capsule radius instead of a forced half-height.
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    RectF r = capsuleRect(new RectF(), 0f);
                    if (r.width() > 0 && r.height() > 0) {
                        outline.setRoundRect(Math.round(r.left), Math.round(r.top), Math.round(r.right),
                                Math.round(r.bottom), capsuleRadius(r));
                    }
                }
            });
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(getResources().getDisplayMetrics().density);
            rim.setColor(0x33ffffff);
            setClipToOutline(false);
        }

        private void startPreview(int originalWidth, TileLayout.Span destination, int destinationWidth) {
            if (getWidth() <= 0 || getHeight() <= 0) return;
            // Keep the real plug-in view attached. Its MATCH_PARENT bounds follow the
            // Host while dragging, so the native pill background and child layout reflow.
            // Remember how the card is scaled/placed right before the drag so the preview keeps
            // exactly the same size. Switching to an unscaled layout here made the card jump
            // slightly larger the moment the handle was pressed.
            previewScale = tile.getScaleX() > 0 ? tile.getScaleX() : 1f;
            previewOffsetX = tile.getTranslationX();
            previewOffsetY = tile.getTranslationY();
            readCardInsets();
            // Always lay the card out with its widest (4x1) design while dragging. Previously a
            // 2x1 card was stretched with its 2x1 layout and could vanish until release, while a
            // 4x1 card dragged smaller stayed visible.
            previewTextCard = TileLayout.Span.WIDE.equals(appliedSize) && textCardShown();
            if (api.sizing() != null && !TileLayout.Span.FULL_WIDE.equals(appliedSize) && !previewTextCard) {
                beginFadeGuard();
                applySize(TileLayout.Span.FULL_WIDE);
                actualCardRight = actualCardBottom = 0;
                keepOpaque(400);
            }
            resizePreview = new ResizePreview(originalWidth, destinationWidth);
            // The text card is laid out at the live width and rounds its own corners (with the corner setting).
            // Clipping it again with the card's capsule and drawing a second rim changed the corner shape while
            // dragging (리노, 12-17 21:08).
            setClipToOutline(!squeezedEntrance());
            invalidateOutline();
            requestLayout();
            invalidate();
        }




        /**
         * The stock plug-in fades some of its views out and back in when setNewSize() changes the
         * layout. Instead of forcing a fixed set of views opaque, remember the alpha of every view
         * before the resize, then watch which views the plug-in actually fades and hold only those
         * at their original alpha for a short window. Views that never change alpha are not touched.
         * Must be called right before the size change that causes the fade.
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



        /** The live capsule: stock card edge at the left/top/bottom, the Host's right edge at the end. */
        private RectF capsuleRect(RectF out, float inset) {
            float scale = previewScale > 0 ? previewScale : 1f;
            if (cardHeight > 0) {
                float left = previewOffsetX + cardInsetX * scale;
                float top = previewOffsetY + cardInsetY * scale;
                out.set(left, top, getWidth() - left, top + cardHeight * scale);
            } else {
                out.set(0, 0, getWidth(), getHeight());
            }
            out.inset(inset, inset);
            return out;
        }

        private float capsuleRadius(RectF bounds) {
            float half = Math.min(bounds.width(), bounds.height()) / 2f;
            return cornerFraction < 0 ? half : half * Math.min(1, cornerFraction);
        }

        private void readCardInsets() {
            cardHeight = 0;
            CardMetrics metrics = api.cardMetrics();
            if (metrics == null || owner == null || tile == null) return;
            try {
                if (!(metrics.card().invoke(owner, 0) instanceof View card)
                        || card.getWidth() <= 0 || card.getHeight() <= 0) return;
                float x = 0, y = 0;
                View current = card;
                while (current != tile && current.getParent() instanceof View parent) {
                    x += current.getX();
                    y += current.getY();
                    current = parent;
                }
                if (current != tile || x < 0 || y < 0 || card.getHeight() > getHeight() / Math.max(.1f, previewScale) + 1
                        || y > card.getHeight()) return;
                cardInsetX = x;
                cardInsetY = y;
                cardHeight = card.getHeight();
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                cardHeight = 0;
            }
        }

        /** The picture shown by a card that does not hold the live panel; null when there is none yet. */
        private android.graphics.Bitmap snapshotToShow() {
            if (capturing || tile == null || resizePreview != null || getWidth() <= 0 || getHeight() <= 0) return null;
            if (LIVE_HOST.get(plugin) == this) {
                long held = android.os.SystemClock.uptimeMillis() - liveSince;
                if (held >= LIVE_HOLD_MS || liveCardComplete()) return null;
                // Look again once the hold ends, even if nothing in the card changes by then.
                postInvalidateDelayed(LIVE_HOLD_MS - held + 16);
            }
            java.util.Map<TileLayout.Span, android.graphics.Bitmap> bySize = SNAPSHOTS.get(plugin);
            return bySize == null ? null : bySize.get(requestedSize);
        }

        /** Whether the live card in this host is complete at this host's size (safe to keep a picture of). */
        private boolean liveCardComplete() {
            if (tile == null || capturing || resizePreview != null || staleHidden || getWidth() <= 0 || getHeight() <= 0
                    || LIVE_HOST.get(plugin) != this || requestedSize == null) return false;
            boolean wide = TileLayout.Span.WIDE.equals(requestedSize);
            boolean full = TileLayout.Span.FULL_WIDE.equals(requestedSize);
            if (!wide && !full) return false;
            java.util.List<View> cards = shownCards();
            if (cards.size() != 1) return false;
            View card = cards.get(0);
            String name = card.getClass().getSimpleName();
            if (wide ? !name.startsWith("Rectangle") : !name.startsWith("NoDevice")) return false;
            return card.getWidth() <= getWidth() + 2 && card.getWidth() > 0;
        }

        /** Keeps a picture of the live card for the cards of the same size that are not live. */
        void captureNow() {
            if (!liveCardComplete()) return;
            try {
                android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(getWidth(), getHeight(),
                        android.graphics.Bitmap.Config.ARGB_8888);
                capturing = true;
                try {
                    draw(new android.graphics.Canvas(bitmap));
                } finally {
                    capturing = false;
                }
                SNAPSHOTS.computeIfAbsent(plugin, key -> new java.util.HashMap<>()).put(requestedSize, bitmap);
                lastSnapshot = android.os.SystemClock.uptimeMillis();
            } catch (RuntimeException | OutOfMemoryError failed) {
                capturing = false;
                Log.d(ControlCentreModule.TAG, "My Devices: cannot keep a card picture", failed);
            }
        }

        @Override protected void dispatchDraw(android.graphics.Canvas canvas) {
            android.graphics.Bitmap picture = snapshotToShow();
            if (picture != null) {
                canvas.drawBitmap(picture, null, new android.graphics.Rect(0, 0, getWidth(), getHeight()), null);
                return;
            }
            super.dispatchDraw(canvas);
            if (!capturing && android.os.SystemClock.uptimeMillis() - lastSnapshot > 700) {
                lastSnapshot = android.os.SystemClock.uptimeMillis();
                removeCallbacks(snapshotTask);
                post(snapshotTask);
            }
            if (resizePreview == null || squeezedEntrance()) return;
            // The stock rim is cut off with the clipped card; redraw it along the live capsule.
            capsuleRect(rimBounds, rim.getStrokeWidth() / 2f);
            float radius = capsuleRadius(rimBounds);
            canvas.drawRoundRect(rimBounds, radius, radius, rim);
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (resizePreview != null) invalidateOutline();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            if (tile == null) return;
            int width = getMeasuredWidth();
            int height = getMeasuredHeight();
            if (resizePreview != null) {
                // Keep the pre-drag scale: the card is laid out at the live Host size divided by
                // that scale, so icons/text keep their size and only the free space grows.
                float scale = previewScale;
                // The card keeps one fixed layout (the widest size) and only the capsule opening
                // changes: icons and text stay where they are and are revealed or hidden.
                // The 2x1 text card is laid out at the live width instead (onLayout fits it): it only grows, its
                // text stays whole, and the plug-in builds the 4x1 card once when the finger lifts.
                int fixedWidth = squeezedEntrance() ? width : Math.max(width, previewFixedWidth);
                int nativeW = Math.max(1, Math.round((fixedWidth - 2 * previewOffsetX) / scale));
                int nativeH = Math.max(1, Math.round((height - 2 * previewOffsetY) / scale));
                if (tile.getMeasuredWidth() != nativeW || tile.getMeasuredHeight() != nativeH) {
                    tile.measure(MeasureSpec.makeMeasureSpec(nativeW, MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(nativeH, MeasureSpec.EXACTLY));
                }
                tile.setPivotX(0f);
                tile.setPivotY(0f);
                tile.setScaleX(scale);
                tile.setScaleY(scale);
                tile.setTranslationX(previewOffsetX);
                tile.setTranslationY(previewOffsetY);
                return;
            }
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
                // A 2x1 card showing the 4x1 entrance card: the stock row is still 4x1 wide until onLayout fits the
                // card, and widening to it would scale the whole card down to half its height.
                boolean squeezed = squeezedEntrance();
                if (tile instanceof ViewGroup container) {
                    for (int i = 0; i < container.getChildCount(); i++) {
                        View child = container.getChildAt(i);
                        if (child.getVisibility() == GONE) continue;
                        int childWidth = child.getMeasuredWidth(), childHeight = child.getMeasuredHeight();
                        if (child.getLayoutParams() instanceof MarginLayoutParams margins) {
                            childWidth += Math.max(0, margins.leftMargin) + Math.max(0, margins.rightMargin);
                            childHeight += Math.max(0, margins.topMargin) + Math.max(0, margins.bottomMargin);
                        }
                        if (!squeezed) nativeWidth = Math.max(nativeWidth, childWidth);
                        nativeHeight = Math.max(nativeHeight, childHeight);
                    }
            }
            // Keep the stock card's own aspect ratio (the 4x1 card is a wide pill) and centre it,
            // rather than stretching X and Y independently, which squashes its contents.
            if (tile.getMeasuredWidth() != nativeWidth || tile.getMeasuredHeight() != nativeHeight) {
                tile.measure(MeasureSpec.makeMeasureSpec(nativeWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(nativeHeight, MeasureSpec.EXACTLY));
            }
            tile.setPivotX(0);
            tile.setPivotY(0);
            // Outside preview preserve the native card aspect ratio. During preview the
            // early branch above has already returned with scaleX/scaleY fixed at 1.
            float scale = Math.min(width / (float) Math.max(1, nativeWidth),
                    height / (float) Math.max(1, nativeHeight));
            if (!(scale > 0) || Float.isInfinite(scale)) scale = 1;
            tile.setScaleX(scale);
            tile.setScaleY(scale);
            tile.setTranslationX(Math.max(0f, (width - nativeWidth * scale) / 2f));
            tile.setTranslationY(Math.max(0f, (height - nativeHeight * scale) / 2f));
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            CardMetrics metrics = api.cardMetrics();
            if (resizePreview != null) {
                // Do not cache stale stock-card geometry during an active resize; only keep the entrance card fitted.
                if (tile != null && owner != null && metrics != null && squeezedEntrance()) {
                    try {
                        if (metrics.card().invoke(owner, 0) instanceof View child) fitCard(child);
                    } catch (ReflectiveOperationException | RuntimeException unavailable) {
                        // The card keeps its stock width for this frame.
                    }
                }
                return;
            }
            if (tile == null || owner == null || metrics == null) return;
            readEntranceState();
            if (TileLayout.Span.WIDE.equals(requestedSize)) fitShownTextCard();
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
                int viewportWidth = getWidth();
                // The 4x1 icon card squeezed or scaled into a 2x1 card shows only its icons or shrinks to half size
                // (designs 리노 does not want, 12-17 22:17). It is only there for a frame while the plug-in rebuilds
                // into the 2x1 text card: leave it as it is.
                boolean iconCard = TileLayout.Span.WIDE.equals(requestedSize)
                        && ("NoDeviceEntranceCardView".equals(child.getClass().getSimpleName())
                        || (child.getParent() instanceof View holder
                        && "NoDeviceEntranceCardView".equals(holder.getClass().getSimpleName())));
                boolean squeezed = squeezedEntrance() && measuredRight > tile.getMeasuredWidth() + 1;
                // A fitted entrance card must not widen the card again (that loops and halves it).
                // A 2x1 text card is never wider than its cell: a stock capsule laid out past the cell's right edge
                // (any width, not only twice the cell's) is cut square there. Lay it out at the card's width again.
                boolean overflow = TileLayout.Span.WIDE.equals(requestedSize) && !iconCard && !squeezed
                        && tile.getMeasuredWidth() > 0 && measuredRight > tile.getMeasuredWidth() + 1;
                boolean wider = !squeezed && !iconCard && !overflow && measuredRight > tile.getMeasuredWidth()
                        && measuredRight < viewportWidth * 2;
                if ((measuredRight >= viewportWidth * 2 || squeezed || overflow) && tile.getMeasuredWidth() > 0 && !iconCard) {
                    // In an extra panel the stock capsule is now and then laid out at the 4x1 width (1015 px in a
                    // 483 px card, LSPosed log 12-14) and was cut square at the card's right end. Lay the stock
                    // capsule out again at its card's width, keeping its own side inset, so it keeps its own
                    // rounded ends and rim. Scaling the whole card to fit (478) made it half size; clipping it
                    // (7ed3354) cut the stock rim.
                    int stockRight = measuredRight;
                    int inset = Math.max(0, measuredRight - child.getWidth());
                    int fitted = Math.max(1, tile.getMeasuredWidth() - 2 * inset);
                    child.measure(MeasureSpec.makeMeasureSpec(fitted, MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(child.getHeight(), MeasureSpec.EXACTLY));
                    child.layout(child.getLeft(), child.getTop(), child.getLeft() + fitted, child.getBottom());
                    measuredRight = inset + fitted;
                    String fit = "My Devices: stock capsule laid out to " + stockRight + " px in a "
                            + tile.getMeasuredWidth() + " px card; fitted to " + fitted
                            + (squeezed ? " (multi-device entrance kept at 2x1)" : "");
                    if (!fit.equals(lastFit)) {
                        lastFit = fit;
                        RailPanel.trace(fit);
                    }
                }
                boolean taller = measuredBottom > tile.getMeasuredHeight() && measuredBottom < getHeight() * 2;
                if (wider) actualCardRight = measuredRight;
                if (taller) actualCardBottom = measuredBottom;
                if (wider || taller) post(this::requestLayout);
                // Diagnostic (kept): where the stock capsule ends against this card, once per geometry.
                String geometry = "My Devices card " + requestedSize.columns() + "x" + requestedSize.rows()
                        + (local != null ? " (extra panel)" : " (main)") + ": host " + getWidth() + "x" + getHeight()
                        + ", stock card right " + measuredRight + " bottom " + measuredBottom + ", tile "
                        + tile.getMeasuredWidth() + "x" + tile.getMeasuredHeight() + " scale " + tile.getScaleX()
                        + ", shown " + shownCardNames() + ", live " + (LIVE_HOST.get(plugin) == this) + ", plugin size "
                        + (PLUGIN_SIZES.get(plugin) == null ? "?" : PLUGIN_SIZES.get(plugin).columns() + "x"
                        + PLUGIN_SIZES.get(plugin).rows());
                if (!geometry.equals(lastGeometry)) {
                    lastGeometry = geometry;
                    RailPanel.trace(geometry);
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                // The size reported by the stock holder remains available.
            }
        }

        /**
         * A 2x1 card shows the plug-in's text card; the plug-in keeps the 4x1 icon card hidden in the same tree and
         * metrics.card(0) may be that one, so the card on screen is found directly. When it is still laid out at the
         * 4x1 width its capsule is cut square at the cell's right edge: lay it out at the cell's width.
         */
        private void fitShownTextCard() {
            if (tile == null || tile.getMeasuredWidth() <= 0) return;
            boolean overflow = false;
            for (View card : shownCards()) {
                String name = card.getClass().getSimpleName();
                if (name.startsWith("NoDevice") || name.startsWith("Square")) {
                    // The plug-in's single live panel can still be on another card: this 2x1 card then shows the 4x1
                    // icon card, wider than the cell. It cannot be re-laid here, so round it off with the cell's capsule.
                    boolean wide = card.getWidth() > tile.getMeasuredWidth() + 1;
                    overflow |= wide;
                    if (wide && card != retriedCard && LIVE_HOST.get(plugin) == this && api.sizing() != null) {
                        // A plug-in panel built here starts as 4x1 and takes "2x1" as no change (the size it was
                        // already given by the card it came from): ask for the other size and back, so it swaps to
                        // its own 2x1 text card instead of leaving the 4x1 icon card cut off at the cell.
                        retriedCard = card;
                        staleSince = android.os.SystemClock.uptimeMillis();
                        final TileLayout.Span wanted = pluginSize(requestedSize);
                        Runnable reapply = () -> {
                            if (tile == null || LIVE_HOST.get(plugin) != this) return;
                            RailPanel.trace("My Devices: 4x1 icon card shown in a 2x1 cell, re-applying the 2x1 size");
                            applySize(TileLayout.Span.FULL_WIDE);
                            applySize(wanted);
                            actualCardRight = actualCardBottom = 0;
                            requestLayout();
                        };
                        post(reapply);
                        // The plug-in swaps its card a frame or two later, and another panel switch can put the 4x1
                        // card back: ask once more if it is still there, and always look again when the hold ends.
                        postDelayed(() -> {
                            if (tile != null && card.getWidth() > tile.getMeasuredWidth() + 1) reapply.run();
                        }, 150);
                        postDelayed(this::requestLayout, STALE_HOLD_MS + 20);
                    }
                    continue;
                }
                int before = card.getWidth();
                fitCard(card);
                if (card.getWidth() != before) {
                    String fit = "My Devices: shown " + name + " was " + before + " px in a " + tile.getMeasuredWidth()
                            + " px 2x1 card; fitted to " + card.getWidth();
                    if (!fit.equals(lastFit)) {
                        lastFit = fit;
                        RailPanel.trace(fit);
                    }
                }
                overflow |= card.getWidth() > tile.getMeasuredWidth() + 1;
            }
            // The stale 4x1 card is not drawn (cut square) until the re-applied 2x1 size has replaced it; if the plug-in
            // does not swap it after that one retry it is shown as it is, never hidden for good.
            boolean pending = false;
            for (View card : shownCards()) {
                if (card.getClass().getSimpleName().startsWith("NoDevice") && card.getWidth() > tile.getMeasuredWidth() + 1
                        && card == retriedCard
                        && android.os.SystemClock.uptimeMillis() - staleSince < STALE_HOLD_MS) pending = true;
            }
            if (pending != staleHidden) {
                staleHidden = pending;
                setTransitionAlpha(pending ? 0f : 1f);
            }
            if (!overflow) retriedCard = null;
            if (overflow != overflowTraced) {
                overflowTraced = overflow;
                if (overflow) RailPanel.trace("My Devices: a shown card is wider than its " + tile.getMeasuredWidth() + " px cell");
            }
        }

        private boolean overflowTraced;
        private View retriedCard;
        private boolean staleHidden;
        private long staleSince;
        private static final long STALE_HOLD_MS = 400;

        /** Lays the stock capsule out again at the card's width, keeping its own side inset (preview frames). */
        private void fitCard(View child) {
            int x = 0;
            View current = child;
            while (current != tile && current.getParent() instanceof View parent) {
                x += Math.round(current.getX());
                current = parent;
            }
            if (current != tile || child.getHeight() <= 0) return;
            int fitted = Math.max(1, tile.getMeasuredWidth() - 2 * Math.max(0, x));
            if (Math.abs(child.getWidth() - fitted) <= 1) return;
            child.measure(MeasureSpec.makeMeasureSpec(fitted, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(child.getHeight(), MeasureSpec.EXACTLY));
            child.layout(child.getLeft(), child.getTop(), child.getLeft() + fitted, child.getBottom());
        }

        private void syncSize() {
            if (tile == null || api.sizing() == null) return;
            TileLayout.Span wanted = pluginSize(requestedSize);
            if (wanted.equals(appliedSize)) return;
            applySize(wanted);
            actualCardRight = actualCardBottom = 0;
            requestLayout();
        }

        /** The size the plug-in itself is given for a card of {@code size} in the grid: the stock size (리노 12-17 22:17). */
        private TileLayout.Span pluginSize(TileLayout.Span size) {
            return size;
        }

        /** A 2x1 text card being dragged: laid out at the live width, never clipped by the card's capsule. */
        private boolean squeezedEntrance() {
            return resizePreview != null && previewTextCard;
        }

        /** The plug-in's cards that are on screen (it keeps one hidden 0x0 card of every type in the tree). */
        private java.util.List<View> shownCards() {
            java.util.List<View> cards = new java.util.ArrayList<>(4);
            if (tile == null) return cards;
            DeviceCardCorners.find(tile, cards);
            cards.removeIf(card -> card.getWidth() <= 0 || !shownIn(card, tile));
            return cards;
        }

        private String shownCardNames() {
            StringBuilder names = new StringBuilder();
            for (View card : shownCards()) {
                if (names.length() > 0) names.append(',');
                names.append(card.getClass().getSimpleName()).append(' ').append(card.getWidth()).append('x').append(card.getHeight());
            }
            return names.toString();
        }

        private boolean textCardShown() {
            java.util.List<View> cards = shownCards();
            return cards.size() == 1 && "RectangleEntranceCardView".equals(cards.get(0).getClass().getSimpleName());
        }

        /**
         * The entrance card hides its "탭하여 추가" line when a posted width check runs before the card is laid out
         * (width 0, right after the plug-in rebuilt it); the line then came back only with the next stock refresh, so the
         * card showed "내 기기" alone first (리노, 12-17 photos). Once the card has its width, run the card's own refresh
         * (g(): it posts the same check again) once per card.
         */
        private void readEntranceState() {
            if (!(tile instanceof ViewGroup)) return;
            for (View card : shownCards()) {
                String name = card.getClass().getSimpleName();
                if (!"RectangleEntranceCardView".equals(name) && !"NoDeviceEntranceCardView".equals(name)) continue;
                Integer checkedAt = subtitleChecked.get(card);
                if (checkedAt != null && checkedAt == card.getWidth()) continue;
                try {
                    java.lang.reflect.Field field = card.getClass().getDeclaredField("r");
                    field.setAccessible(true);
                    if (!(field.get(card) instanceof View line) || line.getVisibility() == VISIBLE) continue;
                    subtitleChecked.put(card, card.getWidth());
                    // The stock check reads the line's own width, and a GONE line is never laid out (width 0): once
                    // hidden it stayed hidden, also on the 4x1 card (video 12-17 22:41). Lay it out unseen first, then
                    // let the card's own refresh (g()) run the same check against the real width.
                    java.lang.reflect.Method refresh = card.getClass().getMethod("g");
                    line.addOnLayoutChangeListener(new OnLayoutChangeListener() {
                        @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                             int ol, int ot, int or, int ob) {
                            if (r - l <= 0) return;
                            v.removeOnLayoutChangeListener(this);
                            v.post(() -> {
                                try {
                                    refresh.invoke(card);
                                } catch (ReflectiveOperationException | RuntimeException failed) {
                                    RailPanel.trace("My Devices: add-device line check failed (" + failed + ")");
                                }
                            });
                        }
                    });
                    line.setVisibility(INVISIBLE);
                    RailPanel.trace("My Devices: " + name + " add-device line hidden at " + card.getWidth()
                            + " px; measuring it again");
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    subtitleChecked.put(card, card.getWidth());
                }
            }
        }

        private boolean shownIn(View view, View root) {
            for (View current = view; current != root; ) {
                if (current.getVisibility() != VISIBLE || current.getAlpha() == 0) return false;
                if (!(current.getParent() instanceof View parent)) return false;
                current = parent;
            }
            return true;
        }

        /** Another card of the same plug-in changed its size: give it this card's size back. */
        void claimSize() {
            if (tile == null || api.sizing() == null || resizePreview != null) return;
            if (LIVE_HOST.get(plugin) != this && owner != null) {
                // takeLivePanel() builds the panel at this card's size itself (installAttachSize), so the plug-in is not
                // resized before the move: that rebuilt the card still holding the panel for nothing.
                if (takeLivePanel()) {
                    RailPanel.trace("My Devices: live panel moved to the card on screen"
                            + ", size " + requestedSize.columns() + "x" + requestedSize.rows());
                    // The panel was just built at this size, so there is nothing to resize (setNewSize would rebuild it).
                    appliedSize = pluginSize(requestedSize);
                    PLUGIN_SIZES.put(plugin, appliedSize);
                    actualCardRight = actualCardBottom = 0;
                    requestLayout();
                    return;
                }
            }
            TileLayout.Span current = PLUGIN_SIZES.get(plugin);
            TileLayout.Span wanted = pluginSize(requestedSize);
            if (current == null || current.equals(wanted)) return;
            RailPanel.trace("My Devices: size " + current.columns() + "x" + current.rows() + " back to "
                    + wanted.columns() + "x" + wanted.rows() + " (card " + requestedSize.columns() + "x"
                    + requestedSize.rows() + ")");
            applySize(wanted);
            actualCardRight = actualCardBottom = 0;
            requestLayout();
        }

        /** Rebuilds the plug-in's single live panel inside this card's holder, as the stock holder does on bind. */
        private Object plugin() {
            return plugin;
        }

        private boolean takeLivePanel() {
            if (LIVE_HOST.get(plugin) instanceof Host previous && previous != this) previous.captureNow();
            try {
                java.lang.reflect.Field attached = ControlCentreModule.field(api.holder(), "isPluginViewAttached");
                attached.setBoolean(owner, false);
                TileLayout.Span built = pluginSize(requestedSize);
                ATTACH_SPAN.set(new Object[]{owner, built.columns(), built.rows()});
                try {
                    api.holder().getMethod("attachPluginViewIfNeeded").invoke(owner);
                } finally {
                    ATTACH_SPAN.remove();
                }
                if (!attached.getBoolean(owner)) {
                    RailPanel.trace("My Devices: holder not listening, live panel stays where it is");
                    return false;
                }
                Object old = LIVE_HOST.put(plugin, this);
                if (old instanceof Host previous && previous != this) {
                    previous.invalidate();
                    liveSince = android.os.SystemClock.uptimeMillis();
                    if (SNAPSHOTS.get(plugin) instanceof java.util.Map<?, ?> pictures && pictures.get(requestedSize) != null) {
                        RailPanel.trace("My Devices: live panel moved here (" + requestedSize.columns() + "x"
                                + requestedSize.rows() + "); showing its picture until the panel is rebuilt");
                    }
                }
                return true;
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                RailPanel.trace("My Devices: cannot move the live panel (" + unavailable + ")");
                LIVE_HOST.put(plugin, this);
                return false;
            }
        }

        private void applySize(TileLayout.Span size) {
            // setNewSize() rebuilds the plug-in's live panel wherever it is. A card that does not hold it must not
            // resize it: a 2x1 card re-applying its size rebuilt the 4x1 card on screen as a 2x1 one, which the 4x1
            // card then rebuilt again (two flashes, a small card in a wide cell).
            if (LIVE_HOST.get(plugin) instanceof Host live && live != this && live.isAttachedToWindow()) return;
            try {
                Sizing sizing = api.sizing();
                applyingSize = true;
                try {
                    sizing.apply().invoke(plugin, sizing.span().newInstance(size.columns(), size.rows()));
                } finally {
                    applyingSize = false;
                }
                appliedSize = size;
                PLUGIN_SIZES.put(plugin, size);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                Log.w(ControlCentreModule.TAG, "Unable to resize the stock plug-in tile", unavailable);
            }
        }

        private void scheduleMountRetry(String reason) {
            if (retryPosted || !wantMounted) return;
            if (mountRetries >= MOUNT_RETRY_FRAMES) {
                if (mountRetries++ == MOUNT_RETRY_FRAMES) {
                    RailPanel.trace("My Devices: stock card still not ready after " + MOUNT_RETRY_FRAMES
                            + " frames (" + reason + "); waiting for the next panel refresh");
                }
                return;
            }
            if (mountRetries == 0) RailPanel.trace("My Devices: stock card not ready (" + reason + "), retrying next frames");
            mountRetries++;
            retryPosted = true;
            postOnAnimation(retryMount);
        }

        void cancelMountRetry() {
            if (retryPosted) removeCallbacks(retryMount);
            retryPosted = false;
            mountRetries = 0;
        }

        private void retryMount() {
            retryPosted = false;
            if (!wantMounted || tile != null) return;
            int frames = mountRetries;
            mount();
            if (tile == null) return;
            RailPanel.trace("My Devices: stock card mounted after " + frames + " frame(s)");
            if (sizeOwner) claimSize();
            if (cardMounted != null) cardMounted.run();
        }

        void mount() {
            if (!isAttachedToWindow()) {
                scheduleMountRetry("tile view not attached");
                return;
            }
            try {
                if (local != null) {
                    if (tile == null) mountLocal();
                    if (tile == null) scheduleMountRetry("extra panel card not built");
                    else mountRetries = 0;
                    return;
                }
                Object holder = api.findHolder().invoke(recycler, itemId);
                if (!api.holder().isInstance(holder)) {
                    restore();
                    scheduleMountRetry("stock holder not bound");
                    return;
                }
                mountRetries = 0;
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
                if (tile == null) scheduleMountRetry("stock card view not created");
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
            if (!sizeOwner && LIVE_HOST.get(plugin) instanceof Host shown && shown != this
                    && shown.isAttachedToWindow() && shown.sizeOwner && shown.tile != null) {
                // This card is on a panel that is not shown. setListening(true) would rebuild the plug-in's single
                // live panel here (onCreateView) and take it from the card on screen, which then rebuilt it again
                // when it took it back: the card on screen went blank for a moment after every tile was added
                // (log 12-16 13:11:40). The holder only notes that it listens; claimSize() moves the live panel
                // here once this panel is the one shown.
                java.lang.reflect.Field listening = ControlCentreModule.field(api.holder(), "isListening");
                listening.setBoolean(owner, true);
                RailPanel.trace("My Devices: card on a hidden panel mounted; live panel stays on the card on screen");
                return;
            }
            if (LIVE_HOST.get(plugin) instanceof Host previous && previous != this) previous.captureNow();
            local.listen().invoke(owner, true);
            // setListening(true) built the plug-in's live panel in this card (onCreateView).
            LIVE_HOST.put(plugin, this);
            PLUGIN_SIZES.put(plugin, span);
            appliedSize = span;
            syncSize();
        }

        void restore() {
            if (tile == null && owner == null) return;
            corners.restore();
            cardGrid.restore();
            View nativeView = tile;
            resizePreview = null;
            guardWindows = 0;
            alphaBaseline.clear();
            fadedViews.clear();
            setClipToOutline(false);
            boolean live = LIVE_HOST.get(plugin) == this;
            if (live) LIVE_HOST.remove(plugin);
            if (local != null) {
                try {
                    // setListening(false) also pauses the plug-in itself; a card without the live panel would pause
                    // the panel of the card on screen, so it only notes that it stopped listening.
                    if (owner != null && live) local.listen().invoke(owner, false);
                    else if (owner != null) ControlCentreModule.field(api.holder(), "isListening").setBoolean(owner, false);
                    // Only drop the host ability when this card held the live panel; otherwise it belongs to the
                    // card on screen and clearing it breaks that card.
                    if (live) local.inject().invoke(plugin, new Object[]{null});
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
                    // A 2x1 entrance keeps 4x1 here as well: back at 2x1 the next mount rebuilt the panel twice and
                    // the text card flashed every time the panel opened.
                    TileLayout.Span stockSize = pluginSize(span);
                    if (appliedSize != null && !appliedSize.equals(stockSize)) applySize(stockSize);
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

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            cornerObserver = getViewTreeObserver();
            cornerObserver.addOnPreDrawListener(cornerUpdate);
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(snapshotTask);
            cancelMountRetry();
            if (cornerObserver != null && cornerObserver.isAlive()) cornerObserver.removeOnPreDrawListener(cornerUpdate);
            cornerObserver = null;
            restore();
            super.onDetachedFromWindow();
        }
    }
}
