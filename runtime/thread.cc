// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

#include <immintrin.h>
#include <string.h>

#include <atomic>
#include <set>

#include "engine.h"

int g_pid;

namespace {
SRWLOCK g_lock = SRWLOCK_INIT;
std::map<int, Thread*> g_threads;

DWORD WINAPI Run(void* argument) {
  Thread* t = static_cast<Thread*>(argument);
  TlsSetValue(kSlotThread, t);
  TlsSetValue(kSlotGsBase, reinterpret_cast<void*>(t->gs_base));
  TlsSetValue(kSlotFsBase, reinterpret_cast<void*>(t->fs_base));
  ComesIn(t);
  GoesOut(t);
  EnterGuest(t);
}

std::atomic<int> g_alone = 0;  // the thread that all others wait for
int g_turns = 0;               // how often it asked for it: a child can have a child
std::vector<HANDLE> g_stopped;
}  // namespace

void ComesIn(Thread* t) {
  for (;;) {
    __atomic_store_n(&t->place, kInEngine, __ATOMIC_SEQ_CST);
    int alone = g_alone;
    if (alone == 0 || alone == t->tid) return;
    __atomic_store_n(&t->place, kWaits, __ATOMIC_SEQ_CST);
    WaitOnAddress(&g_alone, &alone, sizeof alone, INFINITE);
  }
}

void WaitChanged(CONDITION_VARIABLE* changed, SRWLOCK* lock) {
  Thread* t = CurrentThread();
  if (t) __atomic_store_n(&t->place, kWaits, __ATOMIC_SEQ_CST);
  SleepConditionVariableSRW(changed, lock, INFINITE, 0);
  if (t == nullptr) return;
  __atomic_store_n(&t->place, kInEngine, __ATOMIC_SEQ_CST);
  const int alone = g_alone;
  if (alone == 0 || alone == t->tid) return;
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
  std::set<Thread*> still;
  const uint64_t late = Nanoseconds(1) + 5000000000ull;
  for (;;) {
    std::vector<Thread*> all;
    {
      Lock lock(&g_lock);
      for (const auto& [tid, other] : g_threads) {
        if (other != t) all.push_back(other);
      }
    }
    Thread* moves = nullptr;
    for (Thread* other : all) {
      if (still.count(other)) continue;
      const int place = __atomic_load_n(&other->place, __ATOMIC_SEQ_CST);
      if (place == kWaits) continue;
      if (place == kInGuest) {
        // (It holds no lock of the engine, for all of those are taken inside.)
        if (HANDLE h = OpenThread(THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT, FALSE, other->host)) {
          CONTEXT c = {};
          c.ContextFlags = CONTEXT_CONTROL;
          if (SuspendThread(h) != static_cast<DWORD>(-1)) {
            if (GetThreadContext(h, &c) && __atomic_load_n(&other->place, __ATOMIC_SEQ_CST) == kInGuest && IsGuest(c.Rip)) {
              g_stopped.push_back(h);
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
      Log("no fork: thread %d (%s) does not come to a stop", moves->tid, moves->name);
      LetOthersGo(t);
      return false;
    }
    ::Sleep(all.size() > 1 ? 1 : 0);
  }
}

void LetOthersGo(Thread*) {
  if (--g_turns > 0) return;
  for (HANDLE h : g_stopped) {
    ResumeThread(h);
    CloseHandle(h);
  }
  g_stopped.clear();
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

int64_t Clone(Thread* t, uint64_t flags, uint64_t stack, uint64_t parent_tid, uint64_t child_tid,
              uint64_t tls) {
  constexpr uint64_t kVm = 0x100, kThread = 0x10000, kSetTls = 0x80000, kParentSetTid = 0x100000,
                     kChildClearTid = 0x200000, kChildSetTid = 0x1000000;
  if ((flags & 0x4100) == 0x4100 && !(flags & kThread)) return StartChild(t, stack);  // vfork
  if ((flags & 0xFF) == 17 && !(flags & (kVm | kThread | 0x7C020000))) {
    return StartChild(t, stack, true, flags & kChildSetTid ? child_tid : 0);  // fork
  }
  if ((flags & (kVm | kThread)) != (kVm | kThread)) {
    Log("such processes are not supported (clone flags %llx)", flags);
    return -kENOSYS;
  }
  if (!(flags & 0x400)) Crashed(t);  // files of its own: only the handler of crashes wants that
  Thread* n = NewThread(0);
  n->r = t->r;
  memcpy(n->fx, t->fx, sizeof n->fx);
  n->r.rax = 0;
  if (stack != 0) n->r.rsp = stack;
  n->fs_base = flags & kSetTls ? tls : t->fs_base;
  n->gs_base = 0;
  n->signal_mask = t->signal_mask;
  n->acts_as = t->acts_as;
  memcpy(n->name, t->name, sizeof n->name);
  CommitMapping(n->r.rsp - 1);
  DWORD tid;
  HANDLE handle = CreateThread(nullptr, 8 << 20, Run, n,  // (the driver of a graphics card needs much)
                               CREATE_SUSPENDED | STACK_SIZE_PARAM_IS_A_RESERVATION, &tid);
  if (handle == nullptr) {
    CloseHandle(n->event);
    _aligned_free(n);
    return -kEAGAIN;
  }
  n->tid = tid;
  n->host = tid;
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

void ExitThisThread(Thread* t) {
  bool last;
  {
    Lock lock(&g_lock);
    g_threads.erase(t->tid);
    last = g_threads.empty();
  }
  if (t->clear_tid != 0 && WriteGuest<int>(t->clear_tid, 0)) FutexWake(SharedKey(t->clear_tid), 1, ~0u);
  if (last) ExitAll(0);
  // `t` stays: another thread may just have found it.  It is small.
  CloseHandle(t->event);
  t->event = nullptr;
  TlsSetValue(kSlotThread, nullptr);
  ExitThread(0);
}

void ExitAll(int code) {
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
void SetGsBase(Thread* t, uint64_t base) {
  t->gs_base = base;
  TlsSetValue(kSlotGsBase, reinterpret_cast<void*>(base));
}
