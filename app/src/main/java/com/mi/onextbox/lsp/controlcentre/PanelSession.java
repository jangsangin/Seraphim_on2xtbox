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
        final Constructor<?> removeIntent;
        final Object targetPersonal, targetOther;
        final NativeTile.Api tileApi;
        final NativePluginTile.Api pluginTiles;
        final NativeWidgets.Api widgets;
        final ResizeSpring.Api resize;
        final PanelAnimation animation;
        final NativeReflow reflow;
        final ClassLoader loader;
        // ColorOS "타일 이름 표시" 설정(없으면 null → 항상 표시)
        final Object tileNameFlow;
        final Method tileNameValue;

        Api(ClassLoader loader) throws ReflectiveOperationException {
            this.loader = loader;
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
            tileApi = new NativeTile.Api(loader);
            pluginTiles = NativePluginTile.Api.resolve(loader, data.getDeclaringClass());
            widgets = new NativeWidgets.Api(loader, viewModel.getType(), stub.getType());
            resize = ResizeSpring.Api.resolve(loader);
            animation = new PanelAnimation(loader, controller, personalComponent.getType(), otherComponent.getType());
            reflow = NativeReflow.resolve(loader, personalComponent.getType());
            Object nameFlow = null;
            Method nameValue = null;
            try {
                Class<?> names = loader.loadClass(CUSTOM + "viewmodel.OplusSeparateTileNameState");
                Object owner;
                try {
                    Object holder = names.getField("Companion").get(null);
                    owner = holder.getClass().getMethod("getInstance").invoke(holder);
                } catch (ReflectiveOperationException noCompanion) {
                    owner = names.getField("INSTANCE").get(null);
                }
                Method enabled = owner.getClass().getMethod("getEnableShowTileName");
                nameFlow = enabled.invoke(owner);
                nameValue = enabled.getReturnType().getMethod("getValue");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                Log.d(ControlCentreModule.TAG, "Stock tile name setting unavailable", unavailable);
                nameFlow = null;
                nameValue = null;
            }
            tileNameFlow = nameFlow;
            tileNameValue = nameValue;
        }
    }

    private record Entry(TileSource source, Object data, Object target) {}

    private final Api api;
    private final Object controller, model, stub, personalMotion, otherMotion;
    private final FrameLayout root;
    private final ViewGroup tilePanel;
    private final View personal, other, landscapeOther, indicator;
    private final TileGrid.Pager scroll;
    private final TileGrid grid;
    private final NativeWidgets.SliderPair sliderPair;
    private final GridPreferences preferences;
    private final GridPreferences landscapePreferences;
    private final SharedPreferences settings;
    private final KeyguardManager keyguard;
    private final Rect box = new Rect();
    private final ViewTreeObserver observer;
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsListener;
    private final Runnable applySettings = this::loadSetting;
    private final ViewGroup.MarginLayoutParams mountParams;
    private final int swipeOverflowTag;
    private Map<String, Entry> entries = Map.of();
    private Object lastState;
    private final Set<Class<?>> skippedTileTypes = new HashSet<>();
    private NativePluginTile localDevice;
    private boolean stockEditing;
    private boolean active;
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
        model = api.viewModel.get(personalController);
        Context context = root.getContext();
        sliderPair = NativeWidgets.SliderPair.create(api.widgets, other.getContext(), model);
        keyguard = context.getSystemService(KeyguardManager.class);
        Context storage = context.createDeviceProtectedStorageContext();
        this.settings = settings;
        preferences = new GridPreferences(storage.getSharedPreferences(
                "immo.controlcentre.systemui", Context.MODE_PRIVATE));
        landscapePreferences = new GridPreferences(storage.getSharedPreferences(
                "immo.controlcentre.systemui.landscape", Context.MODE_PRIVATE));
        grid = new TileGrid(context, preferences, this::remove, api.resize, api.reflow,
                api.reflow == null ? null : api.reflow.animator(personalController),
                this::isLockScreenShowing, this::requestUnlock);
        grid.useStockLabels(api.loader);
        scroll = new TileGrid.Pager(context);
        scroll.setId(View.generateViewId());
        scroll.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        mountParams = (ViewGroup.MarginLayoutParams) api.mountLayout.newInstance(0, 0);
        api.mountLeft.setInt(mountParams, 0);
        api.mountRight.setInt(mountParams, 0);
        api.mountTop.setInt(mountParams, 0);
        settingsListener = (preferences, key) -> {
            if (key == null || PanelSettings.ENABLED.equals(key) || PanelSettings.CASCADE.equals(key)) {
                root.post(applySettings);
            }
        };
        settings.registerOnSharedPreferenceChangeListener(settingsListener);
        observer = root.getViewTreeObserver();
        observer.addOnPreDrawListener(this);
        loadSetting();
    }

    private void loadSetting() {
        if (closed) return;
        try {
            enabled = settings.getBoolean(PanelSettings.ENABLED, false);
            openingCascade = Math.max(0, Math.min(200, settings.getInt(PanelSettings.CASCADE, 100))) / 100f;
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to read the grid setting", error);
        }
        if (!enabled) deactivate();
        root.invalidate();
    }

    private volatile boolean detailDialogOpen;
    private volatile long detailOpenedAt;

    /** 순정 상세 창이 열리고 닫힐 때 불린다: 열리면 펼친 폴더를 숨기고, 닫히면 다시 보여준다. */
    void setDetailDialogOpen(boolean open) {
        detailDialogOpen = open;
        if (open) detailOpenedAt = android.os.SystemClock.uptimeMillis();
        grid.post(() -> {
            if (open) grid.hideFolderForDialog();
            else grid.showFolderAfterDialog();
        });
    }

    @Override public boolean onPreDraw() {
        if (closed) return true;
        try {
            boolean closingNow = api.closing.getBoolean(controller);
            if (detailDialogOpen) {
                // 닫힘 훅을 거치지 않고 상세 창이 사라진 경우(바깥 터치 등)를 대비한 보험.
                long elapsed = android.os.SystemClock.uptimeMillis() - detailOpenedAt;
                if ((!closingNow && (boolean) api.fullyExpanded.invoke(controller) && elapsed > 700) || elapsed > 8000) {
                    detailDialogOpen = false;
                    grid.showFolderAfterDialog();
                }
            }
            // 닫히는 중(스와이프·홈 등)이면 펼친 폴더 카드가 패널보다 오래 남지 않게 바로 걷어낸다.
            // 상세 창이 떠 있는 동안에는 폴더를 닫지 않고 숨겼다가 다시 보여준다.
            if (closingNow && !detailDialogOpen) grid.collapseFolderForPanelClose();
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
                deactivate();
                normalTop = 0;
                landscape = landscapeNow;
                grid.setProfile(landscape ? new TileLayout(6, 4)
                                : new TileLayout(TileLayout.COLUMNS, TileLayout.ROWS_PER_PAGE),
                        landscape ? landscapePreferences : preferences);
                scroll.resetPosition();
            }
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
            boolean resting = (boolean) api.fullyExpanded.invoke(controller)
                    && !api.tracking.getBoolean(controller) && !api.closing.getBoolean(controller);
            boolean horizontalSwipe = nativeHorizontalSwipe
                    || swipeOverflowTag != 0 && Boolean.TRUE.equals(other.getTag(swipeOverflowTag));
            scroll.setHorizontalSwipe(horizontalSwipe);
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
            int width = Math.min(root.getWidth() - 2 * dp(32),
                    tilePanel.getWidth() - tilePanel.getPaddingLeft() - tilePanel.getPaddingRight());
            if (width <= 0) {
                reportGridStatus("waiting for a nonzero panel width");
                return true;
            }
            int topMargin = Math.max(0, top - tilePanel.getPaddingTop());
            if (mountParams.topMargin != topMargin || mountParams.height != bottom - top
                    || mountParams.width != width) {
                mountParams.topMargin = topMargin;
                mountParams.height = bottom - top;
                mountParams.width = width;
                if (active) scroll.setLayoutParams(mountParams);
            }
            boolean locked = isLockScreenShowing();
            scroll.setCatalogOpen(adding);
            grid.setLocked(locked);
            grid.setTileNames(stockTileNamesEnabled());
            grid.setEditing(editing && !adding && !landscape && !locked);
            activate();
            reportGridStatus(locked ? "active on lock screen, actions require unlock" : "active");
            grid.refreshPluginHosts(root.isShown() && tilePanel.isShown(), editing);
            grid.setListening(root.isShown() && tilePanel.isShown());
            if (root.isShown()) mirrorVerticalRows(editing, resting);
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

    boolean hasSwipeTargets(Object owner) {
        return owner == controller && active && enabled;
    }

    Object controller() { return controller; }

    boolean usePersonalCatalog() {
        return enabled && active && !landscape && !isLockScreenShowing()
                && api.pluginTiles != null && api.pluginTiles.supportsRecommended();
    }

    boolean usesUnifiedCatalog(Object owner) throws IllegalAccessException {
        return owner == model && active && enabled && api.adding.getBoolean(controller);
    }

    boolean addCatalogDevice(Object info) {
        try {
            NativePluginTile source = NativePluginTile.catalogDevice(api.pluginTiles, personal, model, info);
            if (source == null) {
                Log.w(ControlCentreModule.TAG, "My Devices catalog entry has no available stock plug-in");
                return false;
            }
            if (!entries.containsKey(source.id())) {
                preferences.setCatalogDevice(source.defaultSize());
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
        return active && scroll.wantsPageSwipe(event);
    }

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
        PanelAnimation.SwipeTargets targets = grid.horizontalTargets(scroll.currentPage(), id -> {
                    Entry entry = entries.get(id);
                    return entry != null && entry.target() == api.targetOther;
                });
        if (!swipeBound && !targets.all().isEmpty()) {
            swipeBound = true;
            Log.i(ControlCentreModule.TAG, "Native horizontal swipe bound to " + targets.all().size()
                    + " tiles with " + targets.trailing().size() + " lower edge targets");
        }
        return targets;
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
        grid.mirrorVerticalRows(nativeRows, api.closing.getBoolean(controller) ? 1 : openingCascade);
        scroll.onVerticalPoseChanged();
        if (!animationBound && !nativeRows.isEmpty()) {
            animationBound = true;
            Log.i(ControlCentreModule.TAG, "Native vertical row poses bound to grid");
        }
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
        scroll.setScaleX(1);
        scroll.setScaleY(1);
        scroll.setTranslationY(0);
        grid.settleVerticalRows();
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
        swipeBound = false;
        nativeHorizontalSwipe = false;
        tilePanel.removeView(scroll);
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
        grid.resetHorizontalTargets();
        grid.setListening(false);
    }

    void close() {
        if (closed) return;
        closed = true;
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        settings.unregisterOnSharedPreferenceChangeListener(settingsListener);
        root.removeCallbacks(applySettings);
        deactivate();
        scroll.resetPosition();
        grid.dispose();
    }

    private void readTiles(Object state) throws ReflectiveOperationException {
        Map<String, Entry> next = new LinkedHashMap<>();
        readEntries(state, next);
        TileLayout.Span deviceSize = preferences.catalogDevice();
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
                    preferences.setCatalogDevice(null);
                    localDevice = null;
                    lastState = null;
                    root.invalidate();
                } else {
                    api.sendIntent.invoke(model, api.removeIntent.newInstance(entry.data()), entry.target());
                }
                if (entry.source() instanceof NativePluginTile) {
                    preferences.setPluginSize(id, null);
                    landscapePreferences.setPluginSize(id, null);
                }
            } else {
                Log.w(ControlCentreModule.TAG, "Tile removal ignored outside stock edit mode: " + id);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to remove a tile", error);
        }
    }

    private boolean stockTileNamesEnabled() {
        if (api.tileNameFlow == null) return true;
        try {
            return !Boolean.FALSE.equals(api.tileNameValue.invoke(api.tileNameFlow));
        } catch (ReflectiveOperationException | RuntimeException error) {
            return true;
        }
    }
}
