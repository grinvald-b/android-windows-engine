// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.File;
import java.io.IOException;

/** Asks the camera app of the phone for photos and a film, one after the other (tests/photos.ps1 takes them). */
final class Photos {
    /** A small one, one for a file of its own, one for a new file of MediaStore, a film, and one that the person does not take. */
    static final int SMALL = 81, OWN = 82, MEDIA = 83, FILM = 84, NONE = 85;
    private static Uri sMedia;

    static boolean is(int request) {
        return request >= SMALL && request <= NONE;
    }

    static void ask(Activity a, int which) {
        Intent intent = new Intent(which == FILM ? MediaStore.ACTION_VIDEO_CAPTURE : MediaStore.ACTION_IMAGE_CAPTURE);
        if (which == SMALL) System.out.println("PHOTO is there: " + intent.resolveActivity(a.getPackageManager()));
        if (which == OWN) intent.putExtra(MediaStore.EXTRA_OUTPUT, Uri.parse("content://org.example.checks.shelf/photo"));
        if (which == MEDIA) {
            android.content.ContentValues row = new android.content.ContentValues();
            row.put(MediaStore.MediaColumns.DISPLAY_NAME, "asked-" + System.currentTimeMillis() + ".jpg");
            row.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
            sMedia = a.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, sMedia);
        }
        if (which == FILM) intent.putExtra(MediaStore.EXTRA_DURATION_LIMIT, 3);
        a.startActivityForResult(intent, which);
    }

    /** How large it is, and whether there is anything to see in it. */
    private static String about(Bitmap b) {
        if (b == null) return "no picture";
        java.util.Set<Integer> colours = new java.util.HashSet<>();
        for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) colours.add(b.getPixel(b.getWidth() * x / 16, b.getHeight() * y / 16) & 0xF0F0F0);
        return b.getWidth() + "x" + b.getHeight() + (colours.size() > 1 ? " with something" : " with nothing");
    }

    private static String look(Activity a, int which, int code, Intent data) throws IOException {
        if (which == NONE) return code + (data == null ? "" : " " + data);
        if (which == SMALL) return code + " " + about(data == null ? null : data.getParcelableExtra("data", Bitmap.class));
        if (which == OWN) return code + " " + about(BitmapFactory.decodeFile(new File(a.getCacheDir(), "photo.jpg").getPath()));
        if (which == MEDIA) {
            try (java.io.InputStream in = a.getContentResolver().openInputStream(sMedia)) {
                return code + " " + about(BitmapFactory.decodeStream(in));
            }
        }
        if (data == null || data.getData() == null) return code + " no film";
        try (MediaMetadataRetriever facts = new MediaMetadataRetriever()) {
            facts.setDataSource(a, data.getData());
            int length = Integer.parseInt(facts.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            return code + " " + about(facts.getFrameAtTime(0)) + (length > 1500 && length < 5000 ? ", as long as asked" : ", " + length + " ms")
                    + ", sound " + facts.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO);
        }
    }

    static void taken(Activity a, int which, int code, Intent data) {
        new Thread(() -> {
            String said;
            try {
                said = look(a, which, code, data);
            } catch (IOException | RuntimeException e) {
                said = "FAIL " + e;
            }
            System.out.println("PHOTO " + (which - SMALL + 1) + ": " + said);
            if (which < NONE) new android.os.Handler(a.getMainLooper()).postDelayed(() -> ask(a, which + 1), 6000);  // (who tests sees the camera go)
            else System.out.println("PHOTO that is all");
        }, "photo").start();
    }

    private Photos() {}
}
