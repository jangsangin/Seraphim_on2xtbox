package com.mi.onextbox.lsp.controlcentre;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.util.Log;
import android.view.animation.OvershootInterpolator;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;

final class FolderSpring {
    record Api(Constructor<?> animation, Constructor<?> holder, Constructor<?> force,
               Method bounce, Method response, Method spring, Method threshold, Method startValue,
               Method animate, Method cancel, Method update, Method end) {
        static Api resolve(ClassLoader loader) {
            try {
                String prefix = "com.coui.appcompat.animation.dynamicanimation.";
                Class<?> type = loader.loadClass(prefix + "COUISpringAnimation");
                Class<?> force = loader.loadClass(prefix + "COUISpringForce");
                Class<?> holder = loader.loadClass("androidx.dynamicanimation.animation.FloatValueHolder");
                Class<?> update = loader.loadClass(prefix + "COUIDynamicAnimation$OnAnimationUpdateListener");
                Class<?> end = loader.loadClass(prefix + "COUIDynamicAnimation$OnAnimationEndListener");
                return new Api(type.getConstructor(holder), holder.getConstructor(), force.getConstructor(),
                        force.getMethod("setBounce", float.class), force.getMethod("setResponse", float.class),
                        type.getMethod("setSpring", force), type.getMethod("setMinimumVisibleChange", float.class),
                        type.getMethod("setStartValue", float.class), type.getMethod("animateToFinalPosition", float.class),
                        type.getMethod("cancel"), type.getMethod("addUpdateListener", update),
                        type.getMethod("addEndListener", end));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private final Api api;
    private final Consumer<Float> frame;
    private final Runnable settled;
    private Object animation;
    private ValueAnimator fallback;
    private float value;

    FolderSpring(Api api, Consumer<Float> frame, Runnable settled) {
        this.api = api;
        this.frame = frame;
        this.settled = settled;
    }

    void animateTo(float target) {
        // Closing runs on a timed curve that ends exactly at its target. On the spring, the bounce made a folder
        // shrink a little too far and spring back, and even without bounce its slow tail kept the closed folder
        // creeping into place up and to the left after it looked shut (리노's videos, 12-10). Opening keeps the
        // COUI spring.
        if (target < value) {
            close(target);
            return;
        }
        if (api != null) {
            // A close that is still running hands over from where it is now.
            ValueAnimator timed = fallback;
            fallback = null;
            if (timed != null) timed.cancel();
            try {
                if (animation == null) startNative();
                api.animate().invoke(animation, target);
                return;
            } catch (ReflectiveOperationException | RuntimeException error) {
                cancel();
                Log.d(ControlCentreModule.TAG, "Using fallback folder motion", error);
            }
        }
        timed(target, 320, new OvershootInterpolator(.85f));
    }

    private void close(float target) {
        // As SystemUI's detail page closes (DetailAnimationManager exit curve); shorter when it starts part way.
        long duration = Math.max(120, Math.round(CLOSE_MS * Math.min(1f, Math.abs(value - target))));
        timed(target, duration, CLOSE_CURVE);
    }

    private static final long CLOSE_MS = 340;
    private static final android.animation.TimeInterpolator CLOSE_CURVE =
            new android.view.animation.PathInterpolator(.3f, 0f, .1f, 1f);

    private void timed(float target, long duration, android.animation.TimeInterpolator curve) {
        cancel();
        fallback = ValueAnimator.ofFloat(value, target);
        fallback.setDuration(duration);
        fallback.setInterpolator(curve);
        fallback.addUpdateListener(animator -> render((float) animator.getAnimatedValue()));
        fallback.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animator) {
                if (fallback != animator) return;
                fallback = null;
                render(target);
                settled.run();
            }
        });
        fallback.start();
    }

    private void startNative() throws ReflectiveOperationException {
        Object force = api.force().newInstance();
        api.bounce().invoke(force, .24f);
        api.response().invoke(force, .36f);
        Object next = api.animation().newInstance(api.holder().newInstance());
        api.threshold().invoke(next, .002f);
        api.spring().invoke(next, force);
        api.startValue().invoke(next, value);
        api.update().invoke(next, listener(api.update(), "onAnimationUpdate", args -> render((float) args[1])));
        api.end().invoke(next, listener(api.end(), "onAnimationEnd", args -> {
            if (!(boolean) args[1] && animation == next) {
                animation = null;
                settled.run();
            }
        }));
        animation = next;
        Log.d(ControlCentreModule.TAG, "Folder motion bound to COUI spring");
    }

    private Object listener(Method registration, String callback, Consumer<Object[]> action) {
        Class<?> type = registration.getParameterTypes()[0];
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            return switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> callback;
                default -> {
                    if (callback.equals(method.getName())) action.accept(args);
                    yield null;
                }
            };
        });
    }

    private void render(float progress) {
        value = progress;
        frame.accept(progress);
    }

    void cancel() {
        ValueAnimator old = fallback;
        fallback = null;
        if (old != null) old.cancel();
        if (animation == null) return;
        Object nativeAnimation = animation;
        animation = null;
        try {
            api.cancel().invoke(nativeAnimation);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.d(ControlCentreModule.TAG, "Unable to cancel folder motion", unavailable);
        }
    }
}
