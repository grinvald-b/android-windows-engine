// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;

/** Plays the film it is asked for in the whole window, as video apps do.  tests/film.ps1 looks and listens from outside. */
public class Film extends Activity {
    private MediaPlayer mPlayer;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        View view;
        if (getIntent().getBooleanExtra("texture", false)) {
            TextureView one = new TextureView(this);
            one.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture s, int w, int h) { play(new Surface(s)); }
                @Override public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture s, int w, int h) {}
                @Override public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture s) { return true; }
                @Override public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture s) {}
            });
            view = one;
        } else {
            SurfaceView one = new SurfaceView(this);
            one.getHolder().addCallback(new SurfaceHolder.Callback() {
                @Override public void surfaceCreated(SurfaceHolder h) { play(h.getSurface()); }
                @Override public void surfaceChanged(SurfaceHolder h, int format, int width, int height) {}
                @Override public void surfaceDestroyed(SurfaceHolder h) {}
            });
            view = one;
        }
        setContentView(view);
    }

    private void play(Surface surface) {
        if (mPlayer != null) return;
        mPlayer = new MediaPlayer();
        try {
            mPlayer.setSurface(surface);
            mPlayer.setDataSource(getIntent().getStringExtra("film"));
            mPlayer.prepare();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("the film does not open", e);
        }
        mPlayer.start();
    }

    @Override protected void onDestroy() {
        if (mPlayer != null) mPlayer.release();
        super.onDestroy();
    }
}
