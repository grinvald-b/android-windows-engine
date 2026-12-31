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
    private static String sNumber;
    /** Those that Android's own phone begins with. */
    private static final Map<String, String> SOUNDS = Map.of("ringtone", "ringtones/Ring_Synth_04.ogg",
            "notification_sound", "notifications/pixiedust.ogg", "alarm_alert", "alarms/Alarm_Classic.ogg");

    private static void put(String table, String name, String value) {
        sTables.computeIfAbsent(table, t -> new TreeMap<>()).put(name, value);
    }

    /** Reads the file, if it is another one than last time. */
    private static void load() {
        long stamp = FILE.lastModified() * 31 + FILE.length();
        if (stamp == sStamp) return;
        sStamp = stamp;
        sTables.clear();
        put("global", "mode_ringer", Integer.toString(android.media.AudioManager.RINGER_MODE_NORMAL));
        put("global", "device_provisioned", "1");
        put("global", "development_settings_enabled", "0");
        put("secure", "user_setup_complete", "1");
        put("secure", "accessibility_enabled", "0");
        // (Apps give this name to others, as in a list of the devices of an account.)
        for (String name : new String[] {"device_name", "default_device_name"}) put("global", name, android.os.Build.MODEL);
        put("secure", "bluetooth_name", android.os.Build.MODEL);
        for (String on : new String[] {"auto_time", "auto_time_zone", "wifi_on", "window_animation_scale",
                "transition_animation_scale", "animator_duration_scale"}) put("global", on, "1");
        for (String off : new String[] {"adb_enabled", "airplane_mode_on", "data_roaming", "mobile_data", "bluetooth_on",
                "stay_on_while_plugged_in"}) put("global", off, "0");
        put("system", "screen_off_timeout", "600000");
        put("system", "screen_brightness", "255");
        put("system", "screen_brightness_mode", "0");
        put("system", "accelerometer_rotation", "0");
        put("system", "user_rotation", "0");
        put("system", "haptic_feedback_enabled", "0");
        put("system", "sound_effects_enabled", "1");
        put("system", "time_12_24", "24");
        put("system", "font_scale", "1.0");
        SOUNDS.forEach((name, file) -> {
            String place = Library.sound(file);
            if (place != null) put("system", name, place);
        });
        if (!FILE.exists()) return;
        try {
            for (String line : Files.readAllLines(FILE.toPath(), StandardCharsets.UTF_8)) {
                String[] parts = line.split("\t", 3);
                if (parts.length == 3) put(parts[0], parts[1], Uri.decode(parts[2]));
                if (parts.length == 2) put(parts[0], parts[1], null);
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("engine: the settings were not read: " + e);
        }
    }

    private static void save() {
        StringBuilder text = new StringBuilder();
        sTables.forEach((table, values) -> values.forEach((name, value) -> {
            text.append(table).append('\t').append(name);
            if (value != null) text.append('\t').append(Uri.encode(value));  // (nothing: the person chose no sound, not the one of the beginning)
            text.append('\n');
        }));
        try {
            Durable.write(FILE, text.toString().getBytes(StandardCharsets.UTF_8));
            sStamp = FILE.lastModified() * 31 + FILE.length();
        } catch (IOException e) {
            System.err.println("engine: the settings were not saved: " + e);
        }
    }

    /** Android's number for an app on this device: another one for each app, and always the same. */
    private static String number() {
        File file = new File("/data/system/number");
        try {
            if (file.length() != 32) {
                byte[] made = new byte[32];
                new java.security.SecureRandom().nextBytes(made);
                Durable.write(file, made);
            }
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            digest.update(Files.readAllBytes(file.toPath()));
            byte[] out = digest.digest(String.valueOf(android.app.ActivityThread.currentPackageName()).getBytes(StandardCharsets.UTF_8));
            return String.format("%016x", java.nio.ByteBuffer.wrap(out).getLong());
        } catch (IOException | java.security.GeneralSecurityException e) {
            System.err.println("engine: no number: " + e);
            return "0123456789abcdef";
        }
    }

    static synchronized String get(String table, String name) {
        if ("android_id".equals(name) && table.equals("secure")) return sNumber != null ? sNumber : (sNumber = number());
        if (name.equals("location_mode") && table.equals("secure")) return Places.on() ? "3" : "0";  // (3: as exact as it can)
        load();
        return sTables.getOrDefault(table, new TreeMap<>()).get(name);
    }

    static synchronized void set(String table, String name, String value) {
        if (Shell.boxed()) {
            Shell.setting(table, name, value);  // (load() sees that the file is another one)
            return;
        }
        load();
        if (value == null && !(table.equals("system") && SOUNDS.containsKey(name))) {
            sTables.computeIfAbsent(table, t -> new TreeMap<>()).remove(name);
        } else {
            put(table, name, value);
        }
        save();
        if (name.equals(Listeners.ENABLED)) Listeners.tell();
        if (name.equals("engine_asleep_apps")) Shell.due();  // (what the apps that are closed wait for is another list now)
        if (LOOK.contains(name) || name.startsWith("engine_volume_") || name.startsWith("engine_mute_") || name.equals("animator_duration_scale")
                || name.equals(Device.CONTRAST)) {
            Main.post(Store::changed);  // here
            Shell.changed();  // and in every window; this process may have none, so that alone is not enough
        }
    }

    private static final java.util.Set<String> LOOK = java.util.Set.of("font_scale", "font_weight_adjustment", "ui_night_mode");

    /** The person changed something that open apps do not read again by themselves. */
    static void changed() {
        Look.refresh();
        Device.Marks.changed();
        Audio.loud();
        android.animation.ValueAnimator.setDurationScale(Windows.moves());
    }

    /** As Android: apps change settings only if the person allowed it, and there is no page here for that. */
    private static void mayChange(String table) {
        android.content.pm.ApplicationInfo app = Packages.sThis.mApp;
        if ((app.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) return;
        throw new SecurityException(table.equals("system") ? app.packageName + " was not granted this permission: android.permission.WRITE_SETTINGS."
                : "Permission denial: writing to settings requires:android.permission.WRITE_SECURE_SETTINGS");
    }

    /** The sound that the person chose, or that Android begins with: as on a phone only at the address of its copy, where Ringtone reads it. */
    private static android.content.res.AssetFileDescriptor sound(Uri uri, String mode) {
        java.util.List<String> parts = uri.getPathSegments();
        String name = parts.size() == 2 && parts.get(0).equals("system") ? parts.get(1) : "";
        if (!name.matches("(ringtone|notification_sound|alarm_alert)_cache")) {
            throw Documents.missing("Direct file access no longer supported; ringtone playback is available through android.media.Ringtone");
        }
        if (!mode.equals("r")) mayChange("system");
        String chosen = get("system", name.substring(0, name.length() - "_cache".length()));
        if (chosen == null) throw Documents.missing("no sound is chosen: " + name);
        return new android.content.res.AssetFileDescriptor(
                Library.get(android.app.ActivityThread.currentApplication()).openFile(Uri.parse(chosen), "r"), 0, -1);
    }

    android.os.ParcelFileDescriptor openFile(AttributionSource who, Uri uri, String mode, android.os.ICancellationSignal signal) {
        return sound(uri, mode).getParcelFileDescriptor();
    }

    android.content.res.AssetFileDescriptor openAssetFile(AttributionSource who, Uri uri, String mode, android.os.ICancellationSignal signal) {
        return sound(uri, mode);
    }

    android.content.res.AssetFileDescriptor openTypedAssetFile(AttributionSource who, Uri uri, String type, Bundle how,
            android.os.ICancellationSignal signal) {
        return sound(uri, "r");
    }

    /** GET_system, PUT_global, DELETE_secure, LIST_config and so on. */
    Bundle call(AttributionSource who, String authority, String method, String name, Bundle extras) {
        Bundle result = new Bundle();
        if (method.equals("WINDOWS") && Packages.sThis.mPackage.packageName.equals("engine.home")) {
            // Not a setting of Android: what the panel of the home screen shows of the computer, and changes.  (runtime/panel.cc)
            result.putString("value", Shell.windows(name, extras == null ? null : extras.getString("value")));
            return result;
        }
        if (method.equals("WALLPAPER")) {  // the same: which app draws the wallpaper of the home screen
            Walls.choose(name == null ? null : android.content.ComponentName.unflattenFromString(name), extras != null && extras.getBoolean("look"));
            return result;
        }
        int line = method.indexOf('_');
        if (line < 0) return result;
        String table = method.substring(line + 1);
        String what = method.substring(0, line);
        if (what.equals("PUT") || what.equals("DELETE")) mayChange(table);
        switch (what) {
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
                        if (value != null && (prefix == null || key.startsWith(prefix))) found.put(key, value);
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
