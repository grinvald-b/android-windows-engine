// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.ActivityManager;
import android.app.Application;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A service in a process of its own. */
public class Far extends Service {
    /** The same without any rights, and one process for each that binds it by another name. */
    public static final class Alone extends Far {}

    private static final int WHO = 1, FILE = 2, BACK = 3, SHELF = 4, LISTEN = 5, INTENT = 6, WRITE = 7, REFUSE = 8, END = 9;
    static final int KEY = 10;  // Kept.java
    private static final String FOR_FAR = "org.example.checks.FOR_FAR", FROM_FAR = "org.example.checks.FROM_FAR";

    @Override public IBinder onBind(Intent intent) {
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) throws RemoteException {
                try {
                    return answer(code, in, out) || super.onTransact(code, in, out, flags);
                } catch (SecurityException e) {
                    out.setDataPosition(0);
                    out.writeException(e);
                    return true;
                } catch (java.io.IOException | PendingIntent.CanceledException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
    }

    private boolean answer(int code, Parcel in, Parcel out)
            throws RemoteException, java.io.IOException, PendingIntent.CanceledException {
        switch (code) {
            case WHO:
                out.writeInt(Process.myPid());
                out.writeString(Application.getProcessName());
                out.writeInt(Process.isIsolated() ? Process.myUid() : 0);
                return true;
            case FILE:
                try (ParcelFileDescriptor.AutoCloseOutputStream to = new ParcelFileDescriptor.AutoCloseOutputStream(
                        ParcelFileDescriptor.CREATOR.createFromParcel(in))) {
                    to.write("מרחוק".getBytes(StandardCharsets.UTF_8));
                }
                return true;
            case BACK:  // calls the one that calls
                Parcel question = Parcel.obtain(), result = Parcel.obtain();
                question.writeInt(in.readInt() + 1);
                in.readStrongBinder().transact(BACK, question, result, 0);
                out.writeInt(result.readInt() * 2);
                question.recycle();
                result.recycle();
                return true;
            case SHELF:
                out.writeNoException();
                try (Cursor c = getContentResolver().query(Uri.parse("content://org.example.checks.shelf/a/far"), null, null, null, null)) {
                    out.writeString(c != null && c.moveToFirst() ? c.getString(0) : "none");
                }
                return true;
            case LISTEN:
                registerReceiver(new BroadcastReceiver() {
                    @Override public void onReceive(Context context, Intent intent) {
                        sendBroadcast(new Intent(FROM_FAR).setPackage(getPackageName()).putExtra("text", intent.getStringExtra("text") + "!"));
                    }
                }, new IntentFilter(FOR_FAR), Context.RECEIVER_NOT_EXPORTED);
                return true;
            case INTENT:
                PendingIntent.CREATOR.createFromParcel(in).send();
                return true;
            case WRITE:
                Files.write(new File(getFilesDir(), "far.txt").toPath(), "of far".getBytes(StandardCharsets.UTF_8));
                return true;
            case KEY:
                int said = Kept.far(in.readString(), in.readString(), in.readInt());
                out.writeNoException();
                out.writeInt(said);
                return true;
            case REFUSE:
                out.writeException(new SecurityException("לא"));
                return true;
            case END:
                Process.killProcess(Process.myPid());
                return true;
            default:
                return false;
        }
    }

    private static void must(boolean yes, String otherwise) {
        if (!yes) throw new AssertionError(otherwise);
    }

    private static Parcel ask(IBinder far, int code, java.util.function.Consumer<Parcel> fill) throws RemoteException {
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        if (fill != null) fill.accept(in);
        must(far.transact(code, in, out, 0), "no answer to " + code);
        in.recycle();
        return out;
    }

    /** The check, in the first process. */
    static String check(Context context) throws Exception {
        LinkedBlockingQueue<Object> news = new LinkedBlockingQueue<>();
        ServiceConnection link = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                news.add(service);
            }

            @Override public void onServiceDisconnected(ComponentName name) {
                news.add("gone");
            }
        };
        LinkedBlockingQueue<String> heard = new LinkedBlockingQueue<>();
        BroadcastReceiver ear = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                heard.add(intent.getStringExtra("text"));
            }
        };
        context.registerReceiver(ear, new IntentFilter(FROM_FAR), Context.RECEIVER_NOT_EXPORTED);
        must(context.bindService(new Intent(context, Far.class), link, Context.BIND_AUTO_CREATE), "not found");
        Object first = news.poll(60, TimeUnit.SECONDS);
        must(first instanceof IBinder, "not bound: " + first);
        IBinder far = (IBinder) first;

        Parcel out = ask(far, WHO, null);
        int pid = out.readInt();
        String name = out.readString();
        must(pid != Process.myPid() && name.equals(context.getPackageName() + ":far"), "process " + pid + " " + name);

        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        ask(far, FILE, in -> pipe[1].writeToParcel(in, 0));
        pipe[1].close();
        try (FileInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pipe[0])) {
            byte[] bytes = new byte[100];
            int size = in.read(bytes);
            String text = size <= 0 ? "" : new String(bytes, 0, size, StandardCharsets.UTF_8);
            must(text.equals("מרחוק"), "through the pipe: " + text);
            must(in.read() == -1, "the pipe has no end");
        }

        long[] thread = new long[1];
        IBinder mine = new Binder() {
            @Override protected boolean onTransact(int code, Parcel in, Parcel answer, int flags) throws RemoteException {
                if (code != BACK) return super.onTransact(code, in, answer, flags);
                thread[0] = Thread.currentThread().getId();
                answer.writeInt(in.readInt() * 10);
                return true;
            }
        };
        int back = ask(far, BACK, in -> {
            in.writeInt(4);
            in.writeStrongBinder(mine);
        }).readInt();
        must(back == 100, "back and forth: " + back);
        must(thread[0] == Thread.currentThread().getId(), "the answer came on another thread");

        out = ask(far, SHELF, null);
        out.readException();
        String shelf = out.readString();
        must("far".equals(shelf), "the provider: " + shelf);

        ask(far, LISTEN, null);
        context.sendBroadcast(new Intent(FOR_FAR).setPackage(context.getPackageName()).putExtra("text", "שלום"));
        String said = heard.poll(20, TimeUnit.SECONDS);
        must("שלום!".equals(said), "broadcasts: " + said);

        PendingIntent later = PendingIntent.getBroadcast(context, 5,
                new Intent(FROM_FAR).setPackage(context.getPackageName()).putExtra("text", "pending"), PendingIntent.FLAG_IMMUTABLE);
        ask(far, INTENT, in -> later.writeToParcel(in, 0));
        said = heard.poll(20, TimeUnit.SECONDS);
        must("pending".equals(said), "a PendingIntent: " + said);

        ask(far, WRITE, null);
        said = new String(Files.readAllBytes(new File(context.getFilesDir(), "far.txt").toPath()), StandardCharsets.UTF_8);
        must("of far".equals(said), "a file: " + said);

        try {
            ask(far, REFUSE, null).readException();
            throw new AssertionError("no exception");
        } catch (SecurityException e) {
            must("לא".equals(e.getMessage()), "the exception: " + e.getMessage());
        }

        StringBuilder names = new StringBuilder();
        for (ActivityManager.RunningAppProcessInfo p : context.getSystemService(ActivityManager.class).getRunningAppProcesses()) {
            names.append(p.processName).append(p.pid == pid ? " far;" : p.pid == Process.myPid() ? " here;" : " ?;");
        }
        must(names.indexOf(":far far;") > 0 && names.indexOf("checks here;") > 0, "processes: " + names);

        try {
            far.transact(END, Parcel.obtain(), null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException e) {
            throw new AssertionError("the last call: " + e);
        }
        Object gone = news.poll(20, TimeUnit.SECONDS);
        must("gone".equals(gone), "the process ended, and nobody heard: " + gone);
        must(!far.pingBinder(), "it still answers");
        Object again = news.poll(60, TimeUnit.SECONDS);
        must(again instanceof IBinder, "it did not start again: " + again);
        int next = ask((IBinder) again, WHO, null).readInt();
        must(next != pid && next != Process.myPid(), "the same process");
        context.unbindService(link);
        context.unregisterReceiver(ear);
        return "ok";
    }

    /** Two isolated services of one class. */
    static String checkAlone(Context context) throws Exception {
        LinkedBlockingQueue<Object> news = new LinkedBlockingQueue<>();
        ServiceConnection[] links = new ServiceConnection[2];
        int[] pids = new int[2], users = new int[2];
        IBinder[] alone = new IBinder[2];
        for (int i = 0; i < 2; i++) {
            links[i] = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, IBinder service) {
                    news.add(name.getClassName());
                    news.add(service);
                }

                @Override public void onServiceDisconnected(ComponentName name) {
                    news.add("gone");
                }
            };
            must(context.bindIsolatedService(new Intent(context, Alone.class), Context.BIND_AUTO_CREATE, "number" + i,
                    context.getMainExecutor(), links[i]), "not found");
            Object name = news.poll(60, TimeUnit.SECONDS);
            must(name != null, "not bound");
            must(name.equals(Alone.class.getName()), "the name: " + name);  // (without that of the instance)
            alone[i] = (IBinder) news.poll(20, TimeUnit.SECONDS);
            Parcel out = ask(alone[i], WHO, null);
            pids[i] = out.readInt();
            String process = out.readString();
            users[i] = out.readInt();
            must(process.startsWith(context.getPackageName() + ":alone:"), "the process: " + process);
            must(users[i] != 0, "not isolated: " + process);
        }
        must(pids[0] != pids[1] && pids[0] != Process.myPid() && pids[1] != Process.myPid(), "processes " + pids[0] + " " + pids[1]);
        must(users[0] != users[1], "one user for both: " + users[0]);

        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        ask(alone[1], FILE, in -> pipe[1].writeToParcel(in, 0));
        pipe[1].close();
        try (FileInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pipe[0])) {
            must(new String(in.readNBytes(100), StandardCharsets.UTF_8).equals("מרחוק"), "the pipe");
        }
        for (int code : new int[] {SHELF, LISTEN}) {
            try {
                ask(alone[0], code, null).readException();
                throw new AssertionError("it may do " + code);
            } catch (SecurityException e) {
                must(e.getMessage().startsWith("Isolated process not allowed"), "the reason: " + e.getMessage());
            }
        }
        try {
            context.bindIsolatedService(new Intent(context, Far.class), Context.BIND_AUTO_CREATE, "one", context.getMainExecutor(), links[0]);
            throw new AssertionError("a name for a service that is not isolated");
        } catch (IllegalArgumentException e) {
            must(String.valueOf(e.getMessage()).contains("instance name"), "the reason: " + e.getMessage());
        }
        // Nobody needs them: they end at once, and the next one is new.
        java.util.concurrent.CountDownLatch ends = new java.util.concurrent.CountDownLatch(2);
        for (IBinder one : alone) one.linkToDeath(ends::countDown, 0);
        context.unbindService(links[0]);
        context.unbindService(links[1]);
        must(ends.await(20, TimeUnit.SECONDS), "they are still there");
        must(news.isEmpty(), "news: " + news);
        return "ok";
    }
}
