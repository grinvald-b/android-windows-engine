// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityManager;
import android.app.IApplicationThread;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.IIntentReceiver;
import android.content.IIntentSender;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.CompatibilityInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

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
        String owner, permission;
        boolean exported;  // to other apps
        Kin.House house;  // the process that listens
    }

    private static final String[] POWER = {Intent.ACTION_BATTERY_CHANGED, Intent.ACTION_BATTERY_LOW, Intent.ACTION_BATTERY_OKAY,
            Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, "android.os.action.POWER_SAVE_MODE_CHANGED"};
    static Broadcasts sThis;
    private final Packages mPackages;
    private final List<Listener> mListeners = new ArrayList<>();
    private final Turns mTurns = new Turns();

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
            listener.permission = permission;
            listener.exported = (flags & Context.RECEIVER_NOT_EXPORTED) == 0;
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
        mTurns.gone(house);
    }

    int broadcastIntentWithFeature(IApplicationThread caller, String feature, Intent intent, String type,
            IIntentReceiver last, int code, String data, Bundle extras, String[] permissions, String[] without,
            String[] withoutPackages, int op, Bundle options, boolean serialized, boolean sticky, int user)
            throws RemoteException {
        say(intent, type, last, Kin.of(caller), code, data, extras, permissions, serialized);
        return ActivityManager.BROADCAST_SUCCESS;
    }

    void finishReceiver(IBinder who, int code, String data, Bundle extras, boolean kept, int flags) {
        mTurns.answered(who, code, data, extras, kept);
    }

    /** Whether somebody has still to hear something. */
    boolean busy() {
        return mTurns.busy();
    }

    /** For this app, or for another one that it names.  permissions: what those that hear it must have. */
    private void say(Intent intent, String type, IIntentReceiver last, Kin.House from, int code, String data, Bundle extras,
            String[] permissions, boolean turns) throws RemoteException {
        String whom = intent.getComponent() != null ? intent.getComponent().getPackageName() : intent.getPackage();
        if (Door.reaches(whom)) {
            for (String one : permissions == null ? new String[0] : permissions) {
                if (Permissions.check(whom, one) != PackageManager.PERMISSION_GRANTED) return;
            }
            if (Messages.is(intent)) Messages.take(whom, intent, type);
            else Door.tell(whom, intent, type);
            if (last != null) finish(from, last, intent, code, data, extras, mPackages.mApp.uid, mPackages.mApp.packageName);
            return;
        }
        send(intent, type, last, from, code, data, extras, null, turns);
    }

    /** Tells the app about something, as the system does. */
    void tell(Intent intent) {
        try {
            send(intent, null, null, null, 0, null, null, null, false);
        } catch (RemoteException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What another app says to this one. */
    void hear(String app, Intent intent, String type) throws RemoteException {
        send(intent, type, null, null, 0, null, null, app, false);
        // Those of the main process hear it on its main thread, so now it is at its end when this has its turn.
        java.util.concurrent.CountDownLatch heard = new java.util.concurrent.CountDownLatch(1);
        Main.post(heard::countDown);
        try {
            if (!heard.await(60, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("the app does not listen");
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static final int TO_CLOSED = 0x01000000;  // Intent.FLAG_RECEIVER_INCLUDE_BACKGROUND

    private static boolean may(String by, boolean exported, String permission) {
        return by == null || exported && (permission == null || Permissions.check(by, permission) == PackageManager.PERMISSION_GRANTED);
    }

    static void finish(Kin.House from, IIntentReceiver last, Intent intent, int code, String data, Bundle extras, int uid, String name)
            throws RemoteException {
        from.tell(to -> to.scheduleRegisteredReceiver(last, new Intent(intent), code, data, extras, false, false,
                true, 0, Activities.TOP, uid, name));
    }

    /** One that the running code of the app has registered, for a broadcast in turns. */
    private static final class Listens implements Turns.Ear {
        private final Listener mOne;

        Listens(Listener one) {
            mOne = one;
        }

        @Override public IBinder hear(Turns.Turn t) throws RemoteException {
            mOne.house.tell(to -> to.scheduleRegisteredReceiver(mOne.receiver, new Intent(t.intent), t.code, t.data, t.extras,
                    true, false, false, 0, Activities.TOP, t.uid, t.name));
            return mOne.receiver.asBinder();
        }

        @Override public Kin.House house() {
            return mOne.house;
        }

        @Override public int priority() {
            return mOne.filter.getPriority();
        }
    }

    /** And one of the manifest. */
    private static final class Named implements Turns.Ear {
        private final ResolveInfo mOne;

        Named(ResolveInfo one) {
            mOne = one;
        }

        @Override public IBinder hear(Turns.Turn t) throws RemoteException {
            IApplicationThread app = Activities.app();
            app.scheduleReceiver(new Intent(t.intent).setComponent(new ComponentName(mOne.activityInfo.packageName, mOne.activityInfo.name)), mOne.activityInfo,
                    CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO, t.code, t.data, t.extras, true, false, 0, Activities.TOP, t.uid, t.name);
            return app.asBinder();
        }

        @Override public Kin.House house() {
            return Kin.FIRST;
        }

        @Override public int priority() {
            return mOne.priority;
        }
    }

    /** `from`: the process of `last`, which hears it after all others.  by: another app that says it, or null.  turns: one after another. */
    private void send(Intent intent, String type, IIntentReceiver last, Kin.House from, int code, String data, Bundle extras, String by, boolean turns)
            throws RemoteException {
        List<Turns.Ear> ears = turns ? new ArrayList<>() : null;
        String only = intent.getPackage();
        IApplicationThread app = Activities.app();
        int uid = by != null ? Installed.user(by) : mPackages.mApp.uid;
        String name = by != null ? by : mPackages.mApp.packageName;
        if (intent.getComponent() == null && (only == null || only.equals(mPackages.mApp.packageName))) {
            List<Listener> listeners;
            synchronized (mListeners) {
                listeners = new ArrayList<>(mListeners);
            }
            for (Listener l : listeners) {
                if (only != null && l.owner != null && !only.equals(l.owner) || !may(by, l.exported, l.permission)) continue;
                if (l.filter.match(intent.getAction(), type, intent.getScheme(), intent.getData(),
                        intent.getCategories(), "engine") < 0) continue;
                if (turns) ears.add(new Listens(l));
                else l.house.tell(to -> to.scheduleRegisteredReceiver(l.receiver, new Intent(intent), code, data, extras,
                        false, false, true, 0, Activities.TOP, uid, name));
            }
        }
        // Who is closed hears what is for it, and of the rest what the phone itself says to all (Dates.tell).
        if (intent.getComponent() != null || only != null || (intent.getFlags() & TO_CLOSED) != 0 && (by == null || Guests.ofPhone(Installed.get(by)))) {
            for (ResolveInfo found : mPackages.find(Packages.RECEIVER, intent, type, 0)) {
                if (by != null && !found.activityInfo.packageName.equals(mPackages.mApp.packageName)
                        || !may(by, found.activityInfo.exported, found.activityInfo.permission)) continue;
                if (Door.leadsTo(found.activityInfo.packageName)) continue;  // (it hears what is for it: broadcastIntentWithFeature)
                if (turns) {
                    ears.add(new Named(found));
                    continue;
                }
                Intent one = new Intent(intent)
                        .setComponent(new ComponentName(found.activityInfo.packageName, found.activityInfo.name));
                app.scheduleReceiver(one, found.activityInfo, CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO, code,
                        data, extras, false, true, 0, Activities.TOP, uid, name);
            }
        }
        if (turns) {
            ears.sort((a, b) -> b.priority() - a.priority());  // (those of the running code before those of the manifest, if both say the same)
            Turns.Turn turn = new Turns.Turn();
            turn.intent = new Intent(intent);
            turn.ears = ears;
            turn.last = last;
            turn.from = from;
            turn.code = code;
            turn.data = data;
            turn.extras = extras;
            turn.uid = uid;
            turn.name = name;
            mTurns.add(turn);
        } else if (last != null) {
            finish(from, last, intent, code, data, extras, uid, name);
        }
        if (by == null && only == null && android.provider.CalendarContract.ACTION_EVENT_REMINDER.equals(intent.getAction())) Dates.tell(intent);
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
        wanted.owner = mPackages.mApp.packageName;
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

    ActivityManager.PendingIntentInfo getInfoForIntentSender(IIntentSender side) {
        Sender sender = sender(side);
        if (sender == null && Door.elsewhere(side)) return Door.info(side);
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
        if (sender == null && Door.elsewhere(side)) return Door.send(side, code, more, type, finished, null);
        return sender == null ? ActivityManager.START_CANCELED
                : fire(sender, code, more, type, finished, Kin.of(caller), options);
    }

    private Intent take(Sender sender, Intent more) {
        if ((sender.flags & PendingIntent.FLAG_ONE_SHOT) != 0) cancelIntentSender(sender.side);
        Intent intent = sender.intents == null ? new Intent()
                : new Intent(sender.intents[sender.intents.length - 1]);
        if (more != null && (sender.flags & PendingIntent.FLAG_IMMUTABLE) == 0) intent.fillIn(more, 0);
        return intent;
    }

    /** Whether it is one that this app made. */
    boolean own(IIntentSender side) {
        return sender(side) != null;
    }

    /** Another app sends an intent that this one made: it is done as this app, and a screen comes over that app.  answer: what hears the result. */
    int sendFor(String app, IIntentSender side, int code, Intent more, String type, IIntentReceiver finished, IBinder answer) throws Exception {
        Sender sender = sender(side);
        if (sender == null || sender.cancelled) return ActivityManager.START_CANCELED;
        if (sender.kind != ActivityManager.INTENT_SENDER_ACTIVITY) return fire(sender, code, more, type, finished, Kin.FIRST, null);
        if (!Shell.over(app)) return ActivityManager.START_CANCELED;
        Intent intent = take(sender, more);
        Main.post(() -> Activities.sThis.serve(app, intent, type, answer));
        return ActivityManager.START_SUCCESS;
    }

    /** The person touched it outside of the window of this app (Widgets.java).  A screen of it needs the window. */
    void touched(IIntentSender side, Intent more) throws Exception {
        Sender sender = sender(side);
        if (sender == null || sender.cancelled) {
            System.err.println("engine: what the person touched is not there any more");
        } else if (sender.kind == ActivityManager.INTENT_SENDER_ACTIVITY) {
            Activities.sThis.open(take(sender, more), sender.types == null ? null : sender.types[sender.types.length - 1]);
        } else {
            fire(sender, 0, more, null, null, Kin.FIRST, null);
        }
    }

    int fire(Sender sender, int code, Intent more, String type, IIntentReceiver finished, Kin.House from, Bundle options)
            throws Exception {
        if (sender.cancelled) return ActivityManager.START_CANCELED;
        Intent intent = take(sender, more);
        String of = type != null ? type : sender.types == null ? null : sender.types[sender.types.length - 1];
        if (sender.kind == ActivityManager.INTENT_SENDER_BROADCAST) {
            say(intent, of, finished, from, code, null, null, null, finished != null);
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

    /** What an intent for later is, for a file: the list of the system outlives the process of the app.  Null: it means something of this process. */
    synchronized byte[] keep(PendingIntent intent) {
        Sender sender = mSenders.get(intent.getTarget().asBinder());
        if (sender == null || sender.from != null || sender.intents == null) return null;
        Parcel out = Parcel.obtain();
        try {
            out.writeInt(sender.kind);
            out.writeInt(sender.request);
            out.writeInt(sender.flags);
            out.writeString(sender.owner);
            out.writeString(sender.who);
            out.writeTypedArray(sender.intents, 0);
            out.writeStringArray(sender.types);
            return out.hasBinders() || out.hasFileDescriptors() ? null : out.marshall();
        } finally {
            out.recycle();
        }
    }

    /** The same intent again: an app that makes it once more gets this one, and can cancel it. */
    PendingIntent restore(byte[] kept) {
        Parcel in = Parcel.obtain();
        try {
            in.unmarshall(kept, 0, kept.length);
            in.setDataPosition(0);
            int kind = in.readInt(), request = in.readInt(), flags = in.readInt();
            String owner = in.readString(), who = in.readString();
            Intent[] intents = (Intent[]) in.createTypedArray(Intent.CREATOR);
            String[] types = in.createStringArray();
            flags &= ~(PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_UPDATE_CURRENT);
            return new PendingIntent(getIntentSenderWithFeature(kind, owner, null, null, who, request, intents, types, flags, null, 0));
        } finally {
            in.recycle();
        }
    }
}
