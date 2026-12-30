// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** One event: when and where it is, and what can be done with it. */
public final class EventActivity extends Activity {
    private LinearLayout mBody;
    private long mId, mBegin, mEnd;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        mBody = Ui.page(this, "");
        try {
            mId = getIntent().getData() == null ? -1 : ContentUris.parseId(getIntent().getData());
        } catch (NumberFormatException e) {
            android.util.Log.w("Calendar", "not an event: " + getIntent().getData());
            mId = -1;
        }
        mBegin = getIntent().getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1);
        mEnd = getIntent().getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1);
    }

    /** (Also when the person comes back from changing it.) */
    @Override protected void onResume() {
        super.onResume();
        new Thread(() -> {
            Events.Event event = null;
            try {
                event = mId < 0 ? null : Events.read(getContentResolver(), mId);
            } catch (RuntimeException e) {
                android.util.Log.e("Calendar", "cannot read event " + mId, e);
            }
            Events.Event found = event;
            runOnUiThread(() -> show(found));
        }, "event").start();
    }

    private void show(Events.Event event) {
        if (isDestroyed()) return;
        mBody.removeAllViews();
        if (event == null) {
            mBody.addView(Ui.text(this, getText(R.string.event_gone), 16, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 8, 30, 8, 0));
            return;
        }
        boolean repeats = event.rule != null && !event.rule.isEmpty();
        // (One time of those that repeat, which was touched; and of others what is true now.)
        long begin = repeats && mBegin >= 0 ? mBegin : event.begin, end = repeats && mEnd >= 0 ? mEnd : event.end;
        String title = event.title.isEmpty() ? getString(R.string.no_title) : event.title;
        TextView name = Ui.title(this, title, 24);
        name.setTextIsSelectable(true);
        mBody.addView(name, Ui.margin(Ui.wide(), this, 6, 4, 6, 14));

        LinearLayout card = Ui.card(this);
        String when = Events.when(this, begin, end, event.allDay);
        String more = Month.hebrew(this) ? Month.hebrewDate(Events.day(begin, event.allDay)) : "";
        card.addView(Ui.item(this, Ui.tile(this, R.drawable.calendar_sign, 0xFF5B6CF0, 40), when, more, null, null));
        if (repeats) card.addView(Ui.item(this, Ui.tile(this, R.drawable.clock, 0xFF12A594, 40), getText(R.string.repeats), EventEditActivity.repeats(this, event.rule), null, null));
        card.addView(Ui.item(this, Ui.tile(this, R.drawable.bell, 0xFFE07B39, 40), getText(R.string.reminds), EventEditActivity.reminds(this, event.minutes), null, null));
        if (!event.place.isEmpty()) {
            card.addView(Ui.item(this, Ui.tile(this, R.drawable.place, 0xFFE0527A, 40), event.place, null, null,
                    v -> open(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(event.place))))));
        }
        mBody.addView(card, Ui.margin(Ui.wide(), this, 0, 0, 0, 12));
        if (!event.note.isEmpty()) {
            LinearLayout below = Ui.card(this);
            TextView note = Ui.text(this, event.note, 16, Tones.of(this, R.color.text));
            note.setAutoLinkMask(android.text.util.Linkify.WEB_URLS | android.text.util.Linkify.EMAIL_ADDRESSES);
            note.setText(event.note);
            Ui.pad(note, 16, 14, 16, 14);
            below.addView(note);
            mBody.addView(below, Ui.margin(Ui.wide(), this, 0, 0, 0, 12));
        }

        LinearLayout does = Ui.row(this);
        does.setGravity(Gravity.CENTER);
        does.addView(Ui.button(this, R.string.edit, true, v -> startActivity(new Intent(this, EventEditActivity.class)
                .setData(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event.id)))), space());
        does.addView(Ui.button(this, R.string.share, false, v -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, title + "\n" + when + (event.place.isEmpty() ? "" : "\n" + event.place) + (event.note.isEmpty() ? "" : "\n" + event.note)), null))), space());
        does.addView(Ui.button(this, R.string.delete, false, v -> delete(event, title, begin, repeats)), space());
        mBody.addView(does, Ui.margin(Ui.wide(), this, 0, 6, 0, 0));
    }

    private LinearLayout.LayoutParams space() {
        return Ui.margin(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), this, 4, 0, 4, 0);
    }

    private void open(Intent intent) {
        try {
            startActivity(intent);
        } catch (android.content.ActivityNotFoundException e) {
            Ui.message(this, getText(R.string.no_app));
        }
    }

    private void delete(Events.Event event, String title, long begin, boolean repeats) {
        AlertDialog.Builder asks = Ui.dialog(this).setMessage(getString(repeats ? R.string.delete_which : R.string.delete_event, title)).setNeutralButton(R.string.cancel, null);
        if (repeats) asks.setNegativeButton(R.string.delete_one, (d, which) -> gone(() -> Events.deleteOne(getApplicationContext(), event.id, begin)));
        asks.setPositiveButton(repeats ? R.string.delete_all : R.string.delete, (d, which) -> gone(() -> Events.delete(getApplicationContext(), event.id))).show();
    }

    private void gone(Runnable work) {
        new Thread(() -> {
            try {
                work.run();
                runOnUiThread(this::finish);
            } catch (RuntimeException e) {
                android.util.Log.e("Calendar", "not deleted", e);
                runOnUiThread(() -> Ui.message(this, getString(R.string.not_done, String.valueOf(e.getMessage()))));
            }
        }, "delete event").start();
    }
}
