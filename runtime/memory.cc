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
#include "made.h"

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
  // For a shared file, or one that is lent (see Lends): the start of the Windows view that this is part of.
  // Views are outside the zones, where Windows chooses.
  uint64_t view = 0;
  bool view_writable = false;
  uint64_t identity = 0;  // which file
  // A view inside a zone, at the page that the program chose: see Place.
  std::shared_ptr<void> section;
  bool view_executable = false;
  bool copies = false;  // a lent view that may be written: Windows makes a copy of each page that is
  bool foreign = false;  // (and "engine") another process that lives here has its shared memory or its code there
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

uint64_t TakenElsewhere(uint64_t start, uint64_t end);  // by a process whose memory is away: the end of that, or 0

// The first free range of the zone at or after `from`.
uint64_t FindFreeHere(const Zone& zone, uint64_t from, uint64_t size) {
  uint64_t at = std::max(from, zone.start);
  auto it = Find(at);
  if (it != g_map.end()) at = it->second.end;
  for (it = g_map.lower_bound(at);; ++it) {
    if (at + size > zone.end) return 0;
    if (it == g_map.end() || it->first >= at + size) return at;
    at = it->second.end;
  }
}

// The same, and free for the other processes that live here too: so their memory never has to make room.
uint64_t FindFree(const Zone& zone, uint64_t from, uint64_t size) {
  for (;;) {
    const uint64_t at = FindFreeHere(zone, from, size);
    if (at == 0) return 0;
    from = TakenElsewhere(at, at + size);
    if (from == 0) return at;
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

// Whether all of it is ordinary memory that is there: then it can get new contents where it is.
bool AllThere(uint64_t start, uint64_t end) {
  for (uint64_t at = start; at < end;) {
    const auto it = Find(at);
    if (it == g_map.end() || it->second.view != 0 || it->second.section || it->second.engine) return false;
    at = it->second.end;
  }
  bool all = true;
  ForEachPart(start, end, [&](uint64_t, uint64_t, bool committed) { all &= committed; });
  return all;
}

// Word by word (or zeros), so that who reads it meanwhile sees what was there or what comes, and nothing else.
void Overwrite(uint64_t to, uint64_t from, uint64_t size) {
  for (uint64_t i = 0; i < size; i += 8) {
    const uint64_t word = from ? *reinterpret_cast<const uint64_t*>(from + i) : 0;
    __atomic_store_n(reinterpret_cast<uint64_t*>(to + i), word, __ATOMIC_RELAXED);
  }
}

// Back from a placeholder to an ordinary part of the zone.
void Restore(uint64_t start, uint64_t end) {
  if (!g_alloc2(GetCurrentProcess(), Pointer(start), end - start, MEM_RESERVE | kReplace, PAGE_NOACCESS, nullptr, 0)) {
    Die("cannot reserve %llx-%llx again: %lu", start, end, GetLastError());
  }
}

bool PlaceView(uint64_t start, uint64_t end, const Mapping& m) {
  const DWORD prot = m.copies ? PAGE_WRITECOPY : m.view_executable ? (m.view_writable ? PAGE_EXECUTE_READWRITE : PAGE_EXECUTE_READ)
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

// Makes one placeholder of a free range, for a view.
void MakeRoom(uint64_t at, uint64_t length) {
  int parts = 0;
  ForEachPart(at, at + length, [&](uint64_t a, uint64_t b, bool) {
    if (!VirtualFree(Pointer(a), b - a, MEM_RELEASE | kPreserve)) Die("cannot make room at %llx: %lu", a, GetLastError());
    parts++;
  });
  if (parts > 1 && !VirtualFree(Pointer(at), length, MEM_RELEASE | kCoalesce)) {
    Die("cannot join %llx, %llu bytes: %lu", at, length, GetLastError());
  }
}

// Whether Place can do it at all, if the file is as long as that.
bool HasViews(File* file, int prot) {
  return g_map3 != nullptr && g_unmap2 != nullptr && (!(prot & kProtExec) || file->path.compare(0, 7, "/memfd:") == 0);
}

// A shared mapping of a file at a certain place, or one with code in it: a program that
// makes code writes it at one address and runs it at another.  The range is free.
bool Place(uint64_t at, uint64_t length, int prot, File* file, Mapping* m) {
  const bool memory = file->path.compare(0, 7, "/memfd:") == 0;
  if (!HasViews(file, prot)) return false;
  m->view_writable = (m->flags & kMapShared) && (file->flags & 3) != 0 && !(file->seals & 24);
  m->copies = !(m->flags & kMapShared) && (prot & kProtWrite);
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
  MakeRoom(at, length);
  if (!PlaceView(at, at + length, *m)) {
    Log("cannot place %s at %llx: %lu", file->path.c_str(), at, GetLastError());
    Restore(at, at + length);
    m->section.reset();
    m->copies = false;
    return false;
  }
  if (!m->copies) SetProt(at, at + length, prot);
  m->view = at;
  m->committed = true;
  BY_HANDLE_FILE_INFORMATION about;
  if ((m->flags & kMapShared) && GetFileInformationByHandle(file->Handle(), &about)) {
    m->identity = (static_cast<uint64_t>(about.nFileIndexHigh) << 32 | about.nFileIndexLow) ^
                  static_cast<uint64_t>(about.dwVolumeSerialNumber) << 20;
  }
  return true;
}

void NoteLost(uint64_t start, uint64_t end);
bool MayReplace(uint64_t start, uint64_t end, bool stays = false);

// A private mapping is a copy only of the pages that are written.  A file of Android itself, which no program can
// change, is therefore not read into memory of its own as long as it is only read: all who have it, here and in other
// processes, have the pages of Windows' file cache.  (Of a file that can change, Windows would refuse to cut it or to
// delete it while somebody has a view.  An app has a new folder for each version of it, and the old one goes when
// the app is closed.)
// ART asks for its files as memory that may be written, and takes that back before it uses them: see Settle.  The
// linker writes to nearly all pages of what it wants so, and says where: it gets a copy at once.
bool Lends(File* file, int prot, int flags) {
  if (file == nullptr || (flags & (kMapShared | kMap32Bit))) return false;
  if (prot != kProtRead && (prot != (kProtRead | kProtWrite) || (flags & (kMapFixed | kMapNoReplace)))) return false;
  for (const char* place : {"/system/", "/apex/", "/product/", "/system_ext/", "/vendor/", "/data/app/", "/data/boot/"}) {
    if (file->path.starts_with(place)) return file->Handle() != nullptr && HasViews(file, prot);
  }
  return false;
}
// How much of that Windows can lend: not the last page, if the file ends inside it.
uint64_t WholePages(File* file, uint64_t offset, uint64_t length) {
  LARGE_INTEGER size;
  if (!GetFileSizeEx(file->Handle(), &size) || static_cast<uint64_t>(size.QuadPart) <= offset) return 0;
  return std::min(length, PageDown(size.QuadPart - offset));
}
bool Lent(const Mapping& m) { return m.section && !m.engine && !(m.flags & kMapShared); }

// Before the program writes to it, or makes code of it, it gets a copy: false if there is no memory for that.
// Who touches it meanwhile waits in HandleFault for our lock.
bool Own(uint64_t start, uint64_t end) {
  if (start >= end) return true;
  // (What was written into a view is lost with it: never only a part of one.)
  const auto first = Find(start), final = Find(end - 1);
  if (first != g_map.end() && first->second.copies) start = first->second.view;
  if (final != g_map.end() && final->second.copies) {
    const uint64_t view = final->second.view;
    for (auto it = final; it != g_map.end() && it->second.section && it->second.view == view; ++it) end = it->second.end;
  }
  Split(start);
  Split(end);
  for (auto it = g_map.lower_bound(start); it != g_map.end() && it->first < end;) {
    if (!Lent(it->second)) {
      ++it;
      continue;
    }
    const uint64_t from = it->first, view = it->second.view;
    uint64_t to = from;
    auto last = it;
    for (; last != g_map.end() && last->first == to && to < end && Lent(last->second) && last->second.view == view; ++last) {
      to = last->second.end;
    }
    void* copy = VirtualAlloc(nullptr, to - from, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE);
    if (copy == nullptr) return false;
    SetProt(from, to, kProtRead);
    memcpy(copy, Pointer(from), to - from);
    NoteLost(from, to);  // (another process that lives here still has the view)
    Unplace(view, from, to);
    const bool there = Commit(from, to, kProtRead | kProtWrite);
    if (there) memcpy(Pointer(from), copy, to - from);
    VirtualFree(copy, 0, MEM_RELEASE);
    if (!there) Die("no memory for a copy of %s, %llu bytes", it->second.name.c_str(), to - from);
    for (; it != last; ++it) {
      it->second.section.reset();
      it->second.view = 0;
      it->second.copies = false;
      it->second.committed = true;
      SetProt(it->first, it->second.end, it->second.prot);
    }
  }
  return true;
}

// Of views that may be written, before something happens to start-end: one that will only be read from now on, and
// into which nobody wrote, becomes a view like the others, for which Windows sets nothing aside.  All that is not
// as simple becomes a copy.  away: what is wholly inside may be lost.
bool Settle(uint64_t start, uint64_t end, int prot, bool away = false) {
  for (uint64_t at = start; at < end;) {
    auto it = Find(at);
    if (it == g_map.end()) it = g_map.lower_bound(at);
    if (it == g_map.end() || it->first >= end) return true;
    if (!it->second.copies) {
      at = it->second.end;
      continue;
    }
    const uint64_t view = it->second.view;
    uint64_t last = view;
    int parts = 0;
    for (auto part = g_map.find(view); part != g_map.end() && part->second.section && part->second.view == view; ++part) {
      last = part->second.end;
      parts++;
    }
    const bool whole = view >= start && last <= end;
    at = last;
    if (whole && away) continue;
    // (Windows says "may be written" of a page that has its copy, and "makes a copy" of the others.)
    MEMORY_BASIC_INFORMATION info;
    VirtualQuery(Pointer(view), &info, sizeof info);
    const bool same = info.Protect == PAGE_WRITECOPY && info.RegionSize >= last - view;
    if (!whole || parts != 1 || prot != kProtRead || !same) {
      if (!Own(view, last)) return false;
      continue;
    }
    if (!g_unmap2(GetCurrentProcess(), Pointer(view), kPreserve)) Die("UnmapViewOfFile2 %llx: %lu", view, GetLastError());
    Mapping& m = g_map.find(view)->second;
    m.copies = false;
    if (!PlaceView(view, last, m)) Die("cannot place a view at %llx again: %lu", view, GetLastError());
  }
  return true;
}

void Remove(uint64_t start, uint64_t end) {
  if (!Settle(start, end, 0, true)) Die("no memory for the rest of a view at %llx", start);
  NoteLost(start, end);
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
  if (code) ForgetPatches(start, end, true);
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
  uint64_t length = PageUp(size);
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
  const bool view = file != nullptr && (flags & kMapShared) && file->Handle() && HasViews(file, prot);
  if (hint != 0 && ZoneOf(hint, hint + length)) {
    const bool stays = !view && (flags & kMapShared);
    const bool free = fixed ? !stays || MayReplace(hint, hint + length, true) : TakenElsewhere(hint, hint + length) == 0;
    if (free && IsFree(hint, hint + length)) {
      NoteLost(hint, hint + length);  // (another one may have something there, and here it is new)
      at = hint;
    } else if (flags & kMapNoReplace) {
      return -kEEXIST;
    } else if (flags & kMapFixed) {
      if (!MayReplace(hint, hint + length, stays)) return -kENOMEM;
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
  const uint64_t start = at, whole = Lends(file, prot, flags) ? WholePages(file, offset, length) : 0;
  if (whole != 0 && Place(at, whole, prot, file, &m)) {
    if (memcmp(Pointer(at), "\177ELF", 4) == 0) NoteElf(file, offset);
    m.end = at + whole;
    g_map[at] = std::move(m);
    if (whole == length) return start;
    at += whole, offset += whole, length -= whole;
    m = Mapping{at + length, prot, flags, file->path, offset, true, false};
  }
  if (file != nullptr && (flags & kMapShared) && file->Handle() && Place(at, length, prot, file, &m)) {
    if (g_verbose) Log("%s is shared at %llx, %llu bytes", file->path.c_str(), at, length);
  } else if (view && !MayReplace(at, at + length, true)) {
    return -kENOMEM;  // (a copy could not make room for the others again)
  } else if (file != nullptr) {
    // A copy, even for the shared mappings that MapShared did not take.
    if ((flags & kMapShared) && (prot & kProtWrite)) Log("shared mapping of %s", file->path.c_str());
    if (!Commit(at, at + length, kProtRead | kProtWrite)) {
      Remove(start, at);
      return -kENOMEM;
    }
    uint8_t* data = reinterpret_cast<uint8_t*>(at);
    uint64_t done = 0;
    while (done < length) {
      int64_t n = file->Read(data + done, std::min<uint64_t>(length - done, 1 << 30), offset + done);
      if (n < 0) {
        Decommit(at, at + length);
        Remove(start, at);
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
  return start;
}

// ---------------------------------------------------------------- fork
// A child of fork lives in the same process of Windows as its parent, at the same addresses,
// so the memory of only one of them is there at a time (thread.cc says whose).  What the others
// have is kept here.  For that Windows makes a second process with the same memory, as fork
// does in Linux: a page is copied only when it is written.  Nothing runs in it; what changed
// since then is read there again.
//
// Shared memory and code are not taken away: they stay where they are for all, and a process
// that does not have them sees that something is there.  But when two processes want the same
// place, they make room, and come back when their process has its turn: code as other private
// memory does, with the list of what was changed in it (patch.cc), and a view of a file is made
// again, since the file keeps what is in it.  (A program that keeps a range for its code before
// it forks gets the same place in it afterwards in both.)  Only shared memory without a file
// of its own cannot make room.
struct MemoryCopy {
  void* snapshot = nullptr;
  HANDLE clone = nullptr;  // that process
  std::map<uint64_t, Mapping> map;
  std::vector<Zone> parts;     // private memory that was there
  std::vector<bool> resident;  // which of its pages were in memory
  std::vector<Zone> changed;   // surely or perhaps, though a page may not look so
  std::vector<Zone> lost;      // another one took it away, or put something else there
  Patches patches;
};
namespace {
std::map<uint32_t, MemoryCopy*> g_copies;  // of those whose memory is away

bool Private(const Mapping& m) { return !m.engine && m.view == 0 && !m.section && !(m.flags & kMapShared); }
bool Moves(const Mapping& m) { return Private(m) && !(m.prot & kProtExec); }
bool MakesRoom(const Mapping& m) { return Private(m) || (m.section && !m.engine); }

// Whether all of start-end is there now as that part of its view.
bool Intact(uint64_t start, uint64_t end, const Mapping& m) {
  while (start < end) {
    const auto it = Find(start);
    if (it == g_map.end() || it->second.section != m.section || it->second.view != m.view) return false;
    start = it->second.end;
  }
  return true;
}

// What Windows says of each page: bit 0 that it is in memory, bit 15 that another process
// has it too.  A page that was written since the snapshot is not shared any more.
constexpr uint64_t kResident = 1, kShared = 1 << 15;
template <typename F>
void ForEachPage(const std::vector<Zone>& parts, F f) {  // f(address, bits)
  struct Page {
    uint64_t address, bits;
  };
  static const auto query = reinterpret_cast<BOOL(WINAPI*)(HANDLE, void*, DWORD)>(
      reinterpret_cast<void*>(GetProcAddress(GetModuleHandleW(L"kernel32.dll"), "K32QueryWorkingSetEx")));
  std::vector<Page> pages;
  const auto ask = [&] {
    if (pages.empty()) return;
    if (!query || !query(GetCurrentProcess(), pages.data(), static_cast<DWORD>(pages.size() * sizeof(Page)))) {
      Die("QueryWorkingSetEx: %lu", GetLastError());
    }
    for (const Page& p : pages) f(p.address, p.bits);
    pages.clear();
  };
  for (const Zone& z : parts) {
    for (uint64_t at = z.start; at < z.end; at += kPage) {
      pages.push_back({at, 0});
      if (pages.size() == 16384) ask();
    }
  }
  ask();
}

// PssCaptureSnapshot and its friends, of processsnapshot.h.
using PssCaptureFn = DWORD(WINAPI*)(HANDLE, DWORD, DWORD, void**);
using PssQueryFn = DWORD(WINAPI*)(void*, int, void*, DWORD);
using PssFreeFn = DWORD(WINAPI*)(HANDLE, void*);
template <typename T>
T Kernel(const char* name) {
  return reinterpret_cast<T>(reinterpret_cast<void*>(GetProcAddress(GetModuleHandleW(L"kernel32.dll"), name)));
}

bool Capture(MemoryCopy* c) {
  static const auto capture = Kernel<PssCaptureFn>("PssCaptureSnapshot");
  static const auto query = Kernel<PssQueryFn>("PssQuerySnapshot");
  constexpr DWORD kVaClone = 1;
  constexpr int kQueryVaClone = 1;
  if (!capture || !query) return false;
  if (DWORD e = capture(GetCurrentProcess(), kVaClone, 0, &c->snapshot)) {
    Log("no fork: PssCaptureSnapshot: %lu", e);
    return false;
  }
  if (DWORD e = query(c->snapshot, kQueryVaClone, &c->clone, sizeof c->clone)) {
    Log("no fork: PssQuerySnapshot: %lu", e);
    return false;
  }
  return true;
}

void DropCopy(MemoryCopy* c) {
  static const auto free = Kernel<PssFreeFn>("PssFreeSnapshot");
  if (c->clone) TerminateProcess(c->clone, 0);
  if (c->snapshot && free) free(GetCurrentProcess(), c->snapshot);
  delete c;
}

// What it had between start and end, and not what is there of another one: f(start, end, mapping) until that returns true.
template <typename F>
bool Had(const MemoryCopy& c, uint64_t start, uint64_t end, F f) {
  auto it = c.map.upper_bound(start);
  if (it != c.map.begin() && std::prev(it)->second.end > start) --it;
  for (; it != c.map.end() && it->first < end; ++it) {
    if (!it->second.foreign && f(std::max(start, it->first), std::min(end, it->second.end), it->second)) return true;
  }
  return false;
}

uint64_t TakenElsewhere(uint64_t start, uint64_t end) {
  uint64_t after = 0;
  for (const auto& [image, c] : g_copies) {
    if (Had(*c, start, end, [&](uint64_t, uint64_t, const Mapping& m) { return after = m.end, true; })) return after;
  }
  return 0;
}

// Before one puts something in the place of memory that another one has too.  What makes no
// room cannot be brought back, so there it may not; nor may such things come where another
// one has something (stays).
bool MayReplace(uint64_t start, uint64_t end, bool stays) {
  for (const auto& [image, c] : g_copies) {
    if (Had(*c, start, end, [&](uint64_t at, uint64_t, const Mapping& m) {
          if (!stays && MakesRoom(m)) return false;
          Log("a process of a fork may not replace %s at %llx", m.name.c_str(), at);
          return true;
        })) {
      return false;
    }
  }
  return true;
}

// It was taken away; those who had something there get it back.
void NoteLost(uint64_t start, uint64_t end) {
  for (const auto& [image, c] : g_copies) {
    Had(*c, start, end, [&](uint64_t a, uint64_t b, const Mapping& m) {
      if (!m.engine) c->lost.push_back({a, b});
      return false;
    });
  }
}

// Its pages may be new ones, which do not look changed.
void NoteChanged(uint64_t start, uint64_t end) {
  for (const auto& [image, c] : g_copies) c->changed.push_back({start, end});
}

// Reads what was in the memory.  Pages that nobody could read are made readable there.
void ReadBefore(const MemoryCopy& c, uint64_t at, uint8_t* to, uint64_t size) {
  SIZE_T n;
  if (ReadProcessMemory(c.clone, Pointer(at), to, size, &n) && n == size) return;
  const DWORD first = GetLastError();
  DWORD before = 0;
  const bool changed = VirtualProtectEx(c.clone, Pointer(at), size, PAGE_READONLY, &before);
  if (changed && ReadProcessMemory(c.clone, Pointer(at), to, size, &n) && n == size) return;
  const DWORD second = GetLastError();
  if (size > kPage) {  // (they differ, or belong to several parts)
    for (uint64_t i = 0; i < size; i += kPage) ReadBefore(c, at + i, to + i, kPage);
    return;
  }
  MEMORY_BASIC_INFORMATION there = {};
  const bool known = VirtualQueryEx(c.clone, Pointer(at), &there, sizeof there) != 0;
  const DWORD third = known ? 0 : GetLastError();
  DWORD code = 0;
  const bool asked = GetExitCodeProcess(c.clone, &code);
  Die("cannot bring back %llx after a fork: read %lu, then %s %lu; the copy (process %lu) %s %lx; state %lx, protection %lx, type %lx, %lu", at,
      first, changed ? "read" : "protect", second, GetProcessId(c.clone), !asked ? "is not known" : code == STILL_ACTIVE ? "is there" : "ended with", code,
      there.State, there.Protect, there.Type, third);
}

std::vector<uint64_t> ChangedPages(const MemoryCopy& c) {
  std::vector<uint64_t> out;
  size_t i = 0;
  ForEachPage(c.parts, [&](uint64_t at, uint64_t bits) {
    const bool was = c.resident[i++];
    // (Not in memory any more: Windows wrote it to the disk meanwhile, perhaps changed.)
    if (bits & kResident ? !(bits & kShared) : was) out.push_back(at);
  });
  return out;
}

void Merge(std::vector<Zone>* zones) {
  std::sort(zones->begin(), zones->end(), [](const Zone& a, const Zone& b) { return a.start < b.start; });
  size_t n = 0;
  for (const Zone& z : *zones) {
    if (n > 0 && z.start <= (*zones)[n - 1].end) {
      (*zones)[n - 1].end = std::max((*zones)[n - 1].end, z.end);
    } else {
      (*zones)[n++] = z;
    }
  }
  zones->resize(n);
}

// The parts of start-end that have nothing in that map.
template <typename F>
void ForEachGap(const std::map<uint64_t, Mapping>& map, uint64_t start, uint64_t end, F f) {
  auto it = map.upper_bound(start);
  if (it != map.begin()) start = std::max(start, std::prev(it)->second.end);
  for (; start < end; ++it) {
    const uint64_t next = it == map.end() ? end : std::min(end, it->first);
    if (start < next) f(start, next);
    if (it == map.end()) return;
    start = std::max(start, it->second.end);
  }
}
}  // namespace

bool KeepMemory(uint32_t image) {
  Lock lock(&g_lock);
  for (const auto& [other, c] : g_copies) {  // the next snapshot shares all pages again
    for (uint64_t at : ChangedPages(*c)) c->changed.push_back({at, at + kPage});
    Merge(&c->changed);
  }
  if (!Settle(0, UINT64_MAX, 0)) return false;  // (what was written into them belongs to the snapshot)
  MemoryCopy* c = new MemoryCopy;
  c->map = g_map;
  c->patches = KeepPatches();
  for (const auto& [start, m] : g_map) {
    if (!Private(m)) continue;
    ForEachPart(start, m.end, [&](uint64_t a, uint64_t b, bool committed) {
      if (committed) c->parts.push_back({a, b});
    });
  }
  ForEachPage(c->parts, [&](uint64_t, uint64_t bits) { c->resident.push_back(bits & kResident); });
  if (!Capture(c)) {
    DropCopy(c);
    return false;
  }
  g_copies[image] = c;
  return true;
}

void BringMemory(uint32_t image) {
  Lock lock(&g_lock);
  const auto found = g_copies.find(image);
  if (found == g_copies.end()) Die("the memory of process %u is not there", image);
  MemoryCopy* c = found->second;
  g_copies.erase(found);
  std::erase_if(c->map, [](const auto& one) { return one.second.foreign; });  // (they may be others by now)
  // What is there and does not belong to it.
  const auto strangers = [&](auto f) {
    for (const auto& [start, m] : g_map) {
      if (m.engine && !m.foreign) continue;
      const uint64_t from = start;
      const Mapping& of = m;
      ForEachGap(c->map, start, m.end, [&](uint64_t a, uint64_t b) { f(a, b, from, of); });
    }
  };
  std::vector<Zone> away = c->lost;
  strangers([&](uint64_t a, uint64_t b, uint64_t, const Mapping& of) {
    if (Moves(of) || TakenElsewhere(a, b) == 0) away.push_back({a, b});
  });
  for (const Zone& z : away) Remove(z.start, z.end);
  std::vector<std::pair<uint64_t, Mapping>> stays;
  strangers([&](uint64_t a, uint64_t b, uint64_t from, const Mapping& of) {
    Mapping other = of;  // (also which view it is a part of, for the time when nobody has it any more)
    other.end = b;
    other.offset += a - from;
    other.name = "[another process]";
    other.file = other.stack = false;
    other.engine = other.foreign = other.committed = true;
    stays.push_back({a, other});
  });

  // Its views that made room for another one, wholly or in part.
  for (auto it = c->map.begin(); it != c->map.end();) {
    if (!it->second.section || it->second.engine) {
      ++it;
      continue;
    }
    const uint64_t start = it->first;
    const Mapping whole = it->second;
    uint64_t end = start;
    auto last = it;
    for (; last != c->map.end() && last->first == end && last->second.section == whole.section && last->second.view == whole.view; ++last) {
      end = last->second.end;
    }
    if (!Intact(start, end, whole)) {
      Remove(start, end);  // (the parts that are there)
      for (auto part = it; part != last; ++part) {
        const uint64_t a = part->first, b = part->second.end;
        MakeRoom(a, b - a);
        if (!PlaceView(a, b, part->second)) Die("cannot place a view at %llx after a fork: %lu", a, GetLastError());
        part->second.view = a;
        SetProt(a, b, part->second.prot);
      }
    }
    it = last;
  }

  constexpr uint64_t kAtOnce = 64 * kPage;
  std::vector<uint8_t> before(kAtOnce);
  const auto bring = [&](uint64_t at, uint64_t end) {
    SetProt(at, end, kProtRead | kProtWrite);
    for (uint64_t n; at < end; at += n) {
      n = std::min(end - at, kAtOnce);
      ReadBefore(*c, at, before.data(), n);
      for (uint64_t i = 0; i < n; i += kPage) {  // (what is the same stays one page for both)
        if (memcmp(Pointer(at + i), before.data() + i, kPage) != 0) memcpy(Pointer(at + i), before.data() + i, kPage);
      }
    }
  };
  for (uint64_t at : ChangedPages(*c)) c->changed.push_back({at, at + kPage});
  c->changed.insert(c->changed.end(), c->lost.begin(), c->lost.end());
  Merge(&c->changed);
  size_t first = 0;  // (both lists are in order)
  for (const Zone& z : c->changed) {
    while (first < c->parts.size() && c->parts[first].end <= z.start) first++;
    for (size_t i = first; i < c->parts.size() && c->parts[i].start < z.end; i++) {
      const uint64_t a = std::max(z.start, c->parts[i].start), b = std::min(z.end, c->parts[i].end);
      if (!Commit(a, b, kProtRead | kProtWrite)) Die("no memory for %llx-%llx after a fork", a, b);
      bring(a, b);
      Had(*c, a, b, [](uint64_t from, uint64_t to, const Mapping& m) { return SetProt(from, to, m.prot), false; });
    }
  }
  std::vector<std::pair<uint64_t, uint64_t>> own;
  for (const auto& [start, m] : c->map) {
    if (!Private(m)) continue;
    if (!own.empty() && own.back().second == start) own.back().second = m.end; else own.push_back({start, m.end});
  }
  BringPatches(c->patches, own);
  // What may be done with it.
  for (const auto& [start, m] : c->map) {
    if (m.engine) continue;
    auto it = Find(start);
    for (it = it == g_map.end() ? g_map.lower_bound(start) : it; it != g_map.end() && it->first < m.end; ++it) {
      if (it->second.prot != m.prot) SetProt(std::max(start, it->first), std::min(m.end, it->second.end), m.prot);
    }
  }
  for (const auto& [start, m] : g_map) {
    if (m.engine && !m.foreign) c->map.emplace(start, m);  // (code of ours, made meanwhile)
  }
  for (const auto& [start, m] : stays) c->map.emplace(start, m);
  g_map.swap(c->map);
  DropCopy(c);
}

int64_t Unmap(uint64_t address, uint64_t size) {
  if ((address & (kPage - 1)) || size == 0) return -kEINVAL;
  Lock lock(&g_lock);
  for (const auto& [image, c] : g_copies) {
    // (Another process has it still.  What makes room is brought back to that one when its turn comes.)
    if (Had(*c, address, address + PageUp(size), [](uint64_t, uint64_t, const Mapping& m) { return !MakesRoom(m); })) return 0;
  }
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
      if (m.view != 0 && !Lent(m) && (((prot & kProtExec) && !m.view_executable) || ((prot & kProtWrite) && !m.view_writable))) {
        return -kEACCES;
      }
      at = m.end;
    }
    if (!Settle(address, end, prot)) return -kENOMEM;
    if ((prot & (kProtWrite | kProtExec)) && !Own(address, end)) return -kENOMEM;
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
        const bool before = Usable(part.start - kAround, kAround, kProtRead), after = Usable(part.end, 16, kProtRead);
        const uint8_t* last = data + (part.end - part.start);
        PatchCode(data, part.end - part.start, {.gs = !ArtHasGs()}, before ? data - kAround : data, after ? last + 16 : last);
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
  NoteChanged(address, end);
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
  if (!MayReplace(old, old + old_size) || (fixed && !MayReplace(to, to + new_size))) return -kENOMEM;
  if ((fixed || new_size > old_size) && Lent(it->second)) {  // (what moves or grows is a copy)
    if (!Own(old, old + old_size)) return -kENOMEM;
    it = Find(old);
  }
  // Linux puts the pages in the place of others in one step.  Android's linker counts on it: so it changes the table
  // of the calls that are allowed (linker_cfi.cpp), while other threads look into it.
  bool over = false;
  if (!fixed) {
    if (new_size <= old_size) {
      if (new_size < old_size) Remove(old + new_size, old + old_size);
      return old;
    }
    if (it->second.view != 0) return -kENOMEM;
    if (it->second.end == old + old_size && ZoneOf(old, old + new_size) &&
        IsFree(old + old_size, old + new_size) && TakenElsewhere(old + old_size, old + new_size) == 0) {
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
    over = AllThere(to, to + new_size);
    if (!over) {
      Remove(to, to + new_size);
    } else {
      NoteLost(to, to + new_size);
      Split(to);
      Split(to + new_size);
      bool code = false;
      for (it = g_map.lower_bound(to); it != g_map.end() && it->first < to + new_size; it = g_map.erase(it)) {
        code |= (it->second.prot & kProtExec) != 0;
      }
      if (code) ForgetPatches(to, to + new_size, true);
      SetProt(to, to + new_size, kProtRead | kProtWrite);
    }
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
      if (!committed) {
        if (over) Overwrite(a - old + to, 0, b - a);
        return;
      }
      DWORD before;
      VirtualProtect(reinterpret_cast<void*>(a), b - a, PAGE_READWRITE, &before);
      if (over) {
        Overwrite(a - old + to, a, b - a);
        return;
      }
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
    if (over) {
      Overwrite(to + copied, 0, new_size - copied);
      SetProt(to + copied, rest.end, rest.prot);
    }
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
    return info.Protect == WindowsProt(it->second.prot) || (it->second.copies && info.Protect == PAGE_WRITECOPY);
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

// Shared mappings of files, as far as they are writable and between the two.  They are written without our lock: that
// takes as long as the disk wants.  (Where one was removed meanwhile, Windows finds nothing to write, and it had
// gone to Windows' cache of the file with that.)
struct Changed {
  uint64_t start, end;
  std::string name;
};
static std::vector<Changed> Changes(uint64_t start, uint64_t end, uint64_t identity) {
  std::vector<Changed> all;
  Lock lock(&g_lock);
  for (const auto& [at, m] : g_map) {
    if (!m.file || m.view == 0 || !(m.flags & kMapShared) || m.foreign || m.end <= start || at >= end) continue;
    if (identity == 0 ? m.identity != 0 : m.identity == identity) all.push_back({std::max(at, start), std::min(m.end, end), m.name});
  }
  return all;
}

void FlushViews(HANDLE file) {
  BY_HANDLE_FILE_INFORMATION about;
  if (!GetFileInformationByHandle(file, &about)) return;
  const uint64_t identity = (static_cast<uint64_t>(about.nFileIndexHigh) << 32 | about.nFileIndexLow) ^
                            static_cast<uint64_t>(about.dwVolumeSerialNumber) << 20;
  for (const Changed& c : Changes(0, UINT64_MAX, identity)) FlushViewOfFile(Pointer(c.start), c.end - c.start);
}

int64_t SyncMemory(uint64_t address, uint64_t size, int flags) {
  constexpr int kAsync = 1, kInvalidate = 2, kSync = 4;
  if ((address & (kPage - 1)) || (flags & ~(kAsync | kInvalidate | kSync)) || (flags & kAsync && flags & kSync)) return -kEINVAL;
  if (!IsMapped(address, size)) return -kENOMEM;  // (ART looks for free places this way, with no flags)
  if (!(flags & kSync)) return 0;
  std::string last;
  for (const Changed& c : Changes(address, address + PageUp(size), 0)) {
    if (!FlushViewOfFile(Pointer(c.start), c.end - c.start) && GetLastError() != ERROR_INVALID_ADDRESS) return -kEIO;
    if (c.name == last) continue;
    last = c.name;
    FileRef file;
    const int64_t e = OpenPath(-100, c.name, 0, 0, &file);
    if (e == -kENOENT) continue;  // it was deleted, and nobody opens it again
    if (e) return e;
    if (const int64_t s = file->Sync()) return s;
  }
  return 0;
}

bool IsProgram(uint64_t address) {
  Lock lock(&g_lock);
  const auto it = Find(address);
  return it != g_map.end() && !it->second.engine;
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

// The same address is another word in each process that lives here.
uint64_t PrivateKey(uint64_t address) {
  const Thread* t = CurrentThread();
  return address | static_cast<uint64_t>(t ? t->image & 0x7FFF : 0) << 48;
}

// A word in a shared file has many addresses, and one key.
uint64_t SharedKey(uint64_t address) {
  Lock lock(&g_lock);
  auto it = Find(address);
  if (it == g_map.end() || (it->second.identity == 0 && !(it->second.flags & kMapShared))) return PrivateKey(address);
  if (it->second.identity == 0) return address;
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
