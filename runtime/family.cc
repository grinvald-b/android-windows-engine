// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The processes of an app, as they know each other: numbers, groups and sessions, which one is
// stopped, and signals from one to another.  Windows has none of these, so they are in memory that
// all of them share.  (In a box its name is that of the box: apps do not see each other there.)
//
// The first program of a family has the number that Windows gave it.  A child gets its own when it
// is born, before any program of Windows runs for it, and keeps it: numbers of Windows are multiples
// of four, and those are not.
#include "engine.h"

#include <stdio.h>
#include <string.h>

#include <atomic>

namespace {

struct Entry {
  int pid;  // 0: free
  int family;  // the first one of them
  int parent, group, session;
  int terminal;    // the number of its /dev/pts/..., or -1
  DWORD host;      // the process of Windows that runs it, or 0 when it has ended
  uint64_t pending;
  int killed_by;   // the signal that ended it
  int stopped_by;  // it stands still because of this one
  int news;        // what no wait has told yet: kStopped or kGoesOn
  char name[80];   // the first of its words, for the others
};
struct Shared {
  int last;  // number that was given
  Entry all[500];
};

Shared* g_shared;
HANDLE g_mutex, g_event;
struct Orders {
  uint32_t continues = 0;  // how often it was told to go on
  uint32_t stopped_at = 0;  // which of them came before the last order to stop
};
SRWLOCK g_orders_lock = SRWLOCK_INIT;
CONDITION_VARIABLE g_goes_on = CONDITION_VARIABLE_INIT;
std::map<int, Orders> g_orders;  // of this program and of its children that live here

std::wstring EventName(DWORD host) { return L"Local\\engine-process-" + std::to_wstring(host); }

class Table {
 public:
  Table() { WaitForSingleObject(g_mutex, INFINITE); }  // (one that was abandoned is whole: all changes are single)
  ~Table() { ReleaseMutex(g_mutex); }
  Table(const Table&) = delete;
};

Entry* Find(int pid) {
  for (Entry& e : g_shared->all) {
    if (e.pid == pid && pid != 0) return &e;
  }
  return nullptr;
}

Entry* Free() {
  for (Entry& e : g_shared->all) {
    if (e.pid == 0) return &e;
  }
  // Those whose programs were ended from outside, and nobody asked for them.
  Entry* found = nullptr;
  for (Entry& e : g_shared->all) {
    if (e.host != 0 && ProcessLives(e.host)) continue;
    const Entry* parent = Find(e.parent);
    if (e.host == 0 && parent && ProcessLives(parent->host)) continue;  // it can still be asked for
    e = Entry();
    found = &e;
  }
  return found;
}

void CALLBACK Arrived(void*, BOOLEAN) {
  SignalsArrive();
  FileChanged();
}

// A group that nobody of its session looks after would never go on.
bool Orphaned(int group) {
  for (const Entry& e : g_shared->all) {
    if (e.pid == 0 || e.group != group || e.host == 0) continue;
    const Entry* parent = Find(e.parent);
    if (parent && parent->host != 0 && parent->group != group && parent->session == e.session) return false;
  }
  return true;
}

}  // namespace

bool OrphanedGroup(int group) {
  Table table;
  return Orphaned(group);
}

HANDLE ProcessEvent(DWORD host) {
  const HANDLE h = CreateEventW(nullptr, FALSE, FALSE, EventName(host).c_str());
  if (h == nullptr) Log("no event for process %lu: error %lu", host, GetLastError());
  return h;
}

bool ProcessLives(DWORD host) {
  if (host == GetCurrentProcessId()) return true;
  const HANDLE h = OpenEventW(SYNCHRONIZE, FALSE, EventName(host).c_str());
  if (h == nullptr) return GetLastError() != ERROR_FILE_NOT_FOUND;
  CloseHandle(h);
  return true;
}

void WakeProcess(DWORD host) {
  if (host == GetCurrentProcessId()) {
    Arrived(nullptr, FALSE);
    return;
  }
  const HANDLE h = OpenEventW(EVENT_MODIFY_STATE, FALSE, EventName(host).c_str());
  if (h == nullptr) return;  // it has ended
  SetEvent(h);
  CloseHandle(h);
}

void JoinFamily() {
  g_mutex = CreateMutexW(nullptr, FALSE, L"Local\\engine-family-lock-2");
  const HANDLE memory = CreateFileMappingW(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0, sizeof(Shared), L"Local\\engine-family-2");
  g_shared = memory ? static_cast<Shared*>(MapViewOfFile(memory, FILE_MAP_ALL_ACCESS, 0, 0, sizeof(Shared))) : nullptr;
  if (g_mutex == nullptr || g_shared == nullptr) Die("no memory that processes share: error %lu", GetLastError());
  const DWORD host = GetCurrentProcessId();
  g_event = ProcessEvent(host);
  {
    Table table;
    Entry* e = Find(g_pid);
    // The first one, and not a child, has its number from Windows.  (An old one may have had the same.)
    if (e == nullptr || g_pid == static_cast<int>(host)) {
      if (e == nullptr) e = Free();
      if (e == nullptr) Die("too many processes");
      *e = {g_pid, g_pid, 1, g_pid, g_pid, -1, host};
    }
  }
  HANDLE wait;
  RegisterWaitForSingleObject(&wait, g_event, Arrived, nullptr, INFINITE, WT_EXECUTEDEFAULT);
}

void SayName(const std::string& name) {
  Table table;
  if (Entry* e = Find(g_pid)) snprintf(e->name, sizeof e->name, "%s", name.c_str());
}

std::vector<Relative> Relatives() {
  Table table;
  std::vector<Relative> all;
  const Entry* me = Find(g_pid);
  if (me == nullptr) return all;
  for (const Entry& e : g_shared->all) {
    if (e.pid == 0 || e.family != me->family || e.host == 0 || !ProcessLives(e.host)) continue;
    all.push_back({e.pid, e.parent, e.group, e.session, e.terminal, e.stopped_by != 0, e.name});
  }
  return all;
}

DWORD FirstProcess() {
  Table table;
  const Entry* me = Find(g_pid);
  const Entry* first = me ? Find(me->family) : nullptr;
  return first ? first->host : 0;
}

int NewProcess(int parent) {
  Table table;
  const Entry* p = Find(parent);
  Entry* e = p ? Free() : nullptr;
  if (e == nullptr) return -kEAGAIN;
  int& last = g_shared->last;
  do {
    last = last < 1002 || last > 4000000 ? 1002 : last + 4;
  } while (Find(last));
  *e = {last, p->family, parent, p->group, p->session, p->terminal, GetCurrentProcessId()};
  memcpy(e->name, p->name, sizeof e->name);  // (until it begins with its own program)
  return last;
}

void HandOver(int pid, DWORD host) {
  Table table;
  if (Entry* e = Find(pid)) e->host = host;
}

void Reaped(int pid) {
  Table table;
  if (Entry* e = Find(pid)) *e = Entry();
}

void KilledBy(int pid, int signal) {
  Table table;
  if (Entry* e = Find(pid)) e->killed_by = signal;
}

int WhatKilled(int pid) {
  Table table;
  const Entry* e = Find(pid);
  return e ? e->killed_by : 0;
}

int ParentOf(int pid) {
  Table table;
  const Entry* e = Find(pid);
  // A child of one that has ended belongs to the first process of the phone.
  return e && Find(e->parent) ? e->parent : 1;
}

int GroupOf(int pid) {
  Table table;
  const Entry* e = Find(pid);
  return e ? e->group : -kESRCH;
}

int SessionOf(int pid) {
  Table table;
  const Entry* e = Find(pid);
  return e ? e->session : -kESRCH;
}

int TerminalOf(int pid) {
  Table table;
  const Entry* e = Find(pid);
  return e ? e->terminal : -1;
}

void SetTerminal(int session, int number) {
  Table table;
  for (Entry& e : g_shared->all) {
    if (e.pid != 0 && e.session == session) e.terminal = number;
  }
}

int64_t SetGroup(int self, int pid, int group) {
  if (group < 0) return -kEINVAL;
  if (pid == 0) pid = self;
  if (group == 0) group = pid;
  Table table;
  Entry* e = Find(pid);
  const Entry* me = Find(self);
  if (e == nullptr || me == nullptr || (pid != self && e->parent != self)) return -kESRCH;
  if (e->session == pid || e->session != me->session) return -kEPERM;
  e->group = group;
  return 0;
}

int64_t NewSession(int self) {
  Table table;
  Entry* e = Find(self);
  if (e == nullptr || e->group == self) return -kEPERM;
  e->group = e->session = self;
  e->terminal = -1;
  return self;
}

int64_t SignalProcesses(int self, int target, int signal) {
  if (signal < 0 || signal > 64) return -kEINVAL;
  bool found = false;
  std::vector<DWORD> hosts;
  {
    Table table;
    const Entry* me = Find(self);
    const int group = target == 0 && me ? me->group : target < -1 ? -target : 0;
    for (Entry& e : g_shared->all) {
      if (e.pid == 0) continue;
      const bool meant = target > 0 ? e.pid == target : group ? e.group == group : e.pid != self;
      if (!meant || me == nullptr || e.family != me->family) continue;  // (other apps are other users)
      if (e.host != 0 && !ProcessLives(e.host)) continue;
      found = true;
      if (signal == 0 || e.host == 0) continue;
      e.pending |= 1ull << (signal - 1);
      hosts.push_back(e.host);
    }
  }
  for (DWORD host : hosts) WakeProcess(host);
  return found ? 0 : -kESRCH;
}

uint64_t TakeSignals(int pid, uint64_t which) {
  Table table;
  Entry* e = Find(pid);
  if (e == nullptr) return 0;
  const uint64_t found = e->pending & which;
  e->pending &= ~which;
  return found;
}

// Signals of a process in the order in which they come.
void NoteSignal(int pid, int signal) {
  const bool stops = signal >= 19 && signal <= 22;
  if (!stops && signal != 18 && signal != 9) return;
  Lock lock(&g_orders_lock);
  Orders& o = g_orders[pid];
  if (stops) {
    o.stopped_at = o.continues;
    return;
  }
  o.continues++;
  WakeAllConditionVariable(&g_goes_on);
}

void StandStill(Thread* t, int signal) {
  const int pid = ProcessOf(t);
  int parent = 0;
  {
    Table table;
    Entry* e = Find(pid);
    if (e == nullptr || (signal != 19 && Orphaned(e->group))) return;
    if (Plays(t)) {
      Log("%s cannot stop: it is a part of its parent until it runs a program", t->name);
      return;
    }
    e->stopped_by = signal;
    e->news = kStopped;
    parent = e->parent;
  }
  // (While it is alone nothing runs here, and the other processes that live here must.)
  const bool alone = ThreadsHere().size() == ThreadIds().size() && StopOthers(t);
  SignalProcesses(pid, parent, kSigChld);
  {
    Waits waits;
    Lock lock(&g_orders_lock);
    const Orders& o = g_orders[pid];
    while (o.continues == o.stopped_at) SleepConditionVariableSRW(&g_goes_on, &g_orders_lock, INFINITE, 0);
  }
  {
    Table table;
    if (Entry* e = Find(pid)) {
      e->stopped_by = 0;
      e->news = kGoesOn;
    }
  }
  if (alone) LetOthersGo(t);
  SignalProcesses(pid, parent, kSigChld);
}

int News(int pid, int wanted, bool keep, int* signal) {
  Table table;
  Entry* e = Find(pid);
  if (e == nullptr || !(e->news & wanted)) return 0;
  const int news = e->news;
  *signal = e->stopped_by;
  if (!keep) e->news = 0;
  return news;
}
