// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.PermissionInfo;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * IPermissionManager: what the app may do.
 *
 * As on a phone, small things that an app names in its manifest are allowed,
 * and things that touch the person's life are allowed once the person says so.
 */
final class Permissions {
    private static final String ANDROID = "android.permission.";
    /** Permissions that the person decides on, by the group in which they are asked. */
    private static final Map<String, List<String>> sAsked = Map.of(
            "location", List.of("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION",
                    "ACCESS_MEDIA_LOCATION"),
            "camera", List.of("CAMERA"),
            "microphone", List.of("RECORD_AUDIO"),
            "contacts", List.of("READ_CONTACTS", "WRITE_CONTACTS", "GET_ACCOUNTS"),
            "calendar", List.of("READ_CALENDAR", "WRITE_CALENDAR"),
            "phone", List.of("READ_PHONE_STATE", "READ_PHONE_NUMBERS", "CALL_PHONE", "ANSWER_PHONE_CALLS",
                    "READ_CALL_LOG", "WRITE_CALL_LOG", "PROCESS_OUTGOING_CALLS", "SEND_SMS", "RECEIVE_SMS",
                    "READ_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH"),
            "files", List.of("READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES",
                    "READ_MEDIA_VIDEO", "READ_MEDIA_AUDIO", "READ_MEDIA_VISUAL_USER_SELECTED"),
            "notifications", List.of("POST_NOTIFICATIONS"),
            "nearby", List.of("BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "BLUETOOTH_ADVERTISE", "NEARBY_WIFI_DEVICES",
                    "UWB_RANGING", "ACCESS_LOCAL_NETWORK"),
            "body", List.of("BODY_SENSORS", "BODY_SENSORS_BACKGROUND", "ACTIVITY_RECOGNITION"));
    /** What the dialog says, in Hebrew and in English. */
    private static final Map<String, String[]> sWords = Map.of(
            "location", new String[] {"לדעת איפה המחשב נמצא", "access this device's location"},
            "camera", new String[] {"לצלם תמונות ולהקליט וידאו", "take pictures and record video"},
            "microphone", new String[] {"להקליט קול", "record audio"},
            "contacts", new String[] {"לראות את אנשי הקשר", "access your contacts"},
            "calendar", new String[] {"לראות את היומן", "access your calendar"},
            "phone", new String[] {"להשתמש בטלפון ובהודעות", "use the phone and messages"},
            "files", new String[] {"לראות את התמונות והקבצים", "access photos and files"},
            "notifications", new String[] {"לשלוח התראות", "send you notifications"},
            "nearby", new String[] {"למצוא מכשירים קרובים ולהתחבר אליהם", "find and connect to nearby devices"},
            "body", new String[] {"לקבל נתונים על הפעילות הגופנית", "access your physical activity"});
    private static final String[] ADMIN = {"לנעול את המסך של המחשב, כמנהלת המכשיר", "lock this computer's screen, as a device admin app"};
    /** No app can ask for these; the person gives them on a page of the settings.  Their names in the file of answers. */
    private static final Map<String, String> sPages = Map.of("MANAGE_EXTERNAL_STORAGE", "allfiles");
    /** Not for apps. */
    private static final Set<String> sNever = Set.of("SYSTEM_ALERT_WINDOW",
            "WRITE_SETTINGS", "WRITE_SECURE_SETTINGS", "REQUEST_INSTALL_PACKAGES", "INSTALL_PACKAGES",
            "DELETE_PACKAGES", "PACKAGE_USAGE_STATS", "SCHEDULE_EXACT_ALARM", "READ_LOGS", "DUMP",
            "INTERACT_ACROSS_USERS", "INTERACT_ACROSS_USERS_FULL", "MANAGE_USERS", "READ_PRIVILEGED_PHONE_STATE",
            "UPDATE_DEVICE_STATS", "BATTERY_STATS", "MANAGE_MEDIA", "ACCESS_NOTIFICATIONS", "REBOOT");

    /** What the person said about one app.  Its file is shared by all windows of the phone. */
    private static final class Answers {
        final PackageParser.Package pkg;
        final Map<String, Boolean> said = new TreeMap<>();
        private final File file;
        private long stamp, looked;

        Answers(PackageParser.Package pkg) {
            this.pkg = pkg;
            file = new File("/data/system/permissions", pkg.packageName);
        }

        /** The settings may have changed it since; looks at most twice in a second. */
        Answers load() {
            long now = System.nanoTime();
            if (looked != 0 && now - looked < 500_000_000) return this;
            looked = now;
            long is = file.lastModified() * 31 + file.length();
            if (is == stamp) return this;
            stamp = is;
            said.clear();
            if (!file.exists()) return this;
            try {
                for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                    String[] parts = line.split("=", 2);
                    if (parts.length == 2) said.put(parts[0], parts[1].equals("true"));
                }
            } catch (IOException e) {
                System.err.println("engine: the permissions were not read: " + e);
            }
            return this;
        }

        /** The process outside of the box wrote it. */
        void again() {
            looked = 0;
            load();
        }

        /** The person said no twice: as on a phone, the app cannot ask any more, only the settings can. */
        boolean closed(String group) {
            return load().said.getOrDefault(group + ".closed", false);
        }

        void put(String group, boolean yes) {
            load().said.put(group, yes);
            if (!group.endsWith(".closed")) said.remove(group + ".closed");
            StringBuilder text = new StringBuilder();
            said.forEach((name, value) -> text.append(name).append('=').append(value).append('\n'));
            try {
                Files.write(file.toPath(), text.toString().getBytes(StandardCharsets.UTF_8));
                stamp = file.lastModified() * 31 + file.length();
            } catch (IOException e) {
                System.err.println("engine: the answer was not saved: " + e);
            }
        }
    }

    private static final Map<String, Answers> sApps = new HashMap<>();
    /** The app of this process. */
    private static Answers sOwn;

    static synchronized void start(Packages packages) {
        new File("/data/system/permissions").mkdirs();
        sOwn = new Answers(packages.mPackage);
        sApps.put(sOwn.pkg.packageName, sOwn);
    }

    private static synchronized Answers of(String name) {
        Answers known = sApps.get(name);
        if (known != null) return known.load();
        Installed app = Installed.get(name);
        if (app == null) return null;
        known = new Answers(app.pkg);
        sApps.put(name, known);
        return known.load();
    }

    static String group(String permission) {
        if (permission == null || !permission.startsWith(ANDROID)) return null;
        String name = permission.substring(ANDROID.length());
        for (Map.Entry<String, List<String>> group : sAsked.entrySet()) {
            if (group.getValue().contains(name)) return group.getKey();
        }
        return null;
    }

    private static String page(String permission) {
        return permission.startsWith(ANDROID) ? sPages.get(permission.substring(ANDROID.length())) : null;
    }

    /** Set while the engine itself asks a part of the app that only the system may ask. */
    static final ThreadLocal<Boolean> sSystem = new ThreadLocal<>();

    static int check(String permission) {
        if (sSystem.get() != null) return PackageManager.PERMISSION_GRANTED;
        if (android.os.Process.isIsolated()) return PackageManager.PERMISSION_DENIED;
        return check(sOwn == null ? null : sOwn.load(), permission);
    }

    /** Whether another app may do what a part of this one asks for. */
    static int check(String app, String permission) {
        Installed other = Installed.get(app);
        if (other == null) return PackageManager.PERMISSION_DENIED;
        if (Guests.trusted(other) && Guests.trusted(Installed.get(Packages.sThis.mPackage.packageName))) return PackageManager.PERMISSION_GRANTED;  // (of one author)
        for (PackageParser.Permission one : (List<PackageParser.Permission>) Packages.sThis.mPackage.permissions) {
            if (one.info.name.equals(permission) && (one.info.getProtection() & PermissionInfo.PROTECTION_MASK_BASE)
                    == PermissionInfo.PROTECTION_SIGNATURE) return PackageManager.PERMISSION_DENIED;
        }
        return check(of(app), permission);
    }

    /** Whether the user of a call, or of a process, may do that.  (As in Android, the system may do all.) */
    static int check(int user, String permission) {
        if (user == android.os.Process.myUid()) return check(permission);
        if (user == 0 || user == android.os.Process.SYSTEM_UID) return PackageManager.PERMISSION_GRANTED;
        String[] names = android.os.Process.isIsolatedUid(user) ? null : Packages.sThis.getPackagesForUid(user);
        return names == null ? PackageManager.PERMISSION_DENIED : user == Main.UID ? check(permission) : check(names[0], permission);
    }

    /** Android's service "permission_checker", for Java and for native code: whether all for whom some data is may have it. */
    static final class Checker {
        int checkPermission(String right, android.content.AttributionSourceState who, String why, boolean deliver, boolean start, boolean from, int operation) {
            // Each app of the chain needs it: who asks here, and for whom that one asks.  What gives the data itself (from) does not.
            boolean gives = from;
            for (android.content.AttributionSourceState one = who; one != null; one = one.next == null || one.next.length == 0 ? null : one.next[0]) {
                int uid = one.uid < 0 ? android.os.Process.myUid() : one.uid;  // (native code leaves it to the service)
                if (!gives && check(uid, right) != PackageManager.PERMISSION_GRANTED) return 2;  // PERMISSION_HARD_DENIED
                gives = false;
            }
            return 0;
        }

        void finishDataDelivery(int operation, android.content.AttributionSourceState who, boolean from) {}

        /** (Only the permission is a question to the person here.  What Android counts besides is always allowed.) */
        int checkOp(int operation, android.content.AttributionSourceState who, String why, boolean deliver, boolean start) {
            return 0;
        }
    }

    /** The same by the name of an app. */
    static int checkOf(String app, String permission) {
        return app != null && app.equals(Packages.sThis.mPackage.packageName) ? check(permission) : check(app, permission);
    }

    private static boolean defines(Installed app, String permission) {
        for (PackageParser.Permission one : (List<PackageParser.Permission>) app.pkg.permissions) {
            if (one.info.name.equals(permission)) return true;
        }
        return false;
    }

    /** Whether the permission is one that Google's services keep for themselves. */
    private static boolean kept(Answers app, String permission) {
        for (Installed guest : Guests.all()) {
            if (app.pkg == guest.pkg) continue;
            for (PackageParser.Permission one : (List<PackageParser.Permission>) guest.pkg.permissions) {
                if (one.info.name.equals(permission) && (one.info.getProtection() & PermissionInfo.PROTECTION_MASK_BASE)
                        == PermissionInfo.PROTECTION_SIGNATURE) return true;
            }
        }
        return false;
    }

    private static synchronized int check(Answers app, String permission) {
        if (app == null || permission == null) return PackageManager.PERMISSION_DENIED;
        for (PackageParser.Permission own : (List<PackageParser.Permission>) app.pkg.permissions) {
            if (own.info.name.equals(permission)) return PackageManager.PERMISSION_GRANTED;
        }
        if (!app.pkg.requestedPermissions.contains(permission)) return PackageManager.PERMISSION_DENIED;
        if (Guests.ofPhone(Installed.get(app.pkg.packageName))) return PackageManager.PERMISSION_GRANTED;  // (a part of Android)
        if (!permission.startsWith(ANDROID) && kept(app, permission)) return PackageManager.PERMISSION_DENIED;
        // Android asks for each of these itself, so that nobody else gets to a keyboard, a reader of notifications or a button of the panel.
        // (The home screen is the one with the panel.)
        if (permission.startsWith(ANDROID + "BIND_")) {
            Installed asks = Installed.get(app.pkg.packageName);
            boolean panel = permission.equals(ANDROID + "BIND_QUICK_SETTINGS_TILE")
                    && asks != null && asks.system && asks.app.packageName.equals("engine.home");
            return panel ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
        }
        String group = group(permission);
        if (group == null) group = page(permission);
        boolean yes = group != null ? app.said.getOrDefault(group, false)
                : !permission.startsWith(ANDROID) || !sNever.contains(permission.substring(ANDROID.length()));
        return yes ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
    }

    static Set<String> granted(String app) {
        Set<String> result = new HashSet<>();
        Answers answers = of(app);
        if (answers == null) return result;
        for (String name : (List<String>) answers.pkg.requestedPermissions) {
            if (check(answers, name) == PackageManager.PERMISSION_GRANTED) result.add(name);
        }
        return result;
    }

    /** An app asks for permissions: the person is asked once for each group.  On the main thread. */
    static void ask(Activity activity, String[] names, Consumer<int[]> done) {
        LinkedHashMap<String, Boolean> groups = new LinkedHashMap<>();
        for (String name : names) {
            String group = group(name);
            if (group != null && sOwn.pkg.requestedPermissions.contains(name)
                    && !sOwn.closed(group) && check(name) != PackageManager.PERMISSION_GRANTED) groups.put(group, true);
        }
        askNext(activity, new ArrayList<>(groups.keySet()), () ->
                done.accept(Arrays.stream(names).mapToInt(Permissions::check).toArray()));
    }

    /** The person is asked about something that is no permission.  On the main thread. */
    static void askFor(Activity activity, String group, Consumer<Boolean> done) {
        List<String> groups = new ArrayList<>();
        if (!sOwn.closed(group)) groups.add(group);
        askNext(activity, groups, () -> done.accept(said(sOwn.pkg.packageName, group)));
    }

    /** What the person said of an app. */
    static synchronized boolean said(String app, String group) {
        Answers answers = of(app);
        return answers != null && answers.said.getOrDefault(group, false);
    }

    /** This app wants something no more that the person allowed: the next time the person is asked again. */
    static synchronized void giveUp(String group) {
        if (Shell.boxed()) {
            Shell.giveUp(group);
            sOwn.again();
        } else {
            sOwn.put(group, false);
        }
    }

    private static void askNext(Activity activity, List<String> groups, Runnable done) {
        if (groups.isEmpty() || activity == null || activity.isFinishing()) {
            done.run();
            return;
        }
        String group = groups.remove(0);
        // (The question is that of the system and in its language, whatever languages the app has.)
        boolean hebrew = Installer.hebrew();
        CharSequence app = activity.getApplicationInfo().loadLabel(activity.getPackageManager());
        Boolean[] said = new Boolean[1];
        String[] words = group.equals(Admin.GROUP) ? ADMIN : sWords.get(group);
        boolean again = Boolean.FALSE.equals(sOwn.load().said.get(group));
        Main.step("ask for " + group);
        if (Shell.boxed()) {
            // Code of the app runs here too, and could press the button itself.
            new Thread(() -> {
                Shell.allow(group, hebrew, String.valueOf(app));
                Main.post(() -> {
                    synchronized (Permissions.class) {
                        sOwn.again();
                    }
                    askNext(activity, groups, done);
                });
            }, "ask").start();
            return;
        }
        Installer.dialog(activity)
                .setMessage(hebrew ? "לאפשר לאפליקציה \u2068" + app + "\u2069 " + words[0] + "?"
                        : "Allow " + app + " to " + words[1] + "?")
                .setPositiveButton(hebrew ? "אישור" : "Allow", (dialog, which) -> said[0] = true)
                .setNegativeButton(hebrew ? "לא" : "Don't allow", (dialog, which) -> said[0] = false)
                .setOnDismissListener(dialog -> {
                    if (said[0] != null) sOwn.put(group, said[0]);
                    if (said[0] == Boolean.FALSE && again) sOwn.put(group + ".closed", true);
                    askNext(activity, groups, done);
                })
                .show();
    }

    // What follows are methods of IPermissionManager.

    int checkPermission(String name, String permission, String device, int user) {
        return checkOf(name, permission);
    }

    int checkUidPermission(int uid, String permission, int device) {
        return check(uid, permission);
    }

    boolean shouldShowRequestPermissionRationale(String name, String permission, int device, int user) {
        String group = group(permission);
        synchronized (Permissions.class) {
            return group != null && Boolean.FALSE.equals(of(name).said.get(group)) && !of(name).closed(group);
        }
    }

    /** Whether an app may ask: 0 it has the permission, 1 it may, 2 it may not. */
    int getPermissionRequestState(String name, String permission, int device) {
        Answers app = of(name);
        String group = group(permission);
        int state = check(app, permission) == PackageManager.PERMISSION_GRANTED ? 0
                : app == null || group == null || app.closed(group)
                || !app.pkg.requestedPermissions.contains(permission) ? 2 : 1;
        if (state != 1) Main.step("no question for " + permission + ": " + (state == 0 ? "it has it" : app == null ? "no app " + name
                : "group " + group + ", answers " + app.said + ", in the manifest " + app.pkg.requestedPermissions));
        return state;
    }

    /** Whether the person was not asked yet about something. */
    static boolean open(String group) {
        return sOwn != null && !sOwn.load().said.containsKey(group);
    }

    PermissionInfo getPermissionInfo(String permission, String caller, int flags) {
        for (PackageParser.Permission own : (List<PackageParser.Permission>) sOwn.pkg.permissions) {
            if (own.info.name.equals(permission)) return PackageParser.generatePermissionInfo(own, flags);
        }
        if (permission == null || !permission.startsWith(ANDROID)) return null;
        PermissionInfo info = new PermissionInfo();
        info.name = permission;
        info.packageName = "android";
        if (group(permission) != null) info.group = "android.permission-group." + group(permission);
        info.protectionLevel = group(permission) != null ? PermissionInfo.PROTECTION_DANGEROUS
                : page(permission) != null ? PermissionInfo.PROTECTION_SIGNATURE | PermissionInfo.PROTECTION_FLAG_APPOP
                : PermissionInfo.PROTECTION_NORMAL;
        return info;
    }

    /** The settings of the phone change what other apps may do; other apps cannot. */
    private static void change(String name, String permission, boolean yes) {
        String group = Admin.PERMISSION.equals(permission) ? Admin.GROUP : group(permission) != null ? group(permission) : page(permission);
        Answers app = of(name);
        if (group == null || app == null) throw new IllegalArgumentException(name + " " + permission);
        if (!Installed.get(sOwn.pkg.packageName).system) throw new SecurityException("not a part of the system");
        synchronized (Permissions.class) {
            app.put(group, yes);
        }
    }

    void grantRuntimePermission(String name, String permission, String device, int user) {
        change(name, permission, true);
    }

    void revokeRuntimePermission(String name, String permission, String device, int user, String reason) {
        change(name, permission, false);
    }

    boolean isAutoRevokeExempted(String name, int user) {
        return true;
    }
}
