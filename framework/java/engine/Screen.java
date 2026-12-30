// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.res.Configuration;
import android.graphics.Rect;
import android.hardware.display.DisplayManagerGlobal;
import android.hardware.display.IDisplayManagerCallback;
import android.view.Display;
import android.view.DisplayInfo;

import java.util.ArrayList;
import java.util.List;

/** The display. */
final class Screen {
    static int sWidth = 400, sHeight = 720, sDensity = 160;

    /** How many pictures there were. */
    static volatile int sFrames;

    static Boolean sAccelerated;  // null: not known yet

    /** Whether windows are drawn by the graphics card.  A person can turn that off in the settings. */
    static synchronized boolean accelerated() {
        if (sAccelerated == null) {
            sAccelerated = false;
            if (!"0".equals(Store.get("global", "engine_graphics"))) {
                try (java.io.FileInputStream driver = new java.io.FileInputStream("/dev/engine/gl")) {
                    sAccelerated = true;
                } catch (java.io.IOException e) {
                    Main.step("no graphics card: " + e.getMessage());
                }
            }
            // Its thread then keeps time by itself, instead of asking SurfaceFlinger.
            android.graphics.HardwareRenderer.setIsolatedProcess(true);
            int places = Native.early();
            if (places != 2) {
                // Then the thread of the app moves everything.
                Main.step("no clock for drawing: " + places);
                android.graphics.HardwareRenderer.setRtAnimationsEnabled(false);
            }
        }
        return sAccelerated;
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
        c.uiMode = Configuration.UI_MODE_TYPE_NORMAL | Look.night();
        c.fontScale = Look.text();
        c.fontWeightAdjustment = Look.weight();
        c.screenLayout = Configuration.reduceScreenLayout(
                Configuration.resetScreenLayout(c.screenLayout), Math.max(c.screenWidthDp, c.screenHeightDp),
                Math.min(c.screenWidthDp, c.screenHeightDp));
        c.setLocales(Languages.all());
        Rect bounds = new Rect(0, 0, sWidth, sHeight);
        c.windowConfiguration.setBounds(bounds);
        c.windowConfiguration.setAppBounds(bounds);
        c.windowConfiguration.setMaxBounds(bounds);
        c.windowConfiguration.setWindowingMode(Pip.on() ? 2 : 1);  // picture in picture, or full screen
        c.windowConfiguration.setActivityType(1);  // standard
        return c;
    }

    // What follows are methods of IDisplayManager.
    private static final List<IDisplayManagerCallback> sWatchers = new ArrayList<>();

    static void changed() {
        for (IDisplayManagerCallback watcher : sWatchers) {
            try {
                watcher.onDisplayEvent(Display.DEFAULT_DISPLAY, DisplayManagerGlobal.EVENT_DISPLAY_BASIC_CHANGED);
            } catch (Exception e) {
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

    android.hardware.OverlayProperties getOverlaySupport() {
        return android.hardware.OverlayProperties.getDefault();
    }

    /** There are no screens to send a picture to over Wi-Fi.  (Android says so in the same way without such a device.) */
    android.hardware.display.WifiDisplayStatus getWifiDisplayStatus() {
        return new android.hardware.display.WifiDisplayStatus();
    }

    android.graphics.Point getStableDisplaySize() {
        return new android.graphics.Point(sWidth, sHeight);
    }

    Display.Mode getSystemPreferredDisplayMode(int id) {
        return id == Display.DEFAULT_DISPLAY ? getDisplayInfo(id).supportedModes[0] : null;
    }

    float getHighestHdrSdrRatio(int id) {
        return 1;
    }

    int[] getUserDisabledHdrTypes() {
        return new int[0];
    }

    int[] getSupportedHdrOutputTypes() {
        return new int[0];
    }

    android.hardware.display.HdrConversionMode getHdrConversionMode() {
        return new android.hardware.display.HdrConversionMode(0);  // there is no such thing here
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
        info.frameRateCategoryRate = new android.view.FrameRateCategoryRate(60, 90);
        info.frameRateVelocityMapping = new java.util.ArrayList<>();
        info.state = info.committedState = Display.STATE_ON;
        info.hdrCapabilities = new Display.HdrCapabilities(new int[0], 500, 500, 0);  // (what Android says without HDR)
        info.hdrSdrRatio = 1;
        info.displayShape = android.view.DisplayShape.createDefaultDisplayShape(sWidth, sHeight, false);
        return info;
    }
}
