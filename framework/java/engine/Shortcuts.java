// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.content.pm.ParceledListSlice;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IShortcutService: the shortcuts that an app gives, as Android keeps them.  The home screen shows them when the icon of
 * the app is pressed for long (ShortcutList.java).  Nothing can be pinned there, which the answers say.
 */
@Kin.Shared
final class Shortcuts {
    private static final int MOST = 15;  // for each activity
    private final Map<String, ShortcutInfo> mAll = new LinkedHashMap<>();
    private final Packages mPackages;
    private boolean mRead;

    Shortcuts(Packages packages) {
        mPackages = packages;
    }

    private List<ShortcutInfo> given(String app, ParceledListSlice list) {
        check(app);
        List<ShortcutInfo> result = new ArrayList<>();
        for (Object one : list.getList()) {
            ShortcutInfo info = (ShortcutInfo) one;
            if (!app.equals(info.getPackage())) throw new SecurityException("Shortcut package name mismatch");
            result.add(info.clone(0));
        }
        return result;
    }

    private void check(String app) {
        if (!mPackages.mApp.packageName.equals(app)) throw new SecurityException("Calling package name mismatch");
        if (mRead) return;
        mRead = true;
        for (ShortcutInfo info : ShortcutList.kept(app)) mAll.put(info.getId(), info);  // from the last time that it was open
    }

    /** All or nothing, as on a phone: too many of one activity, and none is taken. */
    private boolean put(String app, ParceledListSlice list, boolean instead) {
        List<ShortcutInfo> wanted = given(app, list);
        Map<String, ShortcutInfo> after = instead ? new LinkedHashMap<>() : new LinkedHashMap<>(mAll);
        for (ShortcutInfo info : wanted) {
            if (info.getActivity() == null) {
                ActivityInfo main = mPackages.launcher();
                if (main == null) throw new IllegalStateException("Launcher activity not found for package " + app);
                info.setActivity(new ComponentName(main.packageName, main.name));
            }
            info.enforceMandatoryFields(false);
            info.addFlags(ShortcutInfo.FLAG_DYNAMIC);
            info.updateTimestamp();
            after.remove(info.getId());
            after.put(info.getId(), info);
        }
        take(after);
        return true;
    }

    private void take(Map<String, ShortcutInfo> after) {
        Map<ComponentName, Integer> counts = new HashMap<>();
        for (ShortcutInfo info : after.values()) {
            if (counts.merge(info.getActivity(), 1, Integer::sum) > MOST) {
                throw new IllegalArgumentException("Max number of dynamic shortcuts exceeded");
            }
        }
        if (after != mAll) {
            mAll.clear();
            mAll.putAll(after);
        }
        rank();
    }

    /** Each activity's own are numbered from 0. */
    private void rank() {
        List<ShortcutInfo> all = new ArrayList<>(mAll.values());
        all.sort(Comparator.comparingInt(ShortcutInfo::getRank));  // (equal ones stay in the order in which they came)
        Map<ComponentName, Integer> next = new HashMap<>();
        for (ShortcutInfo info : all) info.setRank(next.merge(info.getActivity(), 1, Integer::sum) - 1);
        ShortcutList.keep(mPackages.mApp.packageName, mAll.values());
    }

    synchronized boolean setDynamicShortcuts(String app, ParceledListSlice list, int user) {
        return put(app, list, true);
    }

    synchronized boolean addDynamicShortcuts(String app, ParceledListSlice list, int user) {
        return put(app, list, false);
    }

    /** One more, and if there is no room then instead of the one with the last rank. */
    synchronized void pushDynamicShortcut(String app, ShortcutInfo one, int user) {
        check(app);
        if (!mAll.containsKey(one.getId()) && mAll.size() >= MOST) {
            ComponentName of = one.getActivity();
            if (of == null && mPackages.launcher() != null) of = new ComponentName(app, mPackages.launcher().name);
            ShortcutInfo last = null;
            int count = 0;
            for (ShortcutInfo info : mAll.values()) {
                if (!info.getActivity().equals(of)) continue;
                count++;
                if (last == null || info.getRank() > last.getRank()) last = info;
            }
            if (count >= MOST) mAll.remove(last.getId());
        }
        put(app, new ParceledListSlice(List.of(one)), false);
    }

    synchronized boolean updateShortcuts(String app, ParceledListSlice list, int user) {
        Map<String, ShortcutInfo> after = new LinkedHashMap<>(mAll);
        for (ShortcutInfo info : given(app, list)) {
            ShortcutInfo old = after.get(info.getId());
            if (old == null) continue;
            ShortcutInfo changed = old.clone(0);
            changed.copyNonNullFieldsFrom(info);
            changed.updateTimestamp();
            after.put(info.getId(), changed);
        }
        take(after);
        return true;
    }

    synchronized void removeDynamicShortcuts(String app, List<String> names, int user) {
        check(app);
        names.forEach(mAll::remove);
        rank();
    }

    synchronized void removeLongLivedShortcuts(String app, List<String> names, int user) {
        removeDynamicShortcuts(app, names, user);
    }

    synchronized void removeAllDynamicShortcuts(String app, int user) {
        check(app);
        mAll.clear();
        rank();
    }

    /** (On a phone only what is pinned stays after that, and says why it does not open.) */
    synchronized void disableShortcuts(String app, List<String> names, CharSequence why, int whyId, int user) {
        removeDynamicShortcuts(app, names, user);
    }

    synchronized ParceledListSlice getShortcuts(String app, int which, int user) {
        check(app);
        List<ShortcutInfo> result = new ArrayList<>();
        if ((which & ShortcutManager.FLAG_MATCH_DYNAMIC) != 0) {
            for (ShortcutInfo info : mAll.values()) result.add(info.clone(ShortcutInfo.CLONE_REMOVE_FOR_CREATOR));
        }
        if ((which & ShortcutManager.FLAG_MATCH_MANIFEST) != 0) result.addAll(ShortcutList.fixed(app));
        return new ParceledListSlice(result);
    }

    int getMaxShortcutCountPerActivity(String app, int user) {
        return MOST;
    }

    /** How often an app may still change them.  Here nothing is slowed down by it. */
    int getRemainingCallCount(String app, int user) {
        return 10;
    }

    long getRateLimitResetTime(String app, int user) {
        return System.currentTimeMillis() + 24 * 60 * 60 * 1000;
    }

    int getIconMaxDimensions(String app, int user) {
        return 96 * Screen.sDensity / 160;
    }
}
