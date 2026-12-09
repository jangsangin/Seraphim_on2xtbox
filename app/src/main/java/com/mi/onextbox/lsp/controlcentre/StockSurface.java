package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;
import java.lang.reflect.Method;

/**
 * Rounded surfaces drawn the stock way: SystemUI's SmoothCornersGradientDrawable with the corner from
 * OplusQsSmoothRoundUtil (the smooth "squircle" corners and radius table the stock QS backgrounds use when
 * smooth corners are on). Plain GradientDrawable when those classes are missing.
 */
final class StockSurface {
    private static boolean logged;

    private StockSurface() {}

    /** A fill with stock smooth corners of {@code radiusDp} (a stock design radius such as 24 or 32). */
    static GradientDrawable rounded(Context context, float radiusDp, int color) {
        float density = context.getResources().getDisplayMetrics().density;
        try {
            ClassLoader loader = context.getClassLoader();
            Class<?> util = loader.loadClass("com.oplusos.systemui.common.util.OplusQsSmoothRoundUtil");
            Object params = util.getMethod("getRoundParams", Context.class, float.class)
                    .invoke(null, context, radiusDp * density);
            float radius = radiusDp * density, weight = 0;
            if (params != null) {
                radius = (float) params.getClass().getMethod("getRadius").invoke(params);
                weight = (float) params.getClass().getMethod("getWeight").invoke(params);
            }
            GradientDrawable drawable = smooth(loader);
            drawable.setColor(color);
            drawable.getClass().getMethod("setSmoothRound", float.class, float.class).invoke(drawable, radius, weight);
            log("smooth corners radius " + radius + " weight " + weight);
            return drawable;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            log("stock smooth corners unavailable: " + unavailable);
            GradientDrawable drawable = new GradientDrawable();
            drawable.setCornerRadius(radiusDp * density);
            drawable.setColor(color);
            return drawable;
        }
    }

    /** A stock capsule (round ends at half the height), as the stock QS uses for pills. */
    static GradientDrawable capsule(Context context, int color) {
        try {
            GradientDrawable drawable = smooth(context.getClassLoader());
            drawable.setColor(color);
            Method circle = drawable.getClass().getMethod("setRoundCircleType", boolean.class);
            circle.invoke(drawable, true);
            return drawable;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            GradientDrawable drawable = new GradientDrawable();
            drawable.setCornerRadius(100 * context.getResources().getDisplayMetrics().density);
            drawable.setColor(color);
            return drawable;
        }
    }

    private static GradientDrawable smooth(ClassLoader loader) throws ReflectiveOperationException {
        return (GradientDrawable) loader.loadClass("com.oplusos.systemui.common.view.SmoothCornersGradientDrawable")
                .getConstructor().newInstance();
    }

    private static void log(String what) {
        if (logged) return;
        logged = true;
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG, "Stock surface: " + what, null);
    }
}
