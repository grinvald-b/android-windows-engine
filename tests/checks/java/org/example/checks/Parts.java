// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.accounts.Account;
import android.accounts.AccountAuthenticatorResponse;
import android.accounts.AccountManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;

import java.util.concurrent.CountDownLatch;

/** The parts of an app that are not screens. */
public final class Parts {
    static final CountDownLatch HEARD = new CountDownLatch(1), STARTED = new CountDownLatch(1);

    /** Runs until it is stopped. */
    public static final class Steady extends Service {
        @Override public IBinder onBind(Intent intent) {
            return null;
        }
    }

    public static final class Helper extends Service {
        final class Link extends Binder {
            int twice(int n) {
                return 2 * n;
            }
        }

        @Override public int onStartCommand(Intent intent, int flags, int id) {
            STARTED.countDown();
            stopSelf();
            return START_NOT_STICKY;
        }

        @Override public IBinder onBind(Intent intent) {
            return new Link();
        }
    }

    public static final class Listener extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if ("hear".equals(intent.getAction())) HEARD.countDown();
        }
    }

    public static final class Shelf extends ContentProvider {
        @Override public boolean onCreate() {
            return true;
        }

        @Override public Cursor query(Uri uri, String[] columns, String where, String[] values, String order) {
            MatrixCursor c = new MatrixCursor(new String[] {"name"});
            c.addRow(new Object[] {uri.getLastPathSegment()});
            return c;
        }

        @Override public String getType(Uri uri) {
            return "text/plain";
        }

        @Override public Uri insert(Uri uri, ContentValues values) {
            return Uri.withAppendedPath(uri, values.getAsString("name"));
        }

        @Override public int delete(Uri uri, String where, String[] values) {
            return 1;
        }

        @Override public int update(Uri uri, ContentValues v, String where, String[] values) {
            return 1;
        }
    }

    /** As an app that plays music: it goes on for a while. */
    public static final class Player extends Service {
        @Override public int onStartCommand(Intent intent, int flags, int id) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("music", "Music", NotificationManager.IMPORTANCE_LOW));
            startForeground(7, new Notification.Builder(this, "music").setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle("שיר").setContentText("זמר").build());
            new Handler().postDelayed(this::stopSelf, 30_000);
            return START_NOT_STICKY;
        }

        @Override public IBinder onBind(Intent intent) {
            return null;
        }
    }

    /** Makes accounts. */
    public static final class Keeper extends Service {
        @Override public IBinder onBind(Intent intent) {
            return new Maker(this).getIBinder();
        }
    }

    private static final class Maker extends android.accounts.AbstractAccountAuthenticator {
        private final Context mContext;

        Maker(Context context) {
            super(context);
            mContext = context;
        }

        private static Bundle facts(Account account) {
            Bundle facts = new Bundle();
            facts.putString(AccountManager.KEY_ACCOUNT_NAME, account.name);
            facts.putString(AccountManager.KEY_ACCOUNT_TYPE, account.type);
            return facts;
        }

        @Override public Bundle addAccount(AccountAuthenticatorResponse answer, String type, String token, String[] features,
                Bundle options) {
            Account account = new Account("new", type);
            AccountManager.get(mContext).addAccountExplicitly(account, null, null);
            answer.onResult(facts(account));  // (a null below means: the answer comes this way)
            return null;
        }

        @Override public Bundle getAuthToken(AccountAuthenticatorResponse answer, Account account, String kind, Bundle options) {
            Bundle result = facts(account);
            result.putString(AccountManager.KEY_AUTHTOKEN, kind + " of " + account.name);
            return result;
        }

        @Override public Bundle hasFeatures(AccountAuthenticatorResponse answer, Account account, String[] features) {
            Bundle result = new Bundle();
            result.putBoolean(AccountManager.KEY_BOOLEAN_RESULT, features[0].equals("good"));
            return result;
        }

        @Override public Bundle editProperties(AccountAuthenticatorResponse answer, String type) {
            throw new UnsupportedOperationException();
        }

        @Override public Bundle confirmCredentials(AccountAuthenticatorResponse answer, Account account, Bundle options) {
            return null;
        }

        @Override public String getAuthTokenLabel(String kind) {
            return kind;
        }

        @Override public Bundle updateCredentials(AccountAuthenticatorResponse answer, Account account, String kind, Bundle options) {
            return null;
        }
    }

    private Parts() {}
}
