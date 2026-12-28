// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.view.View;
import android.widget.LinearLayout;

/** A thick bar for something of the computer, "volume" or "brightness".  It is not seen where the computer has no such thing. */
final class Loud extends LinearLayout {
    private final Activity mActivity;
    private final String mWhat;
    private final Thick mBar;
    private int mWanted = -1;
    private boolean mSends;

    Loud(Activity a, String what) {
        super(a);
        mActivity = a;
        mWhat = what;
        boolean sound = what.equals("volume");
        mBar = new Thick(a, sound ? R.drawable.volume : R.drawable.sun, sound ? R.drawable.mute : 0,
                a.getText(sound ? R.string.volume : R.string.brightness), this::send);
        addView(mBar, Ui.wide());
        setVisibility(GONE);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        look();
    }

    void look() {
        Computer.ask(mActivity, mWhat, null, text -> {
            int now = Computer.number(text);
            setVisibility(now < 0 ? View.GONE : View.VISIBLE);
            if (now >= 0 && !mSends) mBar.set(now);
        });
    }

    /** One after the other, and only the newest: a finger is faster than some screens. */
    private void send(int value) {
        mWanted = value;
        if (mSends) return;
        mSends = true;
        mWanted = -1;
        Computer.ask(mActivity, mWhat, String.valueOf(value), text -> {
            mSends = false;
            if (mWanted >= 0) send(mWanted);
        });
    }
}
