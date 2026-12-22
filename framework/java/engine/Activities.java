// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.IApplicationThread;
import android.app.IActivityClientController;
import android.app.IRequestFinishCallback;
import android.app.servertransaction.ActivityConfigurationChangeItem;
import android.app.servertransaction.ActivityRelaunchItem;
import android.app.servertransaction.ClientTransaction;
import android.app.servertransaction.ConfigurationChangeItem;
import android.app.servertransaction.DestroyActivityItem;
import android.app.servertransaction.LaunchActivityItem;
import android.app.servertransaction.ResumeActivityItem;
import android.app.servertransaction.StopActivityItem;
import android.app.ContentProviderHolder;
import android.content.ComponentName;
import android.content.IContentProvider;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ProviderInfoList;
import android.content.pm.SystemFeaturesCache;
import android.content.res.CompatibilityInfo;
import android.content.res.Configuration;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.util.MergedConfiguration;
import android.view.Display;
import android.window.ActivityWindowInfo;
import android.window.SizeConfigurationBuckets;

import com.android.internal.os.ApplicationSharedMemory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The activity manager: starts the app and its activities. */
final class Activities {
    private static final int TOP = 2;  // the process state of the app in front
    private final Packages mPackages;
    private IApplicationThread mApp;
    private final Map<String, IContentProvider> mProviders =
            Map.of("settings", Services.make(IContentProvider.class, new Store()));
    /** Small facts, such as clock offsets, that apps read without a call. */
    private final ApplicationSharedMemory mShared = ApplicationSharedMemory.create();

    Activities(Packages packages) {
        mPackages = packages;
        sThis = this;
        mShared.writeSystemFeaturesCache(new SystemFeaturesCache(Packages.features()).getSdkFeatureVersions());
        mShared.setCurrentAnimatorScale(1);
    }

    // IActivityManager
    void attachApplication(IApplicationThread app, long sequence) throws Exception {
        mApp = app;
        long now = SystemClock.elapsedRealtime();
        Configuration config = Screen.configuration();
        app.bindApplication(mPackages.mApp.processName, mPackages.mApp, null, null, false,
                ProviderInfoList.fromList(mPackages.providers()), null, null, null, null, null,
                0, false, false, false, false, config, CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO,
                new HashMap<>(), new Bundle(), "unknown", null, null,
                Compat.disabledFor(mPackages.mApp.targetSdkVersion), new long[0], new long[0], false, null, mShared.getReadOnlyFileDescriptor(), now, SystemClock.uptimeMillis());
        ActivityInfo first = mPackages.launcher();
        if (first == null) throw new IllegalStateException("the app has no screen to open");
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .setComponent(new ComponentName(first.packageName, first.name));
        launch(first, intent);
    }

    ContentProviderHolder getContentProvider(IApplicationThread app, String caller, String name, int user,
            boolean stable) {
        IContentProvider provider = mProviders.get(name);
        if (provider == null) return null;
        ProviderInfo info = new ProviderInfo();
        info.authority = name;
        info.packageName = info.name = "android";
        info.applicationInfo = mPackages.mApp;
        ContentProviderHolder holder = new ContentProviderHolder(info);
        holder.provider = provider;
        holder.noReleaseNeeded = true;
        return holder;
    }

    // ---------------------------------------------------------------- activities
    /** One screen of the app. */
    private static final class Record {
        final Binder token = new Binder();
        ActivityInfo info;
        SizeConfigurationBuckets sizes;
    }

    static Activities sThis;
    private final List<Record> mRecords = new ArrayList<>();  // the last one is in front
    private boolean mClosing;

    private Record find(IBinder token) {
        for (Record r : mRecords) if (r.token == token) return r;
        return null;
    }

    private void launch(ActivityInfo activity, Intent intent) throws Exception {
        Record r = new Record();
        r.info = activity;
        mRecords.add(r);
        ClientTransaction transaction = new ClientTransaction(mApp);
        transaction.addTransactionItem(new LaunchActivityItem(r.token, intent, System.identityHashCode(r.token),
                activity, Screen.configuration(), new Configuration(), 0, null, null, TOP, null, null, null, null,
                null, true, null, new Binder(), Services.of(IActivityClientController.class), new Binder(), false,
                new Binder(), new Binder(), new ActivityWindowInfo(), Display.DEFAULT_DISPLAY));
        transaction.addTransactionItem(new ResumeActivityItem(r.token, true, false));
        mApp.scheduleTransaction(transaction);
    }

    /** The window has another size: the app gets it as a phone's app does when the phone is turned. */
    void resize(int width, int height, int density) {
        if (width == Screen.sWidth && height == Screen.sHeight && density == Screen.sDensity) return;
        Configuration before = Screen.configuration();
        Screen.sWidth = width;
        Screen.sHeight = height;
        Screen.sDensity = density;
        Configuration now = Screen.configuration();
        Windows.resized();
        Screen.changed();
        if (mApp == null || mRecords.isEmpty()) return;
        try {
            ClientTransaction transaction = new ClientTransaction(mApp);
            transaction.addTransactionItem(new ConfigurationChangeItem(now, 0));
            mApp.scheduleTransaction(transaction);
            for (Record r : mRecords) {
                int changes = SizeConfigurationBuckets.filterDiff(before.diffPublicOnly(now), before, now, r.sizes);
                transaction = new ClientTransaction(mApp);
                if ((changes & ~r.info.getRealConfigChanged()) != 0) {
                    transaction.addTransactionItem(new ActivityRelaunchItem(r.token, null, null, changes,
                            new MergedConfiguration(now, new Configuration()), false, new ActivityWindowInfo(),
                            Display.DEFAULT_DISPLAY));
                    transaction.addTransactionItem(new ResumeActivityItem(r.token, true, false));
                } else {
                    transaction.addTransactionItem(new ActivityConfigurationChangeItem(r.token,
                            new Configuration(), new ActivityWindowInfo(), Display.DEFAULT_DISPLAY));
                }
                mApp.scheduleTransaction(transaction);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);  // the app is in this process
        }
        Main.post(Windows::tellSize);
    }

    /** The person closed the window: the app stops, which saves its data, and then the process ends. */
    void close() {
        if (mClosing) return;
        mClosing = true;
        Main.step("close");
        if (mRecords.isEmpty()) {
            System.exit(0);
        }
        try {
            ClientTransaction transaction = new ClientTransaction(mApp);
            transaction.addTransactionItem(new StopActivityItem(mRecords.get(mRecords.size() - 1).token));
            mApp.scheduleTransaction(transaction);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // IActivityClientController
    void reportSizeConfigurations(IBinder token, SizeConfigurationBuckets sizes) {
        Record r = find(token);
        if (r != null) r.sizes = sizes;
    }

    void activityStopped(IBinder token, Bundle state, PersistableBundle persistent,
            android.app.HandoffActivityData handoff, CharSequence description) {
        if (mClosing) Main.post(() -> System.exit(0));
    }

    boolean finishActivity(IBinder token, int code, Intent data, int task) throws Exception {
        Record r = find(token);
        if (r == null) return false;
        ClientTransaction transaction = new ClientTransaction(mApp);
        transaction.addTransactionItem(new DestroyActivityItem(token, true));
        mApp.scheduleTransaction(transaction);
        return true;
    }

    boolean finishActivityAffinity(IBinder token) throws Exception {
        return finishActivity(token, 0, null, 0);
    }

    void activityDestroyed(IBinder token) {
        mRecords.remove(find(token));
        if (mRecords.isEmpty()) Main.post(() -> System.exit(0));
    }

    /** Back on the first screen shows the home screen, and the app stays. */
    boolean moveActivityTaskToBack(IBinder token, boolean nonRoot) {
        Desktop.minimize();
        return true;
    }

    void onBackPressed(IBinder token, IRequestFinishCallback callback) {
        Desktop.minimize();
    }
}
