// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.Intent;
import android.net.Proxy;
import android.net.ProxyInfo;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The proxy of Windows (runtime/proxy.cc) for the app.  A server goes to it as it is.  A script answers for each address:
 * Android's own classes ask it through IProxyService, and what only knows a server (web pages) gets one in this process,
 * which asks the script and goes on from there.  On a phone the app "PacProcessor" is all that.
 */
final class Proxies {
    private static final int LONGEST = 64 << 10, WAIT = 30_000;
    private static volatile String sIs;  // as proxy.cc says it
    private static volatile ProxyInfo sInfo;
    private static ServerSocket sServer;

    /** What it is now; null without one. */
    static ProxyInfo now() {
        if (sIs == null) begin();
        return sInfo;
    }

    private static synchronized void begin() {
        if (sIs != null) return;
        String is = ask("-");
        sInfo = info(is);
        sIs = is;
        Thread watch = new Thread(Proxies::watch, "engine proxy");
        watch.setDaemon(true);
        watch.start();
    }

    private static String ask(String last) {
        try {
            return Shell.words("proxy", last);
        } catch (IllegalStateException e) {
            // There is no Windows (the engine's own tests on Linux).
            if (e.getCause() instanceof android.system.ErrnoException error && error.errno == android.system.OsConstants.ENOENT) return "none";
            throw e;
        }
    }

    /** The question is answered when something changes, so this does nothing until then. */
    private static void watch() {
        for (String is = sIs;;) {
            String now = ask(is);
            if (now.equals(is)) return;
            is = now;
            sInfo = info(is);
            sIs = is;
            Main.step("another proxy: " + is.replace('\t', ' '));
            Main.post(() -> {
                try {
                    Kin.FIRST.tell(to -> to.updateHttpProxy());
                    for (Kin.House one : Kin.houses()) one.tell(to -> to.updateHttpProxy());
                } catch (android.os.RemoteException e) {
                    throw e.rethrowAsRuntimeException();
                }
                ProxyInfo info = sInfo;
                Broadcasts.sThis.tell(new Intent(Proxy.PROXY_CHANGE_ACTION).addFlags(Intent.FLAG_RECEIVER_REPLACE_PENDING)
                        .putExtra(Proxy.EXTRA_PROXY_INFO, info == null ? ProxyInfo.buildDirectProxy("", 0) : info));
            });
        }
    }

    private static ProxyInfo info(String is) {
        String[] words = is.split("\t", -1);
        if (words[0].equals("server")) return ProxyInfo.buildDirectProxy(words[1], Integer.parseInt(words[2]), without(words[3]));
        if (words[0].equals("script")) return ProxyInfo.buildPacProxy(Uri.parse(words[1]), server());
        return null;
    }

    /** Windows: "*.example.com;10.*;&lt;local>".  Android knows a star at one end, and no names "without a dot". */
    private static List<String> without(String list) {
        List<String> out = new ArrayList<>(List.of("localhost", "127.*", "[::1]"));  // (Windows never asks a proxy for these)
        for (String one : list.split("[; ]+")) {
            if (one.isEmpty() || one.startsWith("<")) continue;
            int scheme = one.indexOf("://");
            out.add(scheme < 0 ? one : one.substring(scheme + 3));
        }
        return out;
    }

    /** IProxyService, for PacProxySelector. */
    static final class Script {
        String resolvePacFile(String host, String url) {
            String is = sIs;
            if (is == null || !is.startsWith("script\t")) return "DIRECT";
            // (The script hears where, and not what is read there.)
            Uri all = Uri.parse(url);
            return Shell.words("proxyfor", is.substring(7), all.getScheme() + "://" + all.getEncodedAuthority() + "/");
        }
    }

    // ---------------------------------------------------------------- the server for those that do not ask a script
    private static synchronized int server() {
        try {
            if (sServer == null) {
                ServerSocket server = new ServerSocket(0, 50, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
                Thread listens = new Thread(() -> {
                    for (;;) {
                        try {
                            Socket one = server.accept();
                            start(() -> serve(one));
                        } catch (IOException e) {
                            System.err.println("engine: the way through the script of the proxy ends: " + e);
                            return;
                        }
                    }
                }, "engine script proxy");
                listens.setDaemon(true);
                listens.start();
                sServer = server;
            }
            return sServer.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void start(Runnable work) {
        Thread t = new Thread(work, "engine script proxy");
        t.setDaemon(true);
        t.start();
    }

    /** The first lines, up to the empty one. */
    private static String head(InputStream in) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (int c, end = 0; (c = in.read()) >= 0;) {
            all.write(c);
            end = c == '\n' ? end + 1 : c == '\r' ? end : 0;
            if (end == 2) return all.toString(StandardCharsets.ISO_8859_1);
            if (all.size() > LONGEST) break;
        }
        return null;
    }

    private static void serve(Socket from) {
        try (from) {
            from.setSoTimeout(WAIT);
            InputStream in = new java.io.BufferedInputStream(from.getInputStream());
            String head = head(in);
            if (head == null) return;
            String[] first = head.substring(0, head.indexOf('\n')).trim().split(" ");
            if (first.length != 3) return;
            boolean tunnel = first[0].equals("CONNECT");
            Uri to = Uri.parse(tunnel ? "https://" + first[1] : first[1]);
            if (to.getHost() == null) return;
            int port = to.getPort() > 0 ? to.getPort() : tunnel ? 443 : 80;
            IOException last = new IOException("no way");
            for (String way : new Script().resolvePacFile(to.getHost(), to.toString()).split(";")) {
                String[] words = way.trim().split(" ");
                boolean direct = !words[0].equals("PROXY");
                Socket on = new Socket(java.net.Proxy.NO_PROXY);
                try {
                    Uri proxy = direct ? null : Uri.parse("http://" + words[1]);
                    on.connect(direct ? new InetSocketAddress(InetAddress.getByName(bare(to.getHost())), port)
                            : new InetSocketAddress(InetAddress.getByName(bare(proxy.getHost())), proxy.getPort()), WAIT);
                } catch (IOException e) {
                    on.close();
                    last = e;
                    continue;
                }
                try (on) {
                    OutputStream out = on.getOutputStream();
                    if (direct && tunnel) say(from.getOutputStream(), "HTTP/1.1 200 Connection established\r\n\r\n");
                    else say(out, tunnel ? head : once(head, direct ? first[1].substring(first[1].indexOf('/', first[1].indexOf("://") + 3) < 0
                            ? first[1].length() : first[1].indexOf('/', first[1].indexOf("://") + 3)) : first[1], first));
                    from.setSoTimeout(0);
                    start(() -> pass(in, on));
                    pass(on.getInputStream(), from);
                }
                return;
            }
            say(from.getOutputStream(), "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
            Main.step("the proxy of the script: " + last);
        } catch (IOException e) {
            Main.step("a connection through the script of the proxy ended: " + e);
        }
    }

    private static String bare(String host) {
        return host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
    }

    /** One question for each connection: the next one may be for another server. */
    private static String once(String head, String path, String[] first) {
        StringBuilder out = new StringBuilder(first[0] + " " + (path.isEmpty() ? "/" : path) + " " + first[2] + "\r\n");
        String[] lines = head.split("\r?\n");
        for (int i = 1; i < lines.length; i++) {
            String name = lines[i].toLowerCase(java.util.Locale.ROOT);
            if (!lines[i].isEmpty() && !name.startsWith("connection:") && !name.startsWith("proxy-connection:")) out.append(lines[i]).append("\r\n");
        }
        return out.append("Connection: close\r\n\r\n").toString();
    }

    private static void say(OutputStream to, String words) throws IOException {
        to.write(words.getBytes(StandardCharsets.ISO_8859_1));
        to.flush();
    }

    /** Until one side ends; then the other hears that. */
    private static void pass(InputStream in, Socket to) {
        try {
            byte[] some = new byte[32 << 10];
            OutputStream out = to.getOutputStream();
            for (int n; (n = in.read(some)) >= 0;) {
                out.write(some, 0, n);
                out.flush();
            }
            to.shutdownOutput();
        } catch (IOException e) {
            try {
                to.close();
            } catch (IOException again) {
                Main.step("a connection does not close: " + again);
            }
        }
    }

    private Proxies() {}
}
