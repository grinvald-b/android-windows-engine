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
