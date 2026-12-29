// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.signin;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.io.FileOutputStream;
import java.io.IOException;

/** An app that gets messages, with the library that all apps have for it.  It writes down what came. */
public class PushActivity extends Activity {
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        TextView said = new TextView(this);
        said.setFitsSystemWindows(true);
        setContentView(said);
        FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
            String words = task.isSuccessful() ? "token " + task.getResult() : "no token: " + task.getException();
            said.setText(words);
            Log.i("push", words);
        });
    }

    public static class Hears extends FirebaseMessagingService {
        @Override public void onMessageReceived(RemoteMessage message) {
            write("message " + message.getData().get("n"));
        }

        @Override public void onDeletedMessages() {
            write("deleted");
        }

        private void write(String line) {
            Log.i("push", line);
            try (FileOutputStream out = openFileOutput("messages.txt", MODE_APPEND)) {
                out.write((line + "\n").getBytes());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
