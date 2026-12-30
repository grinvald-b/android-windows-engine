// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.util.Rational;
import android.view.View;

import java.util.List;

/** An app with a film (tests/hands.ps1): a tap makes its window small, and from then on it also gets small when the person goes away. */
public final class SmallActivity extends Activity {
    private static final String PRESSED = "org.example.checks.SMALL";

    private final BroadcastReceiver mPressed = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            say("button");
        }
    };

    private static void say(String what) {
        System.out.println("HANDS small " + what);
    }

    private PictureInPictureParams.Builder params() {
        PendingIntent press = PendingIntent.getBroadcast(this, 0, new Intent(PRESSED).setPackage(getPackageName()), PendingIntent.FLAG_IMMUTABLE);
        return new PictureInPictureParams.Builder().setActions(List.of(new RemoteAction(Icon.createWithResource(this, android.R.drawable.ic_media_pause), "pause", "pause", press)));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        registerReceiver(mPressed, new IntentFilter(PRESSED), Context.RECEIVER_NOT_EXPORTED);
        View film = new View(this);
        film.setBackgroundColor(Color.rgb(0, 120, 90));
        film.setOnClickListener(v -> {
            try {
                enterPictureInPictureMode(params().setAspectRatio(new Rational(5, 1)).build());
                say("may have any shape");
            } catch (IllegalArgumentException e) {
                // so it is on a phone
            }
            say("asked " + (enterPictureInPictureMode(params().setAspectRatio(new Rational(16, 9)).build()) && isInPictureInPictureMode() ? "True" : "False"));
        });
        film.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) say("size " + (r - l) + "x" + (b - t));
        });
        setContentView(film);
    }

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        System.out.println("HANDS the person leaves");
    }

    @Override public void onPictureInPictureModeChanged(boolean small, Configuration now) {
        super.onPictureInPictureModeChanged(small, now);
        say(small ? "True" : "False");
        if (!small) setPictureInPictureParams(params().setAspectRatio(new Rational(9, 16)).setAutoEnterEnabled(true).build());
    }

    @Override protected void onResume() {
        super.onResume();
        say("resumed");
    }

    @Override protected void onStop() {
        super.onStop();
        say("stopped");
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        unregisterReceiver(mPressed);
    }
}
