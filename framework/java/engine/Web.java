// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.webkit.WebViewFactory;
import android.webkit.WebViewProviderResponse;

/** IWebViewUpdateService: which app shows web pages inside other apps. */
final class Web {
    private static final String NAME = "com.android.webview";
    private final Packages mPackages;

    Web(Packages packages) {
        mPackages = packages;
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
        return new WebViewProviderResponse(info, info == null ? WebViewFactory.LIBLOAD_FAILED_LISTING_WEBVIEW_PACKAGES
                : WebViewFactory.LIBLOAD_SUCCESS);
    }
}
