// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.Context;
import android.icu.util.HebrewCalendar;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** The days of a month, with a dot for each event, and in Hebrew also the Hebrew day. */
final class Month extends LinearLayout {
    private static final int WEEKS = 6, DOTS = 3;
    private static final String[] ONES = {"", "א", "ב", "ג", "ד", "ה", "ו", "ז", "ח", "ט"}, TENS = {"", "י", "כ", "ל"},
            // (By the numbers of HebrewCalendar: Adar alef is 5, and Adar, or bet in a leap year, 6.)
            MONTHS = {"תשרי", "חשוון", "כסלו", "טבת", "שבט", "אדר א׳", "אדר", "ניסן", "אייר", "סיוון", "תמוז", "אב", "אלול"};

    private final class Cell {
        final LinearLayout all, dots;
        final TextView number, hebrew;
        LocalDate day;

        Cell(Context c) {
            all = Ui.column(c);
            all.setGravity(Gravity.CENTER_HORIZONTAL);
            all.setFocusable(true);
            all.setMinimumHeight(Ui.dp(c, 46));
            Ui.pad(all, 0, 5, 0, 4);
            number = Ui.text(c, "", 15, 0);
            number.setGravity(Gravity.CENTER);
            number.setTextAlignment(TEXT_ALIGNMENT_GRAVITY);
            all.addView(number, Ui.wide());
            hebrew = Ui.text(c, "", 10, 0);
            hebrew.setGravity(Gravity.CENTER);
            hebrew.setTextAlignment(TEXT_ALIGNMENT_GRAVITY);
            hebrew.setVisibility(mHebrew ? VISIBLE : GONE);
            all.addView(hebrew, Ui.wide());
            dots = Ui.row(c);
            dots.setGravity(Gravity.CENTER);
            all.addView(dots, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 7)));
            all.setOnClickListener(v -> mChosen.accept(day));
        }

        void show(LocalDate day, boolean chosen, List<Events.Line> events) {
            this.day = day;
            Context c = getContext();
            boolean today = day.equals(LocalDate.now());
            int color = Tones.of(c, chosen ? R.color.on_accent : today ? R.color.accent : R.color.text);
            number.setText(String.valueOf(day.getDayOfMonth()));
            number.setTextColor(color);
            number.setTypeface(chosen || today ? Ui.MEDIUM : null);
            hebrew.setText(mHebrew ? hebrewDay(day) : "");
            hebrew.setTextColor(chosen ? color : Tones.of(c, R.color.soft));
            all.setAlpha(YearMonth.from(day).equals(mMonth) ? 1 : 0.38f);
            all.setBackground(Ui.touch(c, chosen ? Tones.of(c, R.color.accent) : today ? Tones.of(c, R.color.accent_soft) : 0, 14));
            all.setSelected(chosen);
            dots.removeAllViews();
            for (int i = 0; i < Math.min(DOTS, events.size()); i++) {
                View dot = new View(c);
                dot.setBackground(Ui.round(c, chosen ? color : events.get(i).color, 3));
                LayoutParams place = new LayoutParams(Ui.dp(c, 5), Ui.dp(c, 5));
                place.setMargins(Ui.dp(c, 1), 0, Ui.dp(c, 1), 0);
                dots.addView(dot, place);
            }
            StringBuilder says = new StringBuilder(DateTimeFormatter.ofPattern("EEEE d MMMM", locale(c)).format(day));
            for (Events.Line one : events) says.append(", ").append(one.title);
            all.setContentDescription(says);
        }
    }

    private final Consumer<LocalDate> mChosen;
    private final Consumer<Integer> mTurns;
    private final boolean mHebrew;
    private final Cell[] mCells = new Cell[WEEKS * 7];
    private final int mFirst;
    private final float mSlop;
    private YearMonth mMonth;
    private float mX, mY;

    /** chosen: a touched day.  turns: 1 for the next month, and -1 for the one before. */
    Month(Context c, Consumer<LocalDate> chosen, Consumer<Integer> turns) {
        super(c);
        mChosen = chosen;
        mTurns = turns;
        mHebrew = hebrew(c);
        mSlop = ViewConfiguration.get(c).getScaledTouchSlop() * 2;
        mFirst = java.util.Calendar.getInstance(locale(c)).getFirstDayOfWeek();  // (1 is Sunday)
        setOrientation(VERTICAL);
        LinearLayout names = Ui.row(c);
        for (int i = 0; i < 7; i++) {
            DayOfWeek day = DayOfWeek.of((mFirst + i + 5) % 7 + 1);
            TextView name = Ui.text(c, day.getDisplayName(TextStyle.NARROW, locale(c)), 12, Tones.of(c, R.color.soft));
            name.setGravity(Gravity.CENTER);
            name.setTextAlignment(TEXT_ALIGNMENT_GRAVITY);
            name.setContentDescription(day.getDisplayName(TextStyle.FULL, locale(c)));
            names.addView(name, Ui.rest());
        }
        addView(names, Ui.margin(Ui.wide(), c, 0, 0, 0, 4));
        for (int week = 0; week < WEEKS; week++) {
            LinearLayout row = Ui.row(c);
            for (int i = 0; i < 7; i++) {
                Cell cell = mCells[week * 7 + i] = new Cell(c);
                row.addView(cell.all, Ui.margin(Ui.rest(), c, 1, 1, 1, 1));
            }
            addView(row, Ui.wide());
        }
    }

    static Locale locale(Context c) {
        return c.getResources().getConfiguration().getLocales().get(0);
    }

    static boolean hebrew(Context c) {
        return locale(c).getLanguage().matches("he|iw");
    }

    /** The first day that is shown of a month. */
    LocalDate from(YearMonth month) {
        LocalDate first = month.atDay(1);
        return first.minusDays(Math.floorMod(first.getDayOfWeek().getValue() % 7 + 1 - mFirst, 7));
    }

    LocalDate to(YearMonth month) {
        return from(month).plusDays(WEEKS * 7);
    }

    void show(YearMonth month, LocalDate chosen, List<Events.Line> events) {
        mMonth = month;
        Map<LocalDate, List<Events.Line>> days = new HashMap<>();
        LocalDate from = from(month), to = to(month);
        for (Events.Line one : events) {
            LocalDate last = one.last();
            for (LocalDate day = one.first().isBefore(from) ? from : one.first(); !day.isAfter(last) && day.isBefore(to); day = day.plusDays(1)) {
                days.computeIfAbsent(day, d -> new ArrayList<>()).add(one);
            }
        }
        for (int i = 0; i < mCells.length; i++) {
            LocalDate day = from.plusDays(i);
            mCells[i].show(day, day.equals(chosen), days.getOrDefault(day, List.of()));
        }
    }

    // ---------------------------------------------------------------- Hebrew days
    private static HebrewCalendar of(LocalDate day) {
        HebrewCalendar calendar = new HebrewCalendar();
        calendar.setTimeInMillis(day.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli());
        return calendar;
    }

    /** Up to 999, as numbers are written with letters. */
    static String letters(int number) {
        StringBuilder all = new StringBuilder();
        for (int hundreds = number / 100; hundreds > 0; hundreds -= Math.min(4, hundreds)) all.append("קרשת".charAt(Math.min(4, hundreds) - 1));
        int rest = number % 100;
        if (rest == 15 || rest == 16) return all.append(rest == 15 ? "טו" : "טז").toString();
        String[] tens = {"", "י", "כ", "ל", "מ", "נ", "ס", "ע", "פ", "צ"};
        return all.append(tens[rest / 10]).append(ONES[rest % 10]).toString();
    }

    private static String hebrewDay(LocalDate day) {
        HebrewCalendar calendar = of(day);
        int number = calendar.get(HebrewCalendar.DAY_OF_MONTH);
        return number == 1 ? letters(1) + " " + month(calendar) : letters(number);
    }

    private static String month(HebrewCalendar calendar) {
        int month = calendar.get(HebrewCalendar.MONTH), year = calendar.get(HebrewCalendar.YEAR);
        boolean leap = (7 * year + 1) % 19 < 7;
        return month == HebrewCalendar.ADAR && leap ? "אדר ב׳" : MONTHS[month];
    }

    /** As "כ״א בטבת תשפ״ז". */
    static String hebrewDate(LocalDate day) {
        HebrewCalendar calendar = of(day);
        return marked(letters(calendar.get(HebrewCalendar.DAY_OF_MONTH))) + " ב" + month(calendar) + " " + marked(letters(calendar.get(HebrewCalendar.YEAR) % 1000));
    }

    private static String marked(String letters) {
        return letters.length() < 2 ? letters + "׳" : letters.substring(0, letters.length() - 1) + "״" + letters.substring(letters.length() - 1);
    }

    // ---------------------------------------------------------------- a finger to the side turns the page
    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            mX = e.getX();
            mY = e.getY();
        }
        return e.getActionMasked() == MotionEvent.ACTION_MOVE && Math.abs(e.getX() - mX) > mSlop && Math.abs(e.getX() - mX) > 2 * Math.abs(e.getY() - mY);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE && Math.abs(e.getX() - mX) > mSlop) getParent().requestDisallowInterceptTouchEvent(true);
        if (e.getActionMasked() == MotionEvent.ACTION_UP && Math.abs(e.getX() - mX) > mSlop) {
            boolean left = e.getX() < mX, rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            mTurns.accept(left != rtl ? 1 : -1);
        }
        return true;
    }
}
