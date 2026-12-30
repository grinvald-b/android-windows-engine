// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityThread;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pictures of the clipboard.  Windows has the bytes of a picture there, and Android a content: address, whose bytes the
 * app reads.  This provider gives them: content://engine.clipboard/<number of that copy in Windows>.png
 */
final class Pasted extends ContentProvider {
    static final String AUTHORITY = "engine.clipboard";
    private static final String DEVICE = "/dev/engine/picture";
    private static final int MOST = 8192;  // points in a row or a column
    private static Pasted sThis;
    private static final ExecutorService sWork = Executors.newSingleThreadExecutor(work -> new Thread(work, "pictures"));
    private static int sCopied;  // the last thing that this app copied

    static synchronized Pasted get(Application app) {
        if (sThis != null) return sThis;
        ProviderInfo info = new ProviderInfo();
        info.authority = AUTHORITY;
        info.packageName = "android";
        info.name = Pasted.class.getName();
        info.applicationInfo = app.getApplicationInfo();
        Pasted made = new Pasted();
        made.attachInfo(app, info);
        return sThis = made;
    }

    private static ByteBuffer read(int most) throws ErrnoException, java.io.InterruptedIOException {
        FileDescriptor file = Os.open(DEVICE, OsConstants.O_RDONLY, 0);
        try {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] part = new byte[Math.min(most, 1 << 20)];
            for (int size; all.size() < most && (size = Os.read(file, part, 0, part.length)) > 0; ) all.write(part, 0, size);
            return ByteBuffer.wrap(all.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
        } finally {
            Os.close(file);
        }
    }

    /** Which copy of Windows the picture is that it has now, or 0. */
    static int number() {
        try {
            ByteBuffer in = read(4);
            return in.remaining() < 4 ? 0 : in.getInt();
        } catch (ErrnoException | java.io.InterruptedIOException e) {
            return 0;  // (there is no Windows, or another program has the clipboard now, and tells when it changes)
        }
    }

    static ClipData clip(int number) {
        sWork.execute(() -> {  // (soon Windows may have something else)
            try {
                file(number);
            } catch (Exception e) {
                System.err.println("engine: the picture of the clipboard: " + e);
            }
        });
        return new ClipData(new ClipDescription("", new String[] {"image/png"}),
                new ClipData.Item(Uri.parse("content://" + AUTHORITY + "/" + number + ".png")));
    }

    /** The bytes, as a file of the app that has them pasted. */
    private static File file(int number) throws Exception {
        synchronized (sWork) {
            return kept(number);
        }
    }

    private static File kept(int number) throws Exception {
        File folder = new File(ActivityThread.currentApplication().getCacheDir(), "engine_clipboard"), file = new File(folder, number + ".png");
        if (file.exists()) return file;
        ByteBuffer in = read(Integer.MAX_VALUE);
        if (in.remaining() < 8 || in.getInt() != number) throw Documents.missing("Windows has something else in the clipboard now");
        byte[] bytes = new byte[in.remaining()];
        in.get(bytes);
        if (bytes[0] == 'B') {
            Bitmap picture = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (picture == null) throw Documents.missing("a picture that Android does not know");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            picture.compress(Bitmap.CompressFormat.PNG, 100, out);
            bytes = out.toByteArray();
        }
        folder.mkdirs();
        File[] before = folder.listFiles();
        File part = new File(folder, "part");
        Files.write(part.toPath(), bytes);
        if (!part.renameTo(file)) throw new java.io.IOException("not kept: " + file);
        if (before != null) for (File old : before) old.delete();  // (who still reads one has it open)
        return file;
    }

    /** What an app copied: whether it is a picture, which Windows then gets. */
    static boolean copy(ClipData clip) {
        Uri uri = clip.getItemCount() == 1 && clip.getDescription().hasMimeType("image/*") ? clip.getItemAt(0).getUri() : null;
        if (uri == null) return false;
        Application app = ActivityThread.currentApplication();
        int copied;
        synchronized (Pasted.class) {
            copied = ++sCopied;
        }
        sWork.execute(() -> {
            try {
                Bitmap picture;
                BitmapFactory.Options how = new BitmapFactory.Options();
                try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
                    how.inJustDecodeBounds = true;
                    BitmapFactory.decodeStream(in, null, how);
                }
                how.inJustDecodeBounds = false;
                how.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(how.outWidth, how.outHeight) / MOST * 2));
                try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
                    picture = BitmapFactory.decodeStream(in, null, how);
                }
                if (picture == null) throw new java.io.IOException("not a picture: " + uri);
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                picture.compress(Bitmap.CompressFormat.PNG, 100, png);
                // Programs of Windows that do not know PNG see no holes: what is behind is white, as paper.
                Bitmap paper = Bitmap.createBitmap(picture.getWidth(), picture.getHeight(), Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(paper);
                canvas.drawColor(Color.WHITE);
                canvas.drawBitmap(picture, 0, 0, null);
                ByteBuffer out = ByteBuffer.allocateDirect(8 + paper.getByteCount() + png.size()).order(ByteOrder.LITTLE_ENDIAN);
                out.putInt(paper.getWidth()).putInt(paper.getHeight());
                paper.copyPixelsToBuffer(out);
                out.put(png.toByteArray()).flip();
                synchronized (Pasted.class) {
                    if (copied != sCopied) return;  // (something newer is there)
                    FileDescriptor file = Os.open(DEVICE, OsConstants.O_WRONLY, 0);
                    try {
                        Os.write(file, out);
                    } finally {
                        Os.close(file);
                    }
                }
            } catch (Exception | OutOfMemoryError e) {
                Main.step("the picture stays in this app: " + e);
            }
        });
        return true;
    }

    /** The app copied something else. */
    static synchronized void other() {
        sCopied++;
    }

    @Override public boolean onCreate() {
        return true;
    }

    private static int number(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null || !name.matches("-?\\d{1,10}\\.png")) throw Documents.missing(uri.toString());
        return Integer.parseInt(name.substring(0, name.length() - 4));
    }

    @Override public String getType(Uri uri) {
        return "image/png";
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) {
        if (!mode.equals("r")) throw new SecurityException("only to be read: " + uri);
        try {
            return ParcelFileDescriptor.open(file(number(uri)), ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw Documents.missing(uri + ": " + e);
        }
    }

    @Override public Cursor query(Uri uri, String[] names, String where, String[] values, String order) {
        String[] columns = names != null ? names : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor all = new MatrixCursor(columns);
        MatrixCursor.RowBuilder row = all.newRow();
        for (String column : columns) {
            if (column.equals(OpenableColumns.DISPLAY_NAME)) row.add(column, uri.getLastPathSegment());
            if (column.equals(OpenableColumns.SIZE)) {
                try {
                    row.add(column, file(number(uri)).length());
                } catch (Exception e) {
                    System.err.println("engine: the picture of the clipboard: " + e);  // (then its size is not known)
                }
            }
        }
        return all;
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("only to be read");
    }

    @Override public int delete(Uri uri, String where, String[] values) {
        throw new UnsupportedOperationException("only to be read");
    }

    @Override public int update(Uri uri, ContentValues values, String where, String[] of) {
        throw new UnsupportedOperationException("only to be read");
    }
}
