// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// A file that is in memory can be deleted and replaced, and what is in memory stays.
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

static void Say(const char* what, long result) { printf("%s: %s\n", what, result < 0 ? strerror(errno) : "yes"); }

static void Put(const char* path, char with) {
  char page[4096];
  memset(page, with, sizeof page);
  const int fd = open(path, O_RDWR | O_CREAT | O_EXCL, 0600);
  if (fd < 0) Say(path, fd);
  for (int i = 0; i < 40; i++) {
    if (write(fd, page, sizeof page) != sizeof page) Say("write", -1);
  }
  close(fd);
}

static volatile char* Map(const char* path, int prot, int flags) {
  const int fd = open(path, prot & PROT_WRITE ? O_RDWR : O_RDONLY);
  void* at = mmap(NULL, 40 * 4096, prot, flags, fd, 0);
  if (at == MAP_FAILED) Say("mmap", -1);
  close(fd);
  return at;
}

static void One(const char* name, int prot, int flags) {
  struct stat s;
  printf("-- %s\n", name);
  Say("folder", mkdir("mapped.d", 0700));
  Put("mapped.d/one", 'a');
  volatile char* at = Map("mapped.d/one", prot, flags);
  printf("in memory: %c\n", at[4096]);
  Say("deleted", unlink("mapped.d/one"));
  Say("still there", stat("mapped.d/one", &s));
  printf("in memory: %c %c\n", at[4096], at[39 * 4096]);
  Put("mapped.d/one", 'b');
  volatile char* second = Map("mapped.d/one", prot, flags);
  printf("the new one: %c\n", second[8192]);
  Put("mapped.d/two", 'c');
  Say("replaced", rename("mapped.d/two", "mapped.d/one"));
  volatile char* third = Map("mapped.d/one", prot, flags);
  printf("in memory: %c %c %c\n", at[0], second[0], third[0]);
  Say("deleted", unlink("mapped.d/one"));
  Say("folder away", rmdir("mapped.d"));
  printf("in memory: %c %c %c\n", at[8192], second[8192], third[8192]);
  munmap((void*)at, 40 * 4096);
  munmap((void*)second, 40 * 4096);
  munmap((void*)third, 40 * 4096);
}

int main(void) {
  setvbuf(stdout, NULL, _IOLBF, 0);
  if (chdir("/data")) return 1;
  One("read, private", PROT_READ, MAP_PRIVATE);
  One("read, shared", PROT_READ, MAP_SHARED);
  One("written, shared", PROT_READ | PROT_WRITE, MAP_SHARED);
  One("code", PROT_READ | PROT_EXEC, MAP_PRIVATE);
  return 0;
}
