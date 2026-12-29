// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Message;
import android.os.Parcel;
import android.os.RemoteException;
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
        if (intent.hasExtra("tab")) {
            tab(intent.getStringExtra("tab"));
            return;
        }
        String page = intent.getStringExtra("page");
        // (An intent that is written as an address has ACTION_VIEW too, so it is the address that tells.)
        if (page == null && intent.getData() != null) page = "https://login.test/said?" + Uri.encode("app " + intent.getDataString());
        if (page != null) web().loadUrl(page);
    }

    private void say(String words) {
        new Thread(() -> {
            try {
                ask("https://login.test/said?" + Uri.encode(words));
            } catch (Exception e) {
                android.util.Log.e("Pages", words, e);
            }
        }).start();
    }

    private interface Filler {
        void fill(Parcel in);
    }

    /** One call of ICustomTabsService, by its number there. */
    private static int call(IBinder service, int number, Filler filler) throws RemoteException {
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            in.writeInterfaceToken("android.support.customtabs.ICustomTabsService");
            filler.fill(in);
            if (!service.transact(IBinder.FIRST_CALL_TRANSACTION + number, in, out, 0)) return -99;
            out.readException();
            return out.readInt();
        } finally {
            in.recycle();
            out.recycle();
        }
    }

    /** Shows a page in the browser as androidx.browser does it, and tells what the browser says. */
    private void tab(String page) {
        ResolveInfo browser = getPackageManager().resolveActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://")), 0);
        String name = browser == null ? "none" : browser.activityInfo.packageName;
        Intent service = new Intent("android.support.customtabs.action.CustomTabsService").setPackage(name);
        if (getPackageManager().resolveService(service, 0) == null) {
            say("tabs: no service in " + name);
            return;
        }
        Binder session = new Binder() {
            @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) throws RemoteException {
                if (code != FIRST_CALL_TRANSACTION + 1) return super.onTransact(code, in, out, flags);
                in.enforceInterface("android.support.customtabs.ICustomTabsCallback");
                say("tab event " + in.readInt());
                return true;
            }
        };
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceDisconnected(ComponentName part) {}
            @Override public void onServiceConnected(ComponentName part, IBinder binder) {
                try {
                    int warm = call(binder, 1, in -> in.writeLong(0)), made = call(binder, 2, in -> in.writeStrongBinder(session));
                    int sent = call(binder, 7, in -> {
                        in.writeStrongBinder(session);
                        in.writeString("hello");
                        in.writeInt(0);
                    });
                    say("tabs: ready " + warm + " session " + made + " message " + sent);
                } catch (RemoteException e) {
                    say("tabs: " + e);
                }
                Bundle extras = new Bundle();
                extras.putBinder("android.support.customtabs.extra.SESSION", session);
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(page)).setPackage(name).putExtras(extras));
            }
        };
        if (!bindService(service, connection, BIND_AUTO_CREATE | BIND_WAIVE_PRIORITY)) say("tabs: not bound");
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
