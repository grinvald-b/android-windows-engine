// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.ActivityThread;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.IOException;
import java.util.Set;

/**
 * An app wants one photo or film of the phone's camera app (ACTION_IMAGE_CAPTURE, ACTION_VIDEO_CAPTURE).
 *
 * As on a phone since Android 11 only the camera app that came with it answers that, and not whoever says that it is one.
 * The app names a place for the photo.  This side, which has every right to that place, opens it and gives the open file:
 * the camera app sees nothing else of the app.  A film for which the app names no place is one of its own in MediaStore.
 */
final class Capture {
    static final String APP = "engine.camera";
    private static final String OUTPUT = "engine.output";
    private static final Set<String> ACTIONS = Set.of(MediaStore.ACTION_IMAGE_CAPTURE, MediaStore.ACTION_VIDEO_CAPTURE);
    private static final String[] NUMBERS = {MediaStore.EXTRA_VIDEO_QUALITY, MediaStore.EXTRA_DURATION_LIMIT,
            "android.intent.extras.CAMERA_FACING", "android.intent.extras.LENS_FACING_FRONT"};

    static boolean is(Intent intent) {
        String app = intent.getPackage();
        return intent.getComponent() == null && (app == null || app.equals(APP)) && ACTIONS.contains(String.valueOf(intent.getAction()));
    }

    /** An app that uses the camera itself, and may not, does not get there by this way (MediaStore.ACTION_IMAGE_CAPTURE says so). */
    private static void check(Intent intent) {
        String own = Packages.sThis.mPackage.packageName, camera = android.Manifest.permission.CAMERA;
        if (Packages.sThis.mPackage.requestedPermissions.contains(camera) && Permissions.check(own, camera) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Permission Denial: starting " + intent + " from " + own + " with revoked permission " + camera);
        }
    }

    /** `result` hears of it on the main thread. */
    static void open(Intent intent, Accounts.Result result) {
        check(intent);
        boolean film = MediaStore.ACTION_VIDEO_CAPTURE.equals(intent.getAction());
        ContentResolver resolver = ActivityThread.currentApplication().getContentResolver();
        Uri named = (Uri) intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT, Uri.class), made = null;
        ParcelFileDescriptor file;
        try {
            if (named == null && film) {
                ContentValues row = new ContentValues();
                row.put(MediaStore.MediaColumns.DISPLAY_NAME, "VID_" + System.currentTimeMillis() + ".mp4");
                row.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
                row.put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/Camera/");
                row.put(MediaStore.MediaColumns.IS_PENDING, 1);
                made = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, row);
                if (made == null) throw new IOException("there is no place for a film");
            }
            file = named == null && made == null ? null : opened(resolver, named != null ? named : made);
        } catch (IOException | RuntimeException e) {
            // (On a phone the camera app finds this out, after the photo.)
            System.err.println("engine: the photo cannot go to " + named + ": " + e);
            if (made != null) resolver.delete(made, null, null);
            Main.post(() -> result.done(Activity.RESULT_CANCELED, null));
            return;
        }
        Intent wanted = new Intent(intent.getAction()).setClassName(APP, "engine.home.CameraActivity");
        for (String name : NUMBERS) if (intent.hasExtra(name)) wanted.putExtra(name, intent.getIntExtra(name, 0));
        if (intent.hasExtra(MediaStore.EXTRA_SIZE_LIMIT)) wanted.putExtra(MediaStore.EXTRA_SIZE_LIMIT, intent.getLongExtra(MediaStore.EXTRA_SIZE_LIMIT, 0));
        if (intent.getBooleanExtra("android.intent.extra.USE_FRONT_CAMERA", false)) wanted.putExtra("android.intent.extra.USE_FRONT_CAMERA", true);
        if (file != null) wanted.putExtra(OUTPUT, file);
        Uri own = made;
        Door.screen(APP, wanted, null, (code, data) -> {
            if (file != null) {
                try {
                    file.close();
                } catch (IOException e) {
                    System.err.println("engine: the file of a photo did not close: " + e);
                }
            }
            boolean good = code == Activity.RESULT_OK;
            if (own != null && good) {
                ContentValues row = new ContentValues();
                row.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(own, row, null, null);
            } else if (own != null) {
                resolver.delete(own, null, null);
            }
            Intent said = !good ? null : film ? new Intent().setData(named != null ? named : own).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) : named != null ? null : data;
            result.done(code, said);
        });
    }

    private static ParcelFileDescriptor opened(ContentResolver resolver, Uri to) throws IOException {
        if (ContentResolver.SCHEME_FILE.equals(to.getScheme())) {
            return ParcelFileDescriptor.open(new File(to.getPath()), ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_CREATE);
        }
        ParcelFileDescriptor file = resolver.openFileDescriptor(to, "rw");
        if (file == null) throw new IOException("its provider gives no file");
        return file;
    }

    private Capture() {}
}
