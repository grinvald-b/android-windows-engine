// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.icu.text.TimeZoneNames;
import android.icu.util.TimeZone;
import android.icu.util.ULocale;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.WeekFields;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/** The clock: alarms, the time here and in other cities, timers and a stopwatch. */
public final class ClockActivity extends Activity {
    static final int ALARMS = 0, CITIES = 1, TIMERS = 2, STOPWATCH = 3;
    static final String TAB = "engine.tab", ANEW = "engine.anew";
    private static final int[] SIGNS = {R.drawable.alarm, R.drawable.clock, R.drawable.sand, R.drawable.stopwatch},
            NAMES = {R.string.alarms, R.string.clock, R.string.timers, R.string.stopwatch};
    private static final int SOUND = 1;

    /** The one that the person sees, or null. */
    static ClockActivity sSeen;

    private int mTab, mOpen;  // (mOpen: the alarm whose lines are all seen)
    private LinearLayout mBody, mTabs, mFoot;
    private ScrollView mScroll;
    private TextView mTitle;
    private final List<Runnable> mTicks = new ArrayList<>();  // what changes with the time, in this tab
    private final int[] mPicked = {0, 5, 0};
    private final Runnable mTick = this::tick;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout all = Ui.column(this);
        all.setBackgroundColor(Tones.of(this, R.color.bg));
        mTitle = Ui.title(this, "", 26);
        mTitle.setAccessibilityHeading(true);
        all.addView(mTitle, Ui.margin(Ui.wide(), this, 24, 20, 24, 10));
        mScroll = new ScrollView(this);
        mScroll.setFillViewport(true);
        LinearLayout middle = Ui.row(this);
        middle.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        mBody = Ui.column(this);
        Ui.pad(mBody, 16, 4, 16, 20);
        middle.addView(mBody, new LinearLayout.LayoutParams(Math.min(getResources().getDisplayMetrics().widthPixels, Ui.dp(this, 640)), ViewGroup.LayoutParams.WRAP_CONTENT));
        mScroll.addView(middle);
        all.addView(mScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        mFoot = Ui.row(this);
        mFoot.setGravity(Gravity.CENTER);
        Ui.pad(mFoot, 16, 8, 16, 12);
        all.addView(mFoot, Ui.wide());
        mTabs = Ui.row(this);
        mTabs.setBackgroundColor(Tones.of(this, R.color.card));
        all.addView(mTabs, Ui.wide());
        Ui.insets(all);
        setContentView(all);
        mTab = Kept.all(this).getInt("tab", ALARMS);
        if (state == null) asked(getIntent());
        Rings.look(this, false);  // (the computer may have been in another country since)
        ask();
    }

    /** A notification is how an alarm is seen while another app is in front. */
    private void ask() {
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    private void asked(Intent intent) {
        if (AlarmClock.ACTION_SHOW_ALARMS.equals(intent.getAction())) mTab = ALARMS;
        else if (AlarmClock.ACTION_SHOW_TIMERS.equals(intent.getAction())) mTab = TIMERS;
        else mTab = intent.getIntExtra(TAB, mTab);
        if (mTab == ALARMS && intent.getBooleanExtra(ANEW, false)) mScroll.post(this::anew);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        asked(intent);
    }

    @Override protected void onStart() {
        super.onStart();
        sSeen = this;
        RingService ring = RingService.sThis;
        if (ring != null) startActivity(new Intent(this, RingActivity.class));
        show();
    }

    @Override protected void onStop() {
        super.onStop();
        if (sSeen == this) sSeen = null;
        mScroll.removeCallbacks(mTick);
    }

    private void tick() {
        for (Runnable r : mTicks) r.run();
        mScroll.removeCallbacks(mTick);
        if (sSeen != this || mTicks.isEmpty()) return;
        // The stopwatch shows parts of a second; the others change with the second, and a resting one not at all.
        boolean fast = mTab == STOPWATCH && Kept.all(this).getLong("since", 0) != 0;
        if (fast) mScroll.postDelayed(mTick, 33);
        else if (mTab != STOPWATCH) mScroll.postDelayed(mTick, mTab == TIMERS ? 250 : 1000 - System.currentTimeMillis() % 1000);
    }

    private void show() {
        mTicks.clear();
        mBody.removeAllViews();
        mFoot.removeAllViews();
        mTabs.removeAllViews();
        mTitle.setText(NAMES[mTab]);
        for (int i = 0; i < NAMES.length; i++) {
            int tab = i, tone = Tones.of(this, i == mTab ? R.color.accent : R.color.soft);
            LinearLayout one = Ui.column(this);
            one.setGravity(Gravity.CENTER);
            ImageView sign = new ImageView(this);
            sign.setImageResource(SIGNS[i]);
            sign.setImageTintList(ColorStateList.valueOf(tone));
            one.addView(sign, new LinearLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24)));
            TextView words = Ui.line(Ui.text(this, getText(NAMES[i]), 12, tone), 1);
            words.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            one.addView(words, Ui.margin(Ui.wide(), this, 2, 3, 2, 0));
            one.setBackground(Ui.touch(this, Color.TRANSPARENT, 0));
            one.setSelected(i == mTab);
            one.setFocusable(true);
            Ui.pad(one, 0, 10, 0, 10);
            one.setOnClickListener(v -> {
                mTab = tab;
                Kept.all(this).edit().putInt("tab", tab).commit();
                mScroll.scrollTo(0, 0);
                show();
            });
            mTabs.addView(one, Ui.rest());
        }
        if (mTab == ALARMS) alarms();
        else if (mTab == CITIES) cities();
        else if (mTab == TIMERS) timers();
        else stopwatch();
        tick();
    }

    /** The round button below the list. */
    private void plus(int words, View.OnClickListener click) {
        ImageView plus = Ui.sign(this, R.drawable.plus, words, click);
        plus.setImageTintList(ColorStateList.valueOf(Tones.of(this, R.color.on_accent)));
        plus.setBackground(Ui.touch(this, Tones.of(this, R.color.accent), 30));
        int inside = Ui.dp(this, 16);
        plus.setPadding(inside, inside, inside, inside);
        mFoot.addView(plus, new LinearLayout.LayoutParams(Ui.dp(this, 60), Ui.dp(this, 60)));
    }

    private void nothing(int words) {
        TextView t = Ui.text(this, getText(words), 16, Tones.of(this, R.color.soft));
        t.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        mBody.addView(t, Ui.margin(Ui.wide(), this, 0, 60, 0, 0));
    }

    // ---------------------------------------------------------------- alarms
    private void alarms() {
        List<Kept.Alarm> all = Kept.alarms(this);
        if (all.isEmpty()) nothing(R.string.no_alarms);
        for (Kept.Alarm a : all) mBody.addView(alarm(a), Ui.margin(Ui.wide(), this, 0, 0, 0, 12));
        plus(R.string.new_alarm, v -> anew());
    }

    private interface Change {
        void to(Kept.Alarm alarm);
    }

    /** Reads it anew first: it may have rung while the question was open. */
    private void change(int id, Change change) {
        List<Kept.Alarm> all = Kept.alarms(this);
        for (Kept.Alarm a : all) if (a.id == id) change.to(a);
        Kept.saveAlarms(this, all);
        Rings.plan(this);
        show();
    }

    private void anew() {
        ZonedDateTime now = ZonedDateTime.now();
        new TimePickerDialog(this, (picker, hour, minute) -> {
            Kept.Alarm alarm = new Kept.Alarm();
            alarm.id = mOpen = Kept.number(this);
            alarm.hour = hour;
            alarm.minute = minute;
            alarm.set(true);
            List<Kept.Alarm> all = Kept.alarms(this);
            all.add(alarm);
            Kept.saveAlarms(this, all);
            Rings.plan(this);
            show();
        }, now.getHour(), now.getMinute(), DateFormat.is24HourFormat(this)).show();
    }

    private View alarm(Kept.Alarm a) {
        LinearLayout card = Ui.card(this);
        Ui.pad(card, 18, 12, 14, 12);
        boolean open = a.id == mOpen;
        int id = a.id;
        if (!a.name.isEmpty() && !open) card.addView(Ui.line(Ui.text(this, a.name, 14, Tones.of(this, R.color.soft)), 1));
        LinearLayout top = Ui.row(this);
        TextView hour = Ui.title(this, hour(a.hour, a.minute), 40);
        hour.setTextColor(Tones.of(this, a.on ? R.color.text : R.color.soft));
        if (open) {
            hour.setContentDescription(hour.getText() + ", " + getText(R.string.change_time));
            hour.setOnClickListener(v -> new TimePickerDialog(this, (picker, h, m) -> change(id, b -> {
                b.hour = h;
                b.minute = m;
                b.set(true);
            }), a.hour, a.minute, DateFormat.is24HourFormat(this)).show());
        }
        top.addView(hour, Ui.rest());
        Switch on = Ui.toggle(this);
        on.setChecked(a.on);
        on.setContentDescription(getText(R.string.alarm) + " " + hour(a.hour, a.minute));
        on.setOnCheckedChangeListener((v, now) -> change(id, b -> b.set(now)));
        top.addView(on);
        card.addView(top);
        TextView when = Ui.text(this, days(a.days), 14, Tones.of(this, R.color.soft));
        card.addView(when);
        if (a.on) mTicks.add(() -> {
            String left = a.snoozed != 0 ? getString(R.string.snoozed_until, Rings.hour(this, a.snoozed)) : getString(R.string.rings_in, span(a.at - System.currentTimeMillis()));
            set(when, days(a.days) + " · " + left);
        });
        card.setBackground(Ui.touch(this, Tones.of(this, R.color.card), 20));
        card.setOnClickListener(v -> {
            mOpen = open ? 0 : id;
            show();
        });
        if (!open) return card;
        LinearLayout week = Ui.row(this);
        Locale here = Locale.getDefault();
        DayOfWeek first = WeekFields.of(here).getFirstDayOfWeek();
        for (int i = 0; i < 7; i++) {
            DayOfWeek day = first.plus(i);
            int bit = Kept.bit(day);
            boolean chosen = (a.days & bit) != 0;
            TextView t = Ui.text(this, day.getDisplayName(TextStyle.NARROW_STANDALONE, here), 14, Tones.of(this, chosen ? R.color.on_accent : R.color.text));
            t.setGravity(Gravity.CENTER);
            t.setTextAlignment(View.TEXT_ALIGNMENT_GRAVITY);
            t.setBackground(Ui.touch(this, Tones.of(this, chosen ? R.color.accent : R.color.shade), 19));
            t.setContentDescription(day.getDisplayName(TextStyle.FULL_STANDALONE, here));
            t.setSelected(chosen);
            t.setFocusable(true);
            t.setOnClickListener(v -> change(id, b -> {
                b.days ^= bit;
                b.set(true);
            }));
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(Ui.dp(this, 38), Ui.dp(this, 38));
            week.addView(t, i == 0 ? place : Ui.margin(place, this, 6, 0, 0, 0));
        }
        card.addView(week, Ui.margin(Ui.wide(), this, 0, 14, 0, 6));
        card.addView(line(R.drawable.edit, a.name.isEmpty() ? getText(R.string.label) : a.name, v -> name(a.name, name -> change(id, b -> b.name = name))));
        card.addView(line(R.drawable.bell, sound(a.sound), v -> {
            Uri now = a.sound == null ? Settings.System.DEFAULT_ALARM_ALERT_URI : a.sound.isEmpty() ? null : Uri.parse(a.sound);
            startActivityForResult(new Intent(RingtoneManager.ACTION_RINGTONE_PICKER).putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_ALARM_ALERT_URI)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, now), SOUND);
        }));
        card.addView(Ui.button(this, R.string.delete, false, v -> {
            List<Kept.Alarm> all = Kept.alarms(this);
            all.removeIf(b -> b.id == id);
            Kept.saveAlarms(this, all);
            Rings.plan(this);
            show();
        }), Ui.margin(Ui.wide(), this, 0, 10, 0, 0));
        return card;
    }

    private View line(int sign, CharSequence words, View.OnClickListener click) {
        LinearLayout row = Ui.row(this);
        row.setMinimumHeight(Ui.dp(this, 48));
        ImageView picture = new ImageView(this);
        picture.setImageResource(sign);
        picture.setImageTintList(ColorStateList.valueOf(Tones.of(this, R.color.soft)));
        row.addView(picture, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        row.addView(Ui.line(Ui.text(this, words, 16, Tones.of(this, R.color.text)), 1), Ui.margin(Ui.rest(), this, 14, 0, 0, 0));
        row.setBackground(Ui.touch(this, Color.TRANSPARENT, 12));
        row.setFocusable(true);
        row.setOnClickListener(click);
        return row;
    }

    private interface Named {
        void as(String name);
    }

    private void name(String before, Named done) {
        EditText field = Ui.field(this, R.string.label, before, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        LinearLayout around = Ui.column(this);
        Ui.pad(around, 20, 12, 20, 0);
        around.addView(field, Ui.wide());
        Ui.dialog(this).setTitle(R.string.change_name).setView(around).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, (d, which) -> done.as(field.getText().toString().trim())).show();
        field.requestFocus();
    }

    private CharSequence sound(String sound) {
        if (sound != null && sound.isEmpty()) return getText(R.string.no_sound);
        android.media.Ringtone ringtone = RingtoneManager.getRingtone(this, sound == null ? Settings.System.DEFAULT_ALARM_ALERT_URI : Uri.parse(sound));
        String title = ringtone == null ? null : ringtone.getTitle(this);
        return title == null ? getText(R.string.sound) : title;
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (request != SOUND || code != RESULT_OK || data == null) return;
        Uri sound = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri.class);
        change(mOpen, a -> a.sound = sound == null ? "" : sound.equals(Settings.System.DEFAULT_ALARM_ALERT_URI) ? null : sound.toString());
    }

    private String hour(int hour, int minute) {
        return Rings.hour(this, ZonedDateTime.now().toLocalDate().atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
    }

    private String days(int days) {
        if (days == 0) return getString(R.string.once);
        if (days == 127) return getString(R.string.each_day);
        Locale here = Locale.getDefault();
        DayOfWeek first = WeekFields.of(here).getFirstDayOfWeek();
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            DayOfWeek day = first.plus(i);
            if ((days & Kept.bit(day)) != 0) all.append(all.length() == 0 ? "" : ", ").append(day.getDisplayName(TextStyle.SHORT_STANDALONE, here));
        }
        return all.toString();
    }

    private String span(long time) {
        long minutes = Math.max(1, (time + 59999) / 60000);
        return minutes < 60 ? getString(R.string.only_minutes, (int) minutes) : getString(R.string.hours_minutes, (int) (minutes / 60), (int) (minutes % 60));
    }

    /** (A text that stays the same is not drawn again.) */
    private static void set(TextView t, String words) {
        if (!words.contentEquals(t.getText())) t.setText(words);
    }

    // ---------------------------------------------------------------- the time here and elsewhere
    private void cities() {
        TextView now = Ui.title(this, "", 60), day = Ui.text(this, "", 16, Tones.of(this, R.color.soft));
        for (TextView t : new TextView[] {now, day}) t.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        mBody.addView(now, Ui.margin(Ui.wide(), this, 0, 16, 0, 0));
        mBody.addView(day, Ui.margin(Ui.wide(), this, 0, 0, 0, 26));
        DateTimeFormatter date = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM"), Locale.getDefault());
        mTicks.add(() -> {
            set(now, Rings.hour(this, System.currentTimeMillis()));
            set(day, ZonedDateTime.now().format(date));
        });
        SharedPreferences kept = Kept.all(this);
        String text = kept.getString("cities", "");
        List<String> chosen = new ArrayList<>(text.isEmpty() ? List.of() : Arrays.asList(text.split(" ")));
        TimeZoneNames names = TimeZoneNames.getInstance(ULocale.getDefault());
        for (String id : chosen) {
            ZoneId zone = ZoneId.of(id);
            TextView there = Ui.title(this, "", 24), words = Ui.text(this, "", 13, Tones.of(this, R.color.soft));
            LinearLayout row = Ui.row(this), middle = Ui.column(this);
            Ui.pad(row, 18, 12, 8, 12);
            row.setBackground(Ui.round(this, Tones.of(this, R.color.card), 20));
            middle.addView(Ui.line(Ui.text(this, names.getExemplarLocationName(id), 17, Tones.of(this, R.color.text)), 1));
            middle.addView(words);
            row.addView(middle, Ui.rest());
            row.addView(there);
            row.addView(Ui.sign(this, R.drawable.gone, R.string.delete, v -> {
                chosen.remove(id);
                kept.edit().putString("cities", String.join(" ", chosen)).commit();
                show();
            }));
            mBody.addView(row, Ui.margin(Ui.wide(), this, 0, 0, 0, 10));
            mTicks.add(() -> {
                ZonedDateTime time = Instant.now().atZone(zone);
                java.text.DateFormat hours = DateFormat.getTimeFormat(this);
                hours.setTimeZone(java.util.TimeZone.getTimeZone(id));
                set(there, hours.format(new java.util.Date()));
                set(words, time.format(DateTimeFormatter.ofPattern("EEEE · O", Locale.getDefault())));
            });
        }
        plus(R.string.add_city, v -> add(chosen, names));
    }

    private void add(List<String> chosen, TimeZoneNames names) {
        TreeMap<String, String> all = new TreeMap<>(java.text.Collator.getInstance());
        for (String id : TimeZone.getAvailableIDs(TimeZone.SystemTimeZoneType.CANONICAL_LOCATION, null, null)) {
            String name = names.getExemplarLocationName(id);
            if (name != null && !chosen.contains(id) && ZoneId.getAvailableZoneIds().contains(id)) all.put(name, id);
        }
        List<String> seen = new ArrayList<>(all.keySet());
        LinearLayout around = Ui.column(this);
        Ui.pad(around, 20, 12, 20, 0);
        EditText field = Ui.field(this, R.string.find_city, "", InputType.TYPE_CLASS_TEXT);
        ListView list = new ListView(this);
        android.widget.ArrayAdapter<String> lines = new android.widget.ArrayAdapter<>(this, android.R.layout.simple_list_item_1, seen);
        list.setAdapter(lines);
        around.addView(field, Ui.wide());
        around.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 320)));
        AlertDialog dialog = Ui.dialog(this).setTitle(R.string.add_city).setView(around).setNegativeButton(R.string.cancel, null).create();
        list.setOnItemClickListener((parent, view, place, id) -> {
            chosen.add(all.get(lines.getItem(place)));
            Kept.all(this).edit().putString("cities", String.join(" ", chosen)).commit();
            dialog.dismiss();
            show();
        });
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String wanted = s.toString().trim().toLowerCase(Locale.getDefault());
                List<String> found = new ArrayList<>();
                for (var e : all.entrySet()) {  // (also by the English name, which is in the number of the zone)
                    if (e.getKey().toLowerCase(Locale.getDefault()).contains(wanted) || e.getValue().toLowerCase(Locale.ROOT).replace('_', ' ').contains(wanted)) found.add(e.getKey());
                }
                lines.clear();
                lines.addAll(found);
            }
        });
        dialog.show();
    }

    // ---------------------------------------------------------------- timers
    private void timers() {
        for (Kept.Timer t : Kept.timers(this)) mBody.addView(timer(t), Ui.margin(Ui.wide(), this, 0, 0, 0, 12));
        LinearLayout pick = Ui.row(this);
        pick.setGravity(Gravity.CENTER);
        pick.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);  // (hours, minutes, seconds: numbers go from left to right in every language)
        int[] names = {R.string.hours_word, R.string.minutes_word, R.string.seconds_word};
        for (int i = 0; i < 3; i++) {
            int part = i;
            LinearLayout one = Ui.column(this);
            one.setGravity(Gravity.CENTER);
            NumberPicker wheel = new NumberPicker(this);
            wheel.setMinValue(0);
            wheel.setMaxValue(i == 0 ? 23 : 59);
            wheel.setFormatter(n -> String.format(Locale.getDefault(), "%02d", n));
            wheel.setValue(mPicked[i]);
            wheel.setOnValueChangedListener((v, before, now) -> mPicked[part] = now);
            wheel.setContentDescription(getText(names[i]));
            one.addView(wheel, new LinearLayout.LayoutParams(Ui.dp(this, 76), Ui.dp(this, 170)));
            one.addView(Ui.text(this, getText(names[i]), 13, Tones.of(this, R.color.soft)), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            pick.addView(one, Ui.margin(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), this, 6, 0, 6, 0));
        }
        mBody.addView(pick, Ui.margin(Ui.wide(), this, 0, 16, 0, 0));
        mFoot.addView(Ui.button(this, R.string.start_it, true, v -> {
            v.requestFocus();  // (a number that is still being typed counts)
            long length = (mPicked[0] * 3600L + mPicked[1] * 60L + mPicked[2]) * 1000;
            if (length == 0) return;
            Kept.Timer t = new Kept.Timer();
            t.id = Kept.number(this);
            t.length = t.left = length;
            t.go();
            List<Kept.Timer> all = Kept.timers(this);
            all.add(0, t);
            Kept.saveTimers(this, all);
            Rings.plan(this);
            mScroll.scrollTo(0, 0);
            show();
        }), new LinearLayout.LayoutParams(Ui.dp(this, 200), Ui.dp(this, 52)));
    }

    private interface Turn {
        void on(Kept.Timer timer);
    }

    private void turn(int id, Turn turn) {
        List<Kept.Timer> all = Kept.timers(this);
        for (Kept.Timer t : all) if (t.id == id) turn.on(t);
        Kept.saveTimers(this, all);
        Rings.plan(this);
        show();
    }

    private View timer(Kept.Timer t) {
        LinearLayout card = Ui.card(this), top = Ui.row(this), buttons = Ui.row(this);
        Ui.pad(card, 18, 12, 14, 14);
        TextView left = Ui.title(this, "", 44);
        mTicks.add(() -> set(left, span(t.left(System.currentTimeMillis()), false)));
        top.addView(left, Ui.rest());
        top.addView(Ui.sign(this, R.drawable.gone, R.string.delete, v -> {
            List<Kept.Timer> all = Kept.timers(this);
            all.removeIf(b -> b.id == t.id);
            Kept.saveTimers(this, all);
            Rings.plan(this);
            show();
        }));
        TextView name = Ui.line(Ui.text(this, t.name.isEmpty() ? span(t.length, false) : t.name + " · " + span(t.length, false), 14, Tones.of(this, R.color.soft)), 1);
        name.setOnClickListener(v -> name(t.name, words -> turn(t.id, b -> b.name = words)));
        card.addView(top);
        card.addView(name);
        boolean runs = t.ends != 0;
        buttons.addView(Ui.button(this, runs ? R.string.hold_it : t.left < t.length ? R.string.go_on : R.string.start_it, true, v -> turn(t.id, b -> {
            if (b.ends != 0) b.hold();
            else b.go();
        })), Ui.rest());
        buttons.addView(Ui.button(this, runs ? R.string.one_minute_more : R.string.zero, false, v -> turn(t.id, b -> {
            if (b.ends != 0) b.ends += 60000;
            else b.reset();
        })), Ui.margin(Ui.rest(), this, 10, 0, 0, 0));
        card.addView(buttons, Ui.margin(Ui.wide(), this, 0, 12, 0, 0));
        return card;
    }

    /** 1:02:03, or 02:03.45 with parts of a second. */
    private static String span(long time, boolean parts) {
        long seconds = parts ? time / 1000 : (time + 999) / 1000;
        String text = seconds >= 3600 ? String.format(Locale.getDefault(), "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60);
        return parts ? text + String.format(Locale.getDefault(), ".%02d", time / 10 % 100) : text;
    }

    // ---------------------------------------------------------------- the stopwatch
    /** "since": when it began to run (0: it rests); "before": what it has from before that; "laps": how much it had at each. */
    private long run() {
        SharedPreferences kept = Kept.all(this);
        long since = kept.getLong("since", 0), now = SystemClock.elapsedRealtime();
        return kept.getLong("before", 0) + (since == 0 ? 0 : Math.max(0, now - since));  // (the computer was started again: it counts from there)
    }

    private void stopwatch() {
        SharedPreferences kept = Kept.all(this);
        boolean runs = kept.getLong("since", 0) != 0, any = runs || kept.getLong("before", 0) != 0;
        TextView time = Ui.title(this, "", 54);
        time.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        time.setTextDirection(View.TEXT_DIRECTION_LTR);
        time.setFontFeatureSettings("tnum");  // (all numbers have one width, so nothing trembles)
        mBody.addView(time, Ui.margin(Ui.wide(), this, 0, 40, 0, 30));
        mTicks.add(() -> set(time, span(run(), true)));
        String text = kept.getString("laps", "");
        String[] laps = text.isEmpty() ? new String[0] : text.split(" ");
        for (int i = laps.length - 1; i >= 0; i--) {
            long at = Long.parseLong(laps[i]), last = i == 0 ? 0 : Long.parseLong(laps[i - 1]);
            LinearLayout row = Ui.row(this);
            Ui.pad(row, 12, 10, 12, 10);
            row.addView(Ui.text(this, getText(R.string.lap) + " " + (i + 1), 15, Tones.of(this, R.color.soft)), Ui.rest());
            row.addView(Ui.text(this, span(at - last, true), 15, Tones.of(this, R.color.text)), Ui.rest());
            row.addView(Ui.text(this, span(at, true), 15, Tones.of(this, R.color.soft)));
            mBody.addView(row);
        }
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(Ui.dp(this, 140), Ui.dp(this, 52));
        mFoot.addView(Ui.button(this, runs ? R.string.hold_it : any ? R.string.go_on : R.string.start_it, true, v -> {
            if (runs) kept.edit().putLong("before", run()).putLong("since", 0).commit();
            else kept.edit().putLong("since", Math.max(1, SystemClock.elapsedRealtime())).commit();
            show();
        }), wide);
        if (!any) return;
        mFoot.addView(Ui.button(this, runs ? R.string.lap : R.string.zero, false, v -> {
            if (runs) kept.edit().putString("laps", (text + " " + run()).trim()).commit();
            else kept.edit().remove("before").remove("laps").commit();
            show();
        }), Ui.margin(new LinearLayout.LayoutParams(Ui.dp(this, 140), Ui.dp(this, 52)), this, 12, 0, 0, 0));
    }
}
