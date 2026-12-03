package io.github.znbaboy.recentsgrabber;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Small reflection helpers for reaching into the launcher. The modern Xposed API (102) has no
 * XposedHelpers, and a module targeting it may not call the legacy one.
 */
final class Ref {

    private static final ConcurrentHashMap<String, Method> sMethods = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Field> sFields = new ConcurrentHashMap<>();

    private Ref() { }

    static Class<?> findClass(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Calls a method by name (any visibility, declared here or in a superclass). */
    static Object call(Object obj, String name, Object... args) {
        Method m = method(obj.getClass(), name, args);
        try {
            return m.invoke(obj, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable c = e.getCause();
            throw c instanceof RuntimeException ? (RuntimeException) c : new RuntimeException(c);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static Object get(Object obj, String name) {
        try {
            return field(obj.getClass(), name).get(obj);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static int getInt(Object obj, String name) {
        return ((Number) get(obj, name)).intValue();
    }

    static boolean getBool(Object obj, String name) {
        return (Boolean) get(obj, name);
    }

    /** The enclosing instance of an inner-class object. */
    static Object outer(Object inner) {
        return get(inner, "this$0");
    }

    private static Method method(Class<?> cls, String name, Object[] args) {
        String key = cls.getName() + '#' + name + '/' + args.length;
        Method cached = sMethods.get(key);
        if (cached != null) return cached;
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
                if (!matches(m.getParameterTypes(), args)) continue;
                m.setAccessible(true);
                sMethods.put(key, m);
                return m;
            }
        }
        throw new NoSuchMethodError(cls.getName() + "#" + name);
    }

    private static Field field(Class<?> cls, String name) {
        String key = cls.getName() + '#' + name;
        Field cached = sFields.get(key);
        if (cached != null) return cached;
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                sFields.put(key, f);
                return f;
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldError(cls.getName() + "#" + name);
    }

    private static boolean matches(Class<?>[] types, Object[] args) {
        for (int i = 0; i < types.length; i++) {
            Object a = args[i];
            Class<?> t = box(types[i]);
            if (a == null ? types[i].isPrimitive() : !t.isInstance(a)) return false;
        }
        return true;
    }

    private static Class<?> box(Class<?> t) {
        if (!t.isPrimitive()) return t;
        if (t == int.class) return Integer.class;
        if (t == boolean.class) return Boolean.class;
        if (t == long.class) return Long.class;
        if (t == float.class) return Float.class;
        if (t == double.class) return Double.class;
        if (t == short.class) return Short.class;
        if (t == byte.class) return Byte.class;
        return Character.class;
    }
}
