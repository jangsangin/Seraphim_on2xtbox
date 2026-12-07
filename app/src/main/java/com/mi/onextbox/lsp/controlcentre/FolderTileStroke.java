package com.mi.onextbox.lsp.controlcentre;

import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.LayerDrawable;
import android.util.Log;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

final class FolderTileStroke {
    private final Field template;
    private final Method setTemplate;
    private final WeakHashMap<Drawable, Object> suppressed = new WeakHashMap<>();

    private FolderTileStroke(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> drawable = loader.loadClass("com.oplus.systemui.qs.base.res.drawable.MixColorTileDrawable");
        template = drawable.getDeclaredField("strokeParamsTemplate");
        template.setAccessible(true);
        setTemplate = drawable.getDeclaredMethod("setStrokeParamsTemplate", template.getType());
        setTemplate.setAccessible(true);
    }

    static FolderTileStroke resolve(ClassLoader loader) {
        try {
            return new FolderTileStroke(loader);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    void apply(Drawable drawable, boolean enabled) {
        if (drawable == null || enabled && suppressed.isEmpty()) return;
        try {
            applyToLayers(drawable, enabled);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.d(ControlCentreModule.TAG, "Unable to update folder tile stroke", error);
        }
    }

    private void applyToLayers(Drawable drawable, boolean enabled) throws ReflectiveOperationException {
        if (template.getDeclaringClass().isInstance(drawable)) {
            Object stock = template.get(drawable);
            if (enabled) {
                Object saved = suppressed.remove(drawable);
                if (stock == null && saved != null) setTemplate.invoke(drawable, saved);
            } else if (stock != null) {
                suppressed.put(drawable, stock);
                setTemplate.invoke(drawable, new Object[]{null});
            }
        } else if (drawable instanceof DrawableWrapper wrapper) {
            Drawable child = wrapper.getDrawable();
            if (child != null) applyToLayers(child, enabled);
        } else if (drawable instanceof LayerDrawable layers) {
            for (int i = 0; i < layers.getNumberOfLayers(); i++) {
                Drawable child = layers.getDrawable(i);
                if (child != null) applyToLayers(child, enabled);
            }
        }
    }
}
