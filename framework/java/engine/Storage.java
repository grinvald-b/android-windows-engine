// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.Environment;
import android.os.UserHandle;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import java.io.File;
import java.util.UUID;

/** IStorageManager: the folder that all apps share. */
final class Storage {
    // TODO: let the person choose which folder of Windows this is.
    private static final File sShared = new File("/storage/emulated/0");

    Storage() {
        for (String name : new String[] {"Download", "Documents", "Pictures", "DCIM", "Music", "Movies",
                "Android/data", "Android/media", "Android/obb"}) {
            new File(sShared, name).mkdirs();
        }
    }

    boolean isCeStorageUnlocked(int user) {
        return true;
    }

    StorageVolume[] getVolumeList(int user, String name, int flags) {
        return new StorageVolume[] {new StorageVolume("emulated;0", sShared, sShared, "Internal shared storage",
                true, false, true, false, false, 0, UserHandle.of(0), (UUID) null, null, Environment.MEDIA_MOUNTED)};
    }

    void mkdirs(String name, String path) {
        String shared = sShared.getPath() + '/';
        if (!path.startsWith(shared) || path.contains("/../")) throw new SecurityException(path);
        new File(path).mkdirs();
    }

    String getPrimaryStorageUuid() {
        return StorageManager.UUID_PRIVATE_INTERNAL;
    }

    /** IStorageStatsManager: how much there is of the disk, and how much of it the app has. */
    static final class Stats {
        private final android.content.pm.ApplicationInfo mApp;

        Stats(android.content.pm.ApplicationInfo app) {
            mApp = app;
        }

        long getTotalBytes(String volume, String app) {
            return sShared.getTotalSpace();
        }

        long getFreeBytes(String volume, String app) {
            return sShared.getUsableSpace();
        }

        long getCacheQuotaBytes(String volume, int uid, String app) {
            return sShared.getTotalSpace() / 100;
        }

        private static long size(File place) {
            File[] all = place.listFiles();  // (null of a file)
            long size = all == null ? place.length() : 0;
            if (all != null) for (File one : all) if (!java.nio.file.Files.isSymbolicLink(one.toPath())) size += size(one);
            return size;
        }

        android.app.usage.StorageStats queryStatsForPackage(String volume, String name, int user, String app) {
            if (!mApp.packageName.equals(name)) throw new SecurityException("Only the app itself may ask how much room " + name + " takes");
            android.app.usage.StorageStats stats = new android.app.usage.StorageStats();
            File data = new File(mApp.dataDir), out = new File(sShared, "Android/data/" + name);
            stats.codeBytes = size(new File(mApp.sourceDir).getParentFile());
            stats.cacheBytes = size(new File(data, "cache")) + size(new File(data, "code_cache")) + size(new File(out, "cache"));
            stats.externalCacheBytes = size(new File(out, "cache"));
            stats.dataBytes = size(data) + size(out);  // (with the cache, as Android counts)
            return stats;
        }

        android.app.usage.StorageStats queryStatsForUid(String volume, int uid, String app) {
            if (uid != mApp.uid) throw new SecurityException("Only the app itself may ask how much room it takes");
            return queryStatsForPackage(volume, mApp.packageName, 0, app);
        }
    }

    long getAllocatableBytes(String volume, int flags, String name) {
        return sShared.getUsableSpace();
    }
}
