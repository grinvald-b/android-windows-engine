// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.Binder;
import android.os.IBinder;
import android.os.IClientCallback;
import android.os.IServiceCallback;
import android.os.Service;
import android.os.ServiceWithMetadata;

import java.util.Map;
import java.util.TreeMap;

/** The services that native code finds.  They read parcels, as those of a phone do. */
final class NativeServices extends android.os.IServiceManager.Stub {
    private static final Map<String, IBinder> sAll = new TreeMap<>(Map.of(
            Buffers.NAME + "/default", new Buffers(),
            "media.audio_flinger", new Sound.Player(),
            "media.audio_policy", new Sound.Policy(),
            "package_native", new Features(),
            "permission_checker", new Checker(),
            "SurfaceFlingerAIDL", new Composer(),
            "activity", new Activity(),
            "sensorservice", new Sensors(),
            "media.camera", new NoVendorTags()));

    /**
     * The part of the activity manager that native code knows: players wait for it without an end.
     * The numbers are the first methods of IActivityManager.aidl, which says that they stay so.
     */
    private static final class Activity extends Binder {
        private static final String NAME = "android.app.IActivityManager";

        Activity() {
            attachInterface(null, NAME);
        }

        @Override protected boolean onTransact(int code, android.os.Parcel in, android.os.Parcel out, int flags) {
            if (code > 15) {
                try {
                    return super.onTransact(code, in, out, flags);
                } catch (Exception e) {
                    return false;
                }
            }
            in.enforceInterface(NAME);
            if (out == null) return true;
            out.writeNoException();
            switch (code) {
                case 1:  // openContentUri
                    android.os.ParcelFileDescriptor file = null;
                    try {
                        file = android.app.ActivityThread.currentApplication().getContentResolver()
                                .openFileDescriptor(android.net.Uri.parse(in.readString()), "r");
                    } catch (Exception e) {
                        System.err.println("engine: a player opens no " + e);
                    }
                    out.writeInt(file == null ? 0 : 1);
                    if (file != null) file.writeToParcel(out, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
                    break;
                case 4:  // registerUidObserverForUids
                    out.writeStrongBinder(new Binder());
                    break;
                case 7:  // isUidActive
                    out.writeInt(1);
                    break;
                case 8:  // getUidProcessState
                    out.writeInt(Activities.TOP);
                    break;
                case 9:  // checkPermission
                    String right = in.readString();
                    in.readInt();  // the process
                    out.writeInt(Permissions.check(in.readInt(), right));
                    break;
                case 15:  // getRunningAppProcesses
                    out.writeInt(0);
                    break;
                default:
                    break;
            }
            return true;
        }
    }

    /**
     * The first look at the list of cameras asks for tags of the maker of the phone, and waits five
     * seconds for whoever answers.  The error is the one for "there are none".
     */
    private static final class NoVendorTags extends Binder {
        private static final int ERROR_DISCONNECTED = 4;  // (ICameraService.aidl)

        NoVendorTags() {
            attachInterface(null, "android.hardware.ICameraService");
        }

        @Override protected boolean onTransact(int code, android.os.Parcel in, android.os.Parcel out, int flags) {
            if (code > LAST_CALL_TRANSACTION) {
                try {
                    return super.onTransact(code, in, out, flags);
                } catch (Exception e) {
                    return false;
                }
            }
            in.enforceInterface("android.hardware.ICameraService");
            if (out != null) out.writeException(new android.os.ServiceSpecificException(ERROR_DISCONNECTED, "native code has no cameras here"));
            return true;
        }
    }

    /**
     * A computer has no sensors that a phone's app would want.  But games and players made with
     * native code wait for whoever says so: five minutes for each question.
     * The numbers are those of libs/sensor/ISensorServer.cpp.
     */
    private static final class Sensors extends Binder {
        private static final String NAME = "android.gui.SensorServer";

        Sensors() {
            attachInterface(null, NAME);
        }

        @Override protected boolean onTransact(int code, android.os.Parcel in, android.os.Parcel out, int flags) {
            if (code < 1 || code > 10) {
                try {
                    return super.onTransact(code, in, out, flags);
                } catch (Exception e) {
                    return false;
                }
            }
            in.enforceInterface(NAME);
            if (out == null) return true;
            switch (code) {
                case 2:  // createSensorEventConnection
                    out.writeStrongBinder(new Events());
                    break;
                case 5:  // createSensorDirectConnection
                    out.writeStrongBinder(null);
                    break;
                case 6:  // setOperationParameter: it cannot
                    out.writeInt(-38);
                    break;
                default:  // an empty list, or no
                    out.writeInt(0);
                    break;
            }
            return true;
        }
    }

    /** Where the events of sensors would come from. */
    private static final class Events extends Binder {
        private static final String NAME = "android.gui.SensorEventConnection";
        private final java.io.FileDescriptor mRead = new java.io.FileDescriptor(), mWrite = new java.io.FileDescriptor();

        Events() {
            attachInterface(null, NAME);
            try {
                android.system.Os.socketpair(android.system.OsConstants.AF_UNIX, android.system.OsConstants.SOCK_SEQPACKET, 0, mRead, mWrite);
            } catch (Exception e) {
                System.err.println("engine: " + e);
            }
        }

        @Override protected boolean onTransact(int code, android.os.Parcel in, android.os.Parcel out, int flags) {
            if (code < 1 || code > 6) {
                try {
                    return super.onTransact(code, in, out, flags);
                } catch (Exception e) {
                    return false;
                }
            }
            in.enforceInterface(NAME);
            if (out == null) return true;
            if (code == 1) {
                out.writeFileDescriptor(mRead);
            } else {
                out.writeInt(code == 2 || code == 3 ? -22 : 0);  // (there is no such sensor)
            }
            return true;
        }

        @Override protected void finalize() {
            try {
                android.system.Os.close(mRead);
                android.system.Os.close(mWrite);
            } catch (Exception e) {
                // (they were not made)
            }
        }
    }

    /** Native code waits without an end for whoever puts the screen together.  Here nobody does that for it. */
    private static final class Composer extends Binder {
        private static final String NAME = "android.gui.ISurfaceComposer";

        Composer() {
            attachInterface(null, NAME);
        }

        @Override protected boolean onTransact(int code, android.os.Parcel in, android.os.Parcel out, int flags) {
            if (code != 2) {
                try {
                    return super.onTransact(code, in, out, flags);
                } catch (Exception e) {
                    return false;
                }
            }
            in.enforceInterface(NAME);  // createDisplayEventConnection
            out.writeNoException();
            out.writeStrongBinder(new Frames());
            return true;
        }
    }

    /**
     * Tells native code when to draw the next picture (AChoreographer): Flutter and games wait for
     * it.  What is written is DisplayEventReceiver::Event of libs/gui/include/gui/DisplayEventReceiver.h.
     */
    private static final class Frames extends Binder {
        private static final String NAME = "android.gui.IDisplayEventConnection";
        private static final long FRAME = 1_000_000_000 / 60;

        private final Ticks mTicks = new Ticks();

        Frames() {
            attachInterface(null, NAME);
        }

        @Override protected boolean onTransact(int code, android.os.Parcel in, android.os.Parcel out, int flags) {
            if (code < 1 || code > 5) {
                try {
                    return super.onTransact(code, in, out, flags);
                } catch (Exception e) {
                    return false;
                }
            }
            in.enforceInterface(NAME);
            if (out != null && code != 3) out.writeNoException();
            switch (code) {
                case 1:  // stealReceiveChannel: a BitTube
                    out.writeInt(1);
                    out.writeFileDescriptor(mTicks.mRead);
                    out.writeFileDescriptor(mTicks.mWrite);
                    break;
                case 2:  // setVsyncRate
                    mTicks.each(Math.max(0, in.readInt()));
                    break;
                case 3:  // requestNextVsync
                    mTicks.ask(1);
                    break;
                case 4:  // getLatestVsyncEventData
                    long now = System.nanoTime() / FRAME * FRAME;
                    out.writeInt(1);
                    out.writeLong(FRAME);
                    out.writeInt(0);
                    out.writeInt(1);
                    out.writeLong(Ticks.sCount);
                    out.writeLong(now + FRAME);
                    out.writeLong(now + 2 * FRAME);
                    break;
                default:  // getSchedulingPolicy
                    for (int word : new int[] {1, 12, 0, 0}) out.writeInt(word);
                    break;
            }
            return true;
        }

        @Override protected void finalize() {
            mTicks.end();
        }

        /**
         * What the clock does for one connection.  It does not know the connection, not even weakly: to look at
         * something 60 times a second while the garbage collector marks what is in use is to use it, so on a slow
         * computer a connection that nobody has any more would never go away.
         */
        private static final class Ticks implements Runnable {
            private static final int SIZE = 224, VSYNC = 'v' << 24 | 's' << 16 | 'y' << 8 | 'n';
            private static android.os.Handler sClock;
            static volatile int sCount;

            final java.io.FileDescriptor mRead = new java.io.FileDescriptor(), mWrite = new java.io.FileDescriptor();
            private long mNext;       // the picture that somebody waits for, or 0
            private int mEach;        // 1: all of them, 2: every second one, 0: only what is asked for
            private boolean mEnded;

            Ticks() {
                try {
                    android.system.Os.socketpair(android.system.OsConstants.AF_UNIX, android.system.OsConstants.SOCK_SEQPACKET, 0, mRead, mWrite);
                    android.system.Os.fcntlInt(mRead, android.system.OsConstants.F_SETFL, android.system.OsConstants.O_NONBLOCK);
                    android.system.Os.fcntlInt(mWrite, android.system.OsConstants.F_SETFL, android.system.OsConstants.O_NONBLOCK);
                } catch (Exception e) {
                    System.err.println("engine: " + e);
                }
            }

            private static synchronized android.os.Handler clock() {
                if (sClock == null) {
                    android.os.HandlerThread thread = new android.os.HandlerThread("frames", android.os.Process.THREAD_PRIORITY_DISPLAY);
                    thread.start();
                    sClock = new android.os.Handler(thread.getLooper());
                }
                return sClock;
            }

            synchronized void each(int frames) {
                mEach = frames;
                if (frames > 0) ask(1);
            }

            synchronized void ask(int frames) {
                if (mNext != 0 || mEnded) return;
                mNext = (System.nanoTime() / FRAME + frames) * FRAME;
                clock().postAtTime(this, mNext / 1_000_000);
            }

            /** (In the thread of the clock, which is the only one that counts.) */
            @Override public synchronized void run() {
                if (mEnded) return;
                long at = mNext;
                mNext = 0;
                int count = ++sCount;
                java.nio.ByteBuffer event = java.nio.ByteBuffer.allocate(SIZE).order(java.nio.ByteOrder.nativeOrder());
                event.putInt(0, VSYNC).putLong(16, at).putInt(24, count);
                event.putLong(32, FRAME).putInt(44, 1).putLong(56, count).putLong(64, at + FRAME).putLong(72, at + 2 * FRAME);
                try {
                    android.system.Os.write(mWrite, event);
                } catch (Exception e) {
                    // Whoever has not read many of them wants the later ones all the same; this one is left out, as on a phone.
                    boolean full = e instanceof android.system.ErrnoException error && error.errno == android.system.OsConstants.EAGAIN;
                    if (!full) {
                        System.err.println("engine: nobody hears of the frames any more: " + e);
                        return;
                    }
                }
                if (mEach > 0) ask(mEach);
            }

            /** (Not while a frame is told: the number of the file could be that of another one by then.) */
            synchronized void end() {
                mEnded = true;
                clock().removeCallbacks(this);
                try {
                    android.system.Os.close(mRead);
                    android.system.Os.close(mWrite);
                } catch (Exception e) {
                    System.err.println("engine: the end of a connection to the frames: " + e);
                }
            }
        }
    }

    /** What the codecs ask about this phone. */
    private static final class Features extends android.content.pm.IPackageManagerNative.Stub {

        @Override public String[] getNamesForUids(int[] uids) {
            String[] names = new String[uids.length];
            for (int i = 0; i < uids.length; i++) names[i] = uids[i] == android.os.Process.myUid() ? app() : "";
            return names;
        }

        @Override public android.content.pm.PackageInfoNative getPackageInfoWithSigningInfo(String name, int user) {
            return null;
        }

        @Override public android.content.pm.PackageInfoNative[] getPackageInfoWithSigningInfoForUid(int uid) {
            return new android.content.pm.PackageInfoNative[0];
        }

        @Override public int getPackageUid(String name, long flags, int user) {
            return name.equals(app()) ? Main.UID : -1;
        }

        @Override public int checkPermission(String right, String name, int user) {
            return android.app.ActivityThread.currentApplication() == null ? -1
                    : android.app.ActivityThread.currentApplication().checkSelfPermission(right);
        }

        @Override public String getInstallerForPackage(String name) {
            return "";
        }

        @Override public long getVersionCodeForPackage(String name) {
            return 0;
        }

        @Override public int getTargetSdkVersionForPackage(String name) {
            return dalvik.system.VMRuntime.getRuntime().getTargetSdkVersion();
        }

        @Override public boolean isPackageDebuggable(String name) {
            return false;
        }

        @Override public boolean[] isAudioPlaybackCaptureAllowed(String[] names) {
            return new boolean[names.length];
        }

        @Override public int getLocationFlags(String name) {
            return 0;
        }

        @Override public String getModuleMetadataPackageName() {
            return "";
        }

        @Override public boolean hasSha256SigningCertificate(String name, byte[] certificate) {
            return false;
        }

        @Override public boolean hasSystemFeature(String name, int version) {
            return name.equals("android.hardware.touchscreen");
        }

        @Override public void registerStagedApexObserver(android.content.pm.IStagedApexObserver observer) {}

        @Override public void unregisterStagedApexObserver(android.content.pm.IStagedApexObserver observer) {}

        @Override public android.content.pm.StagedApexInfo[] getStagedApexInfos() {
            return new android.content.pm.StagedApexInfo[0];
        }

        private static String app() {
            return android.app.ActivityThread.currentPackageName();
        }
    }

    /** Before a recording, and before a provider gives anything: whether the person allowed it to whom it is for. */
    private static final class Checker extends android.permission.IPermissionChecker.Stub {
        @Override public int checkPermission(String right, android.content.AttributionSourceState who, String why,
                boolean deliver, boolean start, boolean from, int operation) {
            // Each app of the chain needs it: who asks here, and for whom that one asks.  What gives the data itself (from) does not.
            boolean gives = from;
            for (android.content.AttributionSourceState one = who; one != null; one = one.next == null || one.next.length == 0 ? null : one.next[0]) {
                int uid = one.uid < 0 ? android.os.Process.myUid() : one.uid;  // (native code leaves it to the service)
                if (!gives && Permissions.check(uid, right) != 0) return 2;  // denied
                gives = false;
            }
            return 0;
        }

        @Override public void finishDataDelivery(int operation, android.content.AttributionSourceState who, boolean from) {}

        @Override public int checkOp(int operation, android.content.AttributionSourceState who, String why, boolean deliver, boolean start) {
            return 0;
        }
    }

    static void keep() {
        for (IBinder one : sAll.values()) Native.keep(one);
    }

    static IBinder await(String name, long milliseconds) {
        long end = android.os.SystemClock.uptimeMillis() + milliseconds;
        synchronized (sAll) {
            while (!sAll.containsKey(name)) {
                long left = end - android.os.SystemClock.uptimeMillis();
                if (left <= 0) return null;
                try {
                    sAll.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            return sAll.get(name);
        }
    }

    private static Service wrap(IBinder binder) {
        ServiceWithMetadata found = new ServiceWithMetadata();
        found.service = binder;
        return Service.serviceWithMetadata(found);
    }

    @Override public IBinder getService(String name) {
        return checkService(name);
    }

    @Override public Service getService2(String name) {
        return wrap(checkService(name));
    }

    @Override public IBinder checkService(String name) {
        IBinder found;
        synchronized (sAll) { found = sAll.get(name); }
        if (found == null) found = Players.find(name);
        if (found == null) Main.step("native code finds no " + name);
        return found;
    }

    @Override public Service checkService2(String name) {
        return wrap(checkService(name));
    }

    static void put(String name, IBinder service) {
        synchronized (sAll) {
            sAll.put(name, service);
            sAll.notifyAll();
        }
        tell(name, service);
    }

    /** Those that wait for a service. */
    private static final java.util.List<Map.Entry<String, IServiceCallback>> sWaiting =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    private static void tell(String name, IBinder service) {
        for (Map.Entry<String, IServiceCallback> one : sWaiting) {
            if (!one.getKey().equals(name)) continue;
            try {
                one.getValue().onRegistration(name, service);
            } catch (Exception e) {
                System.err.println("engine: " + name + ": " + e);
            }
        }
    }

    @Override public void addService(String name, IBinder service, boolean isolated, int priority) {
        put(name, service);
    }

    @Override public String[] listServices(int priority) {
        synchronized (sAll) { return sAll.keySet().toArray(new String[0]); }
    }

    @Override public void registerForNotifications(String name, IServiceCallback callback) {
        Main.step("native code waits for " + name);
        sWaiting.add(Map.entry(name, callback));
        IBinder there;
        synchronized (sAll) { there = sAll.get(name); }
        if (there == null) return;
        try {
            callback.onRegistration(name, there);
        } catch (Exception e) {
            System.err.println("engine: " + name + ": " + e);
        }
    }

    @Override public void unregisterForNotifications(String name, IServiceCallback callback) {
        sWaiting.removeIf(one -> one.getValue().asBinder() == callback.asBinder());
    }

    /** "mapper" is a library: /vendor/lib64/hw/mapper.engine.so. */
    @Override public boolean isDeclared(String name) {
        synchronized (sAll) { return sAll.containsKey(name) || Players.known(name) || name.equals("mapper/engine"); }
    }

    @Override public String[] getDeclaredInstances(String type) {
        if (type.equals("mapper")) return new String[] {"engine"};
        if (Players.CODECS.startsWith(type + "/")) return new String[] {"software"};
        synchronized (sAll) { return sAll.containsKey(type + "/default") ? new String[] {"default"} : new String[0]; }
    }

    @Override public String updatableViaApex(String name) {
        return null;
    }

    @Override public String[] getUpdatableNames(String apex) {
        return new String[0];
    }

    @Override public android.os.ConnectionInfo getConnectionInfo(String name) {
        return null;
    }

    @Override public void registerClientCallback(String name, IBinder service, IClientCallback callback) {}

    @Override public void tryUnregisterService(String name, IBinder service) {}

    @Override public android.os.ServiceDebugInfo[] getServiceDebugInfo() {
        return new android.os.ServiceDebugInfo[0];
    }

    @Override public boolean checkServiceAccess(android.os.IServiceManager.CallerContext caller, String name, String right) {
        return true;
    }
}
