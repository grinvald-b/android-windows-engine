// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Files that are always whole: the old one or the new one, also when the process is ended or the computer goes off
 * in the middle.  The new one is on the disk before it gets the name, and the name before anybody is told so.
 */
final class Durable {
    /** What the end of a name says of a file that did not get as far as that. */
    static final String PART = ".new";

    static void write(File file, byte[] bytes) throws IOException {
        File part = new File(file.getPath() + "." + android.os.Process.myPid() + "." + android.os.Process.myTid() + PART);
        try {
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(bytes);
                out.getFD().sync();
            }
            for (int i = 0;; i++) {
                try {
                    Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    break;
                } catch (IOException e) {
                    if (i == 20) throw e;
                    android.os.SystemClock.sleep(50);  // a program of Windows may be reading the old one
                }
            }
        } finally {
            part.delete();  // (there is none any more if it went well)
        }
        sync(file.getParentFile());
    }

    static void write(File file, List<String> lines) throws IOException {
        StringBuilder all = new StringBuilder();
        for (String line : lines) all.append(line).append('\n');
        write(file, all.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** A file, or the names in a folder. */
    static void sync(File file) throws IOException {
        try {
            FileDescriptor open = Os.open(file.getPath(), OsConstants.O_RDONLY, 0);
            try {
                Os.fsync(open);
            } finally {
                Os.close(open);
            }
        } catch (Exception e) {  // (ErrnoException, which Os throws without that being in what we compile against)
            if (e instanceof ErrnoException) throw new IOException(file + ": " + e.getMessage(), e);
            throw e;
        }
    }
}
