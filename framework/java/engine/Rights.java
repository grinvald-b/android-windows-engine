// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.pm.PackageManager;

import java.util.HashMap;
import java.util.Map;

/**
 * The permissions that Android's services demand before they do anything (ConnectivityService,
 * WifiServiceImpl, VibratorManagerService and PowerManagerService of Android 17).  Without them an app gets a
 * SecurityException, whether the engine does the work or not.
 */
final class Rights {
    private static final String ANDROID = "android.permission.";
    private static final Map<String, String> sNeeded = new HashMap<>();

    private static void need(String right, String service, String type, String methods) {
        for (String method : methods.trim().split("\\s+")) sNeeded.put(type + '.' + method, right + ' ' + service);
    }

    static {
        need("ACCESS_NETWORK_STATE", "ConnectivityService", "android.net.IConnectivityManager", """
                getActiveLinkProperties getActiveNetwork getActiveNetworkInfo getAllNetworkInfo getAllNetworks
                getDefaultNetworkCapabilitiesForUser getLinkProperties getLinkPropertiesForType getMultipathPreference
                getNetworkCapabilities getNetworkForType getNetworkInfo getNetworkInfoForUid
                getRestrictBackgroundStatusByCaller isActiveNetworkMetered isNetworkSupported listenForNetwork
                pendingListenForNetwork reportNetworkConnectivity requestBandwidthUpdate""");
        need("CHANGE_NETWORK_STATE", "ConnectivityService", "android.net.IConnectivityManager",
                "pendingRequestForNetwork requestNetwork requestRouteToHostAddress");
        need("ACCESS_WIFI_STATE", "WifiService", "android.net.wifi.IWifiManager", """
                addSuggestionUserApprovalStatusListener getConfiguredNetworks getConnectionInfo getDhcpInfo
                getNetworkSuggestions getWifiApEnabledState getWifiEnabledState isFeatureSupported isMulticastEnabled
                isScanAlwaysAvailable isScanThrottleEnabled isWifiPasspointEnabled registerScanResultsCallback
                registerSubsystemRestartCallback registerSuggestionConnectionStatusListener""");
        need("CHANGE_WIFI_STATE", "WifiService", "android.net.wifi.IWifiManager", """
                addNetworkSuggestions addOrUpdateNetwork disableNetwork disconnect enableNetwork reassociate reconnect
                removeNetwork removeNetworkSuggestions setWifiEnabled startLocalOnlyHotspot startScan""");
        need("VIBRATE", "vibrate", "android.os.IVibratorManagerService", "vibrate");
        need("WAKE_LOCK", "", "android.os.IPowerManager", "acquireWakeLock acquireWakeLockAsync releaseWakeLock");
    }

    static void demand(String type, String method, Object[] values) {
        String needed = sNeeded.get(type + '.' + method);
        if (needed == null) return;
        String[] parts = needed.split(" ", 2);
        String right = parts[0];
        // Who only wants to hear of the network that apps use anyway does not ask for one.
        if (method.equals("requestNetwork") && !demandsOne((Integer) values[2])) right = "ACCESS_NETWORK_STATE";
        if (Permissions.check(ANDROID + right) == PackageManager.PERMISSION_GRANTED) return;
        // (Android takes the right to change the settings for this one too.)
        if (right.equals("CHANGE_NETWORK_STATE")
                && Permissions.check(ANDROID + "WRITE_SETTINGS") == PackageManager.PERMISSION_GRANTED) return;
        throw new SecurityException((parts[1].isEmpty() ? "" : parts[1] + ": ") + "Neither user " + android.os.Process.myUid()
                + " nor current process has " + ANDROID + right + ".");
    }

    private static boolean demandsOne(int type) {
        String name = android.net.NetworkRequest.Type.values()[type].name();
        return !name.equals("TRACK_DEFAULT") && !name.equals("LISTEN_FOR_BEST");
    }

    /** Whether this process may reach the internet: for the app, or for Google's services, which run in it too. */
    static boolean internet(Installed app) {
        if (app.pkg.requestedPermissions.contains(ANDROID + "INTERNET")) return true;
        for (Installed guest : Guests.all()) {
            if (guest.pkg.requestedPermissions.contains(ANDROID + "INTERNET")) return true;
        }
        return false;
    }

    private Rights() {}
}
