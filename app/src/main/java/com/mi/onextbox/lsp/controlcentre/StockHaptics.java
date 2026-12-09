package com.mi.onextbox.lsp.controlcentre;

import android.content.Context;
import android.provider.Settings;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.View;
import java.lang.reflect.Method;

/**
 * Haptics the way SystemUI's control centre gives them: only while the system's touch haptics are on
 * (CommonSettingsValueProxy.getHapticFeedbackState, the value HapticSettingObserver watches), through the
 * view's own haptic path so the system's strength and linear-motor tuning apply. A tile surface may have its
 * own haptic switch off, so that one is ignored, as the stock check already covers the user's choice.
 */
final class StockHaptics {
    private static Method stockState;
    private static boolean stockTried, loggedOff, loggedSource;

    private StockHaptics() {}

    static boolean perform(View view, int feedback) {
        return perform(view, feedback, 0);
    }

    static boolean perform(View view, int feedback, int flags) {
        if (view == null) return false;
        if (!enabled(view.getContext())) {
            if (!loggedOff) {
                loggedOff = true;
                com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                        "Haptics: system touch haptics are off, so the grid stays quiet as stock does", null);
            }
            return false;
        }
        loggedOff = false;
        return view.performHapticFeedback(feedback, flags | HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
    }

    /** The stock haptic switch: SystemUI's own reader, or the same system setting read here. */
    static boolean enabled(Context context) {
        if (!stockTried) {
            stockTried = true;
            try {
                stockState = context.getClassLoader()
                        .loadClass("com.oplusos.systemui.common.settingsvalue.CommonSettingsValueProxy")
                        .getMethod("getHapticFeedbackState", Context.class);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                stockState = null;
            }
        }
        if (stockState != null) {
            try {
                int state = (int) stockState.invoke(null, context);
                logSource("SystemUI CommonSettingsValueProxy");
                return state == 1;
            } catch (ReflectiveOperationException | RuntimeException failed) {
                stockState = null;
            }
        }
        logSource("Settings.System haptic_feedback_enabled");
        return Settings.System.getInt(context.getContentResolver(), "haptic_feedback_enabled", 1) == 1;
    }

    private static void logSource(String source) {
        if (loggedSource) return;
        loggedSource = true;
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG, "Haptics: following " + source, null);
    }
}
