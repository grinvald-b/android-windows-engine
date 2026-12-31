// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.IThermalStatusListener;

/** Facts about the device itself. */
final class Device {
    static final String CONTRAST = "high_text_contrast_enabled";

    /** IAccessibilityManager: how a reader of the screen marks things, as every phone answers, and whether words have a strong contrast. */
    static final class Marks {
        private static final int READER = 1, STRONG_WORDS = 4;  // AccessibilityManager's STATE_FLAG_ACCESSIBILITY_ENABLED and STATE_FLAG_HIGH_TEXT_CONTRAST_ENABLED
        private static boolean sReader;
        /** And what each of them was told last. */
        private static final java.util.Map<android.view.accessibility.IAccessibilityManagerClient, Integer> sClients = new java.util.HashMap<>();

        private static int state() {
            return ("1".equals(Store.get("secure", CONTRAST)) ? STRONG_WORDS : 0) | (sReader ? READER : 0);
        }

        /** Something reads the screen: apps that draw everything themselves (Flutter) tell of their buttons only then. */
        static void read() {
            sReader = true;
            changed();
        }

        /** The state in the upper half; the lower one is for the events that a reader of the screen wants, and there is none. */
        long addClient(android.view.accessibility.IAccessibilityManagerClient client, int user) {
            synchronized (sClients) {
                int state = state();
                sClients.put(client, state);
                Main.step("how words look: " + state);
                return (long) state << 32;
            }
        }

        boolean removeClient(android.view.accessibility.IAccessibilityManagerClient client, int user) {
            synchronized (sClients) {
                return sClients.remove(client) != null;
            }
        }

        static void changed() {
            synchronized (sClients) {
                int state = state();
                sClients.replaceAll((client, told) -> {
                    if (told == state) return told;
                    Main.step("how words look now: " + state);
                    try {
                        client.setState(state);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    return state;
                });
            }
        }

        int getFocusColor() {
            return 0xBF39B500;
        }

        int getFocusStrokeWidth() {
            return Math.round(4 * android.content.res.Resources.getSystem().getDisplayMetrics().density);
        }
    }

    /** Report only the Android image's own patch level. Windows has no Android vendor or kernel SPL. */
    static final class SecurityState {
        android.os.Bundle getGlobalSecurityState() {
            android.os.Bundle state = new android.os.Bundle();
            String patch = android.os.Build.VERSION.SECURITY_PATCH;
            if (patch != null && !patch.isEmpty())
                state.putString(android.os.SecurityStateManager.KEY_SYSTEM_SPL, patch);
            return state;
        }
    }

    /** IThermalService: Windows looks after the heat. */
    static final class Thermal {
        boolean registerThermalStatusListener(IThermalStatusListener listener) {
            return true;
        }

        boolean unregisterThermalStatusListener(IThermalStatusListener listener) {
            return true;
        }

        /** Windows does not say how warm it is, and this is how a phone without that says it. */
        float getThermalHeadroom(int seconds) {
            return Float.NaN;
        }

        /** By status, from "none" to "shutdown".  1 is where it becomes severe, by definition. */
        float[] getThermalHeadroomThresholds() {
            float[] result = new float[android.os.PowerManager.THERMAL_STATUS_SHUTDOWN + 1];
            java.util.Arrays.fill(result, Float.NaN);
            result[android.os.PowerManager.THERMAL_STATUS_SEVERE] = 1;
            return result;
        }
    }

    /**
     * IHintManager: an app can say how long the work for a picture takes, so that the processor becomes faster or
     * slower in time.  Windows decides that by itself, so this answers as phones whose processor takes no hints.
     * (There the service is never missing, and native code that asks for it waits until it is there.)
     */
    static final class Hints {
        android.os.IHintManager.HintManagerClientData registerClient(android.os.IHintManager.IHintManagerClient client) {
            return getClientData();
        }

        android.os.IHintManager.HintManagerClientData getClientData() {
            android.hardware.power.SupportInfo none = new android.hardware.power.SupportInfo();
            none.compositionData = new android.hardware.power.SupportInfo.CompositionDataSupportInfo();
            none.headroom = new android.hardware.power.SupportInfo.HeadroomSupportInfo();
            android.os.IHintManager.HintManagerClientData data = new android.os.IHintManager.HintManagerClientData();
            data.supportInfo = none;
            data.preferredRateNanos = -1;
            data.maxGraphicsPipelineThreads = data.maxCpuHeadroomThreads = 5;
            return data;
        }

        android.os.IHintManager.SessionCreationReturn createHintSessionWithConfig(android.os.IBinder token, int tag,
                android.os.SessionCreationConfig wanted, android.hardware.power.SessionConfig config) {
            throw new UnsupportedOperationException("PowerHintSessions are not supported!");
        }

        android.hardware.power.CpuHeadroomResult getCpuHeadroom(android.os.CpuHeadroomParamsInternal wanted) {
            throw new UnsupportedOperationException();
        }

        long getCpuHeadroomMinIntervalMillis() {
            throw new UnsupportedOperationException();
        }

        android.hardware.power.GpuHeadroomResult getGpuHeadroom(android.os.GpuHeadroomParamsInternal wanted) {
            throw new UnsupportedOperationException();
        }

        long getGpuHeadroomMinIntervalMillis() {
            throw new UnsupportedOperationException();
        }
    }

    /** IPowerManager: an app that runs has the screen. */
    static final class Power {
        private final java.util.Map<android.os.IBinder, Integer> mLocks = new java.util.HashMap<>();

        /** What an app holds while it works or shows something: Windows does not sleep then, and leaves the screen on. */
        private synchronized void lock(android.os.IBinder lock, int flags) {
            mLocks.put(lock, flags & android.os.PowerManager.WAKE_LOCK_LEVEL_MASK);
            tell();
        }

        private void tell() {
            boolean works = mLocks.containsValue(android.os.PowerManager.PARTIAL_WAKE_LOCK), shows = false;
            for (int kind : new int[] {android.os.PowerManager.SCREEN_DIM_WAKE_LOCK, android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK,
                    android.os.PowerManager.FULL_WAKE_LOCK}) shows |= mLocks.containsValue(kind);
            Desktop.awake(1, works);
            Desktop.awake(4, shows);
        }

        void acquireWakeLock(android.os.IBinder lock, int flags, String tag, String app, android.os.WorkSource who, String history, int display,
                android.os.IWakeLockCallback heard) {
            lock(lock, flags);
        }

        void acquireWakeLockAsync(android.os.IBinder lock, int flags, String tag, String app, android.os.WorkSource who, String history) {
            lock(lock, flags);
        }

        synchronized void releaseWakeLock(android.os.IBinder lock, int flags) {
            if (mLocks.remove(lock) != null) tell();
        }

        void releaseWakeLockAsync(android.os.IBinder lock, int flags) {
            releaseWakeLock(lock, flags);
        }

        boolean isInteractive() {
            return true;
        }

        boolean isPowerSaveMode() {
            return Battery.saves();
        }

        /** Windows saves power without taking anything from the apps, so for each kind of work nothing changes. */
        android.os.PowerSaveState getPowerSaveState(int work) {
            return new android.os.PowerSaveState.Builder().setGlobalBatterySaverEnabled(Battery.saves()).build();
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

    /** IDeviceIdleController: nothing here sleeps while an app is open, so none has to be on a list for that. */
    static final class Idle {
        boolean isPowerSaveWhitelistApp(String app) {
            return true;
        }

        boolean isPowerSaveWhitelistExceptIdleApp(String app) {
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

    /** IUsageStatsManager: no app is put to sleep. */
    static final class Usage {
        int getAppStandbyBucket(String app, String caller, int user) {
            return android.app.usage.UsageStatsManager.STANDBY_BUCKET_ACTIVE;
        }
    }

    /** ISub, the list of SIM cards: there is none.  (0 would be the number of a card, and that of its slot.) */
    static final class Sims {
        private static final int NONE = -1;  // SubscriptionManager.INVALID_SUBSCRIPTION_ID, INVALID_SIM_SLOT_INDEX and INVALID_PHONE_INDEX

        int getDefaultSubId() {
            return NONE;
        }

        int getDefaultSubIdAsUser(int user) {
            return NONE;
        }

        int getDefaultDataSubId() {
            return NONE;
        }

        int getDefaultVoiceSubId() {
            return NONE;
        }

        int getDefaultVoiceSubIdAsUser(int user) {
            return NONE;
        }

        int getDefaultSmsSubId() {
            return NONE;
        }

        int getDefaultSmsSubIdAsUser(int user) {
            return NONE;
        }

        int getActiveDataSubscriptionId() {
            return NONE;
        }

        int getPreferredDataSubscriptionId() {
            return NONE;
        }

        int getEnabledSubscriptionId(int slot) {
            return NONE;
        }

        int getSubId(int slot) {
            return NONE;
        }

        int getSlotIndex(int card) {
            return NONE;
        }

        int getPhoneId(int card) {
            return NONE;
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

        /** No cell: TelephonyManager makes null of it. */
        android.telephony.CellIdentity getCellLocation(String app, String tag) {
            return new android.telephony.CellIdentityGsm();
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

        // No numbers: for the app that is TrafficStats.UNSUPPORTED.
        Object getUidStats(int uid) {
            return null;
        }

        Object getIfaceStats(String name) {
            return null;
        }

        Object getTotalStats() {
            return null;
        }
    }

    private Device() {}
}
