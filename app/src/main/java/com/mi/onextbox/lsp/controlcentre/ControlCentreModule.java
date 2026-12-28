package com.mi.onextbox.lsp.controlcentre;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import com.mi.onextbox.lsp.compat.ModernHookRuntime;
import com.mi.onextbox.lsp.compat.ModernHotReloadSession;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * SystemUI side of the Control Centre grid (ported from Yamada's ControlCentreModule). In ONextBox it is not
 * an XposedModule of its own: hooks go through ONextBox's hot-reload session, settings come from ONextBox's
 * LSPosed preferences, and ControlCentreHooker registers the hot-reload hand-over of open panels.
 */
public final class ControlCentreModule {
    static final String TAG = "ControlCentreGrid";
    private final WeakHashMap<FrameLayout, PanelSession> sessions = new WeakHashMap<>();
    private final SharedPreferences settings;
    private final List<Object> pendingControllers = new ArrayList<>();
    private PanelSession.Api api;
    private volatile boolean retiring;
    private String panelInstallError;

    /**
     * Whether a SystemUI view sits inside the grid (its pages, folders or rail). The grid sets those tiles' corners
     * itself, so the stock-panel corner hook leaves them alone. Compares packages, which R8 keeps here.
     */
    public static boolean hosts(View view) {
        String prefix = ControlCentreModule.class.getName();
        prefix = prefix.substring(0, prefix.lastIndexOf('.') + 1);
        for (android.view.ViewParent parent = view == null ? null : view.getParent(); parent != null;
                parent = parent.getParent()) {
            if (parent.getClass().getName().startsWith(prefix)) return true;
        }
        return false;
    }

    public ControlCentreModule(SharedPreferences settings) {
        this.settings = settings;
    }

    /** Hook builder with the libxposed shape used by the ported classes ({@code module.hook(m).intercept(h)}). */
    public final class Hook {
        private final Executable executable;

        Hook(Executable executable) {
            this.executable = executable;
        }

        public HookHandle intercept(XposedInterface.Hooker hooker) {
            executable.setAccessible(true);
            return ModernHotReloadSession.INSTANCE.install(executable, hooker);
        }
    }

    public Hook hook(Executable executable) {
        return new Hook(executable);
    }

    void log(int priority, String tag, String message) {
        ModernHookRuntime.INSTANCE.log(priority, tag, message, null);
    }

    void log(int priority, String tag, String message, Throwable error) {
        ModernHookRuntime.INSTANCE.log(priority, tag, message, error);
    }

    /** Installs the grid in SystemUI; returns an error message, or null when installed. */
    public String install(ClassLoader loader) {
        api = installPanel(loader);
        if (api == null) return panelInstallError;
        for (Object controller : pendingControllers) ensureSession(api, controller);
        pendingControllers.clear();
        return null;
    }

    /** Hot reload: the open panels' controllers, for the next generation. Runs on the main thread. */
    public Object capture() {
        List<Object> controllers = new ArrayList<>();
        for (PanelSession session : sessions.values()) controllers.add(session.controller());
        return controllers;
    }

    /** Hot reload: closes this generation's panels (their hooks are replaced by the session). */
    public void detach() {
        runOnMain(() -> {
            retiring = true;
            for (PanelSession session : sessions.values()) session.close();
            sessions.clear();
        });
    }

    /** Hot reload: re-attaches the panels the previous generation had open. */
    public void restore(Object state) {
        if (!(state instanceof List<?> controllers)) return;
        runOnMain(() -> {
            for (Object controller : controllers) {
                if (api == null) pendingControllers.add(controller);
                else ensureSession(api, controller);
            }
        });
    }

    private static void runOnMain(Runnable work) {
        if (Looper.myLooper() == Looper.getMainLooper()) work.run();
        else new Handler(Looper.getMainLooper()).post(work);
    }

    private PanelSession.Api installPanel(ClassLoader loader) {
        List<HookHandle> hooks = new ArrayList<>();
        String stage = "resolving ColorOS classes and members";
        try {
            PanelSession.Api api = new PanelSession.Api(loader);
            Method attach = api.controller.getDeclaredMethod("onViewAttached");
            Method detach = api.controller.getDeclaredMethod("onViewDetached");
            Method expand = api.controller.getDeclaredMethod("updatePanelExpanded", boolean.class);
            stage = "registering animation hooks";
            api.animation.install(this, this::swipeSession, hooks);
            api.widgets.install(this, hooks);
            NativePluginTile.installEntranceTap(this, loader, hooks);
            NativePluginTile.installAttachSize(this, loader, hooks);
            NativePluginTile.installPanelSize(this, loader, hooks);
            try {
                api.expandedMedia = new StockExpandedPlayer.Api(loader);
                api.expandedMedia.install(this, hooks);
                log(Log.INFO, TAG, "Rail media: expanded card API ready");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                api.expandedMedia = null;
                log(Log.INFO, TAG, "Rail media: expanded card API unavailable", unavailable);
            }
            api.shadeTheme = ShadeThemeHooks.install(this, loader, api.specialModeProvider, settings, hooks);
            log(Log.INFO, TAG, api.shadeTheme != null ? "Control centre theme ready"
                    : "Control centre theme unavailable on this firmware");
            installTileDialogAnchors(loader, hooks);
            keepSwitchOnOpen(loader, hooks);
            stage = "registering page gesture hooks";
            installGridPaging(loader, hooks);
            stage = "registering editor and panel lifecycle hooks";
            installRecommendedCatalog(api, hooks);
            installCatalogOverflow(api, hooks);
            installPluginEditing(api, hooks);
            DeviceCardCorners.install(this, loader, hooks);
            hooks.add(hook(attach).intercept(chain -> {
                Object result = chain.proceed();
                ensureSession(api, chain.getThisObject());
                return result;
            }));
            hooks.add(hook(expand).intercept(chain -> {
                Object result = chain.proceed();
                ensureSession(api, chain.getThisObject());
                try {
                    PanelSession session = sessions.get(api.root.get(chain.getThisObject()));
                    if (session != null) {
                        if ((boolean) chain.getArg(0)) session.refreshShadeTheme();
                        else session.resetPageWhenCollapsed();
                    }
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log(Log.WARN, TAG, "Unable to reset the grid page", error);
                }
                return result;
            }));
            hooks.add(hook(detach).intercept(chain -> {
                try {
                    FrameLayout root = (FrameLayout) api.root.get(chain.getThisObject());
                    PanelSession session = sessions.remove(root);
                    if (session != null) session.close();
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log(Log.WARN, TAG, "Unable to detach grid", error);
                }
                return chain.proceed();
            }));
            log(Log.INFO, TAG, "Control centre hooks installed");
            return api;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            for (int i = hooks.size() - 1; i >= 0; i--) hooks.get(i).unhook();
            String message = "Unsupported control centre contract while " + stage;
            panelInstallError = message + ": " + error;
            log(Log.WARN, TAG, panelInstallError, error);
            return null;
        }
    }

    private void installGridPaging(ClassLoader loader, List<HookHandle> hooks) throws ReflectiveOperationException {
        for (String name : new String[]{"com.oplus.systemui.plugins.qs.OplusQSRootView",
                "com.oplus.systemui.separate.OplusPanelViewPager"}) {
            Method intercept = loader.loadClass(name).getDeclaredMethod("onInterceptTouchEvent", MotionEvent.class);
            hooks.add(hook(intercept).intercept(chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                for (PanelSession session : sessions.values()) {
                    if (session.wantsGridSwipe(chain.getThisObject(), event)) return false;
                }
                return chain.proceed();
            }));
        }
        try {
            Class<?> handler = loader.loadClass(
                    "com.oplus.systemui.separate.OplusPanelViewPagerController$TouchHandler");
            Method intercept = handler.getDeclaredMethod("onInterceptTouchEvent", MotionEvent.class);
            hooks.add(hook(intercept).intercept(chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                // The pager also invokes this handler directly when routing to the QS page.
                for (PanelSession session : sessions.values()) {
                    if (session.wantsGridSwipe(event)) return false;
                }
                return chain.proceed();
            }));
        } catch (ClassNotFoundException | NoSuchMethodException unavailable) {
            // Older pagers route through the view interceptors above.
        }
    }

    /** SystemUI rebuilt its QS materials (theme change): let the grid's native tiles take the new ones. */
    void refreshTileMaterials() {
        if (retiring) return;
        for (PanelSession session : sessions.values()) session.refreshTileMaterials();
    }

    private void ensureSession(PanelSession.Api api, Object controller) {
        if (retiring) return;
        try {
            FrameLayout root = (FrameLayout) api.root.get(controller);
            if (root.isAttachedToWindow() && !sessions.containsKey(root)) {
                sessions.put(root, new PanelSession(api, controller, root, settings));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.WARN, TAG, "Unable to attach grid", error);
        }
    }

    private void installTileDialogAnchors(ClassLoader loader, List<HookHandle> hooks) {
        String name = "com.oplus.systemui.viewdialog.ui.animation.DetailAnimationManager";
        try {
            Class<?> animator = loader.loadClass(name);
            Class<?> callback = loader.loadClass(
                    "com.oplusos.systemui.common.viewdialog.model.ViewDialogAnimationManager$AnimationCallBack");
            Method open = animator.getMethod("showDetailFromView", View.class, int.class,
                    loader.loadClass("kotlin.jvm.functions.Function0"), callback);
            Method close = animator.getMethod("hideDetailToView", View.class, String.class, int.class);
            hooks.add(hook(open).intercept(chain -> {
                View anchor = visibleTileAnchor(chain.getArg(0));
                if (anchor == null) return chain.proceed();
                return chain.proceed(new Object[]{anchor, chain.getArg(1), chain.getArg(2), chain.getArg(3)});
            }));
            hooks.add(hook(close).intercept(chain -> {
                View anchor = visibleTileAnchor(chain.getArg(0));
                if (anchor == null) return chain.proceed();
                return chain.proceed(new Object[]{anchor, chain.getArg(1), chain.getArg(2)});
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            log(Log.DEBUG, TAG, "Native detail animation anchor is unavailable", unavailable);
        }
    }

    /**
     * Stock turns an off tile on as soon as its detail window opens (Wi-Fi and Bluetooth ask for it through
     * turnOnSwitchWhenAttach). 리노 wants a long press to open the window only, so the switch keeps its state.
     */
    private void keepSwitchOnOpen(ClassLoader loader, List<HookHandle> hooks) {
        String detail = "com.oplus.systemui.qs.detail.";
        try {
            Method turnOn = loader.loadClass(detail + "viewmodel.QSDetailHeaderViewModel")
                    .getMethod("turnOnSwitchWhenAttach");
            hooks.add(hook(turnOn).intercept(chain -> {
                if (!Boolean.TRUE.equals(chain.proceed())) return false;
                log(Log.INFO, TAG, "Tile detail: opened without switching the tile on");
                return false;
            }));
            // The only caller is compiled ahead of time and may carry the short method inside it.
            for (Method caller : loader.loadClass(detail + "binder.QSDetailHeaderBinder$collectSwitchState$5")
                    .getDeclaredMethods()) {
                if (caller.getName().equals("emit")) ModernHookRuntime.INSTANCE.requireModule().deoptimize(caller);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            log(Log.WARN, TAG, "Tile detail: the stock switch-on at opening could not be stopped", unavailable);
        }
    }

    private View visibleTileAnchor(Object source) {
        if (!(source instanceof View stock) || !(stock.getTag() instanceof String spec)) return null;
        for (PanelSession session : sessions.values()) {
            View anchor = session.dialogAnchor(stock, spec);
            if (anchor != null && anchor != stock) return anchor;
        }
        return null;
    }

    private void installPluginEditing(PanelSession.Api api, List<HookHandle> hooks) {
        if (api.pluginTiles == null || api.pluginTiles.setEditing() == null) return;
        try {
            hooks.add(hook(api.pluginTiles.setEditing()).intercept(chain -> {
                // The stock holder draws edit chrome only when it owns the tile.
                if (Boolean.TRUE.equals(chain.getArg(0)) && NativePluginTile.isMounted(chain.getThisObject())) {
                    return null;
                }
                return chain.proceed();
            }));
        } catch (RuntimeException | LinkageError unavailable) {
            log(Log.DEBUG, TAG, "Plug-in editing hook is unavailable", unavailable);
        }
    }

    private void installRecommendedCatalog(PanelSession.Api api, List<HookHandle> hooks) {
        if (api.pluginTiles == null) return;
        try {
            Method enter = api.controller.getDeclaredMethod("enterAddingMode",
                    boolean.class, boolean.class, android.os.Bundle.class);
            hooks.add(hook(enter).intercept(chain -> {
                if (!(boolean) chain.getArg(0) && chain.getArg(2) == null) {
                    PanelSession session = swipeSession(chain.getThisObject());
                    if (session != null && session.usePersonalCatalog()) {
                        return chain.proceed(new Object[]{true, chain.getArg(1), null});
                    }
                }
                return chain.proceed();
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            log(Log.DEBUG, TAG, "The recommended tile catalog hook is unavailable", unavailable);
        }
    }

    private void installCatalogOverflow(PanelSession.Api api, List<HookHandle> hooks) {
        try {
            Class<?> intent = api.sendIntent.getParameterTypes()[0];
            Class<?> add = api.controller.getClassLoader().loadClass(intent.getName() + "$AddOneTileIntent");
            Method tileInfo = add.getMethod("getGridTileInfo");
            hooks.add(hook(api.sendIntent).intercept(chain -> {
                Object request = chain.getArg(0);
                if (add.isInstance(request)) {
                    // Opened from a rail panel: the stock catalog adds to that panel instead of the main one.
                    for (PanelSession session : sessions.values()) {
                        try {
                            if (session.addCatalogTileToRailPanel(chain.getThisObject(), tileInfo.invoke(request))) {
                                return null;
                            }
                        } catch (ReflectiveOperationException | RuntimeException unavailable) {
                            log(Log.WARN, TAG, "Rail catalog routing failed", unavailable);
                        }
                    }
                }
                if (add.isInstance(request)) {
                    // A tile added to the main panel: the stock catalog gives no feedback for it on this build.
                    for (PanelSession session : sessions.values()) {
                        if (session.usesUnifiedCatalog(chain.getThisObject())) {
                            session.mainCatalogAdded();
                            break;
                        }
                    }
                }
                if (chain.getArg(1) == api.targetPersonal && add.isInstance(request)) {
                    for (PanelSession session : sessions.values()) {
                        if (!session.usesUnifiedCatalog(chain.getThisObject())) continue;
                        Object info;
                        Object data;
                        try {
                            info = tileInfo.invoke(request);
                            data = api.data.invoke(info);
                        } catch (ReflectiveOperationException | RuntimeException unavailable) {
                            break;
                        }
                        if (data != null && data.getClass().getSimpleName().equals("TilePreviewData")) {
                            return chain.proceed(new Object[]{request, api.targetOther});
                        }
                        if (isDevicePreview(data) && session.addCatalogDevice(info)) return null;
                        break;
                    }
                }
                return chain.proceed();
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            log(Log.DEBUG, TAG, "Catalog overflow routing unavailable", unavailable);
        }
    }

    private boolean isDevicePreview(Object data) {
        if (data == null || !data.getClass().getSimpleName().equals("ResourcePreviewData")) return false;
        try {
            Object spec = ReflectCache.call(data, "getSpec");
            return spec != null && NativePluginTile.DEVICE_SPEC.equals(spec.toString());
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    private PanelSession swipeSession(Object owner) {
        for (PanelSession session : sessions.values()) {
            if (session.hasSwipeTargets(owner)) return session;
        }
        return null;
    }

    static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        return ReflectCache.declaredField(owner, name);
    }
}
