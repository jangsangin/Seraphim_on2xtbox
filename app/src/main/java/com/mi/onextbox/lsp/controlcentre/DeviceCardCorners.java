package com.mi.onextbox.lsp.controlcentre;

import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * The corner setting on the stock My Devices card. Its background is the device plug-in's own PluginDrawable, not a
 * QS tile material, and the card and its inner layout also clip themselves to a capsule, so all three get the radius.
 */
final class DeviceCardCorners {
    private static final String PREFIX = "com.oplus.deviceplugin.sdk.ui.view.separatecardview.";
    private static final float SMOOTH_WEIGHT = 3f;
    /** Stock card view name to the id name of its inner layout, which holds the background. */
    private static final Map<String, String> INNER_IDS = Map.of(
            "SquareDeviceCardView", "square_device_constraintlayout",
            "RectangleDeviceCardView", "rectangleCoLayout",
            "SquareEntranceCardView", "square_entrance_constraintLayout",
            "RectangleEntranceCardView", "rectangle_entrance_constraintLayout",
            "NoDeviceEntranceCardView", "no_device_constraintLayout");
    private static final Map<String, Method> METHODS = new HashMap<>();

    /** The stock methods that set the background up or paint it again, always as a capsule. */
    private static final Set<String> STOCK_UPDATES = Set.of(
            "g", "h", "onAttachedToWindow", "setBlurDrawable", "setCornerRadiusToDrawable");
    /** The container of each card in our grid, for the stock updates that arrive between two frames. */
    private static final Map<View, DeviceCardCorners> OWNERS = new WeakHashMap<>();
    private static boolean working;

    private record Clip(ViewOutlineProvider stock, ViewOutlineProvider custom, Drawable drawable, float radius,
                        int width, int height) {}

    private static final class Card {
        private View inner;
        private Drawable painted;
        private float radius;
        private int width, height;
        private Clip outerClip, innerClip;
        private boolean applied;
        private String status = "new";
    }

    /** While the plug-in switches between its 2x1 and 4x1 card both are in the tree, so every card is kept. */
    private final Map<View, Card> cards = new LinkedHashMap<>();
    private View root;
    private float fraction = -1;
    private String lastTrace;
    private int traces;

    static void install(ControlCentreModule module, ClassLoader loader, List<HookHandle> hooks) {
        int hooked = 0;
        List<String> names = new ArrayList<>(INNER_IDS.keySet());
        names.add("d"); // the cards' common base class
        for (String name : names) {
            Class<?> type;
            try {
                type = loader.loadClass(PREFIX + name);
            } catch (ClassNotFoundException | LinkageError missing) {
                continue;
            }
            for (Method method : type.getDeclaredMethods()) {
                if (!STOCK_UPDATES.contains(method.getName())
                        || (method.getModifiers() & (Modifier.ABSTRACT | Modifier.STATIC)) != 0) continue;
                try {
                    hooks.add(module.hook(method).intercept(chain -> {
                        Object result = chain.proceed();
                        if (chain.getThisObject() instanceof View card) stockUpdated(card);
                        return result;
                    }));
                    hooked++;
                } catch (RuntimeException | LinkageError unavailable) {
                    com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                            "My Devices corner: cannot follow " + name + "." + method.getName(), unavailable);
                }
            }
        }
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                "My Devices corner: following " + hooked + " stock card updates", null);
    }

    /**
     * The stock card has just painted its capsule again. The path still reports our radius then, so a check before
     * the next draw cannot see it; put the corner back right here.
     */
    private static void stockUpdated(View view) {
        if (working || innerId(view) == null || Looper.myLooper() != Looper.getMainLooper()) return;
        for (Object current = view; current instanceof View parent; current = parent.getParent()) {
            DeviceCardCorners owner = OWNERS.get(parent);
            if (owner == null) continue;
            Card card = owner.cards.computeIfAbsent(view, ignored -> new Card());
            card.painted = null;
            owner.apply(view, card);
            return;
        }
    }

    /** Called before every draw: the plug-in builds new cards and backgrounds when its state, size or theme changes. */
    void update(View root, float fraction) {
        diagnose(root, fraction);
        // Unset and 100% are the stock capsule.
        if (root == null || fraction < 0 || fraction >= 1) {
            restore();
            return;
        }
        if (this.root != root) {
            restore();
            this.root = root;
            OWNERS.put(root, this);
        }
        this.fraction = fraction;
        List<View> found = new ArrayList<>(2);
        find(root, found);
        cards.entrySet().removeIf(entry -> {
            if (found.contains(entry.getKey())) return false;
            unclip(entry.getKey(), entry.getValue());
            return true;
        });
        for (View view : found) apply(view, cards.computeIfAbsent(view, ignored -> new Card()));
        traceCards();
    }

    private int diagTick;
    private final Set<String> diagnosed = new java.util.HashSet<>();

    /** Diagnostic: what shape each shown card really has (also with the corner setting off), once per change. */
    private void diagnose(View root, float fraction) {
        if (root == null || diagnosed.size() >= 40 || (diagTick++ % 10) != 0) return;
        List<View> found = new ArrayList<>(3);
        find(root, found);
        for (View card : found) {
            if (card.getWidth() <= 0) continue;
            try {
                View inner = innerOf(card);
                Drawable background = inner == null ? null : inner.getBackground();
                Drawable blur = (Drawable) call(card, "getBlurDrawable");
                String path = "none";
                if (blur != null && call(blur, "getPathProvider") instanceof Object provider) {
                    path = provider.getClass().getSimpleName() + " r=" + call(provider, "getCornerRadius", blur)
                            + " w=" + call(provider, "getCornerWeight", blur);
                }
                ViewOutlineProvider outer = card.getOutlineProvider(), in = inner == null ? null : inner.getOutlineProvider();
                String text = "My Devices shape: " + card.getClass().getSimpleName() + " " + card.getWidth() + "x"
                        + card.getHeight() + " fraction=" + fraction + " bg="
                        + (background == null ? null : background.getClass().getSimpleName())
                        + " blur=" + (blur == null ? null : blur.getClass().getSimpleName())
                        + (blur != null && blur == background ? "(is bg)" : "") + " path=" + path
                        + " cardOutline=" + (outer == null ? null : outer.getClass().getName())
                        + " cardClip=" + card.getClipToOutline() + " innerOutline="
                        + (in == null ? null : in.getClass().getName())
                        + " innerClip=" + (inner != null && inner.getClipToOutline());
                if (diagnosed.add(text)) {
                    com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG, text, null);
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                String text = "My Devices shape: " + card.getClass().getSimpleName() + " unavailable: " + unavailable;
                if (diagnosed.add(text)) {
                    com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG, text, null);
                }
            }
        }
    }

    private void apply(View view, Card card) {
        boolean nested = working;
        working = true;
        try {
            // Looked up until it is there: a card can be in the tree before its content is.
            if (card.inner == null) card.inner = innerOf(view);
            View inner = card.inner;
            if (inner == null || inner.getWidth() <= 0 || inner.getHeight() <= 0) {
                card.status = inner == null ? "no content yet" : "not laid out yet";
                return;
            }
            Drawable background = inner.getBackground();
            if (background == null) {
                card.status = "no background yet";
                return;
            }
            float radius = Math.min(inner.getWidth(), inner.getHeight()) * .5f * fraction;
            Drawable blur = (Drawable) call(view, "getBlurDrawable");
            // Without blur the plug-in fills a plain rectangle and only the outline rounds it.
            if (blur != background) blur = null;
            if (blur != null) paint(card, blur, radius);
            card.applied = true;
            card.outerClip = clip(view, card.outerClip, blur, radius);
            card.innerClip = clip(inner, card.innerClip, blur, radius);
            card.status = "radius " + Math.round(radius) + " px, "
                    + (blur == null ? "outline only" : blur.getClass().getSimpleName());
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Throwable cause = unavailable instanceof InvocationTargetException ? unavailable.getCause() : unavailable;
            card.status = "unavailable: " + cause;
        } finally {
            working = nested;
        }
    }

    /** Back to the stock capsule, before the card returns to the stock panel or when the setting is cleared. */
    void restore() {
        if (root != null) OWNERS.remove(root);
        root = null;
        fraction = -1;
        if (cards.isEmpty()) return;
        boolean nested = working;
        working = true;
        try {
            for (Map.Entry<View, Card> entry : cards.entrySet()) {
                unclip(entry.getKey(), entry.getValue());
                if (!entry.getValue().applied) continue;
                try {
                    // The card's own background update: it picks the shape for the current theme and blur state.
                    call(entry.getKey(), "g");
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    // The stock shape comes back with the next stock update.
                }
            }
        } finally {
            working = nested;
        }
        cards.clear();
    }

    private static void paint(Card card, Drawable drawable, float radius) throws ReflectiveOperationException {
        Object path = call(drawable, "getPathProvider");
        float current = path == null ? -1 : ((Number) call(path, "getCornerRadius", drawable)).floatValue();
        boolean same = Math.abs(current - radius) < .1f;
        // The stock card can come back with the same radius but the circular corner (weight 1) after a size change.
        if (same && path != null) {
            try {
                same = Math.abs(((Number) call(path, "getCornerWeight", drawable)).floatValue() - SMOOTH_WEIGHT) < .01f;
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                // No weight to compare: the radius decides, as before.
            }
        }
        int width = drawable.getBounds().width(), height = drawable.getBounds().height();
        if (same && card.painted == drawable && Math.abs(card.radius - radius) < .1f
                && card.width == width && card.height == height) return;
        if (!same) call(drawable, "setCornerRadius", radius, SMOOTH_WEIGHT);
        // A PluginDrawable does not pass an equal radius on to its blur, so the path is always rebuilt here.
        call(drawable, "invalidatePath");
        drawable.invalidateSelf();
        card.painted = drawable;
        card.radius = radius;
        card.width = width;
        card.height = height;
    }

    private static Clip clip(View view, Clip previous, Drawable drawable, float radius) {
        if (!view.getClipToOutline()) return previous;
        boolean owned = previous != null && view.getOutlineProvider() == previous.custom();
        if (owned && previous.drawable() == drawable && Math.abs(previous.radius() - radius) < .1f) {
            if (previous.width() == view.getWidth() && previous.height() == view.getHeight()) return previous;
            // Same radius, new size (2x1 <-> 4x1: the radius follows the height only). A RenderNode keeps the outline
            // it built at the old size until told otherwise, so the old wider path was cut square at the new edge.
            view.invalidateOutline();
            return new Clip(previous.stock(), previous.custom(), drawable, radius, view.getWidth(), view.getHeight());
        }
        ViewOutlineProvider stock = owned ? previous.stock() : view.getOutlineProvider();
        // Without a blur drawable the card is clipped by this outline alone. A plain setRoundRect is a circular arc,
        // flatter-looking than the stock card's smooth corner (weight 3): the 2x1 card's right end looked "made up"
        // next to the 4x1 card's. Use the stock provider, as the QS tile hook does.
        ViewOutlineProvider smooth = smoothOutline(view, radius);
        ViewOutlineProvider custom = new ViewOutlineProvider() {
            @Override public void getOutline(View target, Outline outline) {
                try {
                    if (drawable != null && call(drawable, "getPathProvider") instanceof ViewOutlineProvider path) {
                        path.getOutline(target, outline);
                        return;
                    }
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    // A plain rounded rectangle still has the requested corner.
                }
                if (smooth != null) {
                    smooth.getOutline(target, outline);
                    if (!outline.isEmpty()) return;
                }
                outline.setRoundRect(0, 0, target.getWidth(), target.getHeight(), radius);
            }
        };
        view.setOutlineProvider(custom);
        view.invalidateOutline();
        return new Clip(stock, custom, drawable, radius, view.getWidth(), view.getHeight());
    }

    private static ViewOutlineProvider smoothOutline(View view, float radius) {
        try {
            Class<?> type = view.getClass().getClassLoader()
                    .loadClass("com.oplusos.systemui.common.outline.RoundRectOutlineProvider");
            return (ViewOutlineProvider) type.getConstructor(float.class, Float.class).newInstance(radius, SMOOTH_WEIGHT);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private static void unclip(View view, Card card) {
        unclip(view, card.outerClip);
        unclip(card.inner, card.innerClip);
    }

    private static void unclip(View view, Clip clip) {
        if (view != null && clip != null && view.getOutlineProvider() == clip.custom()) {
            view.setOutlineProvider(clip.stock());
        }
    }

    /** Grid columns of a stock card: a device or the entrance is square or 2x1, the empty one is 4x1. */
    static int columns(View card) {
        String name = card.getClass().getSimpleName();
        return name.startsWith("Square") ? 1 : name.startsWith("Rectangle") ? 2 : 4;
    }

    /** The card that says "내 기기 / 탭하여 추가": the 2x1 or the 4x1 entrance, as opposed to a device card. */
    static boolean isEntrance(View card) {
        String name = card.getClass().getSimpleName();
        return name.equals("RectangleEntranceCardView") || name.equals("NoDeviceEntranceCardView");
    }

    static void find(View view, List<View> found) {
        if (innerId(view) != null) {
            found.add(view);
        } else if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) find(group.getChildAt(i), found);
        }
    }

    private static String innerId(View view) {
        String name = view.getClass().getName();
        return name.startsWith(PREFIX) ? INNER_IDS.get(name.substring(PREFIX.length())) : null;
    }

    static View innerOf(View card) {
        int id = card.getResources().getIdentifier(innerId(card), "id", "com.android.systemui");
        return id == 0 ? null : card.findViewById(id);
    }

    private static Object call(Object target, String name, Object... arguments) throws ReflectiveOperationException {
        String key = System.identityHashCode(target.getClass()) + name + arguments.length;
        Method method = METHODS.get(key);
        if (method == null) {
            method = method(target.getClass(), name, arguments);
            method.setAccessible(true);
            METHODS.put(key, method);
        }
        return method.invoke(target, arguments);
    }

    private static Method method(Class<?> type, String name, Object[] arguments) throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name) && accepts(method.getParameterTypes(), arguments)) return method;
            }
        }
        // Default methods of the stock outline interfaces.
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && accepts(method.getParameterTypes(), arguments)) return method;
        }
        throw new NoSuchMethodException(type.getName() + "." + name);
    }

    private static boolean accepts(Class<?>[] types, Object[] arguments) {
        if (types.length != arguments.length) return false;
        for (int i = 0; i < types.length; i++) {
            if (!(types[i] == float.class && arguments[i] instanceof Float) && !types[i].isInstance(arguments[i])) {
                return false;
            }
        }
        return true;
    }

    /** LSPosed log, when what is on the cards changes: which cards are there and whether the corner is on them. */
    private void traceCards() {
        if (traces >= 60) return;
        StringBuilder text = new StringBuilder("My Devices corner:");
        if (cards.isEmpty()) text.append(" no stock card");
        for (Map.Entry<View, Card> entry : cards.entrySet()) {
            View view = entry.getKey();
            text.append(" [").append(view.getClass().getSimpleName()).append(' ').append(view.getWidth()).append('x')
                    .append(view.getHeight()).append(view.isShown() ? "" : " hidden").append(", ")
                    .append(entry.getValue().status).append(']');
        }
        String message = text.toString();
        if (message.equals(lastTrace)) return;
        lastTrace = message;
        traces++;
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG, message, null);
    }
}
