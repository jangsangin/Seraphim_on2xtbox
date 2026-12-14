package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.content.Intent;
import android.media.session.MediaSession;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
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
        private final Class<?> dialogType, compactType;
        private Object dialogController;

        /** SystemUI's media dialog controller has been seen, so the stock card can be made. */
        boolean ready() { return dialogController != null; }

        Api(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> adapter = loader.loadClass(MEDIA + "OplusMediaViewPagerAdapter");
            Class<?> holder = loader.loadClass(adapter.getName() + "$OplusMediaViewHolder");
            Class<?> dialog = loader.loadClass(MEDIA + "OplusQsMediaDialogController");
            Class<?> compact = loader.loadClass(MEDIA + "OplusQsMediaPanelViewController");
            dialogType = dialog;
            compactType = compact;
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
            // Both are made once, early, and the compact panel may be attached before these hooks exist (a
            // SystemUI started with the module already in place, or a hot reload): then neither hook above
            // fires and the rail fell back to the drawn player for good (12-09 logs). Any later call on either
            // controller hands the dialog controller over too.
            int watched = 0;
            for (Class<?> type : new Class<?>[]{dialogType, compactType}) {
                for (Method method : type.getDeclaredMethods()) {
                    if (java.lang.reflect.Modifier.isStatic(method.getModifiers())
                            || java.lang.reflect.Modifier.isAbstract(method.getModifiers())
                            || method.isSynthetic() || method.isBridge() || method.equals(compactAttached)) continue;
                    boolean isDialog = type == dialogType;
                    try {
                        hooks.add(module.hook(method).intercept(chain -> {
                            if (dialogController == null) {
                                Object self = chain.getThisObject();
                                Object found = isDialog ? self : compactDialogController.get(self);
                                if (found != null) {
                                    dialogController = found;
                                    moduleLog(Log.INFO, "Rail media: SystemUI media dialog controller found through "
                                                    + type.getSimpleName() + "." + method.getName(), null);
                                }
                            }
                            return chain.proceed();
                        }));
                        watched++;
                    } catch (RuntimeException | LinkageError unhookable) {
                        // Some methods cannot be hooked; the others are enough.
                    }
                }
            }
            moduleLog(Log.INFO, "Rail media: watching " + watched + " media controller methods for the stock card", null);
        }

        private String lastChoice;

        /**
         * The media to show: the first one that is playing, else the first active one, else the first. The
         * sorted set can put a paused or resumable player first while another app plays the next song.
         */
        private Object currentMedia() throws ReflectiveOperationException {
            Iterable<?> entries = (Iterable<?>) sortedMedia.invoke(mediaPlayerData);
            Object first = null, active = null, playing = null;
            int count = 0;
            for (Object entry : entries) {
                Object data = sortKeyData.invoke(entry);
                if (data == null) continue;
                count++;
                if (first == null) first = data;
                if (active == null && flag(data, "getActive")) active = data;
                if (playing == null && flag(data, "isPlaying")) playing = data;
            }
            Object chosen = playing != null ? playing : active != null ? active : first;
            String choice = chosen == null ? "none" : packageName.invoke(chosen) + (chosen == playing ? " (playing)"
                    : chosen == active ? " (active)" : " (first)") + " of " + count;
            if (!choice.equals(lastChoice)) {
                lastChoice = choice;
                moduleLog(Log.INFO, "Rail media: showing " + choice, null);
            }
            return chosen;
        }

        private static boolean flag(Object data, String getter) {
            try {
                Object value = data.getClass().getMethod(getter).invoke(data);
                return Boolean.TRUE.equals(value);
            } catch (ReflectiveOperationException | RuntimeException missing) {
                return false;
            }
        }
    }

    private final Api api;
    private final Object adapter;
    private Object holder, lastMedia;
    private boolean bound, attached, selected, released;
    private final Runnable refresh = this::refreshMedia;

    static StockExpandedPlayer create(Api api, Context context) {
        if (api == null || api.dialogController == null) {
            moduleLog(Log.INFO, "Rail media: stock card not made ("
                    + (api == null ? "no expanded card API" : "SystemUI media dialog controller not seen yet") + ")", null);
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
                    case "onMediaOutputClick" -> { stockOutputClick(method, args); yield null; }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "Rail media output";
                    default -> null;
                });
        api.setClickListener.invoke(adapter, listener);
        bindMedia();
        View item = (View) api.itemView.get(holder);
        cardItem = item;
        if (item.getParent() != null) throw new IllegalStateException("Media card already has a parent");
        addView(item, new LayoutParams(-1, -1));
        // Backdrop glass style: Kyant lens and highlight on the card's edge over its own artwork (12-14).
        com.mi.onextbox.lsp.RailMediaGlassRim.attach(item);
    }

    int preferredHeight(int width) { return Math.round(width * ASPECT); }

    private boolean photoBlurHidden;
    private int photoBlurVisibility = VISIBLE;

    /**
     * The stock card's blur band under the artwork (behind the title and artist) exists only for tracks with
     * artwork, and while the pager shrinks and swaps panels it came out as an opaque dark strip. The pager hides
     * it for that time and shows it again at rest.
     */
    void setPhotoBlurShown(boolean shown) {
        if (shown != photoBlurHidden) return;
        if (holder == null || api.blurOverlay == null) return;
        try {
            Object overlay = api.blurOverlay.invoke(holder);
            if (!(overlay instanceof View view)) return;
            if (!shown) {
                photoBlurVisibility = view.getVisibility();
                if (photoBlurVisibility != VISIBLE) return;
                view.setVisibility(INVISIBLE);
                photoBlurHidden = true;
            } else {
                photoBlurHidden = false;
                if (view.getVisibility() == INVISIBLE) view.setVisibility(photoBlurVisibility);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to toggle the artwork blur band", error);
        }
    }

    void setSelectedPanel(boolean selected) {
        if (this.selected == selected) return;
        this.selected = selected;
        if (!selected) closeOutputPage("panel left");
        else if (cardItem != null) com.mi.onextbox.lsp.RailMediaGlassRim.update(cardItem);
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
        closeOutputPage("panel closed");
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

    private int refreshFailures;

    private void refreshMedia() {
        removeCallbacks(refresh);
        if (!attached || released) return;
        try {
            bindMedia();
            if (refreshFailures > 0) {
                moduleLog(Log.INFO, "Rail media: card refresh works again after " + refreshFailures + " failures", null);
                refreshFailures = 0;
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            // A failed bind (for example while the player switches to the next song) used to end the refresh
            // loop for good: the panel then kept the old song, or none, until it was shown again. Keep trying.
            if (refreshFailures++ % 20 == 0) moduleLog(Log.WARN, "Rail media: unable to refresh card", error);
        }
        if (selected) {
            ensureOutputButton();
            guardStockClicks();
        }
        // On screen it follows the song closely; off screen it still keeps up, so it is right when shown.
        postDelayed(refresh, selected ? 750 : 2000);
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
        post(this::ensureOutputButton);
        post(this::guardStockClicks);
    }

    /**
     * The stock card's own click handlers (album art and app launch, and the output pill in low-blur or power
     * saving mode) end by casting the adapter's click listener to the stock full-screen media window
     * (OplusQsMediaDetailPanelDialog.onCancelClick) to close it. Here the listener is ours, so that cast threw
     * a ClassCastException and SystemUI crashed (after the app had already been started). Wrap those handlers:
     * the stock action still runs, and the failed close of a window that is not there is caught.
     */
    private void guardStockClicks() {
        if (holder == null) return;
        try {
            View item = (View) api.itemView.get(holder);
            int wrapped = guardClicks(item);
            if (wrapped > 0) moduleLog(Log.INFO, "Rail media: guarded " + wrapped + " stock card click handler(s)", null);
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to guard the stock card clicks", error);
        }
    }

    private int guardClicks(View view) throws ReflectiveOperationException {
        int wrapped = 0;
        if (view.hasOnClickListeners()) {
            View.OnClickListener listener = clickListenerOf(view);
            if (listener != null && !(listener instanceof GuardedClick)
                    && listener.getClass().getName().contains("OplusMediaViewHolder$bindDevice$1")) {
                view.setOnClickListener(new GuardedClick(listener));
                wrapped++;
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) wrapped += guardClicks(group.getChildAt(i));
        }
        return wrapped;
    }

    private static Field listenerInfoField, onClickField;

    private static View.OnClickListener clickListenerOf(View view) throws ReflectiveOperationException {
        if (listenerInfoField == null) {
            listenerInfoField = View.class.getDeclaredField("mListenerInfo");
            listenerInfoField.setAccessible(true);
        }
        Object info = listenerInfoField.get(view);
        if (info == null) return null;
        if (onClickField == null) {
            onClickField = info.getClass().getDeclaredField("mOnClickListener");
            onClickField.setAccessible(true);
        }
        return (View.OnClickListener) onClickField.get(info);
    }

    private final class GuardedClick implements View.OnClickListener {
        private final View.OnClickListener stock;

        GuardedClick(View.OnClickListener stock) { this.stock = stock; }

        @Override public void onClick(View view) {
            boolean output = viewName(view).toLowerCase(java.util.Locale.ROOT).contains("output");
            android.app.KeyguardManager keyguard = getContext().getSystemService(android.app.KeyguardManager.class);
            boolean locked = keyguard != null && keyguard.isKeyguardLocked();
            if (!output && !locked) {
                // Album art and the card itself open the media app. The stock handler starts it through
                // ActivityStarter and then closes the stock media window, which is not there: before the crash
                // guard SystemUI crashed there, and with it the app did not show either (리노's video, 12-09).
                // Open the app here and close the panels, without the stock handler.
                if (launchMediaApp(viewName(view))) return;
            }
            try {
                stock.onClick(view);
            } catch (ClassCastException noStockWindow) {
                // Only closing the stock media window failed, and there is none. The output pill's low-blur path
                // fails before opening anything: open the output page here instead.
                moduleLog(Log.INFO, "Rail media: stock " + viewName(view) + " click wanted the stock media window"
                        + (output ? ", opening the output page here" : ", closing the panels"), null);
                if (output) {
                    if (!showOutputInPanel()) openOutput();
                } else {
                    collapsePanels("album art / app launch");
                }
            }
        }
    }

    /**
     * Opens the playing media app as the stock card does: its session activity, else its launcher activity,
     * then closes the panels. False if neither could be started (the stock handler runs then).
     */
    private boolean launchMediaApp(String from) {
        String app = null;
        try {
            Object media = api.currentMedia();
            if (media != null) lastMedia = media;
            if (lastMedia == null) {
                moduleLog(Log.INFO, "Rail media: " + from + " tapped, no media to open", null);
                return false;
            }
            app = (String) api.packageName.invoke(lastMedia);
            MediaSession.Token token = (MediaSession.Token) api.sessionToken.invoke(lastMedia);
            android.app.PendingIntent session = token == null ? null
                    : new android.media.session.MediaController(getContext(), token).getSessionActivity();
            if (session != null) {
                android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    options.setPendingIntentBackgroundActivityStartMode(
                            android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                }
                try {
                    session.send(getContext(), 0, null, null, null, null, options.toBundle());
                    moduleLog(Log.INFO, "Rail media: " + from + " opened " + app + " (session activity)", null);
                    collapsePanels("opening " + app);
                    return true;
                } catch (android.app.PendingIntent.CanceledException | RuntimeException failed) {
                    moduleLog(Log.WARN, "Rail media: session activity of " + app + " failed, trying its launcher", failed);
                }
            }
            Intent launch = app == null ? null : getContext().getPackageManager().getLaunchIntentForPackage(app);
            if (launch == null) {
                moduleLog(Log.INFO, "Rail media: " + from + " tapped, " + app + " has nothing to open", null);
                return false;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            getContext().startActivity(launch);
            moduleLog(Log.INFO, "Rail media: " + from + " opened " + app + " (launcher activity)", null);
            collapsePanels("opening " + app);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to open " + (app == null ? "the media app" : app) + " from " + from, error);
            return false;
        }
    }

    /** Closes the shade and control centre (StatusBarManager.collapsePanels, SystemUI holds the permission). */
    private void collapsePanels(String why) {
        try {
            @android.annotation.SuppressLint("WrongConstant")
            Object bar = getContext().getSystemService("statusbar");
            bar.getClass().getMethod("collapsePanels").invoke(bar);
            moduleLog(Log.INFO, "Rail media: panels collapsed for " + why, null);
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to collapse the panels for " + why, error);
        }
    }

    private View stockOutput;
    private OutputPill ownOutput;
    private boolean outputLogged;

    /**
     * The stock full-screen player has a "media output" pill under the volume bar, but in the card made from
     * the pager adapter that pill is not shown. A stock output view that the card hides is shown again;
     * if the card has none at all, an output pill like the stock one is added at the same place.
     */
    private void ensureOutputButton() {
        if (released) return;
        if (stockOutput == null && ownOutput == null) {
            stockOutput = findOutput(this);
            if (stockOutput != null) setUpStockOutput(stockOutput);
        }
        if (stockOutput != null) {
            // A later bind may tint it dark again.
            whiten(stockOutput);
            if (stockOutput.getVisibility() != VISIBLE) {
                stockOutput.setVisibility(VISIBLE);
                if (!outputLogged) moduleLog(Log.INFO, "Rail media: stock output button "
                        + viewName(stockOutput) + " was hidden in the card, shown again", null);
            } else if (!outputLogged) {
                moduleLog(Log.INFO, "Rail media: stock output button " + viewName(stockOutput) + " is visible", null);
            }
            outputLogged = true;
            return;
        }
        if (ownOutput == null) {
            ownOutput = new OutputPill(getContext());
            ownOutput.setOnClickListener(view -> {
                StockHaptics.perform(view, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                openOutput();
            });
            addView(ownOutput, new LayoutParams(-2, -2, android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL));
            placeOwnOutput(getHeight());
            moduleLog(Log.INFO, "Rail media: the card has no output button, added a stock-style one", null);
        }
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        placeOwnOutput(height);
    }

    /** Centres the added pill where the stock player has it: about 7% of the card height above its bottom. */
    private void placeOwnOutput(int height) {
        if (ownOutput == null || height == 0) return;
        LayoutParams params = (LayoutParams) ownOutput.getLayoutParams();
        int margin = Math.max(0, Math.round(height * .07f - ownOutput.pillHeight() / 2f));
        if (params.bottomMargin != margin) {
            params.bottomMargin = margin;
            ownOutput.setLayoutParams(params);
        }
    }

    private View findOutput(View view) {
        if (view != this && view.getId() != View.NO_ID) {
            String name = viewName(view).toLowerCase(java.util.Locale.ROOT);
            if (name.contains("output") || name.contains("media_route") || name.contains("seamless")) return view;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findOutput(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private String viewName(View view) {
        try {
            return getResources().getResourceEntryName(view.getId());
        } catch (RuntimeException unnamed) {
            return "#" + Integer.toHexString(view.getId());
        }
    }

    /** A "media output" pill drawn like the stock one: a translucent capsule with the output icon and label. */
    private static final class OutputPill extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint text = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF rect = new android.graphics.RectF();
        private final android.graphics.Path path = new android.graphics.Path();
        private final float dp;
        private final String label;

        OutputPill(Context context) {
            super(context);
            dp = getResources().getDisplayMetrics().density;
            boolean korean = "ko".equals(getResources().getConfiguration().getLocales().get(0).getLanguage());
            label = korean ? "미디어 출력" : "Media output";
            text.setColor(0xffffffff);
            text.setTextSize(14 * getResources().getDisplayMetrics().scaledDensity);
            setClickable(true);
            setContentDescription(label);
        }

        float pillHeight() { return 40 * dp; }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            float width = 10 * dp + 24 * dp + 7 * dp + text.measureText(label) + 17 * dp;
            setMeasuredDimension(Math.round(width), Math.round(pillHeight()));
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            float half = getHeight() / 2f;
            rect.set(0, 0, getWidth(), getHeight());
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(isPressed() ? 0x40ffffff : 0x1fffffff);
            canvas.drawRoundRect(rect, half, half, paint);
            float r = 12 * dp, x = 10 * dp + r, y = half;
            paint.setColor(0xffffffff);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setStrokeWidth(r * .12f);
            canvas.drawCircle(x, y, r * .94f, paint);
            paint.setStrokeWidth(r * .13f);
            float cy = y - r * .08f;
            for (float ring : new float[]{r * .3f, r * .56f}) {
                rect.set(x - ring, cy - ring, x + ring, cy + ring);
                canvas.drawArc(rect, 140, 260, false, paint);
            }
            paint.setStyle(android.graphics.Paint.Style.FILL);
            path.rewind();
            path.moveTo(x, cy + r * .05f);
            path.lineTo(x + r * .42f, y + r * .7f);
            path.lineTo(x - r * .42f, y + r * .7f);
            path.close();
            canvas.drawPath(path, paint);
            canvas.drawText(label, 10 * dp + 24 * dp + 7 * dp, half - (text.descent() + text.ascent()) / 2, text);
        }

        @Override protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }
    }

    /**
     * Writes which parts of the stock card are hidden after a bind (for example the media output button),
     * with whether media is playing, so a missing button can be traced from the LSPosed log.
     */
    private String lastBoundLine;

    private void logHiddenParts() {
        StringBuilder hidden = new StringBuilder();
        collectHidden(this, hidden);
        String app = "none";
        try {
            if (lastMedia != null) app = String.valueOf(api.packageName.invoke(lastMedia));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            app = "?";
        }
        String line = "Rail media: card bound, media app=" + app + ", hidden parts: "
                + (hidden.length() == 0 ? "none" : hidden);
        // The card is bound again on every progress update: write the line only when it says something new.
        if (line.equals(lastBoundLine)) return;
        lastBoundLine = line;
        moduleLog(Log.INFO, line, null);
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

    private Object stockListener;

    /**
     * The output pill was tapped. The stock full-screen player hands this to its dialog controller, which
     * opens ColorOS's own output panel; the plain SystemUI broadcast only closed the shade on ColorOS. So the
     * stock listener is found and given the same call; the broadcast is only the fallback.
     */
    private void stockOutputClick(Method method, Object[] args) {
        StockHaptics.perform(this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        // 리노 wants only the output page, inside the rail's media panel, not the stock full-screen media dialog.
        if (showOutputInPanel()) return;
        // A listener found in an earlier stock dialog belongs to a dialog that is gone now.
        stockListener = null;
        Object listener = stockListener();
        if (listener != null) {
            try {
                Method target = listener.getClass().getMethod(method.getName(), method.getParameterTypes());
                target.setAccessible(true);
                target.invoke(listener, args);
                moduleLog(Log.INFO, "Rail media: output tap handed to the stock " + listener.getClass().getSimpleName(), null);
                return;
            } catch (ReflectiveOperationException | RuntimeException error) {
                moduleLog(Log.WARN, "Rail media: stock output handler failed, using the broadcast", error);
            }
        }
        if (showOutputDetail()) return;
        openOutput();
    }

    /** The output page shown over this card, its stock detail view, and the stock page controller it came from. */
    private FrameLayout outputPage;
    private View outputDetail;
    private Object outputController;
    private boolean outputPageDescribed;

    boolean outputShowing() { return outputPage != null; }

    /**
     * Shows ColorOS's own media output page (the device list the stock media dialog moves to) inside this card,
     * without the stock full-screen media dialog. The page is the dialog controller's mediaOutputDetailAdapter
     * (OplusMediaOutputPageController, a QS DetailAdapter): its createDetailView builds the stock page, which is
     * put over the card here as it is, with nothing of our own; a tap beside it or leaving the panel closes it.
     */
    private boolean showOutputInPanel() {
        if (outputPage != null) return true;
        Object controller = api.dialogController;
        if (controller == null) return false;
        FrameLayout host = null;
        try {
            Object page = ControlCentreModule.field(controller.getClass(), "mediaOutputDetailAdapter").get(controller);
            if (page == null) {
                moduleLog(Log.INFO, "Rail media: no stock output page controller yet", null);
                return false;
            }
            describeOutputPage(page);
            Object switching = prepareSwitchingController(page);
            host = new PageHost(getContext(), stockPageWidth());
            // Like the stock output page: no dimming or frame of our own; the stock page brings its glass panel.
            // A tap beside the page closes it, as a tap outside the stock one does.
            host.setOnClickListener(view -> closeOutputPageAnimated("tap outside"));
            View detail = makeOutputDetail(page, host);
            if (detail == null) {
                moduleLog(Log.INFO, "Rail media: the stock output page made no view", null);
                return false;
            }
            if (detail.getParent() instanceof ViewGroup parent && parent != host) {
                // The stock page keeps one container (detailContainer) that the stock dialog shows: borrow it and
                // give it back where it was when the page closes.
                borrowedFrom = parent;
                borrowedIndex = parent.indexOfChild(detail);
                borrowedParams = detail.getLayoutParams();
                parent.removeView(detail);
                moduleLog(Log.INFO, "Rail media: borrowed the output page from " + parent.getClass().getName(), null);
            }
            // The stock page's own size: as tall as its rows (up to the card), centred, so the frame gets shorter
            // from the card to the page as the stock one does (리노, 12-09).
            // As wide as the stock window's output page (리노's screenshots, 12-09): 1104 px, centred on the rail
            // media panel. The width is the host's to give (PageHost): the stock page kept resetting its own
            // layout width, so it opened 880 px wide and widened later.
            if (detail.getParent() == null) host.addView(detail, new LayoutParams(-1, -2, android.view.Gravity.CENTER));
            // The stock page is a little wider than the card next to the rail (the rail hides while it shows).
            host.setClipChildren(false);
            setClipChildren(false);
            // The stock container caps its own size (880 px wide here, sized for another place), while in the
            // stock media window the page is as big as the stock card. Lift the caps so it fills the card, the
            // stock card's size here; they are put back when the page closes.
            liftSizeCaps(detail);
            addView(host, new LayoutParams(-1, -1));
            // The page shows over the control centre's own blurred backdrop, as the stock one does over the
            // screen, so the card under it is hidden rather than dimmed.
            outputPage = host;
            outputDetail = detail;
            // The stock media window moves to its output page with SystemUI's DetailAnimationManager (the card's
            // bounds grow into the page's, the card fading by the panel alpha it reports); use the same, and
            // the own motion only if it is missing.
            // The stock page fills its device list a moment after it is made, and its glass panel changed size
            // then: an empty box showed first and then jumped to the full page (리노's video). Keep the page
            // hidden until its list has settled, then grow it out of the card in one motion.
            host.setVisibility(INVISIBLE);
            startOutputWhenReady(host, detail, android.os.SystemClock.uptimeMillis(), -1, 0);
            if (outputShownListener != null) outputShownListener.accept(true);
            outputController = page;
            invokeQuietly(page, "onStart");
            moduleLog(Log.INFO, "Rail media: output page shown in the panel (" + detail.getClass().getName()
                    + ", switching controller " + (switching == null ? "none" : switching.getClass().getSimpleName()) + ")", null);
            host.post(() -> {
                if (outputDetail == null) return;
                StringBuilder parts = new StringBuilder();
                listParts(outputDetail, parts, 0);
                android.graphics.drawable.Drawable background = outputDetail.getBackground();
                moduleLog(Log.INFO, "Rail media: output page " + outputDetail.getWidth() + "x" + outputDetail.getHeight()
                        + " in card " + getWidth() + "x" + getHeight() + ", background "
                        + (background == null ? "none" : background.getClass().getName()) + ", parts: " + parts, null);
            });
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            moduleLog(Log.WARN, "Rail media: unable to show the output page in the panel", error);
            if (host != null && host.getParent() == this) removeView(host);
            outputPage = null;
            outputDetail = null;
            outputController = null;
            return false;
        }
    }

    /** Longest wait for the stock list before the page opens anyway. */
    private static final long OUTPUT_READY_LIMIT_MS = 450;

    /**
     * Starts the opening motion once the stock page has its rows and its height held still for two frames, or
     * after {@link #OUTPUT_READY_LIMIT_MS}.
     */
    private void startOutputWhenReady(FrameLayout host, View detail, long since, int lastHeight, int steady) {
        if (outputPage != host || outputDetail != detail || outputClosing) return;
        int height = detail.getHeight();
        int rows = listRows(detail, 0);
        // The stock page sets its width back (to the card's) after it is shown and is given the stock width again
        // (stockPageWidth): start only once that has happened, or it opened narrow and then widened (리노, 12-09).
        boolean settled = detail.isLaidOut() && rows > 0 && height > 0 && height == lastHeight
                && detail.getWidth() == stockPageWidth();
        int nextSteady = settled ? steady + 1 : 0;
        long waited = android.os.SystemClock.uptimeMillis() - since;
        if (nextSteady < 2 && waited < OUTPUT_READY_LIMIT_MS) {
            host.postOnAnimation(() -> startOutputWhenReady(host, detail, since, height, nextSteady));
            return;
        }
        host.setVisibility(VISIBLE);
        moduleLog(Log.INFO, "Rail media: output page opens after " + waited + " ms (" + rows + " rows, "
                + detail.getWidth() + "x" + height + (nextSteady >= 2 ? ", settled" : ", not settled") + ")", null);
        // DetailAnimationManager's ghost transition showed the page as an empty glass box while it grew and
        // filled it only at the end (리노's videos, twice). The page now grows out of the card with its rows
        // visible all the way, on DetailAnimationManager's own curve and timing (DetailMotion).
        animateOutput(true, null);
    }

    /** Rows in the first list inside the stock page (its device list), or 0 while it is still empty. */
    private static int listRows(View view, int depth) {
        if (view.getVisibility() != VISIBLE) return 0;
        if (view instanceof android.widget.AdapterView<?> || view.getClass().getName().contains("RecyclerView")) {
            return ((ViewGroup) view).getChildCount();
        }
        if (depth < 12 && view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                int rows = listRows(group.getChildAt(i), depth + 1);
                if (rows > 0) return rows;
            }
        }
        return 0;
    }

    private ViewGroup borrowedFrom;
    private int borrowedIndex;
    private ViewGroup.LayoutParams borrowedParams;

    /**
     * The stock page view: createDetailView (both forms; on ColorOS 16 the short form gave nothing), and else
     * the page's own detailContainer, which it fills itself.
     */
    private View makeOutputDetail(Object page, ViewGroup host) {
        Object[][] tries = {
                {new Class<?>[]{Context.class, View.class, ViewGroup.class, boolean.class}, new Object[]{getContext(), null, host, false}},
                {new Class<?>[]{Context.class, ViewGroup.class, boolean.class}, new Object[]{getContext(), host, false}},
        };
        for (Object[] attempt : tries) {
            try {
                Method create = page.getClass().getMethod("createDetailView", (Class<?>[]) attempt[0]);
                create.setAccessible(true);
                Object made = create.invoke(page, (Object[]) attempt[1]);
                moduleLog(Log.INFO, "Rail media: createDetailView/" + ((Class<?>[]) attempt[0]).length + " gave "
                        + (made == null ? "null" : made.getClass().getName()), null);
                if (made instanceof View view) return view;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                moduleLog(Log.WARN, "Rail media: createDetailView/" + ((Class<?>[]) attempt[0]).length + " failed", error);
            }
        }
        try {
            Object container = ControlCentreModule.field(page.getClass(), "detailContainer").get(page);
            if (container instanceof View view) {
                StringBuilder parts = new StringBuilder();
                listParts(view, parts, 0);
                moduleLog(Log.INFO, "Rail media: using the page's detailContainer (parent "
                        + (view.getParent() == null ? "none" : view.getParent().getClass().getName()) + "): " + parts, null);
                return view;
            }
            moduleLog(Log.INFO, "Rail media: the page has no detailContainer", null);
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to read the page's detailContainer", error);
        }
        return null;
    }

    private final java.util.List<Runnable> capRestores = new java.util.ArrayList<>();

    /** Sets every max-size int field of the stock container (and its classes) to no limit, keeping the old values. */
    private void liftSizeCaps(View detail) {
        StringBuilder caps = new StringBuilder();
        for (Class<?> type = detail.getClass(); type != null && type != LinearLayout.class && type != View.class;
             type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getType() != int.class || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                String lower = field.getName().toLowerCase(java.util.Locale.ROOT);
                // Width only: the stock page keeps its own height (1386 px, as in the stock media window).
                if (!lower.contains("max") || !(lower.contains("width") || lower.endsWith("w"))) continue;
                try {
                    field.setAccessible(true);
                    int old = field.getInt(detail);
                    if (caps.length() > 0) caps.append(", ");
                    caps.append(field.getName()).append('=').append(old);
                    if (old <= 0) continue;
                    field.setInt(detail, Integer.MAX_VALUE / 4);
                    capRestores.add(() -> {
                        try {
                            field.setInt(detail, old);
                        } catch (ReflectiveOperationException | RuntimeException ignored) {
                            // Leave it.
                        }
                    });
                } catch (ReflectiveOperationException | RuntimeException unreadable) {
                    // Skip it.
                }
            }
        }
        detail.requestLayout();
        moduleLog(Log.INFO, "Rail media: output page size caps " + (caps.length() == 0 ? "none found" : caps)
                + ", width " + stockPageWidth() + " in card " + getWidth() + "x" + getHeight(), null);
    }

    private void restoreSizeCaps() {
        for (Runnable restore : capRestores) restore.run();
        capRestores.clear();
    }

    private java.util.function.Consumer<Boolean> outputShownListener;
    private boolean outputClosing;

    /** Told when the output page opens (true) or starts to close (false): the rail hides meanwhile. */
    void setOutputShownListener(java.util.function.Consumer<Boolean> listener) { outputShownListener = listener; }

    /** The stock output page's width: as wide as the stock media card in the stock media window. */
    private int stockPageWidth() {
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        int screen = Math.min(metrics.widthPixels, metrics.heightPixels);
        // 1104 of 1272 px on the stock media window (measured on the device).
        return Math.round(screen * 1104f / 1272f);
    }

    /**
     * As in the stock media window (DetailAnimationManager): the frame's top, bottom, left and right move from
     * the card's bounds to the page's on the stock position curve, with the corners following, while the card
     * fades out and the page's rows fade in at their own size. Nothing is scaled, so the panel only gets
     * shorter (or taller) the way the stock one does. Closing plays it backwards.
     */
    private void animateOutput(boolean opening, Runnable end) {
        View page = outputDetail;
        FrameLayout host = outputPage;
        if (page == null || host == null) {
            if (end != null) end.run();
            return;
        }
        DetailMotion detail = DetailMotion.of(api.clickListener.getClassLoader());
        android.animation.TimeInterpolator ease = opening ? detail.enter() : detail.exit();
        long duration = opening ? detail.enterMs() : detail.exitMs();
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child == host) continue;
            child.animate().cancel();
            // Closing, the card comes back in the step below, once the frame is nearly its size.
            if (opening) child.animate().alpha(0f).setDuration(200).setInterpolator(ease).start();
        }
        Runnable morph = () -> {
            if (outputAnimator != null) outputAnimator.cancel();
            page.animate().cancel();
            page.setScaleX(1f);
            page.setScaleY(1f);
            // As the stock media window: the panel keeps its width and only its top and bottom move, from the
            // card's to the page's own, on the stock position curve. The page's own glass panel is the frame:
            // its bounds move, so its background follows (리노, 12-09: "좌우는 고정, 상하만 줄어드는").
            // The page sits centred on the screen (translationY): the card's edges in the page's own terms.
            int shift = Math.round(page.getTranslationY());
            int cardTop = -shift, cardBottom = host.getHeight() - shift;
            int pageTop = page.getTop(), pageBottom = page.getBottom();
            java.util.List<View> cards = new java.util.ArrayList<>();
            for (int i = 0; i < getChildCount(); i++) if (getChildAt(i) != host) cards.add(getChildAt(i));
            // The frame never goes away: the page's glass is there from the first frame at the card's bounds and
            // only its edges move. What fades is what is inside it: the card's controls out, the page's rows in.
            View[] rows = page instanceof ViewGroup group ? new View[group.getChildCount()] : new View[0];
            for (int i = 0; i < rows.length; i++) rows[i] = ((ViewGroup) page).getChildAt(i);
            android.animation.ValueAnimator animator = android.animation.ValueAnimator.ofFloat(0f, 1f);
            outputAnimator = animator;
            animator.setDuration(duration);
            animator.setInterpolator(null);
            android.animation.ValueAnimator.AnimatorUpdateListener step = update -> {
                float t = (float) update.getAnimatedValue();
                float shown = opening ? ease.getInterpolation(t) : 1f - ease.getInterpolation(t);
                // Width stays as it is all the way (리노: only the top and bottom move).
                int top = Math.round(cardTop + (pageTop - cardTop) * shown);
                int bottom = Math.round(cardBottom + (pageBottom - cardBottom) * shown);
                page.setTop(top);
                page.setBottom(bottom);
                // The card under the page shows only inside the moving frame: closing, its top and bottom come
                // back with the frame's edges instead of the whole card appearing over it at once.
                for (View card : cards) {
                    // Closing: the card shows only near the end, when the frame is almost the card's size. Earlier,
                    // the card's own rounded top corners showed in the square clip outside the page's rounded
                    // corners, as two marks at the top left and right (리노, 12-09).
                    if (!opening) card.setAlpha(Math.max(0f, Math.min(1f, (t - .7f) / .3f)));
                    if (card.getWidth() > 0) card.setClipBounds(new android.graphics.Rect(0, top + shift - card.getTop(), card.getWidth(), bottom + shift - card.getTop()));
                }
                // The glass comes in quickly over the card (whose controls fade out under it) and leaves at the end
                // of closing, when it is back at the card's size.
                page.setAlpha(opening ? Math.min(1f, t / .2f) : Math.min(1f, (1f - t) / .2f));
                float inside = Math.max(0f, Math.min(1f, opening ? (t - .15f) / .45f : 1f - t / .45f));
                for (View row : rows) row.setAlpha(inside);
            };
            animator.addUpdateListener(step);
            animator.addListener(new android.animation.AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override public void onAnimationCancel(android.animation.Animator animation) { cancelled = true; }

                @Override public void onAnimationEnd(android.animation.Animator animation) {
                    if (outputAnimator == animator) outputAnimator = null;
                    page.setAlpha(1f);
                    for (View row : rows) row.setAlpha(1f);
                    for (View card : cards) {
                        card.setClipBounds(null);
                        if (!opening) card.setAlpha(1f);
                    }
                    page.requestLayout();
                    if (!cancelled && end != null) end.run();
                }
            });
            moduleLog(Log.INFO, "Rail media: output panel " + (opening ? "opens" : "closes") + ", height "
                    + (cardBottom - cardTop) + (opening ? " -> " : " <- ") + (pageBottom - pageTop) + " px, width "
                    + page.getWidth() + " of card " + host.getWidth() + ", " + duration + " ms (stock detail curve)", null);
            step.onAnimationUpdate(animator);
            animator.start();
        };
        if (opening && !page.isLaidOut()) {
            page.setAlpha(0f);
            page.post(morph);
        } else {
            morph.run();
        }
    }

    /** Holds the output page and measures it at the stock page width, whatever layout width the page asks for. */
    private static final class PageHost extends FrameLayout {
        private final int pageWidth;

        PageHost(Context context, int pageWidth) {
            super(context);
            this.pageWidth = pageWidth;
        }

        @Override protected void measureChildWithMargins(View child, int widthSpec, int widthUsed, int heightSpec, int heightUsed) {
            ViewGroup.LayoutParams params = child.getLayoutParams();
            int height = params != null && params.height >= 0
                    ? MeasureSpec.makeMeasureSpec(params.height, MeasureSpec.EXACTLY)
                    : MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightSpec), MeasureSpec.AT_MOST);
            child.measure(MeasureSpec.makeMeasureSpec(pageWidth, MeasureSpec.EXACTLY), height);
        }
    }

    private android.animation.ValueAnimator outputAnimator;

    private View cardItem;
    private Object stockAnimator;
    private String pendingCloseWhy;

    private Class<?> stockClass(String name) throws ClassNotFoundException {
        return Class.forName(name, false, api.clickListener.getClassLoader());
    }

    /** SystemUI's own transition from the expanded card to the output page (DetailAnimationManager). */
    private boolean stockShowOutput(View page) {
        if (cardItem == null) return false;
        try {
            Class<?> managerType = stockClass("com.oplus.systemui.viewdialog.ui.animation.DetailAnimationManager");
            Class<?> callbackType = stockClass("com.oplusos.systemui.common.viewdialog.model.ViewDialogAnimationManager$AnimationCallBack");
            Class<?> function0 = stockClass("kotlin.jvm.functions.Function0");
            Object manager = managerType.getConstructor(View.class).newInstance(page);
            Object callback = Proxy.newProxyInstance(callbackType.getClassLoader(), new Class<?>[]{callbackType},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "onAnimationUpdate" -> {
                            // The panel alpha: the card the page grows out of fades with it.
                            if (outputPage != null && cardItem != null) cardItem.setAlpha((Float) args[0]);
                            yield null;
                        }
                        case "onAnimationEnd" -> {
                            boolean launching = (Boolean) args[0];
                            if (!launching && pendingCloseWhy != null) {
                                String why = pendingCloseWhy;
                                pendingCloseWhy = null;
                                post(() -> closeOutputPage(why));
                            }
                            yield null;
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "Rail media output animation";
                        default -> null;
                    });
            managerType.getMethod("showDetailFromView", View.class, int.class, function0, callbackType)
                    .invoke(manager, cardItem, 0, null, callback);
            stockAnimator = manager;
            moduleLog(Log.INFO, "Rail media: output page opens with the stock DetailAnimationManager", null);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            moduleLog(Log.WARN, "Rail media: stock output animation unavailable, using our own", error);
            return false;
        }
    }

    /** The stock way back: hideDetailToView to the card; the page closes when it ends. */
    private boolean stockHideOutput(String why) {
        Object manager = stockAnimator;
        if (manager == null || cardItem == null) return false;
        try {
            pendingCloseWhy = why;
            manager.getClass().getMethod("hideDetailToView", View.class, String.class, int.class)
                    .invoke(manager, cardItem, "normal", 0);
            // Should the end never be reported, close anyway once the stock exit (400 ms) is surely over.
            postDelayed(() -> {
                if (pendingCloseWhy != null) {
                    String late = pendingCloseWhy;
                    pendingCloseWhy = null;
                    closeOutputPage(late + ", no end reported");
                }
            }, 800);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            pendingCloseWhy = null;
            moduleLog(Log.WARN, "Rail media: stock output close animation failed", error);
            return false;
        }
    }

    /** A tap beside the page: plays the closing motion, then closes. */
    private void closeOutputPageAnimated(String why) {
        if (outputPage == null || outputClosing) return;
        outputClosing = true;
        if (outputShownListener != null) outputShownListener.accept(false);
        if (stockHideOutput(why)) return;
        animateOutput(false, () -> closeOutputPage(why));
    }

    void closeOutputPage(String why) {
        if (outputPage == null) return;
        // A motion still running gives the page its glass back before the page goes.
        if (outputAnimator != null) outputAnimator.cancel();
        FrameLayout host = outputPage;
        View detail = outputDetail;
        Object page = outputController;
        outputPage = null;
        outputDetail = null;
        outputController = null;
        outputClosing = false;
        if (outputShownListener != null) outputShownListener.accept(false);
        pendingCloseWhy = null;
        Object animator = stockAnimator;
        stockAnimator = null;
        if (animator != null) {
            try {
                animator.getClass().getMethod("cancel").invoke(animator);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Already over.
            }
        }
        if (detail != null) {
            // As the stock window resets it (resetMediaOutputAfterRotation), so it comes back whole there.
            detail.setVisibility(VISIBLE);
            detail.setTranslationX(0f);
            detail.setTranslationY(0f);
            detail.animate().cancel();
            detail.setAlpha(1f);
            detail.setScaleX(1f);
            detail.setScaleY(1f);
        }
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child == host) continue;
            child.animate().cancel();
            child.setAlpha(1f);
        }
        restoreSizeCaps();
        if (page != null) invokeQuietly(page, "onStop");
        // The stock media dialog builds this page again from the same controller: leave it no parent here.
        if (detail != null && detail.getParent() == host) host.removeView(detail);
        if (detail != null && borrowedFrom != null && detail.getParent() == null) {
            try {
                int index = Math.min(borrowedIndex, borrowedFrom.getChildCount());
                if (borrowedParams != null) borrowedFrom.addView(detail, Math.max(0, index), borrowedParams);
                else borrowedFrom.addView(detail, Math.max(0, index));
            } catch (RuntimeException error) {
                moduleLog(Log.WARN, "Rail media: unable to give the output page back", error);
            }
        }
        borrowedFrom = null;
        borrowedParams = null;
        if (host.getParent() == this) removeView(host);
        moduleLog(Log.INFO, "Rail media: output page closed (" + why + ")", null);
    }

    /**
     * The page lists devices through its MediaSwitchingController, which the stock dialog sets for the playing
     * app before it opens the page. If none is set, one is made for the playing app through a factory the page
     * (or the dialog controller) holds.
     */
    private Object prepareSwitchingController(Object page) {
        Object current = invokeQuietly(page, "getMediaSwitchingController");
        if (current != null) return current;
        try {
            Object media = api.currentMedia();
            if (media != null) lastMedia = media;
            String target = lastMedia == null ? null : (String) api.packageName.invoke(lastMedia);
            MediaSession.Token token = lastMedia == null ? null : (MediaSession.Token) api.sessionToken.invoke(lastMedia);
            Method set = null;
            for (Method method : page.getClass().getMethods()) {
                if (method.getName().equals("setMediaSwitchingController") && method.getParameterCount() == 1) set = method;
            }
            if (set == null) return null;
            Class<?> wanted = set.getParameterTypes()[0];
            for (Object owner : new Object[]{page, api.dialogController}) {
                for (Class<?> type = owner.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                    for (Field field : type.getDeclaredFields()) {
                        if (field.getType().isPrimitive()) continue;
                        field.setAccessible(true);
                        Object factory = field.get(owner);
                        if (factory == null) continue;
                        if (isProvider(factory.getClass())) {
                            // A dagger Provider/Lazy around the factory.
                            factory = factory.getClass().getMethod("get").invoke(factory);
                            if (factory == null) continue;
                        }
                        for (Method create : factory.getClass().getMethods()) {
                            if (!create.getName().equals("create") || !wanted.isAssignableFrom(create.getReturnType())) continue;
                            Class<?>[] params = create.getParameterTypes();
                            Object[] args = new Object[params.length];
                            boolean fillable = true;
                            for (int i = 0; i < params.length; i++) {
                                if (params[i] == String.class) args[i] = target;
                                else if (params[i] == android.os.UserHandle.class) args[i] = android.os.Process.myUserHandle();
                                else if (params[i] == MediaSession.Token.class) args[i] = token;
                                else if (params[i] == boolean.class) args[i] = false;
                                else if (params[i].isPrimitive()) fillable = false;
                                else args[i] = null;
                            }
                            if (!fillable) continue;
                            create.setAccessible(true);
                            Object made = create.invoke(factory, args);
                            if (made == null) continue;
                            set.invoke(page, made);
                            moduleLog(Log.INFO, "Rail media: made a media switching controller for " + target + " via "
                                    + factory.getClass().getName() + ".create" + java.util.Arrays.toString(params), null);
                            return made;
                        }
                    }
                }
            }
            moduleLog(Log.INFO, "Rail media: the output page has no media switching controller and no factory was found", null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            moduleLog(Log.WARN, "Rail media: unable to make a media switching controller", error);
        }
        return null;
    }

    private static boolean isProvider(Class<?> type) {
        for (Class<?> at = type; at != null && at != Object.class; at = at.getSuperclass()) {
            for (Class<?> face : at.getInterfaces()) {
                String name = face.getName();
                if (name.equals("javax.inject.Provider") || name.equals("dagger.Lazy") || name.equals("dagger.internal.Provider")) return true;
            }
        }
        return false;
    }

    private void describeOutputPage(Object page) {
        if (outputPageDescribed) return;
        outputPageDescribed = true;
        StringBuilder fields = new StringBuilder();
        for (Class<?> type = page.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                try {
                    field.setAccessible(true);
                    Object value = field.get(page);
                    if (fields.length() > 0) fields.append(", ");
                    fields.append(field.getName()).append('=')
                            .append(value == null ? "null" : value.getClass().getName());
                } catch (ReflectiveOperationException | RuntimeException unreadable) {
                    // Skip it.
                }
            }
        }
        moduleLog(Log.INFO, "Rail media: output page controller fields: " + fields, null);
    }

    private void listParts(View view, StringBuilder out, int depth) {
        if (depth > 4 || out.length() > 1500) return;
        if (out.length() > 0) out.append(", ");
        out.append(viewName(view)).append(view.getVisibility() == VISIBLE ? "" : "(hidden)");
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) listParts(group.getChildAt(i), out, depth + 1);
        }
    }

    private static Object invokeQuietly(Object owner, String name) {
        try {
            Method method = owner.getClass().getMethod(name);
            method.setAccessible(true);
            return method.invoke(owner);
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: " + owner.getClass().getSimpleName() + "." + name + " failed", error);
            return null;
        }
    }

    private boolean outputDetailDescribed;

    /**
     * ColorOS shows media output as a control-centre detail page: the media dialog controller keeps it in
     * mediaOutputDetailAdapter (OplusMediaOutputPageController, a QS detail adapter). The stock listener only
     * exists while the stock full-screen dialog is open, so the detail page is shown here directly, through
     * whichever of its dialog provider, dialog supply or the controller's view-dialog interactor has a
     * show method that takes it.
     */
    private boolean showOutputDetail() {
        Object controller = api.dialogController;
        if (controller == null) return false;
        try {
            Object page = ControlCentreModule.field(controller.getClass(), "mediaOutputDetailAdapter").get(controller);
            if (page == null) return false;
            java.util.List<Object> hosts = new java.util.ArrayList<>();
            for (String getter : new String[]{"getDialogProvider", "getQSDialogSupply"}) {
                try {
                    Object host = page.getClass().getMethod(getter).invoke(page);
                    if (host != null) hosts.add(host);
                } catch (ReflectiveOperationException | RuntimeException missing) {
                    // Not on this firmware.
                }
            }
            try {
                Object interactor = ControlCentreModule.field(controller.getClass(), "viewDialogInteractor").get(controller);
                if (interactor != null) hosts.add(interactor);
            } catch (ReflectiveOperationException | RuntimeException missing) {
                // Not on this firmware.
            }
            for (Object host : hosts) {
                for (Class<?> type = host.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                    for (Method method : type.getDeclaredMethods()) {
                        String name = method.getName().toLowerCase(java.util.Locale.ROOT);
                        if (!name.startsWith("show") || method.getParameterCount() == 0) continue;
                        Class<?>[] params = method.getParameterTypes();
                        if (!params[0].isInstance(page)) continue;
                        Object[] args = new Object[params.length];
                        args[0] = page;
                        boolean fillable = true;
                        for (int i = 1; i < params.length; i++) {
                            if (params[i] == boolean.class) args[i] = false;
                            else if (params[i] == int.class) args[i] = 0;
                            else if (params[i] == long.class) args[i] = 0L;
                            else if (params[i] == float.class) args[i] = 0f;
                            else if (params[i].isPrimitive()) fillable = false;
                            else if (View.class.isAssignableFrom(params[i])) args[i] = findOutput(this);
                            else args[i] = null;
                        }
                        if (!fillable) continue;
                        method.setAccessible(true);
                        method.invoke(host, args);
                        moduleLog(Log.INFO, "Rail media: output detail shown via " + host.getClass().getName() + "."
                                + method.getName() + java.util.Arrays.toString(params), null);
                        return true;
                    }
                }
            }
            if (!outputDetailDescribed) {
                outputDetailDescribed = true;
                for (Object host : hosts) {
                    StringBuilder methods = new StringBuilder();
                    for (Method method : host.getClass().getMethods()) {
                        if (method.getDeclaringClass() == Object.class) continue;
                        if (methods.length() > 0) methods.append(", ");
                        methods.append(method.getName()).append(java.util.Arrays.toString(method.getParameterTypes()));
                    }
                    moduleLog(Log.INFO, "Rail media: output detail host " + host.getClass().getName() + " methods: " + methods, null);
                }
                StringBuilder types = new StringBuilder();
                for (Class<?> type = page.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                    types.append(type.getName()).append(java.util.Arrays.toString(type.getInterfaces())).append(' ');
                }
                moduleLog(Log.INFO, "Rail media: no show method takes the output page; page types: " + types, null);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to show the output detail page", error);
        }
        return false;
    }

    /** The stock IClickListener: the dialog controller itself, or one it holds; null if none is found. */
    private Object stockListener() {
        // Looked up again on each tap until found: the stock adapter only exists once the stock player was opened.
        if (stockListener != null) return stockListener;
        Object controller = api.dialogController;
        StringBuilder outputMethods = new StringBuilder();
        if (controller != null) {
            // The controller itself, a field of it, or (as on ColorOS 16/17) the IClickListener that the
            // controller gave to its own pager adapter: one level deeper.
            stockListener = listenerIn(controller, 2, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
            for (Method candidate : controller.getClass().getDeclaredMethods()) {
                if (candidate.getName().toLowerCase(java.util.Locale.ROOT).contains("output")) {
                    if (outputMethods.length() > 0) outputMethods.append(", ");
                    outputMethods.append(candidate.getName()).append(java.util.Arrays.toString(candidate.getParameterTypes()));
                }
            }
        }
        if (stockListener == null && controller != null && !controllerDescribed) {
            controllerDescribed = true;
            describeController(controller);
        }
        moduleLog(Log.INFO, "Rail media: stock output listener "
                + (stockListener != null ? stockListener.getClass().getName() : "not found")
                + "; dialog controller output methods: " + (outputMethods.length() == 0 ? "none" : outputMethods), null);
        return stockListener;
    }

    /** Pagers and lists (ViewPager2, RecyclerView) in a view tree: their adapters may hold the stock listener. */
    private Object listenerInViews(View view, java.util.Set<Object> seen, int level) {
        if (view == null || level > 12 || !seen.add(view)) return null;
        try {
            Method getAdapter = view.getClass().getMethod("getAdapter");
            Object adapter = getAdapter.invoke(view);
            if (adapter != null && !(adapter instanceof View) && adapter != this.adapter) {
                Object found = listenerIn(adapter, 1, seen);
                if (found != null) {
                    moduleLog(Log.INFO, "Rail media: stock output listener found in the adapter of "
                            + view.getClass().getSimpleName() + " " + viewName(view), null);
                    return found;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException noAdapter) {
            // Not a pager or list.
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                Object found = listenerInViews(group.getChildAt(i), seen, level + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** When the listener is not found: the controller's fields and its output detail adapter, for the next try. */
    private void describeController(Object controller) {
        StringBuilder fields = new StringBuilder();
        for (Field field : controller.getClass().getDeclaredFields()) {
            if (field.getType().isPrimitive() || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            try {
                field.setAccessible(true);
                Object value = field.get(controller);
                if (fields.length() > 0) fields.append(", ");
                fields.append(field.getName()).append('=').append(value == null ? "null" : value.getClass().getName());
            } catch (ReflectiveOperationException | RuntimeException skipped) {
                // Not readable.
            }
        }
        moduleLog(Log.INFO, "Rail media: dialog controller fields: " + fields, null);
        StringBuilder methods = new StringBuilder();
        for (Method method : controller.getClass().getDeclaredMethods()) {
            if (methods.length() > 0) methods.append(", ");
            methods.append(method.getName()).append('/').append(method.getParameterCount());
        }
        moduleLog(Log.INFO, "Rail media: dialog controller methods: " + methods, null);
        try {
            Field detail = ControlCentreModule.field(controller.getClass(), "mediaOutputDetailAdapter");
            Object value = detail.get(controller);
            if (value != null) {
                StringBuilder detailMethods = new StringBuilder();
                for (Method method : value.getClass().getDeclaredMethods()) {
                    if (detailMethods.length() > 0) detailMethods.append(", ");
                    detailMethods.append(method.getName()).append(java.util.Arrays.toString(method.getParameterTypes()));
                }
                moduleLog(Log.INFO, "Rail media: output detail adapter " + value.getClass().getName()
                        + " methods: " + detailMethods, null);
            }
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            moduleLog(Log.INFO, "Rail media: no output detail adapter field", unavailable);
        }
    }

    private boolean controllerDescribed;

    private Object listenerIn(Object owner, int depth, java.util.Set<Object> seen) {
        if (owner == null || !seen.add(owner)) return null;
        if (api.clickListener.isInstance(owner) && !Proxy.isProxyClass(owner.getClass())) return owner;
        if (depth == 0) return null;
        for (Class<?> type = owner.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            if (type.getName().startsWith("java.") || type.getName().startsWith("android.")) break;
            for (Field field : type.getDeclaredFields()) {
                if (field.getType().isPrimitive() || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                try {
                    field.setAccessible(true);
                    Object value = field.get(owner);
                    if (value == null || value instanceof CharSequence) continue;
                    // The stock full-screen player keeps its own pager adapter inside its dialog view.
                    Object found = value instanceof View view ? listenerInViews(view, seen, 0)
                            : listenerIn(value, depth - 1, seen);
                    if (found != null) {
                        moduleLog(Log.INFO, "Rail media: stock output listener found at " + type.getSimpleName()
                                + "." + field.getName(), null);
                        return found;
                    }
                } catch (ReflectiveOperationException | RuntimeException skipped) {
                    // Not readable: not the listener.
                }
            }
        }
        return null;
    }

    private void openOutput() {
        try {
            // The card may have been bound before anything played: look up the playing media again.
            Object media = api.currentMedia();
            if (media != null) lastMedia = media;
            Intent intent;
            String target;
            if (lastMedia != null) {
                target = (String) api.packageName.invoke(lastMedia);
                intent = new Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG")
                        .putExtra("package_name", target)
                        .putExtra("key_media_session_token", (MediaSession.Token) api.sessionToken.invoke(lastMedia));
            } else {
                // Nothing playing: the system output switcher, as the stock button opens then.
                target = "system";
                intent = new Intent("com.android.systemui.action.LAUNCH_SYSTEM_MEDIA_OUTPUT_DIALOG");
            }
            intent.setPackage("com.android.systemui");
            getContext().sendBroadcast(intent);
            moduleLog(Log.INFO, "Rail media: output button tapped, asked SystemUI for the output dialog of " + target, null);
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to open media output", error);
        }
    }

    /**
     * The stock output pill in this card is left unset by SystemUI (it is the full-screen dialog that sets it
     * up), so it showed a dark icon and did nothing. Give it the stock look of the dialog, white icon and text,
     * and make it open the output dialog.
     */
    private void setUpStockOutput(View output) {
        // The pill's own stock click goes through the adapter to onMediaOutputClick (stockOutputClick), with
        // the stock arguments; it is kept as it is.
        output.setEnabled(true);
        output.setAlpha(1f);
        whiten(output);
        moduleLog(Log.INFO, "Rail media: stock output button set up (white)", null);
    }

    private static void whiten(View view) {
        if (view instanceof android.widget.ImageView image) {
            image.setImageTintList(android.content.res.ColorStateList.valueOf(0xffffffff));
            image.setColorFilter(0xffffffff, android.graphics.PorterDuff.Mode.SRC_IN);
        } else if (view instanceof android.widget.TextView text) {
            text.setTextColor(0xffffffff);
            for (android.graphics.drawable.Drawable icon : text.getCompoundDrawablesRelative()) {
                if (icon != null) icon.mutate().setTint(0xffffffff);
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) whiten(group.getChildAt(i));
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
        closeOutputPage("panel released");
        removeAllViews();
        try {
            api.destroy.invoke(adapter);
        } catch (ReflectiveOperationException | RuntimeException error) {
            moduleLog(Log.WARN, "Rail media: unable to release card", error);
        }
    }

    /** DetailAnimationManager's position curves and durations, read from SystemUI (fallback: its stock values). */
    private record DetailMotion(android.animation.TimeInterpolator enter, long enterMs,
                                android.animation.TimeInterpolator exit, long exitMs, boolean stock) {
        private static DetailMotion cached;

        static synchronized DetailMotion of(ClassLoader loader) {
            if (cached != null) return cached;
            DetailMotion result = new DetailMotion(new android.view.animation.PathInterpolator(.3f, 0f, .1f, 1f), 650,
                    new android.view.animation.PathInterpolator(.3f, 0f, .1f, 1f), 400, false);
            try {
                Class<?> manager = loader.loadClass("com.oplus.systemui.viewdialog.ui.animation.DetailAnimationManager");
                Object companion = manager.getField("Companion").get(null);
                Object enter = companion.getClass().getMethod("getEnterInterpolator").invoke(companion);
                Object exit = companion.getClass().getMethod("getExitInterpolator").invoke(companion);
                Method position = enter.getClass().getMethod("getPositionInterpolator");
                result = new DetailMotion((android.animation.TimeInterpolator) position.invoke(enter),
                        duration(manager, "enterTimings", 650), (android.animation.TimeInterpolator) position.invoke(exit),
                        duration(manager, "exitTimings", 400), true);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                moduleLog(Log.WARN, "Rail media: DetailAnimationManager curves unavailable, using the fallback", unavailable);
            }
            cached = result;
            moduleLog(Log.INFO, "Rail media: detail motion open " + result.enterMs() + " ms, close " + result.exitMs()
                    + " ms (" + (result.stock() ? "DetailAnimationManager" : "fallback") + ")", null);
            return result;
        }

        private static long duration(Class<?> manager, String name, long fallback) {
            try {
                Field field = manager.getDeclaredField(name);
                field.setAccessible(true);
                Object timings = field.get(null);
                return (long) timings.getClass().getMethod("getTotalDuration").invoke(timings);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return fallback;
            }
        }
    }
}
