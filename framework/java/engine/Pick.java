// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.ActivityThread;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.DocumentsContract;
import android.system.Os;
import android.system.OsConstants;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * What an app asks other programs of the phone for: to choose a file, to send
 * something, to show a file.  Files are chosen in the window that Windows has for it.
 */
final class Pick {
    interface Result {
        void give(int code, Intent data);
    }

    private static final String PICTURES = "jpg;jpeg;png;gif;webp;bmp;heic;heif;avif", SOUNDS = "mp3;m4a;aac;ogg;opus;flac;wav;amr;mid",
            FILMS = "mp4;m4v;mkv;webm;mov;avi;3gp";
    /** What Windows may show with its own programs.  Nothing that runs. */
    private static final Set<String> SAFE = Set.of("pdf", "txt", "csv", "docx", "xlsx", "pptx", "odt", "ods", "odp", "rtf", "epub",
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "mp4", "mkv",
            "webm", "mov", "avi", "3gp", "zip", "vcf", "ics");

    static String sAnswer;  // the file that a person would choose; for tests, where nobody sits

    static boolean chooses(String action) {
        return Set.of(Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_CREATE_DOCUMENT,
                Intent.ACTION_OPEN_DOCUMENT_TREE, "android.provider.action.PICK_IMAGES").contains(String.valueOf(action));
    }

    /** False: it is another intent. */
    static boolean open(Intent intent, Result result) {
        String action = String.valueOf(intent.getAction());
        if (intent.getComponent() != null && !intent.getComponent().getClassName().equals("engine.home.PickActivity")) return false;
        if (action.equals(Intent.ACTION_CHOOSER)) {
            Parcelable inner = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (!(inner instanceof Intent)) return false;
            Intent wanted = (Intent) inner;
            if (chooses(wanted.getAction()) || picks(wanted)) return open(wanted, result);
            offer(wanted, intent.getCharSequenceExtra(Intent.EXTRA_TITLE));
            result.give(Activity.RESULT_CANCELED, null);
            return true;
        }
        if (chooses(action) || picks(intent)) {
            new Thread(() -> choose(intent, result), "choose").start();
            return true;
        }
        if (action.equals(Intent.ACTION_SEND) || action.equals(Intent.ACTION_SEND_MULTIPLE)) {
            if (intent.getPackage() != null && Installed.get(intent.getPackage()) != null) return false;
            offer(intent, null);
            result.give(Activity.RESULT_CANCELED, null);
            return true;
        }
        return false;
    }

    /** ACTION_PICK of a picture, a film or a sound (a contact is something else). */
    private static boolean picks(Intent intent) {
        if (!Intent.ACTION_PICK.equals(intent.getAction())) return false;
        String type = String.valueOf(intent.getType()), from = String.valueOf(intent.getData());
        return type.startsWith("image/") || type.startsWith("video/") || type.startsWith("audio/")
                || from.startsWith("content://media/");
    }

    // ---------------------------------------------------------------- files of Windows
    /** The endings of a type, or "" for all files. */
    private static String endings(String type) {
        if (type == null || type.equals("*/*") || type.equals("application/octet-stream")) return "";
        if (type.startsWith("image/") && !type.equals("image/svg+xml")) return type.endsWith("*") ? PICTURES : known(type);
        if (type.startsWith("audio/")) return type.endsWith("*") ? SOUNDS : known(type);
        if (type.startsWith("video/")) return type.endsWith("*") ? FILMS : known(type);
        if (type.startsWith("vnd.android.cursor.dir/image")) return PICTURES;
        return type.equals("text/*") ? "" : known(type);
    }

    private static String known(String type) {
        String end = MimeTypeMap.getSingleton().getExtensionFromMimeType(type);
        return end == null ? "" : end.equals("jpg") ? "jpg;jpeg" : end;
    }

    private static void choose(Intent intent, Result result) {
        String action = intent.getAction(), type = intent.getType();
        boolean save = Intent.ACTION_CREATE_DOCUMENT.equals(action), folder = Intent.ACTION_OPEN_DOCUMENT_TREE.equals(action);
        boolean many = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
                || intent.getIntExtra("android.provider.extra.PICK_IMAGES_MAX", 1) > 1;
        String name = save ? String.valueOf(intent.getStringExtra(Intent.EXTRA_TITLE)) : "";
        if (save) name = Documents.free(new File("/data/none"), Documents.clean(name.equals("null") ? "" : name), type).getName();
        String[] types = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES);
        if (types == null || types.length == 0) {
            if (type == null && (action.endsWith("PICK_IMAGES") || action.equals(Intent.ACTION_PICK))) types = new String[] {"image/*", "video/*"};
            else types = new String[] {type};
        }
        StringBuilder ends = new StringBuilder();
        for (String one : types) {
            String more = endings(one);
            if (more.isEmpty()) {
                ends.setLength(0);
                break;
            }
            ends.append(ends.length() == 0 ? "" : ";").append(more);
        }
        File here = folder ? Documents.asked((Uri) intent.getParcelableExtra(DocumentsContract.EXTRA_INITIAL_URI)) : null;
        if (here != null) {
            askHere(here, () -> {
                Intent data = new Intent().addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                result.give(Activity.RESULT_OK, data.setData(Documents.give(here)));
            }, () -> result.give(Activity.RESULT_CANCELED, null));
            return;
        }
        List<File> files = ask(folder ? "folder" : save ? "save" : many ? "many" : "open", name, save ? "" : ends.toString());
        if (files.isEmpty()) {
            result.give(Activity.RESULT_CANCELED, null);
            return;
        }
        if (save) try {
            files.get(0).createNewFile();  // (as on a phone: what the app gets is there, and empty.  The window of Windows only gives a name.)
        } catch (java.io.IOException e) {
            System.err.println("engine: " + files.get(0) + " cannot be made: " + e);
            result.give(Activity.RESULT_CANCELED, null);
            return;
        }
        Intent data = new Intent().addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | (folder ? Intent.FLAG_GRANT_PREFIX_URI_PERMISSION : 0));
        data.setData(folder ? DocumentsContract.buildTreeDocumentUri(Documents.AUTHORITY, Documents.id(files.get(0)))
                : Documents.uri(files.get(0)));
        if (many) {
            ClipData clip = null;
            for (File file : files) {
                ClipData.Item item = new ClipData.Item(Documents.uri(file));
                if (clip == null) clip = new ClipData("", new String[] {Documents.type(file)}, item); else clip.addItem(item);
            }
            data.setClipData(clip);
            if (files.size() > 1) data.setData(null);
        }
        result.give(Activity.RESULT_OK, data);
    }

    /** The app wants one folder of the phone itself, which no window of Windows shows. */
    private static void askHere(File folder, Runnable agreed, Runnable refused) {
        Application app = ActivityThread.currentApplication();
        boolean he = Installer.hebrew();
        if (Shell.boxed()) {  // (this is a thread of its own)
            String label = String.valueOf(app.getApplicationInfo().loadLabel(app.getPackageManager()));
            (Shell.folder(he, label, folder.getPath()) ? agreed : refused).run();
            return;
        }
        String name = "\u2068" + app.getApplicationInfo().loadLabel(app.getPackageManager()) + "\u2069", where = "\u2068" + folder.getName() + "\u2069";
        Installer.ask(he ? "לתת לאפליקציה " + name + " לקרוא, לשנות ולמחוק את כל מה שיש בתיקייה " + where + " של המכשיר?"
                : "Let " + name + " read, change and delete everything in this device's folder " + where + "?", he ? "שימוש בתיקייה" : "Use this folder", agreed, refused);
    }

    /** Shows the window of Windows, and waits. */
    private static List<File> ask(String kind, String name, String endings) {
        List<File> files = new ArrayList<>();
        if (sAnswer != null) {
            Main.step("choose " + kind + " " + name + " " + endings + ": " + sAnswer);
            files.add(new File(sAnswer));
            return files;
        }
        byte[] words = ("pick\0" + kind + "\0" + name + "\0" + endings).getBytes(StandardCharsets.UTF_8), answer = new byte[1 << 20];
        try {
            FileDescriptor shell = Os.open("/dev/engine/shell", OsConstants.O_RDWR, 0);
            try {
                Os.write(shell, words, 0, words.length);
                int size = Os.read(shell, answer, 0, answer.length);
                for (String path : new String(answer, 0, Math.max(0, size), StandardCharsets.UTF_8).split("\n")) {
                    if (path.startsWith(Documents.PICKED)) files.add(new File(path));
                }
            } finally {
                Os.close(shell);
            }
        } catch (Exception e) {
            System.err.println("engine: no file was chosen: " + e);
        }
        return files;
    }

    // ---------------------------------------------------------------- sending, and showing files
    static final String STREAMS = "engine.streams";

    private static List<Uri> streams(Intent intent) {
        List<Uri> result = new ArrayList<>();
        Bundle extras = intent.getExtras();
        Object one = extras == null ? null : extras.get(Intent.EXTRA_STREAM);
        if (one instanceof Uri) result.add((Uri) one);
        if (one instanceof List) for (Object uri : (List<?>) one) if (uri instanceof Uri) result.add((Uri) uri);
        if (result.isEmpty() && Intent.ACTION_VIEW.equals(intent.getAction()) && readable(intent.getData())) result.add(intent.getData());
        return result;
    }

    private static boolean readable(Uri uri) {
        return uri != null && ("content".equals(uri.getScheme()) || "file".equals(uri.getScheme()));
    }

    static String name(ContentResolver resolver, Uri uri) {
        try (Cursor c = resolver.query(uri, new String[] {"_display_name"}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return Documents.clean(c.getString(0));
        } catch (RuntimeException e) {
            // It has no name.
        }
        String last = uri.getLastPathSegment(), type = resolver.getType(uri);
        String name = Documents.clean(last == null ? "" : last.substring(last.lastIndexOf('/') + 1));
        String end = type == null || name.indexOf('.') > 0 ? null : MimeTypeMap.getSingleton().getExtensionFromMimeType(type);
        return end == null ? name : name + "." + end;
    }

    /** A copy that other apps can read: nobody else can ask this process for it. */
    private static File sent(Uri uri) throws IOException {
        ContentResolver resolver = ActivityThread.currentApplication().getContentResolver();
        File folder = new File(Documents.SENT, Long.toHexString(System.nanoTime()) + Integer.toHexString(uri.hashCode()));
        folder.mkdirs();
        File file = new File(folder, name(resolver, uri));
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException("nothing at " + uri);
            Files.copy(in, file.toPath());
        }
        return file;
    }

    /** Old copies. */
    static void clean() {
        File[] all = new File(Documents.SENT).listFiles();
        if (all != null) for (File folder : all) {
            if (folder.lastModified() > System.currentTimeMillis() - 2 * 86400000L) continue;
            File[] files = folder.listFiles();
            if (files != null) for (File file : files) file.delete();
            folder.delete();
        }
    }

    /** Opens a screen of another app, which gets copies of the files. */
    static boolean app(String name, Intent intent) {
        List<Uri> streams = streams(intent);
        if (streams.isEmpty()) return Shell.app(name, intent);
        new Thread(() -> {
            try {
                Intent other = new Intent(intent);
                other.setClipData(null);
                ArrayList<Uri> copies = new ArrayList<>();
                for (Uri uri : streams) copies.add(readable(uri) ? Documents.uri(sent(uri)) : uri);
                if (Intent.ACTION_VIEW.equals(intent.getAction())) {
                    String type = intent.getType();
                    other.setDataAndType(copies.get(0), type != null ? type : Documents.type(Documents.file(
                            DocumentsContract.getDocumentId(copies.get(0)))));
                } else {
                    // (Lists of addresses do not go into the text of an intent.)
                    other.removeExtra(Intent.EXTRA_STREAM);
                    StringBuilder list = new StringBuilder();
                    for (Uri uri : copies) list.append(list.length() == 0 ? "" : "\n").append(uri);
                    other.putExtra(STREAMS, list.toString());
                }
                Shell.app(name, other);
            } catch (Exception e) {
                System.err.println("engine: not sent: " + e);
                tell(he() ? "אי אפשר לשלוח את הקובץ." : "The file cannot be sent.");
            }
        }, "send").start();
        return true;
    }

    /** The other side of app(). */
    static Intent received(Intent intent) {
        String list = intent == null ? null : intent.getStringExtra(STREAMS);
        if (list == null) return intent;
        ArrayList<Uri> uris = new ArrayList<>();
        for (String one : list.split("\n")) uris.add(Uri.parse(one));
        intent.removeExtra(STREAMS);
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        else intent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        ClipData clip = new ClipData("", new String[] {String.valueOf(intent.getType())}, new ClipData.Item(uris.get(0)));
        for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
        intent.setClipData(clip);
        return intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    /** Shows a file of the app with a program of Windows.  False: Windows has none that is safe. */
    static boolean windows(Intent intent) {
        if (!Intent.ACTION_VIEW.equals(intent.getAction()) || !readable(intent.getData())) return false;
        new Thread(() -> {
            try {
                File file = sent(intent.getData());
                String name = file.getName(), end = name.substring(name.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
                if (!SAFE.contains(end)) {
                    String type = known(String.valueOf(intent.getType()));
                    end = type.isEmpty() ? "" : type.split(";")[0];
                    if (!SAFE.contains(end)) {
                        tell(he() ? "אין אפליקציה שפותחת את הקובץ הזה." : "No app opens this file.");
                        return;
                    }
                    File better = new File(file.getParentFile(), name + "." + end);
                    if (file.renameTo(better)) file = better;
                }
                Shell.file(file.getPath());
            } catch (Exception e) {
                System.err.println("engine: not shown: " + e);
                tell(he() ? "אי אפשר לפתוח את הקובץ." : "The file cannot be opened.");
            }
        }, "show").start();
        return true;
    }

    private static boolean he() {
        return Installer.hebrew();
    }

    static void tell(String words) {
        Main.post(() -> {
            Activity front = Activities.front();
            if (front != null && !front.isFinishing()) Installer.dialog(front).setMessage(words)
                    .setPositiveButton(android.R.string.ok, null).show();
        });
    }

    private static final class Choice {
        final CharSequence words;
        final Drawable icon;
        final Runnable run;

        Choice(CharSequence words, Drawable icon, Runnable run) {
            this.words = words;
            this.icon = icon;
            this.run = run;
        }
    }

    /** The list "send to": apps, and what Windows can do. */
    private static void offer(Intent intent, CharSequence title) {
        Application app = ActivityThread.currentApplication();
        android.content.pm.PackageManager packages = app.getPackageManager();
        List<Choice> choices = new ArrayList<>();
        String type = intent.resolveTypeIfNeeded(app.getContentResolver()), own = app.getPackageName();
        for (ResolveInfo one : Packages.sThis.find(Packages.ACTIVITY, intent, type, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)) {
            if (one.activityInfo.name.equals("engine.home.PickActivity")) continue;
            Intent to = new Intent(intent).setClassName(one.activityInfo.packageName, one.activityInfo.name);
            boolean here = one.activityInfo.packageName.equals(own);
            choices.add(new Choice("\u2068" + one.loadLabel(packages) + "\u2069", one.loadIcon(packages),
                    () -> { if (here) Activities.asked(to); else app(one.activityInfo.packageName, to); }));
        }
        List<Uri> streams = streams(intent);
        CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (text != null) {
            choices.add(new Choice(he() ? "העתקה" : "Copy", null, () -> ((ClipboardManager) app.getSystemService("clipboard"))
                    .setPrimaryClip(ClipData.newPlainText("", text))));
            String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
            choices.add(new Choice(he() ? "אימייל ב־Windows" : "Mail in Windows", null, () -> Shell.web(Uri.parse("mailto:?subject="
                    + Uri.encode(subject == null ? "" : subject) + "&body=" + Uri.encode(text.toString())))));
        }
        if (!streams.isEmpty() && !Intent.ACTION_VIEW.equals(intent.getAction())) {
            choices.add(new Choice(he() ? "שמירה ב־Windows" : "Save in Windows", null, () -> new Thread(() -> save(streams), "save").start()));
        }
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            if (readable(intent.getData())) choices.add(new Choice(he() ? "פתיחה ב־Windows" : "Open in Windows", null, () -> windows(intent)));
            else if (intent.getData() != null) choices.add(new Choice(he() ? "דפדפן של Windows" : "Browser of Windows", null, () -> Shell.web(intent.getData())));
        }
        Main.post(() -> {
            Activity front = Activities.front();
            if (front == null || front.isFinishing()) return;
            if (choices.isEmpty()) {
                tell(he() ? "אין אפליקציה שיכולה לעשות את זה." : "No app can do this.");
                return;
            }
            android.widget.BaseAdapter list = new android.widget.BaseAdapter() {
                @Override public int getCount() {
                    return choices.size();
                }

                @Override public Object getItem(int at) {
                    return choices.get(at);
                }

                @Override public long getItemId(int at) {
                    return at;
                }

                @Override public android.view.View getView(int at, android.view.View old, android.view.ViewGroup parent) {
                    android.widget.TextView t = old != null ? (android.widget.TextView) old : new android.widget.TextView(parent.getContext());
                    float dp = front.getResources().getDisplayMetrics().density;
                    Choice one = choices.get(at);
                    t.setText(one.words);
                    t.setTextSize(16);
                    t.setGravity(android.view.Gravity.CENTER_VERTICAL);
                    t.setMinHeight((int) (56 * dp));
                    t.setPaddingRelative((int) (24 * dp), 0, (int) (24 * dp), 0);
                    t.setCompoundDrawablePadding((int) (16 * dp));
                    if (one.icon != null) one.icon.setBounds(0, 0, (int) (36 * dp), (int) (36 * dp));
                    t.setCompoundDrawablesRelative(one.icon, null, null, null);
                    return t;
                }
            };
            Installer.dialog(front).setTitle(title != null ? title : he() ? "שליחה אל" : "Send to")
                    .setAdapter(list, (dialog, which) -> choices.get(which).run.run()).show();
        });
    }

    private static void save(List<Uri> streams) {
        ContentResolver resolver = ActivityThread.currentApplication().getContentResolver();
        File folder = null;
        if (streams.size() > 1) {
            List<File> chosen = ask("folder", "", "");
            if (chosen.isEmpty()) return;
            folder = chosen.get(0);
        }
        for (Uri uri : streams) {
            String name = name(resolver, uri);
            File to;
            if (folder != null) {
                to = Documents.free(folder, name, null);
            } else {
                List<File> chosen = ask("save", name, "");
                if (chosen.isEmpty()) return;
                to = chosen.get(0);
            }
            try (InputStream in = resolver.openInputStream(uri); OutputStream out = Files.newOutputStream(to.toPath())) {
                byte[] part = new byte[1 << 16];
                for (int n; (n = in.read(part)) > 0;) out.write(part, 0, n);
            } catch (Exception e) {
                System.err.println("engine: not saved: " + e);
                tell(he() ? "השמירה נכשלה." : "Saving failed.");
                return;
            }
        }
    }

    private Pick() {}
}
