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
                com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                        "Rail media: showing " + choice, null);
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
    }

    int preferredHeight(int width) { return Math.round(width * ASPECT); }

    void setSelectedPanel(boolean selected) {
        if (this.selected == selected) return;
        this.selected = selected;
        if (!selected) closeOutputPage("panel left");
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
            try {
                stock.onClick(view);
            } catch (ClassCastException noStockWindow) {
                // The stock handler's own work (starting the app) is done; only closing the stock media window
                // failed, and there is none. The output pill's low-blur path fails before opening anything:
                // open the output page here instead.
                boolean output = viewName(view).toLowerCase(java.util.Locale.ROOT).contains("output");
                moduleLog(Log.INFO, "Rail media: stock " + viewName(view) + " click wanted the stock media window"
                        + (output ? ", opening the output page here" : ", app launch kept"), null);
                if (output && !showOutputInPanel()) openOutput();
            }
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
                view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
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
        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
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
            host = new FrameLayout(getContext());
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
            // The stock page's own size: it fills the card's area up to the caps of its container, centred.
            if (detail.getParent() == null) host.addView(detail, new LayoutParams(stockPageWidth(), -1, android.view.Gravity.CENTER));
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
            if (!stockShowOutput(detail)) animateOutput(true, null);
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
     * As in the stock media window: the expanded card fades out while the output page grows from the card's
     * size to its own and fades in; closing plays it backwards.
     */
    private void animateOutput(boolean opening, Runnable end) {
        View page = outputDetail;
        if (page == null) {
            if (end != null) end.run();
            return;
        }
        android.view.animation.Interpolator ease = new android.view.animation.PathInterpolator(0.3f, 0f, 0.1f, 1f);
        long duration = 350;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child == outputPage) continue;
            child.animate().cancel();
            child.animate().alpha(opening ? 0f : 1f).setDuration(opening ? 200 : duration).setInterpolator(ease).start();
        }
        Runnable grow = () -> {
            float fromX = getWidth() > 0 && page.getWidth() > 0 ? (float) getWidth() / page.getWidth() : 1f;
            float fromY = getHeight() > 0 && page.getHeight() > 0 ? (float) getHeight() / page.getHeight() : 1f;
            page.animate().cancel();
            if (opening) {
                page.setAlpha(0f);
                page.setScaleX(fromX);
                page.setScaleY(fromY);
            }
            page.animate().alpha(opening ? 1f : 0f).scaleX(opening ? 1f : fromX).scaleY(opening ? 1f : fromY)
                    .setDuration(duration).setInterpolator(ease)
                    .withEndAction(() -> {
                        page.setScaleX(1f);
                        page.setScaleY(1f);
                        page.setAlpha(1f);
                        if (end != null) end.run();
                    }).start();
        };
        if (opening && !page.isLaidOut()) {
            page.setAlpha(0f);
            page.post(grow);
        } else {
            grow.run();
        }
    }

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
}
