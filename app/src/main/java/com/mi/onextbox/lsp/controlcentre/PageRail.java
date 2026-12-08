package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.ArrayList;
import java.util.List;

/**
 * Vertical panel rail at the right edge of the Control Centre (the ONextBox "page rail" switch).
 *
 * <p>The marks, top to bottom: the main panel (grid page 1, fixed), the media panel (fixed; a stock large
 * player), then the extra panels (grid pages 2..), and a "+" that adds an empty panel while fewer than
 * {@link #MAX_EXTRA_PANELS} exist. While the finger is on the rail the panels shrink into a vertical stack
 * that follows it ({@link TileGrid.Pager#beginStack}); lifting the finger grows the chosen panel back. A long
 * press on the last extra panel removes it when it holds no tiles.
 * Each panel's mark can be chosen in ONextBox, like favourites. The rail only drives {@link TileGrid.Pager}
 * and the stock media tile; it never touches the stock tiles, folders or their glass surfaces.
 */
final class PageRail extends View {
    static final int MAX_EXTRA_PANELS = 4;

    /** What the rail asks of the panel session. */
    interface Host {
        /** True while fewer than {@link #MAX_EXTRA_PANELS} extra panels exist. */
        boolean canAddPanel();
        /** Adds an empty independent panel after the last one; returns its panel index, or -1. */
        int addPanel();
        /** Removes the extra panel at {@code panel} if it is the last one; returns true when removed. */
        boolean removePanel(int panel);
        /** The finger went down on the rail (true) or lifted (false). */
        default void onScrub(boolean active) { }
    }

    enum Kind { MAIN, MEDIA, PANEL, ADD }

    /** One mark on the rail: {@code panel} is its index in the pager's panels (-1 for "+"), {@code page} the grid page of MAIN and PANEL marks, else -1. */
    record Item(Kind kind, int panel, int page) {}

    private final TileGrid.Pager pager;
    private final Host host;
    private final Paint marks = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokes = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path();
    private final RectF arc = new RectF();
    private final float density;
    private final int slop;
    private final Runnable longPress = this::onLongPress;
    private List<String> icons = PanelSettings.parseRailIcons("");
    private List<Item> items = List.of();
    private boolean tracking, movedAway;
    private long trackedDownTime = -1;
    private float downY, fingerY = -1;
    private int trackedItem = -1, scrubbedPanel = -1;

    PageRail(Context context, TileGrid.Pager pager, Host host) {
        super(context);
        this.pager = pager;
        this.host = host;
        density = context.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setWillNotDraw(false);
        knob.setColor(0x99ffffff);
        strokes.setStyle(Paint.Style.STROKE);
        strokes.setStrokeCap(Paint.Cap.ROUND);
    }

    /** Width of the rail's touch area. */
    // Wide enough for the active mark to step well left of the finger while scrubbing (stock reference); the marks
    // still rest at the same place (16dp from the right edge), and touches left of them pass through to the tiles.
    static int widthDp() { return 112; }

    /** Where the marks rest, from the rail's left edge; the session centres this in the gutter. */
    static int restMarkDp() { return 96; }

    /**
     * While the finger is on the rail the marks step left to {@code SCRUB_MARK_DP}; the marks near the finger
     * bulge further left and grow, like a wave that follows the finger, over a soft glow of the same shape.
     */
    private static final float SCRUB_MARK_DP = 40, DOT_DP = 60, WAVE_DP = 35, GLOW_DP = 30, GLOW_BULGE_DP = 22;
    /**
     * While the finger is on the rail, every mark steps this far left and grows, out from under the finger (in
     * the stock reference they sit about 40dp from the screen's edge); the active one goes further (WAVE_DP) and
     * grows more, reaching over the shrunk panel's edge.
     */
    private static final float TOUCH_SHIFT_DP = 24, TOUCH_GROWTH_DP = 5.5f;
    private static final float ACTIVE_GROWTH_DP = 4.5f;
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path glowShape = new Path();
    private float waveY = -1;
    private float scrub;
    private android.animation.ValueAnimator scrubAnimator;
    private float[] emphasis = new float[0];
    private long lastFrame;

    private void animateScrub(float target) {
        if (scrubAnimator != null) scrubAnimator.cancel();
        scrubAnimator = android.animation.ValueAnimator.ofFloat(scrub, target);
        scrubAnimator.setDuration(target > scrub ? 240 : 380);
        scrubAnimator.setInterpolator(target > scrub
                ? new android.view.animation.PathInterpolator(.2f, 0, 0, 1)
                : new android.view.animation.OvershootInterpolator(.9f));
        scrubAnimator.addUpdateListener(frame -> {
            scrub = Math.max(0, (float) frame.getAnimatedValue());
            invalidate();
        });
        scrubAnimator.start();
    }

    /** The marks for the pager's panels, then "+" when another panel can be added. */
    static List<Item> items(TileGrid.Pager pager, boolean canAdd) {
        List<Item> result = new ArrayList<>();
        for (int panel = 0; panel < pager.panelCount(); panel++) {
            // The main panel is one mark: its further pages are reached by swiping sideways in it.
            if (pager.panelKind(panel) == Kind.MAIN && pager.pageOfPanel(panel) > 0) continue;
            result.add(new Item(pager.panelKind(panel), panel, pager.pageOfPanel(panel)));
        }
        if (canAdd) result.add(new Item(Kind.ADD, -1, -1));
        return List.copyOf(result);
    }

    /** The mark nearest to {@code y}, for {@code count} marks spaced {@code step} apart from {@code first}. */
    static int itemAt(float y, float first, float step, int count) {
        if (count <= 1 || step <= 0) return 0;
        int index = Math.round((y - first) / step);
        return Math.max(0, Math.min(count - 1, index));
    }

    void setIcons(List<String> icons) {
        if (this.icons.equals(icons)) return;
        this.icons = icons;
        invalidate();
    }

    /** The main panel uses the first chosen mark, extra panel n the (n+1)th; media and "+" are fixed. */
    private String iconOf(Item item) {
        return switch (item.kind()) {
            case MEDIA -> "music";
            case ADD -> "add";
            // Further pages of the main panel are part of it: small dots under its mark.
            case MAIN -> item.page() > 0 ? "dot" : icons.isEmpty() ? "heart" : icons.get(0);
            case PANEL -> {
                int order = 0;
                for (Item other : items) {
                    if (other.kind() == Kind.PANEL) order++;
                    if (other == item) break;
                }
                yield order < icons.size() ? icons.get(order) : "dot";
            }
        };
    }

    /** Progress over the main panel's further pages counts as the main panel (its single mark). */
    private float shownProgress(float progress) {
        int panel = Math.round(progress);
        if (Math.abs(progress - panel) < .01f && panel > 0 && pager.panelKind(panel) == Kind.MAIN
                && pager.pageOfPanel(panel) > 0) return 0;
        return progress;
    }

    /** True while this rail owns the gesture that started with {@code event}'s down time. */
    boolean ownsGesture(MotionEvent event) {
        return trackedDownTime >= 0 && trackedDownTime == event.getDownTime();
    }

    void onPageScroll() {
        invalidate();
    }

    private List<Item> refreshItems() {
        items = items(pager, host.canAddPanel());
        return items;
    }

    private float step() { return 34 * density; }

    private float firstMark(int count) {
        return getHeight() / 2f - step() * (count - 1) / 2f;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                if (getAlpha() <= 0 || getVisibility() != VISIBLE) return false;
                List<Item> current = refreshItems();
                float first = firstMark(current.size());
                // Only a touch near the marks belongs to the rail; the rest of the strip stays stock, and the
                // part of the strip over the grid's right edge stays with the tiles.
                if (event.getX() < (restMarkDp() - 13) * density) return false;
                if (event.getY() < first - step() * .7f
                        || event.getY() > first + step() * (current.size() - .3f)) return false;
                tracking = true;
                movedAway = false;
                trackedDownTime = event.getDownTime();
                downY = event.getY();
                trackedItem = -1;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                scrubbedPanel = pager.currentPanel();
                pager.beginStack();
                animateScrub(1);
                host.onScrub(true);
                follow(event.getY(), current);
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                return true;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false;
                if (Math.abs(event.getY() - downY) > slop && !movedAway) {
                    // Scrolling never arms or acts on a mark: only a still long press does.
                    movedAway = true;
                    removeCallbacks(longPress);
                    pendingDelete = -1;
                    pendingAdd = false;
                }
                follow(event.getY(), items);
                return true;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                boolean wasTracking = tracking;
                removeCallbacks(longPress);
                if (wasTracking) {
                    pager.endStack(scrubbedPanel);
                    animateScrub(0);
                    host.onScrub(false);
                }
                if (pendingDelete >= 0) {
                    int panel = pendingDelete;
                    pendingDelete = -1;
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        boolean removed = host.removePanel(panel);
                        performHapticFeedback(removed ? HapticFeedbackConstants.CONFIRM
                                : HapticFeedbackConstants.REJECT);
                    }
                } else if (pendingAdd) {
                    pendingAdd = false;
                    // "+" adds only after a long press; passing over it while scrolling does nothing.
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) release(new Item(Kind.ADD, -1, -1));
                }
                tracking = false;
                fingerY = -1;
                trackedItem = -1;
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

    private void follow(float y, List<Item> current) {
        int count = current.size();
        float first = firstMark(count);
        float last = first + step() * (count - 1);
        fingerY = Math.max(first - step() * .4f, Math.min(last + step() * .4f, y));
        int index = itemAt(y, first, step(), count);
        if (index != trackedItem) {
            trackedItem = index;
            pendingDelete = -1;
            pendingAdd = false;
            Item item = current.get(index);
            // The stack follows the finger; "+" acts when the finger lifts on it.
            if (item.panel() >= 0) {
                scrubbedPanel = item.panel();
                pager.scrubToPanel(item.panel());
            }
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        invalidate();
    }

    private void release(Item item) {
        if (item.kind() == Kind.ADD) {
            performHapticFeedback(host.addPanel() >= 0
                    ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.REJECT);
        }
    }

    /** Extra panel marked for removal by a long press: lifting the finger on it removes it. */
    private int pendingDelete = -1;

    /** "+" held long enough: lifting the finger on it adds a panel. */
    private boolean pendingAdd;

    /** How far the finger's emphasis has moved onto "+" (0 to 1). */
    private float addFocus;

    private void onLongPress() {
        if (!tracking || movedAway || trackedItem < 0 || trackedItem >= items.size()) return;
        Item item = items.get(trackedItem);
        if (item.kind() == Kind.PANEL) pendingDelete = item.panel();
        else if (item.kind() == Kind.ADD && host.canAddPanel()) pendingAdd = true;
        else return;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        invalidate();
    }


    /** How strongly the wave lifts a mark {@code distance} pixels from its centre: 1 at the centre. */
    private float wave(float distance) {
        float spread = step() * 1.05f;
        return (float) Math.exp(-(distance * distance) / (2 * spread * spread));
    }

    @Override protected void onDraw(Canvas canvas) {
        List<Item> current = tracking ? items : refreshItems();
        int count = current.size();
        if (count == 0) return;
        float progress = pager.panelProgress();
        float markX = restMarkDp() * density;
        float first = firstMark(count);
        if (emphasis.length != count) emphasis = new float[count];
        long now = android.os.SystemClock.uptimeMillis();
        long delta = lastFrame == 0 ? 0 : Math.min(48, now - lastFrame);
        float follow = lastFrame == 0 ? 1 : 1 - (float) Math.exp(-delta / 70f);
        float waveFollow = lastFrame == 0 ? 1 : 1 - (float) Math.exp(-delta / 45f);
        lastFrame = now;
        boolean settling = false;

        // The wave follows the finger, or rests on the chosen mark while it fades out.
        int selectedIndex = 0;
        for (int i = 0; i < count; i++) {
            if (current.get(i).panel() >= 0 && Math.abs(shownProgress(progress) - current.get(i).panel()) < .5f) selectedIndex = i;
        }
        float waveTarget = tracking && fingerY >= 0 ? fingerY : first + step() * selectedIndex;
        if (waveY < 0) waveY = waveTarget;
        waveY += (waveTarget - waveY) * waveFollow;
        if (Math.abs(waveTarget - waveY) > .5f) settling = true;
        float strength = Math.min(1, Math.max(0, scrub));
        // With the finger on "+", only "+" grows: the shown panel's mark gives its emphasis up meanwhile.
        boolean onAdd = tracking && trackedItem >= 0 && trackedItem < count && current.get(trackedItem).kind() == Kind.ADD;
        addFocus += ((onAdd ? 1 : 0) - addFocus) * follow;
        if (Math.abs((onAdd ? 1 : 0) - addFocus) > .01f) settling = true;

        for (int i = 0; i < count; i++) {
            Item item = current.get(i);
            float target = item.panel() < 0 ? 0
                    : 1 - Math.max(0, Math.min(1, Math.abs(shownProgress(progress) - item.panel())));
            emphasis[i] += (target - emphasis[i]) * follow;
            if (Math.abs(target - emphasis[i]) > .01f) settling = true;
            float selected = item.kind() == Kind.ADD ? addFocus : emphasis[i] * (1 - addFocus);
            float cy = first + step() * i;
            float lift = wave(cy - waveY) * strength;
            int alpha = Math.round(115 + (255 - 115) * selected);
            marks.setColor((alpha << 24) | 0xffffff);
            strokes.setColor(marks.getColor());
            // The marks stay in place; only the active panel's mark moves left and grows while scrolling.
            float active = selected * strength;
            float x = markX - TOUCH_SHIFT_DP * density * strength - WAVE_DP * density * active;
            float size = (6.5f + 1.5f * selected + TOUCH_GROWTH_DP * strength + ACTIVE_GROWTH_DP * active) * density;
            String icon = iconOf(item);
            boolean armed = item.panel() >= 0 && item.panel() == pendingDelete
                    || item.kind() == Kind.ADD && pendingAdd;
            if (armed) {
                // An armed mark (red delete, blue add) has the same size and place whichever it is: that of the
                // fully active mark.
                x = markX - (TOUCH_SHIFT_DP + WAVE_DP) * density * strength;
                size = (6.5f + 1.5f + (TOUCH_GROWTH_DP + ACTIVE_GROWTH_DP) * strength) * density;
            }
            if (item.panel() >= 0 && item.panel() == pendingDelete) {
                // Marked for removal: a red disc with a cross; lifting the finger here removes the panel.
                marks.setColor(0xffff453a);
                canvas.drawCircle(x, cy, size * 1.05f, marks);
                strokes.setColor(Color.WHITE);
                strokes.setStrokeWidth(size * .22f);
                float arm = size * .42f;
                canvas.drawLine(x - arm, cy - arm, x + arm, cy + arm, strokes);
                canvas.drawLine(x - arm, cy + arm, x + arm, cy - arm, strokes);
            } else if (item.kind() == Kind.ADD && pendingAdd) {
                // Armed: a filled disc with "+"; lifting the finger here adds a panel.
                marks.setColor(0xff0a84ff);
                canvas.drawCircle(x, cy, size * 1.05f, marks);
                strokes.setColor(Color.WHITE);
                strokes.setStrokeWidth(size * .22f);
                float arm = size * .45f;
                canvas.drawLine(x - arm, cy, x + arm, cy, strokes);
                canvas.drawLine(x, cy - arm, x, cy + arm, strokes);
            } else if (icon.equals("dot")) canvas.drawCircle(x, cy, size * .5f, marks);
            else drawIcon(canvas, icon, x, cy, size);
        }
        if (settling || tracking || scrubAnimator != null && scrubAnimator.isRunning()) postInvalidateOnAnimation();
        else lastFrame = 0;
    }

    private final android.graphics.Matrix noteMatrix = new android.graphics.Matrix();
    private final Path notePath = new Path();
    private float noteR = -1, noteX, noteY;

    /**
     * The double note of the stock "nothing playing" cover, drawn in a 24-unit box like the stock vector:
     * heads tilted by about 20 degrees, stems on their right side and a beam that climbs to the right.
     */
    private void drawStockNote(Canvas canvas, float cx, float cy, float r) {
        if (r != noteR || cx != noteX || cy != noteY) {
            noteR = r;
            noteX = cx;
            noteY = cy;
            notePath.rewind();
            Path head = new Path();
            RectF oval = new RectF();
            float[][] heads = {{6.9f, 18.6f}, {16.9f, 16.2f}};
            for (float[] at : heads) {
                oval.set(at[0] - 3.5f, at[1] - 2.6f, at[0] + 3.5f, at[1] + 2.6f);
                head.rewind();
                head.addOval(oval, Path.Direction.CW);
                noteMatrix.setRotate(-20, at[0], at[1]);
                head.transform(noteMatrix);
                notePath.addPath(head);
            }
            // Stems on the right edge of each head.
            notePath.addRect(9.3f, 6.6f, 10.9f, 18.2f, Path.Direction.CW);
            notePath.addRect(19.3f, 4.2f, 20.9f, 15.8f, Path.Direction.CW);
            // The beam, a little thicker than the stems and sloping up to the right.
            notePath.moveTo(9.3f, 5.6f);
            notePath.lineTo(20.9f, 2.4f);
            notePath.lineTo(20.9f, 5.6f);
            notePath.lineTo(9.3f, 8.8f);
            notePath.close();
            float scale = r * 2 / 24f;
            noteMatrix.setTranslate(-13.9f, -11.6f);
            noteMatrix.postScale(scale, scale);
            noteMatrix.postTranslate(cx, cy);
            notePath.transform(noteMatrix);
            notePath.setFillType(Path.FillType.WINDING);
        }
        canvas.drawPath(notePath, marks);
    }

    /** Draws a rail mark centred on (cx, cy) within about {@code r} of the centre. */
    private void drawIcon(Canvas canvas, String icon, float cx, float cy, float r) {
        shape.rewind();
        switch (icon) {
            case "music" -> {
                // The stock media cover's own double note (ic_oplus_media_panel_cover_default's glyph):
                // tilted oval heads, thin stems and a thick beam rising to the right.
                drawStockNote(canvas, cx, cy, r);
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
            case "add" -> {
                // "+" inside a thin ring.
                strokes.setStrokeWidth(r * .16f);
                canvas.drawCircle(cx, cy, r * .95f, strokes);
                strokes.setStrokeWidth(r * .2f);
                canvas.drawLine(cx - r * .45f, cy, cx + r * .45f, cy, strokes);
                canvas.drawLine(cx, cy - r * .45f, cx, cy + r * .45f, strokes);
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
