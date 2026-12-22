// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

#include "x86.h"

namespace {

enum : uint8_t { kNone, kModrm, kImm8, kImm32, kModrmImm8, kModrmImm32, kBad, kSpecial };

uint8_t OneByte(uint8_t op) {
  if (op < 0x40) {
    switch (op & 7) {
      case 4: return kImm8;
      case 5: return kImm32;
      case 6:
      case 7: return kBad;
      default: return kModrm;
    }
  }
  if (op < 0x60) return kNone;
  if (op < 0x70) {
    static const uint8_t t[] = {kBad,   kBad,        kBad,  kModrm,     kBad,  kBad,  kBad,  kBad,
                                kImm32, kModrmImm32, kImm8, kModrmImm8, kNone, kNone, kNone, kNone};
    return t[op - 0x60];
  }
  if (op < 0x80) return kImm8;
  if (op == 0x80 || op == 0x83) return kModrmImm8;
  if (op == 0x81) return kModrmImm32;
  if (op == 0x82) return kBad;
  if (op < 0x90) return kModrm;
  if (op == 0x9A) return kBad;
  if (op < 0xA0) return kNone;
  if (op < 0xA4) return kSpecial;
  if (op == 0xA8) return kImm8;
  if (op == 0xA9) return kImm32;
  if (op < 0xB0) return kNone;
  if (op < 0xB8) return kImm8;
  if (op < 0xC0) return kSpecial;
  switch (op) {
    case 0xC0: case 0xC1: case 0xC6: return kModrmImm8;
    case 0xC7: return kModrmImm32;
    case 0xC2: case 0xCA: case 0xC8: case 0xF6: case 0xF7: return kSpecial;
    case 0xC3: case 0xC9: case 0xCB: case 0xCC: case 0xCF: case 0xD7: return kNone;
    case 0xCD: return kImm8;
    case 0xCE: case 0xD4: case 0xD5: case 0xD6: case 0xEA: return kBad;
    case 0xE8: case 0xE9: return kSpecial;
    case 0xFE: case 0xFF: return kModrm;
    default: break;
  }
  if (op >= 0xD0 && op < 0xE0) return kModrm;
  if (op >= 0xE0 && op < 0xE8) return kImm8;
  if (op == 0xEB) return kImm8;
  return kNone;
}

bool TwoByteHasImm8(uint8_t op) {
  return (op >= 0x70 && op <= 0x73) || op == 0xA4 || op == 0xAC || op == 0xBA || op == 0xC2 ||
         (op >= 0xC4 && op <= 0xC6) || op == 0x0F;
}

bool TwoByteHasModrm(uint8_t op) {
  if (op >= 0x04 && op <= 0x0E) return op == 0x0D;
  if (op >= 0x30 && op <= 0x3F) return false;
  if (op == 0x77 || (op >= 0x80 && op <= 0x8F) || (op >= 0xC8 && op <= 0xCF)) return false;
  return !(op == 0xA0 || op == 0xA1 || op == 0xA2 || op == 0xA8 || op == 0xA9 || op == 0xAA);
}

}  // namespace

bool Decode(const uint8_t* p, size_t size, Insn* out) {
  *out = Insn();
  if (size > 15) size = 15;
  size_t at = 0;
  bool operand16 = false, address32 = false;
  for (; at < size; at++) {
    uint8_t b = p[at];
    if (b == 0x66) {
      operand16 = true;
    } else if (b == 0x67) {
      address32 = true;
    } else if (b == 0x64 || b == 0x65) {
      out->segment = b;
      out->segment_at = at;
    } else if (b != 0xF0 && b != 0xF2 && b != 0xF3 && b != 0x2E && b != 0x36 && b != 0x3E &&
               b != 0x26) {
      break;
    }
  }
  if (at < size && (p[at] & 0xF0) == 0x40) out->rex = p[at++];
  if (at >= size) return false;
  out->opcode_at = at;
  const bool wide = out->rex & 8;
  size_t imm = 0;
  bool modrm = false;
  uint8_t op = p[at++];
  if (op == 0xC4 || op == 0xC5 || op == 0x62) {
    size_t payload = op == 0xC5 ? 1 : op == 0xC4 ? 2 : 3;
    if (at + payload >= size) return false;
    out->vex = true;
    out->map = op == 0xC5 ? 1 : p[at] & (op == 0xC4 ? 0x1F : 7);
    at += payload;
    op = p[at++];
    if (out->map == 0) return false;
    modrm = !(out->map == 1 && op == 0x77);
    imm = out->map == 3 || (out->map == 1 && op != 0x0F && op != 0xA4 && op != 0xAC &&
                            op != 0xBA && TwoByteHasImm8(op));
  } else if (op == 0x0F) {
    if (at >= size) return false;
    op = p[at++];
    if (op == 0x38 || op == 0x3A) {
      out->map = op == 0x38 ? 2 : 3;
      imm = op == 0x3A;
      if (at >= size) return false;
      op = p[at++];
      modrm = true;
    } else {
      out->map = 1;
      modrm = TwoByteHasModrm(op);
      imm = op >= 0x80 && op <= 0x8F ? 4 : TwoByteHasImm8(op);
    }
  } else {
    const size_t z = operand16 && !wide ? 2 : 4;
    switch (OneByte(op)) {
      case kNone: break;
      case kModrm: modrm = true; break;
      case kImm8: imm = 1; break;
      case kImm32: imm = z; break;
      case kModrmImm8: modrm = true; imm = 1; break;
      case kModrmImm32: modrm = true; imm = z; break;
      case kBad: return false;
      case kSpecial:
        if (op >= 0xA0 && op <= 0xA3) {
          imm = address32 ? 4 : 8;
        } else if (op >= 0xB8 && op <= 0xBF) {
          imm = wide ? 8 : z;
        } else if (op == 0xC2 || op == 0xCA) {
          imm = 2;
        } else if (op == 0xC8) {
          imm = 3;
        } else if (op == 0xE8 || op == 0xE9) {
          imm = 4;
        } else {  // F6, F7: only "test" has an immediate.
          modrm = true;
          if (at >= size) return false;
          if ((p[at] & 0x38) < 0x10) imm = op == 0xF6 ? 1 : z;
        }
    }
  }
  out->opcode = op;
  if (modrm) {
    if (at >= size) return false;
    out->modrm_at = at;
    const uint8_t m = p[at++], mod = m >> 6, rm = m & 7;
    if (mod != 3) {
      size_t disp = mod == 1 ? 1 : mod == 2 ? 4 : 0;
      if (rm == 4) {
        if (at >= size) return false;
        if (mod == 0 && (p[at] & 7) == 5) disp = 4;
        at++;
      } else if (mod == 0 && rm == 5) {
        disp = 4;
      }
      out->disp_at = at;
      out->disp_size = disp;
      at += disp;
    }
  }
  out->imm_size = imm;
  at += imm;
  if (at > size) return false;
  out->length = at;
  return true;
}

bool CodeReader::Next() {
  if (started_) at += ok ? insn.length : 1;
  started_ = true;
  while (at < size_ && code_[at] == 0) {
    uint64_t end = at + 16 - ((address_ + at) & 15);
    if (end > size_) end = size_;
    uint64_t zeros = 0;
    while (at + zeros < end && code_[at + zeros] == 0) zeros++;
    if (at + zeros != end || (!ended_ && zeros < 3)) break;
    at = end;
  }
  if (at >= size_) return false;
  insn = Insn();
  ok = Decode(code_ + at, size_ - at, &insn);
  // Whether the next instruction can only be reached by a jump.
  ended_ = false;
  if (ok && !insn.vex) {
    const uint8_t op = insn.opcode;
    if (insn.map == 0) {
      ended_ = op == 0xC3 || op == 0xC2 || op == 0xE9 || op == 0xEB || op == 0xCC || op == 0xF4 ||
               (op == 0xFF && (code_[at + insn.modrm_at] >> 3 & 7) == 4);
    } else if (insn.map == 1) {
      ended_ = op == 0x0B;
    }
  }
  return true;
}
