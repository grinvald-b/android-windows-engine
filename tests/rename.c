// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// New names for files and folders, and what they replace.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

static void Say(const char* what, long result) { printf("%s: %s\n", what, result < 0 ? strerror(errno) : "yes"); }

static void Put(const char* path, const char* text) {
  const int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
  if (fd < 0 || write(fd, text, strlen(text)) < 0) Say(path, -1);
  close(fd);
}

static void Show(const char* path) {
  char text[64] = "";
  const int fd = open(path, O_RDONLY);
  if (fd < 0) {
    Say(path, fd);
    return;
  }
  const long n = read(fd, text, sizeof text - 1);
  printf("%s: %s\n", path, n < 0 ? strerror(errno) : text);
  close(fd);
}

static long Rename2(const char* from, const char* to, unsigned flags) {
  return syscall(SYS_renameat2, AT_FDCWD, from, AT_FDCWD, to, flags);
}

static void All(void) {
  Put("a", "first");
  Put("b", "second");
  mkdir("empty", 0700);
  mkdir("full", 0700);
  Put("full/file", "in it");
  mkdir("other", 0700);
  Put("other/file", "in the other");

  Say("file to a new name", rename("a", "c"));
  Show("a");
  Show("c");
  Say("nothing", rename("a", "c"));
  Say("to itself", rename("c", "c"));

  const int old = open("b", O_RDONLY);
  Say("file onto an open one", rename("c", "b"));
  char text[16] = "";
  read(old, text, sizeof text - 1);
  printf("who had it open reads: %s\n", text);
  close(old);
  Show("b");
  chmod("b", 0400);
  Put("d", "third");
  Say("onto one that is only for reading", rename("d", "b"));
  Show("b");

  Say("file onto a folder", rename("b", "empty"));
  Say("folder onto a file", rename("empty", "b"));
  Say("folder onto a full one", rename("full", "other"));
  Show("other/file");
  Say("folder onto an empty one", rename("full", "empty"));
  Show("empty/file");
  Show("full/file");
  Say("folder into itself", rename("empty", "empty/deeper"));
  Say("folder onto the one it is in", rename("empty", "."));

  Say("only if it is free", Rename2("b", "empty/file", 1));
  Say("it is", Rename2("b", "free", 1));
  Show("free");
  Say("in place of each other", Rename2("free", "empty", 2));
  Show("free/file");
  Show("empty");
  Say("with nothing", Rename2("free", "nothing", 2));
  Say("both ways", Rename2("free", "nothing", 3));

  char where[300];
  if (chdir("free")) Say("chdir", -1);
  Say("the folder it is in", rename("../free", "../moved"));
  printf("now in %s\n", getcwd(where, sizeof where) ? strrchr(where, '/') : strerror(errno));
  Show("file");
  if (chdir("..")) Say("chdir", -1);

  symlink("empty", "link");
  Say("a link", rename("link", "link2"));
  Show("link2");
  Say("onto a link", rename("other/file", "link2"));
  Show("link2");
  Show("empty");
  Say("unlink of a folder", unlink("other"));
  Say("rmdir of a file", rmdir("empty"));
}

int main(void) {
  if (chdir("/data") || mkdir("rename.d", 0700) || chdir("rename.d")) return 1;
  All();
  fflush(stdout);
  // The same where the letters of names count.
  char folder[100];
  mkdir("/data/user", 0755);
  mkdir("/data/user/0", 0755);
  snprintf(folder, sizeof folder, "/data/user/0/org.example.rename%d", getpid());
  if (mkdir(folder, 0700) || chdir(folder)) return 1;
  All();
  fflush(stdout);
  return execl("/system/bin/toybox", "toybox", "rm", "-rf", folder, "/data/rename.d", NULL);
}
