// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IConnectivityManager: one network, which is whatever Windows is connected to.
 * Apps see it as Wi-Fi without a limit, as a phone at home has.
 */
final class Connection {
    private static final int WIFI = 1, INTERNET = 12, NOT_RESTRICTED = 13, VALIDATED = 16;
    private static final int[] ABILITIES = {
        11 /* not metered */, INTERNET, NOT_RESTRICTED, 14 /* trusted */, 15 /* not a VPN */, VALIDATED,
        18 /* not roaming */, 19 /* in the foreground */, 20 /* not congested */, 21 /* not suspended */,
        25 /* not metered for now */, 28 /* not managed by a carrier */,
    };
    private static final int AVAILABLE = 2, LOST = 4, UNAVAILABLE = 5;
    private static final long PAUSE = 3000;

    /**
     * ITetheringConnector: this phone does not give its network to other devices.  It must say so, as the questions
     * about it wait for the first word of this service.
     */
    static final class Tether {
        void registerTetheringEventCallback(android.net.ITetheringEventCallback callback, String app) throws android.os.RemoteException {
            android.net.TetheringCallbackStartedParcel first = new android.net.TetheringCallbackStartedParcel();
            first.config = new android.net.TetheringConfigurationParcel();
            first.config.tetherableUsbRegexs = first.config.tetherableWifiRegexs = first.config.tetherableBluetoothRegexs
                    = first.config.legacyDhcpRanges = first.config.provisioningApp = new String[0];
            first.states = new android.net.TetherStatesParcel();
            first.states.availableList = first.states.tetheredList = first.states.localOnlyList = first.states.erroredIfaceList
                    = new android.net.TetheringInterface[0];
            first.states.lastErrorList = new int[0];
            first.tetheredClients = new ArrayList<>();
            callback.onCallbackStarted(first);
        }

        private static void no(android.net.IIntResultListener listener) throws android.os.RemoteException {
            listener.onResult(android.net.TetheringManager.TETHER_ERROR_UNSUPPORTED);
        }

        void isTetheringSupported(String app, String tag, android.net.IIntResultListener listener) throws android.os.RemoteException {
            no(listener);
        }

        void startTethering(android.net.TetheringRequestParcel request, String app, String tag,
                android.net.IIntResultListener listener) throws android.os.RemoteException {
            no(listener);
        }

        void stopTethering(int type, String app, String tag, android.net.IIntResultListener listener) throws android.os.RemoteException {
            no(listener);
        }

        void tether(String name, String app, String tag, android.net.IIntResultListener listener) throws android.os.RemoteException {
            no(listener);
        }

        void untether(String name, String app, String tag, android.net.IIntResultListener listener) throws android.os.RemoteException {
            no(listener);
        }

        void setUsbTethering(boolean on, String app, String tag, android.net.IIntResultListener listener) throws android.os.RemoteException {
            no(listener);
        }

        void stopAllTethering(String app, String tag, android.net.IIntResultListener listener) throws android.os.RemoteException {
            no(listener);
        }
    }

    private static Connection sThis;
    private final Network mNetwork = new Network(100);
    private final Map<NetworkRequest, Messenger> mListeners = new LinkedHashMap<>();
    private int mNext = 1;
    private boolean mOnline, mWatching;
    private long mAsked = -PAUSE;
    private java.net.InterfaceAddress mAddress;
    private volatile String[] mAround = {};

    Connection() {
        sThis = this;
    }

    static boolean isOnline() {
        return sThis.online();
    }

    static Network current() {
        return sThis.getActiveNetwork();
    }

    /** The address of this computer in its network, or null. */
    static java.net.InterfaceAddress address() {
        return sThis.online() ? sThis.mAddress : null;
    }

    private static java.net.InterfaceAddress find(InetAddress own) throws java.net.SocketException {
        java.net.NetworkInterface network = java.net.NetworkInterface.getByInetAddress(own);
        if (network == null) return null;
        for (java.net.InterfaceAddress one : network.getInterfaceAddresses()) {
            if (own.equals(one.getAddress())) return one;
        }
        return null;
    }

    /** Whether Windows knows a way to the internet.  Nothing is sent for this. */
    private boolean look() {
        // (Not with a socket of this process: the app may be one without the internet.)
        String[] own = Shell.network();
        if (own == null) return false;
        try {
            mAddress = find(android.net.InetAddresses.parseNumericAddress(own[0]));
        } catch (java.net.SocketException e) {
            System.err.println("engine: nothing about the network of " + own[0] + ": " + e);
            mAddress = null;
        }
        mAround = own;
        return true;
    }

    /** The routers ("via") of the network, its servers for names ("dns"), or the one that gave the address ("dhcp"). */
    static List<InetAddress> around(String what) {
        List<InetAddress> out = new ArrayList<>();
        if (!sThis.online()) return out;
        for (String line : sThis.mAround) {
            if (line.startsWith(what + " ")) out.add(android.net.InetAddresses.parseNumericAddress(line.substring(what.length() + 1)));
        }
        return out;
    }

    private synchronized boolean online() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - mAsked >= PAUSE) {
            // (apps ask on their main thread, where Android refuses network calls)
            android.os.StrictMode.ThreadPolicy policy = android.os.StrictMode.getThreadPolicy();
            android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.LAX);
            try {
                mOnline = look();
            } finally {
                android.os.StrictMode.setThreadPolicy(policy);
            }
            mAsked = now;
        }
        return mOnline;
    }

    private NetworkCapabilities abilities() {
        NetworkCapabilities out = new NetworkCapabilities.Builder().build();
        out.addTransportType(WIFI);
        for (int ability : ABILITIES) out.addCapability(ability);
        out.setLinkDownstreamBandwidthKbps(100000);
        out.setLinkUpstreamBandwidthKbps(50000);
        out.setTransportInfo(Wifi.info());
        return out;
    }

    private LinkProperties link() {
        LinkProperties out = new LinkProperties();
        out.setInterfaceName("wlan0");
        java.net.InterfaceAddress own = address();
        if (own != null) {
            out.addLinkAddress(new android.net.LinkAddress(own.getAddress(), own.getNetworkPrefixLength()));
            out.addRoute(new RouteInfo(new IpPrefix(own.getAddress(), own.getNetworkPrefixLength()), null, "wlan0", RouteInfo.RTN_UNICAST));
        }
        for (InetAddress router : around("via")) out.addRoute(new RouteInfo((IpPrefix) null, router, "wlan0", RouteInfo.RTN_UNICAST));
        // (A server on this computer itself, as filters have, is not one for apps: in a box they do not reach it.
        // Android's own way to names goes through Windows, and so through that one.)
        for (InetAddress server : around("dns")) if (!server.isLoopbackAddress()) out.addDnsServer(server);
        out.setHttpProxy(Proxies.now());
        return out;
    }

    /** What HTTP goes through, for all networks. */
    android.net.ProxyInfo getProxyForNetwork(Network network) {
        return Proxies.now();
    }

    private boolean ours(Network network) {
        return mNetwork.equals(network) && online();
    }

    // ---------------------------------------------------------------- what apps ask
    Network getActiveNetwork() {
        return online() ? mNetwork : null;
    }

    Network[] getAllNetworks() {
        return online() ? new Network[] {mNetwork} : new Network[0];
    }

    Network getNetworkForType(int type) {
        return type == WIFI ? getActiveNetwork() : null;
    }

    private NetworkInfo info(int type) {
        boolean on = type == WIFI && online();
        NetworkInfo out = new NetworkInfo(type, 0, type == WIFI ? "WIFI" : "MOBILE", "");
        out.setDetailedState(on ? NetworkInfo.DetailedState.CONNECTED : NetworkInfo.DetailedState.DISCONNECTED, null, null);
        out.setIsAvailable(on);
        return out;
    }

    NetworkInfo getActiveNetworkInfo() {
        return online() ? info(WIFI) : null;
    }

    NetworkInfo getNetworkInfo(int type) {
        return type == WIFI || type == 0 ? info(type) : null;
    }

    NetworkInfo getNetworkInfoForUid(Network network, int uid, boolean ignoreBlocked) {
        return ours(network) ? info(WIFI) : null;
    }

    NetworkInfo[] getAllNetworkInfo() {
        return new NetworkInfo[] {info(0), info(WIFI)};
    }

    boolean isNetworkSupported(int type) {
        return type == WIFI;
    }

    NetworkCapabilities getNetworkCapabilities(Network network, String caller, String tag) {
        return ours(network) ? abilities() : null;
    }

    LinkProperties getActiveLinkProperties() {
        return online() ? link() : null;
    }

    LinkProperties getLinkProperties(Network network) {
        return ours(network) ? link() : null;
    }

    boolean isDefaultNetworkActive() {
        return online();
    }

    int getRestrictBackgroundStatusByCaller() {
        return 1;  // no limit on the use of data
    }

    // ---------------------------------------------------------------- who wants to be told
    NetworkRequest requestNetwork(int uid, NetworkCapabilities wanted, int type, Messenger messenger, int timeout,
            IBinder binder, int legacy, int flags, String caller, String tag, int methods) {
        return listen(wanted, NetworkRequest.Type.values()[type], messenger, timeout);
    }

    NetworkRequest listenForNetwork(NetworkCapabilities wanted, Messenger messenger, IBinder binder, int flags,
            String caller, String tag, int methods) {
        return listen(wanted, NetworkRequest.Type.LISTEN, messenger, 0);
    }

    private synchronized NetworkRequest listen(NetworkCapabilities wanted, NetworkRequest.Type type,
            Messenger messenger, int timeout) {
        if (wanted == null) wanted = new NetworkCapabilities.Builder().addCapability(INTERNET).build();
        NetworkRequest request = new NetworkRequest(wanted, -1, mNext++, type);
        if (!wanted.satisfiedByNetworkCapabilities(abilities())) {  // such a network will never be
            if (timeout > 0) Main.handler().postDelayed(() -> tell(messenger, request, UNAVAILABLE), timeout);
            return request;
        }
        mListeners.put(request, messenger);
        if (online()) {
            tell(messenger, request, AVAILABLE);
        } else if (timeout > 0) {
            Main.handler().postDelayed(() -> {
                synchronized (this) {
                    if (mOnline || mListeners.remove(request) == null) return;
                }
                tell(messenger, request, UNAVAILABLE);
            }, timeout);
        }
        if (!mWatching) {
            mWatching = true;
            Thread watch = new Thread(this::watch, "engine network");
            watch.setDaemon(true);
            watch.start();
        }
        return request;
    }

    synchronized void releaseNetworkRequest(NetworkRequest request) {
        mListeners.remove(request);
    }

    private void watch() {
        for (boolean before = mOnline;;) {
            android.os.SystemClock.sleep(PAUSE);
            synchronized (this) {
                boolean now = online();
                if (now == before) continue;
                before = now;
                mListeners.forEach((request, messenger) -> tell(messenger, request, now ? AVAILABLE : LOST));
            }
        }
    }

    private void tell(Messenger messenger, NetworkRequest request, int what) {
        Bundle data = new Bundle();
        data.putParcelable("NetworkRequest", request);
        if (what != UNAVAILABLE) data.putParcelable("Network", mNetwork);
        if (what == AVAILABLE) {
            data.putParcelable("NetworkCapabilities", abilities());
            data.putParcelable("LinkProperties", link());
        }
        Message message = Message.obtain();
        message.what = what;
        message.setData(data);
        try {
            messenger.send(message);
        } catch (Exception e) {
            android.util.Log.w("engine", "a listener for the network is gone", e);
        }
    }
}
