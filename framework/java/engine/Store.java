// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.AttributionSource;
import android.net.Uri;
import android.os.Bundle;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/** The provider "settings": what Settings.System, Secure and Global read and write. */
final class Store {
    /** One line for each: table, name and value.  All apps share it. */
    private static final File FILE = new File("/data/system/settings.txt");
    private static final Map<String, TreeMap<String, String>> sTables = new HashMap<>();
    private static long sStamp = -1;

    private static void put(String table, String name, String value) {
        sTables.computeIfAbsent(table, t -> new TreeMap<>()).put(name, value);
    }

    /** Reads the file, if it is another one than last time. */
    private static void load() {
        long stamp = FILE.lastModified() * 31 + FILE.length();
        if (stamp == sStamp) return;
        sStamp = stamp;
        sTables.clear();
        put("global", "device_provisioned", "1");
        put("global", "development_settings_enabled", "0");
        put("secure", "user_setup_complete", "1");
        put("system", "time_12_24", "24");
        put("system", "font_scale", "1.0");
        if (!FILE.exists()) return;
        try {
            for (String line : Files.readAllLines(FILE.toPath(), StandardCharsets.UTF_8)) {
                String[] parts = line.split("\t", 3);
                if (parts.length == 3) put(parts[0], parts[1], Uri.decode(parts[2]));
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("engine: the settings were not read: " + e);
        }
    }

    private static void save() {
        StringBuilder text = new StringBuilder();
        sTables.forEach((table, values) -> values.forEach((name, value) -> {
            if (value != null) text.append(table).append('\t').append(name).append('\t').append(Uri.encode(value)).append('\n');
        }));
        File part = new File(FILE.getPath() + "." + android.os.Process.myPid());
        try {
            Files.write(part.toPath(), text.toString().getBytes(StandardCharsets.UTF_8));
            if (!part.renameTo(FILE)) throw new IOException("rename");
            sStamp = FILE.lastModified() * 31 + FILE.length();
        } catch (IOException e) {
            part.delete();
            System.err.println("engine: the settings were not saved: " + e);
        }
    }

    static synchronized String get(String table, String name) {
        load();
        return sTables.getOrDefault(table, new TreeMap<>()).get(name);
    }

    static synchronized void set(String table, String name, String value) {
        load();
        if (value == null) {
            sTables.computeIfAbsent(table, t -> new TreeMap<>()).remove(name);
        } else {
            put(table, name, value);
        }
        save();
        if (name.equals("font_scale")) Activities.configure();
    }

    /** GET_system, PUT_global, DELETE_secure, LIST_config and so on. */
    Bundle call(AttributionSource who, String authority, String method, String name, Bundle extras) {
        Bundle result = new Bundle();
        int line = method.indexOf('_');
        if (line < 0) return result;
        String table = method.substring(line + 1);
        switch (method.substring(0, line)) {
            case "GET":
                result.putString("value", get(table, name));
                break;
            case "PUT":
                set(table, name, extras == null ? null : extras.getString("value"));
                break;
            case "DELETE":
                result.putInt("result_rows_deleted", get(table, name) == null ? 0 : 1);
                set(table, name, null);
                break;
            case "LIST":
                HashMap<String, String> found = new HashMap<>();
                String prefix = extras == null ? null : extras.getString("_prefix");
                synchronized (Store.class) {
                    load();
                    sTables.getOrDefault(table, new TreeMap<>()).forEach((key, value) -> {
                        if (prefix == null || key.startsWith(prefix)) found.put(key, value);
                    });
                }
                result.putSerializable("value", found);
                break;
            default:
                break;
        }
        return result;
    }
}
