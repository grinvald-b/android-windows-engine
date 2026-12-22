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
import android.content.pm.ParceledListSlice;
import android.graphics.PixelFormat;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ToastPresenter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** INotificationManager: notifications, and the short messages called toasts. */
final class Notices {
    // TODO: show them in Windows.
    private static final Map<String, Notification> sNotices = new LinkedHashMap<>();
    private final Map<String, NotificationChannel> mChannels = new LinkedHashMap<>();
    private final Map<String, NotificationChannelGroup> mGroups = new LinkedHashMap<>();

    static synchronized void post(String tag, int id, Notification notice) {
        sNotices.put(tag + '|' + id, notice);
        Main.step("notification " + notice.extras.getCharSequence(Notification.EXTRA_TITLE));
    }

    void enqueueNotificationWithTag(String name, String caller, String tag, int id, Notification notice, int user) {
        if (areNotificationsEnabled(name)) post(tag, id, notice);
    }

    void cancelNotificationWithTag(String name, String caller, String tag, int id, int user) {
        synchronized (Notices.class) {
            sNotices.remove(tag + '|' + id);
        }
    }

    void cancelAllNotifications(String name, int user) {
        synchronized (Notices.class) {
            sNotices.clear();
        }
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

    synchronized void createNotificationChannels(String name, ParceledListSlice list) {
        for (Object channel : list.getList()) {
            mChannels.putIfAbsent(((NotificationChannel) channel).getId(), (NotificationChannel) channel);
        }
    }

    synchronized void createNotificationChannelGroups(String name, ParceledListSlice list) {
        for (Object group : list.getList()) {
            mGroups.put(((NotificationChannelGroup) group).getId(), (NotificationChannelGroup) group);
        }
    }

    synchronized NotificationChannel getNotificationChannel(String caller, int user, String name, String id) {
        return mChannels.get(id);
    }

    synchronized ParceledListSlice getNotificationChannels(String caller, String name, int user) {
        return new ParceledListSlice(new ArrayList<>(mChannels.values()));
    }

    synchronized NotificationChannelGroup getNotificationChannelGroup(String name, String id) {
        return mGroups.get(id);
    }

    synchronized ParceledListSlice getNotificationChannelGroups(String name) {
        return new ParceledListSlice(new ArrayList<>(mGroups.values()));
    }

    synchronized void deleteNotificationChannel(String name, String id) {
        mChannels.remove(id);
    }

    synchronized void deleteNotificationChannelGroup(String name, String id) {
        mGroups.remove(id);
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
            } catch (RemoteException e) {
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
            } catch (RemoteException e) {
                throw new IllegalStateException(e);
            }
        }, () -> {
            try {
                toast.hide();
            } catch (RemoteException e) {
                throw new IllegalStateException(e);
            }
        }, duration);
        return true;
    }
}
