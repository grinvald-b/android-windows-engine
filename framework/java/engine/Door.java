// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.accounts.IAccountManager;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityThread;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.IContentProvider;
import android.content.IIntentReceiver;
import android.content.IIntentSender;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What other apps may ask of this one.  Each app is alone in its process, and Windows keeps it in a box; a process
 * outside of all boxes passes calls of binder from one to the other, and says who calls (runtime/phone.cc).  So here
 * the user of a call is one that nobody can choose for himself, and this looks what that app may do.
 */
final class Door extends Binder {
    private static final String NAME = "engine.Door";
    private static final int BIND = FIRST_CALL_TRANSACTION, UNBIND = FIRST_CALL_TRANSACTION + 1, START = FIRST_CALL_TRANSACTION + 2,
            STOP = FIRST_CALL_TRANSACTION + 3, ACTIVITY = FIRST_CALL_TRANSACTION + 4, INFO = FIRST_CALL_TRANSACTION + 5,
            SEND = FIRST_CALL_TRANSACTION + 6, PROVIDER = FIRST_CALL_TRANSACTION + 7, BROADCAST = FIRST_CALL_TRANSACTION + 8,
            ACCOUNTS = FIRST_CALL_TRANSACTION + 9, WIDGET = FIRST_CALL_TRANSACTION + 10,
            HEARD = FIRST_CALL_TRANSACTION + 11, LISTEN = FIRST_CALL_TRANSACTION + 12, WALL = FIRST_CALL_TRANSACTION + 13,
            TOUCH = FIRST_CALL_TRANSACTION + 14, KEYS = FIRST_CALL_TRANSACTION + 15,
            CHANGED = FIRST_CALL_TRANSACTION + 16, GRANT = FIRST_CALL_TRANSACTION + 17,
            FILLS = FIRST_CALL_TRANSACTION + 18, LAST = FILLS;
    private static final String ANSWER = "engine.Door.Answer";
    /** What the list of apps is asked.  (Numbers above those of interfaces: Android does not ask then who made the object.) */
    private static final int PUT = 0x01000001, FIND = 0x01000002, WHOSE = 0x01000003, ALL = 0x01000004;

    // ---------------------------------------------------------------- the list of apps
    private static IBinder phone() {
        flushPendingCommands();  // (libbinder opens /dev/binder when it is first needed, and the number is one of that)
        return Native.numbered(Integer.parseInt(Shell.ask("phone")));
    }

    private static final Door OWN = new Door();
    private static IBinder sPut;  // the list that has it

    /** From now on others may call this app: each only what it may. */
    static synchronized IBinder open() throws RemoteException {
        IBinder phone = phone();
        if (sPut != null && sPut.isBinderAlive()) return phone;
        Kin.listen();
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            in.writeStrongBinder(OWN);
            if (!phone.transact(PUT, in, out, 0)) throw new RemoteException("nobody has a list of apps");
            int result = out.readInt();
            if (result != 0) throw new RemoteException("others cannot call this app: " + result);
        } finally {
            in.recycle();
            out.recycle();
        }
        phone.linkToDeath(() -> Main.step("the way to other apps is closed"), 0);
        sPut = phone;
        Main.step("other apps can call this one");
        return phone;
    }

    /** The same, for whoever has no time to wait. */
    static void begin() {
        new Thread(() -> {
            try {
                open();
            } catch (Exception e) {
                System.err.println("engine: other apps cannot ask this one: " + e);
            }
        }, "engine door").start();
    }

    /** The door of another app, which is started if it does not run. */
    private static IBinder find(String app) throws RemoteException {
        IBinder phone = open();
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            in.writeByteArray(app.getBytes(StandardCharsets.UTF_8));
            if (!phone.transact(FIND, in, out, 0)) throw new RemoteException("nobody has a list of apps");
            int result = out.readInt();
            if (result != 0) throw new RemoteException(app + " is not there: " + result);
            return out.readStrongBinder();
        } finally {
            in.recycle();
            out.recycle();
        }
    }

    /** The app that made an object which came from another process, or null if it has ended. */
    private static String whose(IBinder object) throws RemoteException {
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            in.writeStrongBinder(object);
            if (!open().transact(WHOSE, in, out, 0)) throw new RemoteException("nobody has a list of apps");
            return out.readInt() != 0 ? null : new String(out.createByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.recycle();
            out.recycle();
        }
    }

    // ---------------------------------------------------------------- what this app asks of another
    interface Words {
        void to(Parcel in);
    }

    private interface Reader<T> {
        T from(Parcel out);
    }

    /** Hears what the person did on a screen of another app. */
    private static final class Answer extends Binder {
        private final Other mOther;
        private final Accounts.Result mResult;
        private boolean mDone;

        Answer(Other other, Accounts.Result result) {
            mOther = other;
            mResult = result;
            synchronized (other.answers) {
                other.answers.add(this);
            }
        }

        void done(int code, Intent data) {
            synchronized (mOther.answers) {
                if (mDone) return;
                mDone = true;
                mOther.answers.remove(this);
            }
            Main.step("the answer of " + mOther.app + ": " + code);
            Main.post(() -> mResult.done(code, data));
        }

        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
            if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, in, out, flags);
            in.enforceInterface(ANSWER);
            if (!caller().equals(mOther.app)) throw new SecurityException("only " + mOther.app + " knows that");
            done(in.readInt(), (Intent) in.readTypedObject(Intent.CREATOR));
            out.writeNoException();
            return true;
        }
    }

    /** One that this app is bound to. */
    private record Link(String app, Intent intent, String type, IServiceConnection connection, long flags) {}

    private static final class Other implements IBinder.DeathRecipient {
        final String app;
        // One after the other, and nobody waits: it may have to start first.
        final ExecutorService work;
        final List<Link> links = new ArrayList<>();
        final ArrayDeque<Long> ends = new ArrayDeque<>();
        final List<Answer> answers = new ArrayList<>();
        private IBinder mDoor;
        private IAccountManager mAccounts;

        Other(String app) {
            this.app = app;
            work = Executors.newSingleThreadExecutor(run -> {
                Thread thread = new Thread(run, "engine to " + app);
                thread.setDaemon(true);
                return thread;
            });
        }

        private synchronized IBinder door() throws RemoteException {
            if (mDoor == null || !mDoor.isBinderAlive()) {
                mDoor = find(app);
                mDoor.linkToDeath(this, 0);
                Main.step("the way to " + app + " is open");
            }
            return mDoor;
        }

        synchronized boolean there() {
            return mDoor != null && mDoor.isBinderAlive();
        }

        synchronized IAccountManager accounts() throws RemoteException {
            if (mAccounts == null || !mAccounts.asBinder().isBinderAlive()) {
                IBinder side = ask(ACCOUNTS, in -> {}, Parcel::readStrongBinder);
                mAccounts = (IAccountManager) Wire.side(IAccountManager.class, side);
            }
            return mAccounts;
        }

        int ask(int code, Words words) throws RemoteException {
            return ask(code, words, Parcel::readInt);
        }

        <T> T ask(int code, Words words, Reader<T> reader) throws RemoteException {
            Parcel in = Parcel.obtain(), out = Parcel.obtain();
            try {
                in.writeInterfaceToken(NAME);
                words.to(in);
                if (!door().transact(code, in, out, 0)) throw new RemoteException(app + " does not know the question " + code);
                out.readException();
                return reader.from(out);
            } finally {
                in.recycle();
                out.recycle();
            }
        }

        void bind(Link link) {
            try {
                int result = ask(BIND, in -> {
                    in.writeTypedObject(link.intent, 0);
                    in.writeString(link.type);
                    in.writeStrongBinder(link.connection.asBinder());
                    in.writeLong(link.flags);
                });
                if (result != 1) System.err.println("engine: " + app + " does not bind " + link.intent + ": " + result);
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not bind " + link.intent + ": " + e);
            }
        }

        /** As on a phone, what is still bound comes back a little later, unless it does nothing but end. */
        @Override public void binderDied() {
            Main.step(app + " has ended");
            Walls.ended(app);
            Keyboards.ended(app);
            List<Answer> waiting;
            synchronized (answers) {
                waiting = new ArrayList<>(answers);
            }
            for (Answer answer : waiting) answer.done(Activity.RESULT_CANCELED, null);
            work.execute(() -> {
                long now = android.os.SystemClock.uptimeMillis();
                ends.removeIf(then -> now - then > 60_000);
                ends.add(now);
                if (links.isEmpty() || ends.size() > 3) return;
                android.os.SystemClock.sleep(1000);
                for (Link link : links) bind(link);
            });
        }
    }

    private static final Map<String, Other> sOthers = new HashMap<>();

    private static Other other(String app) {
        synchronized (sOthers) {
            return sOthers.computeIfAbsent(app, Other::new);
        }
    }

    /** Whether the parts of this app run in a process of their own, which only the door leads to. */
    static boolean leadsTo(String app) {
        return Guests.has(app);
    }

    /** Whether a screen of this app gives a result to the app that opened it: also our own contacts, where the person chooses somebody for it. */
    static boolean answers(String app) {
        return leadsTo(app) || app.equals("engine.contacts") && !Packages.sThis.mPackage.packageName.equals(app);
    }

    /** Whether this app may speak to that one: any app to Google's services, and those to any app. */
    static boolean reaches(String app) {
        String own = Packages.sThis.mPackage.packageName;
        return app != null && !app.equals(own) && (Guests.has(app) || Guests.trusted(Installed.get(own)) && Installed.get(app) != null);
    }

    /** Whether an object is of another process.  (Android gives such a one no class of its own.) */
    static boolean elsewhere(IIntentSender side) {
        return side != null && !(side.asBinder() instanceof Binder);
    }

    /** A screen of another app, over the window of this one.  The result comes on the main thread. */
    static void open(ActivityInfo info, Intent intent, String type, Accounts.Result result) {
        if (!info.exported) throw new SecurityException("Permission Denial: starting " + intent + " not exported from " + info.packageName);
        screen(info.packageName, intent, type, result);
    }

    static void screen(String app, Intent intent, String type, Accounts.Result result) {
        Intent wanted = new Intent(intent);
        Other other = other(app);
        Answer answer = new Answer(other, result);
        Shell.yield();
        other.work.execute(() -> {
            try {
                int said = other.ask(ACTIVITY, in -> {
                    in.writeTypedObject(wanted, 0);
                    in.writeString(type);
                    in.writeStrongBinder(answer);
                });
                if (said == ActivityManager.START_SUCCESS) return;
                System.err.println("engine: " + app + " does not show " + wanted + ": " + said);
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not show " + wanted + ": " + e);
            }
            answer.done(Activity.RESULT_CANCELED, null);
        });
    }

    /** What the person did here, for the app that wanted the screen. */
    static void give(String app, IBinder answer, int code, Intent data) {
        if (answer == null) return;
        Intent result = data == null ? null : new Intent(data);
        other(app).work.execute(() -> {
            // (It hears of an address when it may already read it.)
            if (result != null && result.getData() != null) try {
                Grants.pass(app, result.getData(), result.getFlags());
            } catch (RuntimeException e) {
                System.err.println("engine: " + app + " may not read " + result.getData() + ": " + e);
            }
            Parcel in = Parcel.obtain(), out = Parcel.obtain();
            try {
                in.writeInterfaceToken(ANSWER);
                in.writeInt(code);
                in.writeTypedObject(result, 0);
                answer.transact(FIRST_CALL_TRANSACTION, in, out, 0);
                out.readException();
            } catch (Exception e) {
                if (e instanceof RemoteException) Main.step(app + " has ended and gets no result: " + e);
                else System.err.println("engine: " + app + " gets no result: " + e);
            } finally {
                in.recycle();
                out.recycle();
            }
        });
    }

    /** Of an intent for later that another app made: who it is of. */
    static ActivityManager.PendingIntentInfo info(IIntentSender side) {
        ActivityManager.PendingIntentInfo nobody = new ActivityManager.PendingIntentInfo(null, -1, false, 0);
        try {
            String app = whose(side.asBinder());
            if (app == null) return nobody;
            return other(app).ask(INFO, in -> in.writeStrongBinder(side.asBinder()),
                    out -> (ActivityManager.PendingIntentInfo) out.readTypedObject(ActivityManager.PendingIntentInfo.CREATOR));
        } catch (RemoteException e) {
            Main.step("an intent of an app that has ended: " + e);
            return nobody;
        }
    }

    /** Sends an intent that another app made, which does it as itself.  The result is that of ActivityManager. */
    static int send(IIntentSender side, int code, Intent more, String type, IIntentReceiver finished, Accounts.Result result) {
        Answer answer = null;
        try {
            String app = whose(side.asBinder());
            if (app == null) return ActivityManager.START_CANCELED;
            Answer hears = answer = result == null ? null : new Answer(other(app), result);
            Shell.yield();
            int said = other(app).ask(SEND, in -> {
                in.writeStrongBinder(side.asBinder());
                in.writeInt(code);
                in.writeTypedObject(more, 0);
                in.writeString(type);
                in.writeStrongBinder(finished == null ? null : finished.asBinder());
                in.writeStrongBinder(hears);
            });
            if (said < 0 && answer != null) answer.done(Activity.RESULT_CANCELED, null);
            return said;
        } catch (RemoteException e) {
            Main.step("an intent of an app that has ended: " + e);
            if (answer != null) answer.done(Activity.RESULT_CANCELED, null);
            return ActivityManager.START_CANCELED;
        }
    }

    /** This app lets another one read, or change, one address of what `keeper` keeps. */
    static void grant(String keeper, String to, android.net.Uri uri, int mode) {
        try {
            other(keeper).ask(GRANT, in -> {
                in.writeString(to);
                in.writeTypedObject(uri, 0);
                in.writeInt(mode);
            });
        } catch (RemoteException e) {
            System.err.println("engine: " + keeper + " does not hear that " + to + " may use " + uri + ": " + e);
        }
    }

    /** As long as this lives, so does this app: who gives it content hears by it when it has ended. */
    private static final IBinder sLife = new Binder();

    /**
     * Content that another app gives, or null.  As on a phone, that app stays while this one uses it: until this one gives the
     * connection back.  Should it end all the same, Android here forgets what it gave, and asks anew for the next question.
     */
    static android.app.ContentProviderHolder provider(ProviderInfo info, String name) {
        try {
            IBinder[] sides = other(info.packageName).ask(PROVIDER, in -> {
                in.writeString(name);
                in.writeStrongBinder(sLife);
            }, out -> new IBinder[] {out.readStrongBinder(), out.readStrongBinder()});
            if (sides[0] == null) return null;
            android.app.ContentProviderHolder there = new android.app.ContentProviderHolder(info);
            there.provider = android.content.ContentProviderNative.asInterface(sides[0]);
            there.connection = sides[1];
            sides[0].linkToDeath(() -> Native.call(sGone, ActivityThread.currentActivityThread(), sides[0], false), 0);
            return there;
        } catch (RemoteException e) {
            System.err.println("engine: " + info.packageName + " does not give " + name + ": " + e);
            return null;
        }
    }

    private static final java.lang.reflect.Method sGone = Native.method(ActivityThread.class, "handleUnstableProviderDied", IBinder.class, boolean.class);

    /** Android here has let a provider go. */
    static void release(IBinder connection) {
        if (connection == null) return;  // (one of this app)
        Parcel in = Parcel.obtain();
        try {
            connection.transact(Use.DONE, in, null, IBinder.FLAG_ONEWAY);
        } catch (Exception e) {
            // Its app has ended, and with it what it knew of this.
        } finally {
            in.recycle();
        }
    }

    /** Another app uses content of this one. */
    private static final class Use extends Binder implements IBinder.DeathRecipient {
        static final int DONE = FIRST_CALL_TRANSACTION;
        private static final long KEPT = 120_000;
        private static final java.util.Set<Use> sAll = new java.util.HashSet<>();
        private static final java.util.Set<IBinder> sOpen = new java.util.HashSet<>();  // the apps of those, until they end
        private static long sLast;
        private final IBinder mWho;

        Use(IBinder who) throws RemoteException {
            mWho = who;
            who.linkToDeath(this, 0);
            synchronized (sAll) {
                sAll.add(this);
                if (!sOpen.add(who)) return;
            }
            who.linkToDeath(() -> {
                synchronized (sAll) {
                    sOpen.remove(who);
                }
                Activities.idle();
            }, 0);
        }

        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
            if (code != DONE) return super.onTransact(code, in, out, flags);
            mWho.unlinkToDeath(this, 0);
            binderDied();
            return true;
        }

        @Override public void binderDied() {
            synchronized (sAll) {
                if (!sAll.remove(this)) return;
                sLast = android.os.SystemClock.uptimeMillis();
                if (!sAll.isEmpty()) return;
            }
            Activities.idle();
        }
    }

    /**
     * How long this app still stays for others, in milliseconds.  As on a phone it stays while another one uses its content, and
     * for a while after that if the other is still open: a person who looks at one contact will look at the next.
     */
    static long stays() {
        synchronized (Use.sAll) {
            if (!Use.sAll.isEmpty()) return Use.KEPT;
            return Use.sOpen.isEmpty() ? 0 : Math.max(0, Use.sLast + Use.KEPT - android.os.SystemClock.uptimeMillis());
        }
    }

    /** Those apps that asked this one for something, and are still open. */
    static void tellAll(Intent intent) {
        List<String> all;
        synchronized (sOthers) {
            all = new ArrayList<>(sOthers.keySet());
        }
        for (String app : all) if (Shell.running(app)) tell(app, new Intent(intent).setPackage(app), null);
    }

    /**
     * What this app keeps for all of them has changed.  All that are open hear it, and nobody is started for that.  (This
     * process may have begun after an app said that it wants to know: it is not open longer than it is used.)
     */
    static void changed(android.net.Uri[] uris, int flags) {
        sTells.execute(() -> {
            try {
                for (Other other : open(open())) other.work.execute(() -> {
                    try {
                        other.ask(CHANGED, in -> {
                            in.writeTypedArray(uris, 0);
                            in.writeInt(flags);
                        });
                    } catch (RemoteException | RuntimeException e) {
                        System.err.println("engine: " + other.app + " does not hear of a change: " + e);
                    }
                });
            } catch (RemoteException e) {
                System.err.println("engine: nobody hears of a change: " + e);
            }
        });
    }

    private static final ExecutorService sTells = Executors.newSingleThreadExecutor(run -> {
        Thread thread = new Thread(run, "engine tells");
        thread.setDaemon(true);
        return thread;
    });

    /** The other apps that are open now.  Only those that read notifications, and the keepers, are told. */
    private static List<Other> open(IBinder phone) throws RemoteException {
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            if (!phone.transact(ALL, in, out, 0)) throw new RemoteException("nobody has a list of apps");
            int result = out.readInt();
            if (result != 0) throw new RemoteException("no list: " + result);
            List<Other> all = new ArrayList<>();
            for (String app : new String(out.createByteArray(), StandardCharsets.UTF_8).split("\n")) {
                if (!app.isEmpty() && !app.equals(Packages.sThis.mPackage.packageName)) all.add(other(app));
            }
            return all;
        } finally {
            in.recycle();
            out.recycle();
        }
    }

    static void tell(String app, Intent intent, String type) {
        Intent wanted = new Intent(intent);
        Other other = other(app);
        other.work.execute(() -> {
            try {
                other.ask(BROADCAST, in -> {
                    in.writeTypedObject(wanted, 0);
                    in.writeString(type);
                });
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not hear " + wanted + ": " + e);
            }
        });
    }

    /** The same, and when it returns the app has heard it. */
    static void tellNow(String app, Intent intent, String type) throws RemoteException {
        other(app).ask(BROADCAST, in -> {
            in.writeTypedObject(intent, 0);
            in.writeString(type);
        });
    }

    /** The home screen says something of a widget to the app that it is of (Widgets.asked). */
    static void widget(String app, int what, Intent intent, byte[] kept) {
        Intent wanted = intent == null ? null : new Intent(intent);
        Other other = other(app);
        if (what == Widgets.CHOSEN) Shell.yield();
        other.work.execute(() -> {
            try {
                other.ask(WIDGET, in -> {
                    in.writeInt(what);
                    in.writeTypedObject(wanted, 0);
                    in.writeByteArray(kept);
                });
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not hear of its widget, " + wanted + ": " + e);
            }
        });
    }

    /** This app posted or removed a notification, and that one may read it. */
    static void heard(String app, int what, android.service.notification.StatusBarNotification notice, android.app.NotificationChannel channel,
            int reason, IBinder clears) {
        Other other = other(app);
        other.work.execute(() -> {
            try {
                other.ask(HEARD, in -> {
                    in.writeInt(what);
                    in.writeTypedObject(notice, 0);
                    in.writeTypedObject(channel, 0);
                    in.writeInt(reason);
                    in.writeStrongBinder(clears);
                });
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not hear of a notification: " + e);
            }
        });
    }

    /** The home screen says something of the wallpaper to the app that draws it, or an app gives the home screen a picture (Walls.asked). */
    static void wall(String app, int what, int[] numbers, String part, IBinder home) {
        Other other = other(app);
        other.work.execute(() -> {
            try {
                other.ask(WALL, in -> {
                    in.writeInt(what);
                    in.writeIntArray(numbers);
                    in.writeString(part);
                    in.writeStrongBinder(home);
                });
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not hear of the wallpaper: " + e);
            }
        });
    }

    /** The person touched the wallpaper that another app draws. */
    static void touch(String app, android.view.MotionEvent event, Runnable after) {
        Other other = other(app);
        other.work.execute(() -> {
            try {
                other.ask(TOUCH, in -> in.writeTypedObject(event, 0));
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not hear of a touch: " + e);
            } finally {
                event.recycle();
                after.run();
            }
        });
    }

    /** The keyboard that the person chose, which is an app too.  (Keyboards.java) */
    static void keys(String app, int what, Words words) {
        Other other = other(app);
        other.work.execute(() -> {
            try {
                other.ask(KEYS, in -> {
                    in.writeInt(what);
                    words.to(in);
                });
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: the keyboard " + app + " does not hear " + what + ": " + e);
            }
        });
    }

    /** The app that keeps passwords, by the choice of the person.  (Autofill.java) */
    static void fill(String app, int what, Words words) {
        Other other = other(app);
        other.work.execute(() -> {
            try {
                other.ask(FILLS, in -> {
                    in.writeInt(what);
                    words.to(in);
                });
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not hear of fields: " + e);
            }
        });
    }

    /** This app reads notifications and wants another one to clear one of its own. */
    static void clear(IBinder clears, String app, String key) {
        other(app).work.execute(() -> {
            Parcel in = Parcel.obtain(), out = Parcel.obtain();
            try {
                in.writeString(key);
                clears.transact(FIRST_CALL_TRANSACTION, in, out, 0);
                out.readException();
            } catch (Exception e) {  // (also RemoteException, which the stubs do not declare)
                System.err.println("engine: " + app + " does not clear its notification: " + e);
            } finally {
                in.recycle();
                out.recycle();
            }
        });
    }

    /** This app reads notifications: all that are open say what they show. */
    static void listen() {
        new Thread(() -> {
            try {
                for (Other other : open(open())) other.work.execute(() -> {
                    try {
                        other.ask(LISTEN, words -> {});
                    } catch (RemoteException | RuntimeException e) {
                        System.err.println("engine: " + other.app + " does not say what it shows: " + e);
                    }
                });
            } catch (Exception e) {
                System.err.println("engine: the notifications of other apps are not known: " + e);
            }
        }, "engine listens").start();
    }

    /** The accounts that another app makes. */
    static IAccountManager accounts(String app) throws RemoteException {
        return other(app).accounts();
    }

    static void bind(String app, Intent intent, String type, IServiceConnection connection, long flags) {
        Link link = new Link(app, new Intent(intent), type, connection, flags);
        Other other = other(app);
        other.work.execute(() -> {
            other.links.add(link);
            other.bind(link);
        });
    }

    /** Whether it was bound to another app. */
    static void unbind(IServiceConnection connection) {
        List<Other> all;
        synchronized (sOthers) {
            all = new ArrayList<>(sOthers.values());
        }
        for (Other other : all) other.work.execute(() -> {
            if (!other.links.removeIf(link -> link.connection.asBinder() == connection.asBinder())) return;
            if (!other.there()) return;  // it has ended, and with it what was bound
            try {
                other.ask(UNBIND, in -> in.writeStrongBinder(connection.asBinder()));
            } catch (RemoteException e) {
                Main.step(other.app + " has ended before it was let go: " + e);
            }
        });
    }

    static void start(String app, Intent intent, String type, boolean stop) {
        Intent wanted = new Intent(intent);
        Other other = other(app);
        other.work.execute(() -> {
            try {
                other.ask(stop ? STOP : START, in -> {
                    in.writeTypedObject(wanted, 0);
                    in.writeString(type);
                });
            } catch (RemoteException | RuntimeException e) {
                System.err.println("engine: " + app + " does not start " + wanted + ": " + e);
            }
        });
    }

    // ---------------------------------------------------------------- what others ask of this app
    /** The app that calls, by the user that the phone knows it by. */
    static String caller() {
        int user = getCallingUid();
        String[] names = user == Main.UID ? null : Packages.sThis.getPackagesForUid(user);
        if (names == null || names.length != 1) throw new SecurityException("user " + user + " is no other app");
        return names[0];
    }

    private static <T extends ComponentInfo> T mayUse(String app, T info, String permission) {
        if (info == null || !info.packageName.equals(Packages.sThis.mPackage.packageName)) return null;
        if (!info.exported) throw new SecurityException(info.name + " is not for " + app);
        if (permission != null && Permissions.check(app, permission) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException(app + " needs " + permission + " for " + info.name);
        }
        return info;
    }

    /** A part of this app that the caller may use, or null if there is none. */
    private static ServiceInfo service(String app, Intent intent, String type) {
        ResolveInfo found = Packages.sThis.first(Packages.SERVICE, intent, type, 0);
        return found == null ? null : mayUse(app, found.serviceInfo, found.serviceInfo.permission);
    }

    private static int activity(String app, Intent intent, String type, IBinder answer) {
        if (!Stage.means(intent.getComponent()) && !Widgets.configures(app, intent)) {
            ResolveInfo found = Packages.sThis.first(Packages.ACTIVITY, intent, type, 0);
            ActivityInfo info = found == null ? null : mayUse(app, found.activityInfo, found.activityInfo.permission);
            if (info == null) return ActivityManager.START_CLASS_NOT_FOUND;
            intent.setComponent(new ComponentName(info.packageName, info.name));
        }
        if (!Shell.over(app)) return ActivityManager.START_CANCELED;  // (the person does not see it now)
        Main.step(app + " asks for the screen " + intent.getComponent().getClassName());
        Main.post(() -> Activities.sThis.serve(app, intent, type, answer));
        return ActivityManager.START_SUCCESS;
    }

    /** Whoever may read or write any of it gets it, and each question is looked at again by the provider itself. */
    private static IBinder content(String app, String name) {
        ProviderInfo info = Packages.sThis.resolveContentProvider(name, 0, 0);
        if (info == null || !info.packageName.equals(Packages.sThis.mPackage.packageName)) return null;
        boolean parts = info.pathPermissions != null && info.pathPermissions.length > 0;
        parts |= Grants.any(app, name);
        for (String one : new String[] {info.readPermission, info.writePermission}) {
            parts |= one == null || Permissions.check(app, one) == PackageManager.PERMISSION_GRANTED;
        }
        if (!info.exported || !parts) throw new SecurityException(name + " is not for " + app);
        IContentProvider provider = Activities.sThis.published(name);
        if (provider != null) Dates.begin();
        if (provider == null) System.err.println("engine: " + app + " asks for " + name + ", which is not there");
        return provider == null ? null : provider.asBinder();
    }

    private static Intent intent(Parcel in) {
        Intent intent = (Intent) in.readTypedObject(Intent.CREATOR);
        if (intent != null) intent.setExtrasClassLoader(Packages.class.getClassLoader());
        return intent;
    }

    @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
        if (code < BIND || code > LAST) return super.onTransact(code, in, out, flags);
        try {
            return serve(code, in, out);
        } catch (Exception e) {
            if (e instanceof RuntimeException wrong) throw wrong;
            if (e instanceof RemoteException far) throw far.rethrowAsRuntimeException();
            throw new IllegalStateException(e);
        }
    }

    private static boolean serve(int code, Parcel in, Parcel out) throws Exception {
        in.enforceInterface(NAME);
        String app = caller();
        other(app);
        int result = 0;
        if (code == INFO) {
            IIntentSender side = IIntentSender.Stub.asInterface(in.readStrongBinder());
            ActivityManager.PendingIntentInfo info = Broadcasts.sThis.own(side) ? Broadcasts.sThis.getInfoForIntentSender(side)
                    : new ActivityManager.PendingIntentInfo(null, -1, false, 0);
            out.writeNoException();
            out.writeTypedObject(info, 0);
            return true;
        }
        if (code == PROVIDER) {
            IBinder side = content(app, in.readString()), use = side == null ? null : new Use(in.readStrongBinder());
            out.writeNoException();
            out.writeStrongBinder(side);
            out.writeStrongBinder(use);
            return true;
        }
        if (code == ACCOUNTS) {
            out.writeNoException();
            out.writeStrongBinder(Services.of(IAccountManager.class).asBinder());
            return true;
        }
        if (code == ACTIVITY) {
            result = activity(app, intent(in), in.readString(), in.readStrongBinder());
        } else if (code == SEND) {
            result = Broadcasts.sThis.sendFor(app, IIntentSender.Stub.asInterface(in.readStrongBinder()), in.readInt(), intent(in), in.readString(),
                    IIntentReceiver.Stub.asInterface(in.readStrongBinder()), in.readStrongBinder());
        } else if (code == WIDGET) {
            result = Widgets.asked(app, in.readInt(), intent(in), in.createByteArray());
        } else if (code == HEARD) {
            Activities.given();
            result = Listeners.heard(app, in.readInt(), (android.service.notification.StatusBarNotification) in.readTypedObject(android.service.notification.StatusBarNotification.CREATOR),
                    (android.app.NotificationChannel) in.readTypedObject(android.app.NotificationChannel.CREATOR), in.readInt(), in.readStrongBinder());
        } else if (code == LISTEN) {
            if (!Listeners.isOne(app)) throw new SecurityException(app + " may not read notifications");
            Notices.tellAll();
            result = 0;
        } else if (code == WALL) {
            result = Walls.asked(app, in.readInt(), in.createIntArray(), in.readString(), in.readStrongBinder());
        } else if (code == TOUCH) {
            result = Walls.touchedBy(app, (android.view.MotionEvent) in.readTypedObject(android.view.MotionEvent.CREATOR));
        } else if (code == KEYS) {
            result = Keyboards.asked(app, in.readInt(), in);
        } else if (code == FILLS) {
            result = Autofill.asked(app, in.readInt(), in);
        } else if (code == GRANT) {
            Grants.give(app, in.readString(), (android.net.Uri) in.readTypedObject(android.net.Uri.CREATOR), in.readInt());
        } else if (code == CHANGED) {
            Content.sThis.heard(app, (android.net.Uri[]) in.createTypedArray(android.net.Uri.CREATOR), in.readInt());
        } else if (code == BROADCAST) {
            Broadcasts.sThis.hear(app, intent(in), in.readString());
        } else if (code == UNBIND) {
            result = Workers.sThis.unbindService(IServiceConnection.Stub.asInterface(in.readStrongBinder())) ? 1 : 0;
        } else {
            Intent intent = intent(in);
            String type = in.readString();
            ServiceInfo info = service(app, intent, type);
            if (info != null) {
                Main.step(app + " asks for " + info.name);
                intent.setComponent(new ComponentName(info.packageName, info.name));
                if (code == BIND) result = Workers.sThis.bindFrom(intent, type, IServiceConnection.Stub.asInterface(in.readStrongBinder()), in.readLong());
                if (code == START) result = Workers.sThis.startService(null, intent, type, false, app, null, 0) != null ? 1 : 0;
                if (code == STOP) result = Workers.sThis.stopService(null, intent, type, 0);
            }
        }
        out.writeNoException();
        out.writeInt(result);
        return true;
    }
}
