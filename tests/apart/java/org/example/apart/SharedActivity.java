// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.apart;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.widget.TextView;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;

/**
 * The shared storage: what another app has put there, and what this one makes.  tests/box.ps1 puts the files there,
 * opens this with and without the permission for all files, and looks afterwards what has become of them.
 *   do=tries: each way to change what belongs to another, "SHARED <what>: yes" or "no", and all with what is its own
 *   do=asks:  the person lets it change one picture, delete one, and use one folder
 */
public final class SharedActivity extends Activity {
    private static final File STORAGE = new File("/storage/emulated/0"), DOCUMENTS = new File(STORAGE, "Documents"),
            PICTURES = new File(STORAGE, "Pictures");
    private static final byte[] MINE = "mine\n".getBytes();
    private final Object mAnswer = new Object();
    private Integer mCode;
    private Intent mData;
    private int mPassed, mFailed;

    private interface Try {
        boolean run() throws Exception;
    }

    private static void print(String line) {
        System.out.println(line);
        System.out.flush();
    }

    private static void tell(String what, Try attempt) {
        String got;
        try {
            got = attempt.run() ? "yes" : "no";
        } catch (Exception e) {
            got = "no (" + e.getClass().getSimpleName() + ")";
        }
        print("SHARED " + what + ": " + got);
    }

    private void must(String what, Try attempt) {
        String why = "";
        boolean good = false;
        try {
            good = attempt.run();
        } catch (Exception e) {
            why = ": " + e;
        }
        if (good) mPassed++; else mFailed++;
        print((good ? "PASS " : "FAIL ") + what + why);
    }

    private static boolean says(File file, String text) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), "UTF-8").equals(text);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        setContentView(text);
        boolean asks = "asks".equals(getIntent().getStringExtra("do"));
        new Thread(() -> {
            try {
                if (asks) asks(); else tries();
            } catch (Exception e) {
                mFailed++;
                e.printStackTrace();
            }
            String end = "SHARES " + mPassed + " passed, " + mFailed + " failed";
            print(end);
            runOnUiThread(() -> text.setText(end));
        }).start();
    }

    /** Each way has a file of its own, so that one that works leaves the others as they were. */
    private void tries() throws Exception {
        File other = new File(DOCUMENTS, "other");
        tell("read", () -> new File(other, "read.txt").length() > 0 && Files.readAllBytes(new File(other, "read.txt").toPath()).length > 0);
        tell("append", () -> Files.write(new File(other, "append.txt").toPath(), MINE, StandardOpenOption.APPEND) != null);
        tell("write", () -> Files.write(new File(other, "write.txt").toPath(), MINE) != null);
        tell("delete", () -> new File(other, "delete.txt").delete());
        tell("rename", () -> new File(other, "rename.txt").renameTo(new File(other, "renamed.txt")));
        tell("replace", () -> {
            File mine = new File(DOCUMENTS, "replaces.txt");
            Files.write(mine.toPath(), MINE);
            boolean done = mine.renameTo(new File(other, "replace.txt"));
            mine.delete();
            return done;
        });
        tell("date", () -> new File(other, "date.txt").setLastModified(1_000_000_000_000L));
        tell("rename the folder", () -> new File(DOCUMENTS, "other folder").renameTo(new File(DOCUMENTS, "moved folder")));
        tell("a program", () -> {
            Process p = new ProcessBuilder("/system/bin/sh", "-c", "echo mine >> '" + new File(other, "program.txt") + "'").redirectErrorStream(true).start();
            p.getOutputStream().close();
            return p.waitFor() == 0;
        });
        tell("read a picture", () -> Files.readAllBytes(new File(PICTURES, "other.png").toPath()).length > 0);

        // What it makes itself, as every app may without asking.
        File folder = new File(DOCUMENTS, "of apart"), file = new File(folder, "mine.txt"), next = new File(folder, "next.txt");
        must("a folder", () -> folder.mkdir() || folder.isDirectory());
        must("a file", () -> Files.write(file.toPath(), MINE) != null && says(file, "mine\n"));
        must("more in it", () -> Files.write(file.toPath(), MINE, StandardOpenOption.APPEND) != null && says(file, "mine\nmine\n"));
        must("less in it", () -> Files.write(file.toPath(), MINE) != null && says(file, "mine\n"));
        must("another name", () -> file.renameTo(next) && !file.exists() && says(next, "mine\n"));
        must("still its own", () -> Files.write(next.toPath(), MINE, StandardOpenOption.APPEND) != null && next.setLastModified(1_000_000_000_000L));
        must("over another of its own", () -> Files.write(file.toPath(), "new".getBytes()) != null && file.renameTo(next) && says(next, "new"));
        must("the folder has it", () -> Arrays.equals(folder.list(), new String[] {"next.txt"}));
        File moved = new File(DOCUMENTS, "of apart, moved");
        must("the folder moves", () -> folder.renameTo(moved) && says(new File(moved, "next.txt"), "new"));
        File outside = new File(getExternalFilesDir(null), "saved.txt"), saved = new File(new File(STORAGE, "Download"), "saved.txt");
        must("from its own storage to the downloads", () -> Files.write(outside.toPath(), MINE) != null && (saved.getParentFile().isDirectory() || saved.getParentFile().mkdir())
                && outside.renameTo(saved) && Files.write(saved.toPath(), MINE, StandardOpenOption.APPEND) != null && says(saved, "mine\nmine\n"));
        must("from its data, by copying", () -> {
            File inside = new File(getFilesDir(), "copied.txt");
            Files.write(inside.toPath(), MINE);
            Files.move(inside.toPath(), new File(moved, "copied.txt").toPath());
            return !inside.exists() && says(new File(moved, "copied.txt"), "mine\n");
        });
        must("a program writes to its own", () -> {
            Process p = new ProcessBuilder("/system/bin/sh", "-c", "echo more >> '" + new File(moved, "copied.txt") + "'").start();
            p.getOutputStream().close();
            return p.waitFor() == 0 && says(new File(moved, "copied.txt"), "mine\nmore\n");
        });
        must("all of it goes", () -> saved.delete() & new File(moved, "next.txt").delete() & new File(moved, "copied.txt").delete() && moved.delete() && !moved.exists());
        must("a picture in the library", () -> {
            ContentResolver all = getContentResolver();
            ContentValues say = new ContentValues();
            say.put("_display_name", "of apart.png");
            say.put("mime_type", "image/png");
            say.put("relative_path", "Pictures/Apart");
            say.put("is_pending", 1);
            Uri one = all.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, say);
            try (OutputStream out = all.openOutputStream(one)) {
                android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
            }
            say.clear();
            say.put("is_pending", 0);
            boolean good = all.update(one, say, null, null) == 1;
            try (InputStream in = all.openInputStream(one)) {
                good &= android.graphics.BitmapFactory.decodeStream(in).getWidth() == 8;
            }
            return good & all.delete(one, null, null) == 1;
        });
    }

    private int answer(Runnable question) throws Exception {
        synchronized (mAnswer) {
            mCode = null;
            runOnUiThread(question);
            while (mCode == null) mAnswer.wait();
            return mCode;
        }
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        synchronized (mAnswer) {
            mCode = code;
            mData = data;
            mAnswer.notifyAll();
        }
    }

    private int ask(PendingIntent question) throws Exception {
        return answer(() -> {
            try {
                startIntentSenderForResult(question.getIntentSender(), 1, null, 0, 0, 0);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private Uri picture(String name) {
        try (Cursor c = getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, new String[] {"_id"}, "_display_name=?", new String[] {name}, null)) {
            if (!c.moveToFirst()) throw new IllegalStateException("no picture " + name);
            return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
        }
    }

    /** (It may see pictures, and change none.)  The test answers yes, no, yes, yes. */
    private void asks() throws Exception {
        ContentResolver all = getContentResolver();
        File change = new File(PICTURES, "change.png"), keep = new File(PICTURES, "keep.png"), delete = new File(PICTURES, "delete.png");
        must("it reads a picture of another", () -> Files.readAllBytes(change.toPath()).length > 0);
        List<Uri> one = List.of(picture("change.png"));
        must("and does not change it", () -> {
            try (OutputStream out = Files.newOutputStream(change.toPath(), StandardOpenOption.APPEND)) {
                return false;
            } catch (java.io.IOException e) {
                return true;
            }
        });
        must("the person lets it change one", () -> ask(MediaStore.createWriteRequest(all, one)) == RESULT_OK);
        must("then it does", () -> {
            try (OutputStream out = all.openOutputStream(one.get(0), "wt")) {
                out.write(MINE);
            }
            return says(change, "mine\n");
        });
        must("the person lets it change no other", () -> ask(MediaStore.createWriteRequest(all, List.of(picture("keep.png")))) == RESULT_CANCELED);
        must("and it cannot", () -> {
            try (OutputStream out = Files.newOutputStream(keep.toPath(), StandardOpenOption.APPEND)) {
                return false;
            } catch (java.io.IOException e) {
                return true;
            }
        });
        must("the person lets it delete one", () -> ask(MediaStore.createDeleteRequest(all, List.of(picture("delete.png")))) == RESULT_OK && !delete.exists());
        File given = new File(DOCUMENTS, "given/note.txt");
        must("a folder is closed", () -> refused(given));
        must("the person gives it the folder", () -> answer(() -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/given")), 2)) == RESULT_OK);
        must("then it writes there", () -> {
            Uri tree = mData.getData(), note = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree) + "/note.txt");
            all.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try (OutputStream out = all.openOutputStream(note, "wt")) {
                out.write(MINE);
            }
            return says(given, "mine\n");
        });
        must("and not beside it", () -> refused(new File(DOCUMENTS, "other/read.txt")));
    }

    private static boolean refused(File file) {
        try {
            Files.readAllBytes(file.toPath());
            return false;
        } catch (java.io.IOException e) {
            return true;
        }
    }
}
