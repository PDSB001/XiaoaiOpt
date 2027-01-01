package io.github.navxiaoai.restore;

import android.content.Intent;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.BooleanSupplier;

import io.github.libxposed.api.XposedModule;

final class PowerWakeAnimation {
    private static final String TAG = "NavXiaoAiRestore";
    private static final String GESTURE_ORIGIN_PREFIX = Intent.ACTION_ASSIST + "&&";

    private static final String[][] ANIMATION_LAYOUTS = {
            {"b1", "h2", "b2", "y6", "a1", "d", "playAnimForUpdateStatus", "isPowerWakeEffectEnabled", "isPowerWakeMode", "setPowerWakeMode", "isRecognizing", "isGone", "", "", "", ""}, // 8.3.50.9319
            {"a1", "g2", "a2", "x6", "R0", "d", "playAnimForUpdateStatus", "isPowerWakeEffectEnabled", "isPowerWakeMode", "setPowerWakeMode", "isRecognizing", "isGone", "", "", "", ""}, // 8.3.40.9022
            {"FloatWakeupAnimManager", "d2", "x1", "y5", "I1", "f79097d", "b1", "P6", "P6", "qa", "l", "h", "a", "h0", "", "B1"}, // 8.4.30.1022
            {"FloatWakeupAnimManager", "d2", "x1", "y5", "I1", "d", "b1", "P6", "P6", "ra", "l", "h", "a", "", "", "B1"}, // 8.4.31.1515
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
            Field bottomEffect;
            try {
                bottomEffect = manager.getDeclaredField(layout[5]);
            } catch (NoSuchFieldException missingField) {
                bottomEffect = null;
                for (Field candidate : manager.getDeclaredFields()) {
                    if (View.class.isAssignableFrom(candidate.getType())
                            && candidate.getType().getName().contains("WakeupMglTextureView")) {
                        bottomEffect = candidate;
                        break;
                    }
                }
                if (bottomEffect == null) {
                    for (Field candidate : manager.getDeclaredFields()) {
                        if (View.class.isAssignableFrom(candidate.getType())) {
                            bottomEffect = candidate;
                            break;
                        }
                    }
                }
                if (bottomEffect == null) throw missingField;
            }
            if (!View.class.isAssignableFrom(bottomEffect.getType())) {
                throw new NoSuchFieldException("Native bottom wake animation view");
            }
            final Field bottomEffectField = bottomEffect;
            bottomEffect.setAccessible(true);
            Method update = manager.getMethod(layout[6], state, state, boolean.class);
            Method recognizing = state.getMethod(layout[10]);
            Method gone = state.getMethod(layout[11]);
            Method lastOrigin = origin.getMethod(layout[12].isEmpty()
                    ? "getLastQueryOrigin" : layout[12]);
            Method supported;
            try {
                supported = manager.getMethod(layout[7]);
            } catch (NoSuchMethodException ignored) {
                supported = floatPanel.getMethod(layout[7]);
            }
            final Method supportedEffect = supported;
            Method active = floatPanel.getMethod(layout[8]);
            Method setMode = floatPanel.getMethod(layout[9], boolean.class);
            if (!Modifier.isStatic(setMode.getModifiers()) || setMode.getReturnType() != void.class) {
                return false;
            }
            Method startPowerWake = manager.getDeclaredMethod(layout[4]);
            startPowerWake.setAccessible(true);
            Method startOriginalWake = null;
            if (layout.length > 15 && !layout[15].isEmpty()) {
                startOriginalWake = manager.getDeclaredMethod(layout[15]);
                startOriginalWake.setAccessible(true);
            }
            final Method originalWake = startOriginalWake;

            module.deoptimize(update);
            module.hook(update).intercept(chain -> {
                Object original = chain.proceed();
                Object animation = chain.getThisObject();
                if (XiaoAiHook.isRewrittenDoubleTap()
                        && Looper.myLooper() == Looper.getMainLooper()
                        && Boolean.TRUE.equals(recognizing.invoke(chain.getArg(0)))
                        && !Boolean.TRUE.equals(active.invoke(null))) {
                    try {
                        setMode.invoke(null, true);
                        View bottom = (View) bottomEffectField.get(animation);
                        if (originalWake != null
                                && (bottom == null || bottom.getVisibility() != View.VISIBLE)) {
                            originalWake.invoke(animation);
                        }
                        startPowerWake.invoke(animation);
                        bottom = (View) bottomEffectField.get(animation);
                        if (bottom != null && bottom.getParent() instanceof ViewGroup) {
                            // PowerWake appends an opaque texture. Keep the transparent
                            // bottom-to-top glow above it while both play natively.
                            bottom.bringToFront();
                        }
                        Log.i(TAG, "Original bottom-to-top wake and PowerWake controllers started for the rewritten double tap");
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                        setMode.invoke(null, false);
                        Log.w(TAG, "PowerWake controller could not start for the rewritten double tap", error);
                    }
                }
                if (Looper.myLooper() != Looper.getMainLooper() || Boolean.TRUE.equals(chain.getArg(2))) {
                    return original;
                }
                try {
                    Object previous = chain.getArg(1);
                    if (!XiaoAiHook.isRewrittenDoubleTap()
                            && previous != null && Boolean.TRUE.equals(gone.invoke(previous))
                            && Boolean.TRUE.equals(recognizing.invoke(chain.getArg(0)))
                            && selectedDoubleTap(lastOrigin, voiceSelected)
                            && Boolean.TRUE.equals(supportedEffect.invoke(null))
                            && !Boolean.TRUE.equals(active.invoke(null))) {
                        View effect = (View) bottomEffectField.get(animation);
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
        } catch (ReflectiveOperationException error) {
            Log.w(TAG, "PowerWake layout rejected: " + layout[0], error);
            return false;
        } catch (RuntimeException | LinkageError error) {
            Log.w(TAG, "PowerWake animation unavailable on this XiaoAI build", error);
            return false;
        }
    }

    private static boolean selectedDoubleTap(Method lastOrigin, BooleanSupplier voiceSelected)
            throws ReflectiveOperationException {
        if (XiaoAiHook.isRewrittenDoubleTap()) {
            return voiceSelected.getAsBoolean();
        }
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
