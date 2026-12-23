// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// A small x86-64 instruction decoder: lengths and the position of each part.

#pragma once
#include <stddef.h>
#include <stdint.h>

struct Insn {
  uint8_t length = 0;
  uint8_t segment = 0;     // 0x64 (fs), 0x65 (gs) or 0
  uint8_t segment_at = 0;  // offsets are from the start of the instruction
  uint8_t rex = 0;
  uint8_t opcode_at = 0;  // the first opcode byte, after all prefixes and REX
  uint8_t map = 0;        // 0: one byte, 1: 0F, 2: 0F 38, 3: 0F 3A
  uint8_t opcode = 0;
  uint8_t modrm_at = 0;  // 0: none
  uint8_t disp_at = 0;
  uint8_t disp_size = 0;
  uint8_t imm_size = 0;
  bool vex = false;  // VEX or EVEX
};

// False if the bytes are not a valid instruction, or more than `size` long.
bool Decode(const uint8_t* code, size_t size, Insn* out);

// Whether what follows the instruction can only be reached by a jump.
bool EndsFlow(const Insn& in, const uint8_t* code);

// Goes over code one instruction after the other.  Between functions there may
// be zero bytes up to the next multiple of 16, which are not instructions:
// taking them for one would lose the start of the function that follows.
class CodeReader {
 public:
  // `address` is where the code runs, if it is not where it is now.
  CodeReader(const uint8_t* code, uint64_t size, uint64_t address)
      : code_(code), size_(size), address_(address) {}
  bool Next();
  uint64_t at = 0;  // offset of the instruction
  bool ok = false;  // or else a byte that starts none
  Insn insn;

 private:
  const uint8_t* code_;
  uint64_t size_, address_;
  bool started_ = false, ended_ = false;
};
