// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.LocaleList;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** ILocaleManager: the language of the phone, and another one that an app may have for itself. */
final class Languages {
    /** With the data of the app, so that it goes when they go. */
    private static File file(String app) {
        android.content.pm.ApplicationInfo info = app.equals(Packages.sThis.mApp.packageName) ? Packages.sThis.mApp : Packages.sThis.getApplicationInfo(app, 0, 0);
        if (info == null) throw new IllegalArgumentException("there is no app " + app);
        return new File(info.deviceProtectedDataDir, "engine_languages");
    }

    private static LocaleList read(String app) {
        try {
            File file = file(app);
            return LocaleList.forLanguageTags(file.exists() ? Files.readString(file.toPath()) : "");
        } catch (IOException e) {
            System.err.println("engine: the languages of " + app + " were not read: " + e);
            return LocaleList.getEmptyLocaleList();
        }
    }

    private static LocaleList sOwn;

    static synchronized LocaleList own() {
        if (sOwn != null) return sOwn;
        if (Packages.sThis == null) return LocaleList.getEmptyLocaleList();  // (so early that no app is there yet)
        return sOwn = read(Packages.sThis.mApp.packageName);
    }

    /** The person may have chosen another one in the settings. */
    static synchronized LocaleList again() {
        sOwn = null;
        return own();
    }

    static LocaleList system() {
        return LocaleList.forLanguageTags(Main.sLocale);
    }

    /** What the app shows: first in its own languages, then in that of the phone. */
    static LocaleList all() {
        Set<Locale> all = new LinkedHashSet<>();
        for (LocaleList list : new LocaleList[] {own(), system()}) for (int i = 0; i < list.size(); i++) all.add(list.get(i));
        return new LocaleList(all.toArray(new Locale[0]));
    }

    /** Only the settings may ask and choose for others. */
    private static boolean isOwn(String app) {
        if (Packages.sThis.mApp.packageName.equals(app)) return true;
        if ((Packages.sThis.mApp.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) return false;
        throw new SecurityException("the languages of " + app + " are its own");
    }

    void setApplicationLocales(String app, int user, LocaleList languages, boolean delegate) throws IOException {
        boolean own = isOwn(app);
        synchronized (Languages.class) {
            if (languages.equals(own ? own() : read(app))) return;
            File file = file(app), part = new File(file.getPath() + "." + android.os.Process.myPid());
            file.getParentFile().mkdirs();
            Files.write(part.toPath(), languages.toLanguageTags().getBytes(StandardCharsets.UTF_8));
            if (!part.renameTo(file)) throw new IOException("cannot write " + file);
            if (!own) {
                Shell.changed();
                return;
            }
            sOwn = languages;
        }
        Activities.configure();
    }

    LocaleList getApplicationLocales(String app, int user) {
        return isOwn(app) ? own() : read(app);
    }

    LocaleList getSystemLocales() {
        return system();
    }
}
