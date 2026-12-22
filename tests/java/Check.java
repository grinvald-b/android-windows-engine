// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Harder programs.  Each prints the same on Linux and on Windows.

import java.io.*;
import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.math.BigInteger;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.*;
import java.util.zip.*;

public class Check {
  interface Greeter { String greet(String name); }
  static class Node { Node next; int[] data = new int[50]; }
  static class Point implements Serializable { int x = 3; String s = "שלום"; }

  static int depth;
  static void recurse() { depth++; recurse(); }

  static void show(String name, Object value) { System.out.println(name + ": " + value); }

  static String caught(Callable<?> c) {
    try { return "returned " + c.call(); } catch (Throwable t) { return t.getClass().getName(); }
  }

  static void language() throws Exception {
    show("format", String.format(Locale.ROOT, "%05d %.3f %x %s", 42, Math.PI, 255, "ש"));
    show("factorial", IntStream.rangeClosed(1, 60).mapToObj(BigInteger::valueOf).reduce(BigInteger::multiply).get());
    show("regex", "a1b22c333".replaceAll("[0-9]+", "#"));
    double sum = 0;
    for (int i = 1; i < 2000000; i++) sum += Math.sin(i) / i;
    show("math", sum);
    show("words", Stream.of("d", "a", "c", "b").sorted(Comparator.reverseOrder()).collect(Collectors.joining(",")));
    Greeter g = (Greeter) Proxy.newProxyInstance(Check.class.getClassLoader(), new Class<?>[] {Greeter.class},
        (p, m, a) -> m.getName() + " " + a[0]);
    show("proxy", g.greet("x"));
    Method m = Check.class.getDeclaredMethod("show", String.class, Object.class);
    m.invoke(null, "reflection", 7);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ObjectOutputStream o = new ObjectOutputStream(bytes)) { o.writeObject(new Point()); }
    Point p = (Point) new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject();
    show("serialized", p.x + p.s);
    java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
    show("sha256", new BigInteger(1, sha.digest("abc".getBytes())).toString(16));
    show("provider", sha.getProvider().getName());
    SimpleDateFormat f = new SimpleDateFormat("EEEE d MMMM yyyy HH:mm", new Locale("he"));
    f.setTimeZone(TimeZone.getTimeZone("Asia/Jerusalem"));
    show("date", f.format(new Date(1782000000000L)));
  }

  static void errors() {
    Object text = "x";
    int[] three = new int[3];
    String none = three.length == 3 ? null : "";
    int zero = three[0];
    for (int i = 0; i < 3; i++) {
      show("null", caught(() -> none.length()));
      show("index", caught(() -> three[3]));
      show("cast", caught(() -> (Integer) text));
      show("divide", caught(() -> 1 / zero));
      show("overflow", caught(() -> { recurse(); return 0; }));
      show("memory", caught(() -> new long[Integer.MAX_VALUE].length));
    }
    show("deep", depth > 1000);
    show("other thread", caught(() -> {
      String[] got = new String[1];
      Thread t = new Thread(() -> got[0] = caught(() -> { recurse(); return 0; }));
      t.start();
      t.join();
      return got[0];
    }));
  }

  static void threads() throws Exception {
    final long[] plain = new long[1];
    AtomicLong atomic = new AtomicLong();
    ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
    Thread[] all = new Thread[16];
    for (int t = 0; t < all.length; t++) {
      all[t] = new Thread(() -> {
        for (int i = 0; i < 20000; i++) {
          synchronized (plain) { plain[0]++; }
          atomic.incrementAndGet();
          map.merge(i % 100, 1, Integer::sum);
        }
      });
      all[t].start();
    }
    for (Thread t : all) t.join();
    show("counters", plain[0] + " " + atomic + " " + map.values().stream().mapToInt(x -> x).sum());

    BlockingQueue<Integer> queue = new ArrayBlockingQueue<>(4);
    Thread producer = new Thread(() -> {
      try { for (int i = 0; i <= 5000; i++) queue.put(i); } catch (InterruptedException e) { }
    });
    producer.start();
    long total = 0;
    for (int v = 0; v != 5000; total += v) v = queue.take();
    show("queue", total);

    ExecutorService pool = Executors.newFixedThreadPool(8);
    List<Future<Integer>> results = new ArrayList<>();
    for (int i = 0; i < 500; i++) { final int n = i; results.add(pool.submit(() -> n * n)); }
    int squares = 0;
    for (Future<Integer> r : results) squares += r.get();
    pool.shutdown();
    show("pool", squares + " " + pool.awaitTermination(10, TimeUnit.SECONDS));

    for (int i = 0; i < 300; i++) { Thread t = new Thread(() -> atomic.incrementAndGet()); t.start(); t.join(); }
    show("many", atomic);

    Thread sleeper = new Thread(() -> {
      try { Thread.sleep(60000); } catch (InterruptedException e) { show("sleep", "interrupted"); }
    });
    sleeper.start();
    Thread.sleep(50);
    sleeper.interrupt();
    sleeper.join();
    long start = System.nanoTime();
    Thread.sleep(200);
    long ms = (System.nanoTime() - start) / 1000000;
    show("clock", ms >= 199 && ms < 1500);
    Object lock = new Object();
    start = System.nanoTime();
    synchronized (lock) { lock.wait(100); }
    ms = (System.nanoTime() - start) / 1000000;
    show("timed wait", ms >= 99 && ms < 1500);
  }

  static void memory() throws Exception {
    Thread[] all = new Thread[6];
    long[] sums = new long[all.length];
    for (int t = 0; t < all.length; t++) {
      final int id = t;
      all[t] = new Thread(() -> {
        Node keep = null;
        Random random = new Random(id);
        for (int i = 0; i < 60000; i++) {
          Node n = new Node();
          n.data[i % 50] = i;
          if (i % 100 == 0) { n.next = keep; keep = n; }
          if (i % 5000 == 0) { byte[] big = new byte[random.nextInt(1 << 20)]; sums[id] += big.length == 0 ? 0 : big[big.length / 2]; }
        }
        for (Node n = keep; n != null; n = n.next) for (int v : n.data) sums[id] += v;
      });
      all[t].start();
    }
    for (Thread t : all) t.join();
    show("sums", Arrays.toString(sums));
    WeakReference<byte[]> weak = new WeakReference<>(new byte[1000]);
    for (int i = 0; i < 20 && weak.get() != null; i++) { System.gc(); Thread.sleep(20); }
    show("collected", weak.get() == null);
  }

  static void files() throws Exception {
    Path folder = Paths.get("/data/check");
    Files.createDirectories(folder);
    Path file = folder.resolve("קובץ.txt");
    Files.write(file, "שורה 1\nline 2\n".getBytes(StandardCharsets.UTF_8));
    show("lines", Files.readAllLines(file));
    try (RandomAccessFile r = new RandomAccessFile(file.toFile(), "rw")) {
      r.seek(r.length());
      r.write("end".getBytes(StandardCharsets.UTF_8));
      r.setLength(r.length() + 5000);
      MappedByteBuffer b = r.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, r.length());
      b.put(5000, (byte) 'Z');
      b.force();
      r.seek(5000);
      show("mapped", (char) r.read() + " " + r.length());
    }
    Path moved = folder.resolve("moved");
    Files.move(file, moved, StandardCopyOption.REPLACE_EXISTING);
    show("list", Arrays.toString(folder.toFile().list()));
    show("missing", caught(() -> new FileInputStream(file.toFile())));
    ByteArrayOutputStream packed = new ByteArrayOutputStream();
    try (GZIPOutputStream z = new GZIPOutputStream(packed)) { z.write(Files.readAllBytes(moved)); }
    CRC32 crc = new CRC32();
    try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(packed.toByteArray()))) {
      byte[] part = new byte[777];
      for (int n; (n = in.read(part)) > 0;) crc.update(part, 0, n);
    }
    show("crc", crc.getValue());
    Files.delete(moved);
    Files.delete(folder);
    show("deleted", Files.exists(folder));
  }

  public static void main(String[] args) throws Exception {
    switch (args[0]) {
      case "language": language(); break;
      case "errors": errors(); break;
      case "threads": threads(); break;
      case "memory": memory(); break;
      case "files": files(); break;
      case "network": Network.run(); break;
    }
    System.out.println("done");
  }
}
