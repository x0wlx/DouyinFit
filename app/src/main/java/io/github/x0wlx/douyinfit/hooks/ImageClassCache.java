package io.github.x0wlx.douyinfit.hooks;

import io.github.x0wlx.douyinfit.ImageGate.ImageDecision;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Optional image APIs, resolved once per runtime class (including its defining loader). */
final class ImageClassCache {
    private static final String FRESCO_SCALE = "com.facebook.drawee.drawable.ScalingUtils$ScaleType";
    private static final Object[] NO_ARGS = new Object[0];

    private final ClassLoader hostLoader;
    private final Consumer<Class<?>> onViewClass;
    private final Consumer<Method> onHierarchySetter;
    private final ConcurrentHashMap<Class<?>, ViewAccess> views = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Class<?>, HierarchyAccess> hierarchies = new ConcurrentHashMap<>();

    ImageClassCache(ClassLoader hostLoader, Consumer<Class<?>> onViewClass,
                    Consumer<Method> onHierarchySetter) {
        this.hostLoader = hostLoader;
        this.onViewClass = onViewClass;
        this.onHierarchySetter = onHierarchySetter;
    }

    ViewAccess view(Class<?> type) {
        ViewAccess cached = views.get(type);
        if (cached != null) return cached;
        ViewAccess access = ViewAccess.find(type);
        cached = views.putIfAbsent(type, access);
        if (cached != null) return cached;
        // Publish before hooking: hook registration itself may cause another lookup.
        onViewClass.accept(type);
        return access;
    }

    static Method scaleSetter(Class<?> type, Class<?> base, Class<?> scaleType)
            throws NoSuchMethodException {
        Method method = type.getMethod("setScaleType", scaleType);
        if (type != base && method.getDeclaringClass() == base) return null;
        return Modifier.isAbstract(method.getModifiers()) ? null : method;
    }

    HierarchyAccess hierarchy(Class<?> type) {
        HierarchyAccess cached = hierarchies.get(type);
        if (cached != null) return cached;
        HierarchyAccess access = findHierarchy(type);
        cached = hierarchies.putIfAbsent(type, access);
        if (cached != null) return cached;
        if (access != HierarchyAccess.NONE) onHierarchySetter.accept(access.setter);
        return access;
    }

    static final class ViewAccess {
        static final ViewAccess NONE = new ViewAccess(null);
        private final Method getter;

        private ViewAccess(Method getter) {
            this.getter = getter;
        }

        private static ViewAccess find(Class<?> type) {
            try {
                Method method = type.getMethod("getHierarchy");
                if (Modifier.isStatic(method.getModifiers()) || method.getReturnType().isPrimitive()) {
                    return NONE;
                }
                makeAccessible(method);
                return new ViewAccess(method);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return NONE;
            }
        }

        Object get(Object view) {
            if (getter == null) return null;
            try {
                return getter.invoke(view, NO_ARGS);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // A DraweeView may be in its constructor or between two bindings.
                return null;
            }
        }
    }

    static final class HierarchyAccess {
        static final HierarchyAccess NONE = new HierarchyAccess(null, null, null, null);
        private final Method getter;
        final Method setter;
        final Object crop;
        final Object fit;

        private HierarchyAccess(Method getter, Method setter, Object crop, Object fit) {
            this.getter = getter;
            this.setter = setter;
            this.crop = crop;
            this.fit = fit;
        }

        Object read(Object hierarchy) {
            if (getter == null) return null;
            try {
                return getter.invoke(hierarchy, NO_ARGS);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return null;
            }
        }

        boolean write(Object hierarchy, Object value) {
            if (setter == null || (value != crop && value != fit)) return false;
            try {
                setter.invoke(hierarchy, value);
                return true;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return false;
            }
        }

        boolean reconcile(Object hierarchy, Object current, ScaleOverride scale, ImageDecision decision) {
            Object value = scale.target(decision, current, crop, fit);
            if (value == null || !write(hierarchy, value)) return false;
            scale.committed(decision, current);
            return true;
        }
    }

    private HierarchyAccess findHierarchy(Class<?> type) {
        try {
            Method getter = type.getMethod("getActualImageScaleType");
            if (Modifier.isStatic(getter.getModifiers()) || getter.getReturnType().isPrimitive()) {
                return HierarchyAccess.NONE;
            }
            makeAccessible(getter);
            // A typed getter already identifies the exact plugin copy of ScaleType.
            HierarchyAccess access = resolve(type, getter, getter.getReturnType());
            if (access != null) return access;
            ClassLoader loader = type.getClassLoader();
            access = resolveFresco(type, getter, loader);
            if (access == null && loader != hostLoader) {
                access = resolveFresco(type, getter, hostLoader);
            }
            if (access != null) return access;
            // Some wrappers erase the getter to Object but retain a typed setter.
            for (Method method : type.getMethods()) {
                if (method.getName().equals("setActualImageScaleType") && method.getParameterCount() == 1) {
                    access = resolve(type, getter, method.getParameterTypes()[0]);
                    if (access != null) return access;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // The optional hierarchy API is absent or incomplete in this loader.
        }
        return HierarchyAccess.NONE;
    }

    private static HierarchyAccess resolveFresco(Class<?> type, Method getter, ClassLoader loader) {
        if (loader == null) return null;
        try {
            return resolve(type, getter, Class.forName(FRESCO_SCALE, false, loader));
        } catch (ClassNotFoundException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static HierarchyAccess resolve(Class<?> type, Method getter, Class<?> scale) {
        if (!getter.getReturnType().isAssignableFrom(scale)) return null;
        try {
            Method setter = type.getMethod("setActualImageScaleType", scale);
            if (Modifier.isStatic(setter.getModifiers()) || Modifier.isAbstract(setter.getModifiers())) {
                return null;
            }
            makeAccessible(setter);
            Object crop = constant(scale, "CENTER_CROP");
            Object fit = constant(scale, "FIT_CENTER");
            if (!scale.isInstance(crop) || !scale.isInstance(fit) || crop == fit) return null;
            return new HierarchyAccess(getter, setter, crop, fit);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static Object constant(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getField(name);
        if (!Modifier.isStatic(field.getModifiers())) return null;
        if (!Modifier.isPublic(field.getDeclaringClass().getModifiers())) field.setAccessible(true);
        return field.get(null);
    }

    private static void makeAccessible(Method method) {
        if (!Modifier.isPublic(method.getDeclaringClass().getModifiers())) method.setAccessible(true);
    }
}
