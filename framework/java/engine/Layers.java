// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.view.Surface;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What SurfaceFlinger is on a phone: layers that lie on each other, and the
 * pictures that programs give them.
 *
 * SurfaceControl and BLASTBufferQueue have only a number here instead of their
 * native object; engine.c brings their native methods to this class.  Behind a
 * queue is a real BufferQueue of Android, whose other end is an AImageReader.
 *
 * As on a phone, a layer is there as long as somebody holds it or it lies in
 * another one.  Its picture goes with it.
 */
final class Layers {
    private static final class Layer {
        int holders;  // a SurfaceControl, the queue that gives it pictures, the window whose layer it is
        long parent;
        long beside;  // not 0: the order is counted among the layers of this one, not of its parent
        int order;
        float x, y, dsdx = 1, dtdx, dtdy, dsdy = 1, alpha = 1;
        float left, top, right = -1, bottom = -1;  // what is seen of it; empty: all
        boolean hidden;
        float[] color;
        Bitmap front;
        Queue queue;  // that the picture came from
        int width, height;  // of what is drawn in it by a Surface of its own
        long own;  // the queue behind that Surface
    }

    private static final class Queue {
        long control;
        int width, height;
        long[] reader;  // AImageReader, its ANativeWindow, its consumer
        Bitmap back;
    }

    private static final Map<Long, Layer> sLayers = new HashMap<>();
    private static final Map<Long, Queue> sQueues = new HashMap<>();
    private static long sNext = 0x7BL << 56;  // kLayer of engine.c

    // ---------------------------------------------------------------- SurfaceControl
    static synchronized long create(int width, int height, int flags, long parent) {
        Layer layer = new Layer();
        layer.width = width;
        layer.height = height;
        layer.holders = 1;
        layer.parent = parent;
        layer.hidden = (flags & 4) != 0;  // SurfaceControl.HIDDEN
        sNext += 16;
        sLayers.put(sNext, layer);
        return sNext;
    }

    static synchronized void hold(long id) {
        Layer layer = sLayers.get(id);
        if (layer != null) layer.holders++;
    }

    static synchronized long copy(long id) {
        hold(id);
        return id;
    }

    /** Also when a SurfaceControl that nobody released is collected. */
    static synchronized void letGo(long id) {
        Layer layer = sLayers.get(id);
        if (layer == null) return;
        layer.holders--;
        clear(id, layer);
    }

    private static void clear(long id, Layer layer) {
        if (layer.holders > 0 || sLayers.containsKey(layer.parent)) return;
        sLayers.remove(id);
        Queue own = sQueues.get(layer.own);
        if (own != null) {
            own.control = 0;
            Main.handler().post(() -> queueDestroy(layer.own));  // (without the lock of this class)
        }
        for (Map.Entry<Long, Layer> one : new ArrayList<>(sLayers.entrySet())) {
            if (one.getValue().parent != id) continue;
            one.getValue().parent = 0;
            clear(one.getKey(), one.getValue());
        }
    }

    static void size(long id, int width, int height) {
        long own;
        synchronized (Layers.class) {
            Layer l = layer(id);
            l.width = width;
            l.height = height;
            own = l.own;
        }
        if (own != 0) queueUpdate(own, id, width, height);
    }

    /**
     * The ANativeWindow of a Surface that somebody makes of a SurfaceControl, to draw in it without a BLASTBufferQueue: the
     * picture under the finger when something is dragged, or a film of an app that places its layers itself.
     */
    static long window(long id) {
        int width, height;
        long own;
        synchronized (Layers.class) {
            Layer l = sLayers.get(id);
            if (l == null) return 0;
            if (l.own == 0) {
                l.own = queueCreate();
                sQueues.get(l.own).control = id;  // (not held: the queue goes with its layer)
            }
            own = l.own;
            width = Math.max(1, l.width);
            height = Math.max(1, l.height);
        }
        queueUpdate(own, id, width, height);
        return queueWindow(own, 0);
    }

    static synchronized int count() {
        return sLayers.size();
    }

    /** Changes are seen with the next picture.  (A phone waits until the transaction is applied.) */
    private static Layer layer(long id) {
        Layer layer = sLayers.get(id);
        return layer == null ? new Layer() : layer;
    }

    static synchronized void order(long id, int order) {
        Layer l = layer(id);
        l.order = order;
        l.beside = 0;
    }

    /** As the picture of a SurfaceView, which lies in its view but behind the whole window. */
    static synchronized void order(long id, long beside, int order) {
        Layer l = layer(id);
        l.order = order;
        l.beside = beside;
    }

    static synchronized void place(long id, float x, float y) {
        Layer l = layer(id);
        l.x = x;
        l.y = y;
    }

    static synchronized void matrix(long id, float dsdx, float dtdx, float dtdy, float dsdy) {
        Layer l = layer(id);
        l.dsdx = dsdx;
        l.dtdx = dtdx;
        l.dtdy = dtdy;
        l.dsdy = dsdy;
    }

    static synchronized void alpha(long id, float alpha) {
        layer(id).alpha = alpha;
    }

    static synchronized void crop(long id, float left, float top, float right, float bottom) {
        Layer l = layer(id);
        l.left = left;
        l.top = top;
        l.right = right;
        l.bottom = bottom;
    }

    static void flags(long id, int flags, int mask) {
        if ((mask & 1) == 0) return;
        synchronized (Layers.class) {
            layer(id).hidden = (flags & 1) != 0;
        }
        later();
    }

    static synchronized void color(long id, float[] color) {
        layer(id).color = color;
    }

    static void parent(long id, long parent) {
        synchronized (Layers.class) {
            Layer layer = layer(id);
            layer.parent = parent;
            clear(id, layer);
        }
        later();
    }

    private static boolean sLater;

    /** Something moved without a new picture. */
    static void later() {
        if (sLater) return;
        sLater = true;
        Main.handler().postDelayed(() -> {
            sLater = false;
            Windows.compose();
        }, 8);
    }

    // ---------------------------------------------------------------- BLASTBufferQueue
    static synchronized long queueCreate() {
        sNext += 16;
        sQueues.put(sNext, new Queue());
        return sNext;
    }

    static void queueDestroy(long id) {
        Queue queue;
        synchronized (Layers.class) {
            queue = sQueues.remove(id);
            if (queue != null) letGo(queue.control);
        }
        if (queue != null && queue.reader != null) Native.closeReader(queue.reader);
    }

    static void queueUpdate(long id, long control, long width, long height) {
        Queue queue;
        boolean changed;
        synchronized (Layers.class) {
            queue = sQueues.get(id);
            if (queue == null) return;
            if (queue.control != control) {
                hold(control);
                letGo(queue.control);
                queue.control = control;
            }
            changed = queue.width != width || queue.height != height;
            queue.width = (int) width;
            queue.height = (int) height;
        }
        if (width <= 0 || height <= 0) return;
        if (queue.reader == null) {
            queue.reader = Native.openReader((int) width, (int) height, id);
        } else if (changed) {
            Native.resizeReader(queue.reader, (int) width, (int) height);
        }
    }

    static synchronized boolean queueIsSame(long id, long control) {
        Queue queue = sQueues.get(id);
        return queue != null && queue.control == control;
    }

    /** Changes that wait for a picture: there are none, since each is done at once. */
    static android.view.SurfaceControl.Transaction changes() {
        return new android.view.SurfaceControl.Transaction();
    }

    static Surface queueSurface(long id) {
        long window = queueWindow(id, 0);
        return window == 0 ? null : Native.toSurface(window);
    }

    /** The ANativeWindow of a queue. */
    private static synchronized long windowOf(long id) {
        Queue queue = sQueues.get(id);
        return queue == null || queue.reader == null ? 0 : queue.reader[1];
    }

    static long queueWindow(long id, long own) {
        return windowOf(id);
    }

    // ---------------------------------------------------------------- pictures
    /** Where the new picture of a queue goes.  Called by engine.c, on the thread of the reader. */
    static synchronized Bitmap room(long id, int width, int height) {
        Queue queue = sQueues.get(id);
        if (queue == null) return null;
        if (queue.back == null || queue.back.getWidth() != width || queue.back.getHeight() != height) {
            queue.back = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        }
        return queue.back;
    }

    static void arrived(long id) {
        synchronized (Layers.class) {
            Queue queue = sQueues.get(id);
            Layer layer = queue == null ? null : sLayers.get(queue.control);
            if (layer == null) return;
            Bitmap old = layer.front;
            layer.front = queue.back;
            layer.queue = queue;
            queue.back = old;
        }
        Screen.sFrames++;
        Windows.compose();
    }

    static synchronized Bitmap content(long id) {
        return layer(id).front;
    }

    private static void enter(Canvas canvas, Layer layer) {
        canvas.translate(layer.x, layer.y);
        if (layer.dsdx != 1 || layer.dtdx != 0 || layer.dtdy != 0 || layer.dsdy != 1) {
            Matrix matrix = new Matrix();
            matrix.setValues(new float[] {layer.dsdx, layer.dtdx, 0, layer.dtdy, layer.dsdy, 0, 0, 0, 1});
            canvas.concat(matrix);
        }
        if (layer.right > layer.left && layer.bottom > layer.top) {
            canvas.clipRect(layer.left, layer.top, layer.right, layer.bottom);
        }
    }

    /** Draws a layer that lies on `id`, but may belong to another layer in it, whose place then counts. */
    private static void drawInside(Canvas canvas, long id, Map.Entry<Long, Layer> one) {
        List<Layer> between = new ArrayList<>();
        for (long at = one.getValue().parent; at != id && between.size() < 32; ) {
            Layer layer = sLayers.get(at);
            if (layer == null) {
                between.clear();
                break;
            }
            if (layer.hidden || layer.alpha <= 0) return;
            between.add(0, layer);
            at = layer.parent;
        }
        int state = canvas.save();
        for (Layer layer : between) enter(canvas, layer);
        draw(canvas, one.getKey(), false);
        canvas.restoreToCount(state);
    }

    /** Draws a layer and those that belong to it.  With the lock of this class. */
    static void draw(Canvas canvas, long id, boolean root) {
        Layer layer = sLayers.get(id);
        if (layer == null || !root && (layer.hidden || layer.alpha <= 0)) return;
        int state = canvas.save();
        if (!root) enter(canvas, layer);
        List<Map.Entry<Long, Layer>> inside = new ArrayList<>();
        for (Map.Entry<Long, Layer> other : sLayers.entrySet()) {
            Layer l = other.getValue();
            if ((l.beside != 0 && sLayers.containsKey(l.beside) ? l.beside : l.parent) == id) inside.add(other);
        }
        inside.sort((a, b) -> a.getValue().order != b.getValue().order
                ? Integer.compare(a.getValue().order, b.getValue().order) : Long.compare(a.getKey(), b.getKey()));
        for (Map.Entry<Long, Layer> other : inside) if (other.getValue().order < 0) drawInside(canvas, id, other);
        int alpha = (int) (Math.min(1, layer.alpha) * 255);
        if (layer.color != null && layer.color.length >= 3 && layer.color[0] >= 0) {
            canvas.drawColor(alpha << 24 | (int) (layer.color[0] * 255) << 16 | (int) (layer.color[1] * 255) << 8
                    | (int) (layer.color[2] * 255));
        }
        if (layer.front != null) {
            android.graphics.Paint paint = null;
            if (alpha < 255 || !canvas.getMatrix().isIdentity()) {
                paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
                paint.setAlpha(root ? 255 : alpha);
            }
            // A camera or a film gives pictures of its own size; they fill the surface, whatever its size is by now.
            Queue from = layer.queue;
            if (from == null || from.width == layer.front.getWidth() && from.height == layer.front.getHeight()) {
                canvas.drawBitmap(layer.front, 0, 0, paint);
            } else {
                if (paint == null) paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
                canvas.drawBitmap(layer.front, null, new android.graphics.RectF(0, 0, from.width, from.height), paint);
            }
        }
        for (Map.Entry<Long, Layer> other : inside) if (other.getValue().order >= 0) drawInside(canvas, id, other);
        canvas.restoreToCount(state);
    }

    private Layers() {}
}
