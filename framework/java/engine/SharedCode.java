// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageParser;
import android.content.pm.SharedLibraryInfo;
import android.content.pm.VersionedPackage;
import android.os.Build;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.StringReader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The libraries of the phone that an app has beside its own code: those that its manifest asks for, and those that
 * were a part of Android itself when the app was made.  Android's server does this (SystemConfig reads which there
 * are, PackageBackwardCompatibility adds the old ones); the class loader of the app then takes them from here.
 */
final class SharedCode {
    private static final String HTTP = "org.apache.http.legacy", TEST = "android.test.base", MOCK = "android.test.mock",
            RUNNER = "android.test.runner";
    /** They became a part of Android, or, the hidl ones, are for its own apps. */
    private static final List<String> GONE = List.of("android.net.ipsec.ike", "com.google.android.maps",
            "android.hidl.base-V1.0-java", "android.hidl.manager-V1.0-java");

    private static final class Library {
        String name, file, before;
        String[] needs;
        /** Android itself has it now. */
        boolean inside;
    }

    private static Map<String, Library> sAll;

    private static synchronized Map<String, Library> all() {
        if (sAll != null) return sAll;
        Map<String, Library> all = new LinkedHashMap<>();
        read(new File("/system/etc/permissions"), all);
        File[] parts = new File("/apex").listFiles();
        if (parts != null) for (File part : parts) if (!part.getName().contains("@")) read(new File(part, "etc/permissions"), all);
        return sAll = all;
    }

    private static void read(File folder, Map<String, Library> all) {
        File[] files = folder.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (!file.getName().endsWith(".xml")) continue;
            try {
                String text = Files.readString(file.toPath());
                if (!text.contains("library")) continue;  // (most are about something else, and long)
                XmlPullParser xml = Xml.newPullParser();
                xml.setInput(new StringReader(text));
                for (int event; (event = xml.next()) != XmlPullParser.END_DOCUMENT;) {
                    if (event != XmlPullParser.START_TAG || !xml.getName().equals("library") && !xml.getName().equals("apex-library")) continue;
                    Library one = new Library();
                    one.name = xml.getAttributeValue(null, "name");
                    one.file = xml.getAttributeValue(null, "file");
                    String needs = xml.getAttributeValue(null, "dependency"), since = xml.getAttributeValue(null, "on-bootclasspath-since"),
                            least = xml.getAttributeValue(null, "min-device-sdk"), most = xml.getAttributeValue(null, "max-device-sdk");
                    one.before = xml.getAttributeValue(null, "on-bootclasspath-before");
                    one.needs = needs == null ? new String[0] : needs.split(":");
                    one.inside = since != null && reached(since) || one.before != null && !reached(one.before);
                    if (one.name == null || one.file == null || !new File(one.file).exists()) continue;
                    if (least != null && !reached(least) || most != null && !future(most) && Build.VERSION.SDK_INT > Integer.parseInt(most)) continue;
                    all.put(one.name, one);
                }
            } catch (Exception e) {
                System.err.println("engine: " + file + ": " + e);
            }
        }
    }

    /** Whether this Android is that version or a later one.  (A letter stands for one that is not out yet.) */
    private static boolean reached(String version) {
        return !future(version) && Build.VERSION.SDK_INT >= Integer.parseInt(version);
    }

    private static boolean future(String version) {
        return Character.isUpperCase(version.charAt(0));
    }

    /** What apps can ask for, each with its file. */
    static Map<String, String> names() {
        Map<String, String> names = new LinkedHashMap<>();
        for (Library one : all().values()) names.put(one.name, one.file);
        return names;
    }

    static List<SharedLibraryInfo> infos() {
        List<SharedLibraryInfo> infos = new ArrayList<>();
        for (Library one : all().values()) infos.add(info(one, new LinkedHashSet<>()));
        return infos;
    }

    /** Gives the app its libraries. */
    static void give(PackageParser.Package pkg, ApplicationInfo app) {
        Set<String> files = new LinkedHashSet<>();
        List<SharedLibraryInfo> infos = new ArrayList<>();
        for (String name : wanted(pkg, app)) {
            Library one = all().get(name);
            if (one != null) infos.add(info(one, files));
        }
        app.sharedLibraryInfos = infos.isEmpty() ? null : infos;
        app.sharedLibraryFiles = files.isEmpty() ? null : files.toArray(new String[0]);
    }

    /** What the app says that it cannot be without, and is not here.  (Android refuses such an app.) */
    static List<String> missing(PackageParser.Package pkg) {
        List<String> missing = new ArrayList<>();
        if (pkg.usesLibraries != null) for (String name : (List<String>) pkg.usesLibraries) {
            if (!all().containsKey(name) && !GONE.contains(name)) missing.add(name);
        }
        return missing;
    }

    private static List<String> wanted(PackageParser.Package pkg, ApplicationInfo app) {
        List<String> names = new ArrayList<>();
        if (pkg.usesLibraries != null) names.addAll(pkg.usesLibraries);
        if (pkg.usesOptionalLibraries != null) names.addAll(pkg.usesOptionalLibraries);
        names.removeAll(GONE);
        if (app.targetSdkVersion < Build.VERSION_CODES.P) first(names, HTTP);
        if (names.contains(RUNNER)) first(names, MOCK);
        if (app.targetSdkVersion <= Build.VERSION_CODES.Q || names.contains(RUNNER)) first(names, TEST);
        for (Library one : all().values()) {
            if (one.before != null && reached(one.before) && app.targetSdkVersion < Integer.parseInt(one.before)) first(names, one.name);
            if (one.inside) names.remove(one.name);
        }
        if (System.getProperty("java.boot.class.path", "").contains("/" + TEST + ".jar")) names.remove(TEST);
        return names;
    }

    private static void first(List<String> names, String name) {
        if (!names.contains(name)) names.add(0, name);
    }

    private static SharedLibraryInfo info(Library one, Set<String> files) {
        SharedLibraryInfo info = new SharedLibraryInfo(one.file, null, null, one.name, SharedLibraryInfo.VERSION_UNDEFINED,
                SharedLibraryInfo.TYPE_BUILTIN, new VersionedPackage(Installed.PHONE, 0L), null, null, false);
        files.add(one.file);
        for (String need : one.needs) {
            Library other = all().get(need);
            if (other != null) info.addDependency(info(other, files));
        }
        return info;
    }

    private SharedCode() {}
}
