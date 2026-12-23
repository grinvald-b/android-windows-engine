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

    long getAllocatableBytes(String volume, int flags, String name) {
        return sShared.getUsableSpace();
    }
}
