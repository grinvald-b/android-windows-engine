// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

#include "made.h"

#include <string.h>

#include <algorithm>

namespace {

// Whether the instruction leaves something in rax, where the number of a system call is.
bool SetsRax(const Insn& in, const uint8_t* p) {
  if (in.vex) return false;
  const uint8_t op = in.opcode, modrm = in.modrm_at ? p[in.modrm_at] : 0;
  const bool to_rm = in.modrm_at && modrm >> 6 == 3 && (modrm & 7) == 0 && !(in.rex & 1);
  const bool to_reg = in.modrm_at && (modrm & 0x38) == 0 && !(in.rex & 4);
  if (in.map == 1) return ((op & 0xF0) == 0x40 || (op & 0xF6) == 0xB6) && to_reg;  // cmov, movzx, movsx
  if (in.map != 0) return false;
  if (op == 0xB8 || op == 0x58 || (op > 0x90 && op < 0x98)) return !(in.rex & 1) || op > 0x90;
  if (op < 0x40 && (op & 7) == 5) return op != 0x3D;  // add, or, and, sub, xor with a number
  if ((op < 0x38 && (op & 7) == 1) || op == 0x89 || op == 0xC7 || op == 0x83 || op == 0x81 || op == 0xC1 || op == 0xF7) return to_rm;
  if ((op < 0x38 && (op & 7) == 3) || op == 0x8B || op == 0x8D || op == 0x63) return to_reg;
  return op == 0xE8 || (op == 0xFF && (modrm >> 3 & 7) == 2);  // the result of a function
}

// The number of a system call, in the 4 bytes at p.
bool SmallNumber(const uint8_t* p) { return p[1] < 4 && p[2] == 0 && p[3] == 0; }

// Programs that make code keep what they need in it as 8 bytes, at multiples of 8.
bool IsAddress(const uint8_t* p) {
  uint64_t v;
  memcpy(&v, p, 8);
  return v >> 48 == 0 && v >> 32 != 0;
}

}  // namespace

bool IsFiller(const Insn& in) {
  return !in.vex && ((in.map == 0 && (in.opcode == 0x90 || in.opcode == 0xCC)) || (in.map == 1 && in.opcode == 0x1F));
}

Way WayTo(const uint8_t* readable, const uint8_t* p, const uint8_t* end) {
  constexpr int kNear = 16, kFar = 64;
  int come = 0, pass = 0;
  const uint8_t* first = nullptr;
  for (const uint8_t* start = p - std::min<ptrdiff_t>(p - readable, kFar); start < p; start++) {
    const uint8_t *at = start, *rax = nullptr;
    bool ended = false;
    Insn in;
    while (at < p) {
      if (ended && (reinterpret_cast<uint64_t>(at) & 7) == 0 && end - at >= 8 && IsAddress(at)) {
        at += 8;  // (numbers behind a function)
        continue;
      }
      if (!Decode(at, end - at, &in)) break;
      if (EndsFlow(in, at)) ended = true, rax = nullptr;
      else if (!IsFiller(in)) ended = false;
      if (SetsRax(in, at)) rax = at;
      at += in.length;
    }
    if (at == p && come == 0 && rax != nullptr) first = rax;
    if (start + kNear > p) continue;
    come += at == p;
    pass += at > p;
  }
  return {come >= pass, first};  // (nothing before: the memory begins, and an instruction with it)
}

bool IsSyscall(const uint8_t* readable, const uint8_t* p, const uint8_t* end, bool* direct) {
  const auto there = [&](int n) { return p - readable >= n; };
  const bool small = there(5) && SmallNumber(p - 4);
  for (int n = 2; n <= 9 && there(n); n++) {  // mov register, 8 bytes: do they have it?
    const uint8_t* s = p - n;
    if ((s[0] & 0xFE) != 0x48 || (s[1] & 0xF8) != 0xB8 || end - s < 10) continue;
    // (Or the 48 belongs to what is before "mov eax, number".  Then what follows makes no address, nor what
    // JavaScript has in the place of one, with FFF0 or more above it.)
    const int above = s[8] | s[9] << 8;
    if (n != 6 || !small || s[1] != 0xB8 || above == 0 || above >= 0xFFF0) return false;
  }
  const bool other = there(6) && (p[-6] & 0xF0) == 0x40 && (p[-6] & 1);  // (REX.B: that is r8d)
  *direct = small && ((p[-5] == 0xB8 && !other) || (there(7) && p[-7] == 0x48 && p[-6] == 0xC7 && p[-5] == 0xC0));
  if (*direct) return true;
  const Way way = WayTo(readable, p, end);
  if (!way.good || (way.rax == nullptr && !(end - p > 2 && p[2] == 0xC3))) return false;
  const uint8_t* words = p - (reinterpret_cast<uint64_t>(p) & 7);
  if (words < readable || end - words < 8 || !IsAddress(words)) return true;
  while (words - readable >= 8 && IsAddress(words - 8)) words -= 8;
  return way.rax != nullptr && way.rax < words;  // among addresses it is a part of one
}
