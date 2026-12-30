// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.app.Notification;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.service.notification.StatusBarNotification;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The notifications of all apps that are open, those of one app together, the newest first. */
final class Notes extends LinearLayout {
    /** What the engine knows the choices by (framework/java/engine/Notices.java); else the number of a button. */
    private static final String PLAYS = "engine.plays";
    private static final int BUTTON = -100;  // and below: a button of what plays (Sessions.java)
    private static final int OPENED = -1, ALL_GONE = -2, GONE = -4;
    private static final int STAYS = Notification.FLAG_ONGOING_EVENT | Notification.FLAG_NO_CLEAR | Notification.FLAG_FOREGROUND_SERVICE;
    private static final Map<String, Drawable> sIcons = new HashMap<>();

    private final Activity mActivity;
    private final Runnable mOpened;
    private final Set<String> mWide = new HashSet<>();  // those that show all their words
    private String mSeen = "", mWords = "", mAnswers;  // the words so far, and the notification that is answered
    private int mButton;
    private List<StatusBarNotification> mAll = new ArrayList<>();

    /** opened: an app comes to the front, so the panel can close. */
    Notes(Activity a, Runnable opened) {
        super(a);
        mActivity = a;
        mOpened = opened;
        setOrientation(VERTICAL);
    }

    static List<StatusBarNotification> now(Activity a) {
        List<StatusBarNotification> all = new ArrayList<>();
        Map<String, Integer> children = new HashMap<>();
        StatusBarNotification[] found = a.getSystemService(android.app.NotificationManager.class).getActiveNotifications();
        for (StatusBarNotification one : found) {
            if (!summary(one)) children.merge(one.getPackageName() + "\n" + one.getTag(), 1, Integer::sum);
        }
        // (A summary says what its group says, for devices that cannot show groups.)
        for (StatusBarNotification one : found) {
            if (!summary(one) || !children.containsKey(one.getPackageName() + "\n" + one.getTag())) all.add(one);
        }
        // (Those without a sound come below the others.  An app can post several in the same millisecond; it numbers them.)
        all.sort(java.util.Comparator.comparing((StatusBarNotification one) -> !one.getNotification().extras.containsKey(PLAYS))
                .thenComparing((StatusBarNotification one) -> one.getNotification().extras.getBoolean("engine.silent"))
                .thenComparing(StatusBarNotification::getPostTime, java.util.Comparator.reverseOrder())
                .thenComparing(StatusBarNotification::getId, java.util.Comparator.reverseOrder()));
        return all;
    }

    private static boolean summary(StatusBarNotification one) {
        return one.getTag() != null && (one.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) != 0;
    }

    static Drawable icon(Activity a, String app) {
        return sIcons.computeIfAbsent(app, name -> {
            try {
                return HomeActivity.icon(a, a.getPackageManager().getApplicationIcon(name), 36);
            } catch (PackageManager.NameNotFoundException e) {
                return a.getDrawable(R.drawable.bell);  // it was removed right now
            }
        });
    }

    /** How long ago. */
    static String when(Activity a, long time) {
        long now = System.currentTimeMillis();
        return Math.abs(now - time) < DateUtils.MINUTE_IN_MILLIS ? a.getString(R.string.just_now)
                : DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString();
    }

    private static String words(Notification n, String what) {
        CharSequence text = n.extras.getCharSequence(what);
        return text == null ? "" : text.toString().trim();
    }

    /** The panel closed.  Words that were written stay for the next time; an empty field does not. */
    void closed() {
        if (mAnswers == null || !mWords.isBlank()) return;
        mAnswers = null;
        fill();
    }

    boolean clears() {
        for (StatusBarNotification one : mAll) if ((one.getNotification().flags & STAYS) == 0) return true;
        return false;
    }

    int count() {
        return mAll.size();
    }

    void set(List<StatusBarNotification> all) {
        if (mAnswers != null) {
            boolean there = false;
            for (StatusBarNotification one : all) there |= mAnswers.equals(one.getPackageName() + one.getId());
            if (there && findFocus() instanceof android.widget.EditText) return;  // (nothing moves while a person writes)
            if (!there) {
                mAnswers = null;
                mWords = "";
            }
        }
        StringBuilder seen = new StringBuilder().append(System.currentTimeMillis() / 60000);  // (they say how old they are)
        for (StatusBarNotification one : all) {
            Notification n = one.getNotification();
            seen.append('\n').append(one.getPackageName()).append(one.getId()).append(n.when).append(words(n, Notification.EXTRA_TITLE))
                    .append(words(n, Notification.EXTRA_TEXT)).append(n.extras.getInt(Notification.EXTRA_PROGRESS)).append(n.flags)
                    .append(n.actions == null ? 0 : n.actions.length);
            android.os.Bundle song = n.extras.getBundle(PLAYS);
            if (song != null) {
                seen.append(song.getBoolean("plays")).append(song.getInt("can")).append(song.getString("title")).append(song.getString("artist")).append(song.getLong("since"));
            }
        }
        if (seen.toString().equals(mSeen)) return;
        mSeen = seen.toString();
        mAll = all;
        fill();
    }

    private void fill() {
        removeAllViews();
        Map<String, List<StatusBarNotification>> apps = new LinkedHashMap<>();
        for (StatusBarNotification one : mAll) apps.computeIfAbsent(one.getPackageName(), a -> new ArrayList<>()).add(one);
        apps.forEach((app, list) -> {
            for (int i = 0; i < list.size(); i++) {
                addView(card(list.get(i), i == 0, i == list.size() - 1), Ui.margin(Ui.wide(), mActivity, 0, i == 0 ? 8 : 2, 0, 0));
            }
        });
    }

    private void tell(StatusBarNotification one, int what) {
        tell(one, what, null);
    }

    /** Whether the app heard it. */
    private boolean tell(StatusBarNotification one, int what, String answer) {
        Intent to = new Intent("engine.NOTICE").setPackage(one.getPackageName()).putExtra("number", one.getId()).putExtra("what", what);
        if (answer != null) to.putExtra("answer", answer);
        try {
            mActivity.startActivity(to);
            return true;
        } catch (RuntimeException e) {
            android.util.Log.w("home", "the app has ended: " + e);
            return false;
        }
    }

    /** A place to write an answer, below the notification. */
    private View answer(StatusBarNotification one, int what) {
        Activity a = mActivity;
        LinearLayout row = Ui.row(a);
        row.setBackground(Ui.round(a, Tones.of(a, R.color.shade), 22));
        Ui.pad(row, 16, 0, 4, 0);
        android.widget.EditText field = new android.widget.EditText(a);
        field.setBackground(null);
        field.setHint(R.string.answer);
        field.setTextSize(15);
        field.setTextColor(Tones.of(a, R.color.text));
        field.setHintTextColor(Tones.of(a, R.color.soft));
        field.setMaxLines(4);
        field.setText(mWords);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override public void afterTextChanged(android.text.Editable now) {
                mWords = now.toString();
            }
        });
        Runnable send = () -> {
            if (mWords.isBlank()) return;
            if (!tell(one, what, mWords.trim())) {
                Ui.message(a, a.getText(R.string.answer_failed));
                return;
            }
            mAnswers = null;
            mWords = "";
            fill();
        };
        field.setOnEditorActionListener((v, action, event) -> {
            if (event != null && event.getAction() != android.view.KeyEvent.ACTION_DOWN) return true;
            send.run();
            return true;
        });
        row.addView(field, Ui.rest());
        ImageView go = new ImageView(a);
        go.setImageResource(R.drawable.send);
        go.setImageTintList(android.content.res.ColorStateList.valueOf(Tones.of(a, R.color.accent)));
        go.setBackground(Ui.touch(a, 0, 20));
        int inside = Ui.dp(a, 9);
        go.setPadding(inside, inside, inside, inside);
        go.setContentDescription(a.getText(R.string.send));
        go.setFocusable(true);
        go.setOnClickListener(v -> send.run());
        row.addView(go, new LayoutParams(Ui.dp(a, 40), Ui.dp(a, 40)));
        field.post(field::requestFocus);
        return row;
    }

    private void gone(StatusBarNotification one) {
        List<StatusBarNotification> rest = new ArrayList<>(mAll);
        rest.remove(one);
        mAll = rest;
        mSeen = "";
        fill();
    }

    /** All that a person can clear. */
    void clear() {
        Set<String> told = new HashSet<>();
        List<StatusBarNotification> rest = new ArrayList<>();
        for (StatusBarNotification one : mAll) {
            if ((one.getNotification().flags & STAYS) != 0) rest.add(one);
            if (told.add(one.getPackageName())) tell(one, ALL_GONE);
        }
        mAll = rest;
        mSeen = "";
        fill();
    }

    private View card(StatusBarNotification one, boolean first, boolean last) {
        Activity a = mActivity;
        Notification n = one.getNotification();
        if (n.extras.containsKey(PLAYS)) {
            CharSequence app = name(one.getPackageName());
            Player player = new Player(a, n.extras.getBundle(PLAYS), app, icon(a, one.getPackageName()), button -> tell(one, BUTTON - button));
            touches(player, one, app.toString());
            return player;
        }
        String key = one.getPackageName() + one.getId(), title = words(n, Notification.EXTRA_TITLE);
        boolean wide = mWide.contains(key);
        String big = words(n, Notification.EXTRA_BIG_TEXT), text = wide && !big.isEmpty() ? big : words(n, Notification.EXTRA_TEXT);
        LinearLayout card = Ui.column(a);
        float top = Ui.dp(a, first ? 26 : 6), bottom = Ui.dp(a, last ? 26 : 6);
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(Tones.of(a, R.color.card));
        shape.setCornerRadii(new float[] {top, top, top, top, bottom, bottom, bottom, bottom});
        card.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22808080), shape, null));
        Ui.pad(card, 14, 12, 14, 12);

        LinearLayout row = Ui.row(a);
        row.setGravity(Gravity.TOP);
        ImageView icon = new ImageView(a);
        icon.setImageDrawable(icon(a, one.getPackageName()));
        row.addView(icon, new LayoutParams(Ui.dp(a, 36), Ui.dp(a, 36)));
        LinearLayout middle = Ui.column(a);
        CharSequence name = name(one.getPackageName());
        String when = when(a, n.when);
        middle.addView(Ui.line(Ui.text(a, "\u2068" + name + "\u2069 · " + when, 12, Tones.of(a, R.color.soft)), 1), Ui.wide());
        if (!title.isEmpty()) middle.addView(Ui.line(Ui.title(a, "\u2068" + title + "\u2069", 15), wide ? 4 : 1), Ui.margin(Ui.wide(), a, 0, 1, 0, 0));
        if (!text.isEmpty()) {
            TextView words = Ui.text(a, text, 14, Tones.of(a, R.color.soft));
            words.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            middle.addView(Ui.line(words, wide ? 14 : 2), Ui.margin(Ui.wide(), a, 0, 1, 0, 0));
        }
        int most = n.extras.getInt(Notification.EXTRA_PROGRESS_MAX);
        boolean moves = n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE);
        if (most > 0 || moves) {
            ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(Math.max(1, most));
            bar.setProgress(n.extras.getInt(Notification.EXTRA_PROGRESS));
            bar.setIndeterminate(moves);
            middle.addView(bar, Ui.margin(Ui.wide(), a, 0, 4, 0, 0));
        }
        row.addView(middle, Ui.margin(Ui.rest(), a, 12, 0, 8, 0));
        @SuppressWarnings("deprecation") Bitmap face = n.largeIcon;
        if (face != null) {
            ImageView picture = new ImageView(a);
            picture.setImageBitmap(face);
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Ui.corners(picture, 12);
            row.addView(picture, new LayoutParams(Ui.dp(a, 40), Ui.dp(a, 40)));
        }
        int buttons = n.actions == null ? 0 : n.actions.length;
        if (buttons > 0 || !big.isEmpty() || text.length() > 60) {
            ImageView more = new ImageView(a);
            more.setImageResource(R.drawable.expand);
            more.setImageTintList(android.content.res.ColorStateList.valueOf(Tones.of(a, R.color.text)));
            more.setBackground(Ui.touch(a, Tones.of(a, R.color.line), 12));
            more.setRotation(wide ? 180 : 0);
            more.setContentDescription(a.getText(wide ? R.string.less : R.string.more));
            more.setFocusable(true);
            more.setOnClickListener(v -> {
                if (!mWide.remove(key)) mWide.add(key);
                fill();
            });
            row.addView(more, Ui.margin(new LayoutParams(Ui.dp(a, 32), Ui.dp(a, 24)), a, 6, 0, 0, 0));
        }
        card.addView(row, Ui.wide());
        if (wide && buttons > 0) {
            LinearLayout line = Ui.row(a);
            for (int i = 0; i < buttons; i++) {
                int what = i;
                TextView button = Ui.line(Ui.text(a, n.actions[i].title, 14, Tones.of(a, R.color.accent)), 1);
                button.setTypeface(Ui.MEDIUM);
                button.setBackground(Ui.touch(a, Tones.of(a, R.color.accent_soft), 16));
                Ui.pad(button, 14, 8, 14, 8);
                button.setFocusable(true);
                button.setOnClickListener(v -> {
                    if (n.actions[what].getRemoteInputs() == null) {
                        tell(one, what);
                        return;
                    }
                    mAnswers = key;
                    mButton = what;
                    fill();
                });
                line.addView(button, Ui.margin(new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), a, i == 0 ? 0 : 8, 0, 0, 0));
            }
            card.addView(line, Ui.margin(Ui.wide(), a, 48, 10, 0, 0));
        }
        if (key.equals(mAnswers)) card.addView(answer(one, mButton), Ui.margin(Ui.wide(), a, 0, 10, 0, 0));
        touches(card, one, name.toString());
        return card;
    }

    private CharSequence name(String app) {
        PackageManager all = mActivity.getPackageManager();
        try {
            ApplicationInfo info = all.getApplicationInfo(app, 0);
            return info.loadLabel(all);
        } catch (PackageManager.NameNotFoundException e) {
            android.util.Log.i("home", "removed right now: " + app);
            return app;
        }
    }

    /** A touch opens the app, a long one asks how the person wants its notifications, and to the side it goes away. */
    private void touches(View card, StatusBarNotification one, String label) {
        card.setFocusable(true);
        card.setOnClickListener(v -> {
            tell(one, OPENED);
            mOpened.run();
        });
        card.setOnLongClickListener(v -> {
            choose(one.getPackageName(), label);
            return true;
        });
        swipe(card, (one.getNotification().flags & STAYS) != 0, () -> {
            tell(one, GONE);
            gone(one);
        });
    }

    /** How the person wants the notifications of this app from now on. */
    private void choose(String app, String label) {
        Activity a = mActivity;
        CharSequence[] ways = {a.getText(R.string.notices_loud), a.getText(R.string.notices_silent), a.getText(R.string.notices_none)};
        Ui.dialog(a).setTitle("\u2068" + label + "\u2069").setSingleChoiceItems(ways, SettingsActivity.silent(a, app) ? 1 : 0, (dialog, which) -> {
            if (which < 2) {
                SettingsActivity.silent(a, app, which == 1);
            } else {
                try {
                    Phone.permission(a, app, android.Manifest.permission.POST_NOTIFICATIONS, false);
                } catch (RuntimeException e) {
                    Ui.message(a, String.valueOf(e.getMessage()));
                }
            }
            dialog.dismiss();
        }).setPositiveButton(R.string.details, (dialog, which) ->
                a.startActivity(new Intent(a, SettingsActivity.class).setData(Uri.fromParts("package", app, null)))).show();
    }

    /** To the side with it: away.  One that stays comes back. */
    private void swipe(View card, boolean stays, Runnable away) {
        int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        card.setOnTouchListener(new OnTouchListener() {
            private float mX, mY;
            private boolean mMoves;
            private VelocityTracker mSpeed;

            @Override public boolean onTouch(View v, MotionEvent event) {
                float dx = event.getRawX() - mX, dy = event.getRawY() - mY;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        mX = event.getRawX();
                        mY = event.getRawY();
                        mMoves = false;
                        mSpeed = VelocityTracker.obtain();
                        mSpeed.addMovement(event);
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        if (mSpeed != null) mSpeed.addMovement(event);
                        if (!mMoves && Math.abs(dx) > slop && Math.abs(dx) > 1.5f * Math.abs(dy)) {
                            mMoves = true;
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                            v.cancelLongPress();
                            v.setPressed(false);
                        }
                        if (mMoves) {
                            float to = stays ? dx / 4 : dx;
                            v.setTranslationX(to);
                            v.setAlpha(1 - Math.min(0.7f, Math.abs(to) / v.getWidth()));
                        }
                        return mMoves;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float speed = 0;
                        if (mSpeed != null) {
                            mSpeed.computeCurrentVelocity(1000);
                            speed = mSpeed.getXVelocity();
                            mSpeed.recycle();
                            mSpeed = null;
                        }
                        if (!mMoves) return false;
                        boolean goes = !stays && event.getActionMasked() == MotionEvent.ACTION_UP && (Math.abs(dx) > v.getWidth() * 0.35f
                                || Math.abs(speed) > Ui.dp(getContext(), 900) && speed > 0 == dx > 0);
                        if (goes) {
                            v.animate().translationX(dx > 0 ? v.getWidth() : -v.getWidth()).alpha(0).setDuration(140).withEndAction(away).start();
                        } else {
                            v.animate().translationX(0).alpha(1).setDuration(180).start();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
        if (!stays) {
            card.setAccessibilityDelegate(new AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS);
                }

                @Override public boolean performAccessibilityAction(View host, int action, android.os.Bundle arguments) {
                    if (action != android.view.accessibility.AccessibilityNodeInfo.ACTION_DISMISS) return super.performAccessibilityAction(host, action, arguments);
                    away.run();
                    return true;
                }
            });
        }
    }
}
