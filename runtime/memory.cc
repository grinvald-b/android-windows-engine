// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Linux memory mappings, in page steps, inside address ranges that are
// reserved once at the start.  Windows itself places mappings only in steps of
// 64 KiB.  Memory is taken from Windows when it is first touched, as on Linux.

#include <stdio.h>
#include <string.h>

#include <algorithm>
#include <memory>

#include "engine.h"

namespace {

struct Zone {
  uint64_t start, end;
};
struct Mapping {
  uint64_t end;
  int prot;
  int flags;
  std::string name;
  uint64_t offset;
  bool file;
  bool engine;  // our own code, not the program's
  bool stack = false;  // always committed: see CommitMapping
  bool committed = false;  // surely all of it; asking Windows is slow for large ones
  // For a shared file: the start of the Windows view that this is part of.
  // Views are outside the zones, where Windows chooses.
  uint64_t view = 0;
  bool view_writable = false;
  uint64_t identity = 0;  // which file
  // A view inside a zone, at the page that the program chose: see Place.
  std::shared_ptr<void> section;
  bool view_executable = false;
};

SRWLOCK g_lock = SRWLOCK_INIT;
Zone g_small, g_big;            // high addresses, for sizes below and above kBig
std::vector<Zone> g_low;        // below 4 GiB
std::map<uint64_t, Mapping> g_map;  // by start address
constexpr uint64_t kBig = 256ull << 20;

// Windows 10 of 2018 and later can put a view of a file, or of a memfd, at any page of
// a range that was reserved in a certain way: as a "placeholder".
constexpr DWORD kPlaceholder = 0x40000, kReplace = 0x4000, kPreserve = 2, kCoalesce = 1;
using VirtualAlloc2Fn = void*(WINAPI*)(HANDLE, void*, SIZE_T, ULONG, ULONG, void*, ULONG);
using MapViewOfFile3Fn = void*(WINAPI*)(HANDLE, HANDLE, void*, ULONG64, SIZE_T, ULONG, ULONG, void*, ULONG);
using UnmapViewOfFile2Fn = BOOL(WINAPI*)(HANDLE, void*, ULONG);
VirtualAlloc2Fn g_alloc2;
MapViewOfFile3Fn g_map3;
UnmapViewOfFile2Fn g_unmap2;

void* Pointer(uint64_t address) { return reinterpret_cast<void*>(address); }

uint64_t Reserve(uint64_t at, uint64_t size) {
  if (g_alloc2 != nullptr) {
    void* p = g_alloc2(GetCurrentProcess(), Pointer(at), size, MEM_RESERVE | kPlaceholder, PAGE_NOACCESS, nullptr, 0);
    if (p == nullptr) return 0;
    if (g_alloc2(GetCurrentProcess(), p, size, MEM_RESERVE | kReplace, PAGE_NOACCESS, nullptr, 0) == p) {
      return reinterpret_cast<uint64_t>(p);
    }
    VirtualFree(p, 0, MEM_RELEASE);
  }
  return reinterpret_cast<uint64_t>(VirtualAlloc(Pointer(at), size, MEM_RESERVE, PAGE_NOACCESS));
}

DWORD WindowsProt(int prot) {
  switch (prot & 7) {
    case 0: return PAGE_NOACCESS;
    case kProtRead: return PAGE_READONLY;
    case kProtExec: return PAGE_EXECUTE;
    case kProtRead | kProtExec: return PAGE_EXECUTE_READ;
    case kProtWrite | kProtExec:
    case kProtRead | kProtWrite | kProtExec: return PAGE_EXECUTE_READWRITE;
    default: return PAGE_READWRITE;
  }
}

const Zone* ZoneOf(uint64_t start, uint64_t end) {
  if (start >= g_small.start && end <= g_small.end) return &g_small;
  if (start >= g_big.start && end <= g_big.end) return &g_big;
  for (const Zone& z : g_low) {
    if (start >= z.start && end <= z.end) return &z;
  }
  return nullptr;
}

std::map<uint64_t, Mapping>::iterator Find(uint64_t address) {
  auto it = g_map.upper_bound(address);
  if (it == g_map.begin()) return g_map.end();
  --it;
  return address < it->second.end ? it : g_map.end();
}

bool IsFree(uint64_t start, uint64_t end) {
  auto it = g_map.lower_bound(start);
  if (it != g_map.end() && it->first < end) return false;
  return Find(start) == g_map.end();
}

// The first free range of the zone at or after `from`.
uint64_t FindFree(const Zone& zone, uint64_t from, uint64_t size) {
  uint64_t at = std::max(from, zone.start);
  auto it = Find(at);
  if (it != g_map.end()) at = it->second.end;
  for (it = g_map.lower_bound(at);; ++it) {
    if (at + size > zone.end) return 0;
    if (it == g_map.end() || it->first >= at + size) return at;
    at = it->second.end;
  }
}

// Makes `address` a border between mappings.
void Split(uint64_t address) {
  auto it = Find(address);
  if (it == g_map.end() || it->first == address) return;
  Mapping tail = it->second;
  tail.offset += address - it->first;
  it->second.end = address;
  g_map.emplace(address, std::move(tail));
}

template <typename F>
void ForEachPart(uint64_t start, uint64_t end, F f) {  // f(start, end, committed)
  for (uint64_t at = start; at < end;) {
    MEMORY_BASIC_INFORMATION info;
    if (VirtualQuery(reinterpret_cast<void*>(at), &info, sizeof info) == 0) {
      Die("VirtualQuery %llx: %lu", at, GetLastError());
    }
    uint64_t next = std::min(end, reinterpret_cast<uint64_t>(info.BaseAddress) + info.RegionSize);
    f(at, next, info.State == MEM_COMMIT);
    at = next;
  }
}

bool Commit(uint64_t start, uint64_t end, int prot) {
  bool ok = true;
  ForEachPart(start, end, [&](uint64_t a, uint64_t b, bool committed) {
    if (committed) return;
    if (!VirtualAlloc(reinterpret_cast<void*>(a), b - a, MEM_COMMIT, WindowsProt(prot))) ok = false;
  });
  return ok;
}

// Memory that the program may write is there at once, though nothing stands behind
// it until it is used.  If its first use were an exception, Windows would put a
// record of it right below the stack pointer, where Android's code, by the rules
// of Linux, keeps values: 128 bytes that are its own.  Only what is too large
// for this comes in HandleFault.  Whether it is all there.
bool CommitWritable(uint64_t start, uint64_t end, int prot) {
  constexpr uint64_t kMost = 2ull << 30;
  return (prot & kProtWrite) && end - start <= kMost &&
         (VirtualAlloc(reinterpret_cast<void*>(start), end - start, MEM_COMMIT, WindowsProt(prot)) ||
          Commit(start, end, prot));  // (where a view was, there are several reservations)
}

void SetProt(uint64_t start, uint64_t end, int prot) {
  DWORD before;
  if (VirtualProtect(reinterpret_cast<void*>(start), end - start, WindowsProt(prot), &before)) return;
  // Not all of it is there yet.
  ForEachPart(start, end, [&](uint64_t a, uint64_t b, bool committed) {
    DWORD old;
    if (committed && !VirtualProtect(reinterpret_cast<void*>(a), b - a, WindowsProt(prot), &old)) {
      Die("VirtualProtect %llx-%llx: %lu", a, b, GetLastError());
    }
  });
}

void Decommit(uint64_t start, uint64_t end) {
  // (it does not matter if some of it is not there)
  if (VirtualFree(reinterpret_cast<void*>(start), end - start, MEM_DECOMMIT)) return;
  ForEachPart(start, end, [&](uint64_t a, uint64_t b, bool committed) {
    if (committed && !VirtualFree(reinterpret_cast<void*>(a), b - a, MEM_DECOMMIT)) {
      Die("VirtualFree %llx-%llx: %lu", a, b, GetLastError());
    }
  });
}

// Back from a placeholder to an ordinary part of the zone.
void Restore(uint64_t start, uint64_t end) {
  if (!g_alloc2(GetCurrentProcess(), Pointer(start), end - start, MEM_RESERVE | kReplace, PAGE_NOACCESS, nullptr, 0)) {
    Die("cannot reserve %llx-%llx again: %lu", start, end, GetLastError());
  }
}

bool PlaceView(uint64_t start, uint64_t end, const Mapping& m) {
  const DWORD prot = m.view_executable ? (m.view_writable ? PAGE_EXECUTE_READWRITE : PAGE_EXECUTE_READ)
                                       : (m.view_writable ? PAGE_READWRITE : PAGE_READONLY);
  return g_map3(m.section.get(), GetCurrentProcess(), Pointer(start), m.offset, end - start, kReplace, prot, nullptr, 0) !=
         nullptr;
}

// Takes a view out of its zone.  What is outside start-end stays, as views of its own.
void Unplace(uint64_t view, uint64_t start, uint64_t end) {
  std::vector<std::map<uint64_t, Mapping>::iterator> parts;
  uint64_t last = view;
  for (auto it = g_map.find(view); it != g_map.end() && it->second.section && it->second.view == view; ++it) {
    parts.push_back(it);
    last = it->second.end;
  }
  if (!g_unmap2(GetCurrentProcess(), Pointer(view), kPreserve)) Die("UnmapViewOfFile2 %llx: %lu", view, GetLastError());
  for (auto it : parts) {
    const uint64_t a = it->first, b = it->second.end;
    if (b != last && !VirtualFree(Pointer(a), b - a, MEM_RELEASE | kPreserve)) {
      Die("cannot split a view at %llx: %lu", a, GetLastError());
    }
    if (a >= start && b <= end) {
      Restore(a, b);
    } else {
      if (!PlaceView(a, b, it->second)) Die("cannot place a view at %llx again: %lu", a, GetLastError());
      it->second.view = a;
      SetProt(a, b, it->second.prot);
    }
  }
}

// A shared mapping of a file at a certain place, or one with code in it: a program that
// makes code writes it at one address and runs it at another.  The range is free.
bool Place(uint64_t at, uint64_t length, int prot, File* file, Mapping* m) {
  const bool memory = file->path.compare(0, 7, "/memfd:") == 0;
  if (g_map3 == nullptr || g_unmap2 == nullptr || ((prot & kProtExec) && !memory)) return false;
  m->view_writable = (file->flags & 3) != 0 && !(file->seals & 24);
  LARGE_INTEGER size;
  if (!GetFileSizeEx(file->Handle(), &size) || PageUp(size.QuadPart) < m->offset + length) return false;
  HANDLE section = nullptr;
  if (memory) {
    section = CreateFileMappingW(file->Handle(), nullptr, m->view_writable ? PAGE_EXECUTE_READWRITE : PAGE_EXECUTE_READ, 0, 0, nullptr);
    m->view_executable = section != nullptr;
  }
  if (section == nullptr && !(prot & kProtExec)) {
    section = CreateFileMappingW(file->Handle(), nullptr, m->view_writable ? PAGE_READWRITE : PAGE_READONLY, 0, 0, nullptr);
  }
  if (section == nullptr) return false;
  m->section = std::shared_ptr<void>(section, CloseHandle);
  int parts = 0;
  ForEachPart(at, at + length, [&](uint64_t a, uint64_t b, bool) {
    if (!VirtualFree(Pointer(a), b - a, MEM_RELEASE | kPreserve)) Die("cannot make room at %llx: %lu", a, GetLastError());
    parts++;
  });
  if (parts > 1 && !VirtualFree(Pointer(at), length, MEM_RELEASE | kCoalesce)) {
    Die("cannot join %llx, %llu bytes: %lu", at, length, GetLastError());
  }
  if (!PlaceView(at, at + length, *m)) {
    Log("cannot place %s at %llx: %lu", file->path.c_str(), at, GetLastError());
    Restore(at, at + length);
    m->section.reset();
    return false;
  }
  SetProt(at, at + length, prot);
  m->view = at;
  m->committed = true;
  BY_HANDLE_FILE_INFORMATION about;
  if (GetFileInformationByHandle(file->Handle(), &about)) {
    m->identity = (static_cast<uint64_t>(about.nFileIndexHigh) << 32 | about.nFileIndexLow) ^
                  static_cast<uint64_t>(about.dwVolumeSerialNumber) << 20;
  }
  return true;
}

void Remove(uint64_t start, uint64_t end) {
  Split(start);
  Split(end);
  bool code = false;
  for (auto it = g_map.lower_bound(start); it != g_map.end() && it->first < end;) {
    if (!it->second.section) {
      ++it;
      continue;
    }
    const uint64_t at = it->first;
    Unplace(it->second.view, start, end);
    code |= (it->second.prot & kProtExec) != 0;
    for (it = g_map.find(at); it != g_map.end() && it->first < end && it->second.section;) {
      // (those that Unplace gave back; another view may follow at once)
      MEMORY_BASIC_INFORMATION info;
      VirtualQuery(Pointer(it->first), &info, sizeof info);
      if (info.State != MEM_RESERVE) break;
      it = g_map.erase(it);
    }
  }
  for (auto it = g_map.lower_bound(start); it != g_map.end() && it->first < end;) {
    code |= (it->second.prot & kProtExec) != 0;
    const uint64_t view = it->second.view;
    if (view == 0) Decommit(it->first, it->second.end);
    if (view != 0) SetProt(it->first, it->second.end, 0);
    it = g_map.erase(it);
    if (view != 0) {
      auto rest = g_map.lower_bound(view);
      if (rest == g_map.end() || rest->second.view != view) {
        UnmapViewOfFile(reinterpret_cast<void*>(view));
      }
    }
  }
  if (code) ForgetPatches(start, end);
}

bool Allows(int prot, int access) {
  if (access == kProtRead) return prot != 0;
  return (prot & access) != 0;
}

// A shared mapping of a file: the same memory as in Windows' own file cache, so
// changes reach the file and whoever else has it.  0 if that is not possible.
int64_t MapShared(uint64_t length, int prot, int flags, File* file, uint64_t offset) {
  const bool writable = (file->flags & 3) != 0 && !(file->seals & 24);
  if ((prot & kProtWrite) && !writable) return -kEACCES;
  LARGE_INTEGER size;
  if (!GetFileSizeEx(file->Handle(), &size)) return 0;
  const uint64_t file_size = size.QuadPart, base = offset & ~0xFFFFull;
  if (offset >= file_size) return 0;
  const uint64_t bytes = std::min(offset - base + length, file_size - base);
  HANDLE section = CreateFileMappingW(file->Handle(), nullptr,
                                      writable ? PAGE_READWRITE : PAGE_READONLY, 0, 0, nullptr);
  if (section == nullptr) return 0;
  const uint64_t view = reinterpret_cast<uint64_t>(
      MapViewOfFile(section, writable ? FILE_MAP_WRITE : FILE_MAP_READ,
                    static_cast<DWORD>(base >> 32), static_cast<DWORD>(base), bytes));
  CloseHandle(section);
  if (view == 0) return 0;
  // (Linux gives the pages after the end of the file too, but not their use.)
  const uint64_t at = view + (offset - base), end = view + PageUp(bytes);
  Mapping m{end, prot, flags, file->path, offset, true, false};
  m.view = view;
  m.view_writable = writable;
  BY_HANDLE_FILE_INFORMATION about;
  if (GetFileInformationByHandle(file->Handle(), &about)) {
    m.identity = (static_cast<uint64_t>(about.nFileIndexHigh) << 32 | about.nFileIndexLow) ^
                 static_cast<uint64_t>(about.dwVolumeSerialNumber) << 20;
  }
  m.committed = true;
  Lock lock(&g_lock);
  SetProt(at, end, prot);
  g_map[at] = std::move(m);
  return at;
}

}  // namespace

void MemoryInit() {
  if (HMODULE base = GetModuleHandleW(L"kernelbase.dll")) {
    g_alloc2 = reinterpret_cast<VirtualAlloc2Fn>(reinterpret_cast<void*>(GetProcAddress(base, "VirtualAlloc2")));
    g_map3 = reinterpret_cast<MapViewOfFile3Fn>(reinterpret_cast<void*>(GetProcAddress(base, "MapViewOfFile3")));
    g_unmap2 = reinterpret_cast<UnmapViewOfFile2Fn>(reinterpret_cast<void*>(GetProcAddress(base, "UnmapViewOfFile2")));
    if (g_alloc2 == nullptr) g_map3 = nullptr;
  }
  auto reserve = [](uint64_t size, uint64_t least) {
    Zone z;
    for (;; size /= 2) {
      z.start = Reserve(0, size);
      if (z.start != 0 || size / 2 < least) break;
    }
    if (z.start == 0) Die("cannot reserve %llu GiB: error %lu", size >> 30, GetLastError());
    z.end = z.start + size;
    return z;
  };
  g_small = reserve(32ull << 30, 32ull << 30);
  // Only addresses.  The JavaScript of a browser wants 1 TiB of them for itself; with less it
  // takes what there is, and then nothing is left for the rest of the browser.
  g_big = reserve(4ull << 40, 256ull << 30);
  if (g_verbose) Log("%llu GiB of addresses", (g_big.end - g_big.start) >> 30);
  MEMORY_BASIC_INFORMATION info;
  for (uint64_t at = 0x10000; at < 0x100000000ull;) {
    if (VirtualQuery(reinterpret_cast<void*>(at), &info, sizeof info) == 0) break;
    uint64_t start = (reinterpret_cast<uint64_t>(info.BaseAddress) + 0xFFFF) & ~0xFFFFull;
    uint64_t next = reinterpret_cast<uint64_t>(info.BaseAddress) + info.RegionSize;
    uint64_t end = std::min(next, 0x100000000ull);
    if (info.State == MEM_FREE && end > start && end - start >= (16 << 20)) {
      if (Reserve(start, end - start) != 0) {
        g_low.push_back({start, end});
        if (g_verbose) Log("low memory %llx-%llx", start, end);
      }
    }
    at = next;
  }
}

int64_t Map(uint64_t hint, uint64_t size, int prot, int flags, File* file, uint64_t offset) {
  if (size == 0 || (offset & (kPage - 1))) return -kEINVAL;
  if (size > (1ull << 46)) return -kENOMEM;
  const uint64_t length = PageUp(size);
  const bool fixed = flags & (kMapFixed | kMapNoReplace);
  if (fixed && (hint & (kPage - 1))) return -kEINVAL;
  hint = PageDown(hint);
  if (file != nullptr && (flags & kMapShared) && !(prot & kProtExec) && !fixed &&
      !(flags & kMap32Bit) && file->Handle()) {
    const int64_t at = MapShared(length, prot, flags, file, offset);
    if (at != 0) return at;
  }
  Lock lock(&g_lock);
  uint64_t at = 0;
  if (hint != 0 && ZoneOf(hint, hint + length)) {
    if (IsFree(hint, hint + length)) {
      at = hint;
    } else if (flags & kMapNoReplace) {
      return -kEEXIST;
    } else if (flags & kMapFixed) {
      Remove(hint, hint + length);
      at = hint;
    }
  }
  if (at == 0) {
    if (flags & kMapNoReplace) return -kEEXIST;  // the program tries another place
    if (fixed) {
      Log("fixed mapping at %llx, %llu bytes, is outside our memory", hint, length);
      return -kENOMEM;
    }
    if (flags & kMap32Bit) {
      for (const Zone& z : g_low) {
        if (at == 0) at = FindFree(z, 0, length);
      }
    } else {
      at = FindFree(length >= kBig ? g_big : g_small, 0, length);
    }
    if (at == 0) return -kENOMEM;
  }
  Mapping m{at + length, prot, flags, file ? file->path : "", offset, file != nullptr, false};
  if (file != nullptr && (flags & kMapShared) && file->Handle() && Place(at, length, prot, file, &m)) {
    if (g_verbose) Log("%s is shared at %llx, %llu bytes", file->path.c_str(), at, length);
  } else if (file != nullptr) {
    // A copy, even for the shared mappings that MapShared did not take.
    if ((flags & kMapShared) && (prot & kProtWrite)) Log("shared mapping of %s", file->path.c_str());
    if (!Commit(at, at + length, kProtRead | kProtWrite)) return -kENOMEM;
    uint8_t* data = reinterpret_cast<uint8_t*>(at);
    uint64_t done = 0;
    while (done < length) {
      int64_t n = file->Read(data + done, std::min<uint64_t>(length - done, 1 << 30), offset + done);
      if (n < 0) {
        Decommit(at, at + length);
        return n;
      }
      if (n == 0) break;
      done += n;
    }
    if (done >= 64 && memcmp(data, "\177ELF", 4) == 0) NoteElf(file, offset);
    if ((prot & kProtExec) && done > 0) {
      g_map[at] = m;
      ReleaseSRWLockExclusive(&g_lock);  // it may ask for memory
      PatchFile(data, done, file->path, offset);
      AcquireSRWLockExclusive(&g_lock);
    }
    SetProt(at, at + length, prot);
    m.committed = true;
  } else {
    m.committed = CommitWritable(at, at + length, prot);
  }
  g_map[at] = std::move(m);
  return at;
}

// ---------------------------------------------------------------- fork
// The thread of the parent plays its child in the same memory, and afterwards all
// is as it was: what could be written is kept here meanwhile.
struct MemoryCopy {
  struct Part {
    uint64_t start, end;
    int prot;
    std::unique_ptr<uint8_t[]> data;
  };
  std::vector<Part> parts;
  std::vector<Zone> all;  // what was mapped; empty if only the stack is kept
  MemoryCopy* outer;      // of a child that has a child
};
namespace {
MemoryCopy* g_copy;

bool Had(const MemoryCopy& c, uint64_t start, uint64_t end) {
  return std::any_of(c.all.begin(), c.all.end(), [&](const Zone& z) { return z.start < end && start < z.end; });
}
}  // namespace

MemoryCopy* SaveMemory(uint64_t stack, bool whole) {
  constexpr uint64_t kMost = 1ull << 30;
  auto c = std::make_unique<MemoryCopy>();
  uint64_t sum = 0;
  const auto keep = [&](uint64_t start, uint64_t end, int prot) {
    if ((sum += end - start) > kMost) return;
    MemoryCopy::Part p{start, end, prot, std::unique_ptr<uint8_t[]>(new uint8_t[end - start])};
    memcpy(p.data.get(), Pointer(start), end - start);
    c->parts.push_back(std::move(p));
  };
  Lock lock(&g_lock);
  if (!whole) {  // other threads go on, so only what is of this one
    const auto it = Find(stack);
    if (it == g_map.end()) return nullptr;
    // (128 bytes below the pointer are the program's too)
    ForEachPart(std::max(it->first, stack - 128), it->second.end, [&](uint64_t a, uint64_t b, bool committed) {
      if (committed && (it->second.prot & kProtWrite)) keep(a, b, it->second.prot);
    });
    return sum > kMost ? nullptr : c.release();
  }
  for (const auto& [start, m] : g_map) {
    c->all.push_back({start, m.end});
    // (Shared memory is shared with a child too.)
    if (m.engine || m.view != 0 || m.section || !(m.prot & kProtWrite)) continue;
    ForEachPart(start, m.end, [&](uint64_t a, uint64_t b, bool committed) {
      if (committed) keep(a, b, m.prot);
    });
  }
  if (sum > kMost) return nullptr;
  c->outer = g_copy;
  return g_copy = c.release();
}

void LoadMemory(MemoryCopy* c) {
  Lock lock(&g_lock);
  if (!c->all.empty()) {
    g_copy = c->outer;
    std::vector<Zone> fresh;
    for (const auto& [start, m] : g_map) {
      if (!m.engine && !Had(*c, start, m.end)) fresh.push_back({start, m.end});
    }
    for (const Zone& z : fresh) Remove(z.start, z.end);
  }
  for (const MemoryCopy::Part& p : c->parts) {
    if (!Commit(p.start, p.end, p.prot)) Die("no memory for %llx-%llx after a fork", p.start, p.end);
    SetProt(p.start, p.end, kProtRead | kProtWrite);
    memcpy(Pointer(p.start), p.data.get(), p.end - p.start);
    SetProt(p.start, p.end, p.prot);
    for (auto it = g_map.lower_bound(p.start); it != g_map.end() && it->second.end <= p.end; ++it) it->second.prot = p.prot;
  }
  delete c;
}

int64_t Unmap(uint64_t address, uint64_t size) {
  if ((address & (kPage - 1)) || size == 0) return -kEINVAL;
  Lock lock(&g_lock);
  if (g_copy && Had(*g_copy, address, address + PageUp(size))) return 0;  // the parent has it still
  if (!ZoneOf(address, address + PageUp(size)) && Find(address) == g_map.end()) return 0;
  Remove(address, address + PageUp(size));
  return 0;
}

int64_t Protect(uint64_t address, uint64_t size, int prot) {
  if (address & (kPage - 1)) return -kEINVAL;
  const uint64_t end = address + PageUp(size);
  prot &= 7;
  bool new_code = false;
  {
    Lock lock(&g_lock);
    for (uint64_t at = address; at < end;) {
      auto it = Find(at);
      if (it == g_map.end()) return -kENOMEM;
      const Mapping& m = it->second;
      if (m.view != 0 && (((prot & kProtExec) && !m.view_executable) || ((prot & kProtWrite) && !m.view_writable))) {
        return -kEACCES;
      }
      at = m.end;
    }
    Split(address);
    Split(end);
    for (auto it = g_map.lower_bound(address); it != g_map.end() && it->first < end; ++it) {
      // (code in shared memory comes there through another address)
      if ((prot & kProtExec) && !(it->second.prot & kProtExec) && !it->second.section) new_code = true;
      it->second.prot = prot;
    }
    if (!new_code) {
      SetProt(address, end, prot);
      for (auto it = g_map.lower_bound(address); it != g_map.end() && it->first < end; ++it) {
        if (!it->second.committed) it->second.committed = CommitWritable(it->first, it->second.end, prot);
      }
    }
  }
  if (new_code) {  // code that the program made itself
    if (g_verbose) Log("new code at %llx, %llu bytes", address, end - address);
    CommitMapping(address);
    {
      Lock lock(&g_lock);
      SetProt(address, end, kProtRead | kProtWrite);
    }
    ForgetPatches(address, end);
    // Of a file only its code: some programs make all pages executable while they
    // change one word, and words of a text can look like instructions.
    struct Part {
      uint64_t start, end, offset;
      std::string name;
    };
    std::vector<Part> parts;
    {
      Lock lock(&g_lock);
      for (auto it = g_map.lower_bound(address); it != g_map.end() && it->first < end; ++it) {
        parts.push_back({it->first, it->second.end, it->second.offset, it->second.file ? it->second.name : ""});
      }
    }
    for (const Part& part : parts) {
      uint8_t* data = reinterpret_cast<uint8_t*>(part.start);
      if (part.name.empty()) {
        PatchCode(data, part.end - part.start);
      } else {
        PatchFile(data, part.end - part.start, part.name, part.offset);
      }
    }
    Lock lock(&g_lock);
    SetProt(address, end, prot);
  }
  return 0;
}

int64_t Advise(uint64_t address, uint64_t size, int advice) {
  if (address & (kPage - 1)) return -kEINVAL;
  if (advice != 4) return 0;  // MADV_DONTNEED is the only one that must act
  const uint64_t end = address + PageUp(size);
  Lock lock(&g_lock);
  Split(address);
  Split(end);
  for (auto it = g_map.lower_bound(address); it != g_map.end() && it->first < end; ++it) {
    if (it->second.file) continue;
    if (it->second.stack) {
      if (it->second.prot & kProtWrite) {
        memset(reinterpret_cast<void*>(it->first), 0, it->second.end - it->first);
      }
    } else {
      Decommit(it->first, it->second.end);
      it->second.committed = CommitWritable(it->first, it->second.end, it->second.prot);
    }
  }
  return 0;
}

int64_t Remap(uint64_t old, uint64_t old_size, uint64_t new_size, int flags, uint64_t to) {
  old_size = PageUp(old_size);
  new_size = PageUp(new_size);
  if ((old & (kPage - 1)) || new_size == 0 || old_size == 0) return -kEINVAL;
  const bool may_move = flags & 1, fixed = flags & 2;
  Lock lock(&g_lock);
  auto it = Find(old);
  if (it == g_map.end()) return -kEFAULT;
  if (!fixed) {
    if (new_size <= old_size) {
      if (new_size < old_size) Remove(old + new_size, old + old_size);
      return old;
    }
    if (it->second.view != 0) return -kENOMEM;
    if (it->second.end == old + old_size && ZoneOf(old, old + new_size) &&
        IsFree(old + old_size, old + new_size)) {
      it->second.committed = it->second.committed && CommitWritable(old + old_size, old + new_size, it->second.prot);
      it->second.end = old + new_size;
      return old;
    }
    if (!may_move) return -kENOMEM;
    to = FindFree(new_size >= kBig ? g_big : g_small, 0, new_size);
    if (to == 0) return -kENOMEM;
  } else {
    if (it->second.view != 0) return -kENOMEM;
    if (!may_move || (to & (kPage - 1)) || !ZoneOf(to, to + new_size)) return -kEINVAL;
    if (to < old + old_size && old < to + new_size) return -kEINVAL;
    Remove(to, to + new_size);
  }
  const uint64_t copied = std::min(old_size, new_size);
  Split(old);
  Split(old + old_size);
  // Piece by piece, since parts may differ in protection.
  std::vector<std::pair<uint64_t, Mapping>> pieces;
  for (it = g_map.lower_bound(old); it != g_map.end() && it->first < old + copied; ++it) {
    pieces.push_back(*it);
  }
  for (auto& [start, m] : pieces) {
    ForEachPart(start, std::min(m.end, old + copied), [&](uint64_t a, uint64_t b, bool committed) {
      if (!committed) return;
      DWORD before;
      VirtualProtect(reinterpret_cast<void*>(a), b - a, PAGE_READWRITE, &before);
      Commit(a - old + to, b - old + to, kProtRead | kProtWrite);
      memcpy(reinterpret_cast<void*>(a - old + to), reinterpret_cast<void*>(a), b - a);
    });
    const uint64_t new_start = start - old + to;
    m.end = std::min(m.end, old + copied) - old + to;
    SetProt(new_start, m.end, m.prot);
    if (!m.committed) m.committed = CommitWritable(new_start, m.end, m.prot);
    g_map[new_start] = m;
  }
  if (new_size > copied && !pieces.empty()) {
    Mapping rest = pieces.back().second;
    rest.end = to + new_size;
    rest.offset = 0;
    rest.committed = CommitWritable(to + copied, rest.end, rest.prot);
    g_map[to + copied] = rest;
  }
  Remove(old, old + old_size);
  return to;
}

void NameMemory(uint64_t address, uint64_t size, const std::string& name) {
  Lock lock(&g_lock);
  const uint64_t end = address + PageUp(size);
  Split(address);
  Split(end);
  for (auto it = g_map.lower_bound(address); it != g_map.end() && it->first < end; ++it) {
    if (!it->second.file) it->second.name = name;
  }
}

bool HandleFault(uint64_t address, int access) {
  Lock lock(&g_lock);
  auto it = Find(address);
  if (it == g_map.end() || !Allows(it->second.prot, access)) return false;
  constexpr uint64_t kStep = 256 << 10;
  const uint64_t start = std::max(it->first, address & ~(kStep - 1));
  const uint64_t end = std::min(it->second.end, (address & ~(kStep - 1)) + kStep);
  MEMORY_BASIC_INFORMATION info;
  VirtualQuery(reinterpret_cast<void*>(address), &info, sizeof info);
  if (info.State == MEM_COMMIT) {
    // Another thread was first, or a write-only page was read.
    return info.Protect == WindowsProt(it->second.prot);
  }
  return Commit(start, end, it->second.prot);
}

void CommitMapping(uint64_t address) {
  Lock lock(&g_lock);
  auto it = Find(address);
  if (it == g_map.end()) return;
  Commit(it->first, it->second.end, it->second.prot);
  it->second.stack = it->second.committed = true;
}

bool Usable(uint64_t address, uint64_t size, int access) {
  if (size == 0) return true;
  if (address + size < address) return false;
  Lock lock(&g_lock);
  const uint64_t last = address + size;
  for (uint64_t at = address; at < last;) {
    auto it = Find(at);
    if (it == g_map.end() || !Allows(it->second.prot, access)) return false;
    const uint64_t end = std::min(it->second.end, PageUp(last));
    if (!it->second.committed && !Commit(PageDown(at), end, it->second.prot)) return false;
    at = end;
  }
  return true;
}

bool ReadString(uint64_t address, std::string* out) {
  out->clear();
  for (;;) {
    const uint64_t in_page = kPage - (address & (kPage - 1));
    if (!Usable(address, in_page, kProtRead)) return false;
    const char* p = reinterpret_cast<const char*>(address);
    const size_t n = strnlen(p, in_page);
    out->append(p, n);
    if (n < in_page) return true;
    if (out->size() > (1 << 20)) return false;
    address += in_page;
  }
}

bool IsGuest(uint64_t address) {
  Lock lock(&g_lock);
  return Find(address) != g_map.end();
}

// What is outside our ranges belongs to Windows, so it is taken too.  (ART would
// otherwise try it again and again: dex2oat never came to an end.)
bool IsMapped(uint64_t address, uint64_t size) {
  Lock lock(&g_lock);
  const uint64_t end = address + PageUp(size);
  while (address < end) {
    if (address < 1ull << 32 && !ZoneOf(address, address + 1)) {
      address += kPage;
      continue;
    }
    auto it = Find(address);
    if (it == g_map.end()) return false;
    address = it->second.end;
  }
  return true;
}

uint8_t* AllocateNear(uint64_t address, uint64_t size) {
  Lock lock(&g_lock);
  const Zone* zone = ZoneOf(address, address + 1);
  if (zone == nullptr) return nullptr;
  uint64_t at = FindFree(*zone, address, size);
  if (at == 0 || at - address > 0x70000000) {
    at = FindFree(*zone, address > 0x70000000 ? address - 0x70000000 : 0, size);
  }
  if (at == 0 || !Commit(at, at + size, 7)) return nullptr;
  g_map[at] = Mapping{at + size, 7, kMapPrivate, "[engine]", 0, true, true};
  return reinterpret_cast<uint8_t*>(at);
}

// A word in a shared file has many addresses, and one key.
uint64_t SharedKey(uint64_t address) {
  Lock lock(&g_lock);
  auto it = Find(address);
  if (it == g_map.end() || it->second.identity == 0) return address;
  const uint64_t place = address - it->first + it->second.offset;
  return 1ull << 63 | ((it->second.identity * 0x9E3779B97F4A7C15ull) ^ place);
}

volatile bool g_ending;

void EndViews() {
  g_ending = true;  // (other threads may still run: see OnException)
  Lock lock(&g_lock);
  uint64_t last = 0;
  for (auto& [start, m] : g_map) {
    if (m.view != 0 && m.view != last) UnmapViewOfFile(Pointer(m.view));
    last = m.view;
    m.section.reset();
  }
}

std::string MemoryMaps() {
  Lock lock(&g_lock);
  std::string out;
  for (const auto& [start, m] : g_map) {
    if (m.engine) continue;
    char line[128];
    snprintf(line, sizeof line, "%012llx-%012llx %c%c%c%c %08llx 00:00 %-10d ", start, m.end,
             m.prot & kProtRead ? 'r' : '-', m.prot & kProtWrite ? 'w' : '-',
             m.prot & kProtExec ? 'x' : '-', m.flags & kMapShared ? 's' : 'p',
             m.file ? m.offset : 0, m.file ? 1 : 0);
    out += line;
    out += !m.name.empty() && m.name[0] != '/' && m.name[0] != '[' ? "[anon:" + m.name + "]"
                                                                  : m.name;
    out += '\n';
  }
  return out;
}

uint64_t ModuleOf(uint64_t address) {
  Lock lock(&g_lock);
  auto it = Find(address);
  if (it == g_map.end() || !it->second.file) return 0;
  const std::string name = it->second.name;
  for (int i = 0; i < 64; i++) {
    if (it->second.name == name && it->second.offset == 0) return it->first;
    if (it == g_map.begin()) break;
    --it;
  }
  return 0;
}

std::string Describe(uint64_t address) {
  Lock lock(&g_lock);
  auto it = Find(address);
  if (it == g_map.end()) return "?";
  // The offset in the file, which is what symbol tools can look up.
  char text[64];
  snprintf(text, sizeof text, "+0x%llx", address - it->first + it->second.offset);
  std::string name = it->second.name;
  return name.substr(name.rfind('/') + 1) + (it->second.prot & kProtExec ? "(x)" : "") + text;
}
