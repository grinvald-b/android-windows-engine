// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.hardware.CameraInfo;
import android.hardware.CameraStatus;
import android.hardware.ICameraServiceListener;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.ICameraDeviceCallbacks;
import android.hardware.camera2.ICameraDeviceUser;
import android.hardware.camera2.impl.CameraMetadataNative;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfiguration;
import android.hardware.camera2.params.StreamConfigurationDuration;
import android.os.ServiceSpecificException;
import android.util.Range;
import android.util.Rational;
import android.util.Size;
import android.util.SizeF;

import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ICameraService: the cameras of Windows, as those of a phone.
 *
 * Many apps ask only for the camera on the back or only for the one on the front.
 * A computer with one camera has it on both sides; only one is open at a time.
 */
final class Cameras {
    // ICameraService
    static final int DENIED = 1, BAD = 3, GONE = 4, OFF = 6, IN_USE = 7, INVALID = 10;
    private static final int BACK = 1, FRONT = 0, OTHER = 2;
    private static final int PRESENT = 1, NOT_AVAILABLE = -2;
    /** Formats of pictures: photos, what the phone likes best, and YUV_420_888. */
    static final int BLOB = 0x21, PRIVATE = 0x22, YUV = 0x23;
    /** What an app calls a photo; the camera and the memory for it call it BLOB. */
    private static final int JPEG = 256;
    private static final long FRAME = 33_333_333;  // nanoseconds
    static final float ZOOM = 4;

    static final class Camera {
        final int device;  // its number in Windows
        final int side;
        /** What the camera itself makes, largest first. */
        final Size[] own;
        /** What apps can ask for. */
        final Size[] sizes;
        final CameraMetadataNative facts;

        Camera(int device, int side, Size[] own) {
            this.device = device;
            this.side = side;
            this.own = own;
            sizes = sizes(own);
            facts = facts(this);
        }

        boolean front() {
            return side == FRONT;
        }
    }

    /** A camera that an app has open. */
    interface Open {
        String id();

        /** Another part of the app opens a camera, which only one can have. */
        void evict();
    }

    static Cameras sSelf;
    private static List<Camera> sAll;
    private final List<ICameraServiceListener> mListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private Open mOpen;
    private boolean mReady;

    Cameras() {
        sSelf = this;
    }

    /** An app may ask often, and the cameras of a computer rarely change while it is open. */
    static synchronized List<Camera> all() {
        if (sAll != null) return sAll;
        List<Object[]> found = new ArrayList<>();
        try (FileInputStream in = new FileInputStream("/dev/engine/cameras")) {
            String[] lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n");
            for (int i = 0; i < lines.length; i++) {
                String[] parts = lines[i].split("\t", 2);
                List<Size> sizes = new ArrayList<>();
                for (String size : parts[0].split(" ")) {
                    String[] two = size.split("x");
                    if (two.length == 2) sizes.add(new Size(Integer.parseInt(two[0]), Integer.parseInt(two[1])));
                }
                if (!sizes.isEmpty()) found.add(new Object[] {i, parts.length > 1 ? parts[1] : "", sizes.toArray(new Size[0])});
            }
        } catch (java.io.IOException e) {
            System.err.println("engine: the cameras cannot be listed: " + e);
        }
        List<Camera> all = new ArrayList<>();
        int back = 0, front = 0;
        for (int i = 0; i < found.size(); i++) {
            String name = ((String) found.get(i)[1]).toLowerCase(Locale.ROOT);
            if (name.contains("rear") || name.contains("back")) back = i;
        }
        if (found.size() > 1) {
            if (back == 0 && !((String) found.get(0)[1]).toLowerCase(Locale.ROOT).matches(".*(rear|back).*")) back = 1;
            front = back == 0 ? 1 : 0;
        }
        if (!found.isEmpty()) {
            all.add(new Camera((int) found.get(back)[0], BACK, (Size[]) found.get(back)[2]));
            all.add(new Camera((int) found.get(front)[0], FRONT, (Size[]) found.get(front)[2]));
            for (int i = 0; i < found.size(); i++) {
                if (i != back && i != front) all.add(new Camera((int) found.get(i)[0], OTHER, (Size[]) found.get(i)[2]));
            }
        }
        return sAll = all;
    }

    /** What the phone says that it has.  (Each app asks when it starts: this opens no camera.) */
    static Set<String> features() {
        boolean any;
        try (FileInputStream in = new FileInputStream("/dev/engine/cameras-there")) {
            any = in.read() >= 0;
        } catch (java.io.FileNotFoundException e) {
            any = false;  // (a real Linux, where tests compare the pictures, has none of the engine's devices)
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        return !any ? Set.of() : Set.of(PackageManager.FEATURE_CAMERA_ANY, PackageManager.FEATURE_CAMERA,
                PackageManager.FEATURE_CAMERA_FRONT, PackageManager.FEATURE_CAMERA_AUTOFOCUS);
    }

    private static Size[] sizes(Size[] own) {
        List<Size> all = new ArrayList<>();
        int width = 0, height = 0;
        for (Size size : own) {
            if (size.getWidth() % 2 == 0 && size.getHeight() % 2 == 0 && !all.contains(size)) all.add(size);
            width = Math.max(width, size.getWidth());
            height = Math.max(height, size.getHeight());
        }
        int[] known = {1920, 1080, 1440, 1080, 1280, 960, 1280, 720, 1024, 768, 800, 600, 720, 480, 640, 480, 640, 360,
                352, 288, 320, 240, 176, 144};
        for (int i = 0; i < known.length; i += 2) {
            Size size = new Size(known[i], known[i + 1]);
            if (known[i] <= width && known[i + 1] <= height && !all.contains(size)) all.add(size);
        }
        all.sort((a, b) -> Long.compare((long) b.getWidth() * b.getHeight(), (long) a.getWidth() * a.getHeight()));
        return all.toArray(new Size[0]);
    }

    // ---------------------------------------------------------------- facts about a camera
    private static int[] tags(String... names) {
        int[] tags = new int[names.length];
        for (int i = 0; i < names.length; i++) tags[i] = CameraMetadataNative.getTag(names[i]);
        return tags;
    }

    private static final class Facts {
        final CameraMetadataNative all = new CameraMetadataNative();
        final List<Integer> tags = new ArrayList<>();

        void put(CameraCharacteristics.Key key, Object value) {
            all.set(key, value);
            tags.add(CameraMetadataNative.getTag(key.getName()));
        }
    }

    private static CameraMetadataNative facts(Camera camera) {
        Size most = camera.sizes[0];
        Rect array = new Rect(0, 0, most.getWidth(), most.getHeight());
        int[] formats = {PRIVATE, YUV, BLOB};
        List<StreamConfiguration> kinds = new ArrayList<>();
        List<StreamConfigurationDuration> frames = new ArrayList<>(), stalls = new ArrayList<>();
        for (int format : formats) {
            for (Size size : camera.sizes) {
                int width = size.getWidth(), height = size.getHeight();
                kinds.add(new StreamConfiguration(format, width, height, false));
                frames.add(new StreamConfigurationDuration(format, width, height, FRAME));
                stalls.add(new StreamConfigurationDuration(format, width, height, format == BLOB ? 2 * FRAME : 0));
            }
        }
        // (A sensor of 1/4 inch and a lens that sees 65 degrees, as webcams have; Windows does not tell.)
        float wide = 3.6f, focal = 2.8f;

        Facts f = new Facts();
        f.put(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL, 0);  // limited: nobody can set the exposure
        f.put(CameraCharacteristics.INFO_SESSION_CONFIGURATION_QUERY_VERSION, 34);
        f.put(CameraCharacteristics.LENS_FACING, camera.side);
        f.put(CameraCharacteristics.SENSOR_ORIENTATION, 0);
        f.put(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE, array);
        f.put(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE, array);
        f.put(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE, most);
        f.put(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE, new SizeF(wide, wide * most.getHeight() / most.getWidth()));
        f.put(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE, 0);
        f.put(CameraCharacteristics.SENSOR_AVAILABLE_TEST_PATTERN_MODES, new int[] {0});
        f.put(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS, new float[] {focal});
        f.put(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES, new float[] {2.0f});
        f.put(CameraCharacteristics.LENS_INFO_AVAILABLE_FILTER_DENSITIES, new float[] {0});
        f.put(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION, new int[] {0});
        f.put(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE, 1f);
        f.put(CameraCharacteristics.LENS_INFO_HYPERFOCAL_DISTANCE, 1f);
        f.put(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION, 0);
        f.put(CameraCharacteristics.FLASH_INFO_AVAILABLE, false);
        f.put(CameraCharacteristics.CONTROL_AVAILABLE_MODES, new int[] {0, 1});
        f.put(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES, new int[] {1});
        f.put(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES, new int[] {3});
        f.put(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES, new Range[] {new Range(15, 30), new Range(30, 30)});
        f.put(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE, new Range(0, 0));
        f.put(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP, new Rational(0, 1));
        f.put(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE, true);
        f.put(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, new int[] {0, 1, 3, 4});
        f.put(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES, new int[] {1});
        f.put(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE, true);
        f.put(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS, new int[] {0});
        f.put(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES, new int[] {0});
        f.put(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES, new int[] {0});
        f.put(CameraCharacteristics.CONTROL_MAX_REGIONS, new int[] {0, 0, 0});
        f.put(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE, new Range(1f, ZOOM));
        f.put(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES, new int[] {0, 1, 2});
        f.put(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, new int[] {0, 1, 2});
        f.put(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES, new int[] {0, 1, 2});
        f.put(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, new int[] {0, 1, 2});
        f.put(CameraCharacteristics.SHADING_AVAILABLE_MODES, new int[] {0, 1, 2});
        f.put(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES, new int[] {1, 2});
        f.put(CameraCharacteristics.JPEG_AVAILABLE_THUMBNAIL_SIZES, new Size[] {new Size(0, 0), new Size(160, 120), new Size(320, 240)});
        f.put(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES, new int[] {0});
        f.put(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES, new int[] {0});
        f.put(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT, 0);
        f.put(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES, new int[] {0});
        f.put(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_STREAMS, new int[] {0, 3, 1});
        f.put(CameraCharacteristics.REQUEST_PARTIAL_RESULT_COUNT, 1);
        f.put(CameraCharacteristics.REQUEST_PIPELINE_MAX_DEPTH, (byte) 4);
        f.put(CameraCharacteristics.SYNC_MAX_LATENCY, 0);
        f.put(CameraCharacteristics.SCALER_CROPPING_TYPE, 1);
        f.put(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM, ZOOM);
        f.put(CameraCharacteristics.SCALER_AVAILABLE_ROTATE_AND_CROP_MODES, new int[] {0});
        f.put(CameraCharacteristics.SCALER_AVAILABLE_STREAM_CONFIGURATIONS, kinds.toArray(new StreamConfiguration[0]));
        f.put(CameraCharacteristics.SCALER_AVAILABLE_MIN_FRAME_DURATIONS, frames.toArray(new StreamConfigurationDuration[0]));
        f.put(CameraCharacteristics.SCALER_AVAILABLE_STALL_DURATIONS, stalls.toArray(new StreamConfigurationDuration[0]));
        f.put(CameraCharacteristics.REQUEST_AVAILABLE_SESSION_KEYS, tags("android.control.aeTargetFpsRange"));
        String[] settings = {"android.colorCorrection.aberrationMode", "android.control.aeAntibandingMode",
                "android.control.aeExposureCompensation", "android.control.aeLock", "android.control.aeMode",
                "android.control.aePrecaptureTrigger", "android.control.aeTargetFpsRange", "android.control.afMode",
                "android.control.afTrigger", "android.control.awbLock", "android.control.awbMode",
                "android.control.captureIntent", "android.control.effectMode", "android.control.mode",
                "android.control.sceneMode", "android.control.videoStabilizationMode", "android.control.zoomRatio",
                "android.edge.mode", "android.flash.mode", "android.hotPixel.mode", "android.jpeg.gpsCoordinates",
                "android.jpeg.gpsProcessingMethod", "android.jpeg.gpsTimestamp", "android.jpeg.orientation",
                "android.jpeg.quality", "android.jpeg.thumbnailQuality", "android.jpeg.thumbnailSize",
                "android.lens.aperture", "android.lens.focalLength", "android.lens.opticalStabilizationMode",
                "android.noiseReduction.mode", "android.scaler.cropRegion", "android.scaler.rotateAndCrop",
                "android.sensor.testPatternMode", "android.shading.mode", "android.statistics.faceDetectMode",
                "android.statistics.lensShadingMapMode", "android.tonemap.mode"};
        String[] results = java.util.Arrays.copyOf(settings, settings.length + 9);
        System.arraycopy(new String[] {"android.control.aeState", "android.control.afState", "android.control.awbState",
                "android.flash.state", "android.lens.state", "android.request.pipelineDepth", "android.sensor.timestamp",
                "android.statistics.sceneFlicker", "android.sync.frameNumber"}, 0, results, settings.length, 9);
        f.put(CameraCharacteristics.REQUEST_AVAILABLE_REQUEST_KEYS, tags(settings));
        f.put(CameraCharacteristics.REQUEST_AVAILABLE_RESULT_KEYS, tags(results));
        f.tags.add(CameraMetadataNative.getTag("android.request.availableCharacteristicsKeys"));
        f.all.set(CameraCharacteristics.REQUEST_AVAILABLE_CHARACTERISTICS_KEYS, f.tags.stream().mapToInt(i -> i).toArray());
        return f.all;
    }

    /** What an app begins with for a preview (1), a photo (2), a film (3), a photo while filming (4)... */
    static CameraMetadataNative settings(Camera camera, int kind) {
        if (kind < 1 || kind > 5) throw new ServiceSpecificException(BAD, "no settings of kind " + kind);
        boolean film = kind == 3 || kind == 4, photo = kind == 2;
        CameraMetadataNative all = new CameraMetadataNative();
        all.set(CaptureRequest.CONTROL_MODE, 1);
        all.set(CaptureRequest.CONTROL_CAPTURE_INTENT, kind);
        all.set(CaptureRequest.CONTROL_AE_MODE, 1);
        all.set(CaptureRequest.CONTROL_AE_LOCK, false);
        all.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, 3);
        all.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, 0);
        all.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, 0);
        all.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, film ? new Range(30, 30) : new Range(15, 30));
        all.set(CaptureRequest.CONTROL_AF_MODE, film ? 3 : 4);
        all.set(CaptureRequest.CONTROL_AF_TRIGGER, 0);
        all.set(CaptureRequest.CONTROL_AWB_MODE, 1);
        all.set(CaptureRequest.CONTROL_AWB_LOCK, false);
        all.set(CaptureRequest.CONTROL_EFFECT_MODE, 0);
        all.set(CaptureRequest.CONTROL_SCENE_MODE, 0);
        all.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, 0);
        all.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f);
        all.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, photo ? 2 : 1);
        all.set(CaptureRequest.EDGE_MODE, photo ? 2 : 1);
        all.set(CaptureRequest.HOT_PIXEL_MODE, photo ? 2 : 1);
        all.set(CaptureRequest.NOISE_REDUCTION_MODE, photo ? 2 : 1);
        all.set(CaptureRequest.SHADING_MODE, photo ? 2 : 1);
        all.set(CaptureRequest.TONEMAP_MODE, photo ? 2 : 1);
        all.set(CaptureRequest.FLASH_MODE, 0);
        all.set(CaptureRequest.JPEG_ORIENTATION, 0);
        all.set(CaptureRequest.JPEG_QUALITY, (byte) 95);
        all.set(CaptureRequest.JPEG_THUMBNAIL_QUALITY, (byte) 90);
        all.set(CaptureRequest.JPEG_THUMBNAIL_SIZE, new Size(0, 0));
        all.set(CaptureRequest.LENS_APERTURE, 2.0f);
        all.set(CaptureRequest.LENS_FOCAL_LENGTH, 2.8f);
        all.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, 0);
        all.set(CaptureRequest.SCALER_CROP_REGION, new Rect(0, 0, camera.sizes[0].getWidth(), camera.sizes[0].getHeight()));
        all.set(CaptureRequest.SCALER_ROTATE_AND_CROP, 0);
        all.set(CaptureRequest.SENSOR_TEST_PATTERN_MODE, 0);
        all.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, 0);
        all.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, 0);
        return all;
    }

    /** Whether a camera can fill these surfaces. */
    static void check(Camera camera, OutputConfiguration output) {
        int format = output.getConfiguredFormat();  // (as an app calls it)
        if (format == JPEG || format == YUV) {
            if (!java.util.Arrays.asList(camera.sizes).contains(output.getConfiguredSize())) {
                throw new ServiceSpecificException(BAD, "no pictures of " + output.getConfiguredSize());
            }
        } else if (format != PRIVATE && (format < 1 || format > 5)) {
            throw new ServiceSpecificException(BAD, "no pictures of format " + format);
        }
        if (output.getPhysicalCameraId() != null) throw new ServiceSpecificException(BAD, "the camera has no parts");
    }

    // ---------------------------------------------------------------- ICameraService
    private static Camera find(String id) {
        List<Camera> all = all();
        for (int i = 0; i < all.size(); i++) if (id.equals(String.valueOf(i))) return all.get(i);
        throw new ServiceSpecificException(BAD, "no camera " + id);
    }

    CameraStatus[] addListener(ICameraServiceListener listener) {
        mListeners.add(listener);
        CameraStatus[] result = new CameraStatus[all().size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = new CameraStatus();
            result[i].cameraId = String.valueOf(i);
            result[i].status = PRESENT;
            result[i].unavailablePhysicalCameras = new String[0];
            result[i].clientPackage = "";
        }
        return result;
    }

    void removeListener(ICameraServiceListener listener) {
        mListeners.remove(listener);
    }

    int getNumberOfCameras(int type, Object client, int policy) {
        return all().size();
    }

    CameraInfo getCameraInfo(int id, Object compatibility, Object client, int policy) {
        CameraInfo info = new CameraInfo();
        info.info.facing = find(String.valueOf(id)).front() ? 1 : 0;
        info.info.orientation = 0;
        return info;
    }

    CameraMetadataNative getCameraCharacteristics(String id, int target, Object compatibility, Object client, int policy) {
        return new CameraMetadataNative(find(id).facts);
    }

    CameraMetadataNative getSessionCharacteristics(String id, int target, Object compatibility, SessionConfiguration session,
            Object client, int policy) {
        return new CameraMetadataNative(find(id).facts);
    }

    CameraMetadataNative createDefaultRequest(String id, int kind, Object client, int policy) {
        return settings(find(id), kind);
    }

    boolean isSessionConfigurationWithParametersSupported(String id, int target, SessionConfiguration session, Object client,
            int policy) {
        return supported(find(id), session);
    }

    static boolean supported(Camera camera, SessionConfiguration session) {
        if (session.getInputConfiguration() != null || session.getSessionType() != 0) return false;
        for (Object output : session.getOutputConfigurations()) {
            try {
                check(camera, (OutputConfiguration) output);
            } catch (ServiceSpecificException e) {
                return false;
            }
        }
        return true;
    }

    void setTorchMode(String id, boolean on, Object client, Object source, int policy) {
        find(id);
        throw new ServiceSpecificException(BAD, "the camera has no flash");
    }

    void turnOnTorchWithStrengthLevel(String id, int level, Object client, Object source, int policy) {
        setTorchMode(id, true, client, source, policy);
    }

    int getTorchStrengthLevel(String id, Object source, int policy) {
        setTorchMode(id, true, null, source, policy);
        return 0;
    }

    ICameraDeviceUser connectDevice(ICameraDeviceCallbacks callbacks, String id, int score, int target, Object compatibility,
            Object client, int policy, boolean shared) {
        Camera camera = find(id);
        if (Permissions.check("android.permission.CAMERA") != PackageManager.PERMISSION_GRANTED) {
            throw new ServiceSpecificException(DENIED, "the app does not have the permission for the camera");
        }
        if (shared) throw new ServiceSpecificException(BAD, "the camera is not shared");
        makeRoom();
        synchronized (this) {
            if (!mReady) {
                // Results are handed over as they are, not through a queue in shared memory.
                Native.replaceSome(android.hardware.camera2.impl.CameraDeviceImpl.class,
                        Map.of("nativeCreateFMQReader", "Zero", "nativeClose", "Zero"));
                mReady = true;
            }
        }
        CameraWork work = new CameraWork(this, camera, id, callbacks);
        opened(work);
        return Services.make(ICameraDeviceUser.class, work);
    }

    void makeRoom() {
        Open before;
        synchronized (this) {
            before = mOpen;
            mOpen = null;
        }
        if (before != null) before.evict();
    }

    void opened(Open work) {
        synchronized (this) {
            mOpen = work;
        }
        status(NOT_AVAILABLE, work.id());
    }

    /** A device was closed.  On the thread that tells its app. */
    void closed(Open work, String id) {
        synchronized (this) {
            if (mOpen == work) mOpen = null;
            else if (mOpen != null && mOpen.id().equals(id)) return;
        }
        status(PRESENT, id);
    }

    private void status(int status, String id) {
        for (ICameraServiceListener listener : mListeners) listener.onStatusChanged(status, id, 0);
    }
}
