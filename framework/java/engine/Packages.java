// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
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

/** The package manager, for one app. */
final class Packages {
    private static final int EVERYTHING = PackageManager.GET_META_DATA
            | PackageManager.GET_SHARED_LIBRARY_FILES | PackageManager.MATCH_DISABLED_COMPONENTS;
    /** What this phone has.  Hardware that is not here must not be named. */
    private static final Set<String> sFeatures = Set.of(PackageManager.FEATURE_TOUCHSCREEN,
            PackageManager.FEATURE_FAKETOUCH, PackageManager.FEATURE_SCREEN_PORTRAIT,
            PackageManager.FEATURE_SCREEN_LANDSCAPE, PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT);
    final PackageParser.Package mPackage;
    final ApplicationInfo mApp;

    Packages(String apk) throws Exception {
        File file = new File(apk);
        mPackage = new PackageParser().parsePackage(file, 0);
        checkSignature(apk);
        ApplicationInfo app = mPackage.applicationInfo;
        app.sourceDir = app.publicSourceDir = apk;
        app.scanSourceDir = app.scanPublicSourceDir = apk;
        app.uid = android.os.Process.myUid();
        app.dataDir = app.credentialProtectedDataDir = "/data/user/0/" + app.packageName;
        app.deviceProtectedDataDir = "/data/user_de/0/" + app.packageName;
        app.nativeLibraryDir = "/data/app-lib/" + app.packageName;
        app.primaryCpuAbi = "x86_64";
        if (app.processName == null) app.processName = app.packageName;
        // There is no graphics card behind the surface yet: draw in memory.
        app.flags &= ~ApplicationInfo.FLAG_HARDWARE_ACCELERATED;
        for (PackageParser.Activity a : (List<PackageParser.Activity>) mPackage.activities) {
            a.info.applicationInfo = app;
            a.info.flags &= ~ActivityInfo.FLAG_HARDWARE_ACCELERATED;
        }
        for (PackageParser.Activity a : (List<PackageParser.Activity>) mPackage.receivers) a.info.applicationInfo = app;
        for (PackageParser.Service a : (List<PackageParser.Service>) mPackage.services) a.info.applicationInfo = app;
        for (PackageParser.Provider a : (List<PackageParser.Provider>) mPackage.providers) a.info.applicationInfo = app;
        for (String dir : new String[] {app.dataDir, app.deviceProtectedDataDir, app.nativeLibraryDir}) {
            new File(dir).mkdirs();
        }
        unpackLibraries(file, new File(app.nativeLibraryDir));
        mApp = getApplicationInfo(app.packageName, EVERYTHING, 0);
    }

    /** Libraries that are packed in the APK, and cannot be used from inside it. */
    private static void unpackLibraries(File apk, File folder) throws IOException {
        String place = "lib/x86_64/";
        try (ZipFile zip = new ZipFile(apk)) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                String name = entry.getName();
                if (!name.startsWith(place) || !name.endsWith(".so") || name.indexOf('/', place.length()) >= 0
                        || entry.getMethod() == ZipEntry.STORED) continue;
                File to = new File(folder, name.substring(place.length()));
                if (to.length() == entry.getSize() && to.lastModified() >= apk.lastModified()) continue;
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.copy(in, to.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /**
     * Checks that every byte of the APK is what its author signed.  Scheme 4 is
     * for file systems that check files as they are read, which Windows has not.
     */
    private void checkSignature(String apk) throws Exception {
        ParseResult result = (ParseResult) Native.call(Native.method(ApkSignatureVerifier.class,
                "verifyV3AndBelowSignatures", ParseInput.class, String.class, int.class, boolean.class), null,
                ParseTypeImpl.forDefaultParsing(), apk, ApkSignatureVerifier
                        .getMinimumSignatureSchemeVersionForTargetSdk(mPackage.applicationInfo.targetSdkVersion), true);
        if (result.isError()) throw new SecurityException(result.getErrorMessage(), result.getException());
        SigningDetails details = ((ApkSignatureVerifier.SigningDetailsWithDigests) result.getResult()).signingDetails;
        mPackage.mSigningDetails = new PackageParser.SigningDetails(details.getSignatures(),
                details.getSignatureSchemeVersion(), details.getPublicKeys(), details.getPastSigningCertificates());
    }

    static List<FeatureInfo> features() {
        List<FeatureInfo> result = new ArrayList<>();
        for (String name : sFeatures) {
            FeatureInfo feature = new FeatureInfo();
            feature.name = name;
            result.add(feature);
        }
        return result;
    }

    /** The activity that the home screen opens. */
    ActivityInfo launcher() {
        List<ResolveInfo> found = find(ACTIVITY, new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                null, 0);
        return found.isEmpty() ? null : found.get(0).activityInfo;
    }

    List<ProviderInfo> providers() {
        List<ProviderInfo> result = new ArrayList<>();
        for (PackageParser.Provider p : (List<PackageParser.Provider>) mPackage.providers) {
            if (enabled(p, p.info.enabled)) result.add((ProviderInfo) info(PROVIDER, p, EVERYTHING));
        }
        return result;
    }

    // ---------------------------------------------------------------- the parts of the app
    static final int ACTIVITY = 0, RECEIVER = 1, SERVICE = 2, PROVIDER = 3;
    /** Parts that the app itself switched on or off. */
    private final Map<String, Integer> mSwitched = new HashMap<>();

    private List<? extends PackageParser.Component> parts(int kind) {
        switch (kind) {
            case ACTIVITY: return mPackage.activities;
            case RECEIVER: return mPackage.receivers;
            case SERVICE: return mPackage.services;
            default: return mPackage.providers;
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

    private static boolean manifestEnabled(int kind, PackageParser.Component part) {
        switch (kind) {
            case ACTIVITY:
            case RECEIVER: return ((PackageParser.Activity) part).info.enabled;
            case SERVICE: return ((PackageParser.Service) part).info.enabled;
            default: return ((PackageParser.Provider) part).info.enabled;
        }
    }

    private synchronized boolean enabled(PackageParser.Component part, boolean manifest) {
        int state = mSwitched.getOrDefault(part.className, 0);
        return state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ? manifest
                : state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    private Object part(int kind, ComponentName name, long flags) {
        if (name == null || !mPackage.packageName.equals(name.getPackageName())) return null;
        for (PackageParser.Component part : parts(kind)) {
            if (part.className.equals(name.getClassName())) return info(kind, part, flags);
        }
        return null;
    }

    /** The parts of the app that an intent means, the best first. */
    List<ResolveInfo> find(int kind, Intent intent, String type, long flags) {
        List<ResolveInfo> result = new ArrayList<>();
        Intent wanted = intent.getSelector() == null ? intent : intent.getSelector();
        ComponentName name = wanted.getComponent();
        String only = wanted.getPackage();
        if (only != null && !only.equals(mPackage.packageName)) return result;
        for (PackageParser.Component part : parts(kind)) {
            boolean off = !enabled(part, manifestEnabled(kind, part));
            if (off && (flags & PackageManager.MATCH_DISABLED_COMPONENTS) == 0) continue;
            ResolveInfo found = null;
            if (name != null) {
                if (!name.getPackageName().equals(mPackage.packageName) || !name.getClassName().equals(part.className)) {
                    continue;
                }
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
        return result;
    }

    ResolveInfo first(int kind, Intent intent, String type, long flags) {
        List<ResolveInfo> found = find(kind, intent, type, flags);
        return found.isEmpty() ? null : found.get(0);
    }

    // What follows are methods of IPackageManager.

    ApplicationInfo getApplicationInfo(String name, long flags, int user) {
        if (!mPackage.packageName.equals(name)) return null;
        return PackageParser.generateApplicationInfo(mPackage, (int) flags | EVERYTHING,
                FrameworkPackageUserState.DEFAULT, 0);
    }

    PackageInfo getPackageInfo(String name, long flags, int user) {
        if (!mPackage.packageName.equals(name)) return null;
        return PackageParser.generatePackageInfo(mPackage, new int[0], (int) flags, 0, 0,
                Permissions.granted(), FrameworkPackageUserState.DEFAULT, 0);
    }

    ActivityInfo getActivityInfo(ComponentName name, long flags, int user) {
        return (ActivityInfo) part(ACTIVITY, name, flags);
    }

    ActivityInfo getReceiverInfo(ComponentName name, long flags, int user) {
        return (ActivityInfo) part(RECEIVER, name, flags);
    }

    ServiceInfo getServiceInfo(ComponentName name, long flags, int user) {
        return (ServiceInfo) part(SERVICE, name, flags);
    }

    ProviderInfo getProviderInfo(ComponentName name, long flags, int user) {
        return (ProviderInfo) part(PROVIDER, name, flags);
    }

    ProviderInfo resolveContentProvider(String authority, long flags, int user) {
        for (PackageParser.Provider p : (List<PackageParser.Provider>) mPackage.providers) {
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
        return new ParceledListSlice(find(PROVIDER, intent, type, flags));
    }

    ParceledListSlice getInstalledApplications(long flags, int user) {
        return new ParceledListSlice(List.of(getApplicationInfo(mPackage.packageName, flags, user)));
    }

    android.content.pm.PackageInfoList getInstalledPackages(long flags, int user) {
        return new android.content.pm.PackageInfoList(List.of(getPackageInfo(mPackage.packageName, flags, user)));
    }

    boolean isPackageAvailable(String name, int user) {
        return mPackage.packageName.equals(name);
    }

    int getTargetSdkVersion(String name) {
        return mPackage.packageName.equals(name) ? mApp.targetSdkVersion : -1;
    }

    synchronized void setComponentEnabledSetting(ComponentName name, int state, int flags, int user, String caller) {
        mSwitched.put(name.getClassName(), state);
    }

    synchronized int getComponentEnabledSetting(ComponentName name, int user) {
        return mSwitched.getOrDefault(name.getClassName(), 0);
    }

    int getApplicationEnabledSetting(String name, int user) {
        return 0;
    }

    int getPackageUid(String name, long flags, int user) {
        return mPackage.packageName.equals(name) ? mApp.uid : -1;
    }

    String[] getPackagesForUid(int uid) {
        return uid == mApp.uid ? new String[] {mPackage.packageName} : null;
    }

    int checkPermission(String permission, String name, int user) {
        return Permissions.check(permission);
    }

    boolean hasSystemFeature(String name, int version) {
        return sFeatures.contains(name);
    }
}
