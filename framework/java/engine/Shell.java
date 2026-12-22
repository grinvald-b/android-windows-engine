// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.Intent;
import android.net.Uri;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.nio.charset.StandardCharsets;

/** Asks Windows to open things.  runtime/shell.cc is the other side. */
final class Shell {
    private static boolean send(String... words) {
        Main.step("open " + String.join(" ", words));
        byte[] bytes = String.join("\0", words).getBytes(StandardCharsets.UTF_8);
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_WRONLY, 0);
            try {
                return Os.write(shell, bytes, 0, bytes.length) == bytes.length;
            } finally {
                Os.close(shell);
            }
        } catch (Exception e) {
            System.err.println("engine: cannot open " + words[1] + ": " + e);
            return false;
        }
    }

    /**
     * This process becomes the app.  False: it is open already in another
     * process, whose window came to the front and got the intent.
     */
    static boolean own(String name, Intent intent) {
        byte[] bytes = ("own\0" + name + "\0" + (intent == null ? "" : intent.toUri(Intent.URI_INTENT_SCHEME)))
                .getBytes(StandardCharsets.UTF_8);
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_WRONLY, 0);
            try {
                Os.write(shell, bytes, 0, bytes.length);
            } finally {
                Os.close(shell);
            }
            return true;
        } catch (Exception e) {
            return !String.valueOf(e.getMessage()).contains("EEXIST");
        }
    }

    /** Whether an app is open in another process. */
    static boolean running(String name) {
        byte[] bytes = ("running\0" + name).getBytes(StandardCharsets.UTF_8);
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_WRONLY, 0);
            try {
                Os.write(shell, bytes, 0, bytes.length);
            } finally {
                Os.close(shell);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** What another process asked this app to open, or null. */
    static Intent asked() {
        byte[] bytes = new byte[65536];
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_RDONLY, 0);
            try {
                int size = Os.read(shell, bytes, 0, bytes.length);
                return size <= 0 ? null : Intent.parseUri(new String(bytes, 0, size, StandardCharsets.UTF_8),
                        Intent.URI_INTENT_SCHEME);
            } finally {
                Os.close(shell);
            }
        } catch (Exception e) {
            System.err.println("engine: a bad request: " + e);
            return null;
        }
    }

    /** Opens another app in a process and a window of its own. */
    static boolean app(String name, Intent intent) {
        return intent == null ? send("app", name) : send("app", name, "--intent=" + intent.toUri(Intent.URI_INTENT_SCHEME));
    }

    /** Opens a page or an address in the program that Windows has for it. */
    static boolean web(Uri address) {
        String scheme = String.valueOf(address.getScheme()).toLowerCase(java.util.Locale.ROOT);
        return java.util.Set.of("http", "https", "mailto", "ms-settings").contains(scheme) && send("web", address.toString());
    }

    private Shell() {}
}
