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

        Shown(String tag, int id, int number) {
            this.tag = tag;
            this.id = id;
            this.number = number;
        }
    }

    private static final Map<String, Shown> sNotices = new LinkedHashMap<>();
    private static final Map<String, NotificationChannel> sChannels = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, NotificationChannelGroup> mGroups = new java.util.concurrent.ConcurrentHashMap<>();
    private static int sLast;

    /** Next to the clock of Windows, which also shows it for some seconds if it is a new one. */
    static synchronized void post(String tag, int id, Notification notice) {
        String key = tag + '|' + id;
        Shown shown = sNotices.get(key);
        boolean known = shown != null;
        if (!known) sNotices.put(key, shown = new Shown(tag, id, ++sLast));
        shown.notice = notice;
        String title = text(notice, Notification.EXTRA_TITLE), text = text(notice, Notification.EXTRA_TEXT);
        Object[] messages = (Object[]) notice.extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null && messages.length > 0) {
            CharSequence last = ((android.os.Bundle) messages[messages.length - 1]).getCharSequence("text");
            if (last != null) text = last.toString();
        }
        if (text.isEmpty()) text = text(notice, Notification.EXTRA_BIG_TEXT);
        Main.step("notification " + title);
        NotificationChannel channel = sChannels.get(String.valueOf(notice.getChannelId()));
        boolean quiet = channel != null && channel.getImportance() < 3  // less than "default": without a sound
                || known && (notice.flags & (Notification.FLAG_ONLY_ALERT_ONCE | Notification.FLAG_ONGOING_EVENT
                        | Notification.FLAG_FOREGROUND_SERVICE)) != 0
                || (notice.flags & Notification.FLAG_GROUP_SUMMARY) != 0 && notice.getGroup() != null;
        if (channel != null && channel.getImportance() == 0) return;
        StringBuilder words = new StringBuilder(title.replace('\0', ' ')).append('\0').append(text.replace('\0', ' '));
        if (notice.actions != null) {
            for (Notification.Action action : notice.actions) {
                words.append('\0').append(String.valueOf(action.title).replace('\0', ' '));
            }
        }
        Desktop.post(shown.number, quiet ? 1 : 0, words.toString());
    }

    private static String text(Notification notice, String what) {
        CharSequence text = notice.extras.getCharSequence(what);
        return text == null ? "" : text.toString();
    }

    private static synchronized void remove(String key) {
        Shown shown = sNotices.remove(key);
        if (shown != null) Desktop.post(shown.number, 2, "");
    }

    static void remove(String tag, int id) {
        remove(tag + '|' + id);
    }

    static synchronized boolean seen(String tag, int id) {
        Shown shown = sNotices.get(tag + '|' + id);
        if (shown == null) return false;
        NotificationChannel channel = sChannels.get(String.valueOf(shown.notice.getChannelId()));
        return channel == null || channel.getImportance() != 0;
    }

    /** The person chose a notification (-1), one of its buttons, or to clear them all (-2). */
    static void chosen(int number, int what) {
        List<Shown> chosen = new ArrayList<>();
        synchronized (Notices.class) {
            for (Shown shown : sNotices.values()) if (what == -2 || shown.number == number) chosen.add(shown);
        }
        for (Shown shown : chosen) {
            Notification notice = shown.notice;
            boolean stays = (notice.flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_NO_CLEAR
                    | Notification.FLAG_FOREGROUND_SERVICE)) != 0;
            PendingIntent intent = what == -1 ? notice.contentIntent : what == -2 ? notice.deleteIntent
                    : what < notice.actions.length ? notice.actions[what].actionIntent : null;
            if (what == -2 && stays) continue;
            if (what == -2 || what == -1 && (notice.flags & Notification.FLAG_AUTO_CANCEL) != 0) {
                remove(shown.tag + '|' + shown.id);
            }
            try {
                if (intent != null) intent.send();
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
        remove(tag + '|' + id);
    }

    void cancelAllNotifications(String name, int user) {
        synchronized (Notices.class) {
            for (String key : new ArrayList<>(sNotices.keySet())) {
                if ((sNotices.get(key).notice.flags & Notification.FLAG_FOREGROUND_SERVICE) == 0) remove(key);
            }
        }
    }

    ParceledListSlice getAppActiveNotifications(String name, int user) {
        List<StatusBarNotification> all = new ArrayList<>();
        synchronized (Notices.class) {
            for (Shown shown : sNotices.values()) {
                all.add(new StatusBarNotification(name, name, shown.id, shown.tag, android.os.Process.myUid(),
                        android.os.Process.myPid(), shown.notice, android.os.Process.myUserHandle(), null, shown.time));
            }
        }
        return new ParceledListSlice(all);
    }

    /** What may be heard while "do not disturb" is on.  It never is here, and these are what a new phone has. */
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

    void deleteNotificationChannel(String name, String id) {
        if (id != null) sChannels.remove(id);
    }

    void deleteNotificationChannelGroup(String name, String id) {
        if (id != null) mGroups.remove(id);
    }

    // ---------------------------------------------------------------- toasts
    private Runnable mHide;

    /** Shows one toast in the place of the toast before it. */
    private void show(Runnable show, Runnable hide, int duration) {
        Main.post(() -> {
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
        show(() -> {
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
        show(() -> {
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
