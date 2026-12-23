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

        boolean isPowerSaveMode() {
            return Battery.saves();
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

    /** No app learns the number of a phone. */
    static final class Number {
        String getSerial() {
            return android.os.Build.UNKNOWN;
        }

        String getSerialForPackage(String app, String part) {
            return android.os.Build.UNKNOWN;
        }
    }

    /**
     * ITelephony of a phone without a SIM card and out of reach of any network.  (Most of its
     * methods may say null then, and that is what a method says that is not here.)
     */
    static final class Radio {
        String getNetworkCountryIsoForPhone(int slot) {
            return "";  // "or empty string if not available", never null
        }
    }

    /** INetworkStatsService: how much each app used the network.  Windows counts that. */
    static final class Traffic {
        Object getRateLimitCacheConfig() throws ReflectiveOperationException {
            // A class of a module, which has its own name for it.
            Class<?> type = Native.method(android.net.INetworkStatsService.class, "getRateLimitCacheConfig").getReturnType();
            // {isCacheEnabled, expiryDurationMs, maxEntries}, which cannot be changed later: no cache.
            java.lang.reflect.Constructor<?> maker = type.getDeclaredConstructors()[0];
            Class<?>[] wanted = maker.getParameterTypes();
            Object[] values = new Object[wanted.length];
            for (int i = 0; i < values.length; i++) {
                values[i] = wanted[i] == boolean.class ? false : wanted[i] == long.class ? (Object) 0L : (Object) 0;
            }
            maker.setAccessible(true);
            Object config = maker.newInstance(values);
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
