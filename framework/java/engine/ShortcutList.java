// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityThread;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherApps;
import android.content.pm.PackageParser;
import android.content.pm.ParceledListSlice;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutQueryWrapper;
import android.content.res.XmlResourceParser;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.UserHandle;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * What a long press on the icon of an app shows: the shortcuts that are in its file, and those that it gave while it was open.
 *
 * The app keeps the second kind in its own folder, and the home screen reads them there.  Of an intent only what its
 * text can say is kept, and no pictures are, as the menu of an icon shows words.  Those that the person let an app put on
 * the home screen itself ("pinned") are kept beside them, with their pictures.
 */
final class ShortcutList {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final int MOST = 1 << 20;  // of bytes; 15 shortcuts of an activity need far less

    private static File file(String app) {
        return new File("/data/user_de/0/" + app, "engine_shortcuts");
    }

    /** With the words of that app; null if it is not there (any more). */
    private static Context of(String app) {
        if (Installed.get(app) == null) return null;
        Context own = ActivityThread.currentApplication();
        if (own == null) own = ActivityThread.currentActivityThread().getSystemContext();
        try {
            return own.createPackageContext(app, 0);
        } catch (Exception e) {
            throw new IllegalStateException(app, e);
        }
    }

    private static ShortcutInfo make(Context of, String id, CharSequence label, CharSequence longer, ComponentName screen, int rank,
            List<Intent> opens, int kind) {
        ShortcutInfo.Builder all = new ShortcutInfo.Builder(of, id).setShortLabel(label).setActivity(screen).setRank(rank)
                .setIntents(opens.toArray(new Intent[0]));
        if (longer != null && longer.length() > 0) all.setLongLabel(longer);
        ShortcutInfo info = all.build();
        info.addFlags(kind);
        return info;
    }

    // ---------------------------------------------------------------- those in its file
    static List<ShortcutInfo> fixed(String app) {
        List<ShortcutInfo> result = new ArrayList<>();
        Installed there = Installed.get(app);
        Context of = there == null ? null : of(app);
        if (of == null) return result;
        for (PackageParser.Activity a : (List<PackageParser.Activity>) there.pkg.activities) {
            int list = a.metaData == null ? 0 : a.metaData.getInt("android.app.shortcuts");
            if (list != 0) read(of, list, a.getComponentName(), result);
        }
        return result;
    }

    private static void read(Context of, int list, ComponentName screen, List<ShortcutInfo> result) {
        try (XmlResourceParser in = of.getResources().getXml(list)) {
            String id = null;
            CharSequence label = null, longer = null;
            List<Intent> opens = null;  // (null: outside of one, or one that is switched off)
            int rank = 0;
            for (int what = in.next(); what != XmlPullParser.END_DOCUMENT; what = in.next()) {
                boolean one = "shortcut".equals(in.getName());
                if (what == XmlPullParser.START_TAG && one) {
                    id = in.getAttributeValue(ANDROID, "shortcutId");
                    label = words(of, in, "shortcutShortLabel");
                    longer = words(of, in, "shortcutLongLabel");
                    int on = in.getAttributeResourceValue(ANDROID, "enabled", 0);
                    opens = (on != 0 ? of.getResources().getBoolean(on) : in.getAttributeBooleanValue(ANDROID, "enabled", true))
                            ? new ArrayList<>() : null;
                } else if (what == XmlPullParser.START_TAG && opens != null && "intent".equals(in.getName())) {
                    opens.add(Intent.parseIntent(of.getResources(), in, in));
                } else if (what == XmlPullParser.END_TAG && one && opens != null) {
                    if (id == null || label == null || label.length() == 0 || opens.isEmpty()
                            || opens.stream().anyMatch(i -> i.getAction() == null)) {
                        System.err.println("engine: a shortcut of " + of.getPackageName() + " is not complete: " + id);  // (Android leaves it out too)
                    } else {
                        opens.get(0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_TASK_ON_HOME);
                        result.add(make(of, id, label, longer, screen, rank++, opens, ShortcutInfo.FLAG_MANIFEST | ShortcutInfo.FLAG_IMMUTABLE));
                    }
                    opens = null;
                }
            }
        } catch (Exception e) {  // (an app can have anything there)
            System.err.println("engine: the shortcuts in the file of " + of.getPackageName() + " cannot be read: " + e);
        }
    }

    private static CharSequence words(Context of, XmlResourceParser in, String name) {
        int at = in.getAttributeResourceValue(ANDROID, name, 0);
        return at != 0 ? of.getText(at) : in.getAttributeValue(ANDROID, name);
    }

    // ---------------------------------------------------------------- those that it gave
    /** A line for each: its name, words, longer words, screen and rank, and what it opens. */
    static void keep(String app, Collection<ShortcutInfo> all) {
        keep(file(app), all);
    }

    private static void keep(File file, Collection<ShortcutInfo> all) {
        StringBuilder text = new StringBuilder();
        for (ShortcutInfo one : all) {
            if (one.getShortLabel() == null || one.getIntents() == null) continue;
            text.append(Uri.encode(one.getId())).append('\t').append(Uri.encode(one.getShortLabel().toString())).append('\t')
                    .append(one.getLongLabel() == null ? "" : Uri.encode(one.getLongLabel().toString())).append('\t')
                    .append(one.getActivity().flattenToString()).append('\t').append(one.getRank());
            for (Intent i : one.getIntents()) text.append('\t').append(Uri.encode(i.toUri(Intent.URI_INTENT_SCHEME)));
            text.append('\n');
        }
        File part = new File(file.getPath() + ".new");
        try {
            if (text.length() == 0) {
                Files.deleteIfExists(file.toPath());
                return;
            }
            Files.write(part.toPath(), text.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            System.err.println("engine: the shortcuts are not kept: " + e);
        }
    }

    static List<ShortcutInfo> kept(String app) {
        return kept(app, file(app), ShortcutInfo.FLAG_DYNAMIC);
    }

    private static List<ShortcutInfo> kept(String app, File file, int kind) {
        List<ShortcutInfo> result = new ArrayList<>();
        if (!file.isFile()) return result;
        Context of = of(app);
        if (of == null) return result;
        try {
            if (file.length() > MOST) throw new IOException(file.length() + " bytes");
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                String[] parts = line.split("\t", -1);
                ComponentName screen = parts.length < 6 ? null : ComponentName.unflattenFromString(parts[3]);
                if (screen == null) throw new IOException("a line of " + parts.length + " parts");
                List<Intent> opens = new ArrayList<>();
                for (int i = 5; i < parts.length; i++) opens.add(Intent.parseUri(Uri.decode(parts[i]), Intent.URI_INTENT_SCHEME));
                result.add(make(of, Uri.decode(parts[0]), Uri.decode(parts[1]), Uri.decode(parts[2]), screen, Integer.parseInt(parts[4]), opens, kind));
            }
        } catch (Exception e) {  // (the app can write anything there)
            System.err.println("engine: the kept shortcuts of " + app + " cannot be read: " + e);
        }
        return result;
    }

    // ---------------------------------------------------------------- those on the home screen
    private static File pins(String app) {
        return new File("/data/user_de/0/" + app, "engine_pins");
    }

    /** (An id can be anything, also a long address.)  One that fills its whole shape has another name than one that does not. */
    private static File picture(String app, String id, boolean full) {
        return new File(pins(app).getPath() + ".pictures", UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8)) + (full ? ".full" : ".png"));
    }

    static List<ShortcutInfo> pinned(String app) {
        List<ShortcutInfo> result = kept(app, pins(app), ShortcutInfo.FLAG_PINNED);
        for (ShortcutInfo one : result) {
            boolean full = picture(app, one.getId(), true).isFile();
            if (full || picture(app, one.getId(), false).isFile()) {
                one.addFlags(ShortcutInfo.FLAG_HAS_ICON_FILE | (full ? ShortcutInfo.FLAG_ADAPTIVE_BITMAP : 0));
            }
        }
        return result;
    }

    /** Puts one there, or changes it.  Its picture stays if it brings none. */
    static void pin(Context own, ShortcutInfo one) throws IOException {
        String app = one.getPackage();
        List<ShortcutInfo> all = pinned(app);
        int at = 0;
        while (at < all.size() && !all.get(at).getId().equals(one.getId())) at++;
        if (at < all.size()) all.set(at, one); else all.add(one);
        Drawable picture = one.getIcon() == null ? null : one.getIcon().loadDrawable(own);
        if (picture != null) {
            boolean full = picture instanceof AdaptiveIconDrawable;
            // Its parts are larger than what is seen of them, and are kept whole.
            float more = full ? 1 + 2 * AdaptiveIconDrawable.getExtraInsetFraction() : 1;
            int size = Math.round(Shortcuts.SIZE * Screen.sDensity / 160 * more);
            Bitmap drawn = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(drawn);
            Drawable[] parts = !full ? new Drawable[] {picture} : new Drawable[] {((AdaptiveIconDrawable) picture).getBackground(),
                    ((AdaptiveIconDrawable) picture).getForeground()};
            for (Drawable part : parts) {
                if (part == null) continue;
                part.setBounds(0, 0, size, size);
                part.draw(canvas);
            }
            File file = picture(app, one.getId(), full);
            Files.createDirectories(file.getParentFile().toPath());
            try (OutputStream out = Files.newOutputStream(file.toPath())) {
                if (!drawn.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException(file + " is not written");
            }
            Files.deleteIfExists(picture(app, one.getId(), !full).toPath());
        }
        keep(pins(app), all);
    }

    /** Only these stay. */
    static void pinOnly(String app, Collection<String> ids) {
        List<ShortcutInfo> all = pinned(app);
        for (ShortcutInfo one : all) {
            if (ids.contains(one.getId())) continue;
            picture(app, one.getId(), true).delete();
            picture(app, one.getId(), false).delete();
        }
        all.removeIf(one -> !ids.contains(one.getId()));
        keep(pins(app), all);
    }

    /** ILauncherApps: what the home screen asks.  Other apps hear that they are not the home screen, as on a phone. */
    static final class Host {
        List<UserHandle> getUserProfiles() {
            return List.of(UserHandle.of(0));
        }

        boolean hasShortcutHostPermission(String caller) {
            return Packages.sThis.mPackage.packageName.equals("engine.home");
        }

        private void check(String caller) {
            if (!hasShortcutHostPermission(caller)) throw new SecurityException("Caller can't access shortcut information");
        }

        private static List<ShortcutInfo> all(String app, int which) {
            List<ShortcutInfo> result = new ArrayList<>();
            if ((which & LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED) != 0) result.addAll(pinned(app));
            if ((which & LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST) != 0) result.addAll(fixed(app));
            if ((which & LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC) != 0) result.addAll(kept(app));
            return result;
        }

        ParceledListSlice getShortcuts(String caller, ShortcutQueryWrapper query, UserHandle user) {
            check(caller);
            List<ShortcutInfo> result = new ArrayList<>();
            if (query.getPackage() != null) result = all(query.getPackage(), query.getQueryFlags());
            else for (Installed app : Installed.all()) result.addAll(all(app.pkg.packageName, query.getQueryFlags()));
            result.removeIf(one -> query.getActivity() != null && !query.getActivity().equals(one.getActivity())
                    || query.getShortcutIds() != null && !query.getShortcutIds().contains(one.getId()));
            return new ParceledListSlice(result);
        }

        /** The home screen shows these of the app, and no others. */
        void pinShortcuts(String caller, String app, List<String> ids, UserHandle user) {
            check(caller);
            Main.step("pinned of " + app + ": " + ids.size());
            pinOnly(app, ids);
        }

        ParcelFileDescriptor getShortcutIconFd(String caller, String app, String id, int user) {
            check(caller);
            try {
                for (boolean full : new boolean[] {true, false}) {
                    File file = picture(app, id, full);
                    if (file.isFile()) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                }
            } catch (Exception e) {  // (gone in this moment)
                System.err.println("engine: the picture of a shortcut of " + app + ": " + e);
            }
            return null;
        }

        /** Of several screens the last one, which is what the person wants to see; the others would be behind it. */
        boolean startShortcut(IBinder token, String caller, String app, String feature, String id, Rect from, Bundle options, int user) {
            check(caller);
            for (ShortcutInfo one : all(app, LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED | LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC)) {
                if (!one.getId().equals(id)) continue;
                Intent[] opens = one.getIntents();
                Intent open = new Intent(opens[opens.length - 1]);
                open.setSelector(null);
                // An app says here what is opened, so it is opened by that app, and nothing else is.
                if (open.getComponent() == null) open.setPackage(app);
                else if (!open.getComponent().getPackageName().equals(app)) return false;
                Main.step("shortcut " + id + " of " + app);
                return Pick.app(app, open);
            }
            return false;
        }
    }
}
