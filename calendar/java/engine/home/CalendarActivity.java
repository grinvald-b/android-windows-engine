// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A month and the events of its chosen day.  The events are those that all apps share. */
public final class CalendarActivity extends Activity {
    private static final int MOST = 8 << 20;

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mWork = Executors.newSingleThreadExecutor();
    private final Runnable mRead = this::read;
    private final ContentObserver mChanges = new ContentObserver(mMain) {
        @Override public void onChange(boolean self) {
            mMain.removeCallbacks(mRead);
            mMain.postDelayed(mRead, 100);  // (one change is told several times)
        }
    };
    private LocalDate mDay = LocalDate.now();
    private YearMonth mShown = YearMonth.now();
    private List<Events.Line> mEvents = new ArrayList<>();
    private Month mMonth;
    private TextView mName, mTitle;
    private LinearLayout mList;
    private int mReads;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri data = getIntent().getData();
        String type = getIntent().resolveType(this);
        if (state != null) {
            day(LocalDate.ofEpochDay(state.getLong("day")));
        } else if (data != null && "time/epoch".equals(type)) {
            try {
                day(Events.day(ContentUris.parseId(data), false));
            } catch (NumberFormatException e) {
                android.util.Log.w("Calendar", "no time in " + data);
            }
        }

        LinearLayout all = Ui.column(this), bar = Ui.bar(this, "");
        all.setBackgroundColor(Tones.of(this, R.color.bg));
        mName = (TextView) bar.getChildAt(1);
        bar.getChildAt(0).setVisibility(View.GONE);  // (this is where it begins, and the name of a month needs the place)
        Ui.pad(bar, 16, 10, 12, 6);
        TextView today = Ui.button(this, R.string.today, false, v -> choose(LocalDate.now()));
        today.setMinHeight(Ui.dp(this, 36));
        Ui.pad(today, 14, 4, 14, 4);
        bar.addView(today);
        bar.addView(turn(R.string.month_before, -1));
        bar.addView(turn(R.string.month_after, 1));
        bar.addView(Ui.sign(this, R.drawable.plus, R.string.new_event, v -> startActivity(new Intent(this, EventEditActivity.class)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, EventEditActivity.next(mDay)))));
        all.addView(bar);

        mMonth = new Month(this, this::choose, this::turn);
        mTitle = Ui.heading(this, "");
        mList = Ui.column(this);
        LinearLayout day = Ui.column(this);
        day.addView(mTitle);
        day.addView(mList, Ui.wide());
        Ui.pad(day, 16, 0, 16, 24);
        LinearLayout month = Ui.card(this);
        Ui.pad(month, 8, 12, 8, 8);
        month.addView(mMonth, Ui.wide());
        boolean wide = getResources().getConfiguration().screenWidthDp >= 720;
        LinearLayout body = wide ? new LinearLayout(this) : Ui.column(this);
        if (wide) {
            ScrollView left = new ScrollView(this), right = new ScrollView(this);
            LinearLayout around = Ui.column(this);
            around.addView(month, Ui.margin(Ui.wide(), this, 12, 4, 12, 12));
            left.addView(around);
            right.addView(day);
            body.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3));
            body.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 2));
            all.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        } else {
            ScrollView scroll = new ScrollView(this);
            body.addView(month, Ui.margin(Ui.wide(), this, 10, 2, 10, 0));
            body.addView(day, Ui.wide());
            scroll.addView(body);
            all.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }
        Ui.insets(all);
        setContentView(all);
        show();
        getContentResolver().registerContentObserver(CalendarContract.CONTENT_URI, true, mChanges);
        if (data != null && state == null && !"time/epoch".equals(type)) bring(data);
        mWork.execute(() -> Reminding.look(this));
    }

    private ImageView turn(int words, int months) {
        ImageView v = Ui.sign(this, R.drawable.back, words, w -> turn(months));
        // (The arrow of "back" points to where the text begins.)
        if (months > 0) v.setRotation(180);
        v.setImageTintList(ColorStateList.valueOf(Tones.of(this, R.color.accent)));
        return v;
    }

    @Override protected void onResume() {
        super.onResume();
        read();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong("day", mDay.toEpochDay());
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        getContentResolver().unregisterContentObserver(mChanges);
        mMain.removeCallbacks(mRead);
        mWork.shutdown();
    }

    private void day(LocalDate day) {
        mDay = day;
        mShown = YearMonth.from(day);
    }

    private void choose(LocalDate day) {
        boolean other = !YearMonth.from(day).equals(mShown);
        day(day);
        show();
        if (other) read();
    }

    private void turn(int months) {
        YearMonth to = mShown.plusMonths(months);
        choose(to.equals(YearMonth.now()) ? LocalDate.now() : to.atDay(1));
    }

    private void read() {
        if (isDestroyed()) return;
        int now = ++mReads;
        LocalDate from = mMonth.from(mShown), to = mMonth.to(mShown);
        mWork.execute(() -> {
            List<Events.Line> found;
            try {
                // (A day of UTC can begin some hours before or after the same day here.)
                found = Events.between(getContentResolver(), Events.time(from, false) - 86400000L, Events.time(to, false) + 86400000L);
            } catch (RuntimeException e) {
                android.util.Log.e("Calendar", "cannot read the events", e);
                mMain.post(() -> Ui.message(this, getString(R.string.not_done, String.valueOf(e.getMessage()))));
                return;
            }
            mMain.post(() -> {
                if (now != mReads || isDestroyed()) return;
                mEvents = found;
                show();
            });
        });
    }

    private void show() {
        mName.setText(DateTimeFormatter.ofPattern(mShown.getYear() == LocalDate.now().getYear() ? "LLLL" : "LLLL yyyy", Month.locale(this)).format(mShown));
        mMonth.show(mShown, mDay, mEvents);
        String title = DateTimeFormatter.ofPattern("EEEE, d MMMM", Month.locale(this)).format(mDay);
        mTitle.setText(Month.hebrew(this) ? title + "  ·  " + Month.hebrewDate(mDay) : title);
        mList.removeAllViews();
        LinearLayout card = Ui.card(this);
        for (Events.Line one : mEvents) {
            if (mDay.isBefore(one.first()) || mDay.isAfter(one.last())) continue;
            View color = new View(this);
            color.setBackground(Ui.round(this, one.color, 3));
            color.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 5), Ui.dp(this, 36)));
            String more = Events.hours(this, one) + (one.place.isEmpty() ? "" : "  ·  \u2068" + one.place + "\u2069");
            card.addView(Ui.item(this, color, one.title.isEmpty() ? getText(R.string.no_title) : one.title, more, null, v -> startActivity(new Intent(this, EventActivity.class)
                    .setData(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, one.event))
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, one.begin).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, one.end))));
        }
        if (card.getChildCount() == 0) {
            mList.addView(Ui.text(this, getText(R.string.no_events), 15, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 6, 4, 6, 0));
        } else {
            mList.addView(card, Ui.wide());
        }
    }

    /** A file with events: one is shown before it is kept, and of more the person is asked. */
    private void bring(Uri file) {
        mWork.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(file)) {
                List<Events.Event> found = Ics.read(new String(in.readNBytes(MOST), StandardCharsets.UTF_8));
                mMain.post(() -> brought(found));
            } catch (Exception e) {
                android.util.Log.e("Calendar", "cannot read " + file, e);
                mMain.post(() -> Ui.message(this, getString(R.string.not_done, String.valueOf(e.getMessage()))));
            }
        });
    }

    private void brought(List<Events.Event> found) {
        if (isDestroyed()) return;
        if (found.isEmpty()) {
            Ui.message(this, getText(R.string.no_events_in_file));
            return;
        }
        choose(Events.day(found.get(0).begin, found.get(0).allDay));
        if (found.size() == 1) {
            startActivity(EventEditActivity.with(this, found.get(0)));
            return;
        }
        Ui.dialog(this).setMessage(getString(R.string.bring_events, found.size())).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, (d, which) -> mWork.execute(() -> {
                    int kept = 0;
                    String wrong = null;
                    for (Events.Event one : found) {
                        try {
                            Events.save(getApplicationContext(), one);
                            kept++;
                        } catch (RuntimeException e) {
                            android.util.Log.e("Calendar", "not kept: " + one.title, e);
                            wrong = String.valueOf(e.getMessage());
                        }
                    }
                    String says = getString(R.string.brought_events, kept) + (wrong == null ? "" : "\n" + getString(R.string.not_done, wrong));
                    mMain.post(() -> Ui.message(this, says));
                })).show();
    }
}
