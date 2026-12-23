// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.webkit.CookieManager;
import android.webkit.WebView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Saves files of pages in the folder for downloads. */
final class Fetch {
    interface Done {
        void run(String file, String error);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newFixedThreadPool(3);

    private static final Pattern CODED = Pattern.compile("(?i)filename\\*\\s*=\\s*([\\w-]+)'[^']*'([^;\\s]+)"),
            PLAIN = Pattern.compile("(?i)filename\\s*=\\s*(?:\"((?:[^\"\\\\]|\\\\.)*)\"|([^;\\s]+))");

    /** The name that a site gives a download, or else the one in its address. */
    static String name(String url, String disposition, String type) {
        if (disposition != null) {
            Matcher coded = CODED.matcher(disposition);
            if (coded.find()) {
                try {
                    return name(java.net.URLDecoder.decode(coded.group(2).replace("+", "%2B"), coded.group(1)));
                } catch (java.io.UnsupportedEncodingException | IllegalArgumentException e) {
                    // Then the plain one.
                }
            }
            Matcher plain = PLAIN.matcher(disposition);
            if (plain.find()) {
                String name = plain.group(1) != null ? plain.group(1).replaceAll("\\\\(.)", "$1") : plain.group(2);
                if (name.matches("(?s).*%[0-9a-fA-F]{2}.*")) name = android.net.Uri.decode(name);
                if (!name.trim().isEmpty()) return name(name);
            }
        }
        String last = url.startsWith("http") ? android.net.Uri.parse(url).getLastPathSegment() : null;
        // (The address of a page, as in download.php, says nothing about the file.)
        if (last != null && last.matches("(?s).*\\.[A-Za-z0-9]{1,8}") && !last.matches("(?is).*\\.(php|aspx?|jsp|cgi|html?)")) {
            return name(last);
        }
        return name(android.webkit.URLUtil.guessFileName(url, null, type));
    }

    static String name(String wanted) {
        String good = wanted.replaceAll("[\\x00-\\x1f/\\\\:*?\"<>|]", "_").trim();
        return good.isEmpty() || good.startsWith(".") ? "file" + good : good;
    }

    static void start(WebView web, String url, String agent, String name, Done done) {
        if (url.startsWith("blob:")) {
            blob(web, url, name, done);
            return;
        }
        String cookies = url.startsWith("http") ? CookieManager.getInstance().getCookie(url) : null;
        String from = web.getUrl();
        work(name, done, out -> {
            if (url.startsWith("data:")) {
                out.write(data(url));
                return;
            }
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", agent);
            if (cookies != null) c.setRequestProperty("Cookie", cookies);
            if (from != null && from.startsWith("http")) c.setRequestProperty("Referer", from);
            try {
                if (c.getResponseCode() / 100 != 2) throw new IOException("HTTP " + c.getResponseCode());
                long size = c.getContentEncoding() == null ? c.getContentLengthLong() : -1, got = 0;
                try (InputStream in = c.getInputStream()) {
                    byte[] part = new byte[1 << 16];
                    for (int n; (n = in.read(part)) > 0; got += n) out.write(part, 0, n);
                }
                if (size >= 0 && got != size) throw new IOException(got + " / " + size);
            } finally {
                c.disconnect();
            }
        });
    }

    private static byte[] data(String url) throws IOException {
        int comma = url.indexOf(',');
        if (comma < 0) throw new IOException("data");
        String text = url.substring(comma + 1);
        try {
            // (Not URLDecoder: a plus is a plus here.)
            String plain = android.net.Uri.decode(text);
            return url.substring(0, comma).endsWith(";base64") ? Base64.decode(plain, Base64.DEFAULT)
                    : plain.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new IOException(e);
        }
    }

    /** A file that only the page has: the page reads it, and we ask until it is ready. */
    private static void blob(WebView web, String url, String name, Done done) {
        String key = "__engine" + System.nanoTime();
        web.evaluateJavascript("(()=>{fetch(" + org.json.JSONObject.quote(url) + ").then(r=>r.blob()).then(b=>{const f=new FileReader();"
                + "f.onload=()=>{window." + key + "=f.result};f.readAsDataURL(b)}).catch(e=>{window." + key + "='error'})})()", null);
        poll(web, key, name, done, 0);
    }

    private static void poll(WebView web, String key, String name, Done done, int times) {
        MAIN.postDelayed(() -> web.evaluateJavascript("window." + key + "||''", answer -> {
            String text = answer == null || answer.length() < 3 ? "" : answer.substring(1, answer.length() - 1);
            if (text.isEmpty() && times < 300) {
                poll(web, key, name, done, times + 1);
                return;
            }
            web.evaluateJavascript("delete window." + key, null);
            // (In JSON a slash may have a backslash before it.)
            if (!text.startsWith("data:")) done.run(null, "blob");
            else work(name, done, out -> out.write(data(text.replace("\\/", "/").replace("\\u003D", "=").replace("\\u003d", "="))));
        }), 200);
    }

    private interface Writer {
        void write(OutputStream out) throws IOException;
    }

    private static void work(String name, Done done, Writer writer) {
        WORK.execute(() -> {
            File folder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            File part = null, file = null;
            String error = null;
            try {
                folder.mkdirs();
                part = File.createTempFile("download", ".part", folder);
                try (OutputStream out = Files.newOutputStream(part.toPath())) {
                    writer.write(out);
                }
                int dot = name.lastIndexOf('.') > 0 ? name.lastIndexOf('.') : name.length();
                synchronized (Fetch.class) {
                    file = new File(folder, name);
                    for (int i = 1; file.exists(); i++) file = new File(folder, name.substring(0, dot) + " (" + i + ")" + name.substring(dot));
                    if (!part.renameTo(file)) throw new IOException(file.getName());
                }
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("browser", "download of " + name, e);
                error = String.valueOf(e.getMessage());
                if (part != null) part.delete();
            }
            String saved = file == null ? null : file.getName(), what = error;
            MAIN.post(() -> done.run(saved, what));
        });
    }

    private Fetch() {}
}
