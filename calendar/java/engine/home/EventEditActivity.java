// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.text.InputType;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Writes a new event, or changes one.  Another app may begin it with a title, times and a place (CalendarContract). */
public final class EventEditActivity extends Activity {
    private static final String MINUTES = "engine.minutes", ZONE = "engine.zone";
    private static final String[] RULES = {null, "FREQ=DAILY", "FREQ=WEEKLY", "FREQ=MONTHLY", "FREQ=YEARLY"};
    private static final int[] RULE_WORDS = {R.string.repeat_never, R.string.repeat_day, R.string.repeat_week, R.string.repeat_month, R.string.repeat_year};
    private static final int[] BEFORE = {Events.NEVER, 0, 10, 30, 60, 1440}, BEFORE_DAYS = {Events.NEVER, 900, 1440};

    private Events.Event mEvent;
    private LocalDateTime mBegin, mEnd;  // for whole days the last day itself, and not the one after it
    private ZoneId mZone;
    private EditText mTitle, mPlace, mNote;
    private Switch mAllDay;
    private LinearLayout mTimes;
    private TextView mSave;

    /** The next full hour of that day, or in the morning if it is not today. */
    static long next(LocalDate day) {
        LocalTime hour = day.equals(LocalDate.now()) ? LocalTime.now().truncatedTo(ChronoUnit.HOURS) : LocalTime.of(8, 0);
        return day.atTime(hour).plusHours(1).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** What was read out of a file, to be looked at before it is kept. */
    static Intent with(Context context, Events.Event event) {
        return new Intent(context, EventEditActivity.class).setAction(Intent.ACTION_INSERT)
                .putExtra(CalendarContract.Events.TITLE, event.title).putExtra(CalendarContract.Events.EVENT_LOCATION, event.place).putExtra(CalendarContract.Events.DESCRIPTION, event.note)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.begin).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.end)
                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, event.allDay).putExtra(CalendarContract.Events.RRULE, event.rule).putExtra(MINUTES, event.minutes).putExtra(ZONE, event.zone);
    }

    static String repeats(Context c, String rule) {
        for (int i = 0; i < RULES.length; i++) if (java.util.Objects.equals(RULES[i], rule == null || rule.isEmpty() ? null : rule.replaceFirst("^RRULE:", ""))) return c.getString(RULE_WORDS[i]);
        // As "FREQ=WEEKLY;COUNT=5" or "FREQ=WEEKLY;BYDAY=MO": what it is in the main, and kept as it is.
        return c.getString(R.string.repeat_other);
    }

    static String reminds(Context c, int minutes) {
        return switch (minutes) {
            case Events.NEVER -> c.getString(R.string.remind_never);
            case 0 -> c.getString(R.string.remind_now);
            case 10 -> c.getString(R.string.remind_10);
            case 30 -> c.getString(R.string.remind_30);
            case 60 -> c.getString(R.string.remind_60);
            case 900 -> c.getString(R.string.remind_900);
            case 1440 -> c.getString(R.string.remind_1440);
            default -> c.getString(R.string.remind_other, minutes);
        };
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        long id = -1;
        if (intent.getData() != null && !Intent.ACTION_INSERT.equals(intent.getAction())) {
            try {
                id = ContentUris.parseId(intent.getData());
            } catch (NumberFormatException e) {
                android.util.Log.w("Calendar", "not an event: " + intent.getData());  // (some apps write a new one with "edit")
            }
        }
        LinearLayout body = Ui.page(this, getText(id >= 0 ? R.string.edit_event : R.string.new_event));
        if (id < 0) {
            show(body, asked(intent));
            return;
        }
        long old = id;
        new Thread(() -> {
            Events.Event found = null;
            try {
                found = Events.read(getContentResolver(), old);
            } catch (RuntimeException e) {
                android.util.Log.e("Calendar", "cannot read event " + old, e);
            }
            Events.Event event = found;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (event != null) show(body, event);
                else body.addView(Ui.text(this, getText(R.string.event_gone), 16, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 8, 30, 8, 0));
            });
        }, "event").start();
    }

    private static Events.Event asked(Intent intent) {
        Events.Event event = new Events.Event();
        event.title = said(intent, CalendarContract.Events.TITLE);
        event.place = said(intent, CalendarContract.Events.EVENT_LOCATION);
        event.note = said(intent, CalendarContract.Events.DESCRIPTION);
        event.rule = intent.getStringExtra(CalendarContract.Events.RRULE);
        event.zone = intent.getStringExtra(ZONE);
        event.allDay = intent.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false);
        event.begin = number(intent, CalendarContract.EXTRA_EVENT_BEGIN_TIME, number(intent, CalendarContract.Events.DTSTART, next(LocalDate.now())));
        event.end = Math.max(event.begin, number(intent, CalendarContract.EXTRA_EVENT_END_TIME, number(intent, CalendarContract.Events.DTEND, event.begin + (event.allDay ? 0 : 3600000))));
        event.minutes = intent.getIntExtra(MINUTES, event.allDay ? 900 : 30);
        if (event.allDay && !intent.hasExtra(MINUTES) && event.begin % 86400000L != 0) {
            // Apps say a time of that day here, although the documents want midnight of UTC.
            event.begin = Events.time(Events.day(event.begin, false), true);
            event.end = Math.max(event.begin, Events.time(Events.day(event.end, false), true));
        }
        return event;
    }

    private static long number(Intent intent, String what, long otherwise) {
        Object value = intent.getExtras() == null ? null : intent.getExtras().get(what);  // (some apps send an int or words)
        try {
            return value instanceof Number n ? n.longValue() : value == null ? otherwise : Long.parseLong(value.toString().trim());
        } catch (NumberFormatException e) {
            android.util.Log.w("Calendar", "not a time: " + value);
            return otherwise;
        }
    }

    private static String said(Intent intent, String what) {
        CharSequence words = intent.getCharSequenceExtra(what);
        return words == null ? "" : words.toString().trim();
    }

    private void show(LinearLayout body, Events.Event event) {
        mEvent = event;
        try {
            mZone = event.zone == null || event.allDay ? ZoneId.systemDefault() : ZoneId.of(event.zone);
        } catch (java.time.DateTimeException e) {
            mZone = ZoneId.systemDefault();
        }
        if (event.allDay) {
            mBegin = Events.day(event.begin, true).atTime(9, 0);
            mEnd = Events.day(Math.max(event.begin, event.end - 1), true).atTime(10, 0);
        } else {
            mBegin = LocalDateTime.ofInstant(Instant.ofEpochMilli(event.begin), mZone);
            mEnd = LocalDateTime.ofInstant(Instant.ofEpochMilli(event.end), mZone);
        }
        boolean repeats = event.id >= 0 && event.rule != null && !event.rule.isEmpty();
        if (repeats) body.addView(Ui.text(this, getText(R.string.edits_all), 14, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 6, 0, 6, 8));

        int words = InputType.TYPE_CLASS_TEXT;
        mTitle = Ui.field(this, R.string.event_title, event.title, words | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        mPlace = Ui.field(this, R.string.event_place, event.place, words | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        mNote = Ui.field(this, R.string.event_note, event.note, words | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        body.addView(mTitle, Ui.margin(Ui.wide(), this, 0, 8, 0, 10));
        LinearLayout card = Ui.card(this);
        mAllDay = Ui.toggle(this);
        mAllDay.setChecked(event.allDay);
        mAllDay.setContentDescription(getText(R.string.all_day));
        mAllDay.setOnCheckedChangeListener((v, on) -> {
            event.allDay = on;
            if (event.minutes != Events.NEVER) event.minutes = on ? 900 : 30;
            times();
        });
        card.addView(Ui.item(this, null, getText(R.string.all_day), null, mAllDay, v -> mAllDay.toggle()));
        mTimes = Ui.column(this);
        card.addView(mTimes, Ui.wide());
        body.addView(card, Ui.margin(Ui.wide(), this, 0, 0, 0, 10));
        body.addView(mPlace, Ui.margin(Ui.wide(), this, 0, 0, 0, 10));
        body.addView(mNote, Ui.margin(Ui.wide(), this, 0, 0, 0, 18));
        mSave = Ui.button(this, R.string.save, true, v -> save());
        body.addView(mSave, Ui.wide());
        times();
        if (event.title.isEmpty()) mTitle.requestFocus();
    }

    /** The lines of the times, of how it repeats and of the reminder, as they are now. */
    private void times() {
        mTimes.removeAllViews();
        mTimes.addView(time(R.string.begins, mBegin, to -> {
            long length = ChronoUnit.MINUTES.between(mBegin, mEnd);
            mBegin = to;
            mEnd = to.plusMinutes(length);  // (it stays as long as it was)
        }));
        mTimes.addView(time(R.string.ends, mEnd, to -> mEnd = to));
        mTimes.addView(Ui.item(this, null, getText(R.string.repeats), repeats(this, mEvent.rule), null, v -> {
            List<String> words = new ArrayList<>();
            for (int one : RULE_WORDS) words.add(getString(one));
            choose(R.string.repeats, words, which -> mEvent.rule = RULES[which]);
        }));
        mTimes.addView(Ui.item(this, null, getText(R.string.reminds), reminds(this, mEvent.minutes), null, v -> {
            int[] before = mEvent.allDay ? BEFORE_DAYS : BEFORE;
            List<String> words = new ArrayList<>();
            for (int one : before) words.add(reminds(this, one));
            choose(R.string.reminds, words, which -> mEvent.minutes = before[which]);
        }));
    }

    private void choose(int title, List<String> words, Consumer<Integer> then) {
        Ui.dialog(this).setTitle(title).setItems(words.toArray(new String[0]), (d, which) -> {
            then.accept(which);
            times();
        }).show();
    }

    private View time(int name, LocalDateTime time, Consumer<LocalDateTime> then) {
        LinearLayout row = Ui.row(this);
        Ui.pad(row, 16, 4, 8, 4);
        row.addView(Ui.text(this, getText(name), 16, Tones.of(this, R.color.text)), Ui.rest());
        String day = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Month.locale(this)).format(time);
        row.addView(chip(day, name, v -> {
            DatePickerDialog asks = new DatePickerDialog(this, (picker, year, month, date) -> {
                then.accept(time.with(LocalDate.of(year, month + 1, date)));
                times();
            }, time.getYear(), time.getMonthValue() - 1, time.getDayOfMonth());
            asks.show();
        }));
        if (!mEvent.allDay) {
            boolean full = DateFormat.is24HourFormat(this);
            String hour = DateTimeFormatter.ofPattern(full ? "HH:mm" : "h:mm a", Month.locale(this)).format(time);
            row.addView(chip("\u2068" + hour + "\u2069", name, v -> new TimePickerDialog(this, (picker, hours, minutes) -> {
                then.accept(time.withHour(hours).withMinute(minutes).withSecond(0));
                times();
            }, time.getHour(), time.getMinute(), full).show()));
        }
        return row;
    }

    private View chip(String words, int name, View.OnClickListener click) {
        TextView t = Ui.text(this, words, 15, Tones.of(this, R.color.accent));
        t.setTypeface(Ui.MEDIUM);
        t.setGravity(android.view.Gravity.CENTER);
        t.setMinHeight(Ui.dp(this, 40));
        t.setBackground(Ui.touch(this, 0, 12));
        t.setContentDescription(getText(name) + ": " + words);
        t.setFocusable(true);
        t.setOnClickListener(click);
        Ui.pad(t, 8, 6, 8, 6);
        return t;
    }

    private void save() {
        mEvent.title = mTitle.getText().toString().trim();
        mEvent.place = mPlace.getText().toString().trim();
        mEvent.note = mNote.getText().toString().trim();
        if (mEvent.allDay ? mEnd.toLocalDate().isBefore(mBegin.toLocalDate()) : mEnd.isBefore(mBegin)) {
            Ui.message(this, getText(R.string.ends_first));
            return;
        }
        mEvent.begin = mEvent.allDay ? Events.time(mBegin.toLocalDate(), true) : mBegin.atZone(mZone).toInstant().toEpochMilli();
        mEvent.end = mEvent.allDay ? Events.time(mEnd.toLocalDate().plusDays(1), true) : mEnd.atZone(mZone).toInstant().toEpochMilli();
        if (!mEvent.allDay) mEvent.zone = mZone.getId();
        mSave.setEnabled(false);  // (once)
        new Thread(() -> {
            try {
                android.net.Uri uri = Events.save(getApplicationContext(), mEvent);
                runOnUiThread(() -> {
                    setResult(RESULT_OK, new Intent().setData(uri));
                    finish();
                });
            } catch (RuntimeException e) {
                android.util.Log.e("Calendar", "not saved", e);
                runOnUiThread(() -> {
                    mSave.setEnabled(true);
                    Ui.message(this, getString(R.string.not_done, String.valueOf(e.getMessage())));
                });
            }
        }, "save event").start();
    }
}
