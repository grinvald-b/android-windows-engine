// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Notification;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;

/** Reads the notifications of other apps, if the person allows it, and writes down what it hears.  (tests/phone.ps1) */
public class Reader extends NotificationListenerService {
    private void hears(String words) {
        try (FileWriter out = new FileWriter(new File(getFilesDir(), "heard.txt"), true)) {
            out.write(words + "\n");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String of(StatusBarNotification one) {
        return one.getPackageName() + " " + one.getNotification().extras.getCharSequence(Notification.EXTRA_TITLE);
    }

    @Override public void onListenerConnected() {
        hears("connected");
    }

    @Override public void onListenerDisconnected() {
        hears("disconnected");
    }

    @Override public void onNotificationPosted(StatusBarNotification one, RankingMap order) {
        Ranking rank = new Ranking();
        boolean ranked = order.getRanking(one.getKey(), rank);
        hears("posted " + of(one) + ": " + one.getNotification().extras.getCharSequence(Notification.EXTRA_TEXT) + " importance " + (ranked ? rank.getImportance() : -1)
                + " picture " + (one.getNotification().getLargeIcon() != null) + " of " + getActiveNotifications().length);
        String title = String.valueOf(one.getNotification().extras.getCharSequence(Notification.EXTRA_TITLE));
        if (title.equals("משלוח 1")) cancelNotification(one.getKey());
        if (title.equals("סבתא")) {
            try {
                one.getNotification().actions[1].actionIntent.send();
            } catch (android.app.PendingIntent.CanceledException e) {
                hears("a button is old");
            }
        }
    }

    @Override public void onNotificationRemoved(StatusBarNotification one, RankingMap order, int reason) {
        hears("removed " + of(one) + " because " + reason);
    }
}
