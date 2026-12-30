// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.NotificationChannel;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageParser;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.service.notification.IDispatchCompletionListener;
import android.service.notification.INotificationListener;
import android.service.notification.NotificationListenerService;
import android.service.notification.NotificationRankingUpdate;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Apps that the person lets read the notifications of all others (NotificationListenerService): a watch, a home screen, a
 * diary of notifications.  Only the settings write who they are (ENABLED), which no app in a box can change.
 *
 * Each app says what it posts to the door of every such app, which is opened for it without a window, and gives an object
 * with it that can only clear what is of itself.  Nobody else hears of it, and a listener says nothing of others that
 * they did not say themselves.
 */
@Kin.Shared
final class Listeners {
    static final String ENABLED = "enabled_notification_listeners";
    /** The word to a running app that the list is another one (as if it were a choice in Notices.chosen). */
    static final int CHANGED = -6;
    // (THERE: it was posted before, and a listener that begins has to know of it.)
    private static final int POSTED = 0, REMOVED = 1, THERE = 2;

    // ---------------------------------------------------------------- who they are
    private static List<ComponentName> enabled() {
        List<ComponentName> all = new ArrayList<>();
        String kept = Store.get("secure", ENABLED);
        if (kept != null) for (String one : kept.split(":")) {
            ComponentName name = ComponentName.unflattenFromString(one);
            if (name != null) all.add(name);
        }
        return all;
    }

    private static String own() {
        return Packages.sThis.mPackage.packageName;
    }

    static boolean isOne(String app) {
        for (ComponentName one : enabled()) if (one.getPackageName().equals(app)) return true;
        return false;
    }

    static boolean may(ComponentName name) {
        return enabled().contains(name);
    }

    /** Whether others have to find this app: it listens, or it has something to say. */
    static boolean any() {
        return !enabled().isEmpty();
    }

    /** The parts of this app that listen, as its manifest has them. */
    private static List<ComponentName> parts() {
        List<ComponentName> all = new ArrayList<>(), may = enabled();
        for (PackageParser.Service one : (List<PackageParser.Service>) Installed.get(own()).pkg.services) {
            if (may.contains(one.getComponentName()) && "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE".equals(one.info.permission)) all.add(one.getComponentName());
        }
        return all;
    }

    // ---------------------------------------------------------------- an app that posts
    /** Clears what is of this app, for a listener. */
    private static final class Clears extends Binder {
        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
            if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, in, out, flags);
            String by = Door.caller();
            if (!isOne(by)) throw new SecurityException(by + " may not clear notifications");
            Notices.cleared(in.readString());
            out.writeNoException();
            return true;
        }
    }

    private static final Clears sClears = new Clears();

    static void posted(StatusBarNotification notice, NotificationChannel channel) {
        say(POSTED, notice, channel, 0);
    }

    static void there(StatusBarNotification notice, NotificationChannel channel) {
        say(THERE, notice, channel, 0);
    }

    static void removed(StatusBarNotification notice, NotificationChannel channel, int reason) {
        say(REMOVED, notice, channel, reason);
    }

    private static void say(int what, StatusBarNotification notice, NotificationChannel channel, int reason) {
        java.util.Set<String> apps = new java.util.TreeSet<>();
        for (ComponentName one : enabled()) if (Installed.get(one.getPackageName()) != null) apps.add(one.getPackageName());
        for (String app : apps) {
            if (app.equals(own())) heard(app, what, notice, channel, reason, sClears);
            else Door.heard(app, what, notice, channel, reason, sClears);
        }
    }

    /** On the side of the settings: every app that is open looks at the new list. */
    static void tell() {
        String[] apps = new java.io.File("/data/system/boxes").list();
        if (apps != null) for (String app : apps) if (Shell.running(app)) Shell.notice(app, 0, CHANGED);
    }

    /** The person changed the list, or a listener was opened and asks what is there. */
    static void changed() {
        if (any()) Door.begin();
        connect();
        Notices.tellAll();
    }

    // ---------------------------------------------------------------- an app that listens
    private record Heard(StatusBarNotification notice, NotificationChannel channel, IBinder clears) {}

    private static final Map<String, Heard> sHeard = new LinkedHashMap<>();  // by the key of the notification
    private static final Map<ComponentName, Part> sParts = new java.util.HashMap<>();

    /** A NotificationListenerService of this app. */
    private static final class Part extends IServiceConnection.Stub {
        INotificationListener listener;
        /** What was posted while the app had to be opened for it: on a phone a listener is always there, and hears of each. */
        final java.util.Set<String> later = new java.util.LinkedHashSet<>();

        @Override public void connected(ComponentName name, IBinder service, android.app.IBinderSession session, boolean dead) {
            synchronized (sHeard) {
                listener = dead ? null : INotificationListener.Stub.asInterface(service);
                if (listener == null) return;
                Main.step("listens to notifications: " + name.flattenToShortString());
                say(this, one -> one.onListenerConnected(order(), sDone, 0));
                List<String> keys = new ArrayList<>(later);
                later.clear();
                for (String key : keys) {
                    Heard heard = sHeard.get(key);
                    if (heard != null) say(this, one -> one.onNotificationPosted(heard.notice, order(), 0));  // (it may be gone)
                }
            }
        }
    }

    /** Android keeps the processor awake until a listener has heard something.  Here it does not sleep. */
    private static final IDispatchCompletionListener sDone = new IDispatchCompletionListener.Stub() {
        @Override public void notifyDispatchComplete(long number) {}
    };

    private interface Words {
        void to(INotificationListener listener) throws RemoteException;
    }

    private static void say(Part part, Words words) {
        try {
            if (part.listener != null) words.to(part.listener);
        } catch (RemoteException e) {
            part.listener = null;  // (its process has ended; connected() comes again with the next one)
        }
    }

    /** At the start of a listener, and when the person changed something. */
    static void begin() {
        if (!isOne(own())) return;
        connect();
        Door.listen();
    }

    private static void connect() {
        List<ComponentName> wanted = parts();
        synchronized (sHeard) {
            for (ComponentName name : new ArrayList<>(sParts.keySet())) if (!wanted.contains(name)) disconnect(name);
            if (wanted.isEmpty()) sHeard.clear();
            for (ComponentName name : wanted) {
                if (sParts.containsKey(name)) continue;
                Part part = new Part();
                sParts.put(name, part);
                Main.post(() -> {
                    try {
                        Workers.sThis.bindService(null, null, new Intent(NotificationListenerService.SERVICE_INTERFACE).setComponent(name), null, part,
                                Context.BIND_AUTO_CREATE, own(), 0);
                    } catch (Exception e) {  // (RemoteException, which the classes to compile with do not say)
                        System.err.println("engine: " + name + " does not listen: " + e);
                    }
                });
            }
        }
    }

    private static void disconnect(ComponentName name) {
        Part part = sParts.remove(name);
        if (part == null) return;
        Main.post(() -> {
            try {
                Workers.sThis.unbindService(part);
            } catch (Exception e) {
                System.err.println("engine: " + name + " still listens: " + e);
            }
        });
    }

    /** An app says what it posted or removed.  It can say so only of itself. */
    static int heard(String by, int what, StatusBarNotification notice, NotificationChannel channel, int reason, IBinder clears) {
        if (!isOne(own())) throw new SecurityException(own() + " may not read notifications");
        if (!notice.getPackageName().equals(by) || !notice.getOpPkg().equals(by)) throw new SecurityException(by + " speaks for " + notice.getPackageName());
        connect();
        synchronized (sHeard) {
            if (what != REMOVED) {
                Heard before = sHeard.put(notice.getKey(), new Heard(notice, channel, clears));
                if (!by.equals(own()) && (before == null || before.clears != clears)) watch(clears);
                Main.step("hears of a notification of " + by);
                if (what == POSTED) for (Part part : sParts.values()) {
                    if (part.listener == null) part.later.add(notice.getKey());
                    else say(part, one -> one.onNotificationPosted(notice, order(), 0));
                }
            } else if (sHeard.remove(notice.getKey()) != null) {
                for (Part part : sParts.values()) say(part, one -> one.onNotificationRemoved(notice, order(), null, reason, 0));
            }
        }
        return 0;
    }

    private static final java.util.Set<IBinder> sWatched = new java.util.HashSet<>();

    /** What an app shows goes with it. */
    private static void watch(IBinder clears) {
        if (!sWatched.add(clears)) return;
        try {
            clears.linkToDeath(() -> gone(clears), 0);
        } catch (Exception e) {  // (RemoteException, which the classes to compile with do not say: it ended already)
            gone(clears);
        }
    }

    /** Whether an app is open whose notifications this one reads: so it has to stay, and hear what becomes of them. */
    static boolean hears() {
        synchronized (sHeard) {
            if (sWatched.isEmpty()) return false;
            for (Part part : sParts.values()) if (part.listener != null) return true;
            return false;
        }
    }

    private static void gone(IBinder clears) {
        synchronized (sHeard) {
            sWatched.remove(clears);
            for (Heard one : new ArrayList<>(sHeard.values())) {
                if (!one.clears.equals(clears)) continue;
                sHeard.remove(one.notice.getKey());
                for (Part part : sParts.values()) {
                    say(part, l -> l.onNotificationRemoved(one.notice, order(), null, NotificationListenerService.REASON_APP_CANCEL_ALL, 0));
                }
            }
        }
    }

    /** The newest first, as in the panel. */
    private static NotificationRankingUpdate order() {
        List<Heard> all = new ArrayList<>(sHeard.values());
        all.sort((a, b) -> Long.compare(b.notice.getPostTime(), a.notice.getPostTime()));
        NotificationListenerService.Ranking[] ranks = new NotificationListenerService.Ranking[all.size()];
        for (int i = 0; i < ranks.length; i++) {
            Heard one = all.get(i);
            ranks[i] = new NotificationListenerService.Ranking();
            ranks[i].populate(one.notice.getKey(), i, true, NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE, 0,
                    one.channel == null ? 3 : one.channel.getImportance(), null, null, one.channel, new ArrayList<>(), true,
                    NotificationListenerService.Ranking.USER_SENTIMENT_NEUTRAL, false, one.notice.getPostTime(), new ArrayList<>(),
                    new ArrayList<>(), false, false, false, null, false, 0, false, null);
        }
        return new NotificationRankingUpdate(ranks);
    }

    // ---------------------------------------------------------------- what a listener asks
    private static void onlyListener(IBinder token) {
        synchronized (sHeard) {
            for (Part part : sParts.values()) if (part.listener != null && part.listener.asBinder().equals(token)) return;
        }
        throw new SecurityException("Disallowed call from unknown notification listener");  // (the words of Android)
    }

    static List<StatusBarNotification> active(IBinder token, String[] keys) {
        onlyListener(token);
        List<StatusBarNotification> all = new ArrayList<>();
        synchronized (sHeard) {
            for (Heard one : sHeard.values()) if (keys == null || List.of(keys).contains(one.notice.getKey())) all.add(one.notice);
        }
        return all;
    }

    /** keys: null: all that can be cleared. */
    static void clear(IBinder token, String[] keys) {
        onlyListener(token);
        List<Heard> all = new ArrayList<>();
        synchronized (sHeard) {
            for (Heard one : sHeard.values()) if (keys == null ? one.notice.isClearable() : List.of(keys).contains(one.notice.getKey())) all.add(one);
        }
        for (Heard one : all) {
            if (one.clears == sClears) Notices.cleared(one.notice.getKey());
            else Door.clear(one.clears, one.notice.getPackageName(), one.notice.getKey());
        }
    }

    static void rebind(ComponentName name) {
        if (may(name) && name.getPackageName().equals(own())) connect();
    }

    static void unbind(IBinder token) {
        synchronized (sHeard) {
            for (Map.Entry<ComponentName, Part> one : new ArrayList<>(sParts.entrySet())) {
                if (one.getValue().listener != null && one.getValue().listener.asBinder().equals(token)) disconnect(one.getKey());
            }
        }
    }
}
