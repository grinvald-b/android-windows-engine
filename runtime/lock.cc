// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Locks on files, which databases use to share a file between processes.  On
// Linux they only stop who asks; Windows' own also stop reading and writing.  So
// they are put on bytes far after the end of any file.

#include <algorithm>
#include <map>

#include "engine.h"

struct FileLocks {
  struct Range {
    uint64_t start, end;  // the first byte after it
    bool exclusive;
  };
  HANDLE handle = nullptr;
  std::vector<Range> held;
  ~FileLocks() {
    if (handle != nullptr) CloseHandle(handle);  // its locks end with it
  }
};

namespace {

constexpr uint64_t kRanges = 1ull << 61, kAll = 1ull << 61;  // where they are, and how many bytes can have one
constexpr uint64_t kWhole = 1ull << 62;                      // the byte that flock takes
using Range = FileLocks::Range;
using Id = std::pair<uint64_t, uint64_t>;

SRWLOCK g_lock = SRWLOCK_INIT;
std::map<Id, std::unique_ptr<FileLocks>> g_files;  // those of the whole process

bool Take(HANDLE h, uint64_t at, uint64_t size, bool exclusive) {
  OVERLAPPED o = {};
  o.Offset = static_cast<DWORD>(at);
  o.OffsetHigh = static_cast<DWORD>(at >> 32);
  return LockFileEx(h, LOCKFILE_FAIL_IMMEDIATELY | (exclusive ? LOCKFILE_EXCLUSIVE_LOCK : 0), 0,
                    static_cast<DWORD>(size), static_cast<DWORD>(size >> 32), &o);
}

void Leave(HANDLE h, uint64_t at, uint64_t size) {
  OVERLAPPED o = {};
  o.Offset = static_cast<DWORD>(at);
  o.OffsetHigh = static_cast<DWORD>(at >> 32);
  UnlockFileEx(h, 0, static_cast<DWORD>(size), static_cast<DWORD>(size >> 32), &o);
}

bool Take(FileLocks& l, const Range& r) {
  if (r.start >= r.end) return true;
  if (!Take(l.handle, kRanges + r.start, r.end - r.start, r.exclusive)) return false;
  l.held.push_back(r);
  return true;
}

// kind: 0 to read, 1 to write, 2 none.
bool Change(FileLocks& l, uint64_t start, uint64_t end, int kind) {
  std::vector<Range> before;
  for (const Range& r : l.held) {
    if (r.start >= end || r.end <= start) continue;
    if (kind != 2 && r.start <= start && r.end >= end && r.exclusive == (kind == 1)) return true;
    before.push_back(r);
  }
  // Less than it had: at no moment without one.  (Windows ends the exclusive lock first.)
  if (kind == 0 && before.size() == 1 && before[0].start == start && before[0].end == end) {
    if (!Take(l.handle, kRanges + start, end - start, false)) return false;
    Leave(l.handle, kRanges + start, end - start);
    for (Range& r : l.held) {
      if (r.start == start && r.end == end) r.exclusive = false;
    }
    return true;
  }
  for (const Range& r : before) {
    Leave(l.handle, kRanges + r.start, r.end - r.start);
    l.held.erase(std::find_if(l.held.begin(), l.held.end(),
                              [&r](const Range& h) { return h.start == r.start && h.end == r.end; }));
  }
  const bool done = kind == 2 || Take(l, {start, end, kind == 1});
  for (const Range& r : before) {
    if (!done) {
      Take(l, r);
      continue;
    }
    if (r.start < start) Take(l, {r.start, start, r.exclusive});
    if (r.end > end) Take(l, {end, r.end, r.exclusive});
  }
  return done;
}

// What somebody else has there: 0, 1 or 2 as above.
int Others(FileLocks& l, uint64_t start, uint64_t end, bool exclusive) {
  std::vector<Range> own;
  for (const Range& r : l.held) {
    if (r.start < end && r.end > start) own.push_back(r);
  }
  std::sort(own.begin(), own.end(), [](const Range& a, const Range& b) { return a.start < b.start; });
  own.push_back({end, end, false});
  for (const Range& r : own) {
    if (start < r.start) {
      const uint64_t at = kRanges + start, size = r.start - start;
      if (!Take(l.handle, at, size, exclusive)) {
        if (!exclusive || !Take(l.handle, at, size, false)) return 1;
        Leave(l.handle, at, size);
        return 0;
      }
      Leave(l.handle, at, size);
    }
    start = std::max(start, r.end);
  }
  return 2;
}

bool Identify(HANDLE h, Id* id) {
  BY_HANDLE_FILE_INFORMATION i;
  if (!GetFileInformationByHandle(h, &i)) return false;
  *id = {i.dwVolumeSerialNumber, static_cast<uint64_t>(i.nFileIndexHigh) << 32 | i.nFileIndexLow};
  return true;
}

// Tries until it has it or a signal comes.
template <typename Try>
int64_t Until(bool wait, Try&& once) {
  Thread* t = CurrentThread();
  for (DWORD pause = 1;; pause = std::min<DWORD>(pause * 2, 20)) {
    {
      Lock lock(&g_lock);
      if (once()) return 0;
    }
    if (!wait) return -kEAGAIN;
    if (t->pending & ~t->signal_mask) return -kEINTR;
    Sleep(pause);
  }
}

}  // namespace

int64_t LockRange(File* file, int command, uint64_t argument) {
  struct Wanted {
    int16_t kind, from;
    int64_t start, length;
    int32_t process;
  } w;
  static_assert(sizeof w == 32);
  if (!ReadGuest(argument, &w)) return -kEFAULT;
  if (w.kind < 0 || w.kind > 2 || w.from < 0 || w.from > 2) return -kEINVAL;
  const bool asks = command == 5 || command == 36, own = command >= 36;  // F_OFD_*: of this open file
  if (w.from == 1) w.start += file->Seek(0, 1);
  if (w.from == 2) {
    Stat s;
    if (int64_t e = file->GetStat(&s)) return e;
    w.start += s.size;
  }
  if (w.length < 0) {
    w.start += w.length;
    w.length = -w.length;
  }
  if (w.start < 0) return -kEINVAL;
  const uint64_t start = std::min<uint64_t>(w.start, kAll - 1);
  const uint64_t end = w.length == 0 ? kAll : std::min<uint64_t>(start + w.length, kAll);
  Id id;
  if (file->Handle() == nullptr || !Identify(file->Handle(), &id)) {  // of this process only
    w.kind = 2;
    return !asks || WriteGuest(argument, w) ? 0 : -kEFAULT;
  }
  FileLocks* locks;
  {
    Lock lock(&g_lock);
    std::unique_ptr<FileLocks>* place = nullptr;
    if (!own) place = &g_files[id];
    if (own ? file->locks == nullptr : *place == nullptr) {
      HANDLE h = ReOpenFile(file->Handle(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, 0);
      if (h == INVALID_HANDLE_VALUE) {
        if (g_verbose) Log("no locks on %s: error %lu", file->path.c_str(), GetLastError());
        if (!own) g_files.erase(id);
        return -37;  // ENOLCK
      }
      auto made = std::make_unique<FileLocks>();
      made->handle = h;
      if (own) {
        file->locks = std::move(made);
      } else {
        *place = std::move(made);
      }
    }
    locks = own ? file->locks.get() : place->get();
    if (!own) file->locked = true;
    if (asks) {
      w.kind = static_cast<int16_t>(Others(*locks, start, end, w.kind == 1));
      w.process = w.kind == 2 ? 0 : own ? -1 : 1;
      return WriteGuest(argument, w) ? 0 : -kEFAULT;
    }
  }
  return Until(command == 7 || command == 38, [&] {
    // (Another thread may have closed the file while this one waited.)
    if (!own) {
      auto it = g_files.find(id);
      if (it == g_files.end()) return true;
      locks = it->second.get();
    }
    return Change(*locks, start, end, w.kind);
  });
}

int64_t LockWhole(File* file, int operation) {
  const int kind = operation & ~4;
  if (kind != 1 && kind != 2 && kind != 8) return -kEINVAL;
  HANDLE h = file->Handle();
  if (h == nullptr) return 0;
  {
    Lock lock(&g_lock);
    if (file->whole == kind) return 0;
    if (file->whole != 0) Leave(h, kWhole, 1);
    file->whole = 0;
  }
  if (kind == 8) return 0;
  return Until(!(operation & 4), [&] {
    if (!Take(h, kWhole, 1, kind == 2)) return false;
    file->whole = kind;
    return true;
  });
}

// As Linux has it: whoever closes the file once ends all locks of the process on it.
void EndLocks(File* file) {
  Id id;
  if (!file->locked || !Identify(file->Handle(), &id)) return;
  Lock lock(&g_lock);
  g_files.erase(id);
}

File::File() {}
File::~File() {}
