// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.PointF;
import android.net.Uri;
import android.os.Binder;
import android.os.IBinder;
import android.system.OsConstants;
import android.view.DragEvent;
import android.view.IWindow;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import com.android.internal.view.IDragAndDropPermissions;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * What is dragged over the windows of the app: by the app itself (View.startDragAndDrop), or files and words that the
 * person brings from another program of Windows (runtime/drop.cc).  The views hear of both in the same way, as from
 * Android's DragDropController.  On the main thread.
 */
final class Drags {
    private static final int OPAQUE = 1 << 9;  // View.DRAG_FLAG_OPAQUE
    private static final float CLEAR = 0.7071f;  // how much is seen of what is dragged

    private static Binder sToken;  // null: nothing is dragged
    private static ClipData sData;
    private static int sFlags;
    private static long sShadow;  // the layer with its picture
    private static float sX, sY, sThumbX, sThumbY;
    private static Windows.Window sOver;
    private static IBinder sAsked;  // the window where it was let go, until that says whether it took it
    private static final List<IBinder> sTold = new ArrayList<>();
    private static Consumer<Boolean> sEnd;

    // ---------------------------------------------------------------- by the app itself
    /** The token of the drag, or null if there is none: nobody touches the app, or something is dragged already. */
    static IBinder begin(SurfaceControl surface, int flags, float thumbX, float thumbY, ClipData data) {
        PointF at = Windows.finger();
        if (at == null || sToken != null) return null;
        sFlags = flags;
        synchronized (Layers.class) {
            sShadow = surface.mNativeObject;
            Layers.hold(sShadow);
        }
        Layers.parent(sShadow, 0);  // it lies over all windows, not only over the one that it began in
        sThumbX = thumbX;
        sThumbY = thumbY;
        start(data, at.x, at.y);
        Main.post(Windows::loses);
        Main.step("something is dragged");
        return sToken;
    }

    private static void start(ClipData data, float x, float y) {
        sToken = new Binder();
        sData = data;
        sX = x;
        sY = y;
        List<Windows.Window> all;
        synchronized (Windows.sWindows) {
            all = new ArrayList<>(Windows.sWindows);
        }
        for (Windows.Window w : all) if (w.visible && !w.keys && !w.wall()) tell(w);
    }

    /** Is the finger that of a drag?  Then no window hears of it itself. */
    static boolean touch(int action, float x, float y) {
        if (sToken == null || sAsked != null || sShadow == 0) return false;
        if (action == MotionEvent.ACTION_CANCEL) {
            end(false);
        } else if (action == MotionEvent.ACTION_UP) {
            move(x, y);
            drop();
        } else if (action == MotionEvent.ACTION_MOVE) {
            move(x, y);
            Layers.later();
        }
        return true;
    }

    static void cancel(IBinder token) {
        Main.post(() -> {
            if (token != null && token == sToken) end(false);
        });
    }

    static void answered(IBinder window, boolean taken) {
        Main.post(() -> {
            if (sAsked != null && sAsked == window) end(taken);
        });
    }

    /** A window is closed. */
    static void gone(IBinder window) {
        Main.post(() -> {
            if (sOver != null && sOver.client == window) sOver = null;
            if (sAsked != null && sAsked == window) end(false);
        });
    }

    // ---------------------------------------------------------------- what the windows hear
    private static void send(Windows.Window w, int action, ClipDescription about, ClipData data, boolean result) {
        IDragAndDropPermissions rights = data == null ? null : new IDragAndDropPermissions.Stub() {  // (all that is dragged belongs to the app already)
            @Override public void take(IBinder activity) {}
            @Override public void takeTransient() {}
            @Override public void release() {}
        };
        try {
            w.window.dispatchDragEvent(DragEvent.obtain(action, sX - w.frame.left, sY - w.frame.top, 0, 0, 0, sFlags, null, about, data, null, rights, result));
        } catch (Exception e) {  // (RemoteException, of a window in this process)
            System.err.println("engine: a window does not hear of what is dragged: " + e);
        }
    }

    private static void tell(Windows.Window w) {
        if (sTold.contains(w.client)) return;
        sTold.add(w.client);
        send(w, DragEvent.ACTION_DRAG_STARTED, sData == null ? null : sData.getDescription(), null, false);
    }

    private static void move(float x, float y) {
        sX = x;
        sY = y;
        Windows.Window w = Windows.under(x, y);
        if (sOver != null && sOver != w) send(sOver, DragEvent.ACTION_DRAG_EXITED, null, null, false);
        sOver = w;
        if (w == null) return;
        tell(w);  // (it may have opened since)
        send(w, DragEvent.ACTION_DRAG_LOCATION, null, null, false);
    }

    private static void drop() {
        if (sOver == null) {
            end(false);
            return;
        }
        sAsked = sOver.client;
        send(sOver, DragEvent.ACTION_DROP, null, sData, false);
    }

    private static void end(boolean taken) {
        List<Windows.Window> all;
        synchronized (Windows.sWindows) {
            all = new ArrayList<>(Windows.sWindows);
        }
        for (Windows.Window w : all) if (sTold.contains(w.client)) send(w, DragEvent.ACTION_DRAG_ENDED, null, null, taken);
        Main.step("what was dragged is " + (taken ? "taken" : "not taken"));
        synchronized (Layers.class) {
            if (sShadow != 0) Layers.letGo(sShadow);
            sShadow = 0;
        }
        sToken = null;
        sData = null;
        sOver = null;
        sAsked = null;
        sFlags = 0;
        sTold.clear();
        Layers.later();
        Consumer<Boolean> end = sEnd;
        sEnd = null;
        if (end != null) end.accept(taken);
    }

    /** The picture under the finger.  With the lock of Layers. */
    static void draw(Canvas canvas) {
        if (sShadow == 0) return;
        int state = (sFlags & OPAQUE) != 0 ? canvas.save() : canvas.saveLayerAlpha(null, (int) (CLEAR * 255));
        canvas.translate(sX - sThumbX, sY - sThumbY);
        Layers.draw(canvas, sShadow, true);
        canvas.restoreToCount(state);
    }

    // ---------------------------------------------------------------- from Windows
    /** Something was let go over the window. */
    static void comes() {
        new Thread(() -> {
            String words;
            try {
                words = Shell.read("drop");
            } catch (Exception e) {
                if (!(e instanceof android.system.ErrnoException) || ((android.system.ErrnoException) e).errno != OsConstants.ECANCELED) {
                    System.err.println("engine: nothing was dropped: " + e);
                }
                return;
            }
            int line = words.indexOf('\n');
            if (line < 0) return;
            String[] head = words.substring(0, line).split(" ");
            String rest = words.substring(line + 1);
            Main.post(() -> dropped(Integer.parseInt(head[0]), Integer.parseInt(head[1]), head[2].equals("files"), rest));
        }, "dropped").start();
    }

    private static void dropped(int x, int y, boolean files, String rest) {
        if (sToken != null) return;
        Intent share = new Intent();
        ClipData data;
        if (files) {
            List<File> all = new ArrayList<>();
            for (String path : rest.split("\n")) if (!path.isEmpty()) all.add(new File(path));
            if (all.isEmpty()) return;
            data = Documents.clip(all);
            ArrayList<Uri> uris = new ArrayList<>();
            for (int i = 0; i < data.getItemCount(); i++) uris.add(data.getItemAt(i).getUri());
            share.setAction(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).setType(common(data.getDescription()));
            if (uris.size() == 1) share.putExtra(Intent.EXTRA_STREAM, uris.get(0));
            else share.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            share.setClipData(data);
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            data = ClipData.newPlainText(null, rest);
            share.setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, rest);
        }
        Main.step((files ? data.getItemCount() + " files are" : "words are") + " dropped at " + x + ", " + y);
        start(data, x, y);
        IBinder token = sToken;
        move(x, y);
        // The views have said by then whether they want it: what they hear lies before this.
        Main.post(() -> {
            if (sToken != token) return;
            View taker = sOver == null ? null : taker(sOver.window);
            if (taker == null || files && !wants(taker)) {
                end(false);
                share(share);
                return;
            }
            sEnd = taken -> {
                if (!taken) share(share);
            };
            drop();
        });
    }

    /** The view under what is dragged that wants to hear of it. */
    private static View taker(IWindow window) {
        try {
            Object root = ((WeakReference<?>) Native.field(window.getClass(), "mViewAncestor").get(window)).get();
            return root == null ? null : (View) Native.field(android.view.ViewRootImpl.class, "mCurrentDragView").get(root);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A field takes all that is dropped, but of a file it would only write the address, if the app does nothing with files there. */
    private static boolean wants(View taker) {
        return !(taker instanceof TextView) || taker.getReceiveContentMimeTypes() != null || hears(taker);
    }

    /** Whether the app itself listens to what is dragged over a view (View.setOnDragListener). */
    private static boolean hears(View view) {
        try {
            Object all = Native.field(View.class, "mListenerInfo").get(view);
            return all != null && Native.field(all.getClass(), "mOnDragListener").get(all) != null;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String common(ClipDescription types) {
        String all = types.getMimeType(0);
        for (int i = 1; i < types.getMimeTypeCount(); i++) {
            String one = types.getMimeType(i);
            if (one.equals(all)) continue;
            String kind = all.substring(0, all.indexOf('/') + 1);
            all = one.startsWith(kind) ? kind + "*" : "*/*";
        }
        return all;
    }

    /** No view took it.  Then it is as if another app shared it with this one, or opened it here. */
    private static void share(Intent share) {
        String own = Packages.sThis.mPackage.packageName;
        Context app = android.app.ActivityThread.currentApplication();
        PackageManager all = app.getPackageManager();
        Intent wanted = share.setPackage(own);
        List<ResolveInfo> found = all.queryIntentActivities(wanted, PackageManager.MATCH_DEFAULT_ONLY);
        Uri one = (Uri) share.getParcelableExtra(Intent.EXTRA_STREAM);
        if (found.isEmpty() && one != null) {
            wanted = new Intent(Intent.ACTION_VIEW).setDataAndType(one, share.getType()).setPackage(own).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            found = all.queryIntentActivities(wanted, PackageManager.MATCH_DEFAULT_ONLY);
        }
        if (found.isEmpty()) {
            Main.step("the app takes nothing of that kind");
            if (share.hasExtra(Intent.EXTRA_TEXT)) return;  // (a word that missed its field)
            Toast.makeText(app, Installer.hebrew() ? "האפליקציה הזאת לא מקבלת קבצים כאלה" : "This app does not take such files", Toast.LENGTH_LONG).show();
            return;
        }
        android.content.pm.ActivityInfo to = ((ResolveInfo) found.get(0)).activityInfo;
        Activities.asked(wanted.setComponent(new ComponentName(to.packageName, to.name)));
    }

    private Drags() {}
}
