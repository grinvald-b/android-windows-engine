// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.Binder;
import android.os.Parcel;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicLong;

/**
 * android.hardware.graphics.allocator.IAllocator, version 2: makes the memory
 * of pictures.  native/buffer.h describes it.
 */
final class Buffers extends Binder {
    static final String NAME = "android.hardware.graphics.allocator.IAllocator";
    private static final int MAGIC = 0x474E4541, PIXELS = 4096, INTS = 6;
    private static final int ALLOCATE = 2, SUPPORTED = 3, MAPPER = 4;
    private static final int VERSION = 0x00FFFFFF, HASH = 0x00FFFFFE;
    private static final AtomicLong sNext = new AtomicLong(((long) android.os.Process.myPid() << 32) + 1);

    Buffers() {
        attachInterface(null, NAME);
    }

    private static final class Wanted {
        int width, height, layers, format;
        long usage;

        Wanted(Parcel in) {
            if (in.readInt() == 0) throw new IllegalArgumentException("nothing is wanted");
            int end = in.dataPosition();
            end += in.readInt();
            in.createByteArray();
            width = in.readInt();
            height = in.readInt();
            layers = in.readInt();
            format = in.readInt();
            usage = in.readLong();
            in.setDataPosition(end);
        }

        int stride() {
            return format == 0x21 ? width : (width + 15) & ~15;
        }

        /** Of one layer.  0: such pixels are not known. */
        long size() {
            long dots = (long) stride() * height;
            int[] known = {1, 4, 2, 4, 3, 3, 4, 2, 5, 4, 0x16, 8, 0x2B, 4, 0x22, 4, 0x21, 1, 0x30, 2, 0x31, 4, 0x32, 4,
                    0x33, 4, 0x34, 8, 0x35, 1, 0x38, 1, 0x39, 2, 0x3A, 4, 0x3B, 8};
            for (int i = 0; i < known.length; i += 2) if (known[i] == format) return dots * known[i + 1];
            long rows = (height + 1) / 2;
            if (format == 0x11 || format == 0x23) return dots + stride() * rows;
            if (format == 0x32315659) return dots + 2 * ((stride() / 2 + 15) & ~15) * rows;
            return 0;
        }

        boolean good() {
            return width > 0 && height > 0 && layers > 0 && layers <= 2048
                    && (format == 0x21 || width <= 16384 && height <= 16384) && size() > 0
                    && size() * layers < 1L << 31;
        }
    }

    private static FileDescriptor make(Wanted w) throws Exception {
        long size = w.size() * w.layers;
        FileDescriptor file = Os.memfd_create("picture", 0);
        try {
            Os.ftruncate(file, PIXELS + size);
            ByteBuffer facts = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
            facts.putInt(MAGIC).putInt(w.width).putInt(w.height).putInt(w.layers).putInt(w.format).putInt(w.stride())
                    .putLong(w.usage).putLong(sNext.getAndIncrement()).putLong(size).flip();
            Os.pwrite(file, facts, 0);
            return file;
        } catch (Exception e) {
            Os.close(file);
            throw e;
        }
    }

    private static void allocate(Wanted w, int count, Parcel out) throws Exception {
        if (!w.good()) {
            System.err.println("engine: no picture of " + w.width + "x" + w.height + "x" + w.layers + " in format " + w.format);
            // (what Parcel.writeException does with a ServiceSpecificException)
            out.writeException(new android.os.ServiceSpecificException(w.size() > 0 ? 1 : 2));
            return;
        }
        out.writeNoException();
        out.writeInt(1);
        int start = out.dataPosition();
        out.writeInt(0);
        out.writeInt(w.stride());
        out.writeInt(count);
        for (int i = 0; i < count; i++) {
            FileDescriptor file = make(w);
            out.writeInt(1);
            int handle = out.dataPosition();
            out.writeInt(0);
            out.writeInt(1);  // one file
            out.writeInt(1);
            out.writeInt(0);
            out.writeFileDescriptor(file);  // a copy
            Os.close(file);
            long size = PIXELS + w.size() * w.layers;
            out.writeIntArray(new int[] {MAGIC, (int) size, (int) (size >> 32), 0, 0, 0});
            end(out, handle);
        }
        end(out, start);
    }

    private static void end(Parcel out, int start) {
        int now = out.dataPosition();
        out.setDataPosition(start);
        out.writeInt(now - start);
        out.setDataPosition(now);
    }

    @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
        if (code < 1 || code > VERSION) return false;
        in.enforceInterface(NAME);
        try {
            if (code == ALLOCATE) {
                allocate(new Wanted(in), in.readInt(), out);
            } else if (code == SUPPORTED) {
                boolean good = new Wanted(in).good();
                out.writeNoException();
                out.writeInt(good ? 1 : 0);
            } else if (code == MAPPER) {
                out.writeNoException();
                out.writeString("engine");
            } else if (code == VERSION) {
                out.writeNoException();
                out.writeInt(2);
            } else if (code == HASH) {
                out.writeNoException();
                out.writeString("notfrozen");
            } else {
                return false;
            }
        } catch (Exception e) {
            e.printStackTrace();
            out.setDataPosition(0);
            out.writeException(new IllegalStateException(String.valueOf(e)));
        }
        return true;
    }
}
