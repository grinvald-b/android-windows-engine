// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

#include "made.h"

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
bool SmallNumber(const uint8_t* p) { return p[1] < 2 && p[2] == 0 && p[3] == 0; }

// Programs that make code keep what they need in it as 8 bytes, at multiples of 8: addresses and small numbers.
// (But "mov rax, gs:[0]" is that instruction, though the end of its distance is 0 as well.  Such distances
// are small: what programs keep there for each thread is not much.  And if nobody can use gs, it is a number.)
bool IsAddress(const uint8_t* p, bool gs) {
  const uint8_t* op = p + ((p[1] & 0xF0) == 0x40 ? 2 : 1);
  const bool of_thread = (p[0] == 0x64 || (gs && p[0] == 0x65)) && (op[1] & 0xC7) == 0x04 && op[2] == 0x25 && op[3] % 4 == 0 && op[4] < 0x10;
  return p[6] == 0 && p[7] == 0 && !of_thread;
}

// Whether the 8 bytes at "word" are one of so many addresses in a row that this is no code, wherever the row begins.
bool InRow(const uint8_t* readable, const uint8_t* word, const uint8_t* end, bool gs) {
  constexpr int kMany = 16;
  int many = 0;
  for (const uint8_t* at = word; many < kMany && at >= readable && end - at >= 8 && IsAddress(at, gs); at -= 8) many++;
  if (many == 0) return false;
  for (const uint8_t* at = word + 8; many < kMany && end - at >= 8 && IsAddress(at, gs); at += 8) many++;
  return many == kMany;
}

// If PatchCode changed something here: what follows that, where the code goes on.  Or null.
const uint8_t* Changed(const uint8_t* at, const uint8_t* end) {
  if (at[0] == kShortTrap && end - at >= 2 && WasChanged(at)) {  // only this byte of it is another
    Insn rest;
    if (at[1] == 0x05) return at + 2;
    return Decode(at + 1, end - at - 1, &rest) ? at + 1 + rest.length : nullptr;
  }
  if (at[0] == kLongJump && WasChanged(at)) {
    const uint8_t* jump = at;
    while (jump < end && jump < at + 15 && *jump == kLongJump) jump++;
    return end - jump >= 5 && (*jump == 0xE9 || *jump == 0xE8) ? jump + 5 : nullptr;
  }
  if (at[0] != 0xE9 || end - at < 7) return nullptr;
  const uint8_t* trap = at + 5;  // (it had the number of a system call, which follows)
  while (trap < at + 7 && *trap == 0x90) trap++;
  return end - trap >= 2 && trap[0] == kShortTrap && trap[1] == 0x05 && WasChanged(trap) ? trap + 2 : nullptr;
}

}  // namespace

// Whether p is in one of some addresses that stand behind a function.
static bool InList(const uint8_t* readable, const uint8_t* p, const uint8_t* end, bool gs) {
  if (InRow(readable, p - (reinterpret_cast<uint64_t>(p) & 7), end, gs)) return true;
  for (const uint8_t* word = p - (reinterpret_cast<uint64_t>(p) & 7); word >= readable && end - word >= 8 && IsAddress(word, gs); word -= 8) {
    const Way list = WayTo(readable, word, end, gs);
    if (list.good && list.ended) return true;
  }
  return false;
}

bool IsFiller(const Insn& in) {
  return !in.vex && ((in.map == 0 && (in.opcode == 0x90 || in.opcode == 0xCC)) || (in.map == 1 && in.opcode == 0x1F));
}

Way WayTo(const uint8_t* readable, const uint8_t* p, const uint8_t* end, bool gs) {
  constexpr int kNear = 16;
  struct Place {
    int ways = 0, most = 0;  // how many come here, and how many of them together from one place before
    bool ended = false;      // there the code does not go on after
    const uint8_t* rax = nullptr;
  };
  Place all[kAround + 1];
  const uint8_t* first = p - std::min<ptrdiff_t>(p - readable, kAround);
  int pass = 0;
  bool row = false;
  for (const uint8_t* at = first; at < p; at++) {
    const uint8_t* word = at - (reinterpret_cast<uint64_t>(at) & 7);
    if (at == first || at == word) row = InRow(readable, word, end, gs);
    Place& here = all[at - first];
    if (at + kNear <= p) here.ways++;
    if (at == readable && p - readable < kAround) here.ways += kAround / 4;  // nothing is before: so an instruction, most likely
    if (here.ways == 0) continue;
    Place next = here;
    const uint8_t* to = at + 8;
    if (row) {  // on to the next one, and code begins after the last
      to = word + 8;
      next.ended = true, next.rax = nullptr;
    } else if (!here.ended || at != word || end - at < 8 || !IsAddress(at, gs)) {  // (or numbers behind a function)
      Insn in;
      if (!Decode(at, end - at, &in) || (in.segment == 0x65 && !gs)) continue;
      to = at + in.length;
      if (EndsFlow(in, at)) next.ended = true, next.rax = nullptr;
      else if (!IsFiller(in)) next.ended = false;
      if (SetsRax(in, at)) next.rax = at;
      if (const uint8_t* after = Changed(at, end)) {
        to = after;
        next.ended = false;
      }
    }
    if (to > p) {
      pass += here.ways;
      continue;
    }
    Place& there = all[to - first];
    there.ways += here.ways;
    if (here.ways > there.most) there.most = here.ways, there.ended = next.ended, there.rax = next.rax;
  }
  const Place& last = all[p - first];
  return {last.ways > pass || p == first, last.ended, last.rax};
}

bool IsSyscall(const uint8_t* readable, const uint8_t* p, const uint8_t* end, bool gs, bool* direct) {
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
  const Way way = WayTo(readable, p, end, gs);
  if (!*direct && (!way.good || (way.rax == nullptr && !(end - p > 2 && p[2] == 0xC3)))) return false;
  return !InList(readable, p, end, gs);
}

bool IsSegment(const uint8_t* readable, const uint8_t* p, const uint8_t* end, Insn* in) {
  if (!Decode(p, end - p, in) || in->segment != 0x65 || in->modrm_at == 0 || (in->map == 0 && in->opcode == 0x8D)) return false;
  for (int n = 2; n <= 9 && p - readable >= n; n++) {  // mov register, 8 bytes: do they have it?
    const uint8_t* s = p - n;
    if ((s[0] & 0xFE) != 0x48 || (s[1] & 0xF8) != 0xB8 || end - s < 10) continue;
    const int above = s[8] | s[9] << 8;
    if (above == 0 || above >= 0xFFF0) return false;  // an address, or what JavaScript has in the place of one
  }
  return WayTo(readable, p, end, true).good && !InList(readable, p, end, true);
}
