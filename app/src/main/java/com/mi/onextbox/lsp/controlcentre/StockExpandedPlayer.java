package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.content.Intent;
import android.media.session.MediaSession;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Objects;

/** Hosts a card from SystemUI's expanded-player adapter inside the rail page. */
final class StockExpandedPlayer extends FrameLayout {
    private static final float ASPECT = 1990f / 1104f;

    static final class Api {
        private static final String MEDIA = "com.oplus.systemui.qs.media.";
        private final Constructor<?> adapterConstructor;
        private final Constructor<?> dialogControllerConstructor;
        private final Method compactAttached;
        private final Field compactDialogController, factory, scope, itemView;
        private final Method createHolder, bindHolder, attachHolder, detachHolder, destroy;
        private final Method setClickListener, sortedMedia, sortKeyData, packageName, sessionToken;
        private final Method blurOverlay, blurProgress;
        private final Object mediaPlayerData;
        private final Class<?> clickListener;
        private Object dialogController;

        Api(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> adapter = loader.loadClass(MEDIA + "OplusMediaViewPagerAdapter");
            Class<?> holder = loader.loadClass(adapter.getName() + "$OplusMediaViewHolder");
            Class<?> dialog = loader.loadClass(MEDIA + "OplusQsMediaDialogController");
            Class<?> compact = loader.loadClass(MEDIA + "OplusQsMediaPanelViewController");
            factory = ControlCentreModule.field(dialog, "seekBarViewModelFactory");
            scope = ControlCentreModule.field(dialog, "scope");
            dialogControllerConstructor = dialog.getConstructors()[0];
            compactDialogController = ControlCentreModule.field(compact, "qsMediaDialogController");
            compactAttached = compact.getDeclaredMethod("onViewAttached");
            adapterConstructor = adapter.getConstructor(Context.class, factory.getType(), scope.getType());
            createHolder = adapter.getMethod("onCreateViewHolder", ViewGroup.class, int.class);
            Class<?> filter = loader.loadClass("com.oplus.systemui.media.OplusMediaDataFilterExImpl$MediaPlayerData");
            Class<?> sortKey = loader.loadClass(filter.getName() + "$MediaSortKey");
            mediaPlayerData = filter.getField("INSTANCE").get(null);
            sortedMedia = filter.getMethod("getMediaSortKeySet");
            sortKeyData = sortKey.getMethod("getData");
            Class<?> mediaData = sortKeyData.getReturnType();
            packageName = mediaData.getMethod("getPackageName");
            sessionToken = mediaData.getMethod("getToken");
            bindHolder = holder.getMethod("bind", mediaData);
            attachHolder = adapter.getMethod("onViewAttachedToWindow", holder);
            detachHolder = adapter.getMethod("onViewDetachedFromWindow", holder);
            destroy = adapter.getMethod("onDestroy");
            itemView = holder.getField("itemView");
            Method overlay = null, progress = null;
            try {
                overlay = holder.getMethod("getMPhotoBlurOverlay");
                progress = overlay.getReturnType().getMethod("setBlurProgress", float.class);
            } catch (NoSuchMethodException unavailable) {
                // Older firmware draws the stock card without a separate progressive blur overlay.
            }
            blurOverlay = overlay;
            blurProgress = progress;
            clickListener = loader.loadClass(adapter.getName() + "$IClickListener");
            setClickListener = adapter.getMethod("setIClickListener", clickListener);
        }

        void install(ControlCentreModule module, List<HookHandle> hooks) {
            hooks.add(module.hook(dialogControllerConstructor).intercept(chain -> {
                Object result = chain.proceed();
                dialogController = chain.getThisObject();
                return result;
            }));
            hooks.add(module.hook(compactAttached).intercept(chain -> {
                dialogController = compactDialogController.get(chain.getThisObject());
                return chain.proceed();
            }));
        }

        private Object currentMedia() throws ReflectiveOperationException {
            Iterable<?> entries = (Iterable<?>) sortedMedia.invoke(mediaPlayerData);
            var iterator = entries.iterator();
            return iterator.hasNext() ? sortKeyData.invoke(iterator.next()) : null;
        }
    }

    private final Api api;
    private final Object adapter;
    private Object holder, lastMedia;
    private boolean bound, attached, selected, released;
    private final Runnable refresh = this::refreshMedia;

    static StockExpandedPlayer create(Api api, Context context) {
        if (api == null || api.dialogController == null) {
            moduleLog(Log.INFO, "Rail media: stock expanded card not ready ("
                    + (api == null ? "API unavailable" : "media dialog controller not created yet") + "), drawing own player", null);
            return null;
        }
        StockExpandedPlayer player = null;
        try {
            player = new StockExpandedPlayer(api, context);
            player.createCard();
            moduleLog(Log.INFO, "Rail media: embeds the SystemUI expanded media card", null);
            return player;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            if (player != null) player.release();
            moduleLog(Log.WARN, "Rail media: native card unavailable", unavailable);
            return null;
        }
    }

    private StockExpandedPlayer(Api api, Context context) throws ReflectiveOperationException {
        super(context);
        this.api = api;
        Object controller = api.dialogController;
        adapter = api.adapterConstructor.newInstance(context, api.factory.get(controller), api.scope.get(controller));
    }

    private void createCard() throws ReflectiveOperationException {
        holder = api.createHolder.invoke(adapter, this, 0);
        Object listener = Proxy.newProxyInstance(api.clickListener.getClassLoader(), new Class<?>[]{api.clickListener},
                (proxy, method, args) -> switch (method.getName()) {
                    case "onMediaOutputClick" -> { openOutput(); yield null; }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "Rail media output";
                    default -> null;
                });
        api.setClickListener.invoke(adapter, listener);
        bindMedia();
        View item = (View) api.itemView.get(holder);
        if (item.getParent() != null) throw new IllegalStateException("Media card already has a parent");
        addView(item, new LayoutParams(-1, -1));
    }

    int preferredHeight(int width) { return Math.round(width * ASPECT); }

    void setSelectedPanel(boolean selected) {
        if (this.selected == selected) return;
        this.selected = selected;
        refreshMedia();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        try {
            api.attachHolder.invoke(adapter, holder);
            attached = true;
            refreshMedia();
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to attach card", error);
        }
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(refresh);
        if (attached) {
            attached = false;
            try {
                api.detachHolder.invoke(adapter, holder);
            } catch (ReflectiveOperationException | RuntimeException error) {
                moduleLog(Log.WARN, "Rail media: unable to detach card", error);
            }
        }
        super.onDetachedFromWindow();
    }

    private void refreshMedia() {
        removeCallbacks(refresh);
        if (!attached || !selected || released) return;
        try {
            bindMedia();
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to refresh card", error);
            return;
        }
        postDelayed(refresh, 750);
    }

    private void bindMedia() throws ReflectiveOperationException {
        Object media = api.currentMedia();
        if (bound && Objects.equals(media, lastMedia)) return;
        api.bindHolder.invoke(holder, media);
        if (api.blurProgress != null) {
            Object overlay = api.blurOverlay.invoke(holder);
            if (overlay != null) api.blurProgress.invoke(overlay, 1f);
        }
        lastMedia = media;
        bound = true;
        post(this::logHiddenParts);
    }

    /**
     * Writes which parts of the stock card are hidden after a bind (for example the media output button),
     * with whether media is playing, so a missing button can be traced from the LSPosed log.
     */
    private void logHiddenParts() {
        StringBuilder hidden = new StringBuilder();
        collectHidden(this, hidden);
        String app = "none";
        try {
            if (lastMedia != null) app = String.valueOf(api.packageName.invoke(lastMedia));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            app = "?";
        }
        moduleLog(Log.INFO, "Rail media: card bound, media app=" + app + ", hidden parts: "
                + (hidden.length() == 0 ? "none" : hidden), null);
    }

    private void collectHidden(View view, StringBuilder out) {
        if (view != this && view.getVisibility() != VISIBLE && view.getId() != View.NO_ID) {
            String name;
            try {
                name = getResources().getResourceEntryName(view.getId());
            } catch (RuntimeException unnamed) {
                name = "#" + Integer.toHexString(view.getId());
            }
            if (out.length() > 0) out.append(", ");
            out.append(name).append(view.getVisibility() == GONE ? "(gone)" : "(invisible)");
            return;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collectHidden(group.getChildAt(i), out);
        }
    }

    private void openOutput() {
        if (lastMedia == null) return;
        try {
            Intent intent = new Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG")
                    .setPackage("com.android.systemui")
                    .putExtra("package_name", (String) api.packageName.invoke(lastMedia))
                    .putExtra("key_media_session_token", (MediaSession.Token) api.sessionToken.invoke(lastMedia));
            getContext().sendBroadcast(intent);
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to open media output", error);
        }
    }

    private static void moduleLog(int priority, String message, Throwable error) {
        Log.println(priority, ControlCentreModule.TAG, message);
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(priority, ControlCentreModule.TAG, message, error);
    }

    void release() {
        if (released) return;
        released = true;
        removeCallbacks(refresh);
        removeAllViews();
        try {
            api.destroy.invoke(adapter);
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to release card", error);
        }
    }
}
