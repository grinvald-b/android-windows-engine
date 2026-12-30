// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.app.WallpaperInfo;
import android.app.WallpaperManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.wallpaper.WallpaperService;
import android.view.MotionEvent;
import android.view.SurfaceHolder;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;

/** A wallpaper that moves: a white line on green, and on blue once it was touched.  It writes down what it hears.  (tests/phone.ps1) */
public class Moving extends WallpaperService {
    private void hears(String words) {
        try (FileWriter out = new FileWriter(new File(getFilesDir(), "wall.txt"), true)) {
            out.write(words + "\n");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override public Engine onCreateEngine() {
        return new Line();
    }

    private final class Line extends Engine {
        private final Handler mMain = new Handler(Looper.getMainLooper());
        private int mColor = 0xFF00C853, mDrawn;

        private final Runnable mDraw = new Runnable() {
            @Override public void run() {
                SurfaceHolder holder = getSurfaceHolder();
                Canvas canvas = holder.lockCanvas();
                if (canvas != null) {
                    canvas.drawColor(mColor);
                    Paint white = new Paint();
                    white.setColor(Color.WHITE);
                    int y = (int) (SystemClock.uptimeMillis() / 10 % canvas.getHeight());
                    canvas.drawRect(0, y, canvas.getWidth(), y + 12, white);
                    holder.unlockCanvasAndPost(canvas);
                    if (++mDrawn % 20 == 0) hears("drawn " + mDrawn);
                }
                mMain.removeCallbacks(this);
                if (isVisible()) mMain.postDelayed(this, 50);
            }
        };

        @Override public void onCreate(SurfaceHolder holder) {
            super.onCreate(holder);
            setTouchEventsEnabled(true);
            hears("begins" + (isPreview() ? " to be looked at" : ""));
        }

        @Override public void onSurfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            hears("size " + width + "x" + height + " density " + getResources().getDisplayMetrics().densityDpi);
            mDraw.run();
        }

        @Override public void onVisibilityChanged(boolean visible) {
            hears(visible ? "seen" : "not seen after " + mDrawn);
            if (visible) mDraw.run();
        }

        @Override public void onTouchEvent(MotionEvent event) {
            if (event.getAction() != MotionEvent.ACTION_DOWN) return;
            hears("touched");
            mColor = 0xFF2962FF;
        }

        @Override public void onDestroy() {
            mMain.removeCallbacks(mDraw);
            hears("ends");
            super.onDestroy();
        }
    }

    /** What an app does that gives the phone a picture, or its own live wallpaper. */
    static void give(Activity a, boolean live) {
        WallpaperManager walls = WallpaperManager.getInstance(a);
        if (live) {
            a.startActivity(new Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                    .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, new ComponentName(a, Moving.class)));
            return;
        }
        new Thread(() -> {
            Bitmap picture = Bitmap.createBitmap(300, 600, Bitmap.Config.ARGB_8888);
            picture.eraseColor(0xFFD50000);
            WallpaperInfo before = walls.getWallpaperInfo();
            try {
                int lock = walls.setBitmap(picture, null, true, WallpaperManager.FLAG_LOCK), both = walls.setBitmap(picture, null, true, WallpaperManager.FLAG_SYSTEM);
                System.out.println("WALL supported " + walls.isWallpaperSupported() + ", for a lock screen " + lock + ", for the home screen " + (both > 0)
                        + ", before " + (before == null ? "a picture" : before.getServiceName()) + ", size " + walls.getDesiredMinimumWidth() + "x" + walls.getDesiredMinimumHeight());
            } catch (IOException e) {
                System.out.println("WALL " + e);
            }
        }).start();
    }
}
