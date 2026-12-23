// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.IThermalStatusListener;

/** Facts about the device itself. */
final class Device {
    /** IThermalService: Windows looks after the heat. */
    static final class Thermal {
        boolean registerThermalStatusListener(IThermalStatusListener listener) {
            return true;
        }

        boolean unregisterThermalStatusListener(IThermalStatusListener listener) {
            return true;
        }
    }

    /** IPowerManager: an app that runs has the screen. */
    static final class Power {
        boolean isInteractive() {
            return true;
        }

        boolean isDisplayInteractive(int display) {
            return true;
        }

        boolean isWakeLockLevelSupported(int level) {
            return true;
        }

        boolean isWakeLockLevelSupportedWithDisplayId(int level, int display) {
            return true;
        }

        boolean isIgnoringBatteryOptimizations(String app) {
            return true;
        }
    }

    /** INetworkStatsService: how much each app used the network.  Windows counts that. */
    static final class Traffic {
        Object getRateLimitCacheConfig() throws ReflectiveOperationException {
            // A class of a module, which has its own name for it.
            Class<?> type = Native.method(android.net.INetworkStatsService.class, "getRateLimitCacheConfig").getReturnType();
            Object config = Native.make(type);
            Native.field(type, "isCacheEnabled").set(config, false);
            return config;
        }

        long getUidStats(int uid, int type) {
            return -1;  // TrafficStats.UNSUPPORTED
        }

        long getIfaceStats(String name, int type) {
            return -1;
        }

        long getTotalStats(int type) {
            return -1;
        }
    }

    private Device() {}
}
