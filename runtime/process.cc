// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Programs that a program starts.  vfork gives the child the memory and the
// thread of its parent until it runs another program, so it can be done here:
// the thread plays the child, with a file table of its own.  At exec, another
// android-run.exe starts, and the thread is the parent again.
//
// fork is the same, only that the memory is afterwards as it was before.  So the
// parent waits until its child runs a program or ends, and with it all its threads
// (StopOthers): what they wrote meanwhile would be lost.  Shells work with that; a
// child that goes on for long beside its parent does not.  One that keeps other
// threads waiting for more than kPatience is ended, as by SIGKILL, and the log says so.
//
// The end of a child is told to its parent with SIGCHLD, as shells need it: they wait
// for nothing else.  While a thread plays a child it is not the parent, so what there is
// to tell waits until it is that again.
#include "engine.h"

#include <string.h>

#include <algorithm>
#include <atomic>

struct Child {
  int pid;
  Regs regs;
  alignas(16) uint8_t fx[512];
  uint64_t fs_base, gs_base, signal_mask;
  uint64_t pending;  // signals for the parent, which are not for its child
  uint8_t pending_info[64][128];
  std::string cwd;
  void* fds;
  MemoryCopy* memory;
  void* actions;
  Child* outer;  // it is itself a child of one
  HANDLE timer = nullptr;
};

namespace {

SRWLOCK g_lock = SRWLOCK_INIT;
struct Started {
  HANDLE process = nullptr;
  bool ended = false;
  int status = 0;
  const Child* parent = nullptr;  // who can wait for it
  bool told = false;              // the parent has got its SIGCHLD, or wants none
  bool ours = false;              // StartAnother: nobody waits for it
};
std::map<int, Started> g_started;
Thread* g_player = nullptr;             // plays the child of a fork, and no other thread runs
int g_forks = 0;                        // how many of them, one in the other

// What wait and SIGCHLD say of a child.
void Report(int pid, int status, int (*info)[32]) {
  memset(*info, 0, sizeof *info);
  (*info)[0] = kSigChld;
  const bool goes_on = status == 0xFFFF, stopped = !goes_on && (status & 0xFF) == 0x7F, killed = status & 0x7F;
  (*info)[2] = goes_on ? 6 : stopped ? 5 : killed ? 2 : 1;  // CLD_CONTINUED, CLD_STOPPED, CLD_KILLED, CLD_EXITED
  (*info)[4] = pid;
  (*info)[5] = static_cast<int>(g_user);
  (*info)[6] = goes_on ? 18 : stopped ? status >> 8 : killed ? status & 0x7F : status >> 8;
}

// The thread of a process that gets its signals: the main one if it takes them now, or
// another that does.  None if all that could are playing a child.
Thread* WhoHears(const Child* process, int signal = kSigChld) {
  if (g_forks > 0) return g_player->child == process ? g_player : nullptr;
  Thread *takes = nullptr, *blocks = nullptr;
  for (int tid : ThreadIds()) {
    Thread* t = FindThread(tid);
    if (t == nullptr || t->child != process) continue;
    Thread** which = t->signal_mask & 1ull << (signal - 1) ? &blocks : &takes;
    if (*which == nullptr || tid == g_pid) *which = t;
  }
  return takes ? takes : blocks;
}

void TellParents() {
  Lock lock(&g_lock);
  for (auto& [pid, s] : g_started) {
    if (!s.ended || s.told) continue;
    Thread* t = WhoHears(s.parent);
    if (t == nullptr) continue;  // (BackToParent asks again)
    s.told = true;
    if (Ignores(t, kSigChld)) continue;
    int info[32];
    Report(pid, s.status, &info);
    SendSignal(t, kSigChld, info);
  }
}

constexpr DWORD kPatience = 15000;

void CALLBACK TooLong(void* tid, BOOLEAN) {
  Thread* t = FindThread(static_cast<int>(reinterpret_cast<intptr_t>(tid)));
  if (t == nullptr) return;
  Log("the child of a fork is ended: it ran no program for %lu s, and %s waits for it", kPatience / 1000, t->name);
  SendSignal(t, 9, nullptr);
}

constexpr int kECHILD = 10, kENOEXEC = 8, kE2BIG = 7;

int64_t BackToParent(Thread* t, int64_t result) {
  Child* c = t->child;
  DropFds(c->fds);
  if (c->timer) DeleteTimerQueueTimer(nullptr, c->timer, INVALID_HANDLE_VALUE);
  if (c->actions) DropActions(c->actions);
  {  // nobody waits for its children any more
    Lock lock(&g_lock);
    for (auto it = g_started.begin(); it != g_started.end();) {
      if (it->second.parent != c) {
        ++it;
        continue;
      }
      if (it->second.process) CloseHandle(it->second.process);
      if (it->second.ended) Reaped(it->first);
      it = g_started.erase(it);
    }
  }
  t->r = c->regs;
  memcpy(t->fx, c->fx, sizeof t->fx);
  SetFsBase(t, c->fs_base);
  SetGsBase(t, c->gs_base);
  if (c->memory) LoadMemory(c->memory);
  t->signal_mask = c->signal_mask;
  {  // It is the parent again, with the signals of that.
    Lock lock(&g_lock);
    t->child = c->outer;
    // (Beside a child of vfork other threads run, and may have sent it some more.)
    if (c->memory) __atomic_store_n(&t->pending, 0, __ATOMIC_SEQ_CST);
    for (int i = 0; i < 64; i++) {
      if (c->pending & 1ull << i) memcpy(t->pending_info[i], c->pending_info[i], sizeof t->pending_info[i]);
    }
    __atomic_or_fetch(&t->pending, c->pending, __ATOMIC_SEQ_CST);
    if (c->memory && --g_forks == 0) g_player = nullptr;
  }
  if (c->memory) LetOthersGo(t);
  ChangeDir(c->cwd);
  delete c;
  SignalsArrive();
  TellParents();
  return result;
}

// Programs that a program started end with it.
HANDLE Job() {
  static const HANDLE job = [] {
    HANDLE j = CreateJobObjectW(nullptr, nullptr);
    JOBOBJECT_EXTENDED_LIMIT_INFORMATION limit = {};
    limit.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
    SetInformationJobObject(j, JobObjectExtendedLimitInformation, &limit, sizeof limit);
    return j;
  }();
  return job;
}

struct Pump {
  HANDLE pipe;
  FileRef file;
};

DWORD WINAPI ToChild(void* argument) {
  Pump* p = static_cast<Pump*>(argument);
  std::vector<char> data(65536);
  for (;;) {
    const int64_t n = p->file->Read(data.data(), data.size(), -1);
    if (n == -kEAGAIN) {
      Sleep(10);
      continue;
    }
    DWORD done;
    if (n <= 0 || !WriteFile(p->pipe, data.data(), static_cast<DWORD>(n), &done, nullptr)) break;
  }
  CloseHandle(p->pipe);
  delete p;
  return 0;
}

DWORD WINAPI FromChild(void* argument) {
  Pump* p = static_cast<Pump*>(argument);
  std::vector<char> data(65536);
  DWORD n;
  while (ReadFile(p->pipe, data.data(), static_cast<DWORD>(data.size()), &n, nullptr)) {
    for (DWORD at = 0; at < n;) {
      const int64_t done = p->file->Write(data.data() + at, n - at, -1);
      if (done == -kEAGAIN) {
        Sleep(10);
      } else if (done <= 0) {
        break;  // nobody reads it; the program goes on
      } else {
        at += static_cast<DWORD>(done);
      }
    }
  }
  CloseHandle(p->pipe);
  delete p;
  return 0;
}

struct Watched {
  int pid;
  HANDLE process;
  std::vector<HANDLE> pumps;  // of its output
  HANDLE event;               // its own, there before it is
};

DWORD WINAPI Watch(void* argument) {
  Watched* w = static_cast<Watched*>(argument);
  WaitForSingleObject(w->process, INFINITE);  // (a handle of its own)
  // All that it said is there before its end is.
  for (HANDLE pump : w->pumps) {
    WaitForSingleObject(pump, 2000);
    CloseHandle(pump);
  }
  DWORD code = 0;
  GetExitCodeProcess(w->process, &code);
  CloseHandle(w->event);
  LeaveTerminals(GetProcessId(w->process));
  const int killed = WhatKilled(w->pid);
  if (w->pid != g_pid) HandOver(w->pid, 0);
  {
    Lock lock(&g_lock);
    const auto it = g_started.find(w->pid);
    if (it != g_started.end() && it->second.ours) {
      CloseHandle(it->second.process);
      g_started.erase(it);
      Reaped(w->pid);
    } else if (it != g_started.end()) {
      it->second.ended = true;
      it->second.status = killed ? killed : static_cast<int>(code & 0xFF) << 8;
    }
  }
  CloseHandle(w->process);
  TellParents();
  FileChanged();
  delete w;
  return 0;
}

bool ReadList(uint64_t at, std::vector<std::string>* out) {
  if (at == 0) return true;
  for (;; at += 8) {
    uint64_t p;
    std::string text;
    if (!ReadGuest(at, &p)) return false;
    if (p == 0) return true;
    if (!ReadString(p, &text)) return false;
    out->push_back(std::move(text));
  }
}

HANDLE Shared(HANDLE h) {
  HANDLE out = nullptr;
  const HANDLE me = GetCurrentProcess();
  return DuplicateHandle(me, h, me, &out, 0, TRUE, DUPLICATE_SAME_ACCESS) ? out : nullptr;
}

// What main() reads: the program, the folder, who it is, its words and its environment.
bool WriteTask(const std::vector<std::string>& all, std::wstring* name) {
  static std::atomic<int> number = 0;
  const std::wstring file = TemporaryFolder() + L"run" + std::to_wstring(GetCurrentProcessId()) + L"-" + std::to_wstring(number++) + L".tmp";
  std::string text;
  for (const std::string& s : all) text += s + '\0';
  HANDLE h = CreateFileW(file.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_NEW, FILE_ATTRIBUTE_TEMPORARY, nullptr);
  if (h == INVALID_HANDLE_VALUE) {
    Log("no file for a new program: error %lu", GetLastError());
    return false;
  }
  DWORD n;
  const bool good = WriteFile(h, text.data(), static_cast<DWORD>(text.size()), &n, nullptr);
  CloseHandle(h);
  *name = file;
  return good;
}

int64_t Start(std::string program, std::vector<std::string> words, std::vector<std::string> environment,
              const Child* parent, int pid, bool ours = false) {
  // Which program it is, also for scripts.
  for (int depth = 0;; depth++) {
    Stat s;
    if (int64_t e = StatPath(-100, program, true, &s)) return e;
    if ((s.mode & 0170000) != 0100000) return -kEACCES;
    FileRef file;
    if (int64_t e = OpenPath(-100, program, 0, 0, &file)) return e;
    char head[256] = {};
    const int64_t n = file->Read(head, sizeof head - 1, 0);
    if (n >= 20 && memcmp(head, "\177ELF", 4) == 0) {
      if (head[4] != 2) return -kENOEXEC;  // 64 bits
      if (head[18] == 62) break;           // x86
      // A program for ARM64, which some apps have beside their libraries: the translator runs it.
      static const std::string kTranslator = "/system/bin/berberis_program_runner_arm64";
      Stat there;
      if (static_cast<uint8_t>(head[18]) != 183 || StatPath(-100, kTranslator, true, &there) != 0) return -kENOEXEC;
      words.empty() ? words.push_back(program) : void(words[0] = program);
      words.insert(words.begin(), kTranslator);
      // What is for the linker is for that of ARM64, not for the translator's own.
      for (std::string& e : environment) {
        for (const char* name : {"LD_LIBRARY_PATH=", "LD_PRELOAD=", "LD_DEBUG=", "LD_CONFIG_FILE="}) {
          if (e.compare(0, strlen(name), name) == 0) {
            e.insert(0, "BERBERIS_GUEST_");
            break;
          }
        }
      }
      program = kTranslator;
      continue;
    }
    if (n < 3 || head[0] != '#' || head[1] != '!' || depth > 3) return -kENOEXEC;
    std::string line(head + 2, strcspn(head + 2, "\n"));
    line.erase(0, line.find_first_not_of(" \t"));
    const size_t space = line.find_first_of(" \t");
    std::vector<std::string> now = {line.substr(0, space)};
    if (space != std::string::npos) {
      std::string option = line.substr(line.find_first_not_of(" \t", space));
      option.erase(option.find_last_not_of(" \t\r") + 1);
      if (!option.empty()) now.push_back(option);
    }
    now.push_back(program);
    if (words.size() > 1) now.insert(now.end(), words.begin() + 1, words.end());
    program = now[0];
    words = now;
  }
  if (words.empty()) words.push_back(program);

  // A terminal goes to it by its number; what is the same file here is the same there.
  FileRef files[3] = {GetFile(0), GetFile(1), GetFile(2)};
  std::string terminals[3];
  for (int i = 0; i < 3; i++) {
    if (!files[i] || files[i]->Terminal() < 0) continue;
    terminals[i] = std::to_string(files[i]->Terminal());
    for (int j = 0; j < i; j++) {
      if (files[j] == files[i]) terminals[i] = "=" + std::to_string(j);
    }
  }
  // As those that the zygote makes, a process of an app starts as root, and becomes the user that it is made for.
  std::vector<std::string> task = {program, CurrentDir(), std::to_string(ours ? 0 : g_user), std::to_string(ours ? 0 : g_group), OnlyApp(),
                                   std::to_string(pid), terminals[0], terminals[1], terminals[2], ours ? "1" : "0",
                                   std::to_string(words.size())};
  task.insert(task.end(), words.begin(), words.end());
  task.insert(task.end(), environment.begin(), environment.end());
  std::wstring name;
  WireServes();  // (it may call us through binder)
  if (!WriteTask(task, &name)) return -kENOMEM;

  HANDLE std_handles[3] = {};
  std::vector<HANDLE> close, threads;
  SECURITY_ATTRIBUTES inherit = {sizeof inherit, nullptr, TRUE};
  for (int i = 0; i < 3; i++) {
    if (i == 2 && files[2] && files[2] == files[1] && terminals[2].empty()) {
      std_handles[2] = std_handles[1];
      continue;
    }
    if (files[i] && files[i]->Stream()) {
      std_handles[i] = Shared(files[i]->Stream());
    } else if (i == 2 && !terminals[i].empty() && GetStdHandle(STD_ERROR_HANDLE)) {
      std_handles[i] = Shared(GetStdHandle(STD_ERROR_HANDLE));  // only for what the engine says there
    } else if (!files[i] || files[i]->path == "/dev/null" || !terminals[i].empty()) {
      std_handles[i] = CreateFileW(L"NUL", GENERIC_READ | GENERIC_WRITE, 3, &inherit, OPEN_EXISTING, 0, nullptr);
    } else {
      HANDLE reader, writer;
      if (!CreatePipe(&reader, &writer, nullptr, 65536)) continue;
      const HANDLE theirs = i == 0 ? reader : writer, ours = i == 0 ? writer : reader;
      std_handles[i] = Shared(theirs);
      CloseHandle(theirs);
      const HANDLE thread = CreateThread(nullptr, 0, i == 0 ? ToChild : FromChild, new Pump{ours, files[i]}, 0, nullptr);
      if (i == 0) {
        CloseHandle(thread);
      } else {
        threads.push_back(thread);
      }
    }
    if (std_handles[i]) close.push_back(std_handles[i]);
  }

  wchar_t own[MAX_PATH * 4];
  GetModuleFileNameW(nullptr, own, MAX_PATH * 4);
  std::wstring root = HostRoot();
  while (!root.empty() && root.back() == L'\\') root.pop_back();
  std::wstring line = L"\"" + std::wstring(own) + L"\" \"" + root + L"\" \"@" + name + L"\"";

  STARTUPINFOEXW info = {};
  info.StartupInfo.cb = sizeof info;
  info.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
  info.StartupInfo.hStdInput = std_handles[0];
  info.StartupInfo.hStdOutput = std_handles[1];
  info.StartupInfo.hStdError = std_handles[2];
  SIZE_T size = 0;
  InitializeProcThreadAttributeList(nullptr, 1, 0, &size);
  std::vector<char> attributes(size);
  info.lpAttributeList = reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(attributes.data());
  InitializeProcThreadAttributeList(info.lpAttributeList, 1, 0, &size);
  if (!close.empty()) {
    UpdateProcThreadAttribute(info.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST, close.data(),
                              close.size() * sizeof(HANDLE), nullptr, nullptr);
  }
  PROCESS_INFORMATION made = {};
  // Android's compiler works while the person does something else.
  const bool aside = program.size() > 8 && program.compare(program.size() - 9, 9, "dex2oat64") == 0;
  const DWORD how = EXTENDED_STARTUPINFO_PRESENT | CREATE_SUSPENDED | (GetConsoleWindow() ? 0 : CREATE_NO_WINDOW) |
                    (aside ? BELOW_NORMAL_PRIORITY_CLASS : 0);
  const bool good = CreateProcessW(own, line.data(), FamilyRights(), nullptr, !close.empty(), how, nullptr, nullptr,
                                   &info.StartupInfo, &made);
  const DWORD error = GetLastError();
  DeleteProcThreadAttributeList(info.lpAttributeList);
  for (HANDLE h : close) CloseHandle(h);
  if (!good) {
    Log("cannot start %s: error %lu", program.c_str(), error);
    for (HANDLE h : threads) CloseHandle(h);
    DeleteFileW(name.c_str());
    return error == ERROR_FILENAME_EXCED_RANGE ? -kE2BIG : -kEAGAIN;
  }
  AssignProcessToJobObject(Job(), made.hProcess);
  {
    Lock lock(&g_lock);
    g_started[pid] = {made.hProcess, false, 0, parent, ours, ours};
  }
  const HANDLE event = ProcessEvent(made.dwProcessId);
  HandOver(pid, made.dwProcessId);
  for (int i = 0; i < 3; i++) {
    if (!terminals[i].empty() && terminals[i][0] != '=') GiveTerminal(files[i]->Terminal(), made.dwProcessId);
  }
  HANDLE watched = nullptr;
  DuplicateHandle(GetCurrentProcess(), made.hProcess, GetCurrentProcess(), &watched, 0, FALSE, DUPLICATE_SAME_ACCESS);
  CloseHandle(CreateThread(nullptr, 0, Watch, new Watched{pid, watched, threads, event}, 0, nullptr));
  ResumeThread(made.hThread);
  CloseHandle(made.hThread);
  return 0;
}

// wanted: as for wait4, where 0 is already the own group.
bool Meant(int pid, int wanted) { return wanted == -1 || (wanted > 0 ? pid == wanted : GroupOf(pid) == -wanted); }

// The child that has ended (or 0), and whether there is any to wait for.
int Ended(const Child* parent, int wanted, bool keep, int* status, bool* any) {
  Lock lock(&g_lock);
  *any = false;
  for (auto it = g_started.begin(); it != g_started.end(); ++it) {
    if (it->second.parent != parent || it->second.ours || !Meant(it->first, wanted)) continue;
    *any = true;
    if (!it->second.ended) continue;
    const int pid = it->first;
    *status = it->second.status;
    if (!keep) {
      if (it->second.process) CloseHandle(it->second.process);
      g_started.erase(it);
      Reaped(pid);
    }
    return pid;
  }
  return 0;
}

// The child that was stopped or goes on, if the program asked for such.
int Changed(const Child* parent, int wanted, int options, int* status) {
  if (!(options & (kStopped | kGoesOn))) return 0;
  Lock lock(&g_lock);
  for (const auto& [pid, s] : g_started) {
    if (s.parent != parent || s.ours || s.ended || !Meant(pid, wanted)) continue;
    int signal = 0;
    const int news = News(pid, options, options & 0x01000000, &signal);
    if (news == 0) continue;
    *status = news == kStopped ? signal << 8 | 0x7F : 0xFFFF;
    return pid;
  }
  return 0;
}

int64_t Await(Thread* t, int wanted, int options, int* status) {
  if (wanted == 0) wanted = -GroupOf(ProcessOf(t));
  for (;;) {
    const uint32_t seen = FileChanges();
    bool any;
    if (int pid = Ended(t->child, wanted, options & 0x01000000, status, &any)) return pid;
    if (int pid = Changed(t->child, wanted, options, status)) return pid;
    if (!any) return -kECHILD;
    if (options & 1) return 0;  // WNOHANG
    if (t->pending & ~t->signal_mask) return -kEINTR;
    WaitForFileChange(seen, UINT64_MAX);
  }
}

}  // namespace

int ProcessOf(const Thread* t) { return t && t->child ? t->child->pid : g_pid; }

Thread* WhoListens(Thread* t, int signal) {
  Lock lock(&g_lock);
  Thread* hears = WhoHears(t->child, signal);
  return hears ? hears : t;
}

void SignalsArrive() {
  Lock lock(&g_lock);
  std::map<int, const Child*> all = {{g_pid, nullptr}};
  for (int tid : ThreadIds()) {
    Thread* t = FindThread(tid);
    for (const Child* c = t ? t->child : nullptr; c; c = c->outer) all[c->pid] = c;
  }
  for (const auto& [pid, process] : all) {
    if (WhoHears(process) == nullptr) continue;  // (BackToParent asks again)
    uint64_t signals = TakeSignals(pid, UINT64_MAX);
    const bool goes_on = signals & 1ull << 17;
    for (; signals != 0; signals &= signals - 1) {
      const int signal = __builtin_ctzll(signals) + 1;
      Thread* t = WhoHears(process, signal);
      int info[32] = {signal};  // SI_USER
      if (!Ignores(t, signal)) SendSignal(t, signal, info);
    }
    if (goes_on) NoteSignal(18);  // (after those that would stop it)
  }
}

int64_t StartChild(Thread* t, uint64_t stack, bool fork, uint64_t child_tid) {
  const int pid = NewProcess(ProcessOf(t));
  if (pid < 0) return pid;
  MemoryCopy* memory = nullptr;
  if (fork) {
    if (!StopOthers(t)) {
      Reaped(pid);
      return -kEAGAIN;
    }
    memory = SaveMemory();
    if (memory == nullptr) {
      LetOthersGo(t);
      Reaped(pid);
      return -kEAGAIN;
    }
  }
  Child* c = new Child;
  c->pid = pid;
  c->memory = memory;
  c->actions = fork ? CopyActions() : nullptr;
  c->outer = t->child;
  c->regs = t->r;
  memcpy(c->fx, t->fx, sizeof c->fx);
  c->fs_base = t->fs_base;
  c->gs_base = t->gs_base;
  c->signal_mask = t->signal_mask;
  c->cwd = CurrentDir();
  c->fds = CopyFds();
  {  // What was sent to the parent is not for the child.
    Lock lock(&g_lock);
    c->pending = __atomic_exchange_n(&t->pending, 0, __ATOMIC_SEQ_CST);
    memcpy(c->pending_info, t->pending_info, sizeof c->pending_info);
    t->child = c;
    if (fork) {
      g_player = t;
      g_forks++;
    }
  }
  if (fork && ThreadIds().size() > 1) {
    CreateTimerQueueTimer(&c->timer, nullptr, TooLong, reinterpret_cast<void*>(static_cast<intptr_t>(t->tid)), kPatience, 0,
                          WT_EXECUTEONLYONCE);
  }
  if (stack != 0) t->r.rsp = stack;
  if (child_tid != 0) WriteGuest(child_tid, pid);
  return 0;
}

int64_t EndChild(Thread* t, int code, int signal) {
  const int pid = t->child->pid;
  HandOver(pid, 0);
  {
    Lock lock(&g_lock);
    Started s;
    s.ended = true;
    s.status = (code & 0xFF) << 8 | signal;
    s.parent = t->child->outer;
    g_started[pid] = s;
  }
  return BackToParent(t, pid);
}

int64_t Execute(Thread* t, const std::string& program, uint64_t words_at, uint64_t environment_at) {
  std::vector<std::string> words, environment;
  if (!ReadList(words_at, &words) || !ReadList(environment_at, &environment)) return -kEFAULT;
  const int pid = ProcessOf(t);
  if (int64_t e = Start(program, words, environment, t->child ? t->child->outer : nullptr, pid)) return e;
  if (t->child) return BackToParent(t, pid);
  // The program becomes another one, which has its number and gets its signals.
  int status = 0;
  while (Await(t, pid, 0x01000000, &status) == -kEINTR) t->pending = 0;
  ExitAll(status & 0x7F ? 128 + (status & 0x7F) : status >> 8);
}

int64_t StartAnother(const std::string& last, const std::vector<std::string>& more) {
  std::vector<std::string> words;
  for (size_t at = 0, end; (end = g_command_line.find('\0', at)) != std::string::npos; at = end + 1) {
    words.push_back(g_command_line.substr(at, end - at));
    if (words.back() != last) continue;
    words.insert(words.end(), more.begin(), more.end());
    const int pid = NewProcess(g_pid);
    if (pid < 0) return pid;
    const int64_t e = Start(g_program, words, g_environment, nullptr, pid, true);
    if (e != 0) Reaped(pid);
    return e != 0 ? e : pid;
  }
  return -kEINVAL;
}

int64_t WaitChild(Thread* t, int wanted, uint64_t status_at, int options) {
  int status = 0;
  const int64_t pid = Await(t, wanted, options, &status);
  if (pid > 0 && status_at != 0 && !WriteGuest(status_at, status)) return -kEFAULT;
  return pid;
}

int64_t WaitId(Thread* t, int kind, int wanted, uint64_t info_at, int options) {
  if (kind < 0 || kind > 2) return -kECHILD;  // P_ALL, P_PID, P_PGID
  int status = 0;
  const int64_t pid = Await(t, kind == 0 ? -1 : kind == 1 ? wanted : -wanted, options, &status);
  if (pid < 0) return pid;
  int info[32] = {};
  if (pid > 0) Report(static_cast<int>(pid), status, &info);
  return info_at == 0 || WriteGuest(info_at, info) ? 0 : -kEFAULT;
}

int64_t Kill(Thread* t, int pid, int signal) {
  const int self = ProcessOf(t);
  if (pid == self) return SendSignal(WhoListens(t, signal), signal, nullptr);
  if (signal == 9) {  // A child ends, whatever it does.
    Lock lock(&g_lock);
    const auto it = g_started.find(pid);
    if (it != g_started.end() && !it->second.ended && it->second.process) {
      KilledBy(pid, 9);
      TerminateProcess(it->second.process, 128 + 9);
      return 0;
    }
  }
  return SignalProcesses(self, pid, signal);
}
