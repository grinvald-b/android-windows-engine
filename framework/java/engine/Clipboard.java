// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.IOnPrimaryClipChangedListener;
import android.system.Os;
import android.system.OsConstants;

import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** IClipboard: apps and Windows copy and paste text and pictures (Pasted.java) together. */
@Kin.Shared
final class Clipboard {
    private static final String DEVICE = "/dev/engine/clipboard";
    private static ClipData sClip;
    private static String sText = "";  // of sClip
    private static int sPicture;  // the last one that came from Windows
    private static final List<IOnPrimaryClipChangedListener> sListeners = new ArrayList<>();

    /** What Windows holds.  Null: nothing to paste, or there is no Windows. */
    private static String read() {
        try {
            FileDescriptor file = Os.open(DEVICE, OsConstants.O_RDONLY, 0);
            try {
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                byte[] part = new byte[65536];
                for (int size; (size = Os.read(file, part, 0, part.length)) > 0; ) all.write(part, 0, size);
                return all.size() == 0 ? null : all.toString(StandardCharsets.UTF_8);
            } finally {
                Os.close(file);
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** The first letter says whether it is a secret, which Windows keeps out of its history. */
    private static void write(String text, boolean secret) {
        byte[] bytes = ((secret ? "s" : "t") + text).getBytes(StandardCharsets.UTF_8);
        try {
            FileDescriptor file = Os.open(DEVICE, OsConstants.O_WRONLY, 0);
            try {
                Os.write(file, bytes, 0, bytes.length);
            } finally {
                Os.close(file);
            }
        } catch (Exception e) {
            Main.step("the clipboard stays in this app: " + e.getMessage());
        }
    }

    private static String text(ClipData clip) {
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < clip.getItemCount(); i++) {
            ClipData.Item item = clip.getItemAt(i);
            CharSequence part = item.getText();
            if (part == null && item.getHtmlText() != null) part = android.text.Html.fromHtml(item.getHtmlText(), 0);
            if (part == null && item.getUri() != null) part = item.getUri().toString();
            if (part == null) continue;
            if (all.length() > 0) all.append('\n');
            all.append(part);
        }
        return all.toString();
    }

    /** The program of Windows that copied last wins over what an app copied before. */
    private static synchronized ClipData latest() {
        String text = read();
        if (text != null && !text.equals(sText)) {
            sText = text;
            sClip = ClipData.newPlainText("", text);
        } else if (text == null) {
            int picture = Pasted.number();
            if (picture != 0 && picture != sPicture) {
                sPicture = picture;
                sText = "";
                sClip = Pasted.clip(picture);
            } else if (picture == 0) {
                files();
            }
        }
        return sClip;
    }

    private static String sFiles = "0";  // the number that Windows gave to the last copy of files

    /** Files that were copied in the Explorer. */
    private static void files() {
        try {
            String[] lines = Shell.read("copied", sFiles).split("\n");
            sFiles = lines[0];
            List<java.io.File> all = new ArrayList<>();
            for (String path : lines) if (path.startsWith(Documents.PICKED)) all.add(new java.io.File(path));
            if (all.isEmpty()) return;
            sText = "";
            sClip = Documents.clip(all);
        } catch (Exception e) {
            int error = e instanceof android.system.ErrnoException wrong ? wrong.errno : 0;
            // (There are none, the same as before, or this app is not in front.)
            if (error != OsConstants.ENOENT && error != OsConstants.EALREADY && error != OsConstants.EPERM) System.err.println("engine: no copied files: " + e);
        }
    }

    private static void tell() {
        List<IOnPrimaryClipChangedListener> listeners;
        synchronized (Clipboard.class) {
            listeners = new ArrayList<>(sListeners);
        }
        for (IOnPrimaryClipChangedListener listener : listeners) {
            try {
                listener.dispatchPrimaryClipChanged();
            } catch (Exception e) {
                System.err.println("engine: " + e);
            }
        }
    }

    /** Another program copied something. */
    static void changed() {
        synchronized (Clipboard.class) {
            ClipData before = sClip;
            if (latest() == before) return;  // it was this app
        }
        tell();
    }

    void setPrimaryClip(ClipData clip, String app, String tag, int user, int device) {
        android.os.PersistableBundle extras = clip.getDescription().getExtras();
        boolean secret = extras != null && extras.getBoolean("android.content.extra.IS_SENSITIVE");
        clip.getDescription().setTimestamp(System.currentTimeMillis());
        synchronized (Clipboard.class) {
            sClip = clip;
            if (Pasted.copy(clip)) {
                sText = "";
            } else {
                Pasted.other();
                sText = text(clip);
                write(sText, secret);
            }
        }
        tell();
    }

    void setPrimaryClipAsPackage(ClipData clip, String app, String tag, int user, int device, String source) {
        setPrimaryClip(clip, app, tag, user, device);
    }

    void clearPrimaryClip(String app, String tag, int user, int device) {
        synchronized (Clipboard.class) {
            sClip = null;
            Pasted.other();
            sText = "";
            write("", false);
        }
        tell();
    }

    ClipData getPrimaryClip(String app, String tag, int user, int device) {
        return latest();
    }

    ClipDescription getPrimaryClipDescription(String app, String tag, int user, int device) {
        ClipData clip = latest();
        return clip == null ? null : clip.getDescription();
    }

    boolean hasPrimaryClip(String app, String tag, int user, int device) {
        return latest() != null;
    }

    boolean hasClipboardText(String app, String tag, int user, int device) {
        latest();
        return !sText.isEmpty();
    }

    void addPrimaryClipChangedListener(IOnPrimaryClipChangedListener listener, String app, String tag, int user,
            int device) {
        synchronized (Clipboard.class) {
            sListeners.add(listener);
        }
    }

    void removePrimaryClipChangedListener(IOnPrimaryClipChangedListener listener, String app, String tag, int user,
            int device) {
        synchronized (Clipboard.class) {
            sListeners.remove(listener);
        }
    }
}
