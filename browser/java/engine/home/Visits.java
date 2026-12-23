// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Lists of pages: those that were visited, the bookmarks, and the tabs of the last time. */
final class Visits {
    static final class Page {
        final String url;
        String title;
        long time;

        Page(String url, String title, long time) {
            this.url = url;
            this.title = title == null || title.isEmpty() ? host(url) : title;
            this.time = time;
        }
    }

    private static final int MOST = 1000;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    final List<Page> pages = new ArrayList<>();  // the newest first
    private final File mFile;
    private boolean mChanged;

    Visits(Context c, String name) {
        mFile = new File(c.getFilesDir(), name + ".json");
        try {
            JSONArray all = new JSONArray(new String(Files.readAllBytes(mFile.toPath()), StandardCharsets.UTF_8));
            for (int i = 0; i < all.length(); i++) {
                JSONObject one = all.getJSONObject(i);
                pages.add(new Page(one.getString("url"), one.optString("title"), one.optLong("time")));
            }
        } catch (IOException | JSONException e) {
            // None yet.
        }
    }

    static String host(String url) {
        String host = url == null ? null : Uri.parse(url).getHost();
        if (host == null) return String.valueOf(url);
        return host.startsWith("www.") ? host.substring(4) : host;
    }

    Page find(String url) {
        for (Page page : pages) if (page.url.equals(url)) return page;
        return null;
    }

    void add(String url, String title) {
        Page before = find(url);
        if (before != null) pages.remove(before);
        pages.add(0, new Page(url, title != null || before == null ? title : before.title, System.currentTimeMillis()));
        while (pages.size() > MOST) pages.remove(pages.size() - 1);
        mChanged = true;
    }

    void name(String url, String title) {
        Page page = find(url);
        if (page == null || title == null || title.isEmpty() || title.equals(page.title)) return;
        page.title = title;
        mChanged = true;
    }

    void remove(String url) {
        mChanged |= pages.removeIf(page -> page.url.equals(url));
    }

    void set(List<Page> all) {
        pages.clear();
        pages.addAll(all);
        mChanged = true;
    }

    /** Pages for what the person types. */
    List<Page> like(String words, int most) {
        String want = words.toLowerCase(Locale.ROOT).trim();
        List<Page> result = new ArrayList<>();
        if (want.isEmpty()) return result;
        for (boolean start : new boolean[] {true, false}) {
            for (Page page : pages) {
                if (result.size() >= most) return result;
                boolean first = host(page.url).startsWith(want);
                if (start ? first : !first && (page.url.contains(want) || page.title.toLowerCase(Locale.ROOT).contains(want))) {
                    result.add(page);
                }
            }
        }
        return result;
    }

    void save() {
        if (!mChanged) return;
        mChanged = false;
        JSONArray all = new JSONArray();
        try {
            for (Page page : pages) all.put(new JSONObject().put("url", page.url).put("title", page.title).put("time", page.time));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        byte[] text = all.toString().getBytes(StandardCharsets.UTF_8);
        WORK.execute(() -> {
            // First beside it: a file that is cut in the middle would lose everything.
            File part = new File(mFile.getPath() + ".part");
            try {
                Files.write(part.toPath(), text);
                Files.move(part.toPath(), mFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                android.util.Log.w("browser", "not saved", e);
            }
        });
    }
}
