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
                view.setAlpha(0f);
                view.animate().alpha(1).setDuration(150);
            });
        });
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
