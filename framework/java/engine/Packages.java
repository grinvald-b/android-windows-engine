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
import android.content.pm.ProviderInfo;
import android.content.pm.SigningDetails;
import android.content.pm.parsing.result.ParseInput;
import android.content.pm.parsing.result.ParseResult;
import android.content.pm.parsing.result.ParseTypeImpl;
import android.content.pm.pkg.FrameworkPackageUserState;
import android.util.apk.ApkSignatureVerifier;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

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
        for (String dir : new String[] {app.dataDir, app.deviceProtectedDataDir, app.nativeLibraryDir}) {
            new File(dir).mkdirs();
        }
        mApp = getApplicationInfo(app.packageName, EVERYTHING, 0);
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
        for (PackageParser.Activity a : (List<PackageParser.Activity>) mPackage.activities) {
            for (PackageParser.ActivityIntentInfo filter : (List<PackageParser.ActivityIntentInfo>) a.intents) {
                if (filter.hasAction(Intent.ACTION_MAIN) && filter.hasCategory(Intent.CATEGORY_LAUNCHER)) {
                    return PackageParser.generateActivityInfo(a, EVERYTHING, FrameworkPackageUserState.DEFAULT, 0);
                }
            }
        }
        return null;
    }

    List<ProviderInfo> providers() {
        List<ProviderInfo> result = new ArrayList<>();
        for (PackageParser.Provider p : (List<PackageParser.Provider>) mPackage.providers) {
            p.info.applicationInfo = mApp;
            result.add(PackageParser.generateProviderInfo(p, EVERYTHING, FrameworkPackageUserState.DEFAULT, 0));
        }
        return result;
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
                Collections.emptySet(), FrameworkPackageUserState.DEFAULT, 0);
    }

    ActivityInfo getActivityInfo(ComponentName name, long flags, int user) {
        for (PackageParser.Activity a : (List<PackageParser.Activity>) mPackage.activities) {
            if (a.info.name.equals(name.getClassName())) {
                return PackageParser.generateActivityInfo(a, (int) flags | EVERYTHING,
                        FrameworkPackageUserState.DEFAULT, 0);
            }
        }
        return null;
    }

    int getPackageUid(String name, long flags, int user) {
        return mPackage.packageName.equals(name) ? mApp.uid : -1;
    }

    String[] getPackagesForUid(int uid) {
        return uid == mApp.uid ? new String[] {mPackage.packageName} : null;
    }

    int checkPermission(String permission, String name, int user) {
        return PackageManager.PERMISSION_DENIED;
    }

    boolean hasSystemFeature(String name, int version) {
        return sFeatures.contains(name);
    }
}
