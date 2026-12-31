package io.github.x0wlx.douyinfit.healing;

import io.github.x0wlx.douyinfit.FitMath;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Obfuscation-agnostic structural matcher for S2 (unobfuscated onVideoSizeChanged family
 * + field-type topology binding) and S3 (player controller structural fallback).
 */
public final class StructureMatcher {

    private static final int MIN_VIDEO_DIM = 64;
    private static final int MAX_VIDEO_DIM = 8192;

    private StructureMatcher() {}

    public enum EngineMethod { CALLBACK, OUTPUT }

    public static EngineMethod engineMethod(Method method) {
        int modifiers = method.getModifiers();
        if (Modifier.isAbstract(modifiers) || Modifier.isStatic(modifiers) || method.getParameterCount() == 0) {
            return null;
        }
        return switch (method.getName()) {
            case "setVideoEngineCallback", "addVideoEngineCallback", "setListener", "setVideoEngineSimpleCallback" ->
                    EngineMethod.CALLBACK;
            case "setSurface", "setPlayerSurface", "setSurfaceHolder", "setSurfaceHolderSync", "setDisplayMode" ->
                    EngineMethod.OUTPUT;
            default -> null;
        };
    }

    public static Object videoSizeOwner(Object[] args) {
        return args != null && (args.length == 3 || args.length == 5) ? args[0] : null;
    }

    /**
     * Finds unobfuscated {@code onVideoSizeChanged} methods on a class matching common
     * player callback signatures: (int, int), (Object, int, int), (Object, int, int, int, int),
     * or (int, int, int, float).
     */
    public static List<Method> findVideoSizeChangedMethods(Class<?> clazz) {
        List<Method> result = new ArrayList<>();
        if (clazz == null) {
            return result;
        }
        for (Method m : clazz.getDeclaredMethods()) {
            if (!"onVideoSizeChanged".equals(m.getName())) {
                continue;
            }
            if (Modifier.isAbstract(m.getModifiers())) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (isSupportedVideoSizeSignature(params)) {
                result.add(m);
            }
        }
        return result;
    }

    public static boolean isSupportedVideoSizeSignature(Class<?>[] params) {
        if (params == null || params.length < 2) {
            return false;
        }
        // (int, int)
        if (params.length == 2 && params[0] == int.class && params[1] == int.class) {
            return true;
        }
        // (MediaPlayer/Object, int, int)
        if (params.length == 3 && !params[0].isPrimitive()
                && params[1] == int.class && params[2] == int.class) {
            return true;
        }
        // (int, int, int, float) - ExoPlayer style
        if (params.length == 4 && params[0] == int.class && params[1] == int.class
                && params[2] == int.class && params[3] == float.class) {
            return true;
        }
        // (Object, int, int, int, int) - IjkPlayer / MediaPlayer with SAR
        if (params.length == 5 && !params[0].isPrimitive()
                && params[1] == int.class && params[2] == int.class
                && params[3] == int.class && params[4] == int.class) {
            return true;
        }
        return false;
    }

    /**
     * Extracts a {@link FitMath.VideoSpec} from arguments passed to an {@code onVideoSizeChanged} callback.
     */
    public static FitMath.VideoSpec extractVideoSpecFromArgs(Object[] args) {
        if (args == null || args.length < 2) {
            return null;
        }
        if (args.length == 2 && args[0] instanceof Integer && args[1] instanceof Integer) {
            return validatedSpec((Integer) args[0], (Integer) args[1], 0, 1.0f);
        }
        if (args.length == 3 && args[1] instanceof Integer && args[2] instanceof Integer) {
            return validatedSpec((Integer) args[1], (Integer) args[2], 0, 1.0f);
        }
        if (args.length == 4 && args[0] instanceof Integer && args[1] instanceof Integer
                && args[2] instanceof Integer && args[3] instanceof Float) {
            return validatedSpec((Integer) args[0], (Integer) args[1], (Integer) args[2], (Float) args[3]);
        }
        if (args.length == 5 && args[1] instanceof Integer && args[2] instanceof Integer
                && args[3] instanceof Integer && args[4] instanceof Integer) {
            int sarNum = (Integer) args[3];
            int sarDen = (Integer) args[4];
            float sar = (sarNum > 0 && sarDen > 0) ? ((float) sarNum / (float) sarDen) : 1.0f;
            return validatedSpec((Integer) args[1], (Integer) args[2], 0, sar);
        }
        return null;
    }

    /**
     * Field-type topology binding: searches an object's declared fields (and immediate superclass)
     * for a reference assignable to {@code targetType}.
     */
    @SuppressWarnings("unchecked")
    public static <T> T findFieldByType(Object host, Class<T> targetType) {
        if (host == null || targetType == null) {
            return null;
        }
        Class<?> cls = host.getClass();
        for (int depth = 0; depth < 3 && cls != null && cls != Object.class; depth++) {
            for (Field f : cls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (targetType.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object val = f.get(host);
                        if (val != null) {
                            return (T) val;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            cls = cls.getSuperclass();
        }
        return null;
    }

    /**
     * S3 structural fallback: probes a controller/player object for video width/height
     * via standard unobfuscated getter methods (getVideoWidth/getVideoHeight).
     */
    public static FitMath.VideoSpec probeControllerVideoSize(Object controller) {
        if (controller == null) {
            return null;
        }
        try {
            Method getW = controller.getClass().getMethod("getVideoWidth");
            Method getH = controller.getClass().getMethod("getVideoHeight");
            getW.setAccessible(true);
            getH.setAccessible(true);
            Object wObj = getW.invoke(controller);
            Object hObj = getH.invoke(controller);
            if (wObj instanceof Integer && hObj instanceof Integer) {
                return validatedSpec((Integer) wObj, (Integer) hObj, 0, 1.0f);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static FitMath.VideoSpec validatedSpec(int w, int h, int rot, float sar) {
        if (w < MIN_VIDEO_DIM || h < MIN_VIDEO_DIM || w > MAX_VIDEO_DIM || h > MAX_VIDEO_DIM) {
            return null;
        }
        return new FitMath.VideoSpec(w, h, rot, sar);
    }
}
