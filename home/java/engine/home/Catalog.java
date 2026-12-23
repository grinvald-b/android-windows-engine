// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** The apps of the store.  store/make_catalog.py makes the list every day. */
final class Catalog {
    static final String SOURCE = "https://raw.githubusercontent.com/grinvald-b/android-windows-engine/catalog/";
    private static final long DAY = 24 * 3600 * 1000;
    private static Catalog sNow;

    /** One app.  Its line is taken apart only when somebody looks at it. */
    static final class Entry {
        private final Catalog catalog;
        private final String line;
        private String[] parts;
        final String name;

        Entry(Catalog catalog, String line) {
            this.catalog = catalog;
            this.line = line;
            name = line.substring(0, line.indexOf('\t'));
        }

        String get(String field) {
            if (parts == null) parts = line.split("\t", -1);
            Integer at = catalog.fields.get(field);
            return at == null || at >= parts.length ? "" : parts[at];
        }

        private String local(String field) {
            String he = hebrew() ? get(field + "_he") : "";
            return he.isEmpty() ? get(field + "_en") : he;
        }

        String title() {
            return local("name");
        }

        String summary() {
            return local("summary");
        }

        long number(String field) {
            try {
                return Long.parseLong(get(field));
            } catch (NumberFormatException e) {
                return 0;
            }
        }

        String url(String field) {
            String path = get(field);
            return path.isEmpty() ? null : whole(path);
        }

        /** Where the APK is now.  Some sites tell it only on a page.  Not on the main thread. */
        String apk() throws IOException {
            String url = url("apk"), find = get("find");
            if (find.isEmpty()) return url;
            java.util.regex.Matcher found = java.util.regex.Pattern.compile(find).matcher(
                    new String(fetch(url, 8 << 20), StandardCharsets.UTF_8));
            if (!found.find()) throw new IOException("no APK on " + url);
            return found.group(1).replace("&amp;", "&");
        }

        /** The site that it comes from, or null for F-Droid. */
        String site() {
            String host = android.net.Uri.parse(url("apk")).getHost();
            return catalog.repo.contains("//" + host + "/") ? null : host;
        }

        /** Apps that do not come from F-Droid have whole addresses. */
        private String whole(String path) {
            return path.startsWith("https://") ? path : catalog.repo + path;
        }

        /** The addresses of a field that has several. */
        List<String> urls(String field) {
            List<String> result = new ArrayList<>();
            for (String path : get(field).split(",")) if (!path.isEmpty()) result.add(whole(path));
            return result;
        }

        boolean in(Group group) {
            for (String one : get("categories").split(",")) for (String word : group.words) {
                if (one.contains(word)) return true;
            }
            return false;
        }
    }

    /** What the store shows as kinds, and the kinds of F-Droid in each. */
    enum Group {
        GAMES(R.string.games, 0xFFE8505B, "Game", "Dice", "Emulator", "Visual Novel"),
        CHAT(R.string.chat, 0xFF1F9D76, "Messaging", "Email", "Chat", "Social", "Forum", "Phone & SMS", "Contact"),
        MEDIA(R.string.media, 0xFFEE7B30, "Multimedia", "Player", "Podcast", "Radio", "Music", "Recorder", "Gallery",
                "Camera", "Lyrics", "Volume"),
        OFFICE(R.string.office, 0xFF3D7BE8, "Writing", "Note", "Task", "Calendar", "Schedule", "Text Editor",
                "Shopping", "Inventory", "Calculator", "Draw", "Graphics"),
        MAPS(R.string.maps, 0xFF2A9BB5, "Navigation", "Transport", "Weather", "Location"),
        READING(R.string.reading, 0xFF8A5CE0, "Reading", "Ebook", "News", "Audiobook", "Religion", "Bookmark"),
        STUDY(R.string.study, 0xFFB9791B, "Education", "Dictionary", "Translation"),
        HEALTH(R.string.health, 0xFFD64C8B, "Health", "Workout", "Diet", "Meditation", "Medication", "Habit"),
        MONEY(R.string.money, 0xFF4E8F3A, "Finance", "Wallet", "Market"),
        SECURITY(R.string.security, 0xFF55607A, "Security", "Password", "VPN", "Encryption", "Firewall"),
        TOOLS(R.string.tools, 0xFF6B6FD0, "System", "File", "Connectivity", "Internet", "Browser", "Download",
                "Clock", "Timer", "Unit Conv", "Battery", "Flashlight", "Development");

        final int title, color;
        final String[] words;

        Group(int title, int color, String... words) {
            this.title = title;
            this.color = color;
            this.words = words;
        }
    }

    String repo;
    final Map<String, Integer> fields = new HashMap<>();
    final List<Entry> all = new ArrayList<>();
    private final Map<String, Entry> mByName = new HashMap<>();

    static boolean hebrew() {
        String language = Locale.getDefault().getLanguage();
        return language.equals("iw") || language.equals("he");
    }

    private Catalog(File file) throws IOException {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new GZIPInputStream(
                new FileInputStream(file), 65536), StandardCharsets.UTF_8), 65536)) {
            String[] head = String.valueOf(in.readLine()).split("\t");
            if (head.length < 5 || !head[0].startsWith("#https://")) throw new IOException("not a list of apps");
            repo = head[0].substring(1);
            for (int i = 2; i < head.length; i++) fields.put(head[i], i - 2);
            for (String line; (line = in.readLine()) != null;) {
                if (line.indexOf('\t') <= 0) continue;
                Entry entry = new Entry(this, line);
                all.add(entry);
                mByName.put(entry.name, entry);
            }
        }
        if (all.isEmpty()) throw new IOException("the list of apps is empty");
    }

    /** The list, from the disk if it is new enough.  Not on the main thread. */
    static synchronized Catalog get(Context c) throws IOException {
        // With the translator, also apps that have code only for ARM64.
        boolean arm = new File("/system/lib64/libberberis_arm64.so").exists();
        String name = arm ? "catalog_arm64.txt.gz" : "catalog.txt.gz";
        File file = new File(c.getFilesDir(), name);
        boolean old = System.currentTimeMillis() - file.lastModified() > DAY;
        if (sNow != null && !old) return sNow;
        if (old) {
            try {
                File part = new File(c.getFilesDir(), "catalog.part");
                fetch(SOURCE + name, part, 64 << 20, null);
                Catalog fresh = new Catalog(part);  // (only a good one takes the place of the old one)
                if (!part.renameTo(file)) throw new IOException("cannot keep the list of apps");
                return sNow = fresh;
            } catch (IOException e) {
                android.util.Log.w("store", "the list of apps", e);
                if (!file.exists()) throw e;
            }
        }
        if (sNow == null) sNow = new Catalog(file);
        return sNow;
    }

    Entry find(String name) {
        return mByName.get(name);
    }

    List<Entry> popular() {
        List<Entry> result = new ArrayList<>();
        for (Entry e : all) if (e.number("popular") > 0) result.add(e);
        result.sort((a, b) -> Long.compare(a.number("popular"), b.number("popular")));
        return result;
    }

    /** Those that come from the sites of their makers. */
    List<Entry> official() {
        List<Entry> result = new ArrayList<>();
        for (Entry e : all) if (!e.get("signer").isEmpty()) result.add(e);
        return result;
    }

    /** Those of a group, the newest first. */
    List<Entry> group(Group group) {
        List<Entry> result = new ArrayList<>();
        for (Entry e : all) if (group == null || e.in(group)) result.add(e);
        result.sort((a, b) -> {
            boolean first = a.number("popular") > 0, second = b.number("popular") > 0;
            return first != second ? first ? -1 : 1 : Long.compare(b.number("updated"), a.number("updated"));
        });
        return result;
    }

    /** Names that begin with the words come first, then names and then texts that have them. */
    List<Entry> search(String words) {
        String[] parts = words.toLowerCase(Locale.ROOT).trim().split("\\s+");
        List<List<Entry>> found = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (Entry e : all) {
            String line = e.line.toLowerCase(Locale.ROOT);
            boolean all = true;
            for (String part : parts) all &= line.contains(part);
            if (!all) continue;
            String names = (e.get("name_en") + "\n" + e.get("name_he")).toLowerCase(Locale.ROOT);
            String texts = (e.get("summary_en") + e.get("summary_he") + e.name).toLowerCase(Locale.ROOT);
            if (names.startsWith(parts[0]) || names.contains("\n" + parts[0])) {
                found.get(0).add(e);
            } else if (names.contains(parts[0])) {
                found.get(1).add(e);
            } else if (texts.contains(parts[0])) {
                found.get(2).add(e);
            }
        }
        List<Entry> result = new ArrayList<>();
        for (List<Entry> list : found) {
            list.sort((a, b) -> a.title().length() - b.title().length());
            result.addAll(list);
        }
        return result;
    }

    static PackageInfo installed(Context c, String name) {
        try {
            return c.getPackageManager().getPackageInfo(name, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    static boolean newer(Context c, Entry e) {
        PackageInfo now = installed(c, e.name);
        return now != null && e.number("version_code") > now.getLongVersionCode();
    }

    List<Entry> updates(Context c) {
        List<Entry> result = new ArrayList<>();
        for (PackageInfo info : c.getPackageManager().getInstalledPackages(0)) {
            Entry e = find(info.packageName);
            if (e != null && e.number("version_code") > info.getLongVersionCode()) result.add(e);
        }
        return result;
    }

    // ---------------------------------------------------------------- downloads
    interface Progress {
        /** Returns false to stop. */
        boolean at(long done, long all);
    }

    static byte[] fetch(String url, int most) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        fetch(url, out, most, null);
        return out.toByteArray();
    }

    static void fetch(String url, File to, long most, Progress progress) throws IOException {
        try (OutputStream out = new FileOutputStream(to)) {
            fetch(url, out, most, progress);
        } catch (IOException | RuntimeException e) {
            to.delete();
            throw e;
        }
    }

    private static void fetch(String url, OutputStream out, long most, Progress progress) throws IOException {
        if (!url.startsWith("https://")) throw new IOException("not a safe address: " + url);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)");  // (else some sites give a page without the file)
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        try {
            if (c.getResponseCode() != 200) throw new IOException(c.getResponseCode() + " " + url);
            long all = c.getContentLengthLong(), done = 0;
            byte[] part = new byte[65536];
            try (InputStream in = c.getInputStream()) {
                for (int n; (n = in.read(part)) >= 0;) {
                    done += n;
                    if (done > most) throw new IOException("the file is larger than it should be");
                    out.write(part, 0, n);
                    if (progress != null && !progress.at(done, all)) throw new java.io.InterruptedIOException();
                }
            }
            if (all >= 0 && done != all) throw new IOException("the download stopped in the middle");
        } finally {
            c.disconnect();
        }
    }
}
