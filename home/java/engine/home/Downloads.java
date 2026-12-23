// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.IntentSender;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Gets apps from the store: download, check, and then install or keep as a file. */
final class Downloads {
    /** The most that a file may have whose size is not known before. */
    private static final long MOST = 600L << 20;
    static final int WAITS = 0, LOADS = 1, INSTALLS = 2, DONE = 3, FAILED = 4;

    static final class Job {
        final Catalog.Entry app;
        final boolean keep;
        volatile int state = WAITS, percent;
        volatile boolean stop;
        String message;

        Job(Catalog.Entry app, boolean keep) {
            this.app = app;
            this.keep = keep;
        }

        boolean runs() {
            return state < DONE;
        }
    }

    interface Watcher {
        void changed(Job job);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newFixedThreadPool(2);
    private static final Map<String, Job> JOBS = new HashMap<>();
    private static final List<Watcher> WATCHERS = new ArrayList<>();

    // All of these are called on the main thread.
    static void watch(Watcher watcher) {
        WATCHERS.add(watcher);
    }

    static void leave(Watcher watcher) {
        WATCHERS.remove(watcher);
    }

    static Job get(String name) {
        return JOBS.get(name);
    }

    private static void tell(Job job, int state) {
        MAIN.post(() -> {
            if (job.state >= DONE) return;
            job.state = state;
            for (Watcher watcher : new ArrayList<>(WATCHERS)) watcher.changed(job);
        });
    }

    static void stop(Job job) {
        job.stop = true;
        if (job.state == WAITS) tell(job, FAILED);
    }

    /** Downloads an app and installs it, or with `keep` puts the APK in the folder for downloads. */
    static void start(Context context, Catalog.Entry app, boolean keep) {
        Job before = JOBS.get(app.name);
        if (before != null && before.runs()) return;
        Context c = context.getApplicationContext();
        Job job = new Job(app, keep);
        JOBS.put(app.name, job);
        for (Watcher watcher : new ArrayList<>(WATCHERS)) watcher.changed(job);
        WORK.execute(() -> work(c, job));
    }

    private static void work(Context c, Job job) {
        if (job.stop) return;
        File file = new File(c.getCacheDir(), job.app.name + ".apk.part");
        try {
            tell(job, LOADS);
            long size = job.app.number("size");
            // A site may have a newer file than the list knows: then who signed it is what counts.
            String signer = job.app.get("signer");
            try {
                Catalog.fetch(job.app.apk(), file, signer.isEmpty() ? Math.max(size, 1) : MOST, (done, all) -> {
                    int percent = (int) Math.min(100, done * 100 / Math.max(all > 0 ? all : size, 1));
                    if (percent != job.percent) {
                        job.percent = percent;
                        tell(job, LOADS);
                    }
                    return !job.stop;
                });
            } catch (IOException e) {
                android.util.Log.w("store", job.app.name, e);
                job.message = job.stop ? null : c.getString(R.string.failed_net, "\u2068"
                        + (job.app.site() == null ? "f-droid.org" : job.app.site()) + "\u2069");
                tell(job, FAILED);
                return;
            }
            if (!(signer.isEmpty() ? hash(file).equals(job.app.get("sha256")) : signed(c, file, job.app.name, signer))) {
                job.message = c.getString(R.string.failed_hash);
                tell(job, FAILED);
                return;
            }
            if (job.keep) {
                job.message = c.getString(R.string.saved, "\u2068" + keep(file, job.app.title(), job.app.get("version")) + "\u2069");
                tell(job, DONE);
            } else {
                tell(job, INSTALLS);
                install(c, job, file);
            }
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("store", job.app.name, e);
            job.message = c.getString(job.keep ? R.string.failed_save : R.string.failed_install, e.getMessage());
            tell(job, FAILED);
        } finally {
            file.delete();
        }
    }

    /**
     * Whether this is the app, whole, and signed with the certificate of this SHA-256, or with a
     * newer one that this one has signed for: so Android too knows an app that changes its key.
     */
    private static boolean signed(Context c, File file, String app, String signer) throws IOException {
        // (With the certificates asked for, Android checks every byte of the file against them.)
        PackageInfo info = c.getPackageManager().getPackageArchiveInfo(file.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (info == null || info.signingInfo == null || !app.equals(info.packageName)) return false;
        if (info.signingInfo.hasMultipleSigners()) return false;
        for (Signature by : info.signingInfo.getSigningCertificateHistory()) {
            if (hash(new ByteArrayInputStream(by.toByteArray())).equals(signer)) return true;
        }
        return false;
    }

    private static String hash(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return hash(in);
        }
    }

    private static String hash(InputStream in) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] part = new byte[65536];
            for (int n; (n = in.read(part)) > 0;) digest.update(part, 0, n);
            StringBuilder out = new StringBuilder();
            for (byte b : digest.digest()) out.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** Copies an APK to the folder for downloads, under a name that is free. */
    static String keep(File file, String title, String version) throws IOException {
        File folder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        folder.mkdirs();
        String name = (title + " " + version).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").replaceAll("[. ]+$", "").trim();
        File to = new File(folder, name + ".apk");
        for (int i = 2; to.exists(); i++) to = new File(folder, name + " (" + i + ").apk");
        Files.copy(file.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return to.getName();
    }

    /** Keeps the APK of an app that is installed.  An app of several parts becomes a folder. */
    static String keepInstalled(Context c, String app) throws Exception {
        PackageInfo info = c.getPackageManager().getPackageInfo(app, 0);
        String title = info.applicationInfo.loadLabel(c.getPackageManager()).toString();
        String[] parts = info.applicationInfo.splitSourceDirs;
        String name = keep(new File(info.applicationInfo.sourceDir), title, info.versionName);
        if (parts != null) for (String part : parts) {
            keep(new File(part), title + " " + new File(part).getName().replace(".apk", ""), info.versionName);
        }
        return name;
    }

    private static void install(Context c, Job job, File file) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(job.app.name);
        int id = installer.createSession(params);
        String action = "engine.home.INSTALLED." + id;
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                context.unregisterReceiver(this);
                boolean good = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) == PackageInstaller.STATUS_SUCCESS;
                if (!good) job.message = c.getString(R.string.failed_install, intent.getStringExtra("engine.words"));
                tell(job, good ? DONE : FAILED);
            }
        };
        c.registerReceiver(receiver, new IntentFilter(action), Context.RECEIVER_NOT_EXPORTED);
        IntentSender done = PendingIntent.getBroadcast(c, id, new Intent(action).setPackage(c.getPackageName()),
                PendingIntent.FLAG_MUTABLE).getIntentSender();
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (OutputStream out = session.openWrite("base.apk", 0, file.length())) {
                Files.copy(file.toPath(), out);
                session.fsync(out);
            }
            session.commit(done);
        }
    }

    private Downloads() {}
}
