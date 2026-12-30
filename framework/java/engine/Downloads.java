// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Application;
import android.app.DownloadManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteQueryBuilder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.security.NetworkSecurityPolicy;
import android.webkit.URLUtil;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * DownloadManager, the provider "downloads": an app says what it wants, and gets a broadcast when it is there.
 *
 * On a phone one app of Android loads for all of them.  Here each app does it for itself, in its own box and with its own
 * connections, and sees only its own, as DownloadManager shows them there too.  The table is a file next to what the app
 * keeps: what was not done when the computer was switched off goes on when the app is opened again.  The columns and the
 * numbers are those of android.provider.Downloads.Impl.
 */
final class Downloads extends ContentProvider {
    static final String AUTHORITY = "downloads", CHANNEL = "engine.downloads";
    private static final Uri MINE = Uri.parse("content://downloads/my_downloads"), ALL = Uri.parse("content://downloads/all_downloads");
    private static final int PENDING = 190, RUNNING = 192, PAUSED = 193, AGAIN = 194, SUCCESS = 200, BAD = 400, LOST = 489,
            FILE_ERROR = 492, REDIRECT = 493, UNHANDLED = 494, DATA_ERROR = 495, REDIRECTS = 497, NO_SPACE = 198;
    private static final int TO_FILE = 4, NOT_LOADED = 6;  // the destinations that are not only for the app
    private static final int MOST_REDIRECTS = 5, PATIENCE = 20_000;
    private static final int[] WAITS = {3, 10, 30, 60, 120};  // seconds until it is tried again
    private static final String COLUMNS = "_id INTEGER PRIMARY KEY AUTOINCREMENT,uri TEXT,method INTEGER,entity TEXT,no_integrity BOOLEAN,hint TEXT,"
            + "otaupdate BOOLEAN,_data TEXT,mimetype TEXT,destination INTEGER,no_system BOOLEAN,visibility INTEGER,control INTEGER,"
            + "status INTEGER,numfailed INTEGER DEFAULT 0,lastmod BIGINT,notificationpackage TEXT,notificationclass TEXT,"
            + "notificationextras TEXT,cookiedata TEXT,useragent TEXT,referer TEXT,total_bytes INTEGER DEFAULT -1,"
            + "current_bytes INTEGER DEFAULT 0,etag TEXT,uid INTEGER,otheruid INTEGER,title TEXT,description TEXT,scanned BOOLEAN,"
            + "is_public_api INTEGER,allow_roaming INTEGER,allowed_network_types INTEGER,is_visible_in_downloads_ui INTEGER DEFAULT 1,"
            + "bypass_recommended_size_limit INTEGER,mediaprovider_uri TEXT,deleted BOOLEAN NOT NULL DEFAULT 0,errorMsg TEXT,"
            + "lastUpdateSrc INTEGER,allow_write BOOLEAN NOT NULL DEFAULT 0,flags INTEGER NOT NULL DEFAULT 0,mediastore_uri TEXT,"
            + "allow_metered INTEGER,headers TEXT";
    /** What an app may say when it asks, and later. */
    private static final Set<String> sAsks = Set.of("uri", "entity", "hint", "mimetype", "destination", "visibility", "control",
            "notificationpackage", "notificationclass", "notificationextras", "cookiedata", "useragent", "referer", "otheruid", "title",
            "description", "scanned", "is_public_api", "allow_roaming", "allowed_network_types", "is_visible_in_downloads_ui",
            "allow_write", "flags", "allow_metered", "no_integrity"),
            sChanges = Set.of("title", "description", "visibility", "control", "is_visible_in_downloads_ui", "mediaprovider_uri", "allow_write", "status");

    private static Downloads sThis;

    private static File place(String app) {
        return new File("/data/user_de/0/" + app + "/engine_downloads");
    }

    /** Made at the first use, since it needs the app.  Only in its first process. */
    static synchronized Downloads get(Application app) {
        if (sThis != null) return sThis;
        ProviderInfo info = new ProviderInfo();
        info.authority = AUTHORITY;
        info.packageName = "android";
        info.name = Downloads.class.getName();
        info.applicationInfo = app.getApplicationInfo();
        info.exported = info.grantUriPermissions = true;
        Downloads made = new Downloads();
        made.attachInfo(app, info);
        return sThis = made;
    }

    /** The app is open: what was not done goes on. */
    static void begin(Application app) {
        if (place(app.getPackageName()).exists()) get(app);
    }

    /** Is there something to load, now or in a moment?  The app does not end before that. */
    static boolean works() {
        Downloads all = sThis;
        if (all == null) return false;
        synchronized (all.mTasks) {
            return !all.mTasks.isEmpty();
        }
    }

    private final Map<Long, Task> mTasks = new HashMap<>();
    private final ScheduledThreadPoolExecutor mWorkers = new ScheduledThreadPoolExecutor(4, work -> {
        Thread thread = new Thread(work, "download");
        thread.setDaemon(true);
        return thread;
    });
    private SQLiteDatabase mData;

    @Override public boolean onCreate() {
        mData = SQLiteDatabase.openOrCreateDatabase(place(getContext().getPackageName()), null);
        mData.execSQL("CREATE TABLE IF NOT EXISTS downloads (" + COLUMNS + ")");
        // With the names under which DownloadManager asks as well.  (It makes the last two itself.)
        mData.execSQL("CREATE TEMP VIEW shown AS SELECT *, _data AS local_filename, mimetype AS media_type, total_bytes AS total_size, "
                + "lastmod AS last_modified_timestamp, current_bytes AS bytes_so_far, title AS _display_name, total_bytes AS _size, "
                + "'placeholder' AS local_uri, 'placeholder' AS reason FROM downloads");
        List<Long> open = new ArrayList<>();
        try (Cursor c = mData.rawQuery("SELECT _id FROM downloads WHERE status<200 AND status NOT IN (193,198) AND IFNULL(control,0)=0", null)) {
            while (c.moveToNext()) open.add(c.getLong(0));
        }
        for (long id : open) start(id, 0);
        return true;
    }

    // ---------------------------------------------------------------- what the app asks
    private static long number(Uri uri) {
        try {
            return uri.getPathSegments().size() < 2 ? -1 : ContentUris.parseId(uri);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Unknown URI: " + uri);
        }
    }

    private static String which(Uri uri, String where) {
        long id = number(uri);
        return id < 0 ? where : where == null || where.isEmpty() ? "_id=" + id : "_id=" + id + " AND (" + where + ")";
    }

    @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) {
        SQLiteQueryBuilder ask = new SQLiteQueryBuilder();
        ask.setTables("shown");
        Cursor found = ask.query(mData, columns, which(uri, where), args, null, null, order);
        found.setNotificationUri(getContext().getContentResolver(), uri);
        return found;
    }

    @Override public String getType(Uri uri) {
        long id = number(uri);
        return id < 0 ? "vnd.android.cursor.dir/download" : word(id, "mimetype");
    }

    private String word(long id, String column) {
        try (Cursor c = mData.rawQuery("SELECT " + column + " FROM downloads WHERE _id=" + id, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    /** Where the person or the app may have files: the folder that all share, and the app's own. */
    private File allowed(String hint) {
        Uri uri = hint == null ? null : Uri.parse(hint);
        String path = uri == null ? null : uri.getScheme() == null ? hint : "file".equals(uri.getScheme()) ? uri.getPath() : null;
        if (path == null) throw new IllegalArgumentException("Not a file URI: " + hint);
        File file;
        try {
            file = new File(path.startsWith("/sdcard/") ? "/storage/emulated/0/" + path.substring(8) : path).getCanonicalFile();
        } catch (IOException e) {
            throw new IllegalArgumentException(path);
        }
        String app = getContext().getPackageName(), is = file.getPath();
        boolean own = is.startsWith("/data/data/" + app + "/") || is.startsWith("/data/user/0/" + app + "/") || is.startsWith("/storage/emulated/0/Android/data/" + app + "/")
                || is.startsWith("/storage/emulated/0/Android/media/" + app + "/") || is.startsWith("/storage/emulated/0/Android/obb/" + app + "/");
        if (!own && (!is.startsWith("/storage/emulated/0/") || is.startsWith("/storage/emulated/0/Android/"))) throw new SecurityException("Unsupported path " + path);
        return file;
    }

    private static boolean shared(File file) {
        return file.getPath().startsWith("/storage/emulated/0/") && !file.getPath().startsWith("/storage/emulated/0/Android/");
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        if (getContext().checkSelfPermission("android.permission.INTERNET") != 0) throw new SecurityException("a download needs the permission INTERNET");
        ContentValues row = new ContentValues();
        for (String key : (Set<String>) values.keySet()) if (sAsks.contains(key)) copy(values, key, row);
        StringBuilder headers = new StringBuilder();
        for (int i = 0; values.containsKey("http_header_" + i); i++) headers.append(values.getAsString("http_header_" + i).replaceAll("[\r\n]", " ")).append('\n');
        row.put("headers", headers.toString());
        row.put("uid", android.os.Process.myUid());
        row.put("lastmod", System.currentTimeMillis());
        Integer to = values.getAsInteger("destination");
        boolean there = to != null && to == NOT_LOADED;
        if (there) {  // the app has the file, and the list of downloads shall have it too
            File file = allowed(values.getAsString("_data"));
            row.put("_data", file.getPath());
            row.put("status", SUCCESS);
            row.put("total_bytes", file.length());
            row.put("current_bytes", file.length());
        } else {
            if (to != null && to == TO_FILE) allowed(values.getAsString("hint"));
            row.put("status", PENDING);
        }
        long id = mData.insertOrThrow("downloads", null, row);
        if (there) keep(id);
        else start(id, 0);
        changed(id);
        return ContentUris.withAppendedId(uri, id);
    }

    private static void copy(ContentValues from, String key, ContentValues to) {
        Object value = from.get(key);
        if (value == null) to.putNull(key);
        else if (value instanceof Boolean yes) to.put(key, yes ? 1 : 0);
        else if (value instanceof Number number) to.put(key, number.longValue());
        else to.put(key, value.toString());
    }

    private List<Long> found(Uri uri, String where, String[] args) {
        List<Long> all = new ArrayList<>();
        try (Cursor c = query(uri, new String[] {"_id"}, where, args, null)) {
            while (c.moveToNext()) all.add(c.getLong(0));
        }
        return all;
    }

    @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
        ContentValues row = new ContentValues();
        for (String key : (Set<String>) values.keySet()) if (sChanges.contains(key)) copy(values, key, row);
        List<Long> all = found(uri, where, args);
        if (row.size() == 0) return 0;
        for (long id : all) {
            Integer control = row.getAsInteger("control"), status = row.getAsInteger("status");
            boolean again = status != null && status == PENDING;  // restartDownload()
            if (again) {
                stop(id);
                File old = file(id);
                if (old != null) old.delete();
                row.putNull("_data");
                row.putNull("etag");
                row.put("current_bytes", 0);
                row.put("total_bytes", -1);
                row.put("numfailed", 0);
            } else if (control != null && control == 1) {
                stop(id);
                if (state(id) < SUCCESS) row.put("status", PAUSED);
            }
            mData.update("downloads", row, "_id=" + id, null);
            if (again || control != null && control == 0 && state(id) < SUCCESS) start(id, 0);
            changed(id);
        }
        return all.size();
    }

    /** With its file, as DownloadManager.remove() says. */
    @Override public int delete(Uri uri, String where, String[] args) {
        List<Long> all = found(uri, where, args);
        for (long id : all) {
            stop(id);
            File file = file(id);
            if (file != null) file.delete();
            mData.delete("downloads", "_id=" + id, null);
            Notices.remove(CHANNEL, (int) id);
            changed(id);
        }
        return all.size();
    }

    private File file(long id) {
        String path = word(id, "_data");
        return path == null ? null : new File(path);
    }

    private int state(long id) {
        String state = word(id, "status");
        return state == null ? 0 : Integer.parseInt(state);
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) {
        long id = number(uri);
        File file = id < 0 ? null : file(id);
        if (file == null) throw Documents.missing("No file for " + uri);
        if (!mode.equals("r") && !"1".equals(word(id, "allow_write"))) throw new SecurityException("The download may only be read: " + uri);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
    }

    @Override public Bundle call(String method, String word, Bundle in) {
        if (method.equals("create_external_public_dir")) {
            File folder = Environment.getExternalStoragePublicDirectory(in.getString("dir_type"));
            if (!shared(folder)) throw new SecurityException("Unsupported directory " + folder);
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IllegalStateException("Unable to create directory: " + folder);
            return null;
        }
        return super.call(method, word, in);
    }

    private void changed(long id) {
        for (Uri one : new Uri[] {MINE, ALL}) getContext().getContentResolver().notifyChange(ContentUris.withAppendedId(one, id), null);
    }

    // ---------------------------------------------------------------- the work
    private void start(long id, int after) {
        synchronized (mTasks) {
            if (mTasks.containsKey(id)) return;
            Task task = new Task(id);
            mTasks.put(id, task);
            mWorkers.schedule(task, after, TimeUnit.SECONDS);
        }
    }

    private void stop(long id) {
        Task task;
        synchronized (mTasks) {
            task = mTasks.remove(id);
        }
        if (task == null) return;
        synchronized (task) {  // (it writes nothing into the table after this)
            task.stopped = true;
        }
        HttpURLConnection line = task.line;
        if (line != null) mWorkers.execute(line::disconnect);  // (the app may ask on its main thread, which may not touch the net)
    }

    /** It ends here, with the number that says why. */
    private static final class End extends Exception {
        final int status;

        End(int status, String why) {
            super(why);
            this.status = status;
        }
    }

    private final class Task implements Runnable {
        private final long mId;
        volatile boolean stopped;
        volatile HttpURLConnection line;
        private File mFile;
        private long mHave, mTotal = -1, mTold;

        Task(long id) {
            mId = id;
        }

        private synchronized void write(ContentValues row) {
            if (stopped) return;
            row.put("lastmod", System.currentTimeMillis());
            mData.update("downloads", row, "_id=" + mId, null);
            changed(mId);
        }

        @Override public void run() {
            int status = SUCCESS;
            String why = null;
            ContentValues row = new ContentValues();
            row.put("status", RUNNING);
            write(row);
            show(mId, false);
            try {
                load();
            } catch (End e) {
                status = e.status;
                why = e.getMessage();
            } catch (IOException e) {
                status = AGAIN;
                why = e.toString();
            } catch (RuntimeException e) {
                status = 491;  // STATUS_UNKNOWN_ERROR
                why = e.toString();
            } finally {
                if (line != null) line.disconnect();
            }
            if (stopped) return;
            String failed = word(mId, "numfailed");
            int times = failed == null ? 0 : Integer.parseInt(failed);
            if (status == AGAIN && times >= WAITS.length) status = DATA_ERROR;
            row = new ContentValues();
            row.put("status", status);
            row.put("errorMsg", why);
            row.put("current_bytes", mHave);
            if (status == AGAIN) row.put("numfailed", times + 1);
            if (status >= BAD) {
                if (mFile != null) mFile.delete();
                row.putNull("_data");
            }
            Main.step("download " + mId + ": " + status + (why == null ? ", " + mHave + " bytes" : ", " + why));
            write(row);
            synchronized (mTasks) {
                if (mTasks.get(mId) != this) return;
                mTasks.remove(mId);
            }
            if (status == AGAIN) {
                start(mId, WAITS[times]);
                return;
            }
            if (status == SUCCESS) keep(mId);
            show(mId, true);
            if (status >= SUCCESS) {
                Main.post(() -> Broadcasts.sThis.tell(new Intent(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
                        .putExtra(DownloadManager.EXTRA_DOWNLOAD_ID, mId).setPackage(getContext().getPackageName())));
            }
            Activities.idle();
        }

        private HttpURLConnection connect(URL url, boolean first, String headers, String mark) throws IOException, End {
            if (url.getProtocol().equals("http") && !NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(url.getHost())) {
                throw new End(BAD, "Cleartext traffic not permitted for " + url.getHost());
            }
            if (!url.getProtocol().startsWith("http")) throw new End(BAD, "Can only download HTTP/HTTPS: " + url);
            HttpURLConnection to = (HttpURLConnection) url.openConnection();
            to.setInstanceFollowRedirects(false);
            to.setConnectTimeout(PATIENCE);
            to.setReadTimeout(PATIENCE);
            for (String header : headers == null ? new String[0] : headers.split("\n")) {
                int colon = header.indexOf(':');
                if (colon <= 0) continue;
                String name = header.substring(0, colon).trim();
                // (Who the person is, only the place hears that the app named.)
                if (!first && (name.equalsIgnoreCase("Authorization") || name.equalsIgnoreCase("Cookie"))) continue;
                to.addRequestProperty(name, header.substring(colon + 1).trim());
            }
            if (to.getRequestProperty("User-Agent") == null) {
                to.setRequestProperty("User-Agent", "AndroidDownloadManager/" + android.os.Build.VERSION.RELEASE + " (Linux; U; Android "
                        + android.os.Build.VERSION.RELEASE + "; " + android.os.Build.MODEL + " Build/" + android.os.Build.ID + ")");
            }
            to.setRequestProperty("Accept-Encoding", "identity");  // (what is counted is what is written)
            if (mHave > 0) {
                to.setRequestProperty("If-Match", mark);
                to.setRequestProperty("Range", "bytes=" + mHave + "-");
            }
            return to;
        }

        private void load() throws IOException, End {
            String address, headers, mark, type, hint, title;
            int to;
            try (Cursor c = mData.rawQuery("SELECT uri,headers,etag,mimetype,hint,title,destination,_data,control FROM downloads WHERE _id=" + mId, null)) {
                if (!c.moveToFirst()) {
                    stopped = true;
                    return;
                }
                address = c.getString(0);
                headers = c.getString(1);
                mark = c.getString(2);
                type = c.getString(3);
                hint = c.getString(4);
                title = c.getString(5);
                to = c.getInt(6);
                mFile = c.isNull(7) ? null : new File(c.getString(7));
            }
            mHave = mFile != null && mark != null ? mFile.length() : 0;
            URL first, url;
            try {
                first = url = new URL(address);
            } catch (MalformedURLException e) {
                throw new End(BAD, e.toString());
            }
            for (int hops = 0; hops <= MOST_REDIRECTS; ) {
                line = connect(url, url.getHost().equals(first.getHost()) && url.getProtocol().equals(first.getProtocol()), headers, mark);
                int code = line.getResponseCode();
                if (stopped) return;
                if (code == 412 || code == 416 || mHave > 0 && code == 200 || mHave == 0 && code == 206) {  // it is another file now, or this server knows no parts
                    if (mHave == 0) throw new End(LOST, "the server gives a part: " + code);
                    if (code != 200) {
                        mHave = 0;
                        line.disconnect();
                        continue;
                    }
                    mHave = 0;
                }
                if (code == 200 || code == 206) {
                    String length = line.getHeaderField("Content-Length");
                    long rest = -1;
                    try {
                        if (length != null && line.getHeaderField("Transfer-Encoding") == null) rest = Long.parseLong(length.trim());
                    } catch (NumberFormatException e) {
                        // as if it had said nothing
                    }
                    mTotal = rest < 0 ? -1 : mHave + rest;
                    ContentValues row = new ContentValues();
                    if (type == null && line.getContentType() != null) row.put("mimetype", type = line.getContentType().split(";")[0].trim().toLowerCase(java.util.Locale.ROOT));
                    if (mFile == null) mFile = wanted(to, hint, url, type);
                    if (title == null || title.isEmpty()) row.put("title", mFile.getName());
                    row.put("_data", mFile.getPath());
                    row.put("etag", line.getHeaderField("ETag"));
                    row.put("total_bytes", mTotal);
                    row.put("current_bytes", mHave);
                    write(row);
                    if (rest > mFile.getParentFile().getUsableSpace()) throw new End(NO_SPACE, "there is no space for " + rest + " bytes");
                    take();
                    return;
                }
                String next = line.getHeaderField("Location");
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    if (next == null) throw new End(REDIRECT, "nowhere to go from " + url);
                    line.disconnect();
                    try {
                        url = new URL(url, next);
                    } catch (MalformedURLException e) {
                        throw new End(BAD, e.toString());
                    }
                    hops++;
                    continue;
                }
                if (code == 503) throw new IOException("the server is busy");
                throw new End(code >= 400 && code < 600 ? code : UNHANDLED, line.getResponseMessage());
            }
            throw new End(REDIRECTS, "Too many redirects");
        }

        private File wanted(int to, String hint, URL url, String type) throws End {
            File folder, file;
            if (to == TO_FILE) {
                file = allowed(hint);
                folder = file.getParentFile();
            } else {
                folder = new File(getContext().getCacheDir(), "engine_downloads");
                file = new File(folder, Documents.clean(URLUtil.guessFileName(url.toString(), line.getHeaderField("Content-Disposition"), type)));
            }
            if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) throw new End(FILE_ERROR, "Failed to create " + folder);
            synchronized (Downloads.this) {  // (two that want the same name at the same time)
                file = Documents.free(folder, file.getName(), null);
                try {
                    if (!file.createNewFile()) throw new End(FILE_ERROR, "Failed to create " + file);
                } catch (IOException e) {
                    throw new End(FILE_ERROR, "Failed to create " + file + ": " + e);
                }
            }
            return file;
        }

        private void take() throws IOException, End {
            try (InputStream in = line.getInputStream(); FileOutputStream out = new FileOutputStream(mFile, mHave > 0)) {
                byte[] part = new byte[65536];
                for (int size; !stopped && (size = in.read(part)) >= 0; ) {
                    try {
                        out.write(part, 0, size);
                    } catch (IOException e) {
                        throw new End(mFile.getParentFile().getUsableSpace() < part.length ? NO_SPACE : FILE_ERROR, e.toString());
                    }
                    mHave += size;
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - mTold < 500) continue;
                    mTold = now;
                    ContentValues row = new ContentValues();
                    row.put("current_bytes", mHave);
                    write(row);
                    show(mId, false);
                }
                out.getFD().sync();
            }
            if (stopped) return;
            if (mTotal >= 0 && mHave != mTotal) throw new IOException("only " + mHave + " of " + mTotal + " bytes came");
            ContentValues row = new ContentValues();
            row.put("current_bytes", mHave);
            row.put("total_bytes", mHave);
            write(row);
        }
    }

    /** The library of pictures, music and downloads hears of it, and that it is of this app. */
    private void keep(long id) {
        File file = file(id);
        if (file == null || !shared(file) || !file.exists()) return;
        ContentValues row = new ContentValues();
        row.put("_data", file.getPath());
        row.put("download_uri", word(id, "uri"));
        Uri made = Library.get((Application) getContext().getApplicationContext()).insert(Uri.parse("content://media/external/downloads"), row);
        row.clear();
        row.put("mediaprovider_uri", String.valueOf(made));
        row.put("mediastore_uri", String.valueOf(made));
        row.put("scanned", 1);
        mData.update("downloads", row, "_id=" + id, null);
    }

    // ---------------------------------------------------------------- what the person sees
    /** On a phone Android itself shows it, whatever the person said of the app's own notifications. */
    private synchronized void show(long id, boolean ended) {
        try (Cursor c = mData.rawQuery("SELECT title,visibility,status,current_bytes,total_bytes,mimetype,destination FROM downloads WHERE _id=" + id, null)) {
            if (!c.moveToFirst()) return;
            int visibility = c.getInt(1), status = c.getInt(2);
            boolean completed = visibility == DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED || visibility == DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_ONLY_COMPLETION;
            boolean running = visibility == DownloadManager.Request.VISIBILITY_VISIBLE || visibility == DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED;
            if (!(ended ? completed : running)) {
                if (ended) Notices.remove(CHANNEL, (int) id);
                return;
            }
            Application app = (Application) getContext().getApplicationContext();
            boolean he = Installer.hebrew(), good = status == SUCCESS;
            String title = c.getString(0);
            Notification.Builder made = new Notification.Builder(app, ended ? CHANNEL + ".done" : CHANNEL)
                    .setSmallIcon(ended ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_sys_download)
                    .setContentTitle(title == null || title.isEmpty() ? he ? "הורדה" : "Download" : title);
            Intent to;
            if (ended) {
                made.setAutoCancel(true).setContentText(good ? he ? "ההורדה הושלמה" : "Download complete" : he ? "ההורדה נכשלה" : "Download unsuccessful");
                to = new Intent(good ? Intent.ACTION_VIEW : DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if (good) to.setDataAndType(ContentUris.withAppendedId(ALL, id), c.getString(5));
                made.setContentIntent(PendingIntent.getActivity(app, (int) id, to, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            } else {
                long have = c.getLong(3), total = c.getLong(4);
                made.setOngoing(true).setOnlyAlertOnce(true).setProgress(1000, total > 0 ? (int) (have * 1000 / total) : 0, total <= 0)
                        .setContentText(total > 0 ? have * 100 / total + "%" : he ? "בהורדה" : "Downloading");
                to = new Intent(DownloadManager.ACTION_NOTIFICATION_CLICKED).setPackage(app.getPackageName())
                        .putExtra(DownloadManager.EXTRA_NOTIFICATION_CLICK_DOWNLOAD_IDS, new long[] {id});
                made.setContentIntent(PendingIntent.getBroadcast(app, (int) id, to, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            }
            Notices.post(CHANNEL, (int) id, made.build());
        }
    }
}
