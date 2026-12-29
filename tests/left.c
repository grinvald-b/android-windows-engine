// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// How many bytes are left to read (FIONREAD), of each kind of file: Java's available() asks so.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>

static void Left(const char* what, int fd) {
  int n = -77;
  const int e = ioctl(fd, FIONREAD, &n);
  printf("%s: %d, %s\n", what, n, e ? strerror(errno) : "yes");
}

int main(void) {
  char some[8];
  const char* path = "/data/left.txt";
  int fd = open(path, O_RDWR | O_CREAT | O_TRUNC, 0600);
  Left("a new file", fd);
  if (write(fd, "0123456789", 10) != 10) return 1;
  Left("after writing", fd);
  lseek(fd, 0, SEEK_SET);
  Left("from the start", fd);
  if (read(fd, some, 4) != 4) return 1;
  Left("after four", fd);
  if (pread(fd, some, 4, 0) != 4) return 1;
  Left("after a look elsewhere", fd);
  lseek(fd, 25, SEEK_SET);
  Left("behind the end", fd);
  if (ftruncate(fd, 3)) return 1;
  lseek(fd, 1, SEEK_SET);
  Left("cut to three", fd);
  printf("nowhere to write: %d %s\n", ioctl(fd, FIONREAD, NULL), strerror(errno));
  close(fd);
  fd = open(path, O_RDONLY);
  Left("opened again", fd);
  close(fd);
  unlink(path);
  fd = memfd_create("left", 0);
  if (write(fd, "abcdef", 6) != 6) return 1;
  lseek(fd, 2, SEEK_SET);
  Left("in memory", fd);
  close(fd);
  int ends[2];
  if (pipe(ends) || write(ends[1], "abc", 3) != 3) return 1;
  Left("a pipe", ends[0]);
  fd = open("/data", O_RDONLY | O_DIRECTORY);
  Left("a folder", fd);
  close(fd);
  fd = open("/dev/null", O_RDONLY);
  Left("nothing", fd);
  return 0;
}
