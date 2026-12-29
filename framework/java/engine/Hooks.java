// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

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
        Native.replaceSome(android.os.Process.class, Map.of("setArgV0Native", "setArgV0",
                "sendSignal", "sendSignal", "sendSignalQuiet", "sendSignal"));
        // (What ActivityManager.getLargeMemoryClass() reads is of a computer with enough memory.)
        int most = (int) (Runtime.getRuntime().maxMemory() >> 20);
        if (most < android.app.ActivityManager.staticGetLargeMemoryClass()) {
            Native.setHeap(most);
            Native.replace(android.os.SystemProperties.class, "native_get", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", "getProperty");
        }
        OldCamera.install();
        Runtime.getRuntime().addShutdownHook(new Thread(Activities::ending));
        // Pictures in the memory of a graphics card, which a phone's driver makes.  The renderer
        // draws to the Surface of a window like to any other: it does not know the numbers
        // that SurfaceControl and BLASTBufferQueue have here.
        Map<String, String> renderer = new HashMap<>();
        for (String name : new String[] {"preInitBufferAllocator", "nSetSurfaceControl", "nSetBLASTBufferQueue",
                "nSetCornerRadiiCallback", "nSetWaitForBufferReleaseCallback", "nSetASurfaceTransactionCallback",
                "nSetPrepareSurfaceControlForWebviewCallback", "nSyncNextTransaction", "nMergeWithNextTransaction",
                "nApplyPendingTransactions", "nClearSyncTransaction", "nUpdateRenderTargetSize"}) {
            renderer.put(name, "Zero");
        }
        renderer.put("nGatherPendingTransactions", "queueChanges");
        Native.replaceSome(android.graphics.HardwareRenderer.class, renderer);
        // A web page is drawn in the process of the app: "return true" becomes "return false".
        Native.patch(Native.method(android.webkit.WebViewDelegate.class, "isMultiProcessEnabled"),
                new short[] {0x1012, 0x000F}, new short[] {0x0012, 0x000F});
        // The way that Inputs reads the map loses its type, and then text fields take nothing.
        Native.replaceSome(android.view.KeyCharacterMap.class, Map.of("nativeGetKeyboardType", "FullKeyboard"));
        Native.replaceAll(android.view.SurfaceControl.class, Map.ofEntries(
                Map.entry("nativeCreate", "layerCreate"), Map.entry("nativeCopyFromSurfaceControl", "layerCopy"),
                Map.entry("nativeMirrorSurface", "layerMirror"), Map.entry("nativeCreateTransaction", "NewId"),
                Map.entry("nativeSetLayer", "layerOrder"), Map.entry("nativeSetRelativeLayer", "layerBeside"),
                Map.entry("nativeSetPosition", "layerPlace"),
                Map.entry("nativeSetScale", "layerScale"), Map.entry("nativeSetMatrix", "layerMatrix"),
                Map.entry("nativeSetAlpha", "layerAlpha"), Map.entry("nativeSetFlags", "layerFlags"),
                Map.entry("nativeSetWindowCrop", "layerWindowCrop"), Map.entry("nativeSetCrop", "layerCrop"),
                Map.entry("nativeSetColor", "layerColor"), Map.entry("nativeReparent", "layerParent")));
        Native.replaceAll(android.graphics.BLASTBufferQueue.class, Map.of(
                "nativeCreate", "queueCreate", "nativeDestroy", "queueDestroy", "nativeGetSurface", "queueSurface",
                "nativeUpdate", "queueUpdate", "nativeIsSameSurfaceControl", "queueIsSame",
                "nativeGatherPendingTransactions", "queueChanges"));
        Native.replaceSome(Native.named("java.lang.UNIXProcess"), Map.of("forkAndExec", "startProcess"));
        Native.replaceSome(Surface.class, Map.of("nativeGetFromBlastBufferQueue", "queueWindow",
                "nativeCreateFromSurfaceControl", "Zero", "nativeGetFromSurfaceControl", "Zero"));
        Native.replaceAll(DisplayEventReceiver.class, Map.of(
                "nativeInit", "frameReceiver", "nativeScheduleVsync", "scheduleFrame",
                "nativeGetLatestVsyncEventData", "latestFrame"));
        Native.replaceAll(android.view.InputEventReceiver.class, Map.of(
                "nativeInit", "inputReceiver", "nativeDispose", "inputDisposed",
                "nativeGetFrameMetricsObserver", "frameObserver"));
        Native.replaceAll(InputChannel.class, Map.of("nativeIsValid", "One", "nativeDup", "NewId"));
        // A computer has no sensors that a phone's app would want.
        Native.replaceAll(android.hardware.SystemSensorManager.class, Map.of("nativeCreate", "NewId"));
    }

    /** The app is about to end its own process. */
    static void ending() {
        Activities.ending();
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
        // Not a part of a millisecond before its time: what is asked for then would be this same frame again.
        sMain.sendMessageAtTime(message, (next + 999_999) / 1_000_000);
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

    private static android.graphics.HardwareRendererObserver sObserver;

    /** The renderer wants to tell each window when its pictures were seen.  Nobody asks, and nothing is told. */
    static synchronized long frameObserver(long id) {
        if (sObserver == null) {
            sObserver = new android.graphics.HardwareRendererObserver(dropped -> {}, new long[32], sMain, true);
        }
        return (long) Native.call(Native.method(android.graphics.HardwareRendererObserver.class, "getNativeInstance"),
                sObserver);
    }

    private Hooks() {}
}
