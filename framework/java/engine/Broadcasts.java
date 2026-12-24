// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.IAlarmListener;
import android.app.IApplicationThread;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.IIntentReceiver;
import android.content.IIntentSender;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ResolveInfo;
import android.content.res.CompatibilityInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.WorkSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** The parts of IActivityManager about broadcasts, and about intents that are kept for later. */
@Kin.Shared
final class Broadcasts {
    private static final class Listener {
        IIntentReceiver receiver;
        IntentFilter filter;
        String owner;
        Kin.House house;  // the process that listens
    }

    private static final String[] POWER = {Intent.ACTION_BATTERY_CHANGED, Intent.ACTION_BATTERY_LOW, Intent.ACTION_BATTERY_OKAY,
            Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, "android.os.action.POWER_SAVE_MODE_CHANGED"};
    static Broadcasts sThis;
    private final Packages mPackages;
    private final List<Listener> mListeners = new ArrayList<>();

    Broadcasts(Packages packages) {
        mPackages = packages;
        sThis = this;
    }

    Intent registerReceiverWithFeature(IApplicationThread caller, String name, String feature, String id,
            IIntentReceiver receiver, IntentFilter filter, String permission, int user, int flags) {
        Kin.notIsolated("registerReceiver");
        if (receiver != null) {
            Listener listener = new Listener();
            listener.receiver = receiver;
            listener.filter = filter;
            listener.owner = name;
            listener.house = Kin.of(caller);
            synchronized (mListeners) {
                mListeners.add(listener);
            }
        }
        if (filter == null) return null;
        if (receiver != null) for (String one : POWER) if (filter.hasAction(one)) Battery.watch();
        return filter.hasAction(Intent.ACTION_BATTERY_CHANGED) ? Battery.intent() : null;
    }

    void unregisterReceiver(IIntentReceiver receiver) {
        synchronized (mListeners) {
            mListeners.removeIf(l -> l.receiver.asBinder() == receiver.asBinder());
        }
    }

    /** A process of the app ended. */
    void gone(Kin.House house) {
        synchronized (mListeners) {
            mListeners.removeIf(l -> l.house == house);
        }
    }

    int broadcastIntentWithFeature(IApplicationThread caller, String feature, Intent intent, String type,
            IIntentReceiver last, int code, String data, Bundle extras, String[] permissions, String[] without,
            String[] withoutPackages, int op, Bundle options, boolean serialized, boolean sticky, int user)
            throws RemoteException {
        send(intent, type, last, Kin.of(caller), code, data, extras);
        return ActivityManager.BROADCAST_SUCCESS;
    }

    /** Tells the app about something, as the system does. */
    void tell(Intent intent) {
        try {
            send(intent, null, null, null, 0, null, null);
        } catch (RemoteException e) {
            throw new IllegalStateException(e);
        }
    }

    /** `from`: the process of `last`, which hears it after all others. */
    private void send(Intent intent, String type, IIntentReceiver last, Kin.House from, int code, String data, Bundle extras)
            throws RemoteException {
        String only = intent.getPackage();
        IApplicationThread app = Activities.app();
        int uid = mPackages.mApp.uid;
        String name = mPackages.mApp.packageName;
        if (intent.getComponent() == null && (only == null || only.equals(name) || Guests.has(only))) {
            List<Listener> listeners;
            synchronized (mListeners) {
                listeners = new ArrayList<>(mListeners);
            }
            for (Listener l : listeners) {
                if (only != null && l.owner != null && !only.equals(l.owner)) continue;
                if (l.filter.match(intent.getAction(), type, intent.getScheme(), intent.getData(),
                        intent.getCategories(), "engine") < 0) continue;
                l.house.tell(to -> to.scheduleRegisteredReceiver(l.receiver, new Intent(intent), code, data, extras,
                        false, false, true, 0, Activities.TOP, uid, name));
            }
        }
        if (intent.getComponent() != null || only != null) {
            for (ResolveInfo found : mPackages.find(Packages.RECEIVER, intent, type, 0)) {
                Guests.prepare(found.activityInfo.packageName);
                Intent one = new Intent(intent)
                        .setComponent(new ComponentName(found.activityInfo.packageName, found.activityInfo.name));
                app.scheduleReceiver(one, found.activityInfo, CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO, code,
                        data, extras, false, true, 0, Activities.TOP, uid, name);
            }
        }
        if (last != null) {
            from.tell(to -> to.scheduleRegisteredReceiver(last, new Intent(intent), code, data, extras, false, false,
                    true, 0, Activities.TOP, uid, name));
        }
    }

    // ---------------------------------------------------------------- intents for later
    /** What a PendingIntent stands for. */
    private static final class Sender {
        int kind, request, flags;
        String who, owner;
        IBinder from;
        Intent[] intents;
        String[] types;
        Bundle options;
        boolean cancelled;
        IIntentSender side;

        boolean same(Sender o) {
            return kind == o.kind && request == o.request && from == o.from && Objects.equals(who, o.who)
                    && (intents == null) == (o.intents == null)
                    && (intents == null || intents[intents.length - 1].filterEquals(o.intents[o.intents.length - 1]));
        }

        void send(int code, Intent more, String type, IBinder token, IIntentReceiver finished, String permission,
                Bundle options) throws Exception {
            sThis.fire(this, code, more, type, finished, Kin.FIRST, options);
        }
    }

    private final Map<IBinder, Sender> mSenders = new HashMap<>();

    synchronized IIntentSender getIntentSenderWithFeature(int kind, String name, String feature, IBinder token,
            String who, int request, Intent[] intents, String[] types, int flags, Bundle options, int user) {
        Sender wanted = new Sender();
        wanted.kind = kind;
        wanted.owner = Guests.has(name) ? name : mPackages.mApp.packageName;
        wanted.request = request;
        wanted.flags = flags;
        wanted.who = who;
        wanted.from = token;
        wanted.options = options;
        wanted.types = types;
        if (intents != null) {
            wanted.intents = new Intent[intents.length];
            for (int i = 0; i < intents.length; i++) wanted.intents[i] = new Intent(intents[i]);
        }
        for (Sender s : new ArrayList<>(mSenders.values())) {
            if (!s.same(wanted)) continue;
            if ((flags & PendingIntent.FLAG_CANCEL_CURRENT) != 0) {
                cancelIntentSender(s.side);
                break;
            }
            if ((flags & PendingIntent.FLAG_UPDATE_CURRENT) != 0) s.intents = wanted.intents;
            return s.side;
        }
        if ((flags & PendingIntent.FLAG_NO_CREATE) != 0) return null;
        wanted.side = Services.make(IIntentSender.class, wanted);
        mSenders.put(wanted.side.asBinder(), wanted);
        return wanted.side;
    }

    synchronized void cancelIntentSender(IIntentSender side) {
        Sender sender = mSenders.remove(side.asBinder());
        if (sender != null) sender.cancelled = true;
    }

    synchronized ActivityManager.PendingIntentInfo getInfoForIntentSender(IIntentSender side) {
        Sender sender = mSenders.get(side.asBinder());
        if (sender == null) return new ActivityManager.PendingIntentInfo(null, -1, false, 0);
        return new ActivityManager.PendingIntentInfo(sender.owner, mPackages.mApp.uid,
                (sender.flags & PendingIntent.FLAG_IMMUTABLE) != 0, sender.kind);
    }

    private synchronized Sender sender(IIntentSender side) {
        return side == null ? null : mSenders.get(side.asBinder());
    }

    /** (Android's words: it is false only if an intent names both an app and a class of it.) */
    boolean isIntentSenderTargetedToPackage(IIntentSender side) {
        Sender sender = sender(side);
        if (sender == null || sender.intents == null) return false;
        for (Intent intent : sender.intents) if (intent.getPackage() != null && intent.getComponent() != null) return false;
        return true;
    }

    boolean isIntentSenderAnActivity(IIntentSender side) {
        Sender sender = sender(side);
        return sender != null && sender.kind == ActivityManager.INTENT_SENDER_ACTIVITY;
    }

    /** What a PendingIntent of kind activity opens. */
    synchronized Intent intent(IIntentSender side) {
        Sender sender = mSenders.get(side.asBinder());
        return sender == null || sender.kind != ActivityManager.INTENT_SENDER_ACTIVITY || sender.intents == null
                ? null : new Intent(sender.intents[sender.intents.length - 1]);
    }

    boolean registerIntentSenderCancelListenerEx(IIntentSender side, com.android.internal.os.IResultReceiver r) {
        return true;
    }

    int sendIntentSender(IApplicationThread caller, IIntentSender side, IBinder token, int code, Intent more,
            String type, IIntentReceiver finished, String permission, Bundle options) throws Exception {
        Sender sender;
        synchronized (this) {
            sender = mSenders.get(side.asBinder());
        }
        return sender == null ? ActivityManager.START_CANCELED
                : fire(sender, code, more, type, finished, Kin.of(caller), options);
    }

    int fire(Sender sender, int code, Intent more, String type, IIntentReceiver finished, Kin.House from, Bundle options)
            throws Exception {
        if (sender.cancelled) return ActivityManager.START_CANCELED;
        if ((sender.flags & PendingIntent.FLAG_ONE_SHOT) != 0) cancelIntentSender(sender.side);
        Intent intent = sender.intents == null ? new Intent()
                : new Intent(sender.intents[sender.intents.length - 1]);
        if (more != null && (sender.flags & PendingIntent.FLAG_IMMUTABLE) == 0) intent.fillIn(more, 0);
        String of = type != null ? type : sender.types == null ? null : sender.types[sender.types.length - 1];
        if (sender.kind == ActivityManager.INTENT_SENDER_BROADCAST) {
            send(intent, of, finished, from, code, null, null);
            return 0;
        } else if (sender.kind == ActivityManager.INTENT_SENDER_ACTIVITY) {
            return Activities.sThis.start(null, intent, of, null, null, -1);
        } else if (sender.kind == ActivityManager.INTENT_SENDER_ACTIVITY_RESULT) {
            Activities.sThis.giveResult(sender.from, sender.who, sender.request, code, intent);
        } else {
            Workers.sThis.startService(null, intent, of, false, null, null, 0);
        }
        if (finished != null) finished.performReceive(intent, 0, null, null, false, false, 0);
        return 0;
    }

    /** IAlarmManager, while the app runs. */
    @Kin.Shared
    static final class Alarms {
        private final Map<IBinder, Runnable> mAlarms = new HashMap<>();

        synchronized void set(String name, int kind, long when, long window, long every, int flags,
                PendingIntent intent, IAlarmListener listener, String tag, WorkSource source,
                AlarmManager.AlarmClockInfo clock) {
            IBinder key = intent != null ? intent.getTarget().asBinder() : listener.asBinder();
            Runnable before = mAlarms.remove(key);
            if (before != null) Main.handler().removeCallbacks(before);
            boolean wall = kind == AlarmManager.RTC || kind == AlarmManager.RTC_WAKEUP;
            long wait = Math.max(0, when - (wall ? System.currentTimeMillis() : SystemClock.elapsedRealtime()));
            Runnable alarm = new Runnable() {
                @Override public void run() {
                    try {
                        if (every > 0) {
                            Main.handler().postDelayed(this, every);
                        } else {
                            synchronized (Alarms.this) {
                                mAlarms.remove(key, this);
                            }
                        }
                        if (intent != null) intent.send();
                        else listener.doAlarm(Services.make(android.app.IAlarmCompleteListener.class, new Object()));
                    } catch (Exception e) {
                        System.err.println("engine: alarm: " + e);
                    }
                }
            };
            mAlarms.put(key, alarm);
            Main.handler().postDelayed(alarm, wait);
        }

        synchronized void remove(PendingIntent intent, IAlarmListener listener) {
            Runnable alarm = mAlarms.remove(intent != null ? intent.getTarget().asBinder() : listener.asBinder());
            if (alarm != null) Main.handler().removeCallbacks(alarm);
        }

        boolean canScheduleExactAlarms(String name) {
            return true;
        }
    }
}
