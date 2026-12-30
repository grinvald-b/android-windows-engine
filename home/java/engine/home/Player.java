// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.Locale;
import java.util.function.IntConsumer;

/** What an app plays now, in the panel: the cover and its colour, the song, how far it is, and the buttons (engine/Sessions.java). */
final class Player extends LinearLayout {
    private static final int PLAY = 1, PAUSE = 2, NEXT = 8, PREVIOUS = 16;  // what the app can do, as in Sessions.java
    private static final int PRESS_PLAY = 0, PRESS_PAUSE = 1, PRESS_NEXT = 6, PRESS_PREVIOUS = 7;
    private static final int DARK = 0xFF2F2A55;

    private final long mAll, mAt, mSince;
    private final float mSpeed;
    private final boolean mPlays;
    private final ProgressBar mBar;
    private final TextView mTime;
    private final Runnable mTick = this::tick;

    Player(Activity a, Bundle song, CharSequence app, Drawable icon, IntConsumer press) {
        super(a);
        setOrientation(VERTICAL);
        mAll = song.getLong("long");
        mAt = song.getLong("at");
        mSince = song.getLong("since");
        mSpeed = song.getFloat("speed");
        mPlays = song.getBoolean("plays");
        int can = song.getInt("can");
        Bitmap cover = song.getParcelable("cover");
        int color = color(cover);
        GradientDrawable back = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {color, Ui.mix(color, 0xFF000000, 0.35f)});
        back.setCornerRadius(Ui.dp(a, 26));
        setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), back, null));
        Ui.pad(this, 16, 14, 16, 12);

        LinearLayout top = Ui.row(a);
        ImageView picture = new ImageView(a);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (cover != null) picture.setImageBitmap(cover);
        else picture.setImageDrawable(icon);
        Ui.corners(picture, 14);
        top.addView(picture, new LayoutParams(Ui.dp(a, 60), Ui.dp(a, 60)));
        LinearLayout words = Ui.column(a);
        words.addView(Ui.line(Ui.text(a, "\u2068" + app + "\u2069", 12, 0xCCFFFFFF), 1), Ui.wide());
        TextView title = Ui.line(Ui.title(a, "\u2068" + song.getString("title") + "\u2069", 17), 1);
        title.setTextColor(Color.WHITE);
        words.addView(title, Ui.margin(Ui.wide(), a, 0, 2, 0, 0));
        String artist = song.getString("artist", "");
        if (!artist.isEmpty()) words.addView(Ui.line(Ui.text(a, "\u2068" + artist + "\u2069", 14, 0xDDFFFFFF), 1), Ui.margin(Ui.wide(), a, 0, 1, 0, 0));
        top.addView(words, Ui.margin(Ui.rest(), a, 14, 0, 0, 0));
        addView(top, Ui.wide());

        // (A song goes from the left to the right also in Hebrew, as on every phone.)
        LinearLayout way = Ui.row(a);
        way.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        mBar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        mBar.setMax(1000);
        mBar.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        mBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x66FFFFFF));
        mTime = Ui.text(a, "", 12, 0xCCFFFFFF);
        way.addView(mBar, Ui.rest());
        way.addView(mTime, Ui.margin(new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT), a, 10, 0, 0, 0));
        way.setVisibility(mAll > 0 ? VISIBLE : GONE);
        addView(way, Ui.margin(Ui.wide(), a, 0, 10, 0, 0));

        LinearLayout buttons = Ui.row(a);
        buttons.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        buttons.setGravity(Gravity.CENTER);
        if ((can & PREVIOUS) != 0) buttons.addView(button(a, R.drawable.previous, R.string.song_before, false, v -> press.accept(PRESS_PREVIOUS)));
        if ((can & (mPlays ? PAUSE : PLAY)) != 0) {
            buttons.addView(button(a, mPlays ? R.drawable.pause : R.drawable.play, mPlays ? R.string.song_pause : R.string.song_play, true,
                    v -> press.accept(mPlays ? PRESS_PAUSE : PRESS_PLAY)));
        }
        if ((can & NEXT) != 0) buttons.addView(button(a, R.drawable.next, R.string.song_next, false, v -> press.accept(PRESS_NEXT)));
        if (buttons.getChildCount() > 0) addView(buttons, Ui.margin(Ui.wide(), a, 0, 8, 0, 0));
    }

    private static View button(Activity a, int icon, int words, boolean strong, OnClickListener click) {
        ImageView b = new ImageView(a);
        b.setImageResource(icon);
        b.setImageTintList(android.content.res.ColorStateList.valueOf(strong ? 0xFF1B1A23 : Color.WHITE));
        b.setBackground(Ui.touch(a, strong ? Color.WHITE : 0x00FFFFFF, 24));
        int inside = Ui.dp(a, 11);
        b.setPadding(inside, inside, inside, inside);
        b.setContentDescription(a.getText(words));
        b.setFocusable(true);
        b.setOnClickListener(click);
        LayoutParams place = new LayoutParams(Ui.dp(a, 48), Ui.dp(a, 48));
        place.setMargins(Ui.dp(a, 10), 0, Ui.dp(a, 10), 0);
        b.setLayoutParams(place);
        return b;
    }

    /** The colour of the cover, dark enough for white letters. */
    private static int color(Bitmap cover) {
        if (cover == null) return DARK;
        Bitmap one = Bitmap.createScaledBitmap(cover, 1, 1, true);
        float[] hsv = new float[3];
        Color.colorToHSV(one.getPixel(0, 0), hsv);
        hsv[1] = Math.min(hsv[1], 0.65f);
        hsv[2] = Math.min(hsv[2], 0.42f);
        return Color.HSVToColor(hsv);
    }

    @Override public void onVisibilityAggregated(boolean seen) {
        super.onVisibilityAggregated(seen);
        removeCallbacks(mTick);
        if (seen) tick();
    }

    /** (Only while somebody sees it.) */
    private void tick() {
        if (mAll <= 0) return;
        long at = Math.max(0, Math.min(mAll, mAt + (mPlays ? (long) ((System.currentTimeMillis() - mSince) * mSpeed) : 0)));
        mBar.setProgress((int) (at * 1000 / mAll));
        mTime.setText(time(at) + " / " + time(mAll));
        if (mPlays && at < mAll) postDelayed(mTick, 1000);
    }

    private static String time(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
}
