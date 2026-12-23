// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

#include <string.h>

#include <algorithm>
#include <map>

#include "engine.h"
#include "x86.h"

namespace {

SRWLOCK g_lock = SRWLOCK_INIT;
std::map<uint64_t, uint64_t> g_sites;  // instruction -> its replacement

struct Chunk {
  uint8_t* data;
  uint64_t size, used;
};
std::vector<Chunk> g_chunks;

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

void PatchCode(uint8_t* code, uint64_t size, bool fs) {
  static const uint8_t kTrap[] = {0x0F, 0x0B};  // ud2
  Lock lock(&g_lock);
  unsigned syscalls = 0, segments = 0, probes = 0, failed = 0;
  uint64_t previous_mov = 0;
  // (The reader is past an instruction before that is changed.)
  CodeReader reader(code, size, reinterpret_cast<uint64_t>(code));
  while (reader.Next()) {
    if (!reader.ok) continue;
    const Insn& in = reader.insn;
    uint8_t* p = code + reader.at;
    const uint64_t address = reinterpret_cast<uint64_t>(p), after = address + in.length;
    if (in.map == 1 && !in.vex && in.opcode == 0x05 && in.length == 2) {
      // Reached by a jump, or without a number before it: through a trap.
      g_sites[address] = reinterpret_cast<uint64_t>(SyscallStub(after, false, 0));
      memcpy(p, kTrap, 2);
      if (previous_mov == address - 5) {
        uint32_t number;
        memcpy(&number, p - 4, 4);
        const uint8_t* stub = SyscallStub(after, true, number);
        if (InReach(reinterpret_cast<uint64_t>(stub), address)) Jump(p - 5, 0xE9, stub);
      }
      syscalls++;
    } else if (in.map == 0 && in.opcode == 0x85 && in.disp_size == 4 && in.segment == 0 &&
               IsProbe(p + in.opcode_at, kProbe)) {
      memcpy(p + in.disp_at, &kLongProbe, 4);
      probes++;
    } else if (((in.segment == 0x65) || (fs && in.segment == 0x64 && in.length >= 5)) &&
               in.modrm_at != 0 && (in.map != 0 || in.opcode != 0x8D)) {
      uint8_t* stub = SegmentStub(p, in, after, in.segment == 0x65 ? kSlotGsBase : kSlotFsBase);
      if (stub == nullptr) {
        if (in.segment == 0x64) continue;
        failed++;
      } else if (in.length >= 5 && InReach(reinterpret_cast<uint64_t>(stub), address)) {
        // At the end of the instruction, so that a call returns to the place
        // that the program expects.
        const uint8_t reg = p[in.modrm_at] >> 3 & 7;
        const bool call = in.map == 0 && in.opcode == 0xFF && reg == 2;
        const int pad = in.length - 5;
        Jump(p + pad, call ? 0xE8 : 0xE9, stub);
        for (int i = 0; i < pad; i++) p[i] = i == pad - 1 ? 0x90 : 0x66;
        segments++;
      } else if (const uint8_t* op = p + in.modrm_at; in.map == 0 && in.opcode == 0xFF && (*op >> 3 & 7) == 2) {
        failed++;  // (a call would need its return address)
      } else {
        g_sites[address] = reinterpret_cast<uint64_t>(stub);
        memcpy(p, kTrap, 2);
        segments++;
      }
    }
    if (in.length == 5 && in.opcode == 0xB8 && in.map == 0) previous_mov = address;
  }
  if (g_verbose > 1 || failed) {
    Log("code at %p, %llu bytes: %u system calls, %u fs and gs operands, %u probes, %u not handled", code,
        size, syscalls, segments, probes, failed);
  }
}

// Where the code is in each ELF file that was mapped, by its path and its start
// (an APK can have several).  Places are counted from the start of the file.
struct Elf {
  std::vector<std::pair<uint64_t, uint64_t>> code;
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
}

void NoteElf(File* file, uint64_t offset) {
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
      if (Compiled(file->path)) Methods(file, offset, table, &elf);
    }
  }
  Lock lock(&g_lock);
  g_elfs[file->path][offset] = std::move(elf);
}

void PatchFile(uint8_t* data, uint64_t size, const std::string& name, uint64_t offset) {
  std::vector<std::pair<uint64_t, uint64_t>> code;
  {
    Lock lock(&g_lock);
    auto it = g_elfs.find(name);
    if (it != g_elfs.end()) {
      auto elf = it->second.upper_bound(offset);
      if (elf != it->second.begin()) code = std::prev(elf)->second.code;
    }
  }
  // The crypto library checks at the start that its own code is as it was made.
  const bool fs = (name.rfind("/system/", 0) == 0 || name.rfind("/apex/", 0) == 0) &&
                  name.find("/libcrypto.so") == std::string::npos;
  if (code.empty()) return PatchCode(data, size, fs);  // no list
  for (const auto& [start, end] : code) {
    const uint64_t from = std::max(start, offset), to = std::min(end, offset + size);
    if (from < to) PatchCode(data + (from - offset), to - from, fs);
  }
}

// Traps that are not there any more: the program wrote something else.
void ForgetPatches(uint64_t start, uint64_t end) {
  Lock lock(&g_lock);
  for (auto it = g_sites.lower_bound(start); it != g_sites.end() && it->first < end;) {
    const uint8_t* p = reinterpret_cast<const uint8_t*>(it->first);
    it = p[0] == 0x0F && p[1] == 0x0B ? std::next(it) : g_sites.erase(it);
  }
}

uint64_t FindStub(uint64_t address) {
  Lock lock(&g_lock);
  auto it = g_sites.find(address);
  return it == g_sites.end() ? 0 : it->second;
}

uint64_t ProbeAddress(uint64_t rip, uint64_t address) {
  if (!Usable(rip, 8, kProtRead)) return address;
  const uint8_t* p = reinterpret_cast<const uint8_t*>(rip);
  if ((p[0] & 0xF0) == 0x40) p++;
  return IsProbe(p, kLongProbe) ? address - kLongProbe + kProbe : address;
}
