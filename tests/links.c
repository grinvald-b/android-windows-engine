// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Symbolic links that a program makes, and the mark of a program: each line as on Linux.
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

static void Put(const char* path, const char* text) {
  const int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
  if (fd < 0 || write(fd, text, strlen(text)) < 0) Say(path, -1);
  close(fd);
}

static void Show(const char* path) {
  char text[64] = "";
  const int fd = open(path, O_RDONLY);
  if (fd < 0) return Say(path, fd);
  printf("%s holds %ld: %s\n", path, (long)read(fd, text, sizeof text - 1), text);
  close(fd);
}

static void Kind(const char* path) {
  struct stat a = {}, b = {};
  const int one = lstat(path, &a), two = stat(path, &b);
  char to[256] = "";
  const long n = readlink(path, to, sizeof to - 1);
  printf("%s: lstat %d %o, stat %d %o, link %s %ld\n", path, one, a.st_mode & S_IFMT, two, b.st_mode & S_IFMT, to,
         S_ISLNK(a.st_mode) ? (long)(n - a.st_size) : 0);
}

static int Names(const struct dirent* e) { return e->d_name[0] != '.'; }

int main(void) {
  if (chdir("/data") || mkdir("links.d", 0700) || chdir("links.d")) return 1;
  mkdir("one", 0700);
  mkdir("one/deep", 0700);
  mkdir("two", 0700);
  Put("one/file", "first");
  Put("two/file", "second");
  Say("to a file", symlink("one/file", "a"));
  Say("to a folder", symlink("/data/links.d/one/deep", "two/far"));
  Say("to a link", symlink("a", "b"));
  Say("in a ring", symlink("ring", "ring"));
  Say("to nothing", symlink("two/later", "none"));
  Say("in Hebrew", symlink("one", "קישור"));
  Say("where one is", symlink("one", "a"));
  Say("where a file is", symlink("one", "one/file"));
  Say("to no name", symlink("", "empty"));
  for (int i = 0; i < 6; i++) Kind(((const char*[]){"a", "b", "two/far", "none", "ring", "קישור/file"})[i]);
  Show("a");
  Show("b");
  Show("none");
  Show("ring");
  Show("קישור/file");
  // ".." after a link is the folder of what it leads to.
  Show("two/far/../file");
  Put("none", "made through a link");
  Show("two/later");
  Put("two/far/new", "in a folder behind a link");
  Show("one/deep/new");
  Say("not through it", open("a", O_RDONLY | O_NOFOLLOW));
  Say("not again", open("a", O_WRONLY | O_CREAT | O_EXCL, 0600));
  Say("rename", rename("a", "c"));
  Show("c");
  Show("b");
  Say("remove it", unlink("c"));
  Show("one/file");
  Say("rmdir of a link", rmdir("two/far"));
  Say("remove it", unlink("two/far"));
  Show("one/deep/new");
  struct dirent** all;
  const int n = scandir(".", &all, Names, alphasort);
  for (int i = 0; i < n; i++) printf("%s %d\n", all[i]->d_name, all[i]->d_type);
  char* real = realpath("קישור/deep", NULL);
  printf("%s\n", real ? real : strerror(errno));
  struct stat s;
  for (int mode = 0; mode < 4; mode++) {
    chmod("one/file", ((int[]){0700, 0600, 0500, 0600})[mode]);
    stat("one/file", &s);
    printf("mode %o\n", s.st_mode & 0700);
  }
  chdir("/data");
  return system("rm -r links.d; ls -d links.d 2> /dev/null") == 0;
}
