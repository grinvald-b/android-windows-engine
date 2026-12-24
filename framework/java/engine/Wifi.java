// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.net.DhcpInfo;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiInfo;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;

/**
 * What apps ask about Wi-Fi.  For them the network of the computer is one, whatever it
 * is made of.  Its name stays unknown, as for an app that may not know where it is.
 */
final class Wifi {
    private static final int ENABLED = 3;

    int getWifiEnabledState() {
        return ENABLED;
    }

    WifiInfo getConnectionInfo(String caller, String tag) {
        return info();
    }

    static WifiInfo info() {
        boolean on = Connection.isOnline();
        WifiInfo out = new WifiInfo.Builder().setRssi(on ? -50 : -127).setNetworkId(on ? 0 : -1).build();
        out.setSupplicantState(on ? SupplicantState.COMPLETED : SupplicantState.DISCONNECTED);
        if (!on) return out;
        out.setLinkSpeed(433);
        out.setFrequency(5180);
        InterfaceAddress own = Connection.address();
        if (own != null) out.setInetAddress(own.getAddress());
        return out;
    }

    DhcpInfo getDhcpInfo(String caller) {
        DhcpInfo out = new DhcpInfo();
        InterfaceAddress own = Connection.address();
        if (own == null || !(own.getAddress() instanceof Inet4Address)) return out;
        out.ipAddress = number(own.getAddress());
        int bits = own.getNetworkPrefixLength();
        out.netmask = bits <= 0 ? 0 : Integer.reverseBytes(-1 << 32 - Math.min(bits, 32));
        out.gateway = first("via", 0);
        out.dns1 = first("dns", 0);
        out.dns2 = first("dns", 1);
        out.serverAddress = first("dhcp", 0);
        return out;
    }

    private static int number(InetAddress address) {
        byte[] b = address.getAddress();
        return b[0] & 255 | (b[1] & 255) << 8 | (b[2] & 255) << 16 | (b[3] & 255) << 24;
    }

    /** One of those that there are, with four numbers: what this class has is only for them.  0 if there is none. */
    private static int first(String what, int skip) {
        for (InetAddress one : Connection.around(what)) if (one instanceof Inet4Address && !one.isLoopbackAddress() && skip-- == 0) return number(one);
        return 0;
    }

    /** From 0 to 4, with the limits that Android has unless a maker chose others. */
    int calculateSignalLevel(int rssi) {
        int level = 0;
        for (int limit : new int[] {-88, -77, -66, -55}) if (rssi >= limit) level++;
        return level;
    }

    boolean is24GHzBandSupported() {
        return true;
    }

    boolean is5GHzBandSupported() {
        return true;
    }

    boolean isWifiStandardSupported(int standard) {
        return standard >= 1 && standard <= 6;
    }
}
