package com.mi.onextbox.lsp.controlcentre;

import android.view.View;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

final class PanelAnimation {
    record SwipeTargets(List<View> all, List<View> trailing) {}

    record RowPose(float alpha, float scale, float offset, float pivot) {
        static final RowPose REST = new RowPose(1, 1, 0, .5f);

        static RowPose read(View row) {
            if (row == null) return null;
            float pivot = row.getHeight() == 0 ? .5f : row.getPivotY() / row.getHeight();
            return new RowPose(row.getTransitionAlpha(), row.getScaleY(), row.getTranslationY(), pivot);
        }

        RowPose withCascade(RowPose first, float strength) {
            if (strength == 1) return this;
            float opacity = first.alpha() + (alpha - first.alpha()) * strength;
            float size = first.scale() + (scale - first.scale()) * strength;
            return new RowPose(Math.max(0, Math.min(1, opacity)), Math.max(.05f, size),
                    first.offset() + (offset - first.offset()) * strength, pivot);
        }
    }

    final Method rowView, rowCount, animator, elementsChain, isIdle, isAnimating, fractionRunning;
    final Method swipeTargets, swipeAll, swipeLeading, swipeTrailing;
    final Method shadeSwipeClipping;
    final Constructor<?> swipeGroups;
    final Field personalDelegate, otherDelegate, springSystem, draggingPastEnd;
    final Field animatorFacade;
    static final String SWIPE_OVERFLOW_TAG = "tag_should_handle_ignore_parent_bounds_scroll";

    PanelAnimation(ClassLoader loader, Class<?> controller, Class<?> personal, Class<?> other)
            throws ReflectiveOperationException {
        Class<?> proxy = loader.loadClass("com.oplus.systemui.plugins.qs.customize.view.animation.pull.PullAnimationProxy");
        personalDelegate = ControlCentreModule.field(personal, "$$delegate_0");
        otherDelegate = ControlCentreModule.field(other, "$$delegate_0");
        rowCount = proxy.getMethod("getSubSize");
        Method manager;
        try {
            manager = controller.getMethod("getQsPanelAnimatorManager");
        } catch (NoSuchMethodException olderPanel) {
            manager = null;
        }
        animator = manager;
        rowView = proxy.getMethod(manager == null ? "getSpringView" : "getAnimatorView", int.class);
        animatorFacade = manager == null ? ControlCentreModule.field(controller, "qsPanelAnimatorFacade") : null;
        Class<?> animatorType = manager == null ? animatorFacade.getType() : manager.getReturnType();
        elementsChain = manager == null ? null : animatorType.getDeclaredMethod("getQsElementsChain");
        if (elementsChain != null) elementsChain.setAccessible(true);
        isAnimating = manager == null ? null : animatorType.getMethod("isAnimating", View.class);
        fractionRunning = animatorType.getMethod("isFractionAnimationRunning");
        springSystem = elementsChain == null ? null : ControlCentreModule.field(elementsChain.getReturnType(), "springSystem");
        draggingPastEnd = elementsChain == null ? null : ControlCentreModule.field(elementsChain.getReturnType(), "isMotionMove");
        isIdle = springSystem == null ? null : springSystem.getType().getMethod("getIsIdle");
        Method targets;
        try {
            targets = controller.getDeclaredMethod("getExtraAnimationViews");
        } catch (NoSuchMethodException unavailable) {
            // This pager animates the whole QS view, which already contains the grid.
            Class<?> pager = loader.loadClass("com.oplus.systemui.separate.OplusPanelViewPagerController");
            pager.getDeclaredMethod("access$setAlphaAndTranslationXForScrollX",
                    pager, View.class, View.class, float.class, boolean.class);
            targets = null;
        }
        swipeTargets = targets;
        Method clipping;
        try {
            clipping = controller.getDeclaredMethod("setClipToPaddingForScroll", boolean.class);
        } catch (NoSuchMethodException unavailable) {
            clipping = null;
        }
        shadeSwipeClipping = clipping;
        Class<?> triple = targets != null ? targets.getReturnType() : null;
        swipeGroups = triple != null ? triple.getConstructor(Object.class, Object.class, Object.class) : null;
        swipeAll = triple != null ? triple.getMethod("getFirst") : null;
        swipeLeading = triple != null ? triple.getMethod("getSecond") : null;
        swipeTrailing = triple != null ? triple.getMethod("getThird") : null;
    }

    void install(ControlCentreModule module, Function<Object, PanelSession> swipeLookup, List<HookHandle> hooks) {
        if (shadeSwipeClipping != null) {
            hooks.add(module.hook(shadeSwipeClipping).intercept(chain -> {
                Object result = chain.proceed();
                PanelSession session = swipeLookup.apply(chain.getThisObject());
                if (session != null) session.setNativeHorizontalSwipe((boolean) chain.getArg(0));
                return result;
            }));
        }
        if (swipeTargets == null) {
            com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(android.util.Log.INFO, ControlCentreModule.TAG,
                    "Swipe targets: stock getExtraAnimationViews not found, tiles cannot follow the sideways slide", null);
            return;
        }
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(android.util.Log.INFO, ControlCentreModule.TAG,
                "Swipe targets: hooking " + swipeTargets.getDeclaringClass().getName() + "." + swipeTargets.getName(), null);
        hooks.add(module.hook(swipeTargets).intercept(chain -> {
            Object result = chain.proceed();
            PanelSession session = swipeLookup.apply(chain.getThisObject());
            if (result == null || session == null) {
                swipeDiagnostic("Swipe targets: stock list kept (" + (result == null ? "no stock result" : "no active grid session")
                        + ")");
                return result;
            }
            SwipeTargets tiles;
            try {
                tiles = session.horizontalTargets();
            } catch (RuntimeException error) {
                // Keep the stock list rather than failing the stock slide; say why in the LSPosed log.
                swipeDiagnostic("Swipe targets: stock list kept (grid targets failed: " + error + ")");
                return result;
            }
            if (tiles.all().isEmpty()) {
                swipeDiagnostic("Swipe targets: stock list kept (grid gave no visible tiles)");
                return result;
            }
            List<?> stockAll = (List<?>) swipeAll.invoke(result);
            List<?> stockLeading = (List<?>) swipeLeading.invoke(result);
            List<?> stockTrailing = (List<?>) swipeTrailing.invoke(result);
            // Each grid tile joins the stock group (leading / trailing) that the stock tiles of its own panel are in:
            // upper tiles (and the rail) follow the stock upper panel, lower tiles the lower one. Before, the upper
            // tiles were in no group, so they, the rail and My Devices slid late against the lower tiles (리노, 12-14),
            // while the stock keeps only a slight stagger between them.
            List<View> lower = tiles.trailing();
            List<View> upper = new ArrayList<>();
            View rail = null;
            for (View view : tiles.all()) {
                if (session.isRail(view)) rail = view;
                else if (!lower.contains(view)) upper.add(view);
            }
            int[] leadingPanels = stockPanels(stockLeading, session), trailingPanels = stockPanels(stockTrailing, session);
            swipeDiagnostic("Swipe targets: grid gave " + tiles.all().size() + " views (" + upper.size() + " upper, "
                    + lower.size() + " lower" + (rail != null ? ", rail" : "") + ") in place of stock tiles; stock lists all "
                    + stockAll.size() + ", leading " + stockLeading.size() + " (upper " + leadingPanels[0] + ", lower "
                    + leadingPanels[1] + "), trailing " + stockTrailing.size() + " (upper " + trailingPanels[0] + ", lower "
                    + trailingPanels[1] + "); also moved: " + keptViews(stockAll, session));
            return swipeGroups.newInstance(
                    withGridTargets(stockAll, session, tiles.all()),
                    withGridTargets(stockLeading, session, group(leadingPanels, upper, lower, rail)),
                    withGridTargets(stockTrailing, session, group(trailingPanels, upper, lower, rail)));
        }));
    }

    private String lastSwipeDiagnostic;

    /** LSPosed log line each time the swipe target result changes (the stock asks at every sideways slide). */
    private void swipeDiagnostic(String message) {
        if (message.equals(lastSwipeDiagnostic)) return;
        lastSwipeDiagnostic = message;
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(android.util.Log.INFO, ControlCentreModule.TAG, message, null);
    }

    /** How many views of a stock group sit under the stock upper and lower tile panels. */
    private static int[] stockPanels(List<?> stock, PanelSession session) {
        int[] counts = new int[2];
        for (Object candidate : stock) {
            if (!(candidate instanceof View view)) continue;
            int panel = session.stockPanelOf(view);
            if (panel > 0) counts[panel - 1]++;
        }
        return counts;
    }

    private static List<View> group(int[] stockPanels, List<View> upper, List<View> lower, View rail) {
        List<View> views = new ArrayList<>();
        if (stockPanels[0] > 0) {
            views.addAll(upper);
            if (rail != null) views.add(rail);
        }
        if (stockPanels[1] > 0) views.addAll(lower);
        return views;
    }

    /** Stock views the slide still moves beside the grid's tiles (class and size), for the LSPosed log. */
    private static String keptViews(List<?> stock, PanelSession session) {
        StringBuilder kept = new StringBuilder();
        for (Object candidate : stock) {
            if (!(candidate instanceof View view) || session.isStockTile(view)) continue;
            if (kept.length() > 0) kept.append(", ");
            kept.append(view.getClass().getSimpleName()).append(' ')
                    .append(view.getWidth()).append('x').append(view.getHeight());
        }
        return kept.length() == 0 ? "nothing" : kept.toString();
    }

    private List<View> withGridTargets(List<?> stock, PanelSession session, List<View> replacement) {
        List<View> targets = new ArrayList<>();
        boolean inserted = false;
        for (Object candidate : stock) {
            if (!(candidate instanceof View view)) continue;
            if (session.isStockTile(view)) {
                if (!inserted) targets.addAll(replacement);
                inserted = true;
            } else {
                targets.add(view);
            }
        }
        if (!inserted) targets.addAll(0, replacement);
        return targets;
    }
}
