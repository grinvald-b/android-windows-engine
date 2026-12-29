// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What a program hears when it wants its files on the disk itself: each line as on Linux.
//   sync hold   writes three files and waits, so that tests/disk.ps1 can look at the disk below
//               Windows' cache: "asked" by fsync, "mapped" by msync, and "left" by nothing.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <unistd.h>

enum { kSize = 1 << 20 };

static void Say(const char* what, long result) { printf("%s: %ld %s\n", what, result, result < 0 ? strerror(errno) : ""); }

static int Fill(const char* name, char with) {
  static char part[kSize];
  memset(part, with, sizeof part);
  const int fd = open(name, O_RDWR | O_CREAT | O_TRUNC, 0600);
  if (fd < 0 || write(fd, part, sizeof part) != sizeof part) Say(name, -1);
  return fd;
}

static int Hold(void) {
  if (mkdir("/data/disk", 0700) && errno != EEXIST) return 1;
  const int mapped = Fill("/data/disk/mapped", 'm');
  fsync(mapped);
  char* at = mmap(NULL, kSize, PROT_READ | PROT_WRITE, MAP_SHARED, mapped, 0);
  if (at == MAP_FAILED) return 1;
  const int asked = Fill("/data/disk/asked", 'a');
  fsync(asked);  // (so that they have their places on the disk; now others go there)
  const int left = Fill("/data/disk/left", 'l');
  fsync(left);
  close(Fill("/data/disk/none", 'n'));
  char other[4096];
  memset(other, 'A', sizeof other);
  for (int i = 0; i < kSize; i += sizeof other) pwrite(asked, other, sizeof other, i);
  memset(at, 'M', kSize);
  Say("msync", msync(at, kSize, MS_SYNC));
  Say("fsync", fsync(asked));
  memset(other, 'L', sizeof other);
  for (int i = 0; i < kSize; i += sizeof other) pwrite(left, other, sizeof other, i);
  puts("ready");
  fflush(stdout);
  sleep(20);
  return 0;
}

int main(int count, char** words) {
  if (count > 1 && !strcmp(words[1], "hold")) return Hold();
  char folder[64], name[80];
  snprintf(folder, sizeof folder, "/data/sync.%d", getpid());
  snprintf(name, sizeof name, "%s/file", folder);
  Say("folder", mkdir(folder, 0700));
  const int fd = Fill(name, 'x');
  Say("fsync", fsync(fd));
  Say("fdatasync", fdatasync(fd));
  const int reads = open(name, O_RDONLY);
  Say("fsync of one that only reads", fsync(reads));
  const int names = open(folder, O_RDONLY | O_DIRECTORY);
  Say("fsync of a folder", fsync(names));

  char* at = mmap(NULL, kSize, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  memset(at, 'y', kSize);
  Say("msync", msync(at, kSize, MS_SYNC));
  Say("msync of a part", msync(at + 8192, 100, MS_SYNC));
  Say("msync later", msync(at, kSize, MS_ASYNC));
  Say("msync now and later", msync(at, kSize, MS_SYNC | MS_ASYNC));
  Say("msync of half a page", msync(at + 1, 100, MS_SYNC));
  char is = 0;
  pread(reads, &is, 1, kSize - 1);
  printf("the file has %c\n", is);
  close(fd);  // (the mapping stays, and is enough)
  at[5] = 'z';
  Say("msync without the file", msync(at, kSize, MS_SYNC));
  pread(reads, &is, 1, 5);
  printf("the file has %c\n", is);
  Say("unlink", unlink(name));
  at[6] = 'z';
  Say("msync of a deleted file", msync(at, kSize, MS_SYNC));
  Say("fsync of a deleted file", fsync(reads));
  munmap(at, kSize);
  Say("msync of nothing", msync(at, kSize, MS_SYNC));

  void* own = mmap(NULL, 8192, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  Say("msync of memory", msync(own, 8192, MS_SYNC));
  int ends[2];
  if (pipe(ends)) return 1;
  Say("fsync of a pipe", fsync(ends[1]));
  if (socketpair(AF_UNIX, SOCK_STREAM, 0, ends)) return 1;
  Say("fsync of a socket", fsync(ends[0]));
  Say("fsync of nothing", fsync(999));
  Say("rmdir", rmdir(folder));
  return 0;
}
