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
  int segment;           // or -1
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
// An address, as most numbers in such code are, with 0F 05 at some place, or with 65 8B or 65 48
// 8B, as an instruction that uses gs begins.
static int with_gs = 1;  // or the code never uses it, and all that looks so is a number
static uint64_t AnyNumber(void) {
  if (!with_gs && Random() % 8 == 0) return 0x25048B65ull | Random() % 4096 << 32;  // as mov eax, gs:[...]
  uint64_t n = Random() & 0x7FFFFFFFFFF8ull;
  const int at = Random() % 5 * 8, kind = Random() % 5;
  if (kind == 0) return (n & ~(0xFFFFull << at)) | 0x8B65ull << at;
  if (kind == 1 && at < 32) return (n & ~(0xFFFFFFull << at)) | 0x8B4865ull << at;
  if (kind == 2) return (n & ~(0xFFFFull << at)) | 0x3365ull << at;  // xor reg, gs:[...], of 3 bytes and more
  return (n & ~(0xFFFFull << at)) | 0x050Full << at;
}
// (Not one whose bytes are all of "mov register, gs:[small distance]": nobody could tell it from that.)
static uint64_t Number(void) {
  for (;;) {
    const uint64_t n = AnyNumber();
    if (!with_gs) return n;
    const uint64_t after = n >> ((n >> 8 & 0xF0) == 0x40 ? 16 : 8);
    if ((n & 0xFF) != 0x65 || (after >> 8 & 0xC7) != 4 || (after >> 16 & 0xFF) != 0x25 || (after >> 24 & 0xFFFFFFFF) >= 4096) return n;
  }
}

static uint32_t Part(void) {
  const uint32_t n = Random() & 0x3FFFFFFF;
  const int at = Random() % 3 * 8;
  return (n & ~(0xFFFFu << at)) | (Random() % 3 ? 0x050Fu : 0x8B65u) << at;
}

static uint64_t of_gs[2] = {0x1122334455667788, 0x99};  // where gs points

static void Make(int kind) {
  if (kind >= 16) {
    all[made].at = used;
    all[made].syscall = 0;
    all[made].wanted = of_gs[0];
    if (kind == 16) {  // mov rax, gs:[0]; ret
      all[made++].segment = used;
      Put("\x65\x48\x8B\x04\x25\x00\x00\x00\x00\xC3", 10);
    } else if (kind == 18) {  // xor edx, edx; mov rax, gs:[rdx + 0]; ret
      all[made++].segment = used + 2;
      Put("\x31\xD2\x65\x48\x8B\x42\x00\xC3", 8);
    } else {  // xor edx, edx; mov rax, gs:[rdx]; ret
      all[made++].segment = used + 2;
      Put("\x31\xD2\x65\x48\x8B\x02\xC3", 7);
    }
    return;
  }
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
// mov rax, [rip + distance]; ret; and one of some numbers after it, at multiples of 8 as such programs do.  Some are as
// long as the table where the interpreter of a browser looks for its next step, and before it can be hlt or int3.
static void MakePool(void) {
  const int count = 1 + Random() % (Random() % 32 == 0 && used < kSize - 4096 ? 300 : 3), mine = Random() % count;
  const uint32_t pad = -(used + 8) & 7, distance = 1 + pad + 8 * mine;
  all[made].at = used;
  all[made].syscall = 0;
  Put("\x48\x8B\x05", 3), Put(&distance, 4);
  Put(Random() % 2 ? "\xC3\xCC\xCC\xCC\xCC\xCC\xCC\xCC" : "\xC3\xF4\xF4\xF4\xF4\xF4\xF4\xF4", 1 + pad);
  for (int i = 0; i < count; i++) {
    const uint64_t number = Number();
    if (i == mine) all[made].wanted = number;
    Put(&number, 8);
  }
  made++;
}

static void MakeAll(void) {
  made = 0, used = 0;
  memset(all, 0, sizeof all);
  for (int i = 0; i < kMost; i++) all[i].segment = -1;
  memset(code, 0, kSize);
  while (used < kSize - 64) {
    if (Random() % 6) Make(Random() % (with_gs ? 19 : 16));
    else MakePool();
  }
}
