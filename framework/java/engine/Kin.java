// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.IApplicationThread;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The processes of one app.  The first has its screens, and in it the engine does the work of
 * Android's system for all of them: it knows the services, broadcasts and notifications.  The
 * others are for services whose manifest gives them a process of their own (android:process).
 * They talk through the binder of the first (runtime/binder.cc), whose number 0 is this object.
 */
final class Kin extends Binder {
    /** Work that is one for the whole app: another process asks the first one to do it. */
    @Retention(RetentionPolicy.RUNTIME)
    @interface Shared {}

    private static final String NAME = "engine.Kin";
    private static final int ARRIVED = FIRST_CALL_TRANSACTION, SERVICE = FIRST_CALL_TRANSACTION + 1;
    private static final int THREADS = 8;  // that answer other processes; a phone has 16

    /** The name of this process, if it is not the first. */
    static String sName;
    private static IBinder sFirst;
    private static final Map<Class<?>, Object> sTheirs = new HashMap<>();
    private static final Map<String, House> sHouses = new HashMap<>();
    private static boolean sOpen;

    // ---------------------------------------------------------------- in another process
    /** This process finds the first one. */
    static void join() {
        sFirst = com.android.internal.os.BinderInternal.getContextObject();
        if (sFirst == null) throw new IllegalStateException("the first process of the app does not answer");
        serve();
    }

    /** The app in this process is ready for its services. */
    static void arrived(IApplicationThread app) throws RemoteException {
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            in.writeInterfaceToken(NAME);
            in.writeString(sName);
            in.writeStrongBinder(app.asBinder());
            sFirst.transact(ARRIVED, in, out, 0);
            out.readException();
        } finally {
            in.recycle();
            out.recycle();
        }
    }

    private static final Map<Method, Boolean> sShared = new java.util.concurrent.ConcurrentHashMap<>();

    static boolean elsewhere(Method work) {
        return sName != null && sShared.computeIfAbsent(work, w -> w.isAnnotationPresent(Shared.class)
                || w.getDeclaringClass().isAnnotationPresent(Shared.class));
    }

    /** The first process does a method of a system service. */
    static Object ask(Class<?> type, Method method, Object[] values) throws Throwable {
        try {
            return method.invoke(theirs(type), values);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    static <T> T theirs(Class<T> type) throws RemoteException {
        synchronized (sTheirs) {
            Object side = sTheirs.get(type);
            if (side == null) {
                Parcel in = Parcel.obtain(), out = Parcel.obtain();
                try {
                    in.writeInterfaceToken(NAME);
                    in.writeString(type.getName());
                    sFirst.transact(SERVICE, in, out, 0);
                    out.readException();
                    side = Wire.side(type, out.readStrongBinder());
                } finally {
                    in.recycle();
                    out.recycle();
                }
                sTheirs.put(type, side);
            }
            return type.cast(side);
        }
    }

    // ---------------------------------------------------------------- in the first process
    @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
        if (code != ARRIVED && code != SERVICE) return super.onTransact(code, in, out, flags);
        in.enforceInterface(NAME);
        if (code == ARRIVED) {
            House house;
            String name = in.readString();
            synchronized (sHouses) {
                house = sHouses.get(name);
            }
            if (house == null) throw new IllegalStateException("nobody waits for " + name);
            house.arrived(IApplicationThread.Stub.asInterface(in.readStrongBinder()));
            out.writeNoException();
            return true;
        }
        String type = in.readString();
        try {
            IInterface side = (IInterface) Services.of(Class.forName(type));
            out.writeNoException();
            out.writeStrongBinder(side.asBinder());
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException(type);
        }
        return true;
    }

    private static boolean sListens;

    /** From now on others may call this one, which is the first process. */
    static synchronized void listen() {
        if (sListens) return;
        sListens = true;
        serve();
    }

    /** From now on others may call this process. */
    private static void serve() {
        for (int i = 1; i <= THREADS; i++) {
            Thread thread = new Thread(() -> {
                Native.serve();
                // It returns when the process that keeps the binder has ended.
                if (sName == null) return;
                Web.keep(1500);
                Runtime.getRuntime().halt(0);
            }, "Binder:" + android.os.Process.myPid() + "_" + i);
            thread.setDaemon(true);
            thread.start();
        }
    }

    /** What is to be done in a process. */
    interface Order {
        void to(IApplicationThread app) throws RemoteException;
    }

    /** One process of the app, as the first one sees it. */
    static class House implements IBinder.DeathRecipient {
        private static final long PATIENCE = 60_000, REST = 30_000, LAST_WORDS = 2_000;
        final String name;
        private final int mUser;
        private IApplicationThread mApp;
        private final List<Order> mOrders = new ArrayList<>();  // from before it was ready
        private int mPid;
        private boolean mGone;
        private boolean mDone;  // nothing will come into it any more

        House(String name, int user) {
            this.name = name;
            mUser = user;
        }

        boolean isolated() {
            return android.os.Process.isIsolatedUid(user());
        }

        int user() {
            return mUser;
        }

        synchronized void tell(Order order) throws RemoteException {
            if (mGone) return;
            if (mApp == null) {
                mOrders.add(order);
                return;
            }
            // An app takes orders from the system only.
            if (!Native.actAs(android.os.Process.SYSTEM_UID)) throw new IllegalStateException("not the system");
            try {
                order.to(mApp);
            } catch (android.os.DeadObjectException e) {
                Main.step(name + " has just ended");  // (binderDied comes, and does the rest)
            } finally {
                Native.actAs(Main.UID);
            }
        }

        synchronized boolean is(IApplicationThread app) {
            return mApp != null && mApp.asBinder() == app.asBinder();
        }

        synchronized int pid() {
            return mPid;
        }

        private synchronized void arrived(IApplicationThread app) {
            Main.step("process " + mPid + " is " + name);
            try {
                app.asBinder().linkToDeath(this, 0);
                mApp = app;
                for (Order order : mOrders) tell(order);
            } catch (RemoteException e) {  // (that it has ended already; what waited for it starts again)
                Main.post(this::binderDied);
            }
            mOrders.clear();
        }

        private void begin() {
            synchronized (this) {
                mPid = Shell.process(name, mUser);
            }
            long late = SystemClock.uptimeMillis() + PATIENCE;
            Main.post(new Runnable() {
                @Override public void run() {
                    synchronized (House.this) {
                        if (mApp != null || mGone) return;
                    }
                    boolean alive = mPid > 0 && alive(mPid);
                    if (alive && SystemClock.uptimeMillis() < late) {
                        Main.handler().postDelayed(this, 500);
                        return;
                    }
                    System.err.println("engine: the process " + name + (alive ? " does not get ready" : " ended as it started"));
                    if (alive) android.os.Process.killProcess(mPid);
                    binderDied();
                }
            });
        }

        @Override public void binderDied() {
            synchronized (this) {
                if (mGone) return;
                mGone = true;
            }
            Main.step("process " + mPid + ", " + name + ", ended");
            synchronized (sHouses) {
                sHouses.remove(name, this);
            }
            Broadcasts.sThis.gone(this);
            Workers.sThis.gone(this);
        }

        /**
         * Its last service has ended.  A phone keeps such a process for a while too, but not an isolated
         * one: the next service must not find what the code of the last left there.
         */
        void rest() {
            if (isolated()) {
                synchronized (sHouses) {
                    sHouses.remove(name, this);
                    mDone = true;
                }
            }
            Main.handler().postDelayed(() -> {
                if (Workers.sThis.any(this)) return;
                synchronized (this) {
                    if (mGone || mPid <= 0) return;
                }
                android.os.Process.killProcess(mPid);
            }, isolated() ? LAST_WORDS : REST);
        }
    }

    private static boolean alive(int pid) {
        try {
            android.system.Os.kill(pid, 0);
            return true;
        } catch (Exception e) {
            if (e instanceof android.system.ErrnoException error && error.errno == android.system.OsConstants.ESRCH) return false;
            throw new IllegalStateException(e);
        }
    }

    static final House FIRST = new House(null, 0) {
        @Override int user() {
            return Main.UID;  // (which is not known yet when this class is made)
        }

        @Override void tell(Order order) throws RemoteException {
            order.to(Activities.app());
        }

        @Override int pid() {
            return android.os.Process.myPid();
        }

        @Override void rest() {}
    };

    /** Another app (Door.java). */
    static final House ELSEWHERE = new House(null, -1) {
        @Override void tell(Order order) {
            throw new IllegalStateException("another app takes no orders");
        }

        @Override void rest() {}
    };

    /** The process that a call comes from. */
    static House of(IApplicationThread caller) {
        if (caller == null) return FIRST;
        synchronized (sHouses) {
            for (House house : sHouses.values()) if (house.is(caller)) return house;
        }
        return FIRST;
    }

    private static int sIsolated;

    /**
     * What an isolated process may not ask of the system.  Its user has none of the rights of the app:
     * browsers let the code of web sites run there, and talk with it only through the service.
     */
    static void notIsolated(String what) {
        if (android.os.Process.isIsolatedUid(Services.caller())) {
            throw new SecurityException("Isolated process not allowed to call " + what);
        }
    }

    /** The process for a service; it starts if it has to.  An isolated service has one for itself. */
    static House of(ServiceInfo info, String isolated) {
        android.content.pm.ApplicationInfo app = Packages.sThis.mApp;
        if (isolated != null) {
            synchronized (sHouses) {
                return open(info.processName + ":" + isolated, android.os.Process.FIRST_ISOLATED_UID + sIsolated++ % 1000);
            }
        }
        // Google's services, which other apps ask, are in the first one, as are the services of the app itself.
        if (!info.packageName.equals(app.packageName) || info.processName == null || info.processName.equals(app.processName)) {
            return FIRST;
        }
        synchronized (sHouses) {
            House house = sHouses.get(info.processName);
            return house != null ? house : open(info.processName, Main.UID);
        }
    }

    private static House open(String name, int user) {
        if (!sOpen) {
            if (!Native.first(new Kin())) throw new IllegalStateException("no binder for other processes");
            listen();
            sOpen = true;
        }
        House house = new House(name, user);
        sHouses.put(name, house);
        house.begin();
        return house;
    }

    static List<House> houses() {
        synchronized (sHouses) {
            return new ArrayList<>(sHouses.values());
        }
    }

    private static final Map<String, ArrayDeque<Long>> sEnds = new HashMap<>();

    /** Whether a process that ended may start again: not if it does nothing but end. */
    static boolean again(House house) {
        if (house.mDone) return false;
        synchronized (sEnds) {
            ArrayDeque<Long> ends = sEnds.computeIfAbsent(house.name, n -> new ArrayDeque<>());
            long now = SystemClock.uptimeMillis();
            ends.removeIf(then -> now - then > 60_000);
            ends.add(now);
            return ends.size() < 3;
        }
    }
}
