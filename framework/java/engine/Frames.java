// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;

/**
 * The pictures that an app draws for another one, a wallpaper (Walls.java) or a keyboard (Keys.java): a file in the box of
 * the app that draws, which the other one reads.  First the number of the last picture, then room for two, so that nobody
 * reads the one that is being written.
 */
final class Frames {
    private static final int HEADER = 64;
    final int width, height;
    private final ByteBuffer mAll;

    /** In the box: "size" says which one is in use, for each process of the app. */
    private static File folder(String kind, String app) {
        return new File("/data/system/boxes/" + app + "/" + kind);
    }

    private static String own() {
        return Packages.sThis.mPackage.packageName;
    }

    static File file(String kind, String app, int width, int height) {
        return new File(folder(kind, app), width + "x" + height);
    }

    static int[] now(String kind) throws IOException {
        String[] size = Files.readString(new File(folder(kind, own()), "size").toPath()).trim().split("x");
        return new int[] {Integer.parseInt(size[0]), Integer.parseInt(size[1])};
    }

    static void make(String kind, int width, int height) throws IOException {
        check(width, height);
        File folder = folder(kind, own()), file = file(kind, own(), width, height);
        Files.createDirectories(folder.toPath());
        File[] old = folder.listFiles();
        for (File one : old == null ? new File[0] : old) {
            if (!one.equals(file) && !one.delete()) Main.step("an old picture is still in use: " + one);
        }
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            out.setLength(size(width, height));
        }
        Durable.write(new File(folder, "size"), (width + "x" + height).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void check(int width, int height) throws IOException {
        if (width <= 0 || height <= 0 || width > 16384 || height > 16384) throw new IOException("a picture of " + width + "x" + height);
    }

    private static long size(int width, int height) {
        return HEADER + 8L * width * height;
    }

    Frames(File file, int width, int height, boolean write) throws IOException {
        this.width = width;
        this.height = height;
        try (RandomAccessFile open = new RandomAccessFile(file, write ? "rw" : "r")) {
            mAll = map(open.getChannel(), width, height, write);
        }
    }

    /** One that the other app opened for this one, to read. */
    Frames(ParcelFileDescriptor file, int width, int height) throws IOException {
        this.width = width;
        this.height = height;
        try (FileInputStream open = new ParcelFileDescriptor.AutoCloseInputStream(file)) {
            mAll = map(open.getChannel(), width, height, false);
        }
    }

    private static ByteBuffer map(FileChannel file, int width, int height, boolean write) throws IOException {
        check(width, height);
        if (file.size() != size(width, height)) throw new IOException("a file of another size: " + file.size());
        return file.map(write ? FileChannel.MapMode.READ_WRITE : FileChannel.MapMode.READ_ONLY, 0, file.size()).order(ByteOrder.nativeOrder());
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

    /** Its number. */
    int write(Bitmap picture) {
        int number = number() + 1;
        if (number <= 0) number = 2;
        picture.copyPixelsToBuffer(room(number));
        java.lang.invoke.VarHandle.releaseFence();
        mAll.putInt(0, number);
        return number;
    }
}
