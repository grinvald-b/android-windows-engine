// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.location.Location;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

/** Makes a JPEG file of a picture of the camera, with the facts that phones write into it (Exif). */
final class Photo {
    private static final int BYTE = 1, TEXT = 2, SHORT = 3, LONG = 4, RATIO = 5, ANY = 7;
    private static final int TIFF = 8;  // the first directory begins there

    private static final class Entry {
        final int type, count;
        final byte[] value;

        Entry(int type, int count, byte[] value) {
            this.type = type;
            this.count = count;
            this.value = value;
        }
    }

    /** NV21 pixels to a file.  `turn` is how many degrees the picture must be turned to stand upright. */
    static byte[] make(byte[] dots, int width, int height, int quality, int turn, Location place) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(width * height / 2);
        if (!new YuvImage(dots, ImageFormat.NV21, width, height, null)
                .compressToJpeg(new Rect(0, 0, width, height), Math.max(1, Math.min(100, quality)), out)) {
            throw new IllegalStateException("no photo of " + width + "x" + height);
        }
        byte[] plain = out.toByteArray(), facts = facts(width, height, turn, place);
        byte[] result = new byte[plain.length + facts.length + 4];
        result[0] = (byte) 0xFF;
        result[1] = (byte) 0xD8;
        result[2] = (byte) 0xFF;
        result[3] = (byte) 0xE1;
        result[4] = (byte) (facts.length + 2 >> 8);
        result[5] = (byte) (facts.length + 2);
        System.arraycopy(facts, 0, result, 6, facts.length);
        System.arraycopy(plain, 2, result, 6 + facts.length, plain.length - 2);
        return result;
    }

    private static byte[] facts(int width, int height, int turn, Location place) {
        Date now = new Date();
        String time = time(now, "yyyy:MM:dd HH:mm:ss", TimeZone.getDefault());
        int zone = TimeZone.getDefault().getOffset(now.getTime()) / 60000;
        Entry offset = text(String.format(Locale.ROOT, "%s%02d:%02d", zone < 0 ? "-" : "+", Math.abs(zone) / 60, Math.abs(zone) % 60));

        TreeMap<Integer, Entry> camera = new TreeMap<>();
        camera.put(0x9000, new Entry(ANY, 4, "0232".getBytes(StandardCharsets.US_ASCII)));
        camera.put(0x9003, text(time));
        camera.put(0x9004, text(time));
        camera.put(0x9010, offset);
        camera.put(0x9011, offset);
        camera.put(0x9101, new Entry(ANY, 4, new byte[] {1, 2, 3, 0}));
        camera.put(0xA000, new Entry(ANY, 4, "0100".getBytes(StandardCharsets.US_ASCII)));
        camera.put(0xA001, new Entry(SHORT, 1, number(1, 2)));
        camera.put(0xA002, new Entry(LONG, 1, number(width, 4)));
        camera.put(0xA003, new Entry(LONG, 1, number(height, 4)));

        TreeMap<Integer, Entry> main = new TreeMap<>();
        main.put(0x010F, text(android.os.Build.MANUFACTURER));
        main.put(0x0110, text(android.os.Build.MODEL));
        main.put(0x0112, new Entry(SHORT, 1, number(turn == 90 ? 6 : turn == 180 ? 3 : turn == 270 ? 8 : 1, 2)));
        main.put(0x011A, ratios(72, 1));
        main.put(0x011B, ratios(72, 1));
        main.put(0x0128, new Entry(SHORT, 1, number(2, 2)));
        main.put(0x0132, text(time));
        main.put(0x0213, new Entry(SHORT, 1, number(1, 2)));
        // (The sizes do not depend on the values, so that these can be put in later.)
        main.put(0x8769, new Entry(LONG, 1, number(0, 4)));
        if (place != null) main.put(0x8825, new Entry(LONG, 1, number(0, 4)));

        int second = TIFF + directory(TIFF, main).length;
        byte[] details = directory(second, camera);
        main.put(0x8769, new Entry(LONG, 1, number(second, 4)));
        byte[] where = new byte[0];
        if (place != null) {
            int third = second + details.length;
            main.put(0x8825, new Entry(LONG, 1, number(third, 4)));
            where = directory(third, place(place));
        }
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.writeBytes(new byte[] {'E', 'x', 'i', 'f', 0, 0, 'I', 'I', 42, 0, TIFF, 0, 0, 0});
        all.writeBytes(directory(TIFF, main));
        all.writeBytes(details);
        all.writeBytes(where);
        return all.toByteArray();
    }

    private static TreeMap<Integer, Entry> place(Location place) {
        TreeMap<Integer, Entry> all = new TreeMap<>();
        TimeZone utc = TimeZone.getTimeZone("UTC");
        Date date = new Date(place.getTime());
        String[] time = time(date, "HH mm ss", utc).split(" ");
        all.put(0, new Entry(BYTE, 4, new byte[] {2, 3, 0, 0}));
        all.put(1, text(place.getLatitude() < 0 ? "S" : "N"));
        all.put(2, angle(place.getLatitude()));
        all.put(3, text(place.getLongitude() < 0 ? "W" : "E"));
        all.put(4, angle(place.getLongitude()));
        if (place.hasAltitude()) {
            all.put(5, new Entry(BYTE, 1, new byte[] {(byte) (place.getAltitude() < 0 ? 1 : 0)}));
            all.put(6, ratios((int) Math.round(Math.abs(place.getAltitude()) * 100), 100));
        }
        all.put(7, ratios(Integer.parseInt(time[0]), 1, Integer.parseInt(time[1]), 1, Integer.parseInt(time[2]), 1));
        all.put(0x1D, text(time(date, "yyyy:MM:dd", utc)));
        return all;
    }

    private static String time(Date date, String form, TimeZone zone) {
        java.text.SimpleDateFormat format = new java.text.SimpleDateFormat(form, Locale.ROOT);
        format.setTimeZone(zone);
        return format.format(date);
    }

    /** Degrees, minutes and seconds. */
    private static Entry angle(double degrees) {
        long parts = Math.round(Math.abs(degrees) * 36_000_000);  // of a second, 10000
        return ratios((int) (parts / 36_000_000), 1, (int) (parts / 600_000 % 60), 1, (int) (parts % 600_000), 10_000);
    }

    private static Entry ratios(int... numbers) {
        byte[] value = new byte[numbers.length * 4];
        for (int i = 0; i < numbers.length; i++) System.arraycopy(number(numbers[i], 4), 0, value, i * 4, 4);
        return new Entry(RATIO, numbers.length / 2, value);
    }

    private static Entry text(String text) {
        byte[] value = (text + '\0').getBytes(StandardCharsets.US_ASCII);
        return new Entry(TEXT, value.length, value);
    }

    private static byte[] number(int value, int size) {
        byte[] result = new byte[size];
        for (int i = 0; i < size; i++) result[i] = (byte) (value >> 8 * i);
        return result;
    }

    /** One directory, which stands `at` bytes after the beginning. */
    private static byte[] directory(int at, TreeMap<Integer, Entry> entries) {
        ByteArrayOutputStream table = new ByteArrayOutputStream(), more = new ByteArrayOutputStream();
        int end = at + 2 + 12 * entries.size() + 4;
        table.writeBytes(number(entries.size(), 2));
        for (Map.Entry<Integer, Entry> one : entries.entrySet()) {
            Entry entry = one.getValue();
            table.writeBytes(number(one.getKey(), 2));
            table.writeBytes(number(entry.type, 2));
            table.writeBytes(number(entry.count, 4));
            if (entry.value.length <= 4) {
                table.writeBytes(java.util.Arrays.copyOf(entry.value, 4));
            } else {
                table.writeBytes(number(end + more.size(), 4));
                more.writeBytes(entry.value);
                if (more.size() % 2 != 0) more.write(0);
            }
        }
        table.writeBytes(number(0, 4));
        table.writeBytes(more.toByteArray());
        return table.toByteArray();
    }

    private Photo() {}
}
