// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.IApplicationThread;
import android.app.IActivityClientController;
import android.app.servertransaction.ClientTransaction;
import android.app.servertransaction.LaunchActivityItem;
import android.app.servertransaction.ResumeActivityItem;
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
import android.os.SystemClock;
import android.view.Display;
import android.window.ActivityWindowInfo;

import com.android.internal.os.ApplicationSharedMemory;

import java.util.HashMap;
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

    private void launch(ActivityInfo activity, Intent intent) throws Exception {
        Binder token = new Binder();
        ClientTransaction transaction = new ClientTransaction(mApp);
        transaction.addTransactionItem(new LaunchActivityItem(token, intent, System.identityHashCode(token),
                activity, Screen.configuration(), new Configuration(), 0, null, null, TOP, null, null, null, null,
                null, true, null, new Binder(), Services.of(IActivityClientController.class), new Binder(), false,
                new Binder(), new Binder(), new ActivityWindowInfo(), Display.DEFAULT_DISPLAY));
        transaction.addTransactionItem(new ResumeActivityItem(token, true, false));
        mApp.scheduleTransaction(transaction);
    }
}
