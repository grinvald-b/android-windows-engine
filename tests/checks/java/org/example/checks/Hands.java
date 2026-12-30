// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/** Says what Android's own detectors understand of a mouse and of fingers, and what is pasted (tests/hands.ps1). */
final class Hands extends View {
    private final GestureDetector mOne;
    private final ScaleGestureDetector mTwo;
    private float mScale = 1, mX, mY;
    private int mMost;
    private String mWrong = "";

    private static void say(String what) {
        System.out.println("HANDS " + what);
        System.out.flush();
    }

    Hands(Context context) {
        super(context);
        setBackgroundColor(Color.WHITE);
        setFocusable(true);
        setFocusableInTouchMode(true);
        post(this::requestFocus);
        mOne = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapUp(MotionEvent e) {
                say("tap");
                return true;
            }

            @Override public void onLongPress(MotionEvent e) {
                say("long at " + Math.round(e.getX()) + "," + Math.round(e.getY()));
            }
        });
        mTwo = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                mScale *= d.getScaleFactor();
                mX = d.getFocusX();
                mY = d.getFocusY();
                return true;
            }
        });
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int count = e.getPointerCount(), action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            mScale = 1;
            mMost = mMoves = 0;
            mWide = 0;
            mWrong = "";
        }
        // As the letter of Android says: the first has the number 0, and each comes and goes once.
        if (action == MotionEvent.ACTION_DOWN && (count != 1 || e.getPointerId(0) != 0)) mWrong += " first";
        if (action == MotionEvent.ACTION_POINTER_DOWN && count != Integer.bitCount(ids(e))) mWrong += " same";
        if (action == MotionEvent.ACTION_UP && count != 1) mWrong += " last";
        mMost = Math.max(mMost, count);
        if (action == MotionEvent.ACTION_MOVE) mMoves++;
        if (count > 1) mWide = Math.max(mWide, Math.abs(e.getX(0) - e.getX(1)));
        mOne.onTouchEvent(e);
        mTwo.onTouchEvent(e);
        if (action == MotionEvent.ACTION_CANCEL) say("cancel");
        if (action == MotionEvent.ACTION_UP) {
            say("up, fingers " + mMost + ", scale " + String.format(java.util.Locale.ROOT, "%.2f", mScale) + " around " + Math.round(mX) + "," + Math.round(mY)
                    + ", moves " + mMoves + " to " + Math.round(mWide) + ", wrong:" + mWrong);
        }
        return true;
    }

    private int mMoves;
    private float mWide;  // how far from each other two fingers were
    private android.net.Uri mPasted;

    @Override public boolean onCheckIsTextEditor() {
        return false;
    }

    /** Ctrl+V takes a picture of Windows, and Ctrl+C gives it back. */
    @Override public boolean onKeyDown(int code, android.view.KeyEvent e) {
        android.content.ClipboardManager all = getContext().getSystemService(android.content.ClipboardManager.class);
        if (e.isCtrlPressed() && code == android.view.KeyEvent.KEYCODE_V) {
            android.content.ClipData clip = all.getPrimaryClip();
            if (clip != null && clip.getItemAt(0).getText() != null) {
                String words = clip.getItemAt(0).getText().toString();
                say("pasted words " + words.length() + " " + words.replace('\n', '|'));
                return true;
            }
            if (clip == null || clip.getItemAt(0).getUri() == null) {
                say("pasted no picture: " + clip);
                return true;
            }
            mPasted = clip.getItemAt(0).getUri();
            try (java.io.InputStream in = getContext().getContentResolver().openInputStream(mPasted)) {
                android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeStream(in);
                say("pasted " + clip.getDescription().getMimeType(0) + " " + b.getWidth() + "x" + b.getHeight() + " " + Integer.toHexString(b.getPixel(10, 10))
                        + " " + Integer.toHexString(b.getPixel(b.getWidth() - 10, b.getHeight() - 10)) + ", its type " + getContext().getContentResolver().getType(mPasted));
            } catch (Exception wrong) {
                say("pasted nothing: " + wrong);
            }
            return true;
        }
        if (e.isCtrlPressed() && code == android.view.KeyEvent.KEYCODE_C) {
            all.setPrimaryClip(android.content.ClipData.newUri(getContext().getContentResolver(), "a picture", mPasted));
            say("copied " + mPasted);
            return true;
        }
        if (e.isCtrlPressed() && code == android.view.KeyEvent.KEYCODE_X) {
            all.setPrimaryClip(android.content.ClipData.newPlainText("words", "מילים\nof the app"));
            say("copied words");
            return true;
        }
        if (code == android.view.KeyEvent.KEYCODE_L) {  // wide, or as the person likes
            say("key L");
            Activity a = (Activity) getContext();
            boolean wide = a.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
            a.setRequestedOrientation(wide ? ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override protected void onSizeChanged(int width, int height, int before, int highBefore) {
        say("size " + width + "x" + height + ", wants " + ((Activity) getContext()).getRequestedOrientation());
    }

    private static int ids(MotionEvent e) {
        int ids = 0;
        for (int i = 0; i < e.getPointerCount(); i++) ids |= 1 << e.getPointerId(i);
        return ids;
    }

    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_SCROLL) return false;
        say("wheel " + e.getAxisValue(MotionEvent.AXIS_HSCROLL) + " " + e.getAxisValue(MotionEvent.AXIS_VSCROLL));
        return true;
    }
}
