package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import java.util.function.IntSupplier;

/**
 * The page rail's media panel: a stock large media player of its own, centred in the panel at the height of
 * {@code rows} grid rows. The stock player keeps its own glass material, artwork and live progress.
 */
final class RailMediaPanel extends FrameLayout {
    private final NativeWidgets.StandalonePlayer player;
    private final IntSupplier playerHeight;

    RailMediaPanel(Context context, NativeWidgets.StandalonePlayer player, IntSupplier playerHeight) {
        super(context);
        this.player = player;
        this.playerHeight = playerHeight;
        setClipChildren(false);
        setClipToPadding(false);
        addView(player.view, new LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
    }

    View player() { return player.view; }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int height = Math.min(MeasureSpec.getSize(heightSpec), Math.max(0, playerHeight.getAsInt()));
        LayoutParams params = (LayoutParams) player.view.getLayoutParams();
        if (height > 0 && params.height != height) params.height = height;
        super.onMeasure(widthSpec, heightSpec);
    }

    void release() {
        removeView(player.view);
        player.release();
    }
}
