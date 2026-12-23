// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Many small functions, as programs make them that make code, and what each of them returns.
#include <stdint.h>
#include <string.h>
#include <unistd.h>

enum { kPages = 40, kSize = kPages * 4096, kMost = 40000 };
static unsigned char* code;
static struct {
  uint32_t at, syscall;  // or 0: it has none
  uint64_t wanted;
} all[kMost];
static int made;
static uint32_t used;
static uint64_t seed = 88172645463325252ull;

static uint64_t Random(void) {
  seed ^= seed << 13, seed ^= seed >> 7, seed ^= seed << 17;
  return seed;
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

static uint32_t Part(void) {
  const uint32_t n = Random() & 0x3FFFFFFF;
  const int at = Random() % 3 * 8;
  return (n & ~(0xFFFFu << at)) | 0x050Fu << at;
}

static void Make(int kind) {
  if (kind >= 13) {
    // mov eax, 4 bytes; ret.  Or lea rax, [rip + 4 bytes]; ret
    const uint32_t part = Part();
    all[made].at = used;
    all[made].syscall = 0;
    if (kind < 15) Put("\xB8", 1);
    else Put("\x48\x8D\x05", 3);
    Put(&part, 4);
    all[made++].wanted = kind < 15 ? part : (uint64_t)(code + used) + (int64_t)(int32_t)part;
    Put("\xC3", 1);
    return;
  }
  const uint64_t number = Number();
  all[made].at = used;
  all[made].syscall = kind < 11 ? 0 : used + (kind == 11 ? 5 : 11);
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
// mov rax, [rip + distance]; ret; and one of some numbers after it, at multiples of 8 as such programs do
static void MakePool(void) {
  const int count = 1 + Random() % 3, mine = Random() % count;
  const uint32_t pad = -(used + 8) & 7, distance = 1 + pad + 8 * mine;
  all[made].at = used;
  all[made].syscall = 0;
  Put("\x48\x8B\x05", 3), Put(&distance, 4), Put("\xC3\xCC\xCC\xCC\xCC\xCC\xCC\xCC", 1 + pad);
  for (int i = 0; i < count; i++) {
    const uint64_t number = Number();
    if (i == mine) all[made].wanted = number;
    Put(&number, 8);
  }
  made++;
}

static void MakeAll(void) {
  made = 0, used = 0;
  memset(code, 0, kSize);
  while (used < kSize - 64) {
    if (Random() % 6) Make(Random() % 16);
    else MakePool();
  }
}
