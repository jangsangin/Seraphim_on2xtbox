package com.mi.onextbox.lsp.controlcentre;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class PanelSession implements ViewTreeObserver.OnPreDrawListener {
    static final class Api {
        private static final String QS = "com.oplus.systemui.plugins.qs.";
        private static final String CUSTOM = QS + "customize.";
        final Class<?> controller, tileViewModel;
        final Field root, stub, tilePanel, personal, other, landscapeOther, indicator, personalComponent, otherComponent;
        final Field mountLeft, mountRight, mountTop;
        final Constructor<?> mountLayout;
        final Field viewModel, editing, adding, disabled, tracking, closing;
        final Method fullyExpanded, fullyCollapsed;
        final Method unlockFromQuickSettings;
        final Method normalState, personalTiles, otherTiles, data, spec, tile, sendIntent;
        final Method specialMode, flowValue;
        final Object specialModeProvider;
        final Object tileNameFlow;
        final Method tileNameValue;
        final Constructor<?> removeIntent;
        final Object targetPersonal, targetOther;
        final NativeTile.Api tileApi;
        final NativePluginTile.Api pluginTiles;
        final NativeWidgets.Api widgets;
        /** SystemUI's expanded media card (as on immo 1.0.149), or null when this firmware lacks it. */
        StockExpandedPlayer.Api expandedMedia;
        /** Control centre theme (system, dark or light; from Yamada 1.0.180), or null when this firmware lacks it. */
        ShadeThemeHooks.LivePalette shadeTheme;
        final ResizeSpring.Api resize;
        final PanelAnimation animation;
        final NativeReflow reflow;

        Api(ClassLoader loader) throws ReflectiveOperationException {
            controller = loader.loadClass(QS + "OplusQSRootViewComponent");
            root = ControlCentreModule.field(controller.getSuperclass(), "mView");
            stub = ControlCentreModule.field(controller, "stub");
            Method unlock;
            try {
                unlock = stub.getType().getMethod("postQSRunnableDismissingKeyguard", Runnable.class);
            } catch (NoSuchMethodException unavailable) {
                unlock = null;
            }
            unlockFromQuickSettings = unlock;
            tilePanel = ControlCentreModule.field(controller, "panelContainer");
            Class<?> mountParams = loader.loadClass("androidx.constraintlayout.widget.ConstraintLayout$LayoutParams");
            mountLayout = mountParams.getConstructor(int.class, int.class);
            mountLeft = mountParams.getField("leftToLeft");
            mountRight = mountParams.getField("rightToRight");
            mountTop = mountParams.getField("topToTop");
            personal = ControlCentreModule.field(controller, "personalContainerView");
            other = ControlCentreModule.field(controller, "otherTilesContainerView");
            Field landscape;
            try {
                landscape = ControlCentreModule.field(controller, "otherTilesLandLeftContainerView");
            } catch (NoSuchFieldException unavailable) {
                landscape = null;
            }
            landscapeOther = landscape;
            indicator = ControlCentreModule.field(controller, "pageIndicatorParent");
            personalComponent = ControlCentreModule.field(controller, "qsPersonalComponent");
            otherComponent = ControlCentreModule.field(controller, "qsOtherTilesComponent");
            viewModel = ControlCentreModule.field(personalComponent.getType(), "editViewModel");
            editing = ControlCentreModule.field(controller, "isEditMode");
            adding = ControlCentreModule.field(controller, "isAddingMode");
            disabled = ControlCentreModule.field(controller, "qsDisabled");
            tracking = ControlCentreModule.field(controller, "isTracking");
            closing = ControlCentreModule.field(controller, "isClosing");
            fullyExpanded = controller.getMethod("isFullyExpanded");
            fullyCollapsed = controller.getMethod("isFullyCollapsed");
            normalState = viewModel.getType().getDeclaredMethod("getNormalState");
            personalTiles = normalState.getReturnType().getDeclaredMethod("getAllPersonalTiles");
            otherTiles = normalState.getReturnType().getDeclaredMethod("getOtherAddedTiles");

            Class<?> grid = loader.loadClass("com.oplusos.systemui.common.viewholder.GridData");
            data = grid.getDeclaredMethod("getData");
            tileViewModel = loader.loadClass(CUSTOM + "view.viewholder.TileViewModel");
            spec = tileViewModel.getDeclaredMethod("getSpec");
            tile = tileViewModel.getDeclaredMethod("getQsTile");
            Class<?> target = loader.loadClass(CUSTOM + "viewmodel.IntentTarget");
            Class<?> intent = loader.loadClass(CUSTOM + "viewmodel.TileEditIntent");
            removeIntent = loader.loadClass(intent.getName() + "$RemoveOneTileIntent")
                    .getDeclaredConstructor(grid);
            sendIntent = viewModel.getType().getDeclaredMethod("sendIntent", intent, target);
            targetPersonal = target.getField("PERSONAL_LIST").get(null);
            targetOther = target.getField("OTHER_LIST").get(null);

            Class<?> special = loader.loadClass(QS + "OplusQSSpecialModeProvider");
            Object companion = special.getField("Companion").get(null);
            specialModeProvider = companion.getClass().getMethod("getInstance").invoke(companion);
            specialMode = special.getMethod("getSuperPowerSaveMode");
            flowValue = specialMode.getReturnType().getMethod("getValue");
            Object names = null;
            Method nameValue = null;
            try {
                Class<?> nameState = loader.loadClass(CUSTOM + "viewmodel.OplusSeparateTileNameState");
                Object singleton = nameState.getField("Companion").get(null);
                Object instance = singleton.getClass().getMethod("getInstance").invoke(singleton);
                Method showNames = nameState.getMethod("getEnableShowTileName");
                nameValue = showNames.getReturnType().getMethod("getValue");
                names = showNames.invoke(instance);
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.d(ControlCentreModule.TAG, "Stock tile name setting unavailable", unavailable);
            }
            tileNameFlow = names;
            tileNameValue = nameValue;
            tileApi = new NativeTile.Api(loader);
            pluginTiles = NativePluginTile.Api.resolve(loader, data.getDeclaringClass());
            widgets = new NativeWidgets.Api(loader, viewModel.getType(), stub.getType());
            resize = ResizeSpring.Api.resolve(loader);
            animation = new PanelAnimation(loader, controller, personalComponent.getType(), otherComponent.getType());
            reflow = NativeReflow.resolve(loader, personalComponent.getType());
        }
    }

    private record Entry(TileSource source, Object data, Object target) {}

    private final Api api;
    private final Object controller, model, stub, personalMotion, otherMotion;
    private final GridPreferences gridPreferences;
    private final FrameLayout root;
    private final ViewGroup tilePanel;
    private final View personal, other, landscapeOther, indicator, indicatorDots, bottomIndicator;
    private final TileGrid.Pager scroll;
    private final PageRail rail;
    private final FrameLayout.LayoutParams railParams;
    private boolean railEnabled, railMounted, railMediaFailed;
    private RailMediaPanel railMedia;
    private final List<RailPanel> railPanels = new ArrayList<>();
    private boolean railPanelsLoaded;
    private final Context storage;
    private PanelSettings.Appearance appearance = PanelSettings.defaultAppearance();
    private TileLayout.Span folderSpan = TileLayout.Span.SMALL;
    private boolean lockScreenActions;
    private final TileGrid grid;
    private final NativeWidgets.SliderPair sliderPair;
    private final SharedPreferences settings;
    private final KeyguardManager keyguard;
    private final Rect box = new Rect();
    private final ViewTreeObserver observer;
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsListener;
    private final Runnable applySettings = this::loadSetting;
    private final Runnable retryShadeTheme = this::refreshShadeTheme;
    private int shadeThemeRetries;
    private final ViewGroup.MarginLayoutParams mountParams;
    private final int swipeOverflowTag;
    private Map<String, Entry> entries = Map.of();
    private Object lastState;
    private NativePluginTile localDevice;
    private final Set<Class<?>> skippedTileTypes = new HashSet<>();
    private boolean active;
    // The ONextBox "tile names" switch (the stock ColorOS name setting no longer decides).
    private boolean tileNames = true;
    private boolean stockTileSize;
    private boolean stockEditing;
    private boolean closed;
    private boolean landscape;
    private String lastGridStatus;
    private boolean enabled;
    private float openingCascade = 1;
    private boolean animationBound;
    private boolean swipeBound;
    private boolean verticalActive;
    private final List<PanelAnimation.RowPose> nativeRows = new ArrayList<>();
    private int normalTop;
    private int originalPersonalAccessibility, originalOtherAccessibility;
    private int personalVisibility, otherVisibility, landscapeOtherVisibility, indicatorVisibility;
    private int indicatorDotsVisibility, bottomIndicatorVisibility;
    private int landscapeOtherAccessibility;
    private boolean originalClipChildren;
    private boolean originalClipPadding, nativeHorizontalSwipe;

    PanelSession(Api api, Object controller, FrameLayout root, SharedPreferences settings)
            throws ReflectiveOperationException {
        this.api = api;
        this.controller = controller;
        this.root = root;
        stub = api.stub.get(controller);
        Object personalController = api.personalComponent.get(controller);
        personalMotion = api.animation.personalDelegate.get(personalController);
        otherMotion = api.animation.otherDelegate.get(api.otherComponent.get(controller));
        tilePanel = (ViewGroup) api.tilePanel.get(controller);
        personal = (View) api.personal.get(controller);
        other = (View) api.other.get(controller);
        landscapeOther = api.landscapeOther == null ? null : (View) api.landscapeOther.get(controller);
        swipeOverflowTag = other.getResources().getIdentifier(PanelAnimation.SWIPE_OVERFLOW_TAG,
                "id", "com.android.systemui");
        indicator = (View) api.indicator.get(controller);
        indicatorDots = findStockView(indicator, "qs_page_indicator");
        bottomIndicator = findStockView(root, "bottom_page_indicator");
        model = api.viewModel.get(personalController);
        Context context = root.getContext();
        sliderPair = NativeWidgets.SliderPair.create(api.widgets, other.getContext(), model);
        keyguard = context.getSystemService(KeyguardManager.class);
        storage = context.createDeviceProtectedStorageContext();
        this.settings = settings;
        gridPreferences = new GridPreferences(storage.getSharedPreferences(
                "immo.controlcentre.systemui", Context.MODE_PRIVATE));
        grid = new TileGrid(context, gridPreferences, this::remove, api.resize, api.reflow,
                api.reflow == null ? null : api.reflow.animator(personalController),
                this::isLockScreenShowing, this::requestUnlock, api.controller.getClassLoader(), root);
        scroll = new TileGrid.Pager(context);
        scroll.panelChanged = () -> {
            updateStockAddButton();
            if (active && !closed) refreshPluginCards(stockEditing);
        };
        scroll.panelTargeted = target -> {
            if (active && !closed && railMounted) refreshPluginCards(stockEditing, target);
        };
        scroll.setStockSettingsButton(findStockView(root, "quicksettings_settings_button"));
        scroll.setId(View.generateViewId());
        scroll.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        rail = new PageRail(context, scroll, new RailHost());
        railParams = new FrameLayout.LayoutParams(dp(PageRail.widthDp()), 0);
        scroll.setPageScrollListener(rail::onPageScroll);
        mountParams = (ViewGroup.MarginLayoutParams) api.mountLayout.newInstance(0, 0);
        api.mountLeft.setInt(mountParams, 0);
        api.mountRight.setInt(mountParams, 0);
        api.mountTop.setInt(mountParams, 0);
        settingsListener = (preferences, key) -> {
            if (key == null || PanelSettings.ENABLED.equals(key) || PanelSettings.CASCADE.equals(key)
                    || PanelSettings.APPEARANCE.equals(key) || PanelSettings.WIDE_FOLDERS.equals(key)
                    || PanelSettings.FOLDER_TILE_SIZE.equals(key)
                    || PanelSettings.LOCK_SCREEN_ACTIONS.equals(key)
                    || PanelSettings.TILE_NAMES.equals(key) || PanelSettings.STOCK_TILE_SIZE.equals(key)
                    || PanelSettings.PAGE_RAIL.equals(key)
                    || PanelSettings.PAGE_RAIL_ICONS.equals(key) || PanelSettings.isStockCornerKey(key)
                    || PanelSettings.SHADE_THEME.equals(key)) {
                root.post(applySettings);
            }
        };
        settings.registerOnSharedPreferenceChangeListener(settingsListener);
        observer = root.getViewTreeObserver();
        observer.addOnPreDrawListener(this);
        loadSetting();
    }

    void refreshTileMaterials() {
        if (closed) return;
        grid.refreshTileMaterials();
        for (RailPanel panel : railPanels) panel.refreshTileMaterials();
    }

    private void loadSetting() {
        if (closed) return;
        try {
            enabled = settings.getBoolean(PanelSettings.ENABLED, false);
            openingCascade = Math.max(0, Math.min(200, settings.getInt(PanelSettings.CASCADE, 100))) / 100f;
            PanelSettings.Appearance previousAppearance = appearance;
            appearance = PanelSettings.readAppearanceWithStockCorners(settings);
            if (!appearance.equals(previousAppearance)) {
                com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                        "Grid tile corners (x/900, -1 = system): " + appearance.radii(), null);
            }
            folderSpan = PanelSettings.readFolderSpan(settings);
            lockScreenActions = settings.getBoolean(PanelSettings.LOCK_SCREEN_ACTIONS, false);
            shadeThemeRetries = 0;
            refreshShadeTheme();
            grid.setAppearance(appearance);
            grid.setFolderSpan(folderSpan);
            tileNames = settings.getBoolean(PanelSettings.TILE_NAMES, true);
            stockTileSize = settings.getBoolean(PanelSettings.STOCK_TILE_SIZE, false);
            railEnabled = settings.getBoolean(PanelSettings.PAGE_RAIL, false);
            rail.setIcons(PanelSettings.readRailIcons(settings));
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to read the grid setting", error);
        }
        if (!enabled) deactivate();
        root.invalidate();
    }

    /** Applies the control centre theme to SystemUI's QS palette; retried while SystemUI's repositories attach. */
    void refreshShadeTheme() {
        if (closed || api.shadeTheme == null) return;
        root.removeCallbacks(retryShadeTheme);
        if (api.shadeTheme.refresh(root.getResources().getConfiguration())) {
            root.post(this::refreshTileMaterials);
        } else if (api.shadeTheme.awaitingApply() && shadeThemeRetries++ < 10) {
            root.postDelayed(retryShadeTheme, 125);
        }
    }

    @Override public boolean onPreDraw() {
        if (closed) return true;
        try {
            // Back gesture or swipe-up: close an expanded folder together with the panel.
            boolean closingNow = api.closing.getBoolean(controller);
            if (closingNow) {
                grid.collapseFolderForPanelClose(!api.editing.getBoolean(controller));
            }
            String blocked = null;
            if (!enabled) blocked = "disabled in remote preferences";
            else if (isLockScreenShowing() && api.unlockFromQuickSettings == null) {
                blocked = "stock panel on secure lock screen";
            }
            else if (api.disabled.getBoolean(controller)) blocked = "quick settings disabled by SystemUI";
            else if (Boolean.TRUE.equals(api.flowValue.invoke(api.specialMode.invoke(api.specialModeProvider)))) {
                blocked = "super power saving";
            }
            if (blocked != null) {
                reportGridStatus(blocked);
                deactivate();
                return true;
            }
            boolean landscapeNow = root.getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
            if (landscape != landscapeNow) {
                // Turning the phone keeps the rail panel that was open (media or an extra panel), not the main one.
                View openPanel = railMounted && scroll.showsPanelView() ? scroll.viewOfPanel(scroll.currentPanel()) : null;
                keepMediaPanel = openPanel != null && openPanel == railMedia;
                keepExtraPanel = -1;
                for (int i = 0; i < railPanels.size(); i++) if (railPanels.get(i) == openPanel) keepExtraPanel = i;
                deactivate();
                normalTop = 0;
                landscape = landscapeNow;
                grid.setProfile(landscape ? TileLayout.landscape() : TileLayout.portrait(stockTileSize));
                scroll.resetPosition();
            }
            grid.setStockSize(stockTileSize);
            Object state = api.normalState.invoke(model);
            if (state != lastState) {
                readTiles(state);
                lastState = state;
            }
            if (!grid.hasTiles() || (sliderPair != null && sliderPair.failed())) {
                reportGridStatus(grid.hasTiles() ? "grouped sliders failed to initialize" : "no supported tiles");
                deactivate();
                return true;
            }

            boolean editing = api.editing.getBoolean(controller);
            stockEditing = editing;
            boolean adding = api.adding.getBoolean(controller);
            trackCatalogPanel(adding);
            boolean resting = (boolean) api.fullyExpanded.invoke(controller)
                    && !api.tracking.getBoolean(controller) && !api.closing.getBoolean(controller);
            boolean horizontalSwipe = nativeHorizontalSwipe
                    || swipeOverflowTag != 0 && Boolean.TRUE.equals(other.getTag(swipeOverflowTag));
            scroll.setHorizontalSwipe(horizontalSwipe);
            for (RailPanel panel : railPanels) panel.setHorizontalSwipe(horizontalSwipe);
            int panelTop = topWithinRoot(tilePanel);
            int top = landscape ? landscapeTop() - panelTop
                    : Math.min(topWithinRoot(personal), topWithinRoot(other)) - panelTop;
            if (resting && !editing && top > 0) normalTop = top;
            if (normalTop > 0) top = normalTop;
            int bottom = Math.min(tilePanel.getHeight() - tilePanel.getPaddingBottom(),
                    root.getHeight() - panelTop - dp(landscape ? 12 : 28));
            if (top < 0 || bottom - top < dp(80)) {
                reportGridStatus("waiting for panel bounds, top=" + top + ", bottom=" + bottom);
                if (!horizontalSwipe) deactivate();
                return true;
            }
            int width = Math.min(root.getWidth() - (landscape ? 0 : 2 * dp(32)),
                    tilePanel.getWidth() - tilePanel.getPaddingLeft() - tilePanel.getPaddingRight());
            if (width <= 0) {
                reportGridStatus("waiting for a nonzero panel width");
                return true;
            }
            int topMargin = Math.max(0, top - tilePanel.getPaddingTop());
            int viewportHeight = bottom - top;
            // Match the native panel's drawing area while measuring rows inside the resting insets.
            int drawingHeight = Math.max(viewportHeight, root.getHeight() - panelTop - top);
            scroll.setViewportHeight(viewportHeight);
            if (mountParams.topMargin != topMargin || mountParams.height != drawingHeight
                    || mountParams.width != width) {
                mountParams.topMargin = topMargin;
                mountParams.height = drawingHeight;
                mountParams.width = width;
                if (active) scroll.setLayoutParams(mountParams);
            }
            boolean locked = isLockScreenShowing();
            scroll.setCatalogOpen(adding);
            grid.setLockScreenActions(lockScreenActions);
            grid.setLocked(locked);
            grid.setTileNames(tileNames);
            grid.setEditing(editing && !adding && !landscape && !locked);
            activate();
            // Rows first (immo order): updateRail applies the fade they set this frame.
            grid.setListening(root.isShown() && tilePanel.isShown());
            if (root.isShown()) mirrorVerticalRows(editing, resting);
            updateRail(adding, horizontalSwipe, editing, locked);
            refreshPluginCards(editing);
            reportGridStatus(locked ? "active on lock screen" : "active");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w(ControlCentreModule.TAG, "Switching back to the stock panel", error);
            close();
        }
        return true;
    }

    private void reportGridStatus(String status) {
        if (status.equals(lastGridStatus)) return;
        lastGridStatus = status;
        Log.i(ControlCentreModule.TAG, "Grid status: " + status);
    }

    private boolean isLockScreenShowing() {
        return keyguard.isKeyguardLocked() || keyguard.isDeviceLocked();
    }

    private void requestUnlock() {
        if (!active || closed || !isLockScreenShowing() || api.unlockFromQuickSettings == null) return;
        try {
            // The user can choose the action again after unlocking.
            api.unlockFromQuickSettings.invoke(stub, (Runnable) () -> {});
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to request the stock unlock screen", error);
        }
    }

    private int topWithinRoot(View view) {
        box.set(0, 0, view.getWidth(), view.getHeight());
        root.offsetDescendantRectToMyCoords(view, box);
        return box.top;
    }

    private int landscapeTop() {
        int top = topWithinRoot(personal);
        if (other.getVisibility() != View.GONE && other.getHeight() > 0) {
            top = Math.min(top, topWithinRoot(other));
        }
        if (landscapeOther != null && landscapeOther.getVisibility() != View.GONE && landscapeOther.getHeight() > 0) {
            top = Math.min(top, topWithinRoot(landscapeOther));
        }
        return top;
    }

    private int dp(int value) {
        return Math.round(root.getResources().getDisplayMetrics().density * value);
    }

    private static View findStockView(View parent, String name) {
        int id = parent.getResources().getIdentifier(name, "id", "com.android.systemui");
        return id == 0 ? null : parent.findViewById(id);
    }

    boolean hasSwipeTargets(Object owner) {
        return owner == controller && active && enabled;
    }

    View dialogAnchor(View stock, String spec) {
        if (!active || !enabled || !root.isShown() || stock.getRootView() != root.getRootView()) return null;
        // An extra rail panel is drawn in place of the main grid, whose views still count as shown. A tile that is on
        // both has to open from, and close to, the one the user sees: with the main grid's tile the window shrank to
        // an empty spot, and that tile stayed blank on the main grid afterwards.
        View shownPanel = railMounted && scroll.showsPanelView() ? scroll.viewOfPanel(scroll.currentPanel()) : null;
        View anchor = shownPanel instanceof RailPanel panel ? panel.dialogAnchor(spec)
                : shownPanel != null ? null : grid.dialogAnchor(spec);
        catalogLog("Tile detail: " + spec + " anchored to " + (shownPanel instanceof RailPanel ? "the extra panel"
                : shownPanel != null ? "the media panel" : "the main grid") + (anchor == null ? " (no tile found)" : ""));
        return anchor;
    }

    Object controller() { return controller; }

    boolean usePersonalCatalog() {
        return enabled && active && !landscape && !isLockScreenShowing()
                && api.pluginTiles != null && api.pluginTiles.supportsRecommended();
    }

    boolean usesUnifiedCatalog(Object owner) throws IllegalAccessException {
        return owner == model && active && enabled && api.adding.getBoolean(controller);
    }

    /** Extra rail panel (0-based) the stock catalog was opened from, or -1 for the main panel. */
    private int catalogPanel = -1;
    private boolean wasAdding;

    /**
     * Mounts the stock plug-in cards of the main grid and of every rail panel. One stock plug-in (My Devices) may
     * have a card on the main panel and on an extra panel, and its size is the plug-in's own: the panel on screen
     * sizes it, or a 2x1 card shows the 4x1 layout of the other one, cut off square.
     */
    private void refreshPluginCards(boolean editing) {
        refreshPluginCards(editing, railMounted && (scroll.showsPanelView() || scroll.switchingPanels())
                ? scroll.viewOfPanel(scroll.targetPanel()) : null);
    }

    /** As above, with {@code shownPanel} (null: the main grid) sizing the shared plug-in cards. */
    private void refreshPluginCards(boolean editing, View shownPanel) {
        boolean mounted = root.isShown() && tilePanel.isShown();
        grid.refreshPluginHosts(mounted, editing, shownPanel == null);
        // A rail panel's plug-in cards (My Devices) are mounted the same way, or they stay blank.
        for (RailPanel panel : railPanels) panel.refreshPluginHosts(mounted, editing, shownPanel == panel);
    }

    /** Remembers which extra panel the stock catalog was opened from, and shows it again afterwards. */
    private void trackCatalogPanel(boolean adding) {
        if (adding == wasAdding) return;
        wasAdding = adding;
        if (adding) {
            catalogPanel = -1;
            if (railMounted) {
                View shown = scroll.viewOfPanel(scroll.currentPanel());
                for (int i = 0; i < railPanels.size(); i++) if (railPanels.get(i) == shown) catalogPanel = i;
            }
            if (catalogPanel >= 0) {
                catalogLog("Rail catalog: adding to extra panel " + catalogPanel);
                startCatalogMarks();
                // Once the catalog has loaded, log its model to find what greys out the main panel's tiles.
                root.postDelayed(() -> {
                    if (!closed) CatalogDiag.dumpOnce(model);
                }, 800);
                root.postDelayed(() -> {
                    if (!closed) CatalogDiag.dumpCatalog(root, model);
                }, 1500);
            }
        } else if (catalogPanel >= 0) {
            stopCatalogMarks();
            int panel = catalogPanel;
            catalogPanel = -1;
            root.post(() -> {
                if (closed || panel >= railPanels.size()) return;
                // By the panel's view, not its index: the index is only known once the edit-mode grid settles.
                catalogLog("Rail catalog: closed, back to extra panel " + panel);
                scroll.showViewAfterLayout(railPanels.get(panel));
            });
        }
    }

    // ---- Catalog marks per panel ----
    //
    // The stock catalog darkens the tiles the main panel has. Opened from an extra panel, that panel's own tiles
    // must be the dark ones instead. The catalog's entries are matched by their tile spec (the list item's bound
    // data), else by their tile name; a tile only the main
    // panel has is shown bright and, when tapped, added to the extra panel directly (the stock catalog would
    // refuse it as already added).

    private android.view.ViewTreeObserver.OnPreDrawListener catalogMarker;
    private android.view.ViewTreeObserver catalogObserver;
    private final Map<View, Float> markedItems = new java.util.HashMap<>();
    private final Map<View, Boolean> markedParts = new java.util.HashMap<>();
    private final Map<String, String> mainByLabel = new java.util.HashMap<>();
    private final java.util.Set<String> panelLabels = new java.util.HashSet<>();
    private final java.util.Set<String> mainSpecs = new java.util.HashSet<>();
    private final java.util.Set<String> panelSpecs = new java.util.HashSet<>();
    private long lastMarks;
    private final Runnable lateMarks = new Runnable() {
        @Override public void run() {
            if (catalogMarker == null || closed) return;
            lastMarks = android.os.SystemClock.uptimeMillis();
            markCatalog(root.getRootView());
        }
    };
    private boolean loggedSpecMatch;
    private final java.util.Set<String> loggedEntries = new java.util.HashSet<>();

    private void catalogLog(String message) {
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                message + " [session " + Integer.toHexString(System.identityHashCode(this)) + "]", null);
    }

    private void startCatalogMarks() {
        stopCatalogMarks();
        mainByLabel.clear();
        panelLabels.clear();
        mainSpecs.clear();
        panelSpecs.clear();
        loggedSpecMatch = false;
        loggedEntries.clear();
        mainSpecs.addAll(stockTiles().keySet());
        if (syncRailPanels()) {
            Map<String, NativeTile> stock = railTiles();
            for (RailPanel panel : railPanels) panel.refresh(stock);
        }
        if (catalogPanel < railPanels.size()) panelSpecs.addAll(railPanels.get(catalogPanel).ids());
        catalogLog("Rail catalog: panel " + catalogPanel + " has " + panelSpecs + ", main has " + mainSpecs);
        for (var entry : stockTiles().entrySet()) {
            for (CharSequence label : entry.getValue().catalogLabels()) mainByLabel.putIfAbsent(label.toString(), entry.getKey());
        }
        if (catalogPanel < railPanels.size()) {
            Map<String, NativeTile> pool = railTiles();
            for (String id : railPanels.get(catalogPanel).ids()) {
                NativeTile tile = pool.get(id);
                if (tile != null) for (CharSequence label : tile.catalogLabels()) panelLabels.add(label.toString());
            }
        }
        catalogObserver = root.getRootView().getViewTreeObserver();
        catalogMarker = () -> {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastMarks > 120) {
                lastMarks = now;
                markCatalog(root.getRootView());
            } else {
                // A skipped frame may be the last one (the list just stopped scrolling or bound new entries):
                // mark once more after it, or new entries stay unmarked until the next tap redraws them.
                root.removeCallbacks(lateMarks);
                root.postDelayed(lateMarks, 130);
            }
            return true;
        };
        catalogObserver.addOnPreDrawListener(catalogMarker);
        catalogSession = this;
    }

    private void stopCatalogMarks() {
        if (catalogObserver != null && catalogObserver.isAlive() && catalogMarker != null) {
            catalogObserver.removeOnPreDrawListener(catalogMarker);
        }
        catalogObserver = null;
        catalogMarker = null;
        root.removeCallbacks(lateMarks);
        for (var entry : markedItems.entrySet()) {
            entry.getKey().setAlpha(entry.getValue());
            entry.getKey().setOnTouchListener(null);
        }
        markedItems.clear();
        for (View part : markedParts.keySet()) part.setOnTouchListener(null);
        markedParts.clear();
        unhookCatalogLists();
        if (catalogSession == this) catalogSession = null;
        classDownList = null;
        classDownChild[0] = null;
    }

    private void markCatalog(View view) {
        if (view == scroll || view == rail || view == personal || view == other || view == landscapeOther
                || view.getVisibility() != View.VISIBLE) return;
        // First by the entry's own tile spec (the list item's bound data), so names that differ or repeat,
        // or hidden names, don't matter. The tile name is the fallback when no spec can be read.
        String spec = listItemSpec(view);
        if (spec != null) {
            if (!loggedSpecMatch) {
                loggedSpecMatch = true;
                com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                        "Rail catalog: entries matched by spec (" + spec + ")", null);
            }
            boolean inPanel = panelSpecs.contains(spec);
            if (inPanel || mainSpecs.contains(spec)) markItem(view, inPanel, inPanel ? null : spec);
            else unmarkItem(view);
            if (loggedEntries.add(spec)) catalogLog("Rail catalog: entry " + spec + (inPanel ? " in panel"
                    : mainSpecs.contains(spec) ? " main only" : " in neither"));
            return;
        }
        if (view instanceof android.widget.TextView text && text.getText() != null) {
            String label = text.getText().toString();
            boolean inPanel = panelLabels.contains(label);
            String mainSpec = mainByLabel.get(label);
            if (inPanel || mainSpec != null) markItem(catalogItem(text), inPanel, inPanel ? null : mainSpec);
            else unmarkItem(catalogItem(text));
            if (!label.isEmpty() && loggedEntries.size() < 200 && loggedEntries.add("label:" + label)) catalogLog("Rail catalog: label '" + label + "'"
                    + (inPanel ? " in panel" : mainSpec != null ? " main only (" + mainSpec + ")" : " unmatched"));
            return;
        }
        if (view instanceof ViewGroup group) {
            if (group.getClass().getName().contains("RecyclerView")) {
                boolean list = isList(group);
                if (loggedEntries.add("list:" + System.identityHashCode(group))) {
                    catalogLog("Rail catalog: list " + group.getClass().getName() + " id=" + viewIdName(group)
                            + " isList=" + list);
                }
                hookListClass(group);
            }
            if (isList(group)) hookCatalogList(group);
            for (int i = 0; i < group.getChildCount(); i++) markCatalog(group.getChildAt(i));
        }
    }

    // ---- Catalog taps, taken at the list itself ----
    //
    // A tap on an entry's own view can be lost: the stock list rebinds entries and sets its own touch handling,
    // and a main-panel tile's entry is disabled, so the stock catalog refuses it. An item touch listener on the
    // list sees every touch before the entries do, whatever the entries are doing.

    private final Map<ViewGroup, Object> hookedLists = new java.util.HashMap<>();

    private void hookCatalogList(ViewGroup list) {
        if (hookedLists.containsKey(list)) return;
        try {
            Class<?> listenerType = null;
            Method add = null;
            // By the method, not by class names: SystemUI may rename the androidx list classes.
            for (Method method : list.getClass().getMethods()) {
                if (method.getName().equals("addOnItemTouchListener") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0].isInterface()) {
                    add = method;
                    listenerType = method.getParameterTypes()[0];
                }
            }
            if (listenerType == null) {
                hookedLists.put(list, null);
                catalogLog("Rail catalog: list has no addOnItemTouchListener");
                return;
            }
            float[] down = new float[2];
            View[] downChild = new View[1];
            Object listener = java.lang.reflect.Proxy.newProxyInstance(listenerType.getClassLoader(),
                    new Class<?>[]{listenerType}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "onInterceptTouchEvent" -> {
                                return catalogListTouch((ViewGroup) args[0], (android.view.MotionEvent) args[1], down, downChild);
                            }
                            case "hashCode" -> { return System.identityHashCode(proxy); }
                            case "equals" -> { return proxy == args[0]; }
                            case "toString" -> { return "RailCatalogTouch"; }
                            default -> { return null; }
                        }
                    });
            add.invoke(list, listener);
            hookedLists.put(list, listener);
            catalogLog("Rail catalog: watching taps on list " + list.getClass().getSimpleName());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            hookedLists.put(list, null);
            catalogLog("Rail catalog: list taps unavailable: " + unavailable);
        }
    }

    // ---- Catalog taps, taken by the list class itself ----
    //
    // A second way in, for when the item touch listener above never gets added or called: the list's own
    // onInterceptTouchEvent (androidx RecyclerView), hooked once per class. It sees every touch on the list before
    // its entries do, and only acts while a catalog opened from an extra panel is on screen.

    private static final java.util.Set<Class<?>> hookedListClasses = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile PanelSession catalogSession;
    private final float[] classDown = new float[2];
    private final View[] classDownChild = new View[1];
    private ViewGroup classDownList;

    private void hookListClass(ViewGroup list) {
        Class<?> base = null;
        StringBuilder classes = new StringBuilder();
        for (Class<?> type = list.getClass(); type != null && base == null; type = type.getSuperclass()) {
            classes.append(type.getName()).append(" < ");
            // SystemUI may rename androidx RecyclerView: the list class right under ViewGroup is the one.
            if (type.getName().equals("androidx.recyclerview.widget.RecyclerView")
                    || type.getSuperclass() == ViewGroup.class) base = type;
        }
        if (base == null) {
            if (hookedListClasses.add(list.getClass())) catalogLog("Rail catalog: no list base class in " + classes);
            return;
        }
        if (!hookedListClasses.add(base)) return;
        catalogLog("Rail catalog: list classes " + classes);
        try {
            Method intercept = base.getDeclaredMethod("onInterceptTouchEvent", android.view.MotionEvent.class);
            intercept.setAccessible(true);
            com.mi.onextbox.lsp.compat.ModernHotReloadSession.INSTANCE.install(intercept, chain -> {
                PanelSession session = catalogSession;
                if (session != null && chain.getThisObject() instanceof ViewGroup view
                        && chain.getArg(0) instanceof android.view.MotionEvent event) {
                    try {
                        if (session.catalogClassTouch(view, event)) return true;
                    } catch (RuntimeException failed) {
                        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG,
                                "Rail catalog: list tap failed", failed);
                    }
                }
                return chain.proceed();
            });
            catalogLog("Rail catalog: hooked taps of list class " + base.getName() + " (" + list.getClass().getName() + ")");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            catalogLog("Rail catalog: list class taps unavailable: " + unavailable);
        }
    }

    private boolean catalogClassTouch(ViewGroup list, android.view.MotionEvent event) {
        if (catalogPanel < 0 || closed || !isCatalogList(list)) return false;
        if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) classDownList = list;
        else if (list != classDownList) return false;
        boolean taken = catalogListTouch(list, event, classDown, classDownChild);
        if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP && !taken && classDown[0] >= 0) {
            catalogLog("Rail catalog: list tap left to the catalog");
        }
        return taken;
    }

    /** The stock catalog's tile list (all_tile_rv), not some other list on screen. */
    private static boolean isCatalogList(ViewGroup list) {
        String id = viewIdName(list);
        if (id != null) return id.equals("all_tile_rv");
        try {
            Object adapter = ReflectCache.call(list, "getAdapter");
            return adapter != null && adapter.getClass().getSimpleName().equals("PreviewTileAdapter");
        } catch (ReflectiveOperationException | RuntimeException unknown) {
            return false;
        }
    }

    private static String viewIdName(View view) {
        if (view.getId() == View.NO_ID) return null;
        try {
            return view.getResources().getResourceEntryName(view.getId());
        } catch (RuntimeException noName) {
            return null;
        }
    }

    private boolean catalogListTouch(ViewGroup list, android.view.MotionEvent event, float[] down, View[] downChild) {
        if (catalogPanel < 0) return false;
        switch (event.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN -> {
                down[0] = event.getX();
                down[1] = event.getY();
                downChild[0] = childUnder(list, event.getX(), event.getY());
                return false;
            }
            case android.view.MotionEvent.ACTION_UP -> {
                View child = downChild[0];
                downChild[0] = null;
                if (child == null || Math.hypot(event.getX() - down[0], event.getY() - down[1]) >= dp(12)) return false;
                if (childUnder(list, event.getX(), event.getY()) != child) return false;
                String spec = listItemSpec(child);
                String label = entryLabel(child);
                boolean inPanel = spec != null ? panelSpecs.contains(spec) : label != null && panelLabels.contains(label);
                String mainSpec = spec != null ? (mainSpecs.contains(spec) ? spec : null)
                        : label == null ? null : mainByLabel.get(label);
                if (inPanel) {
                    catalogLog("Rail catalog: tap '" + label + "' already in panel");
                    return true;
                }
                if (mainSpec == null) return false;
                catalogLog("Rail catalog: tap '" + label + "' adds main-panel tile " + mainSpec);
                catalogHaptic(child);
                addSpecToRailPanel(mainSpec);
                return true;
            }
            case android.view.MotionEvent.ACTION_CANCEL -> downChild[0] = null;
            default -> { }
        }
        return false;
    }

    private static View childUnder(ViewGroup list, float x, float y) {
        for (int i = list.getChildCount() - 1; i >= 0; i--) {
            View child = list.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            float left = child.getX(), top = child.getY();
            if (x >= left && x < left + child.getWidth() && y >= top && y < top + child.getHeight()) return child;
        }
        return null;
    }

    /** The tile name shown in a catalog entry: its first non-empty text. */
    private static String entryLabel(View view) {
        if (view instanceof android.widget.TextView text && text.getText() != null && text.getText().length() > 0) {
            return text.getText().toString();
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                String label = entryLabel(group.getChildAt(i));
                if (label != null) return label;
            }
        }
        return null;
    }

    private void unhookCatalogLists() {
        for (var entry : hookedLists.entrySet()) {
            if (entry.getValue() == null) continue;
            try {
                for (Method method : entry.getKey().getClass().getMethods()) {
                    if (method.getName().equals("removeOnItemTouchListener") && method.getParameterCount() == 1) {
                        method.invoke(entry.getKey(), entry.getValue());
                        break;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // The list is gone with the catalog.
            }
        }
        hookedLists.clear();
    }

    /** The tile spec of a catalog list entry, read from its RecyclerView view holder's bound data, or null. */
    private String listItemSpec(View view) {
        if (!(view.getParent() instanceof ViewGroup list)) return null;
        Object holder;
        try {
            Method childHolder = ReflectCache.method(list.getClass(), "getChildViewHolder", View.class);
            if (childHolder == null) return null;
            holder = childHolder.invoke(list, view);
        } catch (ReflectiveOperationException | RuntimeException notAList) {
            return null;
        }
        if (holder == null) return null;
        for (Class<?> type = holder.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            if (type.getName().endsWith("RecyclerView$ViewHolder")) break;
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                try {
                    field.setAccessible(true);
                    Object value = field.get(holder);
                    if (value == null || value instanceof View || value instanceof CharSequence) continue;
                    // The holder's bound data is a GridData around the tile preview (seen in the catalog dump).
                    if (value.getClass().getSimpleName().equals("GridData")) {
                        try {
                            Object inner = ReflectCache.call(value, "getData");
                            if (inner != null) value = inner;
                        } catch (ReflectiveOperationException | RuntimeException noData) {
                            // Read the wrapper itself.
                        }
                    }
                    String spec = catalogSpec(value);
                    if (spec != null && (mainSpecs.contains(spec) || panelSpecs.contains(spec) || spec.startsWith("custom("))) return spec;
                } catch (ReflectiveOperationException | RuntimeException unreadable) {
                    // Next field.
                }
            }
        }
        return null;
    }

    /** The catalog entry around a tile name: its nearest small clickable ancestor, else the name's parent. */
    private View catalogItem(View label) {
        // The whole list entry (icon and name), when it is a list's own child and no wider than half the screen.
        View walk = label;
        for (int depth = 0; depth < 8 && walk.getParent() instanceof ViewGroup parent; depth++) {
            if (isList(parent)) {
                if (walk.getWidth() <= root.getWidth() / 2) return walk;
                break;
            }
            walk = parent;
        }
        View item = label.getParent() instanceof View parent ? parent : label;
        walk = label;
        for (int depth = 0; depth < 4 && walk.getParent() instanceof View parent; depth++) {
            walk = parent;
            if (walk.getWidth() > root.getWidth() / 2) break;
            if (walk.isClickable()) return walk;
        }
        return item;
    }

    private static boolean isList(ViewGroup view) {
        return ReflectCache.method(view.getClass(), "getChildViewHolder", View.class) != null;
    }

    /** A list entry reused for another tile loses the marks and tap handling of the tile it showed before. */
    private void unmarkItem(View item) {
        Float alpha = markedItems.remove(item);
        if (alpha == null) return;
        item.setAlpha(alpha);
        item.setOnTouchListener(null);
        for (View part : clickableParts(item, new ArrayList<>(), 0)) {
            if (markedParts.remove(part) != null) part.setOnTouchListener(null);
        }
    }

    private void markItem(View item, boolean dark, String addSpec) {
        markedItems.putIfAbsent(item, item.getAlpha());
        // A clickable part inside the entry (its icon) would take the touch first and reach the stock catalog,
        // which refuses a main-panel tile: give every such part the same handling.
        for (View part : clickableParts(item, new ArrayList<>(), 0)) {
            markedParts.putIfAbsent(part, Boolean.TRUE);
            markTouch(part, dark, addSpec);
        }
        markTouch(item, dark, addSpec);
        // The stock darkening sits on the name and icon: undo it there, and darken the entry as a whole.
        undim(item, 0);
        item.setAlpha(dark ? .38f : 1f);
    }

    private void markTouch(View item, boolean dark, String addSpec) {
        if (dark) {
            // Already in this panel: a tap does nothing, like a stock darkened entry.
            item.setOnTouchListener((v, event) -> true);
        } else if (addSpec != null) {
            float[] down = new float[2];
            item.setOnTouchListener((v, event) -> {
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN -> {
                        down[0] = event.getRawX();
                        down[1] = event.getRawY();
                        v.setPressed(true);
                    }
                    case android.view.MotionEvent.ACTION_UP -> {
                        v.setPressed(false);
                        if (Math.hypot(event.getRawX() - down[0], event.getRawY() - down[1]) < dp(12)) {
                            catalogHaptic(v);
                            addSpecToRailPanel(addSpec);
                        }
                    }
                    case android.view.MotionEvent.ACTION_CANCEL -> v.setPressed(false);
                    default -> { }
                }
                // Scrolling the catalog still works: its list takes the gesture over (a cancel) once it moves.
                return true;
            });
        }
    }

    private static List<View> clickableParts(View view, List<View> out, int depth) {
        if (depth > 0 && view.isClickable()) out.add(view);
        if (depth < 6 && view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) clickableParts(group.getChildAt(i), out, depth + 1);
        }
        return out;
    }

    private static void undim(View view, int depth) {
        // The stock catalog greys a main-panel tile out by disabling its icon and name and fading them to 0.4.
        // The icon is often a view of its own (not an ImageView), and its colours follow the enabled state.
        if (depth > 0 && view.getAlpha() < 1) view.setAlpha(1);
        if (!view.isEnabled()) view.setEnabled(true);
        if (view instanceof android.widget.ImageView image && image.getImageAlpha() < 255) image.setImageAlpha(255);
        if (depth < 6 && view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) undim(group.getChildAt(i), depth + 1);
        }
    }

    /**
     * The tap feedback when a tile is added to an extra panel: a key click, whatever the view's own haptic setting
     * (catalog entries may have it off). CONFIRM, used before, gave no vibration on 리노's ColorOS build.
     */
    private void catalogHaptic(View view) {
        boolean done = StockHaptics.perform(view, android.view.HapticFeedbackConstants.VIRTUAL_KEY,
                android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
        if (!done) done = StockHaptics.perform(root, android.view.HapticFeedbackConstants.VIRTUAL_KEY,
                android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
        catalogLog("Rail catalog: haptic " + (done ? "played" : "refused"));
    }

    /** A tile was added to the main panel from the stock catalog: the same tap feedback as on an extra panel. */
    void mainCatalogAdded() {
        catalogLog("Rail catalog: tile added to the main panel");
        catalogHaptic(root);
    }

    /** Adds a tile to the extra panel the catalog was opened from, by its spec. */
    private void addSpecToRailPanel(String spec) {
        if (catalogPanel < 0) return;
        List<List<String>> panels = new ArrayList<>(gridPreferences.railPanels());
        if (catalogPanel >= panels.size()) return;
        List<String> ids = new ArrayList<>(panels.get(catalogPanel));
        if (ids.contains(spec)) return;
        ids.add(spec);
        panels.set(catalogPanel, ids);
        gridPreferences.saveRailPanels(panels);
        if (catalogPanel < railPanels.size()) railPanels.get(catalogPanel).addTile(spec, railTiles());
        NativeTile tile = railTiles().get(spec);
        if (tile != null) for (CharSequence label : tile.catalogLabels()) panelLabels.add(label.toString());
        panelSpecs.add(spec);
        lastMarks = 0;
        root.getRootView().invalidate();
        catalogLog("Rail catalog: added main-panel tile " + spec + " to extra panel " + catalogPanel);
    }

    /** Adds a tile picked in the stock catalog to the extra panel it was opened from. */
    boolean addCatalogTileToRailPanel(Object owner, Object info) throws ReflectiveOperationException {
        if (catalogPanel < 0) return false;
        Object data = api.data.invoke(info);
        String spec = catalogSpec(data);
        catalogLog("Rail catalog: stock tap " + spec + " (" + (data == null ? null : data.getClass().getName())
                + (owner != model ? ", other catalog model" : "") + ")");
        if (owner != model) return false;
        if (spec == null) {
            catalogLog("Rail catalog: no tile spec in " + (data == null ? null : data.getClass()));
            return false;
        }
        List<List<String>> panels = new ArrayList<>(gridPreferences.railPanels());
        if (catalogPanel >= panels.size()) return false;
        List<String> ids = new ArrayList<>(panels.get(catalogPanel));
        if (NativePluginTile.DEVICE_SPEC.equals(spec)) {
            // My Devices comes as 2x1 or 4x1: keep the picked width for this panel's card.
            int width = NativePluginTile.catalogWidth(api.pluginTiles, info);
            catalogLog("Rail catalog: My Devices picked " + width + "x1");
            if (width != 0) {
                new GridPreferences(railLayout(catalogPanel)).setPluginSize(spec,
                        width == 2 ? TileLayout.Span.WIDE : TileLayout.Span.FULL_WIDE);
                if (ids.contains(spec) && catalogPanel < railPanels.size()) {
                    // Picked again in another width: make the card anew in that width.
                    ids.remove(spec);
                    railPanels.get(catalogPanel).syncIds(ids);
                    railPanels.get(catalogPanel).refresh(railTiles());
                }
            }
        }
        if (!ids.contains(spec)) ids.add(spec);
        panels.set(catalogPanel, ids);
        gridPreferences.saveRailPanels(panels);
        if (catalogPanel < railPanels.size()) railPanels.get(catalogPanel).addTile(spec, railTiles());
        catalogLog("Rail catalog: added " + spec + " to extra panel " + catalogPanel
                + (railTiles().containsKey(spec) || RailPanel.specialKeys(spec) != null ? "" : " (no tile could be made for it)"));
        // The stock catalog's own add is taken over here, and with it the stock feedback: give it back.
        catalogHaptic(root);
        NativeTile added = railTiles().get(spec);
        if (added != null) for (CharSequence label : added.catalogLabels()) panelLabels.add(label.toString());
        panelSpecs.add(spec);
        lastMarks = 0;
        return true;
    }

    /** The tile spec of a stock catalog entry (a tile view model or a tile preview). */
    private String catalogSpec(Object data) {
        if (data == null) return null;
        if (api.tileViewModel.isInstance(data)) {
            try {
                return (String) api.spec.invoke(data);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Try the generic accessors below.
            }
        }
        if (data.getClass().getSimpleName().equals("MediaViewModel")) return SystemControls.MEDIA_SPEC;
        for (String name : new String[]{"getSpec", "getTileSpec", "getKey", "getId"}) {
            try {
                java.lang.reflect.Method method = ReflectCache.method(data.getClass(), name);
                if (method == null) continue;
                Object value = method.invoke(data);
                if (value instanceof String text && !text.isEmpty()) return text;
                if (value != null && !(value instanceof Number)) {
                    // A TileSpec object: its own spec string.
                    for (String inner : new String[]{"getSpec", "getTileSpec"}) {
                        try {
                            Object text = ReflectCache.call(value, inner);
                            if (text instanceof String string && !string.isEmpty()) return string;
                        } catch (ReflectiveOperationException ignored) {
                            // Next accessor.
                        }
                    }
                    String text = value.toString();
                    if (!text.isEmpty() && !text.contains("@") && !text.contains("(")) return text;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Next accessor.
            }
        }
        for (String name : new String[]{"spec", "tileSpec"}) {
            try {
                Object value = ControlCentreModule.field(data.getClass(), name).get(data);
                if (value instanceof String text && !text.isEmpty()) return text;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Next field.
            }
        }
        return null;
    }

    boolean addCatalogDevice(Object info) {
        try {
            NativePluginTile source = NativePluginTile.catalogDevice(api.pluginTiles, personal, model, info);
            if (source == null) {
                Log.w(ControlCentreModule.TAG, "My Devices catalog entry has no available stock plug-in");
                return false;
            }
            if (!entries.containsKey(source.id())) {
                gridPreferences.setCatalogDevice(source.defaultSize());
                Log.i(ControlCentreModule.TAG, "Added My Devices to the grid at "
                        + source.defaultSize().columns() + "x" + source.defaultSize().rows());
                localDevice = source;
                lastState = null;
                root.invalidate();
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            Log.w(ControlCentreModule.TAG, "Unable to add My Devices to the grid", unavailable);
            return false;
        }
    }

    boolean wantsGridSwipe(Object owner, MotionEvent event) {
        return (owner == root || owner instanceof ViewGroup parent && isUnder(parent)) && wantsGridSwipe(event);
    }

    boolean wantsGridSwipe(MotionEvent event) {
        return active && (railMounted && !railOutputHidden && rail.ownsGesture(event)
                || grid.hasFolderTouch(event) || scroll.wantsPageSwipe(event) || railPanelWantsSwipe(event)
                || railMediaSlides());
    }

    /** A drag on the media panel's seek or volume bar: neither the shade nor its pager may take it. */
    private boolean railMediaSlides() {
        return railMounted && railMedia != null && railMedia.dragsSlider() && scroll.showsPanelView()
                && scroll.viewOfPanel(scroll.currentPanel()) == railMedia;
    }

    /** The extra rail panel on screen turns its own pages: the stock shade pager must leave that slide alone. */
    private boolean railPanelWantsSwipe(MotionEvent event) {
        if (!railMounted || !scroll.showsPanelView()) return false;
        View shown = scroll.viewOfPanel(scroll.currentPanel());
        if (!(shown instanceof RailPanel panel) || !panel.wantsPageSwipe(event)) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && !loggedRailSwipe) {
            loggedRailSwipe = true;
            catalogLog("Rail: extra panel keeps its sideways slide from the shade pager");
        }
        return true;
    }

    private boolean loggedRailSwipe;

    void setNativeHorizontalSwipe(boolean activeSwipe) {
        nativeHorizontalSwipe = activeSwipe;
        scroll.setHorizontalSwipe(activeSwipe);
    }

    void resetPageWhenCollapsed() throws ReflectiveOperationException {
        if (active && !root.isShown() && (boolean) api.fullyCollapsed.invoke(controller)) {
            scroll.resetPosition();
        }
    }

    private boolean isUnder(ViewGroup ancestor) {
        for (var parent = root.getParent(); parent != null; parent = parent.getParent()) {
            if (parent == ancestor) return true;
        }
        return false;
    }

    PanelAnimation.SwipeTargets horizontalTargets() {
        PanelAnimation.SwipeTargets targets = grid.horizontalTargets(scroll.currentPage());
        if (!swipeBound && !targets.all().isEmpty()) {
            swipeBound = true;
            Log.i(ControlCentreModule.TAG, "Native horizontal swipe bound to " + targets.all().size()
                    + " tiles with " + targets.trailing().size() + " last-row targets");
        }
        if (!railMounted) return targets;
        // As in immo: the rail and a rail panel shown instead of the grid slide with the stock notification and
        // control centre swipe. Before, only the main grid's tiles (off screen then) were given, so an extra panel
        // stood apart from the header and the rail was hidden for the slide.
        List<View> all = new ArrayList<>();
        List<View> trailing = new ArrayList<>();
        View shownPanel = scroll.showsPanelView() ? scroll.viewOfPanel(scroll.currentPanel()) : null;
        PanelAnimation.SwipeTargets panelTiles = shownPanel instanceof RailPanel railPanel
                ? railPanel.horizontalTargets() : null;
        if (panelTiles != null && !panelTiles.all().isEmpty()) {
            // An extra panel's tiles follow the slide as the main grid's tiles do (each on its own, last row grouped).
            all.addAll(panelTiles.all());
            trailing.addAll(panelTiles.trailing());
        } else if (scroll.showsPanelView()) {
            // The media panel: one view, on its own like a tile (no trailing group).
            all.add(scroll);
        } else {
            all.addAll(targets.all());
            trailing.addAll(targets.trailing());
        }
        all.add(rail);
        boolean panelShown = scroll.showsPanelView();
        // String.equals on a nullable field: comparing a nullable Boolean with != unboxed it while still null and
        // threw in the stock swipe hook, so the tiles never followed the slide.
        String moved = panelTiles != null && !panelTiles.all().isEmpty() ? "the extra panel's tiles one by one"
                : panelShown ? "the shown rail panel" : "the main grid tiles";
        if (!moved.equals(swipeLoggedPanel)) {
            swipeLoggedPanel = moved;
            com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                    "Rail swipe: native horizontal swipe moves " + moved
                    + " with the rail (" + all.size() + " targets)", null);
        }
        return new PanelAnimation.SwipeTargets(all, trailing);
    }

    private String swipeLoggedPanel;

    /** 1: under the stock upper (personal) tile panel, 2: under the lower (other) one, 0: neither. */
    int stockPanelOf(View view) {
        for (View current = view; current != null; ) {
            if (current == personal) return 1;
            if (current == other || current == landscapeOther) return 2;
            if (current == root || !(current.getParent() instanceof View parent)) return 0;
            current = parent;
        }
        return 0;
    }

    boolean isStockTile(View view) {
        if (view == personal || view == other || view == landscapeOther) return true;
        for (android.view.ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (parent == personal || parent == other || parent == landscapeOther) return true;
            if (parent == root) return false;
        }
        return false;
    }

    private void mirrorVerticalRows(boolean editing, boolean expanded) throws ReflectiveOperationException {
        if (editing) {
            settleVerticalRows();
            return;
        }
        PanelAnimation animation = api.animation;
        Object animator = animation.animator == null ? animation.animatorFacade.get(controller)
                : animation.animator.invoke(controller);
        Object chain = animation.elementsChain == null ? null : animation.elementsChain.invoke(animator);
        // The native overscroll spring can still hold the rows while the rebound chain is idle.
        boolean atRest = expanded
                && !(boolean) animation.fractionRunning.invoke(animator)
                && (chain == null || !animation.draggingPastEnd.getBoolean(chain)
                && (boolean) animation.isIdle.invoke(animation.springSystem.get(chain)));
        if (atRest && !verticalActive && chain != null) return;
        nativeRows.clear();
        atRest &= readNativeRows(personalMotion, animator, atRest);
        atRest &= readNativeRows(otherMotion, animator, atRest);
        if (atRest) {
            settleVerticalRows();
            return;
        }
        verticalActive = true;
        scroll.setPivotX(scroll.getWidth() / 2f);
        scroll.setPivotY(personal.getPivotY());
        scroll.setScaleX(personal.getScaleX());
        scroll.setScaleY(personal.getScaleY());
        scroll.setTranslationY(personal.getTranslationY());
        // The rail and a rail panel shown instead of the grid fade with the stock rows (immo), not on a timer.
        railVerticalAlpha = 1f;
        for (PanelAnimation.RowPose pose : nativeRows) {
            if (pose != null) {
                railVerticalAlpha = Math.max(0f, Math.min(1f, pose.alpha()));
                break;
            }
        }
        float cascade = api.closing.getBoolean(controller) ? 1 : openingCascade;
        grid.mirrorVerticalRows(nativeRows, cascade);
        // The extra panels and the media panel moved only as a whole (the pager's pose) and stood still while the
        // main panel's rows followed the stock pull and rebound: give them the same row motion.
        for (RailPanel panel : railPanels) panel.mirrorVerticalRows(nativeRows, cascade);
        if (railMedia != null) mirrorMediaPanel(nativeRows);
        scroll.onVerticalPoseChanged();
        if (!animationBound && !nativeRows.isEmpty()) {
            animationBound = true;
            Log.i(ControlCentreModule.TAG, "Native vertical row poses bound to grid");
        }
    }

    /** The media panel is one card: it takes the first stock row's motion, about its top. */
    private void mirrorMediaPanel(List<PanelAnimation.RowPose> rows) {
        PanelAnimation.RowPose pose = PanelAnimation.RowPose.REST;
        for (PanelAnimation.RowPose candidate : rows) {
            if (candidate != null) {
                pose = candidate;
                break;
            }
        }
        railMedia.setPivotX(railMedia.getWidth() / 2f);
        railMedia.setPivotY(0);
        railMedia.setTranslationY(pose.offset());
        railMedia.setScaleX(pose.scale());
        railMedia.setScaleY(pose.scale());
        // Its fade comes from the pager's railVerticalAlpha, so it is not faded a second time here.
        railMedia.setAlpha(1);
    }

    private boolean readNativeRows(Object component, Object animator, boolean checkAtRest)
            throws ReflectiveOperationException {
        PanelAnimation animation = api.animation;
        int count = (int) animation.rowCount.invoke(component);
        boolean atRest = true;
        for (int i = 0; i < count; i++) {
            View row = (View) animation.rowView.invoke(component, i);
            nativeRows.add(PanelAnimation.RowPose.read(row));
            if (checkAtRest && row != null && (animation.isAnimating == null
                    ? Math.abs(row.getTranslationY()) > .5f || Math.abs(row.getScaleY() - 1) > .01f
                    || row.getTransitionAlpha() < .99f
                    : (boolean) animation.isAnimating.invoke(animator, row))) {
                atRest = false;
                checkAtRest = false;
            }
        }
        return atRest;
    }

    private void settleVerticalRows() {
        if (!verticalActive) return;
        verticalActive = false;
        railVerticalAlpha = 1f;
        scroll.setScaleX(1);
        scroll.setScaleY(1);
        scroll.setTranslationY(0);
        grid.settleVerticalRows();
        for (RailPanel panel : railPanels) panel.settleVerticalRows();
        if (railMedia != null) {
            railMedia.setTranslationY(0);
            railMedia.setScaleX(1);
            railMedia.setScaleY(1);
            railMedia.setAlpha(1);
        }
        scroll.onVerticalPoseChanged();
    }

    private void activate() {
        if (!active) {
            originalPersonalAccessibility = personal.getImportantForAccessibility();
            originalOtherAccessibility = other.getImportantForAccessibility();
            personalVisibility = personal.getVisibility();
            otherVisibility = other.getVisibility();
            if (landscape && landscapeOther != null) {
                landscapeOtherVisibility = landscapeOther.getVisibility();
                landscapeOtherAccessibility = landscapeOther.getImportantForAccessibility();
                landscapeOther.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            }
            indicatorVisibility = indicator.getVisibility();
            if (landscape && indicatorDots != null) indicatorDotsVisibility = indicatorDots.getVisibility();
            if (landscape && bottomIndicator != null) bottomIndicatorVisibility = bottomIndicator.getVisibility();
            originalClipChildren = tilePanel.getClipChildren();
            originalClipPadding = tilePanel.getClipToPadding();
            tilePanel.setClipChildren(false);
            tilePanel.setClipToPadding(false);
            tilePanel.addView(scroll, mountParams);
            active = true;
            personal.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            other.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            Log.i(ControlCentreModule.TAG, "Unified tiles mounted in the native panel");
        }
        personalVisibility = hideStock(personal, personalVisibility);
        otherVisibility = hideStock(other, otherVisibility);
        if (landscape && landscapeOther != null) {
            landscapeOtherVisibility = hideStock(landscapeOther, landscapeOtherVisibility);
        }
        indicatorVisibility = hideStock(indicator, indicatorVisibility);
        if (landscape) {
            if (indicatorDots != null) indicatorDotsVisibility = hideStock(indicatorDots, indicatorDotsVisibility);
            if (bottomIndicator != null) bottomIndicatorVisibility = hideStock(bottomIndicator, bottomIndicatorVisibility);
        }
    }

    /**
     * Places the page rail in the gutter right of the grid, level with the grid's viewport. Shown in portrait and
     * landscape with more than one page, and not while the tile catalog is open.
     */
    private void updateRail(boolean adding, boolean horizontalSwipe, boolean editing, boolean locked) {
        // The stock catalog opened from an extra panel keeps that panel behind it (the rail itself hides).
        boolean catalogOverPanel = adding && catalogPanel >= 0;
        // The panel shown behind the catalog takes no touches: a tap on the catalog would otherwise reach the
        // panel's tiles first (removing one with its "−", or swallowing the tap meant for the catalog).
        for (RailPanel panel : railPanels) panel.setTouchesBlocked(catalogOverPanel);
        boolean show = railEnabled && (!adding || catalogOverPanel)
                && scroll.isLaidOut() && scroll.getWidth() > 0;
        if (!show) {
            unmountRail();
            return;
        }
        // The offset subtracts the pager's own horizontal page scroll; add it back for its resting bounds.
        box.set(scroll.getScrollX(), scroll.getScrollY(), scroll.getScrollX() + scroll.getWidth(),
                scroll.getScrollY() + scroll.viewportHeight());
        root.offsetDescendantRectToMyCoords(scroll, box);
        int width = dp(PageRail.widthDp());
        int gutterCenter = (box.right + root.getWidth()) / 2;
        int left = Math.max(0, Math.min(root.getWidth() - width, gutterCenter - dp(PageRail.restMarkDp())));
        int top = box.top;
        int height = Math.max(0, box.height());
        scroll.setStackMode(true);
        // Landscape: the stock full-screen player's size, centred like every other rail panel.
        scroll.setMediaWidth(landscape ? Math.round(root.getWidth() * LANDSCAPE_MEDIA_WIDTH) : 0, 0);
        ensureRailMedia();
        ensureRailPanels();
        if (railMedia != null) {
            // For the odd moment the media panel is the whole screen's size: log every size it takes.
            String size = (landscape ? "landscape" : "portrait") + " panel " + railMedia.getWidth() + "x"
                    + railMedia.getHeight() + ", player " + railMedia.player().getWidth() + "x"
                    + railMedia.player().getHeight() + ", root " + root.getWidth() + "x" + root.getHeight()
                    + ", stock card " + railMedia.usesStockCard();
            if (!size.equals(lastMediaSize)) {
                lastMediaSize = size;
                RailPanel.trace("Rail media size: " + size);
            }
        }
        if (keepMediaPanel && railMedia != null) {
            keepMediaPanel = false;
            scroll.showViewAfterLayout(railMedia);
        } else if (keepExtraPanel >= 0 && keepExtraPanel < railPanels.size()) {
            int index = keepExtraPanel;
            keepExtraPanel = -1;
            scroll.showViewAfterLayout(railPanels.get(index));
        }
        boolean listening = root.isShown() && tilePanel.isShown();
        for (RailPanel panel : railPanels) {
            panel.setViewportHeight(scroll.viewportHeight());
            panel.sync(appearance, folderSpan, tileNames, locked, lockScreenActions, editing, listening,
                    landscape ? TileLayout.landscape() : null, stockTileSize);
        }
        if (!railMounted) {
            railParams.leftMargin = left;
            railParams.topMargin = top;
            railParams.height = height;
            root.addView(rail, railParams);
            railMounted = true;
        } else if (railParams.leftMargin != left || railParams.topMargin != top || railParams.height != height) {
            railParams.leftMargin = left;
            railParams.topMargin = top;
            railParams.height = height;
            rail.setLayoutParams(railParams);
        }
        // Follow the grid through the stock opening and closing motion.
        rail.setTranslationY(scroll.getTranslationY());
        rail.setAlpha(catalogOverPanel || railOutputHidden ? 0f : railVerticalAlpha);
        scroll.setAlpha(scroll.showsPanelView() ? railVerticalAlpha : 1f);
        scroll.setRailShown(true);
        rail.invalidate();
        stockEditingNow = editing;
        updateStockAddButton();
    }

    private String lastMediaSize;
    private boolean keepMediaPanel;
    private int keepExtraPanel = -1;
    private float railVerticalAlpha = 1f;
    private boolean railOutputHidden;

    /**
     * While the stock media output page shows over the media panel the rail steps aside (리노: it need not
     * show then), so the page can take the stock size; it comes back when the page closes.
     */
    private void hideRailForOutput(boolean hidden) {
        if (railOutputHidden == hidden) return;
        railOutputHidden = hidden;
        rail.animate().cancel();
        if (hidden) {
            rail.animate().alpha(0f).setDuration(200)
                    .withEndAction(() -> { if (railOutputHidden) rail.setVisibility(View.INVISIBLE); }).start();
        } else {
            rail.setVisibility(View.VISIBLE);
            rail.animate().alpha(railVerticalAlpha).setDuration(250).start();
        }
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                "Rail media: rail " + (hidden ? "hidden" : "shown") + " for the output page", null);
    }
    private boolean stockEditingNow;
    private boolean repairedStockAdd;
    private final java.util.List<View> hiddenStockAdd = new java.util.ArrayList<>();

    /**
     * The stock edit-mode "+" opens the stock catalog, which only fills the main panel. While a rail panel
     * other than the main one is shown, hide it; those panels have their own "+ 타일 추가" button.
     */
    private void updateStockAddButton() {
        // The stock "+" now adds to the extra panel on screen; only the media panel has nothing to add to.
        boolean hide = railMounted && stockEditingNow
                && scroll.panelKind(scroll.currentPanel()) == PageRail.Kind.MEDIA;
        if (!hide) {
            for (View view : hiddenStockAdd) {
                view.setAlpha(1);
                view.setEnabled(true);
            }
            hiddenStockAdd.clear();
            if (stockEditingNow && !repairedStockAdd) {
                // An earlier build could leave the "+" transparent for the rest of the SystemUI process. Once
                // the stock edit-mode entry animation is over, bring a still transparent "+" back.
                repairedStockAdd = true;
                root.postDelayed(() -> {
                    if (closed || !stockEditingNow || !hiddenStockAdd.isEmpty()) return;
                    java.util.List<View> found = new java.util.ArrayList<>();
                    findStockAddButtons(root, found, true);
                    for (View view : found) {
                        if (view.getAlpha() < .01f || !view.isEnabled()) {
                            view.setAlpha(1);
                            view.setEnabled(true);
                            Log.i(ControlCentreModule.TAG, "Rail: restored the stock edit button");
                        }
                    }
                }, 700);
            }
            if (!stockEditingNow) repairedStockAdd = false;
            return;
        }
        if (hiddenStockAdd.isEmpty()) findStockAddButtons(root, hiddenStockAdd, false);
        for (View view : hiddenStockAdd) {
            view.setAlpha(0);
            view.setEnabled(false);
        }
    }

    /** Small clickable stock views in the top left corner above the grid: the edit-mode "+" button. */
    private void findStockAddButtons(View view, java.util.List<View> out, boolean quiet) {
        if (view == scroll || view == rail || view.getVisibility() != View.VISIBLE) return;
        if (view.isClickable() && view.getWidth() > 0 && view.getWidth() < dp(120) && view.getHeight() < dp(90)) {
            Rect bounds = new Rect(0, 0, view.getWidth(), view.getHeight());
            root.offsetDescendantRectToMyCoords(view, bounds);
            Rect grid = new Rect(0, 0, scroll.getWidth(), scroll.getHeight());
            root.offsetDescendantRectToMyCoords(scroll, grid);
            if (bounds.bottom <= grid.top + dp(8) && bounds.centerX() < root.getWidth() / 3) {
                out.add(view);
                String name;
                try {
                    name = view.getId() != View.NO_ID ? view.getResources().getResourceEntryName(view.getId()) : "";
                } catch (RuntimeException missing) {
                    name = "";
                }
                if (!quiet) Log.i(ControlCentreModule.TAG, "Rail: hiding stock edit button " + view.getClass().getName() + " " + name);
                return;
            }
        }
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) findStockAddButtons(group.getChildAt(i), out, quiet);
        }
    }

    /** The page rail's actions: add or remove an independent extra panel. */
    private final class RailHost implements PageRail.Host {
        @Override public void onScrub(boolean active) { fadeHeader(active); }

        /** Panels are added only in the stock edit mode; the rail shows no "+" outside it. */
        @Override public boolean canAddPanel() {
            return stockEditingNow && railPanels.size() < PageRail.MAX_EXTRA_PANELS;
        }

        @Override public int addPanel() {
            if (!active || closed || !canAddPanel()) return -1;
            RailPanel panel = createRailPanel(railPanels.size(), List.of());
            saveRailPanels();
            int index = scroll.panelOfView(panel);
            // The new panel is measured in the next layout.
            scroll.showPanelAfterLayout(index);
            return index;
        }

        @Override public boolean removePanel(int index) {
            if (!active || closed || railPanels.isEmpty()) return false;
            View view = scroll.viewOfPanel(index);
            int position = railPanels.indexOf(view);
            if (position < 0) return false;
            RailPanel removed = railPanels.remove(position);
            scroll.removePanelView(removed);
            removed.dispose();
            // Later panels move up one place: their saved layouts move with them.
            for (int i = position; i < railPanels.size(); i++) copyLayout(railLayout(i + 1), railLayout(i));
            railLayout(railPanels.size()).edit().clear().apply();
            saveRailPanels();
            rebuildRailPanels();
            return true;
        }
    }

    private RailTilePool railTilePool;

    /** Every stock quick tile a rail panel can show, also those the main panel does not have. */
    private Map<String, NativeTile> railTiles() {
        if (railTilePool == null) railTilePool = new RailTilePool(api.tileApi, other.getContext());
        Map<String, NativeTile> main = stockTiles();
        Map<String, NativeTile> tiles = railTilePool.tiles(main);
        // A tile a rail panel picked from the catalog may be in no stock list (an app's own tile): make it by spec.
        for (List<String> ids : gridPreferences.railPanels()) {
            for (String id : ids) {
                if (tiles.containsKey(id) || RailPanel.specialKeys(id) != null) continue;
                NativeTile tile = railTilePool.tile(id, main);
                if (tile != null) tiles.put(id, tile);
            }
        }
        return tiles;
    }

    private final List<View> fadedHeader = new ArrayList<>();
    private final Map<View, Float> headerAlpha = new java.util.HashMap<>();

    /**
     * While the rail is scrubbed the stock header above the tiles (edit and settings buttons, carrier and
     * status icons) fades out, and fades back in when the finger lifts.
     */
    private void fadeHeader(boolean hide) {
        if (hide) {
            fadedHeader.clear();
            Rect grid = new Rect(0, 0, scroll.getWidth(), scroll.getHeight());
            root.offsetDescendantRectToMyCoords(scroll, grid);
            collectHeader(root, grid.top, fadedHeader);
            // Views already invisible (the stock edit "+" hidden over the media panel, the status bar hidden in
            // edit mode) are left alone, so their hidden state is never "restored" over the stock one.
            fadedHeader.removeIf(view -> hiddenStockAdd.contains(view)
                    || view.getAlpha() == 0 && !headerAlpha.containsKey(view));
            for (View view : fadedHeader) {
                headerAlpha.putIfAbsent(view, view.getAlpha());
                view.animate().cancel();
                view.animate().alpha(0).setDuration(180).start();
            }
        } else {
            for (View view : fadedHeader) {
                Float alpha = headerAlpha.get(view);
                view.animate().cancel();
                // The original alpha is kept until the fade-in completes: a scrub that starts again mid-fade
                // must not take the half-faded value as the one to return to.
                view.animate().alpha(alpha != null ? alpha : 1).setDuration(220)
                        .withEndAction(() -> headerAlpha.remove(view)).start();
            }
            fadedHeader.clear();
            updateStockAddButton();
        }
    }

    /** Views that lie wholly above {@code top}: whole containers when they can, else their children. */
    private void collectHeader(View view, int top, List<View> out) {
        if (view == scroll || view == rail || view.getVisibility() != View.VISIBLE || view.getHeight() == 0) return;
        Rect bounds = new Rect(0, 0, view.getWidth(), view.getHeight());
        if (view != root) root.offsetDescendantRectToMyCoords(view, bounds);
        if (view != root && bounds.bottom <= top + dp(2)) {
            out.add(view);
            return;
        }
        if (bounds.top >= top) return;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collectHeader(group.getChildAt(i), top, out);
        }
    }

    private static void copyLayout(SharedPreferences from, SharedPreferences to) {
        SharedPreferences.Editor editor = to.edit().clear();
        for (var entry : from.getAll().entrySet()) {
            Object value = entry.getValue();
            String key = entry.getKey();
            if (value instanceof String text) editor.putString(key, text);
            else if (value instanceof Integer number) editor.putInt(key, number);
            else if (value instanceof Long number) editor.putLong(key, number);
            else if (value instanceof Float number) editor.putFloat(key, number);
            else if (value instanceof Boolean flag) editor.putBoolean(key, flag);
            else if (value instanceof java.util.Set<?> set) {
                java.util.Set<String> strings = new java.util.HashSet<>();
                for (Object item : set) strings.add(String.valueOf(item));
                editor.putStringSet(key, strings);
            }
        }
        editor.commit();
    }

    /** Recreates the extra panels from what is saved, so each one reads its layout under its new place. */
    private void rebuildRailPanels() {
        for (RailPanel panel : railPanels) {
            scroll.removePanelView(panel);
            panel.dispose();
        }
        railPanels.clear();
        railPanelsLoaded = false;
        ensureRailPanels();
    }

    /** Tiles of the main panel that are stock quick tiles, in stock order. */
    private Map<String, NativeTile> stockTiles() {
        Map<String, NativeTile> result = new LinkedHashMap<>();
        for (var entry : entries.entrySet()) {
            if (entry.getValue().source() instanceof NativeTile tile) result.put(entry.getKey(), tile);
        }
        return result;
    }

    private SharedPreferences railLayout(int index) {
        return storage.getSharedPreferences("immo.controlcentre.systemui.panel" + index, Context.MODE_PRIVATE);
    }

    private RailPanel createRailPanel(int index, List<String> ids) {
        RailPanel panel = new RailPanel(root.getContext(), railLayout(index), ids, saved -> saveRailPanels(),
                railCards(railLayout(index)),
                api.resize, this::isLockScreenShowing, this::requestUnlock, api.controller.getClassLoader(), root);
        railPanels.add(panel);
        scroll.addPanelView(panel);
        panel.refresh(railTiles());
        return panel;
    }

    /** Makes a rail panel's stock-only cards: media, the brightness and volume sliders, and My Devices. */
    private java.util.function.Function<String, TileSource> railCards(SharedPreferences layout) {
        NativeWidgets.SliderPair[] pair = new NativeWidgets.SliderPair[1];
        return key -> {
            Context context = other.getContext();
            if (SystemControls.MEDIA_SPEC.equals(key)) return new NativeWidgets.Media(api.widgets, api.tileApi, stub, context);
            if (SystemControls.SLIDER_SPEC.equals(key)) {
                // One brightness and volume card, added, moved and removed as a whole.
                if (pair[0] == null) pair[0] = NativeWidgets.SliderPair.create(api.widgets, context, model);
                catalogLog("Rail catalog: brightness and volume as one card");
                return new NativeWidgets.SliderCard(api.widgets, context, model, pair[0]);
            }
            if (key.startsWith(SystemControls.SLIDER_SPEC + "/")) {
                if (pair[0] == null) pair[0] = NativeWidgets.SliderPair.create(api.widgets, context, model);
                return new NativeWidgets.Slider(api.widgets, context, model, key.endsWith("/brightness"), pair[0])
                        .removableCard();
            }
            if (NativePluginTile.DEVICE_SPEC.equals(key) && api.pluginTiles == null) {
                catalogLog("Rail catalog: My Devices card: stock plug-in tile support unavailable on this firmware");
            }
            if (NativePluginTile.DEVICE_SPEC.equals(key) && api.pluginTiles != null) {
                try {
                    // The width picked in the catalog (2x1 or 4x1), kept with this panel's own layout.
                    TileLayout.Span size = new GridPreferences(layout).pluginSize(NativePluginTile.DEVICE_SPEC,
                            TileLayout.Span.FULL_WIDE);
                    catalogLog("Rail catalog: My Devices card " + size.columns() + "x" + size.rows());
                    NativePluginTile device = NativePluginTile.restoreCatalogDevice(api.pluginTiles, personal, model,
                            size);
                    if (device == null) catalogLog("Rail catalog: My Devices card: no stock My Devices plug-in");
                    return device;
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                    catalogLog("Rail catalog: My Devices card unavailable: " + unavailable);
                }
            }
            return null;
        };
    }

    private void ensureRailPanels() {
        if (railPanelsLoaded) return;
        railPanelsLoaded = true;
        List<List<String>> saved = gridPreferences.railPanels();
        for (int i = 0; i < saved.size(); i++) createRailPanel(i, saved.get(i));
    }

    /** The saved tile lists are the truth: a panel whose list differs takes the saved one over. */
    private boolean syncRailPanels() {
        List<List<String>> saved = gridPreferences.railPanels();
        boolean changed = false;
        for (int i = 0; i < railPanels.size() && i < saved.size(); i++) {
            if (railPanels.get(i).syncIds(saved.get(i))) {
                changed = true;
                catalogLog("Rail catalog: panel " + i + " took the saved list over");
            }
        }
        return changed;
    }

    private void saveRailPanels() {
        List<List<String>> panels = new ArrayList<>();
        for (RailPanel panel : railPanels) panels.add(panel.ids());
        RailPanel.trace("Rail panels: save " + panels + " over " + gridPreferences.railPanels());
        gridPreferences.saveRailPanels(panels);
    }

    private void releaseRailPanels() {
        for (RailPanel panel : railPanels) {
            scroll.removePanelView(panel);
            panel.dispose();
        }
        railPanels.clear();
        railPanelsLoaded = false;
        if (railTilePool != null) railTilePool.release();
    }

    /** The stock landscape player takes 73% of the screen's width and 77% of its height (measured on the stock screen). */
    private static final float LANDSCAPE_MEDIA_WIDTH = .731f, LANDSCAPE_MEDIA_HEIGHT = .773f;

    /** Portrait: the whole panel height. Landscape: the stock player's height, never taller than the panel. */
    private int mediaPlayerHeight() {
        int viewport = scroll.viewportHeight();
        if (!landscape || root.getHeight() <= 0) return viewport;
        return Math.min(viewport, Math.round(root.getHeight() * LANDSCAPE_MEDIA_HEIGHT));
    }

    private void ensureRailMedia() {
        if (railMedia != null && !railMedia.usesStockCard() && api.expandedMedia != null && api.expandedMedia.ready()
                && !(scroll.showsPanelView() && scroll.viewOfPanel(scroll.currentPanel()) == railMedia)) {
            // The drawn player was only a stand-in until SystemUI's media dialog controller showed up: now the
            // rail can embed the stock card, as it should (immo PR 20).
            com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                    "Rail media: stock card now available, replacing the drawn player", null);
            releaseRailMedia();
        }
        if (railMedia != null || railMediaFailed) return;
        // SystemUI's own expanded media card first (the same card the stock full-screen player shows, as in
        // immo 1.0.149); the drawn copy if that card is unavailable, the stock large player if both fail.
        try {
            StockExpandedPlayer stock = StockExpandedPlayer.create(api.expandedMedia, other.getContext());
            if (stock != null) {
                railMedia = new RailMediaPanel(root.getContext(), stock, this::mediaPlayerHeight);
                railMedia.setOutputShownListener(this::hideRailForOutput);
            } else {
                RailExpandedPlayer expanded = new RailExpandedPlayer(other.getContext());
                railMedia = new RailMediaPanel(root.getContext(), expanded, this::mediaPlayerHeight);
                com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                        "Rail media: using the drawn player (RailExpandedPlayer) for now", null);
            }
        } catch (RuntimeException | LinkageError error) {
            Log.w(ControlCentreModule.TAG, "Rail media: expanded player unavailable", error);
            com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG, "Rail media: expanded player unavailable", error);
            NativeWidgets.StandalonePlayer player = NativeWidgets.StandalonePlayer.create(
                    api.widgets, stub, other.getContext());
            if (player == null) {
                railMediaFailed = true;
                return;
            }
            railMedia = new RailMediaPanel(root.getContext(), player, () -> scroll.rowsHeight(player.rows));
        }
        scroll.setMediaPage(railMedia);
        Log.i(ControlCentreModule.TAG, "Page rail media panel created");
    }

    private void releaseRailMedia() {
        if (railMedia == null) return;
        scroll.setMediaPage(null);
        railMedia.release();
        railMedia = null;
    }

    private void unmountRail() {
        stockEditingNow = false;
        if (!fadedHeader.isEmpty()) fadeHeader(false);
        // Whatever happens next, the stock edit "+" must not stay hidden after the rail goes away.
        updateStockAddButton();
        scroll.setAlpha(1);
        // The stock sideways slide moves the pager and the rail as swipe targets; leave them at rest (immo).
        scroll.setTranslationX(0);
        rail.setTranslationX(0);
        scroll.setRailShown(false);
        scroll.setStackMode(false);
        releaseRailMedia();
        releaseRailPanels();
        if (!railMounted) return;
        railMounted = false;
        root.removeView(rail);
        updateStockAddButton();
    }

    private int hideStock(View stock, int original) {
        int visibility = stock.getVisibility();
        if (visibility == View.VISIBLE) stock.setVisibility(View.INVISIBLE);
        return visibility == View.INVISIBLE ? original : visibility;
    }

    private void deactivate() {
        settleVerticalRows();
        scroll.setHorizontalSwipe(false);
        if (!active) return;
        active = false;
        grid.refreshPluginHosts(false, stockEditing);
        for (RailPanel panel : railPanels) panel.refreshPluginHosts(false, stockEditing);
        swipeBound = false;
        nativeHorizontalSwipe = false;
        tilePanel.removeView(scroll);
        unmountRail();
        tilePanel.setClipChildren(originalClipChildren);
        tilePanel.setClipToPadding(originalClipPadding);
        personal.setImportantForAccessibility(originalPersonalAccessibility);
        other.setImportantForAccessibility(originalOtherAccessibility);
        personal.setVisibility(personalVisibility);
        other.setVisibility(otherVisibility);
        if (landscape && landscapeOther != null) {
            landscapeOther.setVisibility(landscapeOtherVisibility);
            landscapeOther.setImportantForAccessibility(landscapeOtherAccessibility);
        }
        indicator.setVisibility(indicatorVisibility);
        if (landscape) {
            if (indicatorDots != null) indicatorDots.setVisibility(indicatorDotsVisibility);
            if (bottomIndicator != null) bottomIndicator.setVisibility(bottomIndicatorVisibility);
        }
        grid.resetHorizontalTargets();
        for (RailPanel panel : railPanels) panel.resetHorizontalTargets();
        grid.setListening(false);
    }

    void close() {
        if (closed) return;
        closed = true;
        stopCatalogMarks();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        settings.unregisterOnSharedPreferenceChangeListener(settingsListener);
        root.removeCallbacks(applySettings);
        root.removeCallbacks(retryShadeTheme);
        deactivate();
        scroll.resetPosition();
        grid.dispose();
    }

    private void readTiles(Object state) throws ReflectiveOperationException {
        Map<String, Entry> next = new LinkedHashMap<>();
        readEntries(state, next);
        TileLayout.Span deviceSize = gridPreferences.catalogDevice();
        if (deviceSize != null && !next.containsKey(NativePluginTile.DEVICE_SPEC)) {
            if (localDevice == null && api.pluginTiles != null) {
                try {
                    localDevice = NativePluginTile.restoreCatalogDevice(api.pluginTiles, personal, model, deviceSize);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                    Log.d(ControlCentreModule.TAG, "My Devices plug-in is unavailable", unavailable);
                }
            }
            if (localDevice != null) next.put(localDevice.id(), new Entry(localDevice, null, null));
        }
        List<TileSource> sources = new ArrayList<>();
        next.values().forEach(entry -> sources.add(entry.source()));
        List<TileSource> previous = new ArrayList<>();
        entries.values().forEach(entry -> previous.add(entry.source()));
        if (!sources.equals(previous)) grid.submit(sources);
        entries = next;
        if (!railPanels.isEmpty()) {
            Map<String, NativeTile> stock = railTiles();
            syncRailPanels();
            for (RailPanel panel : railPanels) panel.refresh(stock);
        }
    }

    private void readEntries(Object state, Map<String, Entry> result) throws ReflectiveOperationException {
        addTiles(result, (List<?>) api.personalTiles.invoke(state), api.targetPersonal);
        addTiles(result, (List<?>) api.otherTiles.invoke(state), api.targetOther);
    }

    private void addTiles(Map<String, Entry> result, List<?> values, Object target)
            throws ReflectiveOperationException {
        Context context = other.getContext();
        for (Object value : values) {
            Object data = api.data.invoke(value);
            if (data == null) continue;
            if (api.tileViewModel.isInstance(data)) {
                String id = (String) api.spec.invoke(data);
                Object tile = api.tile.invoke(data);
                Entry old = entries.get(id);
                TileSource source = old != null && old.source() instanceof NativeTile nativeTile
                        && nativeTile.wraps(tile) ? old.source() : new NativeTile(api.tileApi, id, context, tile);
                result.put(id, new Entry(source, value, target));
            } else if (data.getClass().getSimpleName().equals("MediaViewModel")) {
                String id = SystemControls.MEDIA_SPEC;
                TileSource media = entries.containsKey(id) ? entries.get(id).source()
                        : new NativeWidgets.Media(api.widgets, api.tileApi, stub, context);
                result.put(id, new Entry(media, value, target));
            } else if (data.getClass().getSimpleName().equals("BrightnessVolumeViewModel")) {
                for (boolean brightness : new boolean[]{true, false}) {
                    String id = SystemControls.SLIDER_SPEC + (brightness ? "/brightness" : "/volume");
                    TileSource slider = entries.containsKey(id) ? entries.get(id).source()
                            : new NativeWidgets.Slider(api.widgets, context, model, brightness, sliderPair);
                    result.put(id, new Entry(slider, value, target));
                }
            } else if (api.pluginTiles != null && api.pluginTiles.plugin().isInstance(data)) {
                String id = (String) api.pluginTiles.spec().invoke(data);
                if (id == null || id.isBlank()) continue;
                boolean personalTile = target == api.targetPersonal;
                View recycler = personalTile ? personal : landscape && landscapeOther != null ? landscapeOther : other;
                Entry old = entries.get(id);
                TileSource source = old != null && old.source() instanceof NativePluginTile plugin
                        && plugin.wraps(data, recycler, value)
                        ? old.source() : new NativePluginTile(api.pluginTiles, recycler, value, data, personalTile);
                result.put(id, new Entry(source, value, target));
            } else if (skippedTileTypes.add(data.getClass())) {
                Log.i(ControlCentreModule.TAG, "Skipping unsupported tile data: " + data.getClass().getName());
            }
        }
    }

    private void remove(String id) {
        Entry entry = entries.get(id);
        if (entry == null || !entry.source().removable() || !active || isLockScreenShowing()) return;
        try {
            if (api.editing.getBoolean(controller) && !api.adding.getBoolean(controller)) {
                if (entry.source() == localDevice) {
                    gridPreferences.setCatalogDevice(null);
                    localDevice = null;
                    lastState = null;
                    root.invalidate();
                } else {
                    api.sendIntent.invoke(model, api.removeIntent.newInstance(entry.data()), entry.target());
                }
                if (entry.source() instanceof NativePluginTile) gridPreferences.setPluginSize(id, null);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to remove a tile", error);
        }
    }
}
