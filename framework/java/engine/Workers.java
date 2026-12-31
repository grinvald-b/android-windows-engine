// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityManager;
import android.app.IApplicationThread;
import android.app.IServiceConnection;
import android.app.Notification;
import android.app.Service;
import android.app.ServiceStartArgs;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ParceledListSlice;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.res.CompatibilityInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The services of the app: the part of IActivityManager that starts, binds and stops them. */
@Kin.Shared
final class Workers {
    /** One that is bound, and its process. */
    private record Link(IServiceConnection connection, Kin.House from) {}

    private static final class Bond {  // one intent by which others are bound to a service
        final Binder token = new Binder();
        Intent intent;
        IBinder service;
        boolean published;
        boolean wantsAgain;  // onUnbind answered that it wants to hear of the next one, by onRebind
        final List<Link> connections = new ArrayList<>();
    }

    private static final class Worker {
        final Binder token = new Binder();
        ServiceInfo info;
        ComponentName name;  // with the name of the instance, if it has one
        String isolated;     // for an isolated service: its class and instance

        /** What the app hears: its service, whichever instance this is (ActiveServices of Android). */
        ComponentName told() {
            return new ComponentName(info.packageName, info.name);
        }

        Kin.House house;  // its process
        boolean stays;    // it wants to start again if its process ends
        boolean started, known;  // known: a notification tells the person of it
        int notice;
        int lastStart;
        long since;       // when it was made
        final Map<Intent.FilterComparison, Bond> bonds = new HashMap<>();
    }

    static Workers sThis;
    private final Packages mPackages;
    private final Map<ComponentName, Worker> mWorkers = new HashMap<>();
    private long mBinds;

    Workers(Packages packages) {
        mPackages = packages;
        sThis = this;
    }

    private Worker get(Intent intent, String type, String instance, boolean create) throws RemoteException {
        ResolveInfo found = mPackages.first(Packages.SERVICE, intent, type, 0);
        if (found == null) return null;
        boolean isolated = (found.serviceInfo.flags & ServiceInfo.FLAG_ISOLATED_PROCESS) != 0;
        if (instance != null && !isolated) {
            throw new IllegalArgumentException("Can't use instance name '" + instance
                    + "' with non-isolated non-sdk sandbox service '" + found.serviceInfo.name + "'");
        }
        ComponentName name = new ComponentName(found.serviceInfo.packageName,
                found.serviceInfo.name + (instance == null ? "" : ":" + instance));
        // Such a service locks its process up to run code that nobody trusts, so it may never run here,
        // where the code of Google's services is.
        if (isolated && !name.getPackageName().equals(mPackages.mApp.packageName)) {
            Main.step("isolated service not started: " + name.flattenToShortString());
            return null;
        }
        Worker worker = mWorkers.get(name);
        if (worker == null && create) {
            worker = new Worker();
            worker.info = found.serviceInfo;
            worker.name = name;
            if (isolated) worker.isolated = name.getClassName();
            mWorkers.put(name, worker);
            create(worker);
        }
        return worker;
    }

    private static void create(Worker worker) throws RemoteException {
        worker.house = Kin.of(worker.info, worker.isolated);
        worker.since = SystemClock.elapsedRealtime();
        Main.step("service " + worker.name.flattenToShortString());
        worker.house.tell(app -> app.scheduleCreateService(worker.token, worker.info,
                CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO, Activities.TOP));
    }

    private void bind(Worker worker, Bond bond, boolean again) throws RemoteException {
        long number = ++mBinds;
        worker.house.tell(app -> app.scheduleBindService(worker.token, bond.token, bond.intent, again, Activities.TOP, number));
    }

    private static void start(Worker worker, Intent intent) throws RemoteException {
        List<ServiceStartArgs> list = new ArrayList<>();
        list.add(new ServiceStartArgs(false, ++worker.lastStart, 0, intent));
        worker.house.tell(app -> app.scheduleServiceArgs(worker.token, new ParceledListSlice(list)));
    }

    private Worker byToken(IBinder token) {
        for (Worker w : mWorkers.values()) if (w.token == token) return w;
        return null;
    }

    /** Foreground services in one app can share a notification ID. */
    private void releaseNotice(Worker worker, boolean remove) {
        if (worker.notice == 0) return;
        boolean shared = false;
        for (Worker other : mWorkers.values()) {
            if (other == worker || other.notice != worker.notice
                    || !other.name.getPackageName().equals(worker.name.getPackageName())) continue;
            if (other.known) return;
            shared = true;
        }
        if (remove && !shared) Notices.remove(null, worker.notice);
        else Notices.demote(worker.notice);
    }

    private void stopIfIdle(Worker worker) throws RemoteException {
        if (worker.started) return;
        for (Bond bond : worker.bonds.values()) if (!bond.connections.isEmpty()) return;
        mWorkers.remove(worker.name);
        releaseNotice(worker, true);
        Activities.idle();
        worker.house.tell(app -> app.scheduleStopService(worker.token));
        if (!any(worker.house)) worker.house.rest();
    }

    synchronized boolean any(Kin.House house) {
        for (Worker w : mWorkers.values()) if (w.house == house) return true;
        return false;
    }

    /** A process of the app ended.  Others may need its services, and then it starts again a little later. */
    void gone(Kin.House house) {
        List<Worker> again = new ArrayList<>();
        boolean may = Kin.again(house);
        synchronized (this) {
            for (Worker worker : new ArrayList<>(mWorkers.values())) {
                boolean bound = false;
                for (Bond bond : worker.bonds.values()) {
                    bond.connections.removeIf(link -> link.from == house);
                    bound |= !bond.connections.isEmpty();
                }
                if (worker.house != house) {
                    try {
                        stopIfIdle(worker);
                    } catch (RemoteException e) {
                        throw new IllegalStateException(e);
                    }
                    continue;
                }
                mWorkers.remove(worker.name);
                releaseNotice(worker, true);
                worker.notice = 0;
                worker.known = false;
                worker.started &= worker.stays;
                if (may && (bound || worker.started)) again.add(worker);
            }
        }
        Activities.idle();
        for (Worker worker : again) Main.handler().postDelayed(() -> begin(worker), 1000);
    }

    private synchronized void begin(Worker worker) {
        if (mWorkers.containsKey(worker.name)) return;  // (the app was faster)
        boolean bound = false;
        for (Bond bond : worker.bonds.values()) bound |= !bond.connections.isEmpty();
        if (!bound && !worker.started) return;
        mWorkers.put(worker.name, worker);
        try {
            create(worker);
            if (worker.started) start(worker, null);
            for (Bond bond : worker.bonds.values()) {
                bond.published = false;
                bond.service = null;
                bind(worker, bond, false);
            }
        } catch (RemoteException e) {
            throw new IllegalStateException(e);
        }
    }

    // What follows are methods of IActivityManager.

    synchronized ComponentName startService(IApplicationThread caller, Intent intent, String type, boolean foreground,
            String name, String feature, int user) throws RemoteException {
        Kin.notIsolated("startService");
        String other = elsewhere(intent, type);
        if (other != null) {
            Door.start(other, intent, type, false);
            return name(intent, type);
        }
        Worker worker = get(intent, type, null, true);
        if (worker == null) return null;
        worker.started = true;
        start(worker, new Intent(intent));
        return worker.told();
    }

    synchronized int stopService(IApplicationThread caller, Intent intent, String type, int user)
            throws RemoteException {
        Kin.notIsolated("stopService");
        String other = elsewhere(intent, type);
        if (other != null) {
            Door.start(other, intent, type, true);
            return 1;
        }
        Worker worker = get(intent, type, null, false);
        if (worker == null) return 0;
        worker.started = false;
        stopIfIdle(worker);
        return 1;
    }

    synchronized boolean stopServiceToken(ComponentName name, IBinder token, int start) throws RemoteException {
        Worker worker = byToken(token);
        if (worker == null || start >= 0 && start != worker.lastStart) return false;
        worker.started = false;
        stopIfIdle(worker);
        return true;
    }

    int bindService(IApplicationThread caller, IBinder token, Intent intent, String type,
            IServiceConnection connection, long flags, String name, int user) throws RemoteException {
        return bindServiceInstance(caller, token, intent, type, connection, flags, null, name, user);
    }

    int bindServiceInstance(IApplicationThread caller, IBinder token, Intent intent, String type,
            IServiceConnection connection, long flags, String instance, String name, int user)
            throws RemoteException {
        Kin.notIsolated("bindService");
        if (Certificates.means(intent)) {
            connection.connected(Certificates.NAME, Services.of(android.security.IKeyChainService.class).asBinder(), null, false);
            return 1;
        }
        if (Tabs.means(intent)) {
            if (Tabs.found() == null) return 0;
            connection.connected(Tabs.NAME, Tabs.service(), null, false);
            return 1;
        }
        String other = elsewhere(intent, type);
        if (other != null) {
            Door.bind(other, intent, type, connection, flags);
            return 1;
        }
        return bind(intent, type, connection, flags, instance, Kin.of(caller));
    }

    /** The app that the service is of, if that one runs in a process of its own. */
    private String elsewhere(Intent intent, String type) {
        // The home screen has the buttons of any app in its panel.  (The app itself looks whether it may: Door.mayUse.)
        ComponentName to = intent.getComponent();
        String own = mPackages.mPackage.packageName;
        if (own.equals("engine.home") && to != null && !to.getPackageName().equals(own) && Installed.get(to.getPackageName()) != null) return to.getPackageName();
        ComponentName name = name(intent, type);
        return name != null && Door.leadsTo(name.getPackageName()) ? name.getPackageName() : null;
    }

    private ComponentName name(Intent intent, String type) {
        ResolveInfo found = mPackages.first(Packages.SERVICE, intent, type, 0);
        return found == null ? null : new ComponentName(found.serviceInfo.packageName, found.serviceInfo.name);
    }

    /** Another app binds (Door.java, which looked whether it may).  When it ends, it lets go. */
    int bindFrom(Intent intent, String type, IServiceConnection connection, long flags) throws RemoteException {
        connection.asBinder().linkToDeath(() -> {
            try {
                unbindService(connection);
            } catch (RemoteException e) {
                throw new IllegalStateException(e);
            }
        }, 0);
        return bind(intent, type, connection, flags, null, Kin.ELSEWHERE);
    }

    private synchronized int bind(Intent intent, String type, IServiceConnection connection, long flags, String instance,
            Kin.House from) throws RemoteException {
        boolean create = (flags & Context.BIND_AUTO_CREATE) != 0;
        Worker worker = get(intent, type, instance, create);
        if (worker == null) return create || mPackages.first(Packages.SERVICE, intent, type, 0) == null ? 0 : 1;
        Bond bond = worker.bonds.computeIfAbsent(new Intent.FilterComparison(intent), i -> new Bond());
        boolean first = bond.intent == null;
        if (first) bond.intent = new Intent(intent);
        bond.connections.add(new Link(connection, from));
        if (first || bond.wantsAgain) bind(worker, bond, !first);
        bond.wantsAgain = false;
        if (bond.published && bond.service != null) connection.connected(worker.told(), bond.service, null, false);
        return 1;
    }

    synchronized void publishService(IBinder token, IBinder bind, IBinder service) throws RemoteException {
        Worker worker = byToken(token);
        if (worker == null) return;
        for (Bond bond : worker.bonds.values()) {
            if (bond.token != bind || bond.published) continue;
            bond.published = true;
            bond.service = service;
            Main.step("service " + worker.name.flattenToShortString() + (service == null ? " lets nobody bind it" : " is there for " + bond.connections.size()));
            for (Link link : bond.connections) link.connection.connected(worker.told(), service, null, false);
        }
    }

    /** Called if onUnbind wants to hear of the next one that binds, who may be here already. */
    synchronized void unbindFinished(IBinder token, IBinder bind) throws RemoteException {
        Worker worker = byToken(token);
        if (worker == null) return;
        for (Bond bond : worker.bonds.values()) {
            if (bond.token != bind) continue;
            if (bond.connections.isEmpty()) bond.wantsAgain = true;
            else bind(worker, bond, true);
        }
    }

    synchronized void serviceDoneExecuting(IBinder token, int type, int start, int result) {
        Worker worker = byToken(token);
        if (worker != null && type == 1) worker.stays = result != Service.START_NOT_STICKY;  // SERVICE_DONE_EXECUTING_START
    }

    synchronized boolean unbindService(IServiceConnection connection) throws RemoteException {
        boolean found = false;
        for (Worker worker : new ArrayList<>(mWorkers.values())) {
            boolean here = false;
            if (panel(worker)) mPanel = android.os.SystemClock.uptimeMillis();
            for (Bond bond : worker.bonds.values()) {
                if (!bond.connections.removeIf(link -> link.connection.asBinder() == connection.asBinder())) continue;
                here = true;
                if (bond.connections.isEmpty()) {
                    worker.house.tell(app -> app.scheduleUnbindService(worker.token, bond.token, bond.intent));
                }
            }
            if (here) stopIfIdle(worker);
            found |= here;
        }
        if (found) Activities.given();  // (the next app may ask soon, and then this one is ready)
        Door.unbind(connection);
        return found;
    }

    synchronized void setServiceForeground(ComponentName name, IBinder token, int id, Notification notice, int flags, int type) {
        Worker worker = byToken(token);
        if (worker == null) return;
        worker.known = id != 0;
        Alarms.changed();
        if (id != 0) {
            if (worker.notice != id) releaseNotice(worker, true);
            worker.notice = id;
            if (notice != null) Notices.postForeground(id, notice);
            return;
        }
        releaseNotice(worker, (flags & 1) != 0);  // STOP_FOREGROUND_REMOVE
        if ((flags & 3) != 0) worker.notice = 0;  // (or STOP_FOREGROUND_DETACH: it stays, on its own)
        Activities.idle();
    }

    /** Is there one that the person knows of, in an app that asks to hear when the phone has started? */
    synchronized boolean boots() {
        String app = mPackages.mApp.packageName;
        boolean any = false;
        for (Worker w : mWorkers.values()) any |= w.known && w.name.getPackageName().equals(app);
        return any && mPackages.mPackage.requestedPermissions.contains("android.permission.RECEIVE_BOOT_COMPLETED")
                && !mPackages.find(Packages.RECEIVER, new Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(app), null, 0).isEmpty();
    }

    /** An app sees only its own, as on a phone. */
    synchronized List<ActivityManager.RunningServiceInfo> getServices(int most, int flags) {
        List<ActivityManager.RunningServiceInfo> all = new ArrayList<>();
        for (Worker w : mWorkers.values()) {
            if (all.size() >= most) break;
            if (!w.name.getPackageName().equals(mPackages.mApp.packageName)) continue;
            ActivityManager.RunningServiceInfo info = new ActivityManager.RunningServiceInfo();
            info.service = w.told();
            info.pid = w.house.pid();
            info.uid = w.house.user();
            info.process = w.house == Kin.FIRST ? mPackages.mApp.processName : w.house.name;
            info.foreground = w.known;
            info.started = w.started;
            info.activeSince = info.lastActivityTime = w.since;
            for (Bond bond : w.bonds.values()) info.clientCount += bond.connections.size();
            if (w.started) info.flags |= ActivityManager.RunningServiceInfo.FLAG_STARTED;
            if (w.known) info.flags |= ActivityManager.RunningServiceInfo.FLAG_FOREGROUND;
            all.add(info);
        }
        return all;
    }

    /** Does a service work that the person can see among the notifications? */
    synchronized boolean known() {
        for (Worker w : mWorkers.values()) if (w.known && Notices.seen(null, w.notice)) return true;
        return false;
    }

    /** The service of this app that another one is bound to, or null. */
    synchronized ComponentName serves() {
        for (Worker w : mWorkers.values()) {
            for (Bond bond : w.bonds.values()) for (Link link : bond.connections) if (link.from == Kin.ELSEWHERE) return w.name;
        }
        return null;
    }

    private long mPanel;  // when the panel of the home screen let go of a button of this app

    /** Whether the panel of the home screen has a button of this app now, or had it a moment ago. */
    synchronized boolean fromPanel() {
        for (Worker w : mWorkers.values()) if (panel(w)) return true;
        return mPanel != 0 && android.os.SystemClock.uptimeMillis() - mPanel < 5000;
    }

    private static boolean panel(Worker w) {
        if (!Tiles.RIGHT.equals(w.info.permission)) return false;
        for (Bond bond : w.bonds.values()) for (Link link : bond.connections) if (link.from == Kin.ELSEWHERE) return true;
        return false;
    }

    synchronized boolean any() {
        for (Worker w : mWorkers.values()) if (w.started) return true;
        return false;
    }
}
