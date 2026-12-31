// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.content.Intent;
import android.provider.AlarmClock;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** Sets an alarm and a timer in the clock app of the phone, without a screen of it. */
final class Alarming {
    static void ask(Activity a) {
        Intent timer = new Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, 20).putExtra(AlarmClock.EXTRA_MESSAGE, "ביצים").putExtra(AlarmClock.EXTRA_SKIP_UI, true);
        System.out.println("ALARM is there: " + timer.resolveActivity(a.getPackageManager()));
        a.startActivity(timer);
        LocalTime then = LocalTime.now().plusSeconds(130);
        a.startActivity(new Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, then.getHour()).putExtra(AlarmClock.EXTRA_MINUTES, then.getMinute())
                .putExtra(AlarmClock.EXTRA_MESSAGE, "לקום").putExtra(AlarmClock.EXTRA_SKIP_UI, true));
        a.startActivity(new Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, 7).putExtra(AlarmClock.EXTRA_MINUTES, 15)
                .putExtra(AlarmClock.EXTRA_DAYS, new ArrayList<>(List.of(Calendar.SUNDAY, Calendar.THURSDAY))).putExtra(AlarmClock.EXTRA_SKIP_UI, true));
        System.out.println("ALARM asked, for " + then);
    }

    private Alarming() {}
}
