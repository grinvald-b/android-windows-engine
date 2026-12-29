// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Pictures from the network, kept in memory and on the disk. */
final class Pictures {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newFixedThreadPool(4);
    private static final LruCache<String, Bitmap> KEPT = new LruCache<>(24 << 20) {
        @Override protected int sizeOf(String url, Bitmap picture) {
            return picture.getByteCount();
        }
    };

    /** Shows a picture once it is here, if the view still wants it then. */
    static void show(ImageView view, String url, int height) {
        view.setTag(url);
        Bitmap kept = url == null ? null : KEPT.get(url);
        view.setImageBitmap(kept);
        if (kept != null) plain(view);
        if (url == null || kept != null) return;
        Context c = view.getContext().getApplicationContext();
        WORK.execute(() -> {
            if (!url.equals(view.getTag())) return;  // (the list has moved on)
            Bitmap picture = load(c, url, height);
            if (picture == null) return;
            KEPT.put(url, picture);
            MAIN.post(() -> {
                if (!url.equals(view.getTag())) return;
                view.setImageBitmap(picture);
                plain(view);
                view.setAlpha(0f);
                view.animate().alpha(1).setDuration(150);
            });
        });
    }

    /** The letter must not be seen through an icon. */
    private static void plain(ImageView view) {
        if (view.getBackground() instanceof Letter) view.setBackgroundColor(Tones.of(view.getContext(), R.color.card));
    }

    /** The icon of an app, and until it is here, or if there is none, the first letter of its name. */
    static void icon(ImageView view, Catalog.Entry app, int size) {
        String name = app.title().toString().trim();
        view.setBackground(new Letter(name, app.name.hashCode()));
        show(view, app.url("icon"), size);
    }

    /** A letter on a coloured square. */
    private static final class Letter extends android.graphics.drawable.Drawable {
        private static final int[] COLORS = {0xFF6C5CE7, 0xFF2F74E8, 0xFF0F9D77, 0xFFE2683C, 0xFFD6457A, 0xFF8E4EC6, 0xFF55607A, 0xFFB7791F};
        private final String letter;
        private final int color;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        Letter(String name, int number) {
            letter = name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase();
            color = COLORS[(number & 0x7FFFFFFF) % COLORS.length];
            paint.setTypeface(Ui.MEDIUM);
            paint.setTextAlign(android.graphics.Paint.Align.CENTER);
        }

        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.Rect r = getBounds();
            paint.setColor(color);
            c.drawRect(r, paint);
            paint.setColor(android.graphics.Color.WHITE);
            paint.setTextSize(r.height() * 0.46f);
            c.drawText(letter, r.exactCenterX(), r.exactCenterY() - (paint.ascent() + paint.descent()) / 2, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }

    private static Bitmap load(Context c, String url, int height) {
        File file = new File(c.getCacheDir(), "picture-" + Integer.toHexString(url.hashCode()) + url.length());
        try {
            byte[] data;
            if (file.isFile()) {
                data = Files.readAllBytes(file.toPath());
            } else {
                data = Catalog.fetch(url, 8 << 20);
                File part = File.createTempFile("part", null, c.getCacheDir());
                Files.write(part.toPath(), data);
                if (!part.renameTo(file)) part.delete();
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, options);
            options.inJustDecodeBounds = false;
            options.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(1, options.outHeight / Math.max(1, height))));
            return BitmapFactory.decodeByteArray(data, 0, data.length, options);
        } catch (IOException e) {
            android.util.Log.i("store", "no picture " + url + ": " + e.getMessage());
            return null;
        }
    }

    private Pictures() {}
}
