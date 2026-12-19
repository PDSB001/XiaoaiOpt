package io.github.navxiaoai.restore;

import android.content.Intent;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;

import io.github.libxposed.api.XposedModule;

final class PowerWakeAnimation {
    private static final String TAG = "NavXiaoAiRestore";
    private static final String GESTURE_ORIGIN_PREFIX = Intent.ACTION_ASSIST + "&&";

    private static final String[][] ANIMATION_LAYOUTS = {
            {"b1", "h2", "b2", "y6", "a1"}, // 8.3.50.9319
            {"a1", "g2", "a2", "x6", "R0"}, // 8.3.40.9022
    };

    private PowerWakeAnimation() {}

    static void install(XposedModule module, ClassLoader loader, BooleanSupplier voiceSelected) {
        for (String[] layout : ANIMATION_LAYOUTS) {
            if (installLayout(module, loader, voiceSelected, layout)) return;
        }
        Log.i(TAG, "No matching XiaoAI PowerWake animation layout");
    }

    private static boolean installLayout(XposedModule module, ClassLoader loader,
                                         BooleanSupplier voiceSelected, String[] layout) {
        try {
            Class<?> manager = loader.loadClass("com.xiaomi.voiceassistant.mainui." + layout[0]);
            Class<?> state = loader.loadClass("com.xiaomi.voiceassistant.widget." + layout[1]);
            Class<?> floatPanel = loader.loadClass("com.xiaomi.voiceassistant.widget." + layout[2]);
            Class<?> origin = loader.loadClass("com.xiaomi.voiceassistant.utils." + layout[3]);
            Field bottomEffect = manager.getDeclaredField("d");
            if (!View.class.isAssignableFrom(bottomEffect.getType())) {
                throw new NoSuchFieldException("Native bottom wake animation view");
            }
            bottomEffect.setAccessible(true);
            Method update = manager.getMethod("playAnimForUpdateStatus", state, state, boolean.class);
            Method recognizing = state.getMethod("isRecognizing");
            Method gone = state.getMethod("isGone");
            Method lastOrigin = origin.getMethod("getLastQueryOrigin");
            Method supported = manager.getMethod("isPowerWakeEffectEnabled");
            Method active = floatPanel.getMethod("isPowerWakeMode");
            Method setMode = floatPanel.getMethod("setPowerWakeMode", boolean.class);
            Method startPowerWake = manager.getDeclaredMethod(layout[4]);
            startPowerWake.setAccessible(true);

            module.deoptimize(update);
            module.hook(update).intercept(chain -> {
                Object original = chain.proceed();
                if (Looper.myLooper() != Looper.getMainLooper() || Boolean.TRUE.equals(chain.getArg(2))) {
                    return original;
                }
                try {
                    Object previous = chain.getArg(1);
                    if (previous != null && Boolean.TRUE.equals(gone.invoke(previous))
                            && Boolean.TRUE.equals(recognizing.invoke(chain.getArg(0)))
                            && selectedDoubleTap(lastOrigin, voiceSelected)
                            && Boolean.TRUE.equals(supported.invoke(null))
                            && !Boolean.TRUE.equals(active.invoke(null))) {
                        Object animation = chain.getThisObject();
                        View effect = (View) bottomEffect.get(animation);
                        if (effect != null && effect.getVisibility() == View.VISIBLE
                                && effect.getParent() instanceof ViewGroup) {
                            startAlongside(animation, effect, setMode, startPowerWake);
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                    Log.w(TAG, "Could not layer PowerWake under the bottom wake animation", error);
                }
                return original;
            });
            Log.i(TAG, "Parallel double tap animation hook installed");
            return true;
        } catch (ReflectiveOperationException ignored) {
            return false;
        } catch (RuntimeException | LinkageError error) {
            Log.w(TAG, "PowerWake animation unavailable on this XiaoAI build", error);
            return false;
        }
    }

    private static boolean selectedDoubleTap(Method lastOrigin, BooleanSupplier voiceSelected)
            throws ReflectiveOperationException {
        String source = (String) lastOrigin.invoke(null);
        return source != null && source.startsWith(GESTURE_ORIGIN_PREFIX)
                && XiaoAiHook.isGestureBarSource(source.substring(GESTURE_ORIGIN_PREFIX.length()))
                && voiceSelected.getAsBoolean();
    }

    private static void startAlongside(Object animation, View bottomEffect, Method setMode,
                                       Method startPowerWake) throws ReflectiveOperationException {
        ViewGroup container = (ViewGroup) bottomEffect.getParent();
        int childCount = container.getChildCount();
        setMode.invoke(null, true);
        try {
            startPowerWake.invoke(animation);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            setMode.invoke(null, false);
            throw error;
        }
        if (bottomEffect.getParent() == container && container.getChildCount() > childCount) {
            // PowerWake appends an opaque texture. The transparent bottom glow
            // must render above it without changing either native shader.
            bottomEffect.bringToFront();
            Log.i(TAG, "PowerWake started under the running bottom wake animation");
        }
    }
}
