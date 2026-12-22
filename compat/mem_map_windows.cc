// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// mmap, munmap, mprotect and msync for ART on Windows. Used instead of ART's own
// mem_map_windows.cc, which has no anonymous memory, never unmaps, and returns
// the wrong address for file offsets that are not a multiple of 64 KiB.
//
// Not supported yet, and refused with EINVAL: files mapped with MAP_FIXED or
// PROT_EXEC, and shared anonymous memory.

#include "base/mem_map.h"

#include <errno.h>
#include <io.h>
#include <windows.h>

#include <algorithm>
#include <mutex>

#ifdef ERROR
#undef ERROR
#endif

#include "base/mman.h"

namespace art {
namespace {

size_t g_page_size;
size_t g_granularity;

// Makes the steps of replacing or releasing part of an allocation one unit.
std::mutex& MapLock() {
  static std::mutex* lock = new std::mutex;
  return *lock;
}

uintptr_t Down(uintptr_t value, size_t unit) { return value & ~(uintptr_t{unit} - 1); }
uintptr_t Up(uintptr_t value, size_t unit) { return Down(value + unit - 1, unit); }

void* Fail(int error) {
  errno = error;
  return MAP_FAILED;
}

int ErrnoFromLastError() {
  switch (GetLastError()) {
    case ERROR_NOT_ENOUGH_MEMORY:
    case ERROR_COMMITMENT_LIMIT:
      return ENOMEM;
    case ERROR_ACCESS_DENIED:
      return EACCES;
    default:
      return EINVAL;
  }
}

DWORD AnonymousProtection(int prot) {
  if ((prot & PROT_EXEC) != 0) {
    if ((prot & PROT_WRITE) != 0) return PAGE_EXECUTE_READWRITE;
    return (prot & PROT_READ) != 0 ? PAGE_EXECUTE_READ : PAGE_EXECUTE;
  }
  if ((prot & PROT_WRITE) != 0) return PAGE_READWRITE;
  return (prot & PROT_READ) != 0 ? PAGE_READONLY : PAGE_NOACCESS;
}

// Calls visit(info) for each run of pages of the allocation at base, until it
// returns false. Returns the end of the last run visited.
template <typename Visitor>
uintptr_t VisitAllocation(void* base, Visitor visit) {
  uintptr_t at = reinterpret_cast<uintptr_t>(base);
  MEMORY_BASIC_INFORMATION info;
  while (VirtualQuery(reinterpret_cast<void*>(at), &info, sizeof(info)) != 0 &&
         info.State != MEM_FREE && info.AllocationBase == base) {
    at = reinterpret_cast<uintptr_t>(info.BaseAddress) + info.RegionSize;
    if (!visit(info)) break;
  }
  return at;
}

uintptr_t AllocationEnd(void* base) {
  return VisitAllocation(base, [](const MEMORY_BASIC_INFORMATION&) { return true; });
}

void* MapAnonymousPages(void* start, size_t length, int prot, bool fixed) {
  const DWORD protection = AnonymousProtection(prot);
  if (start != nullptr) {
    std::lock_guard<std::mutex> lock(MapLock());
    MEMORY_BASIC_INFORMATION info;
    if (VirtualQuery(start, &info, sizeof(info)) == 0) {
      if (fixed) return Fail(ENOMEM);
    } else if (info.State == MEM_FREE) {
      // VirtualAlloc would round an unaligned address down, so skip it.
      if (Down(reinterpret_cast<uintptr_t>(start), g_granularity) ==
          reinterpret_cast<uintptr_t>(start)) {
        void* result = VirtualAlloc(start, length, MEM_RESERVE | MEM_COMMIT, protection);
        if (result != nullptr) return result;
      }
      if (fixed) return Fail(EINVAL);
    } else if (fixed) {
      // Replace pages inside an existing allocation. Decommitting first is
      // what makes the new pages read as zero.
      if (info.Type != MEM_PRIVATE ||
          reinterpret_cast<uintptr_t>(start) + length > AllocationEnd(info.AllocationBase)) {
        return Fail(EINVAL);
      }
      if (!VirtualFree(start, length, MEM_DECOMMIT)) return Fail(ErrnoFromLastError());
      void* result = VirtualAlloc(start, length, MEM_COMMIT, protection);
      return result != nullptr ? result : Fail(ErrnoFromLastError());
    }
  }
  // Without MAP_FIXED the address is only a hint, as on Linux.
  void* result = VirtualAlloc(nullptr, length, MEM_RESERVE | MEM_COMMIT, protection);
  return result != nullptr ? result : Fail(ErrnoFromLastError());
}

void* MapFilePages(size_t length, int prot, int flags, int fd, uint64_t offset) {
  const bool shared = (flags & MAP_SHARED) != 0;
  if (shared == ((flags & MAP_PRIVATE) != 0) || (prot & PROT_EXEC) != 0 ||
      (prot & PROT_READ) == 0) {
    return Fail(EINVAL);
  }
  DWORD protection = PAGE_READONLY;
  DWORD access = FILE_MAP_READ;
  if ((prot & PROT_WRITE) != 0) {
    protection = shared ? PAGE_READWRITE : PAGE_WRITECOPY;
    access = shared ? FILE_MAP_READ | FILE_MAP_WRITE : FILE_MAP_COPY;
  }

  HANDLE file = reinterpret_cast<HANDLE>(_get_osfhandle(fd));
  if (file == INVALID_HANDLE_VALUE) return Fail(EBADF);
  LARGE_INTEGER file_size;
  if (!GetFileSizeEx(file, &file_size)) return Fail(EBADF);
  const uint64_t size = static_cast<uint64_t>(file_size.QuadPart);
  if (offset >= size) return Fail(EINVAL);

  // A view must start at a multiple of the allocation granularity (64 KiB),
  // while callers only align to a page. It also cannot go past the file's end;
  // the rest of the last page reads as zero, as on Linux.
  const size_t padding = static_cast<size_t>(offset % g_granularity);
  const uint64_t view_offset = offset - padding;
  const size_t view_length =
      static_cast<size_t>(std::min<uint64_t>(uint64_t{length} + padding, size - view_offset));

  HANDLE mapping = CreateFileMappingW(file, nullptr, protection, 0, 0, nullptr);
  if (mapping == nullptr) return Fail(ErrnoFromLastError());
  void* view = MapViewOfFile(mapping, access, static_cast<DWORD>(view_offset >> 32),
                             static_cast<DWORD>(view_offset), view_length);
  const int error = view == nullptr ? ErrnoFromLastError() : 0;
  CloseHandle(mapping);  // The view keeps the mapping alive.
  if (view == nullptr) return Fail(error);
  return static_cast<char*>(view) + padding;
}

bool UnmapPrivate(void* base, uintptr_t begin, uintptr_t end) {
  if (!VirtualFree(reinterpret_cast<void*>(begin), end - begin, MEM_DECOMMIT)) return false;
  // Windows frees addresses only for a whole allocation, so do that once no
  // page of it is in use.
  bool in_use = false;
  VisitAllocation(base, [&](const MEMORY_BASIC_INFORMATION& info) {
    in_use = info.State == MEM_COMMIT;
    return !in_use;
  });
  return in_use || VirtualFree(base, 0, MEM_RELEASE);
}

}  // namespace

void MemMap::TargetMMapInit() {
  SYSTEM_INFO info;
  GetSystemInfo(&info);
  g_page_size = info.dwPageSize;
  g_granularity = info.dwAllocationGranularity;
}

void* MemMap::TargetMMap(void* start, size_t len, int prot, int flags, int fd, off_t fd_off) {
  const bool fixed = (flags & MAP_FIXED) != 0;
  if (len == 0 || Up(len, g_page_size) < len || fd_off < 0 ||
      Down(static_cast<uintptr_t>(fd_off), g_page_size) != static_cast<uintptr_t>(fd_off) ||
      (fixed && Down(reinterpret_cast<uintptr_t>(start), g_page_size) !=
                    reinterpret_cast<uintptr_t>(start))) {
    return Fail(EINVAL);
  }
  if ((flags & MAP_ANONYMOUS) != 0) {
    if ((flags & MAP_PRIVATE) == 0) return Fail(EINVAL);
    return MapAnonymousPages(start, Up(len, g_page_size), prot, fixed);
  }
  if (fixed) return Fail(EINVAL);
  return MapFilePages(len, prot, flags, fd, static_cast<uint64_t>(fd_off));
}

int MemMap::TargetMUnmap(void* start, size_t len) {
  uintptr_t at = reinterpret_cast<uintptr_t>(start);
  if (len == 0 || Down(at, g_page_size) != at) {
    errno = EINVAL;
    return -1;
  }
  const uintptr_t end = Up(at + len, g_page_size);
  std::lock_guard<std::mutex> lock(MapLock());
  while (at < end) {
    MEMORY_BASIC_INFORMATION info;
    if (VirtualQuery(reinterpret_cast<void*>(at), &info, sizeof(info)) == 0) {
      errno = EINVAL;
      return -1;
    }
    if (info.State == MEM_FREE) {  // Not an error on Linux either.
      at = reinterpret_cast<uintptr_t>(info.BaseAddress) + info.RegionSize;
      continue;
    }
    void* base = info.AllocationBase;
    const uintptr_t allocation_end = AllocationEnd(base);
    const uintptr_t part_end = std::min(end, allocation_end);
    if (info.Type == MEM_PRIVATE) {
      if (!UnmapPrivate(base, at, part_end)) {
        errno = ErrnoFromLastError();
        return -1;
      }
    } else if (at - reinterpret_cast<uintptr_t>(base) < g_granularity &&
               part_end == allocation_end) {
      if (!UnmapViewOfFile(base)) {
        errno = ErrnoFromLastError();
        return -1;
      }
    }
    // Windows cannot unmap part of a file view, so such a part stays mapped.
    at = part_end;
  }
  return 0;
}

int MemMap::TargetMProtect(void* start, size_t len, int prot) {
  uintptr_t at = reinterpret_cast<uintptr_t>(start);
  if (Down(at, g_page_size) != at) {
    errno = EINVAL;
    return -1;
  }
  const uintptr_t end = Up(at + len, g_page_size);
  std::lock_guard<std::mutex> lock(MapLock());
  while (at < end) {
    MEMORY_BASIC_INFORMATION info;
    if (VirtualQuery(reinterpret_cast<void*>(at), &info, sizeof(info)) == 0 ||
        info.State != MEM_COMMIT) {
      errno = ENOMEM;
      return -1;
    }
    DWORD protection = AnonymousProtection(prot);
    // A private file view stays private: its pages are copied when written.
    if (info.Type == MEM_MAPPED && info.AllocationProtect == PAGE_WRITECOPY &&
        protection == PAGE_READWRITE) {
      protection = PAGE_WRITECOPY;
    }
    const uintptr_t part_end =
        std::min(end, reinterpret_cast<uintptr_t>(info.BaseAddress) + info.RegionSize);
    DWORD old_protection;
    if (!VirtualProtect(reinterpret_cast<void*>(at), part_end - at, protection,
                        &old_protection)) {
      errno = EACCES;
      return -1;
    }
    at = part_end;
  }
  return 0;
}

int MemMap::TargetMSync(void* start, size_t len) {
  MEMORY_BASIC_INFORMATION info;
  if (VirtualQuery(start, &info, sizeof(info)) == 0 || info.State != MEM_COMMIT) {
    errno = ENOMEM;
    return -1;
  }
  if (info.Type == MEM_MAPPED && !FlushViewOfFile(start, len)) {
    errno = EIO;
    return -1;
  }
  return 0;
}

}  // namespace art
