// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityManager;
import android.app.ActivityThread;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.appwidget.PendingHostUpdate;
import android.content.ComponentName;
import android.content.Context;
import android.content.IIntentSender;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageParser;
import android.content.pm.ParceledListSlice;
import android.content.res.TypedArray;
import android.content.res.XmlResourceParser;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.util.SizeF;
import android.widget.RemoteViews;

import com.android.internal.appwidget.IAppWidgetHost;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * IAppWidgetService: what apps show on the home screen.  On a phone the system has the list of them and the last look of
 * each, also while the app is closed.  Here the home screen has the list (ALL), and tells each app its part of it
 * ("widgets/list" in the folder of the app).  An app writes the look of a widget beside that; the home screen looks
 * there while the person sees it.  So nothing runs for a widget that does not change.
 *
 * What the person touches goes to the app, which is opened without a window for it (Door.java).  An intent for later is
 * an object of the process that made it, and that has ended by then; so the look has all that makes it again.
 */
@Kin.Shared
final class Widgets {
    /** What the home screen asks an app through its door. */
    static final int SAY = 0, CHOSEN = 1;
    /** And the word to a running app that others may call it from now on (as if it were a choice in Notices.chosen). */
    static final int OPEN = -5;

    private static final String HOME = "engine.home";
    private static final File ALL = new File("/data/system/widgets.txt");
    private static final int LOOK = 1000, MOST = 32 << 20;
    private static final long OFTENEST = 1_800_000;  // (MIN_UPDATE_PERIOD of AppWidgetServiceImpl)
    private static final int[] NOTHING = {};

    /** One that is on the home screen.  size: the least and the most width and height, in dp, as in its options. */
    private static final class Placed {
        int id, host;
        ComponentName provider;
        final int[] size = new int[4];
        String code = "";  // the version of the app that was told of it

        String app() {
            return provider.getPackageName();
        }

        File look() {
            return new File(folder(app()), id + ".look");
        }

        String line() {
            StringBuilder all = new StringBuilder().append(id).append('\t').append(host).append('\t').append(provider.flattenToString());
            for (int one : size) all.append('\t').append(one);
            return all.append('\t').append(code).toString();
        }

        static Placed of(String line) {
            String[] parts = line.split("\t", -1);
            Placed p = new Placed();
            p.id = Integer.parseInt(parts[0]);
            p.host = Integer.parseInt(parts[1]);
            p.provider = ComponentName.unflattenFromString(parts[2]);
            for (int i = 0; i < 4; i++) p.size[i] = Integer.parseInt(parts[3 + i]);
            p.code = parts[7];
            return p;
        }

        Bundle options() {
            Bundle all = new Bundle();
            all.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, size[0]);
            all.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, size[1]);
            all.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, size[2]);
            all.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, size[3]);
            all.putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN);
            all.putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, new ArrayList<>(List.of(new SizeF(size[0], size[1]))));
            return all;
        }

        void resize(Bundle options) {
            if (options == null) return;
            String[] names = {AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,
                    AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT};
            for (int i = 0; i < 4; i++) size[i] = options.getInt(names[i], size[i]);
        }
    }

    // (of the home screen)
    private final List<Placed> mAll = new ArrayList<>();
    private final Map<Integer, Placed> mNew = new HashMap<>();  // they have a number, and nothing else yet
    private final Map<Integer, Long> mSeen = new HashMap<>();
    private final Set<Integer> mAsked = new HashSet<>();  // whose app was asked for a look since this began
    private int mNext = 1, mHost;
    private boolean mRead;
    private IAppWidgetHost mListener;
    private Handler mLooks;

    private static String own() {
        return Packages.sThis.mPackage.packageName;
    }

    private static boolean home() {
        return own().equals(HOME);
    }

    private static File folder(String app) {
        return new File("/data/system/boxes/" + app + "/widgets");
    }

    private static List<String> lines(File file) {
        if (!file.exists()) return new ArrayList<>();
        try {
            return Files.readAllLines(file.toPath());
        } catch (IOException e) {
            System.err.println("engine: the list of widgets cannot be read: " + e);
            return new ArrayList<>();
        }
    }

    /** Those of this app, or for the home screen all. */
    private synchronized List<Placed> all() {
        if (!home()) return mine();
        if (!mRead) {
            mRead = true;
            for (String line : lines(ALL)) {
                if (line.startsWith("next ")) mNext = Integer.parseInt(line.substring(5));
                else mAll.add(Placed.of(line));
            }
        }
        return new ArrayList<>(mAll);
    }

    private static List<Placed> mine() {
        List<Placed> all = new ArrayList<>();
        for (String line : lines(new File(folder(own()), "list"))) all.add(Placed.of(line));
        return all;
    }

    /** Whether this app has something on the home screen, so that it is asked for it. */
    static boolean placed() {
        return !mine().isEmpty();
    }

    private Placed find(int id) {
        for (Placed p : all()) if (p.id == id) return p;
        return null;
    }

    // ---------------------------------------------------------------- the look of one, in a file
    /**
     * A parcel for a file can hold no objects of a process.  Where it has an intent for later there is an empty place, and
     * before the parcel stands what makes that intent again.
     */
    private static byte[] keep(RemoteViews views) throws IOException {
        Parcel whole = Parcel.obtain(), plain = Parcel.obtain();
        List<Integer> ends = new ArrayList<>();
        List<PendingIntent> intents = new ArrayList<>();
        PendingIntent.setOnMarshaledListener((intent, out, flags) -> {
            if (out != whole) return;
            ends.add(out.dataPosition());
            intents.add(intent);
        });
        boolean files = whole.pushAllowFds(false);
        try {
            views.writeToParcel(whole, 0);
            final int size = objectSize();
            int from = 0;
            for (int end : ends) {
                plain.appendFrom(whole, from, end - size - from);
                plain.writeStrongBinder(null);
                from = end;
            }
            plain.appendFrom(whole, from, whole.dataSize() - from);
            if (plain.hasBinders() || plain.hasFileDescriptors()) throw new IOException("it has an object that ends with this process");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeUTF(Build.FINGERPRINT);
            out.writeUTF(Packages.sThis.mApp.sourceDir);
            out.writeInt(ends.size());
            for (int i = 0; i < ends.size(); i++) {
                byte[] kept = Broadcasts.sThis.keep(intents.get(i));
                if (kept == null) System.err.println("engine: a place of a widget opens something that ends with this process");
                out.writeInt(ends.get(i) - size);
                out.writeInt(kept == null ? -1 : kept.length);
                if (kept != null) out.write(kept);
            }
            byte[] all = plain.marshall();
            out.writeInt(all.length);
            out.write(all);
            return bytes.toByteArray();
        } finally {
            whole.restoreAllowFds(files);
            PendingIntent.setOnMarshaledListener(null);
            whole.recycle();
            plain.recycle();
        }
    }

    /** How much of a parcel an object takes, which is the same for none. */
    private static int objectSize() {
        Parcel one = Parcel.obtain();
        try {
            one.writeStrongBinder(new Binder());
            int size = one.dataPosition();
            one.writeStrongBinder(null);
            if (one.dataPosition() != 2 * size) throw new IllegalStateException("an empty place is not as long as an object");
            return size;
        } finally {
            one.recycle();
        }
    }

    /** What an app wrote, with objects of this process in it.  Null: nothing, or it is of another version of the app or of Android. */
    private static RemoteViews read(Placed p, String code, Function<byte[], IBinder> object) {
        File file = p.look();
        if (!file.exists() || file.length() > MOST) return null;
        Parcel in = Parcel.obtain();
        try (DataInputStream all = new DataInputStream(new java.io.ByteArrayInputStream(Files.readAllBytes(file.toPath())))) {
            if (!all.readUTF().equals(Build.FINGERPRINT) || !all.readUTF().equals(code)) return null;
            final int count = all.readInt();
            if (count < 0 || count > 10_000) throw new IOException(count + " intents");
            int[] places = new int[count];
            byte[][] kept = new byte[count][];
            for (int i = 0; i < count; i++) {
                places[i] = all.readInt();
                kept[i] = bytes(all, all.readInt());
            }
            byte[] plain = bytes(all, all.readInt());
            if (plain == null) throw new IOException("nothing");
            in.unmarshall(plain, 0, plain.length);
            final int size = objectSize();
            int least = 0;
            for (int i = 0; i < count; i++) {
                if (places[i] < least || places[i] % 4 != 0 || places[i] > plain.length - size) throw new IOException("no place " + places[i]);
                least = places[i] + size;
                in.setDataPosition(places[i]);
                in.writeStrongBinder(object.apply(kept[i]));
            }
            in.setDataPosition(0);
            return (RemoteViews) RemoteViews.CREATOR.createFromParcel(in);
        } catch (IOException | RuntimeException e) {  // (an app can write anything there)
            System.err.println("engine: the look of a widget of " + p.app() + " cannot be read: " + e);
            return null;
        } finally {
            in.recycle();
        }
    }

    private static byte[] bytes(DataInputStream in, int size) throws IOException {
        if (size < 0) return null;
        if (size > in.available()) throw new IOException(size + " bytes");
        byte[] all = new byte[size];
        in.readFully(all);
        return all;
    }

    private RemoteViews look(Placed p) {
        if (home()) {
            Installed there = Installed.get(p.app());
            return there == null ? null : read(p, there.app.sourceDir, kept -> new Stand(p, null, kept));
        }
        return read(p, Packages.sThis.mApp.sourceDir, kept -> {
            PendingIntent again = kept == null ? null : Broadcasts.sThis.restore(kept);
            return again == null ? null : again.getTarget().asBinder();
        });
    }

    private synchronized void show(Placed p, RemoteViews views) {
        if (home()) throw new SecurityException("the home screen shows what apps have");
        try {
            if (views == null) Files.deleteIfExists(p.look().toPath());
            else Durable.write(p.look(), keep(views));
            Main.step("widget " + p.id + " has a new look");
        } catch (IOException e) {
            System.err.println("engine: widget " + p.id + " keeps its old look: " + e);
        }
    }

    // ---------------------------------------------------------------- what the person touches
    /** Stands on the home screen for something that an app opens. */
    static final class Stand extends Binder {
        private final Placed mPlaced;
        private final ComponentName mSetup;
        private final byte[] mKept;

        Stand(Placed p, ComponentName setup, byte[] kept) {
            mPlaced = p;
            mSetup = setup;
            mKept = kept;
        }

        int open(Intent more, Accounts.Result result) {
            if (mSetup != null) {
                Door.screen(mPlaced.app(), new Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setComponent(mSetup)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, mPlaced.id), null, result);
            } else if (mKept != null) {
                ask(mPlaced.app(), CHOSEN, more, mKept);
            } else {
                return ActivityManager.START_CANCELED;
            }
            return ActivityManager.START_SUCCESS;
        }
    }

    private static void ask(String app, int what, Intent intent, byte[] kept) {
        // (One that is open may have had nothing on the home screen until now.)
        if (Shell.running(app)) Shell.notice(app, 0, OPEN);
        Door.widget(app, what, intent, kept);
    }

    private static void say(Placed p, String action, Bundle more) {
        Intent intent = new Intent(action).setComponent(p.provider).addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        ask(p.app(), SAY, more == null ? intent : intent.putExtras(more), null);
    }

    private void sayUpdate(Placed p) {
        synchronized (this) {
            mAsked.add(p.id);
        }
        Bundle more = new Bundle();
        more.putIntArray(AppWidgetManager.EXTRA_APPWIDGET_IDS, new int[] {p.id});
        say(p, AppWidgetManager.ACTION_APPWIDGET_UPDATE, more);
    }

    // ---------------------------------------------------------------- in the app
    /** The home screen says something to this app, or the person touched one of its widgets. */
    static int asked(String by, int what, Intent intent, byte[] kept) throws Exception {
        if (!by.equals(HOME)) throw new SecurityException(by + " has no widgets");
        Activities.given();
        if (what == CHOSEN) {
            PendingIntent chosen = Broadcasts.sThis.restore(kept);
            Main.step("the person touched a widget");
            Main.post(() -> {
                Activities.given();
                try {
                    Broadcasts.sThis.touched((android.content.IIntentSender) chosen.getTarget(), intent);
                } catch (Exception e) {
                    System.err.println("engine: a widget opens nothing: " + e);
                }
            });
            return 0;
        }
        if (intent.getComponent() == null || !intent.getComponent().getPackageName().equals(own())) throw new SecurityException("not for " + own());
        Main.step("widget: " + intent.getAction());
        repeat();
        if (AppWidgetManager.ACTION_APPWIDGET_UPDATE.equals(intent.getAction())) placed(intent);
        Broadcasts.sThis.hear(null, intent, null);
        return 0;
    }

    /** Which of its widgets this app offered to the person, and what wants to hear of a yes. */
    private static final Map<ComponentName, IntentSender> sOffered = new HashMap<>();

    boolean isRequestPinAppWidgetSupported(String app) {
        return true;
    }

    /** The app offers a widget: the home screen comes and asks the person.  True says only that it asks. */
    boolean requestPinAppWidget(String app, ComponentName provider, Bundle more, IntentSender after) {
        if (!own().equals(provider.getPackageName())) throw new SecurityException(own() + " has no " + provider);
        if (info(provider) == null) throw new IllegalArgumentException("No such widget: " + provider);
        android.app.Activity front = Activities.front();
        if (front == null) throw new IllegalStateException("Calling application must have a foreground activity or a foreground service");
        synchronized (sOffered) {
            sOffered.put(provider, after);
        }
        Main.post(() -> front.startActivity(new Intent("engine.WIDGET").setClassName(HOME, HOME + ".HomeActivity")
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider.flattenToString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        return true;
    }

    /** A widget is new on the home screen: maybe one that the app offered. */
    private static void placed(Intent intent) {
        IntentSender after;
        synchronized (sOffered) {
            after = sOffered.remove(intent.getComponent());
        }
        if (after == null) return;
        try {
            after.sendIntent(ActivityThread.currentApplication(), 0, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,
                    intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)[0]), null, null);
        } catch (Exception e) {
            System.err.println("engine: nobody waits for the widget: " + e);
        }
    }

    /** An app can want to be asked for a new look again and again (updatePeriodMillis). */
    private static void repeat() {
        Map<ComponentName, List<Integer>> all = new HashMap<>();
        for (Placed p : mine()) all.computeIfAbsent(p.provider, k -> new ArrayList<>()).add(p.id);
        for (AppWidgetProviderInfo info : infos(Installed.get(own()))) {
            int[] ids = all.getOrDefault(info.provider, List.of()).stream().mapToInt(Integer::intValue).toArray();
            Intent asks = new Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(info.provider)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids);
            if (info.updatePeriodMillis <= 0) continue;
            PendingIntent later = new PendingIntent(Broadcasts.sThis.getIntentSenderWithFeature(ActivityManager.INTENT_SENDER_BROADCAST, own(), null,
                    null, null, 0, new Intent[] {asks}, null, PendingIntent.FLAG_UPDATE_CURRENT, null, 0));
            Alarms.repeat(later, ids.length == 0 ? 0 : Math.max(OFTENEST, info.updatePeriodMillis));
        }
    }

    /** Whether the home screen may open this screen, where the person chooses what a widget shows.  (On a phone the system opens it.) */
    static boolean configures(String by, Intent intent) {
        if (!by.equals(HOME) || !AppWidgetManager.ACTION_APPWIDGET_CONFIGURE.equals(intent.getAction())) return false;
        for (AppWidgetProviderInfo info : infos(Installed.get(own()))) {
            if (info.configure != null && info.configure.equals(intent.getComponent())) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- which ones an app has
    private static List<AppWidgetProviderInfo> infos(Installed app) {
        List<AppWidgetProviderInfo> all = new ArrayList<>();
        if (app == null) return all;
        for (PackageParser.Activity a : (List<PackageParser.Activity>) app.pkg.receivers) {
            int file = a.metaData == null ? 0 : a.metaData.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER);
            if (file == 0 || !a.info.enabled) continue;
            AppWidgetProviderInfo info = info(app, a, file);
            if (info != null) all.add(info);
        }
        return all;
    }

    private static AppWidgetProviderInfo info(Installed app, PackageParser.Activity a, int file) {
        String name = app.app.packageName;
        Context own = ActivityThread.currentApplication();
        if (own == null) own = ActivityThread.currentActivityThread().getSystemContext();
        try {
            Context of = own.createPackageContext(name, 0);
            try (XmlResourceParser in = of.getResources().getXml(file)) {
                int what = in.next();
                while (what != XmlPullParser.START_TAG && what != XmlPullParser.END_DOCUMENT) what = in.next();
                if (!"appwidget-provider".equals(in.getName())) throw new IOException("it has no appwidget-provider");
                AppWidgetProviderInfo info = new AppWidgetProviderInfo();
                info.provider = a.getComponentName();
                info.providerInfo = a.info;
                info.label = String.valueOf(a.info.loadLabel(own.getPackageManager()));
                info.icon = a.info.getIconResource();
                Function<Integer, TypedArray> get = attribute -> of.getResources().obtainAttributes(in, new int[] {attribute});
                info.minWidth = size(get, android.R.attr.minWidth);
                info.minHeight = size(get, android.R.attr.minHeight);
                info.minResizeWidth = size(get, android.R.attr.minResizeWidth);
                info.minResizeHeight = size(get, android.R.attr.minResizeHeight);
                info.maxResizeWidth = size(get, android.R.attr.maxResizeWidth);
                info.maxResizeHeight = size(get, android.R.attr.maxResizeHeight);
                info.targetCellWidth = number(get, android.R.attr.targetCellWidth, 0);
                info.targetCellHeight = number(get, android.R.attr.targetCellHeight, 0);
                info.updatePeriodMillis = number(get, android.R.attr.updatePeriodMillis, 0);
                info.initialLayout = resource(get, android.R.attr.initialLayout);
                info.initialKeyguardLayout = resource(get, android.R.attr.initialKeyguardLayout);
                info.previewImage = resource(get, android.R.attr.previewImage);
                info.previewLayout = resource(get, android.R.attr.previewLayout);
                info.autoAdvanceViewId = resource(get, android.R.attr.autoAdvanceViewId);
                info.descriptionRes = resource(get, android.R.attr.description);
                info.resizeMode = number(get, android.R.attr.resizeMode, AppWidgetProviderInfo.RESIZE_NONE);
                info.widgetCategory = number(get, android.R.attr.widgetCategory, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN);
                info.widgetFeatures = number(get, android.R.attr.widgetFeatures, 0);
                TypedArray setup = get.apply(android.R.attr.configure);
                String screen = setup.getString(0);
                setup.recycle();
                if (screen != null) info.configure = new ComponentName(name, screen.startsWith(".") ? name + screen : screen);
                return info;
            }
        } catch (Exception e) {  // (an app can have anything there)
            System.err.println("engine: a widget of " + name + " cannot be read: " + e);
            return null;
        }
    }

    /** As it is in the file: AppWidgetManager makes pixels of it, by the screen of who asks. */
    private static int size(Function<Integer, TypedArray> get, int attribute) {
        TypedArray one = get.apply(attribute);
        android.util.TypedValue value = one.peekValue(0);
        int size = value == null ? 0 : value.data;
        one.recycle();
        return size;
    }

    private static int number(Function<Integer, TypedArray> get, int attribute, int none) {
        TypedArray one = get.apply(attribute);
        int number = one.getInt(0, none);
        one.recycle();
        return number;
    }

    private static int resource(Function<Integer, TypedArray> get, int attribute) {
        TypedArray one = get.apply(attribute);
        int number = one.getResourceId(0, 0);
        one.recycle();
        return number;
    }

    ParceledListSlice getInstalledProvidersForProfile(int category, int profile, String app) {
        List<AppWidgetProviderInfo> all = new ArrayList<>();
        for (Installed one : app == null ? Installed.all() : java.util.Collections.singletonList(Installed.get(app))) {
            for (AppWidgetProviderInfo info : infos(one)) if ((info.widgetCategory & category) != 0) all.add(info);
        }
        return new ParceledListSlice(all);
    }

    private static AppWidgetProviderInfo info(ComponentName provider) {
        for (AppWidgetProviderInfo info : infos(Installed.get(provider.getPackageName()))) if (info.provider.equals(provider)) return info;
        return null;
    }

    // ---------------------------------------------------------------- what an app asks
    int[] getAppWidgetIds(ComponentName provider) {
        return all().stream().filter(p -> p.provider.equals(provider)).mapToInt(p -> p.id).toArray();
    }

    AppWidgetProviderInfo getAppWidgetInfo(String app, int id) {
        Placed p = find(id);
        return p == null ? null : info(p.provider);
    }

    Bundle getAppWidgetOptions(String app, int id) {
        Placed p = find(id);
        return p == null ? Bundle.EMPTY : p.options();
    }

    RemoteViews getAppWidgetViews(String app, int id) {
        Placed p = find(id);
        return p == null ? null : look(p);
    }

    void updateAppWidgetIds(String app, int[] ids, RemoteViews views) {
        for (int id : ids == null ? NOTHING : ids) {
            Placed p = find(id);
            if (p != null) show(p, views);
        }
    }

    void updateAppWidgetProvider(ComponentName provider, RemoteViews views) {
        updateAppWidgetIds(null, getAppWidgetIds(provider), views);
    }

    synchronized void partiallyUpdateAppWidgetIds(String app, int[] ids, RemoteViews views) {
        for (int id : ids == null ? NOTHING : ids) {
            Placed p = find(id);
            RemoteViews now = p == null ? null : look(p);
            if (now == null) continue;  // (as on a phone: a part of nothing is nothing)
            now.mergeRemoteViews(views);
            show(p, now);
        }
    }

    int getMaxBitmapMemory() {
        return 6 * Screen.sWidth * Screen.sHeight;  // (one and a half screens)
    }

    boolean isBoundWidgetPackage(String app, int user) {
        return !all().isEmpty();
    }

    // ---------------------------------------------------------------- what the home screen asks
    private static void onlyHome() {
        if (!home()) throw new SecurityException(own() + " is no home screen");
    }

    boolean hasBindAppWidgetPermission(String app, int user) {
        return home();
    }

    synchronized int allocateAppWidgetId(String app, int host) {
        if (!home()) return AppWidgetManager.INVALID_APPWIDGET_ID;
        all();
        Placed p = new Placed();
        p.id = mNext++;
        p.host = host;
        mNew.put(p.id, p);
        save(null);
        return p.id;
    }

    boolean bindAppWidgetId(String app, int id, int profile, ComponentName provider, Bundle options) {
        if (!home()) return false;
        AppWidgetProviderInfo info = info(provider);
        if (info == null) return false;
        boolean first;
        Placed p;
        synchronized (this) {
            p = mNew.remove(id);
            if (p == null) return false;
            first = getAppWidgetIds(provider).length == 0;
            p.provider = provider;
            p.code = info.providerInfo.applicationInfo.sourceDir;
            p.resize(options);
            mAll.add(p);
            save(p.app());
        }
        if (first) say(p, AppWidgetManager.ACTION_APPWIDGET_ENABLED, null);
        sayUpdate(p);
        return true;
    }

    void updateAppWidgetOptions(String app, int id, Bundle options) {
        if (!home()) return;  // (only who shows it knows how large it is)
        Placed p;
        synchronized (this) {
            p = find(id);
            if (p == null) return;
            String before = p.line();
            p.resize(options);
            if (p.line().equals(before)) return;
            save(p.app());
        }
        Bundle more = new Bundle();
        more.putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        more.putBundle(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, p.options());
        say(p, AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED, more);
    }

    void deleteAppWidgetId(String app, int id) {
        onlyHome();
        Placed p = find(id);
        synchronized (this) {
            mNew.remove(id);
        }
        if (p == null) return;
        drop(p);
        Bundle more = new Bundle();
        more.putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        say(p, AppWidgetManager.ACTION_APPWIDGET_DELETED, more);
        if (getAppWidgetIds(p.provider).length == 0) say(p, AppWidgetManager.ACTION_APPWIDGET_DISABLED, null);
    }

    void deleteHost(String app, int host) {
        for (int id : getAppWidgetIdsForHost(app, host)) deleteAppWidgetId(app, id);
    }

    private synchronized void drop(Placed p) {
        mAll.remove(p);
        mSeen.remove(p.id);
        if (Installed.get(p.app()) != null) {
            save(p.app());
            if (!p.look().delete() && p.look().exists()) System.err.println("engine: " + p.look() + " stays");
        } else {
            save(null);
        }
    }

    int[] getAppWidgetIdsForHost(String app, int host) {
        if (!home()) return NOTHING;
        return all().stream().filter(p -> p.host == host).mapToInt(p -> p.id).toArray();
    }

    /** The whole list, and for one app its part. */
    private void save(String app) {
        List<String> lines = new ArrayList<>(List.of("next " + mNext)), part = new ArrayList<>();
        for (Placed p : mAll) {
            lines.add(p.line());
            if (p.app().equals(app)) part.add(p.line());
        }
        try {
            if (app != null) {
                folder(app).mkdirs();
                Durable.write(new File(folder(app), "list"), part);
            }
            Durable.write(ALL, lines);
        } catch (IOException e) {
            throw new IllegalStateException("the list of widgets is not kept", e);
        }
    }

    IntentSender createAppWidgetConfigIntentSender(String app, int id, int flags) {
        onlyHome();
        Placed p = find(id);
        AppWidgetProviderInfo info = p == null ? null : info(p.provider);
        return info == null || info.configure == null ? null
                : new IntentSender(IIntentSender.Stub.asInterface(new Stand(p, info.configure, null)));
    }

    ParceledListSlice startListening(IAppWidgetHost listener, String app, int host, int[] ids) {
        if (home()) synchronized (this) {
            mListener = listener;
            mHost = host;
            mSeen.clear();
            if (mLooks == null) {
                HandlerThread thread = new HandlerThread("engine widgets");
                thread.start();
                mLooks = new Handler(thread.getLooper());
            }
            mLooks.removeCallbacksAndMessages(null);
            mLooks.post(this::watch);
        }
        return new ParceledListSlice(new ArrayList<PendingHostUpdate>());  // (they come in a moment)
    }

    synchronized void stopListening(String app, int host) {
        mListener = null;
        if (mLooks != null) mLooks.removeCallbacksAndMessages(null);
    }

    /** Looks what changed, as long as the person sees the home screen. */
    private void watch() {
        IAppWidgetHost listener;
        synchronized (this) {
            listener = mListener;
        }
        if (listener == null) return;
        for (Placed p : all()) {
            if (p.host != mHost) continue;
            try {
                watch(p, listener);
            } catch (Exception e) {  // (RemoteException, which the classes to compile with do not say)
                System.err.println("engine: widget " + p.id + " is not shown: " + e);
            }
        }
        synchronized (this) {
            if (mListener != null && !mLooks.hasCallbacks(mWatch)) mLooks.postDelayed(mWatch, LOOK);
        }
    }

    private final Runnable mWatch = this::watch;

    private void watch(Placed p, IAppWidgetHost listener) throws Exception {
        Installed there = Installed.get(p.app());
        if (there == null) {
            drop(p);
            listener.appWidgetRemoved(p.id);
            return;
        }
        File file = p.look();
        final long stamp = file.lastModified() * 31 + file.length();
        final Long seen = mSeen.put(p.id, stamp);
        final boolean other = !there.app.sourceDir.equals(p.code);
        if (seen != null && seen == stamp && !other) return;
        RemoteViews look = look(p);
        final boolean asked;
        synchronized (this) {
            asked = mAsked.contains(p.id);
            if (other) {
                p.code = there.app.sourceDir;
                save(p.app());
            }
        }
        if (look != null) listener.updateAppWidget(p.id, look);
        else if (other || !asked) sayUpdate(p);  // it was drawn by another version of the app or of Android, or never
    }
}
