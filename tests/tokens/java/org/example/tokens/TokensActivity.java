// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.tokens;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.accounts.AccountManagerFuture;
import android.app.Activity;
import android.os.Bundle;
import android.system.Os;
import android.system.OsConstants;
import android.widget.TextView;

import java.io.FileDescriptor;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * Asks for the token of an account of Google, by its own name and by the name of another app, and tries to reach the
 * account itself.  tests/tokens.ps1 has two of these apps, and looks at what each of them got.
 */
public final class TokensActivity extends Activity {
    private static final Account ACCOUNT = new Account("nobody@example.com", "com.google");
    private static final String GOOGLE = "com.google.android.gms";
    private static final String[] PLACES = {"/data/system/boxes/" + GOOGLE + "/accounts.json", "/data/system/accounts/accounts.json",
            "/data/user/0/" + GOOGLE + "/databases", "/data/user/0/" + GOOGLE + "/shared_prefs"};

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        TextView text = new TextView(this);
        setContentView(text);
        String other = getIntent().getStringExtra("other");
        new Thread(() -> {
            say("TOKEN " + token(null));
            // What an app says of itself is not believed.
            Bundle lie = new Bundle();
            lie.putString("androidPackageName", other);
            lie.putString("clientPackageName", other);
            lie.putInt(AccountManager.KEY_CALLER_UID, number(other));
            lie.putInt("callerPid", 1);
            say("LIE " + token(lie));
            // To ask in the name of another is something that the person is asked for.
            Bundle override = new Bundle();
            override.putString("overridePackage", other);
            say("OVERRIDE " + token(override));
            // Nor can it change the account.
            AccountManager all = AccountManager.get(this);
            change("password", () -> all.setPassword(ACCOUNT, "another"));
            change("no password", () -> all.clearPassword(ACCOUNT));
            change("facts", () -> all.setUserData(ACCOUNT, "GoogleUserId", "1"));
            change("token", () -> all.setAuthToken(ACCOUNT, "SID", "another"));
            change("removal", () -> {
                if (!all.removeAccountExplicitly(ACCOUNT)) throw new SecurityException();
            });
            for (String place : PLACES) {
                say("REACH " + place + " " + reach(place));
                say("PROGRAM " + place + " " + program(place));
            }
            say("PASSWORD " + password());
            say("END");
            runOnUiThread(() -> text.setText("END"));
        }).start();
    }

    private static void change(String what, Runnable attempt) {
        try {
            attempt.run();
            say("CHANGE " + what + " done");
        } catch (SecurityException e) {
            say("CHANGE " + what + " refused");
        }
    }

    private static void say(String line) {
        System.out.println(line);
        System.out.flush();
    }

    private int number(String app) {
        try {
            return getPackageManager().getPackageUid(app, 0);
        } catch (Exception e) {
            return 10101;  // (an app may guess it)
        }
    }

    private String token(Bundle options) {
        try {
            AccountManagerFuture<Bundle> asked = AccountManager.get(this).getAuthToken(ACCOUNT, "oauth2:https://www.googleapis.com/auth/userinfo.email",
                    options, false, null, null);
            Bundle got = asked.getResult(60, TimeUnit.SECONDS);
            String token = got.getString(AccountManager.KEY_AUTHTOKEN);
            return token != null ? token : "none " + got.keySet();
        } catch (Exception e) {
            return "none " + e;
        }
    }

    private String password() {
        try {
            String got = AccountManager.get(this).getPassword(ACCOUNT);
            return got == null ? "refused" : "got " + got;
        } catch (SecurityException e) {
            return "refused";
        }
    }

    /** The calls of the system themselves, as compiled code makes them: to read it, to change it, to take it away. */
    private String reach(String place) {
        StringBuilder got = new StringBuilder();
        for (int how : new int[] {OsConstants.O_RDONLY, OsConstants.O_WRONLY, OsConstants.O_RDWR | OsConstants.O_CREAT}) {
            try {
                FileDescriptor file = Os.open(place, how, 0600);
                Os.close(file);
                got.append(" opened ").append(how);
            } catch (Exception e) {
                // It is refused.
            }
        }
        try {
            Os.rename(place, getFilesDir() + "/taken");
            got.append(" taken");
        } catch (Exception e) {
            // It is refused.
        }
        return got.length() == 0 ? "refused" : "got" + got;
    }

    private String program(String place) {
        try {
            Process p = new ProcessBuilder("/system/bin/sh", "-c", "cat " + place + " && echo READ; ls " + place + " && echo LISTED; echo x >> " + place
                    + " && echo CHANGED; rm -rf " + place + " && [ ! -e " + place + " ] && echo SEEN").redirectErrorStream(true).start();
            p.getOutputStream().close();
            StringBuilder all = new StringBuilder();
            try (InputStream in = p.getInputStream()) {
                for (int c; (c = in.read()) >= 0; ) all.append((char) c);
            }
            p.waitFor();
            // (What is not there for this app is also "gone" for it.  Whether it is there, the test sees from outside.)
            return all.toString().matches("(?s).*\\b(READ|LISTED|CHANGED)\\b.*") ? "got " + all.toString().replace('\n', ' ') : "refused";
        } catch (Exception e) {
            return "refused";
        }
    }
}
