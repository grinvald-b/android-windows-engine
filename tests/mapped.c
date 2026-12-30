// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// A file that is in memory can be deleted and replaced, and what is in memory stays.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/uio.h>
#include <sys/wait.h>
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

// Which of its pages are as in the file, one letter for each: s(ame) or o(ther).
static void Pages(const char* what, const char* at, const char* file, int many) {
  printf("%s: ", what);
  for (int i = 0; i < many; i++) putchar(memcmp(at + i * 4096, file + i * 4096, 4096) ? 'o' : 's');
  putchar('\n');
}

// A file of Android, which nobody can change, is lent: whoever writes gets a copy, and nobody else sees it.
static void Lent(void) {
  enum { kPages = 8 };
  static char file[kPages * 4096];
  printf("-- a file of Android\n");
  const int fd = open("/system/lib64/libc.so", O_RDONLY);
  Say("read", read(fd, file, sizeof file) == sizeof file ? 0 : -1);
  char* one = mmap(NULL, sizeof file, PROT_READ, MAP_PRIVATE, fd, 0);
  char* two = mmap(NULL, sizeof file, PROT_READ, MAP_PRIVATE, fd, 0);
  char* rest = mmap(NULL, 2 * 4096, PROT_READ, MAP_PRIVATE, fd, 4096);
  close(fd);
  Pages("one", one, file, kPages);
  Say("a page may be written", mprotect(one + 3 * 4096, 4096, PROT_READ | PROT_WRITE));
  Pages("before it is", one, file, kPages);
  one[3 * 4096 + 5] ^= 1;
  Pages("one", one, file, kPages);
  Pages("two", two, file, kPages);
  Say("all may be written", mprotect(one, sizeof file, PROT_READ | PROT_WRITE));
  one[0] ^= 1, one[7 * 4096] ^= 1;
  Pages("one", one, file, kPages);
  fflush(stdout);
  const pid_t child = fork();
  if (child == 0) {
    Pages("the child has two", two, file, kPages);
    Say("it may write", mprotect(two + 4096, 2 * 4096, PROT_READ | PROT_WRITE));
    two[4096] ^= 1;
    Pages("and wrote", two, file, kPages);
    fflush(stdout);
    _exit(7);
  }
  int status = 0;
  waitpid(child, &status, 0);
  printf("it ended with %d\n", WEXITSTATUS(status));
  Pages("two", two, file, kPages);
  Say("a hole", munmap(two + 2 * 4096, 4096));
  Say("nobody may read", mprotect(two + 4096, 4096, PROT_NONE));
  Say("and again", mprotect(two + 4096, 4096, PROT_READ | PROT_WRITE));
  Pages("two", two, file, 2);
  Pages("after the hole", two + 3 * 4096, file + 3 * 4096, kPages - 3);
  char* moved = mremap(rest, 2 * 4096, 2 * 4096, MREMAP_MAYMOVE | MREMAP_FIXED, one);
  Say("moved", moved == one ? 0 : -1);
  Pages("moved", one, file + 4096, 2);
  Pages("behind it", one + 2 * 4096, file + 2 * 4096, kPages - 2);
  munmap(one, sizeof file);
  munmap(two, sizeof file);
}

// The same with all of a file that ends inside a page: after its end there are zeros.
static void End(void) {
  static char file[4 << 20];
  printf("-- the end of a file of Android\n");
  const int fd = open("/system/fonts/Roboto-Regular.ttf", O_RDONLY);
  const long size = read(fd, file, sizeof file);
  const int pages = (int)((size + 4095) / 4096);
  char* one = mmap(NULL, size, PROT_READ, MAP_PRIVATE, fd, 0);
  char* two = mmap(NULL, 2 * 4096, PROT_READ, MAP_PRIVATE, fd, (pages - 2) * 4096L);
  close(fd);
  Say("it ends inside a page", size > 0 && size < (long)sizeof file && size % 4096 ? 0 : -1);
  Say("all of it is there", memcmp(one, file, pages * 4096L) ? -1 : 0);
  Pages("its last two", two, file + (pages - 2) * 4096L, 2);
  Say("they may be written", mprotect(one + (pages - 2) * 4096L, 2 * 4096, PROT_READ | PROT_WRITE));
  one[(pages - 1) * 4096L - 1] ^= 1, one[pages * 4096L - 1] = 1;
  Pages("one", one + (pages - 4) * 4096L, file + (pages - 4) * 4096L, 4);
  Pages("two", two, file + (pages - 2) * 4096L, 2);
  Say("half of it away", munmap(one, pages / 2 * 4096L));
  Pages("the rest", one + pages / 2 * 4096L, file + pages / 2 * 4096L, 3);
  munmap(one + pages / 2 * 4096L, (pages - pages / 2) * 4096L);
  munmap(two, 2 * 4096);
}

// What ART does with its files: they may be written at first, and only read later.
static void Later(void) {
  enum { kPages = 40 };
  static char file[kPages * 4096];
  printf("-- a file of Android that may be written at first\n");
  const int fd = open("/system/lib64/libc.so", O_RDONLY);
  Say("read", read(fd, file, sizeof file) == sizeof file ? 0 : -1);
  char* one = mmap(NULL, sizeof file, PROT_READ | PROT_WRITE, MAP_PRIVATE, fd, 0);
  char* two = mmap(NULL, sizeof file, PROT_READ | PROT_WRITE, MAP_PRIVATE, fd, 0);
  char* three = mmap(NULL, sizeof file, PROT_READ | PROT_WRITE, MAP_PRIVATE, fd, 0);
  char* four = mmap(NULL, sizeof file, PROT_READ | PROT_WRITE, MAP_PRIVATE, fd, 0);
  Pages("one", one, file, 8);
  Say("nobody wrote, and it is only read", mprotect(one, sizeof file, PROT_READ));
  Pages("one", one, file, 8);
  two[5 * 4096 + 7] ^= 1;
  Pages("two", two, file, 8);
  Say("it is only read", mprotect(two, sizeof file, PROT_READ));
  Pages("two", two, file, 8);
  Pages("one", one, file, 8);
  // What the system writes into it, and a hole beside it.
  int ends[2];
  Say("pipe", pipe(ends));
  char word[8] = {};
  for (int i = 0; i < 8; i++) word[i] = (char)(file[2 * 4096 + i] ^ 1);
  Say("written", write(ends[1], word, 8) == 8 ? 0 : -1);
  Say("read into it", read(ends[0], three + 2 * 4096, 8) == 8 ? 0 : -1);
  close(ends[0]), close(ends[1]);
  Say("a hole", munmap(three + 4 * 4096, 4096));
  Pages("three", three, file, 4);
  Pages("after the hole", three + 5 * 4096, file + 5 * 4096, 4);
  three[6 * 4096] ^= 1;
  Say("a part is only read", mprotect(three + 5 * 4096, 4096, PROT_READ));
  Pages("after the hole", three + 5 * 4096, file + 5 * 4096, 4);
  // A child has what was written, and each writes for itself.
  four[4096] ^= 1;
  fflush(stdout);
  const pid_t child = fork();
  if (child == 0) {
    Pages("the child has four", four, file, 8);
    four[3 * 4096] ^= 1;
    Pages("and wrote", four, file, 8);
    char* five = mmap(NULL, sizeof file, PROT_READ | PROT_WRITE, MAP_PRIVATE, fd, 0);
    five[0] ^= 1;
    Pages("it has five", five, file, 3);
    fflush(stdout);
    _exit(8);
  }
  int status = 0;
  waitpid(child, &status, 0);
  printf("it ended with %d\n", WEXITSTATUS(status));
  Pages("four", four, file, 8);
  four[7 * 4096] ^= 1;
  Pages("four", four, file, 8);
  close(fd);
  munmap(one, sizeof file), munmap(two, sizeof file), munmap(three, 4 * 4096), munmap(three + 5 * 4096, sizeof file - 5 * 4096), munmap(four, sizeof file);
}

// The memory of the program itself, which may be there or not.
static void Copied(void) {
  char* two = mmap(NULL, 2 * 4096, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  memset(two, 'a', 2 * 4096);
  mprotect(two + 4096, 4096, PROT_NONE);
  char text[32] = "", more[8] = "";
  struct iovec here[2] = {{text, 5}, {more, 7}}, there = {two, 12};
  printf("copied %ld", (long)process_vm_readv(getpid(), here, 2, &there, 1, 0));
  printf(" %s %s\n", text, more);
  there = (struct iovec){two + 4090, 12};
  printf("up to the end %ld\n", (long)process_vm_readv(getpid(), here, 2, &there, 1, 0));
  there.iov_base = two + 4096;
  Say("not there", process_vm_readv(getpid(), here, 2, &there, 1, 0));
  there.iov_base = two + 1;
  strcpy(text, "WORDS");
  printf("written %ld", (long)process_vm_writev(getpid(), here, 1, &there, 1, 0));
  printf(" %.8s\n", two);
  Say("flags", process_vm_readv(getpid(), here, 1, &there, 1, 1));
  Say("nobody", process_vm_readv(999999999, here, 1, &there, 1, 0));
  munmap(two, 2 * 4096);
}

int main(void) {
  setvbuf(stdout, NULL, _IOLBF, 0);
  if (chdir("/data")) return 1;
  Copied();
  Lent();
  End();
  Later();
  One("read, private", PROT_READ, MAP_PRIVATE);
  One("read, shared", PROT_READ, MAP_SHARED);
  One("written, shared", PROT_READ | PROT_WRITE, MAP_SHARED);
  One("code", PROT_READ | PROT_EXEC, MAP_PRIVATE);
  return 0;
}
