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
    private static final Map<String, Binder> sAll = new TreeMap<>(Map.of(
            Buffers.NAME + "/default", new Buffers(),
            "media.audio_flinger", new Sound.Player(),
            "media.audio_policy", new Sound.Policy()));

    static void keep() {
        for (Binder one : sAll.values()) Native.keep(one);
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
        IBinder found = sAll.get(name);
        if (found == null) Main.step("native code finds no " + name);
        return found;
    }

    @Override public Service checkService2(String name) {
        return wrap(checkService(name));
    }

    @Override public void addService(String name, IBinder service, boolean isolated, int priority) {
        Main.step("native code offers " + name);
    }

    @Override public String[] listServices(int priority) {
        return sAll.keySet().toArray(new String[0]);
    }

    @Override public void registerForNotifications(String name, IServiceCallback callback) {}

    @Override public void unregisterForNotifications(String name, IServiceCallback callback) {}

    /** "mapper" is a library: /vendor/lib64/hw/mapper.engine.so. */
    @Override public boolean isDeclared(String name) {
        return sAll.containsKey(name) || name.equals("mapper/engine");
    }

    @Override public String[] getDeclaredInstances(String type) {
        if (type.equals("mapper")) return new String[] {"engine"};
        return sAll.containsKey(type + "/default") ? new String[] {"default"} : new String[0];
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
