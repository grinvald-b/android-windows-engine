// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityThread;
import android.app.IApplicationThread;
import android.app.IActivityClientController;
import android.app.IRequestFinishCallback;
import android.app.ProfilerInfo;
import android.app.ResultInfo;
import android.app.PictureInPictureParams;
import android.app.servertransaction.ActivityConfigurationChangeItem;
import android.app.servertransaction.ActivityRelaunchItem;
import android.app.servertransaction.ActivityResultItem;
import android.app.servertransaction.ClientTransaction;
import android.app.servertransaction.ClientTransactionItem;
import android.app.servertransaction.ConfigurationChangeItem;
import android.app.servertransaction.DestroyActivityItem;
import android.app.servertransaction.LaunchActivityItem;
import android.app.servertransaction.NewIntentItem;
import android.app.servertransaction.PauseActivityItem;
import android.app.servertransaction.ResumeActivityItem;
import android.app.servertransaction.StopActivityItem;
import android.app.ContentProviderHolder;
import android.content.ComponentName;
import android.content.IContentProvider;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ProviderInfoList;
import android.content.pm.ResolveInfo;
import android.content.pm.SystemFeaturesCache;
import android.content.res.CompatibilityInfo;
import android.content.res.Configuration;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.util.MergedConfiguration;
import android.view.Display;
import android.window.ActivityWindowInfo;
import android.window.SizeConfigurationBuckets;

import com.android.internal.content.ReferrerIntent;
import com.android.internal.os.ApplicationSharedMemory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The activity manager: starts the app and its activities. */
final class Activities {
    static final int TOP = 2;  // the process state of the app in front
    private final Packages mPackages;
    private IApplicationThread mApp;
    private final Map<String, IContentProvider> mProviders =
            Map.of("settings", Services.make(IContentProvider.class, new Store()));
    /** Small facts, such as clock offsets, that apps read without a call. */
    private final ApplicationSharedMemory mShared = ApplicationSharedMemory.create();

    Activities(Packages packages) {
        mPackages = packages;
        sThis = this;
        mShared.writeSystemFeaturesCache(new SystemFeaturesCache(Packages.features()).getSdkFeatureVersions());
        mShared.setCurrentAnimatorScale(1);
    }

    static IApplicationThread app() {
        return sThis.mApp;
    }

    // IActivityManager
    void attachApplication(IApplicationThread app, long sequence) throws Exception {
        mApp = app;
        if (Kin.sName == null) Main.post(Alarms::begin);  // (after the app has begun, which the next lines ask for)
        long now = SystemClock.elapsedRealtime();
        Configuration config = Screen.configuration();
        boolean first = Kin.sName == null;
        app.bindApplication(first ? mPackages.mApp.processName : Kin.sName, mPackages.mApp, null, null, false,
                ProviderInfoList.fromList(first ? mPackages.providers() : new ArrayList<>()), null, null, null, null, null,
                0, false, false, false, false, config, CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO,
                new HashMap<>(), new Bundle(), "unknown", null, null,
                Compat.disabledFor(mPackages.mApp.targetSdkVersion), new long[0], new long[0], false, null, mShared.getReadOnlyFileDescriptor(), now, SystemClock.uptimeMillis());
        Pressure.watch();
        if (!first) {
            Kin.arrived(app);
            return;
        }
        if (Main.sAsked || opens() || Widgets.placed() || Listeners.any()) Door.begin();
        Listeners.begin();
        Messages.begin();
        if (!Main.sWoken) Alarms.used();
        Main.post(() -> Downloads.begin(ActivityThread.currentApplication()));  // (there is none before that)
        if (Main.sIntent != null) {
            if (start(null, Extras.read(Main.sIntent), null, null, null, -1) >= 0) return;
            System.err.println("engine: the app does not open " + Main.sIntent);
        }
        if (Main.sWoken) {
            Main.step("opened for what it does later");
            mWoken = true;
            if (Main.sBooted) Broadcasts.sThis.tell(new Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(mPackages.mApp.packageName));
            rest(false);
            return;
        }
        first();
    }

    /** Opens the screen that the picture on the home screen opens. */
    private void first() {
        ActivityInfo first = mPackages.launcher();
        if (first == null) {
            // It serves other apps, or is a tile or a keyboard: a phone has no picture of it either, only its page in the settings.
            Main.step("the app has no screen of its own");
            if (Desktop.there()) Shell.app("engine.home", new Intent("android.settings.APPLICATION_DETAILS_SETTINGS",
                    android.net.Uri.fromParts("package", mPackages.mPackage.packageName, null)));
            exit();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .setComponent(new ComponentName(first.packageName, first.name));
        launch(record(first, intent));
    }

    ContentProviderHolder getContentProvider(IApplicationThread app, String caller, String name, int user,
            boolean stable) throws android.os.RemoteException {
        IContentProvider provider = mProviders.get(name);
        if (Documents.serves(name) && ActivityThread.currentApplication() != null) {
            provider = Documents.get(ActivityThread.currentApplication(), name).getIContentProvider();
        }
        if (Pasted.AUTHORITY.equals(name) && ActivityThread.currentApplication() != null) {
            provider = Pasted.get(ActivityThread.currentApplication()).getIContentProvider();
        }
        if (Library.AUTHORITY.equals(name) && ActivityThread.currentApplication() != null) {
            provider = Library.get(ActivityThread.currentApplication()).getIContentProvider();
        }
        if (Downloads.AUTHORITY.equals(name) && Kin.sName == null && ActivityThread.currentApplication() != null) {
            provider = Downloads.get(ActivityThread.currentApplication()).getIContentProvider();
        }
        if (provider == null) Kin.notIsolated("getContentProvider");
        if (provider == null && Kin.sName != null) {
            return Kin.theirs(android.app.IActivityManager.class).getContentProvider(app, caller, name, user, stable);
        }
        if (provider == null) return guestProvider(name, Kin.of(app) != Kin.FIRST);
        ProviderInfo info = new ProviderInfo();
        info.authority = name;
        info.packageName = info.name = "android";
        info.applicationInfo = mPackages.mApp;
        ContentProviderHolder holder = new ContentProviderHolder(info);
        holder.provider = provider;
        holder.noReleaseNeeded = true;
        return holder;
    }

    /**
     * ContentResolver.getType() of an address whose provider this process has not used yet, such as a file that another app
     * shares.  The app waits for the answer, for 23 seconds, so there has to be one, also if the provider says nothing.
     */
    void getMimeTypeFilterAsync(android.net.Uri uri, int user, android.os.RemoteCallback result) {
        new Thread(() -> {
            String type = null;
            try (android.content.ContentProviderClient client = ActivityThread.currentApplication().getContentResolver().acquireUnstableContentProviderClient(uri)) {
                if (client != null) type = client.getType(uri);
            } catch (Exception e) {  // (as in Android, the app hears only that the kind is not known)
                Main.step("the kind of " + uri.getAuthority() + " is not known: " + e);
            }
            android.os.Bundle said = new android.os.Bundle();
            if (type != null) said.putString(android.content.ContentResolver.REMOTE_CALLBACK_RESULT, type);
            result.sendResult(said);
        }, "kind of content").start();
    }

    void removeContentProvider(android.os.IBinder connection, boolean stable) {
        Door.release(connection);
    }

    /** (How often it is used, Android counts in the app itself, and says when that is no more.) */
    boolean refContentProvider(android.os.IBinder connection, int stable, int unstable) {
        return true;
    }

    private final java.util.concurrent.CountDownLatch mPublished = new java.util.concurrent.CountDownLatch(1);

    /** The app has made its providers.  That is while it begins, and others may ask for them before. */
    void publishContentProviders(IApplicationThread app, List<ContentProviderHolder> providers) {
        mPublished.countDown();
    }

    /** One that this app gives to another, which waits as long as a phone lets it wait for an app that begins.  Or null. */
    IContentProvider published(String name) {
        try {
            if (!mPublished.await(20, java.util.concurrent.TimeUnit.SECONDS)) System.err.println("engine: the app has made no providers in 20 s");
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return ActivityThread.currentActivityThread().acquireExistingProvider(ActivityThread.currentApplication(), name, 0, true);
    }

    /** `far`: another process of the app asks. */
    private ContentProviderHolder guestProvider(String name, boolean far) {
        ProviderInfo info = mPackages.resolveContentProvider(name, 0, 0);
        if (info == null) return null;
        boolean own = info.packageName.equals(mPackages.mPackage.packageName);
        if (Door.leadsTo(info.packageName)) return Door.provider(info, name);
        if (!own) return null;
        ActivityThread thread = ActivityThread.currentActivityThread();
        ContentProviderHolder holder = new ContentProviderHolder(info);
        if ( far && !info.multiprocess) holder.provider = thread.acquireExistingProvider(ActivityThread.currentApplication(), name, 0, true);
        holder.noReleaseNeeded = true;
        // One provider asks another while the app starts: then the app makes that one now.
        holder.mLocal = holder.provider == null;
        if (far && own && holder.mLocal && !info.multiprocess) return null;
        return holder;
    }

    // ---------------------------------------------------------------- activities
    /**
     * Which activity it is.  A later one is always over those before it.
     *
     * In a phone the app has only a proxy of this, since the token itself is in the system's process.
     * It must not be a Binder: with one that is made in the process, Android takes the activity for one
     * that the app keeps by itself (ActivityGroup), and does not make it anew when it asks for that.
     */
    static final class Token implements IBinder {
        private static int sLast;
        final int number = ++sLast;

        @Override public String getInterfaceDescriptor() { return ""; }
        @Override public boolean pingBinder() { return true; }
        @Override public boolean isBinderAlive() { return true; }
        @Override public android.os.IInterface queryLocalInterface(String name) { return null; }
        @Override public void dump(java.io.FileDescriptor to, String[] words) {}
        @Override public void dumpAsync(java.io.FileDescriptor to, String[] words) {}
        @Override public void shellCommand(java.io.FileDescriptor in, java.io.FileDescriptor out, java.io.FileDescriptor err,
                String[] words, android.os.ShellCallback callback, android.os.ResultReceiver result) {}
        @Override public boolean transact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) { return false; }
        // The system of a phone does not end before the app.
        @Override public void linkToDeath(DeathRecipient recipient, int flags) {}
        @Override public boolean unlinkToDeath(DeathRecipient recipient, int flags) { return true; }
        @Override public String toString() { return "Token " + number; }
    }

    /** One screen of the app. */
    private static final class Record {
        final IBinder token = new Token();
        ActivityInfo info;
        Intent intent;
        SizeConfigurationBuckets sizes;
        Configuration config;  // the one it was last told
        Record caller;         // gets the result
        String who;
        int request = -1;
        Far far;               // or another app does
        final List<ResultInfo> results = new ArrayList<>();
        final List<ReferrerIntent> intents = new ArrayList<>();
        boolean finishing, stopped;
        int turn;              // SCREEN_ORIENTATION_* that it wants
        String title;          // that it gave itself, as a page in a browser does
        PictureInPictureParams small;  // how it wants to be in a small window
    }

    /** Another app that asked for a screen, and what hears the result there (Door.java). */
    private static final class Far {
        final String app;
        final IBinder answer;
        boolean taken, answered;

        Far(String app, IBinder answer) {
            this.app = app;
            this.answer = answer;
        }

        void give(int code, Intent data) {
            if (answered) return;
            answered = true;
            Main.step("the result for " + app + ": " + code + (answer == null ? ", which it did not ask for" : ""));
            Door.give(app, answer, code, data);
        }
    }

    /** Shows a screen of this app to the person who uses another one.  (Door.java looked whether that app may.) */
    void serve(String app, Intent intent, String type, IBinder answer) {
        Far far = new Far(app, answer);
        mRest = null;
        int result = start(null, intent, type, null, null, -1, far);
        if (!far.taken) far.give(Activity.RESULT_CANCELED, null);
        if (top() == null) {
            Main.step("no screen for " + app + ": " + result);
            rest(false);
            return;
        }
        mAway = false;
        Desktop.front();
    }

    /** The person touched something of this app outside of its window, which may not be there: a widget. */
    void open(Intent intent, String type) {
        mRest = null;
        int result = start(null, intent, type, null, null, -1);
        if (top() == null) {
            Main.step("no screen for what the person touched: " + result);
            rest(false);
            return;
        }
        mAway = false;
        Desktop.front();
    }

    /** The person closed the window while other apps wait for its screens: those go, and the apps hear of it. */
    private boolean served() {
        boolean any = false;
        for (Record r : mRecords) any |= r.far != null && !r.finishing;
        if (!any) return false;
        Main.step("the person closed what other apps asked for");
        Desktop.hide();
        for (Record r : new ArrayList<>(mRecords)) drop(r);
        return true;
    }

    static Activities sThis;
    private final List<Record> mRecords = new java.util.concurrent.CopyOnWriteArrayList<>();  // the last one is in front (an app asks from any thread)
    private volatile int mClosing;
    private volatile long mStopped;  // when the last of them had stopped, or 0; written on the main thread
    private volatile Rest mRest;  // the window is gone, and the app may still save something

    private Record find(IBinder token) {
        for (Record r : mRecords) if (r.token == token) return r;
        return null;
    }

    private Record top() {
        for (int i = mRecords.size() - 1; i >= 0; i--) if (!mRecords.get(i).finishing) return mRecords.get(i);
        return null;
    }

    private static Record record(ActivityInfo activity, Intent intent) {
        Record r = new Record();
        r.info = activity;
        r.turn = activity.screenOrientation;
        r.intent = intent;
        return r;
    }

    private void send(List<ClientTransactionItem> items) {
        if (items.isEmpty()) return;
        ClientTransaction transaction = new ClientTransaction(mApp);
        for (ClientTransactionItem item : items) transaction.addTransactionItem(item);
        try {
            mApp.scheduleTransaction(transaction);
        } catch (Exception e) {
            throw new IllegalStateException(e);  // the app is in this process
        }
    }

    private void send(ClientTransactionItem... items) {
        send(List.of(items));
    }

    private void launch(Record r) {
        Main.step("open " + r.info.name);
        if (settle(r)) turned();
        mRecords.add(r);
        r.config = Screen.configuration();
        send(new LaunchActivityItem(r.token, r.intent, System.identityHashCode(r.token),
                r.info, r.config, new Configuration(), 0, null, null, TOP, null, null, null, null,
                null, true, null, new Binder(), Services.of(IActivityClientController.class), new Binder(), false,
                new Binder(), new Binder(), new ActivityWindowInfo(), Display.DEFAULT_DISPLAY),
                new ResumeActivityItem(r.token, true, false));
    }

    /** The app hears of another size before the screen that wanted it. */
    private void turned() {
        Windows.tellContexts();
        if (mApp != null) send(new ConfigurationChangeItem(Screen.configuration(), 0));
        Main.post(Windows::tellSize);
    }

    /** Shows a screen that was there before, with all that waited for it. */
    private void resume(Record r) {
        if (r == top() && settle(r)) turned();
        List<ClientTransactionItem> items = new ArrayList<>();
        configure(r, items);
        if (!r.results.isEmpty()) items.add(new ActivityResultItem(r.token, r.results));
        if (!r.intents.isEmpty()) items.add(new NewIntentItem(r.token, r.intents, true));
        r.results.clear();
        r.intents.clear();
        r.stopped = false;
        // (One in a small window is seen, and another one has what the person does.)
        items.add(r == mSmall ? new PauseActivityItem(r.token) : new ResumeActivityItem(r.token, true, false));
        send(items);
    }

    /** Tells a screen the size of the window, if that changed. */
    private void configure(Record r, List<ClientTransactionItem> items) {
        Configuration before = r.config, now = Screen.configuration();
        int diff = before.diffPublicOnly(now);
        r.config = now;
        // (The app hears of a small window from the mode, which is no difference that an app sees.)
        if (diff == 0 && before.windowConfiguration.getWindowingMode() == now.windowConfiguration.getWindowingMode()) return;
        int changes = SizeConfigurationBuckets.filterDiff(diff, before, now, r.sizes);
        if ((changes & ~r.info.getRealConfigChanged()) != 0) {
            items.add(new ActivityRelaunchItem(r.token, null, null, changes,
                    new MergedConfiguration(now, new Configuration()), false, new ActivityWindowInfo(),
                    Display.DEFAULT_DISPLAY));
        } else {
            // Android leaves one out if a newer one waits, and one without a number is never the newest.
            Configuration own = new Configuration();
            own.seq = ++mTold;
            items.add(new ActivityConfigurationChangeItem(r.token, own, new ActivityWindowInfo(), Display.DEFAULT_DISPLAY));
        }
    }

    private int mTold;  // how often a screen heard of another configuration

    /** The window has another size: the app gets it as a phone's app does when the phone is turned. */
    void resize(int width, int height, int density) {
        if (!measure(width, height, density)) return;
        tellAll();
        Main.post(Windows::tellSize);
    }

    /** Whether it is another size. */
    private static boolean measure(int width, int height, int density) {
        if (width == Screen.sWidth && height == Screen.sHeight && density == Screen.sDensity) return false;
        Screen.sWidth = width;
        Screen.sHeight = height;
        Screen.sDensity = density;
        Windows.resized();
        Screen.changed();
        return true;
    }

    /** The app gets what changed in Screen.configuration(). */
    static void configure() {
        Main.post(() -> sThis.tellAll());
    }

    private void tellAll() {
        Windows.tellContexts();
        if (mApp == null || mRecords.isEmpty() && !Walls.draws() && !Keyboards.serves()) return;
        send(new ConfigurationChangeItem(Screen.configuration(), 0));
        // A screen that is not seen hears of it when it is seen again.
        for (Record r : mRecords) if (!r.stopped && !r.finishing && r != top()) {
            List<ClientTransactionItem> items = new ArrayList<>();
            configure(r, items);
            if (items.isEmpty()) continue;
            items.add(new PauseActivityItem(r.token));
            send(items);
        }
        if (top() != null) resume(top());
    }

    // ---------------------------------------------------------------- one screen opens another
    /** The app is open, and somebody opens it once more. */
    static void asked(Intent intent) {
        if (intent == null || intent.hasCategory(Intent.CATEGORY_LAUNCHER)) return;  // it is in front, and that is all
        if (Installer.answered(intent)) return;
        Main.step("another app opens " + (intent.getComponent() == null ? "something" : intent.getComponent().getShortClassName()) + " here");
        Main.post(() -> sThis.start(null, intent, null, null, null, -1));
    }

    /** The end that the engine wants. */
    static void exit() {
        synchronized (Activities.class) {
            sLast = null;
        }
        Front.done();
        Alarms.write();
        if (Desktop.there()) Shell.leaves(sThis.mPackages.mPackage.packageName);
        Runtime.getRuntime().halt(0);  // (a phone does not wait for what an app has for its end: System.exit() would, for ever)
    }

    private static Intent sLast;  // what the app opened last in itself, and when
    private static long sLastTime;

    /**
     * Some apps start themselves again: they open a screen and end the process at once.  A phone
     * then shows that screen in a new process.
     */
    static synchronized void ending() {
        Intent next = sLast;
        sLast = null;
        if (next == null || SystemClock.uptimeMillis() - sLastTime > 1500) return;
        // (A library that many apps have for it: its screen opens the others.)
        if (next.getComponent().getClassName().equals("com.jakewharton.processphoenix.PhoenixActivity")) {
            ArrayList<?> intents = next.getParcelableArrayListExtra("phoenix_restart_intents");
            if (intents != null && !intents.isEmpty()) next = (Intent) intents.get(intents.size() - 1);
        }
        Main.step("open again " + next);
        Shell.again(sThis.mPackages.mPackage.packageName, next);
    }

    /** Opens what an intent means.  The result is one of the START codes of ActivityManager. */
    int start(Record from, Intent wanted, String type, Record caller, String who, int request) {
        return start(from, wanted, type, caller, who, request, null);
    }

    private int start(Record from, Intent wanted, String type, Record caller, String who, int request, Far far) {
        Intent intent = new Intent(wanted);
        String action = String.valueOf(intent.getAction());
        if (action.equals(PackageManager.ACTION_REQUEST_PERMISSIONS)) {
            String[] names = intent.getStringArrayExtra(PackageManager.EXTRA_REQUEST_PERMISSIONS_NAMES);
            Main.post(() -> Permissions.ask(from == null ? null : activity(from), names, results ->
                    giveResult(caller, who, request, Activity.RESULT_OK, new Intent(action)
                            .putExtra(PackageManager.EXTRA_REQUEST_PERMISSIONS_NAMES, names)
                            .putExtra(PackageManager.EXTRA_REQUEST_PERMISSIONS_RESULTS, results))));
            return ActivityManager.START_SUCCESS;
        }
        if (action.equals(android.app.admin.DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)) {
            ComponentName admin = (ComponentName) intent.getParcelableExtra(android.app.admin.DevicePolicyManager.EXTRA_DEVICE_ADMIN, ComponentName.class);
            Main.post(() -> Admin.ask(from == null ? null : activity(from), admin, code -> giveResult(caller, who, request, code, null)));
            return ActivityManager.START_SUCCESS;
        }
        if (action.equals(Installer.INSTALLED) && mPackages.mPackage.packageName.equals("engine.home")) {
            // For the app that wanted it, if it is still there.
            String to = intent.getPackage();
            return Shell.running(to) && Shell.app(to, intent) ? ActivityManager.START_SUCCESS : ActivityManager.START_INTENT_NOT_RESOLVED;
        }
        if (action.equals(Notices.CHOSEN) && mPackages.mPackage.packageName.equals("engine.home")) {
            if (intent.hasExtra("answer")) {
                try {
                    Notices.write(intent.getPackage(), intent.getStringExtra("answer"));
                } catch (java.io.IOException e) {
                    throw new IllegalStateException("the answer cannot be given: " + e);
                }
            }
            return Shell.notice(intent.getPackage(), intent.getIntExtra("number", 0), intent.getIntExtra("what", Notices.OPENED))
                    ? ActivityManager.START_SUCCESS : ActivityManager.START_INTENT_NOT_RESOLVED;
        }
        if (Library.open(intent, code -> Main.post(() -> giveResult(caller, who, request, code, null)))
                || Installer.sThis.open(intent, results -> giveResult(caller, who, request, results, null))) {
            return ActivityManager.START_SUCCESS;
        }
        if (Pick.open(intent, (code, data) -> Main.post(() -> giveResult(caller, who, request, code, data)))) {
            return ActivityManager.START_SUCCESS;
        }
        if (Who.open(intent, (code, data) -> Main.post(() -> giveResult(caller, who, request, code, data)))) {
            return ActivityManager.START_SUCCESS;
        }
        if (Rings.open(intent, (code, data) -> Main.post(() -> giveResult(caller, who, request, code, data)))) {
            return ActivityManager.START_SUCCESS;
        }
        if (Print.open(intent)) return ActivityManager.START_SUCCESS;
        Intent voices = Speech.open(intent);
        if (voices != null) {
            giveResult(caller, who, request, android.speech.tts.TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, voices);
            return ActivityManager.START_SUCCESS;
        }
        // (From the menu of our browser.)
        if (intent.getBooleanExtra("engine.windows", false) && intent.getData() != null && Shell.web(intent.getData())) {
            return ActivityManager.START_SUCCESS;
        }
        if (Capture.is(intent)) {
            if (request >= 0) {
                Capture.open(intent, (code, data) -> giveResult(caller, who, request, code, data));
                return ActivityManager.START_SUCCESS;
            }
            intent.setPackage(Capture.APP);
        }
        ComponentName part = intent.getComponent();
        if (far != null && Stage.means(part)) {
            launch(record(Stage.info(mPackages.mApp), intent), far);
            return ActivityManager.START_SUCCESS;
        }
        if (part != null && part.getPackageName().equals("android") && part.getClassName().startsWith("android.accounts.")) {
            // The list of accounts that a phone has.
            Main.post(() -> Accounts.sThis.choose(intent, (code, data) -> giveResult(caller, who, request, code, data)));
            return ActivityManager.START_SUCCESS;
        }
        ResolveInfo found = mPackages.first(Packages.ACTIVITY, intent, type, PackageManager.MATCH_DEFAULT_ONLY);
        if (found == null && (action.startsWith("android.settings.") || action.startsWith("com.android.settings.")
                || "com.android.settings".equals(part != null ? part.getPackageName() : intent.getPackage()))) {
            // Each version of Android has more of them than the last: the settings then open at the start.
            // (Some apps also ask for a screen inside the settings of a phone by its name.)
            intent.setPackage(null);
            intent.setComponent(new ComponentName("engine.home", "engine.home.SettingsActivity"));
            found = mPackages.first(Packages.ACTIVITY, intent, type, 0);
        }
        if (found != null && part == null && Intent.ACTION_VIEW.equals(action) && found.activityInfo.packageName.equals("engine.browser")
                && "windows".equals(Store.get("global", "engine_links")) && intent.getData() != null && Shell.web(intent.getData())) {
            Tabs.opened(intent);
            covered(from, caller, who, request);
            return ActivityManager.START_SUCCESS;  // the person wants links there
        }
        if (found == null) {
            if (intent.getData() != null && Shell.web(intent.getData()) || Pick.windows(intent)) {
                covered(from, caller, who, request);
                return ActivityManager.START_SUCCESS;
            }
            if (NotHere.open(intent, (code, data) -> Main.post(() -> giveResult(caller, who, request, code, data)))) {
                return ActivityManager.START_SUCCESS;
            }
            Main.step("nothing opens " + intent);
            return intent.getComponent() != null ? ActivityManager.START_CLASS_NOT_FOUND
                    : ActivityManager.START_INTENT_NOT_RESOLVED;
        }
        ActivityInfo info = found.activityInfo;
        ComponentName name = new ComponentName(info.packageName, info.name);
        if (info.packageName.equals(Alarms.CLOCK) && Alarms.asked(intent, info)) return ActivityManager.START_SUCCESS;
        intent.setComponent(name);
        if (Door.leadsTo(info.packageName) || request >= 0 && Door.answers(info.packageName)) {
            Door.open(info, intent, type, (code, data) -> giveResult(caller, who, request, code, data));
            return ActivityManager.START_SUCCESS;
        }
        if (!info.packageName.equals(mPackages.mPackage.packageName)) {
            boolean opened = Pick.app(info.packageName, intent);
            if (opened && info.packageName.equals("engine.browser")) Tabs.opened(intent);
            if (opened) covered(from, caller, who, request);
            else giveResult(caller, who, request, Activity.RESULT_CANCELED, null);
            return opened ? ActivityManager.START_SUCCESS : ActivityManager.START_CANCELED;
        }
        Extras.take(intent);
        synchronized (Activities.class) {
            sLast = intent;
            sLastTime = SystemClock.uptimeMillis();
        }
        int flags = intent.getFlags();
        boolean single = info.launchMode >= ActivityInfo.LAUNCH_SINGLE_TASK;
        boolean singleTop = info.launchMode != ActivityInfo.LAUNCH_MULTIPLE
                || (flags & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0;
        Record top = top();
        if ((flags & Intent.FLAG_ACTIVITY_CLEAR_TASK) != 0 && (flags & Intent.FLAG_ACTIVITY_NEW_TASK) != 0) {
            for (Record r : new ArrayList<>(mRecords)) if (r != top) drop(r);
        } else if (request < 0 && far == null && (single || (flags & Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)) {
            Record old = null;
            for (Record r : mRecords) if (!r.finishing && r.info.name.equals(info.name)) old = r;
            if (old != null && singleTop) {
                old.intents.add(new ReferrerIntent(intent, info.packageName));
                for (int i = mRecords.size() - 1; mRecords.get(i) != old; i--) drop(mRecords.get(i));
                resume(old);
                return ActivityManager.START_DELIVERED_TO_TOP;
            } else if (old != null) {
                for (int i = mRecords.size() - 1; i >= 0 && mRecords.get(i) != old; i--) {
                    if (mRecords.get(i) != top) drop(mRecords.get(i));
                }
                if (old != top) drop(old);
                Record r = record(info, intent);
                open(r, top, true);
                return ActivityManager.START_SUCCESS;
            }
        } else if (singleTop && top != null && top.info.name.equals(info.name) && request < 0 && far == null) {
            top.intents.add(new ReferrerIntent(intent, info.packageName));
            resume(top);
            return ActivityManager.START_DELIVERED_TO_TOP;
        }
        Record r = record(info, intent);
        if ((flags & Intent.FLAG_ACTIVITY_FORWARD_RESULT) != 0 && from != null) {
            r.caller = from.caller;
            r.who = from.who;
            r.request = from.request;
            r.far = from.far;
            from.caller = null;
            from.far = null;
        } else if (request >= 0) {
            r.caller = caller;
            r.who = who;
            r.request = request;
        }
        if (far != null) {
            launch(r, far);
        } else {
            open(r, top, (flags & Intent.FLAG_ACTIVITY_CLEAR_TASK) != 0);
        }
        return ActivityManager.START_SUCCESS;
    }

    private void launch(Record r, Far far) {
        r.far = far;
        far.taken = true;
        open(r, top(), false);
    }

    private void open(Record r, Record before, boolean instead) {
        large();  // (what it opens has the size of a screen)
        if (before != null) {
            send(new PauseActivityItem(before.token, false, true, true, false));
            if (instead || (before.info.flags & ActivityInfo.FLAG_NO_HISTORY) != 0
                    || (before.intent.getFlags() & Intent.FLAG_ACTIVITY_NO_HISTORY) != 0) before.finishing = true;
        }
        launch(r);
    }

    /** Ends a screen that is not in front. */
    private void drop(Record r) {
        if (r.finishing) return;
        Main.step("away with " + r.info.name);
        r.finishing = true;
        if (r.far != null) r.far.give(Activity.RESULT_CANCELED, null);
        send(new DestroyActivityItem(r.token, true));
    }

    /** The screen that the person sees, or null. */
    static Activity front() {
        Record top = sThis.top();
        return top == null ? null : activity(top);
    }

    static Activity activity(Record r) {
        return ActivityThread.currentActivityThread().getActivity(r.token);
    }

    /** For tests: the screens and how far each is. */
    void tell() {
        for (Record r : mRecords) {
            Activity a = activity(r);
            Main.step("screen " + r.info.name + (r.stopped ? ", stopped" : "") + (r.finishing ? ", finishing" : "") + ": "
                    + (a == null ? "none" : a + (a.isResumed() ? ", resumed" : ", not resumed") + (a.isDestroyed() ? ", destroyed" : "")));
            if (a == null) continue;
            StringBuilder fields = new StringBuilder();
            try {
                fields.append("asks for permissions ").append(Native.field(Activity.class, "mHasCurrentPermissionsRequest").get(a));
                for (java.lang.reflect.Field one : a.getClass().getDeclaredFields()) {
                    one.setAccessible(true);
                    String value = String.valueOf(one.get(a));
                    fields.append(", ").append(one.getName()).append(' ').append(value, 0, Math.min(80, value.length()));
                }
            } catch (IllegalAccessException e) {
                fields.append(e);
            }
            Main.step("screen " + r.info.name + " has: " + fields);
        }
    }

    void giveResult(IBinder token, String who, int request, int code, Intent data) {
        giveResult(find(token), who, request, code, data);
    }

    private void giveResult(Record to, String who, int request, int code, Intent data) {
        if (to == null || to.finishing || request < 0) return;
        ResultInfo result = new ResultInfo(who, request, code, data);
        boolean now = to == top() && to != mSmall && !to.stopped;
        Main.step(to.info.name + " hears the result " + code + (now ? "" : " when it is in front again"));
        if (now) {
            // (Apps go on in onResume: on a phone another screen was in front in the meantime.)
            send(new PauseActivityItem(to.token), new ActivityResultItem(to.token, List.of(result)),
                    new ResumeActivityItem(to.token, true, false));
        } else {
            to.results.add(result);
        }
    }

    /** Screens that opened one in another window, and what each of them hears as the result once the person is back. */
    private final Map<Record, List<Runnable>> mCovered = new java.util.LinkedHashMap<>();
    private boolean mLeft;  // since then

    /**
     * A screen of another app, or a program of Windows, has a window of its own.  On a phone it is over this app until the
     * person leaves it: only then comes the result, and onResume, where many apps look what the person did there.
     */
    private void covered(Record from, Record caller, String who, int request) {
        if (!Desktop.there()) {  // nobody goes and comes back
            giveResult(caller, who, request, Activity.RESULT_CANCELED, null);
            return;
        }
        Record by = request >= 0 && caller != null ? caller : from != null ? from : top();
        if (by == null) return;
        synchronized (mCovered) {
            if (mCovered.isEmpty()) mLeft = false;
            List<Runnable> results = mCovered.computeIfAbsent(by, r -> new ArrayList<>());
            if (request >= 0) results.add(() -> giveResult(by, who, request, Activity.RESULT_CANCELED, null));
        }
        Main.step(by.info.name + " is behind another window");
    }

    /** The person went to another window, or is back in this one. */
    void active(boolean now) {
        Map<Record, List<Runnable>> back;
        synchronized (mCovered) {
            if (mCovered.isEmpty()) return;
            if (!now) mLeft = true;
            if (!now || !mLeft) return;
            back = new java.util.LinkedHashMap<>(mCovered);
            mCovered.clear();
        }
        // (Posted, as what the window was opened for is: that came before, and may have brought another screen.)
        Main.post(() -> back.forEach((by, results) -> {
            for (Runnable one : results) one.run();
            // (With a result it has come to the front by that, and a stopped one does when it is shown.)
            if (!results.isEmpty() || by != top() || by.stopped) return;
            Main.step(by.info.name + " is in front again");
            send(new PauseActivityItem(by.token), new ResumeActivityItem(by.token, true, false));
        }));
    }

    // IActivityTaskManager
    @Kin.Shared
    int startActivity(IApplicationThread app, String name, String feature, Intent intent, String type, IBinder from,
            String who, int request, int flags, ProfilerInfo profiler, Bundle options) {
        Kin.notIsolated("startActivity");
        Record r = find(from);
        if (r == null && (mAway || top() == null) && Workers.sThis.fromPanel()) {  // the person touched its button in the panel
            Main.post(() -> open(intent, type));
            return ActivityManager.START_SUCCESS;
        }
        return start(r, intent, type, r, who, request);
    }

    // The same as they were before Android 11, for code that still asks IActivityManager.
    @Kin.Shared
    int startActivity(IApplicationThread app, String name, Intent intent, String type, IBinder from, String who, int request, int flags,
            android.app.ProfilerInfo profiler, Bundle options) {
        return startActivity(app, name, null, intent, type, from, who, request, flags, profiler, options);
    }

    @Kin.Shared
    int startActivityAsUser(IApplicationThread app, String name, Intent intent, String type, IBinder from, String who, int request, int flags,
            android.app.ProfilerInfo profiler, Bundle options, int user) {
        return startActivity(app, name, null, intent, type, from, who, request, flags, profiler, options);
    }

    @Kin.Shared
    int startActivityAsUser(IApplicationThread app, String name, String feature, Intent intent, String type,
            IBinder from, String who, int request, int flags, ProfilerInfo profiler, Bundle options, int user) {
        return startActivity(app, name, feature, intent, type, from, who, request, flags, profiler, options);
    }

    @Kin.Shared
    int startActivities(IApplicationThread app, String name, String feature, Intent[] intents, String[] types,
            IBinder from, Bundle options, int user) {
        Kin.notIsolated("startActivities");
        int result = ActivityManager.START_SUCCESS;
        for (int i = 0; i < intents.length && result >= 0; i++) {
            result = start(find(from), intents[i], types == null ? null : types[i], null, null, -1);
        }
        return result;
    }

    @Kin.Shared
    int startActivityIntentSender(IApplicationThread app, android.content.IIntentSender target, IBinder token,
            Intent more, String type, IBinder from, String who, int request, int mask, int values, Bundle options) {
        if (target.asBinder() instanceof Widgets.Stand widget) {
            Record asks = find(from);
            return widget.open(more, (code, data) -> giveResult(asks, who, request, code, data));
        }
        ActivityManager.PendingIntentInfo info = Broadcasts.sThis.getInfoForIntentSender(target);
        if (info.getCreatorPackage() == null) return ActivityManager.START_CANCELED;
        Intent intent = Broadcasts.sThis.intent(target);
        Record r = find(from);
        if (intent == null && Door.elsewhere(target)) {
            return Door.send(target, 0, more, type, null, (code, data) -> giveResult(r, who, request, code, data));
        }
        return intent == null ? ActivityManager.START_CANCELED : start(r, intent, type, r, who, request);
    }

    boolean startNextMatchingActivity(IBinder from, Intent intent, Bundle options) {
        return false;
    }

    // ---------------------------------------------------------------- the end of a screen
    /** The person closed the window: the app stops, and has time to save its data.  all: Windows itself ends. */
    void close(boolean all) {
        if (mClosing > 0) return;
        if (!all && (served() || away())) return;
        Main.step("close");
        List<Record> stop = new ArrayList<>();
        for (Record r : mRecords) if (!r.stopped && !r.finishing) stop.add(r);
        mClosing = stop.size();
        rest(all);
        for (Record r : stop) {
            r.stopped = true;
            send(new StopActivityItem(r.token));
        }
    }

    /**
     * On a phone the process of an app stays when nobody sees it any more, and what it began goes on: many apps save in
     * another thread what was written last.  So here the window goes at once, and the process when it has come to rest.
     */
    private void rest(boolean hurry) {
        mAway = true;
        mStopped = mClosing == 0 ? SystemClock.uptimeMillis() : 0;  // (else activityStopped() says it)
        mRest = new Rest(hurry, SystemClock.uptimeMillis());
        mRest.start();
        Desktop.hide();
    }

    boolean resting() {
        return mRest != null;
    }

    private final class Rest extends Thread {
        private static final int LOOK = 500, WORK = 40;  // less work than this in so many milliseconds is none
        private static final int HANGS = 10_000, LONGEST = 90_000;  // so long without work, and so long with it, until onStop() has come back
        private static final int PAGES = 6500;  // Chromium writes what pages keep (localStorage) 5 seconds after they said it
        private final boolean mHurry;
        private final long mSince;

        Rest(boolean hurry, long since) {
            super("engine rest");
            mHurry = hurry;
            mSince = since;
            setDaemon(true);
        }

        /**
         * An app may call itself again and again, with alarms for example.  Android stops what an app does that nobody sees
         * and that says nothing of it.  (The alarms come all the same: runtime/wake.cc.)
         */
        private boolean tooLong() {
            return !mHurry && !opens() && SystemClock.uptimeMillis() - mSince > (mWoken ? 600_000 : LONGEST);
        }

        @Override public void run() {
            final long since = mSince;
            long work = android.os.Process.getElapsedCpuTime(), seen = sGiven, worked = since;
            int quiet = 0;
            boolean told = false;
            while (true) {
                SystemClock.sleep(LOOK);
                if (mRest != this) return;  // the person opened it again
                final long gone = SystemClock.uptimeMillis() - since, now = android.os.Process.getElapsedCpuTime(), stopped = mStopped, given = sGiven;
                if (stopped == 0) {  // (an app that waits in onStop() is quiet too, and what it saves comes after)
                    // One that works does not hang: what it does then may be what it saves.
                    if (now - work >= WORK) worked = SystemClock.uptimeMillis();
                    work = now;
                    if (gone > (mHurry ? 4000 : LONGEST) || !mHurry && SystemClock.uptimeMillis() - worked > HANGS) end("the app does not stop");
                    continue;
                }
                final long after = SystemClock.uptimeMillis() - Math.max(stopped, given);
                final boolean serves = Workers.sThis.any() || Jobs.sThis.works() || Broadcasts.sThis.busy(), waits = mWoken && Notices.waits();
                quiet = given == seen && now - work < WORK && !serves ? quiet + 1 : 0;
                work = now;
                seen = given;
                if (!mHurry && Desktop.there() && (Workers.sThis.known() || Downloads.works() || waits && quiet >= 2 || after > 2000 && Messages.stay())) {  // it began something that the person knows of
                    Main.step("goes on without a window");
                    mRest = null;
                    return;
                }
                final ComponentName served = Workers.sThis.serves();
                if (!mHurry && (served != null || Listeners.hears())) {
                    if (!told && gone > 10_000) Main.step("goes on without a window: " + (served != null ? "another app has its " + served.flattenToShortString() : "it hears of notifications"));
                    told |= gone > 10_000;
                    continue;
                }
                if (!mHurry && Door.stays() > 0) {
                    quiet = 0;
                    continue;
                }
                if (tooLong()) break;
                if (!mHurry && Alarms.soon()) continue;  // (it would be opened again at once)
                if (quiet >= 2 && after >= (mHurry ? 2 * LOOK : Web.used() ? PAGES : opens() ? 30_000 : mWoken ? 4000 : 2000) || (mHurry ? gone > 4000 : after > (serves ? mWoken ? 600_000 : 60_000 : mWoken ? 30_000 : 10_000))) break;
            }
            Main.step("rested for " + (SystemClock.uptimeMillis() - since) + " ms");
            final long last = seen;
            Web.keep(mHurry ? 1500 : 5000);
            Main.post(() -> {
                if (mRest != this) return;
                if (mHurry || sGiven == last || tooLong()) {
                    exit();
                    return;
                }
                mRest = new Rest(false, mSince);  // (an alarm came on this thread since the other one looked)
                mRest.start();
            });
            work = android.os.Process.getElapsedCpuTime();
            worked = SystemClock.uptimeMillis();
            for (final long began = worked; SystemClock.uptimeMillis() - worked < 5000 && SystemClock.uptimeMillis() - began < (mHurry ? 5000 : LONGEST); ) {
                SystemClock.sleep(LOOK);
                final long now = android.os.Process.getElapsedCpuTime();
                if (now - work >= WORK) worked = SystemClock.uptimeMillis();
                work = now;
            }
            if (mRest == this) end("the app does not end");
        }

        private void end(String why) {
            System.err.println("engine: " + why + "; it is ended");
            Runtime.getRuntime().halt(1);
        }
    }

    /** Whether it is there for other apps, which come and go. */
    private static boolean opens() {
        return Guests.trusted(Installed.get(sThis.mPackages.mPackage.packageName));
    }

    private static volatile long sGiven;

    /** The app gets something to do: an alarm, or what the person chose in a notification.  How quiet it was before says nothing of that. */
    static void given() {
        sGiven = SystemClock.uptimeMillis();
    }

    private boolean mAway;  // there is no window, and a service goes on
    private boolean mWoken;  // nobody has seen it since it was opened for what it does later

    /** Does nobody see the app now? */
    boolean unseen() {
        Record front = top();
        return mAway || front == null || front.stopped;
    }

    /** Is its last screen there, in a window that was put away? */
    boolean minimized() {
        Record front = top();
        return !mAway && front != null && front.stopped;
    }

    /** An app that plays music, or does other work that the person knows of, goes on without a window. */
    private boolean away() {
        if (!Workers.sThis.known() || !Desktop.there()) return false;
        Main.step("goes on without a window");
        mAway = true;
        Desktop.hide();
        return true;
    }

    /** The screen of an alarm clock or of a call. */
    void ring(android.app.PendingIntent screen) {
        if (!Desktop.there() || !unseen()) return;
        Main.step("it rings");
        mAway = false;
        mRest = null;
        Desktop.front();
        try {
            screen.send();
        } catch (Exception e) {  // CanceledException (the classes to compile with do not say what a method throws)
            System.err.println("engine: the screen that rings is gone: " + e);
        }
    }

    /** A service has ended, or no longer says what it does.  Without a window the app then ends too, a little later. */
    static void idle() {
        Main.post(() -> {
            if (!sThis.mAway || sThis.mRest != null) return;
            Main.handler().removeCallbacks(sEnd);
            // (Music that stands still may go on in a while.)
            Main.handler().postDelayed(sEnd, Workers.sThis.any() ? 600_000 : Math.max(3000, Door.stays()));
        });
    }

    private static final Runnable sEnd = () -> {
        if (sThis.mAway && Door.stays() == 0 && !Workers.sThis.known() && !Downloads.works() && !Messages.stay() && !(sThis.mWoken && Notices.waits())) sThis.close(true);
    };

    // ---------------------------------------------------------------- picture in picture
    private volatile Record mSmall;  // the screen in the small window
    private Record mLeaving;         // it was told that the person goes, and may still ask for a small window

    boolean enterPictureInPictureMode(IBinder token, PictureInPictureParams params) {
        Record r = find(token);
        Pip.check(r == null ? null : r.info, params, "enterPictureInPictureMode");
        if (r == mSmall) return true;
        if (r.finishing || r.stopped || r != top() || mClosing > 0 || mRest != null || !Desktop.there()) return false;
        keep(r, params);
        shrink(r);
        return true;
    }

    void setPictureInPictureParams(IBinder token, PictureInPictureParams params) {
        Record r = find(token);
        Pip.check(r == null ? null : r.info, params, "setPictureInPictureParams");
        keep(r, params);
        if (r == mSmall) Main.post(() -> {
            if (r == mSmall) Pip.show(r.small);
        });
    }

    /** What an app does not say again stays as it was. */
    private static void keep(Record r, PictureInPictureParams params) {
        if (params == null) return;
        if (r.small == null) r.small = new PictureInPictureParams(params);
        else r.small.copyOnlySet(params);
    }

    private void shrink(Record r) {
        Main.step("a small window for " + r.info.name);
        mSmall = r;
        if (r.small == null) r.small = new PictureInPictureParams.Builder().build();
        Main.post(() -> {
            if (r != mSmall) return;
            Pip.show(r.small);
            tellAll();
        });
    }

    /** The person wants all of it again, or the app opens another screen. */
    void large() {
        if (mSmall == null) return;
        Main.step("the window is large again");
        mSmall = null;
        Pip.end(Pip.FULL);
        tellAll();
    }

    /** The person does not want it any more: that is the end of the window, as when a large one is closed. */
    void endSmall() {
        if (mSmall == null) return;
        Main.step("the small window is closed");
        Pip.end(Pip.CLOSED);  // (and shown() says it to the app)
    }

    /** The window is not seen any more.  What was small in it has first stopped, and then hears that it is not small: so apps tell this from the way back. */
    private void unsmall() {
        Record r = mSmall;
        if (r == null) return;
        mSmall = null;
        Pip.gone();
        List<ClientTransactionItem> items = new ArrayList<>();
        items.add(new ConfigurationChangeItem(Screen.configuration(), 0));  // (from this one the screen learns the mode)
        configure(r, items);
        Main.post(() -> {
            if (mRecords.contains(r) && !r.finishing) send(items);
        });
    }

    /** The person goes away from the app: it hears so, and may want to stay in a small window. */
    private void leaves(Record front) {
        boolean itself = front.small != null && front.small.isAutoEnterEnabled();
        mLeaving = front;
        if (itself) shrink(front);
        send(new PauseActivityItem(front.token, false, true, true, itself));
        Main.post(() -> {
            if (mLeaving != front) return;  // (the window is back meanwhile)
            mLeaving = null;
            if (mSmall == null) stops();
        });
    }

    /** The window is minimized, or back. */
    void shown(boolean seen) {
        Main.step("the person " + (seen ? "sees the window" : "does not see the window"));
        if (seen) {
            mAway = mWoken = false;
            mRest = null;
            Alarms.used();
        }
        for (Runnable one : sTrims) Main.handler().removeCallbacks(one);
        if (mClosing > 0) return;  // (activityStopped() goes on)
        Record front = top();
        if (front == null) {
            if (seen && !Tiles.talks()) first();
            return;
        }
        if (seen) {
            boolean left = mLeaving != null;
            mLeaving = null;
            if (front.stopped || left) resume(front);
            return;
        }
        if (mSmall == null && !front.stopped) leaves(front);
        else stops();
    }

    /** Nobody sees the app any more. */
    private void stops() {
        for (Record r : new ArrayList<>(mRecords)) {
            if (r.stopped || r.finishing) continue;
            r.stopped = true;
            send(new StopActivityItem(r.token));
        }
        unsmall();
        Main.handler().postDelayed(sTrims[0], 1000);
        Main.handler().postDelayed(sTrims[1], 30_000);
    }

    /** What a phone tells an app that nobody sees any more, and one that nobody saw for a while. */
    private static final Runnable[] sTrims = {() -> trim(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN),
            () -> trim(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)};

    private static void trim(int level) {
        try {
            sThis.mApp.scheduleTrimMemory(level);
        } catch (Exception e) {
            throw new IllegalStateException(e);  // the app is in this process
        }
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) Pressure.giveBack();
    }

    void lowMemory() {
        try {
            mApp.scheduleLowMemory();
        } catch (Exception e) {
            throw new IllegalStateException(e);  // the app is in this process
        }
    }

    // IActivityClientController
    void reportSizeConfigurations(IBinder token, SizeConfigurationBuckets sizes) {
        Record r = find(token);
        if (r != null) r.sizes = sizes;
    }

    void setTaskDescription(IBinder token, ActivityManager.TaskDescription about) {
        Record r = find(token);
        if (r == null) return;
        r.title = about == null ? null : about.getLabel();
        if (r == top()) Main.post(() -> Desktop.title(r.title));
    }

    /** The screens behind an opaque one stop. */
    void activityResumed(IBinder token, boolean splash) {
        Main.post(() -> {
            Record front = find(token);
            if (front == null || front != top()) return;
            Desktop.title(front.title);
            Activity activity = activity(front);
            boolean see = activity == null || activity.getWindow() == null || activity.getWindow().isFloating()
                    || activity.getWindow().getWindowStyle().getBoolean(
                            com.android.internal.R.styleable.Window_windowIsTranslucent, false);
            for (Record r : new ArrayList<>(mRecords)) {
                if (r == front || mRecords.indexOf(r) > mRecords.indexOf(front)) continue;
                if (r.finishing) {
                    send(new DestroyActivityItem(r.token, true));
                } else if (!see && !r.stopped) {
                    r.stopped = true;
                    send(new StopActivityItem(r.token));
                }
            }
        });
    }

    // It asked to be made anew, and its process does all of that.
    void activityLocalRelaunch(IBinder token) {}
    void activityRelaunched(IBinder token) {}

    void activityStopped(IBinder token, Bundle state, PersistableBundle persistent,
            android.app.HandoffActivityData handoff, CharSequence description) {
        if (mClosing == 0 || --mClosing > 0) return;
        mStopped = SystemClock.uptimeMillis();
        if (mRest == null) Main.post(() -> shown(true));  // opened again meanwhile
    }

    boolean finishActivity(IBinder token, int code, Intent data, int task) {
        Record r = find(token);
        if (r == null || r.finishing) return true;  // (the app may only be late)
        Main.step("finish " + r.info.name);
        if (task != Activity.DONT_FINISH_TASK_WITH_ACTIVITY
                && (task == Activity.FINISH_TASK_WITH_ACTIVITY || r == mRecords.get(0))) {
            for (Record other : new ArrayList<>(mRecords)) if (other != r) drop(other);
        }
        boolean front = r == top();
        r.finishing = true;
        giveResult(r.caller, r.who, r.request, code, data);
        if (r.far != null) r.far.give(code, data);
        Record next = top();
        if (front) send(new PauseActivityItem(r.token, true, false, true, false));
        if (r == mSmall && next != null) {  // the small window goes, and what was behind it waits as if it had been put away
            mSmall = null;
            Pip.end(Pip.AWAY);
        } else if (r == mSmall) {  // (the window goes with the last screen)
            mSmall = null;
            Pip.gone();
        } else if (front && next != null) {
            resume(next);
        }
        send(new DestroyActivityItem(token, true));
        return true;
    }

    boolean finishActivityAffinity(IBinder token) {
        Record from = find(token);
        for (Record r : new ArrayList<>(mRecords)) if (mRecords.indexOf(r) < mRecords.indexOf(from)) drop(r);
        return finishActivity(token, Activity.RESULT_CANCELED, null, 0);
    }

    void finishSubActivity(IBinder token, String who, int request) {
        for (Record r : new ArrayList<>(mRecords)) {
            if (r.caller != null && r.caller.token == token && r.request == request
                    && java.util.Objects.equals(r.who, who)) finishActivity(r.token, Activity.RESULT_CANCELED, null, 0);
        }
    }

    void activityDestroyed(IBinder token) {
        mRecords.remove(find(token));
        if (mRecords.isEmpty()) Main.post(() -> {
            if (!mRecords.isEmpty() || mAway || away()) return;
            if (Explore.sWorks) first();  // (the test goes on)
            else rest(false);
        });
    }

    /** The arrow of the title bar: back to a screen that is below this one. */
    boolean navigateUpTo(IBinder token, Intent target, String type, int code, Intent data) {
        Record r = find(token), to = null;
        if (r == null || target.getComponent() == null) return false;
        for (Record other : mRecords) {
            if (other == r) break;
            if (!other.finishing && other.info.name.equals(target.getComponent().getClassName())) to = other;
        }
        if (to == null) return false;
        for (Record other : new ArrayList<>(mRecords)) {
            if (other != r && mRecords.indexOf(other) > mRecords.indexOf(to)) drop(other);
        }
        return finishActivity(token, code, data, 0);
    }

    /** Back on the first screen shows the home screen, and the app stays. */
    boolean moveActivityTaskToBack(IBinder token, boolean nonRoot) {
        Desktop.minimize();
        return true;
    }

    void onBackPressed(IBinder token, IRequestFinishCallback callback) throws Exception {
        Record r = find(token);
        if (mRecords.size() > 1 && r != mRecords.get(0) || r != null && r.far != null) {
            callback.requestFinish();
        } else {
            Desktop.minimize();
        }
    }

    // ---------------------------------------------------------------- questions
    int getTaskForActivity(IBinder token, boolean root) {
        return root && (mRecords.isEmpty() || mRecords.get(0).token != token) ? -1 : 1;
    }

    /** The app has one task, and that is its window. */
    List<IBinder> getAppTasks(String name) {
        List<IBinder> result = new ArrayList<>();
        if (!mRecords.isEmpty()) result.add(Services.make(android.app.IAppTask.class, new Task()).asBinder());
        return result;
    }

    android.graphics.Point getAppTaskThumbnailSize() {
        return new android.graphics.Point(192, 192);
    }

    private final class Task {
        ActivityManager.RecentTaskInfo getTaskInfo() {
            ActivityManager.RecentTaskInfo info = new ActivityManager.RecentTaskInfo();
            info.id = info.taskId = info.persistentId = 1;
            if (!mRecords.isEmpty()) info.baseIntent = new Intent(mRecords.get(0).intent);
            // As Task.fillTaskInfo does: it runs while it has a screen that does not finish, whether or not somebody sees it.
            for (Record r : mRecords) {
                if (r.finishing) continue;
                ComponentName name = new ComponentName(r.info.packageName, r.info.name);
                info.isRunning = true;
                info.isVisible |= !r.stopped;
                if (info.numActivities++ == 0) info.baseActivity = name;
                info.topActivity = name;
                info.topActivityInfo = r.info;
            }
            info.isVisibleRequested = info.isVisible;
            info.isFocused = info.isVisible && Windows.active();
            return info;
        }

        void finishAndRemoveTask() {
            Main.post(() -> {
                Record top = top();
                if (top != null) finishActivity(top.token, Activity.RESULT_CANCELED, null, Activity.FINISH_TASK_WITH_ACTIVITY);
            });
        }

        int startActivity(IBinder thread, String name, String tag, Intent intent, String type, Bundle options) {
            return start(top(), intent, type, null, null, -1);
        }
    }

    boolean isTopOfTask(IBinder token) {
        return top() != null && top().token == token;
    }

    boolean willActivityBeVisible(IBinder token) {
        Record r = find(token);
        return r != null && !r.stopped;
    }

    String getCallingPackage(IBinder token) {
        Record r = find(token);
        return r == null ? null : r.far != null ? r.far.app : r.caller == null ? null : r.caller.info.packageName;
    }

    ComponentName getCallingActivity(IBinder token) {
        Record r = find(token);
        if (r != null && r.far != null) return new ComponentName(r.far.app, r.far.app);  // (which of its screens it was, nobody said)
        return r == null || r.caller == null ? null : new ComponentName(r.caller.info.packageName, r.caller.info.name);
    }

    int getLaunchedFromUid(IBinder token) {
        Record r = find(token);
        return r != null && r.far != null ? Installed.user(r.far.app) : mPackages.mApp.uid;
    }

    String getLaunchedFromPackage(IBinder token) {
        Record r = find(token);
        return r != null && r.far != null ? r.far.app : mPackages.mPackage.packageName;
    }

    int getRequestedOrientation(IBinder token) {
        Record r = find(token);
        return r == null ? ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED : r.turn;
    }

    void setRequestedOrientation(IBinder token, int turn) {
        Record r = find(token);
        if (r == null || r.turn == turn) return;
        r.turn = turn;
        Main.post(this::turn);
    }

    private boolean mWide;  // the window is turned for a screen

    /** The screen in front wants something else, or it was not in front before. */
    private void turn() {
        Record top = top();
        if (top == null || !settle(top)) return;
        tellAll();
        Main.post(Windows::tellSize);
    }

    /**
     * A screen that wants to be wide gets it, as on a phone that turns.  One that wants to be narrow leaves the window as
     * the person made it.  A new screen is `r` before it is made: a phone makes it wide from the start, and an app may ask
     * for its size only once.  Says whether the size is another one now, which nobody has heard of yet.
     */
    private boolean settle(Record r) {
        int turn = r.turn, at = mRecords.indexOf(r);
        if (at < 0) at = mRecords.size();
        while (--at >= 0 && turn == ActivityInfo.SCREEN_ORIENTATION_BEHIND) turn = mRecords.get(at).turn;
        if (turn == ActivityInfo.SCREEN_ORIENTATION_LOCKED) return false;
        boolean wide = turn == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE || turn == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                || turn == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE || turn == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE;
        if (wide == mWide) return false;
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {  // (an app may open a screen from any thread, and the window belongs to one)
            Main.post(this::turn);
            return false;
        }
        mWide = wide;
        Main.step("the screen turns " + (wide ? "wide" : "back"));
        if (Desktop.there()) {
            int[] size = Desktop.turn(wide);
            return measure(size[0], size[1], size[2]);
        }
        return wide == Screen.sWidth < Screen.sHeight && measure(Screen.sHeight, Screen.sWidth, Screen.sDensity);
    }
}
