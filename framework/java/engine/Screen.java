// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.hardware.display.DisplayManagerGlobal;
import android.hardware.display.IDisplayManagerCallback;
import android.os.LocaleList;
import android.view.Display;
import android.view.DisplayInfo;
import android.view.Surface;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The display, and the surfaces that windows draw on. */
final class Screen {
    static int sWidth = 400, sHeight = 720, sDensity = 160;

    /** What a window draws on.  Its number is the native object of a Surface. */
    static final class Buffer {
        long control;  // the SurfaceControl it belongs to
        int width, height;
        Bitmap back, front;
    }

    private static final Map<Long, Buffer> sBuffers = new HashMap<>();
    static int sFrames;

    static synchronized Buffer buffer(long queue) {
        return sBuffers.computeIfAbsent(queue, q -> new Buffer());
    }

    static synchronized void resize(long queue, long control, int width, int height) {
        Buffer b = buffer(queue);
        b.control = control;
        b.width = width;
        b.height = height;
    }

    static synchronized long lock(long surface, Canvas canvas, Rect dirty) {
        Buffer b = buffer(surface);
        if (b.width <= 0 || b.height <= 0) throw new IllegalArgumentException("surface without a size");
        if (b.back == null || b.back.getWidth() != b.width || b.back.getHeight() != b.height) {
            b.back = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888);
            if (dirty != null) dirty.set(0, 0, b.width, b.height);
        }
        canvas.setBitmap(b.back);
        if (dirty != null) canvas.clipRect(dirty);
        return surface;
    }

    static synchronized void unlock(long surface, Canvas canvas) {
        Buffer b = buffer(surface);
        canvas.setBitmap(null);
        b.front = b.back;
        sFrames++;
        Windows.compose();
    }

    /** What the window with this SurfaceControl shows now. */
    static synchronized Bitmap content(long control) {
        Bitmap latest = null;
        for (Buffer b : sBuffers.values()) if (b.control == control && b.front != null) latest = b.front;
        return latest;
    }

    static Surface surface(long queue) {
        return Native.make(Surface.class, queue);
    }

    static Configuration configuration() {
        Configuration c = new Configuration();
        c.setToDefaults();
        c.densityDpi = sDensity;
        c.screenWidthDp = sWidth * 160 / sDensity;
        c.screenHeightDp = sHeight * 160 / sDensity;
        c.compatScreenWidthDp = c.screenWidthDp;
        c.compatScreenHeightDp = c.screenHeightDp;
        c.smallestScreenWidthDp = c.compatSmallestScreenWidthDp = Math.min(c.screenWidthDp, c.screenHeightDp);
        c.orientation = sWidth > sHeight ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        c.touchscreen = Configuration.TOUCHSCREEN_FINGER;
        c.keyboard = Configuration.KEYBOARD_QWERTY;
        c.keyboardHidden = c.hardKeyboardHidden = Configuration.KEYBOARDHIDDEN_NO;
        c.navigation = Configuration.NAVIGATION_NONAV;
        c.navigationHidden = Configuration.NAVIGATIONHIDDEN_YES;
        c.uiMode = Configuration.UI_MODE_TYPE_NORMAL | Configuration.UI_MODE_NIGHT_NO;
        c.screenLayout = Configuration.reduceScreenLayout(
                Configuration.resetScreenLayout(c.screenLayout), Math.max(c.screenWidthDp, c.screenHeightDp),
                Math.min(c.screenWidthDp, c.screenHeightDp));
        c.setLocales(LocaleList.forLanguageTags(Main.sLocale));
        Rect bounds = new Rect(0, 0, sWidth, sHeight);
        c.windowConfiguration.setBounds(bounds);
        c.windowConfiguration.setAppBounds(bounds);
        c.windowConfiguration.setMaxBounds(bounds);
        c.windowConfiguration.setWindowingMode(1);  // full screen
        c.windowConfiguration.setActivityType(1);  // standard
        return c;
    }

    // What follows are methods of IDisplayManager.
    private static final List<IDisplayManagerCallback> sWatchers = new ArrayList<>();

    static void changed() {
        for (IDisplayManagerCallback watcher : sWatchers) {
            try {
                watcher.onDisplayEvent(Display.DEFAULT_DISPLAY, DisplayManagerGlobal.EVENT_DISPLAY_BASIC_CHANGED);
            } catch (android.os.RemoteException e) {
                throw new IllegalStateException(e);  // it is in this process
            }
        }
    }

    void registerCallbackWithEventMask(IDisplayManagerCallback callback, long mask) {
        if (!sWatchers.contains(callback)) sWatchers.add(callback);
    }

    int[] getDisplayIds(boolean all) {
        return new int[] {Display.DEFAULT_DISPLAY};
    }

    DisplayInfo getDisplayInfo(int id) {
        if (id != Display.DEFAULT_DISPLAY) return null;
        DisplayInfo info = new DisplayInfo();
        info.name = "Window";
        info.uniqueId = "engine:0";
        info.type = Display.TYPE_INTERNAL;
        info.appWidth = info.logicalWidth = sWidth;
        info.appHeight = info.logicalHeight = sHeight;
        info.smallestNominalAppWidth = info.smallestNominalAppHeight = Math.min(sWidth, sHeight);
        info.largestNominalAppWidth = info.largestNominalAppHeight = Math.max(sWidth, sHeight);
        info.logicalDensityDpi = sDensity;
        info.physicalXDpi = info.physicalYDpi = sDensity;
        info.modeId = info.defaultModeId = 1;
        info.renderFrameRate = 60;
        info.supportedModes = new Display.Mode[] {new Display.Mode(1, sWidth, sHeight, 60)};
        info.appVsyncOffsetNanos = 1000000;
        info.presentationDeadlineNanos = 16666666;
        info.state = info.committedState = Display.STATE_ON;
        return info;
    }
}
