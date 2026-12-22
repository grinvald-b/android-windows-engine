// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;

import libcore.util.NativeAllocationRegistry;

/** The native code of the engine, and access to private parts of Android. */
final class Native {
    static native int start();

    /** A native function that frees nothing. */
    private static native long nothing();

    static native void replace(Class<?> where, String name, String signature, String function);

    /** Gives every native method of a class new code: by name, or else "Zero". */
    static void replaceAll(Class<?> where, Map<String, String> functions) {
        replace(where, functions, true);
        forgetFree(where);
        for (Class<?> inner : where.getDeclaredClasses()) forgetFree(inner);
    }

    /**
     * The classes were ready before their native methods changed, so they hold
     * the functions that free real native objects.  Ours are only numbers.
     */
    private static void forgetFree(Class<?> where) {
        for (Field field : where.getDeclaredFields()) {
            if (field.getType() != NativeAllocationRegistry.class || !Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            try {
                Object registry = field.get(null);
                if (registry != null) field(NativeAllocationRegistry.class, "freeFunction").setLong(registry, nothing());
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Gives some native methods of a class new code. */
    static void replaceSome(Class<?> where, Map<String, String> functions) {
        replace(where, functions, false);
    }

    private static void replace(Class<?> where, Map<String, String> functions, boolean all) {
        for (Method method : where.getDeclaredMethods()) {
            if (!Modifier.isNative(method.getModifiers())) continue;
            if (!all && !functions.containsKey(method.getName())) continue;
            StringBuilder signature = new StringBuilder("(");
            for (Class<?> type : method.getParameterTypes()) signature.append(type.descriptorString());
            signature.append(')').append(method.getReturnType().descriptorString());
            String function = functions.get(method.getName());
            if (function == null) function = method.getName().endsWith("Finalizer") ? "Finalizer" : "Zero";
            replace(where, method.getName(), signature.toString(), function);
        }
    }

    static Field field(Class<?> where, String name) {
        try {
            Field field = where.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static Method method(Class<?> where, String name, Class<?>... types) {
        try {
            Method method = where.getDeclaredMethod(name, types);
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static <T> T make(Class<T> what, Object... values) {
        for (Constructor<?> c : what.getDeclaredConstructors()) {
            if (c.getParameterCount() != values.length) continue;
            try {
                c.setAccessible(true);
                return what.cast(c.newInstance(values));
            } catch (IllegalArgumentException e) {
                continue;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalStateException("no constructor of " + what);
    }

    static Object call(Method method, Object target, Object... values) {
        try {
            return method.invoke(target, values);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private Native() {}
}
