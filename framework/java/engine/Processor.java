// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.pm.ApplicationInfo;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The kinds of processors that an app has code for.  Code for x86-64 runs as it
 * is.  An app that has none, but has some for ARM64, gets that translated while
 * it runs (native/bridge.c); Android itself, and the Java code of the app, do not
 * need it.
 */
final class Processor {
    static final String OWN = "x86_64", ARM64 = "arm64-v8a";
    private static final File TRANSLATOR = new File("/system/lib64/libberberis_arm64.so");

    /** Then what an app has for ARM64 is taken even if it has something better. */
    private static final File FOR_TESTS = new File("/data/system/arm64_first");

    static Set<String> kinds(List<String> files) throws IOException {
        Set<String> kinds = new HashSet<>();
        for (String file : files) {
            try (ZipFile zip = new ZipFile(file)) {
                for (ZipEntry entry : Collections.list(zip.entries())) {
                    String[] parts = entry.getName().split("/");
                    if (parts.length == 3 && parts[0].equals("lib") && parts[2].endsWith(".so")) kinds.add(parts[1]);
                }
            }
        }
        return kinds;
    }

    /** The kind that this app runs with here, or null if it has code, and none that can. */
    static String of(List<String> files) throws IOException {
        Set<String> kinds = kinds(files);
        boolean arm = kinds.contains(ARM64) && TRANSLATOR.exists();
        if (arm && FOR_TESTS.exists()) return ARM64;
        return kinds.isEmpty() || kinds.contains(OWN) ? OWN : arm ? ARM64 : null;
    }

    /** This process is for that app from now on. */
    static void become(ApplicationInfo app) {
        if (!ARM64.equals(app.primaryCpuAbi)) return;
        Main.step("its code is for ARM64, and is translated");
        try {
            android.system.Os.setenv("ENGINE_CODE_CACHE", app.dataDir + "/code_cache", true);
            new File(app.dataDir, "code_cache").mkdirs();
            // An app cannot change this one, only what stands behind: the defaults.
            ((java.util.Properties) Native.field(java.util.Properties.class, "defaults").get(System.getProperties()))
                    .put("os.arch", "aarch64");
        } catch (Exception e) {
            System.err.println("engine: " + e);
        }
    }
}
