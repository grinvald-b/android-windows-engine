// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityThread;
import android.app.Application;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.os.MessageQueue;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** The window of Windows that shows the app.  runtime/window.cc is its other side. */
final class Desktop {
    private static final int SIZE = 1, TOUCH = 2, WHEEL = 3, KEY = 4, TEXT = 5, CLOSE = 6, FOCUS = 7, OPEN = 8, COPIED = 9,
            NOTICE = 10, SHOWN = 11, CHANGED = 12, HOLD = 13, FINGER = 14, PINCH = 15, MEDIA = 16, DRAG = 17, SMALLER = 18;
    private static final int PICTURE = 1, TITLE = 2, ICON = 3, MINIMIZE = 4, POST = 5, SECRET = 6, TURN = 7, PLAYS = 8, AWAKE = 9, SMALL = 10;
    private static final int HEADER = 16, EVENT = 32;

    private static FileDescriptor sWindow;
    private static ByteBuffer sOut;
    private static boolean sNamed;
    private static String sTitle, sApp;  // what the window has now, and the name of the app
    private static int sWidth, sHeight, sDensity;
    private static final Runnable sResize = () -> Activities.sThis.resize(sWidth, sHeight, sDensity);

    /** Opens the window.  Its size becomes the size of the screen. */
    static void open() throws Exception {
        sWindow = Os.open("/dev/engine/window", OsConstants.O_RDWR, 0);
        while (sWidth == 0) read();
        Screen.sWidth = sWidth;
        Screen.sHeight = sHeight;
        Screen.sDensity = sDensity;
        Looper.getMainLooper().getQueue().addOnFileDescriptorEventListener(sWindow,
                MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT, (fd, events) -> {
                    try {
                        read();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    return MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT;
                });
    }

    // ---------------------------------------------------------------- what the person does
    private static void read() throws ErrnoException, InterruptedIOException {
        late();
        byte[] bytes = new byte[EVENT * 64];
        take(bytes, Os.read(sWindow, bytes, 0, bytes.length));
    }

    /** What came while turn() waited. */
    private static void late() {
        for (byte[] bytes; (bytes = sLate.poll()) != null;) take(bytes, bytes.length);
    }

    private static final java.util.ArrayDeque<byte[]> sLate = new java.util.ArrayDeque<>();  // on the main thread

    private static void take(byte[] bytes, int size) {
        ByteBuffer in = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int at = 0; at + EVENT <= size; at += EVENT) {
            in.position(at);
            int kind = in.getInt(), a = in.getInt(), b = in.getInt(), c = in.getInt(), d = in.getInt(),
                    e = in.getInt();
            long time = in.getLong();
            if (Activities.sThis == null) {  // the app is not there yet
                if (kind == CLOSE) Runtime.getRuntime().halt(0);
                if (kind != SIZE && kind != FOCUS) continue;
            }
            switch (kind) {
                case SIZE:
                    boolean first = sWidth == 0;
                    sWidth = a;
                    sHeight = b;
                    sDensity = c * 160 / 96;
                    if (first) break;
                    Main.handler().removeCallbacks(sResize);
                    Main.handler().postDelayed(sResize, 60);  // once the size stays for a moment
                    break;
                case TOUCH:
                    if (a == 0) Windows.lift();
                    Windows.touch(a, b, c, time);
                    break;
                case HOLD: Windows.hold(a, b, c, time); break;
                case FINGER:
                    if (a == 0) Windows.lift();
                    Windows.finger(a, b, c, d, time);
                    break;
                case PINCH: Windows.pinch(a, b, c / 120f, time); break;
                case WHEEL: Windows.wheel(a, b, c / 120f, d / 120f, time); break;
                case KEY: Windows.key(a, b, c, d, e, time); break;
                case TEXT: Windows.type(a, time); break;
                case FOCUS: Windows.activate(a != 0); break;
                case OPEN:
                    Activities.sThis.large();  // (whoever opens it wants to see it)
                    Activities.asked(Shell.asked());
                    break;
                case NOTICE: Notices.chosen(a, b); break;
                case SHOWN: Activities.sThis.shown(a != 0); break;
                case COPIED: Clipboard.changed(); break;
                case MEDIA: Sessions.pressed(a); break;
                case DRAG: Drags.comes(); break;
                case SMALLER: Pip.hears(a); break;
                case CHANGED: Store.changed(); break;
                case CLOSE: Activities.sThis.close(a != 0); break;
                default: break;
            }
        }
    }

    // ---------------------------------------------------------------- what the window shows
    private interface Filler {
        void fill(ByteBuffer out);
    }

    /** One after the other: pictures come from any thread, and all of them use the same memory. */
    private static synchronized void send(int kind, int width, int height, int size, Filler filler) {
        if (sOut == null || sOut.capacity() < HEADER + size) {
            sOut = ByteBuffer.allocateDirect(HEADER + size).order(ByteOrder.LITTLE_ENDIAN);
        }
        sOut.clear();
        sOut.putInt(kind).putInt(width).putInt(height).putInt(size);
        if (filler != null) filler.fill(sOut);
        sOut.flip();
        try {
            Os.write(sWindow, sOut);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void show(Bitmap picture) {
        if (sWindow == null) return;
        if (!sNamed) name();
        send(PICTURE, picture.getWidth(), picture.getHeight(), picture.getByteCount(), picture::copyPixelsToBuffer);
    }

    /** A notification: how is 0, or 1 without a sound, or 2 to take it away.  The words have a zero between them. */
    static void post(int number, int how, String words) {
        Main.post(() -> {
            if (sWindow == null) return;
            if (!sNamed) name();
            byte[] bytes = words.getBytes(StandardCharsets.UTF_8);
            send(POST, number, how, bytes.length, out -> out.put(bytes));
        });
    }

    static boolean there() {
        return sWindow != null;
    }

    static void minimize() {
        if (sWindow == null) return;
        send(MINIMIZE, 0, 0, 0, null);
    }

    /** The window goes away and the app does not: its notifications bring the window back. */
    static void hide() {
        if (sWindow == null) return;
        Main.step("the window goes");
        send(MINIMIZE, 1, 0, 0, null);
    }

    /** The window comes, also if the person did not ask for it: an alarm clock rings. */
    static void front() {
        if (sWindow == null) return;
        Main.step("the window comes");
        send(MINIMIZE, 2, 0, 0, null);
    }

    /** The title of the window: the one of the screen, or else the app's name. */
    static void title(String words) {
        sTitle = words;
        if (sWindow == null || sApp == null) return;
        String all = words == null || words.isBlank() || words.equals(sApp) ? sApp : words.strip() + " \u2013 " + sApp;
        byte[] title = all.getBytes(StandardCharsets.UTF_8);
        send(TITLE, 0, 0, title.length, out -> out.put(title));
    }

    /** Whether pictures of the screen may have what the window shows. */
    static void secret(boolean yes) {
        if (sWindow != null) send(SECRET, yes ? 1 : 0, 0, 0, null);
    }

    private static int sAwake;

    /** 1: something works that has to go on; 2 and 4: the screen has to stay on, for a window or for a lock. */
    static synchronized void awake(int bit, boolean on) {
        int now = on ? sAwake | bit : sAwake & ~bit;
        if (now == sAwake || sWindow == null) return;
        sAwake = now;
        Main.step("awake: " + now);
        send(AWAKE, (now & 1) | ((now & 6) != 0 ? 2 : 0), 0, 0, null);
    }

    /** What plays, for the controls of Windows. */
    static void plays(int status, int buttons, String title, String artist, byte[] picture) {
        if (sWindow == null) return;
        byte[] words = (title.replace('\0', ' ') + "\0" + artist.replace('\0', ' ') + "\0").getBytes(StandardCharsets.UTF_8);
        send(PLAYS, status, buttons, words.length + picture.length, out -> out.put(words).put(picture));
    }

    /** The window is a small one in this shape, or not any more: then the second number is how that ends (Pip.java). */
    static void small(int wide, int high) {
        if (sWindow != null) send(SMALL, wide, high, 0, null);
    }

    /**
     * The window gets wide as a phone that is turned, or as it was before.  Gives its width, height and density after that:
     * it has turned when send() is done (kTurn in runtime/window.cc).  Everything else that the person did waits for the
     * next time, because this is in the middle of what an app does.
     */
    static int[] turn(boolean wide) {
        send(TURN, wide ? 1 : 0, 0, 0, null);
        int width = sWidth, height = sHeight, density = sDensity;
        try {
            android.system.StructPollfd ready = new android.system.StructPollfd();
            ready.fd = sWindow;
            ready.events = (short) OsConstants.POLLIN;
            while (Os.poll(new android.system.StructPollfd[] {ready}, 0) > 0) {
                byte[] bytes = new byte[EVENT * 64];
                int size = Os.read(sWindow, bytes, 0, bytes.length);
                bytes = java.util.Arrays.copyOf(bytes, size);
                ByteBuffer in = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
                for (int at = 0; at + EVENT <= size; at += EVENT) {
                    if (in.getInt(at) != SIZE) continue;
                    width = in.getInt(at + 4);
                    height = in.getInt(at + 8);
                    density = in.getInt(at + 12) * 160 / 96;
                }
                sLate.add(bytes);
            }
        } catch (Exception e) {  // ErrnoException (the classes to compile with do not say what a method throws)
            throw new IllegalStateException(e);
        }
        if (!sLate.isEmpty()) Main.post(Desktop::late);
        return new int[] {width, height, density};
    }

    /** The app's name and picture, for the title and the task bar. */
    private static void name() {
        Application app = ActivityThread.currentApplication();
        if (app == null) return;
        sNamed = true;
        PackageManager packages = app.getPackageManager();
        ApplicationInfo info = app.getApplicationInfo();
        Shell.nameForCrash(info.packageName, info.loadLabel(packages).toString());
        sApp = info.loadLabel(packages).toString();
        title(sTitle);
        Drawable icon = info.loadIcon(packages);
        if (icon == null) return;
        for (int size : new int[] {32, 256}) {
            Bitmap picture = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            icon.setBounds(0, 0, size, size);
            icon.draw(new Canvas(picture));
            send(ICON, size, size, picture.getByteCount(), picture::copyPixelsToBuffer);
        }
    }

    private Desktop() {}
}
