// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

/**
 * When the computer has hardly any memory left, the apps hear of it as they do on a phone, and let go of what they
 * can make again: pictures, pages of the web, what JavaScript no longer uses.
 */
final class Pressure {
    private static final long OFTEN = 5_000, AGAIN = 60_000;
    private static boolean sLow;
    private static long sTold;

    /** Does Windows say that there is hardly any memory left, or hardly any that it can still promise? */
    private static boolean ask() {
        try {
            return Shell.ask("memory").equals("low");
        } catch (IllegalStateException e) {
            if (!(e.getCause() instanceof android.system.ErrnoException error) || error.errno != android.system.OsConstants.ENOENT) throw e;
            return false;  // there is no Windows (the engine's own tests on Linux)
        }
    }

    static boolean low() {
        return sLow;
    }

    static void watch() {
        Main.handler().postDelayed(Pressure::look, OFTEN);
    }

    private static void look() {
        boolean before = sLow;
        sLow = ask();
        if (sLow != before) android.util.Log.i("engine", sLow ? "the computer has hardly any memory left" : "the computer has memory again");
        long now = android.os.SystemClock.uptimeMillis();
        if (sLow && (!before || now - sTold >= AGAIN)) {
            sTold = now;
            tell();
        }
        Main.handler().postDelayed(Pressure::look, OFTEN);
    }

    /** ComponentCallbacks.onLowMemory() of all that the app has. */
    static void tell() {
        Activities.sThis.lowMemory();
        giveBack();
    }

    /** What the app lets go of just now goes back to Windows. */
    static void giveBack() {
        Main.handler().postDelayed(() -> new Thread(() -> {
            System.gc();
            System.runFinalization();
            Native.giveBack();
        }, "engine-memory").start(), 1000);
    }
}
