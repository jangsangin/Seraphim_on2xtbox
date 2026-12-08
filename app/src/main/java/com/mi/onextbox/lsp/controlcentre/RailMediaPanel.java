package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import java.util.function.IntSupplier;

/**
 * The page rail's media panel: the expanded player, centred in the panel at the height {@code playerHeight}
 * gives (the panel's height). If the expanded player is unavailable it hosts a stock large media player.
 */
final class RailMediaPanel extends FrameLayout {
    private final View player;
    private final Runnable release;
    private final IntSupplier playerHeight;

    RailMediaPanel(Context context, NativeWidgets.StandalonePlayer player, IntSupplier playerHeight) {
        this(context, player.view, player::release, playerHeight);
    }

    RailMediaPanel(Context context, RailExpandedPlayer player, IntSupplier playerHeight) {
        this(context, player, player::release, () -> Math.min(playerHeight.getAsInt(),
                player.getWidth() > 0 ? player.preferredHeight(player.getWidth()) : playerHeight.getAsInt()));
    }

    RailMediaPanel(Context context, StockExpandedPlayer player, IntSupplier playerHeight) {
        this(context, player, player::release, () -> Math.min(playerHeight.getAsInt(),
                player.getWidth() > 0 ? player.preferredHeight(player.getWidth()) : playerHeight.getAsInt()));
    }

    private RailMediaPanel(Context context, View player, Runnable release, IntSupplier playerHeight) {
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

    @Override public boolean hasOverlappingRendering() {
        // Keep the native card on the window canvas so its backdrop has the correct source.
        return !usesStockCard();
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        return touchable && super.dispatchTouchEvent(event);
    }

    View player() { return player; }

    /** Bounds of the player in panel coordinates, for centring the small panel on it. */
    boolean contentBounds(android.graphics.RectF out) {
        if (player.getWidth() == 0 || player.getHeight() == 0) return false;
        out.set(player.getLeft(), player.getTop(), player.getRight(), player.getBottom());
        return true;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int height = Math.min(MeasureSpec.getSize(heightSpec), Math.max(0, playerHeight.getAsInt()));
        LayoutParams params = (LayoutParams) player.getLayoutParams();
        if (height > 0 && params.height != height) params.height = height;
        super.onMeasure(widthSpec, heightSpec);
    }

    void release() {
        removeView(player);
        release.run();
    }
}
