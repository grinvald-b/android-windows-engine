// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.function.IntConsumer;

/** A thick bar from 0 to 100 that a finger moves, with a picture in it. */
final class Thick extends View {
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mPath = new Path();
    private final Drawable mIcon, mNone;
    private final IntConsumer mMoved;
    private final int mOn, mOff, mInk, mSoft;
    private int mValue;
    private boolean mHeld;

    /** none: the picture for 0, or 0 for the same one. */
    Thick(Context c, int icon, int none, CharSequence words, IntConsumer moved) {
        super(c);
        mIcon = c.getDrawable(icon).mutate();
        mNone = none == 0 ? mIcon : c.getDrawable(none).mutate();
        mMoved = moved;
        mOn = Tones.of(c, R.color.accent);
        mOff = Tones.of(c, R.color.accent_soft);
        mInk = Tones.of(c, R.color.on_accent);
        mSoft = Tones.of(c, R.color.accent);
        setContentDescription(words);
        setFocusable(true);
        setDefaultFocusHighlightEnabled(true);
    }

    /** From outside; a finger on it is stronger. */
    void set(int value) {
        if (mHeld || value == mValue) return;
        mValue = Math.max(0, Math.min(100, value));
        invalidate();
    }

    int value() {
        return mValue;
    }

    private void move(int value) {
        value = Math.max(0, Math.min(100, value));
        if (value == mValue) return;
        mValue = value;
        invalidate();
        mMoved.accept(value);
    }

    @Override protected void onMeasure(int wide, int high) {
        setMeasuredDimension(MeasureSpec.getSize(wide), Ui.dp(getContext(), 52));
    }

    private void bar(Canvas canvas, float from, float to, float start, float end, int color) {
        if (to <= from) return;
        float h = getHeight(), edge = Ui.dp(getContext(), 4);
        mPath.reset();
        mPath.addRoundRect(from, edge, to, h - edge, new float[] {start, start, end, end, end, end, start, start}, Path.Direction.CW);
        mPaint.setColor(color);
        canvas.drawPath(mPath, mPaint);
    }

    @Override protected void onDraw(Canvas canvas) {
        Context c = getContext();
        int w = getWidth(), h = getHeight(), gap = Ui.dp(c, 5), thumb = Ui.dp(c, 4), icon = Ui.dp(c, 22);
        float round = Ui.dp(c, 16), small = Ui.dp(c, 3);
        boolean turned = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        canvas.save();
        if (turned) canvas.scale(-1, 1, w / 2f, 0);
        float at = thumb / 2f + (w - thumb) * mValue / 100f;
        bar(canvas, 0, at - thumb / 2f - gap, round, small, mOn);
        bar(canvas, at + thumb / 2f + gap, w, small, round, mOff);
        mPaint.setColor(mOn);
        canvas.drawRoundRect(at - thumb / 2f, 0, at + thumb / 2f, h, thumb / 2f, thumb / 2f, mPaint);
        canvas.restore();
        // The picture lies in the full part, or next to it while that has no room.
        boolean in = at > icon + Ui.dp(c, 26);
        int start = in ? Ui.dp(c, 14) : Math.round(at) + Ui.dp(c, 16);
        int left = turned ? w - start - icon : start;
        Drawable picture = mValue == 0 ? mNone : mIcon;
        picture.setTint(in ? mInk : mSoft);
        picture.setBounds(left, (h - icon) / 2, left + icon, (h + icon) / 2);
        picture.draw(canvas);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float part = event.getX() / Math.max(1, getWidth());
        int value = Math.round(100 * (getLayoutDirection() == LAYOUT_DIRECTION_RTL ? 1 - part : part));
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mHeld = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                move(value);
                return true;
            case MotionEvent.ACTION_MOVE:
                move(value);
                return true;
            case MotionEvent.ACTION_UP:
                move(value);
                performClick();
                mHeld = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                mHeld = false;
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return super.onKeyDown(code, event);
        boolean more = code == KeyEvent.KEYCODE_DPAD_RIGHT != (getLayoutDirection() == LAYOUT_DIRECTION_RTL);
        move(mValue + (more ? 5 : -5));
        return true;
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.SeekBar");
        info.setRangeInfo(new AccessibilityNodeInfo.RangeInfo(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0, 100, mValue));
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            move(mValue + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 5 : -5));
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }
}
