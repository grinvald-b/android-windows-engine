// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;

/** What is done with files and with folders and all that is in them. */
final class Work {
    /** The name, or "name (2)" and so on when there is such a thing already. */
    static File free(File folder, String name) {
        File to = new File(folder, name);
        int dot = name.lastIndexOf('.');
        String start = dot > 0 ? name.substring(0, dot) : name, end = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; to.exists(); i++) to = new File(folder, start + " (" + i + ")" + end);
        return to;
    }

    static boolean inside(File folder, File what) {
        return folder.toPath().startsWith(what.toPath());
    }

    static void copy(File from, File to) throws IOException {
        Path a = from.toPath(), b = to.toPath();
        if (Files.exists(b, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(to.getName());
        try {
            Files.walkFileTree(a, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult preVisitDirectory(Path one, BasicFileAttributes x) throws IOException {
                    Files.createDirectory(b.resolve(a.relativize(one).toString()));
                    return FileVisitResult.CONTINUE;
                }

                @Override public FileVisitResult visitFile(Path one, BasicFileAttributes x) throws IOException {
                    // (The path of a file to itself is empty, and stays so.)
                    Files.copy(one, one.equals(a) ? b : b.resolve(a.relativize(one).toString()), StandardCopyOption.COPY_ATTRIBUTES);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            // Half a copy looks like a whole one.
            if (Files.exists(b, LinkOption.NOFOLLOW_LINKS)) delete(to);
            throw e;
        }
    }

    /** What stands in a folder of Windows' own may be on another disk; then it is copied, and gone only after that. */
    static void move(File from, File to) throws IOException {
        if (Files.exists(to.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(to.getName());
        if (from.renameTo(to)) return;
        copy(from, to);
        delete(from);
    }

    static void delete(File what) throws IOException {
        Files.walkFileTree(what.toPath(), new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path one, BasicFileAttributes x) throws IOException {
                Files.delete(one);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path one, IOException e) throws IOException {
                if (e != null) throw e;
                Files.delete(one);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private Work() {}
}
