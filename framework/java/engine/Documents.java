// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Application;
import android.content.UriPermission;
import android.content.pm.ParceledListSlice;
import android.content.pm.ProviderInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Files that the person gave the app: chosen in a window of Windows (they are
 * then at /storage/picked, see runtime/shell.cc), or sent by another app.  The id
 * of a document is its path below one of these folders.
 */
final class Documents extends DocumentsProvider {
    static final String AUTHORITY = "engine.documents";
    static final String PICKED = "/storage/picked/", SENT = "/data/sent/";
    private static final String[] DOCUMENT = {"document_id", "_display_name", "mime_type", "_size", "last_modified", "flags"};
    private static Documents sThis;

    /** Made at the first use, since it needs the app. */
    static synchronized Documents get(Application app) {
        if (sThis != null) return sThis;
        ProviderInfo info = new ProviderInfo();
        info.authority = AUTHORITY;
        info.packageName = "android";
        info.name = Documents.class.getName();
        info.applicationInfo = app.getApplicationInfo();
        info.exported = info.grantUriPermissions = true;
        info.readPermission = info.writePermission = "android.permission.MANAGE_DOCUMENTS";
        Documents made = new Documents();
        made.attachInfo(app, info);
        return sThis = made;
    }

    /** Android's classes have no "throws" here (tools/make_stubs.py), but callers know this one. */
    static RuntimeException missing(String what) {
        return Documents.<RuntimeException>thrown(new FileNotFoundException(what));
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException thrown(Throwable e) throws T {
        throw (T) e;
    }

    static File file(String id) {
        if (id == null || ("/" + id + "/").contains("/../") || id.startsWith("/")) throw missing(id);
        if (id.startsWith("sent/")) return new File(SENT + id.substring(5));
        return new File(PICKED + id);
    }

    static String id(File file) {
        String path = file.getPath();
        if (path.startsWith(SENT)) return "sent/" + path.substring(SENT.length());
        if (!path.startsWith(PICKED)) throw new IllegalArgumentException("nobody chose " + path);
        return path.substring(PICKED.length());
    }

    static Uri uri(File file) {
        return DocumentsContract.buildDocumentUri(AUTHORITY, id(file));
    }

    static String type(File file) {
        if (file.isDirectory()) return "vnd.android.document/directory";
        String name = file.getName();
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        return type == null ? "application/octet-stream" : type;
    }

    @Override public boolean onCreate() {
        return true;
    }

    @Override public Cursor queryRoots(String[] projection) {
        return new MatrixCursor(new String[] {"root_id", "document_id", "title", "flags"});
    }

    private static MatrixCursor table(String[] columns) {
        return new MatrixCursor(columns == null || columns.length == 0 ? DOCUMENT : columns);
    }

    private static void add(MatrixCursor table, File file) {
        MatrixCursor.RowBuilder row = table.newRow();
        boolean folder = file.isDirectory(), write = file.canWrite();
        int flags = write ? folder ? 8 | 4 | 64 : 2 | 4 | 64 : 0;  // create or write, delete, rename
        if (!folder && type(file).startsWith("image/")) flags |= 1;  // a small picture
        row.add("document_id", id(file));
        row.add("_display_name", file.getName());
        row.add("mime_type", type(file));
        row.add("_size", folder ? null : (Object) file.length());
        row.add("last_modified", file.lastModified());
        row.add("flags", flags);
    }

    @Override public Cursor queryDocument(String id, String[] columns) {
        File file = file(id);
        if (!file.exists()) throw missing(id);
        MatrixCursor table = table(columns);
        add(table, file);
        return table;
    }

    @Override public Cursor queryChildDocuments(String parent, String[] columns, String order) {
        File[] files = file(parent).listFiles();
        if (files == null) throw missing(parent);
        java.util.Arrays.sort(files);
        MatrixCursor table = table(columns);
        for (File one : files) add(table, one);
        return table;
    }

    @Override public boolean isChildDocument(String parent, String id) {
        return id.startsWith(parent + "/");
    }

    @Override public String getDocumentType(String id) {
        File file = file(id);
        if (!file.exists()) throw missing(id);
        return type(file);
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            {
        return ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode));
    }

    @Override public AssetFileDescriptor openDocumentThumbnail(String id, Point size, CancellationSignal signal)
            {
        return small(getContext(), file(id), new android.util.Size(Math.max(size.x, 32), Math.max(size.y, 32)), signal);
    }

    /** A small picture of a picture, a film or the cover of music. */
    static AssetFileDescriptor small(android.content.Context app, File file, android.util.Size size, CancellationSignal signal) {
        File small = new File(app.getCacheDir(), "small-" + Integer.toHexString((file.getPath() + size).hashCode()) + ".png");
        if (small.lastModified() < file.lastModified()) {
            String type = type(file);
            try (java.io.OutputStream out = Files.newOutputStream(small.toPath())) {
                Bitmap picture = type.startsWith("video/") ? android.media.ThumbnailUtils.createVideoThumbnail(file, size, signal)
                        : type.startsWith("audio/") ? android.media.ThumbnailUtils.createAudioThumbnail(file, size, signal)
                        : android.media.ThumbnailUtils.createImageThumbnail(file, size, signal);
                picture.compress(Bitmap.CompressFormat.PNG, 100, out);
            } catch (Exception e) {
                small.delete();
                throw missing(file.getName() + ": " + e.getMessage());
            }
        }
        return new AssetFileDescriptor(ParcelFileDescriptor.open(small, ParcelFileDescriptor.MODE_READ_ONLY), 0, -1);
    }

    @Override public String createDocument(String parent, String type, String name) {
        File folder = file(parent), made = free(folder, clean(name), type);
        try {
            if ("vnd.android.document/directory".equals(type) ? !made.mkdir() : !made.createNewFile()) {
                throw missing(made.getName());
            }
        } catch (IOException e) {
            throw missing(e.getMessage());
        }
        return id(made);
    }

    /** A name that is not there yet, with the ending of its type. */
    static File free(File folder, String name, String type) {
        String end = type == null ? null : MimeTypeMap.getSingleton().getExtensionFromMimeType(type);
        if (end != null && !"application/octet-stream".equals(type) && name.indexOf('.') < 0) name += "." + end;
        File made = new File(folder, name);
        int dot = name.lastIndexOf('.') > 0 ? name.lastIndexOf('.') : name.length();
        for (int i = 1; made.exists(); i++) made = new File(folder, name.substring(0, dot) + " (" + i + ")" + name.substring(dot));
        return made;
    }

    static String clean(String name) {
        String good = name == null ? "" : name.replaceAll("[\\x00-\\x1f/\\\\:*?\"<>|]", "_").trim();
        return good.isEmpty() || good.equals(".") || good.equals("..") ? "file" : good.length() > 120 ? good.substring(good.length() - 120) : good;
    }

    @Override public String renameDocument(String id, String name) {
        File file = file(id), to = new File(file.getParentFile(), clean(name));
        if (to.exists() || !file.renameTo(to)) throw missing(name);
        return id(to);
    }

    @Override public void deleteDocument(String id) {
        File file = file(id);
        // Never a folder with something in it: this is the person's own folder of Windows.
        if (!file.delete()) throw missing(id);
    }

    // ---------------------------------------------------------------- what the app may keep
    /** IUriGrantsManager. */
    static final class Grants {
        private final File mFile;
        private final Map<String, Integer> mKept = new LinkedHashMap<>();

        Grants(String app) {
            File folder = new File("/data/system/boxes", app), before = new File("/data/system/grants/" + app + ".txt");
            folder.mkdirs();
            mFile = new File(folder, "grants.txt");
            try {
                for (String line : Files.readAllLines((mFile.exists() ? mFile : before).toPath())) {
                    int tab = line.indexOf('\t');
                    if (tab > 0) mKept.put(line.substring(tab + 1), Integer.parseInt(line.substring(0, tab)));
                }
            } catch (IOException | NumberFormatException e) {
                // None yet.
            }
        }

        private void save() {
            List<String> lines = new ArrayList<>();
            mKept.forEach((uri, flags) -> lines.add(flags + "\t" + uri));
            mFile.getParentFile().mkdirs();
            try {
                Files.write(mFile.toPath(), lines);
            } catch (IOException e) {
                System.err.println("engine: " + e);
            }
        }

        synchronized void takePersistableUriPermission(Uri uri, int flags, String to, int user) {
            if (!AUTHORITY.equals(uri.getAuthority())) throw new SecurityException("No persistable permission grants found for " + uri);
            mKept.merge(uri.toString(), flags & 3, (a, b) -> a | b);
            save();
        }

        synchronized void releasePersistableUriPermission(Uri uri, int flags, String to, int user) {
            Integer now = mKept.get(uri.toString());
            if (now == null) return;
            if ((now & ~flags) == 0) mKept.remove(uri.toString()); else mKept.put(uri.toString(), now & ~flags);
            save();
        }

        synchronized ParceledListSlice getUriPermissions(String app, boolean incoming, boolean kept) {
            List<UriPermission> all = new ArrayList<>();
            if (incoming) mKept.forEach((uri, flags) -> all.add(new UriPermission(Uri.parse(uri), flags, mFile.lastModified())));
            return new ParceledListSlice(all);
        }
    }
}
