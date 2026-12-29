// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.WallpaperColors;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ImageDecoder;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Soft lights in the colours that the person chose, or a picture of the person. */
final class Wallpaper extends Drawable {
    private static final int MOST = 2200;  // points of the longer side
    private final boolean mNight;
    private final int mHue;
    private final Bitmap mOwn;
    private Bitmap mPicture;

    Wallpaper(Context c, String kept) {
        mNight = Tones.night(c);
        mHue = Tones.hue(kept);
        mOwn = kept.startsWith("p") ? BitmapFactory.decodeFile(file(c).getPath()) : null;  // (without the file: the lights)
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), "wallpaper.jpg");
    }

    /** Another word for each wallpaper, also for two pictures of the same colour. */
    static String now(Context c) {
        String kept = Tones.kept(c);
        return kept.startsWith("p") ? kept + " " + file(c).lastModified() : kept;
    }

    /** Takes a picture; gives what is kept about it.  Not on the thread of the screen. */
    static String take(Context c, Uri from) throws IOException {
        Bitmap picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.getContentResolver(), from), (decoder, info, source) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int size = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
            if (size > MOST) {
                decoder.setTargetSize(Math.max(1, info.getSize().getWidth() * MOST / size), Math.max(1, info.getSize().getHeight() * MOST / size));
            }
        });
        File part = new File(file(c).getPath() + ".new");
        try (FileOutputStream out = new FileOutputStream(part)) {
            if (!picture.compress(Bitmap.CompressFormat.JPEG, 92, out)) throw new IOException("the picture cannot be written");
        }
        if (!part.renameTo(file(c))) throw new IOException("the picture cannot be kept");
        float[] hsv = new float[3];
        Color.colorToHSV(WallpaperColors.fromBitmap(picture).getPrimaryColor().toArgb(), hsv);
        // (A grey picture has no colour of its own.)
        return "p" + (hsv[1] < 0.12f ? Tones.FIRST : Math.round(hsv[0]) % 360);
    }

    @Override protected void onBoundsChange(Rect bounds) {
        mPicture = null;
    }

    private void light(Canvas c, Paint p, float x, float y, float size, int color) {
        color = Tones.turned(color, mHue);
        p.setShader(new RadialGradient(x, y, size, color, color & 0xFFFFFF, Shader.TileMode.CLAMP));
        c.drawPaint(p);
    }

    static int ground(boolean night, int hue) {
        return Tones.turned(night ? 0xFF15102B : 0xFF5B4BE0, hue);
    }

    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) return;
        if (mOwn != null) {
            float scale = Math.max(b.width() / (float) mOwn.getWidth(), b.height() / (float) mOwn.getHeight());
            int w = Math.round(b.width() / scale), h = Math.round(b.height() / scale);
            int x = (mOwn.getWidth() - w) / 2, y = (mOwn.getHeight() - h) / 2;
            canvas.drawBitmap(mOwn, new Rect(x, y, x + w, y + h), b, new Paint(Paint.FILTER_BITMAP_FLAG));
            // Words are white on any picture.
            Paint p = new Paint();
            p.setShader(new LinearGradient(0, b.top, 0, b.bottom, new int[] {0x8C000000, 0x33000000, 0x33000000, 0x73000000},
                    new float[] {0, 0.35f, 0.7f, 1}, Shader.TileMode.CLAMP));
            canvas.drawRect(b, p);
            if (mNight) canvas.drawColor(0x40000000);
            return;
        }
        if (mPicture == null) {
            // A small picture is enough for something this soft.
            int w = Math.max(1, b.width() / 4), h = Math.max(1, b.height() / 4);
            mPicture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(mPicture);
            Paint p = new Paint(Paint.DITHER_FLAG);
            float size = Math.max(w, h);
            c.drawColor(ground(mNight, mHue));
            light(c, p, w * 0.95f, h * 0.05f, size * 0.75f, mNight ? 0xB03B2A8C : 0xE03D7BF0);
            light(c, p, w * 0.05f, h * 0.35f, size * 0.70f, mNight ? 0x90551E6B : 0xC09A4FE8);
            light(c, p, w * 0.85f, h * 0.85f, size * 0.65f, mNight ? 0x8A8A2A5C : 0xE0F2689A);
            light(c, p, w * 0.10f, h * 1.02f, size * 0.55f, mNight ? 0x70A04A2C : 0xD0FF9D6B);
        }
        canvas.drawBitmap(mPicture, null, b, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
    }

    @Override public void setAlpha(int alpha) {}

    @Override public void setColorFilter(ColorFilter filter) {}

    @Override public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
