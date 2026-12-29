// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.signin;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import android.widget.TextView;

import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.safetynet.SafetyNet;
import com.google.android.gms.tasks.Task;
import com.google.android.play.core.integrity.IntegrityManagerFactory;
import com.google.android.play.core.integrity.IntegrityServiceException;
import com.google.android.play.core.integrity.IntegrityTokenRequest;

import java.io.FileOutputStream;
import java.io.IOException;

/**
 * What an app hears of Google's services when they are there, when they are not, and when they do not have what it wants.
 * It writes one line for each question: its name, "says" or "fails", what, and after how many milliseconds.
 */
public class ServicesActivity extends Activity {
    private static final String NONCE = "bm9ib2R5IGlzIGFza2VkIGZvciBhbnl0aGluZyBoZXJl";
    private TextView mSaid;
    private int mWaits;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        mSaid = new TextView(this);
        mSaid.setFitsSystemWindows(true);
        setContentView(mSaid);
        deleteFile("services.txt");
        long now = SystemClock.uptimeMillis();
        write("available", "says " + GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this), now);
        // (The number of a project in Google's cloud that is nobody's.)
        ask("integrity", () -> IntegrityManagerFactory.create(this).requestIntegrityToken(
                IntegrityTokenRequest.builder().setNonce(NONCE).setCloudProjectNumber(1234567890L).build()));
        ask("safetynet", () -> SafetyNet.getClient(this).attest(NONCE.getBytes(), "nobody"));
        unknown();
    }

    private interface Question<T> { Task<T> ask(); }

    private <T> void ask(String name, Question<T> question) {
        long since = SystemClock.uptimeMillis();
        mWaits++;
        try {
            question.ask().addOnCompleteListener(task -> {
                Exception e = task.getException();
                write(name, task.isSuccessful() ? "says something" : "fails " + (e instanceof IntegrityServiceException i ? "" + i.getErrorCode()
                        : e instanceof ApiException a ? "" + a.getStatusCode() : "without a number") + " " + e, since);
                done();
            });
        } catch (RuntimeException e) {
            write(name, "throws " + e, since);
            done();
        }
    }

    /** A service that Google never had. */
    private void unknown() {
        long since = SystemClock.uptimeMillis();
        boolean there = bindService(new Intent("com.google.android.gms.example.service.START").setPackage("com.google.android.gms"), new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {}
            @Override public void onServiceDisconnected(ComponentName name) {}
        }, Context.BIND_AUTO_CREATE);
        write("unknown", there ? "says something" : "fails", since);
    }

    private void done() {
        if (--mWaits == 0) write("all", "says done", SystemClock.uptimeMillis());
    }

    private void write(String name, String what, long since) {
        String line = name + " " + what.replace('\n', ' ') + " after " + (SystemClock.uptimeMillis() - since);
        mSaid.append(line + "\n");
        Log.i("services", line);
        try (FileOutputStream out = openFileOutput("services.txt", MODE_APPEND)) {
            out.write((line + "\n").getBytes());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
