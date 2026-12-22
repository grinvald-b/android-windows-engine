// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Sockets, all inside this computer; or, with addresses, real pages. */
final class Network {
  private static final InetAddress HERE = here();

  private static InetAddress here() {
    try {
      return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  private static void show(String name, Object value) {
    System.out.println(name + ": " + value);
  }

  /** The kind of error that the work ends with. */
  private static String error(Callable<?> work) {
    try {
      return "none, " + work.call();
    } catch (Exception e) {
      return e.getClass().getName();
    }
  }

  static void run() throws Exception {
    ExecutorService pool = Executors.newCachedThreadPool();
    // A lot of data in both directions at once.
    byte[] data = new byte[3 << 20];
    new Random(5).nextBytes(data);
    try (ServerSocket server = new ServerSocket(0, 50, HERE)) {
      Future<Integer> echo = pool.submit(() -> {
        try (Socket s = server.accept()) {
          byte[] part = new byte[50000];
          int all = 0;
          for (int n; (n = s.getInputStream().read(part)) > 0; all += n) s.getOutputStream().write(part, 0, n);
          return all;
        }
      });
      try (Socket s = new Socket(HERE, server.getLocalPort())) {
        s.setTcpNoDelay(true);
        s.setKeepAlive(true);
        s.setSoLinger(true, 3);
        show("options", s.getTcpNoDelay() + " " + s.getKeepAlive() + " " + s.getSoLinger() + " " + s.getReuseAddress());
        show("address", s.getInetAddress().getHostAddress() + " " + s.isConnected());
        Future<?> writer = pool.submit(() -> {
          s.getOutputStream().write(data);
          s.shutdownOutput();
          return null;
        });
        byte[] back = new byte[data.length];
        new DataInputStream(s.getInputStream()).readFully(back);
        show("same", Arrays.equals(data, back) + ", then " + s.getInputStream().read());
        writer.get();
      }
      show("echo", echo.get());

      // Many at once.
      Future<Integer> greeter = pool.submit(() -> {
        int sum = 0;
        for (int i = 0; i < 40; i++) {
          try (Socket s = server.accept()) {
            int n = new DataInputStream(s.getInputStream()).readInt();
            new DataOutputStream(s.getOutputStream()).writeUTF("שלום " + n);
            sum += n;
          }
        }
        return sum;
      });
      Future<?>[] all = new Future<?>[40];
      for (int i = 0; i < 40; i++) {
        int n = i;
        all[i] = pool.submit(() -> {
          try (Socket s = new Socket(HERE, server.getLocalPort())) {
            new DataOutputStream(s.getOutputStream()).writeInt(n);
            return new DataInputStream(s.getInputStream()).readUTF().equals("שלום " + n);
          }
        });
      }
      boolean good = true;
      for (Future<?> f : all) good &= (Boolean) f.get();
      show("forty", good + " " + greeter.get());

      // Limits of time, and a close under a waiting thread.
      server.setSoTimeout(100);
      show("accept, late", error(server::accept));
      server.setSoTimeout(0);
      try (Socket s = new Socket(HERE, server.getLocalPort()); Socket other = server.accept()) {
        s.setSoTimeout(100);
        show("read, late", error(() -> s.getInputStream().read()));
        s.setSoTimeout(0);
        Future<String> waits = pool.submit(() -> error(() -> s.getInputStream().read()));
        Thread.sleep(200);
        s.close();
        show("read, closed", waits.get());
        show("end", other.getInputStream().read());
      }
      Future<String> waits = pool.submit(() -> error(server::accept));
      Thread.sleep(200);
      server.close();
      show("accept, closed", waits.get());
      int port = server.getLocalPort();
      show("nobody", error(() -> new Socket(HERE, port)));
    }

    // Without waiting.
    try (Selector selector = Selector.open(); ServerSocketChannel server = ServerSocketChannel.open()) {
      server.bind(new InetSocketAddress(HERE, 0));
      server.configureBlocking(false);
      server.register(selector, SelectionKey.OP_ACCEPT);
      show("nothing yet", selector.select(50) + " " + (server.accept() == null));
      InetSocketAddress place = (InetSocketAddress) server.getLocalAddress();
      Future<String> client = pool.submit(() -> {
        try (SocketChannel c = SocketChannel.open(place)) {
          c.write(ByteBuffer.wrap("hello".getBytes()));
          ByteBuffer b = ByteBuffer.allocate(5);
          while (b.hasRemaining() && c.read(b) >= 0) {}
          return new String(b.array());
        }
      });
      boolean ended = false;
      while (!ended) {
        selector.select();
        for (SelectionKey key : selector.selectedKeys()) {
          if (key.isAcceptable()) {
            SocketChannel c = server.accept();
            c.configureBlocking(false);
            c.register(selector, SelectionKey.OP_READ);
          } else {
            SocketChannel c = (SocketChannel) key.channel();
            ByteBuffer b = ByteBuffer.allocate(100);
            if (c.read(b) < 0) {
              c.close();
              ended = true;
              continue;
            }
            b.flip();
            byte[] text = new byte[b.remaining()];
            b.get(text);
            c.write(ByteBuffer.wrap(new String(text).toUpperCase().getBytes()));
          }
        }
        selector.selectedKeys().clear();
      }
      show("selector", client.get());
      try (SocketChannel c = SocketChannel.open()) {  // connects while it does something else
        c.configureBlocking(false);
        boolean now = c.connect(place);
        c.register(selector, SelectionKey.OP_CONNECT);
        while (!now && !c.isConnected()) {
          selector.select();
          if (c.isConnectionPending()) c.finishConnect();
          selector.selectedKeys().clear();
        }
        show("connected", c.isConnected());
      }
    }

    // Single messages.
    try (DatagramSocket a = new DatagramSocket(0, HERE); DatagramSocket b = new DatagramSocket(0, HERE)) {
      a.send(new DatagramPacket("one".getBytes(), 3, HERE, b.getLocalPort()));
      a.send(new DatagramPacket(new byte[2000], 2000, HERE, b.getLocalPort()));
      DatagramPacket p = new DatagramPacket(new byte[1000], 1000);
      b.receive(p);
      show("message", new String(p.getData(), 0, p.getLength()) + " " + (p.getPort() == a.getLocalPort()) + " "
          + p.getAddress().getHostAddress());
      b.receive(p);
      show("cut", p.getLength());
      b.setSoTimeout(100);
      show("no message", error(() -> {
        b.receive(p);
        return null;
      }));
      a.setBroadcast(true);
      show("broadcast", a.getBroadcast());
    }
    show("localhost", InetAddress.getByName("localhost").isLoopbackAddress());
    pool.shutdown();
  }

  /** Reads pages: the names, the certificates and the way there must all work. */
  public static void main(String[] pages) throws Exception {
    for (String page : pages) {
      try {
        HttpURLConnection c = (HttpURLConnection) new URL(page).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(15000);
        int size = 0;
        try (InputStream in = c.getInputStream()) {
          byte[] part = new byte[10000];
          for (int n; (n = in.read(part)) > 0;) size += n;
        }
        System.out.println("PAGE " + page + " " + c.getResponseCode() + " " + (size > 0));
      } catch (Exception e) {
        System.out.println("PAGE " + page + " " + e);
      }
    }
  }
}
