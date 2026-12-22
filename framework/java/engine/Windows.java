// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.IWindow;
import android.view.IWindowSession;
import android.view.InputChannel;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.InputEventReceiver;
import android.view.InsetsSourceControl;
import android.view.InsetsState;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.view.WindowLayout;
import android.view.WindowManager;
import android.view.WindowManagerGlobal;
import android.view.WindowRelayoutResult;
import android.window.ClientWindowFrames;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** The window manager: where windows are, how they lie on each other, input. */
final class Windows {
    private static final class Window {
        IBinder client;
        IWindow window;
        WindowManager.LayoutParams attrs;
        Rect frame = new Rect();
        InputChannel channel;
        long receiver;
        long control;
        boolean visible;
    }

    private static final List<Window> sWindows = new ArrayList<>();
    private static final Method sInput = Native.method(InputEventReceiver.class, "dispatchInputEvent",
            int.class, InputEvent.class);
    private static int sSequence;
    /** All windows together, as a person sees them. */
    static Bitmap sPicture;

    // ---------------------------------------------------------------- IWindowManager
    static final class Manager {
        IWindowSession openSession(android.view.IWindowSessionCallback callback) {
            return Services.of(IWindowSession.class);
        }

        float getCurrentAnimatorScale() {
            return 1;
        }

        float getAnimationScale(int which) {
            return 1;
        }

        float[] getAnimationScales() {
            return new float[] {1, 1, 1};
        }

        int getInitialDisplayDensity(int display) {
            return Screen.sDensity;
        }

        int getBaseDisplayDensity(int display) {
            return Screen.sDensity;
        }
    }

    // ---------------------------------------------------------------- IWindowSession
    static final class Session {
        int addToDisplayAsUser(IWindow window, WindowManager.LayoutParams attrs, int visibility, int display,
                int user, int insets, InputChannel channel, WindowRelayoutResult result) {
            Window w = new Window();
            w.client = window.asBinder();
            w.window = window;
            w.attrs = new WindowManager.LayoutParams();
            w.attrs.copyFrom(attrs);
            w.channel = channel;
            synchronized (sWindows) {
                int at = sWindows.size();
                while (at > 0 && sWindows.get(at - 1).attrs.type > attrs.type && attrs.type < 1000) at--;
                sWindows.add(at, w);
            }
            fill(result, w, attrs, -1, -1, insets);
            return WindowManagerGlobal.ADD_FLAG_IN_TOUCH_MODE | WindowManagerGlobal.ADD_FLAG_APP_VISIBLE;
        }

        int relayout(IWindow window, WindowManager.LayoutParams attrs, int width, int height, int visibility,
                int flags, int seq, int syncSeq, WindowRelayoutResult out, SurfaceControl surface) {
            int result = 0;
            if (visibility != View.VISIBLE) {
                surface.release();
            } else if (!surface.isValid()) {
                surface.copyFrom(new SurfaceControl.Builder().setName("window").build(), "engine");
                result = WindowManagerGlobal.RELAYOUT_RES_FIRST_TIME | WindowManagerGlobal.RELAYOUT_RES_SURFACE_CHANGED;
            }
            return result | relayout2(window, attrs, width, height, visibility, flags, seq, syncSeq, surface, out);
        }

        void relayoutAsync(IWindow window, WindowManager.LayoutParams attrs, int width, int height,
                int visibility, int flags, int seq, int syncSeq) {
            relayout2(window, attrs, width, height, visibility, flags, seq, syncSeq, null, new WindowRelayoutResult());
        }

        void relayoutAsync2(IWindow window, WindowManager.LayoutParams attrs, int width, int height,
                int visibility, int flags, int seq, int syncSeq, SurfaceControl surface) {
            relayout2(window, attrs, width, height, visibility, flags, seq, syncSeq, surface, new WindowRelayoutResult());
        }

        int relayout2(IWindow window, WindowManager.LayoutParams attrs, int width, int height, int visibility,
                int flags, int seq, int syncSeq, SurfaceControl surface, WindowRelayoutResult out) {
            Window w = find(window.asBinder());
            if (w == null) return 0;
            if (attrs != null) w.attrs.copyFrom(attrs);
            w.visible = visibility == View.VISIBLE;
            if (surface != null) w.control = surface.mNativeObject;
            fill(out, w, w.attrs, width, height, -1);
            focus();
            return 0;
        }

        void remove(IBinder client) {
            synchronized (sWindows) {
                sWindows.removeIf(w -> w.client == client);
            }
            focus();
            compose();
        }

        boolean prepareFrame(IWindow window, int seq) {
            return true;
        }
    }

    private static Window find(IBinder client) {
        synchronized (sWindows) {
            for (Window w : sWindows) if (w.client == client) return w;
        }
        return null;
    }

    private static void fill(WindowRelayoutResult out, Window w, WindowManager.LayoutParams attrs, int width,
            int height, int insets) {
        Configuration config = Screen.configuration();
        Rect screen = config.windowConfiguration.getBounds();
        InsetsState state = new InsetsState();
        state.setDisplayFrame(screen);
        ClientWindowFrames frames = new ClientWindowFrames();
        new WindowLayout().computeFrames(attrs, state, new Rect(screen), screen, 1,
                width < 0 ? screen.width() : width, height < 0 ? screen.height() : height, insets, 1f, frames);
        w.frame.set(frames.frame);
        out.frames.setTo(frames);
        out.mergedConfiguration.setConfiguration(config, new Configuration());
        out.insetsState.set(state);
        out.activeControls = new InsetsSourceControl.Array();
    }

    static void setReceiver(InputChannel channel, long id) {
        synchronized (sWindows) {
            for (Window w : sWindows) if (w.channel == channel) w.receiver = id;
        }
    }

    // ---------------------------------------------------------------- picture
    static void compose() {
        List<Window> windows;
        synchronized (sWindows) {
            windows = new ArrayList<>(sWindows);
        }
        Bitmap picture = Bitmap.createBitmap(Screen.sWidth, Screen.sHeight, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(picture);
        canvas.drawColor(0xff000000);
        for (Window w : windows) {
            Bitmap content = w.visible ? Screen.content(w.control) : null;
            if (content == null) continue;
            if ((w.attrs.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
                canvas.drawColor((int) (w.attrs.dimAmount * 255) << 24);
            }
            Rect outer = w.attrs.surfaceInsets;
            canvas.drawBitmap(content, w.frame.left - outer.left, w.frame.top - outer.top, null);
        }
        canvas.setBitmap(null);
        sPicture = picture;
    }

    // ---------------------------------------------------------------- input
    private static Window sFocus;
    private static Window sTouched;
    private static long sDown;

    /** The front window has the keyboard. */
    private static void focus() {
        Window front = null;
        synchronized (sWindows) {
            for (Window w : sWindows) {
                if (w.visible && (w.attrs.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0) front = w;
            }
        }
        if (front == sFocus) return;
        send(sFocus, false);
        sFocus = front;
        send(front, true);
    }

    private static void send(Window w, boolean focus) {
        if (w == null || w.receiver == 0) return;
        Main.post(() -> {
            InputEventReceiver receiver = (InputEventReceiver) Hooks.receiver(w.receiver);
            if (receiver != null) receiver.onFocusEvent(focus);
        });
    }

    /** A finger, or the mouse with its button down.  On the main thread. */
    static void touch(int action, float x, float y) {
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) {
            sDown = now;
            sTouched = null;
            synchronized (sWindows) {
                for (Window w : sWindows) {
                    int flags = w.attrs.flags;
                    if (!w.visible || (flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) continue;
                    boolean modal = (flags & (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)) == 0;
                    if (modal || w.frame.contains((int) x, (int) y)) sTouched = w;
                }
            }
        }
        Window w = sTouched;
        if (w == null) return;
        MotionEvent event = MotionEvent.obtain(sDown, now, action, x - w.frame.left, y - w.frame.top, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        InputEventReceiver receiver = (InputEventReceiver) Hooks.receiver(w.receiver);
        if (receiver != null) Native.call(sInput, receiver, ++sSequence, event);
    }

    private Windows() {}
}
