// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** A site beside the apps on the home screen, with its own name and picture. */
final class Site {
    static final String OPEN = "engine.site";
    private static final int MOST = 2 << 20, LONGEST = 30;
    private static final String ASK = "(()=>{const of=(...all)=>{for(const one of all){const e=document.querySelector(one);"
            + "const said=e&&(e.content||e.href);if(said)return String(said)}return ''};"
            + "return [of('meta[name=\"application-name\"]','meta[name=\"apple-mobile-web-app-title\"]','meta[property=\"og:site_name\"]'),"
            + "of('link[rel~=\"apple-touch-icon\"]','link[rel=\"apple-touch-icon-precomposed\"]','link[rel~=\"icon\"][sizes=\"192x192\"]')]})()";

    static void add(Activity a, WebView web, String url, String title, Bitmap small, int color) {
        web.evaluateJavascript(ASK, answer -> {
            String name = "", picture = "";
            try {
                JSONArray said = new JSONArray(answer);
                name = said.getString(0).trim();
                picture = said.getString(1);
            } catch (JSONException e) {
                // a page without a document, such as a picture
            }
            if (name.isEmpty()) name = title.split(" [|\u2013\u2014-] ")[0].trim();
            if (name.isEmpty()) name = Visits.host(url);
            if (name.length() > LONGEST) name = name.substring(0, name.offsetByCodePoints(0, name.codePointCount(0, LONGEST) - 1)) + "\u2026";
            String called = name, from = picture;
            new Thread(() -> {
                Bitmap large = null;
                try {
                    if (from.startsWith("http://") || from.startsWith("https://")) large = fetch(from);
                } catch (IOException e) {
                    System.err.println("browser: no picture from " + Visits.host(from) + ": " + e);  // (then the small one)
                }
                Bitmap icon = icon(a, large != null ? large : small, called, color);
                a.runOnUiThread(() -> {
                    if (a.isFinishing() || a.isDestroyed()) return;
                    a.getSystemService(ShortcutManager.class).requestPinShortcut(new ShortcutInfo.Builder(a, url).setShortLabel(called)
                            .setIcon(Icon.createWithAdaptiveBitmap(icon))
                            .setIntent(new Intent(Intent.ACTION_VIEW, Uri.parse(url), a, BrowserActivity.class).putExtra(OPEN, true)).build(), null);
                });
            }, "site").start();
        });
    }

    private static Bitmap fetch(String from) throws IOException {
        HttpURLConnection to = (HttpURLConnection) new URL(from).openConnection();
        to.setConnectTimeout(8000);
        to.setReadTimeout(8000);
        try (InputStream in = to.getInputStream()) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] part = new byte[1 << 14];
            for (int n = in.read(part); n >= 0; n = in.read(part)) {
                all.write(part, 0, n);
                if (all.size() > MOST) throw new IOException("too large");
            }
            BitmapFactory.Options how = new BitmapFactory.Options();
            how.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(all.toByteArray(), 0, all.size(), how);
            how.inJustDecodeBounds = false;
            how.inSampleSize = Math.max(1, Math.max(how.outWidth, how.outHeight) / 512);
            return BitmapFactory.decodeByteArray(all.toByteArray(), 0, all.size(), how);
        } finally {
            to.disconnect();
        }
    }

    /** The home screen cuts its own shape out of it: a third of the width around the middle may go. */
    private static Bitmap icon(Activity a, Bitmap of, String name, int color) {
        int size = Ui.dp(a, 108);
        Bitmap result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(result);
        if (of == null || of.getWidth() < 24 || of.getHeight() < 24) {  // (a smaller one would be only a stain)
            canvas.drawColor(color);
            BrowserActivity.Letter letter = new BrowserActivity.Letter(name.substring(0, name.offsetByCodePoints(0, 1)));
            letter.setBounds(size / 6, size / 6, size - size / 6, size - size / 6);
            letter.draw(canvas);
            return result;
        }
        // One that is full to its corners goes on in its own colour; another stands on white.
        int corner = of.getPixel(1, 1);
        boolean full = Color.alpha(corner) == 255;
        canvas.drawColor(full ? corner : Color.WHITE);
        float width = size * (full ? 2 / 3f : of.getWidth() < 64 ? 0.32f : 0.44f), height = width * of.getHeight() / of.getWidth();
        if (height > width) {
            width *= width / height;
            height = width * of.getHeight() / of.getWidth();
        }
        Rect to = new Rect(Math.round((size - width) / 2), Math.round((size - height) / 2), Math.round((size + width) / 2), Math.round((size + height) / 2));
        canvas.drawBitmap(of, null, to, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
        return result;
    }

    private Site() {}
}
