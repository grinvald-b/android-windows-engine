// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.webkit.WebViewFactory;
import android.webkit.WebViewProviderResponse;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** IWebViewUpdateService: which app shows web pages inside other apps. */
final class Web {
    static final String NAME = "com.android.webview";
    /** Newer ones than the one of Android's image, each in a folder with its number.  Only the setup writes there. */
    private static final File NEWER = new File("/system/webview");
    /** As often as this, one after the other, one may fail to start in an app before the app gets the one before it. */
    private static final int TRIES = 3;
    /** When a start is over for sure, and how often is looked before. */
    private static final long LATE = 20_000, LOOK = 10_000;
    private static File sMarks;  // of this app: a file for each start that has not come to its end
    private static final Set<String> sFailed = new HashSet<>();
    private static File sMark;
    private final Packages mPackages;

    Web(Packages packages) {
        mPackages = packages;
        count(new File(packages.mPackage.applicationInfo.dataDir, "code_cache/engine.webview"));
    }

    // ---------------------------------------------------------------- which one
    /** Where the engine may be, the best first. */
    static List<File> places() {
        List<Long> newer = new ArrayList<>();
        String[] names = NEWER.list();
        for (String name : names == null ? new String[0] : names) {
            if (name.matches("[1-9][0-9]{0,17}") && !sFailed.contains(name)) newer.add(Long.valueOf(name));
        }
        newer.sort(java.util.Collections.reverseOrder());
        List<File> result = new ArrayList<>();
        for (Long number : newer) result.add(new File(NEWER, number.toString()));
        result.add(new File(Installed.SYSTEM, NAME));
        return result;
    }

    /** Which ones did not start in this app.  It is asked once: a process has one engine for as long as it is there. */
    private static void count(File marks) {
        sMarks = marks;
        java.util.Map<String, Integer> times = new java.util.HashMap<>();
        File[] all = marks.listFiles();
        for (File mark : all == null ? new File[0] : all) {
            // (Another process of the app may be starting one right now.)
            if (System.currentTimeMillis() - mark.lastModified() < LATE) continue;
            times.merge(mark.getName().split("-")[0], 1, Integer::sum);
        }
        for (java.util.Map.Entry<String, Integer> one : times.entrySet()) {
            if (one.getValue() < TRIES || !new File(NEWER, one.getKey()).isDirectory()) continue;
            sFailed.add(one.getKey());
            System.err.println("engine: the browser engine " + one.getKey() + " did not start " + one.getValue()
                    + " times in this app, which gets the one before it");
        }
    }

    /** A start of this one begins.  Whether it ends well is seen by a page being there after a while. */
    private static synchronized void begin(PackageInfo info) {
        File place = new File(info.applicationInfo.sourceDir).getParentFile();
        if (sMark != null || !NEWER.equals(place.getParentFile())) return;
        sMark = new File(sMarks, place.getName() + "-" + android.os.Process.myPid() + "-" + System.currentTimeMillis());
        try {
            if (!sMarks.isDirectory() && !sMarks.mkdirs() || !sMark.createNewFile()) throw new IOException("not made");
        } catch (IOException e) {
            System.err.println("engine: a start of the browser engine is not counted: " + sMark + ": " + e);
            return;
        }
        Thread looks = new Thread(() -> {
            for (int i = 0; i < 6; i++) {
                android.os.SystemClock.sleep(LOOK);
                if (!used()) continue;
                works();
                return;
            }
        }, "engine webview");
        looks.setDaemon(true);
        looks.start();
    }

    /** What was counted against this engine is over once it works. */
    private static synchronized void works() {
        if (sMark == null) return;
        String number = sMark.getName().split("-")[0];
        File[] all = sMarks.listFiles((folder, name) -> name.startsWith(number + "-"));
        for (File mark : all == null ? new File[0] : all) mark.delete();
        sMark = null;
        Main.step("the browser engine " + number + " works");
    }

    /** Whether this process showed pages, or was about to. */
    static boolean used() {
        try {
            return Native.field(WebViewFactory.class, "sProviderInstance").get(null) != null;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Chromium keeps new cookies in memory for up to half a minute, and on a phone the process is there for longer than
     * that.  Before it ends here they are written: whoever has just signed in is still signed in the next time.
     */
    static void keep(long patience) {
        if (!used()) return;
        works();
        Thread writes = new Thread(() -> android.webkit.CookieManager.getInstance().flush(), "engine cookies");
        writes.setDaemon(true);
        writes.start();
        try {
            writes.join(patience);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (writes.isAlive()) System.err.println("engine: the cookies were not written in " + patience + " ms");
        else Main.step("the cookies are written");
    }

    PackageInfo getCurrentWebViewPackage() {
        return mPackages.getPackageInfo(NAME, PackageManager.GET_META_DATA | PackageManager.GET_SIGNATURES, 0);
    }

    String getCurrentWebViewPackageName() {
        return getCurrentWebViewPackage() == null ? null : NAME;
    }

    WebViewProviderResponse waitForAndGetProvider() {
        PackageInfo info = getCurrentWebViewPackage();
        if (info != null) begin(info);
        return new WebViewProviderResponse(info, info == null ? WebViewFactory.LIBLOAD_FAILED_LISTING_WEBVIEW_PACKAGES
                : WebViewFactory.LIBLOAD_SUCCESS);
    }
}
