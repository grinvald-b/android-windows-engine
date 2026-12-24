// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Several threads load code with many system calls and take it away again, all at the same time.
#define _GNU_SOURCE
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>

enum { kThreads = 4, kTimes = 40 };
static atomic_int wrong, loaded;

static void* Load(void* argument) {
  const long number = (long)argument, size = (number + 1) * 16384;
  const unsigned char ask[] = {0xB8, SYS_getppid, 0, 0, 0, 0x0F, 0x05, 0xC3};  // mov eax, number; syscall; ret
  const int fd = memfd_create("calls", 0);
  if (fd < 0 || ftruncate(fd, size)) return wrong++, NULL;
  unsigned char* to = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  for (long at = 0; at < size; at += sizeof ask) memcpy(to + at, ask, sizeof ask);
  munmap(to, size);
  const int parent = getppid();
  for (int turn = 0; turn < kTimes; turn++) {
    char* code = mmap(NULL, size, PROT_READ | PROT_EXEC, MAP_PRIVATE, fd, 0);
    if (code == MAP_FAILED) return wrong++, NULL;
    for (long at = turn * 8; at < size; at += 4096) wrong += ((int (*)(void))(code + at))() != parent;
    munmap(code, size);
    loaded++;
  }
  return NULL;
}

int main(void) {
  pthread_t threads[kThreads];
  for (long i = 0; i < kThreads; i++) pthread_create(&threads[i], NULL, Load, (void*)i);
  for (int i = 0; i < kThreads; i++) pthread_join(threads[i], NULL);
  printf("code loaded %d times, %d wrong answers\n", loaded, wrong);
  return 0;
}
