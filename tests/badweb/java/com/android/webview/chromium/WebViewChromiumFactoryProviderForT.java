// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package com.android.webview.chromium;

/** An update of the browser engine that takes the app down as soon as it is asked for (tests/engines.ps1). */
public final class WebViewChromiumFactoryProviderForT {
    static {
        System.err.println("the bad browser engine is here");
        Runtime.getRuntime().halt(77);
    }
}
