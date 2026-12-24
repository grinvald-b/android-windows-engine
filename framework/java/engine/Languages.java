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
    private static File file() {
        return new File(Packages.sThis.mApp.deviceProtectedDataDir, "engine_languages");
    }

    private static LocaleList sOwn;

    static synchronized LocaleList own() {
        if (sOwn != null) return sOwn;
        if (Packages.sThis == null) return LocaleList.getEmptyLocaleList();  // (so early that no app is there yet)
        String tags = "";
        try {
            if (file().exists()) tags = Files.readString(file().toPath());
        } catch (IOException e) {
            System.err.println("engine: the languages of the app were not read: " + e);
        }
        return sOwn = LocaleList.forLanguageTags(tags);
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

    private static void check(String app) {
        if (!Packages.sThis.mApp.packageName.equals(app)) throw new SecurityException("the languages of " + app + " are its own");
    }

    void setApplicationLocales(String app, int user, LocaleList languages, boolean delegate) throws IOException {
        check(app);
        synchronized (Languages.class) {
            if (languages.equals(own())) return;
            File file = file(), part = new File(file.getPath() + "." + android.os.Process.myPid());
            file.getParentFile().mkdirs();
            Files.write(part.toPath(), languages.toLanguageTags().getBytes(StandardCharsets.UTF_8));
            if (!part.renameTo(file)) throw new IOException("cannot write " + file);
            sOwn = languages;
        }
        Activities.configure();
    }

    LocaleList getApplicationLocales(String app, int user) {
        check(app);
        return own();
    }

    LocaleList getSystemLocales() {
        return system();
    }
}
