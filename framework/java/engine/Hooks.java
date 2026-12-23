// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Handler;
import android.view.DisplayEventReceiver;
import android.view.InputChannel;
import android.view.Surface;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/** Native methods of the framework that the engine does.  Called by engine.c. */
final class Hooks {
    private static final long FRAME = 16666666;
    private static final Map<Long, WeakReference<?>> sReceivers = new HashMap<>();
    private static long sNext = 0x100000;
    private static Handler sMain;
    private static Method sDispatch;
    private static int sFrame;

    static void install() {
        sMain = new Handler(android.os.Looper.getMainLooper());
        sDispatch = Native.method(DisplayEventReceiver.class, "dispatchVsync", long.class, long.class, int.class);
        // It writes over the command line of a process that the zygote started.
        Native.replaceSome(android.os.Process.class, Map.of("setArgV0Native", "Zero"));
        // Pictures in the memory of a graphics card, which a phone's driver makes.
        Native.replaceSome(android.graphics.HardwareRenderer.class, Map.of("preInitBufferAllocator", "Zero"));
        // A web page is drawn in the process of the app: "return true" becomes "return false".
        Native.patch(Native.method(android.webkit.WebViewDelegate.class, "isMultiProcessEnabled"),
                new short[] {0x1012, 0x000F}, new short[] {0x0012, 0x000F});
        // The way that Inputs reads the map loses its type, and then text fields take nothing.
        Native.replaceSome(android.view.KeyCharacterMap.class, Map.of("nativeGetKeyboardType", "FullKeyboard"));
        Native.replaceAll(android.view.SurfaceControl.class, Map.of(
                "nativeCreate", "NewId", "nativeCopyFromSurfaceControl", "First",
                "nativeMirrorSurface", "NewId", "nativeCreateTransaction", "NewId"));
        Native.replaceAll(android.graphics.BLASTBufferQueue.class, Map.of(
                "nativeCreate", "NewId", "nativeGetSurface", "queueSurface",
                "nativeUpdate", "queueUpdate", "nativeIsSameSurfaceControl", "queueIsSame"));
        Native.replaceAll(DisplayEventReceiver.class, Map.of(
                "nativeInit", "frameReceiver", "nativeScheduleVsync", "scheduleFrame",
                "nativeGetLatestVsyncEventData", "latestFrame"));
        Native.replaceAll(android.view.InputEventReceiver.class, Map.of(
                "nativeInit", "inputReceiver", "nativeDispose", "inputDisposed"));
        Native.replaceAll(InputChannel.class, Map.of("nativeIsValid", "One", "nativeDup", "NewId"));
        // A computer has no sensors that a phone's app would want.
        Native.replaceAll(android.hardware.SystemSensorManager.class, Map.of("nativeCreate", "NewId"));
        // TODO: surfaces that are not made for a window, as of a TextureView.
        Native.replaceAll(Surface.class, Map.of(
                "nativeLockCanvas", "lockCanvas", "nativeUnlockCanvasAndPost", "unlockCanvas",
                "nativeIsValid", "One", "nativeGetWidth", "surfaceWidth", "nativeGetHeight", "surfaceHeight"));
    }

    private static synchronized long remember(WeakReference<?> receiver) {
        sNext += 16;
        sReceivers.put(sNext, receiver);
        return sNext;
    }

    static synchronized Object receiver(long id) {
        WeakReference<?> receiver = sReceivers.get(id);
        return receiver == null ? null : receiver.get();
    }

    static long lockCanvas(long surface, Canvas canvas, Rect dirty) {
        return Screen.lock(surface, canvas, dirty);
    }

    static void unlockCanvas(long surface, Canvas canvas) {
        Screen.unlock(surface, canvas);
    }

    static int surfaceWidth(long surface) {
        return Screen.buffer(surface).width;
    }

    static int surfaceHeight(long surface) {
        return Screen.buffer(surface).height;
    }

    static Surface queueSurface(long queue, boolean handle) {
        return Screen.surface(queue);
    }

    static void queueUpdate(long queue, long control, long width, long height, int format) {
        Screen.resize(queue, control, (int) width, (int) height);
    }

    static boolean queueIsSame(long queue, long control) {
        return Screen.buffer(queue).control == control;
    }

    static long frameReceiver(WeakReference<?> receiver) {
        return remember(receiver);
    }

    static void scheduleFrame(long id) {
        long now = System.nanoTime();
        long next = (now / FRAME + 1) * FRAME;
        android.os.Message message = android.os.Message.obtain(sMain, () -> {
            DisplayEventReceiver receiver = (DisplayEventReceiver) receiver(id);
            if (receiver != null) Native.call(sDispatch, receiver, next, 0L, ++sFrame);
        });
        message.setAsynchronous(true);  // frames do not wait behind a layout barrier
        sMain.sendMessageAtTime(message, next / 1000000);
    }

    static Object latestFrame(long id) {
        return Native.make(DisplayEventReceiver.VsyncEventData.class);
    }

    static long inputReceiver(WeakReference<?> receiver, InputChannel channel) {
        long id = remember(receiver);
        Windows.setReceiver(channel, id);
        return id;
    }

    static synchronized void inputDisposed(long id) {
        sReceivers.remove(id);
    }

    private Hooks() {}
}
