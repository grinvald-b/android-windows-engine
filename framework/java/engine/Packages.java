// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.ParceledListSlice;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.SigningDetails;
import android.content.pm.parsing.result.ParseInput;
import android.content.pm.parsing.result.ParseResult;
import android.content.pm.parsing.result.ParseTypeImpl;
import android.content.pm.pkg.FrameworkPackageUserState;
import android.util.apk.ApkSignatureVerifier;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** The package manager.  One app runs here, and it can see the others that are installed. */
final class Packages {
    private static final int EVERYTHING = PackageManager.GET_META_DATA
            | PackageManager.GET_SHARED_LIBRARY_FILES | PackageManager.MATCH_DISABLED_COMPONENTS;
    /** What this phone has.  Hardware that is not here must not be named. */
    private static final Set<String> sFeatures = Set.of(PackageManager.FEATURE_TOUCHSCREEN,
            PackageManager.FEATURE_FAKETOUCH, PackageManager.FEATURE_SCREEN_PORTRAIT,
            PackageManager.FEATURE_SCREEN_LANDSCAPE, PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT,
            PackageManager.FEATURE_WEBVIEW, PackageManager.FEATURE_WIFI, PackageManager.FEATURE_AUDIO_OUTPUT,
            PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_SECURE_LOCK_SCREEN, PackageManager.FEATURE_PRINTING,
            PackageManager.FEATURE_APP_WIDGETS, PackageManager.FEATURE_PICTURE_IN_PICTURE);
    final PackageParser.Package mPackage;
    private final Installed mMain;
    static Packages sThis;
    final ApplicationInfo mApp;

    Packages(Installed main) throws Exception {
        mPackage = main.pkg;
        sThis = this;
        ApplicationInfo app = mPackage.applicationInfo;
        app.uid = Main.UID;
        prepare(main);
        mMain = main;
        mApp = getApplicationInfo(app.packageName, EVERYTHING, 0);
        File kept = Shell.own(PARTS);
        if (kept.exists()) {
            for (String line : Files.readAllLines(kept.toPath())) {
                int space = line.lastIndexOf(' ');
                if (space > 0) mSwitched.put(line.substring(0, space), Integer.parseInt(line.substring(space + 1)));
            }
        }
    }

    /** What an app needs before its code runs in this process. */
    static void prepare(Installed main) throws IOException {
        ApplicationInfo app = main.app;
        String kind = Processor.of(main.files());
        app.primaryCpuAbi = kind != null ? kind : Processor.OWN;
        for (String dir : new String[] {app.dataDir, app.deviceProtectedDataDir}) new File(dir).mkdirs();
        File libraries = libraries(new File(main.pkg.codePath), app.primaryCpuAbi);
        if (libraries.isDirectory()) {  // (complete, or this version would not be the one in use)
            app.nativeLibraryDir = libraries.getPath();
        } else {
            // A part of the system, an app that an older engine installed, or one that was installed for the other
            // processor: a folder that the app itself may change.
            // (The name of the folder tells ART that a translator is needed.)
            app.nativeLibraryDir = "/data/app-lib/" + app.packageName + (Processor.ARM64.equals(kind) ? "/lib/arm64" : "");
            new File(app.nativeLibraryDir).mkdirs();
            for (String file : main.files()) unpackLibraries(new File(file), new File(app.nativeLibraryDir), app.primaryCpuAbi);
        }
        if (!Screen.accelerated()) {  // draw in memory
            app.flags &= ~ApplicationInfo.FLAG_HARDWARE_ACCELERATED;
            for (PackageParser.Activity a : (List<PackageParser.Activity>) main.pkg.activities) {
                a.info.flags &= ~ActivityInfo.FLAG_HARDWARE_ACCELERATED;
            }
        }
    }

    /** The app that runs here, or another one that is installed, or null. */
    private Installed get(String name) {
        if (mPackage.packageName.equals(name)) return mMain;
        if (Installed.PHONE.equals(name)) return Installed.phone();
        return Installed.get(name);
    }

    /** The folder of the libraries in that of a version, as in Android.  (Its name tells ART that a translator is needed.) */
    static File libraries(File version, String kind) {
        return new File(version, Processor.ARM64.equals(kind) ? "lib/arm64" : "lib/x86_64");
    }

    /** Unpacks the libraries of a version that nobody uses yet.  What cannot be unpacked is not installed. */
    static void unpack(File version, List<String> files) throws IOException {
        String kind = Processor.of(files);
        if (kind == null) kind = Processor.OWN;
        File folder = libraries(version, kind);
        if (!folder.mkdirs()) throw new IOException("cannot make " + folder);
        for (String file : files) unpackLibraries(new File(file), folder, kind);
        File[] all = folder.listFiles();
        if (all == null) throw new IOException("cannot read " + folder);
        for (File one : all) Durable.sync(one);
        Durable.sync(folder);
        Durable.sync(folder.getParentFile());
    }

    /** Libraries that are packed in the APK, and cannot be used from inside it. */
    private static void unpackLibraries(File apk, File folder, String kind) throws IOException {
        String place = "lib/" + kind + "/";
        try (ZipFile zip = new ZipFile(apk)) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                String name = entry.getName();
                if (!name.startsWith(place) || !name.endsWith(".so") || name.indexOf('/', place.length()) >= 0
                        || entry.getMethod() == ZipEntry.STORED && !kind.equals(Processor.ARM64)) continue;
                File to = new File(folder, name.substring(place.length()));
                if (to.length() == entry.getSize() && to.lastModified() >= apk.lastModified()) continue;
                java.util.zip.CheckedInputStream in = new java.util.zip.CheckedInputStream(zip.getInputStream(entry), new java.util.zip.CRC32());
                try (in) {
                    Files.copy(in, to.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (java.util.zip.ZipException e) {  // (what is damaged cannot be unpacked, or gives something else: below)
                    throw new IOException(name + " is damaged in " + apk, e);
                }
                if (to.length() != entry.getSize() || in.getChecksum().getValue() != entry.getCrc()) throw new IOException(name + " is damaged in " + apk);
                to.setReadable(true, false);
                to.setExecutable(true, false);  // (some are programs)
            }
        }
    }

    static List<FeatureInfo> features() {
        List<FeatureInfo> result = new ArrayList<>();
        List<String> names = new ArrayList<>(sFeatures);
        names.addAll(Cameras.features());
        names.addAll(Places.FEATURES);
        names.addAll(Who.features());
        for (String name : names) {
            FeatureInfo feature = new FeatureInfo();
            feature.name = name;
            result.add(feature);
        }
        return result;
    }

    /** The activity that the home screen opens. */
    ActivityInfo launcher() {
        List<ResolveInfo> found = find(ACTIVITY, new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(mPackage.packageName), null, 0);
        return found.isEmpty() ? null : found.get(0).activityInfo;
    }

    List<ProviderInfo> providers() {
        return providers(mMain);
    }

    List<ProviderInfo> providers(Installed app) {
        List<ProviderInfo> result = new ArrayList<>();
        for (PackageParser.Provider p : (List<PackageParser.Provider>) app.pkg.providers) {
            if (enabled(p, p.info.enabled)) result.add((ProviderInfo) info(PROVIDER, p, EVERYTHING));
        }
        return result;
    }

    // ---------------------------------------------------------------- the parts of the app
    static final int ACTIVITY = 0, RECEIVER = 1, SERVICE = 2, PROVIDER = 3;
    private static final String PARTS = "parts.txt";
    /** Parts that the app itself switched on or off.  The system keeps that: what listens for the start of the phone is often one of them. */
    private final Map<String, Integer> mSwitched = new HashMap<>();

    private static List<? extends PackageParser.Component> parts(Installed app, int kind) {
        switch (kind) {
            case ACTIVITY: return app.pkg.activities;
            case RECEIVER: return app.pkg.receivers;
            case SERVICE: return app.pkg.services;
            default: return app.pkg.providers;
        }
    }

    private Object info(int kind, PackageParser.Component part, long flags) {
        int all = (int) flags | EVERYTHING;
        switch (kind) {
            case ACTIVITY:
            case RECEIVER:
                return PackageParser.generateActivityInfo((PackageParser.Activity) part, all,
                        FrameworkPackageUserState.DEFAULT, 0);
            case SERVICE:
                return PackageParser.generateServiceInfo((PackageParser.Service) part, all,
                        FrameworkPackageUserState.DEFAULT, 0);
            default:
                return PackageParser.generateProviderInfo((PackageParser.Provider) part, all,
                        FrameworkPackageUserState.DEFAULT, 0);
        }
    }

    private static ComponentInfo component(PackageParser.Component part) {
        if (part instanceof PackageParser.Activity) return ((PackageParser.Activity) part).info;
        if (part instanceof PackageParser.Service) return ((PackageParser.Service) part).info;
        return ((PackageParser.Provider) part).info;
    }

    private synchronized boolean enabled(PackageParser.Component part, boolean manifest) {
        int state = mSwitched.getOrDefault(part.className, 0);
        return state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ? manifest
                : state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    private Object part(int kind, ComponentName name, long flags) {
        Installed app = name == null ? null : get(name.getPackageName());
        if (app == null) return null;
        for (PackageParser.Component part : parts(app, kind)) {
            if (part.className.equals(name.getClassName())) return info(kind, part, flags);
        }
        return null;
    }

    /**
     * The parts that an intent means, the best first and those of this app before
     * others.  Other apps are processes of their own: only their screens are here.
     */
    /** Android itself asks, which may use all parts of apps. */
    static final long SYSTEM = 1L << 62;

    List<ResolveInfo> find(int kind, Intent intent, String type, long flags) {
        List<ResolveInfo> result = new ArrayList<>();
        Intent wanted = intent.getSelector() == null ? intent : intent.getSelector();
        ComponentName name = wanted.getComponent();
        String only = name != null ? name.getPackageName() : wanted.getPackage();
        if (kind == SERVICE && Speech.means(wanted)) result.add(Speech.found());
        if (kind == SERVICE && Certificates.means(wanted)) result.add(Certificates.found());
        if (kind == SERVICE && Tabs.means(wanted) && Tabs.found() != null) result.add(Tabs.found());
        if (only == null || only.equals(mPackage.packageName)) find(mMain, kind, wanted, name, type, flags, result);
        if (mPackage.packageName.equals(only)) return result;
        for (Installed guest : Guests.all()) {
            if (only != null && !only.equals(guest.app.packageName)) continue;
            List<ResolveInfo> more = new ArrayList<>();
            find(guest, kind, wanted, name, type, flags, more);
            result.addAll(more);
        }
        // The home screen shows what apps offer to the phone itself: a live wallpaper, a keyboard, a reader of notifications, also
        // where only the system may use it.  (Other apps reach no services but their own and those above, so they are told of no others.)
        if (kind == SERVICE && only == null && mPackage.packageName.equals("engine.home")) {
            for (Installed app : Installed.all()) {
                if (app.app.packageName.equals(mPackage.packageName) || Guests.has(app.app.packageName)) continue;
                List<ResolveInfo> more = new ArrayList<>();
                find(app, kind, wanted, name, type, flags | SYSTEM, more);
                result.addAll(more);
            }
        }
        if (kind != ACTIVITY) return result;
        List<ResolveInfo> others = new ArrayList<>();
        for (Installed app : only == null ? Installed.all() : java.util.Collections.singleton(get(only))) {
            if (app == null || app.app.packageName.equals(mPackage.packageName)
                    || Guests.has(app.app.packageName)) continue;
            List<ResolveInfo> more = new ArrayList<>();
            find(app, kind, wanted, name, type, flags, more);
            others.addAll(more);
        }
        // Whoever names more of the address is better: an app for one site, before the browsers for all of them.  Of the
        // browsers the one that the person chose.  (What an app says of its own priority counts only in itself.)
        // (For an app of one site both have to say so, the site or the person too: Links.java.)
        if (Links.means(wanted) && (flags & PackageManager.MATCH_ALL) == 0) {
            others.removeIf(r -> r.filter != null && r.filter.countDataAuthorities() > 0 && !Links.opens(r.activityInfo.packageName, wanted.getData().getHost()));
        }
        String browser = browser();
        others.sort((a, b) -> a.match != b.match ? b.match - a.match
                : Boolean.compare(browser.equals(b.activityInfo.packageName), browser.equals(a.activityInfo.packageName)));
        result.addAll(others);
        // (An app is asked first about what it can do itself.  But the app of a site is before a browser also when the browser asks.)
        if (Links.means(wanted)) result.sort((a, b) -> b.match - a.match);
        if (Rings.means(wanted)) result.add(0, Rings.found());
        if (result.isEmpty() && only == null && Pick.chooses(wanted.getAction())) result.add(windows());
        return result;
    }

    /** Where links open: our browser, until the person chooses another in the settings. */
    private static String browser() {
        String chosen = Store.get("global", "engine_links");
        return chosen == null || chosen.equals("phone") || chosen.equals("windows") || Installed.get(chosen) == null ? "engine.browser" : chosen;
    }

    /** A file is chosen in a window of Windows, but apps look first whether something can do it. */
    private static ResolveInfo windows() {
        ResolveInfo found = new ResolveInfo();
        ActivityInfo info = found.activityInfo = new ActivityInfo();
        info.packageName = "engine.home";
        info.name = "engine.home.PickActivity";
        info.exported = info.enabled = true;
        info.nonLocalizedLabel = "Windows";
        info.applicationInfo = Installed.get("engine.home") == null ? sThis.mApp : Installed.get("engine.home").app;
        found.match = android.content.IntentFilter.MATCH_CATEGORY_TYPE;
        found.isDefault = true;
        return found;
    }

    /** The other apps that want to hear this also while they are closed. */
    List<String> listeners(Intent intent) {
        List<String> result = new ArrayList<>();
        for (Installed app : Installed.all()) {
            if (app.app.packageName.equals(mPackage.packageName)) continue;
            List<ResolveInfo> found = new ArrayList<>();
            find(app, RECEIVER, intent, null, null, 0, found);
            if (!found.isEmpty()) result.add(app.app.packageName);
        }
        return result;
    }

    private void find(Installed app, int kind, Intent wanted, ComponentName name, String type, long flags,
            List<ResolveInfo> result) {
        boolean own = app == mMain;
        for (PackageParser.Component part : parts(app, kind)) {
            ComponentInfo base = component(part);
            boolean off = own ? !enabled(part, base.enabled) : !base.enabled;
            if (!own && !base.exported && (flags & SYSTEM) == 0) continue;
            if (off && (flags & PackageManager.MATCH_DISABLED_COMPONENTS) == 0) continue;
            ResolveInfo found = null;
            if (name != null) {
                if (!name.getClassName().equals(part.className)) continue;
                found = new ResolveInfo();
            } else {
                for (PackageParser.IntentInfo filter : (List<PackageParser.IntentInfo>) part.intents) {
                    if ((flags & PackageManager.MATCH_DEFAULT_ONLY) != 0
                            && !filter.hasCategory(Intent.CATEGORY_DEFAULT)) continue;
                    int match = filter.match(wanted.getAction(), type, wanted.getScheme(), wanted.getData(),
                            wanted.getCategories(), "engine");
                    if (match < 0 || found != null && found.match >= match) continue;
                    found = new ResolveInfo();
                    found.match = match;
                    found.priority = filter.getPriority();
                    found.filter = filter;
                    found.isDefault = filter.hasCategory(Intent.CATEGORY_DEFAULT);
                    found.labelRes = filter.labelRes;
                    found.nonLocalizedLabel = filter.nonLocalizedLabel;
                    found.icon = filter.icon;
                }
            }
            if (found == null) continue;
            Object info = info(kind, part, flags);
            if (info instanceof ActivityInfo) found.activityInfo = (ActivityInfo) info;
            if (info instanceof ServiceInfo) found.serviceInfo = (ServiceInfo) info;
            if (info instanceof ProviderInfo) found.providerInfo = (ProviderInfo) info;
            result.add(found);
        }
        result.sort((a, b) -> a.priority != b.priority ? b.priority - a.priority : b.match - a.match);
    }

    ResolveInfo first(int kind, Intent intent, String type, long flags) {
        List<ResolveInfo> found = find(kind, intent, type, flags);
        return found.isEmpty() ? null : found.get(0);
    }

    // What follows are methods of IPackageManager.

    ApplicationInfo getApplicationInfo(String name, long flags, int user) {
        Installed app = get(name);
        return app == null ? null : PackageParser.generateApplicationInfo(app.pkg, (int) flags | EVERYTHING,
                FrameworkPackageUserState.DEFAULT, 0);
    }

    PackageInfo getPackageInfo(String name, long flags, int user) {
        Installed app = get(name);
        // The phone is unlocked.  (Without one of these, only parts for a locked phone are there.)
        long lock = PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;
        if ((flags & lock) == 0) flags |= lock;
        if (app == null) return null;
        if (name.equals(Installed.PHONE)) {
            PackageInfo phone = Installed.phone(flags);
            phone.applicationInfo = getApplicationInfo(name, flags, user);
            return phone;
        }
        PackageInfo info = PackageParser.generatePackageInfo(app.pkg, new int[0], (int) flags, app.time, app.time,
                Permissions.granted(app.app.packageName), FrameworkPackageUserState.DEFAULT, 0);
        Guests.dress(info, flags);
        return info;
    }

    boolean hasSigningCertificate(String name, byte[] certificate, int kind) {
        Installed app = get(name);
        return app != null && certificate != null && Guests.signed(app, certificate, kind);
    }

    boolean hasUidSigningCertificate(int uid, byte[] certificate, int kind) {
        for (String name : getPackagesForUid(uid)) if (hasSigningCertificate(name, certificate, kind)) return true;
        return false;
    }

    int checkSignatures(String a, String b, int user) {
        Installed first = get(a), second = get(b);
        if (first == null || second == null) return PackageManager.SIGNATURE_UNKNOWN_PACKAGE;
        return Installed.same(Guests.signatures(first), Guests.signatures(second)) ? PackageManager.SIGNATURE_MATCH
                : PackageManager.SIGNATURE_NO_MATCH;
    }

    ActivityInfo getActivityInfo(ComponentName name, long flags, int user) {
        return (ActivityInfo) part(ACTIVITY, name, flags);
    }

    ActivityInfo getReceiverInfo(ComponentName name, long flags, int user) {
        return (ActivityInfo) part(RECEIVER, name, flags);
    }

    ServiceInfo getServiceInfo(ComponentName name, long flags, int user) {
        return Speech.NAME.equals(name) ? Speech.found().serviceInfo : (ServiceInfo) part(SERVICE, name, flags);
    }

    String[] getSystemSharedLibraryNames() {
        return SharedCode.names().keySet().toArray(new String[0]);
    }

    java.util.Map getSystemSharedLibraryNamesAndPaths() {
        return SharedCode.names();
    }

    ParceledListSlice getSharedLibraries(String app, long flags, int user) {
        return new ParceledListSlice(SharedCode.infos());
    }

    ProviderInfo getProviderInfo(ComponentName name, long flags, int user) {
        return (ProviderInfo) part(PROVIDER, name, flags);
    }

    ProviderInfo resolveContentProvider(String authority, long flags, int user) {
        ProviderInfo own = provider(mMain, authority, flags);
        if (own != null) return own;
        for (Installed guest : Guests.all()) {
            ProviderInfo found = provider(guest, authority, flags);
            if (found != null) return found;
        }
        return null;
    }

    private ProviderInfo provider(Installed app, String authority, long flags) {
        for (PackageParser.Provider p : (List<PackageParser.Provider>) app.pkg.providers) {
            if (p.info.authority == null || !enabled(p, p.info.enabled)) continue;
            for (String one : p.info.authority.split(";")) {
                if (one.equals(authority)) return (ProviderInfo) info(PROVIDER, p, flags);
            }
        }
        return null;
    }

    ParceledListSlice queryContentProviders(String process, int uid, long flags, String key) {
        return new ParceledListSlice(providers());
    }

    ResolveInfo resolveIntent(Intent intent, String type, long flags, int user) {
        return first(ACTIVITY, intent, type, flags);
    }

    ResolveInfo resolveService(Intent intent, String type, long flags, int user) {
        return first(SERVICE, intent, type, flags);
    }

    ParceledListSlice queryIntentActivities(Intent intent, String type, long flags, int user) {
        return new ParceledListSlice(find(ACTIVITY, intent, type, flags));
    }

    ParceledListSlice queryIntentReceivers(Intent intent, String type, long flags, int user) {
        return new ParceledListSlice(find(RECEIVER, intent, type, flags));
    }

    ParceledListSlice queryIntentServices(Intent intent, String type, long flags, int user) {
        return new ParceledListSlice(find(SERVICE, intent, type, flags));
    }

    ParceledListSlice queryIntentContentProviders(Intent intent, String type, long flags, int user) {
        List<ResolveInfo> found = new ArrayList<>(find(PROVIDER, intent, type, flags));
        if (android.provider.DocumentsContract.PROVIDER_INTERFACE.equals(intent.getAction())) {
            for (String authority : new String[] {Documents.AUTHORITY, Documents.SHARED}) {
                ResolveInfo one = new ResolveInfo();
                one.providerInfo = Documents.info(authority, mApp);
                found.add(one);
            }
        }
        return new ParceledListSlice(found);
    }

    ParceledListSlice getInstalledApplications(long flags, int user) {
        List<ApplicationInfo> result = new ArrayList<>();
        for (Installed app : Installed.all()) result.add(getApplicationInfo(app.app.packageName, flags, user));
        return new ParceledListSlice(result);
    }

    android.content.pm.PackageInfoList getInstalledPackages(long flags, int user) {
        List<PackageInfo> result = new ArrayList<>();
        for (Installed app : Installed.all()) result.add(getPackageInfo(app.app.packageName, flags, user));
        return new android.content.pm.PackageInfoList(result);
    }

    /** (The person is asked about every single one: Installer.java.) */
    boolean canRequestPackageInstalls(String name, int user) {
        Installed app = Installed.get(name);
        return app != null && app.pkg.requestedPermissions.contains("android.permission.REQUEST_INSTALL_PACKAGES");
    }

    boolean isPackageAvailable(String name, int user) {
        return get(name) != null;
    }

    int getTargetSdkVersion(String name) {
        Installed app = get(name);
        return app == null ? -1 : app.app.targetSdkVersion;
    }

    /** The app that shows and changes what others may do. */
    String getPermissionControllerPackageName() {
        return "engine.home";
    }

    String getInstallerPackageName(String name) {
        return null;
    }

    /** Nobody but the person installed it. */
    android.content.pm.InstallSourceInfo getInstallSourceInfo(String name, int user) {
        return new android.content.pm.InstallSourceInfo(null, null, null, null);
    }

    synchronized void setComponentEnabledSetting(ComponentName name, int state, int flags, int user, String caller) {
        Integer before = state == 0 ? mSwitched.remove(name.getClassName()) : mSwitched.put(name.getClassName(), state);
        if (before == null ? state == 0 : before == state) return;
        List<String> lines = new ArrayList<>();
        mSwitched.forEach((part, now) -> lines.add(part + " " + now));
        try {
            Durable.write(Shell.own(PARTS), lines);
        } catch (IOException e) {
            throw new IllegalStateException("which parts of the app are on is not kept", e);
        }
        Alarms.changed();
    }

    synchronized int getComponentEnabledSetting(ComponentName name, int user) {
        return mSwitched.getOrDefault(name.getClassName(), 0);
    }

    int getApplicationEnabledSetting(String name, int user) {
        return 0;
    }

    int getPackageUid(String name, long flags, int user) {
        Installed app = get(name);
        return app == null ? -1 : app.app.uid;
    }

    /** Who runs in this process. */
    String[] own() {
        return new String[] {mPackage.packageName};
    }

    String[] getPackagesForUid(int uid) {
        if (uid == mApp.uid) return own();
        for (Installed app : Installed.all()) if (app.app.uid == uid) return new String[] {app.app.packageName};
        return null;
    }

    int checkPermission(String permission, String name, int user) {
        return Permissions.checkOf(name, permission);
    }

    ParceledListSlice getSystemAvailableFeatures() {
        List<FeatureInfo> result = features();
        FeatureInfo gl = new FeatureInfo();  // without a name: the version of OpenGL ES
        gl.reqGlEsVersion = 0x30000;
        result.add(gl);
        return new ParceledListSlice(result);
    }

    boolean hasSystemFeature(String name, int version) {
        if (sFeatures.contains(name)) return true;
        for (FeatureInfo feature : features()) if (name.equals(feature.name)) return true;
        return false;
    }
}
