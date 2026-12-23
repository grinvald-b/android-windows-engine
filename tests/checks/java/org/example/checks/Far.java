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
public final class Far extends Service {
    private static final int WHO = 1, FILE = 2, BACK = 3, SHELF = 4, LISTEN = 5, INTENT = 6, WRITE = 7, REFUSE = 8, END = 9;
    private static final String FOR_FAR = "org.example.checks.FOR_FAR", FROM_FAR = "org.example.checks.FROM_FAR";

    @Override public IBinder onBind(Intent intent) {
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) throws RemoteException {
                try {
                    return answer(code, in, out) || super.onTransact(code, in, out, flags);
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

        String shelf = ask(far, SHELF, null).readString();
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
}
