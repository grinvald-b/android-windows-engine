// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.SystemClock;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.TreeMap;

/**
 * How long the person had this app in front, on each of the last days.  It is written when another window comes to the
 * front or the app ends, and nothing happens in between.  The settings show it (SettingsActivity's "screen time").
 */
final class Front {
    private static final String FILE = "front.txt";  // a line for each day: 2026-12-29 61000, in thousandths of a second
    private static final int DAYS = 28;
    private static long sSince = -1;

    static synchronized void active(boolean now) {
        if (now && sSince < 0) sSince = SystemClock.elapsedRealtime();
        if (!now) done();
    }

    static synchronized void done() {
        if (sSince < 0) return;
        long span = SystemClock.elapsedRealtime() - sSince, until = System.currentTimeMillis();
        sSince = -1;
        try {
            add(until - span, until);
        } catch (IOException | RuntimeException e) {
            System.err.println("engine: the time in front was not kept: " + e);
        }
    }

    private static void add(long from, long until) throws IOException {
        File file = Shell.own(FILE), part = new File(file.getPath() + "." + android.os.Process.myPid());
        Map<String, Long> days = new TreeMap<>();
        if (file.exists()) {
            for (String line : Files.readAllLines(file.toPath())) {
                String[] parts = line.split(" ");
                days.put(parts[0], Long.parseLong(parts[1]));
            }
        }
        while (from < until) {
            ZonedDateTime start = Instant.ofEpochMilli(from).atZone(ZoneId.systemDefault());
            LocalDate day = start.toLocalDate();
            long end = Math.min(until, day.plusDays(1).atStartOfDay(start.getZone()).toInstant().toEpochMilli());
            days.merge(day.toString(), end - from, Long::sum);
            from = end;
        }
        while (days.size() > DAYS) days.remove(days.keySet().iterator().next());
        StringBuilder all = new StringBuilder();
        days.forEach((day, time) -> all.append(day).append(' ').append(time).append('\n'));
        Files.write(part.toPath(), all.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
