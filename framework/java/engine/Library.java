// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.ActivityThread;
import android.app.Application;
import android.app.PendingIntent;
import android.app.RecoverableSecurityException;
import android.app.RemoteAction;
import android.content.ClipData;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteQueryBuilder;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.util.Size;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/**
 * MediaStore, the provider "media": the pictures, films and music of the folder
 * that all apps share.
 *
 * The files are the truth.  Each app's process looks through the folder when it
 * asks, into a table that is only in memory; the number of a file comes from
 * its path, so it is the same in all of them.  Which app made a file is in
 * /data/system/media.  As on a phone, an app without the permission sees only
 * what it made, and changes what others made only after the person agreed.
 */
final class Library extends ContentProvider {
    static final String AUTHORITY = "media";
    private static final String REQUEST = "engine.media.REQUEST";
    private static final String ROOT = "/storage/emulated/0/";
    private static final File OWNERS = new File("/data/system/media");
    /** The sounds that came with Android, which are the volume "internal". */
    private static final String SOUNDS = "/product/media/audio/";
    private static final int IMAGE = 1, AUDIO = 2, VIDEO = 3, PLAYLIST = 4, SUBTITLE = 5, DOCUMENT = 6;
    private static final int MOST = 50_000;  // files; a folder with more of them would take minutes

    /** The columns of Android 17's own table (DatabaseHelper.java of MediaProvider). */
    private static final String COLUMNS = "_id INTEGER PRIMARY KEY,_data TEXT UNIQUE COLLATE NOCASE,_size INTEGER,"
            + "format INTEGER,parent INTEGER,date_added INTEGER,date_modified INTEGER,mime_type TEXT,title TEXT,"
            + "description TEXT,_display_name TEXT,picasa_id TEXT,orientation INTEGER,latitude DOUBLE,longitude DOUBLE,"
            + "datetaken INTEGER,mini_thumb_magic INTEGER,bucket_id TEXT,bucket_display_name TEXT,isprivate INTEGER,"
            + "title_key TEXT,artist_id INTEGER,album_id INTEGER,composer TEXT,track INTEGER,year INTEGER,"
            + "is_ringtone INTEGER DEFAULT 0,is_music INTEGER DEFAULT 0,is_alarm INTEGER DEFAULT 0,"
            + "is_notification INTEGER DEFAULT 0,is_podcast INTEGER DEFAULT 0,album_artist TEXT,duration INTEGER,"
            + "bookmark INTEGER,artist TEXT,album TEXT,resolution TEXT,tags TEXT,category TEXT,language TEXT,"
            + "mini_thumb_data TEXT,name TEXT,media_type INTEGER,old_id INTEGER,is_drm INTEGER DEFAULT 0,width INTEGER,"
            + "height INTEGER,title_resource_uri TEXT,owner_package_name TEXT,color_standard INTEGER,"
            + "color_transfer INTEGER,color_range INTEGER,is_pending INTEGER DEFAULT 0,is_download INTEGER DEFAULT 0,"
            + "download_uri TEXT,referer_uri TEXT,is_audiobook INTEGER DEFAULT 0,date_expires INTEGER,"
            + "is_trashed INTEGER DEFAULT 0,group_id INTEGER,primary_directory TEXT,secondary_directory TEXT,"
            + "document_id TEXT,instance_id TEXT,original_document_id TEXT,relative_path TEXT,volume_name TEXT,"
            + "artist_key TEXT,album_key TEXT,genre TEXT,genre_key TEXT,genre_id INTEGER,author TEXT,bitrate INTEGER,"
            + "capture_framerate REAL,cd_track_number TEXT,compilation INTEGER,disc_number TEXT,"
            + "is_favorite INTEGER DEFAULT 0,num_tracks INTEGER,writer TEXT,exposure_time TEXT,f_number TEXT,"
            + "iso INTEGER,scene_capture_type INTEGER,generation_added INTEGER,generation_modified INTEGER,xmp BLOB,"
            + "is_recording INTEGER DEFAULT 0,_special_format INTEGER,oem_metadata BLOB,inferred_date INTEGER,"
            + "bits_per_sample INTEGER,samplerate INTEGER,has_gain_map INTEGER DEFAULT 0";
    /** What an app may say about a file. */
    private static final Set<String> sSaid = Set.of("title", "description", "datetaken", "is_favorite", "bookmark",
            "tags", "category", "language", "isprivate", "download_uri", "referer_uri", "date_expires", "orientation",
            "artist", "album", "composer", "track", "year", "genre", "is_ringtone", "is_music", "is_alarm",
            "is_notification", "is_podcast", "is_audiobook", "date_added", "duration", "width", "height");
    private static final Set<String> sFolders = Set.of("DCIM", "Pictures", "Movies", "Music", "Ringtones", "Alarms",
            "Notifications", "Podcasts", "Audiobooks", "Recordings", "Download", "Documents", "Android");

    private static Library sThis;

    /** Made at the first use, since it needs the app. */
    static synchronized Library get(Application app) {
        if (sThis != null) return sThis;
        ProviderInfo info = new ProviderInfo();
        info.authority = AUTHORITY;
        info.packageName = "android";
        info.name = Library.class.getName();
        info.applicationInfo = app.getApplicationInfo();
        info.exported = info.grantUriPermissions = true;
        Library made = new Library();
        made.mApp = app.getPackageName();
        made.mTarget = app.getApplicationInfo().targetSdkVersion;
        made.attachInfo(app, info);
        return sThis = made;
    }

    private static final class Known {
        long id, size, time;
        boolean seen;
    }

    private final Map<String, Known> mKnown = new HashMap<>();  // by path
    private final Set<Long> mIds = new HashSet<>();
    private final Set<String> mOwn = new HashSet<>();           // paths of what this app made
    private final Set<Long> mAllowed = new HashSet<>();         // what the person let it change
    private final ExecutorService mReader = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "media");
        thread.setDaemon(true);
        return thread;
    });
    private String mApp;
    private int mTarget;
    private SQLiteDatabase mData;
    private long mLooked;
    private Future<?> mReading;

    @Override public boolean onCreate() {
        mData = SQLiteDatabase.create(null);
        mData.execSQL("CREATE TABLE files (" + COLUMNS + ")");
        mData.execSQL("CREATE VIEW albums AS SELECT album_id AS _id, album_id, album, album_key, MIN(artist) AS artist, "
                + "artist_id, artist_key, COUNT(*) AS numsongs, COUNT(*) AS numsongs_by_artist, MIN(year) AS minyear, "
                + "MAX(year) AS maxyear, NULL AS album_art FROM files WHERE media_type=2 GROUP BY album_id");
        mData.execSQL("CREATE VIEW artists AS SELECT artist_id AS _id, artist, artist_key, "
                + "COUNT(DISTINCT album_id) AS number_of_albums, COUNT(*) AS number_of_tracks "
                + "FROM files WHERE media_type=2 GROUP BY artist_id");
        // Android makes no small pictures as files any more either, and nobody has made lists here.
        mData.execSQL("CREATE TABLE thumbnails (_id INTEGER PRIMARY KEY,_data TEXT,image_id INTEGER,video_id INTEGER,"
                + "kind INTEGER,width INTEGER,height INTEGER)");
        mData.execSQL("CREATE TABLE lists (_id INTEGER PRIMARY KEY,_data TEXT,name TEXT,_display_name TEXT,"
                + "date_added INTEGER,date_modified INTEGER,audio_id INTEGER,playlist_id INTEGER,genre_id INTEGER,"
                + "play_order INTEGER,title TEXT,artist TEXT,album TEXT,duration INTEGER,owner_package_name TEXT)");
        try {
            mOwn.addAll(Files.readAllLines(new File(OWNERS, mApp).toPath(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            // Nothing yet.
        }
        return true;
    }

    // ---------------------------------------------------------------- the files
    private static int kind(String type, String name) {
        String end = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (type.startsWith("image/")) return IMAGE;
        if (type.startsWith("video/")) return VIDEO;
        if (type.contains("mpegurl") || end.equals("m3u") || end.equals("m3u8") || end.equals("pls")) return PLAYLIST;
        if (type.startsWith("audio/") || type.equals("application/ogg")) return AUDIO;
        if (end.equals("srt") || end.equals("vtt") || end.equals("ass") || end.equals("ssa")) return SUBTITLE;
        if (type.startsWith("text/") || type.equals("application/pdf") || type.contains("document")
                || type.equals("application/epub+zip") || type.equals("application/msword")) return DOCUMENT;
        return 0;
    }

    /** The same in all processes, unless two paths get the same one. */
    private static long sum(String path) {
        java.util.zip.CRC32 sum = new java.util.zip.CRC32();
        sum.update(path.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
        return sum.getValue() & 0x7FFFFFFF;
    }

    /** The address of a sound that came with Android ("alarms/Argon.ogg"), or null if this folder of Android has none. */
    static String sound(String name) {
        return new File(SOUNDS + name).exists() ? "content://media/internal/audio/media/" + sum(SOUNDS + name) : null;
    }

    private boolean mSounds;

    /** They never change, so they are read once, and only when an app asks for them. */
    private synchronized void sounds() {
        if (mSounds) return;
        mSounds = true;
        mData.beginTransaction();
        try {
            for (String folder : new String[] {"alarms", "notifications", "ringtones"}) {
                File[] all = new File(SOUNDS + folder).listFiles();
                if (all != null) for (File file : all) put(file, null);
            }
            mData.setTransactionSuccessful();
        } finally {
            mData.endTransaction();
        }
    }

    private long number(String path) {
        long id = sum(path);
        while (id == 0 || !mIds.add(id)) id = id + 1 & 0x7FFFFFFF;
        return id;
    }

    private static String clean(String path) {
        for (String other : new String[] {"/sdcard/", "/storage/self/primary/", "/mnt/sdcard/"}) {
            if (path.startsWith(other)) return ROOT + path.substring(other.length());
        }
        return path;
    }

    /** The path, if it is one of the shared folder. */
    private static File shared(String path) {
        File file;
        try {
            file = new File(clean(path)).getCanonicalFile();
        } catch (IOException e) {
            throw new IllegalArgumentException(path);
        }
        String is = file.getPath();
        if (!is.startsWith(ROOT) || is.startsWith(ROOT + "Android/data/") || is.startsWith(ROOT + "Android/obb/")) {
            throw new IllegalArgumentException("Requested path " + path + " doesn't appear under [" + ROOT + "]");
        }
        return file;
    }

    private static String trashed(String name) {  // ".trashed-<until>-<name>", as on a phone
        return name.startsWith(".trashed-") && name.indexOf('-', 9) > 0 ? name.substring(name.indexOf('-', 9) + 1) : null;
    }

    private void walk(File folder, int depth, List<String> changed) {
        File[] all = folder.listFiles();
        if (all == null || depth > 20 || new File(folder, ".nomedia").exists()) return;
        for (File file : all) {
            String name = file.getName();
            if (name.startsWith(".") && trashed(name) == null) continue;
            if (file.isDirectory()) {
                if (depth > 0 || !name.equals("Android")) walk(file, depth + 1, changed);
                continue;
            }
            Known known = mKnown.get(file.getPath());
            if (known != null) {
                known.seen = true;
                if (known.size == file.length() && known.time == file.lastModified()) continue;
            } else if (file.length() == 0 || mKnown.size() >= MOST) {
                continue;  // (somebody has only begun to write it)
            }
            put(file, null);
            changed.add(file.getPath());
        }
    }

    /** Looks for what is new, at most once in a second. */
    private void look(boolean now) {
        // (What the person has allowed since can be read now.)
        String visible = visible();
        if (!mClosed.isEmpty() && !visible.equals(mVisible)) {
            List<String> again = new ArrayList<>(mClosed);
            mClosed.clear();
            read(again);
        }
        mVisible = visible;
        if (!now && mLooked != 0 && System.nanoTime() - mLooked < 1_000_000_000L) return;
        for (Known known : mKnown.values()) known.seen = false;
        List<String> changed = new ArrayList<>(), gone = new ArrayList<>();
        mData.beginTransaction();
        try {
            walk(new File(ROOT), 0, changed);
            mKnown.forEach((path, known) -> {
                if (!known.seen && !new File(path).exists()) gone.add(path);
            });
            for (String path : gone) forget(path);
            mData.setTransactionSuccessful();
        } finally {
            mData.endTransaction();
        }
        mLooked = System.nanoTime();
        read(changed);
    }

    private void forget(String path) {
        Known known = mKnown.remove(path);
        if (known == null) return;
        mIds.remove(known.id);
        mData.delete("files", "_id=" + known.id, null);
    }

    /** Puts what the name and the folder say about a file into the table. */
    private long put(File file, ContentValues said) {
        String path = file.getPath(), folder = file.getParent(), real = trashed(file.getName());
        String name = real != null ? real : file.getName(), type = Documents.type(new File(folder, name));
        if (said != null && said.getAsString("mime_type") != null && type.equals("application/octet-stream")) {
            type = said.getAsString("mime_type");
        }
        Known known = mKnown.get(path);
        boolean first = known == null;
        if (first) {
            mKnown.put(path, known = new Known());
            known.id = number(path);
        }
        known.seen = true;
        known.size = file.length();
        known.time = file.lastModified();
        int kind = kind(type, name), dot = name.lastIndexOf('.');
        long seconds = known.time / 1000;
        boolean ours = path.startsWith(SOUNDS);
        String inside = ours ? Character.toUpperCase(folder.charAt(SOUNDS.length())) + folder.substring(SOUNDS.length() + 1) + "/"
                : folder.length() < ROOT.length() ? "/" : folder.substring(ROOT.length()) + "/";
        String[] parts = inside.split("/");
        String top = parts.length > 0 ? parts[0] : "";
        ContentValues row = new ContentValues();
        row.put("_id", known.id);
        row.put("_data", path);
        row.put("_size", known.size);
        row.put("date_modified", seconds);
        row.put("generation_modified", seconds);
        row.put("mime_type", type);
        row.put("_display_name", name);
        row.put("media_type", kind);
        row.put("bucket_id", String.valueOf(folder.toLowerCase(Locale.ROOT).hashCode()));
        row.put("bucket_display_name", folder.length() < ROOT.length() ? "0" : new File(folder).getName());
        row.put("group_id", (long) name.toLowerCase(Locale.ROOT).hashCode());
        row.put("relative_path", inside);
        row.put("primary_directory", top.isEmpty() ? null : top);
        row.put("secondary_directory", parts.length > 1 ? parts[1] : null);
        row.put("volume_name", ours ? "internal" : "external_primary");
        row.put("is_download", top.equals("Download") ? 1 : 0);
        row.put("is_trashed", real != null ? 1 : 0);
        if (mOwn.contains(path)) row.put("owner_package_name", mApp);
        if (first) {
            String title = dot > 0 ? name.substring(0, dot) : name;
            if (ours) title = title.replace('_', ' ');
            row.put("title", title);
            row.put("title_key", title.toLowerCase(Locale.ROOT));
            row.put("date_added", seconds);
            row.put("generation_added", seconds);
            row.put("datetaken", known.time);
            if (kind == AUDIO) {
                boolean ring = top.equals("Ringtones"), alarm = top.equals("Alarms"), note = top.equals("Notifications");
                row.put("is_ringtone", ring ? 1 : 0);
                row.put("is_alarm", alarm ? 1 : 0);
                row.put("is_notification", note ? 1 : 0);
                row.put("is_podcast", top.equals("Podcasts") ? 1 : 0);
                row.put("is_audiobook", top.equals("Audiobooks") ? 1 : 0);
                row.put("is_recording", top.equals("Recordings") ? 1 : 0);
                row.put("is_music", ring || alarm || note || top.equals("Podcasts") || top.equals("Audiobooks")
                        || top.equals("Recordings") ? 0 : 1);
                names(row, null, null, new File(folder).getName());
            }
        }
        if (said != null) {
            for (String key : (Set<String>) said.keySet()) if (sSaid.contains(key)) row.put(key, said.getAsString(key));
        }
        if (first) mData.insertOrThrow("files", null, row); else mData.update("files", row, "_id=" + known.id, null);
        return known.id;
    }

    private static void names(ContentValues row, String title, String artist, String album) {
        if (title != null) {
            row.put("title", title);
            row.put("title_key", title.toLowerCase(Locale.ROOT));
        }
        artist = artist == null ? "<unknown>" : artist;
        row.put("artist", artist);
        row.put("artist_key", artist.toLowerCase(Locale.ROOT));
        row.put("artist_id", artist.toLowerCase(Locale.ROOT).hashCode() & 0x7FFFFFFFL);
        row.put("album", album);
        row.put("album_key", album.toLowerCase(Locale.ROOT));
        row.put("album_id", album.toLowerCase(Locale.ROOT).hashCode() & 0x7FFFFFFFL);
    }

    /** Files that this app may not read, and what it could see when that was found out. */
    private final java.util.TreeSet<String> mClosed = new java.util.TreeSet<>();
    private String mVisible = "";

    /** Then what the files themselves say, which takes longer. */
    private void read(List<String> paths) {
        if (paths.isEmpty()) return;
        mReading = mReader.submit(() -> {
            boolean any = false;
            for (String path : paths) {
                ContentValues more = new ContentValues();
                try {
                    Os.close(Os.open(path, OsConstants.O_RDONLY, 0));
                } catch (Exception e) {
                    // It belongs to another app, and the person has not allowed this one to read it: nobody sees it here.
                    synchronized (this) {
                        mClosed.add(path);
                    }
                    continue;
                }
                try {
                    String type = Documents.type(new File(path));
                    int kind = kind(type, path);
                    if (kind == IMAGE) picture(path, more);
                    if (kind == VIDEO || kind == AUDIO) film(path, kind, more);
                } catch (Exception | LinkageError e) {
                    Main.step("media: " + new File(path).getName() + ": " + e);
                }
                if (more.size() == 0) continue;
                synchronized (this) {
                    Known known = mKnown.get(path);
                    if (known != null) mData.update("files", more, "_id=" + known.id, null);
                }
                any = true;
            }
            if (any) changed(Uri.parse("content://media/external"));
        });
    }

    private static void picture(String path, ContentValues out) throws Exception {
        BitmapFactory.Options size = new BitmapFactory.Options();
        size.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, size);
        if (size.outWidth <= 0) return;
        out.put("width", size.outWidth);
        out.put("height", size.outHeight);
        out.put("resolution", size.outWidth + "\u00d7" + size.outHeight);
        out.put("orientation", 0);
        if (!path.toLowerCase(Locale.ROOT).matches(".*\\.(jpe?g|heic|webp|dng)")) return;
        ExifInterface exif = new ExifInterface(path);
        int turn = exif.getAttributeInt("Orientation", 0);
        out.put("orientation", turn == 6 ? 90 : turn == 3 ? 180 : turn == 8 ? 270 : 0);
        long time = exif.getDateTimeOriginal();
        if (time > 0) out.put("datetaken", time);
    }

    private static void film(String path, int kind, ContentValues out) {
        MediaMetadataRetriever file = new MediaMetadataRetriever();
        try {
            file.setDataSource(path);
            String title = file.extractMetadata(7), artist = file.extractMetadata(2), album = file.extractMetadata(1);
            put(out, "duration", file.extractMetadata(9));
            put(out, "bitrate", file.extractMetadata(20));
            put(out, "year", file.extractMetadata(8));
            if (file.extractMetadata(3) != null) out.put("author", file.extractMetadata(3));
            if (file.extractMetadata(4) != null) out.put("composer", file.extractMetadata(4));
            if (file.extractMetadata(6) != null) out.put("genre", file.extractMetadata(6));
            if (file.extractMetadata(13) != null) out.put("album_artist", file.extractMetadata(13));
            if (kind == AUDIO) {
                names(out, title, artist, album == null ? new File(path).getParentFile().getName() : album);
                String track = file.extractMetadata(0);  // "3/12"
                if (track != null) put(out, "track", track.split("/")[0]);
                return;
            }
            put(out, "width", file.extractMetadata(18));
            put(out, "height", file.extractMetadata(19));
            put(out, "orientation", file.extractMetadata(24));
            if (out.containsKey("width")) out.put("resolution", out.get("width") + "\u00d7" + out.get("height"));
        } finally {
            try {
                file.release();
            } catch (Exception e) {
                // (it had not opened it)
            }
        }
    }

    private static void put(ContentValues out, String key, String number) {
        if (number != null && number.trim().matches("[0-9]{1,18}") && !number.matches("0+")) out.put(key, Long.parseLong(number.trim()));
    }

    /** What is read of the files should be there when an app asks, but nobody waits long for it. */
    private void await() {
        Future<?> reading;
        synchronized (this) {
            look(false);
            reading = mReading;
        }
        try {
            if (reading != null) reading.get(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            // It is told when it is there.
        }
    }

    private void changed(Uri uri) {
        getContext().getContentResolver().notifyChange(uri, null);
    }

    // ---------------------------------------------------------------- who may what
    private static boolean may(String permission) {
        return Permissions.check("android.permission." + permission) == PackageManager.PERMISSION_GRANTED;
    }

    /** The person let this app see and change all files, on the page of the settings for that. */
    private static boolean manages() {
        return may("MANAGE_EXTERNAL_STORAGE");
    }

    /** What of the table the app may see. */
    private String visible() {
        boolean all = manages() || may("READ_EXTERNAL_STORAGE") || mTarget < 30 && may("WRITE_EXTERNAL_STORAGE");
        StringBuilder kinds = new StringBuilder("-1");
        if (all || may("READ_MEDIA_IMAGES")) kinds.append(",1");
        if (all || may("READ_MEDIA_AUDIO")) kinds.append(",2,4");
        if (all || may("READ_MEDIA_VIDEO")) kinds.append(",3,5");
        if (all && mTarget < 30) kinds.append(",0,6");
        return "(owner_package_name=" + android.database.DatabaseUtils.sqlEscapeString(mApp)
                + " OR (is_pending=0 AND media_type IN (" + kinds + ")))";
    }

    private void own(String path) {
        if (!mOwn.add(path)) return;
        OWNERS.mkdirs();
        try {
            Files.write(new File(OWNERS, mApp).toPath(), List.of(path), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("engine: " + e);
        }
    }

    private boolean ofOthers(String path) {
        File[] apps = OWNERS.listFiles();
        if (apps == null) return false;
        for (File app : apps) {
            if (app.getName().equals(mApp)) continue;
            try {
                if (Files.readAllLines(app.toPath(), StandardCharsets.UTF_8).contains(path)) return true;
            } catch (IOException e) {
                // Then nobody knows.
            }
        }
        return false;
    }

    /** Without this the app would change something that the person made elsewhere. */
    private void mustChange(long id, String path) {
        if (mOwn.contains(path) || mAllowed.contains(id) || manages()
                || Operations.oldStorage(getContext().getApplicationInfo()) && may("WRITE_EXTERNAL_STORAGE")) return;
        String words = mApp + " has no access to content://media/external/file/" + id;
        if (mTarget < 29) throw new SecurityException(words);
        ArrayList<Uri> one = new ArrayList<>(List.of(Uri.parse("content://media/external/file/" + id)));
        throw new RecoverableSecurityException(new SecurityException(words), words, new RemoteAction(
                Icon.createWithResource("android", android.R.drawable.ic_menu_edit), words, words, request("write", one, 1)));
    }

    // ---------------------------------------------------------------- questions
    /** The place in a uri: its table, and what of it. */
    private static final class Place {
        String table = "files", where = "1";
        long id = -1;
        int kind = -1;
        boolean downloads, internal;
    }

    private static Place place(Uri uri) {
        List<String> parts = uri.getPathSegments();
        Place out = new Place();
        String what = String.join("/", parts.subList(Math.min(1, parts.size()), parts.size()));
        String shape = what.replaceAll("(^|/)[0-9]+(?=/|$)", "$1#");
        long[] numbers = parts.stream().skip(1).filter(p -> p.matches("[0-9]{1,18}")).mapToLong(Long::parseLong).toArray();
        long last = numbers.length == 0 ? -1 : numbers[numbers.length - 1];
        if (shape.endsWith("#")) out.id = last;
        switch (shape.replaceAll("/#$", "")) {
            case "images/media": out.kind = IMAGE; break;
            case "video/media": out.kind = VIDEO; break;
            case "audio/media": out.kind = AUDIO; break;
            case "file": case "object": break;
            case "downloads":
                out.downloads = true;
                out.where = "is_download=1";
                break;
            case "audio/albums": out.table = "albums"; break;
            case "audio/artists": out.table = "artists"; break;
            case "audio/artists/#/albums":
                out.table = "albums";
                out.where = "artist_id=" + numbers[0];
                break;
            case "images/thumbnails": case "video/thumbnails": out.table = "thumbnails"; break;
            case "audio/playlists": case "audio/playlists/#/members": case "audio/genres": case "audio/genres/#/members":
            case "audio/genres/all/members": case "audio/media/#/genres": case "audio/media/#/playlists":
                out.table = "lists";
                break;
            default:
                throw new IllegalArgumentException("Unknown or unsupported URL: " + uri);
        }
        if (out.kind > 0) out.where = "media_type=" + out.kind;
        if (out.id >= 0) out.where += " AND _id=" + out.id;
        out.internal = !parts.isEmpty() && parts.get(0).equals("internal");
        if (out.table.equals("files")) out.where += out.internal ? " AND volume_name='internal'" : " AND volume_name<>'internal'";
        else if (out.internal) out.where = "0";
        return out;
    }

    private static int match(Bundle args, String key, int otherwise) {
        int how = args == null ? 0 : args.getInt("android:query-arg-match-" + key, 0);
        return how == 0 ? otherwise : how;  // 1 with them, 2 without them, 3 only them
    }

    private static String match(String column, int how) {
        return how == 1 ? "1" : how == 3 ? column + "=1" : column + "=0";
    }

    @Override public Cursor query(Uri uri, String[] columns, Bundle args, CancellationSignal signal) {
        List<String> parts = uri.getPathSegments();
        String end = uri.getLastPathSegment();
        if (parts.size() == 1 || "fs_id".equals(end) || "version".equals(end) || "media_scanner".equals(end)) {
            MatrixCursor out = new MatrixCursor(columns == null ? new String[] {"volume"} : columns);
            if ("version".equals(end)) out.addRow(new Object[] {"1"});
            return out;
        }
        Place place = place(uri);
        if (place.internal) sounds(); else await();
        Bundle in = args == null ? new Bundle() : args;
        String order = in.getString("android:query-arg-sql-sort-order");
        String[] by = in.getStringArray("android:query-arg-sort-columns");
        if (order == null && by != null && by.length > 0) {
            order = String.join(", ", by) + (in.getInt("android:query-arg-sort-direction", 0) == 1 ? " DESC" : " ASC");
        }
        String limit = in.getString("android:query-arg-sql-limit");
        if (limit == null && in.containsKey("android:query-arg-limit")) {
            limit = in.getInt("android:query-arg-offset", 0) + "," + in.getInt("android:query-arg-limit", -1);
        }
        if (limit == null) limit = uri.getQueryParameter("limit");
        SQLiteQueryBuilder query = new SQLiteQueryBuilder();
        query.setTables(place.table);
        String where = place.where;
        if (place.table.equals("files")) {
            boolean pending = place.id >= 0 || "1".equals(uri.getQueryParameter("includePending"));
            where += (place.internal ? "" : " AND " + visible()) + " AND " + match("is_pending", match(args, "pending", pending ? 1 : 2))
                    + " AND " + match("is_trashed", match(args, "trashed", place.id >= 0 ? 1 : 2));
        } else if (!manages() && !may("READ_EXTERNAL_STORAGE") && !may("READ_MEDIA_AUDIO")) {
            where = "0";
        }
        query.appendWhere(where);
        synchronized (this) {
            Cursor out = query.query(mData, columns, in.getString("android:query-arg-sql-selection"),
                    in.getStringArray("android:query-arg-sql-selection-args"), in.getString("android:query-arg-sql-group-by"),
                    in.getString("android:query-arg-sql-having"), order, limit, signal);
            out.getCount();  // (what is wrong in it is said here, and nobody changes the table until then)
            out.setNotificationUri(getContext().getContentResolver(), uri);
            return out;
        }
    }

    @Override public Cursor query(Uri uri, String[] columns, String where, String[] values, String order) {
        Bundle args = new Bundle();
        args.putString("android:query-arg-sql-selection", where);
        args.putStringArray("android:query-arg-sql-selection-args", values);
        args.putString("android:query-arg-sql-sort-order", order);
        return query(uri, columns, args, null);
    }

    /** The paths, by number, of what a uri and a condition mean. */
    private Map<Long, String> found(Uri uri, String where, String[] values) {
        Map<Long, String> out = new HashMap<>();
        Bundle args = new Bundle();
        args.putString("android:query-arg-sql-selection", where);
        args.putStringArray("android:query-arg-sql-selection-args", values);
        args.putInt("android:query-arg-match-pending", 1);
        args.putInt("android:query-arg-match-trashed", 1);
        if (!place(uri).table.equals("files")) return out;
        try (Cursor c = query(uri, new String[] {"_id", "_data"}, args, null)) {
            while (c.moveToNext()) out.put(c.getLong(0), c.getString(1));
        }
        return out;
    }

    private File one(Uri uri) {
        for (String path : found(uri, null, null).values()) return new File(path);
        throw Documents.missing("No item at " + uri);
    }

    @Override public String getType(Uri uri) {
        Place place = place(uri);
        if (place.id >= 0 && place.table.equals("files")) {
            try (Cursor c = query(uri, new String[] {"mime_type"}, (Bundle) null, null)) {
                return c.moveToFirst() ? c.getString(0) : null;
            }
        }
        String all = place.id >= 0 ? "vnd.android.cursor.item/" : "vnd.android.cursor.dir/";
        return all + (place.kind == IMAGE ? "image" : place.kind == VIDEO ? "video" : place.kind == AUDIO ? "audio"
                : place.table.equals("files") ? "file" : place.table);
    }

    // ---------------------------------------------------------------- changes
    /** The folder and the name that an app wants for a file. */
    private static File wanted(ContentValues said, Place place, File now) {
        String type = said.getAsString("mime_type"), name = said.getAsString("_display_name"), in = said.getAsString("relative_path");
        if (name == null) name = now != null ? now.getName() : String.valueOf(System.currentTimeMillis());
        if (in == null) {
            in = now != null ? now.getParent().substring(Math.min(now.getParent().length(), ROOT.length()))
                    : place.downloads ? "Download" : place.kind == IMAGE ? "Pictures" : place.kind == VIDEO ? "Movies"
                    : place.kind == AUDIO ? "Music" : "Download";
        }
        in = in.replaceAll("^/+|/+$", "");
        if (now == null || said.containsKey("relative_path")) {
            String top = in.split("/")[0];
            if (!sFolders.contains(top)) {
                throw new IllegalArgumentException("Primary directory " + top + " not allowed for content://media; allowed directories are " + sFolders);
            }
        }
        if (type == null && place.kind > 0 && name.indexOf('.') < 0) {
            type = place.kind == IMAGE ? "image/jpeg" : place.kind == VIDEO ? "video/mp4" : "audio/mpeg";
        }
        File folder = shared(ROOT + in + "/x").getParentFile();
        return new File(folder, Documents.free(new File("/data/none"), Documents.clean(name), type).getName());
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        ContentValues said = values == null ? new ContentValues() : values;
        Place place = place(uri);
        if (!place.table.equals("files")) throw new UnsupportedOperationException("nothing is kept at " + uri);
        if (place.internal) throw new UnsupportedOperationException("Writing to internal storage is not supported.");
        String path = said.getAsString("_data");
        long id;
        synchronized (this) {
            File file;
            if (path != null) {
                file = shared(path);
                // (An app that only tells of a file that somebody else made does not get it.)
                if (!mOwn.contains(file.getPath()) && (!file.exists() || !ofOthers(file.getPath()))) own(file.getPath());
            } else {
                file = wanted(said, place, null);
                file = Documents.free(file.getParentFile(), file.getName(), null);
                try {
                    if (!file.getParentFile().isDirectory() && !file.getParentFile().mkdirs() || !file.createNewFile()) {
                        throw new IllegalStateException("Failed to create " + file);
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("Failed to create " + file + ": " + e);
                }
                own(file.getPath());
            }
            id = put(file, said);
            Integer pending = said.getAsInteger("is_pending");
            if (pending != null) mData.execSQL("UPDATE files SET is_pending=" + (pending != 0 ? 1 : 0) + " WHERE _id=" + id);
            if (file.length() > 0) read(List.of(file.getPath()));
        }
        Uri out = ContentUris.withAppendedId(uri, id);
        changed(out);
        return out;
    }

    @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
        if (values == null || values.size() == 0) return 0;
        Map<Long, String> all = found(uri, where, args);
        Place place = place(uri);
        for (Map.Entry<Long, String> one : all.entrySet()) mustChange(one.getKey(), one.getValue());
        List<String> again = new ArrayList<>();
        synchronized (this) {
            for (Map.Entry<Long, String> one : all.entrySet()) {
                File file = new File(one.getValue()), to = file;
                if (values.containsKey("_display_name") || values.containsKey("relative_path")) to = wanted(values, place, file);
                Integer trash = values.getAsInteger("is_trashed"), pending = values.getAsInteger("is_pending");
                String real = trashed(file.getName());
                if (trash != null && trash != 0 && real == null) {
                    to = new File(file.getParentFile(), ".trashed-" + (System.currentTimeMillis() / 1000 + 30 * 86400) + "-" + file.getName());
                } else if (trash != null && trash == 0 && real != null) {
                    to = Documents.free(file.getParentFile(), real, null);
                }
                if (!to.equals(file)) move(one.getKey(), file, to);
                put(to, values);
                if (pending != null) mData.execSQL("UPDATE files SET is_pending=" + (pending != 0 ? 1 : 0) + " WHERE _id=" + one.getKey());
                again.add(to.getPath());
            }
            read(again);
        }
        if (!all.isEmpty()) changed(uri);
        return all.size();
    }

    /** It keeps its number, until this process ends. */
    private void move(long id, File file, File to) {
        if (to.exists()) throw new IllegalStateException("Failed to move " + file + ": " + to + " is there");
        to.getParentFile().mkdirs();
        if (!file.renameTo(to)) throw new IllegalStateException("Failed to move " + file + " to " + to);
        if (mOwn.contains(file.getPath())) own(to.getPath());
        mKnown.put(to.getPath(), mKnown.remove(file.getPath()));
        mData.execSQL("UPDATE files SET _data=? WHERE _id=" + id, new Object[] {to.getPath()});
    }

    @Override public int delete(Uri uri, String where, String[] args) {
        Map<Long, String> all = found(uri, where, args);
        for (Map.Entry<Long, String> one : all.entrySet()) mustChange(one.getKey(), one.getValue());
        int gone = 0;
        synchronized (this) {
            for (String path : all.values()) {
                if (new File(path).exists() && !new File(path).delete()) continue;
                forget(path);
                gone++;
            }
        }
        if (gone > 0) changed(uri);
        return gone;
    }

    // ---------------------------------------------------------------- what is in them
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) {
        Place place = place(uri);
        if (!place.table.equals("files") || place.id < 0) throw Documents.missing("No item at " + uri);
        File file = one(uri);
        if (!mode.equals("r") && place.internal) throw Documents.missing("Writing to internal storage is not supported.");
        if (!mode.equals("r")) mustChange(place.id, file.getPath());
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
    }

    @Override public AssetFileDescriptor openTypedAssetFile(Uri uri, String type, Bundle how, CancellationSignal signal) {
        android.graphics.Point size = how == null ? null : (android.graphics.Point) how.getParcelable("android.content.extra.SIZE");
        if (size == null || type == null || !type.startsWith("image/")) {
            return new AssetFileDescriptor(openFile(uri, "r"), 0, -1);
        }
        return Documents.small(getContext(), one(uri), new Size(Math.max(size.x, 32), Math.max(size.y, 32)), signal);
    }

    // ---------------------------------------------------------------- the other calls of MediaStore
    @Override public Bundle call(String method, String word, Bundle in) {
        Bundle out = new Bundle();
        switch (method) {
            case "get_version":
                out.putString(Intent.EXTRA_TEXT, "1:engine");
                break;
            case "get_generation":
                out.putLong(Intent.EXTRA_INDEX, System.currentTimeMillis() / 1000);
                break;
            case "scan_file":
                out.putParcelable(Intent.EXTRA_STREAM, scan(word));
                break;
            case "scan_volume":
                synchronized (this) {
                    look(true);
                }
                break;
            case "is_system_gallery":
                out.putBoolean("is_system_gallery_response", false);
                break;
            case "get_media_uri":
            case "get_document_uri":
            case "get_redacted_media_uri":
                out.putParcelable("uri", method.equals("get_redacted_media_uri") ? in.getParcelable("uri") : null);
                break;
            case "create_write_request":
            case "create_delete_request":
            case "create_trash_request":
            case "create_favorite_request":
                ClipData clip = (ClipData) in.getParcelable("clip_data");
                ContentValues values = (ContentValues) in.getParcelable("content_values");
                Integer on = values == null ? null : values.getAsInteger(method.contains("trash") ? "is_trashed" : "is_favorite");
                ArrayList<Uri> all = new ArrayList<>();
                for (int i = 0; i < clip.getItemCount(); i++) all.add(clip.getItemAt(i).getUri());
                out.putParcelable("result", request(method.split("_")[1], all, on == null ? 1 : on));
                break;
            default:
                Main.step("media: nothing for " + method);
                break;
        }
        return out;
    }

    /** An app has put a file into the shared folder, and wants all to see it. */
    private Uri scan(String path) {
        File file;
        try {
            file = shared(path);
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
        long id;
        int kind;
        synchronized (this) {
            if (file.isDirectory()) {
                look(true);
                return null;
            }
            if (!file.exists()) {
                forget(file.getPath());
                return null;
            }
            if (!mOwn.contains(file.getPath()) && !ofOthers(file.getPath())) own(file.getPath());
            id = put(file, null);
            kind = kind(Documents.type(file), file.getName());
            read(List.of(file.getPath()));
        }
        Uri out = Uri.parse("content://media/external_primary/" + (kind == IMAGE ? "images/media/" : kind == VIDEO ? "video/media/"
                : kind == AUDIO ? "audio/media/" : "file/") + id);
        changed(out);
        return out;
    }

    // ---------------------------------------------------------------- what the person is asked
    private PendingIntent request(String what, ArrayList<Uri> all, int on) {
        Intent ask = new Intent(REQUEST, Uri.parse("engine:media/" + what + "/" + System.nanoTime()))
                .putParcelableArrayListExtra("uris", all).putExtra("on", on);
        return PendingIntent.getActivity(getContext(), 0, ask, PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Asks the person what an app has asked for.  False: it is another intent. */
    static boolean open(Intent intent, IntConsumer result) {
        if (!REQUEST.equals(intent.getAction()) || intent.getData() == null) return false;
        String what = intent.getData().getSchemeSpecificPart().split("/")[1];
        ArrayList<Uri> all = (ArrayList<Uri>) (ArrayList) intent.getParcelableArrayListExtra("uris");
        boolean he = Installer.hebrew(), on = intent.getIntExtra("on", 1) != 0;
        if (Shell.boxed()) {
            // Code of the app runs here too: the process outside asks, and it is who keeps the files.
            Application own = ActivityThread.currentApplication();
            String label = String.valueOf(own.getApplicationInfo().loadLabel(own.getPackageManager()));
            new Thread(() -> {
                boolean yes = false;
                try {
                    Library me = get(own);
                    java.util.TreeSet<String> paths = new java.util.TreeSet<>();
                    for (Uri uri : all) paths.addAll(me.found(uri, null, null).values());
                    yes = !paths.isEmpty() && Shell.agree(what, on, he, label, new ArrayList<>(paths));
                    if (yes) for (Uri uri : all) me.agreed(uri, what, on);
                } catch (RuntimeException e) {
                    System.err.println("engine: media: " + e);
                    yes = false;
                }
                result.accept(yes ? Activity.RESULT_OK : Activity.RESULT_CANCELED);
            }, "media").start();
            return true;
        }
        int n = all == null ? 0 : all.size();
        String items = he ? n == 1 ? "קובץ אחד" : n + " קבצים" : n == 1 ? "one file" : n + " files", app;
        app = "\u2068" + ActivityThread.currentApplication().getApplicationInfo().loadLabel(
                ActivityThread.currentApplication().getPackageManager()) + "\u2069";
        String question, yes = he ? "אישור" : "Allow";
        if (what.equals("delete")) {
            question = he ? "לאפשר ל־" + app + " למחוק " + items + "? אי אפשר לשחזר אותם." : "Let " + app + " delete " + items + "? They cannot be restored.";
            yes = he ? "מחיקה" : "Delete";
        } else if (what.equals("trash")) {
            question = on ? he ? "לאפשר ל־" + app + " להעביר " + items + " לאשפה?" : "Let " + app + " move " + items + " to the trash?"
                    : he ? "לאפשר ל־" + app + " להוציא " + items + " מהאשפה?" : "Let " + app + " restore " + items + " from the trash?";
        } else {
            question = he ? "לאפשר ל־" + app + " לשנות " + items + "?" : "Let " + app + " change " + items + "?";
        }
        Installer.ask(question, yes, () -> new Thread(() -> {
            try {
                Library me = get(ActivityThread.currentApplication());
                for (Uri uri : all) me.agreed(uri, what, on);
                result.accept(Activity.RESULT_OK);
            } catch (RuntimeException e) {
                System.err.println("engine: media: " + e);
                result.accept(Activity.RESULT_CANCELED);
            }
        }, "media").start(), () -> result.accept(Activity.RESULT_CANCELED));
        return true;
    }

    private void agreed(Uri uri, String what, boolean on) {
        for (long id : found(uri, null, null).keySet()) {
            boolean before;
            synchronized (this) {
                before = !mAllowed.add(id);
            }
            ContentValues say = new ContentValues();
            if (what.equals("delete")) delete(uri, (String) null, null);
            if (what.equals("trash")) say.put("is_trashed", on ? 1 : 0);
            if (what.equals("favorite")) say.put("is_favorite", on ? 1 : 0);  // (known until the app ends)
            if (say.size() > 0) update(uri, say, (String) null, null);
            if (!what.equals("write") && !before) {
                synchronized (this) {
                    mAllowed.remove(id);
                }
            }
        }
    }
}
