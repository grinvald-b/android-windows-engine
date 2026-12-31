// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The screen while something rings: what it is, and how to stop it. */
public final class RingActivity extends Activity {
    private TextView mHour, mName, mLater;
    private final Runnable mMinute = this::show;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout all = Ui.column(this);
        all.setGravity(Gravity.CENTER);
        all.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xFF2A2F6E, 0xFF4C5BD4}));
        Ui.insets(all);
        mHour = words(64);
        mName = words(22);
        all.addView(mHour, Ui.wide());
        all.addView(mName, Ui.margin(Ui.wide(), this, 24, 6, 24, 56));
        mLater = button(0x33FFFFFF, Color.WHITE, v -> {
            RingService ring = RingService.sThis;
            if (ring == null) return;
            if (ring.alarms.isEmpty()) ring.more();
            else ring.snooze();
        });
        TextView end = button(Color.WHITE, 0xFF2A2F6E, v -> {
            if (RingService.sThis != null) RingService.sThis.end();
        });
        end.setText(R.string.end_it);
        all.addView(mLater, Ui.margin(new LinearLayout.LayoutParams(Ui.dp(this, 240), Ui.dp(this, 56)), this, 0, 0, 0, 16));
        all.addView(end, new LinearLayout.LayoutParams(Ui.dp(this, 240), Ui.dp(this, 56)));
        setContentView(all);
    }

    private TextView words(float size) {
        TextView t = Ui.text(this, "", size, Color.WHITE);
        t.setTypeface(Ui.MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setTextAlignment(View.TEXT_ALIGNMENT_GRAVITY);
        return t;
    }

    private TextView button(int below, int above, View.OnClickListener click) {
        TextView t = words(18);
        t.setTextColor(above);
        t.setBackground(Ui.touch(this, below, 28));
        t.setFocusable(true);
        t.setOnClickListener(click);
        return t;
    }

    private void show() {
        RingService ring = RingService.sThis;
        if (ring == null) {
            finish();
            return;
        }
        mHour.setText(Rings.hour(this, System.currentTimeMillis()));
        mName.setText(ring.title());
        mLater.setText(ring.alarms.isEmpty() ? R.string.one_minute_more : R.string.snooze);
        mHour.removeCallbacks(mMinute);
        mHour.postDelayed(mMinute, 60000 - System.currentTimeMillis() % 60000);
    }

    @Override protected void onStart() {
        super.onStart();
        RingService.sChanged = this::show;
        show();
    }

    @Override protected void onStop() {
        super.onStop();
        RingService.sChanged = null;
        mHour.removeCallbacks(mMinute);
    }

    /** It goes on ringing until the person has chosen. */
    @Override public void onBackPressed() {}
}
