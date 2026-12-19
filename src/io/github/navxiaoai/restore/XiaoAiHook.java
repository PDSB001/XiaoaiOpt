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

    private static final String[][] VOICE_LAYOUTS = {
            {"g3", "B0", "nk1.b"}, // 8.3.50.9319
            {"f3", "B0", "nk1.b"}, // 8.3.40.9022
            {"x2", "l0", "lj1.b"}, // 8.2.82 / 8.2.90 / 8.2.100
    };

    private String process;
    private volatile Context voiceContext;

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
                return chain.proceed();
            });
            hook(gate).intercept(chain -> {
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

    private static Method[] resolveVoiceMethods(ClassLoader loader, Class<?> service)
            throws NoSuchMethodException {
        for (String[] layout : VOICE_LAYOUTS) {
            try {
                Class<?> keyboard = loader.loadClass("com.xiaomi.voiceassistant.utils." + layout[0]);
                Method gate = keyboard.getDeclaredMethod("isNeedPullUpKeyboard", Intent.class);
                Method dispatch = service.getDeclaredMethod(layout[1], Intent.class, String.class,
                        boolean.class, boolean.class, boolean.class, boolean.class,
                        String.class, loader.loadClass(layout[2]));
                if (gate.getReturnType() == boolean.class && dispatch.getReturnType() == void.class) {
                    return new Method[]{gate, dispatch};
                }
            } catch (ClassNotFoundException | NoSuchMethodException ignored) {
                // Try the next known set of method signatures.
            }
        }
        throw new NoSuchMethodException("No matching XiaoAI keyboard and dispatch methods");
    }

    private boolean isSelectedVoiceDoubleTap(Intent intent) {
        if (intent == null || !Intent.ACTION_ASSIST.equals(intent.getAction())
                || !"wake_up_voice_assist".equals(intent.getStringExtra(FUNCTION_KEY))) {
            return false;
        }
        String source = intent.getStringExtra(SOURCE_KEY);
        return isGestureBarSource(source) && isVoiceDoubleTapSelected();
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
