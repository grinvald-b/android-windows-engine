// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityThread;
import android.app.IWallpaperManagerCallback;
import android.app.WallpaperColors;
import android.app.WallpaperInfo;
import android.app.WallpaperManager;
import android.app.wallpaper.WallpaperDescription;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.service.wallpaper.IWallpaperConnection;
import android.service.wallpaper.IWallpaperEngine;
import android.service.wallpaper.IWallpaperService;
import android.service.wallpaper.WallpaperService;
import android.util.SparseArray;
import android.view.Display;
import android.view.MotionEvent;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * IWallpaperManager.  The home screen has one wallpaper: colours, a picture (also one that an app gives, WallpaperManager),
 * or an app that draws it (WallpaperService).  What it is, home/Wallpaper.java keeps in the settings (KEPT).
 *
 * An app that draws it runs in its own process and box as always, without a window.  Its engine gets a window of the kind
 * of a wallpaper, whose picture goes into a file in its box, two pictures by turns (Frames).  The home screen has windows
 * with FLAG_SHOW_WALLPAPER, and Windows.compose() puts the last picture under them.  While nobody sees the home screen, the
 * wallpaper is told so, and draws nothing.
 */
final class Walls {
    static final String HOME = "engine.home", KEPT = "engine_wall";
    // What the home screen says to the app that draws (asked()), and what an app says to the home screen.
    private static final int SHOW = 1, SEEN = 2, END = 3, PICTURE = 4;
    private static final int EVERY = 33;  // milliseconds from a picture to the next one
    private static final String NEW_PICTURE = "wallpaper.new", CROP = "crop", APP = "app";

    private static String own() {
        return Packages.sThis.mPackage.packageName;
    }

    /** What draws the wallpaper, or null if it is a picture or colours.  (l, the colour, and a component.) */
    private static ComponentName chosen() {
        String kept = Store.get("global", KEPT);
        if (kept == null || !kept.startsWith("l")) return null;
        ComponentName name = ComponentName.unflattenFromString(kept.substring(kept.indexOf(' ') + 1));
        return name == null || service(name) == null ? null : name;
    }

    /** The part of an app that draws wallpapers, if only the system may bind it, as Android wants it. */
    private static PackageParser.Service service(ComponentName name) {
        Installed app = Installed.get(name.getPackageName());
        if (app != null) for (PackageParser.Service one : (java.util.List<PackageParser.Service>) app.pkg.services) {
            if (one.getComponentName().equals(name) && "android.permission.BIND_WALLPAPER".equals(one.info.permission)) return one;
        }
        return null;
    }

    // ---------------------------------------------------------------- IWallpaperManager: what there is
    int getWidthHint(int display) {
        return Screen.sWidth;
    }

    int getHeightHint(int display) {
        return Screen.sHeight;
    }

    boolean isWallpaperSupported(String app) {
        return true;
    }

    boolean isSetWallpaperAllowed(String app) {
        return true;
    }

    boolean hasNamedWallpaper(String name) {
        return false;
    }

    boolean isStaticWallpaper(int which) {
        return chosen() == null;
    }

    WallpaperInfo getWallpaperInfo(int user) throws Exception {
        ComponentName name = chosen();
        return name == null ? null : info(name);
    }

    /** There is no lock screen, so none of its own. */
    WallpaperInfo getWallpaperInfoWithFlags(int which, int user) throws Exception {
        return (which & WallpaperManager.FLAG_SYSTEM) == 0 ? null : getWallpaperInfo(user);
    }

    private static WallpaperInfo info(ComponentName name) throws Exception {
        Intent intent = new Intent(WallpaperService.SERVICE_INTERFACE).setComponent(name);
        ResolveInfo found = Packages.sThis.first(Packages.SERVICE, intent, null, PackageManager.GET_META_DATA);
        return found == null ? null : new WallpaperInfo(ActivityThread.currentApplication(), found);
    }

    /** The colours of the phone go by one colour of the wallpaper (home/Tones.java), and that is what an app may know. */
    WallpaperColors getWallpaperColors(int which, int user, int display) {
        String kept = Store.get("global", KEPT);
        if (kept == null || (which & WallpaperManager.FLAG_SYSTEM) == 0) return null;
        java.util.regex.Matcher hue = java.util.regex.Pattern.compile("[pl]?(\\d{1,3})\\b.*").matcher(kept);
        return hue.matches() ? new WallpaperColors(Color.valueOf(Color.HSVToColor(new float[] {Integer.parseInt(hue.group(1)) % 360, 0.6f, 0.85f})), null, null) : null;
    }

    // ---------------------------------------------------------------- an app gives a picture
    /** Null means that nothing was set (WallpaperManager returns 0 then): one for the lock screen alone, which there is not. */
    ParcelFileDescriptor setWallpaper(String name, String app, WallpaperDescription about, boolean backup, Bundle result, int which,
            IWallpaperManagerCallback done, int user) throws IOException {
        if (Permissions.check("android.permission.SET_WALLPAPER") != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException(own() + " needs android.permission.SET_WALLPAPER");
        }
        if ((which & WallpaperManager.FLAG_SYSTEM) == 0) return null;
        SparseArray crops = about == null ? null : about.getCropHints();
        Rect crop = crops == null || crops.size() == 0 ? null : (Rect) crops.valueAt(0);
        result.putInt(WallpaperManager.EXTRA_NEW_WALLPAPER_ID, (int) (SystemClock.elapsedRealtime() & 0x3fffffff) + 1);
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        new Thread(() -> {
            try {
                take(pipe[0], crop);
            } catch (Exception e) {
                System.err.println("engine: the wallpaper of " + own() + " is not taken: " + e);
            } finally {
                try {
                    done.onWallpaperChanged();  // (the app waits for that)
                } catch (Exception e) {
                    System.err.println("engine: the app does not hear of its wallpaper: " + e);
                }
            }
        }, "engine wallpaper").start();
        return pipe[1];
    }

    private static void take(ParcelFileDescriptor from, Rect crop) throws Exception {
        File file = Shell.own(NEW_PICTURE), part = Shell.own(NEW_PICTURE + Durable.PART);
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(from); OutputStream out = Files.newOutputStream(part.toPath())) {
            in.transferTo(out);
        }
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Door.wall(HOME, PICTURE, crop == null ? new int[0] : new int[] {crop.left, crop.top, crop.right, crop.bottom}, null, null);
    }

    // ---------------------------------------------------------------- the home screen: which one there is
    /** Only the home screen chooses: the person sees the wallpaper there first, and says yes. */
    void setWallpaperComponentChecked(WallpaperDescription about, String app, int which, int user) {
        throw new SecurityException(own() + " needs android.permission.SET_WALLPAPER_COMPONENT");
    }

    /** The home screen does that.  look: the person only looks at it, or (null) does not any more. */
    static void choose(ComponentName name, boolean look) {
        if (!own().equals(HOME)) throw new SecurityException(own() + " is not the home screen");
        if (!look && name == null) throw new IllegalArgumentException("no wallpaper");
        if (name != null && service(name) == null) throw new SecurityException(name + " is no wallpaper");
        synchronized (Walls.class) {
            if (look) {
                sLook = name;
            } else {
                String kept = String.valueOf(Store.get("global", KEPT));
                String hue = kept.replaceAll("^[pl]?(\\d{1,3})?.*", "$1");
                Store.set("global", KEPT, "l" + hue + " " + name.flattenToString());
            }
        }
        look();
    }

    private static ComponentName sLook;  // only to look at
    private static boolean sBehind;  // a window that is seen has the wallpaper under it
    private static Shown sShown;

    /** One that this process shows. */
    private static final class Shown {
        final ComponentName name;
        final int width, height, density;
        final boolean preview;
        final IBinder own = new Binder();  // (its end is that of the home screen)
        final java.util.ArrayDeque<Long> ends = new java.util.ArrayDeque<>();
        Frames frames;
        Bitmap picture;
        int number;
        boolean seen, touching;

        Shown(ComponentName name, boolean preview) {
            this.name = name;
            this.preview = preview;
            width = Screen.sWidth;
            height = Screen.sHeight;
            density = Screen.sDensity;
        }

        boolean is(ComponentName wanted, boolean look) {
            return name.equals(wanted) && preview == look && width == Screen.sWidth && height == Screen.sHeight && density == Screen.sDensity;
        }

        void say(int what) {
            Door.wall(name.getPackageName(), what, new int[] {width, height, density, preview ? 1 : 0, seen ? 1 : 0}, name.getClassName(), own);
        }

        void begin() {
            say(SHOW);
            Main.handler().postDelayed(sNext, EVERY);
        }
    }

    /** The windows changed, or the choice of the person. */
    static void look(boolean behind) {
        if (sBehind == behind && sShown == null) return;
        sBehind = behind;
        look();
    }

    private static synchronized void look() {
        if (!own().equals(HOME)) return;
        ComponentName wanted = sLook != null ? sLook : chosen();
        boolean seen = sBehind && Windows.active();
        Bitmap before = null;
        if (sShown != null && !sShown.is(wanted, sLook != null)) {
            if (sShown.name.equals(wanted)) before = sShown.picture;  // (only the size is another one)
            sShown.say(END);
            sShown = null;
        }
        if (wanted == null || sShown == null && !seen) return;
        if (sShown == null) {
            sShown = new Shown(wanted, sLook != null);
            sShown.picture = before;
            sShown.seen = true;
            sShown.begin();
        } else if (sShown.seen != seen) {
            sShown.seen = seen;
            sShown.say(SEEN);
            if (seen) Main.handler().post(sNext);
        }
    }

    /** The app that draws has ended.  As on a phone it is opened again, unless it does nothing but end. */
    static void ended(String app) {
        synchronized (Walls.class) {
            Shown shown = sShown;
            if (shown == null || !shown.name.getPackageName().equals(app)) return;
            long now = SystemClock.uptimeMillis();
            shown.ends.removeIf(then -> now - then > 60_000);
            shown.ends.add(now);
            shown.frames = null;
            if (shown.ends.size() > 3) {
                System.err.println("engine: the wallpaper " + shown.name + " ends again and again");
                return;
            }
        }
        Main.handler().postDelayed(() -> {
            synchronized (Walls.class) {
                if (sShown != null && sShown.name.getPackageName().equals(app)) sShown.say(SHOW);
            }
        }, 1000);
    }

    private static final Runnable sNext = Walls::next;

    /** Looks for a new picture, while the home screen is seen. */
    private static void next() {
        Main.handler().removeCallbacks(sNext);
        boolean drawn;
        synchronized (Walls.class) {
            if (sShown == null || !sShown.seen) return;
            Main.handler().postDelayed(sNext, EVERY);
            drawn = arrived(sShown);
        }
        if (drawn) Windows.compose();
    }

    private static boolean arrived(Shown shown) {
        try {
            if (shown.frames == null) {
                File file = Frames.file(shown.name.getPackageName(), shown.width, shown.height);
                if (!file.exists()) return false;
                shown.frames = new Frames(file, shown.width, shown.height, false);
            }
            int number = shown.frames.number();
            if (number == shown.number || number == 0) return false;
            // (Another object each time: a picture that is being drawn does not change.)
            Bitmap picture = Bitmap.createBitmap(shown.width, shown.height, Bitmap.Config.ARGB_8888);
            shown.frames.read(number, picture);
            if (shown.number == 0) Main.step("the first picture of the wallpaper " + shown.name.flattenToShortString());
            shown.number = number;
            shown.picture = picture;
            return true;
        } catch (Exception e) {
            System.err.println("engine: no picture of the wallpaper " + shown.name + ": " + e);
            shown.seen = false;
            return false;
        }
    }

    /** Under the first window that wants it. */
    static void draw(Canvas canvas) {
        Bitmap picture;
        synchronized (Walls.class) {
            picture = sShown == null ? null : sShown.picture;
        }
        if (picture != null) canvas.drawBitmap(picture, null, new RectF(0, 0, Screen.sWidth, Screen.sHeight), new Paint(Paint.FILTER_BITMAP_FLAG));
    }

    /** The person touches a window that shows it.  (Of the moves, only as many as it can take.) */
    static void touched(MotionEvent event) {
        Shown shown;
        synchronized (Walls.class) {
            shown = sShown;
            if (shown == null || !shown.seen) return;
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE && shown.touching) return;
            shown.touching = true;
        }
        Door.touch(shown.name.getPackageName(), MotionEvent.obtain(event), () -> {
            synchronized (Walls.class) {
                shown.touching = false;
            }
        });
    }

    // ---------------------------------------------------------------- what another app says
    static int asked(String by, int what, int[] numbers, String part, IBinder home) throws Exception {
        Activities.given();
        if (what == PICTURE) {
            if (!own().equals(HOME)) throw new SecurityException(own() + " has no wallpaper");
            if (Permissions.check(by, "android.permission.SET_WALLPAPER") != PackageManager.PERMISSION_GRANTED) {
                throw new SecurityException(by + " needs android.permission.SET_WALLPAPER");
            }
            Main.step(by + " gives a wallpaper");
            Intent intent = new Intent().setClassName(HOME, HOME + ".NewWallpaper").putExtra(APP, by);
            if (numbers.length == 4) intent.putExtra(CROP, new Rect(numbers[0], numbers[1], numbers[2], numbers[3]));
            Main.post(() -> ActivityThread.currentApplication().sendBroadcast(intent));
            return 0;
        }
        if (!by.equals(HOME)) throw new SecurityException(by + " is not the home screen");
        ComponentName name = new ComponentName(own(), part);
        if (what == SHOW && service(name) == null) throw new SecurityException(name + " is no wallpaper");
        Main.post(() -> {
            if (what == SHOW) {
                if (sHost != null) sHost.end();
                Host host = new Host(name, numbers, home);
                sHost = host;
                host.begin();
            } else if (sHost != null && sHost.name.equals(name)) {
                if (what == END) {
                    sHost.end();
                    sHost = null;
                } else {
                    sHost.see(numbers[4] != 0);
                }
            }
        });
        return 0;
    }

    static int touchedBy(String by, MotionEvent event) {
        if (!by.equals(HOME)) throw new SecurityException(by + " is not the home screen");
        Main.post(() -> {
            if (sHost != null) sHost.touch(event);
        });
        return 0;
    }

    // ---------------------------------------------------------------- the app that draws
    private static volatile Host sHost;  // (changed on the main thread)

    /** Whether this app draws the wallpaper now. */
    static boolean draws() {
        return sHost != null;
    }

    /** Binds a WallpaperService of this app and gives its engine a window, as WallpaperManagerService does. */
    private static final class Host extends android.app.IServiceConnection.Stub {
        final ComponentName name;
        private final int mWidth, mHeight, mDensity;
        private final boolean mPreview;
        private final IBinder mHome, mToken = new Binder();
        private IWallpaperService mService;
        private IWallpaperEngine mEngine;
        private boolean mSeen, mEnded;

        Host(ComponentName name, int[] numbers, IBinder home) {
            this.name = name;
            mWidth = numbers[0];
            mHeight = numbers[1];
            mDensity = numbers[2];
            mPreview = numbers[3] != 0;
            mSeen = numbers[4] != 0;
            mHome = home;
        }

        void begin() {
            try {
                Frames.make(mWidth, mHeight);
                // Without a window of its own, the app has the screen of the home screen.
                if (!Desktop.there()) Activities.sThis.resize(mWidth, mHeight, mDensity);
                mHome.linkToDeath(() -> Main.post(this::end), 0);
                Workers.sThis.bindFrom(new Intent(WallpaperService.SERVICE_INTERFACE).setComponent(name), null, this, android.content.Context.BIND_AUTO_CREATE);
            } catch (Exception e) {
                System.err.println("engine: the wallpaper " + name + " does not begin: " + e);
            }
        }

        @Override public void connected(ComponentName which, IBinder service, android.app.IBinderSession session, boolean dead) {
            Main.post(() -> {
                if (dead || service == null || mEnded || mService != null) return;
                mService = IWallpaperService.Stub.asInterface(service);
                Main.step("wallpaper " + name.flattenToShortString() + ", " + mWidth + "x" + mHeight);
                try {
                    mService.attach(new Room(this), mToken, WindowManager.LayoutParams.TYPE_WALLPAPER, mPreview, mWidth, mHeight, new Rect(),
                            Display.DEFAULT_DISPLAY, WallpaperManager.FLAG_SYSTEM, info(name), new WallpaperDescription.Builder().setComponent(name).build());
                } catch (Exception e) {
                    System.err.println("engine: the wallpaper " + name + " does not begin: " + e);
                }
            });
        }

        void attached(IWallpaperEngine engine) {
            mEngine = engine;
            if (mEnded) end();
            else see(mSeen);
        }

        void see(boolean seen) {
            mSeen = seen;
            Main.step("the wallpaper is " + (seen ? "seen" : "not seen"));
            try {
                if (mEngine != null) mEngine.setVisibility(seen);
            } catch (Exception e) {
                System.err.println("engine: the wallpaper " + name + " does not hear whether it is seen: " + e);
            }
        }

        void touch(MotionEvent event) {
            try {
                if (mEngine != null) mEngine.dispatchPointer(event);
            } catch (Exception e) {
                System.err.println("engine: the wallpaper " + name + " does not hear of a touch: " + e);
            }
        }

        void end() {
            boolean first = !mEnded;
            mEnded = true;
            try {
                if (mService != null && mEngine != null) {
                    mEngine = null;
                    mService.detach(mToken);
                }
                if (first) Workers.sThis.unbindService(this);
            } catch (Exception e) {
                System.err.println("engine: the wallpaper " + name + " does not end: " + e);
            }
        }
    }

    /** What the engine of a wallpaper may say to the system. */
    private static final class Room extends IWallpaperConnection.Stub {
        private final Host mHost;

        Room(Host host) {
            mHost = host;
        }

        @Override public void attachEngine(IWallpaperEngine engine, int display) {
            Main.post(() -> mHost.attached(engine));
        }

        @Override public void engineShown(IWallpaperEngine engine) {
            Main.step("the wallpaper has drawn");
        }

        // The colours of the phone are for the person to choose, and stay as they are.
        @Override public void onWallpaperColorsChanged(WallpaperColors colors, int display, WallpaperColors dark) {}

        @Override public void onLocalWallpaperColorsChanged(RectF area, WallpaperColors colors, int display) {}

        @Override public ParcelFileDescriptor setWallpaper(String name) {
            return null;  // (for one that draws a picture of the system)
        }
    }

    private static Frames sOut;
    private static long sPut;
    private static boolean sLater;

    /** The size that the home screen wants, for the window of a wallpaper. */
    static Rect place() {  // (each process of the app may have it)
        try {
            int[] size = Frames.now();
            return new Rect(0, 0, size[0], size[1]);
        } catch (IOException e) {
            System.err.println("engine: a wallpaper without a size: " + e);
            return new Rect(0, 0, Screen.sWidth, Screen.sHeight);
        }
    }

    /** The window of a wallpaper has another picture.  With the lock of Layers. */
    static void put(long control, Rect room, Rect frame, int width, int height) {
        long now = SystemClock.uptimeMillis();
        if (now - sPut < EVERY - 5) {
            if (!sLater) Main.handler().postDelayed(Windows::compose, EVERY - (now - sPut));
            sLater = true;
            return;
        }
        sLater = false;
        sPut = now;
        Bitmap picture = Bitmap.createBitmap(room.width(), room.height(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(picture);
        canvas.drawColor(0xff000000);
        canvas.translate(frame.left, frame.top);
        // One that asked for a size of its own fills the screen with it.
        if (width > 0 && height > 0) canvas.scale(frame.width() / (float) width, frame.height() / (float) height);
        Layers.draw(canvas, control, true);
        try {
            if (sOut == null || sOut.width != room.width() || sOut.height != room.height()) {
                sOut = new Frames(Frames.file(own(), room.width(), room.height()), room.width(), room.height(), true);
            }
            sOut.write(picture);
        } catch (Exception e) {
            System.err.println("engine: a picture of the wallpaper goes nowhere: " + e);
        }
    }

    /**
     * The pictures of a wallpaper: a file in the box of its app, which the home screen reads.  First the number of the last
     * picture, then room for two, so that nobody reads the one that is being written.
     */
    private static final class Frames {
        private static final int HEADER = 64;
        final int width, height;
        private final ByteBuffer mAll;

        /** In the box: "size" says which one is in use, for each process of the app. */
        private static File folder(String app) {
            return new File("/data/system/boxes/" + app + "/wallpaper");
        }

        static File file(String app, int width, int height) {
            return new File(folder(app), width + "x" + height);
        }

        static int[] now() throws IOException {
            String[] size = Files.readString(new File(folder(own()), "size").toPath()).trim().split("x");
            return new int[] {Integer.parseInt(size[0]), Integer.parseInt(size[1])};
        }

        static void make(int width, int height) throws IOException {
            if (width <= 0 || height <= 0 || width > 16384 || height > 16384) throw new IOException("a wallpaper of " + width + "x" + height);
            File folder = folder(own()), file = file(own(), width, height);
            Files.createDirectories(folder.toPath());
            File[] old = folder.listFiles();
            for (File one : old == null ? new File[0] : old) {
                if (!one.equals(file) && !one.delete()) Main.step("an old wallpaper is still in use: " + one);
            }
            try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
                out.setLength(HEADER + 8L * width * height);
            }
            Durable.write(new File(folder, "size"), (width + "x" + height).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }

        Frames(File file, int width, int height, boolean write) throws IOException {
            this.width = width;
            this.height = height;
            long size = HEADER + 8L * width * height;
            try (RandomAccessFile open = new RandomAccessFile(file, write ? "rw" : "r")) {
                if (open.length() != size) throw new IOException(file + " has another size");
                mAll = open.getChannel().map(write ? FileChannel.MapMode.READ_WRITE : FileChannel.MapMode.READ_ONLY, 0, size).order(ByteOrder.nativeOrder());
            }
        }

        int number() {
            return mAll.getInt(0);
        }

        private ByteBuffer room(int number) {
            ByteBuffer room = mAll.duplicate();
            room.position(HEADER + (number & 1) * 4 * width * height);
            return room.slice();
        }

        void read(int number, Bitmap picture) {
            picture.copyPixelsFromBuffer(room(number));
        }

        void write(Bitmap picture) {
            int number = number() + 1;
            if (number <= 0) number = 2;
            picture.copyPixelsToBuffer(room(number));
            java.lang.invoke.VarHandle.releaseFence();
            mAll.putInt(0, number);
        }
    }
}
