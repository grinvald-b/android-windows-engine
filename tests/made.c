// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Code that a program makes itself, as the JavaScript of a browser does: a page at a time may
// be written, and then run.  In its numbers there are bytes that look like a system call, and
// they must stay as they are; real system calls between them must work.
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

enum { kPages = 40, kSize = kPages * 4096, kMost = 20000 };
static unsigned char* code;
static struct {
  uint32_t at;
  uint64_t wanted;
} all[kMost];
static int made;
static uint32_t used;

static uint64_t Random(void) {
  static uint64_t x = 88172645463325252ull;
  x ^= x << 13, x ^= x >> 7, x ^= x << 17;
  return x;
}
static void Put(const void* bytes, int n) {
  memcpy(code + used, bytes, n);
  used += n;
}
// An address, as most numbers in such code are, with 0F 05 at some place.
static uint64_t Number(void) {
  uint64_t n = Random() & 0x7FFFFFFFFFF8ull;
  const int at = Random() % 5 * 8;
  return (n & ~(0xFFFFull << at)) | 0x050Full << at;
}

static void Make(int kind) {
  const uint64_t number = Number();
  all[made].at = used;
  all[made++].wanted = kind < 11 ? number : (uint64_t)getpid();
  if (kind < 8) {  // movabs rax, number; ret
    Put("\x48\xB8", 2), Put(&number, 8), Put("\xC3", 1);
  } else if (kind < 11) {  // movabs rdx, number; xor eax, eax; add rax, rdx; ret
    Put("\x48\xBA", 2), Put(&number, 8), Put("\x31\xC0\x48\x01\xD0\xC3", 6);
  } else if (kind == 11) {  // mov eax, 39; syscall; ret
    Put("\xB8\x27\x00\x00\x00\x0F\x05\xC3", 8);
  } else {  // mov eax, 38; add eax, 1; mov r10, rcx; syscall; nop; ret
    Put("\xB8\x26\x00\x00\x00\x83\xC0\x01\x49\x89\xCA\x0F\x05\x90\xC3", 15);
  }
}
// mov rax, [rip + 1]; ret; and the number after it
static void MakePool(void) {
  const uint64_t number = Number();
  all[made].at = used;
  all[made++].wanted = number;
  Put("\x48\x8B\x05\x01\x00\x00\x00\xC3", 8), Put(&number, 8);
}

int main(void) {
  code = mmap(NULL, kSize, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  while (used < kSize - 64) Random() % 6 ? Make(Random() % 13) : MakePool();
  int wrong = 0;
  for (int round = 0; round < 2; round++) {
    // A page, or two: each time only what was changed.
    for (int page = 0; page < kPages; page += 1 + (page + round) % 2) {
      const int pages = (page + round) % 2 && page + 1 < kPages ? 2 : 1;
      mprotect(code + page * 4096, pages * 4096, PROT_READ | PROT_WRITE);
      mprotect(code + page * 4096, pages * 4096, PROT_READ | PROT_EXEC);
    }
    for (int i = 0; i < made; i++) {
      const uint64_t got = ((uint64_t(*)(void))(code + all[i].at))();
      if (got == all[i].wanted) continue;
      if (wrong++ < 5) printf("function %d at %x: %llx, not %llx\n", i, all[i].at, (long long)got, (long long)all[i].wanted);
    }
  }
  printf("%d functions, %d wrong\n", made, wrong);
  return 0;
}
