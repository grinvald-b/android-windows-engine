// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.service.quicksettings.IQSService;
import android.service.quicksettings.IQSTileService;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.android.internal.statusbar.IAddTileResultCallback;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The buttons of apps in the panel that is pulled down on the home screen (TileService).
 *
 * The person chooses them there (home/java/engine/home/Shade.java), or an app asks for one of its own, and then the person is
 * asked.  A part of the app says what the button shows.  It runs while the panel is open and a little longer, and not else: so
 * these buttons cost nothing while nobody looks.
 */
public final class Tiles {
    static final String RIGHT = "android.permission.BIND_QUICK_SETTINGS_TILE";
    /** The setting with the buttons that are in the panel, <app>/<class> one after the other. */
    private static final String KEPT = "engine_tiles";

    // ---------------------------------------------------------------- in the process of an app
    static final class Bar {
        private static final int NO = 0, THERE = 1, ADDED = 2;  // StatusBarManager.TILE_ADD_REQUEST_RESULT_...
        private static final int NOT_ITS_OWN = 1000, ASKS_ALREADY = 1001, NO_TILE = 1002, NOT_SEEN = 1004;  // and .._ERROR_...
        private boolean mAsks;

        synchronized void requestAddTile(ComponentName name, CharSequence label, Icon icon, int user, IAddTileResultCallback callback) {
            Activity front = Activities.front();
            int wrong = !name.getPackageName().equals(Packages.sThis.mPackage.packageName) ? NOT_ITS_OWN : mAsks ? ASKS_ALREADY
                    : service(name) == null ? NO_TILE : front == null || Activities.sThis.unseen() ? NOT_SEEN : 0;
            if (wrong != 0 || chosen().contains(name.flattenToString())) {
                Main.step("no question about the button " + name.getClassName() + ": " + wrong);
                tell(callback, wrong != 0 ? wrong : THERE);
                return;
            }
            mAsks = true;
            boolean hebrew = Installer.hebrew();
            if (Shell.boxed()) {  // Code of the app runs here too, and could press the button itself.
                new Thread(() -> answered(callback, Shell.tile(hebrew, String.valueOf(label), name.getClassName())), "ask").start();
                return;
            }
            boolean[] yes = {false};
            Main.post(() -> Installer.dialog(front).setMessage(hebrew ? "להוסיף ללוח שלמעלה את הכפתור \u2068" + label + "\u2069?" : "Add the button " + label + " to the panel at the top?")
                    .setPositiveButton(hebrew ? "הוספה" : "Add", (dialog, which) -> yes[0] = true)
                    .setNegativeButton(hebrew ? "לא" : "Don't add", null)
                    .setOnDismissListener(dialog -> {
                        if (yes[0]) {
                            List<String> now = new ArrayList<>(chosen());
                            now.add(name.flattenToString());
                            Store.set("global", KEPT, String.join(" ", now));
                        }
                        answered(callback, yes[0]);
                    }).show());
        }

        private synchronized void answered(IAddTileResultCallback callback, boolean yes) {
            mAsks = false;
            tell(callback, yes ? ADDED : NO);
        }

        private static void tell(IAddTileResultCallback callback, int what) {
            try {
                callback.onTileRequest(what);
            } catch (Exception e) {
                throw new IllegalStateException(e);  // the app is in this process
            }
        }

        /** (A button is always asked anew when the panel opens, so nothing is to be done while it is closed.) */
        void requestTileServiceListeningState(ComponentName name, int user) {}

        private static ServiceInfo service(ComponentName name) {
            ServiceInfo info = Packages.sThis.getServiceInfo(name, 0, 0);
            return info != null && info.exported && RIGHT.equals(info.permission) ? info : null;
        }

        private static List<String> chosen() {
            String all = Store.get("global", KEPT);
            return all == null || all.isEmpty() ? List.of() : List.of(all.split(" "));
        }
    }

    /** A dialog that a button of this app shows: it needs the window, though no screen of the app is open. */
    private static int sTalks;

    static void dialog(boolean shows) {
        Main.post(() -> {
            sTalks += shows ? 1 : -1;
            if (Activities.front() != null) return;
            if (shows) Desktop.front();
            else if (sTalks == 0) Desktop.hide();
        });
    }

    static boolean talks() {
        return sTalks > 0;
    }

    // ---------------------------------------------------------------- in the process of the home screen
    // Shade.java calls what is public here, by its name, in the main thread.
    private static final Handler sMain = new Handler(Looper.getMainLooper());
    private static final Map<String, Button> sButtons = new LinkedHashMap<>();
    private static final int SOON = 400, STAYS = 4000;  // milliseconds: a panel that only passes by asks nobody
    private static Context sContext;
    private static Runnable sChanged, sAway;
    private static boolean sOpen;

    /** The panel is open with these buttons.  changed: one of them looks different now; away: the panel is in the way. */
    public static void open(Context context, String[] names, Runnable changed, Runnable away) {
        sContext = context.getApplicationContext();
        sChanged = changed;
        sAway = away;
        sOpen = true;
        android.content.SharedPreferences kept = sContext.getSharedPreferences("tiles", Context.MODE_PRIVATE);
        Set<String> told = new HashSet<>(kept.getStringSet("told", Set.of())), now = new HashSet<>();
        for (String name : names) {
            Button one = button(name);
            if (one == null) continue;
            now.add(name);
            one.fresh |= !told.contains(name);
            one.leaves = false;
            sMain.removeCallbacks(one.comes);
            sMain.postDelayed(one.comes, SOON);
        }
        told.removeAll(now);
        for (String name : told) {
            Button one = button(name);
            if (one == null) continue;  // (the app is gone, and its button with it)
            one.leaves = true;
            one.come();
        }
        kept.edit().putStringSet("told", now).apply();
    }

    public static void close() {
        sOpen = false;
        for (Button one : sButtons.values()) one.rest();
    }

    /** What a button shows: its name, the line below it, whether it is on (2), off (1) or cannot be used (0), and its picture. */
    public static Object[] look(String name) {
        Button one = sContext == null ? null : button(name);
        return one == null ? null : new Object[] {one.tile.getLabel(), one.tile.getSubtitle(), one.tile.getState(), one.tile.getIcon()};
    }

    public static void click(String name) {
        Button one = button(name);
        if (one == null || one.tile.getState() == Tile.STATE_UNAVAILABLE) return;
        PendingIntent opens = one.tile.getActivityLaunchForClick();
        if (opens != null) {
            send(opens);
            return;
        }
        one.clicks++;
        one.come();
    }

    private static Button button(String name) {
        Button known = sButtons.get(name);
        if (known != null) return known;
        ComponentName part = ComponentName.unflattenFromString(name);
        if (part == null) return null;
        try {
            PackageManager packages = sContext.getPackageManager();
            ServiceInfo info = packages.getServiceInfo(part, 0);
            if (!RIGHT.equals(info.permission)) return null;
            known = new Button(part);
            known.tile.setDefaultLabel(info.loadLabel(packages));
            if (info.getIconResource() != 0) known.tile.setIcon(Icon.createWithResource(info.packageName, info.getIconResource()));
        } catch (Exception e) {
            if (!(e instanceof PackageManager.NameNotFoundException)) throw e;
            return null;
        }
        sButtons.put(name, known);
        return known;
    }

    private static void send(PendingIntent opens) {
        Shell.yield();
        try {
            opens.send();
        } catch (Exception e) {  // CanceledException (the classes to compile with do not say what a method throws)
            System.err.println("engine: what a button opens is gone: " + e);
        }
        sAway.run();
    }

    private static final class Button extends IQSService.Stub implements ServiceConnection {
        final ComponentName name;
        final Binder token = new Binder();
        final Runnable comes = this::come, goes = this::go;
        Tile tile = new Tile();
        IQSTileService app;
        boolean bound, listens, fresh, leaves, talks;  // fresh: the app does not know yet that it was added; talks: it shows a dialog
        int clicks;

        Button(ComponentName name) {
            this.name = name;
        }

        void come() {
            sMain.removeCallbacks(goes);
            if (app != null) {
                tell();
                return;
            }
            if (bound) return;  // (it is on the way)
            Bundle more = new Bundle();
            more.putBinder(TileService.EXTRA_SERVICE, this);
            more.putBinder(TileService.EXTRA_TOKEN, token);
            bound = true;
            if (!sContext.bindService(new Intent(TileService.ACTION_QS_TILE).setComponent(name).putExtras(more), this, Context.BIND_AUTO_CREATE)) end();
        }

        private void tell() {
            try {
                if (leaves) {
                    app.onTileRemoved();
                    rest();
                    return;
                }
                if (fresh) app.onTileAdded();
                fresh = false;
                if (!listens && (sOpen || clicks > 0)) app.onStartListening();
                listens |= sOpen || clicks > 0;
                for (; clicks > 0; clicks--) {
                    Shell.yield();  // (what it opens comes to the front)
                    app.onClick(token);
                }
                if (!sOpen) rest();
            } catch (Exception e) {  // DeadObjectException (the classes to compile with do not say what a method throws)
                System.err.println("engine: the button " + name.flattenToShortString() + " does not answer: " + e);
                end();
            }
        }

        /** Nobody looks any more.  The app goes a little later, because it may be about to open something. */
        void rest() {
            sMain.removeCallbacks(comes);
            sMain.removeCallbacks(goes);
            sMain.postDelayed(goes, STAYS);
        }

        private void go() {
            if (sOpen && !leaves || talks) return;
            try {
                if (app != null && listens) app.onStopListening();
            } catch (Exception e) {
                System.err.println("engine: the button " + name.flattenToShortString() + " has ended: " + e);
            }
            end();
            if (leaves) sButtons.remove(name.flattenToString());
        }

        private void end() {
            if (bound) sContext.unbindService(this);
            bound = listens = talks = false;
            app = null;
            clicks = 0;
        }

        @Override public void onServiceConnected(ComponentName part, IBinder side) {
            app = IQSTileService.Stub.asInterface(side);
            tell();
        }

        @Override public void onServiceDisconnected(ComponentName part) {
            end();
        }

        @Override public void onNullBinding(ComponentName part) {
            System.err.println("engine: the button " + part.flattenToShortString() + " has nothing to show");
            end();
        }

        // ---- What the app says, from any thread.  Only it has the token.
        private void does(IBinder by, Runnable work) {
            if (by != token) throw new SecurityException("not the button " + name.flattenToShortString());
            sMain.post(work);
        }

        @Override public Tile getTile(IBinder by) {
            does(by, () -> {});
            return tile;
        }

        @Override public void updateQsTile(Tile now, IBinder by) {
            does(by, () -> {
                if (now.getIcon() == null) now.setIcon(tile.getIcon());
                tile = now;
                if (sOpen) sChanged.run();
            });
        }

        @Override public void updateStatusIcon(IBinder by, Icon icon, String words) {}

        @Override public void onShowDialog(IBinder by) {
            does(by, () -> {
                talks = true;
                sAway.run();
            });
        }

        @Override public void onDialogHidden(IBinder by) {
            does(by, () -> {
                talks = false;
                if (!sOpen) rest();
            });
        }

        @Override public void onStartActivity(IBinder by) {
            does(by, () -> sAway.run());
        }

        @Override public void startActivity(IBinder by, PendingIntent opens) {
            does(by, () -> send(opens));
        }

        @Override public boolean isLocked() {
            return false;
        }

        @Override public boolean isSecure() {
            return false;
        }

        @Override public void startUnlockAndRun(IBinder by) {
            does(by, () -> {
                try {
                    if (app != null) app.onUnlockComplete();
                } catch (Exception e) {
                    System.err.println("engine: the button " + name.flattenToShortString() + " has ended: " + e);
                }
            });
        }

        @Override public void onStartSuccessful(IBinder by) {}
    }

    private Tiles() {}
}
