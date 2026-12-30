// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.ActivityThread;
import android.content.ComponentName;
import android.content.IntentSender;
import android.content.pm.ActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.ParceledListSlice;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Drawable;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IShortcutService: the shortcuts that an app gives, as Android keeps them.  The home screen shows them when the icon of
 * the app is pressed for long (ShortcutList.java), and beside the apps if the person agrees to that.
 */
@Kin.Shared
final class Shortcuts {
    static final int SIZE = 96;  // of a picture, in dp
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
            place(info);
            info.enforceMandatoryFields(false);
            info.addFlags(ShortcutInfo.FLAG_DYNAMIC);
            info.updateTimestamp();
            after.remove(info.getId());
            after.put(info.getId(), info);
        }
        take(after);
        return true;
    }

    private void place(ShortcutInfo info) {
        if (info.getActivity() != null) return;
        ActivityInfo main = mPackages.launcher();
        if (main == null) throw new IllegalStateException("Launcher activity not found for package " + info.getPackage());
        info.setActivity(new ComponentName(main.packageName, main.name));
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
        for (ShortcutInfo old : ShortcutList.pinned(app)) {
            for (ShortcutInfo info : given(app, list)) {
                if (!info.getId().equals(old.getId())) continue;
                old.copyNonNullFieldsFrom(info);
                pin(old);
            }
        }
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

    /** (On a phone what is pinned stays, grey, and says why it does not open.  Here it goes from the home screen.) */
    synchronized void disableShortcuts(String app, List<String> names, CharSequence why, int whyId, int user) {
        removeDynamicShortcuts(app, names, user);
        List<String> stay = new ArrayList<>();
        for (ShortcutInfo info : ShortcutList.pinned(app)) if (!names.contains(info.getId())) stay.add(info.getId());
        ShortcutList.pinOnly(app, stay);
    }

    // ---------------------------------------------------------------- on the home screen
    boolean isRequestPinItemSupported(String app, int user, int kind) {
        return kind == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT || kind == LauncherApps.PinItemRequest.REQUEST_TYPE_APPWIDGET;
    }

    private static boolean pin(ShortcutInfo info) {
        try {
            ShortcutList.pin(ActivityThread.currentApplication(), info);
            return true;
        } catch (IOException e) {
            System.err.println("engine: not on the home screen: " + e);
            return false;
        }
    }

    /** Asks the person.  True says only that the question is there; the app hears of a yes through `after`. */
    synchronized boolean requestPinShortcut(String app, ShortcutInfo one, IntentSender after, int user) {
        check(app);
        if (!app.equals(one.getPackage())) throw new SecurityException("Shortcut package name mismatch");
        if (Activities.front() == null) {
            throw new IllegalStateException("Calling application must have a foreground activity or a foreground service");
        }
        ShortcutInfo info = null;
        List<ShortcutInfo> known = ShortcutList.pinned(app);
        known.addAll(mAll.values());
        known.addAll(ShortcutList.fixed(app));
        for (ShortcutInfo other : known) {
            if (!other.getId().equals(one.getId())) continue;
            if (other.isPinned()) {  // it is there already
                pinned(after);
                return true;
            }
            info = other.clone(0);
            break;
        }
        if (info == null) {
            info = one.clone(0);
            info.enforceMandatoryFields(true);
        } else if (one.getIcon() != null && !info.isImmutable()) {
            info.copyNonNullFieldsFrom(one);
        }
        place(info);
        ShortcutInfo chosen = info;
        Main.post(() -> ask(chosen, after));
        return true;
    }

    private void ask(ShortcutInfo info, IntentSender after) {
        Activity front = Activities.front();
        if (front == null || front.isFinishing()) return;
        boolean he = Installer.hebrew();
        CharSequence name = mPackages.mApp.loadLabel(front.getPackageManager());
        Drawable picture = info.getIcon() == null ? null : info.getIcon().loadDrawable(front);
        Installer.dialog(front).setTitle(info.getShortLabel()).setIcon(picture)
                .setMessage(he ? "\u2068" + name + "\u2069 מבקשת להוסיף את זה למסך הבית." : "\u2068" + name + "\u2069 wants to add this to the home screen.")
                .setNegativeButton(he ? "ביטול" : "Cancel", null)
                .setPositiveButton(he ? "הוספה" : "Add", (dialog, which) -> new Thread(() -> {
                    boolean done;
                    synchronized (this) {
                        done = pin(info);
                    }
                    if (done) pinned(after);
                    Main.step("shortcut " + info.getId() + (done ? " is on the home screen" : " is not on the home screen"));
                    Main.post(() -> Toast.makeText(front, done ? he ? "נוסף למסך הבית" : "Added to the home screen"
                            : he ? "ההוספה לא הצליחה" : "It could not be added", Toast.LENGTH_SHORT).show());
                }, "pin").start()).show();
    }

    private static void pinned(IntentSender after) {
        if (after == null) return;
        try {
            after.sendIntent(ActivityThread.currentApplication(), 0, null, null, null);
        } catch (Exception e) {
            System.err.println("engine: nobody waits for the shortcut: " + e);
        }
    }

    synchronized ParceledListSlice getShortcuts(String app, int which, int user) {
        check(app);
        Map<String, ShortcutInfo> pinned = new LinkedHashMap<>();
        for (ShortcutInfo info : ShortcutList.pinned(app)) pinned.put(info.getId(), info.clone(ShortcutInfo.CLONE_REMOVE_FOR_CREATOR));
        List<ShortcutInfo> own = new ArrayList<>(ShortcutList.fixed(app)), result = new ArrayList<>();
        for (ShortcutInfo info : mAll.values()) own.add(info.clone(ShortcutInfo.CLONE_REMOVE_FOR_CREATOR));
        for (ShortcutInfo info : own) {
            boolean there = pinned.remove(info.getId()) != null;  // each one is told once
            if (there) info.addFlags(ShortcutInfo.FLAG_PINNED);
            if (there && (which & ShortcutManager.FLAG_MATCH_PINNED) != 0 || (which & ShortcutManager.FLAG_MATCH_DYNAMIC) != 0 && info.isDynamic()
                    || (which & ShortcutManager.FLAG_MATCH_MANIFEST) != 0 && info.isDeclaredInManifest()) result.add(info);
        }
        if ((which & ShortcutManager.FLAG_MATCH_PINNED) != 0) result.addAll(pinned.values());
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
        return SIZE * Screen.sDensity / 160;
    }
}
