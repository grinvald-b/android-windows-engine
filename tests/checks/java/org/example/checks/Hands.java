// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.content.Context;
import android.graphics.Color;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/** Says what Android's own detectors understand of a mouse and of fingers (tests/hands.ps1). */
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
            mMost = 0;
            mWrong = "";
        }
        // As the letter of Android says: the first has the number 0, and each comes and goes once.
        if (action == MotionEvent.ACTION_DOWN && (count != 1 || e.getPointerId(0) != 0)) mWrong += " first";
        if (action == MotionEvent.ACTION_POINTER_DOWN && count != Integer.bitCount(ids(e))) mWrong += " same";
        if (action == MotionEvent.ACTION_UP && count != 1) mWrong += " last";
        mMost = Math.max(mMost, count);
        mOne.onTouchEvent(e);
        mTwo.onTouchEvent(e);
        if (action == MotionEvent.ACTION_CANCEL) say("cancel");
        if (action == MotionEvent.ACTION_UP) {
            say("up, fingers " + mMost + ", scale " + String.format(java.util.Locale.ROOT, "%.2f", mScale) + " around " + Math.round(mX) + "," + Math.round(mY)
                    + ", wrong:" + mWrong);
        }
        return true;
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
