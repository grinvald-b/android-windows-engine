// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityThread;
import android.app.Application;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.pm.ActivityInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.util.Rational;
import android.view.MotionEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Picture in picture: the window of the app is small and lies over all others (runtime/window.cc), and the screen in it is
 * seen but does not hear what the person does there.  That is for the buttons which lie over it for a moment: away with it,
 * back to the full size, and those of the app, or of what it plays.  When a screen goes in and out, Activities knows.
 */
final class Pip {
    static final int FULL = 0, CLOSED = 1, AWAY = 2;            // how it ends: runtime/window.cc
    private static final int LEFT = 0, OVER = 1, WANTED = 2;   // what the window says
    private static final float MOST = 2.39f;                   // Android's limits for the shape
    private static final int BUTTONS = 5;
    private static final long STAYS = 3000, TWICE = 300, SEEN = 150;

    /** One of the buttons.  Without a work it is there and does nothing now. */
    private record Button(RectF place, Runnable work) {}

    private static PictureInPictureParams sParams;  // of the screen that is in it, or null
    private static List<Button> sButtons = List.of();
    private static boolean sShows, sOver, sPressed;
    private static long sSince, sTapped;
    private static final Runnable sHide = () -> show(false);

    private Pip() {}

    static boolean on() {
        return sParams != null;
    }

    /** The rules of ActivityClientController.  Whoever calls hears what is wrong, as on a phone. */
    static void check(ActivityInfo info, PictureInPictureParams params, String caller) {
        if (info == null) throw new IllegalStateException(caller + ": Can't find activity for token");
        if (!info.supportsPictureInPicture()) throw new IllegalStateException(caller + ": Current activity does not support picture-in-picture.");
        if (params == null || !params.hasSetAspectRatio()) return;
        float shape = params.getAspectRatioFloat();
        if (shape < 1 / MOST || shape > MOST) {
            throw new IllegalArgumentException(String.format(caller + ": Aspect ratio is too extreme (must be between %f and %f).", 1 / MOST, MOST));
        }
    }

    /** The window gets small, or another shape.  On the main thread. */
    static void show(PictureInPictureParams params) {
        sParams = params;
        Rational shape = params.hasSetAspectRatio() ? params.getAspectRatio() : new Rational(16, 9);
        Desktop.small(shape.getNumerator(), shape.getDenominator());
        Layers.later();
    }

    static void end(int how) {
        if (!on()) return;
        gone();
        Desktop.small(0, how);
    }

    /** The window is not small any more, or nobody sees it. */
    static void gone() {
        sParams = null;
        sButtons = List.of();
        sShows = sOver = false;
        Main.handler().removeCallbacks(sHide);
    }

    static void hears(int what) {
        if (!on()) return;
        if (what == WANTED) {
            Activities.sThis.large();
            return;
        }
        sOver = what == OVER;
        show(sOver);
    }

    private static void show(boolean yes) {
        Main.handler().removeCallbacks(sHide);
        if (yes && !sOver) Main.handler().postDelayed(sHide, STAYS);  // (a finger that has gone)
        if (yes == sShows) return;
        sShows = yes;
        sSince = SystemClock.uptimeMillis();
        Layers.later();
    }

    /** Whether it is for these buttons, and not for the app. */
    static boolean touch(int action, float x, float y) {
        if (!on()) return false;
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) sPressed = sShows && now - sSince > SEEN;  // (what the person did not see yet, they do not mean)
        if (action != MotionEvent.ACTION_UP) return true;
        if (sPressed) {
            for (Button one : sButtons) {
                if (!one.place.contains(x, y)) continue;
                show(true);
                if (one.work != null) one.work.run();
                return true;
            }
        }
        boolean twice = now - sTapped < TWICE;
        sTapped = now;
        if (twice) Activities.sThis.large();
        else show(true);
        return true;
    }

    // ---------------------------------------------------------------- the buttons
    private static final Paint sPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Over the picture of the app.  With the lock of Layers, on the main thread. */
    static void draw(Canvas canvas) {
        if (!on() || !sShows) return;
        float dp = Screen.sDensity / 160f, width = Screen.sWidth, height = Screen.sHeight, half = 20 * dp;
        canvas.drawColor(0x73000000);
        List<Button> buttons = new ArrayList<>();
        buttons.add(new Button(around(width - 24 * dp, 24 * dp, half), () -> Activities.sThis.endSmall()));
        buttons.add(new Button(around(width / 2, height / 2, half), () -> Activities.sThis.large()));
        Path cross = new Path(), corners = new Path();
        float x = width - 24 * dp, y = 24 * dp, arm = 6 * dp;
        cross.moveTo(x - arm, y - arm);
        cross.lineTo(x + arm, y + arm);
        cross.moveTo(x + arm, y - arm);
        cross.lineTo(x - arm, y + arm);
        x = width / 2;
        y = height / 2;
        arm = 9 * dp;
        for (int side = -1; side < 2; side += 2) {
            for (int end = -1; end < 2; end += 2) {
                corners.moveTo(x + side * arm, y + end * arm * 0.35f);
                corners.lineTo(x + side * arm, y + end * arm);
                corners.lineTo(x + side * arm * 0.35f, y + end * arm);
            }
        }
        sPaint.setStyle(Paint.Style.STROKE);
        sPaint.setStrokeWidth(2 * dp);
        sPaint.setStrokeCap(Paint.Cap.ROUND);
        sPaint.setStrokeJoin(Paint.Join.ROUND);
        sPaint.setColor(0xFFFFFFFF);
        canvas.drawPath(cross, sPaint);
        canvas.drawPath(corners, sPaint);
        List<RemoteAction> own = sParams.hasSetActions() ? sParams.getActions() : List.of();
        if (own.isEmpty()) plays(canvas, buttons, dp);
        else own(canvas, buttons, own, dp);
        sButtons = buttons;
    }

    private static RectF around(float x, float y, float half) {
        return new RectF(x - half, y - half, x + half, y + half);
    }

    private static float place(int at, int count, float dp) {
        return Screen.sWidth / 2f + (at - (count - 1) / 2f) * Math.min(52 * dp, Screen.sWidth / (float) count);
    }

    private static void own(Canvas canvas, List<Button> buttons, List<RemoteAction> own, float dp) {
        Application app = ActivityThread.currentApplication();
        int count = Math.min(BUTTONS, own.size());
        for (int i = 0; i < count; i++) {
            RemoteAction one = own.get(i);
            RectF place = around(place(i, count, dp), Screen.sHeight - 26 * dp, 20 * dp);
            Drawable sign = one.getIcon().loadDrawable(app);
            if (sign != null) {
                sign = sign.mutate();
                sign.setTint(0xFFFFFFFF);
                sign.setAlpha(one.isEnabled() ? 255 : 110);
                sign.setBounds((int) (place.left + 8 * dp), (int) (place.top + 8 * dp), (int) (place.right - 8 * dp), (int) (place.bottom - 8 * dp));
                sign.draw(canvas);
            }
            buttons.add(new Button(place, !one.isEnabled() ? null : () -> {
                Main.step("a button of the small window");
                try {
                    one.getActionIntent().send();
                } catch (Exception e) {  // CanceledException (the classes to compile with do not say what a method throws)
                    System.err.println("engine: that button does nothing any more: " + e);
                }
            }));
        }
    }

    /** An app without buttons of its own has those of what it plays, as on a phone. */
    private static void plays(Canvas canvas, List<Button> buttons, float dp) {
        int[] can = Sessions.now();
        sPaint.setStyle(Paint.Style.FILL_AND_STROKE);
        for (int i = 0; i < can.length; i++) {
            int button = can[i];
            float x = place(i, can.length, dp), y = Screen.sHeight - 26 * dp, arm = 7 * dp;
            Path sign = new Path();
            if (button == Sessions.HOLD) {
                sign.addRect(x - arm * 0.8f, y - arm, x - arm * 0.3f, y + arm, Path.Direction.CW);
                sign.addRect(x + arm * 0.3f, y - arm, x + arm * 0.8f, y + arm, Path.Direction.CW);
            } else {
                float to = button == Sessions.BEFORE ? -arm : arm;
                sign.moveTo(x - to * 0.7f, y - arm);
                sign.lineTo(x + to * 0.7f, y);
                sign.lineTo(x - to * 0.7f, y + arm);
                sign.close();
                if (button != Sessions.GO) sign.addRect(x + to * 0.8f - dp, y - arm, x + to * 0.8f + dp, y + arm, Path.Direction.CW);
            }
            canvas.drawPath(sign, sPaint);
            buttons.add(new Button(around(x, y, 20 * dp), () -> Sessions.pressed(button)));
        }
    }
}
