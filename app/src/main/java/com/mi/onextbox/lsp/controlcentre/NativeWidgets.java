package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.media.session.MediaController;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.util.Log;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

final class NativeWidgets {
    static final class Api {
        private final Constructor<?> brightness, volume, mediaSize;
        private final GroupedSliderApi groupedSliders;
        private final Method created, deformation, inner, setListening;
        private final Method bindMedia, createMedia, recycleMedia;
        private final Method setSliderRadius, sliderIcon, sliderSeekBar;
        private final HorizontalSliderMaterial sliderMaterial;
        private final Method normalMediaLayout, mediaArtworkLighting, mediaBackground, mediaLaunchBounds, mediaLaunchGhost;
        private final Method inflateView, finishMediaInflation;
        private final Method mediaAnimationFrame, mediaDebugEnabled, seekTimeSize, setAnimationSeekbar;
        private final Method largeMediaLayout, largeAnimationBar, seekProgressChanged, initSeekModel, bindSeekProgress,
                editSeekMode, setSeekColors, refreshArtworkLight;
        private final Field mediaAnimationSource, artworkLight;
        private final Constructor<?> mediaActionButton, mediaPlaybackButton;
        private final ThreadLocal<Boolean> inflatingLargePlayer = new ThreadLocal<>();
        private final ThreadLocal<Boolean> drawingYamadaAnimation = new ThreadLocal<>();
        private final MediaTileLayout.Api mediaLayout;
        private final MediaSeekbarAppearance.Controls largeControls;
        private final MediaSeekbarAppearance.IntentBar intentBar;
        private final Map<View, WeakReference<MediaTileLayout>> mediaLayouts = new WeakHashMap<>();
        private final Map<View, WeakReference<MediaTileLayout>> launchElements = new WeakHashMap<>();
        private final Map<View, MediaSeekbarAppearance> largeAppearances = new WeakHashMap<>();
        private final Map<View, Float> sliderWidths = new WeakHashMap<>();
        private final Map<ProgressBar, SliderContour> sliderContours = new WeakHashMap<>();
        private final Map<View, Float> sliderRadii = new WeakHashMap<>();
        private final Map<View, Float> stockSliderRadii = new WeakHashMap<>();

        Api(ClassLoader loader, Class<?> model, Class<?> stub) throws ReflectiveOperationException {
            String holder = "com.oplus.systemui.plugins.qs.customize.view.viewholder.";
            Class<?> base = loader.loadClass(holder + "BaseEditableViewHolder");
            Constructor<?> separateBrightness = null, separateVolume = null;
            GroupedSliderApi grouped = null;
            try {
                separateBrightness = loader.loadClass(holder + "EditableBrightnessViewHolder")
                        .getConstructor(Context.class, ViewGroup.class, model);
                separateVolume = loader.loadClass(holder + "EditableVolumeViewHolder")
                        .getConstructor(Context.class, ViewGroup.class, model);
            } catch (ClassNotFoundException | NoSuchMethodException separateUnavailable) {
                grouped = new GroupedSliderApi(loader, holder, base, model);
            }
            brightness = separateBrightness;
            volume = separateVolume;
            groupedSliders = grouped;
            created = base.getMethod("onViewCreated");
            deformation = base.getMethod("getDeformationContainer");
            inner = deformation.getReturnType().getMethod("getCurrInnerView");
            setListening = base.getMethod("setListening", boolean.class);
            bindMedia = stub.getMethod("bindQSElement", String.class, Context.class);
            Class<?> span = loader.loadClass("com.android.systemui.plugins.qs.SpanSizeInPlugin");
            mediaSize = span.getConstructor(int.class, int.class);
            createMedia = bindMedia.getReturnType().getMethod("createView", span, boolean.class, boolean.class);
            recycleMedia = bindMedia.getReturnType().getMethod("recycle", span, View.class);
            Class<?> slider = loader.loadClass("com.oplus.systemui.qs.base.seek.OplusQsBaseToggleSliderLayout");
            setSliderRadius = optionalMethod(slider, "setCornerRadius", float.class);
            sliderIcon = slider.getMethod("getToggleView");
            sliderSeekBar = slider.getMethod("getSlider");
            sliderMaterial = HorizontalSliderMaterial.resolve(loader);
            Class<?> normalMedia = loader.loadClass("com.oplus.systemui.qs.media.OplusQsNormalMediaPanelView");
            normalMediaLayout = normalMedia.getDeclaredMethod("updateCapsuleLayout");
            mediaBackground = optionalMethod(normalMedia.getSuperclass(), "getTransitionDrawable");
            Field light;
            try {
                light = mediaBackground == null ? null
                        : ControlCentreModule.field(mediaBackground.getReturnType(), "mediaLightDrawable");
            } catch (NoSuchFieldException unavailable) {
                light = null;
            }
            artworkLight = light;
            Method lighting;
            try {
                lighting = normalMedia.getSuperclass().getDeclaredMethod("updateMultiLightForCurrentTrack",
                        loader.loadClass("com.android.systemui.media.controls.shared.model.MediaData"));
            } catch (NoSuchMethodException unavailable) {
                lighting = null;
            }
            mediaArtworkLighting = lighting;
            Class<?> animator = loader.loadClass("com.android.systemui.animation.OplusMediaPanelAnimator");
            Class<?> panelState = loader.loadClass(animator.getName() + "$MediaPanelState");
            Class<?> transitionState = loader.loadClass("com.android.systemui.animation.TransitionAnimator$State");
            mediaLaunchBounds = animator.getDeclaredMethod("calculateLocValue$default",
                    animator, View.class, panelState, int.class);
            mediaLaunchGhost = animator.getDeclaredMethod("viewAddGhostView",
                    View.class, boolean.class, View.class, transitionState, transitionState);
            inflateView = LayoutInflater.class.getDeclaredMethod("createViewFromTag",
                    View.class, String.class, Context.class, AttributeSet.class, boolean.class);
            finishMediaInflation = normalMedia.getSuperclass().getDeclaredMethod("onFinishInflate");
            setAnimationSeekbar = optionalMethod(normalMedia.getSuperclass(), "setCouiSeekBarView", View.class);
            largeAnimationBar = optionalMethod(normalMedia.getSuperclass(), "getCouiSeekBar");
            refreshArtworkLight = optionalMethod(normalMedia.getSuperclass(), "access$refreshMultiLightEffect",
                    normalMedia.getSuperclass(), boolean.class, String.class);
            Class<?> largeMedia;
            try {
                largeMedia = loader.loadClass("com.oplus.systemui.qs.media.SepQsLargeMediaPanelView");
            } catch (ClassNotFoundException olderPanel) {
                largeMedia = loader.loadClass("com.oplus.systemui.qs.media.OplusQsLargeMediaPanelView");
            }
            seekTimeSize = optionalMethod(largeMedia, "setSeekTimeTextSize", int.class);
            largeMediaLayout = optionalMethod(largeMedia, "updateCapsuleLayout");
            largeControls = new MediaSeekbarAppearance.Controls(loader);
            MediaSeekbarAppearance.IntentBar bar = null;
            Method seekObserverUpdate = null, modelInit = null, progressBind = null, seekEdit = null, seekColors = null;
            try {
                Class<?> observer = loader.loadClass("com.oplus.systemui.qs.media.OplusQsMediaPanelViewSeekBarObserver");
                String seekModel = "com.android.systemui.media.controls.ui.viewmodel.SeekBarViewModel";
                Class<?> progress = loader.loadClass(seekModel + "$Progress");
                seekObserverUpdate = observer.getDeclaredMethod("onChanged", progress);
                modelInit = largeMedia.getDeclaredMethod("initSeekBarParams", loader.loadClass(seekModel + "$Factory"));
                progressBind = largeMedia.getDeclaredMethod("bindMediaProgress", MediaController.class);
                seekEdit = largeMedia.getDeclaredMethod("editModeChange", boolean.class);
                seekColors = largeMedia.getDeclaredMethod("setSeekBarColor", ColorStateList.class);
                bar = new MediaSeekbarAppearance.IntentBar(largeMedia, observer, progress);
            } catch (ReflectiveOperationException unavailable) {
                Log.d(ControlCentreModule.TAG, "Native detailed media seekbar is unavailable: " + unavailable);
            }
            intentBar = bar;
            seekProgressChanged = seekObserverUpdate;
            initSeekModel = modelInit;
            bindSeekProgress = progressBind;
            editSeekMode = seekEdit;
            setSeekColors = seekColors;
            mediaAnimationFrame = optionalMethod(animator, "expand", float.class);
            mediaAnimationSource = ControlCentreModule.field(animator, "mediaSimpleViewProvider");
            mediaDebugEnabled = loader.loadClass("com.oplusos.systemui.common.util.LogUtil")
                    .getDeclaredMethod("getNormalDebug");
            mediaActionButton = loader.loadClass("com.oplus.systemui.qs.media.OplusLottieButton")
                    .getConstructor(Context.class, AttributeSet.class);
            Constructor<?> playbackButton;
            try {
                playbackButton = loader.loadClass("com.oplus.systemui.qs.media.OplusQsPlayPauseButton")
                        .getConstructor(Context.class, AttributeSet.class);
            } catch (ClassNotFoundException | NoSuchMethodException olderPlayer) {
                playbackButton = null;
            }
            mediaPlaybackButton = playbackButton;
            mediaLayout = new MediaTileLayout.Api(loader);
        }

        void install(ControlCentreModule module, List<HookHandle> hooks) {
            installHorizontalSliderHooks(module, hooks);
            if (setSliderRadius != null) hooks.add(module.hook(setSliderRadius).intercept(chain -> {
                View view = (View) chain.getThisObject();
                Float widthProgress = sliderWidths.get(view);
                float stockRadius = (float) chain.getArg(0);
                if (widthProgress != null) stockSliderRadii.put(view, stockRadius);
                Float requested = sliderRadii.get(view);
                if (requested != null) return chain.proceed(new Object[]{requested});
                if (widthProgress == null || widthProgress == 0) return chain.proceed();
                return chain.proceed(new Object[]{stockRadius * (1f - .21f * widthProgress)});
            }));
            hooks.add(module.hook(normalMediaLayout).intercept(chain -> {
                MediaTileLayout layout = layoutOf(chain.getThisObject());
                return layout != null && layout.usesCustomLayout() ? null : chain.proceed();
            }));
            if (mediaArtworkLighting != null) {
                hooks.add(module.hook(mediaArtworkLighting).intercept(chain -> {
                    MediaTileLayout layout = layoutOf(chain.getThisObject());
                    return layout != null && layout.isHorizontal() ? null : chain.proceed();
                }));
            }
            hooks.add(module.hook(mediaLaunchBounds).intercept(chain ->
                    excludesFromLaunch(chain.getArg(1)) ? null : chain.proceed()));
            hooks.add(module.hook(mediaLaunchGhost).intercept(chain ->
                    excludesFromLaunch(chain.getArg(0)) || excludesFromLaunch(chain.getArg(2)) ? null : chain.proceed()));
            hooks.add(module.hook(inflateView).intercept(chain -> {
                if (!Boolean.TRUE.equals(inflatingLargePlayer.get()) || !"ImageButton".equals(chain.getArg(1))) {
                    return chain.proceed();
                }
                Context context = (Context) chain.getArg(2);
                AttributeSet attrs = (AttributeSet) chain.getArg(3);
                int id = attrs.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", 0);
                if (id == 0) return chain.proceed();
                return switch (context.getResources().getResourceEntryName(id)) {
                    case "oplus_media_panel_action_pre", "oplus_media_panel_action_next" ->
                            mediaActionButton.newInstance(context, attrs);
                    case "oplus_media_panel_action_play_or_pause" -> mediaPlaybackButton == null
                            ? chain.proceed() : mediaPlaybackButton.newInstance(context, attrs);
                    default -> chain.proceed();
                };
            }));
            hooks.add(module.hook(finishMediaInflation).intercept(chain -> {
                if (Boolean.TRUE.equals(inflatingLargePlayer.get()) && chain.getThisObject() instanceof ViewGroup panel) {
                    addMissingMediaPlaceholders(panel);
                }
                return chain.proceed();
            }));
            if (seekTimeSize != null) hooks.add(module.hook(seekTimeSize).intercept(chain -> {
                if (!(chain.getThisObject() instanceof View view) || !largeAppearances.containsKey(view)) {
                    return chain.proceed();
                }
                int size = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11,
                        view.getResources().getDisplayMetrics()));
                return chain.proceed(new Object[]{size});
            }));
            if (largeMediaLayout != null) hooks.add(module.hook(largeMediaLayout).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(chain.getThisObject());
                if (appearance != null) appearance.layoutControls(largeControls);
                return result;
            }));
            if (largeAnimationBar != null) {
                hooks.add(module.hook(largeAnimationBar).intercept(chain -> {
                    var appearance = largeAppearances.get(chain.getThisObject());
                    return appearance == null ? chain.proceed() : appearance.animationBar();
                }));
            }
            if (intentBar != null) installIntentBarHooks(module, hooks);
            if (mediaAnimationFrame != null) {
                hooks.add(module.hook(mediaAnimationFrame).intercept(chain -> {
                    logExpandedPlayer(chain.getThisObject(), (float) chain.getArg(0));
                    Object source = mediaAnimationSource.get(chain.getThisObject());
                    if (layoutOf(source) == null && !largeAppearances.containsKey(source)) return chain.proceed();
                    drawingYamadaAnimation.set(true);
                    try {
                        return chain.proceed();
                    } finally {
                        drawingYamadaAnimation.remove();
                    }
                }));
                hooks.add(module.hook(mediaDebugEnabled).intercept(chain ->
                        Boolean.TRUE.equals(drawingYamadaAnimation.get()) ? false : chain.proceed()));
            }
        }

        private boolean expandedPlayerLogged;

        /**
         * Once, when the stock media player first expands to full screen: logs the views the stock animator
         * holds, so the rail media panel can host the stock expanded player.
         */
        private boolean expandSeen;

        private void logExpandedPlayer(Object animator, float fraction) {
            if (!expandSeen) {
                expandSeen = true;
                diag("expand hook fired, fraction=" + fraction + " animator=" + animator.getClass().getName());
            }
            if (expandedPlayerLogged || fraction < .99f) return;
            expandedPlayerLogged = true;
            try {
                for (Class<?> type = animator.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                    for (Field field : type.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                        field.setAccessible(true);
                        Object value = field.get(animator);
                        String shown = value == null ? "null" : value.getClass().getName();
                        if (value instanceof View view) {
                            shown += " " + view.getWidth() + "x" + view.getHeight() + " " + idName(view)
                                    + " parent=" + (view.getParent() == null ? null : view.getParent().getClass().getName());
                            diag(field.getName() + " = " + shown);
                            if (view instanceof ViewGroup group) logTree(group, 1);
                        } else {
                            diag(field.getName() + " = " + shown);
                        }
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                diag("unable to log: " + error);
            }
        }

        private static void logTree(ViewGroup group, int depth) {
            if (depth > 3) return;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                diag("  ".repeat(depth) + child.getClass().getName()
                        + " " + idName(child) + " " + child.getWidth() + "x" + child.getHeight());
                if (child instanceof ViewGroup inner) logTree(inner, depth + 1);
            }
        }

        /** Goes to the LSPosed module log (ColorOS drops the module's own logcat lines). */
        private static void diag(String message) {
            com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                    "Expanded media: " + message, null);
        }

        private static String idName(View view) {
            try {
                return view.getId() == View.NO_ID ? "" : view.getResources().getResourceEntryName(view.getId());
            } catch (RuntimeException missing) {
                return "#" + Integer.toHexString(view.getId());
            }
        }

        private void installHorizontalSliderHooks(ControlCentreModule module, List<HookHandle> hooks) {
            ClassLoader loader = sliderSeekBar.getDeclaringClass().getClassLoader();
            try {
                Class<?> mirror = loader.loadClass(
                        "com.oplus.systemui.statusbar.policy.OplusQsBrightnessSliderMirrorController");
                Method show = mirror.getMethod("showMirror", View.class);
                Field container = inheritedField(mirror, "mBrightnessMirror");
                hooks.add(module.hook(show).intercept(chain -> {
                    if (horizontalSlider(chain.getArg(0))) return null;
                    float ratio = sliderContourRatio(chain.getArg(0));
                    Object result = chain.proceed();
                    if (container.get(chain.getThisObject()) instanceof View root) {
                        applySliderContour(findSliderLayout(root), ratio, false);
                    }
                    return result;
                }));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.w(ControlCentreModule.TAG, "Brightness mirror adapter unavailable", unavailable);
            }
            installMirrorPressFix(module, hooks, loader);
            Method draw = optionalMethod(sliderSeekBar.getReturnType(), "onDraw", Canvas.class);
            if (draw != null) {
                hooks.add(module.hook(draw).intercept(chain -> {
                    ProgressBar bar = (ProgressBar) chain.getThisObject();
                    SliderContour contour = sliderContours.get(bar);
                    if (contour == null || bar.getWidth() == 0 || bar.getHeight() == 0) return chain.proceed();
                    contour.drawNative((Canvas) chain.getArg(0), bar, sliderMaterial);
                    return null;
                }));
            }
            try {
                Class<?> manager = loader.loadClass("com.oplus.systemui.qs.slider.OplusQsSliderDetailAnimationManager");
                Class<?> onReady = loader.loadClass("kotlin.jvm.functions.Function0");
                Class<?> callback = loader.loadClass(
                        "com.oplusos.systemui.common.viewdialog.model.ViewDialogAnimationManager$AnimationCallBack");
                Method show = manager.getDeclaredMethod("showDetailFromView", View.class, int.class, onReady, callback);
                Method hide = manager.getDeclaredMethod("hideDetailToView", View.class, String.class, int.class);
                hooks.add(module.hook(show).intercept(chain -> horizontalSlider(chain.getArg(0))
                        ? chain.proceed(new Object[]{null, chain.getArg(1), chain.getArg(2), chain.getArg(3)})
                        : chain.proceed()));
                hooks.add(module.hook(hide).intercept(chain -> horizontalSlider(chain.getArg(0))
                        ? chain.proceed(new Object[]{null, chain.getArg(1), chain.getArg(2)})
                        : chain.proceed()));
                Class<?> pair = loader.loadClass("kotlin.Pair");
                Method animationViews = manager.getDeclaredMethod("getAnimationViews", View.class, pair);
                Method source = animationViews.getReturnType().getMethod("getFromSlider");
                Method detail = animationViews.getReturnType().getMethod("getDetailSlider");
                hooks.add(module.hook(animationViews).intercept(chain -> {
                    Object result = chain.proceed();
                    if (result != null) {
                        applySliderContour(detail.invoke(result), sliderContourRatio(source.invoke(result)), true);
                    }
                    return result;
                }));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.w(ControlCentreModule.TAG, "Horizontal slider detail adapter unavailable", unavailable);
            }
        }

        /**
         * While brightness is dragged SystemUI hides the panel and shows a copy of the slider (the mirror) over the
         * slider's place. It takes the press shrink out of that place only when the slider view itself is scaled; our
         * press scales the tile around it, so the full-size copy landed on the shrunken tile's top left corner, a few
         * pixels low and to the right (리노 12-28). This moves the copy back to where the slider rests.
         */
        private void installMirrorPressFix(ControlCentreModule module, List<HookHandle> hooks, ClassLoader loader) {
            try {
                Class<?> mirror = loader.loadClass(
                        "com.oplus.systemui.statusbar.policy.OplusQsBrightnessSliderMirrorController");
                Method place = mirror.getDeclaredMethod("setMirrorTranslationAndSize");
                Method origin = mirror.getMethod("getOriginView");
                Field container = inheritedField(mirror, "mBrightnessMirror");
                hooks.add(module.hook(place).intercept(chain -> {
                    Object result = chain.proceed();
                    if (container.get(chain.getThisObject()) instanceof View root
                            && origin.invoke(chain.getThisObject()) instanceof View slider) {
                        float[] shift = TileGrid.pressShift(slider);
                        if (shift != null) {
                            root.setTranslationX(root.getTranslationX() - shift[0]);
                            root.setTranslationY(root.getTranslationY() - shift[1]);
                            if (!mirrorShiftLogged) {
                                mirrorShiftLogged = true;
                                com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                                        "Brightness mirror: took the press shrink out of its place, "
                                                + Math.round(shift[0]) + "," + Math.round(shift[1]) + " px", null);
                            }
                        }
                    }
                    return result;
                }));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG,
                        "Brightness mirror: press shrink fix unavailable", unavailable);
            }
        }

        private boolean mirrorShiftLogged;

        private static Field inheritedField(Class<?> type, String name) throws NoSuchFieldException {
            for (Class<?> owner = type; owner != null; owner = owner.getSuperclass()) {
                try {
                    return ControlCentreModule.field(owner, name);
                } catch (NoSuchFieldException absent) {
                    // The mirror container belongs to a base controller on some builds.
                }
            }
            throw new NoSuchFieldException(name);
        }

        private View findSliderLayout(View root) {
            if (sliderSeekBar.getDeclaringClass().isInstance(root)) return root;
            if (root instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    View slider = findSliderLayout(group.getChildAt(i));
                    if (slider != null) return slider;
                }
            }
            return null;
        }

        private static float sliderContourRatio(Object candidate) {
            if (candidate instanceof View slider && slider.getParent() instanceof SliderFrame frame
                    && !frame.horizontal && frame.squircle) {
                return frame.customRadius / Math.max(1, Math.min(frame.getWidth(), frame.getHeight()));
            }
            return -1;
        }

        private void applySliderContour(Object slider, float ratio, boolean detail) {
            if (slider == null) return;
            try {
                if (!(sliderSeekBar.invoke(slider) instanceof ProgressBar bar)) return;
                SliderContour current = sliderContours.get(bar);
                if (current != null && current.ratio == ratio && current.detail == detail) return;
                if (current != null) current.release();
                if (ratio < 0) {
                    sliderContours.remove(bar);
                } else {
                    SliderContour contour = new SliderContour(ratio);
                    contour.detail = detail;
                    contour.layout = new WeakReference<>((View) slider);
                    sliderContours.put(bar, contour);
                    bar.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                        @Override public void onViewAttachedToWindow(View view) {}
                        @Override public void onViewDetachedFromWindow(View view) {
                            contour.release();
                            view.removeOnAttachStateChangeListener(this);
                        }
                    });
                }
                bar.invalidate();
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                Log.d(ControlCentreModule.TAG, "Transient slider contour unavailable", unavailable);
            }
        }

        private static boolean horizontalSlider(Object candidate) {
            return candidate instanceof View slider && slider.getParent() instanceof SliderFrame frame
                    && frame.horizontal;
        }

        private void installIntentBarHooks(ControlCentreModule module, List<HookHandle> hooks) {
            hooks.add(module.hook(seekProgressChanged).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(intentBar.observerPanel.get(chain.getThisObject()));
                if (appearance != null) {
                    appearance.setPlaying(intentBar, intentBar.progressPlaying.getBoolean(chain.getArg(0)));
                    appearance.syncProgress(intentBar);
                }
                return result;
            }));
            hooks.add(module.hook(initSeekModel).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(chain.getThisObject());
                if (appearance != null) {
                    appearance.attachModel(intentBar);
                    appearance.syncProgress(intentBar);
                }
                return result;
            }));
            hooks.add(module.hook(bindSeekProgress).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(chain.getThisObject());
                if (appearance != null) appearance.syncProgress(intentBar);
                return result;
            }));
            hooks.add(module.hook(editSeekMode).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(chain.getThisObject());
                if (appearance != null) appearance.syncProgress(intentBar);
                return result;
            }));
            hooks.add(module.hook(setSeekColors).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(chain.getThisObject());
                if (appearance != null) appearance.updateColors(intentBar, (ColorStateList) chain.getArg(0));
                return result;
            }));
            if (refreshArtworkLight != null) {
                hooks.add(module.hook(refreshArtworkLight).intercept(chain -> {
                    Object result = chain.proceed();
                    var appearance = largeAppearances.get(chain.getArg(0));
                    if (appearance != null) appearance.updateArtworkLight(intentBar);
                    return result;
                }));
            }
        }

        private static Method optionalMethod(Class<?> owner, String name, Class<?>... parameters) {
            try {
                return owner.getDeclaredMethod(name, parameters);
            } catch (NoSuchMethodException unavailable) {
                return null;
            }
        }

        private void addMissingMediaPlaceholders(ViewGroup panel) {
            for (String name : new String[]{"oplus_media_blur_overlay_placeholder", "oplus_media_volume_seekbar_placeholder",
                    "oplus_media_container_seekbar_placeholder", "oplus_media_container_couiseekbar_placeholder",
                    "oplus_media_favorite_placeholder", "oplus_media_lyric_placeholder", "oplus_media_output_placeholder"}) {
                int id = panel.getResources().getIdentifier(name, "id", "com.android.systemui");
                if (id == 0 || panel.findViewById(id) != null) continue;
                View placeholder = new View(panel.getContext());
                placeholder.setId(id);
                placeholder.setVisibility(View.GONE);
                panel.addView(placeholder, 0, 0);
            }
        }

        private boolean excludesFromLaunch(Object element) {
            var reference = launchElements.get(element);
            var layout = reference == null ? null : reference.get();
            return layout != null && layout.excludesFromLaunch((View) element);
        }

        private MediaTileLayout layoutOf(Object player) {
            var reference = mediaLayouts.get(player);
            return reference == null ? null : reference.get();
        }

        private Drawable artworkLightOf(View player) throws ReflectiveOperationException {
            if (artworkLight == null) return null;
            Object light = artworkLight.get(mediaBackground.invoke(player));
            return light instanceof Drawable drawable ? drawable : null;
        }
    }

    private record GroupedSliderApi(Constructor<?> holder, Method clearRadiusListener, Class<?> sliderType) {
        GroupedSliderApi(ClassLoader loader, String prefix, Class<?> base, Class<?> model)
                throws ReflectiveOperationException {
            this(resolveHolder(loader, prefix, base, model),
                    loader.loadClass("com.oplus.systemui.qs.base.seek.OplusQsBaseToggleSliderLayout")
                            .getMethod("setOnRadiusUpdateListener", loader.loadClass("kotlin.jvm.functions.Function2")),
                    loader.loadClass("com.oplus.systemui.plugins.qs.widget.OplusQsToggleSliderLayout"));
        }

        private static Constructor<?> resolveHolder(ClassLoader loader, String prefix, Class<?> base, Class<?> model)
                throws ReflectiveOperationException {
            return loader.loadClass(prefix + "EditableBrightnessVolumeViewHolder").asSubclass(base)
                    .getConstructor(Context.class, ViewGroup.class, model);
        }
    }

    static final class SliderPair {
        private final Api api;
        private final Context context;
        private final Object model;
        private Object holder;
        private View brightness, volume;
        private int users;
        private boolean brightnessListening, volumeListening, listening;
        private boolean failed;

        static SliderPair create(Api api, Context context, Object model) {
            return api.groupedSliders == null ? null : new SliderPair(api, context, model);
        }

        private SliderPair(Api api, Context context, Object model) {
            this.api = api;
            this.context = context;
            this.model = model;
        }

        boolean failed() { return failed; }

        View acquire(boolean bright) throws ReflectiveOperationException {
            if (holder == null) {
                GroupedSliderApi grouped = api.groupedSliders;
                Object newHolder = grouped.holder().newInstance(context, new FrameLayout(context), model);
                View container = (View) api.inner.invoke(api.deformation.invoke(newHolder));
                if (container == null) throw new IllegalStateException("Missing ColorOS slider container");
                View newBrightness = findSlider(container, grouped, "brightness_slider");
                View newVolume = findSlider(container, grouped, "qs_volume_slider_layout");
                api.created.invoke(newHolder);
                // The original callback adjusts the outline around both sliders in their old container.
                grouped.clearRadiusListener().invoke(newBrightness, (Object) null);
                ((ViewGroup) newBrightness.getParent()).removeView(newBrightness);
                ((ViewGroup) newVolume.getParent()).removeView(newVolume);
                holder = newHolder;
                brightness = newBrightness;
                volume = newVolume;
            }
            users++;
            return bright ? brightness : volume;
        }

        private static View findSlider(View container, GroupedSliderApi api, String name) {
            int id = container.getResources().getIdentifier(name, "id", "com.android.systemui");
            View slider = id == 0 ? null : container.findViewById(id);
            if (!api.sliderType().isInstance(slider) || !(slider.getParent() instanceof ViewGroup)) {
                throw new IllegalStateException("Missing ColorOS slider " + name);
            }
            return slider;
        }

        void setListening(boolean bright, boolean enabled) throws ReflectiveOperationException {
            if (bright) brightnessListening = enabled;
            else volumeListening = enabled;
            boolean next = brightnessListening || volumeListening;
            if (listening == next) return;
            api.setListening.invoke(holder, next);
            listening = next;
        }

        void release() {
            if (--users != 0) return;
            holder = null;
            brightness = volume = null;
            listening = false;
        }
    }

    static final class Slider implements TileSource {
        private final Api api;
        private final Context context;
        private final Object model;
        private final boolean brightness;
        private final SliderPair pair;
        private Object holder;
        private boolean acquiredFromPair;
        private boolean listening;

        Slider(Api api, Context context, Object model, boolean brightness, SliderPair pair) {
            this.api = api;
            this.context = context;
            this.model = model;
            this.brightness = brightness;
            this.pair = pair;
        }

        @Override public String id() {
            return SystemControls.SLIDER_SPEC + (brightness ? "/brightness" : "/volume");
        }
        @Override public TileLayout.Span defaultSize() { return TileLayout.Span.TALL; }
        @Override public TileLayout.Span allowedSize(TileLayout.Span proposed) {
            if (proposed.columns() < 2) return TileLayout.Span.TALL;
            return proposed.rows() == 1 ? TileLayout.Span.WIDE : TileLayout.Span.LARGE;
        }
        @Override public List<TileLayout.Span> resizeSizes() {
            return List.of(TileLayout.Span.TALL, TileLayout.Span.LARGE, TileLayout.Span.WIDE);
        }
        @Override public boolean removable() { return removable; }
        @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
        @Override public boolean nativeTouchOnKeyguard() { return brightness; }

        private boolean removable;

        /** On an extra rail panel the card is the panel's own: it can be removed there. */
        Slider removableCard() {
            removable = true;
            return this;
        }
        @Override public boolean reuseViewOnResize() { return true; }

        @Override public View resizeContent(View view) {
            return ((SliderFrame) view).icon;
        }

        private View wrap(View view, TileLayout.Span span) throws ReflectiveOperationException {
            return new SliderFrame(view, (View) api.sliderIcon.invoke(view),
                    (ProgressBar) api.sliderSeekBar.invoke(view), api.sliderMaterial, span);
        }

        @Override public void updateShape(View view, float widthProgress) {
            SliderFrame frame = (SliderFrame) view;
            api.sliderWidths.put(frame.slider, frame.horizontal ? 0f : widthProgress);
        }

        void setRadius(View view, float radius, boolean squircle) {
            SliderFrame frame = (SliderFrame) view;
            frame.setRadius(radius, squircle);
            if (api.setSliderRadius == null) return;
            Float requested = radius >= 0 && !frame.horizontal ? radius : null;
            Float previous = requested == null ? api.sliderRadii.remove(frame.slider)
                    : api.sliderRadii.put(frame.slider, requested);
            if (java.util.Objects.equals(previous, requested)) return;
            Float stock = api.stockSliderRadii.get(frame.slider);
            if (stock == null) stock = requested;
            if (stock == null) return;
            try {
                api.setSliderRadius.invoke(frame.slider, stock);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // The next native layout can still apply the radius via the hook.
            }
        }

        @Override public void resizeView(View view, TileLayout.Span span) {
            ((SliderFrame) view).setHorizontal(span.equals(TileLayout.Span.WIDE));
        }

        @Override public View createView(TileLayout.Span span) {
            if (pair != null && pair.failed()) return null;
            try {
                if (pair != null) {
                    View view = pair.acquire(brightness);
                    acquiredFromPair = true;
                    updateListening();
                    return wrap(view, span);
                }
                Constructor<?> constructor = brightness ? api.brightness : api.volume;
                holder = constructor.newInstance(context, new FrameLayout(context), model);
                api.created.invoke(holder);
                Object frame = api.deformation.invoke(holder);
                View view = (View) api.inner.invoke(frame);
                if (view == null) return null;
                if (view.getParent() instanceof ViewGroup parent) parent.removeView(view);
                updateListening();
                return wrap(view, span);
            } catch (ReflectiveOperationException | RuntimeException error) {
                if (pair != null) pair.failed = true;
                Log.w(ControlCentreModule.TAG, "Unable to initialize the native slider", error);
                return null;
            }
        }

        @Override public void start(Consumer<State> observer) {
            listening = true;
            String label = brightness ? NativeTile.localized(context, "Brightness", "Яркость")
                    : NativeTile.localized(context, "Volume", "Громкость");
            observer.accept(new State(label, "", null, brightness ? "☀︎" : "◖))",
                    0xff434b55, 1, false, false));
            updateListening();
        }

        @Override public void stop() {
            listening = false;
            updateListening();
        }

        @Override public void releaseView(View view) {
            stop();
            SliderFrame frame = (SliderFrame) view;
            frame.setHorizontal(false);
            frame.removeView(frame.slider);
            api.sliderWidths.remove(frame.slider);
            api.sliderRadii.remove(frame.slider);
            api.stockSliderRadii.remove(frame.slider);
            holder = null;
            if (acquiredFromPair) {
                pair.release();
                acquiredFromPair = false;
            }
        }

        /** Rebuilds the slider's material after a control centre theme change (Yamada 1.0.180). */
        void refreshMaterial(View view) {
            if (!(view instanceof SliderFrame frame) || frame.progress == null) return;
            frame.releaseMaterial();
            frame.invalidate();
            try {
                Class<?> type = frame.progress.getClass();
                var mix = type.getField("isSupportMixColor");
                type.getMethod("updateColor", boolean.class, boolean.class)
                        .invoke(frame.progress, mix.getBoolean(frame.progress), false);
                frame.progress.invalidate();
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                // Older ROMs refresh the seek bar from their native configuration callback.
            }
        }

        private void updateListening() {
            try {
                if (acquiredFromPair) pair.setListening(brightness, listening);
                else if (holder != null) api.setListening.invoke(holder, listening);
            } catch (ReflectiveOperationException error) {
                Log.w(ControlCentreModule.TAG, "Unable to change native slider listening", error);
            }
        }
    }

    /**
     * The brightness and volume sliders as one 2x2 card, like the stock "밝기 및 볼륨" card: on an extra rail panel
     * they are added, moved and removed together. The main panel keeps them as two tiles of their own.
     */
    static final class SliderCard implements TileSource {
        private final Slider brightness, volume;
        private final Context context;
        private final int gap;

        SliderCard(Api api, Context context, Object model, SliderPair pair) {
            this.context = context;
            brightness = new Slider(api, context, model, true, pair).removableCard();
            volume = new Slider(api, context, model, false, pair).removableCard();
            gap = Math.round(12 * context.getResources().getDisplayMetrics().density);
        }

        @Override public String id() { return SystemControls.SLIDER_SPEC; }
        @Override public TileLayout.Span defaultSize() { return TileLayout.Span.LARGE; }
        @Override public TileLayout.Span allowedSize(TileLayout.Span proposed) { return TileLayout.Span.LARGE; }
        @Override public List<TileLayout.Span> resizeSizes() { return List.of(TileLayout.Span.LARGE); }
        @Override public boolean removable() { return true; }
        @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
        @Override public boolean nativeTouchOnKeyguard() { return true; }

        @Override public View createView(TileLayout.Span span) {
            View bright = brightness.createView(TileLayout.Span.TALL);
            if (bright == null) return null;
            View sound = volume.createView(TileLayout.Span.TALL);
            if (sound == null) {
                brightness.releaseView(bright);
                return null;
            }
            return new Pair(bright, sound, gap);
        }

        @Override public void start(Consumer<State> observer) {
            brightness.start(state -> { });
            volume.start(state -> { });
            String language = context.getResources().getConfiguration().getLocales().get(0).getLanguage();
            String label = language.equals("ko") ? "밝기 및 볼륨"
                    : NativeTile.localized(context, "Brightness and volume", "Яркость и громкость");
            observer.accept(new State(label, "", null, "☀︎", 0xff434b55, 1, false, false));
        }

        @Override public void stop() {
            brightness.stop();
            volume.stop();
        }

        @Override public void releaseView(View view) {
            if (!(view instanceof Pair pair)) return;
            pair.removeAllViews();
            brightness.releaseView(pair.first);
            volume.releaseView(pair.second);
        }

        void setRadius(View view, float radius, boolean squircle) {
            if (!(view instanceof Pair pair)) return;
            brightness.setRadius(pair.first, radius, squircle);
            volume.setRadius(pair.second, radius, squircle);
        }

        void refreshMaterial(View view) {
            if (!(view instanceof Pair pair)) return;
            brightness.refreshMaterial(pair.first);
            volume.refreshMaterial(pair.second);
        }

        /** The two slider frames side by side, with the grid's gap between them. */
        private static final class Pair extends ViewGroup {
            final View first, second;
            private final int gap;

            Pair(View first, View second, int gap) {
                super(first.getContext());
                this.first = first;
                this.second = second;
                this.gap = gap;
                setClipChildren(false);
                setClipToPadding(false);
                addView(first);
                addView(second);
            }

            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
                int half = Math.max(0, (width - gap) / 2);
                int exact = MeasureSpec.EXACTLY;
                first.measure(MeasureSpec.makeMeasureSpec(half, exact), MeasureSpec.makeMeasureSpec(height, exact));
                second.measure(MeasureSpec.makeMeasureSpec(half, exact), MeasureSpec.makeMeasureSpec(height, exact));
                setMeasuredDimension(width, height);
            }

            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                int width = right - left, height = bottom - top;
                int half = Math.max(0, (width - gap) / 2);
                first.layout(0, 0, half, height);
                second.layout(width - half, 0, width, height);
            }
        }
    }

    private record HorizontalSliderMaterial(Object manager, Method background, Method fill, Method stroke) {
        static HorizontalSliderMaterial resolve(ClassLoader loader) {
            try {
                Class<?> type = loader.loadClass("com.oplus.systemui.qs.base.util.QsSeekBarBlurManager");
                Class<?> layout = loader.loadClass("com.oplus.systemui.qs.base.seek.OplusQsBaseToggleSliderLayout");
                Class<?>[] shape = {View.class, Rect.class, float.class, float.class,
                        boolean.class, boolean.class, float.class};
                Object manager = type.getField("INSTANCE").get(null);
                Method stroke = layout.getMethod("isSupportStroke");
                try {
                    return new HorizontalSliderMaterial(manager, type.getMethod("getSeekBarBackground", shape),
                            type.getMethod("getSeekBarActiveDrawable", shape), stroke);
                } catch (NoSuchMethodException legacy) {
                    return new HorizontalSliderMaterial(manager,
                            type.getMethod("getSeekBarBackground", View.class, Rect.class,
                                    float.class, float.class, boolean.class),
                            type.getMethod("getSeekBarActiveDrawable", View.class), stroke);
                }
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.w(ControlCentreModule.TAG, "Horizontal slider material unavailable", unavailable);
                return null;
            }
        }

        Drawable create(Method method, View host, View slider, Rect bounds, float radius,
                        float weight, boolean detail) throws ReflectiveOperationException {
            if (method.getParameterCount() == 1) return (Drawable) method.invoke(manager, host);
            boolean withStroke = Boolean.TRUE.equals(stroke.invoke(slider));
            if (method.getParameterCount() == 5) {
                return (Drawable) method.invoke(manager, host, bounds, radius, weight, withStroke);
            }
            return (Drawable) method.invoke(manager, host, bounds, radius, weight,
                    withStroke, detail, 1f);
        }
    }

    private static float sliderFraction(ProgressBar bar) {
        if (bar == null) return 0;
        float fraction = (bar.getProgress() - bar.getMin()) / (float) Math.max(1, bar.getMax() - bar.getMin());
        return Math.max(0, Math.min(1, fraction));
    }

    private static final class SliderContour {
        final float ratio;
        private final Path path = new Path();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int width, height;
        private boolean detail;
        private WeakReference<View> layout;
        private final Rect nativeBounds = new Rect();
        private Drawable nativeTrack, nativeFill;

        SliderContour(float ratio) { this.ratio = ratio; }

        void drawNative(Canvas canvas, ProgressBar bar, HorizontalSliderMaterial material) {
            int w = bar.getWidth(), h = bar.getHeight();
            View owner = layout == null ? null : layout.get();
            if (material != null && owner != null && (nativeTrack == null || w != width || h != height)) {
                release();
                nativeBounds.set(0, 0, w, h);
                float radius = Math.min(w, h) * ratio;
                try {
                    nativeTrack = material.create(material.background(), bar, owner, nativeBounds, radius, 3, detail);
                    nativeFill = material.create(material.fill(), bar, owner, nativeBounds, radius, 3, detail);
                    if (nativeTrack != null) nativeTrack.setBounds(nativeBounds);
                    if (nativeFill != null) nativeFill.setBounds(nativeBounds);
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    release();
                }
            }
            draw(canvas, w, h, sliderFraction(bar), nativeTrack, nativeFill,
                    material != null && material.fill().getParameterCount() != 1);
        }

        void release() {
            if (nativeTrack != null) nativeTrack.setVisible(false, false);
            if (nativeFill != null) nativeFill.setVisible(false, false);
            nativeTrack = nativeFill = null;
        }

        void draw(Canvas canvas, int w, int h, float fraction, Drawable track, Drawable fill, boolean shapedFill) {
            if (w != width || h != height) {
                width = w;
                height = h;
                updatePath(path, w, h, Math.min(w, h) * ratio);
            }
            paint.setStyle(Paint.Style.FILL);
            if (track != null) track.draw(canvas);
            else {
                paint.setColor(0xd02e3036);
                canvas.drawPath(path, paint);
            }
            if (fraction > 0) {
                int fillClip = canvas.save();
                canvas.clipRect(0, h * (1 - fraction), w, h);
                if (fill != null) {
                    if (!shapedFill) canvas.clipPath(path);
                    fill.draw(canvas);
                } else {
                    paint.setColor(0xfff4f6fb);
                    canvas.drawPath(path, paint);
                }
                canvas.restoreToCount(fillClip);
            }
        }

        static void updatePath(Path path, float w, float h, float radius) {
            path.reset();
            float r = Math.min(radius, Math.min(w, h) / 2);
            float control = r * .84f;
            path.moveTo(r, 0);
            path.lineTo(w - r, 0);
            path.cubicTo(w - r + control, 0, w, r - control, w, r);
            path.lineTo(w, h - r);
            path.cubicTo(w, h - r + control, w - r + control, h, w - r, h);
            path.lineTo(r, h);
            path.cubicTo(r - control, h, 0, h - r + control, 0, h - r);
            path.lineTo(0, r);
            path.cubicTo(0, r - control, r - control, 0, r, 0);
            path.close();
        }
    }

    private static final class SliderFrame extends ViewGroup {
        private final View slider, icon;
        private final ProgressBar progress;
        private final HorizontalSliderMaterial material;
        private final Matrix touchTransform = new Matrix();
        private final Rect trackBounds = new Rect();
        private final Rect iconBounds = new Rect();
        private final Path trackShape = new Path();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Drawable track, fill;
        private boolean materialFailed;
        private boolean horizontal, squircle;
        private SliderContour contour;
        private float customRadius = -1;

        SliderFrame(View slider, View icon, ProgressBar progress, HorizontalSliderMaterial material,
                TileLayout.Span span) {
            super(slider.getContext());
            this.slider = slider;
            this.icon = icon;
            this.progress = progress;
            this.material = material;
            setClipChildren(false);
            setClipToPadding(false);
            addView(slider, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            setHorizontal(span.equals(TileLayout.Span.WIDE));
        }

        void setHorizontal(boolean horizontal) {
            if (this.horizontal == horizontal) return;
            this.horizontal = horizontal;
            releaseMaterial();
            requestLayout();
            invalidate();
        }

        void setRadius(float radius, boolean squircle) {
            if (customRadius == radius && this.squircle == squircle) return;
            customRadius = radius;
            this.squircle = squircle;
            releaseMaterial();
            updateTrackShape();
            invalidate();
        }

        private float trackRadius() { return customRadius < 0 ? getHeight() / 2f : customRadius; }

        private void updateTrackShape() {
            trackShape.reset();
            float w = getWidth(), h = getHeight();
            float radius = trackRadius();
            if (horizontal || !squircle) {
                trackShape.addRoundRect(0, 0, w, h, radius, radius, Path.Direction.CW);
                return;
            }
            contour = new SliderContour(radius / Math.max(1, Math.min(w, h)));
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
            slider.measure(horizontal ? heightSpec : widthSpec, horizontal ? widthSpec : heightSpec);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int width = slider.getMeasuredWidth(), height = slider.getMeasuredHeight();
            int x = (getWidth() - width) / 2, y = (getHeight() - height) / 2;
            slider.layout(x, y, x + width, y + height);
            if (horizontal) {
                // Translate the input axis only. Native drawing and blur stay in screen coordinates.
                touchTransform.setRotate(-90);
                touchTransform.postTranslate(0, getWidth());
            }
            trackBounds.set(0, 0, getWidth(), getHeight());
            updateTrackShape();
            if (changed) releaseMaterial();
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            if (!horizontal && !squircle) {
                super.dispatchDraw(canvas);
                return;
            }
            if (trackBounds.isEmpty()) return;
            ensureMaterial();
            float fraction = sliderFraction(progress);
            if (!horizontal && contour != null) {
                contour.draw(canvas, getWidth(), getHeight(), fraction, track, fill,
                        material != null && material.fill().getParameterCount() != 1);
                drawSliderIcon(canvas);
                return;
            }
            int trackClip = canvas.save();
            canvas.clipPath(trackShape);
            if (track != null) {
                track.draw(canvas);
            } else {
                paint.setColor(0x663b414a);
                canvas.drawPath(trackShape, paint);
            }
            if (fraction > 0) {
                int save = canvas.save();
                if (horizontal) canvas.clipRect(0, 0, getWidth() * fraction, getHeight());
                else canvas.clipRect(0, getHeight() * (1 - fraction), getWidth(), getHeight());
                if (fill != null) {
                    fill.draw(canvas);
                } else {
                    paint.setColor(0xfff4f6fb);
                    canvas.drawPath(trackShape, paint);
                }
                canvas.restoreToCount(save);
            }
            canvas.restoreToCount(trackClip);
            drawSliderIcon(canvas);
        }

        private void drawSliderIcon(Canvas canvas) {
            if (icon != null && icon.isShown() && icon.getWidth() > 0 && icon.getHeight() > 0) {
                int save = canvas.save();
                if (horizontal) {
                    canvas.translate((getHeight() - icon.getWidth()) / 2f, (getHeight() - icon.getHeight()) / 2f);
                } else {
                    iconBounds.set(0, 0, icon.getWidth(), icon.getHeight());
                    offsetDescendantRectToMyCoords(icon, iconBounds);
                    canvas.translate(iconBounds.left, iconBounds.top);
                }
                icon.draw(canvas);
                canvas.restoreToCount(save);
            }
        }

        private void ensureMaterial() {
            if (material == null || materialFailed || track != null || !isAttachedToWindow()) return;
            try {
                float radius = trackRadius();
                float weight = horizontal ? 0 : 3;
                track = material.create(material.background(), this, slider, trackBounds, radius, weight, false);
                fill = material.create(material.fill(), this, slider, trackBounds, radius, weight, false);
                for (Drawable layer : new Drawable[]{track, fill}) {
                    if (layer == null) continue;
                    layer.setCallback(this);
                    layer.setBounds(trackBounds);
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                materialFailed = true;
                releaseMaterial();
                Log.w(ControlCentreModule.TAG, "Unable to draw horizontal slider material", unavailable);
            }
        }

        private void releaseMaterial() {
            for (Drawable layer : new Drawable[]{track, fill}) {
                if (layer == null) continue;
                layer.setVisible(false, false);
                unscheduleDrawable(layer);
                layer.setCallback(null);
            }
            track = fill = null;
        }

        @Override protected boolean verifyDrawable(Drawable drawable) {
            return drawable == track || drawable == fill || super.verifyDrawable(drawable);
        }

        @Override public void onDescendantInvalidated(View child, View target) {
            super.onDescendantInvalidated(child, target);
            if (horizontal || squircle) invalidate();
        }

        @Override protected void onDetachedFromWindow() {
            releaseMaterial();
            super.onDetachedFromWindow();
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (!horizontal) return super.dispatchTouchEvent(event);
            MotionEvent nativeEvent = MotionEvent.obtain(event);
            boolean handled;
            try {
                nativeEvent.transform(touchTransform);
                handled = slider.dispatchTouchEvent(nativeEvent);
            } finally {
                nativeEvent.recycle();
            }
            int action = event.getActionMasked();
            if (getParent() != null) {
                if (handled && action == MotionEvent.ACTION_DOWN) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
            }
            invalidate();
            return handled;
        }
    }

    /**
     * A stock large (4x2) media player of its own, for the page rail's media panel. It keeps the stock glass
     * material and updates itself like the player inside the media tile.
     */
    static final class StandalonePlayer {
        private final Api api;
        private final Object element, size;
        final View view;

        /** Rows of the stock player: 4 when the stock plugin made a 4x4 player, else 2. */
        final int rows;

        private StandalonePlayer(Api api, Object element, Object size, View view, int rows) {
            this.api = api;
            this.element = element;
            this.size = size;
            this.view = view;
            this.rows = rows;
        }

        /** Asks the stock plugin for a 4x4 (expanded) player first, then for the 4x2 large player. */
        static StandalonePlayer create(Api api, Object stub, Context context) {
            StandalonePlayer tall = create(api, stub, context, 4);
            return tall != null ? tall : create(api, stub, context, 2);
        }

        private static StandalonePlayer create(Api api, Object stub, Context context, int rows) {
            api.inflatingLargePlayer.set(true);
            try {
                Object media = api.bindMedia.invoke(stub, "media", context);
                Object size = api.mediaSize.newInstance(4, rows);
                View view = (View) api.createMedia.invoke(media, size, true, true);
                if (view == null || view.getParent() != null) return null;
                if (MediaSeekbarAppearance.find(view, "oplus_media_panel_container_progress") instanceof ProgressBar seekbar) {
                    var appearance = new MediaSeekbarAppearance(view, seekbar);
                    api.largeAppearances.put(view, appearance);
                    if (api.intentBar != null) {
                        try {
                            appearance.useIntentBar(api.intentBar);
                        } catch (ReflectiveOperationException | RuntimeException unavailable) {
                            Log.w(ControlCentreModule.TAG, "Rail media panel: native seekbar unavailable", unavailable);
                        }
                    }
                    appearance.layoutControls(api.largeControls);
                    if (api.setAnimationSeekbar != null) api.setAnimationSeekbar.invoke(view, appearance.animationBar());
                }
                Log.i(ControlCentreModule.TAG, "Rail media panel: stock 4x" + rows + " player");
                return new StandalonePlayer(api, media, size, view, rows);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                Log.w(ControlCentreModule.TAG, "Unable to create a 4x" + rows + " rail media player", error);
                return null;
            } finally {
                api.inflatingLargePlayer.remove();
            }
        }

        void release() {
            try {
                var appearance = api.largeAppearances.remove(view);
                if (appearance != null) {
                    appearance.releaseIntentBar();
                    if (api.setAnimationSeekbar != null) api.setAnimationSeekbar.invoke(view, appearance.animationBar());
                }
                api.recycleMedia.invoke(element, size, view);
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Unable to release the rail media panel", error);
            }
        }
    }

    static final class Media extends SystemControls.Media {
        private final Api api;
        private final NativeTile.Api templates;
        private final Object stub;
        private final Context context;
        private record Player(Object element, Object size, View view) {}
        private final Map<View, Player> players = new IdentityHashMap<>();
        private final Map<View, Player> largePlayers = new IdentityHashMap<>();
        private Consumer<State> fallbackObserver;
        private boolean failedToCreatePlayer;

        Media(Api api, NativeTile.Api templates, Object stub, Context context) {
            super(context);
            this.api = api;
            this.templates = templates;
            this.stub = stub;
            this.context = context;
        }

        @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
        @Override public boolean reuseViewOnResize() { return true; }

        @Override public void start(Consumer<State> observer) {
            fallbackObserver = observer;
            if (failedToCreatePlayer) super.start(observer);
        }

        @Override public void stop() {
            if (failedToCreatePlayer) super.stop();
            fallbackObserver = null;
        }

        @Override public void resizeView(View view, TileLayout.Span span) {
            ((MediaTileLayout) view).setSpan(span);
        }

        boolean cornerLost(View view) {
            if (api.mediaBackground == null || templates.outline == null) return false;
            try {
                return view instanceof MediaTileLayout media && media.cornerLost(templates.outline, api.mediaBackground);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return false;
            }
        }

        float cornerRadius(View view, float requested, float fallback) {
            if (api.mediaBackground == null || templates.outline == null) return fallback;
            try {
                return ((MediaTileLayout) view).applyRadius(templates.outline, api.mediaBackground,
                        requested, fallback);
            } catch (ReflectiveOperationException | RuntimeException error) {
                return fallback;
            }
        }

        @Override public View createView(TileLayout.Span span) {
            try {
                Object media = api.bindMedia.invoke(stub, "media", context);
                Object size = api.mediaSize.newInstance(1, 2);
                View nativeView = (View) api.createMedia.invoke(media, size, true, true);
                if (nativeView == null || nativeView.getParent() != null) return useFallback();
                MediaTileLayout view = new MediaTileLayout(context, api.mediaLayout, nativeView, span,
                        api.artworkLightOf(nativeView),
                        () -> createLargePlayer(media, nativeView));
                var reference = new WeakReference<>(view);
                api.mediaLayouts.put(nativeView, reference);
                view.forEachElement(element -> api.launchElements.put(element, reference));
                players.put(view, new Player(media, size, nativeView));
                if (failedToCreatePlayer) {
                    if (fallbackObserver != null) super.stop();
                    failedToCreatePlayer = false;
                }
                return view;
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Unable to initialize the native media panel", error);
                return useFallback();
            }
        }

        private View useFallback() {
            if (!failedToCreatePlayer && fallbackObserver != null) super.start(fallbackObserver);
            failedToCreatePlayer = true;
            return null;
        }

        private View createLargePlayer(Object media, View normal) {
            api.inflatingLargePlayer.set(true);
            try {
                Object size = api.mediaSize.newInstance(4, 2);
                View view = (View) api.createMedia.invoke(media, size, true, true);
                if (view == null || view == normal || view.getParent() != null) return null;
                if (MediaSeekbarAppearance.find(view, "oplus_media_panel_container_progress") instanceof ProgressBar seekbar) {
                    var appearance = new MediaSeekbarAppearance(view, seekbar);
                    api.largeAppearances.put(view, appearance);
                    if (api.intentBar != null) {
                        try {
                            appearance.useIntentBar(api.intentBar);
                        } catch (ReflectiveOperationException | RuntimeException unavailable) {
                            Log.w(ControlCentreModule.TAG, "Unable to initialize the native detailed media seekbar", unavailable);
                        }
                    }
                    appearance.layoutControls(api.largeControls);
                    if (api.setAnimationSeekbar != null) api.setAnimationSeekbar.invoke(view, appearance.animationBar());
                }
                largePlayers.put(normal, new Player(media, size, view));
                return view;
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Unable to initialize the native large media panel", error);
                return null;
            } finally {
                api.inflatingLargePlayer.remove();
            }
        }

        /** Takes SystemUI's rebuilt media card material (control centre theme change). */
        void refreshMaterial(View view) {
            Player player = players.get(view);
            if (player == null) return;
            try {
                player.view().getClass().getMethod("onDrawableUpdate", boolean.class).invoke(player.view(), false);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                // The native media controller may already own the resource updates on this ROM.
            }
        }

        @Override public void releaseView(View view) {
            try {
                Player player = players.remove(view);
                if (player != null) {
                    MediaTileLayout layout = (MediaTileLayout) view;
                    layout.forEachElement(api.launchElements::remove);
                    layout.restoreArtworkLight();
                    api.mediaLayouts.remove(player.view());
                    Player large = largePlayers.remove(player.view());
                    if (large != null) {
                        var appearance = api.largeAppearances.remove(large.view());
                        if (appearance != null) {
                            appearance.releaseIntentBar();
                            if (api.setAnimationSeekbar != null) {
                                api.setAnimationSeekbar.invoke(large.view(), appearance.animationBar());
                            }
                        }
                        api.recycleMedia.invoke(large.element(), large.size(), large.view());
                    }
                    api.recycleMedia.invoke(player.element(), player.size(), player.view());
                }
            } catch (ReflectiveOperationException error) {
                Log.w(ControlCentreModule.TAG, "Unable to release the native media panel", error);
            }
        }
    }
}
