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

    private static boolean viewsDone;

    /**
     * Second round: the model alone did not show what greys out a tile, so log the catalog's lists (their
     * adapters and items, with every declared field) and the model's own methods.
     */
    static void dumpCatalog(android.view.View root, Object model) {
        if (viewsDone || root == null) return;
        viewsDone = true;
        CatalogDiag diag = new CatalogDiag();
        if (model != null) {
            for (Method method : model.getClass().getDeclaredMethods()) {
                diag.log(0, "method " + method.getName() + java.util.Arrays.toString(method.getParameterTypes())
                        + " -> " + method.getReturnType().getSimpleName());
            }
        }
        diag.views(root.getRootView(), 0);
    }

    private void views(android.view.View view, int depth) {
        if (lines > 700 || depth > 40) return;
        String type = view.getClass().getName();
        if (type.contains("RecyclerView") && view.isShown()) {
            log(0, "list " + type + " id=" + idName(view) + " children=" + ((android.view.ViewGroup) view).getChildCount());
            try {
                Object adapter = view.getClass().getMethod("getAdapter").invoke(view);
                if (adapter != null) {
                    log(1, "adapter " + adapter.getClass().getName());
                    fields(adapter, 2, 2);
                }
                android.view.ViewGroup group = (android.view.ViewGroup) view;
                for (int i = 0; i < Math.min(4, group.getChildCount()); i++) {
                    android.view.View child = group.getChildAt(i);
                    Object holder = view.getClass().getMethod("getChildViewHolder", android.view.View.class)
                            .invoke(view, child);
                    log(1, "item " + i + " " + child.getClass().getName() + " alpha=" + child.getAlpha()
                            + " enabled=" + child.isEnabled() + " holder=" + (holder == null ? null : holder.getClass().getName()));
                    if (holder != null) fields(holder, 2, 2);
                    leaves(child, 2);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(1, "list failed: " + error);
            }
        }
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) views(group.getChildAt(i), depth + 1);
        }
    }

    private void leaves(android.view.View view, int depth) {
        if (lines > 700 || depth > 8) return;
        if (view.getAlpha() < 1 || !view.isEnabled() || view instanceof android.widget.TextView) {
            String text = view instanceof android.widget.TextView text1 ? " text=" + text1.getText() : "";
            log(depth, view.getClass().getSimpleName() + " id=" + idName(view) + " alpha=" + view.getAlpha()
                    + " enabled=" + view.isEnabled() + " visible=" + view.getVisibility() + text);
        }
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) leaves(group.getChildAt(i), depth + 1);
        }
    }

    private void fields(Object value, int depth, int levels) {
        for (Class<?> type = value.getClass(); type != null && type != Object.class
                && !type.getName().startsWith("android") && !type.getName().startsWith("java"); type = type.getSuperclass()) {
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                try {
                    field.setAccessible(true);
                    Object item = field.get(value);
                    String shown = item == null ? "null" : item instanceof Collection<?> list
                            ? item.getClass().getSimpleName() + " size=" + list.size() : String.valueOf(item);
                    if (shown.length() > 160) shown = shown.substring(0, 160);
                    log(depth, type.getSimpleName() + "." + field.getName() + " : " + field.getType().getSimpleName()
                            + " = " + shown);
                    if (levels > 1 && item instanceof java.util.List<?> list && !list.isEmpty() && list.get(0) != null
                            && !list.get(0).getClass().getName().startsWith("java")) {
                        log(depth + 1, "[0] " + list.get(0).getClass().getName());
                        fields(list.get(0), depth + 2, levels - 1);
                    } else if (levels > 1 && item != null && item.getClass().getName().contains("oplus")) {
                        fields(item, depth + 1, levels - 1);
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                    log(depth, type.getSimpleName() + "." + field.getName() + " failed");
                }
            }
        }
    }

    private static String idName(android.view.View view) {
        try {
            return view.getId() == android.view.View.NO_ID ? "-" : view.getResources().getResourceEntryName(view.getId());
        } catch (RuntimeException unknown) {
            return Integer.toHexString(view.getId());
        }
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
