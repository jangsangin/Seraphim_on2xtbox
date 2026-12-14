package com.mi.onextbox.lsp.controlcentre;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers reflective lookups that run again and again (catalog list binds, per-item spec reads).
 * A miss is remembered too, so a probe such as "is this a RecyclerView" does not build and throw a
 * NoSuchMethodException every time. Only host classes are keys; they live as long as SystemUI.
 */
final class ReflectCache {
    private static final Object MISSING = new Object();

    private record MethodKey(Class<?> owner, String name, List<Class<?>> parameters) {}
    private record FieldKey(Class<?> owner, String name) {}

    private static final ConcurrentHashMap<MethodKey, Object> METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<FieldKey, Field> FIELDS = new ConcurrentHashMap<>();

    private ReflectCache() {}

    /** The public method as Class.getMethod finds it, or null when there is none. */
    static Method method(Class<?> owner, String name, Class<?>... parameters) {
        Object found = METHODS.computeIfAbsent(new MethodKey(owner, name, Arrays.asList(parameters)), key -> {
            try {
                return owner.getMethod(name, parameters);
            } catch (NoSuchMethodException | RuntimeException | LinkageError missing) {
                return MISSING;
            }
        });
        return found instanceof Method method ? method : null;
    }

    /** Calls a public no-argument method, or returns null when the receiver has none. */
    static Object call(Object receiver, String name) throws ReflectiveOperationException {
        Method method = method(receiver.getClass(), name);
        return method == null ? null : method.invoke(receiver);
    }

    /** The declared field, made accessible; found once per class and name. */
    static Field declaredField(Class<?> owner, String name) throws NoSuchFieldException {
        FieldKey key = new FieldKey(owner, name);
        Field cached = FIELDS.get(key);
        if (cached != null) return cached;
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        FIELDS.putIfAbsent(key, field);
        return field;
    }
}
