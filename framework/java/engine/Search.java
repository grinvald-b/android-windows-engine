// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityThread;
import android.app.SearchableInfo;
import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageItemInfo;
import android.content.pm.PackageManager;

/** ISearchManager: which screen of an app searches, as its manifest says.  A field for searches (SearchView) opens that one. */
final class Search {
    private final Packages mPackages;

    Search(Packages packages) {
        mPackages = packages;
    }

    private static String other(PackageItemInfo info) {
        return info == null || info.metaData == null ? null : info.metaData.getString("android.app.default_searchable");
    }

    SearchableInfo getSearchableInfo(ComponentName screen) {
        ActivityInfo info = mPackages.getActivityInfo(screen, PackageManager.GET_META_DATA, 0);
        if (info == null) return null;
        String name = other(info), app = screen.getPackageName();
        if (name == null) name = other(mPackages.getApplicationInfo(app, PackageManager.GET_META_DATA, 0));
        if ("*".equals(name)) return null;  // (once the search of the whole phone, and nothing today)
        SearchableInfo found = null;
        if (name != null) {
            ActivityInfo searches = mPackages.getActivityInfo(new ComponentName(app, name.startsWith(".") ? app + name : name), PackageManager.GET_META_DATA, 0);
            if (searches != null) found = SearchableInfo.getActivityMetaData(ActivityThread.currentApplication(), searches, 0);
        }
        return found != null ? found : SearchableInfo.getActivityMetaData(ActivityThread.currentApplication(), info, 0);
    }
}
