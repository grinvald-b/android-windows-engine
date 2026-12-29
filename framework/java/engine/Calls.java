// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/** For the tests: who calls a method of Android, from what Android's own tracing of methods writes down. */
final class Calls {
    /** Watches for some time, and then tells the last calls before each call of that method in the main thread, and how often. */
    static void watch(String method, int milliseconds, Consumer<String> done) {
        File file = new File(android.app.ActivityThread.currentApplication().getCacheDir(), "engine-calls.trace");
        android.os.Debug.startMethodTracing(file.getPath(), 64 << 20);
        Main.handler().postDelayed(() -> {
            android.os.Debug.stopMethodTracing();
            String all;
            try {
                all = read(Files.readAllBytes(file.toPath()), method);
            } catch (IOException e) {
                all = "\n  " + e;
            } finally {
                file.delete();
            }
            done.accept(all);
        }, milliseconds);
    }

    /** A text with the names of all methods, and then a record for each time that one began or ended. */
    private static String read(byte[] bytes, String method) throws IOException {
        int at = 0;
        Map<Integer, String> names = new HashMap<>();
        String part = "";
        int main = -1;
        while (!part.equals("*end")) {
            int end = at;
            while (end < bytes.length && bytes[end] != '\n') end++;
            if (end == bytes.length) throw new IOException("a trace of another form: " + new String(bytes, 0, Math.min(80, bytes.length), StandardCharsets.ISO_8859_1));
            String line = new String(bytes, at, end - at, StandardCharsets.UTF_8);
            at = end + 1;
            if (line.startsWith("*")) {
                part = line;
            } else if (part.equals("*threads") && line.endsWith("\tmain")) {
                main = Integer.parseInt(line.split("\t")[0]);
            } else if (part.equals("*methods")) {
                String[] words = line.split("\t");
                names.put(Integer.decode(words[0]), words[1].substring(words[1].lastIndexOf('.') + 1) + "." + words[2]);
            }
        }
        ByteBuffer data = ByteBuffer.wrap(bytes, at, bytes.length - at).slice().order(ByteOrder.LITTLE_ENDIAN);
        int form = data.getShort(4), start = data.getShort(6), size = form >= 3 ? data.getShort(16) : 10;
        Map<String, Integer> found = new TreeMap<>();
        ArrayDeque<String> now = new ArrayDeque<>();
        for (int i = start; i + size <= data.capacity(); i += size) {
            if ((data.getShort(i) & 0xffff) != main) continue;
            int what = data.getInt(i + 2);
            if ((what & 3) != 0) {
                now.poll();
                continue;
            }
            String name = names.getOrDefault(what & ~3, "?");
            now.push(name);
            if (!name.equals(method)) continue;
            StringBuilder who = new StringBuilder();
            int count = 0;
            String last = "";
            for (String one : now) {  // (a call that goes up through many views is told once)
                if (one.equals(last)) continue;
                if (count++ == 24) break;
                who.append(count == 1 ? "" : count % 6 == 1 ? "\n      < " : " < ").append(one);
                last = one;
            }
            found.merge(who.toString(), 1, Integer::sum);
        }
        StringBuilder all = new StringBuilder();
        found.forEach((who, times) -> all.append("\n  called ").append(times).append(" times: ").append(who));
        return all.length() == 0 ? "\n  nobody calls " + method : all.toString();
    }

    private Calls() {}
}
