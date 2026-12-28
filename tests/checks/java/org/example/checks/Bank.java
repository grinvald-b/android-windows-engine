// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.biometrics.BiometricManager;
import android.net.Uri;
import android.os.Bundle;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * An app that lets people in as banks, brokers and the state do: a site in the browser asks who it is and calls the app
 * back, the app gives what it got from there for a pass, and the next time the finger is enough.  The site is that of
 * tests/fake_devices.py, and tests/phone.ps1 is the person.
 */
final class Bank {
    private static final String SITE = "http://localhost:8135/gov", BACK = "org.example.checks.bank://back";
    private static final int ALL = BiometricManager.Authenticators.BIOMETRIC_STRONG | BiometricManager.Authenticators.DEVICE_CREDENTIAL;
    private static final LinkedBlockingQueue<Uri> sBack = new LinkedBlockingQueue<>();

    /** The browser calls this one. */
    public static final class Back extends Activity {
        @Override protected void onCreate(Bundle saved) {
            super.onCreate(saved);
            sBack.add(getIntent().getData());
            finish();
        }
    }

    private static void must(boolean yes, String otherwise) {
        if (!yes) throw new AssertionError(otherwise);
    }

    /** Form: its button sends one, and is no link. */
    private static Uri site(Activity a, String state, boolean form, int seconds) throws InterruptedException {
        sBack.clear();
        Uri.Builder page = Uri.parse(SITE).buildUpon().appendQueryParameter("back", BACK).appendQueryParameter("state", state);
        if (form) page.appendQueryParameter("form", "1");
        a.startActivity(new Intent(Intent.ACTION_VIEW, page.build()).addCategory(Intent.CATEGORY_BROWSABLE));
        return sBack.poll(seconds, TimeUnit.SECONDS);
    }

    static String check(Activity a, String what) throws Exception {
        switch (what) {
            case "a bank": return enter(a, false);
            case "a bank with a form": return enter(a, true);
            case "a bank again": return again(a);
            case "a bank refused": return refused(a);
            case "a bank without anybody": return nobody(a);
            default: throw new IllegalArgumentException(what);
        }
    }

    static String enter(Activity a, boolean form) throws Exception {
        a.getSharedPreferences("bank", 0).edit().clear().commit();
        String state = UUID.randomUUID().toString();
        Uri back = site(a, state, form, 60);
        must(back != null, "the site did not call");
        must(state.equals(back.getQueryParameter("state")), "it calls about something else: " + back);
        HttpURLConnection c = (HttpURLConnection) new URL(SITE + "/pass?code=" + Uri.encode(back.getQueryParameter("code"))).openConnection();
        must(c.getResponseCode() == 200, "no pass: " + c.getResponseCode());
        String pass;
        try (InputStream in = c.getInputStream()) {
            pass = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        must(pass.contains("ישראלה"), "the pass says " + pass);
        a.getSharedPreferences("bank", 0).edit().putString("pass", pass).commit();
        return again(a);
    }

    /** It was open before, and knows who it is. */
    static String again(Activity a) throws Exception {
        SharedPreferences kept = a.getSharedPreferences("bank", 0);
        must(kept.contains("pass"), "it forgot who it is");
        String said = Person.ask(a, ALL, null, 0);
        must(said.startsWith("yes"), "the finger: " + said);
        return "in: " + kept.getString("pass", "");
    }

    /** The person says no to Windows. */
    static String refused(Activity a) throws Exception {
        String said = Person.ask(a, ALL, null, 0);
        must(said.equals("no 10"), "the person said no, and the app heard " + said);
        return said;
    }

    /** The person leaves the bank, and then closes the browser: nobody comes back.  (It may take 40 seconds to open.) */
    static String nobody(Activity a) throws Exception {
        SharedPreferences kept = a.getSharedPreferences("bank", 0);
        kept.edit().remove("pass").commit();
        Uri back = site(a, "nobody", false, 50);
        must(back == null, "nobody said yes, and the app heard " + back);
        must(!kept.contains("pass"), "somebody is in");
        return "nobody came in";
    }

    private Bank() {}
}
