// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The Linux system calls (x86-64 numbers).  A call that is not here returns
// ENOSYS, as an older kernel would, and is reported once.

#include <stdio.h>
#include <string.h>

#include <algorithm>

#include "engine.h"

#include <psapi.h>

extern "C" BOOLEAN NTAPI SystemFunction036(PVOID, ULONG);  // RtlGenRandom

namespace {
struct Worked {
  uint64_t in_program = 0, in_system = 0;  // in 100 ns
};

// How long a thread of ours (0: this one) worked, or the whole program.
bool WorkOf(bool thread, int tid, Worked* out) {
  FILETIME began, ended, kernel, user;
  bool known = false;
  if (!thread) {
    known = GetProcessTimes(GetCurrentProcess(), &began, &ended, &kernel, &user);
  } else if (tid == 0) {
    known = GetThreadTimes(GetCurrentThread(), &began, &ended, &kernel, &user);
  } else if (const Thread* of = FindThread(tid)) {
    if (const HANDLE h = OpenThread(THREAD_QUERY_LIMITED_INFORMATION, FALSE, of->host)) {
      known = GetThreadTimes(h, &began, &ended, &kernel, &user);
      CloseHandle(h);
    }
  }
  if (!known) return false;
  out->in_program = static_cast<uint64_t>(user.dwHighDateTime) << 32 | user.dwLowDateTime;
  out->in_system = static_cast<uint64_t>(kernel.dwHighDateTime) << 32 | kernel.dwLowDateTime;
  return true;
}

// Linux writes in the number of a clock whose work it tells: ~who << 3, 4 if that is one thread, and the kind.
bool WorkClock(int clock, Worked* out) {
  if (clock == 2 || clock == 3) return WorkOf(clock == 3, 0, out);
  const int who = ~(clock >> 3);
  if (clock >= 0 || (clock & 3) == 3) return false;
  if (clock & 4) return WorkOf(true, who, out);
  return (who == 0 || who == ProcessOf(CurrentThread())) && WorkOf(false, 0, out);
}

// The resources that a program (0), its ended children (-1) or this thread (1) used.
int64_t Resources(int who, uint64_t to) {
  if (who < -1 || who > 1) return -kEINVAL;
  uint64_t out[18] = {};
  Worked work;
  if (who >= 0 && !WorkOf(who == 1, 0, &work)) return -kEINVAL;  // (of children nobody keeps count here)
  out[0] = work.in_program / 10000000;
  out[1] = work.in_program % 10000000 / 10;
  out[2] = work.in_system / 10000000;
  out[3] = work.in_system % 10000000 / 10;
  PROCESS_MEMORY_COUNTERS memory = {};
  if (who >= 0 && K32GetProcessMemoryInfo(GetCurrentProcess(), &memory, sizeof memory)) {
    out[4] = memory.PeakWorkingSetSize / 1024;
    if (who == 0) out[8] = memory.PageFaultCount;
  }
  return WriteGuest(to, out) ? 0 : -kEFAULT;
}

int64_t Ticks(uint64_t to) {  // of 10 ms
  Worked work;
  WorkOf(false, 0, &work);
  const uint64_t out[4] = {work.in_program / 100000, work.in_system / 100000, 0, 0};
  if (to != 0 && !WriteGuest(to, out)) return -kEFAULT;
  return static_cast<int64_t>(Nanoseconds(1) / 10000000);
}
}  // namespace

uint64_t Nanoseconds(int clock) {
  if (clock == 0 || clock == 5 || clock == 11) {  // REALTIME, _COARSE, TAI
    FILETIME t;
    GetSystemTimePreciseAsFileTime(&t);
    const uint64_t v = static_cast<uint64_t>(t.dwHighDateTime) << 32 | t.dwLowDateTime;
    return (v - 116444736000000000ull) * 100;
  }
  if (clock == 2 || clock == 3 || clock < 0) {  // CPU time of the process, of a thread
    Worked work;
    WorkClock(clock, &work);
    return (work.in_program + work.in_system) * 100;
  }
  static const uint64_t frequency = [] {
    LARGE_INTEGER f;
    QueryPerformanceFrequency(&f);
    return static_cast<uint64_t>(f.QuadPart);
  }();
  LARGE_INTEGER now;
  QueryPerformanceCounter(&now);
  const uint64_t n = now.QuadPart;
  return n / frequency * 1000000000 + n % frequency * 1000000000 / frequency;
}

uint32_t g_user = 0, g_saved_user = 0, g_group = 0;
uint32_t ActsAs(const Thread* t) { return t->acts_as ? t->acts_as - 1 : g_user; }

namespace {

enum { kSealSeal = 1, kSealShrink = 2, kSealGrow = 4, kSealWrite = 8 | 16 };

struct Iov {
  uint64_t base, size;
};

int64_t Transfer(int fd, uint64_t data, uint64_t size, int64_t offset, bool write) {
  FileRef f = GetFile(fd);
  if (f == nullptr) return -kEBADF;
  if (!Usable(data, size, write ? kProtRead : kProtWrite)) return -kEFAULT;
  void* p = reinterpret_cast<void*>(data);
  if (write && (f->seals & kSealWrite)) return -kEPERM;
  return write ? f->Write(p, size, offset) : f->Read(p, size, offset);
}

int64_t TransferV(int fd, uint64_t list, uint64_t count, int64_t offset, bool write) {
  if (count > 1024) return -kEINVAL;
  if (!Usable(list, count * sizeof(Iov), kProtRead)) return -kEFAULT;
  const Iov* v = reinterpret_cast<const Iov*>(list);
  if (write) {  // in one piece, which a log message needs
    std::string all;
    for (uint64_t i = 0; i < count; i++) {
      if (!Usable(v[i].base, v[i].size, kProtRead)) return -kEFAULT;
      all.append(reinterpret_cast<const char*>(v[i].base), v[i].size);
    }
    FileRef f = GetFile(fd);
    if (f && (f->seals & kSealWrite)) return -kEPERM;
    return f ? f->Write(all.data(), all.size(), offset) : -kEBADF;
  }
  int64_t done = 0;
  for (uint64_t i = 0; i < count; i++) {
    if (v[i].size == 0) continue;
    const int64_t n =
        Transfer(fd, v[i].base, v[i].size, offset < 0 ? offset : offset + done, false);
    if (n < 0) return done ? done : n;
    done += n;
    if (n < static_cast<int64_t>(v[i].size)) break;
  }
  return done;
}

// process_vm_readv and _writev within the program: a copy that ends at memory which is not there, instead of a signal.
int64_t CopyWithin(uint64_t here, uint64_t here_count, uint64_t there, uint64_t there_count, bool write) {
  if (here_count > 1024 || there_count > 1024) return -kEINVAL;
  if (!Usable(here, here_count * sizeof(Iov), kProtRead) || !Usable(there, there_count * sizeof(Iov), kProtRead)) return -kEFAULT;
  const std::vector<Iov> mine(reinterpret_cast<const Iov*>(here), reinterpret_cast<const Iov*>(here) + here_count);
  const std::vector<Iov> other(reinterpret_cast<const Iov*>(there), reinterpret_cast<const Iov*>(there) + there_count);
  uint64_t done = 0, i = 0, at = 0;
  for (const Iov& o : other) {
    for (uint64_t from = 0; from < o.size;) {
      while (i < mine.size() && at == mine[i].size) i++, at = 0;
      if (i == mine.size()) return static_cast<int64_t>(done);
      const uint64_t theirs = o.base + from, ours = mine[i].base + at;
      // (never over the end of a page: up to there all is copied)
      const uint64_t n = std::min({o.size - from, mine[i].size - at, 4096 - theirs % 4096, 4096 - ours % 4096});
      if (!Usable(theirs, n, write ? kProtWrite : kProtRead) || !Usable(ours, n, write ? kProtRead : kProtWrite)) {
        return done ? static_cast<int64_t>(done) : -kEFAULT;
      }
      memcpy(reinterpret_cast<void*>(write ? theirs : ours), reinterpret_cast<const void*>(write ? ours : theirs), n);
      done += n, from += n, at += n;
    }
  }
  return static_cast<int64_t>(done);
}

int64_t Resize(File* file, uint64_t size) {
  if (file->seals & (kSealShrink | kSealGrow)) {
    Stat s;
    if (int64_t e = StatFile(&*file, &s)) return e;
    if (file->seals & (size < static_cast<uint64_t>(s.size) ? kSealShrink : size > static_cast<uint64_t>(s.size) ? kSealGrow : 0)) return -kEPERM;
  }
  return file->Truncate(size);
}

int64_t Fcntl(int fd, int command, uint64_t argument) {
  FileRef f = GetFile(fd);
  if (f == nullptr) return -kEBADF;
  switch (command) {
    case 0: return AddFile(f, false, static_cast<int>(argument));
    case 1030: return AddFile(f, true, static_cast<int>(argument));
    case 1: return GetFdFlags(fd);
    case 2: SetFdFlags(fd, static_cast<int>(argument)); return 0;
    case 3: return f->flags;
    case 4: f->flags = (f->flags & ~06000) | (argument & 06000); return 0;
    case 5: case 6: case 7: case 36: case 37: case 38: return LockRange(f.get(), command, argument);
    case 1033:  // F_ADD_SEALS
      if (f->path.compare(0, 7, "/memfd:") != 0) return -kEINVAL;
      if (f->seals & kSealSeal) return -kEPERM;
      f->seals |= argument & 31;
      return 0;
    case 1034: return f->path.compare(0, 7, "/memfd:") == 0 ? f->seals : -kEINVAL;
    case 1031: return argument;                                   // size of a pipe
    case 1032: return 65536;
    default: return -kEINVAL;
  }
}

// utimensat and its older kinds.  size: of the part after the seconds, in nanoseconds.
int64_t ChangeTimes(int dir, uint64_t name, uint64_t at, int unit, bool follow) {
  int64_t times[4] = {0, (1 << 30) - 1, 0, (1 << 30) - 1};
  std::string path;
  if (at != 0) {
    if (!ReadGuest(at, &times)) return -kEFAULT;
    if (unit != 1) times[1] *= unit, times[3] *= unit;
  }
  if (name != 0) return ReadString(name, &path) ? SetTimes(dir, path, follow, times) : -kEFAULT;
  FileRef f = GetFile(dir);
  if (f == nullptr) return -kEBADF;
  return f->path[0] == '/' ? SetTimes(-100, f->path, true, times) : 0;
}

int64_t Sleep(Thread* t, uint64_t deadline) {
  for (;;) {
    const uint64_t now = Nanoseconds(1);
    if (now >= deadline) return 0;
    if (t->pending & ~t->signal_mask) return -kEINTR;
    Waits waits;
    WaitUntil(t->event, deadline);
  }
}

int64_t Nanosleep(Thread* t, int clock, bool absolute, uint64_t request) {
  int64_t ts[2];
  if (!ReadGuest(request, &ts)) return -kEFAULT;
  if (ts[0] < 0 || ts[1] < 0 || ts[1] >= 1000000000) return -kEINVAL;
  uint64_t ns = std::min<uint64_t>(ts[0], 4000000000) * 1000000000 + ts[1];
  if (absolute) {
    const uint64_t now = Nanoseconds(clock);
    ns = ns > now ? ns - now : 0;
  }
  return Sleep(t, Nanoseconds(1) + ns);
}

int64_t Poll(Thread* t, uint64_t list, uint64_t count, uint64_t deadline) {
  struct PollFd {
    int fd;
    short events, revents;
  };
  if (!Usable(list, count * sizeof(PollFd), kProtRead | kProtWrite)) return -kEFAULT;
  PollFd* p = reinterpret_cast<PollFd*>(list);
  for (;;) {
    const uint32_t seen = FileChanges();
    int ready = 0;
    for (uint64_t i = 0; i < count; i++) {
      p[i].revents = 0;
      if (p[i].fd < 0) continue;
      FileRef f = GetFile(p[i].fd);
      p[i].revents = f ? static_cast<short>(f->Poll(p[i].events)) : 0x20;
      ready += p[i].revents != 0;
    }
    if (ready) return ready;
    if (t->pending & ~t->signal_mask) return -kEINTR;  // (also if it should not wait at all, as Linux does)
    if (Nanoseconds(1) >= deadline) return 0;
    WaitForFileChange(seen, deadline);
  }
}

// select: three sets of bits instead of a list, which tell what came in the end.
int64_t Select(Thread* t, int count, const uint64_t (&at)[3], uint64_t deadline) {
  constexpr int kMost = 65536, kWanted[] = {1, 4, 2}, kCome[] = {0x59, 0x0C, 2};  // IN ERR HUP RDNORM, OUT ERR, PRI
  if (count < 0) return -kEINVAL;
  count = std::min(count, kMost);
  const size_t words = (static_cast<size_t>(count) + 63) / 64;
  std::vector<uint64_t> wanted[3];
  for (int i = 0; i < 3; i++) {
    if (at[i] == 0) continue;
    if (!Usable(at[i], words * 8, kProtRead | kProtWrite)) return -kEFAULT;
    wanted[i].assign(reinterpret_cast<uint64_t*>(at[i]), reinterpret_cast<uint64_t*>(at[i]) + words);
  }
  const auto in = [](const std::vector<uint64_t>& set, int fd) { return !set.empty() && (set[fd / 64] >> fd % 64 & 1); };
  for (;;) {
    const uint32_t seen = FileChanges();
    int ready = 0;
    std::vector<uint64_t> come[3];
    for (auto& set : come) set.assign(words, 0);
    for (int fd = 0; fd < count; fd++) {
      int events = 0;
      for (int i = 0; i < 3; i++) events |= in(wanted[i], fd) ? kWanted[i] : 0;
      if (events == 0) continue;
      FileRef f = GetFile(fd);
      if (f == nullptr) return -kEBADF;
      const int now = f->Poll(events);
      for (int i = 0; i < 3; i++) {
        if (!in(wanted[i], fd) || !(now & kCome[i])) continue;
        come[i][fd / 64] |= 1ull << fd % 64;
        ready++;
      }
    }
    if (ready == 0 && (t->pending & ~t->signal_mask)) return -kEINTR;
    if (ready || Nanoseconds(1) >= deadline) {
      for (int i = 0; i < 3; i++) {
        if (at[i]) memcpy(reinterpret_cast<void*>(at[i]), come[i].data(), words * 8);
      }
      return ready;
    }
    WaitForFileChange(seen, deadline);
  }
}

int64_t Prctl(Thread* t, int option, uint64_t a, uint64_t b, uint64_t c, uint64_t d) {
  switch (option) {
    case 15: {  // PR_SET_NAME
      std::string name;
      if (!ReadString(a, &name)) return -kEFAULT;
      snprintf(t->name, sizeof t->name, "%s", name.c_str());
      std::string words;  // (Android writes the name of the app over the words of the program just before)
      if (t->tid == g_pid && ReadString(g_words_start, &words)) SayName(words);
      return 0;
    }
    case 16: return WriteGuest(a, t->name) ? 0 : -kEFAULT;
    case 0x53564D41: {  // PR_SET_VMA
      std::string name;
      if (d != 0 && ReadString(d, &name)) NameMemory(b, c, name);
      return 0;
    }
    case 3: return 1;  // PR_GET_DUMPABLE
    case 1: case 4: case 29: case 38: case 0x59616D61: return 0;
    default: return -kEINVAL;
  }
}

int64_t RLimit(int resource, uint64_t old) {
  uint64_t v[2] = {UINT64_MAX, UINT64_MAX};
  if (resource == 3) v[0] = 8 << 20;           // stack
  if (resource == 7) v[0] = v[1] = 32768;      // files
  if (resource == 4) v[0] = 0;                 // core
  // Data: the largest place that is promised ahead (CommitWritable), for Windows counts what may be written at once
  // and not when it is used, as Linux does.  The browser engine takes an eighth of it for its compiled code.
  if (resource == 2) v[0] = 2ull << 30;
  return old == 0 || WriteGuest(old, v) ? 0 : -kEFAULT;
}

int64_t Uname(uint64_t out) {
  char u[6][65] = {"Linux", "localhost", "6.12.0-android", "#1 SMP", "x86_64", "(none)"};
  return WriteGuest(out, u) ? 0 : -kEFAULT;
}

// The three users of a thread; -1: as before.  The effective one is its own, as in Linux.  The others count for the
// whole program here: Android sets them once, when it is a single thread.
int64_t SetUser(Thread* t, int real, int effective, int saved) {
  for (int one : {real, effective, saved}) {
    const uint32_t user = static_cast<uint32_t>(one);
    if (one != -1 && ActsAs(t) != 0 && user != ActsAs(t) && user != g_user && user != g_saved_user) return -kEPERM;
  }
  const uint32_t acts_as = effective != -1 ? static_cast<uint32_t>(effective) : ActsAs(t);
  if (real != -1) g_user = static_cast<uint32_t>(real);
  if (saved != -1) g_saved_user = static_cast<uint32_t>(saved);
  t->acts_as = acts_as == g_user ? 0 : acts_as + 1;
  return 0;
}

int64_t SysInfo(uint64_t out) {
  MEMORYSTATUSEX m = {sizeof m};
  GlobalMemoryStatusEx(&m);
  uint64_t v[14] = {};
  v[0] = GetTickCount64() / 1000;
  v[4] = m.ullTotalPhys;
  v[5] = m.ullAvailPhys;
  v[10] = ThreadIds().size();
  v[13] = 1;
  return WriteGuest(out, v) ? 0 : -kEFAULT;
}

int64_t StatX(int dir, const std::string& path, int flags, uint64_t out) {
  Stat s;
  int64_t e;
  if (path.empty() && (flags & 0x1000)) {
    FileRef f = GetFile(dir);
    if (f == nullptr) return -kEBADF;
    e = StatFile(f.get(), &s);
  } else {
    e = StatPath(dir, path, !(flags & 0x100), &s);
  }
  if (e != 0) return e;
  uint8_t x[256] = {};
  auto put = [&x](size_t at, uint64_t v, size_t size) { memcpy(x + at, &v, size); };
  put(0, 0x7FF, 4);
  put(4, 4096, 4);
  put(16, s.nlink, 4);
  put(20, s.uid, 4);
  put(24, s.gid, 4);
  put(28, s.mode, 2);
  put(32, s.ino, 8);
  put(40, s.size, 8);
  put(48, s.blocks, 8);
  put(64, s.atime, 8);
  put(72, s.atime_ns, 4);
  put(80, s.ctime, 8);
  put(88, s.ctime_ns, 4);
  put(96, s.ctime, 8);
  put(104, s.ctime_ns, 4);
  put(112, s.mtime, 8);
  put(120, s.mtime_ns, 4);
  put(136, s.dev >> 8, 4);
  put(140, s.dev & 0xFF, 4);
  return WriteGuest(out, x) ? 0 : -kEFAULT;
}

int64_t PutLink(int dir, const std::string& path, uint64_t out, uint64_t size) {
  std::string target;
  if (int64_t e = ReadLink(dir, path, &target)) return e;
  const uint64_t n = std::min<uint64_t>(size, target.size());
  if (!Usable(out, n, kProtWrite)) return -kEFAULT;
  memcpy(reinterpret_cast<void*>(out), target.data(), n);
  return n;
}

int64_t Open(int dir, const std::string& path, int flags, int mode) {
  FileRef f;
  if (int64_t e = OpenPath(dir, path, flags, mode, &f)) return e;
  return AddFile(f, flags & 02000000);
}

int64_t PutStat(int64_t error, const Stat& s, uint64_t out) {
  if (error != 0) return error;
  return WriteGuest(out, s) ? 0 : -kEFAULT;
}

void ReportUnknown(int number, const Regs& r) {
  static uint8_t seen[1024];
  static const bool wanted = g_verbose || GetEnvironmentVariableW(L"ANDROID_RUN_LOG", nullptr, 0) != 0;
  if (!wanted || (number >= 0 && number < 1024 && seen[number]++)) return;
  Log("system call %d(%llx, %llx, %llx) is not supported yet", number, r.rdi, r.rsi, r.rdx);
}

int64_t Dispatch(Thread* t) {
  const Regs& r = t->r;
  const uint64_t a = r.rdi, b = r.rsi, c = r.rdx, d = r.r10, e = r.r8, f = r.r9;
  const int fd = static_cast<int>(a);
  std::string path, path2;
  Stat s;
  FileRef file, file2;
  switch (r.rax) {
    case 0: return Transfer(fd, b, c, -1, false);
    case 1: return Transfer(fd, b, c, -1, true);
    case 2: return ReadString(a, &path) ? Open(-100, path, b, c) : -kEFAULT;
    case 3: return CloseFile(fd);
    case 4: return ReadString(a, &path) ? PutStat(StatPath(-100, path, true, &s), s, b) : -kEFAULT;
    case 6: return ReadString(a, &path) ? PutStat(StatPath(-100, path, false, &s), s, b) : -kEFAULT;
    case 5:
      file = GetFile(fd);
      return file ? PutStat(StatFile(&*file, &s), s, b) : -kEBADF;
    case 7: {
      const int ms = static_cast<int>(c);
      return Poll(t, a, b, ms < 0 ? UINT64_MAX : Nanoseconds(1) + ms * 1000000ull);
    }
    case 271: {
      int64_t ts[2];
      if (c != 0 && !ReadGuest(c, &ts)) return -kEFAULT;
      return Poll(t, a, b, c ? Nanoseconds(1) + ts[0] * 1000000000ull + ts[1] : UINT64_MAX);
    }
    case 23:     // select, with microseconds
    case 270: {  // pselect6
      int64_t ts[2] = {};
      if (e != 0 && !ReadGuest(e, &ts)) return -kEFAULT;
      const int64_t unit = r.rax == 23 ? 1000 : 1;
      if (ts[0] < 0 || ts[1] < 0 || ts[1] >= 1000000000 / unit) return -kEINVAL;
      const uint64_t now = Nanoseconds(1), deadline = e ? now + ts[0] * 1000000000ull + ts[1] * unit : UINT64_MAX;
      const int64_t result = Select(t, static_cast<int>(a), {b, c, d}, deadline);
      if (e != 0) {  // how much of the time is left
        const uint64_t then = Nanoseconds(1), left = then < deadline ? deadline - then : 0;
        ts[0] = left / 1000000000;
        ts[1] = left % 1000000000 / unit;
        WriteGuest(e, ts);
      }
      return result;
    }
    case 8:
      file = GetFile(fd);
      return file ? file->Seek(b, static_cast<int>(c)) : -kEBADF;
    case 9:
      if (!(d & kMapAnonymous)) {
        file = GetFile(static_cast<int>(e));
        if (file == nullptr) return -kEBADF;
        if ((d & kMapShared) && (c & kProtWrite) && (file->seals & kSealWrite)) return -kEPERM;
      }
      return Map(a, b, static_cast<int>(c), static_cast<int>(d), file.get(), f);
    case 10: return Protect(a, b, static_cast<int>(c));
    case 11: {
      const int64_t result = Unmap(a, b);
      if (CutsLeft()) TryCuts();
      return result;
    }
    case 12: return 0;  // brk: not used by Android's allocator
    case 13: return SigAction(fd, b, c);
    case 14: {
      if (c != 0 && !WriteGuest(c, t->signal_mask)) return -kEFAULT;
      if (b != 0) {
        uint64_t set;
        if (!ReadGuest(b, &set)) return -kEFAULT;
        set &= ~(1ull << 8 | 1ull << 18);
        if (a == 0) t->signal_mask |= set;
        if (a == 1) t->signal_mask &= ~set;
        if (a == 2) t->signal_mask = set;
      }
      return 0;
    }
    case 15: return SigReturn(t);
    case 16:
      file = GetFile(fd);
      return file ? file->Ioctl(b, c) : -kEBADF;
    case 17: return Transfer(fd, b, c, d, false);
    case 18: return Transfer(fd, b, c, d, true);
    case 19: return TransferV(fd, b, c, -1, false);
    case 20: return TransferV(fd, b, c, -1, true);
    case 295: return TransferV(fd, b, c, d, false);
    case 296: return TransferV(fd, b, c, d, true);
    case 21: return ReadString(a, &path) ? AccessPath(-100, path, static_cast<int>(b)) : -kEFAULT;
    case 269:
    case 439: return ReadString(b, &path) ? AccessPath(fd, path, static_cast<int>(c)) : -kEFAULT;
    case 22:
    case 293: {
      if (r.rax == 293 && (static_cast<uint32_t>(b) & ~02044200u)) return -kEINVAL;
      file = NewPipeEnd(&file2);
      const int flags = r.rax == 293 ? static_cast<int>(b) : 0;
      file->flags = flags & 04000;
      file2->flags = 1 | (flags & 04000);
      int fds[2] = {AddFile(file, flags & 02000000), AddFile(file2, flags & 02000000)};
      return WriteGuest(a, fds) ? 0 : -kEFAULT;
    }
    case 24: SwitchToThread(); return 0;
    case 25: return Remap(a, b, c, static_cast<int>(d), e);
    case 26: return SyncMemory(a, b, static_cast<int>(c));
    case 27: {  // mincore
      const uint64_t pages = PageUp(b) / kPage;
      if (!IsGuest(a)) return -kENOMEM;
      if (!Usable(c, pages, kProtWrite)) return -kEFAULT;
      memset(reinterpret_cast<void*>(c), 1, pages);
      return 0;
    }
    case 28: return Advise(a, b, static_cast<int>(c));
    case 32:
      file = GetFile(fd);
      return file ? AddFile(file, false) : -kEBADF;
    case 33: return fd == static_cast<int>(b) ? fd : DupFile(fd, static_cast<int>(b), false);
    case 292:
      if (static_cast<uint32_t>(c) & ~02000000u) return -kEINVAL;
      return DupFile(fd, static_cast<int>(b), c & 02000000);
    case 35: return Nanosleep(t, 1, false, a);
    case 230: return Nanosleep(t, fd, b & 1, c);
    case 36: case 37: case 38: case 222: case 223: case 224: case 225: case 226:
      return TimerCall(static_cast<int>(r.rax), a, b, c, d);
    case 39: return ProcessOf(t);
    case 110: return ParentOf(ProcessOf(t));
    case 186: return Plays(t) ? ProcessOf(t) : t->tid;
    case 41: case 42: case 43: case 44: case 45: case 46: case 47: case 48: case 49: case 50:
    case 51: case 52: case 53: case 54: case 55: case 288: case 299: case 307:
      return SocketCall(static_cast<int>(r.rax), a, b, c, d, e, f);
    case 56: return Clone(t, a, b, c, d, e);
    case 57: return StartChild(t, 0, true);
    case 58: return StartChild(t, 0);
    case 59: return ReadString(a, &path) ? Execute(t, path, b, c) : -kEFAULT;
    case 60:
      if (Plays(t)) return EndChild(t, fd);
      ExitThisThread(t, fd);
    case 231:
      if (t->child) return EndChild(t, fd);
      EndsAfterError(t);
      ExitAll(static_cast<int>(a & 0xFF));
    case 61: return WaitChild(t, fd, b, static_cast<int>(c));
    case 247: return WaitId(t, fd, static_cast<int>(b), c, static_cast<int>(d));
    case 436: {  // close_range
      for (int open : OpenFds()) {
        if (static_cast<uint64_t>(open) < a || static_cast<uint64_t>(open) > (b & ~0u)) continue;
        if (c & 4) {
          SetFdFlags(open, 1);
        } else {
          CloseFile(open);
        }
      }
      return 0;
    }
    case 62: return Kill(t, fd, static_cast<int>(b));
    case 310:
    case 311:
      if (f != 0) return -kEINVAL;
      if (fd != ProcessOf(t) && FindThread(fd) == nullptr) return -kESRCH;  // (nobody reads the memory of another process here)
      return CopyWithin(b, c, d, e, r.rax == 311);
    case 200:
    case 234:
    case 297: {
      const int tid = static_cast<int>(r.rax == 200 ? a : b);
      const int signal = static_cast<int>(r.rax == 200 ? b : c);
      Thread* to = Plays(t) && tid == ProcessOf(t) ? t : FindThread(tid);
      if (to == nullptr) return -kESRCH;
      uint8_t info[128];
      if (r.rax == 297 && !ReadGuest(d, &info)) return -kEFAULT;
      return SendSignal(to, signal, r.rax == 297 ? info : nullptr);
    }
    case 63: return Uname(a);
    case 72: return Fcntl(fd, static_cast<int>(b), c);
    case 73: {
      FileRef f = GetFile(fd);
      return f ? LockWhole(f.get(), static_cast<int>(b)) : -kEBADF;
    }
    case 74: case 75:  // fsync, fdatasync (which here is not less)
      file = GetFile(fd);
      return file ? file->Sync() : -kEBADF;
    case 77:
      file = GetFile(fd);
      return file ? Resize(file.get(), b) : -kEBADF;
    case 79: {
      const std::string cwd = CurrentDir();
      if (b < cwd.size() + 1) return -kERANGE;
      if (!Usable(a, cwd.size() + 1, kProtWrite)) return -kEFAULT;
      memcpy(reinterpret_cast<void*>(a), cwd.c_str(), cwd.size() + 1);
      return cwd.size() + 1;
    }
    case 80: return ReadString(a, &path) ? ChangeDir(path) : -kEFAULT;
    case 82:
      return ReadString(a, &path) && ReadString(b, &path2) ? RenamePath(-100, path, -100, path2, 0)
                                                           : -kEFAULT;
    case 264:
    case 316:
      return ReadString(b, &path) && ReadString(d, &path2)
                 ? RenamePath(fd, path, static_cast<int>(c), path2, r.rax == 316 ? static_cast<uint32_t>(r.r8) : 0)
                 : -kEFAULT;
    case 83: return ReadString(a, &path) ? MakeDir(-100, path) : -kEFAULT;
    case 258: return ReadString(b, &path) ? MakeDir(fd, path) : -kEFAULT;
    case 133: return ReadString(a, &path) ? MakeNode(-100, path, static_cast<uint32_t>(b)) : -kEFAULT;
    case 259: return ReadString(b, &path) ? MakeNode(fd, path, static_cast<uint32_t>(c)) : -kEFAULT;
    case 84: return ReadString(a, &path) ? RemovePath(-100, path, true) : -kEFAULT;
    case 87: return ReadString(a, &path) ? RemovePath(-100, path, false) : -kEFAULT;
    case 263: return ReadString(b, &path) ? RemovePath(fd, path, c & 0x200) : -kEFAULT;
    case 88: return ReadString(a, &path) && ReadString(b, &path2) ? MakeLink(path, -100, path2) : -kEFAULT;
    case 266: return ReadString(a, &path) && ReadString(c, &path2) ? MakeLink(path, static_cast<int>(b), path2) : -kEFAULT;
    // SELinux does not let apps make a second name for a file.
    case 86: case 265: return -kEACCES;
    case 89: return ReadString(a, &path) ? PutLink(-100, path, b, c) : -kEFAULT;
    case 267: return ReadString(b, &path) ? PutLink(fd, path, c, d) : -kEFAULT;
    case 90: return ReadString(a, &path) ? ChangeMode(-100, path, static_cast<uint32_t>(b)) : -kEFAULT;
    case 91: {
      FileRef f = GetFile(fd);
      if (f == nullptr) return -kEBADF;
      return f->Handle() != nullptr && f->path[0] == '/' ? ChangeMode(-100, f->path, static_cast<uint32_t>(b)) : 0;
    }
    case 268:
    case 452: return ReadString(b, &path) ? ChangeMode(fd, path, static_cast<uint32_t>(c)) : -kEFAULT;
    case 92: case 93: case 94: case 260: return 0;
    case 132: {
      int64_t times[2], out[4] = {0, (1 << 30) - 1, 0, (1 << 30) - 1};
      if (!ReadString(a, &path) || (b != 0 && !ReadGuest(b, &times))) return -kEFAULT;
      if (b != 0) out[0] = times[0], out[1] = 0, out[2] = times[1], out[3] = 0;
      return SetTimes(-100, path, true, out);
    }
    case 235: return ChangeTimes(-100, a, b, 1000, true);
    case 261: return ChangeTimes(fd, b, c, 1000, true);
    case 280: return ChangeTimes(fd, b, c, 1, !(d & 0x100));
    case 95: return 022;
    case 96: {
      const uint64_t now = Nanoseconds(0);
      const uint64_t tv[2] = {now / 1000000000, now % 1000000000 / 1000};
      return WriteGuest(a, tv) ? 0 : -kEFAULT;
    }
    case 97: return RLimit(fd, b);
    case 160: return 0;
    case 302: return RLimit(static_cast<int>(b), d);
    case 98: return Resources(fd, b);
    case 100: return Ticks(a);
    case 99: return SysInfo(a);
    case 102: return g_user;
    case 107: return ActsAs(t);
    case 104: case 108: return g_group;
    case 105: return ActsAs(t) == 0 ? SetUser(t, fd, fd, fd) : SetUser(t, -1, fd, -1);  // setuid
    case 113: return SetUser(t, fd, static_cast<int>(b), static_cast<int>(b));  // setreuid
    case 117: return SetUser(t, fd, static_cast<int>(b), static_cast<int>(c));  // setresuid
    case 106: case 114: case 119:  // setgid, setregid, setresgid
      if (fd == -1) return 0;
      if (ActsAs(t) != 0 && static_cast<uint32_t>(fd) != g_group) return -kEPERM;
      g_group = static_cast<uint32_t>(fd);
      return 0;
    case 109: return SetGroup(ProcessOf(t), fd, static_cast<int>(b));
    case 111: return GroupOf(ProcessOf(t));
    case 112: return NewSession(ProcessOf(t));
    case 121: return GroupOf(fd ? fd : ProcessOf(t));
    case 124: return SessionOf(fd ? fd : ProcessOf(t));
    case 115: return 0;
    case 118: return WriteGuest(a, g_user) && WriteGuest(b, ActsAs(t)) && WriteGuest(c, g_saved_user) ? 0 : -kEFAULT;
    case 120: return WriteGuest(a, g_group) && WriteGuest(b, g_group) && WriteGuest(c, g_group) ? 0 : -kEFAULT;
    case 125: {
      const uint32_t all[6] = {~0u, ~0u, 0, ~0u, ~0u, 0};
      return b == 0 || WriteGuest(b, all) ? 0 : -kEFAULT;
    }
    case 126: return 0;
    case 127: return WriteGuest(a, t->pending) ? 0 : -kEFAULT;
    case 128: return SigTimedWait(t, a, b, c);
    case 130: {  // rt_sigsuspend
      uint64_t set;
      if (!ReadGuest(a, &set)) return -kEFAULT;
      return SigSuspend(t, set);
    }
    case 131: {
      const uint64_t old[3] = {t->alt_stack, static_cast<uint64_t>(t->alt_flags), t->alt_size};
      if (a != 0) {
        uint64_t v[3];
        if (!ReadGuest(a, &v)) return -kEFAULT;
        t->alt_stack = v[0];
        t->alt_flags = static_cast<int>(v[1]) & 2;
        t->alt_size = v[2];
        if (t->alt_flags == 0) CommitMapping(v[0]);
      }
      return b == 0 || WriteGuest(b, old) ? 0 : -kEFAULT;
    }
    case 137: return ReadString(a, &path) ? StatFsPath(path, b) : -kEFAULT;
    case 138: {
      FileRef f = GetFile(fd);
      return f ? DiskOf(f->path, b) : -kEBADF;
    }
    case 140: return Priority(t, fd, static_cast<int>(b), nullptr);
    case 141: {
      const int nice = static_cast<int>(c);
      return Priority(t, fd, static_cast<int>(b), &nice);
    }
    case 142: case 144: return 0;
    case 143: {
      const int zero = 0;
      return WriteGuest(b, zero) ? 0 : -kEFAULT;
    }
    case 145: return 0;
    case 146: return a == 1 || a == 2 ? 99 : 0;
    case 147: return a == 1 || a == 2 ? 1 : 0;
    case 149: case 150: case 151: case 152: return 0;
    case 157: return Prctl(t, fd, b, c, d, e);
    case 158:
      switch (a) {
        case 0x1001: SetGsBase(t, b); return 0;
        case 0x1002: SetFsBase(t, b); return 0;
        case 0x1003: return WriteGuest(b, t->fs_base) ? 0 : -kEFAULT;
        case 0x1004: return WriteGuest(b, t->gs_base) ? 0 : -kEFAULT;
        default: return -kEINVAL;
      }
    case 202: return Futex(t, a, static_cast<int>(b), static_cast<uint32_t>(c), d, e,
                           static_cast<uint32_t>(f));
    case 203: return 0;
    case 204: {
      DWORD_PTR mine, all;
      GetProcessAffinityMask(GetCurrentProcess(), &mine, &all);
      if (b < 8) return -kEINVAL;
      return WriteGuest<uint64_t>(c, mine) ? 8 : -kEFAULT;
    }
    case 217:
      file = GetFile(fd);
      if (file == nullptr) return -kEBADF;
      return Usable(b, c, kProtWrite) ? file->ReadDir(reinterpret_cast<void*>(b), c) : -kEFAULT;
    case 218: t->clear_tid = a; return t->tid;
    case 221: return 0;
    case 285: {
      file = GetFile(fd);
      if (file == nullptr) return -kEBADF;
      if (b != 0) return -95;
      if (int64_t error = StatFile(&*file, &s)) return error;
      return s.size >= c + d ? 0 : Resize(file.get(), c + d);
    }
    case 228: {
      Worked work;
      if (fd == 10 || fd > 11 || (fd < 0 && !WorkClock(fd, &work))) return -kEINVAL;
      const uint64_t now = Nanoseconds(fd), ts[2] = {now / 1000000000, now % 1000000000};
      return WriteGuest(b, ts) ? 0 : -kEFAULT;
    }
    case 229: {
      const uint64_t ts[2] = {0, 100};
      return b == 0 || WriteGuest(b, ts) ? 0 : -kEFAULT;
    }
    case 257: return ReadString(b, &path) ? Open(fd, path, static_cast<int>(c), d) : -kEFAULT;
    case 262:
      if (!ReadString(b, &path)) return -kEFAULT;
      if (path.empty() && (d & 0x1000)) {
        file = GetFile(fd);
        return file ? PutStat(StatFile(&*file, &s), s, c) : -kEBADF;
      }
      return PutStat(StatPath(fd, path, !(d & 0x100), &s), s, c);
    case 332: return ReadString(b, &path) ? StatX(fd, path, static_cast<int>(c), e) : -kEFAULT;
    case 273: return 0;
    case 284:
    case 290:
      if (r.rax == 290 && (static_cast<uint32_t>(b) & ~02004001u)) return -kEINVAL;
      file = NewEventFd(a, r.rax == 290 && (b & 1));
      file->flags = 2 | (r.rax == 290 ? b & 04000 : 0);
      return AddFile(file, r.rax == 290 && (b & 02000000));
    case 283:
      if (static_cast<uint32_t>(b) & ~02004000u) return -kEINVAL;
      file = NewTimer(fd);
      file->flags = 2 | (b & 04000);
      return AddFile(file, b & 02000000);
    case 286:
    case 287: {
      file = GetFile(fd);
      if (file == nullptr) return -kEBADF;
      const uint64_t old_at = r.rax == 286 ? d : b;
      uint64_t left[2] = {}, v[4];
      if (int64_t error = GetTimer(file.get(), left)) return error;
      for (int i = 0; i < 4; i++) v[i] = i % 2 ? left[i / 2] % 1000000000 : left[i / 2] / 1000000000;
      if (r.rax == 286) {
        uint64_t given[4];
        if (!ReadGuest(c, &given)) return -kEFAULT;
        if (given[1] >= 1000000000 || given[3] >= 1000000000) return -kEINVAL;
        const uint64_t wanted[2] = {given[0] * 1000000000 + given[1], given[2] * 1000000000 + given[3]};
        SetTimer(file.get(), b & 1, wanted);
      }
      return old_at == 0 || WriteGuest(old_at, v) ? 0 : -kEFAULT;
    }
    case 318:
      if (!Usable(a, b, kProtWrite)) return -kEFAULT;
      return SystemFunction036(reinterpret_cast<void*>(a), static_cast<ULONG>(b)) ? b : -kEIO;
    case 319:
      if (static_cast<uint32_t>(b) & ~0x1Fu) return -kEINVAL;
      if (!ReadString(a, &path)) return -kEFAULT;
      file = NewMemoryFile(path);
      file->seals = b & 2 ? 0 : kSealSeal;  // MFD_ALLOW_SEALING
      return AddFile(file, b & 1);
    case 188: case 189: case 190:    // setxattr, lsetxattr, fsetxattr
    case 191: case 192: case 193:    // getxattr...
    case 194: case 195: case 196:    // listxattr...
    case 197: case 198: case 199: {  // removexattr...
      const int kind = (static_cast<int>(r.rax) - 188) % 3;
      if (kind == 2) {
        file = GetFile(fd);
        if (file == nullptr) return -kEBADF;
        path = file->path;
      } else if (!ReadString(a, &path)) {
        return -kEFAULT;
      }
      if (r.rax >= 194 && r.rax <= 196) return 0;
      std::string name, value;
      if (!ReadString(b, &name)) return -kEFAULT;
      const bool follow = kind != 1;
      if (r.rax >= 197) return RemoveAttribute(-100, path, follow, name);
      if (r.rax <= 190) {
        if (d > 65536) return -kERANGE;
        if (d != 0 && !Usable(c, d, kProtRead)) return -kEFAULT;
        value.assign(reinterpret_cast<const char*>(c), d);
        return SetAttribute(-100, path, follow, name, value, static_cast<int>(e));
      }
      const int64_t n = GetAttribute(-100, path, follow, name, &value);
      if (n < 0 || d == 0) return n;
      if (static_cast<uint64_t>(n) > d) return -kERANGE;
      if (!Usable(c, n, kProtWrite)) return -kEFAULT;
      memcpy(reinterpret_cast<void*>(c), value.data(), n);
      return n;
    }
    case 253:
    case 294:
      if (r.rax == 294 && (static_cast<uint32_t>(a) & ~02004000u)) return -kEINVAL;
      file = NewNotify();
      file->flags = r.rax == 294 ? a & 04000 : 0;
      return AddFile(file, r.rax == 294 && (a & 02000000));
    case 254:
      file = GetFile(fd);
      if (file == nullptr) return -kEBADF;
      return ReadString(b, &path) ? AddWatch(file.get(), path, static_cast<uint32_t>(c)) : -kEFAULT;
    case 255:
      file = GetFile(fd);
      return file ? RemoveWatch(file.get(), static_cast<int>(b)) : -kEBADF;
    case 213:
    case 291:
      if (r.rax == 291 && (static_cast<uint32_t>(a) & ~02000000u)) return -kEINVAL;
      return AddFile(NewEpoll(), r.rax == 291 && (a & 02000000));
    case 233:
      file = GetFile(fd);
      return file ? EpollControl(file.get(), static_cast<int>(b), static_cast<int>(c), d) : -kEBADF;
    case 232:
    case 281: {
      const int ms = static_cast<int>(d);
      file = GetFile(fd);
      if (file == nullptr) return -kEBADF;
      return EpollWait(t, file.get(), b, static_cast<int>(c),
                       ms < 0 ? UINT64_MAX : Nanoseconds(1) + ms * 1000000ull);
    }
    case 324:  // membarrier
      if (a == 0) return 0x19;
      if (a & (0x1 | 0x8)) FlushProcessWriteBuffers();
      return 0;
    default:
      ReportUnknown(static_cast<int>(r.rax), r);
      return -kENOSYS;
  }
}

// Calls that go on after a signal, if its handler has SA_RESTART or if there is none (the program only stood
// still for a while).  Those that wait for a time or for many things (poll, epoll_wait, nanosleep) do not.
bool GoesOn(uint64_t call, const Regs& r) {
  if (call == 72) return r.rsi == 7;  // fcntl: F_SETLKW
  if (call == 202) return r.r10 == 0;  // futex without a time
  // read, write, open, ioctl, readv, writev, connect, accept, sendto, recvfrom, sendmsg, recvmsg, wait4, flock,
  // waitid, openat, accept4
  for (uint64_t one : {0, 1, 2, 16, 19, 20, 42, 43, 44, 45, 46, 47, 61, 73, 247, 257, 288}) {
    if (call == one) return true;
  }
  return false;
}

// Calls that a pipe or socket without a reader answers with a signal too.
bool Writes(uint64_t call, const Regs& r) {
  constexpr uint64_t kNoSignal = 0x4000;
  if (call == 44) return !(r.r10 & kNoSignal);  // sendto
  if (call == 46) return !(r.rdx & kNoSignal);  // sendmsg
  return call == 1 || call == 20 || call == 40 || call == 275;  // write, writev, sendfile, splice
}

// ppoll, pselect6 and epoll_pwait have another mask while they wait, so that no signal is lost between a look at
// what it did and the wait.  A handler returns to the mask from before.  Nothing if there is no such mask.
bool OtherMask(Thread* t, uint64_t call, const Regs& r, int64_t* error) {
  uint64_t at = call == 271 ? r.r10 : call == 281 ? r.r8 : 0, size = call == 271 ? r.r8 : call == 281 ? r.r9 : 0;
  if (call == 270 && r.r9 != 0) {
    uint64_t both[2];
    if (!ReadGuest(r.r9, &both)) return *error = -kEFAULT, false;
    at = both[0];
    size = both[1];
  }
  uint64_t mask;
  if (at == 0) return false;
  if (size != 8) return *error = -kEINVAL, false;
  if (!ReadGuest(at, &mask)) return *error = -kEFAULT, false;
  t->mask_after = t->signal_mask;
  t->signal_mask = mask & ~(1ull << 8 | 1ull << 18);  // (SIGKILL and SIGSTOP)
  t->suspended = true;
  return true;
}

void OwnMask(Thread* t) {
  if (t->suspended) t->signal_mask = t->mask_after;
  t->suspended = false;
}

}  // namespace

void HandleSyscall(Thread* t) {
  ComesIn(t);
  uint64_t number = t->r.rax;
  Regs before = t->r;
again:
  int64_t result = 0;
  const bool masked = OtherMask(t, number, before, &result);
  if (result == 0) result = Dispatch(t);
  if (masked && result != -kEINTR) OwnMask(t);
  if (number == 15 && t->interrupted != 0) {  // back from a handler, to the call that it interrupted
    number = t->interrupted - 1;
    t->interrupted = 0;
    t->r.rax = number;
    before = t->r;
    goto again;
  }
  constexpr uint64_t kKill = 1ull << 8;  // SIGKILL: only the process of this thread
  if (t->child && (__atomic_load_n(&t->pending, __ATOMIC_SEQ_CST) & kKill)) {
    __atomic_and_fetch(&t->pending, ~kKill, __ATOMIC_SEQ_CST);
    result = EndChild(t, 0, 9);
  }
  if (result == -kEPIPE && Writes(number, before)) SendSignal(t, 13, nullptr);  // SIGPIPE
  t->r.rax = result;
  Thread::Call& last = t->calls[t->call_count++ % 40];
  last = {number, {before.rdi, before.rsi, before.rdx, before.r10}, result};
  if (g_verbose > 1) {
    std::string text;
    uint64_t p = number == 257 || number == 262 || number == 267 || number == 269 ? before.rsi : 0;
    if (p != 0) ReadString(p, &text);
    Log("%s: %lld(%llx, %llx, %llx, %llx, %llx, %llx) %s= %llx", t->name, number, before.rdi,
        before.rsi, before.rdx, before.r10, before.r8, before.r9, text.c_str(), result);
  }
  if (__atomic_load_n(&t->pending, __ATOMIC_RELAXED) & ~t->signal_mask) {
    const uint64_t rip = t->r.rip, rsp = t->r.rsp;
    const Child* child = t->child;
    t->interrupted = result == -kEINTR && GoesOn(number, before) ? number + 1 : 0;
    DeliverPending(t);
    if (masked) OwnMask(t);  // (if no handler ran)
    // No handler ran, and the program goes on with what it waited for.
    if (t->interrupted != 0 && t->r.rip == rip && t->r.rsp == rsp && t->child == child) {
      t->interrupted = 0;
      t->r.rax = number;
      goto again;
    }
  }
  if (masked) OwnMask(t);
  GoesOut(t);
}
