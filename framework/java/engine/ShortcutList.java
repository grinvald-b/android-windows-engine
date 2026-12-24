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
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.UserHandle;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * What a long press on the icon of an app shows: the shortcuts that are in its file, and those that it gave while it was open.
 *
 * The app keeps the second kind in its own folder, and the home screen reads them there.  Of an intent only what its
 * text can say is kept, and no pictures are, as the home screen shows words.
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
        StringBuilder text = new StringBuilder();
        for (ShortcutInfo one : all) {
            if (one.getShortLabel() == null || one.getIntents() == null) continue;
            text.append(Uri.encode(one.getId())).append('\t').append(Uri.encode(one.getShortLabel().toString())).append('\t')
                    .append(one.getLongLabel() == null ? "" : Uri.encode(one.getLongLabel().toString())).append('\t')
                    .append(one.getActivity().flattenToString()).append('\t').append(one.getRank());
            for (Intent i : one.getIntents()) text.append('\t').append(Uri.encode(i.toUri(Intent.URI_INTENT_SCHEME)));
            text.append('\n');
        }
        File file = file(app), part = new File(file.getPath() + ".new");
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
        List<ShortcutInfo> result = new ArrayList<>();
        File file = file(app);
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
                result.add(make(of, Uri.decode(parts[0]), Uri.decode(parts[1]), Uri.decode(parts[2]), screen, Integer.parseInt(parts[4]), opens,
                        ShortcutInfo.FLAG_DYNAMIC));
            }
        } catch (Exception e) {  // (the app can write anything there)
            System.err.println("engine: the kept shortcuts of " + app + " cannot be read: " + e);
        }
        return result;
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
            if ((which & LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST) != 0) result.addAll(fixed(app));
            if ((which & LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC) != 0) result.addAll(kept(app));
            return result;
        }

        ParceledListSlice getShortcuts(String caller, ShortcutQueryWrapper query, UserHandle user) {
            check(caller);
            if (query.getPackage() == null) throw new IllegalArgumentException("of which app?");
            List<ShortcutInfo> result = all(query.getPackage(), query.getQueryFlags());
            result.removeIf(one -> query.getActivity() != null && !query.getActivity().equals(one.getActivity())
                    || query.getShortcutIds() != null && !query.getShortcutIds().contains(one.getId()));
            return new ParceledListSlice(result);
        }

        /** Of several screens the last one, which is what the person wants to see; the others would be behind it. */
        boolean startShortcut(IBinder token, String caller, String app, String feature, String id, Rect from, Bundle options, int user) {
            check(caller);
            for (ShortcutInfo one : all(app, LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST | LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC)) {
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
