// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaMetadataRetriever;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The camera of the phone: photos and films, which go to the folder DCIM/Camera that all apps share.
 *
 * Another app can ask for one photo or film (ACTION_IMAGE_CAPTURE, ACTION_VIDEO_CAPTURE).  It gives an open file for it
 * (OUTPUT, by framework/java/engine/Capture.java), so this app needs no right to anything of that one.
 *
 * What the camera does happens on a thread of its own (mWork), and what the person sees on the main one.
 */
public final class CameraActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final String OUTPUT = "engine.output";
    private static final String FOLDER = "DCIM/Camera/";
    private static final int CAMERA = 1, SOUND = 2, MOST = 1920 * 1080;

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private CameraManager mManager;
    private HandlerThread mThread;
    private Handler mWork;

    // For another app, or nulls.
    private boolean mFor, mOnly;            // for another app; and only films or only photos then
    private ParcelFileDescriptor mOutput;
    private byte[] mTaken;                  // the photo that the person looks at

    // The screen.
    private TextureView mView;
    private FrameLayout mStage;
    private ImageView mShutter, mLast, mReview, mTurn, mTimer;
    private TextView mPhoto, mFilm, mClock, mWords;
    private LinearLayout mTools, mChoice;
    private volatile boolean mFilms, mShown;
    private boolean mAsked;
    private int mWait;                      // seconds of the timer
    private Uri mLastUri;

    // The camera, on its thread.
    private String[] mIds = {};
    private volatile int mWhich;
    private CameraDevice mDevice;
    private CameraCaptureSession mSession;
    private volatile CameraCharacteristics mFacts;
    private ImageReader mPhotos;
    private volatile Size mSize;
    private Surface mPreview;
    private int mTime, mAsks;               // count openings and sessions: what an earlier one says later is of no use
    private MediaRecorder mRecorder;
    private Uri mFilmUri;
    private ParcelFileDescriptor mFilmFile;
    private volatile long mBegan;                    // when the film began, or 0 (also read by the main thread)

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        mManager = getSystemService(CameraManager.class);
        Intent intent = getIntent();
        String action = String.valueOf(intent.getAction());
        mFor = action.equals(MediaStore.ACTION_IMAGE_CAPTURE) || action.equals(MediaStore.ACTION_VIDEO_CAPTURE);
        mOnly = mFor;
        mFilms = action.equals(MediaStore.ACTION_VIDEO_CAPTURE) || action.equals(MediaStore.INTENT_ACTION_VIDEO_CAMERA);
        mOutput = mFor ? intent.getParcelableExtra(OUTPUT, ParcelFileDescriptor.class) : null;
        if (state != null) {
            mFilms = state.getBoolean("films");
            mWhich = state.getInt("which");
            mAsked = state.getBoolean("asked");
        } else if (intent.getIntExtra("android.intent.extras.CAMERA_FACING", 0) == 1
                || intent.getIntExtra("android.intent.extras.LENS_FACING_FRONT", 0) == 1 || intent.getBooleanExtra("android.intent.extra.USE_FRONT_CAMERA", false)) {
            mWhich = -1;  // (the front one, when it is known which that is)
        }
        build();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("films", mFilms);
        state.putInt("which", mWhich);
        state.putBoolean("asked", mAsked);
    }

    // ---------------------------------------------------------------- the screen
    private void build() {
        getWindow().getDecorView().setBackgroundColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().getInsetsController().setSystemBarsAppearance(0, android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout all = Ui.column(this);
        all.setBackgroundColor(Color.BLACK);
        all.setFitsSystemWindows(true);

        mStage = new FrameLayout(this) {
            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                super.onLayout(changed, left, top, right, bottom);
                fit(right - left, bottom - top);
            }
        };
        mView = new TextureView(this);
        mView.setSurfaceTextureListener(this);
        mStage.addView(mView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        mReview = new ImageView(this);
        mReview.setBackgroundColor(Color.BLACK);
        mReview.setVisibility(View.GONE);
        mStage.addView(mReview, new FrameLayout.LayoutParams(-1, -1));
        mWords = Ui.text(this, "", 16, Color.WHITE);
        mWords.setGravity(Gravity.CENTER);
        mWords.setTextAlignment(View.TEXT_ALIGNMENT_GRAVITY);
        Ui.pad(mWords, 32, 16, 32, 16);
        mStage.addView(mWords, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        mClock = Ui.text(this, "", 15, Color.WHITE);
        mClock.setBackground(Ui.round(this, 0xCCC62828, 14));
        Ui.pad(mClock, 14, 5, 14, 5);
        mClock.setVisibility(View.GONE);
        FrameLayout.LayoutParams above = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        above.topMargin = Ui.dp(this, 14);
        mStage.addView(mClock, above);
        mTimer = sign(R.drawable.timer, R.string.timer_off, v -> {
            mWait = mWait == 0 ? 3 : mWait == 3 ? 10 : 0;
            CharSequence says = mWait == 0 ? getText(R.string.timer_off) : getString(R.string.timer_on, mWait);
            v.setContentDescription(says);
            v.setTooltipText(says);
            mTimer.setImageTintList(ColorStateList.valueOf(mWait == 0 ? Color.WHITE : 0xFFFFC94D));
        });
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44), Gravity.TOP | Gravity.END);
        corner.setMargins(0, Ui.dp(this, 8), 0, 0);
        corner.setMarginEnd(Ui.dp(this, 8));
        mStage.addView(mTimer, corner);
        all.addView(mStage, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout modes = Ui.row(this);
        modes.setGravity(Gravity.CENTER);
        mPhoto = mode(R.string.photo, false);
        mFilm = mode(R.string.film, true);
        modes.addView(mPhoto);
        modes.addView(mFilm, Ui.margin(new LinearLayout.LayoutParams(-2, -2), this, 8, 0, 0, 0));
        modes.setVisibility(mOnly ? View.GONE : View.VISIBLE);
        all.addView(modes, Ui.margin(Ui.wide(), this, 0, 12, 0, 0));

        FrameLayout below = new FrameLayout(this);
        mTools = Ui.row(this);
        mTools.setGravity(Gravity.CENTER);
        mLast = new ImageView(this);
        mLast.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mLast.setBackground(Ui.round(this, 0xFF2A2A2A, 24));
        Ui.corners(mLast, 24);
        mLast.setContentDescription(getText(R.string.last_one));
        mLast.setTooltipText(getText(R.string.last_one));
        mLast.setOnClickListener(v -> look());
        mLast.setVisibility(View.INVISIBLE);
        mTools.addView(mLast, new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
        mShutter = new ImageView(this);
        mShutter.setFocusable(true);
        mShutter.setOnClickListener(v -> press());
        mTools.addView(mShutter, Ui.margin(new LinearLayout.LayoutParams(Ui.dp(this, 76), Ui.dp(this, 76)), this, 44, 0, 44, 0));
        mTurn = sign(R.drawable.turn, R.string.other_camera, v -> {
            mWork.post(() -> {
                if (mIds.length < 2 || mBegan != 0) return;
                mWhich = (mWhich + 1) % mIds.length;
                open();
            });
        });
        mTurn.setBackground(Ui.touch(this, 0xFF2A2A2A, 24));
        mTurn.setVisibility(View.INVISIBLE);
        mTools.addView(mTurn, new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
        below.addView(mTools, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        mChoice = Ui.row(this);
        mChoice.setGravity(Gravity.CENTER);
        mChoice.addView(Ui.button(this, R.string.take_again, false, v -> again()));
        mChoice.addView(Ui.button(this, R.string.use_it, true, v -> use()), Ui.margin(new LinearLayout.LayoutParams(-2, -2), this, 14, 0, 0, 0));
        mChoice.setVisibility(View.GONE);
        below.addView(mChoice, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        all.addView(below, Ui.margin(new LinearLayout.LayoutParams(-1, Ui.dp(this, 84)), this, 0, 12, 0, 20));
        setContentView(all);
        looks();
    }

    private ImageView sign(int icon, int words, View.OnClickListener click) {
        ImageView v = Ui.sign(this, icon, words, click);
        v.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        return v;
    }

    private TextView mode(int words, boolean films) {
        TextView t = Ui.text(this, getText(words), 15, Color.WHITE);
        t.setTypeface(Ui.MEDIUM);
        Ui.pad(t, 18, 7, 18, 7);
        t.setFocusable(true);
        t.setOnClickListener(v -> {
            if (mFilms == films || mBegan != 0) return;
            mFilms = films;
            looks();
            if (mWork != null) mWork.post(this::show);
        });
        return t;
    }

    /** What is chosen, on the buttons. */
    private void looks() {
        for (TextView t : new TextView[] {mPhoto, mFilm}) {
            boolean on = t == mFilm == mFilms;
            t.setSelected(on);
            t.setTextColor(on ? Color.BLACK : Color.WHITE);
            t.setBackground(Ui.touch(this, on ? Color.WHITE : Color.TRANSPARENT, 18));
        }
        boolean runs = mBegan != 0;
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setStroke(Ui.dp(this, 4), Color.WHITE);
        GradientDrawable inside = new GradientDrawable();
        inside.setColor(mFilms ? 0xFFE53935 : Color.WHITE);
        inside.setCornerRadius(Ui.dp(this, runs ? 7 : 40));
        mShutter.setBackground(ring);
        mShutter.setImageDrawable(inside);
        int gap = Ui.dp(this, runs ? 24 : 9);
        mShutter.setPadding(gap, gap, gap, gap);
        CharSequence says = getText(!mFilms ? R.string.take_photo : runs ? R.string.end_film : R.string.begin_film);
        mShutter.setContentDescription(says);
        mShutter.setTooltipText(says);
    }

    /** The whole picture, in its own shape. */
    private void fit(int width, int height) {
        Size size = mSize;
        if (size == null || width <= 0 || height <= 0) return;
        boolean lies = turned() % 180 != 0;
        float w = lies ? size.getHeight() : size.getWidth(), h = lies ? size.getWidth() : size.getHeight();
        float by = Math.min(width / w, height / h);
        int wide = Math.round(w * by), high = Math.round(h * by);
        ViewGroup.LayoutParams p = mView.getLayoutParams();
        if (p.width == wide && p.height == high) return;
        mMain.post(() -> {
            p.width = wide;
            p.height = high;
            mView.setLayoutParams(p);
        });
    }

    private void say(int words) {
        mMain.post(() -> {
            mWords.setText(words == 0 ? "" : getText(words));
            mWords.setVisibility(words == 0 ? View.GONE : View.VISIBLE);
            mShutter.setEnabled(words == 0);
            mShutter.setAlpha(words == 0 ? 1 : 0.4f);
        });
    }

    // ---------------------------------------------------------------- coming and going
    @Override protected void onResume() {
        super.onResume();
        mShown = true;
        mThread = new HandlerThread("camera");
        mThread.start();
        mWork = new Handler(mThread.getLooper());
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!mAsked) {
                mAsked = true;
                requestPermissions(new String[] {Manifest.permission.CAMERA}, CAMERA);
            } else {
                say(R.string.camera_not_allowed);
            }
            return;
        }
        mWork.post(this::open);
        if (!mFor) mWork.post(this::last);
    }

    @Override protected void onPause() {
        super.onPause();
        mShown = false;
        mMain.removeCallbacks(mCounts);
        mMain.removeCallbacks(mTicks);
        mClock.setVisibility(View.GONE);
        HandlerThread thread = mThread;
        mWork.post(() -> {
            if (mBegan != 0) end();
            close();
        });
        thread.quitSafely();
        try {
            thread.join(4000);  // (the next one that wants the camera finds it free)
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (mOutput != null && isFinishing()) shut(mOutput);
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        // (onResume comes after this one for the camera, and opens it.)
        if (request == SOUND && mShown) mWork.post(this::begin);
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        if (mShown && mWork != null) mWork.post(this::show);
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {}

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        return true;
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}

    // ---------------------------------------------------------------- the camera
    private void close() {
        mTime++;
        mSession = null;
        if (mDevice != null) mDevice.close();
        mDevice = null;
        if (mPhotos != null) mPhotos.close();
        mPhotos = null;
        if (mPreview != null) mPreview.release();
        mPreview = null;
    }

    private void open() {
        close();
        try {
            mIds = mManager.getCameraIdList();
            if (mIds.length == 0) {
                say(R.string.no_camera);
                return;
            }
            if (mWhich < 0) {
                mWhich = 0;
                for (int i = 0; i < mIds.length; i++) {
                    Integer looks = mManager.getCameraCharacteristics(mIds[i]).get(CameraCharacteristics.LENS_FACING);
                    if (looks != null && looks == CameraCharacteristics.LENS_FACING_FRONT) mWhich = i;
                }
            }
            mWhich = Math.min(mWhich, mIds.length - 1);
            mFacts = mManager.getCameraCharacteristics(mIds[mWhich]);
            boolean more = mIds.length > 1;
            mMain.post(() -> mTurn.setVisibility(more ? View.VISIBLE : View.INVISIBLE));
            int time = mTime;
            mManager.openCamera(mIds[mWhich], new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice device) {
                    if (time != mTime) {
                        device.close();
                        return;
                    }
                    mDevice = device;
                    say(0);
                    show();
                }

                @Override public void onDisconnected(CameraDevice device) {
                    lost(device, time);
                }

                @Override public void onError(CameraDevice device, int error) {
                    System.err.println("camera: error " + error);
                    lost(device, time);
                }
            }, mWork);
        } catch (CameraAccessException | SecurityException e) {
            System.err.println("camera: it does not open: " + e);
            say(R.string.camera_busy);
        }
    }

    private void lost(CameraDevice device, int time) {
        device.close();
        if (time != mTime) return;
        if (mBegan != 0) end();
        close();
        say(R.string.camera_busy);
    }

    private static long area(Size s) {
        return (long) s.getWidth() * s.getHeight();
    }

    /** The largest one below `most` that has the shape of `like`, if that is given. */
    private static Size best(Size[] sizes, long most, Size like) {
        Size best = null;
        for (Size s : sizes == null ? new Size[0] : sizes) {
            if (area(s) > most) continue;
            if (like != null && Math.abs((double) s.getWidth() / s.getHeight() - (double) like.getWidth() / like.getHeight()) > 0.02) continue;
            if (best == null || area(s) > area(best)) best = s;
        }
        return best;
    }

    /** How far the picture of the camera has to be turned to stand upright, with the clock. */
    private int turned() {
        CameraCharacteristics facts = mFacts;
        Integer sensor = facts == null ? null : facts.get(CameraCharacteristics.SENSOR_ORIENTATION), looks = facts == null ? null : facts.get(CameraCharacteristics.LENS_FACING);
        int window = getDisplay() == null ? 0 : getDisplay().getRotation() * 90, camera = sensor == null ? 0 : sensor;
        return (looks != null && looks == CameraCharacteristics.LENS_FACING_FRONT ? camera + window : camera - window + 360) % 360;
    }

    /** Shows what the camera sees, ready for a photo or a film. */
    private void show() {
        SurfaceTexture texture = mView.getSurfaceTexture();
        if (mDevice == null || texture == null || mBegan != 0) return;
        StreamConfigurationMap map = mFacts.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size photo = best(map.getOutputSizes(ImageFormat.JPEG), Long.MAX_VALUE, null);
        Size film = best(map.getOutputSizes(MediaRecorder.class), low() ? 640 * 480 : MOST, null);
        Size wanted = mFilms ? film : photo;
        if (wanted == null) {
            say(R.string.camera_busy);
            return;
        }
        Size seen = best(map.getOutputSizes(SurfaceTexture.class), MOST, wanted);
        if (seen == null) seen = best(map.getOutputSizes(SurfaceTexture.class), MOST, null);
        mSize = mFilms ? film : seen;
        texture.setDefaultBufferSize(seen.getWidth(), seen.getHeight());
        if (mPreview != null) mPreview.release();
        mPreview = new Surface(texture);
        if (mPhotos != null) mPhotos.close();
        mPhotos = null;
        List<Surface> to = new ArrayList<>(List.of(mPreview));
        if (!mFilms) {
            mPhotos = ImageReader.newInstance(photo.getWidth(), photo.getHeight(), ImageFormat.JPEG, 2);
            mPhotos.setOnImageAvailableListener(this::taken, mWork);
            to.add(mPhotos.getSurface());
        }
        mMain.post(() -> fit(mStage.getWidth(), mStage.getHeight()));
        session(to, CameraDevice.TEMPLATE_PREVIEW, List.of(mPreview), null);
    }

    private void session(List<Surface> to, int kind, List<Surface> always, Runnable then) {
        CameraDevice device = mDevice;
        int ask = ++mAsks;  // (the next session ends this one, maybe before it has begun)
        try {
            mSession = null;
            device.createCaptureSession(to, new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession session) {
                    if (device != mDevice || ask != mAsks) return;
                    mSession = session;
                    try {
                        CaptureRequest.Builder show = device.createCaptureRequest(kind);
                        for (Surface one : always) show.addTarget(one);
                        session.setRepeatingRequest(show.build(), null, mWork);
                        if (then != null) then.run();
                    } catch (CameraAccessException | IllegalStateException e) {
                        failed(e);
                    }
                }

                @Override public void onConfigureFailed(CameraCaptureSession session) {
                    if (device == mDevice && ask == mAsks) failed(new IOException("the camera refuses these sizes"));
                }
            }, mWork);
        } catch (CameraAccessException | IllegalStateException e) {
            failed(e);
        }
    }

    private void failed(Exception e) {
        System.err.println("camera: " + e);
        say(R.string.camera_busy);
    }

    // ---------------------------------------------------------------- photos
    private void press() {
        if (mWork == null || !mShown) return;
        if (mBegan != 0) {
            mWork.post(this::end);
            return;
        }
        if (mClock.getVisibility() == View.VISIBLE) {  // (the timer runs: another press ends it)
            mMain.removeCallbacks(mCounts);
            mClock.setVisibility(View.GONE);
            return;
        }
        mLeft = mWait;
        mCounts.run();
    }

    private int mLeft;
    private final Runnable mCounts = new Runnable() {
        @Override public void run() {
            mClock.setVisibility(mLeft > 0 ? View.VISIBLE : View.GONE);
            mClock.setText(String.valueOf(mLeft));
            if (mLeft-- > 0) {
                mMain.postDelayed(this, 1000);
            } else if (!mFilms) {
                mShutter.setEnabled(false);
                mWork.post(CameraActivity.this::take);
            } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED && !mAskedSound) {
                mAskedSound = true;  // (without it a film has no sound)
                requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, SOUND);
            } else {
                mWork.post(CameraActivity.this::begin);
            }
        }
    };
    private boolean mAskedSound;

    private void ready() {
        mMain.post(() -> mShutter.setEnabled(true));
    }

    private void take() {
        if (mSession == null || mPhotos == null) {
            ready();
            return;
        }
        try {
            CaptureRequest.Builder one = mDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            one.addTarget(mPhotos.getSurface());
            one.set(CaptureRequest.JPEG_ORIENTATION, turned());
            one.set(CaptureRequest.JPEG_QUALITY, (byte) 93);
            mSession.capture(one.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureFailed(CameraCaptureSession session, CaptureRequest request, CaptureFailure failure) {
                    problem(new IOException("the camera gave no picture"));
                }
            }, mWork);
            mMain.post(() -> {  // (it blinks)
                mView.setAlpha(0.15f);
                mView.animate().alpha(1).setDuration(220).start();
            });
        } catch (CameraAccessException | IllegalStateException e) {
            problem(e);
        }
    }

    private void taken(ImageReader reader) {
        byte[] data;
        try (Image image = reader.acquireNextImage()) {
            if (image == null) return;
            ByteBuffer from = image.getPlanes()[0].getBuffer();
            data = new byte[from.remaining()];
            from.get(data);
        }
        if (mFor) {
            mTaken = data;
            Bitmap seen = small(data, 1600);
            mMain.post(() -> review(seen));
        } else {
            try {
                Uri uri = made(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "IMG_", ".jpg", "image/jpeg");
                try (ParcelFileDescriptor file = getContentResolver().openFileDescriptor(uri, "rw")) {
                    write(file, data);
                } catch (IOException | RuntimeException e) {
                    getContentResolver().delete(uri, null);
                    throw e;
                }
                done(uri);
            } catch (IOException | RuntimeException e) {
                problem(e);
            }
        }
        ready();
    }

    private static Bitmap small(byte[] data, int most) {
        BitmapFactory.Options how = new BitmapFactory.Options();
        how.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, how);
        how.inJustDecodeBounds = false;
        for (how.inSampleSize = 1; Math.max(how.outWidth, how.outHeight) / how.inSampleSize > most * 2; ) how.inSampleSize *= 2;
        Bitmap whole = BitmapFactory.decodeByteArray(data, 0, data.length, how);
        if (whole == null) return null;
        float by = Math.min(1, (float) most / Math.max(whole.getWidth(), whole.getHeight()));
        android.graphics.Matrix as = new android.graphics.Matrix();
        as.postScale(by, by);
        try {
            int says = new android.media.ExifInterface(new java.io.ByteArrayInputStream(data)).getAttributeInt("Orientation", 1);
            as.postRotate(says == 6 ? 90 : says == 3 ? 180 : says == 8 ? 270 : 0);
        } catch (IOException e) {
            System.err.println("camera: a photo without facts: " + e);
        }
        return Bitmap.createBitmap(whole, 0, 0, whole.getWidth(), whole.getHeight(), as, true);
    }

    private void write(ParcelFileDescriptor file, byte[] data) throws IOException {
        empty(file);
        try (FileOutputStream out = new FileOutputStream(file.getFileDescriptor())) {
            out.write(data);
            out.flush();
        }
    }

    private static void empty(ParcelFileDescriptor file) throws IOException {
        try {
            Os.ftruncate(file.getFileDescriptor(), 0);
            Os.lseek(file.getFileDescriptor(), 0, OsConstants.SEEK_SET);
        } catch (ErrnoException e) {
            throw new IOException(e);
        }
    }

    /** A new file in the folder of the camera, which nobody sees until it is whole. */
    private Uri made(Uri where, String begins, String ends, String type) throws IOException {
        ContentValues row = new ContentValues();
        row.put(MediaStore.MediaColumns.DISPLAY_NAME, begins + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date()) + ends);
        row.put(MediaStore.MediaColumns.MIME_TYPE, type);
        row.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER);
        row.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = getContentResolver().insert(where, row);
        if (uri == null) throw new IOException("there is no place for it");
        return uri;
    }

    private void done(Uri uri) {
        ContentValues row = new ContentValues();
        row.put(MediaStore.MediaColumns.IS_PENDING, 0);
        getContentResolver().update(uri, row, null, null);
        thumb(uri);
    }

    private void thumb(Uri uri) {
        try {
            Bitmap seen = getContentResolver().loadThumbnail(uri, new Size(192, 192), null);
            mMain.post(() -> {
                mLastUri = uri;
                mLast.setImageBitmap(seen);
                mLast.setVisibility(View.VISIBLE);
            });
        } catch (IOException e) {
            System.err.println("camera: no small picture of " + uri + ": " + e);
        }
    }

    /** The last one of an earlier time.  (This app sees only its own.) */
    private void last() {
        if (mLastUri != null) return;
        Uri files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
        String[] columns = {MediaStore.MediaColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE};
        try (Cursor all = getContentResolver().query(files, columns, MediaStore.MediaColumns.RELATIVE_PATH + "=?", new String[] {FOLDER},
                MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            if (all == null || !all.moveToFirst()) return;
            boolean film = all.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
            thumb(ContentUris.withAppendedId(film ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, all.getLong(0)));
        }
    }

    private void look() {
        if (mLastUri == null || mBegan != 0) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(mLastUri, getContentResolver().getType(mLastUri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (android.content.ActivityNotFoundException e) {
            Ui.message(this, String.valueOf(e.getMessage()));
        }
    }

    private void problem(Exception e) {
        System.err.println("camera: it was not kept: " + e);
        mMain.post(() -> Ui.message(this, getString(R.string.not_kept, String.valueOf(e.getMessage()))));
        ready();
    }

    // ---------------------------------------------------------------- films
    private boolean low() {
        return mFor && getIntent().getIntExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1) == 0;
    }

    private void begin() {
        if (mDevice == null || mPreview == null || mBegan != 0 || !mFilms) return;
        MediaRecorder recorder = new MediaRecorder(this);
        try {
            if (mFor) {
                if (mOutput == null) throw new IOException("the app gave no file for it");
                empty(mOutput);
                mFilmFile = mOutput;
            } else {
                mFilmUri = made(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "VID_", ".mp4", "video/mp4");
                mFilmFile = getContentResolver().openFileDescriptor(mFilmUri, "rw");
            }
            boolean sound = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            if (sound) recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(mSize.getWidth(), mSize.getHeight());
            recorder.setVideoFrameRate(30);
            recorder.setVideoEncodingBitRate((int) Math.max(1_000_000, area(mSize) * 5));
            if (sound) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioEncodingBitRate(96_000);
                recorder.setAudioSamplingRate(44_100);
            }
            recorder.setOrientationHint(turned());
            int longest = mFor ? getIntent().getIntExtra(MediaStore.EXTRA_DURATION_LIMIT, 0) : 0;
            long largest = mFor ? getIntent().getLongExtra(MediaStore.EXTRA_SIZE_LIMIT, 0) : 0;
            if (longest > 0) recorder.setMaxDuration(longest * 1000);
            if (largest > 0) recorder.setMaxFileSize(largest);
            recorder.setOnInfoListener((r, what, extra) -> {
                if (what != MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED && what != MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) return;
                Handler work = mWork;
                if (mShown) work.post(() -> {
                    if (r == mRecorder && mBegan != 0) end();
                });
            });
            recorder.setOutputFile(mFilmFile.getFileDescriptor());
            recorder.prepare();
        } catch (IOException | RuntimeException e) {
            recorder.release();
            forget();
            problem(e);
            return;
        }
        mRecorder = recorder;
        Surface to = recorder.getSurface();
        session(List.of(mPreview, to), CameraDevice.TEMPLATE_RECORD, List.of(mPreview, to), () -> {
            try {
                recorder.start();
            } catch (IllegalStateException e) {
                mRecorder = null;
                recorder.release();
                forget();
                problem(e);
                show();
                return;
            }
            mBegan = SystemClock.elapsedRealtime();
            mMain.post(() -> {
                looks();
                mTicks.run();
            });
        });
    }

    private final Runnable mTicks = new Runnable() {
        @Override public void run() {
            long began = mBegan;
            mClock.setVisibility(began == 0 ? View.GONE : View.VISIBLE);
            if (began == 0) return;
            long seconds = (SystemClock.elapsedRealtime() - began) / 1000;
            mClock.setText(String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60));
            mMain.postDelayed(this, 250);
        }
    };

    /** The film that was begun is of no use. */
    private void forget() {
        if (mFilmFile != null && mFilmFile != mOutput) shut(mFilmFile);
        if (mFilmUri != null) getContentResolver().delete(mFilmUri, null);
        mFilmFile = null;
        mFilmUri = null;
    }

    private static void shut(ParcelFileDescriptor file) {
        try {
            file.close();
        } catch (IOException e) {
            System.err.println("camera: a file did not close: " + e);
        }
    }

    private void end() {
        MediaRecorder recorder = mRecorder;
        mRecorder = null;
        mBegan = 0;
        Exception wrong = null;
        try {
            if (mSession != null) mSession.stopRepeating();
        } catch (CameraAccessException | IllegalStateException e) {
            System.err.println("camera: it stopped before: " + e);
        }
        try {
            recorder.stop();
        } catch (RuntimeException e) {  // (no picture came yet)
            wrong = e;
        }
        recorder.release();
        if (wrong != null) {
            forget();
            problem(wrong);
        } else if (mFor) {
            mFilmFile = null;
            Bitmap seen = null;
            try (MediaMetadataRetriever facts = new MediaMetadataRetriever()) {
                facts.setDataSource(mOutput.getFileDescriptor());
                seen = facts.getFrameAtTime(0);
            } catch (IOException | RuntimeException e) {
                System.err.println("camera: no picture of the film: " + e);
            }
            Bitmap first = seen;
            mMain.post(() -> review(first));
        } else {
            shut(mFilmFile);
            Uri uri = mFilmUri;
            mFilmFile = null;
            mFilmUri = null;
            done(uri);
        }
        mMain.post(this::looks);
        show();
    }

    // ---------------------------------------------------------------- for another app
    private void review(Bitmap seen) {
        mReview.setImageBitmap(seen);
        mReview.setVisibility(View.VISIBLE);
        mTools.setVisibility(View.GONE);
        mTimer.setVisibility(View.GONE);
        mChoice.setVisibility(View.VISIBLE);
    }

    private void again() {
        mTaken = null;
        mReview.setVisibility(View.GONE);
        mReview.setImageBitmap(null);
        mChoice.setVisibility(View.GONE);
        mTools.setVisibility(View.VISIBLE);
        mTimer.setVisibility(View.VISIBLE);
    }

    private void use() {
        Intent result = null;
        if (!mFilms && mOutput != null) {
            try {
                write(mOutput, mTaken);
            } catch (IOException e) {
                problem(e);
                return;
            }
        } else if (!mFilms) {
            result = new Intent("inline-data").putExtra("data", small(mTaken, 240));
        }
        setResult(RESULT_OK, result);
        finish();
    }
}
