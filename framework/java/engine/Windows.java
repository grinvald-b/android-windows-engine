// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.IWindow;
import android.view.IWindowSession;
import android.view.InputChannel;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.InputEventReceiver;
import android.view.InsetsSource;
import android.view.InsetsSourceControl;
import android.view.InsetsState;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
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
    static final class Window {
        IBinder client;
        IWindow window;
        WindowManager.LayoutParams attrs;
        Rect frame = new Rect();
        InputChannel channel;
        long receiver;
        long control;
        boolean visible;
        int width = -1, height = -1;  // what it asked for
        int place;  // that of its activity: those of a later one are over it

        Rect room;  // of a wallpaper: the screen that it is for
        boolean keys;  // of the keyboard that this app is for another one (Keyboards.java): it is in no window of Windows here
        int types = WindowInsets.Type.defaultVisible();  // what it wants to see around it

        /** The wallpaper that this app draws for the home screen.  It is in no window of Windows here (Walls.java). */
        boolean wall() {
            return attrs.type == WindowManager.LayoutParams.TYPE_WALLPAPER;
        }

        /** It wants to have the wallpaper under it. */
        boolean over() {
            return visible && (attrs.flags & WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER) != 0;
        }
    }

    static final List<Window> sWindows = new ArrayList<>();
    private static final Method sInput = Native.method(InputEventReceiver.class, "dispatchInputEvent",
            int.class, InputEvent.class);
    private static int sSequence;
    /** All windows together, as a person sees them. */
    static Bitmap sPicture;

    /** Whether there is more than one colour in the picture, as pictures.ps1 asks too. */
    static boolean showsSomething() {
        int[] all;
        synchronized (Layers.class) {
            if (sPicture == null) return false;
            all = new int[sPicture.getWidth() * sPicture.getHeight()];
            sPicture.getPixels(all, 0, sPicture.getWidth(), 0, 0, sPicture.getWidth(), sPicture.getHeight());
        }
        int one = 0, votes = 0, other = 0;
        for (int p : all) {  // what is more than half of it
            if (votes == 0) one = p;
            votes += p == one ? 1 : -1;
        }
        for (int p : all) {
            if (p != one) other++;
        }
        return other > all.length / 5000;
    }

    /** How long what moves takes; 0 if the person wants no movement. */
    static float moves() {
        try {
            return Math.max(0, Math.min(10, Float.parseFloat(String.valueOf(Store.get("global", "animator_duration_scale")))));
        } catch (NumberFormatException e) {
            return 1;  // (as it is before anybody has changed it)
        }
    }

    // ---------------------------------------------------------------- IWindowManager
    static final class Manager {
        IWindowSession openSession(android.view.IWindowSessionCallback callback) {
            return Services.of(IWindowSession.class);
        }

        float getCurrentAnimatorScale() {
            return moves();
        }

        float getAnimationScale(int which) {
            return moves();
        }

        float[] getAnimationScales() {
            return new float[] {moves(), moves(), moves()};
        }

        int getInitialDisplayDensity(int display) {
            return Screen.sDensity;
        }

        int getBaseDisplayDensity(int display) {
            return Screen.sDensity;
        }

        // A window that belongs to no activity, such as a keyboard or one over other apps, has a context of its own
        // (android.window.WindowContext).  It hears here what the screen is like; without an answer it counts as refused.
        android.window.WindowContextInfo attachWindowContextToDisplayArea(android.app.IApplicationThread app, IBinder context, int type, int display, android.os.Bundle options) {
            return joins(context);
        }

        android.window.WindowContextInfo attachWindowContextToDisplayContent(android.app.IApplicationThread app, IBinder context, int display) {
            return joins(context);
        }

        android.window.WindowContextInfo attachWindowContextToWindowToken(android.app.IApplicationThread app, IBinder context, IBinder token) {
            return joins(context);
        }

        boolean reparentWindowContextToDisplayArea(android.app.IApplicationThread app, IBinder context, int display) {
            return display == android.view.Display.DEFAULT_DISPLAY;
        }

        void detachWindowContext(IBinder context) {
            synchronized (sContexts) {
                sContexts.remove(context);
            }
        }

        private android.window.WindowContextInfo joins(IBinder context) {
            synchronized (sContexts) {
                sContexts.add(context);
            }
            return screen();
        }

        int getImeDisplayId() {
            return android.view.Display.DEFAULT_DISPLAY;
        }

        /** Going back is a key and a movement here, and no row of buttons over the app. */
        boolean hasNavigationBar(int display) {
            return false;
        }
    }

    private static final java.util.Set<IBinder> sContexts = new java.util.HashSet<>();

    private static android.window.WindowContextInfo screen() {
        return new android.window.WindowContextInfo(Screen.configuration(), android.view.Display.DEFAULT_DISPLAY);
    }

    /** Tells the contexts of windows without an activity what the screen is like now. */
    static void tellContexts() {
        List<IBinder> contexts;
        synchronized (sContexts) {
            contexts = new ArrayList<>(sContexts);
        }
        for (IBinder one : contexts) android.window.WindowTokenClientController.getInstance().onWindowContextInfoChanged(one, screen());
    }

    // ---------------------------------------------------------------- IWindowSession
    static final class Session {
        /** As a wallpaper adds its window. */
        int addToDisplay(IWindow window, WindowManager.LayoutParams attrs, int visibility, int display, int insets,
                InputChannel channel, WindowRelayoutResult result) {
            return addToDisplayAsUser(window, attrs, visibility, display, 0, insets, channel, result);
        }

        int addToDisplayAsUser(IWindow window, WindowManager.LayoutParams attrs, int visibility, int display,
                int user, int insets, InputChannel channel, WindowRelayoutResult result) {
            Window w = new Window();
            w.client = window.asBinder();
            w.window = window;
            w.attrs = new WindowManager.LayoutParams();
            w.attrs.copyFrom(attrs);
            w.channel = channel;
            synchronized (sWindows) {
                w.place = place(attrs.token);
                w.keys = attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD || attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD_DIALOG;
                for (Window parent : sWindows) w.keys |= parent.keys && parent.client == attrs.token;
                int at = sWindows.size();
                // A dialog of a screen that another one covers is covered too, also if it comes only now.
                for (; at > 0; at--) {
                    Window under = sWindows.get(at - 1);
                    if (under.place < w.place || under.place == w.place && (attrs.type >= 1000 || under.attrs.type <= attrs.type)) break;
                }
                sWindows.add(at, w);
            }
            if (attrs.type == WindowManager.LayoutParams.TYPE_QS_DIALOG) Tiles.dialog(true);
            fill(result, w, attrs, -1, -1, insets);
            return WindowManagerGlobal.ADD_FLAG_IN_TOUCH_MODE | WindowManagerGlobal.ADD_FLAG_APP_VISIBLE;
        }

        int relayout(IWindow window, WindowManager.LayoutParams attrs, int width, int height, int visibility,
                int flags, int seq, int syncSeq, WindowRelayoutResult out, SurfaceControl surface) {
            int result = 0;
            if (visibility != View.VISIBLE) {
                surface.release();
            } else if (!surface.isValid()) {
                SurfaceControl made = new SurfaceControl.Builder().setName("window").build();
                surface.copyFrom(made, "engine");
                made.release();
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
            w.width = width;
            w.height = height;
            if (surface != null && surface.isValid()) show(w, surface.mNativeObject);
            fill(out, w, w.attrs, width, height, -1);
            focus();
            return 0;
        }

        /** The last picture of a window stays until it has a new layer or is gone, whatever the app releases. */
        private static void show(Window w, long control) {
            if (w.control == control) return;
            Layers.hold(control);
            Layers.letGo(w.control);
            w.control = control;
        }

        void remove(IBinder client) {
            Window w = find(client);
            synchronized (sWindows) {
                sWindows.remove(w);
            }
            if (w != null) show(w, 0);
            if (w != null && w.attrs.type == WindowManager.LayoutParams.TYPE_QS_DIALOG) Tiles.dialog(false);
            Drags.gone(client);
            focus();
            compose();
        }

        /** What the app wants to see around its window.  Of that there is only the keyboard. */
        void updateRequestedVisibleTypes(IWindow window, int types, android.view.inputmethod.ImeTracker.Token about) {
            Window w = find(window.asBinder());
            if (w == null) return;
            w.types = types;
            if (w == sFocus) Keyboards.types(wantsKeys(w));
        }

        /** How much of its window a keyboard needs, and which part is to be touched. */
        void setInsets(IWindow window, int touchable, Rect content, Rect visible, Region region) {
            Window w = find(window.asBinder());
            if (w == null || !w.keys || w.attrs.type != WindowManager.LayoutParams.TYPE_INPUT_METHOD) return;
            Region all = new Region();
            if (touchable == ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION) {
                all.set(region);
                all.translate(w.frame.left, w.frame.top);
            } else {
                int top = touchable == ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_CONTENT ? content.top
                        : touchable == ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_VISIBLE ? visible.top : 0;
                all.set(w.frame.left, w.frame.top + top, w.frame.right, w.frame.bottom);
            }
            Keyboards.place(w.frame.top + content.top, all);
        }

        IBinder performDrag(IWindow window, int flags, SurfaceControl surface, int source, int device, int pointer, float x, float y,
                float thumbX, float thumbY, android.content.ClipData data) {
            return Drags.begin(surface, flags, thumbX, thumbY, data);
        }

        void reportDropResult(IWindow window, boolean taken) {
            Drags.answered(window.asBinder(), taken);
        }

        void cancelDragAndDrop(IBinder token, boolean quick) {
            Drags.cancel(token);
        }

        void dragRecipientEntered(IWindow window) {}

        void dragRecipientExited(IWindow window) {}

        boolean prepareFrame(IWindow window, int seq) {
            return true;
        }
    }

    /** The place of the activity that this window is of, itself or through its parent.  What belongs to none is over all. */
    private static int place(IBinder token) {
        if (token instanceof Activities.Token) return ((Activities.Token) token).number;
        for (Window w : sWindows) if (w.client == token) return w.place;
        return Integer.MAX_VALUE;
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
        Rect room = w.wall() ? Walls.place() : w.keys ? Keyboards.room() : null;
        if (room != null) {  // (as large as the home screen, or the app that it types for, whatever the window of this app is)
            screen = w.room = room;
            config.windowConfiguration.setBounds(screen);
            config.windowConfiguration.setAppBounds(screen);
            config.windowConfiguration.setMaxBounds(screen);
        }
        InsetsState state = new InsetsState();
        state.setDisplayFrame(screen);
        int top = w.wall() || w.keys ? 0 : Keyboards.top();
        if (top > 0) {
            InsetsSource keyboard = new InsetsSource(InsetsSource.ID_IME, WindowInsets.Type.ime());
            keyboard.setFrame(new Rect(0, top, screen.width(), screen.height()));
            keyboard.setVisible(true);
            state.addSource(keyboard);
        }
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
        synchronized (Layers.class) {
            boolean walls = false;
            for (Window w : windows) {
                if (!w.wall()) continue;
                walls = true;
                if (w.visible && w.control != 0) Walls.put(w.control, w.room, w.frame, w.width, w.height);
            }
            if (keys(windows)) walls = true;
            if (walls) {
                windows.removeIf(w -> w.keys);
                windows.removeIf(Window::wall);
                if (windows.isEmpty() && !Desktop.there()) return;
            }
            // After a change of size, the old picture stays until the windows have the new one.
            for (Window w : windows) {
                Bitmap content = w.visible ? Layers.content(w.control) : null;
                Rect outer = w.attrs.surfaceInsets;
                if (content != null && SystemClock.uptimeMillis() - sResized < 700
                        && (content.getWidth() != w.frame.width() + outer.left + outer.right
                        || content.getHeight() != w.frame.height() + outer.top + outer.bottom)) return;
            }
            Bitmap picture = sPicture;
            if (picture == null || picture.getWidth() != Screen.sWidth || picture.getHeight() != Screen.sHeight) {
                picture = Bitmap.createBitmap(Screen.sWidth, Screen.sHeight, Bitmap.Config.ARGB_8888);
            }
            Canvas canvas = new Canvas(picture);
            canvas.drawColor(0xff000000);
            boolean under = false;  // the wallpaper is there already
            for (Window w : windows) {
                if (!under && w.over()) {
                    Walls.draw(canvas);
                    under = true;
                }
                if (!w.visible || Layers.content(w.control) == null) continue;
                if ((w.attrs.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
                    canvas.drawColor((int) (w.attrs.dimAmount * 255) << 24);
                }
                Rect outer = w.attrs.surfaceInsets;
                canvas.save();
                canvas.translate(w.frame.left - outer.left, w.frame.top - outer.top);
                Layers.draw(canvas, w.control, true);
                canvas.restore();
            }
            Keyboards.draw(canvas);
            Drags.draw(canvas);
            Pip.draw(canvas);
            canvas.setBitmap(null);
            sPicture = picture;
            Desktop.show(picture);
        }
    }

    /** The windows of the keyboard that this app is go to the app that the person types in.  Whether there are some. */
    private static boolean keys(List<Window> windows) {
        Bitmap picture = null;
        boolean any = false, due = false;
        for (Window w : windows) {
            if (!w.keys) continue;
            if (!any) due = Keyboards.due();
            any = true;
            if (!due || !w.visible || w.room == null || Layers.content(w.control) == null) continue;
            if (picture == null) picture = Bitmap.createBitmap(w.room.width(), w.room.height(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(picture);
            Rect outer = w.attrs.surfaceInsets;
            canvas.translate(w.frame.left - outer.left, w.frame.top - outer.top);
            Layers.draw(canvas, w.control, true);
        }
        if (picture != null) Keyboards.put(picture);
        return any;
    }

    private static long sResized;

    static void resized() {
        Keyboards.resized();
        sResized = SystemClock.uptimeMillis();
        Main.handler().postDelayed(Windows::compose, 750);
    }

    /** Tells every window its new place. */
    static void tellSize() {
        List<Window> windows;
        synchronized (sWindows) {
            windows = new ArrayList<>(sWindows);
        }
        for (Window w : windows) {
            WindowRelayoutResult result = new WindowRelayoutResult();
            fill(result, w, w.attrs, w.width, w.height, -1);
            try {
                w.window.resized(result, true, false, android.view.Display.DEFAULT_DISPLAY, false, false);
            } catch (Exception e) {
                throw new IllegalStateException(e);  // it is in this process
            }
        }
    }

    // ---------------------------------------------------------------- input
    private static Window sFocus;
    private static boolean sSecret;  // one of them is not for pictures of the screen, and all are one window of Windows
    private static Window sTouched;
    private static long sDown;

    /** The front window has the keyboard. */
    private static void focus() {
        Window front = null;
        boolean wall = false;
        synchronized (sWindows) {
            for (Window w : sWindows) wall |= w.over();
            boolean secret = false;
            for (Window w : sWindows) secret |= w.visible && (w.attrs.flags & WindowManager.LayoutParams.FLAG_SECURE) != 0;
            if (secret != sSecret) Desktop.secret(sSecret = secret);
            boolean stays = false;
            for (Window w : sWindows) stays |= w.visible && (w.attrs.flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0;
            Desktop.awake(2, stays);
            if (sActive) for (Window w : sWindows) {
                if (w.visible && !w.keys && (w.attrs.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0) front = w;
            }
        }
        Walls.look(wall);
        if (front == sFocus) return;
        send(sFocus, false);
        sFocus = front;
        send(front, true);
        Keyboards.types(wantsKeys(front));
    }

    private static boolean wantsKeys(Window w) {
        return w != null && (w.types & WindowInsets.Type.ime()) != 0;
    }

    private static void send(Window w, boolean focus) {
        if (w == null || w.receiver == 0) return;
        Main.post(() -> {
            InputEventReceiver receiver = (InputEventReceiver) Hooks.receiver(w.receiver);
            if (receiver != null) receiver.onFocusEvent(focus);
        });
    }

    static boolean active() {
        return sActive;
    }

    /** Whether the person works with this window of Windows, or with another. */
    static void activate(boolean active) {
        sActive = active;
        Front.active(active);
        Tabs.active(active);
        if (Activities.sThis != null) Activities.sThis.active(active);
        focus();
        if (active) Look.refresh();
    }

    private static boolean sActive = true;

    /** Where the finger is that touches a window of this app, or null. */
    static android.graphics.PointF finger() {
        return sTouched == null ? null : new android.graphics.PointF(sLastX, sLastY);
    }

    private static float sLastX, sLastY;

    /** The window loses the finger to something else, and hears that. */
    static void loses() {
        Window w = sTouched;
        sTouched = null;
        sFingers.clear();
        if (w == null) return;
        MotionEvent event = MotionEvent.obtain(sDown, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, sLastX - w.frame.left, sLastY - w.frame.top, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        dispatch(w, event);
    }

    static Window under(float x, float y) {
        return under(x, y, false);
    }

    private static Window under(float x, float y, boolean keys) {
        Window found = null;
        synchronized (sWindows) {
            for (Window w : sWindows) {
                int flags = w.attrs.flags;
                if (!w.visible || w.wall() || w.keys != keys || (flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) continue;
                boolean modal = (flags & (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)) == 0;
                if (modal || w.frame.contains((int) x, (int) y)) found = w;
            }
        }
        return found;
    }

    private static void dispatch(Window w, InputEvent event) {
        InputEventReceiver receiver = w == null ? null : (InputEventReceiver) Hooks.receiver(w.receiver);
        if (receiver != null) Native.call(sInput, receiver, ++sSequence, event);
    }

    /** A finger, or the mouse with its button down.  On the main thread. */
    static void touch(int action, float x, float y, long time) {
        if (Pip.touch(action, x, y) || Drags.touch(action, x, y)) return;
        sLastX = x;
        sLastY = y;
        if (action == MotionEvent.ACTION_DOWN) {
            sDown = time;
            sTouched = null;
        }
        if (Keyboards.touch(action, x, y, sDown, time)) return;
        if (action == MotionEvent.ACTION_DOWN) sTouched = under(x, y);
        Window w = sTouched;
        if (w == null) return;
        if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_DOWN) sTouched = null;
        MotionEvent event = MotionEvent.obtain(sDown, time, action, x - w.frame.left, y - w.frame.top, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        if (w.over()) Walls.touched(event);
        dispatch(w, event);
    }

    /** A finger on a screen of Windows, or one of a pinch. */
    private static final class Finger {
        final int number, id;
        float x, y;

        Finger(int number, int id) {
            this.number = number;
            this.id = id;
        }
    }

    private static final List<Finger> sFingers = new ArrayList<>();  // by their id in Android, which begins with 0

    private static void fingers(int action, long time) {
        Window w = sTouched;
        if (w == null) return;
        int count = sFingers.size();
        MotionEvent.PointerProperties[] names = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] places = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            Finger one = sFingers.get(i);
            names[i] = new MotionEvent.PointerProperties();
            names[i].id = one.id;
            names[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            places[i] = new MotionEvent.PointerCoords();
            places[i].x = one.x - w.frame.left;
            places[i].y = one.y - w.frame.top;
            places[i].pressure = places[i].size = 1;
        }
        MotionEvent event = MotionEvent.obtain(sDown, time, action, count, names, places, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        if (w.over()) Walls.touched(event);
        dispatch(w, event);
    }

    /** One of several fingers.  The first says which window has them all, as on a phone.  On the main thread. */
    static void finger(int action, int number, float x, float y, long time) {
        if (Drags.touch(action, x, y)) return;
        sLastX = x;
        sLastY = y;
        int at = 0;
        while (at < sFingers.size() && sFingers.get(at).number != number) at++;
        if (action == MotionEvent.ACTION_DOWN) {
            if (sTouched == null && !sFingers.isEmpty()) {  // (a keyboard takes one after the other)
                Finger before = sFingers.remove(0);
                touch(MotionEvent.ACTION_UP, before.x, before.y, time);
            }
            int id = 0;
            while (id < sFingers.size() && sFingers.get(id).id == id) id++;
            Finger one = new Finger(number, id);
            one.x = x;
            one.y = y;
            sFingers.add(id, one);
            if (sFingers.size() == 1) touch(action, x, y, time);
            else fingers(MotionEvent.ACTION_POINTER_DOWN | id << MotionEvent.ACTION_POINTER_INDEX_SHIFT, time);
            return;
        }
        if (at == sFingers.size()) return;
        if (action != MotionEvent.ACTION_CANCEL) {
            sFingers.get(at).x = x;
            sFingers.get(at).y = y;
        }
        boolean last = action == MotionEvent.ACTION_CANCEL || sFingers.size() == 1;
        if (sTouched == null) touch(action, x, y, time);
        else if (action == MotionEvent.ACTION_UP && !last) fingers(MotionEvent.ACTION_POINTER_UP | at << MotionEvent.ACTION_POINTER_INDEX_SHIFT, time);
        else fingers(action, time);
        if (action == MotionEvent.ACTION_MOVE) return;
        if (last) sTouched = null;
        if (action == MotionEvent.ACTION_CANCEL) sFingers.clear();
        else sFingers.remove(at);
    }

    private static final int LEFT = -1, RIGHT = -2;  // (numbers that Windows does not give)
    private static float sX, sY, sHalf;  // the middle of a pinch, and how far from it each finger is

    private static void spread(float half, long time) {
        sHalf = half;
        for (Finger one : sFingers) one.x = one.number == LEFT ? sX - half : sX + half;
        fingers(MotionEvent.ACTION_MOVE, time);
    }

    /** Whether the fingers are those of the wheel, which are no real ones. */
    private static boolean pinching() {
        return sFingers.size() == 2 && sFingers.get(0).number < 0;
    }

    private static final Runnable sUnpinch = () -> {
        if (!pinching() || sTouched == null) return;
        long time = SystemClock.uptimeMillis();
        fingers(MotionEvent.ACTION_MOVE, time);  // (they rest, so nothing flies on)
        finger(MotionEvent.ACTION_UP, RIGHT, sX + sHalf, sY, time);
        finger(MotionEvent.ACTION_UP, LEFT, sX - sHalf, sY, time);
    };

    /**
     * The wheel with Ctrl: larger or smaller around the mouse.  Apps of a phone know two fingers for that, and so two fingers
     * it is; they stay for a moment, because a person turns the wheel by several steps.  On the main thread.
     */
    static void pinch(float x, float y, float steps, long time) {
        android.os.Handler handler = Main.handler();
        handler.removeCallbacks(sUnpinch);
        float dot = Screen.sDensity / 160f;
        boolean on = pinching();
        double next = sHalf * Math.pow(1.25, steps);
        // Android takes no two fingers for a pinch that are nearer to each other than on a real screen (27 mm).
        float least = android.view.ViewConfiguration.get(android.app.ActivityThread.currentApplication()).getScaledMinimumScalingSpan() / 2f + 1;
        if (on && (next < least || next > 3 * least)) {  // no more room: they begin again
            sUnpinch.run();
            on = false;
        }
        if (!on) {
            if (!sFingers.isEmpty() || sTouched != null) return;
            sX = x;
            sY = y;
            sHalf = steps > 0 ? least : (float) (least * Math.pow(1.25, Math.max(3, -steps))) + 14 * dot;
            // The first one says which part of the window it is for, so at an edge that is the one on the inner side.
            int first = x < Screen.sWidth / 2f ? RIGHT : LEFT;
            finger(MotionEvent.ACTION_DOWN, first, Math.max(0, Math.min(Screen.sWidth - 1, first == LEFT ? x - sHalf : x + sHalf)), y, time);
            if (sTouched == null) {  // a keyboard, or nothing
                finger(MotionEvent.ACTION_CANCEL, first, x, y, time);
                return;
            }
            finger(MotionEvent.ACTION_DOWN, first == LEFT ? RIGHT : LEFT, first == LEFT ? x + sHalf : x - sHalf, y, time);
            // An app believes that it is a pinch only after they went some way (ViewConfiguration.getScaledTouchSlop(), twice).
            spread(sHalf + Math.signum(steps) * 14 * dot, time);
        }
        spread((float) (sHalf * Math.pow(1.25, steps)), time);
        handler.postDelayed(sUnpinch, 250);
    }

    private static long sHeld;
    private static Runnable sLift;

    /** The right button: a finger that stays until the app has seen that it does, however short the click was.  On the main thread. */
    static void hold(int action, float x, float y, long time) {
        long left = sHeld + android.view.ViewConfiguration.getLongPressTimeout() + 150 - time;
        if (action == MotionEvent.ACTION_DOWN) {
            lift();
            sHeld = time;
            touch(action, x, y, time);
        } else if (action == MotionEvent.ACTION_UP && left > 0) {
            sLift = () -> {
                sLift = null;
                touch(MotionEvent.ACTION_UP, x, y, SystemClock.uptimeMillis());
            };
            Main.handler().postDelayed(sLift, left);
        } else if (action != MotionEvent.ACTION_MOVE || left <= 0) {  // (a hand is never quite still)
            touch(action, x, y, time);
        }
    }

    /** Before something else touches the screen. */
    static void lift() {
        if (!sFingers.isEmpty() && sFingers.get(0).number < 0) {
            Main.handler().removeCallbacks(sUnpinch);
            sUnpinch.run();
        }
        Runnable lift = sLift;
        if (lift == null) return;
        Main.handler().removeCallbacks(lift);
        lift.run();
    }

    private static Window sKey;

    /** The person touches this app where it is the keyboard of another one.  On the main thread. */
    static void keyboardTouch(int action, float x, float y, long down, long time) {
        if (action == MotionEvent.ACTION_DOWN) sKey = under(x, y, true);
        Window w = sKey;
        if (w == null) return;
        if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_DOWN) sKey = null;
        MotionEvent event = MotionEvent.obtain(down, time, action, x - w.frame.left, y - w.frame.top, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        dispatch(w, event);
    }

    static void wheel(float x, float y, float vertical, float horizontal, long time) {
        Window w = under(x, y);
        if (w == null) return;
        MotionEvent.PointerProperties pointer = new MotionEvent.PointerProperties();
        pointer.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords place = new MotionEvent.PointerCoords();
        place.x = x - w.frame.left;
        place.y = y - w.frame.top;
        place.setAxisValue(MotionEvent.AXIS_VSCROLL, vertical);
        place.setAxisValue(MotionEvent.AXIS_HSCROLL, horizontal);
        dispatch(w, MotionEvent.obtain(time, time, MotionEvent.ACTION_SCROLL, 1,
                new MotionEvent.PointerProperties[] {pointer}, new MotionEvent.PointerCoords[] {place}, 0, 0, 1, 1, 0,
                0, InputDevice.SOURCE_MOUSE, 0));
    }

    private static final java.util.Map<Integer, Long> sPressed = new java.util.HashMap<>();

    /** A key.  typed: what it types in the keyboard language of Windows, or 0. */
    static void key(int action, int code, int meta, int repeat, int typed, long time) {
        if (action == KeyEvent.ACTION_DOWN) {
            if (typed != 0) {
                KeyEvent plain = new KeyEvent(time, time, action, code, repeat, meta);
                // (A key that means another letter in the language of the keyboard is still that key for a game or a player, whose
                // shortcuts are places on the keyboard.  Only where words are written it is the letter.)
                if (plain.getUnicodeChar() != typed && (sFocus != null && field() != null || code == KeyEvent.KEYCODE_UNKNOWN)) {
                    type(typed, time);
                    return;
                }
            }
            if (code == KeyEvent.KEYCODE_ENTER && meta == 0 && repeat == 0 && corner()) return;
            sPressed.putIfAbsent(code, time);
        }
        Long down = action == KeyEvent.ACTION_DOWN ? sPressed.get(code) : sPressed.remove(code);
        if (down == null) return;  // its press was text, or belonged to another window
        dispatch(sFocus, new KeyEvent(down, time, action, code, repeat, meta,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM,
                InputDevice.SOURCE_KEYBOARD));
    }

    /**
     * Enter in a field whose app waits for "search", "send" or "done".  Phones have no Enter: what their keyboards send is
     * that action, and so many apps hear only that, and with Android's own Enter for real keyboards (action 0) they do nothing.
     */
    private static boolean corner() {
        if (sFocus == null) return false;
        android.widget.TextView field = null;
        for (Object root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
            android.view.View window = (android.view.View) root;
            if (window.hasWindowFocus() && window.findFocus() instanceof android.widget.TextView text) field = text;
        }
        if (field == null || field.getHandler() == null || !field.getHandler().getLooper().isCurrentThread() || !listens(field)) return false;
        int action = Keyboards.corner(field);
        android.view.inputmethod.InputConnection words = action == 0 ? null : field();
        boolean done = words != null && words.performEditorAction(action);
        Main.step("Enter: action " + action + (done ? "" : ", an ordinary key"));
        return done;
    }

    /** Whether the app itself does something there.  Without that Android's own Enter is right. */
    private static boolean listens(android.widget.TextView view) {
        try {
            Object editor = Native.field(android.widget.TextView.class, "mEditor").get(view);
            Object type = editor == null ? null : Native.field(editor.getClass(), "mInputContentType").get(editor);
            return type != null && Native.field(type.getClass(), "onEditorActionListener").get(type) != null;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The field that is being edited, as a keyboard on the screen knows it. */
    private static android.view.inputmethod.InputConnection field() {
        android.app.Application app = android.app.ActivityThread.currentApplication();
        Object keyboard = app == null ? null : app.getSystemService(android.view.inputmethod.InputMethodManager.class);
        if (keyboard == null) return null;
        try {
            Object field = Native.field(android.view.inputmethod.InputMethodManager.class, "mServedInputConnection").get(keyboard);
            return field == null ? null : (android.view.inputmethod.InputConnection) Native.call(
                    Native.method(field.getClass(), "getInputConnection"), field);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A letter that Android's own keyboard map does not have. */
    static void type(int letter, long time) {
        String text = new String(Character.toChars(letter));
        android.view.inputmethod.InputConnection field = sFocus == null ? null : field();
        if (field != null) {
            // As from a keyboard on the screen: not every app reads letters that come as keys, and
            // Android's own fields leave what replaced a selection selected.
            android.os.Handler handler = null;
            try {
                handler = field.getHandler();
            } catch (AbstractMethodError e) {
                // An old app's.
            }
            if (handler == null || handler.getLooper().isCurrentThread()) field.commitText(text, 1);
            else handler.post(() -> field.commitText(text, 1));
            return;
        }
        dispatch(sFocus, new KeyEvent(time, text,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, KeyEvent.FLAG_FROM_SYSTEM));
    }

    private Windows() {}
}
