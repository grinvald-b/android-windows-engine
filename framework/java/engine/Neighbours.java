// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.net.connectivity.android.net.nsd.INsdManagerCallback;  // (so the module of the network is named inside)
import android.net.connectivity.android.net.nsd.INsdServiceConnector;
import android.net.nsd.AdvertisingRequest;
import android.net.nsd.DiscoveryRequest;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * NsdManager: the printers, televisions and other programs that say in the network what they offer, and what this app
 * offers there (mDNS and DNS-SD, RFC 6762 and 6763).  It asks from a port of its own, so that the answers come to it
 * alone and Windows needs no permission for them.  The port that all share is open only while the app offers something.
 */
final class Neighbours {
    private static final int PORT = 5353, A = 1, PTR = 12, TXT = 16, AAAA = 28, SRV = 33, ANY = 255, UNIQUE = 0x8000;
    private static final int LIVES = 120, SHORT = 10;  // seconds that others may keep what is said here; the second is for who asks from a port of its own
    private static final int[] ASKS = {0, 1000, 3000, 9000};  // after the beginning, and then every so often:
    private static final int AGAIN = 20_000, LOST = 65_000;   // (three questions without an answer)
    private static final String ALL = "_services._dns-sd._udp.local";

    /** One thing that somebody offers.  Its name may hold any sign, also dots. */
    private static final class Offer {
        final String name, type;  // "_http._tcp"
        String host;
        int port;
        byte[] words = {};
        long seen;
        boolean whole;  // the port and the words were heard too

        Offer(String name, String type) {
            this.name = name;
            this.type = type;
        }

        String key() {
            return key(name, type);
        }

        static String key(String name, String type) {
            return low(name) + "\n" + low(type);
        }
    }

    /** What the app asked for with one number. */
    private static final class Wish {
        static final int FIND = 0, RESOLVE = 1, FOLLOW = 2;
        int kind, asked;
        String type, sub, name;
        long since;
        final Set<String> told = new LinkedHashSet<>();
        String last;  // FOLLOW: what was said
        DiscoveryRequest request;
    }

    private static final class Own {
        Offer offer;
        Set<String> subs;
        int probes;
        boolean said;
        NsdServiceInfo info;
        List<InetAddress> hosts;
    }

    private static Handler sWork;
    private static MulticastSocket sAsks, sHears;
    private static final Map<String, Offer> sOffers = new LinkedHashMap<>();
    private static final Map<String, Map<InetAddress, Long>> sHosts = new HashMap<>();
    private static final List<Side> sSides = new ArrayList<>();
    private static final String sHost = "Android-" + java.util.UUID.randomUUID().toString().substring(0, 13) + ".local";
    private static Set<String> sWays = Set.of();

    private static synchronized Handler work() {
        if (sWork == null) {
            HandlerThread thread = new HandlerThread("neighbours");
            thread.start();
            sWork = new Handler(thread.getLooper());
        }
        return sWork;
    }

    private static String low(String words) {
        return words.toLowerCase(Locale.ROOT);
    }

    INsdServiceConnector connect(INsdManagerCallback callback, boolean java, String app) {
        Side side = new Side(callback);
        work().post(() -> sSides.add(side));
        return Services.make(INsdServiceConnector.class, side);
    }

    private interface Told {
        void it() throws Exception;
    }

    private static void tell(Told told) {
        try {
            told.it();
        } catch (Exception e) {  // RemoteException: the app is gone
            System.err.println("engine: nobody hears of the neighbours: " + e);
        }
    }

    // ---------------------------------------------------------------- what the app asks for
    private static final class Side {
        final INsdManagerCallback app;
        final Map<Integer, Wish> wishes = new LinkedHashMap<>();
        final Map<Integer, Own> own = new LinkedHashMap<>();

        Side(INsdManagerCallback app) {
            this.app = app;
        }

        void startDaemon() {}

        void discoverServices(int key, DiscoveryRequest request) {
            work().post(() -> {
                String[] type = type(request.getServiceType());
                if (type == null || (request.getFlags() & DiscoveryRequest.FLAG_SHOW_PICKER) != 0) {  // (there is no picker here, and without one the app would see more than it may)
                    tell(() -> app.onDiscoverServicesFailed(key, type == null ? NsdManager.FAILURE_BAD_PARAMETERS : NsdManager.FAILURE_INTERNAL_ERROR));
                    return;
                }
                Wish wish = wish(Wish.FIND, null, type[0]);
                wish.sub = request.getSubtype() != null ? request.getSubtype() : type[1];
                wish.request = request;
                tell(() -> app.onDiscoverServicesStarted(key, request));
                begin(key, wish);
            });
        }

        void stopDiscovery(int key) {
            work().post(() -> {
                boolean was = wishes.remove(key) != null;
                tell(() -> {
                    if (was) app.onStopDiscoverySucceeded(key);
                    else app.onStopDiscoveryFailed(key, NsdManager.FAILURE_INTERNAL_ERROR);
                });
                rest();
            });
        }

        void resolveService(int key, NsdServiceInfo info) {
            work().post(() -> {
                String[] type = type(info.getServiceType());
                if (type == null || info.getServiceName() == null) tell(() -> app.onResolveServiceFailed(key, NsdManager.FAILURE_BAD_PARAMETERS));
                else begin(key, wish(Wish.RESOLVE, info.getServiceName(), type[0]));
            });
        }

        void stopResolution(int key) {
            work().post(() -> {
                boolean was = wishes.remove(key) != null;
                tell(() -> {
                    if (was) app.onStopResolutionSucceeded(key);
                    else app.onStopResolutionFailed(key, NsdManager.FAILURE_OPERATION_NOT_RUNNING);
                });
                rest();
            });
        }

        void registerServiceInfoCallback(int key, NsdServiceInfo info) {
            work().post(() -> {
                String[] type = type(info.getServiceType());
                if (type == null || info.getServiceName() == null) {
                    tell(() -> app.onServiceInfoCallbackRegistrationFailed(key, NsdManager.FAILURE_BAD_PARAMETERS));
                    return;
                }
                tell(() -> app.onServiceInfoCallbackRegistered(key));
                begin(key, wish(Wish.FOLLOW, info.getServiceName(), type[0]));
            });
        }

        void unregisterServiceInfoCallback(int key) {
            work().post(() -> {
                wishes.remove(key);
                tell(() -> app.onServiceInfoCallbackUnregistered(key));
                rest();
            });
        }

        void registerService(int key, AdvertisingRequest request) {
            NsdServiceInfo info = request.getServiceInfo();
            work().post(() -> {
                Own old = own.get(key);
                String[] type = type(info.getServiceType());
                if (type == null || old == null && info.getServiceName() == null || info.getPort() < 0) {
                    tell(() -> app.onRegisterServiceFailed(key, NsdManager.FAILURE_BAD_PARAMETERS));
                    return;
                }
                if (old != null) {  // other words for the same
                    old.offer.words = info.getTxtRecord();
                    announce(old, LIVES);
                    tell(() -> app.onRegisterServiceSucceeded(key, name(old)));
                    return;
                }
                Own one = new Own();
                one.info = info;
                one.offer = offer(info.getServiceName(), type[0], info);
                one.subs = new LinkedHashSet<>(info.getSubtypes());
                if (type[1] != null) one.subs.add(type[1]);
                one.hosts = info.getHostAddresses();
                if (info.getHostname() != null) one.offer.host = info.getHostname() + ".local";
                own.put(key, one);
                try {
                    hear();
                } catch (IOException e) {
                    own.remove(key);
                    System.err.println("engine: nothing can be offered in the network: " + e);
                    tell(() -> app.onRegisterServiceFailed(key, NsdManager.FAILURE_INTERNAL_ERROR));
                    return;
                }
                probe(key, one);
            });
        }

        void unregisterService(int key) {
            work().post(() -> {
                Own one = own.remove(key);
                if (one == null) {
                    tell(() -> app.onUnregisterServiceFailed(key, NsdManager.FAILURE_OPERATION_NOT_RUNNING));
                    return;
                }
                if (one.said) announce(one, 0);
                tell(() -> app.onUnregisterServiceSucceeded(key));
                sOffers.remove(one.offer.key());
                look();
                rest();
            });
        }

        /** Whether somebody has the name already: then this one gets a number, as on a phone. */
        private void probe(int key, Own one) {
            if (own.get(key) != one) return;
            Offer other = sOffers.get(one.offer.key());
            if (other != null && other.whole && !(same(other.host, one.offer.host) && other.port == one.offer.port)) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(.*) \\((\\d+)\\)").matcher(one.offer.name);
                String next = m.matches() ? m.group(1) + " (" + (Integer.parseInt(m.group(2)) + 1) + ")" : one.offer.name + " (2)";
                Offer renamed = offer(next, one.offer.type, one.info);
                renamed.host = one.offer.host;
                one.offer = renamed;
                one.probes = 0;
            }
            if (one.probes++ < 3) {
                ask(List.of(question(full(one.offer), ANY)));
                work().postDelayed(() -> probe(key, one), 250);
                return;
            }
            one.said = true;
            Main.step("offers " + one.offer.name + " as " + one.offer.type + " in the network");
            announce(one, LIVES);
            work().postDelayed(() -> {
                if (own.get(key) == one) announce(one, LIVES);
            }, 1000);
            tell(() -> app.onRegisterServiceSucceeded(key, name(one)));
        }

        private void begin(int key, Wish wish) {
            wishes.put(key, wish);
            look(this, key, wish);
            asks(key, wish);
        }

        private void asks(int key, Wish wish) {
            if (wishes.get(key) != wish) return;
            if (wish.kind == Wish.FIND) ask(List.of(question((wish.sub == null ? "" : wish.sub + "._sub.") + wish.type + ".local", PTR)));
            else ask(List.of(question(full(new Offer(wish.name, wish.type)), SRV), question(full(new Offer(wish.name, wish.type)), TXT)));
            int next = ++wish.asked < ASKS.length ? ASKS[wish.asked] - ASKS[wish.asked - 1] : AGAIN;
            work().postDelayed(() -> asks(key, wish), next);
            old();
        }
    }

    private static NsdServiceInfo name(Own one) {
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName(one.offer.name);
        return info;
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && low(a).equals(low(b));
    }

    private static Offer offer(String name, String type, NsdServiceInfo info) {
        Offer offer = new Offer(name, type);
        offer.host = sHost;
        offer.port = info.getPort();
        offer.words = info.getTxtRecord();
        offer.whole = true;
        return offer;
    }

    private static Wish wish(int kind, String name, String type) {
        Wish wish = new Wish();
        wish.kind = kind;
        wish.name = name;
        wish.type = type;
        wish.since = SystemClock.elapsedRealtime();
        return wish;
    }

    /** "_http._tcp", with dots around it or not, "_sub._http._tcp" and "_http._tcp,_sub": the type, and the smaller one or null. */
    private static String[] type(String words) {
        if (words == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\.?(?:(_[^.,]{1,62})\\.)?(_[a-zA-Z0-9-_]{1,62}\\._(?:tcp|udp))\\.?(?:,(_[^.,]{1,62}).*)?").matcher(words);
        return m.matches() ? new String[] {m.group(2), m.group(1) != null ? m.group(1) : m.group(3)} : null;
    }

    // ---------------------------------------------------------------- what the app is told
    private static void look() {
        for (Side side : new ArrayList<>(sSides)) for (int key : new ArrayList<>(side.wishes.keySet())) look(side, key, side.wishes.get(key));
    }

    private static void look(Side side, int key, Wish wish) {
        if (wish == null) return;
        if (wish.kind == Wish.FIND) {
            for (Offer offer : new ArrayList<>(sOffers.values())) {
                if (!low(offer.type).equals(low(wish.type)) || wish.sub != null && !sSubs.contains(low(wish.sub) + "\n" + offer.key()) || !wanted(wish.request, offer)) continue;
                if (wish.told.add(offer.key())) tell(() -> side.app.onServiceFound(key, info(offer, offer.type + ".", false)));  // (with a dot at its end, as from Android)
            }
            for (String one : new ArrayList<>(wish.told)) {
                if (sOffers.containsKey(one)) continue;
                wish.told.remove(one);
                String[] parts = one.split("\n");
                Offer gone = new Offer(sNames.getOrDefault(one, parts[0]), parts[1]);
                tell(() -> side.app.onServiceLost(key, info(gone, gone.type + ".", false)));
            }
            return;
        }
        Offer offer = sOffers.get(Offer.key(wish.name, wish.type));
        Map<InetAddress, Long> hosts = offer == null || offer.host == null ? null : sHosts.get(low(offer.host));
        if (offer == null || !offer.whole || hosts == null || hosts.isEmpty()) {
            if (offer != null && offer.host != null) ask(List.of(question(offer.host, A), question(offer.host, AAAA)));
            if (offer == null && wish.last != null) {
                wish.last = null;
                NsdServiceInfo gone = new NsdServiceInfo(wish.name, wish.type);
                tell(() -> side.app.onServiceUpdatedLost(key, gone));
            }
            return;
        }
        if (wish.kind == Wish.RESOLVE) {
            side.wishes.remove(key);
            tell(() -> side.app.onResolveServiceSucceeded(key, info(offer, "." + offer.type, true)));  // (with a dot before it, as from Android)
            return;
        }
        String now = offer.host + " " + offer.port + " " + Arrays.toString(offer.words) + " " + hosts.keySet();
        if (now.equals(wish.last)) return;
        wish.last = now;
        tell(() -> side.app.onServiceUpdated(key, info(offer, offer.type, true)));
    }

    private static boolean wanted(DiscoveryRequest request, Offer offer) {
        android.os.PatternMatcher name = request.getServiceNameFilter();
        if (name != null && !name.match(offer.name)) return false;
        Map<String, android.os.PatternMatcher> words = request.getAttributeFilters();
        if (words == null || words.isEmpty()) return true;
        Map<String, byte[]> has = info(offer, offer.type, true).getAttributes();
        for (Map.Entry<String, android.os.PatternMatcher> one : words.entrySet()) {
            byte[] value = has.get(one.getKey());
            if (value == null || !one.getValue().match(new String(value, StandardCharsets.UTF_8))) return false;
        }
        return true;
    }

    private static NsdServiceInfo info(Offer offer, String type, boolean all) {
        NsdServiceInfo info = new NsdServiceInfo(offer.name, type);
        info.setNetwork(Connection.current());
        if (!all) return info;
        info.setPort(offer.port);
        if (offer.words.length > 1) info.setTxtRecords(offer.words);
        if (offer.host != null) info.setHostname(offer.host.replaceFirst("(?i)\\.local$", ""));
        Map<InetAddress, Long> hosts = offer.host == null ? null : sHosts.get(low(offer.host));
        if (hosts != null) {
            List<InetAddress> addresses = new ArrayList<>(hosts.keySet());
            addresses.sort((a, b) -> Boolean.compare(a instanceof Inet6Address, b instanceof Inet6Address));  // (many apps take the first, and for them it is one of four numbers)
            info.setHostAddresses(addresses);
        }
        return info;
    }

    private static final Set<String> sSubs = new LinkedHashSet<>();         // the smaller type and the offer
    private static final Map<String, String> sNames = new HashMap<>();     // how the name was written

    /** Who did not answer for so long is not there any more. */
    private static void old() {
        long now = SystemClock.elapsedRealtime();
        if (sOffers.values().removeIf(o -> now - o.seen > LOST && !mine(o))) look();
    }

    private static boolean mine(Offer offer) {
        for (Side side : sSides) for (Own one : side.own.values()) if (one.said && one.offer.key().equals(offer.key())) return true;
        return false;
    }

    /** Nobody wants anything: then no port is open, and nothing is kept. */
    private static void rest() {
        boolean asks = false, offers = false;
        for (Side side : sSides) {
            asks |= !side.wishes.isEmpty();
            offers |= !side.own.isEmpty();
        }
        if (!offers && sHears != null) {
            sHears.close();
            sHears = null;
        }
        if (asks || offers) return;
        if (sAsks != null) sAsks.close();
        sAsks = null;
        sOffers.clear();
        sHosts.clear();
        sSubs.clear();
        sNames.clear();
    }

    // ---------------------------------------------------------------- the network
    private static List<NetworkInterface> ways() {
        List<NetworkInterface> ways = new ArrayList<>();
        try {
            for (NetworkInterface way : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (way.isUp() && !way.isLoopback() && four(way) != null) ways.add(way);
            }
        } catch (SocketException e) {
            System.err.println("engine: no way into the network: " + e);
        }
        return ways;
    }

    private static InetAddress four(NetworkInterface way) {
        for (InterfaceAddress one : way.getInterfaceAddresses()) if (one.getAddress() instanceof Inet4Address) return one.getAddress();
        return null;
    }

    private static InetAddress group() throws IOException {
        return InetAddress.getByAddress(new byte[] {(byte) 224, 0, 0, (byte) 251});
    }

    private static MulticastSocket open(int port) throws IOException {
        MulticastSocket socket = new MulticastSocket(null);
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(port));
        socket.setTimeToLive(255);
        Thread hears = new Thread(() -> {
            byte[] room = new byte[9000];
            while (!socket.isClosed()) {
                DatagramPacket packet = new DatagramPacket(room, room.length);
                try {
                    socket.receive(packet);
                } catch (IOException e) {
                    if (!socket.isClosed()) System.err.println("engine: the neighbours are not heard: " + e);
                    if (socket.isClosed()) return;
                    SystemClock.sleep(1000);
                    continue;
                }
                byte[] words = Arrays.copyOf(room, packet.getLength());
                InetSocketAddress from = (InetSocketAddress) packet.getSocketAddress();
                work().post(() -> heard(words, from));
            }
        }, "neighbours " + port);
        hears.setDaemon(true);
        hears.start();
        return socket;
    }

    /** The port that all share, in every network that there is now. */
    private static void hear() throws IOException {
        if (sHears == null) {
            sHears = open(PORT);
            sWays = Set.of();
        }
        Set<String> now = new LinkedHashSet<>();
        for (NetworkInterface way : ways()) {
            now.add(way.getName());
            if (!sWays.contains(way.getName())) sHears.joinGroup(new InetSocketAddress(group(), PORT), way);
        }
        sWays = now;
    }

    private static void ask(List<byte[]> questions) {
        try {
            if (sAsks == null) sAsks = open(0);
        } catch (IOException e) {
            System.err.println("engine: nobody in the network can be asked: " + e);
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {0, 0, 0, 0, 0, (byte) questions.size(), 0, 0, 0, 0, 0, 0});
        for (byte[] one : questions) out.writeBytes(one);
        send(sAsks, way -> out.toByteArray());
    }

    private interface Words {
        byte[] by(NetworkInterface way);
    }

    private static void send(MulticastSocket socket, Words words) {
        for (NetworkInterface way : ways()) {
            try {
                socket.setNetworkInterface(way);
                byte[] all = words.by(way);
                socket.send(new DatagramPacket(all, all.length, group(), PORT));
            } catch (IOException e) {
                System.err.println("engine: the neighbours behind " + way.getName() + " hear nothing: " + e);
            }
        }
    }

    // ---------------------------------------------------------------- the words of DNS
    private static String full(Offer offer) {
        return offer.name.replace("\\", "\\\\").replace(".", "\\.") + "." + offer.type + ".local";
    }

    /** A name with dots between its parts, and \. for a dot in a part. */
    private static byte[] name(String name) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(), part = new ByteArrayOutputStream();
        byte[] all = name.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i <= all.length; i++) {
            if (i < all.length && all[i] == '\\' && i + 1 < all.length) part.write(all[++i]);
            else if (i < all.length && all[i] != '.') part.write(all[i]);
            else if (part.size() > 0) {
                out.write(Math.min(63, part.size()));
                out.write(part.toByteArray(), 0, Math.min(63, part.size()));
                part.reset();
            }
        }
        out.write(0);
        return out.toByteArray();
    }

    /** It wants the answer to come to it, and not to all. */
    private static byte[] question(String name, int kind) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(name(name));
        out.writeBytes(new byte[] {(byte) (kind >> 8), (byte) kind, (byte) 0x80, 1});
        return out.toByteArray();
    }

    private static byte[] record(String name, int kind, boolean unique, int lives, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(name(name));
        out.writeBytes(ByteBuffer.allocate(10).putShort((short) kind).putShort((short) (unique ? UNIQUE | 1 : 1)).putInt(lives).putShort((short) data.length).array());
        out.writeBytes(data);
        return out.toByteArray();
    }

    private static List<String> name(ByteBuffer in) {
        List<String> parts = new ArrayList<>();
        int back = -1;
        for (int jumps = 0; jumps < 40;) {
            int size = in.get() & 255;
            if (size == 0) break;
            if (size >= 192) {
                int to = (size & 63) << 8 | in.get() & 255;
                if (back < 0) back = in.position();
                in.position(to);
                jumps++;
                continue;
            }
            byte[] part = new byte[size];
            in.get(part);
            parts.add(new String(part, StandardCharsets.UTF_8));
            if (parts.size() > 128) throw new IllegalArgumentException("a name without an end");
        }
        if (back >= 0) in.position(back);
        return parts;
    }

    private static String type(List<String> name, int from) {
        return name.size() == from + 3 && name.get(from + 2).equalsIgnoreCase("local") ? name.get(from) + "." + name.get(from + 1) : null;
    }

    private static void heard(byte[] words, InetSocketAddress from) {
        ByteBuffer in = ByteBuffer.wrap(words);
        try {
            int id = in.getShort(), flags = in.getShort(), questions = in.getShort() & 0xFFFF, records = (in.getShort() & 0xFFFF) + (in.getShort() & 0xFFFF) + (in.getShort() & 0xFFFF);
            if (flags >= 0) {
                answer(in, id, questions, words, from);
                return;
            }
            for (int i = 0; i < questions; i++) {
                name(in);
                in.getInt();
            }
            boolean other = false;
            for (int i = 0; i < records; i++) other |= record(in);
            if (other) look();
        } catch (java.nio.BufferUnderflowException | IllegalArgumentException e) {
            Main.step("a neighbour says something that is no DNS: " + e);
        }
    }

    /** One record of an answer.  True: it is something new. */
    private static boolean record(ByteBuffer in) {
        List<String> name = name(in);
        int kind = in.getShort() & 0xFFFF;
        in.getShort();
        int lives = in.getInt(), size = in.getShort() & 0xFFFF, end = in.position() + size;
        long now = SystemClock.elapsedRealtime();
        boolean other = false;
        if (kind == PTR) {
            List<String> whose = name(in);
            String type = type(whose, 1);
            if (type != null && name.size() > 2 && (wants(type) || resolves(Offer.key(whose.get(0), type)))) {
                String key = Offer.key(whose.get(0), type);
                if (lives == 0) other = sOffers.remove(key) != null;
                else {
                    Offer offer = sOffers.get(key);
                    other = offer == null;
                    if (offer == null) sOffers.put(key, offer = new Offer(whose.get(0), type));
                    offer.seen = now;
                    sNames.put(key, offer.name);
                    if (name.size() == 5 && name.get(1).equalsIgnoreCase("_sub")) other |= sSubs.add(low(name.get(0)) + "\n" + key);
                }
            }
        } else if ((kind == SRV || kind == TXT) && type(name, 1) != null) {
            String type = type(name, 1), key = Offer.key(name.get(0), type);
            Offer offer = sOffers.get(key);
            if (lives == 0) other = sOffers.remove(key) != null;
            else {
                if (offer == null) {
                    if (!resolves(key)) {  // (nobody asked for it: another program did)
                        in.position(end);
                        return false;
                    }
                    sOffers.put(key, offer = new Offer(name.get(0), type));
                }
                offer.seen = now;
                sNames.put(key, offer.name);
                if (kind == SRV) {
                    in.getInt();
                    int port = in.getShort() & 0xFFFF;
                    String host = String.join(".", name(in));
                    other = !offer.whole || port != offer.port || !same(host, offer.host);
                    offer.port = port;
                    offer.host = host;
                    offer.whole = true;
                } else {
                    byte[] words = new byte[size];
                    in.get(words);
                    other = !Arrays.equals(words, offer.words);
                    offer.words = words;
                }
            }
        } else if (kind == A && size == 4 || kind == AAAA && size == 16) {
            byte[] address = new byte[size];
            in.get(address);
            Map<InetAddress, Long> all = sHosts.computeIfAbsent(low(String.join(".", name)), n -> new LinkedHashMap<>());
            try {
                InetAddress one = InetAddress.getByAddress(address);
                other = lives == 0 ? all.remove(one) != null : all.put(one, now) == null;
            } catch (java.net.UnknownHostException e) {
                throw new IllegalArgumentException(e);  // (it has the right length)
            }
        }
        in.position(end);
        return other;
    }

    private static boolean wants(String type) {
        for (Side side : sSides) for (Wish wish : side.wishes.values()) if (wish.kind == Wish.FIND && low(wish.type).equals(low(type))) return true;
        return false;
    }

    private static boolean resolves(String key) {
        for (Side side : sSides) {
            for (Wish wish : side.wishes.values()) if (wish.name != null && Offer.key(wish.name, wish.type).equals(key)) return true;
            for (Own one : side.own.values()) if (!one.said && one.offer.key().equals(key)) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- what this app offers
    private static List<byte[]> addresses(Own one, NetworkInterface way, int lives) {
        List<byte[]> all = new ArrayList<>();
        List<InetAddress> hosts = new ArrayList<>(one.hosts);
        if (hosts.isEmpty()) for (InterfaceAddress own : way.getInterfaceAddresses()) hosts.add(own.getAddress());
        for (InetAddress host : hosts) all.add(record(one.offer.host, host instanceof Inet4Address ? A : AAAA, true, lives, host.getAddress()));
        return all;
    }

    private static byte[] place(Own one) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ByteBuffer.allocate(6).putInt(0).putShort((short) one.offer.port).array());
        out.writeBytes(name(one.offer.host));
        return out.toByteArray();
    }

    private static byte[] words(Own one) {
        return one.offer.words.length == 0 ? new byte[1] : one.offer.words;
    }

    private static byte[] reply(int id, byte[] asked, int questions, List<byte[]> answers, List<byte[]> more) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ByteBuffer.allocate(12).putShort((short) id).putShort((short) 0x8400).putShort((short) questions).putShort((short) answers.size()).putShort((short) 0)
                .putShort((short) more.size()).array());
        out.writeBytes(asked);
        for (byte[] one : answers) out.writeBytes(one);
        for (byte[] one : more) out.writeBytes(one);
        return out.toByteArray();
    }

    /** All hear that it is there, or with 0 that it goes. */
    private static void announce(Own one, int lives) {
        if (sHears == null) return;
        send(sHears, way -> {
            List<byte[]> all = pointers(one, lives);
            all.add(record(full(one.offer), SRV, true, lives, place(one)));
            all.add(record(full(one.offer), TXT, true, lives, words(one)));
            all.addAll(addresses(one, way, LIVES));
            return reply(0, new byte[0], 0, all, List.of());
        });
    }

    private static List<byte[]> pointers(Own one, int lives) {
        List<byte[]> all = new ArrayList<>();
        all.add(record(one.offer.type + ".local", PTR, false, lives, name(full(one.offer))));
        for (String sub : one.subs) all.add(record(sub + "._sub." + one.offer.type + ".local", PTR, false, lives, name(full(one.offer))));
        return all;
    }

    /** Somebody asks all: this one answers for what is its own. */
    private static void answer(ByteBuffer in, int id, int questions, byte[] words, InetSocketAddress from) {
        if (sHears == null) return;
        int begin = in.position();
        boolean alone = from.getPort() != PORT;  // (a program that asks once wants the answer at its own port, with its question)
        List<Own> own = new ArrayList<>();
        for (Side side : sSides) for (Own one : side.own.values()) if (one.said) own.add(one);
        List<List<String>> names = new ArrayList<>();
        List<Integer> kinds = new ArrayList<>();
        for (int i = 0; i < questions; i++) {
            names.add(name(in));
            kinds.add(in.getShort() & 0xFFFF);
            in.getShort();
        }
        byte[] asked = alone ? Arrays.copyOfRange(words, begin, in.position()) : new byte[0];
        int lives = alone ? SHORT : LIVES;
        Words says = way -> {
            List<byte[]> answers = new ArrayList<>(), more = new ArrayList<>();
            for (int i = 0; i < names.size(); i++) {
                String name = low(String.join(".", names.get(i)));
                int kind = kinds.get(i);
                for (Own one : own) {
                    boolean pointer = kind == PTR || kind == ANY;
                    if (pointer && name.equals(ALL)) answers.add(record(ALL, PTR, false, lives, name(one.offer.type + ".local")));
                    boolean of = pointer && name.equals(low(one.offer.type) + ".local");
                    for (String sub : one.subs) of |= pointer && name.equals(low(sub + "._sub." + one.offer.type) + ".local");
                    if (of) {
                        answers.add(record(String.join(".", names.get(i)), PTR, false, lives, name(full(one.offer))));
                        more.add(record(full(one.offer), SRV, !alone, lives, place(one)));
                        more.add(record(full(one.offer), TXT, !alone, lives, words(one)));
                        more.addAll(addresses(one, way, lives));
                    }
                    if (name.equals(low(one.offer.name + "." + one.offer.type + ".local"))) {
                        if (kind == SRV || kind == ANY) answers.add(record(full(one.offer), SRV, !alone, lives, place(one)));
                        if (kind == TXT || kind == ANY) answers.add(record(full(one.offer), TXT, !alone, lives, words(one)));
                        more.addAll(addresses(one, way, lives));
                    }
                    if ((kind == A || kind == AAAA || kind == ANY) && name.equals(low(one.offer.host))) answers.addAll(addresses(one, way, lives));
                }
            }
            return answers.isEmpty() ? null : reply(alone ? id : 0, asked, alone ? names.size() : 0, answers, more);
        };
        if (!alone) {
            for (NetworkInterface way : ways()) if (says.by(way) == null) return;
            send(sHears, says);
            return;
        }
        NetworkInterface near = near(from.getAddress());
        byte[] all = near == null ? null : says.by(near);
        if (all == null) return;
        try {
            sHears.send(new DatagramPacket(all, all.length, from));
        } catch (IOException e) {
            System.err.println("engine: " + from + " gets no answer: " + e);
        }
    }

    /** The network that somebody is in. */
    private static NetworkInterface near(InetAddress who) {
        List<NetworkInterface> all = ways();
        for (NetworkInterface way : all) {
            for (InterfaceAddress one : way.getInterfaceAddresses()) {
                byte[] a = one.getAddress().getAddress(), b = who.getAddress();
                if (a.length != b.length) continue;
                int bits = one.getNetworkPrefixLength();
                boolean same = true;
                for (int i = 0; i < bits && same; i++) same = ((a[i / 8] ^ b[i / 8]) >> 7 - i % 8 & 1) == 0;
                if (same) return way;
            }
        }
        return all.isEmpty() ? null : all.get(0);
    }
}
