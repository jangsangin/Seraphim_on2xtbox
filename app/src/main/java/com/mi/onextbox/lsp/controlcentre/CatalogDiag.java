package com.mi.onextbox.lsp.controlcentre;

import android.util.Log;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * One-time dump of the stock tile catalog's model, logged to the LSPosed module log. The stock catalog greys
 * out tiles the main panel already has; to offer every tile for a rail panel, the flag behind that has to be
 * found on the device first.
 */
final class CatalogDiag {
    private static boolean done;
    private final Set<Class<?>> seen = new HashSet<>();
    private int lines;

    static void dumpOnce(Object model) {
        if (done || model == null) return;
        done = true;
        new CatalogDiag().dump("model", model, 0);
    }

    private void dump(String name, Object value, int depth) {
        if (lines > 400) return;
        if (value == null) {
            log(depth, name + " = null");
            return;
        }
        Class<?> type = value.getClass();
        if (value instanceof Collection<?> list) {
            log(depth, name + " = " + type.getSimpleName() + " size=" + list.size());
            int shown = 0;
            for (Object item : list) {
                if (shown++ >= 2) break;
                dump(name + "[" + (shown - 1) + "]", item, depth + 1);
            }
            return;
        }
        if (value instanceof Map<?, ?> map) {
            log(depth, name + " = Map size=" + map.size());
            return;
        }
        if (type.isPrimitive() || value instanceof Number || value instanceof Boolean || value instanceof CharSequence
                || type.isEnum()) {
            log(depth, name + " = " + value);
            return;
        }
        log(depth, name + " = " + type.getName());
        if (depth >= 4 || !seen.add(type) || type.getName().startsWith("android.")
                || type.getName().startsWith("java.") || type.getName().startsWith("kotlinx.coroutines.internal")) {
            return;
        }
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() != 0 || Modifier.isStatic(method.getModifiers())) continue;
            String getter = method.getName();
            if (!(getter.startsWith("get") || getter.startsWith("is")) || getter.equals("getClass")) continue;
            if (method.getDeclaringClass() == Object.class) continue;
            try {
                method.setAccessible(true);
                dump(name + "." + getter + "()", method.invoke(value), depth + 1);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(depth + 1, name + "." + getter + "() failed: " + error.getClass().getSimpleName());
            }
        }
    }

    private void log(int depth, String text) {
        lines++;
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                "Catalog: " + "  ".repeat(depth) + text, null);
    }
}
