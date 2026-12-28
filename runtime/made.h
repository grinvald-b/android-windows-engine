// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Which bytes are instructions, in code that comes from no file.

#pragma once
#include <stddef.h>
#include <stdint.h>
#include <string.h>

#include "x86.h"

// What stands between functions, and does nothing.
bool IsFiller(const Insn& in);

// In code that the program made itself there are numbers too, in instructions and between them,
// and what it changed may begin in the middle of an instruction.  Read from a wrong place, a
// part of an address looks like a system call, and a change would make it another address.
// But who begins at a wrong place soon comes to the right ones: an instruction begins at p if
// most of those who start before it come there.
struct Way {
  bool good;           // to p
  bool ended;          // what is just before p does not go on there
  const uint8_t* rax;  // on it: where rax was set, since the last place that the code does not go on after; or null
};
// What PatchCode writes.  Programs may have the same bytes (Firefox fills with hlt what is before a table), so who reads
// the code later asks whether it was us.
constexpr uint8_t kShortTrap = 0xF4;  // hlt: in the place of the first byte, and the others stay
constexpr uint8_t kLongJump = 0x2E;   // before a jump that takes the place of a longer instruction; it means nothing there
bool WasChanged(const uint8_t* p);    // whether PatchCode wrote one of them here  (patch.cc; tests/made_test.cc has its own)

constexpr int kAround = 256;  // how far before p it looks, if it can
// (gs: whether there can be instructions that use it.  If not, what looks so is a number.)
Way WayTo(const uint8_t* readable, const uint8_t* p, const uint8_t* end, bool gs);

// Whether 0F 05 at p is a system call.  "Direct": mov eax, number is just before it.
bool IsSyscall(const uint8_t* readable, const uint8_t* p, const uint8_t* end, bool gs, bool* direct);

// Whether an instruction that uses gs begins at p.
bool IsSegment(const uint8_t* readable, const uint8_t* p, const uint8_t* end, Insn* in);

// Calls f(p, in) for each of those that begins in code-last; the end of one may be behind that.
template <typename F>
void ForEachSegment(const uint8_t* readable, uint8_t* code, uint8_t* last, const uint8_t* end, F f) {
  for (uint8_t* p = code; p < last && (p = static_cast<uint8_t*>(memchr(p, 0x65, last - p))) != nullptr; p++) {
    Insn in;
    if (IsSegment(readable, p, end, &in)) f(p, in);
    // (Or there is another prefix before that one.)
    else if (p > code && (p[-1] == 0x66 || p[-1] == 0xF0 || p[-1] == 0xF2 || p[-1] == 0xF3) && IsSegment(readable, p - 1, end, &in)) f(p - 1, in);
  }
}

// Calls f(p, mov) for each system call that begins in code-last, where mov is that of its number just before it, or
// null.  f may change both.  What is around it can be read, from "readable" to "end".
template <typename F>
void ForEachSyscall(const uint8_t* readable, uint8_t* code, uint8_t* last, const uint8_t* end, bool gs, F f) {
  for (uint8_t* p = code; p < last && (p = static_cast<uint8_t*>(memchr(p, 0x0F, last - p))) != nullptr; p++) {
    bool direct = false;
    if (end - p < 2 || p[1] != 0x05 || !IsSyscall(readable, p, end, gs, &direct)) continue;
    uint8_t* mov = direct ? p - (p[-5] == 0xB8 ? 5 : 7) : nullptr;
    f(p, mov >= code ? mov : nullptr);
  }
}
