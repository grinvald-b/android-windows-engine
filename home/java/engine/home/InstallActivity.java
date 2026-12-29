// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** An APK that was opened in Windows, or that another app wants to install: what it is, and whether to install it. */
public final class InstallActivity extends Activity {
    private static final long MOST = 6L << 30;
    private static final Pattern THEIRS = Pattern.compile("/data/system/boxes/([A-Za-z0-9_.]+)/install/([a-z0-9-]+)");
    private LinearLayout mBody, mButtons;
    private TextView mState;
    private ProgressBar mProgress;
    private File mFile, mFolder;
    private final List<File> mParts = new ArrayList<>();
    private String mName;
    /** The app that waits for an answer, and its word for this installation. */
    private String mFor, mWord;
    private boolean mUpdate;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        begin();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        clean();
        setIntent(intent);
        begin();
    }

    private void begin() {
        mParts.clear();
        mName = null;
        mBody = Ui.page(this, getText(R.string.install));
        mBody.addView(Ui.text(this, getText(R.string.reading_file), 16, Tones.of(this, R.color.soft)));
        String path = String.valueOf(getIntent().getStringExtra("file"));
        mFile = new File(path);
        // Only what Android.exe put there.
        boolean good = path.startsWith("/data/opened/") && !path.contains("..") && mFile.isFile();
        // Or an app in its own folder (Installer.handOver).  It can change them at any time, so only copies count.
        Matcher theirs = THEIRS.matcher(String.valueOf(getIntent().getStringExtra("parts")));
        String asks = mFor = theirs.matches() ? theirs.group(1) : null;
        mWord = asks == null ? null : theirs.group(2);
        File[] offered = asks == null ? null : new File(theirs.group()).listFiles();
        File file = mFile, folder = mFolder = new File(getCacheDir(), "open-" + System.nanoTime());
        new Thread(() -> {
            PackageInfo info = null;
            List<File> parts = new ArrayList<>();
            try {
                if (asks != null) {
                    parts.addAll(take(offered, folder));
                    info = read(parts);
                } else if (good) {
                    parts.addAll(path.endsWith(".apk") ? List.of(file) : unpack(file, folder));
                    info = read(parts);
                }
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("install", path, e);
            }
            PackageInfo found = info;
            runOnUiThread(() -> {
                if (isDestroyed() || file != mFile) return;
                mParts.addAll(parts);
                mBody.removeAllViews();
                if (found == null) {
                    mBody.addView(Ui.text(this, getText(R.string.not_an_app), 16, Tones.of(this, R.color.text)));
                    mBody.addView(Ui.button(this, R.string.ok, true, v -> finish()), Ui.margin(Ui.wide(), this, 0, 20, 0, 0));
                } else {
                    fill(found);
                }
            });
        }, "read").start();
    }

    private static List<File> take(File[] offered, File folder) throws IOException {
        folder.mkdirs();
        List<File> parts = new ArrayList<>();
        long size = 0;
        for (File one : offered == null ? new File[0] : offered) {
            if (!one.getName().endsWith(".apk")) continue;
            if (!one.isFile() || parts.size() == 500) throw new IOException("a strange file: " + one.getName());
            File to = new File(folder, one.getName().replaceAll("[^A-Za-z0-9_.-]", "_"));
            if (to.exists()) throw new IOException("two parts of one name");
            try (InputStream in = Files.newInputStream(one.toPath()); OutputStream out = Files.newOutputStream(to.toPath())) {
                byte[] some = new byte[1 << 16];
                for (int n; (n = in.read(some)) > 0; out.write(some, 0, n)) {
                    if ((size += n) > MOST) throw new IOException("too big");
                }
            }
            parts.add(to);
        }
        return parts;
    }

    /** Tells the app that asked how it ended, once. */
    private void answer(int status, String words) {
        String to = mFor;
        mFor = null;
        if (to == null) return;
        try {
            startActivity(new Intent("engine.INSTALLED").setPackage(to).putExtra("parts", mWord)
                    .putExtra(PackageInstaller.EXTRA_STATUS, status).putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, mName)
                    .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, words).putExtra(Intent.EXTRA_REPLACING, mUpdate));
        } catch (RuntimeException e) {
            android.util.Log.w("install", to, e);  // it is not open any more
        }
    }

    private void clean() {
        answer(PackageInstaller.STATUS_FAILURE_ABORTED, null);
        if (mFile != null && mFile.getPath().startsWith("/data/opened/")) mFile.delete();
        File[] all = mFolder == null ? null : mFolder.listFiles();
        if (all != null) for (File f : all) f.delete();
        if (mFolder != null) mFolder.delete();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (isFinishing()) clean();
    }

    /** The parts of an app in a bundle (.apks, .xapk, .apkm): zip files with APKs in them. */
    private static List<File> unpack(File file, File folder) throws IOException {
        folder.mkdirs();
        List<File> parts = new ArrayList<>();
        long size = 0;
        try (ZipFile zip = new ZipFile(file)) {
            // Code for ARM64 is translated, so what runs as it is comes first.
            boolean own = false;
            for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements();) {
                own |= isFor(all.nextElement().getName(), "x86_64");
            }
            String kind = own || !new File("/system/lib64/libberberis_arm64.so").exists() ? "x86_64" : "arm64_v8a";
            for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements();) {
                ZipEntry entry = all.nextElement();
                String name = entry.getName().substring(entry.getName().lastIndexOf('/') + 1);
                if (entry.isDirectory() || !name.endsWith(".apk") || !fits(entry.getName(), kind)) continue;
                File to = new File(folder, name.replaceAll("[^A-Za-z0-9_.-]", "_"));
                if (to.exists() || (size += Math.max(0, entry.getSize())) > MOST) throw new IOException("a strange bundle");
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.copy(in, to.toPath());
                }
                parts.add(to);
            }
        }
        return parts;
    }

    /** Parts for other processors and other tools are left out. */
    private static boolean fits(String path, String kind) {
        if (path.startsWith("standalones/") || path.startsWith("instant/")) return false;
        for (String other : new String[] {"x86_64", "arm64_v8a", "armeabi_v7a", "armeabi", "x86", "mips", "mips64"}) {
            if (!other.equals(kind) && isFor(path, other)) return false;
        }
        return true;
    }

    private static boolean isFor(String path, String kind) {
        return path.endsWith("config." + kind + ".apk") || path.endsWith("-" + kind + ".apk");
    }

    private PackageInfo read(List<File> parts) {
        PackageManager packages = getPackageManager();
        PackageInfo best = null;
        for (File part : parts) {
            PackageInfo info = packages.getPackageArchiveInfo(part.getPath(), PackageManager.GET_PERMISSIONS);
            if (info == null || info.applicationInfo == null || part.getName().contains("config.")) continue;
            if (best != null && !part.getName().equals("base.apk") && !part.getName().equals("base-master.apk")) continue;
            info.applicationInfo.sourceDir = info.applicationInfo.publicSourceDir = part.getPath();
            best = info;
        }
        return best;
    }

    private void fill(PackageInfo info) {
        mName = info.packageName;
        PackageManager packages = getPackageManager();
        ApplicationInfo app = info.applicationInfo;
        PackageInfo before = null;
        try {
            before = packages.getPackageInfo(mName, 0);
        } catch (PackageManager.NameNotFoundException e) {
            // new
        }
        LinearLayout head = Ui.row(this);
        ImageView icon = new ImageView(this);
        Drawable picture = app.loadIcon(packages);
        icon.setImageDrawable(picture);
        head.addView(icon, new LinearLayout.LayoutParams(Ui.dp(this, 76), Ui.dp(this, 76)));
        LinearLayout words = Ui.column(this);
        words.addView(Ui.line(Ui.title(this, app.loadLabel(packages), 23), 2));
        long size = 0;
        for (File part : mParts) size += part.length();
        words.addView(Ui.text(this, "\u2068" + getString(R.string.version, "\u2068" + info.versionName + "\u2069")
                + "\u2069 · " + Ui.size(size), 13, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 0, 3, 0, 0));
        String from = getIntent().getStringExtra("name");
        if (mFor != null) from = getString(R.string.asked_by, "\u2068" + label(mFor) + "\u2069");
        if (from != null) words.addView(Ui.line(Ui.text(this, "\u2068" + from + "\u2069", 13, Tones.of(this, R.color.soft)), 1),
                Ui.margin(Ui.wide(), this, 0, 2, 0, 0));
        head.addView(words, Ui.margin(Ui.rest(), this, 16, 0, 0, 0));
        mBody.addView(head, Ui.margin(Ui.wide(), this, 4, 6, 4, 18));

        mButtons = Ui.row(this);
        mBody.addView(mButtons, Ui.wide());
        mProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        mProgress.setIndeterminate(true);
        mProgress.setVisibility(View.GONE);
        mBody.addView(mProgress, Ui.margin(Ui.wide(), this, 4, 12, 4, 0));
        mState = Ui.text(this, "", 15, Tones.of(this, R.color.text));
        mBody.addView(mState, Ui.margin(Ui.wide(), this, 4, 8, 4, 0));
        boolean update = mUpdate = before != null;
        boolean same = update && before.getLongVersionCode() == info.getLongVersionCode();
        if (update) mState.setText(same ? getString(R.string.same_version)
                : getString(R.string.installed_version, "\u2068" + before.versionName + "\u2069"));
        button(update ? R.string.update : R.string.install, true, v -> install());
        if (update) button(R.string.open, false, v -> open());
        else button(R.string.cancel, false, v -> finish());

        mBody.addView(Ui.heading(this, getText(R.string.may_ask)));
        LinearLayout card = Ui.card(this);
        TreeSet<String> groups = new TreeSet<>();
        if (info.requestedPermissions != null) for (String name : info.requestedPermissions) {
            Integer one = SettingsActivity.group(this, name);
            if (one != null) groups.add(getString(one));
        }
        if (groups.isEmpty()) groups.add(getString(R.string.not_asked));
        for (String group : groups) card.addView(Ui.item(this, null, group, null, null, null));
        mBody.addView(card, Ui.wide());
        mBody.addView(Ui.text(this, getText(R.string.unknown_author), 13, Tones.of(this, R.color.soft)),
                Ui.margin(Ui.wide(), this, 6, 14, 6, 0));
    }

    private CharSequence label(String name) {
        try {
            return getPackageManager().getApplicationInfo(name, 0).loadLabel(getPackageManager());
        } catch (PackageManager.NameNotFoundException e) {
            return name;
        }
    }

    private void button(int words, boolean strong, View.OnClickListener click) {
        mButtons.addView(Ui.button(this, words, strong, click), Ui.margin(Ui.rest(), this,
                mButtons.getChildCount() == 0 ? 0 : 10, 0, 0, 0));
    }

    private void open() {
        AppActivity.open(this, mName);
        finish();
    }

    private void install() {
        mButtons.setVisibility(View.GONE);
        mProgress.setVisibility(View.VISIBLE);
        mState.setText(R.string.checking);
        Context c = getApplicationContext();
        List<File> parts = new ArrayList<>(mParts);
        String name = mName;
        new Thread(() -> {
            try {
                PackageInstaller installer = c.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(name);
                int id = installer.createSession(params);
                String action = "engine.home.OPENED." + id;
                c.registerReceiver(new BroadcastReceiver() {
                    @Override public void onReceive(Context context, Intent intent) {
                        context.unregisterReceiver(this);
                        done(name, intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) == PackageInstaller.STATUS_SUCCESS
                                ? null : String.valueOf(intent.getStringExtra("engine.words")), intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1));
                    }
                }, new IntentFilter(action), Context.RECEIVER_NOT_EXPORTED);
                try (PackageInstaller.Session session = installer.openSession(id)) {
                    for (File part : parts) {
                        try (OutputStream out = session.openWrite(parts.size() == 1 ? "base.apk" : part.getName(), 0, part.length())) {
                            Files.copy(part.toPath(), out);
                            session.fsync(out);
                        }
                    }
                    session.commit(PendingIntent.getBroadcast(c, id, new Intent(action).setPackage(c.getPackageName()),
                            PendingIntent.FLAG_MUTABLE).getIntentSender());
                }
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("install", name, e);
                runOnUiThread(() -> done(name, String.valueOf(e.getMessage()), PackageInstaller.STATUS_FAILURE));
            }
        }, "install").start();
    }

    /** wrong is null if the app is installed. */
    private void done(String name, String wrong, int status) {
        if (!name.equals(mName)) return;
        answer(status, wrong);
        if (isDestroyed()) return;
        mProgress.setVisibility(View.GONE);
        mButtons.removeAllViews();
        mButtons.setVisibility(View.VISIBLE);
        mState.setText(wrong == null ? getText(R.string.is_installed) : wrong);
        mState.setTextColor(Tones.of(this, wrong == null ? R.color.good : R.color.bad));
        if (wrong == null && getPackageManager().getLaunchIntentForPackage(name) != null) button(R.string.open, true, v -> open());
        button(R.string.close, wrong != null, v -> finish());
    }
}
