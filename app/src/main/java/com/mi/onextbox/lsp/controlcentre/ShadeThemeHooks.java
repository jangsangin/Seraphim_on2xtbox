package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import com.mi.onextbox.lsp.compat.ModernHookRuntime;
import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

final class ShadeThemeHooks {
    private static final Set<String> MATERIAL_METHODS = Set.of(
            "getSepActiveBlurConfig", "getSepInactiveBlurConfig", "getScenarioInactiveBlurConfig",
            "getSeekBarActiveBlurConfig", "getSeekBarInactiveBlurConfig",
            "getDialogMotionBlurConfig", "getDialogPlatformBlurConfig", "getSepEmptyHolderBlurConfig");

    private ShadeThemeHooks() {}

    private static final class ThemeState {
        volatile PanelSettings.ShadeTheme theme;
        volatile long restoreTilesUntil;

        ThemeState(SharedPreferences settings) {
            theme = selectedTheme(settings,
                    android.content.res.Resources.getSystem().getConfiguration().isNightModeActive());
        }
    }

    /**
     * Control centre theme (ported from Yamada 1.0.180). "System" leaves the firmware alone, so the panel follows the
     * system dark mode (Settings, Display and brightness, or the dark mode tile) like stock; "Dark" and "Light" pin it.
     * ONextBox reads the choice from its own LSPosed preferences ({@link PanelSettings#SHADE_THEME}).
     */
    static LivePalette install(ControlCentreModule module, ClassLoader loader, Object specialModeProvider,
            SharedPreferences settings, List<HookHandle> hooks) {
        List<HookHandle> installed = new ArrayList<>();
        ThemeState state;
        try {
            state = new ThemeState(settings);
            Class<?> materials = loader.loadClass("com.oplusos.systemui.common.util.QSBlurConfigProvider");
            GlassPalette glass = GlassPalette.resolve(loader);
            for (Method method : materials.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers()) && MATERIAL_METHODS.contains(method.getName())
                        && method.getParameterCount() > 0 && method.getParameterTypes()[0] == boolean.class) {
                    boolean inactive = method.getName().equals("getSeekBarInactiveBlurConfig")
                            || method.getName().equals("getSepInactiveBlurConfig")
                            || method.getName().equals("getScenarioInactiveBlurConfig");
                    installed.add(module.hook(method).intercept(chain -> {
                        PanelSettings.ShadeTheme theme = state.theme;
                        Object stock = applyTheme(chain, 0, theme);
                        return inactive && glass != null && theme != PanelSettings.ShadeTheme.SYSTEM
                                ? glass.tile(stock, theme) : stock;
                    }));
                }
            }
            if (installed.isEmpty()) throw new NoSuchMethodException("Control centre material providers");
            hooks.addAll(installed);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            for (HookHandle handle : installed) handle.unhook();
            ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG,
                    "Control centre materials are unavailable", unavailable);
            return null;
        }
        installed.clear();
        Runnable refreshBackdrop = () -> {};
        try {
            refreshBackdrop = installBackdrop(module, loader, state, installed);
            hooks.addAll(installed);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            for (HookHandle handle : installed) handle.unhook();
            ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG,
                    "Control centre backdrop theme is unavailable", unavailable);
        }
        installTileRefresh(module, loader, state, hooks);
        installSliderStrokeTheme(module, loader, state, hooks);
        installSliderTrackTheme(module, loader, state, hooks);
        try {
            return new LivePalette(module, loader, specialModeProvider, settings, state, hooks, refreshBackdrop);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG,
                    "Live control centre palette is unavailable", unavailable);
            return null;
        }
    }

    private static void installTileRefresh(ControlCentreModule module, ClassLoader loader, ThemeState state, List<HookHandle> hooks) {
        try {
            Class<?> pool = loader.loadClass("com.oplus.systemui.qs.base.res.SepQSResPool");
            Class<?> builder = loader.loadClass("com.oplus.systemui.qs.base.res.model.QSDrawableBuilder");
            Handler main = new Handler(Looper.getMainLooper());
            Runnable refresh = module::refreshTileMaterials;
            for (String name : List.of("updateTileViewDrawable", "updateHighLightTileViewDrawable", "updateMediaPanelDrawable")) {
                Method update = pool.getMethod(name, builder);
                hooks.add(module.hook(update).intercept(chain -> {
                    Object result = chain.proceed();
                    if (state.theme != PanelSettings.ShadeTheme.SYSTEM
                            || SystemClock.uptimeMillis() < state.restoreTilesUntil) {
                        main.removeCallbacks(refresh);
                        main.post(refresh);
                    }
                    return result;
                }));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG,
                    "Compact tile palette refresh is unavailable", unavailable);
        }
    }

    private static void installSliderStrokeTheme(ControlCentreModule module, ClassLoader loader,
            ThemeState state, List<HookHandle> hooks) {
        try {
            Class<?> adapter = loader.loadClass("com.oplusos.systemui.common.util.GradientStrokeLineAdapter");
            for (String name : List.of("getQsSeekBarBGBlurLightConfig", "getQsSeekBarPGBlurLightConfig")) {
                Method config = adapter.getMethod(name, boolean.class, boolean.class, boolean.class);
                hooks.add(module.hook(config).intercept(chain -> applyTheme(chain, 0, state.theme)));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            ModernHookRuntime.INSTANCE.log(Log.DEBUG, ControlCentreModule.TAG,
                    "Slider stroke palette is unavailable", unavailable);
        }
    }

    private static void installSliderTrackTheme(ControlCentreModule module, ClassLoader loader,
            ThemeState state, List<HookHandle> hooks) {
        try {
            Class<?> type = loader.loadClass("com.oplus.systemui.qs.base.seek.OplusQsVerticalSeekBar");
            Method update = type.getMethod("updateColor", boolean.class, boolean.class);
            Field mixed = type.getField("isDrawingWithMixColor");
            Method background = type.getMethod("setSeekBarBackgroundColor", ColorStateList.class);
            hooks.add(module.hook(update).intercept(chain -> {
                Object result = chain.proceed();
                PanelSettings.ShadeTheme theme = state.theme;
                Object bar = chain.getThisObject();
                if (theme != PanelSettings.ShadeTheme.SYSTEM && !mixed.getBoolean(bar)) {
                    background.invoke(bar, ColorStateList.valueOf(
                            theme == PanelSettings.ShadeTheme.LIGHT ? 0x68c3cad4 : 0x991b1b20));
                }
                return result;
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            ModernHookRuntime.INSTANCE.log(Log.DEBUG, ControlCentreModule.TAG,
                    "Solid slider track palette is unavailable", unavailable);
        }
    }

    // Keep the OEM blur, alpha and geometry. Only substitute the color inputs to the shader.
    private record GlassPalette(java.lang.reflect.Constructor<?> shader, Class<?> single, Method singleCopy,
            Class<?> multi, Method multiCopy, Method background, Method scale, Method alpha, Method placeholder,
            Method setScale, Method setAlpha) {
        static GlassPalette resolve(ClassLoader loader) {
            try {
                String prefix = "com.oplusos.systemui.common.blurability.";
                Class<?> mix = loader.loadClass(prefix + "MixColorWithShader");
                Class<?> config = loader.loadClass(prefix + "BlurMixConfig");
                Class<?> single = loader.loadClass(config.getName() + "$BlurMixSingleWithShader");
                Class<?> multi = loader.loadClass(config.getName() + "$BlurMixMultiWithShader");
                return new GlassPalette(mix.getConstructor(int.class, int.class, int.class, int.class),
                        single, single.getMethod("copy", mix),
                        multi, multi.getMethod("copy", mix, mix, float.class, boolean.class, int.class),
                        multi.getMethod("getBackgroundShaderParam"), config.getMethod("getMirrorScale"),
                        config.getMethod("getAlphaWithBlurAmount"), config.getMethod("getPlaceHolderColor"),
                        config.getMethod("setMirrorScale", float.class), config.getMethod("setAlphaWithBlurAmount", boolean.class));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        Object tile(Object stock, PanelSettings.ShadeTheme theme) {
            if (!multi.isInstance(stock)) return stock;
            try {
                boolean dark = theme == PanelSettings.ShadeTheme.DARK;
                Object foreground = shader.newInstance(5, dark ? 0x66262626 : 0x4d8c8c8c,
                        2, dark ? 0x66383838 : 0x80b2b2b2);
                return multiCopy.invoke(stock, foreground, background.invoke(stock), scale.invoke(stock),
                        alpha.invoke(stock), placeholder.invoke(stock));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return stock;
            }
        }

        Object backdrop(Object stock, PanelSettings.ShadeTheme theme) {
            if (!single.isInstance(stock)) return stock;
            try {
                boolean dark = theme == PanelSettings.ShadeTheme.DARK;
                Object shaderColors = shader.newInstance(5, dark ? 0xa6000000 : 0x56000000,
                        2, dark ? 0x33999999 : 0x88afbac5);
                Object themed = singleCopy.invoke(stock, shaderColors);
                setScale.invoke(themed, scale.invoke(stock));
                setAlpha.invoke(themed, alpha.invoke(stock));
                return themed;
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return stock;
            }
        }
    }

    // The QS resource pool rebuilds the already-bound materials when this repository emits.
    // The Android UI mode and the notification shade do not use this private QS state.
    static final class LivePalette {
        private final SharedPreferences settings;
        private final ThemeState state;
        private final Class<?> repositoryType;
        private final Object specialModeProvider;
        private final Field specialNightMode, modeMonitor, monitorController, nightMode;
        private final Method getListeners, updateFromSystem, updateConfiguration, getNight, setNight;
        private final Runnable refreshBackdrop;
        private final MirrorScale mirrorScale;
        private final Handler main = new Handler(Looper.getMainLooper());
        private Runnable finishMirrorPulse;
        private long retryAt;
        private PanelSettings.ShadeTheme applied;
        private Boolean stockNight;
        private boolean configurationNightAtOverride;

        LivePalette(ControlCentreModule module, ClassLoader loader, Object specialModeProvider,
                SharedPreferences settings, ThemeState state, List<HookHandle> hooks, Runnable refreshBackdrop) throws ReflectiveOperationException {
            this.settings = settings;
            this.state = state;
            this.refreshBackdrop = refreshBackdrop;
            this.mirrorScale = MirrorScale.resolve(loader);
            this.specialModeProvider = specialModeProvider;
            Class<?> specialMode = specialModeProvider.getClass();
            specialNightMode = ControlCentreModule.field(specialMode, "_isNightMode");
            modeMonitor = ControlCentreModule.field(specialMode, "specialModeUpdateMonitor");
            Class<?> monitor = loader.loadClass("com.oplus.systemui.separate.QSSpecialModeUpdateMonitorImpl");
            monitorController = ControlCentreModule.field(monitor, "configurationController");
            getListeners = loader.loadClass("com.android.systemui.statusbar.phone.ConfigurationControllerImpl")
                    .getMethod("getListeners");
            repositoryType = loader.loadClass("com.oplus.systemui.qs.res.data.repository.QSConfigurationRepository");
            nightMode = ControlCentreModule.field(repositoryType, "_isNightMode");
            Class<?> flow = loader.loadClass("kotlinx.coroutines.flow.MutableStateFlow");
            getNight = flow.getMethod("getValue");
            setNight = flow.getMethod("setValue", Object.class);
            updateFromSystem = repositoryType.getMethod("onUiModeChanged");
            updateConfiguration = repositoryType.getMethod("onConfigChanged", Configuration.class);
            hooks.add(module.hook(updateFromSystem).intercept(chain -> {
                // The system dark mode changed (Settings or the dark mode tile): "system" follows it right away.
                PanelSettings.ShadeTheme theme = selectedTheme(settings,
                        android.content.res.Resources.getSystem().getConfiguration().isNightModeActive());
                state.theme = theme;
                if (theme == PanelSettings.ShadeTheme.SYSTEM) return chain.proceed();
                try {
                    setNight.invoke(nightMode.get(chain.getThisObject()), theme == PanelSettings.ShadeTheme.DARK);
                    return null;
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    return chain.proceed();
                }
            }));
        }

        boolean refresh(Configuration configuration) {
            PanelSettings.ShadeTheme theme = selectedTheme(settings, configuration.isNightModeActive());
            state.theme = theme;
            if (theme == applied) return false;
            if (SystemClock.uptimeMillis() < retryAt) return false;
            if (applied == null && theme == PanelSettings.ShadeTheme.SYSTEM) {
                applied = theme;
                return false;
            }
            if (theme == PanelSettings.ShadeTheme.SYSTEM) {
                // The resource pool collects the updated builders asynchronously.
                state.restoreTilesUntil = SystemClock.uptimeMillis() + 1000;
            }
            try {
                Object monitor = modeMonitor.get(specialModeProvider);
                if (monitor == null) return retry();
                Object controller = monitorController.get(monitor);
                List<?> listeners = (List<?>) getListeners.invoke(controller);
                List<?> snapshot;
                synchronized (listeners) {
                    snapshot = new ArrayList<>(listeners);
                }
                List<?> repositories = snapshot.stream().filter(repositoryType::isInstance).toList();
                if (repositories.isEmpty()) return retry();

                Object specialNight = specialNightMode.get(specialModeProvider);
                boolean configurationNight = configuration.isNightModeActive();
                if (theme != PanelSettings.ShadeTheme.SYSTEM && stockNight == null) {
                    stockNight = (Boolean) getNight.invoke(specialNight);
                    configurationNightAtOverride = configurationNight;
                }
                boolean dark = theme == PanelSettings.ShadeTheme.SYSTEM
                        ? stockNight != null && configurationNight == configurationNightAtOverride
                                ? stockNight : configurationNight
                        : theme == PanelSettings.ShadeTheme.DARK;
                setNight.invoke(specialNight, dark);
                boolean sameNight = true;
                for (Object repository : repositories) {
                    Object nightFlow = nightMode.get(repository);
                    Object before = getNight.invoke(nightFlow);
                    updateFromSystem.invoke(repository);
                    sameNight &= java.util.Objects.equals(before, getNight.invoke(nightFlow));
                    updateConfiguration.invoke(repository, new Configuration(configuration));
                }
                if (sameNight) rebuildBlurBuilders();
                applied = theme;
                if (theme == PanelSettings.ShadeTheme.SYSTEM) stockNight = null;
                refreshBackdrop.run();
                ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                        "Control centre palette updated live: " + theme + ", unchanged night flag=" + sameNight, null);
                return true;
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG,
                        "Unable to update the live control centre palette", unavailable);
                return retry();
            }
        }

        private boolean retry() {
            retryAt = SystemClock.uptimeMillis() + 100;
            return false;
        }

        boolean awaitingApply() {
            return state.theme != applied;
        }

        private void rebuildBlurBuilders() throws ReflectiveOperationException {
            if (mirrorScale == null) return;
            if (finishMirrorPulse != null) {
                main.removeCallbacks(finishMirrorPulse);
                finishMirrorPulse.run();
            }
            float original = mirrorScale.read();
            // The ColorOS blur builders collect mirror scale as well as night mode. A one-ULP
            // pulse invalidates those builders when the night StateFlow suppresses an equal value.
            float pulse = Math.nextDown(original);
            mirrorScale.write(pulse);
            finishMirrorPulse = () -> {
                finishMirrorPulse = null;
                try {
                    if (mirrorScale.read() == pulse) mirrorScale.write(original);
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG,
                            "Unable to restore the control centre mirror scale", unavailable);
                }
            };
            main.postDelayed(finishMirrorPulse, 80);
        }
    }

    private record MirrorScale(Method get, Method set) {
        static MirrorScale resolve(ClassLoader loader) {
            try {
                Class<?> pool = loader.loadClass("com.oplus.systemui.qs.base.res.BaseQSResPool");
                return new MirrorScale(pool.getMethod("getMirrorBlurScaleValue"),
                        pool.getMethod("updateMirrorScaleValue", float.class));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        float read() throws ReflectiveOperationException {
            return ((Number) get.invoke(null)).floatValue();
        }

        void write(float value) throws ReflectiveOperationException {
            set.invoke(null, value);
        }
    }

    private static Runnable installBackdrop(ControlCentreModule module, ClassLoader loader,
            ThemeState state, List<HookHandle> hooks) throws ReflectiveOperationException {
        Class<?> scrim = loader.loadClass("com.oplus.systemui.statusbar.phone.ScrimControllerExImp");
        Class<?> platform = loader.loadClass("com.oplusos.systemui.common.util.NotifiAndQsPlatformBlurExKt");
        Method mix = platform.getDeclaredMethod("panelPlatformMixConfig", Context.class, boolean.class, boolean.class);
        Method getMix = scrim.getDeclaredMethod("getPanelPlatformMixConfig");
        Field context = ControlCentreModule.field(scrim, "context");
        Field enteringBouncer = ControlCentreModule.field(scrim, "isEnteringBouncer");
        Class<?> overlay = loader.loadClass("com.oplusos.systemui.common.blurability.BlurMixConfig$OverlayColor");
        Method alphaTracksBlur = mix.getReturnType().getMethod("getAlphaWithBlurAmount");
        Method refresh = scrim.getMethod("updateBehindMixConfig");
        // Explicit modes style the shared scrim on both pages, including direct entry to notifications.
        Set<Object> scrims = Collections.newSetFromMap(new WeakHashMap<>());
        ThreadLocal<PanelSettings.ShadeTheme> backdropTheme = new ThreadLocal<>();
        GlassPalette glass = GlassPalette.resolve(loader);
        try {
            Class<?> proxy = loader.loadClass("com.oplusos.systemui.common.blurability.ViewBlurProxy");
            Method mirror = platform.getMethod("applyPanelMirrorScale", boolean.class, float.class, proxy);
            hooks.add(module.hook(mirror).intercept(chain -> {
                if (state.theme == PanelSettings.ShadeTheme.SYSTEM || !(boolean) chain.getArg(0)) {
                    return chain.proceed();
                }
                Object[] args = chain.getArgs().toArray();
                args[0] = false;
                return chain.proceed(args);
            }));
        } catch (ClassNotFoundException | NoSuchMethodException unavailable) {
            // Some ROMs have no split-shade mirror scaling.
        }
        hooks.add(module.hook(mix).intercept(chain -> {
            PanelSettings.ShadeTheme theme = backdropTheme.get();
            Object stock = applyTheme(chain, 2, theme);
            return glass != null && theme != null ? glass.backdrop(stock, theme) : stock;
        }));
        hooks.add(module.hook(getMix).intercept(chain -> {
            PanelSettings.ShadeTheme theme = state.theme;
            Object controller = chain.getThisObject();
            synchronized (scrims) {
                scrims.add(controller);
            }
            if (theme == PanelSettings.ShadeTheme.SYSTEM) return chain.proceed();
            backdropTheme.set(theme);
            try {
                Object stock = chain.proceed();
                if (overlay.isInstance(stock) && !enteringBouncer.getBoolean(controller)) {
                    try {
                        return mix.invoke(null, context.get(controller), !(boolean) alphaTracksBlur.invoke(stock),
                                theme == PanelSettings.ShadeTheme.DARK);
                    } catch (ReflectiveOperationException | RuntimeException unavailable) {
                        return stock;
                    }
                }
                return stock;
            } finally {
                backdropTheme.remove();
            }
        }));
        return () -> {
            List<Object> controllers;
            synchronized (scrims) {
                controllers = new ArrayList<>(scrims);
            }
            for (Object controller : controllers) {
                try {
                    refresh.invoke(controller);
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG,
                            "Unable to update the control centre backdrop", unavailable);
                }
            }
        };
    }

    /**
     * The theme to apply. ONextBox: "system" in dark mode applies the dark palette, so the tiles turn dark with the
     * system dark mode (Settings or the dark mode tile); the stock ColorOS 17 glass tiles barely change on their own.
     * In light mode "system" leaves the firmware palette alone.
     */
    private static PanelSettings.ShadeTheme selectedTheme(SharedPreferences settings, boolean systemNight) {
        try {
            if (settings.getBoolean(PanelSettings.ENABLED, false)) {
                PanelSettings.ShadeTheme chosen = PanelSettings.ShadeTheme.read(settings);
                return chosen == PanelSettings.ShadeTheme.SYSTEM && systemNight ? PanelSettings.ShadeTheme.DARK : chosen;
            }
        } catch (RuntimeException unavailable) {
            // Use the firmware theme if remote preferences are unavailable.
        }
        return PanelSettings.ShadeTheme.SYSTEM;
    }

    private static Object applyTheme(Chain chain, int index, PanelSettings.ShadeTheme theme) throws Throwable {
        if (theme == null || theme == PanelSettings.ShadeTheme.SYSTEM) return chain.proceed();
        boolean dark = theme == PanelSettings.ShadeTheme.DARK;
        if (Boolean.valueOf(dark).equals(chain.getArg(index))) return chain.proceed();
        Object[] args = chain.getArgs().toArray();
        args[index] = dark;
        return chain.proceed(args);
    }
}
