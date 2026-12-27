package com.bo.hyperiosnavbar;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

final class ReflectUtil {
    private ReflectUtil() {}

    static Class<?> loadClass(ClassLoader cl, String name) throws ClassNotFoundException {
        return Class.forName(name, false, cl);
    }

    static Constructor<?> findConstructor(Class<?> cls, Class<?>... params) throws NoSuchMethodException {
        Constructor<?> c = cls.getDeclaredConstructor(params);
        c.setAccessible(true);
        return c;
    }

    static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
        Class<?> cur = cls;
        while (cur != null) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        throw new NoSuchFieldException(cls.getName() + "." + name);
    }

    static Method findMethod(Class<?> cls, String name, Class<?>... params) throws NoSuchMethodException {
        Class<?> cur = cls;
        while (cur != null) {
            try {
                Method m = cur.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            }
        }
        throw new NoSuchMethodException(cls.getName() + "." + name);
    }

    static Method findMethodByName(Class<?> cls, String name, int paramCount) throws NoSuchMethodException {
        Class<?> cur = cls;
        while (cur != null) {
            for (Method m : cur.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == paramCount) {
                    m.setAccessible(true);
                    return m;
                }
            }
            cur = cur.getSuperclass();
        }
        throw new NoSuchMethodException(cls.getName() + "." + name + "/" + paramCount);
    }

    static Object getObject(Field f, Object target) throws IllegalAccessException {
        return f.get(target);
    }

    static boolean getBoolean(Field f, Object target) throws IllegalAccessException {
        return f.getBoolean(target);
    }

    static int getInt(Field f, Object target) throws IllegalAccessException {
        return f.getInt(target);
    }

    static float getFloat(Field f, Object target) throws IllegalAccessException {
        return f.getFloat(target);
    }

    static long getLong(Field f, Object target) throws IllegalAccessException {
        return f.getLong(target);
    }

    static void setBoolean(Field f, Object target, boolean value) throws IllegalAccessException {
        f.setBoolean(target, value);
    }

    static void setInt(Field f, Object target, int value) throws IllegalAccessException {
        f.setInt(target, value);
    }

    static void setFloat(Field f, Object target, float value) throws IllegalAccessException {
        f.setFloat(target, value);
    }
}
