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

    /** Lets native code of every thread call it. */
    static native void keep(Object binder);

    /** Makes it number 0 for the other processes of the app. */
    static native boolean first(Object binder);

    /** What the other end of binder knows by this number (runtime/phone.cc). */
    static native android.os.IBinder numbered(int number);

    /** The rights of an app, instead of those of the system; "kept" is one that actAs may still take. */
    static native boolean becomeApp(int user, int kept);

    /** Others see this user when this thread calls them: the one of the app, or the system, which the first process is too. */
    static native boolean actAs(int user);

    /** This thread answers calls from other processes, until the binder ends. */
    static native void serve();

    /** The same until letGo(); then native code decides how long it lives. */
    static native long hold(Object binder);

    static native void letGo(long held);

    private static final Method sNumber = method(java.io.FileDescriptor.class, "getInt$");

    /** The number of an open file, for native code. */
    static int number(java.io.FileDescriptor file) {
        return (Integer) call(sNumber, file);
    }

    /** Calls a function of one of Android's own libraries. */
    static native boolean run(String library, String function);

    /** Android's service that opens films and songs. */
    static native android.os.IBinder extractors();

    // native/sound.c
    static native long soundOpen(int file, long size, int frames, int channels, int layout, int format, int rate,
            int stream, int session, int fixed, long offset);

    static native void soundStart(long track);

    static native void soundStop(long track, boolean pause);

    static native void soundFlush(long track);

    static native void soundClose(long track);

    static native void soundVolume(int stream, float volume);

    static native boolean soundActive();

    static native int soundLate();

    // native/effects.c
    static native long effectOpen(int session, int kind);

    static native void effectClose(long effect);

    static native void effectSwitch(long effect, boolean on);

    static native void effectSet(long effect, int which, int value);
    static native void effectNumbers(long effect, int part, int side, int band, int[] values);

    static native void effectWave(long effect, byte[] to, int late, boolean full);

    static native void effectLevels(long effect, int[] to);

    static native long hearOpen(int file, long size, int frames, int channels, int format, int rate);

    static native void hearSwitch(long recorder, boolean on);

    static native void hearClose(long recorder);

    // native/camera.c
    static native long cameraOpen(int width, int height);

    static native void cameraClose(long camera);

    /** Waits for the next picture.  0 or an error number. */
    static native int cameraRead(long camera, int file);

    /** What players tell the app waits in a queue from now on (native/player.c). */
    static native boolean playerNews();

    /** {the sink, its format}, or null. */
    static native long[] sinkOpen(android.view.Surface surface, int width, int height);

    static native void sinkClose(long sink);

    /** Puts a part of the picture on a surface.  0 or an error number. */
    static native int sinkPut(long sink, long camera, double x, double y, double width, double height, boolean flip,
            long time, long patience);

    static native void sinkTurn(long sink, int degrees);

    static native int sinkPutPhoto(long sink, byte[] photo, int length, long time, long patience);

    /** A part of the picture as NV21. */
    static native void cameraCopy(long camera, double x, double y, double partWidth, double partHeight, boolean flip,
            byte[] to, int width, int height);

    /** Changes a method of a few instructions.  False: it is not as expected. */
    private static native boolean patch(long method, short[] before, short[] after, long interpreted);

    private static native void keepOriginal(long method, int place);

    /** Lets the drawing thread go on by itself.  How many places of its code that changed: one. */
    static native int early();

    /** For new code that needs the old: 0 is that of MediaPlayer.native_invoke, the others are in camera.c. */
    static void keepOriginal(Method method, int place) {
        try {
            Field pointer = java.lang.reflect.Executable.class.getDeclaredField("artMethod");
            pointer.setAccessible(true);
            keepOriginal(pointer.getLong(method), place);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The framework may be compiled; this class is not, so its methods begin in the interpreter. */
    private boolean interpreted() {
        return false;
    }

    static void patch(Method method, short[] before, short[] after) {
        try {
            Field pointer = java.lang.reflect.Executable.class.getDeclaredField("artMethod");
            pointer.setAccessible(true);
            if (!patch(pointer.getLong(method), before, after, pointer.getLong(method(Native.class, "interpreted")))) System.err.println("engine: another " + method);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A queue of pictures: {AImageReader, ANativeWindow, consumer}.  New ones go to Layers.arrived. */
    static native long[] openReader(int width, int height, long queue);

    static native void resizeReader(long[] reader, int width, int height);

    static native void closeReader(long[] reader);

    static native android.view.Surface toSurface(long window);

    /** Free memory of native code goes back to the system now. */
    static native void giveBack();

    /** What the allocator of native code holds, into Android's log. */
    static native void tellMemory();

    /** What apps are told that one with a large heap may have. */
    static native void setHeap(int megabytes);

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

    static Class<?> named(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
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
