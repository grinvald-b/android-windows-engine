// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.provider.Settings;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * What the phone has from the computer: how loud it is, how bright, Wi-Fi and Bluetooth.  Nothing here asks
 * by itself: only what is on the screen does, for as long as it is there.
 */
final class Computer {
    // (Two, because a network that connects slowly must not hold up the loudness.)
    private static final ExecutorService QUICK = worker("computer"), SLOW = worker("networks");

    private static ExecutorService worker(String name) {
        return Executors.newSingleThreadExecutor(work -> {
            Thread thread = new Thread(work, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    /** On any thread but that of the screen: what there is, after it was changed to the value if that is not null. */
    static String now(Context c, String what, String value) {
        Bundle extras = new Bundle();
        extras.putString("value", value);
        try {
            Bundle result = c.getContentResolver().call(Settings.Global.CONTENT_URI, "WINDOWS", what, extras);
            String text = result == null ? null : result.getString("value");
            return text == null ? "" : text.trim();
        } catch (IllegalStateException e) {  // (there is no Windows: the engine's own tests on Linux)
            android.util.Log.w("home", what + " is not known: " + e.getMessage());
            return "";
        }
    }

    static void ask(Activity a, String what, String value, Consumer<String> then) {
        (what.equals("volume") || what.equals("brightness") ? QUICK : SLOW).execute(() -> {
            String text = now(a, what, value);
            a.runOnUiThread(() -> {
                if (!a.isDestroyed()) then.accept(text);
            });
        });
    }

    static int number(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return -1;  // as for what this computer does not have
        }
    }

    private Computer() {}
}
