// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;

/** The native code of the engine, and access to private parts of Android. */
final class Native {
    static native int start();

    private static native void serviceManager(Object binder);

    /** What native code asks for services, as Java code asks Services. */
    static void setServiceManager(android.os.IBinder binder) {
        serviceManager(binder);
    }

    /** Changes a method of a few instructions.  False: it is not as expected. */
    private static native boolean patch(long method, short[] before, short[] after);

    static void patch(Method method, short[] before, short[] after) {
        try {
            Field pointer = java.lang.reflect.Executable.class.getDeclaredField("artMethod");
            pointer.setAccessible(true);
            if (!patch(pointer.getLong(method), before, after)) System.err.println("engine: another " + method);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static native void replace(Class<?> where, String name, String signature, String function);

    /** Gives every native method of a class new code: by name, or else "Zero". */
    static void replaceAll(Class<?> where, Map<String, String> functions) {
        replace(where, functions, true);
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

    static void setStatic(Class<?> where, String name, Object value) {
        try {
            field(where, name).set(null, value);
        } catch (IllegalAccessException e) {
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
