// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityThread;
import android.app.Application;
import android.app.ITransientNotification;
import android.app.ITransientNotificationCallback;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.PendingIntent;
import android.content.pm.ParceledListSlice;
import android.graphics.PixelFormat;
import android.os.Binder;
import android.os.IBinder;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ToastPresenter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** INotificationManager: notifications, and the short messages called toasts. */
@Kin.Shared
final class Notices {
    private static final class Shown {
        final String tag;
        final int id, number;
        final long time = System.currentTimeMillis();
        Notification notice;
        boolean foreground;
        Runnable expiry;

        Shown(String tag, int id, int number) {
            this.tag = tag;
            this.id = id;
            this.number = number;
        }
    }

    /** An absent tag differs from every string, including "" and "null". */
    private static String noticeKey(String tag, int id) {
        return tag == null ? Integer.toString(id) : id + "|" + tag;
    }

    private static final Map<String, Shown> sNotices = new LinkedHashMap<>();
    private static final Map<String, NotificationChannel> sChannels = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, NotificationChannelGroup> mGroups = new java.util.concurrent.ConcurrentHashMap<>();
    private static int sLast;
    /** That of downloads which go on.  On a phone they are shown by another app, so this one does not see them among its own. */
    private static final NotificationChannel sDownloads = new NotificationChannel(Downloads.CHANNEL, "Downloads", 2);

    private static NotificationChannel channel(Notification notice) {
        String id = String.valueOf(notice.getChannelId());
        return id.equals(Downloads.CHANNEL) ? sDownloads : sChannels.get(id);
    }

    /** What the person does with a notification; else it is the number of one of its buttons.  (As in runtime/window.cc.) */
    static final int OPENED = -1, ALL_GONE = -2, GONE = -4;
    /** The home screen asks for it: the app as the package, "number" and "what". */
    static final String CHOSEN = "engine.NOTICE";

    /** Next to the clock of Windows, which also shows it for some seconds if it is a new one. */
    static void post(String tag, int id, Notification notice) {
        post(tag, id, notice, false);
    }

    static void postForeground(int id, Notification notice) {
        post(null, id, notice, true);
    }

    static synchronized void demote(int id) {
        Shown shown = sNotices.get(noticeKey(null, id));
        if (shown == null || !shown.foreground) return;
        shown.foreground = false;
        shown.notice.flags &= ~Notification.FLAG_FOREGROUND_SERVICE;
        changed();
        Listeners.posted(of(shown), channel(shown.notice));
    }

    // Called under the same lock as post and gone. A dequeued timer can race a replacement.
    private static void scheduleExpiry(String key, Shown shown, long delay) {
        if (shown.expiry != null) Main.handler().removeCallbacks(shown.expiry);
        shown.expiry = null;
        if (delay <= 0) return;
        shown.expiry = new Runnable() {
            @Override public void run() {
                synchronized (Notices.class) {
                    if (shown.expiry != this || sNotices.get(key) != shown) return;
                    shown.expiry = null;
                    if (!shown.foreground) gone(key, NotificationListenerService.REASON_TIMEOUT);
                }
            }
        };
        long now = android.os.SystemClock.uptimeMillis();
        Main.handler().postAtTime(shown.expiry, now + Math.min(delay, Long.MAX_VALUE - now));
    }

    private static synchronized void post(String tag, int id, Notification original, boolean foreground) {
        String key = noticeKey(tag, id);
        Shown shown = sNotices.get(key);
        boolean known = shown != null;
        if (!known) sNotices.put(key, shown = new Shown(tag, id, ++sLast));
        String before = known ? text(shown.notice, Notification.EXTRA_TITLE) + '\n' + words(shown.notice) : null;
        // Only the service lifecycle grants foreground status. Keep it across notify() updates.
        shown.foreground |= foreground;
        Notification notice = shown.foreground || (original.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0
                ? original.clone() : original;
        if (shown.foreground) notice.flags |= Notification.FLAG_FOREGROUND_SERVICE;
        else if (notice != original) notice.flags &= ~Notification.FLAG_FOREGROUND_SERVICE;
        shown.notice = notice;
        scheduleExpiry(key, shown, notice.getTimeoutAfter());
        changed();
        String title = text(notice, Notification.EXTRA_TITLE), text = words(notice);
        if (!(title + '\n' + text).equals(before)) remember(notice, title, text);
        Main.step("notification " + title);
        NotificationChannel channel = channel(notice);
        boolean quiet = channel != null && channel.getImportance() < 3  // less than "default": without a sound
                || known && (notice.flags & (Notification.FLAG_ONLY_ALERT_ONCE | Notification.FLAG_ONGOING_EVENT
                        | Notification.FLAG_FOREGROUND_SERVICE)) != 0
                || (notice.flags & Notification.FLAG_GROUP_SUMMARY) != 0 && notice.getGroup() != null
                || disturbs(notice) || silent();
        if (channel != null && channel.getImportance() == 0) return;
        Listeners.posted(of(shown), channel);
        StringBuilder words = new StringBuilder(title.replace('\0', ' ')).append('\0').append(text.replace('\0', ' '));
        if (notice.actions != null) {
            for (Notification.Action action : notice.actions) {
                words.append('\0').append(answer(action) == null ? "" : "\1")  // (kAsksForWords in runtime/engine.h)
                        .append(String.valueOf(action.title).replace('\0', ' '));
            }
        }
        if (quiet) Main.step("it comes without a sound");
        else saveFace(shown.number, notice);
        Desktop.post(shown.number, quiet ? 1 : 0, words.toString());
        // An alarm clock or a call: what a phone shows over its locked screen comes in the window, if nobody sees the app.
        if (!known && notice.fullScreenIntent != null && (Notification.CATEGORY_ALARM.equals(notice.category)
                || Notification.CATEGORY_CALL.equals(notice.category))) Main.post(() -> Activities.sThis.ring(notice.fullScreenIntent));
    }

    /** Is there one that the person has not answered yet? */
    static synchronized boolean waits() {
        for (Shown shown : sNotices.values()) {
            if ((shown.notice.flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_FOREGROUND_SERVICE)) == 0 && seen(shown.tag, shown.id)) return true;
        }
        return false;
    }

    /** The history of a new phone, which the person switches on: the words of the last ones, only on this computer. */
    private static void remember(Notification notice, String title, String text) {
        if (!"1".equals(Store.get("secure", "notification_history_enabled")) || title.isEmpty() && text.isEmpty()
                || (notice.flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_FOREGROUND_SERVICE)) != 0
                || (notice.flags & Notification.FLAG_GROUP_SUMMARY) != 0 && notice.getGroup() != null) return;
        java.nio.file.Path file = Shell.own(PAST).toPath();
        try {
            List<String> all = new ArrayList<>();
            if (java.nio.file.Files.exists(file)) for (String line : java.nio.file.Files.readAllLines(file)) {
                if (System.currentTimeMillis() - new org.json.JSONObject(line).getLong("time") < 86_400_000) all.add(line);
            }
            all.add(new org.json.JSONObject().put("time", System.currentTimeMillis()).put("title", title).put("text", text).toString());
            java.nio.file.Files.write(file, all.subList(Math.max(0, all.size() - 50), all.size()));
        } catch (Exception e) {  // (as in write())
            System.err.println("engine: a notification is not remembered: " + e);
        }
    }

    /** The person wants this app without a sound and without a window. */
    private static boolean silent() {
        String all = Store.get("global", "engine_silent_apps");
        return all != null && List.of(all.split(" ")).contains(Packages.sThis.mPackage.packageName);
    }

    /** "Do not disturb" is on: the person switched it on, or it is one of the hours that they chose for it. */
    private static boolean quiet() {
        String on = Store.get("global", "zen_mode"), hours = Store.get("global", "engine_quiet_hours");
        if (on != null && !on.equals("0")) return true;
        if (hours == null) return false;
        String[] parts = hours.split("-");  // (in minutes of the day; the end may be on the next one)
        int from = Integer.parseInt(parts[0]), until = Integer.parseInt(parts[1]);
        java.time.LocalTime time = java.time.LocalTime.now();
        int since = Math.floorMod(time.getHour() * 60 + time.getMinute() - from, 1440);
        if (since >= Math.floorMod(until - from, 1440)) return false;
        // Switched off by hand, it stays off until the hours begin again.
        long now = System.currentTimeMillis(), began = now - now % 60000 - since * 60000L;
        String off = Store.get("global", "engine_quiet_off");
        return off == null || Long.parseLong(off) < began;
    }

    /** Whether "do not disturb" keeps it silent.  Alarms and calls are heard, as on a new phone. */
    private static boolean disturbs(Notification notice) {
        return quiet() && !Notification.CATEGORY_ALARM.equals(notice.category)
                && !Notification.CATEGORY_CALL.equals(notice.category);
    }

    /** What it says below its title. */
    private static String words(Notification notice) {
        String text = text(notice, Notification.EXTRA_TEXT);
        Object[] messages = (Object[]) notice.extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null && messages.length > 0) {
            CharSequence last = ((android.os.Bundle) messages[messages.length - 1]).getCharSequence("text");
            if (last != null) text = last.toString();
        }
        return text.isEmpty() ? text(notice, Notification.EXTRA_BIG_TEXT) : text;
    }

    private static String text(Notification notice, String what) {
        CharSequence text = notice.extras.getCharSequence(what);
        return text == null ? "" : text.toString();
    }

    private static StatusBarNotification of(Shown shown) {
        String name = Packages.sThis.mPackage.packageName;
        return new StatusBarNotification(name, name, shown.id, shown.tag, android.os.Process.myUid(), android.os.Process.myPid(), shown.notice,
                android.os.Process.myUserHandle(), null, shown.time);
    }

    /** For those that may read them: what this app shows now. */
    static synchronized void tellAll() {
        for (Shown shown : sNotices.values()) if (seen(shown.tag, shown.id)) Listeners.there(of(shown), channel(shown.notice));
    }

    /** One that may read them clears one, as the person could. */
    static void cleared(String key) {
        PendingIntent told = null;
        synchronized (Notices.class) {
            for (Shown shown : new ArrayList<>(sNotices.values())) {
                StatusBarNotification one = of(shown);
                if (!one.getKey().equals(key) || !one.isClearable()) continue;
                told = shown.notice.deleteIntent;
                gone(noticeKey(shown.tag, shown.id), NotificationListenerService.REASON_LISTENER_CANCEL);
            }
        }
        if (told != null) try {
            told.send();
        } catch (Exception e) {  // (CanceledException, which the classes to compile with do not say)
            System.err.println("engine: an old notification");
        }
    }

    private static void remove(String key) {
        gone(key, NotificationListenerService.REASON_APP_CANCEL);
    }

    private static synchronized void gone(String key, int reason) {
        Shown shown = sNotices.remove(key);
        if (shown == null) return;
        scheduleExpiry(key, shown, 0);
        Listeners.removed(of(shown), channel(shown.notice), reason);
        Desktop.post(shown.number, 2, "");
        Shell.own(FACE + shown.number + ".png").delete();
        changed();
        Activities.idle();
    }

    // ---------------------------------------------------------------- the list of the home screen
    private static final String FILE = "notices.json", PAST = "past.txt", FACE = "face-";  // PAST: a line for each, the newest last
    private static final java.io.File BOXES = new java.io.File("/data/system/boxes");
    private static boolean sWrites;

    /** The app has just begun: what its last process wrote is old. */
    static void begin() {
        Shell.own(FILE).delete();
        java.io.File[] faces = Shell.own(FILE).getParentFile().listFiles((folder, name) -> name.startsWith(FACE));
        if (faces != null) for (java.io.File face : faces) face.delete();
    }

    /** Each app writes down what it shows now, and the home screen reads the files of all that are open. */
    private static synchronized void changed() {
        if (sWrites) return;
        sWrites = true;
        Main.handler().postDelayed(Notices::write, 100);  // (many change several at once, or one again and again)
    }

    /** What an app plays has changed, and a notification may be about that. */
    static synchronized void plays() {
        for (Shown shown : sNotices.values()) {
            if (!shown.notice.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) continue;
            changed();
            return;
        }
    }

    private static void write() {
        org.json.JSONArray all = new org.json.JSONArray();
        java.io.File file = Shell.own(FILE), part = Shell.own(FILE + ".new");
        try {
            synchronized (Notices.class) {
                sWrites = false;
                for (Shown shown : sNotices.values()) {
                    Notification n = shown.notice;
                    NotificationChannel channel = channel(n);
                    if (channel != null && channel.getImportance() == 0) continue;
                    org.json.JSONArray buttons = new org.json.JSONArray(), answers = new org.json.JSONArray();
                    if (n.actions != null) for (Notification.Action action : n.actions) {
                        buttons.put(String.valueOf(action.title));
                        answers.put(answer(action) != null);
                    }
                    all.put(new org.json.JSONObject().put("plays", Sessions.card(n)).put("number", shown.number).put("time", n.when > 0 ? n.when : shown.time)
                            .put("flags", n.flags).put("group", n.getGroup()).put("title", text(n, Notification.EXTRA_TITLE))
                            .put("text", words(n)).put("big", text(n, Notification.EXTRA_BIG_TEXT))
                            .put("progress", n.extras.getInt(Notification.EXTRA_PROGRESS)).put("most", n.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
                            .put("moves", n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
                            .put("silent", channel != null && channel.getImportance() < 3 || silent()).put("buttons", buttons).put("answers", answers).put("picture", picture(n)));
                }
            }
            if (all.length() == 0) {
                file.delete();
                return;
            }
            java.nio.file.Files.write(part.toPath(), all.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (!part.renameTo(file)) throw new java.io.IOException("rename");
        } catch (Exception e) {  // (the classes to compile with do not say what JSONObject throws)
            System.err.println("engine: the home screen does not hear of notifications: " + e);
        }
    }

    /** The face or the cover next to it, small, or null. */
    private static String picture(Notification notice) {
        byte[] png = face(notice);
        return png == null ? null : android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP);
    }

    /** The same for a message of Windows, which wants it as a file (runtime/message.cc). */
    private static void saveFace(int number, Notification notice) {
        java.io.File file = Shell.own(FACE + number + ".png");
        byte[] png = face(notice);
        try {
            if (png == null) file.delete();
            else java.nio.file.Files.write(file.toPath(), png);
        } catch (java.io.IOException e) {
            System.err.println("engine: the message comes without its picture: " + e);
        }
    }

    private static byte[] face(Notification notice) {
        android.graphics.drawable.Icon icon = notice.getLargeIcon();
        if (icon == null || icon.getType() != android.graphics.drawable.Icon.TYPE_BITMAP) return null;
        return small(icon.getBitmap(), 128);
    }

    /** As a file, not larger than that in points. */
    static byte[] small(android.graphics.Bitmap all, int size) {
        int most = Math.max(all.getWidth(), all.getHeight());
        android.graphics.Bitmap soft = all.getConfig() == android.graphics.Bitmap.Config.HARDWARE
                ? all.copy(android.graphics.Bitmap.Config.ARGB_8888, false) : all;
        if (most > size) {
            soft = android.graphics.Bitmap.createScaledBitmap(soft, Math.max(1, soft.getWidth() * size / most),
                    Math.max(1, soft.getHeight() * size / most), true);
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        soft.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        return out.toByteArray();
    }

    /** For the home screen: the notifications of all apps that are open. */
    private static List<StatusBarNotification> ofAll() {
        List<StatusBarNotification> all = new ArrayList<>();
        String[] apps = BOXES.list();
        if (apps == null) return all;
        for (String app : apps) {
            java.io.File file = new java.io.File(new java.io.File(BOXES, app), FILE);
            if (!file.exists() || !Shell.running(app)) continue;  // (an app that ended takes them away)
            try {
                org.json.JSONArray list = new org.json.JSONArray(new String(java.nio.file.Files.readAllBytes(file.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8));
                for (int i = 0; i < list.length(); i++) all.add(read(app, list.getJSONObject(i)));
            } catch (java.nio.file.NoSuchFileException e) {
                continue;  // the last one went away right now
            } catch (java.io.IOException | org.json.JSONException e) {
                System.err.println("engine: the notifications of " + app + " cannot be read: " + e);
            }
        }
        return all;
    }

    private static StatusBarNotification read(String app, org.json.JSONObject from) throws org.json.JSONException {
        Notification n = new Notification();
        n.when = from.getLong("time");
        n.flags = from.getInt("flags");
        n.extras.putCharSequence(Notification.EXTRA_TITLE, from.getString("title"));
        n.extras.putCharSequence(Notification.EXTRA_TEXT, from.getString("text"));
        n.extras.putCharSequence(Notification.EXTRA_BIG_TEXT, from.getString("big"));
        n.extras.putInt(Notification.EXTRA_PROGRESS, from.getInt("progress"));
        n.extras.putInt(Notification.EXTRA_PROGRESS_MAX, from.getInt("most"));
        n.extras.putBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, from.getBoolean("moves"));
        n.extras.putBoolean("engine.silent", from.getBoolean("silent"));
        org.json.JSONArray buttons = from.getJSONArray("buttons"), answers = from.getJSONArray("answers");
        n.actions = new Notification.Action[buttons.length()];
        for (int i = 0; i < n.actions.length; i++) {
            Notification.Action.Builder one = new Notification.Action.Builder((android.graphics.drawable.Icon) null, buttons.getString(i), null);
            if (answers.getBoolean(i)) one.addRemoteInput(new android.app.RemoteInput.Builder("engine").build());
            n.actions[i] = one.build();
        }
        if (from.has("plays")) n.extras.putBundle("engine.plays", Sessions.read(from.getJSONObject("plays")));
        if (from.has("picture")) {
            byte[] picture = android.util.Base64.decode(from.getString("picture"), 0);
            n.largeIcon = android.graphics.BitmapFactory.decodeByteArray(picture, 0, picture.length);
        }
        return new StatusBarNotification(app, app, from.getInt("number"), from.optString("group", null), android.os.Process.myUid(), 0, n,
                android.os.Process.myUserHandle(), null, n.when);
    }

    static void remove(String tag, int id) {
        remove(noticeKey(tag, id));
    }

    static synchronized boolean seen(String tag, int id) {
        Shown shown = sNotices.get(noticeKey(tag, id));
        if (shown == null) return false;
        NotificationChannel channel = channel(shown.notice);
        return channel == null || channel.getImportance() != 0;
    }

    /** The field for words of the person that a button wants, or null. */
    private static android.app.RemoteInput answer(Notification.Action action) {
        if (action.getRemoteInputs() != null) for (android.app.RemoteInput one : action.getRemoteInputs()) if (one.getAllowFreeFormInput()) return one;
        return null;
    }

    private static final String ANSWER = "answer.txt";

    /** On the side of the home screen: what the person wrote waits for the app, which takes it when it hears of the button. */
    static void write(String app, String words) throws java.io.IOException {
        java.io.File file = new java.io.File(new java.io.File(BOXES, app), ANSWER);
        java.nio.file.Files.write(file.toPath(), words.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String written() {
        java.io.File file = Shell.own(ANSWER);
        if (!file.exists()) return null;
        try {
            return new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            System.err.println("engine: the answer cannot be read: " + e);
            return null;
        } finally {
            file.delete();
        }
    }

    /** The person chose a notification, one of its buttons, or to clear it or all of them. */
    static void chosen(int number, int what) {
        if (what == Widgets.OPEN) {
            Door.begin();
            return;
        }
        if (what == Listeners.CHANGED) {
            Listeners.changed();
            return;
        }
        Main.step("the person chose " + what + " of notification " + number);
        boolean clears = what == ALL_GONE || what == GONE;
        List<Shown> chosen = new ArrayList<>();
        synchronized (Notices.class) {
            for (Shown shown : sNotices.values()) if (what == ALL_GONE || shown.number == number) chosen.add(shown);
        }
        if (what <= Sessions.BUTTON) {
            for (Shown shown : chosen) Sessions.pressed(shown.notice, Sessions.BUTTON - what);
            return;
        }
        String words = what >= 0 ? written() : null;
        for (Shown shown : chosen) {
            Notification notice = shown.notice;
            Notification.Action action = what >= 0 && notice.actions != null && what < notice.actions.length ? notice.actions[what] : null;
            android.app.RemoteInput field = action == null ? null : answer(action);
            boolean stays = (notice.flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_NO_CLEAR
                    | Notification.FLAG_FOREGROUND_SERVICE)) != 0;
            PendingIntent intent = what == OPENED ? notice.contentIntent : clears ? notice.deleteIntent
                    : field != null && words == null ? notice.contentIntent  // (the list next to the clock has no place to write; a message of Windows has one)
                    : action != null ? action.actionIntent : null;
            if (clears && stays) continue;
            if (clears || what == OPENED && (notice.flags & Notification.FLAG_AUTO_CANCEL) != 0) {
                synchronized (Notices.class) {
                    String key = noticeKey(shown.tag, shown.id);
                    // A click may open a running service, but must not discard its notification.
                    if (sNotices.get(key) == shown && shown.notice == notice && !shown.foreground)
                        gone(key, what == ALL_GONE ? NotificationListenerService.REASON_CANCEL_ALL
                                : what == GONE ? NotificationListenerService.REASON_CANCEL : NotificationListenerService.REASON_CLICK);
                }
            }
            if (intent != null) Activities.given();
            try {
                if (intent != null && field != null && words != null) {
                    android.os.Bundle results = new android.os.Bundle();
                    results.putCharSequence(field.getResultKey(), words);
                    android.content.Intent more = new android.content.Intent();
                    android.app.RemoteInput.addResultsToIntent(action.getRemoteInputs(), more, results);
                    android.app.RemoteInput.setResultsSource(more, android.app.RemoteInput.SOURCE_FREE_FORM_INPUT);
                    intent.send(android.app.ActivityThread.currentApplication(), 0, more);
                } else if (intent != null) {
                    intent.send();
                }
            } catch (Exception e) {
                System.err.println("engine: an old notification");
            }
        }
    }

    void enqueueNotificationWithTag(String name, String caller, String tag, int id, Notification notice, int user) {
        if (areNotificationsEnabled(name)) {
            post(tag, id, notice);
        } else if (Installed.get(name) != null && Installed.get(name).app.targetSdkVersion < 33 && Permissions.open("notifications")) {
            // The app does not know that it has to ask, so the phone does.
            String[] names = {"android.permission.POST_NOTIFICATIONS"};
            Main.post(() -> {
                if (Permissions.open("notifications")) Permissions.ask(Activities.front(), names, results -> {
                    if (results[0] == 0) post(tag, id, notice);
                });
            });
        }
    }

    void cancelNotificationWithTag(String name, String caller, String tag, int id, int user) {
        synchronized (Notices.class) {
            String key = noticeKey(tag, id);
            Shown shown = sNotices.get(key);
            if (shown != null && !shown.foreground) remove(key);
        }
    }

    void cancelAllNotifications(String name, int user) {
        synchronized (Notices.class) {
            for (String key : new ArrayList<>(sNotices.keySet())) {
                if (!sNotices.get(key).foreground && !Downloads.CHANNEL.equals(sNotices.get(key).tag)) remove(key);
            }
        }
    }

    ParceledListSlice getAppActiveNotifications(String name, int user) {
        if (name.equals("engine.home") && Packages.sThis.mPackage.packageName.equals(name)) return new ParceledListSlice(ofAll());
        List<StatusBarNotification> all = new ArrayList<>();
        synchronized (Notices.class) {
            for (Shown shown : sNotices.values()) if (!Downloads.CHANNEL.equals(shown.tag)) all.add(of(shown));
        }
        return new ParceledListSlice(all);
    }

    // What the apps ask that may read them (Listeners.java).
    ParceledListSlice getActiveNotificationsFromListener(android.service.notification.INotificationListener token, String[] keys, int trim) {
        return new ParceledListSlice(Listeners.active(token.asBinder(), keys));
    }

    void cancelNotificationsFromListener(android.service.notification.INotificationListener token, String[] keys) {
        Listeners.clear(token.asBinder(), keys);
    }

    int getInterruptionFilterFromListener(android.service.notification.INotificationListener token) {
        return quiet() ? 2 : 1;  // (NotificationManager.INTERRUPTION_FILTER_PRIORITY, _ALL)
    }

    void requestBindListener(android.content.ComponentName name) {
        Listeners.rebind(name);
    }

    void requestUnbindListener(android.service.notification.INotificationListener token) {
        Listeners.unbind(token.asBinder());
    }

    boolean isNotificationListenerAccessGranted(android.content.ComponentName name) {
        return Listeners.may(name);
    }

    boolean isNotificationListenerAccessGrantedForUser(android.content.ComponentName name, int user) {
        return Listeners.may(name);
    }

    /** Whether "do not disturb" is on: 0, or 1 for only what is important. */
    int getZenMode() {
        return quiet() ? 1 : 0;
    }

    /** What may be heard while "do not disturb" is on: what a new phone has. */
    private static android.app.NotificationManager.Policy policy() {
        return new android.app.NotificationManager.Policy(android.app.NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS
                | android.app.NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA
                | android.app.NotificationManager.Policy.PRIORITY_CATEGORY_MESSAGES
                | android.app.NotificationManager.Policy.PRIORITY_CATEGORY_CALLS
                | android.app.NotificationManager.Policy.PRIORITY_CATEGORY_REPEAT_CALLERS,
                android.app.NotificationManager.Policy.PRIORITY_SENDERS_STARRED,
                android.app.NotificationManager.Policy.PRIORITY_SENDERS_STARRED);
    }

    android.app.NotificationManager.Policy getNotificationPolicy(String name) {
        return policy();
    }

    android.app.NotificationManager.Policy getConsolidatedNotificationPolicy() {
        return policy();
    }

    boolean areNotificationsEnabled(String name) {
        return Permissions.check("android.permission.POST_NOTIFICATIONS") == 0;
    }

    boolean areNotificationsEnabledForPackage(String name, int uid) {
        return areNotificationsEnabled(name);
    }

    int getPackageImportance(String name) {
        return areNotificationsEnabled(name) ? 3 : 0;
    }

    void createNotificationChannels(String name, ParceledListSlice list) {
        for (Object channel : list.getList()) {
            sChannels.putIfAbsent(((NotificationChannel) channel).getId(), (NotificationChannel) channel);
        }
    }

    void createNotificationChannelGroups(String name, ParceledListSlice list) {
        for (Object group : list.getList()) {
            mGroups.put(((NotificationChannelGroup) group).getId(), (NotificationChannelGroup) group);
        }
    }

    NotificationChannel getNotificationChannel(String caller, int user, String name, String id) {
        return id == null ? null : sChannels.get(id);
    }

    ParceledListSlice getNotificationChannels(String caller, String name, int user) {
        return new ParceledListSlice(new ArrayList<>(sChannels.values()));
    }

    NotificationChannelGroup getNotificationChannelGroup(String name, String id) {
        return id == null ? null : mGroups.get(id);
    }

    ParceledListSlice getNotificationChannelGroups(String name) {
        return new ParceledListSlice(new ArrayList<>(mGroups.values()));
    }

    ParceledListSlice getNotificationChannelGroupsWithoutChannels(String name) {
        return getNotificationChannelGroups(name);  // (NotificationManager puts the channels into them)
    }

    /** What comes over the whole screen: post() opens it for alarm clocks and calls, and those are who may ask for the right. */
    boolean canUseFullScreenIntent(android.content.AttributionSource who) {
        return Permissions.check("android.permission.USE_FULL_SCREEN_INTENT") == 0;
    }

    void deleteNotificationChannel(String name, String id) {
        if (id == null) return;
        synchronized (Notices.class) {
            NotificationChannel removed = sChannels.get(id);
            if (removed == null) return;
            // Notify listeners while the deleted channel's metadata is still available.
            for (String key : new ArrayList<>(sNotices.keySet())) {
                Shown shown = sNotices.get(key);
                if (shown != null && !shown.foreground && channel(shown.notice) == removed)
                    gone(key, NotificationListenerService.REASON_CHANNEL_REMOVED);
            }
            sChannels.remove(id, removed);
        }
    }

    void deleteNotificationChannelGroup(String name, String id) {
        if (id == null) return;
        synchronized (Notices.class) {
            if (mGroups.remove(id) == null) return;
            for (NotificationChannel member : new ArrayList<>(sChannels.values())) {
                if (id.equals(member.getGroup())) deleteNotificationChannel(name, member.getId());
            }
        }
    }

    // ---------------------------------------------------------------- toasts
    private Runnable mHide;
    private IBinder mShows;  // the toast that is there, or was the last one

    /** Toast.cancel() */
    void cancelToast(String name, IBinder token) {
        Main.post(() -> {
            if (mHide != null && token != null && token.equals(mShows)) mHide.run();
        });
    }


    /** Shows one toast in the place of the toast before it. */
    private void show(IBinder token, Runnable show, Runnable hide, int duration) {
        Main.post(() -> {
            mShows = token;
            if (mHide != null) mHide.run();
            boolean[] gone = new boolean[1];
            Runnable once = () -> {
                if (!gone[0]) hide.run();
                gone[0] = true;
            };
            mHide = once;
            show.run();
            Main.handler().postDelayed(once, duration == 0 ? 2000 : 3500);
        });
    }

    boolean enqueueTextToast(String name, IBinder token, CharSequence text, int duration, boolean context,
            int display, ITransientNotificationCallback callback) {
        Application app = ActivityThread.currentApplication();
        if (app == null) return false;
        WindowManager windows = (WindowManager) app.getSystemService("window");
        View[] view = new View[1];
        show(token, () -> {
            view[0] = ToastPresenter.getTextToastView(app, text);
            WindowManager.LayoutParams place = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_TOAST,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT);
            place.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            place.y = 48 * Screen.sDensity / 160;
            windows.addView(view[0], place);
        }, () -> {
            windows.removeViewImmediate(view[0]);
            try {
                if (callback != null) callback.onToastHidden();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, duration);
        return true;
    }

    boolean enqueueToast(String name, IBinder token, ITransientNotification toast, int duration, boolean context,
            int display) {
        show(token, () -> {
            try {
                toast.show(new Binder());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, () -> {
            try {
                toast.hide();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, duration);
        return true;
    }
}
