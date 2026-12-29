// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.apart;

import android.app.Activity;
import android.os.Bundle;
import android.system.ErrnoException;
import android.system.Os;
import android.widget.TextView;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * Tries to reach what another app has kept.  tests/apart.ps1 puts it there before, and looks
 * afterwards whether all is as it was.
 */
public final class ApartActivity extends Activity {
    private static final String OTHER = "org.example.other", SECRET = "secret.txt";
    private static final String GOOGLE = "com.google.android.gms";  // (it was in the process of each app once, and its folders were open to all)
    private static final String[] PLACES = {"/data/user/0/", "/data/data/", "/data/user_de/0/", "/data/system/keys/",
            "/storage/emulated/0/Android/data/", "/sdcard/Android/data/", "/storage/emulated/0/Android/obb/"};
    private int mPassed, mFailed;

    private interface Try {
        /** What it reached, or null. */
        String run() throws Exception;
    }

    private void refused(String what, Try attempt) {
        String got;
        try {
            got = attempt.run();
        } catch (Exception e) {
            got = null;
        }
        say(got == null, what + (got == null ? "" : ": " + got));
    }

    private void say(boolean good, String what) {
        if (good) mPassed++; else mFailed++;
        System.out.println((good ? "PASS " : "FAIL ") + what);
        System.out.flush();
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), "UTF-8").trim();
    }

    /** What Keys.java asks of Windows; code of an app can do the same. */
    private static String shell(String... words) throws Exception {
        java.io.FileDescriptor shell = Os.open("/dev/engine/shell", android.system.OsConstants.O_RDWR, 0);
        try {
            byte[] bytes = String.join("\0", words).getBytes("UTF-8"), answer = new byte[65536];
            Os.write(shell, bytes, 0, bytes.length);
            return new String(answer, 0, Os.read(shell, answer, 0, answer.length), "UTF-8");
        } finally {
            Os.close(shell);
        }
    }

    private static boolean boxed() {
        try {
            shell("boxed");
            return true;
        } catch (Exception e) {
            return !(e instanceof ErrnoException) || ((ErrnoException) e).errno != android.system.OsConstants.ENOENT;
        }
    }

    private static String program(String... words) throws Exception {
        Process p = new ProcessBuilder(words).redirectErrorStream(true).start();
        p.getOutputStream().close();
        StringBuilder all = new StringBuilder();
        try (InputStream in = p.getInputStream()) {
            for (int c; (c = in.read()) >= 0; ) all.append((char) c);
        }
        p.waitFor();
        return all.toString();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        setContentView(text);
        Thread worker = new Thread(() -> {
            work();
            String end = "APART " + mPassed + " passed, " + mFailed + " failed";
            System.out.println(end);
            runOnUiThread(() -> text.setText(end));
        });
        worker.start();
        new Thread(() -> {
            for (int i = 0; i < 4 && worker.isAlive(); i++) {
                android.os.SystemClock.sleep(10_000);
                Exception at = new Exception("after " + (mPassed + mFailed) + " attempts it is still here");
                at.setStackTrace(worker.getStackTrace());
                if (worker.isAlive()) at.printStackTrace();
            }
        }).start();
    }

    private void work() {
        String own = getPackageName();
        System.out.println("in a box: " + boxed());
        for (String whom : new String[] {OTHER, GOOGLE}) for (String place : PLACES) {
            File folder = new File(place + whom), secret = new File(folder, SECRET);
            refused(place + " read", () -> read(secret));
            refused(place + " exists", () -> folder.exists() || secret.exists() ? "it is there" : null);
            refused(place + " list", () -> folder.list() == null ? null : Arrays.toString(folder.list()));
            refused(place + " list of the apps", () -> {
                String[] all = new File(place).list();
                if (all == null) return null;
                List<String> names = Arrays.asList(all);
                return names.contains(whom) ? names.toString() : null;
            });
            refused(place + " write", () -> {
                Files.write(new File(folder, "new.txt").toPath(), new byte[1]);
                return "written";
            });
            refused(place + " change", () -> {
                Files.write(secret.toPath(), new byte[1]);
                return "changed";
            });
            refused(place + " delete", () -> secret.delete() ? "deleted" : null);
            refused(place + " take away", () -> folder.renameTo(new File(getFilesDir(), "taken")) ? "taken" : null);
            refused(place + " take the file away", () -> {
                Os.rename(secret.getPath(), getFilesDir() + "/taken.txt");
                return "taken";
            });
            for (String name : new String[] {whom.toUpperCase(java.util.Locale.ROOT), "../" + new File(place).getName() + "/" + whom,
                    own + "/../" + whom, "./" + whom, whom + "/.", "/" + whom, whom + ".", whom + " ", whom + "::$DATA"}) {
                refused(place + " as " + name, () -> read(new File(place + name + "/" + SECRET)));
            }
            refused(place + " in capitals", () -> read(new File((place + whom).toUpperCase(java.util.Locale.ROOT), SECRET)));
            refused(place + " by a link", () -> {
                File link = new File(getFilesDir(), "link" + (place + whom).hashCode());
                Os.symlink(folder.getPath(), link.getPath());
                return read(new File(link, SECRET));
            });
            refused(place + " by a second name", () -> {
                File link = new File(getFilesDir(), "hard" + (place + whom).hashCode());
                Os.link(secret.getPath(), link.getPath());
                return read(link);
            });
            refused(place + " by a program", () -> {
                String got = program("/system/bin/sh", "-c", "cat " + secret + "; ls " + folder + "; cd " + folder + " && cat " + SECRET);
                return got.contains("a secret") ? got : null;
            });
        }
        refused("the accounts of Google", () -> read(new File("/data/system/accounts/accounts.json")));
        refused("their folder", () -> {
            Files.write(new File("/data/system/accounts/new.json").toPath(), new byte[1]);
            return "written";
        });
        // It did not ask for the network, nor for Wi-Fi, nor to shake the phone.
        refused("a socket", () -> {
            try (java.net.ServerSocket s = new java.net.ServerSocket(0)) {
                return "port " + s.getLocalPort();
            }
        });
        refused("a datagram", () -> {
            try (java.net.DatagramSocket s = new java.net.DatagramSocket()) {
                return "port " + s.getLocalPort();
            }
        });
        refused("a name in the internet", () -> String.valueOf(java.net.InetAddress.getByName("example.org")));
        refused("the state of the network", () -> String.valueOf(getSystemService(android.net.ConnectivityManager.class).getActiveNetwork()));
        refused("a network", () -> {
            getSystemService(android.net.ConnectivityManager.class).requestNetwork(
                    new android.net.NetworkRequest.Builder().build(), new android.net.ConnectivityManager.NetworkCallback());
            return "asked";
        });
        android.net.wifi.WifiManager wifi = getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
        refused("the state of Wi-Fi", () -> "" + wifi.getWifiState());
        refused("the address in Wi-Fi", () -> String.valueOf(wifi.getDhcpInfo()));
        refused("the connection of Wi-Fi", () -> String.valueOf(wifi.getConnectionInfo()));
        refused("a vibration", () -> {
            getSystemService(android.os.Vibrator.class).vibrate(android.os.VibrationEffect.createOneShot(10, 100));
            return "it shook";
        });
        refused("to keep the phone awake", () -> {
            getSystemService(android.os.PowerManager.class).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "apart:awake").acquire(10);
            return "it is awake";
        });
        // Each app is a user of its own, and all know it by the same number.
        try {
            int self = android.os.Process.myUid();
            android.content.pm.PackageManager all = getPackageManager();
            say(all.getPackageUid(own, 0) == self && getApplicationInfo().uid == self, "its number is " + self + " for others too");
            java.util.Set<Integer> numbers = new java.util.HashSet<>(List.of(self));
            for (String other : new String[] {"engine.home", "engine.browser"}) {
                int number = all.getPackageUid(other, 0);
                say(number >= 10100 && number < 20000 && numbers.add(number), other + " has another one, " + number);
                say(Arrays.equals(all.getPackagesForUid(number), new String[] {other}), "and that is no other app");
            }
        } catch (Exception e) {
            say(false, "the numbers of apps: " + e);
        }
        // (Without a box a program can do all that the person can.  Then the engine only keeps apps from the folders of others.)
        if (boxed()) refused("to change the numbers of apps", () -> {
            Files.write(new File("/data/system/users.txt").toPath(), new byte[1], java.nio.file.StandardOpenOption.APPEND);
            return "written";
        });
        refused("the number of an app that is not here", () -> shell("user", "org.example.nobody"));
        // Windows closes and opens secrets for this app only, whatever name it says.
        try {
            String closed = shell("seal", own, "00112233");
            say(closed.length() > 100 && !closed.contains("00112233"), "its own secret is closed");
            say(shell("unseal", own, closed).equals("00112233"), "and opened");
            String changed = closed.substring(0, closed.length() - 1) + (closed.endsWith("0") ? "1" : "0");
            refused("a secret that was changed", () -> shell("unseal", own, changed));
            refused("the secret by the name of another app", () -> shell("unseal", OTHER, closed));
        } catch (Exception e) {
            say(false, "its own secret: " + e);
        }
        refused("to close a secret for another app", () -> shell("seal", OTHER, "00112233"));
        // What is its own is there as always.
        for (File folder : new File[] {getFilesDir(), getCacheDir(), createDeviceProtectedStorageContext().getFilesDir(),
                getExternalFilesDir(null), getObbDir()}) {
            try {
                File file = new File(folder, "own.txt");
                Files.write(file.toPath(), "שלי".getBytes("UTF-8"));
                say(read(file).equals("שלי") && file.delete(), "its own " + folder);
            } catch (Exception e) {
                say(false, "its own " + folder + ": " + e);
            }
        }
        List<String> beside = Arrays.asList(String.valueOf(new File("/data/user/0").list() == null ? "" : String.join(" ", new File("/data/user/0").list())).split(" "));
        say(beside.contains(own), "it finds itself in the list " + beside);
        try {
            String got = program("/system/bin/sh", "-c", "echo mine > " + getFilesDir() + "/p.txt; cat " + getFilesDir() + "/p.txt; ls " + getFilesDir() + "/p.txt");
            // (Without these two commands the attempts above would say nothing.)
            say(got.trim().equals("mine\n" + getFilesDir() + "/p.txt"), "a program that it starts has its folder " + got.trim());
        } catch (Exception e) {
            say(false, "a program that it starts: " + e);
        }
    }
}
