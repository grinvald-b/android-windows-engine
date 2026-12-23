// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/** Asks the local network who is there: by mDNS, by SSDP, and by the calls that devices of Tuya send by themselves. */
final class Finder {
    interface Heard {
        /** Somebody at this address; tuya: the number of a device of Tuya, or null. */
        void at(String address, String tuya);
    }

    private static final String[] SERVICES = {"_shelly._tcp.local", "_wled._tcp.local", "_http._tcp.local"};
    private static final int SECONDS = 7;

    static void look(Heard heard) throws InterruptedException {
        Set<String> known = Collections.synchronizedSet(new HashSet<>());
        Heard once = (address, tuya) -> {
            if (known.add(address + tuya)) heard.at(address, tuya);
        };
        List<Thread> all = new ArrayList<>();
        all.add(new Thread(() -> ask(once), "devices"));
        for (int port : new int[] {6666, 6667}) all.add(new Thread(() -> listen(port, once), "tuya " + port));
        for (Thread t : all) t.start();
        for (Thread t : all) t.join();
    }

    private static void ask(Heard heard) {
        try (MulticastSocket socket = new MulticastSocket(0)) {  // (answers come to the port that asked)
            socket.setTimeToLive(2);
            socket.setSoTimeout(400);
            long end = System.nanoTime() + SECONDS * 1_000_000_000L, again = 0;
            byte[] room = new byte[9000];
            while (System.nanoTime() < end) {
                if (System.nanoTime() > again) {
                    again = System.nanoTime() + 2_000_000_000L;
                    send(socket);
                }
                DatagramPacket packet = new DatagramPacket(room, room.length);
                try {
                    socket.receive(packet);
                    heard.at(packet.getAddress().getHostAddress(), null);
                } catch (SocketTimeoutException e) {
                    // nobody now
                }
            }
        } catch (IOException e) {
            android.util.Log.w("Finder", "no search: " + e);
        }
    }

    private static void send(MulticastSocket socket) throws IOException {
        byte[] ssdp = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n"
                + "ST: upnp:rootdevice\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] mdns = question();
        List<NetworkInterface> ways = Collections.list(NetworkInterface.getNetworkInterfaces());
        for (NetworkInterface way : ways) {
            try {
                if (!way.isUp()) continue;
                socket.setNetworkInterface(way);
                socket.send(new DatagramPacket(mdns, mdns.length, InetAddress.getByName("224.0.0.251"), 5353));
                socket.send(new DatagramPacket(ssdp, ssdp.length, InetAddress.getByName("239.255.255.250"), 1900));
            } catch (IOException e) {
                android.util.Log.d("Finder", way.getName() + ": " + e);  // (one that has no IPv4)
            }
        }
    }

    /** A question of mDNS for all SERVICES, with the wish to be answered directly. */
    private static byte[] question() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {0, 0, 0, 0, 0, (byte) SERVICES.length, 0, 0, 0, 0, 0, 0});
        for (String name : SERVICES) {
            for (String part : name.split("\\.")) {
                out.write(part.length());
                out.writeBytes(part.getBytes(StandardCharsets.US_ASCII));
            }
            out.writeBytes(new byte[] {0, 0, 12, (byte) 0x80, 1});  // PTR, IN
        }
        return out.toByteArray();
    }

    private static void listen(int port, Heard heard) {
        try (DatagramSocket socket = new DatagramSocket(null)) {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(port));
            socket.setSoTimeout(500);
            long end = System.nanoTime() + SECONDS * 1_000_000_000L;
            byte[] room = new byte[4096];
            while (System.nanoTime() < end) {
                DatagramPacket packet = new DatagramPacket(room, room.length);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                String id = tuya(Arrays.copyOf(room, packet.getLength()));
                if (id != null) heard.at(packet.getAddress().getHostAddress(), id);
            }
        } catch (IOException e) {
            android.util.Log.w("Finder", "nothing of port " + port + ": " + e);
        }
    }

    /** The number of the device in a call: a frame of 55AA with JSON, which newer ones encrypt with a key that all know. */
    static String tuya(byte[] call) {
        if (call.length < 28 || call[2] != 0x55 || call[3] != (byte) 0xAA) return null;
        byte[] body = Arrays.copyOfRange(call, 20, call.length - 8);
        try {
            if (body.length == 0 || body[0] != '{') {
                Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(MessageDigest.getInstance("MD5")
                        .digest("yGAdlopoPVldABfn".getBytes(StandardCharsets.US_ASCII)), "AES"));
                body = cipher.doFinal(body);
            }
            String id = new JSONObject(new String(body, StandardCharsets.UTF_8)).optString("gwId");
            return id.isEmpty() ? null : id;
        } catch (Exception e) {
            return null;  // something else
        }
    }

    private Finder() {}
}
