// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.graphics.Rect;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.CameraMetadataInfo;
import android.hardware.camera2.ICameraDeviceCallbacks;
import android.hardware.camera2.impl.CameraMetadataNative;
import android.hardware.camera2.impl.CaptureResultExtras;
import android.hardware.camera2.impl.PhysicalCaptureResultInfo;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.utils.OutputAndInputStreamIds;
import android.hardware.camera2.utils.SessionConfigurationAndStreamIds;
import android.hardware.camera2.utils.SubmitInfo;
import android.hardware.camera2.utils.SurfaceUtils;
import android.hardware.common.fmq.MQDescriptor;
import android.location.Location;
import android.os.ServiceSpecificException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Size;
import android.view.Surface;

import java.io.FileDescriptor;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * ICameraDeviceUser: one open camera.
 *
 * One thread takes the requests of the app in their order, waits for a picture for each and puts
 * it on the surfaces.  Another tells the app: Android holds a lock while it asks this class to
 * wait until the camera rests, and needs the same lock when it is told something.
 */
final class CameraWork implements Cameras.Open {
    private static final int NONE = -1;
    // ICameraDeviceCallbacks
    private static final int DISCONNECTED = 0, DEVICE = 1, REQUEST = 3, BUFFER = 5, DISABLED = 6;
    private static final long PATIENCE = 200_000_000, PHOTO_PATIENCE = 2_000_000_000;  // nanoseconds
    private static final int REST = 5000;  // milliseconds
    // Who reads a surface (AHardwareBuffer_UsageFlags)
    private static final long READ = 0xF, SAMPLED = 0x100, COMPOSER = 0x800, ENCODER = 0x10000;

    private static final class Sink {
        final Surface surface;
        final long handle;
        final int format, width, height;
        final boolean flip;
        boolean gone;

        Sink(Surface surface, long handle, int format, int width, int height, boolean flip) {
            this.surface = surface;
            this.handle = handle;
            this.format = format;
            this.width = width;
            this.height = height;
            this.flip = flip;
        }
    }

    private static final class Stream {
        final int id;
        List<Sink> sinks = new ArrayList<>();
        Size size;

        Stream(int id) {
            this.id = id;
        }
    }

    /** One picture that the app wants. */
    private static final class Shot {
        final int request, index;
        final int[] streams, surfaces;
        final CameraMetadataNative settings;
        final boolean repeating;
        CameraMetadataNative result;

        Shot(int request, int index, CaptureRequest from, boolean repeating) {
            this.request = request;
            this.index = index;
            this.repeating = repeating;
            // (Android puts the surfaces back into the request right after this call.)
            streams = from.getStreamIds().clone();
            surfaces = from.getSurfaceIds().clone();
            settings = from.getNativeCopy();
        }

        int number(CaptureRequest.Key key, int other) {
            Object value = settings.get(key);
            return value == null ? other : ((Number) value).intValue();
        }
    }

    private final Cameras mCameras;
    private final Cameras.Camera mCamera;
    private final String mId;
    private final ICameraDeviceCallbacks mApp;
    private final LinkedBlockingQueue<Runnable> mNews = new LinkedBlockingQueue<>();
    private final Thread mThread;

    // All of this is changed only while this object is locked.
    private final TreeMap<Integer, Stream> mStreams = new TreeMap<>();
    private final ArrayDeque<Shot> mQueue = new ArrayDeque<>();
    private Shot[] mRepeating;
    private int mRepeatingId = NONE;
    private long mRepeatingLast = NONE;
    private long mFrame;
    private int mNextRequest, mNextStream;
    private boolean mBusy, mIdle = true, mClosed, mBroken;
    private int mWaiting;  // how many threads want to change the streams
    private Size mMode;

    // Changed only by the thread of the camera.
    private volatile long mDone = NONE;
    private int mFocus, mMeasuring;

    CameraWork(Cameras cameras, Cameras.Camera camera, String id, ICameraDeviceCallbacks app) {
        mCameras = cameras;
        mCamera = camera;
        mId = id;
        mApp = app;
        mThread = new Thread(this::work, "camera");
        mThread.setPriority(Thread.MAX_PRIORITY);
        mThread.start();
        new Thread(() -> {
            try {
                while (true) {
                    Runnable news = mNews.take();
                    if (news == mLast) break;
                    try {
                        news.run();
                    } catch (RuntimeException e) {
                        // (As between two processes, where what the one who hears does wrong is only written down:
                        // an app may have ended the thread on which it wanted to hear.)
                        e.printStackTrace();
                    }
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            mCameras.closed(this, mId);
        }, "camera news").start();
    }

    private final Runnable mLast = () -> {};

    @Override public String id() {
        return mId;
    }

    void tell(Runnable news) {
        mNews.add(news);
    }

    // ---------------------------------------------------------------- surfaces
    /** Waits until no picture is being put on the surfaces, and holds the camera until letGo(). */
    private void hold() {
        mWaiting++;
        try {
            while (mBusy) wait();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (!mClosed) return;
        letGo();
        throw new ServiceSpecificException(Cameras.GONE, "the camera is closed");
    }

    private void letGo() {
        mWaiting--;
        notifyAll();
    }

    /** Puts these surfaces on a stream, and closes those that it had and that are not among them. */
    private void put(Stream stream, OutputConfiguration output) {
        Cameras.check(mCamera, output);
        List<Sink> before = stream.sinks, after = new ArrayList<>();
        stream.size = output.getConfiguredSize();
        for (Object one : output.getSurfaces()) {
            Surface surface = (Surface) one;
            Sink sink = null;
            for (Sink old : before) if (old.surface == surface) sink = old;
            if (sink == null) sink = open(surface, stream.size, output.getMirrorMode());
            if (sink == null) {
                for (Sink other : after) if (!before.contains(other)) Native.sinkClose(other.handle);
                throw new ServiceSpecificException(Cameras.BAD, "the surface " + surface + " cannot be used");
            }
            after.add(sink);
        }
        for (Sink old : before) if (!after.contains(old)) Native.sinkClose(old.handle);
        stream.sinks = after;
    }

    private Sink open(Surface surface, Size size, int mirror) {
        long usage = SurfaceUtils.getSurfaceUsage(surface);
        boolean shown = (usage & COMPOSER) != 0 || (usage & SAMPLED) != 0 && (usage & READ) == 0;
        // A person expects to see themselves as in a mirror, but not to be seen like that in a film or a photo.
        boolean flip = mirror == OutputConfiguration.MIRROR_MODE_AUTO
                ? mCamera.front() && shown && (usage & ENCODER) == 0 : mirror == OutputConfiguration.MIRROR_MODE_H;
        Surface own = copy(surface);
        long[] made = own.isValid() ? Native.sinkOpen(own, size.getWidth(), size.getHeight()) : null;
        own.release();  // (the sink holds the queue itself)
        return made == null ? null : new Sink(surface, made[0], (int) made[1], size.getWidth(), size.getHeight(), flip);
    }

    /**
     * The camera has its own end of the queue, as it does on a phone: what it sets must not be
     * seen in the Surface of the app, which tells the size that the app asked for.
     */
    static Surface copy(Surface surface) {
        android.os.Parcel parcel = android.os.Parcel.obtain();
        try {
            surface.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            return (Surface) Surface.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    private Stream add(OutputConfiguration output) {
        Stream stream = new Stream(mNextStream++);
        put(stream, output);
        mStreams.put(stream.id, stream);
        return stream;
    }

    private void remove(int id) {
        Stream stream = mStreams.remove(id);
        if (stream == null) throw new ServiceSpecificException(Cameras.BAD, "no stream " + id);
        for (Sink sink : stream.sinks) Native.sinkClose(sink.handle);
    }

    /** The smallest picture of the camera from which one of this size can be cut. */
    static Size mode(Cameras.Camera camera, int width, int height) {
        Size mode = camera.own[0];
        for (Size size : camera.own) {  // (the largest is the first)
            if (size.getWidth() >= width && size.getHeight() >= height) mode = size;
        }
        return mode;
    }

    static FileDescriptor device(Cameras.Camera camera, Size mode) throws android.system.ErrnoException {
        return Os.open("/dev/engine/camera-" + camera.device + "-" + mode.getWidth() + "x" + mode.getHeight(), OsConstants.O_RDONLY, 0);
    }

    private void choose() {
        int width = 0, height = 0;
        for (Stream stream : mStreams.values()) {
            width = Math.max(width, stream.size.getWidth());
            height = Math.max(height, stream.size.getHeight());
        }
        mMode = mode(mCamera, width, height);
    }

    synchronized OutputAndInputStreamIds configureStreams(SessionConfigurationAndStreamIds wanted) {
        SessionConfiguration session = wanted.sessionConfigurationDelta;
        check(session.getSessionType(), session.getInputConfiguration());
        hold();
        try {
            if (wanted.deletedStreamIds != null) for (int id : wanted.deletedStreamIds) remove(id);
            List<Integer> ids = new ArrayList<>();
            try {
                for (Object output : session.getOutputConfigurations()) ids.add(add((OutputConfiguration) output).id);
            } catch (ServiceSpecificException e) {
                for (int id : ids) remove(id);
                throw e;
            }
            choose();
            OutputAndInputStreamIds result = new OutputAndInputStreamIds();
            result.outputStreamIds = ids.stream().mapToInt(i -> i).toArray();
            result.inputStreamId = NONE;
            result.offlineStreamIds = new int[0];
            return result;
        } finally {
            letGo();
        }
    }

    private static void check(int kind, Object input) {
        if (kind != 0) throw new ServiceSpecificException(Cameras.BAD, "no session of kind " + kind);
        if (input != null) throw new ServiceSpecificException(Cameras.BAD, "the camera takes no pictures from the app");
    }

    // (What Android used before configureStreams.)
    void beginConfigure() {}

    synchronized int[] endConfigure(int kind, Object settings, long time) {
        check(kind, null);
        choose();
        return new int[0];
    }

    synchronized int createStream(OutputConfiguration output) {
        hold();
        try {
            return add(output).id;
        } finally {
            letGo();
        }
    }

    synchronized void deleteStream(int id) {
        hold();
        try {
            remove(id);
        } finally {
            letGo();
        }
    }

    int createInputStream(int width, int height, int format, boolean several) {
        check(0, format);
        return NONE;
    }

    synchronized void updateOutputConfiguration(int id, OutputConfiguration output) {
        hold();
        try {
            Stream stream = mStreams.get(id);
            if (stream == null) throw new ServiceSpecificException(Cameras.BAD, "no stream " + id);
            put(stream, output);
        } finally {
            letGo();
        }
    }

    void updateOutputConfigurations(int[] ids, OutputConfiguration[] outputs) {
        for (int i = 0; i < ids.length; i++) updateOutputConfiguration(ids[i], outputs[i]);
    }

    void finalizeOutputConfigurations(int id, OutputConfiguration output) {
        updateOutputConfiguration(id, output);
    }

    boolean isSessionConfigurationSupported(SessionConfiguration session) {
        return Cameras.supported(mCamera, session);
    }

    void prepare(int id) {
        prepare2(0, id);
    }

    void prepare2(int most, int id) {
        synchronized (this) {
            if (!mStreams.containsKey(id)) throw new ServiceSpecificException(Cameras.BAD, "no stream " + id);
        }
        tell(() -> mApp.onPrepared(id));
    }

    void tearDown(int id) {}

    // ---------------------------------------------------------------- requests
    SubmitInfo submitRequest(CaptureRequest request, boolean repeating) {
        return submitRequestList(new CaptureRequest[] {request}, repeating);
    }

    synchronized SubmitInfo submitRequestList(CaptureRequest[] requests, boolean repeating) {
        if (mClosed || mBroken) throw new ServiceSpecificException(Cameras.GONE, "the camera is closed");
        if (requests.length == 0) throw new ServiceSpecificException(Cameras.BAD, "no request");
        Shot[] shots = new Shot[requests.length];
        for (int i = 0; i < shots.length; i++) {
            shots[i] = new Shot(mNextRequest, i, requests[i], repeating);
            for (int k = 0; k < shots[i].streams.length; k++) {
                Stream stream = mStreams.get(shots[i].streams[k]);
                if (stream == null || shots[i].surfaces[k] >= stream.sinks.size()) {
                    throw new ServiceSpecificException(Cameras.BAD, "the request has a surface that was not configured");
                }
            }
        }
        long last;
        if (repeating) {
            last = mRepeatingLast;
            mRepeatingLast = NONE;
            mRepeating = shots;
            mRepeatingId = mNextRequest;
        } else {
            Collections.addAll(mQueue, shots);
            last = mFrame + mQueue.size() - 1;
        }
        notifyAll();
        return new SubmitInfo(mNextRequest++, last);
    }

    synchronized long cancelRequest(int request) {
        if (mRepeating == null || request != mRepeatingId) {
            throw new ServiceSpecificException(Cameras.BAD, "request " + request + " does not repeat");
        }
        return stop();
    }

    private long stop() {
        long last = mRepeatingLast;
        mRepeating = null;
        mRepeatingId = NONE;
        mRepeatingLast = NONE;
        notifyAll();
        return last;
    }

    /** Forgets what was not begun.  Returns the last picture of the request that repeats. */
    synchronized long flush() {
        for (Shot shot : mQueue) {
            long frame = mFrame++;
            CaptureResultExtras about = about(shot, frame, NONE);
            tell(() -> mApp.onDeviceError(REQUEST, about));
        }
        mQueue.clear();
        long last = stop();
        rest();
        return last;
    }

    synchronized void waitUntilIdle() {
        if (mRepeating != null) throw new ServiceSpecificException(Cameras.INVALID, "a request repeats");
        rest();
    }

    private void rest() {
        long end = System.currentTimeMillis() + REST;
        try {
            while (!mClosed && !mBroken && (mBusy || !mQueue.isEmpty())) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) throw new ServiceSpecificException(Cameras.INVALID, "the camera does not come to rest");
                wait(left);
            }
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    CameraMetadataNative createDefaultRequest(int kind) {
        return Cameras.settings(mCamera, kind);
    }

    CameraMetadataNative getCameraInfo() {
        return new CameraMetadataNative(mCamera.facts);
    }

    /** Android wants one, but everything goes through onResultReceived. */
    MQDescriptor getCaptureResultMetadataQueue() {
        return new MQDescriptor();
    }

    boolean isPrimaryClient() {
        return true;
    }

    void disconnect() {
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

    /** Another part of the app opens a camera, which only one can have. */
    @Override public void evict() {
        CaptureResultExtras about = about(NONE, 0, NONE, 0, NONE, NONE);
        tell(() -> mApp.onDeviceError(DISCONNECTED, about));
        disconnect();
    }

    // ---------------------------------------------------------------- the thread of the camera
    private void work() {
        FileDescriptor file = null;
        long picture = 0;
        Size mode = null;
        try {
            while (true) {
                Shot shot;
                long frame;
                Size wanted;
                List<Object[]> targets = new ArrayList<>();  // {the stream, the sink}
                synchronized (this) {
                    mBusy = false;
                    notifyAll();
                    while (!mClosed && (mWaiting > 0 || mQueue.isEmpty() && mRepeating == null)) {
                        if (mWaiting == 0 && !mIdle) {
                            mIdle = true;
                            tell(mApp::onDeviceIdle);
                        }
                        wait();
                    }
                    if (mClosed) return;
                    if (mQueue.isEmpty()) {
                        Collections.addAll(mQueue, mRepeating);
                        mRepeatingLast = mFrame + mRepeating.length - 1;
                    }
                    shot = mQueue.remove();
                    if (!shot.repeating && mQueue.isEmpty()) tell(mApp::onRequestQueueEmpty);
                    frame = mFrame++;
                    mBusy = true;
                    mIdle = false;
                    wanted = mMode;
                    for (int i = 0; i < shot.streams.length; i++) {
                        Stream stream = mStreams.get(shot.streams[i]);
                        if (stream != null && shot.surfaces[i] < stream.sinks.size()) {
                            targets.add(new Object[] {stream.id, stream.sinks.get(shot.surfaces[i])});
                        }
                    }
                }
                if (!wanted.equals(mode)) {
                    if (file != null) Os.close(file);
                    if (picture != 0) Native.cameraClose(picture);
                    mode = wanted;
                    picture = Native.cameraOpen(mode.getWidth(), mode.getHeight());
                    file = device(mCamera, mode);
                }
                int error = Native.cameraRead(picture, Native.number(file));
                if (error != 0) {
                    fail(error);
                    return;
                }
                take(shot, frame, targets, picture, mode);
                mDone = frame;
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
            end();
        }
    }

    /** The camera does not work any more: the app is told, and everything stays as it is until it closes. */
    private void fail(int error) {
        System.err.println("engine: the camera stopped: " + OsConstants.errnoName(error)
                + (error == OsConstants.EACCES ? " (Windows does not allow programs to use it)" : ""));
        int code = error == OsConstants.EACCES ? DISABLED : error == OsConstants.ENODEV ? DISCONNECTED : DEVICE;
        CaptureResultExtras about = about(NONE, 0, NONE, 0, NONE, NONE);
        tell(() -> mApp.onDeviceError(code, about));
        synchronized (this) {
            mBroken = true;
            mBusy = false;
            notifyAll();
            try {
                while (!mClosed) wait();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private synchronized void end() {
        mBusy = false;
        mClosed = true;
        for (Stream stream : mStreams.values()) for (Sink sink : stream.sinks) Native.sinkClose(sink.handle);
        mStreams.clear();
        tell(mLast);
        notifyAll();
    }

    private CaptureResultExtras about(Shot shot, long frame, int stream) {
        return about(shot.request, shot.index, frame, 1, stream, mDone);
    }

    private static final java.lang.reflect.Field READERS =
            Native.field(CaptureResultExtras.class, "multiResConcurrentReadersStartInfo");
    private static final Object NO_READERS = java.lang.reflect.Array.newInstance(READERS.getType().getComponentType(), 0);

    /** Between processes Android reads these facts from a parcel, which always makes the list of readers; the constructor does not. */
    private static CaptureResultExtras about(int request, int index, long frame, int parts, int stream, long done) {
        CaptureResultExtras about = new CaptureResultExtras(request, index, 0, 0, frame, parts, stream, null, done, NONE, NONE, false, 0);
        try {
            READERS.set(about, NO_READERS);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        return about;
    }

    private void take(Shot shot, long frame, List<Object[]> targets, long picture, Size mode) {
        long time = System.nanoTime();
        CaptureResultExtras about = about(shot, frame, NONE);
        tell(() -> mApp.onCaptureStarted(about, time));
        boolean gone = false;
        for (Object[] target : targets) {
            Sink sink = (Sink) target[1];
            int error = sink.gone ? OsConstants.ENODEV : put(shot, sink, picture, mode, time);
            if (error == 0) continue;
            if (error == OsConstants.ENODEV) gone = sink.gone = true;
            else if (Main.sVerbose) System.err.println("engine: a picture was lost: " + OsConstants.errnoName(error));
            CaptureResultExtras lost = about(shot, frame, (int) target[0]);
            tell(() -> mApp.onDeviceError(BUFFER, lost));
        }
        CameraMetadataNative result = result(shot, frame, time);
        tell(() -> mApp.onResultReceived(CameraMetadataInfo.metadata(result), about, new PhysicalCaptureResultInfo[0]));
        if (!gone || !shot.repeating) return;
        synchronized (this) {  // its owner closed the surface, so there is nobody to repeat for
            if (mRepeating == null || mRepeatingId != shot.request) return;
            long last = stop();
            tell(() -> mApp.onRepeatingRequestError(last, shot.request));
        }
    }

    private int put(Shot shot, Sink sink, long picture, Size mode, long time) {
        double[] part = part(shot, mode, sink.width, sink.height);
        long patience = shot.repeating ? PATIENCE : PHOTO_PATIENCE;
        if (sink.format != Cameras.BLOB) {
            return Native.sinkPut(sink.handle, picture, part[0], part[1], part[2], part[3], sink.flip, time, patience);
        }
        byte[] dots = new byte[sink.width * sink.height * 3 / 2];
        Native.cameraCopy(picture, part[0], part[1], part[2], part[3], sink.flip, dots, sink.width, sink.height);
        byte[] photo = Photo.make(dots, sink.width, sink.height, shot.number(CaptureRequest.JPEG_QUALITY, 95) & 0xFF,
                shot.number(CaptureRequest.JPEG_ORIENTATION, 0), (Location) shot.settings.get(CaptureRequest.JPEG_GPS_LOCATION));
        return Native.sinkPutPhoto(sink.handle, photo, photo.length, time, patience);
    }

    private double[] part(Shot shot, Size mode, int width, int height) {
        Size all = mCamera.sizes[0];
        Rect crop = (Rect) shot.settings.get(CaptureRequest.SCALER_CROP_REGION);
        Object zoom = shot.settings.get(CaptureRequest.CONTROL_ZOOM_RATIO);
        double ratio = zoom == null ? 1 : Math.max(1, Math.min(Cameras.ZOOM, (Float) zoom));
        // As parts of what the camera sees: the middle, and how much of it.
        double x = 0.5, y = 0.5, share = 1;
        if (crop != null && crop.width() > 0 && crop.height() > 0) {
            x = crop.exactCenterX() / all.getWidth();
            y = crop.exactCenterY() / all.getHeight();
            share = Math.min(1, Math.max((double) crop.width() / all.getWidth(), (double) crop.height() / all.getHeight()));
        }
        x = 0.5 + (x - 0.5) / ratio;
        y = 0.5 + (y - 0.5) / ratio;
        return cut(mode, width, height, x, y, share / ratio);
    }

    /**
     * Which part of the picture a surface shows: {x, y, width, height}.  Nothing is stretched.
     * x, y: the middle, and share: how much, as parts of what the camera sees.
     */
    static double[] cut(Size mode, int width, int height, double x, double y, double share) {
        double wide = mode.getWidth() * share, high = mode.getHeight() * share;
        if (wide * height > high * width) wide = high * width / height;
        else high = wide * height / width;
        double left = Math.max(0, Math.min(mode.getWidth() - wide, x * mode.getWidth() - wide / 2));
        double top = Math.max(0, Math.min(mode.getHeight() - high, y * mode.getHeight() - high / 2));
        return new double[] {left, top, wide, high};
    }

    private CameraMetadataNative result(Shot shot, long frame, long time) {
        if (shot.result == null) {
            shot.result = new CameraMetadataNative(shot.settings);
            shot.result.set(CaptureResult.CONTROL_AWB_STATE, Boolean.TRUE.equals(shot.settings.get(CaptureRequest.CONTROL_AWB_LOCK)) ? 3 : 2);
            shot.result.set(CaptureResult.FLASH_STATE, 0);
            shot.result.set(CaptureResult.LENS_STATE, 0);
            shot.result.set(CaptureResult.REQUEST_PIPELINE_DEPTH, (byte) 1);
            shot.result.set(CaptureResult.STATISTICS_SCENE_FLICKER, 0);
        }
        // The camera focuses and measures the light by itself, all the time: what is asked for is done at once.
        int mode = shot.number(CaptureRequest.CONTROL_AF_MODE, 0), focus = shot.number(CaptureRequest.CONTROL_AF_TRIGGER, 0);
        if (focus == 1) mFocus = 4;  // focused, and locked
        else if (focus == 2) mFocus = 0;
        int light = shot.number(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, 0);
        if (light == 1) mMeasuring = 2;  // (apps wait until they have seen it begin and end)
        else if (light == 2) mMeasuring = 0;
        else if (mMeasuring > 0) mMeasuring--;
        CameraMetadataNative result = new CameraMetadataNative(shot.result);
        result.set(CaptureResult.CONTROL_AF_STATE, mode == 0 ? 0 : mFocus != 0 ? mFocus : mode >= 3 ? 2 : 0);
        result.set(CaptureResult.CONTROL_AE_STATE, mMeasuring > 0 ? 5
                : Boolean.TRUE.equals(shot.settings.get(CaptureRequest.CONTROL_AE_LOCK)) ? 3 : 2);
        result.set(CaptureResult.SENSOR_TIMESTAMP, time);
        result.set(CaptureResult.SYNC_FRAME_NUMBER, frame);
        return result;
    }
}
