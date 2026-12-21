package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;

/**
 * The page rail's media panel: the expanded player, centred in the panel at the height {@code playerHeight}
 * gives (the panel's height). If the expanded player is unavailable it hosts a stock large media player.
 */
final class RailMediaPanel extends FrameLayout {
    private final View player;
    private final Runnable release;
    /** The player's height for a given panel width (the width is 0 while it is not known yet). */
    private final IntUnaryOperator playerHeight;

    RailMediaPanel(Context context, NativeWidgets.StandalonePlayer player, IntSupplier playerHeight) {
        this(context, player.view, player::release, width -> playerHeight.getAsInt());
    }

    RailMediaPanel(Context context, RailExpandedPlayer player, IntSupplier playerHeight) {
        this(context, player, player::release, width -> cardHeight(playerHeight.getAsInt(),
                width > 0 ? width : player.getWidth(), player::preferredHeight));
    }

    RailMediaPanel(Context context, StockExpandedPlayer player, IntSupplier playerHeight) {
        this(context, player, player::release, width -> cardHeight(playerHeight.getAsInt(),
                width > 0 ? width : player.getWidth(), player::preferredHeight));
    }

    /**
     * The card's height: its aspect at {@code width}, never taller than {@code limit}. Sized from the width the
     * panel is being measured at, not the player's last laid-out width: on the first measure the player is still
     * 0 wide, and sizing it to the whole panel then left the card the panel's full height (the big card).
     */
    private static int cardHeight(int limit, int width, IntUnaryOperator preferred) {
        return width > 0 ? Math.min(limit, preferred.applyAsInt(width)) : limit;
    }

    private RailMediaPanel(Context context, View player, Runnable release, IntUnaryOperator playerHeight) {
        super(context);
        this.player = player;
        this.release = release;
        this.playerHeight = playerHeight;
        setClipChildren(false);
        setClipToPadding(false);
        addView(player, new LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
    }

    private boolean touchable;

    /**
     * Only the panel on screen takes touches. Rail panels sit above the main grid in the pager, so a hidden
     * one must not swallow touches meant for the main grid's tiles.
     */
    void setTouchable(boolean touchable) {
        this.touchable = touchable;
        if (player instanceof StockExpandedPlayer stock) stock.setSelectedPanel(touchable);
    }

    boolean usesStockCard() { return player instanceof StockExpandedPlayer; }

    /** Shows or hides the stock card's artwork blur band (hidden while the panels shrink and swap). */
    void setPhotoBlurShown(boolean shown) {
        if (player instanceof StockExpandedPlayer stock) stock.setPhotoBlurShown(shown);
    }

    private boolean layered;

    /**
     * From immo (confirmed by 리노 on 12-09): the stock card blurs what lies under its title with
     * ProgressiveBlurOverlay views (a background render effect). Drawn into the pager's own layer while panels move,
     * that effect sees an empty layer and turns into a black band. Hide every such overlay while the card is in a
     * layer (not only the artwork's one), show them at rest.
     */
    void setLayered(boolean layered) {
        if (this.layered == layered || !usesStockCard()) return;
        this.layered = layered;
        setPhotoBlurShown(!layered);
        int found = toggleBlurOverlays(player, layered ? 0f : 1f);
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(android.util.Log.INFO, ControlCentreModule.TAG,
                "Rail media: " + (layered ? "hid " : "restored ") + found
                        + " stock blur overlay(s) for the panel switch", null);
    }

    private static int toggleBlurOverlays(View view, float alpha) {
        int found = 0;
        if (view.getClass().getName().endsWith("ProgressiveBlurOverlay")) {
            view.setAlpha(alpha);
            found++;
        }
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) found += toggleBlurOverlays(group.getChildAt(i), alpha);
        }
        return found;
    }

    /** Told when the stock output page opens over the card (true) or closes (false). */
    void setOutputShownListener(java.util.function.Consumer<Boolean> listener) {
        if (player instanceof StockExpandedPlayer stock) stock.setOutputShownListener(listener);
    }

    @Override public boolean hasOverlappingRendering() {
        // Keep the native card on the window canvas so its backdrop has the correct source.
        return !usesStockCard();
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if (!touchable) return false;
        if (outputShowing()) {
            // The output page's list scrolls: keep the page pager and the shade from taking its drags.
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            return super.dispatchTouchEvent(event);
        }
        if (usesStockCard() && dispatchToSlider(event)) return true;
        return super.dispatchTouchEvent(event);
    }

    /** The stock card's slider being dragged (seek or volume), or null. */
    private View slider;
    private final int[] panelSpot = new int[2], sliderSpot = new int[2];

    boolean dragsSlider() { return slider != null || outputShowing(); }

    /** The stock output page is open over the card. */
    private boolean outputShowing() {
        return player instanceof StockExpandedPlayer stock && stock.outputShowing();
    }

    /**
     * Drags on the stock card's seek and volume bars: a touch on a bar, or within a finger's reach of it as on
     * the stock player, goes straight to that bar for the whole drag, and nothing above (the page pager, the
     * shade pager, the shade's pull) may take it over.
     */
    private boolean dispatchToSlider(android.view.MotionEvent event) {
        int action = event.getActionMasked();
        if (action == android.view.MotionEvent.ACTION_DOWN) {
            slider = sliderNear(event.getX(), event.getY());
            if (slider == null) return false;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(android.util.Log.INFO, ControlCentreModule.TAG,
                    "Rail media: slider drag on " + sliderName(slider), null);
        }
        if (slider == null) return false;
        getLocationInWindow(panelSpot);
        slider.getLocationInWindow(sliderSpot);
        android.view.MotionEvent local = android.view.MotionEvent.obtain(event);
        float y = Math.max(0, Math.min(slider.getHeight() - 1, event.getY() + panelSpot[1] - sliderSpot[1]));
        local.setLocation(event.getX() + panelSpot[0] - sliderSpot[0], y);
        slider.dispatchTouchEvent(local);
        local.recycle();
        if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) slider = null;
        else if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        return true;
    }

    /** The visible bar under (x, y), or within 18dp above or below it. */
    private View sliderNear(float x, float y) {
        java.util.List<View> bars = new java.util.ArrayList<>();
        collectSliders(player, bars);
        float reach = 18 * getResources().getDisplayMetrics().density;
        getLocationInWindow(panelSpot);
        View best = null;
        float bestGap = Float.MAX_VALUE;
        for (View bar : bars) {
            bar.getLocationInWindow(sliderSpot);
            float left = sliderSpot[0] - panelSpot[0], top = sliderSpot[1] - panelSpot[1];
            if (x < left || x > left + bar.getWidth()) continue;
            float gap = y < top ? top - y : y > top + bar.getHeight() ? y - top - bar.getHeight() : 0;
            if (gap <= reach && gap < bestGap) {
                best = bar;
                bestGap = gap;
            }
        }
        return best;
    }

    private static void collectSliders(View view, java.util.List<View> out) {
        if (view.getVisibility() != VISIBLE || !view.isEnabled()) return;
        String type = view.getClass().getName();
        if (view instanceof android.widget.AbsSeekBar || type.contains("SeekBar") || type.contains("Slider")) {
            if (view.getWidth() > 0) out.add(view);
            return;
        }
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collectSliders(group.getChildAt(i), out);
        }
    }

    private String sliderName(View view) {
        try {
            return getResources().getResourceEntryName(view.getId()) + " (" + view.getClass().getSimpleName() + ")";
        } catch (RuntimeException unnamed) {
            return view.getClass().getSimpleName();
        }
    }

    View player() { return player; }

    /** Bounds of the player in panel coordinates, for centring the small panel on it. */
    boolean contentBounds(android.graphics.RectF out) {
        if (player.getWidth() == 0 || player.getHeight() == 0) return false;
        // In the pager's coordinates: the landscape media page sits in the middle of the pager, not at its left edge.
        out.set(player.getLeft() + getLeft(), player.getTop() + getTop(), player.getRight() + getLeft(),
                player.getBottom() + getTop());
        return true;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        LayoutParams params = (LayoutParams) player.getLayoutParams();
        int width = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED ? 0
                : Math.max(0, MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight()
                        - params.leftMargin - params.rightMargin);
        int height = Math.min(MeasureSpec.getSize(heightSpec), Math.max(0, playerHeight.applyAsInt(width)));
        if (height > 0 && params.height != height) params.height = height;
        super.onMeasure(widthSpec, heightSpec);
    }

    void release() {
        removeView(player);
        release.run();
    }
}
