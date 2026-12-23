// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Makes machine code of an app's own classes, with Android's compiler and where Android keeps it:
 * oat/x86_64 beside the APK.  It is done once, in another process and with little priority, while
 * the app is open the first time; the next time ART finds it.  Until then, and for what is not
 * in it, the interpreter does the work.
 */
final class Faster {
    private static final String FILTER = "speed", IMAGE = "/data/boot/boot.art", KIND = "x86_64";
    /** So that opening an app does not become slower by it. */
    private static final int LATER = 15_000;

    static void later() {
        Main.handler().postDelayed(() -> new Thread(() -> {
            try {
                make();
            } catch (Throwable e) {  // the app itself does not need it
                System.err.println("engine: not compiled: " + e);
            }
        }, "compile").start(), LATER);
    }

    /** False: something did not work, and the log says what. */
    static synchronized boolean make() {
        // (Machine code of an app belongs to that of the framework.)
        if (!new File("/data/boot/" + KIND + "/boot.art").exists()) {
            Main.step("the framework is not compiled, so the app is not either");
            return false;
        }
        boolean good = true;
        for (Map.Entry<String, String> one : files().entrySet()) {
            String path = one.getKey(), around = one.getValue();
            // Not what an app makes for itself, nor what belongs to the system.
            if (!path.startsWith(Installed.APPS + "/") || !path.endsWith(".apk")) continue;
            try {
                if (needed(path, around)) good &= compile(path, around);
            } catch (Exception e) {
                Main.step("not compiled: " + path + ": " + e);
                good = false;
            }
        }
        return good;
    }

    /** What ART uses for an APK: "speed" is machine code, "run-from-apk" is nothing. */
    static String state(String path) {
        try {
            Object info = Native.method(dalvik.system.DexFile.class, "getDexFileOptimizationInfo", String.class, String.class)
                    .invoke(null, path, KIND);
            return (String) Native.method(info.getClass(), "getStatus").invoke(info);
        } catch (Exception e) {
            return e.toString();
        }
    }

    /** The files of the app's classes, each with those that its class loader looks in too. */
    private static Map<String, String> files() {
        ClassLoader loader = android.app.ActivityThread.currentApplication().getClassLoader();
        Map<String, String> all = new java.util.concurrent.ConcurrentHashMap<>();
        // (What a class loader is asked for comes to this reporter.)
        dalvik.system.BaseDexClassLoader.setReporter(some -> {
            for (Object path : some.keySet()) all.put((String) path, String.valueOf(some.get(path)));
        });
        try {
            for (; loader instanceof dalvik.system.BaseDexClassLoader; loader = loader.getParent()) {
                ((dalvik.system.BaseDexClassLoader) loader).reportClassLoaderChain();
            }
        } finally {
            dalvik.system.BaseDexClassLoader.setReporter(android());
        }
        return all;
    }

    /** The reporter that Android gives an app at its start. */
    private static dalvik.system.BaseDexClassLoader.Reporter android() {
        try {
            return (dalvik.system.BaseDexClassLoader.Reporter)
                    Native.method(Class.forName("android.app.DexLoadReporter"), "getInstance").invoke(null);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean needed(String path, String around) throws Exception {
        return (Integer) Native.method(dalvik.system.DexFile.class, "getDexOptNeeded", String.class, String.class, String.class,
                String.class, boolean.class, boolean.class).invoke(null, path, KIND, FILTER, around, false, false) != 0;
    }

    private static boolean compile(String path, String around) throws Exception {
        String name = new File(path).getName().replaceAll("\\.apk$", "");
        File folder = new File(new File(path).getParentFile(), "oat/" + KIND);
        folder.mkdirs();
        File code = new File(folder, name + ".odex.new"), facts = new File(folder, name + ".vdex.new");
        String system = System.getProperty("java.boot.class.path");
        List<String> words = new ArrayList<>(List.of("/apex/com.android.art/bin/dex2oat64", "--dex-file=" + path,
                "--dex-location=" + path, "--oat-file=" + code, "--output-vdex=" + facts, "--instruction-set=" + KIND,
                "--instruction-set-variant=" + KIND, "--instruction-set-features=default", "--compiler-filter=" + FILTER,
                "--compilation-reason=install", "--boot-image=" + IMAGE, "--class-loader-context=" + around,
                "--android-root=/system", "--avoid-storing-invocation",
                "--generate-debug-info",  // (the engine finds the methods by it)
                "-j" + Math.max(1, Runtime.getRuntime().availableProcessors() / 2)));
        for (String word : new String[] {"-Xbootclasspath:" + system, "-Xbootclasspath-locations:" + system, "-Xms64m", "-Xmx512m"}) {
            words.add("--runtime-arg");
            words.add(word);
        }
        long start = System.nanoTime();
        java.lang.Process process = new ProcessBuilder(words).redirectErrorStream(true).start();
        process.getOutputStream().close();
        ArrayDeque<String> said = new ArrayDeque<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            for (String line; (line = in.readLine()) != null; ) {
                said.add(line);
                if (said.size() > 30) said.remove();
            }
        }
        int result = process.waitFor();
        long size = code.length() + facts.length();
        // (The code is the last: without the facts beside it, it would be nothing.)
        boolean good = result == 0 && facts.renameTo(new File(folder, name + ".vdex")) && code.renameTo(new File(folder, name + ".odex"));
        Main.step((good ? "compiled " : "not compiled, " + result + ": ") + path + ": " + (System.nanoTime() - start) / 1_000_000 + " ms, "
                + (size >> 10) + " KB");
        if (good) return true;
        System.err.println("engine: dex2oat was: " + String.join("\t", words));
        for (String line : said) System.err.println("engine: dex2oat: " + line);
        code.delete();
        facts.delete();
        return false;
    }

    private Faster() {}
}
