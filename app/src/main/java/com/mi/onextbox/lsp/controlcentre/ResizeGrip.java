package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.util.Log;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import java.lang.reflect.Method;

final class ResizeGrip extends FrameLayout {
    private static Method backdrop = backdropMethod();
    private static boolean blurReported;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arc = new Path();
    private final Path outline = new Path();
    private final float density;
    private final View glass;
    private boolean dragging, backdropApplied;
    private float cornerRadius = -1;

    ResizeGrip(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        glass = new View(context);
        glass.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline shape) {
                if (!outline.isEmpty()) shape.setPath(outline);
            }
        });
        glass.setClipToOutline(true);
        addView(glass, new FrameLayout.LayoutParams(-1, -1));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private static Method backdropMethod() {
        try {
            Method method = View.class.getMethod("setBackdropRenderEffect", RenderEffect.class);
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException | RuntimeException error) {
            return null;
        }
    }

    private void applyBackdrop() {
        backdropApplied = true;
        if (backdrop != null) {
            try {
                float radius = 7 * density;
                backdrop.invoke(glass, RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
                reportBackdrop("Backdrop blur attached to resize grip", null);
                return;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                backdrop = null;
                reportBackdrop("Backdrop blur is unavailable on the resize grip", error);
                return;
            }
        }
        reportBackdrop("Backdrop blur is unavailable on the resize grip", null);
    }

    private static void reportBackdrop(String message, Throwable error) {
        if (blurReported) return;
        blurReported = true;
        if (error == null) Log.i(ControlCentreModule.TAG, message);
        else Log.w(ControlCentreModule.TAG, message, error);
    }

    void followCorner(float radius) {
        float width = getWidth(), height = getHeight();
        if (width == 0 || height == 0 || Math.abs(radius - cornerRadius) < .5f) return;
        cornerRadius = radius;
        float diagonal = radius * .707107f;
        float inset = radius - diagonal;
        setTranslationX(width / 2 - inset);
        setTranslationY(height / 2 - inset);
        float centerX = width / 2 - diagonal;
        float centerY = height / 2 - diagonal;
        float halfSweep = Math.min(37, (float) Math.toDegrees(8 * density / radius));
        arc.rewind();
        arc.addArc(new RectF(centerX - radius, centerY - radius, centerX + radius, centerY + radius),
                45 - halfSweep, halfSweep * 2);
        outline.rewind();
        stroke.setStrokeWidth(6.2f * density);
        stroke.getFillPath(arc, outline);
        glass.invalidateOutline();
        if (!backdropApplied) applyBackdrop();
        invalidate();
    }

    void setDragging(boolean dragging) {
        if (this.dragging == dragging) return;
        this.dragging = dragging;
        invalidate();
    }

    boolean hit(float x, float y) {
        float dx = x - getX() - getWidth() / 2f, dy = y - getY() - getHeight() / 2f;
        return getVisibility() == VISIBLE && Math.hypot(dx, dy) <= 13 * density;
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        stroke.setStrokeWidth(6.2f * density);
        stroke.setColor(dragging ? 0x906a7d89 : 0x78596770);
        canvas.drawPath(arc, stroke);
        stroke.setStrokeWidth(.8f * density);
        stroke.setColor(dragging ? 0xaa9babb4 : 0x9a8b99a1);
        canvas.drawPath(outline, stroke);
    }
}
