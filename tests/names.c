// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Names that differ only in large and small letters, in the folder of an app: each line as on Linux.
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static void Say(const char* what, long result) { printf("%s: %ld %s\n", what, result, result < 0 ? strerror(errno) : ""); }

static void Put(const char* path) {
  const int fd = open(path, O_WRONLY | O_CREAT | O_EXCL, 0600);
  if (fd < 0 || write(fd, path, strlen(path)) < 0) Say(path, -1);
  close(fd);
}

static void Show(const char* path) {
  char text[600] = "";
  const int fd = open(path, O_RDONLY);
  if (fd < 0) return Say(path, fd);
  const long n = read(fd, text, sizeof text - 1);
  printf("%s holds %ld: %s\n", path, n, text);
  close(fd);
}

static int Names(const struct dirent* e) { return e->d_name[0] != '.'; }
static int Order(const struct dirent** a, const struct dirent** b) { return strcmp((*a)->d_name, (*b)->d_name); }

static void List(const char* path) {
  struct dirent** all = NULL;
  const int n = scandir(path, &all, Names, Order);
  printf("%s has %d:", path, n);
  for (int i = 0; i < n; i++) printf(" %s", all[i]->d_name);
  printf("\n");
}

int main(void) {
  char folder[100];
  mkdir("/data/user", 0755);
  mkdir("/data/user/0", 0755);
  snprintf(folder, sizeof folder, "/data/user/0/org.Example.names%d", getpid());
  if (mkdir(folder, 0700) || chdir(folder)) return 1;
  static const char* const kFiles[] = {"window", "WINDOW", "Window", "windoW", "a very long name with a Large letter at its enD", "Äpfel", "äpfel",
                                       "Дом", "дом", "קובץ A", "קובץ a", "UPPER.", "upper.", "A:B", "a:b"};
  const int count = sizeof kFiles / sizeof *kFiles;
  for (int i = 0; i < count; i++) Put(kFiles[i]);
  for (int i = 0; i < count; i++) Show(kFiles[i]);
  List(".");
  Show("wINDOW");
  Say("again", open("Window", O_WRONLY | O_CREAT | O_EXCL, 0600));
  Say("a folder", mkdir("Dir", 0700));
  Say("another", mkdir("dir", 0700));
  Put("Dir/File");
  Put("dir/file");
  Show("Dir/file");
  Show("dir/file");
  Show("DIR/file");
  Say("a link", symlink("Dir/File", "LINK"));
  Say("another", symlink("dir/file", "link"));
  Show("LINK");
  Show("link");
  Say("a new name", rename("window", "wInDoW"));
  Show("window");
  Show("wInDoW");
  Say("a folder", rename("Dir", "DIR"));
  Show("DIR/File");
  Show("LINK");
  Say("removed", unlink("WINDOW"));
  Show("WINDOW");
  Show("Window");
  List(".");
  List("DIR");
  char where[300];
  printf("in %s\n", chdir("DIR") == 0 && getcwd(where, sizeof where) ? strrchr(where, '/') : "nothing");
  fflush(stdout);
  return execl("/system/bin/toybox", "toybox", "rm", "-rf", folder, NULL);
}
