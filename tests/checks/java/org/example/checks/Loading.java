// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** What apps leave to the DownloadManager of the phone, from a server in this app that also hangs up in the middle. */
final class Loading {
    private static final byte[] DATA = new byte[300_000];
    private static final Set<Long> sTold = ConcurrentHashMap.newKeySet();
    private static volatile int sCut, sFrom;

    static {
        new java.util.Random(7).nextBytes(DATA);
    }

    private static void serve(Socket socket) {
        try (Socket line = socket) {
            BufferedReader in = new BufferedReader(new InputStreamReader(line.getInputStream(), StandardCharsets.US_ASCII));
            String path = in.readLine().split(" ")[1], range = null, agent = null, secret = null;
            for (String header; (header = in.readLine()) != null && !header.isEmpty(); ) {
                String name = header.substring(0, header.indexOf(':')).toLowerCase(java.util.Locale.ROOT), value = header.substring(header.indexOf(':') + 1).trim();
                if (name.equals("range")) range = value;
                if (name.equals("user-agent")) agent = value;
                if (name.equals("x-asked")) secret = value;
            }
            OutputStream out = line.getOutputStream();
            if (path.equals("/moved")) {
                out.write(("HTTP/1.1 302 Found\r\nLocation: /whole.bin\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                return;
            }
            if (path.equals("/nothing") || path.equals("/whole.bin") && !("yes, please".equals(secret) && agent != null)) {
                out.write(("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                return;
            }
            int from = range == null ? 0 : Integer.parseInt(range.replaceAll("bytes=(\\d+)-", "$1")), to = DATA.length;
            if (path.equals("/cut")) {
                if (sCut++ == 0) to = 200_000;
                else sFrom = from;
            }
            out.write(("HTTP/1.1 " + (range == null ? "200 OK" : "206 Partial Content\r\nContent-Range: bytes " + from + "-" + (DATA.length - 1) + "/" + DATA.length)
                    + "\r\nETag: \"one\"\r\nContent-Type: application/x-test; charset=none\r\nContent-Length: " + (DATA.length - from) + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            for (int at = from; at < to; at += 10_000) {
                out.write(DATA, at, Math.min(10_000, to - at));
                out.flush();
                if (path.equals("/slow")) Thread.sleep(500);
            }
        } catch (IOException | InterruptedException e) {
            System.err.println("LOADS the server: " + e);
        }
    }

    private interface Work {
        String run() throws Exception;
    }

    private static void say(String what, Work work) {
        String said;
        try {
            said = work.run();
        } catch (SecurityException e) {
            said = "not allowed";
        } catch (Exception e) {
            e.printStackTrace();
            said = "failed: " + e;
        }
        System.err.println("LOADS " + what + ": " + said);
        System.err.flush();
    }

    /** Waits as apps do, which look at the status again and again.  {status, reason, title, where it is, its type} */
    private static String[] end(DownloadManager all, long id) throws Exception {
        for (int i = 0; i < 100; i++, Thread.sleep(200)) {
            try (Cursor c = all.query(new DownloadManager.Query().setFilterById(id))) {
                if (!c.moveToFirst()) return null;
                int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                if (status != DownloadManager.STATUS_SUCCESSFUL && status != DownloadManager.STATUS_FAILED) continue;
                return new String[] {String.valueOf(status), String.valueOf(c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))),
                        c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)), c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)),
                        c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE))};
            }
        }
        return new String[] {"never", "", "", "", ""};
    }

    private static String bytes(DownloadManager all, long id) throws IOException {
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(all.openDownloadedFile(id))) {
            byte[] is = in.readAllBytes();
            return is.length + " bytes, " + (Arrays.equals(is, DATA) ? "the same" : "others");
        }
    }

    static void begin(Activity activity) {
        activity.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                sTold.add(intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1));
            }
        }, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), Context.RECEIVER_EXPORTED);
        new Thread(() -> {
            try (ServerSocket server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
                Thread serves = new Thread(() -> {
                    try {
                        while (true) {
                            Socket line = server.accept();
                            new Thread(() -> serve(line), "server").start();
                        }
                    } catch (IOException e) {
                        // it is closed: that is the end of the check
                    }
                }, "server");
                serves.start();
                all(activity, "http://localhost:" + server.getLocalPort());
            } catch (IOException e) {
                System.err.println("LOADS no server: " + e);
            }
            System.err.println("LOADS that is all");
            System.err.flush();
        }, "loads").start();
    }

    private static void all(Activity activity, String here) {
        DownloadManager all = activity.getSystemService(DownloadManager.class);
        File own = activity.getExternalFilesDir(null);
        say("whole", () -> {
            long id = all.enqueue(new DownloadManager.Request(Uri.parse(here + "/moved")).addRequestHeader("X-Asked", "yes, please").setDestinationUri(Uri.fromFile(new File(own, "whole.bin"))));
            String[] end = end(all, id);
            for (int i = 0; i < 25 && !sTold.contains(id); i++) Thread.sleep(200);
            return end[0] + ", " + bytes(all, id) + ", " + end[4] + ", told " + sTold.contains(id) + ", title " + end[2];
        });
        say("goes on", () -> {
            long id = all.enqueue(new DownloadManager.Request(Uri.parse(here + "/cut")));
            return end(all, id)[0] + ", " + bytes(all, id) + ", from byte " + sFrom;
        });
        say("nothing there", () -> {
            String[] end = end(all, all.enqueue(new DownloadManager.Request(Uri.parse(here + "/nothing"))));
            return end[0] + " " + end[1];
        });
        say("not closed", () -> {  // (this app allows words that all can read only for this computer: res/xml/network.xml)
            String[] end = end(all, all.enqueue(new DownloadManager.Request(Uri.parse("http://example.org/"))));
            return end[0] + " " + end[1];
        });
        say("shared", () -> {
            String where = "";
            for (int i = 0; i < 2; i++) {
                long id = all.enqueue(new DownloadManager.Request(Uri.parse(here + "/shared")).setTitle("משותף")
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "shared.bin"));
                String[] end = end(all, id);
                String path = Uri.parse(end[3]).getPath();
                if (i == 1) return where + ", once more " + path;
                try (Cursor c = activity.getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, new String[] {"_display_name"}, "_display_name='shared.bin'", null, null)) {
                    where = end[0] + " " + path + (c != null && c.getCount() == 1 ? ", in the library" : ", not in the library");
                }
            }
            return where;
        });
        say("foreign", () -> "began " + all.enqueue(new DownloadManager.Request(Uri.parse(here + "/shared")).setDestinationUri(Uri.parse("file:///data/data/engine.home/files/x"))));
        say("taken back", () -> {
            long id = all.enqueue(new DownloadManager.Request(Uri.parse(here + "/slow")).setDestinationUri(Uri.fromFile(new File(own, "slow.bin"))));
            File file = new File(own, "slow.bin");
            for (int i = 0; i < 50 && file.length() == 0; i++) Thread.sleep(100);
            boolean was = file.length() > 0;
            int gone = all.remove(id);
            Thread.sleep(1500);
            return gone + (was && !file.exists() ? ", the file is gone" : ", the file: " + was + " " + file.exists()) + (end(all, id) == null ? ", no row" : ", a row");
        });
    }

    private Loading() {}
}
