// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

#include <string.h>

#include <algorithm>
#include <atomic>
#include <map>

#include "engine.h"
#include "made.h"
#include "x86.h"

namespace {

// Who changes code asks for memory meanwhile, so g_lock is held when memory.cc takes its own lock.  What memory.cc
// asks for while it holds that one has locks of its own, under which nothing else is asked for.
SRWLOCK g_lock = SRWLOCK_INIT, g_sites_lock = SRWLOCK_INIT, g_elfs_lock = SRWLOCK_INIT;
std::map<uint64_t, uint64_t> g_sites;  // instruction -> its replacement
Patches g_kept;                         // the same, if it was asked for and nothing changed since
void NoteSite(uint64_t instruction, uint64_t stub) {
  Lock lock(&g_sites_lock);
  g_sites[instruction] = stub;
  g_kept = nullptr;
}

struct Chunk {
  uint8_t* data;
  uint64_t size, used;
};
std::vector<Chunk> g_chunks;

std::atomic<bool> g_art{false};

bool InReach(uint64_t a, uint64_t b) { return (a > b ? a - b : b - a) < 0x7F000000; }

// Within reach of a jump if there is room; a program such as a browser may have
// reserved everything around it.
uint8_t* AllocateStub(uint64_t place, size_t size) {
  static uint64_t full = 0;  // no room around it
  for (const bool nearby : {true, false}) {
    for (Chunk& c : g_chunks) {
      if (c.size - c.used >= size && (!nearby || InReach(reinterpret_cast<uint64_t>(c.data), place))) {
        uint8_t* out = c.data + c.used;
        c.used = std::min(c.size, c.used + ((size + 15) & ~size_t{15}));
        return out;
      }
    }
    if (nearby && full != 0 && (full > place ? full - place : place - full) < 64 << 20) continue;
    constexpr uint64_t kChunk = 256 << 10;
    uint8_t* data = AllocateNear(place, kChunk);
    if (data == nullptr) Die("no memory for generated code near %llx", place);
    if (!InReach(reinterpret_cast<uint64_t>(data), place)) {
      full = place;
      if (g_verbose) Log("code for %llx is far away, at %p", place, data);
    }
    g_chunks.push_back({data, kChunk, (size + 15) & ~size_t{15}});
    return data;
  }
  return nullptr;
}

class Emitter {
 public:
  void Byte(uint8_t b) { code_[size_++] = b; }
  void Bytes(const void* p, size_t n) {
    memcpy(code_ + size_, p, n);
    size_ += n;
  }
  void Word(uint32_t v) { Bytes(&v, 4); }
  // mov between a register and gs:[slot]
  void Slot(bool store, int reg, int slot) {
    Byte(0x65);
    Byte(0x48 | (reg >= 8 ? 4 : 0));
    Byte(store ? 0x89 : 0x8B);
    Byte(0x04 | (reg & 7) << 3);
    Byte(0x25);
    Word(SlotOffset(slot));
  }
  void JumpTo(uint64_t target) {  // at the end; the stub is within reach of it
    Byte(0xE9);
    Word(0);
    target_ = target;
  }
  uint8_t* Place(uint64_t place) {
    uint8_t* out = AllocateStub(place, size_ + 9);
    if (target_ != 0) {
      if (InReach(target_, reinterpret_cast<uint64_t>(out))) {
        const int32_t relative = static_cast<int32_t>(target_ - reinterpret_cast<uint64_t>(out + size_));
        memcpy(code_ + size_ - 4, &relative, 4);
      } else {
        size_ -= 5;
        Byte(0xFF);  // jmp [rip]
        Byte(0x25);
        Word(0);
        Bytes(&target_, 8);
      }
    }
    memcpy(out, code_, size_);
    return out;
  }

 private:
  uint8_t code_[128];
  size_t size_ = 0;
  uint64_t target_ = 0;
};

// An instruction that has to be replaced and is too short for a jump: the jump then also covers
// those after it, which run elsewhere.  A trap would do too, but Windows reports it on the stack
// of the program, which takes more than a kilobyte below the stack pointer.  Go gives many of its
// threads stacks of two kilobytes, next to each other.
struct Site {
  uint64_t start, end;  // where the instruction is
  bool syscall;
  uint64_t covered = 0;  // the end of the last one that the jump covers; 0: it cannot be done
  bool ended = false;    // the last of them does not go on there
  bool calls = false;    // there is only one, a call: so the jump is a call too, and ends where that one did
  std::vector<Insn> moved;
  // If something jumps to the instruction after it, the one before can be covered instead.
  uint64_t before = 0;  // where that one is; 0: it cannot be
  Insn first;
};

// Where a jump or call with a relative distance goes, or 0.
uint64_t Target(const Insn& in, const uint8_t* p) {
  if (in.vex || in.imm_size == 0) return 0;
  const uint8_t op = in.opcode;
  const bool near4 = (in.map == 0 && (op == 0xE8 || op == 0xE9)) || (in.map == 1 && (op & 0xF0) == 0x80);
  const bool near1 = in.map == 0 && ((op & 0xF0) == 0x70 || op == 0xEB || (op >= 0xE0 && op <= 0xE3));
  if (!near4 && !near1) return 0;
  const uint8_t* at = p + in.length - in.imm_size;
  int64_t distance = static_cast<int8_t>(*at);
  if (near4) {
    if (in.imm_size != 4) return 0;
    int32_t far4;
    memcpy(&far4, at, 4);
    distance = far4;
  }
  return reinterpret_cast<uint64_t>(p) + in.length + distance;
}

// Whether the instruction can run at another place, perhaps with another distance in it.
bool CanMove(const Insn& in, const uint8_t* p) {
  if (in.vex) return true;
  if (in.segment != 0 || in.length == 0) return false;
  if (in.map == 1) return in.opcode != 0x05 && in.opcode != 0x0B;
  if (in.map != 0) return true;
  if (in.opcode == kShortTrap) return false;
  if (in.opcode == 0xE8 || (in.opcode >= 0xE0 && in.opcode <= 0xE3)) return false;  // (calls push where they are)
  if (in.opcode == 0xC7 && in.modrm_at != 0 && p[in.modrm_at] == 0xF8) return false;  // xbegin
  return !(in.opcode == 0xFF && (p[in.modrm_at] >> 3 & 7) >= 2 && (p[in.modrm_at] >> 3 & 7) <= 3);
}

// Whether it is a call that can go on as a jump, once its return address is on the stack.  Go's compiler puts one
// right after `mov r14, fs:[r14]`, at the start of all that its assembly calls.
bool IsPlainCall(const Insn& in, const uint8_t* p) {
  if (in.vex || in.map != 0 || in.segment != 0) return false;
  if (in.opcode == 0xE8) return in.imm_size == 4;
  if (in.opcode != 0xFF || (p[in.modrm_at] >> 3 & 7) != 2) return false;
  const uint8_t mod = p[in.modrm_at] >> 6, rm = p[in.modrm_at] & 7;
  const bool stack = (in.rex & 1) == 0 && rm == 4 && (mod == 3 || (p[in.modrm_at + 1] & 7) == 4);  // (which has moved)
  return !stack;
}

// Whether it uses the stack, though none of its operands says so (push and pop with an operand in memory).
bool Pushes(const uint8_t* p, uint64_t size) {
  Insn in;
  return !Decode(p, size, &in) || (in.map == 0 && !in.vex && (in.opcode == 0xFF || in.opcode == 0x8F));
}

// Finds what a jump at the site has to cover.  `end` is the end of the code.
void Cover(Site* site, uint64_t end) {
  uint64_t at = site->end;
  bool ended = false;
  while (at < site->start + 5) {
    const uint8_t* p = reinterpret_cast<const uint8_t*>(at);
    Insn in;
    if (at >= end || !Decode(p, end - at, &in)) return;
    if (ended) {
      if (!IsFiller(in)) return;
    } else {
      if (site->moved.empty() && !site->syscall && at + in.length >= site->start + 5 && IsPlainCall(in, p) &&
          !Pushes(reinterpret_cast<const uint8_t*>(site->start), end - site->start)) {
        site->moved.push_back(in);
        site->covered = at + in.length;
        site->calls = true;
        return;
      }
      if (!CanMove(in, p)) return;
      site->moved.push_back(in);
      ended = EndsFlow(in, p);
    }
    at += in.length;
  }
  site->covered = at;
  site->ended = ended;
}

// These instructions, which are at `from`, and a jump to `next` (0: to what follows them).  Or null.
// calls: there is only one, a call whose return address is on the stack already.
uint8_t* MovedStub(uint64_t from, const std::vector<Insn>& all, uint64_t next, bool calls) {
  size_t size = 14;
  for (const Insn& in : all) size += in.length + 5;
  uint8_t* out = AllocateStub(from, size);
  if (!InReach(reinterpret_cast<uint64_t>(out), from)) return nullptr;
  uint8_t* to = out;
  bool ended = false;
  const auto distance = [&](uint64_t target, uint8_t* place) {  // (the instruction ends with it)
    const int64_t d = static_cast<int64_t>(target - (reinterpret_cast<uint64_t>(place) + 4));
    const int32_t d4 = static_cast<int32_t>(d);
    memcpy(place, &d4, 4);
    return d == d4;
  };
  for (const Insn& in : all) {
    const uint8_t* p = reinterpret_cast<const uint8_t*>(from);
    if (const uint64_t target = Target(in, p)) {
      // A short distance becomes a long one.
      if (in.map == 1 || (in.opcode & 0xF0) == 0x70) {
        *to++ = 0x0F;
        *to++ = 0x80 | (in.opcode & 15);
      } else {
        *to++ = 0xE9;
      }
      if (!distance(target, to)) return nullptr;
      to += 4;
    } else {
      memcpy(to, p, in.length);
      if (in.modrm_at != 0 && (p[in.modrm_at] & 0xC7) == 0x05) {  // relative to where it is
        int32_t d;
        memcpy(&d, p + in.disp_at, 4);
        const int64_t moved = d + static_cast<int64_t>(from - reinterpret_cast<uint64_t>(to));
        d = static_cast<int32_t>(moved);
        if (d != moved) return nullptr;
        memcpy(to + in.disp_at, &d, 4);
      }
      if (calls) to[in.modrm_at] = (p[in.modrm_at] & 0xC7) | 4 << 3;  // jmp, with the same operand
      to += in.length;
    }
    ended = calls || EndsFlow(in, p);
    from += in.length;
  }
  if (!ended) {
    *to++ = 0xE9;
    if (!distance(next ? next : from, to)) return nullptr;
  }
  return out;
}

uint8_t* SyscallStub(uint64_t after, bool has_number, uint32_t number) {
  Emitter e;
  if (has_number) {
    e.Byte(0xB8);
    e.Word(number);
  }
  e.Slot(false, 1, kSlotThread);  // rcx
  e.Byte(0x49);                   // movabs r11
  e.Byte(0xBB);
  e.Bytes(&after, 8);
  e.Byte(0xFF);  // jmp [rcx]: Thread::entry
  e.Byte(0x21);
  return e.Place(after);
}

// The same instruction with its gs: or fs: operand at [register + displacement].
uint8_t* SegmentStub(const uint8_t* p, const Insn& in, uint64_t after, int slot) {
  const uint8_t modrm = p[in.modrm_at], mod = modrm >> 6, rm = modrm & 7;
  const int reg = (modrm >> 3 & 7) | (in.rex & 4) << 1;
  int base = -1, index = -1;
  bool absolute = false;
  if (rm == 4) {
    const uint8_t sib = p[in.modrm_at + 1];
    index = (sib >> 3 & 7) | (in.rex & 2) << 2;
    if (index == 4) index = -1;
    base = (sib & 7) | (in.rex & 1) << 3;
    if ((sib & 7) == 5 && mod == 0) base = -1;
    absolute = base == -1 && index == -1;
  } else if (rm == 5 && mod == 0) {
    return nullptr;  // relative to rip: nobody does that with gs
  } else {
    base = rm | (in.rex & 1) << 3;
  }
  if (in.vex || in.modrm_at == 0 || mod == 3 || base == 4) return nullptr;
  if (absolute && in.map == 0 && in.opcode == 0x8B && (reg & 7) != 4) {
    // By far the most common: mov reg, fs:[number].  It needs no other register.
    Emitter e;
    e.Slot(false, reg, slot);
    for (int i = 0; i < in.opcode_at - (in.rex != 0); i++) {
      if (p[i] != in.segment && p[i] != 0x67) e.Byte(p[i]);
    }
    e.Byte(0x40 | (in.rex & 0x0C) | (reg >= 8 ? 1 : 0));
    e.Byte(0x8B);
    e.Byte(0x80 | (reg & 7) << 3 | (reg & 7));
    e.Bytes(p + in.disp_at, 4);
    e.JumpTo(after);
    return e.Place(after);
  }
  int temp[2], n = 0;
  for (int r = 11; n < 2; r--) {
    if (r != reg && r != base && r != index) temp[n++] = r;
  }
  if (temp[1] < 8) return nullptr;
  bool short_address = false;
  for (int i = 0; i < in.opcode_at - (in.rex != 0); i++) short_address |= p[i] == 0x67;
  Emitter e;
  e.Slot(true, temp[0], kSlotTemp1);
  if (absolute) {
    e.Slot(false, temp[0], slot);
  } else {
    // temp0 = the operand's address without gs, then plus the gs base.
    e.Slot(true, temp[1], kSlotTemp2);
    // A 32-bit address (prefix 67) is cut before the base is added, not after.
    if (short_address) e.Byte(0x67);
    e.Byte(0x48 | (temp[0] >= 8 ? 4 : 0) | (in.rex & 3));
    e.Byte(0x8D);
    e.Byte((modrm & 0xC7) | (temp[0] & 7) << 3);
    e.Bytes(p + in.modrm_at + 1, in.disp_at + in.disp_size - in.modrm_at - 1);
    e.Slot(false, temp[1], slot);
    e.Byte(0x4F);  // lea temp0, [temp0 + temp1]
    e.Byte(0x8D);
    e.Byte(0x04 | (temp[0] & 7) << 3);
    e.Byte((temp[1] & 7) << 3 | (temp[0] & 7));
    e.Slot(false, temp[1], kSlotTemp2);
  }
  uint32_t disp = 0;
  if (absolute) memcpy(&disp, p + in.disp_at, 4);
  const bool is_call = in.map == 0 && in.opcode == 0xFF && (reg & 7) >= 2 && (reg & 7) <= 5;
  if (is_call) {  // or jmp: fetch the target, put everything back, and go
    if ((reg & 7) != 2 && (reg & 7) != 4) return nullptr;
    e.Byte(0x4D);  // mov temp0, [temp0 + disp]
    e.Byte(0x8B);
    e.Byte(0x80 | (temp[0] & 7) << 3 | (temp[0] & 7));
    e.Word(disp);
    e.Slot(true, temp[0], kSlotTemp2);
    e.Slot(false, temp[0], kSlotTemp1);
    e.Byte(0x65);  // jmp gs:[slot]
    e.Byte(0xFF);
    e.Byte(0x24);
    e.Byte(0x25);
    e.Word(SlotOffset(kSlotTemp2));
    return e.Place(after);
  }
  // Without REX, byte registers 4 to 7 mean ah to bh, which REX would change.
  if (in.rex == 0 && (reg & 7) >= 4 &&
      ((in.map == 0 && !(in.opcode & 1) && in.opcode < 0x8C && in.opcode != 0x80) ||
       (in.map == 1 && (in.opcode == 0xB6 || in.opcode == 0xBE || in.opcode == 0xB0)))) {
    const bool extend = in.map == 1 && in.opcode != 0xB0;
    if (!extend) return nullptr;  // (for movzx and movsx, reg is wide)
  }
  for (int i = 0; i < in.opcode_at - (in.rex != 0); i++) {
    if (p[i] != in.segment && p[i] != 0x67) e.Byte(p[i]);
  }
  e.Byte(0x41 | (in.rex & 0x0C));
  e.Bytes(p + in.opcode_at, in.modrm_at - in.opcode_at);
  e.Byte(0x80 | (modrm & 0x38) | (temp[0] & 7));
  e.Word(disp);
  e.Bytes(p + in.disp_at + in.disp_size, in.imm_size);
  e.Slot(false, temp[0], kSlotTemp1);
  e.JumpTo(after);
  return e.Place(after);
}

constexpr uint8_t kTrap[] = {0x0F, 0x0B};  // ud2

// Android's code looks for the end of the stack 8 KiB ahead, by reading there:
// test [rsp - 8192], rax.  That leaves too little for Windows, which reports
// the fault on the same stack and ends the process at once if it cannot.  So
// it looks 32 KiB ahead, and is told about 8.
constexpr int32_t kProbe = -0x2000, kLongProbe = -0x8000;

bool IsProbe(const uint8_t* opcode, int32_t distance) {
  return opcode[0] == 0x85 && opcode[1] == 0x84 && opcode[2] == 0x24 &&
         memcmp(opcode + 3, &distance, 4) == 0;
}

void Jump(uint8_t* at, uint8_t opcode, const uint8_t* target) {
  at[0] = opcode;
  const int32_t relative = static_cast<int32_t>(target - (at + 5));
  memcpy(at + 1, &relative, 4);
}

}  // namespace

void PatchCode(uint8_t* code, uint64_t size, CodeOf of, const uint8_t* readable, const uint8_t* end) {
  uint8_t* last = code + size;
  const bool fs = of.fs;
  Lock lock(&g_lock);
  unsigned syscalls = 0, segments = 0, probes = 0, failed = 0;
  uint64_t previous_mov = 0, before_mov = 0;
  uint64_t last_at = 0;  // the instruction before this one
  Insn last_in;
  std::vector<Site> sites;
  std::vector<std::pair<uint64_t, uint8_t>> traps;  // and how long the instruction was
  const auto syscall = [&](uint8_t* p, uint8_t* mov) {  // mov: that of the number, just before it, or null
    const uint64_t address = reinterpret_cast<uint64_t>(p), after = address + 2;
    // Reached by a jump, or without a number before it: through a trap.
    NoteSite(address, reinterpret_cast<uint64_t>(SyscallStub(after, false, 0)));
    const bool whole = last - p >= 2;  // or the rest of it is in the next page, which may not be written
    if (whole && !readable) memcpy(p, kTrap, 2);
    else *p = kShortTrap;
    traps.push_back({address, 2});
    syscalls++;
    if (mov != nullptr) {
      uint32_t number;
      memcpy(&number, p - 4, 4);
      const uint8_t* stub = SyscallStub(after, true, number);
      if (InReach(reinterpret_cast<uint64_t>(stub), address)) {
        Jump(mov, 0xE9, stub);
        for (uint8_t* rest = mov + 5; rest < p; rest++) *rest = 0x90;
        return;
      }
    }
    if (whole) sites.push_back({address, after, true});
  };
  const auto segment = [&](uint8_t* p, const Insn& in) {
    const uint64_t address = reinterpret_cast<uint64_t>(p), after = address + in.length;
    const bool whole = last - p >= in.length;  // or the rest of it is in the next page, which may not be written
    if (whole && in.segment == 0x64 && in.length < 5) {
      sites.push_back({address, after, false});
      const uint8_t* before = reinterpret_cast<const uint8_t*>(last_at);
      if (last_at != 0 && last_at + last_in.length == address && last_in.length + in.length >= 5 && CanMove(last_in, before) &&
          !EndsFlow(last_in, before)) {
        sites.back().before = last_at;
        sites.back().first = last_in;
      }
      return;
    }
    uint8_t* stub = SegmentStub(p, in, after, in.segment == 0x65 ? kSlotGsBase : kSlotFsBase);
    if (stub == nullptr) {
      if (in.segment == 0x65) failed++;
    } else if (whole && in.length >= (readable ? 6 : 5) && InReach(  // (6: see kLongJump)
                                        reinterpret_cast<uint64_t>(stub), address)) {
      // At the end of the instruction, so that a call returns to the place
      // that the program expects.
      const uint8_t reg = p[in.modrm_at] >> 3 & 7;
      const bool call = in.map == 0 && in.opcode == 0xFF && reg == 2;
      const int pad = in.length - 5;
      Jump(p + pad, call ? 0xE8 : 0xE9, stub);
      memset(p, kLongJump, pad);
      if (readable) NoteSite(address, reinterpret_cast<uint64_t>(stub));  // (for WasChanged)
      segments++;
    } else if (const uint8_t* op = p + in.modrm_at; in.map == 0 && in.opcode == 0xFF && (*op >> 3 & 7) == 2) {
      failed++;  // (a call would need its return address)
    } else {
      NoteSite(address, reinterpret_cast<uint64_t>(stub));
      if (last - p >= 2 && !readable) memcpy(p, kTrap, 2);
      else *p = kShortTrap;
      traps.push_back({address, in.length});
      segments++;
    }
  };
  if (readable) ForEachSyscall(readable, code, last, end, of.gs, syscall);
  if (readable && g_uses_gs && of.gs) ForEachSegment(readable, code, last, end, segment);
  // (The reader is past an instruction before that is changed.)
  CodeReader reader(code, size, reinterpret_cast<uint64_t>(code));
  while (reader.at < size && reader.Next()) {
    if (reader.at >= size) break;
    if (!reader.ok) continue;
    const Insn& in = reader.insn;
    uint8_t* p = code + reader.at;
    const uint64_t address = reinterpret_cast<uint64_t>(p), after = address + in.length;
    if (of.method && in.modrm_at != 0 && (p[in.modrm_at] & 0xC7) == 0x05) {
      // Its numbers and the tables of its switches come after its code, which finds them by their distance.
      int32_t distance;
      memcpy(&distance, p + in.disp_at, 4);
      const uint64_t to = reader.at + in.length + static_cast<int64_t>(distance);
      if (distance >= 0 && to < size) size = to;
    }
    if (in.segment == 0x65 && (readable || !of.gs)) continue;
    if (in.map == 1 && !in.vex && in.opcode == 0x05 && in.length == 2) {
      if (!readable) syscall(p, previous_mov == address ? code + before_mov : nullptr);
    } else if (in.map == 0 && in.opcode == 0x85 && in.disp_size == 4 && in.segment == 0 &&
               IsProbe(p + in.opcode_at, kProbe)) {
      memcpy(p + in.disp_at, &kLongProbe, 4);
      probes++;
    } else if (((in.segment == 0x65) || (fs && in.segment == 0x64)) &&
               in.modrm_at != 0 && (in.map != 0 || in.opcode != 0x8D)) {
      segment(p, in);
    }
    last_at = address;
    last_in = in;
    // mov eax, number; or mov rax, number
    if (in.map == 0 && !in.vex && ((in.length == 5 && in.opcode == 0xB8) ||
                                   (in.length == 7 && in.rex == 0x48 && in.opcode == 0xC7 && p[in.modrm_at] == 0xC0))) {
      previous_mov = after;
      before_mov = reader.at;
    }
  }
  unsigned left = 0;
  std::sort(traps.begin(), traps.end());
  if (!sites.empty()) {
    const uint64_t begin = reinterpret_cast<uint64_t>(code), end = begin + size;
    for (Site& site : sites) Cover(&site, end);
    // Nothing may jump to an instruction that is covered: then the site stays as it is.
    CodeReader again(code, size, begin);
    size_t trap = 0;
    while (again.Next()) {
      const uint64_t at = begin + again.at;
      while (trap < traps.size() && traps[trap].first < at) trap++;
      if (trap < traps.size() && traps[trap].first == at) {
        again.insn.length = traps[trap].second;
        continue;
      }
      const uint64_t target = again.ok ? Target(again.insn, code + again.at) : 0;
      if (target < begin || target >= end) continue;
      const auto exact = std::lower_bound(sites.begin(), sites.end(), target, [](const Site& s, uint64_t t) { return s.start < t; });
      if (exact != sites.end() && exact->start == target) exact->before = 0;
      auto site = std::upper_bound(sites.begin(), sites.end(), target, [](uint64_t t, const Site& s) { return t <= s.start; });
      if (site != sites.begin() && target < std::prev(site)->covered) std::prev(site)->covered = 0;
    }
    uint64_t done = 0;  // the end of what was changed last
    for (size_t i = 0; i < sites.size(); i++) {
      Site& site = sites[i];
      uint8_t* p = reinterpret_cast<uint8_t*>(site.start);
      if (site.covered == 0 && site.before >= done && site.before != 0 && !readable) {
        Insn in;
        Decode(p, site.end - site.start, &in);
        const uint8_t* stub = SegmentStub(p, in, site.end, kSlotFsBase);
        const bool call = in.map == 0 && in.opcode == 0xFF;
        if (stub != nullptr && !call) stub = MovedStub(site.before, {site.first}, reinterpret_cast<uint64_t>(stub), false);
        if (stub != nullptr && !call && InReach(reinterpret_cast<uint64_t>(stub), site.before)) {
          uint8_t* from = reinterpret_cast<uint8_t*>(site.before);
          const size_t rest = site.end - site.before - 5;
          Jump(rest > 10 ? from : from + rest, 0xE9, stub);
          memset(rest > 10 ? from + 5 : from, rest > 10 ? 0xCC : kLongJump, rest);
          done = site.end;
          segments++;
          continue;
        }
      }
      const uint8_t* moved = site.covered != 0 ? MovedStub(site.end, site.moved, 0, site.calls) : nullptr;
      const uint8_t* stub = nullptr;
      if (moved != nullptr) {
        const uint64_t next = reinterpret_cast<uint64_t>(moved);
        if (site.syscall) {
          stub = SyscallStub(next, false, 0);
        } else {
          Insn in;
          Decode(p, site.end - site.start, &in);
          const bool call = in.map == 0 && in.opcode == 0xFF;
          if (!call) stub = SegmentStub(p, in, next, kSlotFsBase);
        }
      }
      if (stub == nullptr || !InReach(reinterpret_cast<uint64_t>(stub), site.start)) {
        left++;
        continue;
      }
      const size_t rest = site.covered - site.start - 5;
      if (readable && !site.ended && (rest == 0 || rest > 10)) {  // nothing would say that the code goes on there
        left++;
        continue;
      }
      if (site.calls) {
        memset(p, kLongJump, rest);
        Jump(p + rest, 0xE8, stub);
      } else if (site.ended || rest > 10) {  // (an instruction has 15 bytes at most)
        Jump(p, 0xE9, stub);
        memset(p + 5, 0xCC, rest);
      } else {
        memset(p, kLongJump, rest);
        Jump(p + rest, 0xE9, stub);
      }
      segments += !site.syscall;
      done = site.covered;
    }
  }
  if (of.go && left != 0 && g_verbose) {
    // Each of them can break a neighbour's stack.  (tests/run_android.ps1 wants none.)
    Log("code of Go at %p: %u accesses can still fault", code, left);
    for (const Site& site : sites) {
      const uint8_t* p = reinterpret_cast<const uint8_t*>(site.start);
      if (site.covered == 0 && memcmp(p, "\x64", 1) == 0) Log("  %02x %02x %02x %02x %02x %02x %02x %02x %02x %02x", p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9]);
    }
  }
  if (g_verbose > 1 || failed) {
    Log("code at %p, %llu bytes: %u system calls, %u fs and gs operands, %u probes, %u not handled, %u through a fault",
        code, size, syscalls, segments, probes, failed, left);
  }
}

// Where the code is in each ELF file that was mapped, by its path and its start
// (an APK can have several).  Places are counted from the start of the file.
struct Elf {
  std::vector<std::pair<uint64_t, uint64_t>> code;
  bool go = false, methods = false;  // methods: each of them is one method of Android's compiler
};
static std::map<std::string, std::map<uint64_t, Elf>> g_elfs;

static bool Compiled(const std::string& path) {
  const size_t dot = path.rfind('.');
  return dot != std::string::npos && (path.compare(dot, 5, ".oat") == 0 || path.compare(dot, 6, ".odex") == 0);
}

// Code that Android's compiler made has other things between the methods, but its
// list of names says where each one is.
static void Methods(File* file, uint64_t offset, const std::vector<uint64_t>& sections, Elf* elf) {
  std::vector<std::pair<uint64_t, uint64_t>> all;
  for (size_t i = 0; i + 8 <= sections.size(); i += 8) {
    const uint64_t* s = &sections[i];
    if (s[0] >> 32 != 2 /* SHT_SYMTAB */ || s[4] % 24 != 0) continue;
    std::vector<uint64_t> names(s[4] / 8);
    if (file->Read(names.data(), s[4], offset + s[3]) != static_cast<int64_t>(s[4])) continue;
    for (size_t n = 0; n + 3 <= names.size(); n += 3) {
      const uint64_t kind = names[n] >> 32 & 15, section = names[n] >> 48, size = names[n + 2];
      if (kind != 2 /* STT_FUNC */ || size == 0 || section * 8 >= sections.size()) continue;
      const uint64_t* in = &sections[section * 8];
      const uint64_t at = names[n + 1] - in[2] + in[3];  // from its address to its place in the file
      if (at < in[3] || at + size > in[3] + in[4]) continue;
      all.push_back({offset + at, offset + at + size});
    }
  }
  if (all.empty()) return;
  std::sort(all.begin(), all.end());
  all.erase(std::unique(all.begin(), all.end()), all.end());
  if (g_verbose) Log("%s: %zu methods", file->path.c_str(), all.size());
  elf->code = std::move(all);
  elf->methods = true;
}

// Whether there is code of Go in it: its linker names the table of all functions so.
static bool IsGo(File* file, uint64_t offset, const std::vector<uint64_t>& sections, const uint8_t* header) {
  uint16_t names;
  memcpy(&names, header + 0x3E, 2);
  if ((names + 1u) * 8 > sections.size()) return false;
  const uint64_t *s = &sections[names * 8], size = std::min<uint64_t>(s[4], 1 << 20);
  std::string all(size, 0);
  return file->Read(all.data(), size, offset + s[3]) == static_cast<int64_t>(size) &&
         all.find(".gopclntab") != std::string::npos;
}

bool ArtHasGs() { return g_art; }

void NoteElf(File* file, uint64_t offset) {
  if (file->path == "/apex/com.android.art/lib64/libart.so") g_art = true;
  uint8_t header[64];
  if (file->Read(header, sizeof header, offset) != sizeof header || header[4] != 2) return;
  uint64_t sections;
  uint16_t entry, count;
  memcpy(&sections, header + 0x28, 8);
  memcpy(&entry, header + 0x3A, 2);
  memcpy(&count, header + 0x3C, 2);
  Elf elf;
  if (sections != 0 && entry == 64) {
    std::vector<uint64_t> table(count * 8);
    const int64_t bytes = count * 64;
    if (file->Read(table.data(), bytes, offset + sections) == bytes) {
      for (uint32_t i = 0; i < count; i++) {
        const uint64_t* s = &table[i * 8];
        const uint32_t type = static_cast<uint32_t>(s[0] >> 32);
        if ((s[1] & 4) && type != 8) elf.code.push_back({offset + s[3], offset + s[3] + s[4]});
      }
      elf.go = IsGo(file, offset, table, header);
      if (Compiled(file->path)) Methods(file, offset, table, &elf);
    }
  }
  Lock lock(&g_elfs_lock);
  g_elfs[file->path][offset] = std::move(elf);
}

void PatchFile(uint8_t* data, uint64_t size, const std::string& name, uint64_t offset) {
  std::vector<std::pair<uint64_t, uint64_t>> code;
  bool go = false, methods = false;
  {
    Lock lock(&g_elfs_lock);
    auto it = g_elfs.find(name);
    if (it != g_elfs.end()) {
      auto elf = it->second.upper_bound(offset);
      if (elf != it->second.begin()) {
        code = std::prev(elf)->second.code;
        go = std::prev(elf)->second.go;
        methods = std::prev(elf)->second.methods;
      }
    }
  }
  // The crypto library checks at the start that its own code is as it was made.
  // Code of Go must not fault at all: see Site.
  const bool fs = go || ((name.rfind("/system/", 0) == 0 || name.rfind("/apex/", 0) == 0) &&
                         name.find("/libcrypto.so") == std::string::npos);
  // Only ART and the code of its compiler use gs, where each thread has its own data.  In other files
  // such an instruction is a table of numbers between the code, as old libraries for encryption have.
  const bool gs = Compiled(name) || name.rfind("/apex/com.android.art/", 0) == 0;
  const CodeOf of{fs, gs, methods, go};
  if (code.empty()) return PatchCode(data, size, of);  // no list
  for (const auto& [start, end] : code) {
    const uint64_t from = std::max(start, offset), to = std::min(end, offset + size);
    if (from < to) PatchCode(data + (from - offset), to - from, of);
  }
}

// Traps that are not there any more: the program wrote something else.
void ForgetPatches(uint64_t start, uint64_t end, bool gone) {
  Lock lock(&g_sites_lock);
  for (auto it = g_sites.lower_bound(start); it != g_sites.end() && it->first < end;) {
    const uint8_t* p = reinterpret_cast<const uint8_t*>(it->first);
    const bool there = !gone && (p[0] == kShortTrap || p[0] == kLongJump || (p[0] == kTrap[0] && (it->first + 1 == end || p[1] == kTrap[1])));
    if (!there) g_kept = nullptr;
    it = there ? std::next(it) : g_sites.erase(it);
  }
}

Patches KeepPatches() {
  Lock lock(&g_sites_lock);
  if (g_kept == nullptr) g_kept = std::make_shared<const std::map<uint64_t, uint64_t>>(g_sites);
  return g_kept;
}

void BringPatches(const Patches& before, const std::vector<std::pair<uint64_t, uint64_t>>& places) {
  Lock lock(&g_sites_lock);
  if (g_kept == before) return;
  for (const auto& [start, end] : places) {
    g_sites.erase(g_sites.lower_bound(start), g_sites.lower_bound(end));
    g_sites.insert(before->lower_bound(start), before->lower_bound(end));
  }
  g_kept = g_sites == *before ? before : nullptr;
}

bool WasChanged(const uint8_t* p) { return FindStub(reinterpret_cast<uint64_t>(p)) != 0; }

uint64_t FindStub(uint64_t address) {
  Lock lock(&g_sites_lock);
  auto it = g_sites.find(address);
  return it == g_sites.end() ? 0 : it->second;
}

uint64_t ProbeAddress(uint64_t rip, uint64_t address) {
  if (!Usable(rip, 8, kProtRead)) return address;
  const uint8_t* p = reinterpret_cast<const uint8_t*>(rip);
  if ((p[0] & 0xF0) == 0x40) p++;
  return IsProbe(p, kLongProbe) ? address - kLongProbe + kProbe : address;
}
