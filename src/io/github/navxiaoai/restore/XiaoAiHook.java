package io.github.navxiaoai.restore;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

public final class XiaoAiHook extends XposedModule {
    private static final String LAUNCHER = "com.miui.home";
    private static final String XIAO_AI = "com.miui.voiceassist";
    private static final String TAG = "NavXiaoAiRestore";
    private static final String FUNCTION_KEY = "voice_assist_function_key";
    private static final String SOURCE_KEY = "voice_assist_start_from_key";
    private static final String ORIGINAL_SOURCE_KEY = "navxiaoai_original_source";

    private static final String[][] VOICE_LAYOUTS = {
            {"g3", "isNeedPullUpKeyboard", "B0", "nk1.b"}, // 8.3.50.9319
            {"f3", "isNeedPullUpKeyboard", "B0", "nk1.b"}, // 8.3.40.9022
            {"x2", "isNeedPullUpKeyboard", "l0", "lj1.b"}, // 8.2.82 / 8.2.90 / 8.2.100
            {"r2", "c", "B0", "pl0.b", "power_route"}, // 8.4.30.1022 / 8.4.31.1515
    };

    private String process;
    private volatile Context voiceContext;
    private static volatile boolean rewritePowerRoute;
    private static volatile boolean rewrittenDoubleTap;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        process = param.getProcessName();
        if (LAUNCHER.equals(process)) {
            try {
                System.loadLibrary("navxiaoai");
            } catch (LinkageError error) {
                Log.w(TAG, "Launcher native payload unavailable", error);
            }
        }
    }

    @Override
    public void onPackageReady(PackageReadyParam app) {
        if (!app.isFirstPackage() || !XIAO_AI.equals(app.getPackageName()) || !XIAO_AI.equals(process)) {
            return;
        }

        try {
            ClassLoader loader = app.getClassLoader();
            Class<?> service = loader.loadClass("com.xiaomi.voiceassistant.VoiceService");
            Method[] voiceMethods = resolveVoiceMethods(loader, service);
            Method gate = voiceMethods[0];
            Method dispatch = voiceMethods[1];
            Method start = service.getDeclaredMethod("onStartCommand", Intent.class,
                    int.class, int.class);
            deoptimize(gate);
            deoptimize(dispatch);
            deoptimize(start);

            hook(start).intercept(chain -> {
                if (voiceContext == null) {
                    voiceContext = ((Service) chain.getThisObject()).getApplicationContext();
                }
                rewriteDoubleTapIntent((Intent) chain.getArg(0));
                return chain.proceed();
            });
            hook(gate).intercept(chain -> {
                Intent intent = (Intent) chain.getArg(0);
                rewriteDoubleTapIntent(intent);
                Object original = chain.proceed();
                if (Boolean.TRUE.equals(original) && isSelectedVoiceDoubleTap((Intent) chain.getArg(0))) {
                    Log.i(TAG, "Selected double tap voice action");
                    return false;
                }
                return original;
            });
            Log.i(TAG, "XiaoAI double tap option hook installed");
            PowerWakeAnimation.install(this, loader, this::isVoiceDoubleTapSelected);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w(TAG, "Cannot install the XiaoAI keyboard hook for this build", error);
        }
    }

    private void rewriteDoubleTapIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_ASSIST.equals(intent.getAction())) return;
        if (!rewritePowerRoute) {
            rewrittenDoubleTap = false;
            return;
        }
        String original = intent.getStringExtra(ORIGINAL_SOURCE_KEY);
        if (original != null && isGestureBarSource(original)) {
            rewrittenDoubleTap = true;
            return;
        }
        String source = intent.getStringExtra(SOURCE_KEY);
        if (!isGestureBarSource(source)) {
            boolean powerKeyEvent = intent.hasExtra("key_action")
                    || intent.hasExtra("key_event_time")
                    || intent.hasExtra("long_press_event_time")
                    || intent.hasExtra("powerGuide");
            rewrittenDoubleTap = "long_press_power_launch_xiaoai".equals(source)
                    && !intent.hasExtra(FUNCTION_KEY)
                    && !powerKeyEvent;
            return;
        }
        if (!isVoiceDoubleTapSelected()) {
            rewrittenDoubleTap = false;
            return;
        }
        intent.putExtra(ORIGINAL_SOURCE_KEY, source);
        intent.putExtra(SOURCE_KEY, "long_press_power_launch_xiaoai");
        intent.removeExtra(FUNCTION_KEY);
        intent.removeExtra("is_keyboard_input_open");
        rewrittenDoubleTap = true;
        Log.i(TAG, "Rewrote double tap to the XiaoAI voice power-key route");
    }

    static boolean isRewrittenDoubleTap() {
        return rewrittenDoubleTap;
    }

    private static Method[] resolveVoiceMethods(ClassLoader loader, Class<?> service)
            throws NoSuchMethodException {
        for (String[] layout : VOICE_LAYOUTS) {
            try {
                Class<?> keyboard = loader.loadClass("com.xiaomi.voiceassistant.utils." + layout[0]);
                Method gate = keyboard.getDeclaredMethod(layout[1], Intent.class);
                Method dispatch = service.getDeclaredMethod(layout[2], Intent.class, String.class,
                        boolean.class, boolean.class, boolean.class, boolean.class,
                        String.class, loader.loadClass(layout[3]));
                if (gate.getReturnType() == boolean.class && dispatch.getReturnType() == void.class) {
                    rewritePowerRoute = layout.length > 4 && "power_route".equals(layout[4]);
                    return new Method[]{gate, dispatch};
                }
            } catch (ClassNotFoundException | NoSuchMethodException ignored) {
                // Try the next known set of method signatures.
            }
        }
        throw new NoSuchMethodException("No matching XiaoAI keyboard and dispatch methods");
    }

    private boolean isSelectedVoiceDoubleTap(Intent intent) {
        if (intent == null || !Intent.ACTION_ASSIST.equals(intent.getAction())) {
            return false;
        }
        String source = intent.getStringExtra(ORIGINAL_SOURCE_KEY);
        if (source == null) source = intent.getStringExtra(SOURCE_KEY);
        boolean voiceWake = "wake_up_voice_assist".equals(intent.getStringExtra(FUNCTION_KEY))
                || "long_press_power_launch_xiaoai".equals(intent.getStringExtra(SOURCE_KEY))
                && isGestureBarSource(source);
        return voiceWake && isGestureBarSource(source) && isVoiceDoubleTapSelected();
    }

    static boolean isGestureBarSource(String source) {
        return "double_click_fullscreen_gesture_line".equals(source)
                || "double_click_full_screen_gesture_line".equals(source);
    }

    private boolean isVoiceDoubleTapSelected() {
        Context context = voiceContext;
        try {
            return context != null && "VoiceAssistantVoiceInput".equals(
                    Settings.Secure.getString(context.getContentResolver(), "NavDoubleClick"));
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not read the selected double tap action", error);
            return false;
        }
    }
}
