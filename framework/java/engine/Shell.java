// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.Intent;
import android.net.Uri;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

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
            System.err.println("engine: cannot " + String.join(" ", words) + ": " + e);
            return false;
        }
    }

    /**
     * This process becomes the app.  False: it is open already in another
     * process, whose window came to the front and got the intent.
     */
    static boolean own(String name, String intent) {
        byte[] bytes = ("own\0" + name + "\0" + (intent == null ? "" : intent))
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

    /** The same for a long answer, as many paths.  What Windows says instead of it is the error of Linux. */
    static String read(String... words) throws android.system.ErrnoException, java.io.InterruptedIOException {
        byte[] bytes = String.join("\0", words).getBytes(StandardCharsets.UTF_8);
        FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_RDWR, 0);
        try {
            Os.write(shell, bytes, 0, bytes.length);
            byte[] answer = new byte[4 << 20];
            return new String(answer, 0, Math.max(0, Os.read(shell, answer, 0, answer.length)), StandardCharsets.UTF_8);
        } finally {
            Os.close(shell);
        }
    }

    /** A question to Windows that has an answer. */
    static String ask(String... words) {
        byte[] bytes = String.join("\0", words).getBytes(StandardCharsets.UTF_8), answer = new byte[256];
        long began = android.os.SystemClock.uptimeMillis();
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_RDWR, 0);
            try {
                Os.write(shell, bytes, 0, bytes.length);
                return new String(answer, 0, Os.read(shell, answer, 0, answer.length), StandardCharsets.UTF_8);
            } finally {
                Os.close(shell);
            }
        } catch (Exception e) {
            throw new IllegalStateException(String.join(" ", words), e);
        } finally {
            long took = android.os.SystemClock.uptimeMillis() - began;
            if (took > 1000) Main.step("Windows answered \"" + words[0] + "\" after " + took + " ms");
        }
    }

    /**
     * Windows closes or opens a secret of an app, for this person only: runtime/seal.cc.  Null if this is not
     * Windows (the framework also runs on Linux, to be compared).  EPERM: it can never be opened here.
     * The secret is in no message.
     */
    static byte[] seal(boolean open, String app, byte[] what) throws android.system.ErrnoException, IOException {
        FileDescriptor shell;
        try {
            shell = Os.open("/dev/engine/shell", OsConstants.O_RDWR, 0);
        } catch (Exception e) {
            if (e instanceof android.system.ErrnoException error && error.errno == OsConstants.ENOENT) return null;
            throw e;
        }
        try {
            byte[] bytes = ((open ? "unseal" : "seal") + "\0" + app + "\0" + HexFormat.of().formatHex(what)).getBytes(StandardCharsets.UTF_8);
            Os.write(shell, bytes, 0, bytes.length);
            byte[] answer = new byte[bytes.length + 4096];  // (Windows adds a few hundred bytes)
            return HexFormat.of().parseHex(new String(answer, 0, Os.read(shell, answer, 0, answer.length), StandardCharsets.UTF_8));
        } finally {
            Os.close(shell);
        }
    }

    /** Asks for something with a longer answer, or one that comes when there is something new. */
    static String words(String... words) {
        byte[] bytes = String.join("\0", words).getBytes(StandardCharsets.UTF_8), some = new byte[4096];
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_RDWR, 0);
            try {
                Os.write(shell, bytes, 0, bytes.length);
                for (int n = some.length; n == some.length;) {  // (after the end the same file has other news)
                    n = Os.read(shell, some, 0, some.length);
                    all.write(some, 0, n);
                }
            } finally {
                Os.close(shell);
            }
        } catch (Exception e) {
            throw new IllegalStateException(words[0], e);
        }
        return new String(all.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Asks the keeper of keys (runtime/keeper.cc).  Its answer comes after its length. */
    static byte[] keys(byte[] asked) throws android.system.ErrnoException, IOException {
        byte[] bytes = new byte[5 + asked.length], length = new byte[4];
        System.arraycopy("keys\0".getBytes(StandardCharsets.US_ASCII), 0, bytes, 0, 5);
        System.arraycopy(asked, 0, bytes, 5, asked.length);
        FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_RDWR, 0);
        try {
            Os.write(shell, bytes, 0, bytes.length);
            fill(shell, length);
            byte[] answer = new byte[java.nio.ByteBuffer.wrap(length).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt()];
            fill(shell, answer);
            return answer;
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
            Os.close(shell);
        }
    }

    private static void fill(FileDescriptor from, byte[] to) throws android.system.ErrnoException, IOException {
        for (int at = 0, n; at < to.length; at += n) {
            n = Os.read(from, to, at, to.length - at);
            if (n <= 0) throw new IOException("the answer ends after " + at + " of " + to.length + " bytes");
        }
    }

    /** The number that the process outside gives an app.  0 if this is not Windows, as above: then there is no such process. */
    static int user(String app) {
        if (!new java.io.File("/dev/engine/shell").exists()) return 0;
        return Integer.parseInt(ask("user", app));
    }

    /** This app shows a screen for another one: its window goes where that one is.  False if the person does not see that app. */
    static boolean over(String app) {
        return ask("over", app).equals("1");
    }

    /** Whether Google's services keep an account.  (Else nobody has to open them to ask which ones there are.) */
    static boolean accounts() {
        return ask("accounts").equals("1");
    }

    /** Another app may come to the front now. */
    static void yield() {
        quiet("yield");
    }

    /** Alarms.java wrote down when the app wants to work again, for the time that it is closed. */
    static void due() {
        quiet("due");
    }

    /** All apps that are open look at the settings again. */
    static void changed() {
        quiet("changed");
    }

    /** What the computer has now ("volume", "wifi", "networks" and so on), after it was changed if there is a value. */
    static String windows(String what, String value) {
        byte[] bytes = ("windows\0" + what + (value == null ? "" : "\0" + value)).getBytes(StandardCharsets.UTF_8), answer = new byte[32768];
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_RDWR, 0);
            try {
                Os.write(shell, bytes, 0, bytes.length);
                return new String(answer, 0, Os.read(shell, answer, 0, answer.length), StandardCharsets.UTF_8);
            } finally {
                Os.close(shell);
            }
        } catch (Exception e) {
            throw new IllegalStateException("windows " + what, e);  // (not the value: it may be a password)
        }
    }

    /**
     * The address of this computer on its way to the internet, or null if there is no way.  What else Windows knows
     * of that network follows: "via" and a router, "dns" and a server for names, "dhcp" and who gave the address.
     */
    static String[] network() {
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_RDWR, 0);
            try {
                byte[] bytes = "address".getBytes(StandardCharsets.UTF_8), answer = new byte[4096];
                Os.write(shell, bytes, 0, bytes.length);
                return new String(answer, 0, Os.read(shell, answer, 0, answer.length), StandardCharsets.UTF_8).split("\n");
            } finally {
                Os.close(shell);
            }
        } catch (Exception e) {
            if (e instanceof android.system.ErrnoException error && error.errno == OsConstants.ENETUNREACH) return null;
            throw new IllegalStateException(e);
        }
    }

    /** Starts one more process of this app, for its services.  Its number, or 0 if it does not start. */
    static int process(String name, int user) {
        List<String> words = new ArrayList<>(List.of("process", "--process=" + name, "--user=" + user, "--locale=" + Main.sLocale,
                "--size=" + Screen.sWidth + "x" + Screen.sHeight));
        if (Main.sVerbose) words.add("--verbose");
        if (Screen.sAccelerated == null) words.add("--card");
        else if (!Screen.sAccelerated) words.add("--software");
        words.add(Packages.sThis.mPackage.packageName);
        try {
            return Integer.parseInt(ask(words.toArray(new String[0])));
        } catch (IllegalStateException e) {
            System.err.println("engine: the process " + name + " does not start: " + e);
            return 0;
        }
    }

    /** The same for a test, which has no window. */
    static void name(String name) {
        send("name", name);
    }

    /** An app was removed; Windows need not keep its box. */
    static void forget(String name) {
        send("forget", name);
    }

    /** Writes to the log where each thread waits, also in native code. */
    static void threads() {
        send("threads");
    }

    private static Boolean sBoxed;

    /**
     * Whether this process is in a box (runtime/box.cc): it reads what all apps share, the
     * code of other apps, what the person allows and the settings, and changes only its own.
     */
    static synchronized boolean boxed() {
        if (sBoxed == null) sBoxed = quiet("boxed");
        return sBoxed;
    }

    /** From a box: the process outside asks the person.  Returns once there is an answer, which is then in the file. */
    static void allow(String group, boolean hebrew, String label) {
        quiet("allow", group, hebrew ? "iw" : "en", label.replace('\0', ' '));
    }

    /** From a box: the person is asked whether links open in this app from now on. */
    static boolean browser(boolean hebrew, String label) {
        return quiet("browser", hebrew ? "iw" : "en", label.replace('\0', ' '));
    }

    /** From a box: the person is asked whether this app may add its button to the panel of the home screen.  (Tiles.java) */
    static boolean tile(boolean hebrew, String label, String part) {
        return quiet("tile", hebrew ? "iw" : "en", label.replace('\0', ' '), part);
    }

    /** From a box: the app wants that no more. */
    static void giveUp(String group) {
        quiet("giveup", group);
    }

    /** Locks the computer, if the person made this app an admin of the device. */
    static boolean lock() {
        return quiet("lock");
    }

    /**
     * From a box: the process outside asks the person whether the app may change files that it did not make: "write",
     * "trash" or "favorite"; and for "delete" it deletes them too.  What native code of the app asks goes there as well.
     */
    static boolean agree(String what, boolean on, boolean hebrew, String label, List<String> paths) {
        return quiet("agree", what, on ? "1" : "0", hebrew ? "iw" : "en", label.replace('\0', ' '), String.join("\n", paths));
    }

    /** And whether it may have a folder of the shared storage. */
    static boolean folder(boolean hebrew, String label, String path) {
        return quiet("folder", hebrew ? "iw" : "en", label.replace('\0', ' '), path);
    }

    /** From a box: one of the few settings that every app may change. */
    static boolean setting(String table, String name, String value) {
        return send("setting", table, name, value == null ? "" : value);
    }

    /** As send(), for what may well be refused. */
    private static boolean quiet(String... words) {
        byte[] bytes = String.join("\0", words).getBytes(StandardCharsets.UTF_8);
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_WRONLY, 0);
            try {
                return Os.write(shell, bytes, 0, bytes.length) == bytes.length;
            } finally {
                Os.close(shell);
            }
        } catch (Exception e) {
            if (!words[0].equals("boxed")) Main.step(words[0] + (words.length > 1 ? " " + words[1] : "") + ": " + e.getMessage());
            return false;
        }
    }

    /** Where the engine writes down what only this app needs. */
    static java.io.File own(String file) {
        java.io.File folder = new java.io.File("/data/system/boxes", Packages.sThis.mPackage.packageName);
        folder.mkdirs();
        return new java.io.File(folder, file);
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

    /** The longest that is asked and answered here at once (runtime/engine.h: kMostAsked). */
    private static final int MOST = 2 << 20;

    /** An intent that was too long for the command line of this process.  It waits only once. */
    static String waiting(String id) throws android.system.ErrnoException, java.io.IOException {
        byte[] bytes = ("waiting\0" + id).getBytes(StandardCharsets.UTF_8), answer = new byte[MOST];
        FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_RDWR, 0);
        try {
            Os.write(shell, bytes, 0, bytes.length);
            return new String(answer, 0, Os.read(shell, answer, 0, answer.length), StandardCharsets.UTF_8);
        } finally {
            Os.close(shell);
        }
    }

    /** What another process asked this app to open, or null. */
    static Intent asked() {
        byte[] bytes = new byte[MOST];
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_RDONLY, 0);
            try {
                int size = Os.read(shell, bytes, 0, bytes.length);
                return size <= 0 ? null : Extras.read(new String(bytes, 0, size, StandardCharsets.UTF_8));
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
        return intent == null ? send("app", name) : send("app", name, "--intent=" + Extras.text(intent));
    }

    /** The person chose a notification of another app: its number, and what as in Notices.chosen().  From the home screen only. */
    static boolean notice(String app, int number, int what) {
        return send("notice", app, String.valueOf(number), String.valueOf(what));
    }

    /** Ends another app at once, whatever it does.  From a part of the system only. */
    static boolean end(String app) {
        return send("end", app);
    }

    /** This process ends now: who opens the app from here on gets a new one. */
    static void leaves(String name) {
        send("leaves", name);
    }

    /** Opens this app in a new process, as this one ends. */
    static void again(String name, Intent intent) {
        send("again", name, "--intent=" + Extras.text(intent));
    }

    /** Opens a page or an address in the program that Windows has for it. */
    static boolean web(Uri address) {
        String scheme = String.valueOf(address.getScheme()).toLowerCase(java.util.Locale.ROOT);
        if (scheme.equals("smsto")) {  // (Windows knows the shorter one)
            address = Uri.fromParts(scheme = "sms", address.getSchemeSpecificPart(), null);
        }
        long began = android.os.SystemClock.uptimeMillis();
        boolean opened = java.util.Set.of("http", "https", "mailto", "tel", "sms", "ms-settings", "ms-settings-connectabledevices", "ms-screenclip").contains(scheme) && send("web", address.toString());
        Main.step("windows opens " + scheme + ": " + opened + ", " + (android.os.SystemClock.uptimeMillis() - began) + " ms");
        return opened;
    }

    /** Shows a file of /data/sent with the program that Windows has for it. */
    static boolean file(String path) {
        return send("file", path);
    }

    /** What Windows tells the person if the app crashes, also if its native code does. */
    static void nameForCrash(String name, String label) {
        send("crash", name, label, Installer.hebrew()
                ? "האפליקציה \u200F\"" + label + "\"\u200F נעצרה.\n\nלפתוח אותה שוב?"
                : label + " stopped.\n\nOpen it again?");
    }

    /** The app stopped: it is written down, and the person is asked whether to open the app again. */
    static void crashed(Throwable error) {
        try (java.io.PrintStream out = new java.io.PrintStream(own("last_crash.txt"), "UTF-8")) {
            out.println(new java.util.Date());
            error.printStackTrace(out);
        } catch (java.io.IOException | RuntimeException e) {  // (or it is not known yet which app this is)
            System.err.println("engine: the crash is not written down: " + e);
        }
        send("crashed");
    }

    private Shell() {}
}
