// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.arm;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.util.Arrays;
import java.util.concurrent.Callable;

/** An app whose native code is only for ARM64: it calculates there, and shows what came back. */
public class ArmActivity extends Activity {
    static native int add(int a, int b);
    static native String machine();
    static native long primes(int below);
    static native int caught(int what);
    static native double many(int a, long b, float c, double d, short e, byte f, boolean g, char h, int i, long j, float k,
            double l, float m, double n, float o, double p, float q, double r, int s);
    static native int callBack(int times);
    static native String text(String given);
    static native void reverse(int[] array);
    static native float neon();
    static native long threads();
    static native String words(int milliseconds, int threads);
    static native long written();
    static native int attached();
    static native long fault();
    static native void complain(String why);
    static native String file(String path);
    static native double work(int rounds);
    static native long registered(long a, long b);
    static native String processors();
    static native String abilities();

    static int square(int x) {
        return x * x;
    }

    private LinearLayout mList;
    private int mPassed, mFailed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        new File(getFilesDir(), "done.txt").delete();
        mList = new LinearLayout(this);
        mList.setOrientation(LinearLayout.VERTICAL);
        mList.setPadding(24, 16, 24, 16);
        ScrollView all = new ScrollView(this);
        all.addView(mList);
        setContentView(all);
        new Thread(this::run, "tests").start();
    }

    private void run() {
        check("load", null, () -> {
            System.loadLibrary("calc");
            return null;
        });
        check("add", 1234 + 5678, () -> add(1234, 5678));
        boolean arm = getApplicationInfo().nativeLibraryDir.endsWith("arm64");
        check("machine", arm ? "ARM64 code, aarch64" : "x86-64 code, x86_64", ArmActivity::machine);
        check("os.arch", arm ? "aarch64" : "x86_64", () -> System.getProperty("os.arch"));
        check("processors", Runtime.getRuntime().availableProcessors() + " processors", ArmActivity::processors);
        say("ABILITIES " + abilities(), Color.BLACK);
        check("primes below 1000000", 78498L, () -> primes(1_000_000));
        check("C++ exception", 77, () -> caught(77));
        check("many arguments", 1 + 4.0 + 9 + 16 + 25 + 36 + 7 + 64 + 81 + 100 + 121 + 144 + 169 + 196 + 225 + 256 + 289 + 324 + 361,
                () -> many(1, 2, 3, 4, (short) 5, (byte) 6, true, (char) 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19));
        check("calls to Java", 333833500, () -> callBack(1000));
        check("text", "שלום ARM|12|2.500", () -> text("שלום ARM"));
        check("array", "[4, 3, 2, 1, 0]", () -> {
            int[] a = {0, 1, 2, 3, 4};
            reverse(a);
            return Arrays.toString(a);
        });
        check("NEON", 4208f, ArmActivity::neon);
        check("threads and atomics", 400004L, ArmActivity::threads);
        check("numbers as words", "right", () -> words(1000, 1));
        say("SPEED " + written() + " numbers as words in a second", Color.BLACK);
        check("numbers as words, four at once", "right", () -> words(2000, 4));
        check("numbers as words, while Java cleans", "right", () -> {
            // (All the time the threads are stopped where they are, so that Java can clean its memory.)
            Thread cleans = new Thread(() -> { while (!Thread.interrupted()) System.gc(); });
            cleans.start();
            try {
                return words(3000, 4);
            } finally {
                cleans.interrupt();
                cleans.join();
            }
        });
        check("a native thread calls Java", 144, ArmActivity::attached);
        check("a caught signal", 0x1230L, ArmActivity::fault);
        check("a Java exception", "java.lang.IllegalStateException: סיבה", () -> {
            try {
                complain("סיבה");
                return "nothing";
            } catch (IllegalStateException e) {
                return e.toString();
            }
        });
        check("a file", "from ARM64 64", () -> file(new File(getFilesDir(), "arm.txt").getPath()));
        check("a program", "9592 primes, 3 words, מתוך Java|3", () -> {
            String folder = getApplicationInfo().nativeLibraryDir;
            ProcessBuilder all = new ProcessBuilder(folder + "/libprogram.so", "100000", "--other").redirectErrorStream(true);
            all.environment().put("LD_LIBRARY_PATH", folder);
            Process process = all.start();
            process.getOutputStream().write("מתוך Java\n".getBytes("UTF-8"));
            process.getOutputStream().close();
            String said = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream(), "UTF-8")).readLine();
            return said + "|" + process.waitFor();
        });
        check("a registered method", 6_000_000_000_000L, () -> registered(2_000_000, 3_000_000));
        long start = SystemClock.elapsedRealtimeNanos();
        try {
            work(20_000_000);
            say("SPEED 20 million rounds in " + (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000 + " ms", Color.BLACK);
        } catch (Throwable e) {
            say("FAIL speed: " + e, Color.RED);
        }
        String end = "ARM64 " + mPassed + " passed, " + mFailed + " failed";
        say(end + "; " + System.getProperty("os.arch") + ", " + Arrays.toString(Build.SUPPORTED_ABIS) + ", "
                + getApplicationInfo().nativeLibraryDir, Color.BLACK);
        // Whoever waits for the end waits for this file, and not for a time that is long enough today.
        try (java.io.FileWriter done = new java.io.FileWriter(new File(getFilesDir(), "done.txt"))) {
            done.write(end);
        } catch (java.io.IOException e) {
            say("FAIL the end: " + e, Color.RED);
        }
    }

    private void check(String name, Object wanted, Callable<Object> work) {
        long start = SystemClock.uptimeMillis();
        Object got;
        try {
            got = work.call();
        } catch (Throwable e) {
            got = e;
            e.printStackTrace(System.out);
        }
        boolean right = wanted == null ? got == null : wanted.equals(got);
        if (right) mPassed++; else mFailed++;
        say((right ? "PASS " : "FAIL ") + name + ": " + got + (right ? "" : ", not " + wanted) + " ("
                + (SystemClock.uptimeMillis() - start) + " ms)", right ? 0xFF1B7F3B : Color.RED);
    }

    private void say(String words, int color) {
        System.out.println(words);
        System.out.flush();
        runOnUiThread(() -> {
            TextView t = new TextView(this);
            t.setText(words);
            t.setTextSize(13);
            t.setTextColor(color);
            mList.addView(t);
        });
    }
}
