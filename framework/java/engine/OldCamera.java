// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.pm.PackageManager;
import android.hardware.Camera;
import android.location.Location;
import android.media.MediaRecorder;
import android.system.Os;
import android.system.OsConstants;
import android.util.Size;
import android.view.Surface;

import java.io.FileDescriptor;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.WeakHashMap;

/**
 * What is behind android.hardware.Camera, the interface from before Camera2, which scanners of
 * codes and older apps still use.  Android has it in native code that speaks to its camera service;
 * here its native methods call the static ones of the same name in this class (native/camera.c).
 */
final class OldCamera implements Cameras.Open {
    // Camera.CAMERA_MSG_...
    private static final int ERROR = 1, SHUTTER = 2, FOCUS = 4, PREVIEW = 0x10, RAW = 0x80, PHOTO = 0x100;
    // Camera.CAMERA_ERROR_...
    private static final int UNKNOWN = 1, EVICTED = 2, DISABLED = 3;
    private static final long PATIENCE = 200_000_000;  // nanoseconds
    private static final int REST = 5000;  // milliseconds
    private static final String FAILED = "setParameters failed";

    private static final Map<Camera, OldCamera> sOpen = Collections.synchronizedMap(new WeakHashMap<>());
    private static Method sPost;

    static void install() {
        Map<String, String> functions = new HashMap<>();
        for (String name : new String[] {"_getNumberOfCameras", "_getCameraInfo", "native_setup", "native_release",
                "setPreviewSurface", "setPreviewTexture", "startPreview", "_stopPreview", "previewEnabled",
                "setHasPreviewCallback", "_addCallbackBuffer", "setPreviewCallbackSurface", "native_autoFocus",
                "native_takePicture", "startSmoothZoom", "setDisplayOrientation", "_startFaceDetection",
                "native_setParameters", "native_getParameters"}) {
            functions.put(name, "old:" + name);
        }
        // There is nobody else to lock it for, it focuses all the time, and it makes no sound.
        for (String name : new String[] {"lock", "unlock", "reconnect", "native_cancelAutoFocus", "enableFocusMoveCallback",
                "stopSmoothZoom", "_stopFaceDetection", "setAudioRestriction", "getAudioRestriction"}) {
            functions.put(name, "Zero");
        }
        functions.put("_enableShutterSound", "One");
        Native.replaceSome(Camera.class, functions);
        sPost = Native.method(Camera.class, "postEventFromNative", Object.class, int.class, int.class, int.class, Object.class);
    }

    /** Those of MediaRecorder: their old code is kept, in the order that native/camera.c has. */
    private static final String[][] RECORDER = {{"setVideoSource", "recorderSource"}, {"start", "recorderStart"},
            {"stop", "recorderStop"}, {"native_reset", "recorderReset"}, {"native_release", "recorderRelease"}};
    private static final Map<MediaRecorder, OldCamera> sFilms = Collections.synchronizedMap(new WeakHashMap<>());
    private static boolean sRecorder;

    /** A film of this camera: MediaRecorder is changed when the first one is opened. */
    private static synchronized void recorder() {
        if (sRecorder) return;
        sRecorder = true;
        try {
            Class.forName("android.media.MediaRecorder");  // (its native code comes when it is first used)
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
        Map<String, String> functions = new HashMap<>(Map.of("setCamera", "old:recorderCamera"));
        for (int i = 0; i < RECORDER.length; i++) {
            Class<?>[] takes = i == 0 ? new Class<?>[] {int.class} : new Class<?>[0];
            Native.keepOriginal(Native.method(MediaRecorder.class, RECORDER[i][0], takes), i + 1);
            functions.put(RECORDER[i][0], "old:" + RECORDER[i][1]);
        }
        Native.replaceSome(MediaRecorder.class, functions);
    }

    private final Object mApp;  // a weak reference to its Camera
    private final Cameras.Camera mCamera;
    private final String mId;
    private final Thread mThread;

    // All of this is changed only while this object is locked.
    private final TreeMap<String, String> mFacts;
    private final ArrayDeque<byte[]> mBuffers = new ArrayDeque<>();
    private Surface mSurface;  // a copy
    private long mSink;
    private Size mSinkSize;
    private int mTurn;
    private boolean mShowing, mOnce, mToBuffers, mBusy, mClosed, mBroken;
    private long mFilm;  // the surface of a recorder, as mSink
    private Size mFilmSize;
    private int mTake;  // the messages for a photo that the app wants, or 0
    private int mWaiting;

    private OldCamera(Object app, Cameras.Camera camera, String id) {
        mApp = app;
        mCamera = camera;
        mId = id;
        mFacts = facts(camera);
        mThread = new Thread(this::work, "camera");
        mThread.setPriority(Thread.MAX_PRIORITY);
        mThread.start();
    }

    @Override public String id() {
        return mId;
    }

    @Override public void evict() {
        post(ERROR, EVICTED, null);
        close();
    }

    private void post(int what, int number, Object data) {
        Native.call(sPost, null, mApp, what, number, 0, data);
    }

    // ---------------------------------------------------------------- the native methods
    private static OldCamera of(Camera camera) {
        OldCamera one = sOpen.get(camera);
        if (one == null) throw new RuntimeException("Camera is being used after Camera.release() was called");
        return one;
    }

    static int _getNumberOfCameras() {
        return Cameras.all().size();
    }

    static void _getCameraInfo(int id, Camera.CameraInfo info) {
        List<Cameras.Camera> all = Cameras.all();
        if (id < 0 || id >= all.size()) throw new RuntimeException("Fail to get camera info");
        info.facing = all.get(id).front() ? 1 : 0;
        info.orientation = 0;
        info.canDisableShutterSound = true;
    }

    static int native_setup(Camera camera, Object app, int id) {
        List<Cameras.Camera> all = Cameras.all();
        if (id < 0 || id >= all.size()) return -OsConstants.ENODEV;
        if (Permissions.check("android.permission.CAMERA") != PackageManager.PERMISSION_GRANTED) return -OsConstants.EACCES;
        recorder();
        Cameras.sSelf.makeRoom();
        OldCamera one = new OldCamera(app, all.get(id), String.valueOf(id));
        sOpen.put(camera, one);
        Cameras.sSelf.opened(one);
        return 0;
    }

    static void native_release(Camera camera) {
        OldCamera one = sOpen.remove(camera);
        if (one != null) one.close();
    }

    static void setPreviewSurface(Camera camera, Surface surface) throws IOException {
        of(camera).show(surface);
    }

    static void setPreviewTexture(Camera camera, android.graphics.SurfaceTexture texture) throws IOException {
        if (texture == null) {
            of(camera).show(null);
            return;
        }
        Surface surface = new Surface(texture);
        of(camera).show(surface);
        surface.release();
    }

    static void startPreview(Camera camera) {
        of(camera).start();
    }

    static void _stopPreview(Camera camera) {
        of(camera).stop();
    }

    static boolean previewEnabled(Camera camera) {
        OldCamera one = of(camera);
        synchronized (one) {
            return one.mShowing;
        }
    }

    static void setHasPreviewCallback(Camera camera, boolean installed, boolean buffers) {
        OldCamera one = of(camera);
        synchronized (one) {
            one.mOnce = installed && !buffers;  // (Camera asks again after each picture)
            one.mToBuffers = installed && buffers;
            if (!buffers) one.mBuffers.clear();
        }
    }

    static void _addCallbackBuffer(Camera camera, byte[] buffer, int what) {
        if (what != PREVIEW) return;  // (pictures without compression do not exist)
        OldCamera one = of(camera);
        synchronized (one) {
            if (buffer != null) one.mBuffers.add(buffer);
        }
    }

    static void setPreviewCallbackSurface(Camera camera, Surface surface) {
        if (surface != null) throw new RuntimeException("setPreviewCallbackSurface failed: the camera has no such surfaces");
    }

    static void native_autoFocus(Camera camera) {
        OldCamera one = of(camera);
        synchronized (one) {
            if (!one.mShowing) throw new RuntimeException("autoFocus failed");
        }
        one.post(FOCUS, 1, null);
    }

    static void native_takePicture(Camera camera, int messages) {
        OldCamera one = of(camera);
        synchronized (one) {
            if (!one.mShowing || one.mTake != 0) throw new RuntimeException("takePicture failed");
            one.mTake = messages | PHOTO;
        }
    }

    static void startSmoothZoom(Camera camera, int value) {
        throw new IllegalArgumentException("the camera has no smooth zoom");
    }

    static void setDisplayOrientation(Camera camera, int degrees) {
        if (degrees != 0 && degrees != 90 && degrees != 180 && degrees != 270) {
            throw new RuntimeException("set display orientation failed");
        }
        OldCamera one = of(camera);
        one.hold();
        try {
            one.mTurn = degrees;
            if (one.mSink != 0) Native.sinkTurn(one.mSink, degrees);
        } finally {
            one.letGo();
        }
    }

    static void _startFaceDetection(Camera camera, int kind) {
        throw new IllegalArgumentException("the camera does not find faces");
    }

    static String native_getParameters(Camera camera) {
        OldCamera one = of(camera);
        StringBuilder all = new StringBuilder();
        synchronized (one) {
            for (Map.Entry<String, String> fact : one.mFacts.entrySet()) {
                if (all.length() > 0) all.append(';');
                all.append(fact.getKey()).append('=').append(fact.getValue());
            }
        }
        return all.toString();
    }

    static void native_setParameters(Camera camera, String text) {
        Map<String, String> wanted = new HashMap<>();
        for (String one : text.split(";")) {
            int at = one.indexOf('=');
            if (at > 0) wanted.put(one.substring(0, at), one.substring(at + 1));
        }
        of(camera).change(wanted);
    }

    // ---------------------------------------------------------------- the native methods of MediaRecorder
    static void recorderCamera(MediaRecorder recorder, Camera camera) {
        if (camera == null) throw new NullPointerException("camera object is a NULL pointer");
        sFilms.put(recorder, of(camera));
    }

    static boolean recorderFilms(MediaRecorder recorder) {
        return sFilms.containsKey(recorder);
    }

    static void recorderBegins(MediaRecorder recorder) {
        OldCamera one = sFilms.get(recorder);
        if (one != null) one.film(recorder.getSurface());
    }

    static void recorderEnds(MediaRecorder recorder) {
        OldCamera one = sFilms.get(recorder);
        if (one != null) one.film(null);
    }

    static void recorderForgets(MediaRecorder recorder) {
        recorderEnds(recorder);
        sFilms.remove(recorder);
    }

    // ---------------------------------------------------------------- settings
    private static final int ZOOMS = 30;
    /** What an app sets to one of the values that it was told. */
    private static final String[] CHOICES = {"preview-size", "preview-format", "preview-fps-range", "picture-size",
            "picture-format", "focus-mode", "whitebalance", "effect", "antibanding", "scene-mode"};
    /** What only goes into the file of a photo, or what the camera does as it likes. */
    private static final String[] FREE = {"preview-frame-rate", "jpeg-quality", "jpeg-thumbnail-width", "jpeg-thumbnail-height",
            "jpeg-thumbnail-quality", "recording-hint", "auto-exposure-lock", "auto-whitebalance-lock"};
    private static final String[] PLACE = {"gps-latitude", "gps-longitude", "gps-altitude", "gps-timestamp",
            "gps-processing-method"};

    private static String list(Size[] sizes, int width, int height) {
        StringBuilder all = new StringBuilder();
        for (Size size : sizes) {
            if (size.getWidth() <= width && size.getHeight() <= height) all.append(all.length() == 0 ? "" : ",").append(size);
        }
        return all.toString();
    }

    private static TreeMap<String, String> facts(Cameras.Camera camera) {
        String previews = list(camera.sizes, 1920, 1080), photos = list(camera.sizes, Integer.MAX_VALUE, Integer.MAX_VALUE);
        Size most = camera.sizes[0];
        StringBuilder zooms = new StringBuilder("100");
        for (int i = 1; i <= ZOOMS; i++) zooms.append(',').append(zoom(i));
        TreeMap<String, String> all = new TreeMap<>();
        String[] facts = {
            "preview-size", previews.contains("640x480") ? "640x480" : previews.split(",")[0], "preview-size-values", previews,
            "video-size-values", previews, "preferred-preview-size-for-video", previews.split(",")[0],
            "preview-format", "yuv420sp", "preview-format-values", "yuv420sp,yuv420p",
            "preview-frame-rate", "30", "preview-frame-rate-values", "15,30",
            "preview-fps-range", "15000,30000", "preview-fps-range-values", "(15000,30000),(30000,30000)",
            "picture-size", most.toString(), "picture-size-values", photos,
            "picture-format", "jpeg", "picture-format-values", "jpeg",
            "jpeg-quality", "95", "jpeg-thumbnail-width", "0", "jpeg-thumbnail-height", "0", "jpeg-thumbnail-quality", "90",
            "jpeg-thumbnail-size-values", "0x0,160x120,320x240", "rotation", "0",
            "focus-mode", "auto", "focus-mode-values", "auto,macro,continuous-video,continuous-picture",
            "max-num-focus-areas", "0", "max-num-metering-areas", "0", "focus-distances", "0.5,1,Infinity",
            "whitebalance", "auto", "whitebalance-values", "auto", "effect", "none", "effect-values", "none",
            "antibanding", "auto", "antibanding-values", "auto", "scene-mode", "auto", "scene-mode-values", "auto",
            "exposure-compensation", "0", "min-exposure-compensation", "0", "max-exposure-compensation", "0",
            "exposure-compensation-step", "0", "auto-exposure-lock", "false", "auto-exposure-lock-supported", "true",
            "auto-whitebalance-lock", "false", "auto-whitebalance-lock-supported", "true",
            "zoom", "0", "max-zoom", String.valueOf(ZOOMS), "zoom-ratios", zooms.toString(), "zoom-supported", "true",
            "smooth-zoom-supported", "false", "focal-length", "2.8", "horizontal-view-angle", "65",
            "vertical-view-angle", String.valueOf(Math.round(Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(32.5))
                    * most.getHeight() / most.getWidth())))),
            "max-num-detected-faces-hw", "0", "max-num-detected-faces-sw", "0", "recording-hint", "false",
            "video-snapshot-supported", "false", "video-stabilization", "false", "video-stabilization-supported", "false"};
        for (int i = 0; i < facts.length; i += 2) all.put(facts[i], facts[i + 1]);
        return all;
    }

    /** In hundredths. */
    private static int zoom(int step) {
        return 100 + Math.round((Cameras.ZOOM - 1) * 100 * step / ZOOMS);
    }

    private static int number(Map<String, String> facts, String name, int least, int most) {
        int value;
        try {
            value = Integer.parseInt(facts.get(name));
        } catch (NumberFormatException e) {
            throw new RuntimeException(FAILED + ": " + name + "=" + facts.get(name));
        }
        if (value < least || value > most) throw new RuntimeException(FAILED + ": " + name + "=" + value);
        return value;
    }

    private Size size(String name) {
        return Size.parseSize(mFacts.get(name));
    }

    private synchronized void change(Map<String, String> wanted) {
        TreeMap<String, String> now = new TreeMap<>(mFacts);
        for (String name : CHOICES) {
            String value = wanted.get(name);
            if (value == null || value.equals(mFacts.get(name))) continue;
            String values = mFacts.get(name + "-values");
            boolean known = name.equals("preview-fps-range") ? values.contains("(" + value + ")")
                    : Arrays.asList(values.split(",")).contains(value);
            if (!known) throw new RuntimeException(FAILED + ": " + name + "=" + value);
            if (mShowing && name.startsWith("preview-") && !name.equals("preview-fps-range")) {
                throw new RuntimeException(FAILED + ": " + name + " while the preview is shown");
            }
            now.put(name, value);
        }
        for (String name : FREE) if (wanted.containsKey(name)) now.put(name, wanted.get(name));
        for (String name : PLACE) {
            if (wanted.containsKey(name)) now.put(name, wanted.get(name));
            else now.remove(name);
        }
        for (String name : new String[] {"zoom", "rotation"}) if (wanted.containsKey(name)) now.put(name, wanted.get(name));
        number(now, "zoom", 0, ZOOMS);
        if (number(now, "rotation", 0, 270) % 90 != 0) throw new RuntimeException(FAILED + ": rotation=" + now.get("rotation"));
        number(now, "jpeg-quality", 0, 100);
        mFacts.clear();
        mFacts.putAll(now);
    }

    // ---------------------------------------------------------------- what the app does
    /** Waits until no picture is on its way, and holds the camera until letGo(). */
    private synchronized void hold() {
        mWaiting++;
        try {
            while (mBusy) wait();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private synchronized void letGo() {
        mWaiting--;
        notifyAll();
    }

    private void show(Surface surface) throws IOException {
        hold();
        try {
            closeSink();
            if (mSurface != null) mSurface.release();
            mSurface = surface == null ? null : CameraWork.copy(surface);
            if (surface != null && !openSink()) throw new IOException("the surface cannot be used for the preview");
        } finally {
            letGo();
        }
    }

    private boolean openSink() {
        Size size = size("preview-size");
        long[] made = mSurface.isValid() ? Native.sinkOpen(mSurface, size.getWidth(), size.getHeight()) : null;
        if (made == null) return false;
        mSink = made[0];
        mSinkSize = size;
        Native.sinkTurn(mSink, mTurn);
        return true;
    }

    private void closeSink() {
        if (mSink != 0) Native.sinkClose(mSink);
        mSink = 0;
    }

    /** null: no more. */
    private void film(Surface surface) {
        hold();
        try {
            if (mFilm != 0) Native.sinkClose(mFilm);
            mFilm = 0;
            if (surface == null) return;
            android.graphics.Point size = surface.getDefaultSize();
            long[] made = mClosed || mBroken ? null : Native.sinkOpen(surface, size.x, size.y);
            if (made == null) throw new RuntimeException("start failed: the camera cannot be filmed");
            mFilm = made[0];
            mFilmSize = new Size(size.x, size.y);
            mShowing = true;  // (a camera that is filmed runs, whether or not somebody sees it)
        } finally {
            letGo();
        }
    }

    private void start() {
        hold();
        try {
            if (mClosed || mBroken) throw new RuntimeException("startPreview failed");
            if (mSurface != null && (mSink == 0 || !size("preview-size").equals(mSinkSize))) {
                closeSink();
                if (!openSink()) throw new RuntimeException("startPreview failed");
            }
            mShowing = true;
        } finally {
            letGo();
        }
    }

    private void stop() {
        hold();
        mShowing = false;
        mTake = 0;
        letGo();
    }

    private void close() {
        synchronized (this) {
            if (mClosed) return;
            mClosed = true;
            notifyAll();
        }
        try {
            mThread.join(REST);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (mThread.isAlive()) System.err.println("engine: the camera does not close");
    }

    // ---------------------------------------------------------------- the thread of the camera
    private void work() {
        FileDescriptor file = null;
        long picture = 0;
        Size mode = null;
        try {
            while (true) {
                Size preview, photo, wanted;
                double share;
                int take;
                boolean yv12;
                byte[] buffer = null;
                TreeMap<String, String> facts;
                synchronized (this) {
                    mBusy = false;
                    notifyAll();
                    while (!mClosed && (mWaiting > 0 || !mShowing)) wait();
                    if (mClosed) return;
                    mBusy = true;
                    facts = new TreeMap<>(mFacts);
                    preview = size("preview-size");
                    photo = size("picture-size");
                    Size film = mFilm != 0 ? mFilmSize : preview;
                    wanted = CameraWork.mode(mCamera, Math.max(film.getWidth(), Math.max(preview.getWidth(), photo.getWidth())),
                            Math.max(film.getHeight(), Math.max(preview.getHeight(), photo.getHeight())));
                }
                yv12 = facts.get("preview-format").equals("yuv420p");
                share = 100.0 / zoom(Integer.parseInt(facts.get("zoom")));
                if (!wanted.equals(mode)) {
                    if (file != null) Os.close(file);
                    if (picture != 0) Native.cameraClose(picture);
                    mode = wanted;
                    picture = Native.cameraOpen(mode.getWidth(), mode.getHeight());
                    file = CameraWork.device(mCamera, mode);
                }
                int error = Native.cameraRead(picture, Native.number(file));
                if (error != 0) {
                    fail(error);
                    return;
                }
                double[] part = CameraWork.cut(mode, preview.getWidth(), preview.getHeight(), 0.5, 0.5, share);
                if (mSink != 0) {
                    error = Native.sinkPut(mSink, picture, part[0], part[1], part[2], part[3], mCamera.front(), System.nanoTime(), PATIENCE);
                    if (error == OsConstants.ENODEV) closeSink();  // its owner closed it
                    else if (error != 0 && Main.sVerbose) System.err.println("engine: a picture was lost: " + OsConstants.errnoName(error));
                }
                if (mFilm != 0) {
                    double[] seen = CameraWork.cut(mode, mFilmSize.getWidth(), mFilmSize.getHeight(), 0.5, 0.5, share);
                    error = Native.sinkPut(mFilm, picture, seen[0], seen[1], seen[2], seen[3], false, System.nanoTime(), PATIENCE);
                    if (error != 0) System.err.println("engine: a picture of the film was lost: " + OsConstants.errnoName(error));
                }
                int size = yv12 ? yv12Size(preview) : preview.getWidth() * preview.getHeight() * 3 / 2;
                boolean give = false;
                synchronized (this) {
                    if (mOnce) {
                        mOnce = false;
                        give = true;
                        buffer = new byte[size];
                    } else if (mToBuffers && !mBuffers.isEmpty()) {
                        buffer = mBuffers.remove();
                        give = buffer.length >= size;
                        if (!give) System.err.println("engine: a buffer of " + buffer.length + " is too small for a picture of " + size);
                    }
                    take = mTake;
                    if (take != 0) mShowing = false;  // (until the app starts it again)
                }
                if (give) {
                    if (yv12) toYv12(dots(picture, part, preview), preview, buffer);
                    else Native.cameraCopy(picture, part[0], part[1], part[2], part[3], false, buffer, preview.getWidth(), preview.getHeight());
                    post(PREVIEW, 0, buffer);
                }
                if (take == 0) continue;
                if ((take & SHUTTER) != 0) post(SHUTTER, 0, null);
                if ((take & RAW) != 0) post(RAW, 0, null);
                part = CameraWork.cut(mode, photo.getWidth(), photo.getHeight(), 0.5, 0.5, share);
                byte[] made = Photo.make(dots(picture, part, photo), photo.getWidth(), photo.getHeight(),
                        Integer.parseInt(facts.get("jpeg-quality")), Integer.parseInt(facts.get("rotation")), place(facts));
                synchronized (this) {
                    mTake = 0;
                }
                post(PHOTO, 0, made);
            }
        } catch (android.system.ErrnoException e) {  // of opening it
            fail(e.errno);
        } catch (Exception e) {
            e.printStackTrace();
            fail(OsConstants.EIO);
        } finally {
            try {
                if (file != null) Os.close(file);
            } catch (Exception e) {
                e.printStackTrace();
            }
            if (picture != 0) Native.cameraClose(picture);
            synchronized (this) {
                mBusy = false;
                mClosed = true;
                mShowing = false;
                closeSink();
                if (mFilm != 0) Native.sinkClose(mFilm);
                mFilm = 0;
                if (mSurface != null) mSurface.release();
                notifyAll();
            }
            Cameras.sSelf.closed(this, mId);
        }
    }

    /** The camera does not work any more: the app is told, and has to close it. */
    private void fail(int error) {
        System.err.println("engine: the camera stopped: " + OsConstants.errnoName(error));
        post(ERROR, error == OsConstants.EACCES ? DISABLED : UNKNOWN, null);
        synchronized (this) {
            mBroken = true;
            mBusy = false;
            mShowing = false;
            notifyAll();
            try {
                while (!mClosed) wait();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static byte[] dots(long picture, double[] part, Size size) {
        byte[] dots = new byte[size.getWidth() * size.getHeight() * 3 / 2];
        Native.cameraCopy(picture, part[0], part[1], part[2], part[3], false, dots, size.getWidth(), size.getHeight());
        return dots;
    }

    private static int round16(int n) {
        return (n + 15) / 16 * 16;
    }

    private static int yv12Size(Size size) {
        int row = round16(size.getWidth());
        return row * size.getHeight() + round16(row / 2) * size.getHeight();
    }

    /** ImageFormat.YV12: the light, then V, then U; every row a multiple of 16. */
    private static void toYv12(byte[] nv21, Size size, byte[] to) {
        int width = size.getWidth(), height = size.getHeight(), row = round16(width), half = round16(row / 2);
        for (int y = 0; y < height; y++) System.arraycopy(nv21, y * width, to, y * row, width);
        int v = row * height, u = v + half * height / 2;
        for (int y = 0; y < height / 2; y++) {
            int from = width * height + y * width;
            for (int x = 0; x < width / 2; x++) {
                to[v + y * half + x] = nv21[from + 2 * x];
                to[u + y * half + x] = nv21[from + 2 * x + 1];
            }
        }
    }

    private static Location place(Map<String, String> facts) {
        if (!facts.containsKey("gps-latitude") || !facts.containsKey("gps-longitude")) return null;
        String how = facts.get("gps-processing-method");
        Location place = new Location(how == null ? "gps" : how);
        place.setLatitude(Double.parseDouble(facts.get("gps-latitude")));
        place.setLongitude(Double.parseDouble(facts.get("gps-longitude")));
        if (facts.containsKey("gps-altitude")) place.setAltitude(Double.parseDouble(facts.get("gps-altitude")));
        if (facts.containsKey("gps-timestamp")) place.setTime(Long.parseLong(facts.get("gps-timestamp")) * 1000);
        return place;
    }
}
