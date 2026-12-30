// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.pm.SigningDetails;
import android.content.pm.parsing.result.ParseInput;
import android.content.pm.parsing.result.ParseResult;
import android.content.pm.parsing.result.ParseTypeImpl;
import android.os.Parcel;
import android.util.apk.ApkSignatureVerifier;

import com.android.internal.pm.parsing.PackageInfoCommonUtils;
import com.android.internal.pm.parsing.PackageParser2;
import com.android.internal.pm.parsing.pkg.ParsedPackage;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One app that is installed.  /data/app/<name>/current has the name of the folder
 * next to it with base.apk (and splits).  An update makes another folder, since
 * Windows does not let go of files that are in use.
 */
final class Installed {
    static final File APPS = new File("/data/app"), SYSTEM = new File("/system/app");
    private static final File CACHE = new File("/data/system/package_cache");
    private static final Map<String, Installed> sKnown = new HashMap<>();
    private static final java.util.Set<String> sUnread = new java.util.HashSet<>();  // the stamps of what is no app as it is

    final PackageParser.Package pkg;
    final ApplicationInfo app;
    final boolean system;
    final long time;
    private final String mStamp;

    /** Android itself is a package too: apps look at who signed it, and take words and pictures from it. */
    static final String PHONE = "android";
    private static final File PHONE_APK = new File("/system/framework/framework-res.apk");

    private Installed(File place, PackageParser.Package pkg, String stamp) {
        this.pkg = pkg;
        mStamp = stamp;
        system = place.getPath().startsWith("/system/");
        time = new File(pkg.baseCodePath).lastModified();
        app = pkg.applicationInfo;
        String name = app.packageName;
        app.sourceDir = app.publicSourceDir = pkg.baseCodePath;
        app.scanSourceDir = app.scanPublicSourceDir = pkg.codePath;
        app.splitSourceDirs = app.splitPublicSourceDirs = pkg.splitCodePaths;
        if (!name.equals(PHONE)) app.uid = user(name);
        app.dataDir = app.credentialProtectedDataDir = "/data/user/0/" + name;
        app.deviceProtectedDataDir = "/data/user_de/0/" + name;
        app.nativeLibraryDir = "/data/app-lib/" + name;
        app.primaryCpuAbi = "x86_64";
        for (String kind : new String[] {Processor.OWN, Processor.ARM64}) {
            File libraries = Packages.libraries(place, kind);
            if (system || !libraries.isDirectory()) continue;
            app.nativeLibraryDir = libraries.getPath();
            app.primaryCpuAbi = kind;
        }
        if (name.equals(PHONE)) {
            app.uid = android.os.Process.SYSTEM_UID;
            app.dataDir = app.credentialProtectedDataDir = app.deviceProtectedDataDir = "/data/system";
        }
        if (app.processName == null) app.processName = name;
        if (!name.equals(PHONE)) SharedCode.give(pkg, app);
        // Apps from before this permission was: the phone itself asks for them (Notices).
        String notices = "android.permission.POST_NOTIFICATIONS";
        if (app.targetSdkVersion < 33 && !pkg.requestedPermissions.contains(notices)) pkg.requestedPermissions.add(notices);
        if (system) app.flags |= ApplicationInfo.FLAG_SYSTEM;
        for (PackageParser.Activity a : (List<PackageParser.Activity>) pkg.activities) a.info.applicationInfo = app;
        for (PackageParser.Activity a : (List<PackageParser.Activity>) pkg.receivers) a.info.applicationInfo = app;
        for (PackageParser.Service a : (List<PackageParser.Service>) pkg.services) a.info.applicationInfo = app;
        for (PackageParser.Provider a : (List<PackageParser.Provider>) pkg.providers) a.info.applicationInfo = app;
    }

    // ---------------------------------------------------------------- which apps there are
    private static final File USERS = new File("/data/system/users.txt");
    private static final Map<String, Integer> sUsers = new java.util.HashMap<>();

    /** The number of the user that an app is.  The process outside of all boxes gives it, once and for all (runtime/phone.cc). */
    static int user(String name) {
        synchronized (sUsers) {
            Integer known = sUsers.get(name);
            if (known != null) return known;
            try {
                for (String line : Files.readAllLines(USERS.toPath())) {
                    int space = line.indexOf(' ');
                    if (space > 0) sUsers.put(line.substring(0, space), Integer.parseInt(line.substring(space + 1)));
                }
            } catch (java.nio.file.NoSuchFileException e) {
                // the first app of this phone
            } catch (IOException e) {
                throw new IllegalStateException("the numbers of apps cannot be read", e);
            }
            known = sUsers.get(name);
            if (known != null) return known;
            int given = Shell.user(name);
            // (On Linux nobody else is there: this process alone has to tell apps apart.)
            sUsers.put(name, given = given != 0 ? given : 10100 + sUsers.size());
            return given;
        }
    }

    /** The app with this name, or null. */
    static synchronized Installed get(String name) {
        if (name == null || !name.matches("[A-Za-z0-9_.]+") || name.startsWith(".")) return null;
        List<File> places = name.equals(Web.NAME) ? Web.places() : Arrays.asList(place(APPS, name), place(SYSTEM, name));
        for (File place : places) {
            if (place == null || !new File(place, "base.apk").isFile()) continue;
            Installed known = sKnown.get(name);
            String stamp = stamp(place);
            if (known != null && known.mStamp.equals(stamp)) return known;
            if (sUnread.contains(stamp)) continue;
            try {
                known = new Installed(place, cached(name, place, stamp), stamp);
            } catch (Exception e) {
                System.err.println("engine: " + place + ": " + e);
                sUnread.add(stamp);
                continue;
            }
            sKnown.put(name, known);
            return known;
        }
        return null;
    }

    /** Android itself.  (It is not among all(), whose parts are looked through for each intent.) */
    static synchronized Installed phone() {
        Installed known = sKnown.get(PHONE);
        if (known != null) return known;
        PackageInfo info = phone(PackageManager.GET_SIGNATURES);
        PackageParser.Package pkg = new PackageParser.Package(PHONE);
        pkg.applicationInfo = info.applicationInfo;
        pkg.baseCodePath = pkg.codePath = PHONE_APK.getPath();
        pkg.mVersionName = info.versionName;
        pkg.mVersionCode = info.versionCode;
        try {
            pkg.mSigningDetails = new PackageParser.SigningDetails(info.signatures, 3);
        } catch (Exception e) {
            throw new IllegalStateException(PHONE_APK.getPath(), e);
        }
        known = new Installed(PHONE_APK, pkg, "");
        sKnown.put(PHONE, known);
        return known;
    }

    /**
     * What Android's newer reader finds in its own APK.  (PackageParser, which the apps are read with, knows
     * the kinds of permissions up to Android 11 only, and those are all that apps may declare.)
     */
    static PackageInfo phone(long flags) {
        // Its own class is private to Android.
        android.content.Context context = android.app.ActivityThread.currentActivityThread().getSystemContext();
        PackageInfo info = context.getPackageManager().getPackageArchiveInfo(PHONE_APK.getPath(), PackageManager.PackageInfoFlags.of(flags));
        if (info == null) throw new IllegalStateException("no package in " + PHONE_APK);
        return info;
    }

    private static File place(File folder, String name) {
        File place = new File(folder, name);
        if (folder == SYSTEM) return place;
        try {
            return new File(place, new String(Files.readAllBytes(new File(place, "current").toPath())));
        } catch (IOException e) {
            return null;
        }
    }

    static Collection<Installed> all() {
        Map<String, Installed> result = new java.util.TreeMap<>();
        for (File folder : new File[] {APPS, SYSTEM}) {
            String[] names = folder.list();
            if (names == null) continue;
            for (String name : names) {
                Installed app = result.containsKey(name) ? null : get(name);
                if (app != null) result.put(name, app);
            }
        }
        return result.values();
    }

    /** Another number when read() finds more than it did, so that what was kept is read again. */
    private static final int READER = 2;

    /** Changes when the files of the app change. */
    private static String stamp(File place) {
        long sum = place.getPath().hashCode() + READER;
        File[] files = place.listFiles();
        for (File file : files == null ? new File[0] : files) {
            if (file.getName().equals("oat")) continue;  // it comes later (Faster)
            sum = sum * 31 + file.getName().hashCode();
            sum = sum * 31 + file.length();
            sum = sum * 31 + file.lastModified();
        }
        return Long.toHexString(sum);
    }

    /** Reading a manifest takes a while, so what was found in it is kept. */
    private static PackageParser.Package cached(String name, File place, String stamp) throws Exception {
        File cache = new File(CACHE, name + "-" + stamp);
        Parcel parcel = Parcel.obtain();
        try {
            if (cache.isFile()) {
                try {
                    byte[] data = Files.readAllBytes(cache.toPath());
                    parcel.unmarshall(data, 0, data.length);
                    parcel.setDataPosition(0);
                    return new PackageParser.Package(parcel);
                } catch (IOException | RuntimeException e) {
                    System.err.println("engine: " + cache + ": " + e);
                }
            }
            // The signature was checked when the app was installed.
            PackageParser.Package result = read(place, false);
            if (Shell.boxed()) return result;  // the home screen writes it, for all
            parcel.setDataSize(0);
            result.writeToParcel(parcel, 0);
            CACHE.mkdirs();
            File[] old = CACHE.listFiles((folder, file) -> file.startsWith(name + "-"));
            for (File file : old == null ? new File[0] : old) file.delete();
            File part = new File(CACHE, "." + name + android.os.Process.myPid());
            Files.write(part.toPath(), parcel.marshall());
            if (!part.renameTo(cache)) part.delete();
            return result;
        } finally {
            parcel.recycle();
        }
    }

    // ---------------------------------------------------------------- what is in an APK
    /** Reads an APK, or a folder of one with its splits. */
    static PackageParser.Package read(File place, boolean check) throws Exception {
        PackageParser.Package result = new PackageParser().parsePackage(place, 0);
        complete(result, place);
        sign(result, result.baseCodePath, check);
        if (result.splitCodePaths != null) for (String split : result.splitCodePaths) sign(result, split, check);
        return result;
    }

    /**
     * PackageParser stays as it was in Android 11.  What a manifest may say since then is told by the reader that
     * Android itself uses, and an app that this one refuses is refused here too.
     */
    private static void complete(PackageParser.Package app, File place) throws Exception {
        PackageParser2 reader = new PackageParser2(null, null, null, new PackageParser2.Callback() {
            @Override public boolean hasFeature(String name) {
                return Packages.features().stream().anyMatch(one -> name.equals(one.name));
            }

            @Override public Set getHiddenApiWhitelistedApps() {
                return Set.of();
            }

            @Override public Set getInstallConstraintsAllowlist() {
                return Set.of();
            }

            @Override public boolean isChangeEnabled(long change, ApplicationInfo of) {
                return false;  // as PackageManager.getPackageArchiveInfo has it
            }
        });
        PackageInfo found;
        try {
            ParsedPackage all = reader.parsePackage(place, 0, false);
            all.hideAsFinal();
            found = PackageInfoCommonUtils.generate(all, PackageManager.GET_ACTIVITIES | PackageManager.GET_RECEIVERS
                    | PackageManager.GET_SERVICES | PackageManager.GET_PROVIDERS | PackageManager.MATCH_DIRECT_BOOT_AWARE
                    | PackageManager.MATCH_DIRECT_BOOT_UNAWARE, 0);
        } finally {
            reader.close();
        }
        ApplicationInfo own = app.applicationInfo, from = found.applicationInfo;
        own.privateFlags |= from.privateFlags;
        own.privateFlagsExt |= from.privateFlagsExt;
        own.setLocaleConfigRes(from.getLocaleConfigRes());
        own.dataExtractionRulesRes = from.dataExtractionRulesRes;
        own.crossProfile = from.crossProfile;
        own.allowCrossUidActivitySwitchFromBelow = from.allowCrossUidActivitySwitchFromBelow;
        own.setKnownActivityEmbeddingCerts(from.getKnownActivityEmbeddingCerts());
        Map<String, ComponentInfo> parts = new HashMap<>();
        for (ComponentInfo[] some : new ComponentInfo[][] {found.activities, found.receivers, found.services, found.providers}) {
            if (some != null) for (ComponentInfo one : some) parts.put(one.name, one);
        }
        List<ComponentInfo> known = new ArrayList<>();
        for (PackageParser.Activity a : (List<PackageParser.Activity>) app.activities) known.add(a.info);
        for (PackageParser.Activity a : (List<PackageParser.Activity>) app.receivers) known.add(a.info);
        for (PackageParser.Service a : (List<PackageParser.Service>) app.services) known.add(a.info);
        for (PackageParser.Provider a : (List<PackageParser.Provider>) app.providers) known.add(a.info);
        for (ComponentInfo part : known) {
            ComponentInfo newer = parts.get(part.name);
            if (newer == null) continue;  // (this reader leaves it out)
            part.attributionTags = newer.attributionTags;
            if (part instanceof ActivityInfo && newer instanceof ActivityInfo) {
                ActivityInfo to = (ActivityInfo) part, of = (ActivityInfo) newer;
                to.privateFlags |= of.privateFlags;
                to.requiredDisplayCategory = of.requiredDisplayCategory;
                to.requireContentUriPermissionFromCaller = of.requireContentUriPermissionFromCaller;
                to.setKnownActivityEmbeddingCerts(of.getKnownActivityEmbeddingCerts());
            } else if (part instanceof ServiceInfo && newer instanceof ServiceInfo) {
                ((ServiceInfo) part).flags |= ((ServiceInfo) newer).flags;
            } else if (part instanceof ProviderInfo && newer instanceof ProviderInfo) {
                ((ProviderInfo) part).flags |= ((ProviderInfo) newer).flags;
            }
        }
    }

    /**
     * Finds who signed an APK.  With `check`, also that every byte of it is what
     * they signed.  Scheme 4 is for file systems that check files as they are
     * read, which Windows has not.
     */
    private static void sign(PackageParser.Package app, String apk, boolean check) throws Exception {
        ParseResult result = (ParseResult) Native.call(Native.method(ApkSignatureVerifier.class,
                "verifyV3AndBelowSignatures", ParseInput.class, String.class, int.class, boolean.class), null,
                ParseTypeImpl.forDefaultParsing(), apk, ApkSignatureVerifier
                        .getMinimumSignatureSchemeVersionForTargetSdk(app.applicationInfo.targetSdkVersion), check);
        if (result.isError()) {
            throw new Refused(PackageManager.INSTALL_PARSE_FAILED_NO_CERTIFICATES, result.getErrorMessage());
        }
        SigningDetails found = ((ApkSignatureVerifier.SigningDetailsWithDigests) result.getResult()).signingDetails;
        if (!apk.equals(app.baseCodePath)) {
            if (same(app.mSigningDetails.signatures, found.getSignatures())) return;
            throw new Refused(PackageManager.INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES,
                    "parts of the app are signed by others");
        }
        app.mSigningDetails = new PackageParser.SigningDetails(found.getSignatures(),
                found.getSignatureSchemeVersion(), found.getPublicKeys(), found.getPastSigningCertificates());
    }

    static boolean same(Signature[] a, Signature[] b) {
        return a != null && b != null && a.length == b.length
                && new java.util.HashSet<>(Arrays.asList(a)).equals(new java.util.HashSet<>(Arrays.asList(b)));
    }

    /** An app that cannot be installed.  The code is one of PackageManager.INSTALL_... */
    static final class Refused extends Exception {
        final int code;

        Refused(int code, String text) {
            super(text);
            this.code = code;
        }
    }

    List<String> files() {
        List<String> result = new ArrayList<>(List.of(pkg.baseCodePath));
        if (pkg.splitCodePaths != null) result.addAll(Arrays.asList(pkg.splitCodePaths));
        return result;
    }
}
