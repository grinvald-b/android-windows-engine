// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

#include <immintrin.h>
#include <string.h>

#include <algorithm>
#include <atomic>
#include <set>

#include "engine.h"

int g_pid;

namespace {
SRWLOCK g_lock = SRWLOCK_INIT;
std::map<int, Thread*> g_threads;

// A thread of the same process, that goes on where t is.
Thread* Twin(const Thread* t) {
  Thread* n = NewThread(0);
  n->r = t->r;
  n->r.rax = 0;
  memcpy(n->fx, t->fx, sizeof n->fx);
  n->fs_base = t->fs_base;
  n->signal_mask = t->signal_mask;
  n->acts_as = t->acts_as;
  n->nice = t->nice;
  n->child = t->child;
  n->image = t->image;
  memcpy(n->name, t->name, sizeof n->name);
  return n;
}

DWORD WINAPI Run(void* argument) {
  Thread* t = static_cast<Thread*>(argument);
  TlsSetValue(kSlotThread, t);
  TlsSetValue(kSlotGsBase, reinterpret_cast<void*>(t->gs_base));
  TlsSetValue(kSlotFsBase, reinterpret_cast<void*>(t->fs_base));
  ComesIn(t);
  GoesOut(t);
  EnterGuest(t);
}

// In Linux a thread with a better number gets more of the time; in Windows it gets all of it, until it waits.
// So only sound (-16 and less: its threads work for moments) goes before the others, and only work in the
// background (10 and more) after them.
bool GivePriority(HANDLE thread, int nice) {
  return SetThreadPriority(thread, nice <= -16   ? THREAD_PRIORITY_HIGHEST
                                   : nice >= 10 ? THREAD_PRIORITY_BELOW_NORMAL
                                                : THREAD_PRIORITY_NORMAL);
}

HANDLE Host(Thread* n) {  // its thread of Windows, which does not run yet
  DWORD tid;
  const HANDLE handle = CreateThread(nullptr, 8 << 20, Run, n,  // (the driver of a graphics card needs much)
                                     CREATE_SUSPENDED | STACK_SIZE_PARAM_IS_A_RESERVATION, &tid);
  if (handle != nullptr) n->host = tid;
  if (handle != nullptr && n->nice != 0) GivePriority(handle, n->nice);
  return handle;
}

void Never(Thread* n) {
  CloseHandle(n->event);
  _aligned_free(n);
}

std::atomic<int> g_alone = 0;  // the thread that all others wait for
int g_turns = 0;               // how often it asked for it

// Processes that fork made live here beside the one that Windows knows, each with threads and
// memory of its own ("image"; 0 is that of the first).  Only the memory of one of them is there
// at a time, and only its threads run.  Another one gets its turn when all of those wait, or
// have ended, or when it has waited for long enough.
std::atomic<uint32_t> g_image = 0;   // whose turn it is
std::atomic<uint64_t> g_since = 0, g_slice = 0;  // when that began, and how long it may last if others want theirs
std::atomic<uint32_t> g_rests = 0;   // changes when a thread begins to wait
struct Stopped {
  Thread* thread;
  HANDLE host;
};
std::map<uint32_t, std::vector<Stopped>> g_stopped;  // the threads of each that were stopped in Android's code
// For that map, and for whoever stops a thread there or changes where it goes on.
SRWLOCK g_touch = SRWLOCK_INIT;
// Who was stopped there cannot ask for the next turn.  The keeper, a thread of the engine, does.
std::map<uint32_t, uint64_t> g_left;     // when the turn of each ended
std::atomic<uint32_t> g_asks_for = ~0u;  // the one that it asks for, or ~0
constexpr int kKeeper = -1;              // in the place of a thread's number
constexpr uint64_t kSlice = 50000000, kFirstSlice = 200000000;  // (most children of fork soon run a program)

bool MayGo(const Thread* t) {
  const int alone = g_alone;
  return (alone == 0 || alone == t->tid) && g_image == t->image;
}

[[noreturn]] void EndHostThread() {
  TlsSetValue(kSlotThread, nullptr);
  ExitThread(0);
}

bool AllRest(uint32_t image) {
  Lock lock(&g_lock);
  for (const auto& [tid, t] : g_threads) {
    if (t->image == image && __atomic_load_n(&t->place, __ATOMIC_SEQ_CST) != kWaits) return false;
  }
  return true;
}

bool Lives(uint32_t image) {
  Lock lock(&g_lock);
  for (const auto& [tid, t] : g_threads) {
    if (t->image == image) return true;
  }
  return false;
}

// Brings all threads of the process whose turn it is to a stop, but not t (if any).
bool Still(const Thread* t) {
  std::set<Thread*> still;
  const uint64_t late = Nanoseconds(1) + 5000000000ull;
  for (;;) {
    std::vector<Thread*> all;
    {
      Lock lock(&g_lock);
      for (const auto& [tid, other] : g_threads) {
        if (other != t && other->image == g_image) all.push_back(other);
      }
    }
    Thread* moves = nullptr;
    for (Thread* other : all) {
      if (still.count(other)) continue;
      const int place = __atomic_load_n(&other->place, __ATOMIC_SEQ_CST);
      if (place == kWaits) continue;
      if (place == kInGuest) {
        // (It holds no lock of the engine, for all of those are taken inside.)
        Lock lock(&g_touch);
        if (HANDLE h = OpenThread(THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT | THREAD_SET_CONTEXT | THREAD_TERMINATE, FALSE, other->host)) {
          CONTEXT c = {};
          c.ContextFlags = CONTEXT_CONTROL;
          if (SuspendThread(h) != static_cast<DWORD>(-1)) {
            if (GetThreadContext(h, &c) && __atomic_load_n(&other->place, __ATOMIC_SEQ_CST) == kInGuest && IsGuest(c.Rip)) {
              g_stopped[g_image].push_back({other, h});
              still.insert(other);
              continue;
            }
            ResumeThread(h);  // on its way in or out
          }
          CloseHandle(h);
        }
      }
      moves = other;
    }
    if (moves == nullptr) return true;
    if (Nanoseconds(1) > late) {
      Log("thread %d (%s) does not come to a stop", moves->tid, moves->name);
      return false;
    }
    ::Sleep(all.size() > 1 ? 1 : 0);
  }
}

// Puts the memory of the process "image" in the place of the one that is there.  Its thread t
// asks for that, or the keeper.
bool TakeTurn(Thread* t, uint32_t image) {
  int none = 0;
  if (!g_alone.compare_exchange_strong(none, t ? t->tid : kKeeper)) return false;
  g_turns = 1;
  const uint32_t from = g_image;
  bool good = from == image;
  if (!good) {
    const uint64_t began = Nanoseconds(1);
    good = Still(t) && (!Lives(from) || KeepMemory(from));
    if (good) {
      BringMemory(image);
      g_image = image;
    }
    const uint64_t now = Nanoseconds(1);
    if (good) g_left[from] = now;
    g_since = now;
    g_slice = std::max(kSlice, 10 * (now - began));  // (what is large is not moved all the time)
  }
  LetOthersGo(t);
  return good;
}

// Takes the turn if the others rest or had theirs, or waits until that may be so.
void AskForTurn(Thread* t, uint32_t image, uint32_t seen) {
  const uint64_t time = Nanoseconds(1), end = g_since + g_slice;
  if (time >= end || AllRest(g_image)) {
    if (!TakeTurn(t, image) && g_alone == 0) ::Sleep(1);
  } else {
    WaitOnAddress(&g_rests, &seen, sizeof seen, static_cast<DWORD>((end - time) / 1000000 + 1));
  }
}

void WantsIn(Thread* t) {
  __atomic_add_fetch(&g_wanted, 1, __ATOMIC_SEQ_CST);
  for (;;) {
    const uint32_t seen = g_rests;
    if (g_image == t->image || g_alone != 0 || __atomic_load_n(&t->gone, __ATOMIC_SEQ_CST)) break;
    AskForTurn(t, t->image, seen);
  }
  __atomic_sub_fetch(&g_wanted, 1, __ATOMIC_SEQ_CST);
}

DWORD WINAPI Keep(void*) {
  bool wants = false;
  for (;;) {
    const uint32_t seen = g_rests;
    uint32_t image = g_asks_for;
    if (wants != (image != ~0u)) {  // (then everyone who begins to wait tells it, and seen is read again)
      wants = !wants;
      __atomic_add_fetch(&g_wanted, wants ? 1 : -1, __ATOMIC_SEQ_CST);
      continue;
    }
    if (int alone = g_alone; alone != 0) WaitOnAddress(&g_alone, &alone, sizeof alone, INFINITE);
    else if (wants) AskForTurn(nullptr, image, seen);
    else WaitOnAddress(&g_asks_for, &image, sizeof image, INFINITE);
  }
}

// Whoever is alone tells the keeper for whom it has to ask: of those with stopped threads,
// the one that waits the longest.
void TellKeeper() {
  uint32_t next = ~0u;
  for (const auto& [image, stopped] : g_stopped) {
    if (image != g_image && !stopped.empty() && (next == ~0u || g_left[image] < g_left[next])) next = image;
  }
  if (next == g_asks_for) return;
  g_asks_for = next;
  WakeByAddressAll(&g_asks_for);
}

// Before a process gets its first child: without a keeper they could wait for each other for ever.
bool HaveKeeper() {
  static SRWLOCK lock_of = SRWLOCK_INIT;
  static HANDLE keeper = nullptr;
  Lock lock(&lock_of);
  if (keeper == nullptr) keeper = CreateThread(nullptr, 1 << 20, Keep, nullptr, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr);
  if (keeper == nullptr) Log("no fork: no thread for the turns: error %lu", GetLastError());
  return keeper != nullptr;
}

SRWLOCK g_calls_lock = SRWLOCK_INIT;
CONDITION_VARIABLE g_calls_came = CONDITION_VARIABLE_INIT;
std::set<Thread*> g_calls;  // those that the messenger has to take out of Android's code

// False if that has to be tried again.
bool Fetch(Thread* t) {
  Lock lock(&g_touch);
  const auto outside = [t] {
    return !__atomic_load_n(&t->gone, __ATOMIC_SEQ_CST) && __atomic_load_n(&t->place, __ATOMIC_SEQ_CST) == kInGuest;
  };
  if (!Called(t) || !outside()) return true;  // (it looks for signals itself before it goes out)
  for (const auto& [image, stopped] : g_stopped) {
    for (const Stopped& s : stopped) {
      if (s.thread == t) return true;  // (LetOthersGo calls again)
    }
  }
  const HANDLE h = OpenThread(THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT | THREAD_SET_CONTEXT, FALSE, t->host);
  if (h == nullptr) return true;  // it has ended
  bool done = false;
  if (SuspendThread(h) != static_cast<DWORD>(-1)) {
    CONTEXT c = {};
    c.ContextFlags = CONTEXT_FULL;
    if (!outside()) {
      done = true;
    } else if (GetThreadContext(h, &c) && IsProgram(c.Rip)) {
      // (Not amid code that the engine made: that keeps things where a handler would do so too.)
      CONTEXT to = c;
      to.ContextFlags = CONTEXT_CONTROL;
      to.Rip = reinterpret_cast<uint64_t>(LeaveGuest);
      done = SetThreadContext(h, &to);
      if (done) TakeOut(t, c);
    }
    ResumeThread(h);
  }
  CloseHandle(h);
  return done;
}

DWORD WINAPI Messenger(void*) {
  std::set<Thread*> now;
  for (;;) {
    {
      Lock lock(&g_calls_lock);
      while (now.empty() && g_calls.empty()) SleepConditionVariableSRW(&g_calls_came, &g_calls_lock, INFINITE, 0);
      now.merge(g_calls);
      g_calls.clear();
    }
    std::erase_if(now, Fetch);
    // (Such a thread was in code of the engine or of Windows just then, or amid code that the engine made: soon again.)
    if (!now.empty()) WaitUntil(nullptr, Nanoseconds(1) + 500000);
  }
}
}  // namespace

std::atomic<uint64_t> g_fs_cleared{0};
uint8_t g_shake = 0;

int g_wanted = 0;

void Interrupt(Thread* t) {
  Lock lock(&g_calls_lock);
  g_calls.insert(t);
  WakeConditionVariable(&g_calls_came);
}

void Rests() {
  g_rests++;
  WakeByAddressAll(&g_rests);
}

void ComesIn(Thread* t) {
  for (;;) {
    __atomic_store_n(&t->place, kInEngine, __ATOMIC_SEQ_CST);
    if (__atomic_load_n(&t->gone, __ATOMIC_SEQ_CST)) EndHostThread();
    if (MayGo(t)) return;
    __atomic_store_n(&t->place, kWaits, __ATOMIC_SEQ_CST);
    if (__atomic_load_n(&g_wanted, __ATOMIC_SEQ_CST)) Rests();  // (somebody may have seen it inside)
    int alone = g_alone;
    if (alone != 0 && alone != t->tid) WaitOnAddress(&g_alone, &alone, sizeof alone, INFINITE);
    else WantsIn(t);
  }
}

void WaitChanged(CONDITION_VARIABLE* changed, SRWLOCK* lock) {
  Thread* t = CurrentThread();
  if (t) {
    __atomic_store_n(&t->place, kWaits, __ATOMIC_SEQ_CST);
    if (__atomic_load_n(&g_wanted, __ATOMIC_SEQ_CST)) Rests();
  }
  SleepConditionVariableSRW(changed, lock, INFINITE, 0);
  if (t == nullptr) return;
  __atomic_store_n(&t->place, kInEngine, __ATOMIC_SEQ_CST);
  if (MayGo(t) && !__atomic_load_n(&t->gone, __ATOMIC_SEQ_CST)) return;
  ReleaseSRWLockExclusive(lock);
  ComesIn(t);
  AcquireSRWLockExclusive(lock);
}

bool StopOthers(Thread* t) {
  for (int none = 0; !g_alone.compare_exchange_strong(none, t->tid); none = 0) {
    if (none == t->tid) {
      g_turns++;
      return true;
    }
    ComesIn(t);  // another one is alone now
  }
  g_turns = 1;
  if (Still(t)) return true;
  LetOthersGo(t);
  return false;
}

void LetOthersGo(Thread*) {
  if (--g_turns > 0) return;
  {
    Lock lock(&g_touch);
    for (const Stopped& s : g_stopped[g_image]) {
      if (Called(s.thread)) Interrupt(s.thread);
      ResumeThread(s.host);
      CloseHandle(s.host);
    }
    g_stopped.erase(g_image);
  }
  TellKeeper();
  g_alone = 0;
  WakeByAddressAll(&g_alone);
}

void ThreadsInit() {
  // The generated code has these slot numbers in it.
  DWORD taken[64];
  int n = 0;
  for (;;) {
    DWORD slot = TlsAlloc();
    if (slot == TLS_OUT_OF_INDEXES || slot > kSlotTemp2) Die("thread slots are taken");
    if (slot < kSlotFsBase) taken[n++] = slot;
    if (slot == kSlotTemp2) break;
  }
  while (n > 0) TlsFree(taken[--n]);
  const HANDLE messenger = CreateThread(nullptr, 1 << 20, Messenger, nullptr, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr);
  if (messenger == nullptr) Die("no thread for signals: error %lu", GetLastError());
  SetThreadPriority(messenger, THREAD_PRIORITY_TIME_CRITICAL);  // (as the timers: timer.cc)
  CloseHandle(messenger);
  g_pid = GetCurrentProcessId();
}

Thread* CurrentThread() { return static_cast<Thread*>(TlsGetValue(kSlotThread)); }

Thread* NewThread(int tid) {
  Thread* t = static_cast<Thread*>(_aligned_malloc(sizeof(Thread), 64));
  memset(static_cast<void*>(t), 0, sizeof(Thread));
  t->entry = reinterpret_cast<void*>(SyscallEntry);
  t->tid = tid;
  t->host = GetCurrentThreadId();  // (Clone() changes it)
  t->event = CreateEventW(nullptr, FALSE, FALSE, nullptr);
  t->alt_flags = 2;  // SS_DISABLE
  t->wide_parts = WideParts();
  t->place = kInEngine;
  _fxsave64(t->fx);
  const uint32_t mxcsr = 0x1F80;
  memcpy(t->fx + 24, &mxcsr, 4);
  const uint16_t fcw = 0x37F;
  memcpy(t->fx, &fcw, 2);
  if (tid != 0) {
    Lock lock(&g_lock);
    g_threads[tid] = t;
  }
  return t;
}

Thread* FindThread(int tid) {
  Lock lock(&g_lock);
  auto it = g_threads.find(tid);
  return it == g_threads.end() ? nullptr : it->second;
}

std::vector<int> ThreadIds() {
  Lock lock(&g_lock);
  std::vector<int> out;
  for (const auto& [tid, t] : g_threads) out.push_back(tid);
  return out;
}

std::vector<int> ThreadsHere() {
  const Thread* me = CurrentThread();
  const uint32_t image = me ? me->image : 0;
  Lock lock(&g_lock);
  std::vector<int> out;
  for (const auto& [tid, t] : g_threads) {
    if (t->image == image) out.push_back(tid);
  }
  return out;
}

int64_t Priority(Thread* t, int which, int who, const int* wanted) {
  if (which < 0 || which > 2) return -kEINVAL;
  Lock lock(&g_lock);
  std::vector<Thread*> of;
  if (which == 0) {  // PRIO_PROCESS, which means one thread
    const auto it = g_threads.find(who);
    if (who == 0 || who == t->tid || (Plays(t) && who == ProcessOf(t))) {
      of.push_back(t);
    } else if (it != g_threads.end()) {
      of.push_back(it->second);
    }
  } else if (who == 0 || who == (which == 1 ? GroupOf(ProcessOf(t)) : static_cast<int64_t>(g_user))) {
    for (const auto& [tid, one] : g_threads) {  // (of the group or the user: only those of this process)
      if (one->image == t->image) of.push_back(one);
    }
  }
  if (of.empty()) return -kESRCH;
  int best = 19;
  for (Thread* one : of) {
    if (wanted != nullptr) {
      const int nice = std::clamp(*wanted, -20, 19);
      const HANDLE h = OpenThread(THREAD_SET_LIMITED_INFORMATION, FALSE, one->host);
      const bool given = h != nullptr && GivePriority(h, nice);
      if (h != nullptr) CloseHandle(h);
      if (!given) return -kESRCH;  // it has ended
      one->nice = nice;
    }
    best = std::min(best, one->nice);
  }
  return wanted != nullptr ? 0 : 20 - best;
}

int64_t Clone(Thread* t, uint64_t flags, uint64_t stack, uint64_t parent_tid, uint64_t child_tid,
              uint64_t tls) {
  constexpr uint64_t kVm = 0x100, kThread = 0x10000, kSetTls = 0x80000, kParentSetTid = 0x100000,
                     kChildClearTid = 0x200000, kChildSetTid = 0x1000000;
  if ((flags & 0x4100) == 0x4100 && !(flags & kThread)) return StartChild(t, stack);  // vfork
  // (CLONE_CHILD_CLEARTID changes a word of the child's memory when that is gone: nobody could see it)
  if ((flags & 0xFF) == 17 && !(flags & (kVm | kThread | 0x7C020000))) {
    return StartChild(t, stack, true, flags & kChildSetTid ? child_tid : 0);  // fork
  }
  if ((flags & (kVm | kThread)) != (kVm | kThread)) {
    Log("such processes are not supported (clone flags %llx)", flags);
    return -kENOSYS;
  }
  if (!(flags & 0x400)) Crashed(t);  // files of its own: only the handler of crashes wants that
  Thread* n = Twin(t);
  if (stack != 0) n->r.rsp = stack;
  if (flags & kSetTls) n->fs_base = tls;
  CommitMapping(n->r.rsp - 1);
  const HANDLE handle = Host(n);
  if (handle == nullptr) {
    Never(n);
    return -kEAGAIN;
  }
  const DWORD tid = n->host;
  n->tid = tid;
  if (flags & kChildClearTid) n->clear_tid = child_tid;
  if (flags & kParentSetTid) WriteGuest<int>(parent_tid, tid);
  if (flags & kChildSetTid) WriteGuest<int>(child_tid, tid);
  {
    Lock lock(&g_lock);
    g_threads[tid] = n;
  }
  ResumeThread(handle);
  CloseHandle(handle);
  return tid;
}

// The memory that is there is that of t's process.  From now on it is that of its child, and
// the one of t is kept until its next turn: so t must call ComesIn before anything else.
int64_t ForkThread(Thread* t, int pid, Child* child, uint64_t stack, uint64_t child_tid) {
  if (!HaveKeeper()) return -kEAGAIN;
  Thread* n = Twin(t);
  n->tid = pid;
  n->child = child;
  n->gs_base = t->gs_base;
  n->alt_stack = t->alt_stack;
  n->alt_size = t->alt_size;
  n->alt_flags = t->alt_flags;
  if (stack != 0) n->r.rsp = stack;
  const HANDLE handle = Host(n);
  if (handle == nullptr) {
    Never(n);
    return -kEAGAIN;
  }
  const bool still = StopOthers(t);
  if (!still || !KeepMemory(t->image)) {
    if (still) LetOthersGo(t);
    TerminateThread(handle, 0);  // (it has never run)
    CloseHandle(handle);
    Never(n);
    return -kEAGAIN;
  }
  static uint32_t last = 0;  // (only one thread is here)
  n->image = ++last;
  g_image = n->image;
  g_since = Nanoseconds(1);
  g_slice = kFirstSlice;
  if (child_tid != 0) WriteGuest<int>(child_tid, pid);
  {
    Lock lock(&g_lock);
    g_threads[pid] = n;
  }
  LetOthersGo(t);
  ResumeThread(handle);
  CloseHandle(handle);
  return pid;
}

void Leave(Thread* t) {
  Lock lock(&g_lock);
  g_threads.erase(t->tid);
}

void EndOthers(Thread* t) {
  if (ThreadsHere().size() < 2 || !StopOthers(t)) return;
  {
    Lock lock(&g_lock);
    std::erase_if(g_threads, [t](const auto& one) {
      Thread* other = one.second;
      if (other == t || other->image != t->image) return false;
      __atomic_store_n(&other->gone, true, __ATOMIC_SEQ_CST);  // (one that waits in the engine ends when it comes in)
      return true;
    });
  }
  {
    Lock lock(&g_touch);
    for (const Stopped& s : g_stopped[t->image]) {
      TerminateThread(s.host, 0);
      CloseHandle(s.host);
    }
    g_stopped.erase(t->image);
  }
  LetOthersGo(t);
}

void GoAway(Thread* t) {
  // A thread stays in memory: another one may just have found it.  It is small.
  CloseHandle(t->event);
  t->event = nullptr;
  Rests();
  EndHostThread();
}

void ExitThisThread(Thread* t, int code) {
  if (t->clear_tid != 0 && WriteGuest<int>(t->clear_tid, 0)) FutexWake(SharedKey(t->clear_tid), 1, ~0u);
  bool last = true;
  {
    Lock lock(&g_lock);
    for (const auto& [tid, other] : g_threads) last &= other == t || other->image != t->image;
    if (!last) g_threads.erase(t->tid);
  }
  if (!last) GoAway(t);
  if (t->child) EndChild(t, code);
  ExitAll(code & 0xFF);
}

void ExitAll(int code) {
  if (Thread* t = CurrentThread(); t && t->child == nullptr) ChildrenGoOn(t);
  ShellEnds();
  if (CutsLeft()) {
    EndViews();
    TryCuts();
  }
  TerminateProcess(GetCurrentProcess(), code);
  for (;;) Sleep(INFINITE);
}

void SetFsBase(Thread* t, uint64_t base) {
  t->fs_base = base;
  TlsSetValue(kSlotFsBase, reinterpret_cast<void*>(base));
}
bool g_uses_gs = false;
void SetGsBase(Thread* t, uint64_t base) {
  if (base != 0) g_uses_gs = true;
  t->gs_base = base;
  TlsSetValue(kSlotGsBase, reinterpret_cast<void*>(base));
}
