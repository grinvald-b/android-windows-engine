// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Message;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.net.HttpURLConnection;
import java.net.URL;

/** An app that is a site too: it shows the pages that tests/webstate.ps1 names, and gets the addresses of the site. */
public final class Pages extends Activity {
    private FrameLayout mAll;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        mAll = new FrameLayout(this);
        setContentView(mAll);
        open(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        open(intent);
    }

    private void open(Intent intent) {
        String page = intent.getStringExtra("page");
        // (An intent that is written as an address has ACTION_VIEW too, so it is the address that tells.)
        if (page == null && intent.getData() != null) page = "https://login.test/said?" + Uri.encode("app " + intent.getDataString());
        if (page != null) web().loadUrl(page);
    }

    private WebView web() {
        WebView web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setSupportMultipleWindows(true);
        web.getSettings().setJavaScriptCanOpenWindowsAutomatically(true);
        web.addJavascriptInterface(this, "own");
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView from, boolean dialog, boolean touched, Message result) {
                ((WebView.WebViewTransport) result.obj).setWebView(web());
                result.sendToTarget();
                return true;
            }
        });
        mAll.addView(web);
        return web;
    }

    /** Apps take what a page got when the person signed in, and ask for the rest by themselves. */
    @JavascriptInterface public String ask(String address) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setRequestProperty("Cookie", String.valueOf(CookieManager.getInstance().getCookie(address)));
        try (java.util.Scanner in = new java.util.Scanner(c.getInputStream(), "UTF-8")) {
            return in.useDelimiter("\\A").next();
        } finally {
            c.disconnect();
        }
    }
}
