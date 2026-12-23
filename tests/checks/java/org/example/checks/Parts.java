// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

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
import android.os.IBinder;

import java.util.concurrent.CountDownLatch;

/** The parts of an app that are not screens. */
public final class Parts {
    static final CountDownLatch HEARD = new CountDownLatch(1), STARTED = new CountDownLatch(1);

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

    private Parts() {}
}
