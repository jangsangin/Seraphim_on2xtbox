package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import java.util.List;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Vertical page rail at the right edge of the Control Centre (the ONextBox "page rail" switch). It shows one
 * mark per grid page (chosen per page in ONextBox, like favourites; by default a heart for the first page
 * and dots for the rest) and jumps the grid to a page when the
 * mark is tapped, or follows the finger while it slides along the rail, with a knob under the finger.
 * It only drives {@link TileGrid.Pager}; it never touches the stock tiles, folders or their glass surfaces.
 */
final class PageRail extends View {
    private final TileGrid.Pager pager;
    private final Paint marks = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokes = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path();
    private final RectF arc = new RectF();
    private List<String> icons = PanelSettings.parseRailIcons("");
    private final float density;
    private boolean tracking;
    private long trackedDownTime = -1;
    private float fingerY = -1;
    private int trackedPage = -1;

    PageRail(Context context, TileGrid.Pager pager) {
        super(context);
        this.pager = pager;
        density = context.getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setWillNotDraw(false);
        knob.setColor(0x99ffffff);
        strokes.setStyle(Paint.Style.STROKE);
        strokes.setStrokeCap(Paint.Cap.ROUND);
    }

    void setIcons(List<String> icons) {
        if (this.icons.equals(icons)) return;
        this.icons = icons;
        invalidate();
    }

    private String iconOf(int page) {
        return page < icons.size() ? icons.get(page) : "dot";
    }

    /** Width of the rail's touch area. */
    static int widthDp() { return 28; }

    /** Distance between two marks. */
    private float step() { return 34 * density; }

    private float firstMark(int count) {
        return getHeight() / 2f - step() * (count - 1) / 2f;
    }

    /** The page whose mark is nearest to {@code y}, for {@code count} marks spaced {@code step} apart from {@code first}. */
    static int pageAt(float y, float first, float step, int count) {
        if (count <= 1 || step <= 0) return 0;
        int page = Math.round((y - first) / step);
        return Math.max(0, Math.min(count - 1, page));
    }

    /** True while this rail owns the gesture that started with {@code event}'s down time. */
    boolean ownsGesture(MotionEvent event) {
        return trackedDownTime >= 0 && trackedDownTime == event.getDownTime();
    }

    void onPageScroll() {
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int count = pager.pageCount();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                if (count <= 1 || getAlpha() <= 0 || getVisibility() != VISIBLE) return false;
                tracking = true;
                trackedDownTime = event.getDownTime();
                trackedPage = pager.currentPage();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                follow(event.getY(), count);
                return true;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (tracking) follow(event.getY(), count);
                return tracking;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                boolean wasTracking = tracking;
                tracking = false;
                fingerY = -1;
                trackedPage = -1;
                // Keep ownership until the stock interceptors have seen the end of this gesture.
                post(() -> trackedDownTime = -1);
                invalidate();
                return wasTracking;
            }
            default -> {
                return tracking;
            }
        }
    }

    private void follow(float y, int count) {
        float first = firstMark(count);
        float last = first + step() * (count - 1);
        fingerY = Math.max(first - step() * .4f, Math.min(last + step() * .4f, y));
        int page = pageAt(y, first, step(), count);
        if (page != trackedPage) {
            trackedPage = page;
            if (pager.showPage(page, true)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        int count = pager.pageCount();
        if (count <= 1) return;
        float progress = pager.pageProgress();
        float cx = getWidth() / 2f;
        float first = firstMark(count);
        for (int i = 0; i < count; i++) {
            float selected = 1 - Math.max(0, Math.min(1, Math.abs(progress - i)));
            int alpha = Math.round(110 + (255 - 110) * selected);
            marks.setColor((alpha << 24) | 0xffffff);
            strokes.setColor(marks.getColor());
            float cy = first + step() * i;
            String icon = iconOf(i);
            if (icon.equals("dot")) canvas.drawCircle(cx, cy, (3.2f + 1.3f * selected) * density, marks);
            else drawIcon(canvas, icon, cx, cy, (7 + 2 * selected) * density);
        }
        if (tracking && fingerY >= 0) canvas.drawCircle(cx, fingerY, 9 * density, knob);
    }

    /** Draws a rail mark centred on (cx, cy) within about {@code r} of the centre. */
    private void drawIcon(Canvas canvas, String icon, float cx, float cy, float r) {
        shape.rewind();
        switch (icon) {
            case "music" -> {
                // A beamed pair of notes.
                float head = r * .32f;
                canvas.drawOval(cx - r * .85f, cy + r * .35f, cx - r * .85f + head * 2.1f, cy + r * .35f + head * 1.7f, marks);
                canvas.drawOval(cx + r * .1f, cy + r * .15f, cx + r * .1f + head * 2.1f, cy + r * .15f + head * 1.7f, marks);
                strokes.setStrokeWidth(r * .2f);
                float leftStem = cx - r * .85f + head * 2f, rightStem = cx + r * .1f + head * 2f;
                canvas.drawLine(leftStem, cy + r * .55f, leftStem, cy - r * .7f, strokes);
                canvas.drawLine(rightStem, cy + r * .35f, rightStem, cy - r * .9f, strokes);
                strokes.setStrokeWidth(r * .34f);
                canvas.drawLine(leftStem, cy - r * .7f, rightStem, cy - r * .9f, strokes);
            }
            case "signal" -> {
                // An antenna with two waves on each side.
                strokes.setStrokeWidth(r * .2f);
                canvas.drawCircle(cx, cy - r * .2f, r * .2f, marks);
                canvas.drawLine(cx, cy - r * .1f, cx, cy + r * .95f, strokes);
                for (float radius : new float[]{r * .55f, r * .95f}) {
                    arc.set(cx - radius, cy - r * .2f - radius, cx + radius, cy - r * .2f + radius);
                    canvas.drawArc(arc, 140, 80, false, strokes);
                    canvas.drawArc(arc, -40, 80, false, strokes);
                }
            }
            case "star" -> {
                for (int point = 0; point < 10; point++) {
                    double angle = Math.PI / 5 * point - Math.PI / 2;
                    float radius = point % 2 == 0 ? r : r * .45f;
                    float x = cx + (float) Math.cos(angle) * radius, y = cy + r * .08f + (float) Math.sin(angle) * radius;
                    if (point == 0) shape.moveTo(x, y);
                    else shape.lineTo(x, y);
                }
                shape.close();
                canvas.drawPath(shape, marks);
            }
            case "home" -> {
                shape.moveTo(cx, cy - r * .95f);
                shape.lineTo(cx + r, cy - r * .05f);
                shape.lineTo(cx + r * .7f, cy - r * .05f);
                shape.lineTo(cx + r * .7f, cy + r * .9f);
                shape.lineTo(cx + r * .2f, cy + r * .9f);
                shape.lineTo(cx + r * .2f, cy + r * .35f);
                shape.lineTo(cx - r * .2f, cy + r * .35f);
                shape.lineTo(cx - r * .2f, cy + r * .9f);
                shape.lineTo(cx - r * .7f, cy + r * .9f);
                shape.lineTo(cx - r * .7f, cy - r * .05f);
                shape.lineTo(cx - r, cy - r * .05f);
                shape.close();
                canvas.drawPath(shape, marks);
            }
            default -> {
                // Heart.
                shape.moveTo(cx, cy + r * .9f);
                shape.cubicTo(cx - r * 1.5f, cy - r * .1f, cx - r * .9f, cy - r * 1.25f, cx, cy - r * .45f);
                shape.cubicTo(cx + r * .9f, cy - r * 1.25f, cx + r * 1.5f, cy - r * .1f, cx, cy + r * .9f);
                shape.close();
                canvas.drawPath(shape, marks);
            }
        }
    }
}
