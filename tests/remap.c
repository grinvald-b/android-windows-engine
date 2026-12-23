// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// mremap over memory that other threads read: they see the old pages or the new ones, and never
// anything else.  Android's linker changes its table of allowed calls so, while the program runs.
#define _GNU_SOURCE
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/prctl.h>

enum { kReaders = 3, kTimes = 4000, kSize = 4 * 4096, kWords = kSize / 2 };
static _Atomic uint16_t* table;
static atomic_int stop, wrong, started;

static void* Read(void* argument) {
  started++;
  for (unsigned at = (uintptr_t)argument * 977; !stop; at += 13) {
    const uint16_t is = table[at % kWords];
    if (is != 0x1111 && is != 0x2222) wrong++;
  }
  return NULL;
}

int main(void) {
  table = mmap(NULL, kSize, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  memset((void*)table, 0x11, kSize);
  mprotect((void*)table, kSize, PROT_READ);
  pthread_t readers[kReaders];
  for (uintptr_t i = 0; i < kReaders; i++) pthread_create(&readers[i], NULL, Read, (void*)i);
  while (started < kReaders) {}
  int failed = 0;
  for (int turn = 0; turn < kTimes; turn++) {
    void* fresh = mmap(NULL, kSize, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    memset(fresh, turn % 2 ? 0x11 : 0x22, kSize);
    mprotect(fresh, kSize, PROT_READ);
    failed += mremap(fresh, kSize, kSize, MREMAP_MAYMOVE | MREMAP_FIXED, (void*)table) != (void*)table;
  }
  stop = 1;
  for (int i = 0; i < kReaders; i++) pthread_join(readers[i], NULL);
  printf("replaced %d times, %d failed; read something else: %s\n", kTimes, failed, wrong ? "yes" : "never");

  // Larger than what comes, with a part that nobody has touched, and the old place is free afterwards.
  char* from = mmap(NULL, 3 * 4096, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  char* to = mmap(NULL, 6 * 4096, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  memset(to, 5, 6 * 4096);
  from[4096] = 1;
  char* now = mremap(from, 3 * 4096, 5 * 4096, MREMAP_MAYMOVE | MREMAP_FIXED, to);
  int sum = 0;
  for (int i = 0; now == to && i < 5 * 4096; i++) sum += now[i];
  now[5 * 4096 - 1] = 3;
  printf("moved %d, holds %d, %d and %d, behind it %d\n", now == to, sum, now[4096], now[5 * 4096 - 1], to[5 * 4096]);
  void* again = mmap(from, 4096, PROT_READ, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
  printf("the old place is free: %d\n", again == from);
  return 0;
}
