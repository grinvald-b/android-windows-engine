// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;

/** One app gives another one a long text, things that are no words, and a file.  (tests/much.ps1) */
final class Much {
    private static final String OTHER = "org.example.checks37";

    /** Not one letter again and again: a piece that is missing or stands elsewhere has to be seen. */
    private static String words(int letters) {
        StringBuilder b = new StringBuilder(letters);
        for (int i = 0; i < letters; i++) b.append(i % 7 == 6 ? ' ' : (char) ('א' + (i * 31 + i / 7) % 27));
        return b.toString();
    }

    static void give(Activity a) {
        Intent from = a.getIntent();
        int letters = Integer.parseInt(from.getStringExtra("letters"));
        Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain").setClassName(OTHER, ChecksActivity.class.getName())
                .putExtra("only", "much").putExtra("letters", letters).putExtra(Intent.EXTRA_TEXT, words(letters));
        if (from.hasExtra("things")) {
            intent.putExtra("who", new ComponentName(a, Much.class)).putStringArrayListExtra("list", new ArrayList<>(Arrays.asList("א", "b")));
        }
        if (from.hasExtra("file")) {
            intent.putExtra(Intent.EXTRA_STREAM, Uri.parse("content://org.example.checks.shelf/books/" + Uri.encode(from.getStringExtra("file"))))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        try {
            a.startActivity(intent);
            System.out.println("MUCH given " + letters);
        } catch (RuntimeException e) {
            System.out.println("MUCH refused " + letters + " " + e.getCause());
        }
    }

    /** Windows may ask the person which program to use, and the app does not wait for that. */
    static void link(Activity a) {
        long began = android.os.SystemClock.uptimeMillis();
        String result = "opened";
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(a.getIntent().getStringExtra("link"))));
        } catch (android.content.ActivityNotFoundException e) {
            result = "nobody opens it";
        }
        System.out.println("LINK " + (android.os.SystemClock.uptimeMillis() - began) + " ms " + result);
    }

    static void got(Activity a) {
        Intent intent = a.getIntent();
        int letters = intent.getIntExtra("letters", -1);
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        StringBuilder said = new StringBuilder("MUCH got " + letters + " whole " + words(Math.max(0, letters)).equals(text));
        said.append(" who ").append((Object) intent.getParcelableExtra("who")).append(" list ").append(intent.getStringArrayListExtra("list"));
        Uri file = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        if (file != null) {
            try (InputStream in = a.getContentResolver().openInputStream(file)) {
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                byte[] some = new byte[4096];
                for (int n; (n = in.read(some)) > 0;) all.write(some, 0, n);
                said.append(" file ").append(all.toString("UTF-8"));
            } catch (Exception e) {
                said.append(" no file: ").append(e);
            }
        }
        // (Nothing of the engine's own comes to the app.)
        ArrayList<String> keys = new ArrayList<>(intent.getExtras().keySet());
        java.util.Collections.sort(keys);
        System.out.println(said + " keys " + keys);
    }
}
