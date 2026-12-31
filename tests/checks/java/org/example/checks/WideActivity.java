// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

/**
 * A screen that lies on its side, as many games are.  They ask for their size once, when their first surface comes: it has
 * to be wide from the start, and not only after a moment.
 */
public final class WideActivity extends Activity implements SurfaceHolder.Callback {
    static java.util.concurrent.CompletableFuture<WideActivity> sShown;
    static final java.util.List<String> sSeen = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    private static void saw(String what, int width, int height) {
        sSeen.add(what + " " + (width > height ? "wide" : "high") + " " + width + "x" + height);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Rect window = getWindowManager().getCurrentWindowMetrics().getBounds();
        saw("made", window.width(), window.height());
        Configuration now = getResources().getConfiguration();
        saw("configuration", now.orientation == Configuration.ORIENTATION_LANDSCAPE ? now.screenWidthDp : 0, now.screenHeightDp);
        SurfaceView view = new SurfaceView(this);
        view.getHolder().addCallback(this);
        setContentView(view);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        saw("surface", holder.getSurfaceFrame().width(), holder.getSurfaceFrame().height());
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        saw("size", width, height);
    }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {}

    @Override public void onWindowFocusChanged(boolean focus) {
        if (focus) sShown.complete(this);
    }
}
