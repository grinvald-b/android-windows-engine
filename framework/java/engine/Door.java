// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What other apps may ask of this one.  Each app is alone in its process, and Windows keeps it in a box; a process
 * outside of all boxes passes calls of binder from one to the other, and says who calls (runtime/phone.cc).  So here
 * the user of a call is one that nobody can choose for himself, and this looks what that app may do.
 */
final class Door extends Binder {
    private static final String NAME = "engine.Door";
    private static final int BIND = FIRST_CALL_TRANSACTION, UNBIND = FIRST_CALL_TRANSACTION + 1, START = FIRST_CALL_TRANSACTION + 2,
            STOP = FIRST_CALL_TRANSACTION + 3;
    /** What the list of apps is asked.  (Numbers above those of interfaces: Android does not ask then who made the object.) */
    private static final int PUT = 0x01000001, FIND = 0x01000002;

    // ---------------------------------------------------------------- the list of apps
    private static IBinder phone() {
        return Native.numbered(Integer.parseInt(Shell.ask("phone")));
    }

    private static final Door OWN = new Door();
    private static IBinder sPut;  // the list that has it

    /** From now on others may call this app: each only what it may. */
    static synchronized IBinder open() throws RemoteException {
        IBinder phone = phone();
        if (sPut != null && sPut.isBinderAlive()) return phone;
        Kin.listen();
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            in.writeStrongBinder(OWN);
            if (!phone.transact(PUT, in, out, 0)) throw new RemoteException("nobody has a list of apps");
            int result = out.readInt();
            if (result != 0) throw new RemoteException("others cannot call this app: " + result);
        } finally {
            in.recycle();
            out.recycle();
        }
        phone.linkToDeath(() -> Main.step("the way to other apps is closed"), 0);
        sPut = phone;
        Main.step("other apps can call this one");
        return phone;
    }

    /** The door of another app, which is started if it does not run. */
    private static IBinder find(String app) throws RemoteException {
        IBinder phone = open();
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            in.writeByteArray(app.getBytes(StandardCharsets.UTF_8));
            if (!phone.transact(FIND, in, out, 0)) throw new RemoteException("nobody has a list of apps");
            int result = out.readInt();
            if (result != 0) throw new RemoteException(app + " is not there: " + result);
            return out.readStrongBinder();
        } finally {
            in.recycle();
            out.recycle();
        }
    }

    // ---------------------------------------------------------------- what this app asks of another
    private interface Words {
        void to(Parcel in);
    }

    /** One that this app is bound to. */
    private record Link(String app, Intent intent, String type, IServiceConnection connection, long flags) {}

    private static final class Other implements IBinder.DeathRecipient {
        final String app;
        // One after the other, and nobody waits: it may have to start first.
        final ExecutorService work;
        final List<Link> links = new ArrayList<>();
        final ArrayDeque<Long> ends = new ArrayDeque<>();
        IBinder door;

        Other(String app) {
            this.app = app;
            work = Executors.newSingleThreadExecutor(run -> {
                Thread thread = new Thread(run, "engine to " + app);
                thread.setDaemon(true);
                return thread;
            });
        }

        int ask(int code, Words words) throws RemoteException {
            if (door == null || !door.isBinderAlive()) {
                door = find(app);
                door.linkToDeath(this, 0);
                Main.step("the way to " + app + " is open");
            }
            Parcel in = Parcel.obtain(), out = Parcel.obtain();
            try {
                in.writeInterfaceToken(NAME);
                words.to(in);
                door.transact(code, in, out, 0);
                out.readException();
                return out.readInt();
            } finally {
                in.recycle();
                out.recycle();
            }
        }

        void bind(Link link) {
            try {
                int result = ask(BIND, in -> {
                    in.writeTypedObject(link.intent, 0);
                    in.writeString(link.type);
                    in.writeStrongBinder(link.connection.asBinder());
                    in.writeLong(link.flags);
                });
                if (result != 1) System.err.println("engine: " + app + " does not bind " + link.intent + ": " + result);
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not bind " + link.intent + ": " + e);
            }
        }

        /** As on a phone, what is still bound comes back a little later, unless it does nothing but end. */
        @Override public void binderDied() {
            Main.step(app + " has ended");
            work.execute(() -> {
                door = null;
                long now = android.os.SystemClock.uptimeMillis();
                ends.removeIf(then -> now - then > 60_000);
                ends.add(now);
                if (links.isEmpty() || ends.size() > 3) return;
                android.os.SystemClock.sleep(1000);
                for (Link link : links) bind(link);
            });
        }
    }

    private static final Map<String, Other> sOthers = new HashMap<>();

    private static Other other(String app) {
        synchronized (sOthers) {
            return sOthers.computeIfAbsent(app, Other::new);
        }
    }

    /** Whether the parts of this app run in a process of their own, which only the door leads to. */
    static boolean leadsTo(String app) {
        return Guests.apart() && Guests.has(app);
    }

    static void bind(String app, Intent intent, String type, IServiceConnection connection, long flags) {
        Link link = new Link(app, new Intent(intent), type, connection, flags);
        Other other = other(app);
        other.work.execute(() -> {
            other.links.add(link);
            other.bind(link);
        });
    }

    /** Whether it was bound to another app. */
    static void unbind(IServiceConnection connection) {
        List<Other> all;
        synchronized (sOthers) {
            all = new ArrayList<>(sOthers.values());
        }
        for (Other other : all) other.work.execute(() -> {
            if (!other.links.removeIf(link -> link.connection.asBinder() == connection.asBinder())) return;
            if (other.door == null || !other.door.isBinderAlive()) return;  // it has ended, and with it what was bound
            try {
                other.ask(UNBIND, in -> in.writeStrongBinder(connection.asBinder()));
            } catch (RemoteException e) {
                Main.step(other.app + " has ended before it was let go: " + e);
            }
        });
    }

    static void start(String app, Intent intent, String type, boolean stop) {
        Intent wanted = new Intent(intent);
        Other other = other(app);
        other.work.execute(() -> {
            try {
                other.ask(stop ? STOP : START, in -> {
                    in.writeTypedObject(wanted, 0);
                    in.writeString(type);
                });
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not start " + wanted + ": " + e);
            }
        });
    }

    // ---------------------------------------------------------------- what others ask of this app
    /** The app that calls, by the user that the phone knows it by. */
    private static String caller() {
        int user = getCallingUid();
        String[] names = user == Main.UID ? null : Packages.sThis.getPackagesForUid(user);
        if (names == null || names.length != 1) throw new SecurityException("user " + user + " is no other app");
        return names[0];
    }

    /** A part of this app that the caller may use, or null if there is none. */
    private static ServiceInfo service(String app, Intent intent, String type) {
        ResolveInfo found = Packages.sThis.first(Packages.SERVICE, intent, type, 0);
        ServiceInfo info = found == null ? null : found.serviceInfo;
        if (info == null || !info.packageName.equals(Packages.sThis.mPackage.packageName)) return null;
        if (!info.exported) throw new SecurityException(info.name + " is not for " + app);
        if (info.permission != null && Permissions.check(app, info.permission) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException(app + " needs " + info.permission + " for " + info.name);
        }
        return info;
    }

    @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
        if (code < BIND || code > STOP) return super.onTransact(code, in, out, flags);
        try {
            return serve(code, in, out);
        } catch (RemoteException e) {
            throw e.rethrowAsRuntimeException();
        }
    }

    private static boolean serve(int code, Parcel in, Parcel out) throws RemoteException {
        in.enforceInterface(NAME);
        String app = caller();
        int result = 0;
        if (code == UNBIND) {
            result = Workers.sThis.unbindService(IServiceConnection.Stub.asInterface(in.readStrongBinder())) ? 1 : 0;
        } else {
            Intent intent = (Intent) in.readTypedObject(Intent.CREATOR);
            String type = in.readString();
            intent.setExtrasClassLoader(Packages.class.getClassLoader());
            ServiceInfo info = service(app, intent, type);
            if (info != null) {
                Main.step(app + " asks for " + info.name);
                intent.setComponent(new ComponentName(info.packageName, info.name));
                if (code == BIND) result = Workers.sThis.bindFrom(intent, type, IServiceConnection.Stub.asInterface(in.readStrongBinder()), in.readLong());
                if (code == START) result = Workers.sThis.startService(null, intent, type, false, app, null, 0) != null ? 1 : 0;
                if (code == STOP) result = Workers.sThis.stopService(null, intent, type, 0);
            }
        }
        out.writeNoException();
        out.writeInt(result);
        return true;
    }
}
