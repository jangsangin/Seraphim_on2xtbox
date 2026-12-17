package com.mi.onextbox.lsp.controlcentre;

import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Gives the circle behind a wide or large tile's icon the tiles' corner. The stock icon view keeps that plate as a
 * view background or as a drawable of its own, so both are looked at; the glyph itself is never touched.
 */
final class TileIconCorners {
    private static final Map<Class<?>, List<Field>> DRAWABLE_FIELDS = new HashMap<>();
    private static final Set<String> LOGGED = new HashSet<>();

    private record Stock(int shape, float radius) {}
    private record Clip(ViewOutlineProvider stock, ViewOutlineProvider custom, float fraction) {}

    private final Map<GradientDrawable, Stock> gradients = new WeakHashMap<>();
    private final Map<View, Clip> clips = new WeakHashMap<>();
    private final Set<Drawable> paths = java.util.Collections.newSetFromMap(new WeakHashMap<>());

    void apply(View icon, View glyph, NativeTile.NativeOutline outline, float fraction)
            throws ReflectiveOperationException {
        // Unset and 100% are the stock circle.
        boolean stock = fraction < 0 || fraction >= 1;
        if (stock && gradients.isEmpty() && clips.isEmpty() && paths.isEmpty()) return;
        if (icon.getWidth() <= 0 || icon.getHeight() <= 0) return;
        int[] changed = {0};
        visit(icon, glyph, outline, stock ? -1 : fraction, changed, 0);
        if (!stock && LOGGED.size() < 12) log(icon, glyph, changed[0]);
    }

    private void visit(View view, View glyph, NativeTile.NativeOutline outline, float fraction, int[] changed, int depth)
            throws ReflectiveOperationException {
        Drawable image = glyph instanceof android.widget.ImageView picture ? picture.getDrawable() : null;
        shape(view, view.getBackground(), outline, fraction, changed);
        for (Field field : drawableFields(view.getClass())) {
            if (field.get(view) instanceof Drawable drawable && drawable != image && drawable != view.getBackground()) {
                shape(view, drawable, outline, fraction, changed);
            }
        }
        clip(view, fraction, changed);
        if (view instanceof ViewGroup group && depth < 3) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child.getWidth() > 0) visit(child, glyph, outline, fraction, changed, depth + 1);
            }
        }
    }

    private void shape(View view, Drawable drawable, NativeTile.NativeOutline outline, float fraction, int[] changed)
            throws ReflectiveOperationException {
        if (drawable == null) return;
        int width = drawable.getBounds().width(), height = drawable.getBounds().height();
        if (width <= 0 || height <= 0) {
            width = view.getWidth();
            height = view.getHeight();
        }
        float half = Math.min(width, height) / 2f;
        if (outline.handles(drawable)) {
            if (fraction >= 0) {
                outline.shapePlate(drawable, half * fraction, half);
                paths.add(drawable);
                changed[0]++;
            } else if (paths.remove(drawable)) {
                outline.shapePlate(drawable, -1, half);
            }
        } else if (drawable instanceof GradientDrawable gradient) {
            if (fraction >= 0) {
                boolean known = gradients.containsKey(gradient);
                boolean round = gradient.getShape() == GradientDrawable.OVAL
                        || gradient.getShape() == GradientDrawable.RECTANGLE && gradient.getCornerRadius() > 0;
                if (!known && !round) return;
                if (!known) {
                    gradients.put(gradient, new Stock(gradient.getShape(), gradient.getCornerRadius()));
                }
                if (gradient.getShape() != GradientDrawable.RECTANGLE) gradient.setShape(GradientDrawable.RECTANGLE);
                if (Math.abs(gradient.getCornerRadius() - half * fraction) > .1f) {
                    gradient.setCornerRadius(half * fraction);
                }
                changed[0]++;
            } else {
                Stock saved = gradients.remove(gradient);
                if (saved == null) return;
                gradient.setShape(saved.shape());
                gradient.setCornerRadius(saved.radius());
            }
        } else if (drawable instanceof LayerDrawable layers) {
            for (int i = 0; i < layers.getNumberOfLayers(); i++) {
                shape(view, layers.getDrawable(i), outline, fraction, changed);
            }
        } else if (drawable instanceof DrawableWrapper wrapper) {
            shape(view, wrapper.getDrawable(), outline, fraction, changed);
        }
    }

    private void clip(View view, float fraction, int[] changed) {
        Clip previous = clips.get(view);
        boolean owned = previous != null && view.getOutlineProvider() == previous.custom();
        if (fraction < 0) {
            clips.remove(view);
            if (owned) view.setOutlineProvider(previous.stock());
            return;
        }
        if (!view.getClipToOutline()) return;
        changed[0]++;
        if (owned && previous.fraction() == fraction) return;
        ViewOutlineProvider stock = owned ? previous.stock() : view.getOutlineProvider();
        ViewOutlineProvider custom = new ViewOutlineProvider() {
            @Override public void getOutline(View target, Outline outline) {
                int width = target.getWidth(), height = target.getHeight();
                outline.setRoundRect(0, 0, width, height, Math.min(width, height) * .5f * fraction);
            }
        };
        view.setOutlineProvider(custom);
        clips.put(view, new Clip(stock, custom, fraction));
    }

    /** Drawables that the stock (not the framework's) icon classes draw by themselves. */
    private static List<Field> drawableFields(Class<?> type) {
        return DRAWABLE_FIELDS.computeIfAbsent(type, key -> {
            List<Field> fields = new ArrayList<>();
            for (Class<?> current = key; current != null && !current.getName().startsWith("android.");
                 current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || !Drawable.class.isAssignableFrom(field.getType())) {
                        continue;
                    }
                    try {
                        field.setAccessible(true);
                        fields.add(field);
                    } catch (RuntimeException unavailable) {
                        // The other plates are still shaped.
                    }
                }
            }
            return fields;
        });
    }

    /** LSPosed log, once per icon structure: what the stock icon is made of and how many plates were shaped. */
    private static void log(View icon, View glyph, int changed) {
        StringBuilder text = new StringBuilder("Tile icon plate: ").append(changed).append(" shaped;");
        describe(icon, glyph, text, 0);
        String message = text.toString();
        if (LOGGED.add(message)) com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG, message, null);
    }

    private static void describe(View view, View glyph, StringBuilder text, int depth) {
        text.append(' ').append(view.getClass().getSimpleName()).append(view == glyph ? "(glyph)" : "").append(" bg=")
                .append(view.getBackground() == null ? "-" : view.getBackground().getClass().getSimpleName());
        if (view.getClipToOutline()) text.append(" clipped");
        for (Field field : drawableFields(view.getClass())) {
            try {
                Object value = field.get(view);
                text.append(' ').append(field.getName()).append('=')
                        .append(value == null ? "-" : value.getClass().getSimpleName());
            } catch (IllegalAccessException unavailable) {
                // Only a log line.
            }
        }
        if (view instanceof ViewGroup group && depth < 3) {
            text.append(" {");
            for (int i = 0; i < group.getChildCount(); i++) describe(group.getChildAt(i), glyph, text, depth + 1);
            text.append(" }");
        }
    }
}
