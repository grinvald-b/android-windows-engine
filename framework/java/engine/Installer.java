// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.ActivityThread;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.ApplicationInfo;
import android.content.pm.IPackageInstallerCallback;
import android.content.pm.IPackageInstallerSession;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.ParceledListSlice;
import android.content.pm.VersionedPackage;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.IntConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Installs and removes apps, for the engine itself and for stores (IPackageInstaller). */
final class Installer {
    private static final File STAGING = new File("/data/app-staging");
    static Installer sThis;

    Installer() {
        sThis = this;
    }

    // ---------------------------------------------------------------- the work
    /** The app to open: the name of one that is installed, or an APK, which is installed first. */
    Installed find(String word) throws Exception {
        String name = word.contains("/") ? install(new File(word), true) : word;
        Installed app = Installed.get(name);
        if (app == null) throw new IllegalArgumentException("no such app: " + word);
        return app;
    }

    /**
     * Installs an APK, or a folder with an APK and its splits.  With `open`, an
     * app that is there already in this version or a newer one stays as it is.
     */
    static String install(File from, boolean open) throws Exception {
        PackageParser.Package app;
        try {
            app = Installed.read(from, false);
        } catch (PackageParser.PackageParserException e) {
            throw new Installed.Refused(e.error, e.getMessage());
        } catch (com.android.internal.pm.parsing.PackageParserException e) {
            throw new Installed.Refused(e.error, e.getMessage());
        }
        String name = app.packageName;
        // (The phone that an app is made for may have what this one has not.  It can still work without it.)
        for (String missing : SharedCode.missing(app)) System.err.println("engine: " + name + " asks for a library that is not here: " + missing);
        Installed before = Installed.get(name);
        if (before != null) {
            if (before.system) throw new Installed.Refused(PackageManager.INSTALL_FAILED_DUPLICATE_PACKAGE,
                    name + " is a part of the system");
            long version = before.pkg.getLongVersionCode();
            if (!Installed.same(before.pkg.mSigningDetails.signatures, app.mSigningDetails.signatures)) {
                throw new Installed.Refused(PackageManager.INSTALL_FAILED_UPDATE_INCOMPATIBLE,
                        name + " is installed from another author");
            }
            if (open && version >= app.getLongVersionCode()) return name;
            if (version > app.getLongVersionCode()) {
                throw new Installed.Refused(PackageManager.INSTALL_FAILED_VERSION_DOWNGRADE,
                        name + " is installed in a newer version");
            }
        }
        if (app.applicationInfo.minSdkVersion > android.os.Build.VERSION.SDK_INT) {
            throw new Installed.Refused(PackageManager.INSTALL_FAILED_OLDER_SDK, name + " needs a newer Android");
        }
        checkProcessor(app);
        Main.step("install " + name);
        // First a copy, then the check of every byte of that copy, and only then is it the app.
        File home = new File(Installed.APPS, name);
        File place = new File(home, Long.toString(System.currentTimeMillis(), 36) + "-" + android.os.Process.myPid());
        if (!place.mkdirs()) throw new IOException("cannot make " + place);
        boolean done = false;
        try {
            copy(app.baseCodePath, new File(place, "base.apk"));
            if (app.splitCodePaths != null) for (int i = 0; i < app.splitCodePaths.length; i++) {
                copy(app.splitCodePaths[i], new File(place, "split_" + app.splitNames[i] + ".apk"));
            }
            PackageParser.Package made = Installed.read(place, true);
            if (!made.packageName.equals(name)) throw new IOException("the file changed");
            List<String> files = new ArrayList<>(List.of(made.baseCodePath));
            if (made.splitCodePaths != null) Collections.addAll(files, made.splitCodePaths);
            Packages.unpack(place, files);
            mark(made.applicationInfo, place);
            Durable.sync(place);
            Durable.write(new File(home, "current"), place.getName().getBytes());
            done = true;
        } finally {
            if (!done) remove(place);
        }
        clean(name, false);
        ready(name);
        Links.begin(name);
        return name;
    }

    /** The process outside of a box reads no manifests: what it has to know of one stands beside the app (runtime/shared.cc). */
    private static void mark(ApplicationInfo app, File place) throws IOException {
        File mark = new File(place, "old-storage");
        if (Operations.oldStorage(app) && !mark.exists()) Files.write(mark.toPath(), new byte[0]);
    }

    /**
     * What the home screen does at its start: apps cannot change the folders of their code.  Old
     * versions go away, and the libraries of Google's services, which run in other apps, are there.
     */
    static void tidy(String own) {
        if (!own.equals("engine.home")) {
            clean(own, true);  // (a test, without a box)
            return;
        }
        for (Installed app : Installed.all()) {
            clean(app.app.packageName, false);
            try {
                if (!app.system) mark(app.app, new File(app.pkg.codePath));  // (one that an older engine installed)
            } catch (IOException e) {
                System.err.println("engine: " + app.app.packageName + " gets no old storage: " + e);
            }
            if (Guests.trusted(app)) ready(app.app.packageName);
        }
        File[] left = STAGING.listFiles();  // of an installation that did not end
        for (File file : left == null ? new File[0] : left) {
            if (System.currentTimeMillis() - file.lastModified() > 86_400_000) remove(file);
        }
    }

    /** Makes the folders of an app, and unpacks the libraries of one that is a part of the system. */
    private static void ready(String name) {
        try {
            Packages.prepare(Installed.get(name));
        } catch (IOException | RuntimeException e) {
            // It is tried again when the app is opened, and then the app stops if it cannot be.
            System.err.println("engine: the libraries of " + name + " are not unpacked: " + e);
        }
    }

    /** Deletes versions of an app that nobody needs any more, unless it is open.  own: here. */
    static void clean(String name, boolean own) {
        Installed app = Installed.get(name);
        if (app != null && app.system || !own && Shell.running(name)) return;
        File[] all = new File(Installed.APPS, name).listFiles();
        // (Where an older engine had the libraries.  This version has its own.)
        if (app != null && new File(app.pkg.codePath, "lib").isDirectory()) remove(new File("/data/app-lib", name));
        for (File file : all == null ? new File[0] : all) {
            boolean now = file.getName().equals("current") || app != null && file.getPath().equals(app.pkg.codePath);
            // A new one may be an installation that is not ready yet.
            if (!now && System.currentTimeMillis() - file.lastModified() > 600_000) remove(file);
        }
    }

    static void uninstall(String name) throws Exception {
        Installed app = Installed.get(name);
        if (app == null || app.system) throw new Installed.Refused(PackageManager.INSTALL_FAILED_DUPLICATE_PACKAGE,
                name + " cannot be removed");
        if (Shell.running(name) && !Shell.end(name)) throw new Installed.Refused(PackageManager.INSTALL_FAILED_INTERNAL_ERROR,
                name + " is open");
        File home = new File(Installed.APPS, name), current = new File(home, "current");
        if (!current.delete() && current.exists()) throw new IOException("cannot change " + home);
        remove(home);
        for (String folder : new String[] {"/data/user/0/", "/data/user_de/0/", "/data/app-lib/",
                "/data/system/permissions/", "/data/system/folders/", "/data/system/boxes/", Keys.FOLDER, Links.FOLDER, "/storage/emulated/0/Android/data/"}) {
            remove(new File(folder + name));
        }
        Shell.forget(name);
    }

    /** Deletes everything an app has kept, and what the person allowed it. */
    static boolean clear(String name) {
        if (Installed.get(name) == null) return false;
        boolean done = true;
        for (String folder : new String[] {"/data/user/0/", "/data/user_de/0/", "/storage/emulated/0/Android/data/",
                "/data/system/permissions/", "/data/system/folders/", "/data/system/boxes/", Keys.FOLDER}) {
            remove(new File(folder + name));
            done &= !new File(folder + name).exists();
        }
        return done;
    }

    /** An app with code only for processors that this phone cannot be. */
    private static void checkProcessor(PackageParser.Package app) throws Exception {
        List<String> files = new ArrayList<>(List.of(app.baseCodePath));
        if (app.splitCodePaths != null) Collections.addAll(files, app.splitCodePaths);
        Set<String> kinds = Processor.kinds(files);
        if (!kinds.isEmpty() && Processor.of(files) == null) {
            throw new Installed.Refused(PackageManager.INSTALL_FAILED_NO_MATCHING_ABIS,
                    app.packageName + " has code only for " + String.join(", ", kinds));
        }
    }

    private static void copy(String from, File to) throws IOException {
        Files.copy(new File(from).toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Durable.sync(to);  // (while it can still be written, without which Windows writes nothing)
        to.setReadOnly();  // Android does not run code from a file that the app could change
    }

    static void remove(File what) {
        File[] inside = Files.isSymbolicLink(what.toPath()) ? null : what.listFiles();
        if (inside != null) for (File file : inside) remove(file);
        what.delete();
    }

    // ---------------------------------------------------------------- what the person is asked and told
    static boolean hebrew() {
        return Main.sLocale.startsWith("he") || Main.sLocale.startsWith("iw");
    }

    /** What went wrong, in words for the person. */
    static String words(Exception e) {
        int code = e instanceof Installed.Refused ? ((Installed.Refused) e).code : 0;
        boolean he = hebrew();
        if (code == PackageManager.INSTALL_FAILED_UPDATE_INCOMPATIBLE) {
            return he ? "כבר מותקנת אפליקציה בשם הזה ממפרסם אחר. כדי להתקין את זו צריך להסיר אותה קודם."
                    : "An app with this name from another author is installed. Remove it first.";
        }
        if (code == PackageManager.INSTALL_FAILED_VERSION_DOWNGRADE) {
            return he ? "כבר מותקנת גרסה חדשה יותר." : "A newer version is already installed.";
        }
        if (code == PackageManager.INSTALL_FAILED_OLDER_SDK) {
            return he ? "האפליקציה דורשת גרסת אנדרואיד חדשה יותר." : "The app needs a newer version of Android.";
        }
        if (code == PackageManager.INSTALL_FAILED_NO_MATCHING_ABIS) {
            return he ? "האפליקציה נבנתה רק למעבדים של טלפונים (ARM), ולא תפעל במחשב הזה."
                    : "The app is made only for the processors of phones (ARM), and cannot run on this computer.";
        }
        if (code == PackageManager.INSTALL_FAILED_DUPLICATE_PACKAGE) {
            return he ? "האפליקציה היא חלק מהמערכת." : "The app is a part of the system.";
        }
        if (code == PackageManager.INSTALL_FAILED_INTERNAL_ERROR) {
            return he ? "האפליקציה פתוחה עכשיו. צריך לסגור אותה ולנסות שוב."
                    : "The app is open. Close it and try again.";
        }
        if (code == PackageManager.INSTALL_PARSE_FAILED_NO_CERTIFICATES
                || code == PackageManager.INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES) {
            return he ? "הקובץ לא חתום כראוי או ששונה אחרי שנחתם, ולכן לא הותקן."
                    : "The file is not signed correctly, or was changed after it was signed.";
        }
        if (e instanceof IOException && !(e instanceof java.util.zip.ZipException)) {
            return he ? "הכתיבה לדיסק לא הצליחה. כדאי לבדוק שיש מספיק מקום פנוי."
                    : "Writing to the disk failed. Check that there is enough free space.";
        }
        return he ? "הקובץ פגום או שאינו אפליקציה." : "The file is damaged, or is not an app.";
    }

    /**
     * A dialog of the phone in front of an app.  A theme that is only laid over that of the app keeps
     * what it does not name itself: the buttons of some were white on white.  So this one begins from nothing.
     * The app may also put views of its own in the place of those that a layout names, and its views ask for
     * its theme.  An inflater that is copied from that of the activity does so too; a new one does not.
     */
    static AlertDialog.Builder dialog(Activity activity) {
        boolean dark = (activity.getResources().getConfiguration().uiMode & 0x30) == 0x20;
        int style = dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
        android.content.res.Resources.Theme theme = activity.getResources().newTheme();
        theme.applyStyle(style, true);
        return new AlertDialog.Builder(new android.view.ContextThemeWrapper(activity, theme) {
            private final android.view.LayoutInflater mOwn = new com.android.internal.policy.PhoneLayoutInflater(this);

            @Override public Object getSystemService(String name) {
                return LAYOUT_INFLATER_SERVICE.equals(name) ? mOwn : super.getSystemService(name);
            }
        }, style);
    }

    /** Asks before another app installs or removes something.  Stores of our own ask by themselves. */
    static void ask(String question, String yes, Runnable agreed, Runnable refused) {
        Main.post(() -> {
            Activity activity = Activities.front();
            if (activity == null || activity.isFinishing()) {
                refused.run();
                return;
            }
            boolean[] said = new boolean[1];
            dialog(activity).setMessage(question).setPositiveButton(yes, (d, which) -> said[0] = true)
                    .setNegativeButton(hebrew() ? "ביטול" : "Cancel", null)
                    .setOnDismissListener(d -> (said[0] ? agreed : refused).run()).show();
        });
    }

    private static void tell(String text) {
        Main.post(() -> {
            Activity activity = Activities.front();
            if (activity != null && !activity.isFinishing()) {
                dialog(activity).setMessage(text).setPositiveButton(hebrew() ? "הבנתי" : "OK", null).show();
            }
        });
    }

    private static void work(Runnable what) {
        new Thread(what, "installer").start();
    }

    private static String label(PackageParser.Package app) {
        Application context = ActivityThread.currentApplication();
        try {
            app.applicationInfo.sourceDir = app.applicationInfo.publicSourceDir = app.baseCodePath;
            return "\u2068" + app.applicationInfo.loadLabel(context.getPackageManager()) + "\u2069";
        } catch (RuntimeException e) {
            return "\u2068" + app.packageName + "\u2069";
        }
    }

    private static boolean ours(String name) {
        Installed app = Installed.get(name);
        return app != null && app.system;
    }

    /** Does what an intent to install or remove an app asks for.  False: it is another intent. */
    boolean open(Intent intent, IntConsumer result) {
        String action = String.valueOf(intent.getAction());
        Uri data = intent.getData();
        if (data == null || intent.getComponent() != null) return false;
        if (action.equals(Intent.ACTION_DELETE) || action.equals(Intent.ACTION_UNINSTALL_PACKAGE)) {
            if (!"package".equals(data.getScheme())) return false;
            askRemove(data.getSchemeSpecificPart(), code ->
                    result.accept(code == PackageInstaller.STATUS_SUCCESS ? Activity.RESULT_OK : Activity.RESULT_CANCELED));
            return true;
        }
        if (!action.equals(Intent.ACTION_INSTALL_PACKAGE) && !(action.equals(Intent.ACTION_VIEW)
                && "application/vnd.android.package-archive".equals(intent.getType()))) return false;
        work(() -> {
            File folder = new File(staging(), "view-" + System.nanoTime());
            folder.mkdirs();
            File file = new File(folder, "base.apk");
            try (InputStream in = ActivityThread.currentApplication().getContentResolver().openInputStream(data)) {
                Files.copy(in, file.toPath());
                install(folder, false, (code, name, e) -> {
                    remove(folder);
                    if (e != null && !Shell.boxed()) tell(words(e));  // (or the home screen has said it)
                    result.accept(code == PackageInstaller.STATUS_SUCCESS ? Activity.RESULT_OK : Activity.RESULT_CANCELED);
                });
            } catch (IOException | RuntimeException e) {
                remove(folder);
                tell(words(e));
                result.accept(Activity.RESULT_CANCELED);
            }
        });
        return true;
    }

    private interface Done {
        void run(int code, String name, Exception error);
    }

    // ---------------------------------------------------------------- from a box
    static final String INSTALLED = "engine.INSTALLED";
    /** Installations that the home screen does for this app, by the name of the folder. */
    private static final Map<String, Done> sHanded = new TreeMap<>();

    private static File staging() {
        return Shell.boxed() ? Shell.own("install") : STAGING;
    }

    /** An app cannot change the code of apps.  The home screen takes a copy, shows what it is, and asks. */
    private static void handOver(File folder, Done done) {
        synchronized (sHanded) {
            sHanded.put(folder.getName(), done);
        }
        boolean sent = Shell.app("engine.home", new Intent().setClassName("engine.home", "engine.home.InstallActivity")
                .putExtra("parts", folder.getPath()));
        if (!sent) handed(folder.getName(), PackageInstaller.STATUS_FAILURE, null, new IOException("the home screen does not open"));
    }

    private static void handed(String folder, int code, String name, Exception error) {
        Done done;
        synchronized (sHanded) {
            done = sHanded.remove(folder);
        }
        if (done != null) work(() -> done.run(code, name, error));
    }

    /** The home screen tells how it ended. */
    static boolean answered(Intent intent) {
        if (!INSTALLED.equals(intent.getAction())) return false;
        int code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String name = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
        String words = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (code == PackageInstaller.STATUS_SUCCESS) {
            // (Whoever sent it: it is so only if the app is there.)
            if (Installed.get(name) == null) return true;
            Uri uri = Uri.fromParts("package", name, null);
            boolean before = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false);
            Broadcasts.sThis.tell(new Intent(Intent.ACTION_PACKAGE_ADDED, uri).putExtra(Intent.EXTRA_REPLACING, before));
            if (before) Broadcasts.sThis.tell(new Intent(Intent.ACTION_PACKAGE_REPLACED, uri));
        }
        handed(String.valueOf(intent.getStringExtra("parts")), code, name, words == null ? null : new IllegalStateException(words));
        return true;
    }

    /** Asks, unless `quiet`, and installs. */
    private static void install(File folder, boolean quiet, Done done) {
        PackageParser.Package app;
        try {
            app = Installed.read(folder, false);
        } catch (Exception e) {
            done.run(PackageInstaller.STATUS_FAILURE_INVALID, null, e);
            return;
        }
        String name = app.packageName;
        if (Shell.boxed()) {
            handOver(folder, done);
            return;
        }
        Runnable go = () -> work(() -> {
            boolean before = Installed.get(name) != null;
            try {
                install(folder, false);
            } catch (Exception e) {
                System.err.println("engine: " + name + " was not installed: " + e);
                done.run(status(e), name, e);
                return;
            }
            Uri uri = Uri.fromParts("package", name, null);
            Broadcasts.sThis.tell(new Intent(Intent.ACTION_PACKAGE_ADDED, uri).putExtra(Intent.EXTRA_REPLACING, before));
            if (before) Broadcasts.sThis.tell(new Intent(Intent.ACTION_PACKAGE_REPLACED, uri));
            done.run(PackageInstaller.STATUS_SUCCESS, name, null);
        });
        if (quiet) {
            go.run();
            return;
        }
        boolean he = hebrew(), update = Installed.get(name) != null;
        ask((he ? update ? "לעדכן את " : "להתקין את " : update ? "Update " : "Install ") + label(app) + "?",
                he ? update ? "עדכון" : "התקנה" : update ? "Update" : "Install", go,
                () -> done.run(PackageInstaller.STATUS_FAILURE_ABORTED, name, null));
    }

    private static int status(Exception e) {
        int code = e instanceof Installed.Refused ? ((Installed.Refused) e).code : 0;
        if (code == PackageManager.INSTALL_FAILED_UPDATE_INCOMPATIBLE
                || code == PackageManager.INSTALL_FAILED_VERSION_DOWNGRADE
                || code == PackageManager.INSTALL_FAILED_DUPLICATE_PACKAGE) {
            return PackageInstaller.STATUS_FAILURE_CONFLICT;
        }
        if (code == PackageManager.INSTALL_FAILED_OLDER_SDK
                || code == PackageManager.INSTALL_FAILED_NO_MATCHING_ABIS) {
            return PackageInstaller.STATUS_FAILURE_INCOMPATIBLE;
        }
        if (code == PackageManager.INSTALL_FAILED_INTERNAL_ERROR) {
            return PackageInstaller.STATUS_FAILURE;
        }
        return PackageInstaller.STATUS_FAILURE_INVALID;
    }

    private static void askRemove(String name, IntConsumer done) {
        Installed app = Installed.get(name);
        if (app == null || app.system) {
            done.accept(PackageInstaller.STATUS_FAILURE_INVALID);
            return;
        }
        if (!Packages.sThis.mPackage.packageName.equals("engine.home")) {
            // This app cannot touch what others have kept: the settings ask the person, and do it.
            Shell.app("engine.home", new Intent().setClassName("engine.home", "engine.home.SettingsActivity")
                    .setData(Uri.fromParts("package", name, null)).putExtra("engine.remove", true));
            work(() -> {
                for (int i = 0; i < 600 && Installed.get(name) != null; i++) android.os.SystemClock.sleep(500);
                boolean gone = Installed.get(name) == null;
                if (gone) Broadcasts.sThis.tell(new Intent(Intent.ACTION_PACKAGE_REMOVED, Uri.fromParts("package", name, null)));
                done.accept(gone ? PackageInstaller.STATUS_SUCCESS : PackageInstaller.STATUS_FAILURE_ABORTED);
            });
            return;
        }
        boolean he = hebrew();
        ask(he ? "להסיר את " + label(app.pkg) + "? כל הנתונים שלה יימחקו."
                : "Remove " + label(app.pkg) + "? All its data will be deleted.", he ? "הסרה" : "Remove",
                () -> work(() -> {
                    try {
                        uninstall(name);
                    } catch (Exception e) {
                        tell(words(e));
                        done.accept(PackageInstaller.STATUS_FAILURE);
                        return;
                    }
                    Broadcasts.sThis.tell(new Intent(Intent.ACTION_PACKAGE_REMOVED, Uri.fromParts("package", name, null)));
                    done.accept(PackageInstaller.STATUS_SUCCESS);
                }), () -> done.accept(PackageInstaller.STATUS_FAILURE_ABORTED));
    }

    private static void answer(IntentSender to, int session, int code, String name, Exception error) {
        if (to == null) return;
        Intent more = new Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID, session)
                .putExtra(PackageInstaller.EXTRA_STATUS, code).putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, name)
                .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, error == null ? null : error.getMessage())
                .putExtra("engine.words", error == null ? null : words(error));  // for our own store
        try {
            to.sendIntent(ActivityThread.currentApplication(), 0, more, null, null);
        } catch (Exception e) {
            System.err.println("engine: nobody waits for the installer: " + e);
        }
    }

    // ---------------------------------------------------------------- sessions, for stores
    private final Map<Integer, Session> mSessions = new TreeMap<>();
    private final List<IPackageInstallerCallback> mWatchers = new ArrayList<>();
    private int mNext = (int) (System.nanoTime() / 1000 & 0x3FFFFFFF) + 1;

    private interface Event {
        void tell(IPackageInstallerCallback to) throws Exception;
    }

    private void watchers(Event event) {
        List<IPackageInstallerCallback> all;
        synchronized (this) {
            all = new ArrayList<>(mWatchers);
        }
        for (IPackageInstallerCallback one : all) {
            try {
                event.tell(one);
            } catch (Exception e) {
                System.err.println("engine: " + e);
            }
        }
    }

    private final class Session {
        final int id;
        final String by;
        final PackageInstaller.SessionParams params;
        final File folder;
        final IPackageInstallerSession side = Services.make(IPackageInstallerSession.class, this);
        float progress;
        boolean sealed;

        Session(int id, String by, PackageInstaller.SessionParams params) {
            this.id = id;
            this.by = by;
            this.params = params;
            folder = new File(staging(), String.valueOf(id));
            folder.mkdirs();
        }

        private File file(String name) {
            if (!name.matches("[A-Za-z0-9_.,+@() -]+") || name.startsWith(".")) {
                throw new IllegalArgumentException("Invalid name: " + name);
            }
            return new File(folder, name.endsWith(".apk") ? name : name + ".apk");
        }

        // What follows are methods of IPackageInstallerSession.
        void setClientProgress(float value) {
            progress = value;
            watchers(w -> w.onSessionProgressChanged(id, value));
        }

        void addClientProgress(float value) {
            setClientProgress(progress + value);
        }

        String[] getNames() {
            String[] names = folder.list();
            return names == null ? new String[0] : names;
        }

        ParcelFileDescriptor openWrite(String name, long offset, long length) throws Exception {
            if (sealed) throw new SecurityException("the session is sealed");
            ParcelFileDescriptor out = ParcelFileDescriptor.open(file(name),
                    ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_READ_WRITE);
            if (offset > 0) android.system.Os.lseek(out.getFileDescriptor(), offset, android.system.OsConstants.SEEK_SET);
            return out;
        }

        ParcelFileDescriptor openRead(String name) throws Exception {
            return ParcelFileDescriptor.open(file(name), ParcelFileDescriptor.MODE_READ_ONLY);
        }

        void seal() {
            sealed = true;
        }

        void commit(IntentSender to, boolean transferred) throws Exception {
            sealed = true;
            if (params.mode == PackageInstaller.SessionParams.MODE_INHERIT_EXISTING && params.appPackageName != null) {
                Installed now = Installed.get(params.appPackageName);
                if (now != null) for (String file : now.files()) {
                    File here = new File(folder, new File(file).getName());
                    if (!here.exists()) copy(file, here);
                }
            }
            work(() -> install(folder, ours(by), (code, name, e) -> {
                end();
                watchers(w -> w.onSessionFinished(id, code == PackageInstaller.STATUS_SUCCESS));
                answer(to, id, code, name, e);
            }));
        }

        private void end() {
            synchronized (Installer.this) {
                mSessions.remove(id);
            }
            remove(folder);
        }

        void abandon() {
            end();
            watchers(w -> w.onSessionFinished(id, false));
        }

        int getParentSessionId() {
            return -1;
        }

        int[] getChildSessionIds() {
            return new int[0];
        }

        private PackageInstaller.SessionInfo info() {
            PackageInstaller.SessionInfo info = new PackageInstaller.SessionInfo();
            info.sessionId = id;
            info.installerPackageName = by;
            info.appPackageName = params.appPackageName;
            info.appLabel = params.appLabel;
            info.mode = params.mode;
            info.sizeBytes = params.sizeBytes;
            info.progress = progress;
            info.sealed = sealed;
            info.active = true;
            return info;
        }
    }

    // What follows are methods of IPackageInstaller.

    synchronized int createSession(PackageInstaller.SessionParams params, String by, String tag, int user) {
        int id = mNext++;
        mSessions.put(id, new Session(id, by, params));
        Main.post(() -> watchers(w -> w.onSessionCreated(id)));
        return id;
    }

    private synchronized Session session(int id) {
        Session session = mSessions.get(id);
        if (session == null) throw new SecurityException("no session " + id);
        return session;
    }

    IPackageInstallerSession openSession(int id) {
        return session(id).side;
    }

    void abandonSession(int id) {
        session(id).abandon();
    }

    synchronized PackageInstaller.SessionInfo getSessionInfo(int id) {
        Session session = mSessions.get(id);
        return session == null ? null : session.info();
    }

    synchronized ParceledListSlice getAllSessions(int user) {
        List<PackageInstaller.SessionInfo> all = new ArrayList<>();
        for (Session session : mSessions.values()) all.add(session.info());
        return new ParceledListSlice(all);
    }

    ParceledListSlice getMySessions(String by, int user) {
        return getAllSessions(user);
    }

    ParceledListSlice getStagedSessions() {
        return new ParceledListSlice(new ArrayList<>());
    }

    synchronized void registerCallback(IPackageInstallerCallback callback, int user) {
        mWatchers.add(callback);
    }

    synchronized void unregisterCallback(IPackageInstallerCallback callback) {
        mWatchers.removeIf(w -> w.asBinder() == callback.asBinder());
    }

    void uninstall(VersionedPackage what, String by, int flags, IntentSender to, int user) {
        String name = what.getPackageName();
        askRemove(name, code -> answer(to, 0, code, name, null));
    }
}
