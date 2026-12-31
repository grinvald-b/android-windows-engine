// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The calls of binder between two apps, each in a box of its own.  On a phone the kernel passes them on, and says
// who calls.  Here a process outside of all boxes does that, "the phone":
//
//   app A                              the phone                        app B, Google's services
//   its own Hub -- a relay  == pipe ==  Hub  == pipe ==  a relay -- its own Hub
//
//   - The phone has a Hub (binder.cc) in which each app is one process.  Windows tells it which box a pipe comes
//     from, so nobody can say that he is another app.  It starts an app that is called and does not run.
//   - The relay is in the first process of an app, and is one more process in the app's own Hub.  It has a stand-in
//     there for each object of others, and one in the phone for each object of the app that others know.  What is
//     asked of a stand-in it asks of the object itself, with all that comes with the question.
//   - A box gets no rights on the phone or on other boxes.  The phone takes open files out of the process that gives
//     them, and puts them into the one that gets them.
//
// The first object that an app sees of the phone, number 0 there, is the list of apps: an app says there what others
// may call (kPut), asks for that of another one (kFind), and of whom an object is that it got (kWhose).  Who reads all
// notifications asks for the names of all (kAll), and so do the keepers of contacts and calendars, for whom changes matter.
#include "engine.h"

#include <sddl.h>
#include <string.h>

#include <algorithm>
#include <atomic>
#include <set>

#include "binder.h"

namespace {

constexpr uint32_t kQuestions = 1, kNews = 2, kBoxOf = 3;  // what a connection is for
constexpr uint32_t kPut = 0x01000001, kFind = 0x01000002, kWhose = 0x01000003, kAll = 0x01000004;  // what the list of apps is asked (Door.java)
constexpr uint32_t kMostBytes = 4 << 20, kMostFiles = 256;
constexpr uint32_t kStatusOnly = 8, kSystem = 1000;        // TF_STATUS_CODE; the user of Android's own system
constexpr int32_t kDeadObject = -32, kFailedTransaction = INT32_MIN + 2;
constexpr DWORD kPatience = 60000, kRest = 20000, kLook = 250;
const char* const kGoogle[] = {"com.google.android.gms", "com.android.vending"};

bool OfGoogle(const std::string& app) { return app == kGoogle[0] || app == kGoogle[1]; }
// Android's own keepers of people and appointments (Guests.java).  They are of its image, and no app can take their place.
bool Keeps(const std::string& app) { return app == "com.android.providers.contacts" || app == "com.android.providers.calendar"; }

// ---------------------------------------------------------------- what goes over a pipe
struct Head {
  uint32_t size, files;
};
struct Sent {  // an open file; its path follows
  uint64_t handle;  // of the process that has it, or of the one that gets it; 0: none
  int64_t position;
  int32_t flags, seals;
  uint32_t path, unused;
};

bool SendAll(HANDLE pipe, const Packet& p, HANDLE to) {  // to: the process that gets the files, or null: it takes them
  const Head head = {static_cast<uint32_t>(p.bytes.size()), static_cast<uint32_t>(p.files.size())};
  std::string all(reinterpret_cast<const char*>(&head), sizeof head);
  all += p.bytes;
  for (const FileRef& f : p.files) {
    Sent s = {};
    HANDLE handle = f ? f->Handle() : nullptr;
    if (f && !handle) Log("%s cannot go to another app: it is no file of Windows", f->path.c_str());
    if (handle && to && !DuplicateHandle(GetCurrentProcess(), handle, to, &handle, 0, FALSE, DUPLICATE_SAME_ACCESS)) handle = nullptr;
    if (handle) {
      s = {reinterpret_cast<uint64_t>(handle), std::max<int64_t>(f->Seek(0, 1), 0), f->flags, f->seals, static_cast<uint32_t>(f->path.size())};
    }
    all.append(reinterpret_cast<const char*>(&s), sizeof s);
    if (handle) all += f->path;
  }
  return WriteAll(pipe, all.data(), all.size());
}

// Only files of the disk: nothing else that a process has is for others.
bool IsFile(HANDLE h) { return GetFileType(h) == FILE_TYPE_DISK; }

bool ReceiveAll(HANDLE pipe, Packet* p, HANDLE from) {  // from: the process that the files are taken from, or null: they are ours
  Head head;
  if (!ReadAll(pipe, &head, sizeof head) || head.size > kMostBytes || head.files > kMostFiles) return false;
  p->bytes.resize(head.size);
  if (head.size && !ReadAll(pipe, p->bytes.data(), head.size)) return false;
  for (uint32_t i = 0; i < head.files; i++) {
    Sent s;
    if (!ReadAll(pipe, &s, sizeof s) || s.path > 65536) return false;
    std::string path(s.path, 0);
    if (s.path && !ReadAll(pipe, path.data(), s.path)) return false;
    HANDLE handle = reinterpret_cast<HANDLE>(s.handle);
    // (Small negative numbers are not handles but mean the process or the thread itself.)
    if (from && handle && (static_cast<int64_t>(s.handle) <= 0 ||
                           !DuplicateHandle(from, handle, GetCurrentProcess(), &handle, 0, FALSE, DUPLICATE_SAME_ACCESS))) {
      handle = nullptr;
    }
    if (from && handle && !IsFile(handle)) {
      Log("an app gives another one something that is no file");
      CloseHandle(handle);
      handle = nullptr;
    }
    FileRef file = handle ? FromHandle(handle) : nullptr;
    if (file) {
      if (s.position > 0) file->Seek(s.position, 0);
      file->path = path;
      file->flags = s.flags;
      file->seals = s.seals;
    }
    p->files.push_back(file);
  }
  return true;
}

std::wstring PipeName() {
  DWORD session = 0;
  ProcessIdToSessionId(GetCurrentProcessId(), &session);
  std::wstring name = L"\\\\.\\pipe\\" + NameOfPhone();
  return name + L"-calls-" + std::to_wstring(session);
}

HANDLE Connect(const std::wstring& name, uint32_t what) {
  for (int tries = 0; tries < 200; tries++) {
    const HANDLE pipe = CreateFileW(name.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, 0, nullptr);
    if (pipe != INVALID_HANDLE_VALUE) {
      if (WriteAll(pipe, &what, sizeof what)) return pipe;
      CloseHandle(pipe);
      return INVALID_HANDLE_VALUE;
    }
    if (GetLastError() != ERROR_PIPE_BUSY) return pipe;
    WaitNamedPipeW(name.c_str(), 50);
  }
  return INVALID_HANDLE_VALUE;
}

// ================================================================ the phone
// An app that is connected: its first process.
struct Guest {
  DWORD host;
  HANDLE process, wait;
  std::string app;
  uint32_t user;
  FileRef calls;  // what it is in the Hub
  ~Guest() { CloseHandle(process); }
};

SRWLOCK g_lock = SRWLOCK_INIT;  // of what follows
CONDITION_VARIABLE g_changed = CONDITION_VARIABLE_INIT;
std::map<DWORD, std::shared_ptr<Guest>> g_guests;
std::map<std::wstring, std::string> g_boxes;  // who is in which box
int g_connections;
uint64_t g_quiet_since;

std::wstring SidText(PSID sid) {
  LPWSTR text = nullptr;
  if (!sid || !ConvertSidToStringSidW(sid, &text)) return L"";
  const std::wstring result = text;
  LocalFree(text);
  return result;
}

// Whose token it is: the box, or "" for none.  False: nobody that has something to do here.
bool BoxOf(HANDLE token, std::wstring* box) {
  alignas(8) char mine[256], theirs[256];
  DWORD size;
  HANDLE own = nullptr;
  if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &own)) return false;
  const bool known = GetTokenInformation(own, TokenUser, mine, sizeof mine, &size) && GetTokenInformation(token, TokenUser, theirs, sizeof theirs, &size) &&
                     EqualSid(reinterpret_cast<TOKEN_USER*>(mine)->User.Sid, reinterpret_cast<TOKEN_USER*>(theirs)->User.Sid);
  CloseHandle(own);
  DWORD boxed = 0;
  if (!known || !GetTokenInformation(token, TokenIsAppContainer, &boxed, sizeof boxed, &size)) return false;
  box->clear();
  if (!boxed) return true;
  if (!GetTokenInformation(token, TokenAppContainerSid, theirs, sizeof theirs, &size)) return false;
  *box = SidText(reinterpret_cast<TOKEN_APPCONTAINER_INFORMATION*>(theirs)->TokenAppContainer);
  return !box->empty();
}

void CALLBACK GuestGone(void* number, BOOLEAN) {
  std::shared_ptr<Guest> gone;
  {
    Lock lock(&g_lock);
    const auto it = g_guests.find(static_cast<DWORD>(reinterpret_cast<uintptr_t>(number)));
    if (it == g_guests.end()) return;
    gone = it->second;
    g_guests.erase(it);
    g_quiet_since = GetTickCount64();
  }
  if (g_verbose) Log("phone: %s has ended", gone->app.c_str());
  CloseRelay(gone->calls.get());
  FileChanged();
}

// The app at the other end of the pipe, as Windows knows it and not as it says.
std::shared_ptr<Guest> GuestOf(HANDLE pipe, const std::string& said) {
  ULONG host = 0;
  HANDLE token = nullptr, second = nullptr;
  std::wstring box, same;
  if (!GetNamedPipeClientProcessId(pipe, &host) || !ImpersonateNamedPipeClient(pipe)) return nullptr;
  const bool told = OpenThreadToken(GetCurrentThread(), TOKEN_QUERY, TRUE, &token);
  if (!RevertToSelf()) Die("the phone cannot be itself again: error %lu", GetLastError());
  bool good = told && BoxOf(token, &box);
  if (token) CloseHandle(token);
  // (A number may belong to another process by now, so that one has to be of the same box.)
  HANDLE process = good ? OpenProcess(PROCESS_DUP_HANDLE | PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, FALSE, host) : nullptr;
  good = process && OpenProcessToken(process, TOKEN_QUERY, &second) && BoxOf(second, &same) && same == box;
  if (second) CloseHandle(second);
  Lock lock(&g_lock);
  std::string app = said;  // without a box: it can do all that the person can, and so also say this
  if (!box.empty()) {
    const auto it = g_boxes.find(box);
    good = good && it != g_boxes.end();
    if (good) app = it->second;
  }
  if (!good || app.empty() || (g_guests.count(host) == 0 && WaitForSingleObject(process, 0) == WAIT_OBJECT_0)) {
    Log("phone: nobody knows who process %lu is", host);
    if (process) CloseHandle(process);
    return nullptr;
  }
  if (const auto it = g_guests.find(host); it != g_guests.end()) {
    CloseHandle(process);
    return it->second->app == app ? it->second : nullptr;
  }
  const int64_t user = UserOfApp(app, app);
  if (user < 0) {
    Log("phone: %s has no number: %lld", app.c_str(), static_cast<long long>(user));
    CloseHandle(process);
    return nullptr;
  }
  const std::shared_ptr<Guest> guest(new Guest{host, process, nullptr, app, static_cast<uint32_t>(user), NewBinderOf(static_cast<int>(host), static_cast<uint32_t>(user))});
  g_guests[host] = guest;
  RegisterWaitForSingleObject(&guest->wait, process, GuestGone, reinterpret_cast<void*>(static_cast<uintptr_t>(host)), INFINITE, WT_EXECUTEONLYONCE);
  if (g_verbose) Log("phone: process %lu is %s, user %u", host, app.c_str(), guest->user);
  return guest;
}

DWORD WINAPI Serve(void* connection) {
  const HANDLE pipe = connection;
  uint32_t what = 0;
  Packet hello;
  if (ReadAll(pipe, &what, sizeof what) && ReceiveAll(pipe, &hello, nullptr) && hello.files.empty()) {
    if (what == kBoxOf) {  // from the process outside of a box, which has made it
      HANDLE token = nullptr;
      std::wstring box;
      const bool told = ImpersonateNamedPipeClient(pipe) && OpenThreadToken(GetCurrentThread(), TOKEN_QUERY, TRUE, &token);
      if (!RevertToSelf()) Die("the phone cannot be itself again: error %lu", GetLastError());
      const std::string app = hello.GetText(), sid = hello.GetText();
      uint8_t good = told && BoxOf(token, &box) && box.empty() && hello.good && !app.empty() && !sid.empty();
      if (token) CloseHandle(token);
      if (good) {
        Lock lock(&g_lock);
        g_boxes[std::wstring(sid.begin(), sid.end())] = app;
        g_quiet_since = GetTickCount64();
      }
      WriteAll(pipe, &good, 1);
      FlushFileBuffers(pipe);
    } else if (const std::shared_ptr<Guest> guest = GuestOf(pipe, hello.GetText())) {
      const FileRef calls = guest->calls;
      if (what == kQuestions) {
        for (;;) {
          Packet question, answer;
          if (!ReceiveAll(pipe, &question, guest->process)) break;
          Packet news;
          const int64_t result = AnswerBinder(calls.get(), question, &news);
          answer.Put(result);
          answer.bytes += news.bytes;
          answer.files = std::move(news.files);
          if (!SendAll(pipe, answer, guest->process)) break;
        }
      } else if (what == kNews) {  // whenever there is something for the app
        for (uint64_t told = UINT64_MAX;;) {
          const uint32_t seen = FileChanges();
          const uint64_t now = calls->Moves();
          if (now == UINT64_MAX) break;
          if (now != told && !WriteAll(pipe, &now, sizeof now)) break;
          told = now;
          WaitForFileChange(seen, UINT64_MAX);
        }
      }
    }
  }
  DisconnectNamedPipe(pipe);
  CloseHandle(pipe);
  Lock lock(&g_lock);
  g_connections--;
  g_quiet_since = GetTickCount64();
  return 0;
}

// ---- the list of apps
struct Entry {
  uint32_t number;    // of what others may call, for the list
  int32_t stability;  // what Java wrote after it
};
std::map<std::string, Entry> g_list;  // under g_lock
std::map<std::string, uint64_t> g_started;

struct Listed {
  FileRef calls = NewBinderOf(static_cast<int>(GetCurrentProcessId()), kSystem);

  int64_t Ask(int tid, Packet& orders, bool reads, Packet* news) {
    Packet question;
    question.Put(tid);
    question.Put(reads);
    question.bytes += orders.bytes;
    return AnswerBinder(calls.get(), question, news);
  }
  void Tell(int tid, uint32_t command, uint32_t handle, uint64_t cookie = 0, uint64_t pointer = 0) {
    Packet orders, news;
    Order o = {command, handle};
    o.cookie = cookie;
    o.pointer = pointer;
    orders.Put(o);
    Ask(tid, orders, false, &news);
  }
};
Listed* g_listed;
std::atomic<int> g_clerks, g_idle;

// What another app may know: only Google's services are for all, and those may call every app.  So may Android's own keepers,
// which look at the permission of whoever asks, and tell the apps when something has changed.  The home screen, which is
// a part of the phone and has no box, calls the apps whose widgets or wallpaper it shows (Widgets.java, Walls.java), and
// every app may give it a picture for a wallpaper.  What else it lets others do, Door.java looks at, as in each app.
bool MayFind(const std::string& who, const std::string& whom) {
  // (Any app may ask the person to choose somebody in the contacts, or to take a photo, and set an alarm.)
  if (who == "engine.contacts" || whom == "engine.contacts" || who == "engine.camera" || whom == "engine.camera" || whom == "engine.clock") return true;
  return who == whom || OfGoogle(whom) || OfGoogle(who) || Keeps(whom) || Keeps(who) || who == "engine.home" || whom == "engine.home" || IsKeyboard(whom) || FillsPasswords(whom);
}

// Every app tells its notifications to those that the person lets read them.  These may ask the ones that are open, and
// open none.
int32_t Find(const std::string& who, const std::string& whom, Entry* out) {
  if (!MayFind(who, whom) && !ReadsNotices(whom)) {
    if (!ReadsNotices(who)) return -kEACCES;
    Lock lock(&g_lock);
    const auto it = g_list.find(whom);
    if (it == g_list.end()) return -kENOENT;
    *out = it->second;
    return 0;
  }
  const uint64_t until = GetTickCount64() + kPatience;
  DWORD told = 0;
  for (;;) {
    const auto starts = [&whom](uint64_t now) {  // (with the lock)
      const auto it = g_started.find(whom);
      return it != g_started.end() && now - it->second <= kPatience;
    };
    {
      Lock lock(&g_lock);
      const auto it = g_list.find(whom);
      if (it != g_list.end()) {
        *out = it->second;
        return 0;
      }
      const uint64_t now = GetTickCount64();
      if (who == whom || now >= until) return -kENOENT;
      if (starts(now)) {
        SleepConditionVariableSRW(&g_changed, &g_lock, static_cast<DWORD>(until - now), 0);
        continue;
      }
    }
    DWORD running = 0;
    if (WindowOfApp(whom, &running)) {
      // It is about to say what others may call, or did not have to until now.  Or it is ending: then it never says it, and is opened again once it is gone.
      if (running != told) TellOfDoor(whom);
      told = running;
      Lock lock(&g_lock);
      if (!g_list.count(whom)) SleepConditionVariableSRW(&g_changed, &g_lock, kLook, 0);
      continue;
    }
    {
      Lock lock(&g_lock);
      const uint64_t now = GetTickCount64();
      if (g_list.count(whom) || starts(now)) continue;
      g_started[whom] = now;
    }
    if (g_verbose) Log("phone: %s asks for %s, which is opened", who.c_str(), whom.c_str());
    if (const int64_t e = OpenAppWithoutWindow(whom, "--asked")) {
      Lock lock(&g_lock);
      g_started.erase(whom);
      return static_cast<int32_t>(e);
    }
  }
}

DWORD WINAPI Clerk(void*) {
  static std::atomic<int> last = 0;
  const int tid = ++last;
  Packet orders;
  orders.Put(Order{kEnterLooper});
  for (;;) {
    const uint32_t seen = FileChanges();
    Packet news;
    if (g_listed->Ask(tid, orders, true, &news) != 0) return 1;
    orders = Packet();
    const uint64_t moves = news.Get<uint64_t>();
    if (news.at == news.bytes.size()) {
      g_idle++;
      for (uint32_t now = seen; g_listed->calls->Moves() == moves; now = FileChanges()) WaitForFileChange(now, UINT64_MAX);
      g_idle--;
      continue;
    }
    while (news.at < news.bytes.size() && news.good) {
      const Report n = news.Get<Report>();
      if (n.what == kTellIncRefs || n.what == kTellAcquire) {
        g_listed->Tell(tid, n.what == kTellIncRefs ? kIncRefsDone : kAcquireDone, 0, n.cookie, n.pointer);
      } else if (n.what == kDeadBinder) {  // an app of the list has ended
        const uint32_t number = static_cast<uint32_t>(n.cookie);
        {
          Lock lock(&g_lock);
          for (auto it = g_list.begin(); it != g_list.end();) it = it->second.number == number ? g_list.erase(it) : std::next(it);
        }
        g_listed->Tell(tid, kDeathDone, 0, n.cookie);
        g_listed->Tell(tid, kRelease, number);
        g_listed->Tell(tid, kDecRefs, number);
      } else if (n.what == kTellTransaction) {
        const std::string data = news.bytes.substr(news.at, n.size);
        news.at += data.size();
        std::vector<uint64_t> places(std::min<uint32_t>(n.objects, 16));
        for (uint64_t& at : places) at = news.Get<uint64_t>();
        if (g_idle == 0 && g_clerks < 64) {  // this may take as long as an app needs to start
          g_clerks++;
          CloseHandle(CreateThread(nullptr, 256 << 10, Clerk, nullptr, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr));
        }
        std::string who;
        {
          Lock lock(&g_lock);
          const auto it = g_guests.find(static_cast<DWORD>(n.pid));
          if (it != g_guests.end()) who = it->second->app;
        }
        int32_t result = -kEINVAL;
        std::string answer;
        std::vector<uint64_t> objects;
        const auto put = [&answer](const auto& v) { answer.append(reinterpret_cast<const char*>(&v), sizeof v); };
        Object o;
        if (n.code == kPut && !who.empty() && places.size() == 1 && data.size() >= 4 && places[0] <= data.size() - 4 &&
            data.size() - 4 - places[0] >= sizeof o) {
          memcpy(&o, data.data() + places[0], sizeof o);
          Entry e = {static_cast<uint32_t>(o.value), 0};
          memcpy(&e.stability, data.data() + places[0] + sizeof o, 4);
          if (o.type == kHandle) {
            g_listed->Tell(tid, kIncRefs, e.number);
            g_listed->Tell(tid, kAcquire, e.number);
            g_listed->Tell(tid, kWatchDeath, e.number, e.number);
            {
              Lock lock(&g_lock);
              g_list[who] = e;
              g_started.erase(who);
            }
            WakeAllConditionVariable(&g_changed);
            result = 0;
          }
          put(result);
        } else if (n.code == kFind && !who.empty() && data.size() >= 4) {
          int32_t size;
          memcpy(&size, data.data(), 4);
          Entry e;
          if (size > 0 && size <= 200 && static_cast<size_t>(size) <= data.size() - 4) result = Find(who, data.substr(4, size), &e);
          put(result);
          if (result == 0) {
            objects.push_back(answer.size());
            o = {kHandle, 0x13, e.number, 0};  // (0x13: any thread may do it, at the usual priority)
            put(o);
            put(e.stability);
          }
        } else if (n.code == kWhose && !who.empty() && places.size() == 1 && places[0] <= data.size() && data.size() - places[0] >= sizeof o) {
          memcpy(&o, data.data() + places[0], sizeof o);
          std::string whose;
          if (const int owner = o.type == kHandle ? OwnerOf(g_listed->calls.get(), static_cast<uint32_t>(o.value)) : 0) {
            Lock lock(&g_lock);
            const auto it = g_guests.find(static_cast<DWORD>(owner));
            if (it != g_guests.end()) whose = it->second->app;
          }
          result = whose.empty() ? -kENOENT : 0;
          put(result);
          if (result == 0) {  // (as Parcel.writeByteArray)
            put(static_cast<int32_t>(whose.size()));
            whose.resize((whose.size() + 3) & ~size_t{3});
            answer += whose;
          }
        } else if (n.code == kAll && !who.empty() && (ReadsNotices(who) || Keeps(who))) {
          std::string names;
          {
            Lock lock(&g_lock);
            for (const auto& [app, entry] : g_list) names += app + "\n";
          }
          put(static_cast<int32_t>(0));
          put(static_cast<int32_t>(names.size()));  // (as Parcel.writeByteArray)
          names.resize((names.size() + 3) & ~size_t{3});
          answer += names;
        } else {
          put(result);
        }
        Order reply = {kReply};
        reply.size = answer.size();
        reply.objects = static_cast<uint32_t>(objects.size());
        if (!(n.flags & kOneWay)) {
          orders.Put(reply);
          orders.bytes += answer;
          for (uint64_t at : objects) orders.Put(at);
        }
        Order free = {kFreeBuffer};
        free.pointer = n.buffer;
        orders.Put(free);
      }
    }
  }
}

}  // namespace

int64_t UserOfApp(const std::string& app, const std::string& asks) {
  constexpr int64_t kFirst = 10100, kLast = 19999;  // (those of apps, as on a phone)
  if (app.empty() || app.size() > 255 || app[0] == '.') return -kEINVAL;
  for (unsigned char c : app) if (!isalnum(c) && c != '.' && c != '_') return -kEINVAL;
  const HANDLE mutex = CreateMutexW(nullptr, FALSE, (L"Local\\" + NameOfPhone() + L"-users").c_str());
  if (!mutex) return -kENOMEM;
  WaitForSingleObject(mutex, INFINITE);
  const std::wstring place = HostRoot() + L"\\data\\system\\users.txt", name(app.begin(), app.end());
  std::map<std::string, int64_t> all = ReadNumbers(place);
  int64_t user = -kENOENT;
  if (all.empty() && GetFileAttributesW(place.c_str()) != INVALID_FILE_ATTRIBUTES) {
    Log("the numbers of apps cannot be read");  // (new ones would give an app what is of another)
    user = -kEIO;
  } else if (const auto it = all.find(app); it != all.end()) {
    user = it->second;
  } else if (app == asks || GetFileAttributesW((HostRoot() + L"\\data\\app\\" + name).c_str()) != INVALID_FILE_ATTRIBUTES ||
             GetFileAttributesW((HostRoot() + L"\\system\\app\\" + name).c_str()) != INVALID_FILE_ATTRIBUTES) {
    // (An app that was removed keeps its number: nothing that is left of it becomes that of another one.)
    std::set<int64_t> taken;
    for (const auto& one : all) taken.insert(one.second);
    user = taken.empty() ? kFirst : std::max(*taken.rbegin() + 1, kFirst);
    for (int64_t i = kFirst; user > kLast && i <= kLast; i++) if (!taken.count(i)) user = i;
    if (user > kLast) {
      user = -kENOSPC;
    } else {
      all[app] = user;
      // (An app may be installed before any other has run: then the phone has no folder for that yet.)
      for (const wchar_t* folder : {L"\\data", L"\\data\\system"}) CreateDirectoryW((HostRoot() + folder).c_str(), nullptr);
      if (!WriteNumbers(place, all)) user = -kEIO;
    }
  }
  ReleaseMutex(mutex);
  CloseHandle(mutex);
  return user;
}

int RunPhone() {
  const PSID all = SidOfPhone();
  const std::wstring who = SidText(all);
  PSECURITY_DESCRIPTOR rights = nullptr;
  // The person, and every box of this phone.
  if (who.empty() || !ConvertStringSecurityDescriptorToSecurityDescriptorW((L"D:P(A;;GA;;;OW)(A;;GRGW;;;" + who + L")S:(ML;;NW;;;LW)").c_str(),
                                                                          SDDL_REVISION_1, &rights, nullptr)) {
    Log("no calls between apps: error %lu", GetLastError());
    return 1;
  }
  SECURITY_ATTRIBUTES access = {sizeof access, rights, FALSE};
  const std::wstring name = PipeName();
  const auto pipe = [&](DWORD more) {
    return CreateNamedPipeW(name.c_str(), PIPE_ACCESS_DUPLEX | more, PIPE_TYPE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS, PIPE_UNLIMITED_INSTANCES,
                            65536, 65536, 0, &access);
  };
  HANDLE next = pipe(FILE_FLAG_FIRST_PIPE_INSTANCE);
  if (next == INVALID_HANDLE_VALUE) return 0;  // there is one already
  g_quiet_since = GetTickCount64();
  g_listed = new Listed;
  g_listed->Tell(0, kContext, 0, 1, 1);
  g_clerks = 1;
  CloseHandle(CreateThread(nullptr, 256 << 10, Clerk, nullptr, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr));
  // It is there as long as an app needs it.
  CloseHandle(CreateThread(nullptr, 256 << 10, [](void*) -> DWORD {
    for (;;) {
      Sleep(5000);
      AcquireSRWLockExclusive(&g_lock);
      if (g_guests.empty() && g_connections == 0 && GetTickCount64() - g_quiet_since > kRest) ExitProcess(0);
      ReleaseSRWLockExclusive(&g_lock);
    }
  }, nullptr, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr));
  if (g_verbose) Log("phone: calls between apps are possible");
  for (;;) {
    if (!ConnectNamedPipe(next, nullptr) && GetLastError() != ERROR_PIPE_CONNECTED) {
      DisconnectNamedPipe(next);
      continue;
    }
    {
      Lock lock(&g_lock);
      g_connections++;
    }
    const HANDLE thread = CreateThread(nullptr, 256 << 10, Serve, next, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr);
    if (thread) CloseHandle(thread);
    next = pipe(0);
    if (next == INVALID_HANDLE_VALUE) Die("the phone answers no more: error %lu", GetLastError());
  }
}

// ================================================================ outside of a box
// Makes sure that the phone is there and knows this app.  The name of its pipe, or "".
std::string OpenPhone(const std::string& app) {
  const std::wstring name = PipeName();
  Packet hello;
  hello.PutText(app);
  const std::wstring sid = SidText(SidOfApp(app));
  hello.PutText(std::string(sid.begin(), sid.end()));
  uint64_t started = 0;
  for (const uint64_t until = GetTickCount64() + 15000; GetTickCount64() < until; Sleep(30)) {
    const HANDLE pipe = Connect(name, kBoxOf);
    if (pipe != INVALID_HANDLE_VALUE) {
      uint8_t good = 0;
      const bool told = SendAll(pipe, hello, nullptr) && ReadAll(pipe, &good, 1) && good;
      CloseHandle(pipe);
      if (told) return std::string(name.begin(), name.end());
      continue;  // (it was about to end)
    }
    if (GetTickCount64() - started < 5000) continue;
    started = GetTickCount64();
    if (const int64_t e = StartPhone()) {
      Log("no calls between apps: %lld", static_cast<long long>(e));
      return "";
    }
  }
  Log("no calls between apps: the phone does not answer");
  return "";
}

// ================================================================ the relay, in the first process of an app
namespace {

// The number of an object at one side is the address of its stand-in at the other one.  (0 would be none.)
constexpr uint64_t kAddress = 16;

struct Side {
  struct Count {
    int strong = 0, weak = 0;
  };
  std::map<uint32_t, Count> kept;  // what the other side needs of here, by its numbers here; under g_refs
  virtual ~Side() = default;
  virtual int64_t Ask(int tid, Packet& orders, bool reads, Packet* news) = 0;
  virtual uint64_t Moves() = 0;
  virtual bool Gone() = 0;
  std::atomic<int> idle = 0;
  Side* other = nullptr;
};

struct Near : Side {
  FileRef calls = NewRelay();
  int64_t Ask(int tid, Packet& orders, bool reads, Packet* news) override {
    Packet question;
    question.Put(tid);
    question.Put(reads);
    question.bytes += orders.bytes;
    question.files = std::move(orders.files);
    return AnswerBinder(calls.get(), question, news);
  }
  uint64_t Moves() override { return calls->Moves(); }
  bool Gone() override { return calls->Moves() == UINT64_MAX; }
};

struct Far : Side {
  std::wstring name;
  Packet hello;
  SRWLOCK lock = SRWLOCK_INIT;
  std::vector<HANDLE> free;
  std::atomic<uint64_t> moves = 0;
  std::atomic<bool> gone = false;

  HANDLE Open(uint32_t what) {
    const HANDLE pipe = Connect(name, what);
    if (pipe != INVALID_HANDLE_VALUE && !SendAll(pipe, hello, nullptr)) {
      CloseHandle(pipe);
      return INVALID_HANDLE_VALUE;
    }
    return pipe;
  }
  int64_t Ask(int tid, Packet& orders, bool reads, Packet* news) override {
    if (gone) return -kEPIPE;
    HANDLE pipe = INVALID_HANDLE_VALUE;
    {
      Lock l(&lock);
      if (!free.empty()) {
        pipe = free.back();
        free.pop_back();
      }
    }
    if (pipe == INVALID_HANDLE_VALUE) pipe = Open(kQuestions);
    Packet question;
    question.Put(tid);
    question.Put(reads);
    question.bytes += orders.bytes;
    question.files = std::move(orders.files);
    if (pipe == INVALID_HANDLE_VALUE || !SendAll(pipe, question, nullptr) || !ReceiveAll(pipe, news, nullptr)) {
      if (pipe != INVALID_HANDLE_VALUE) CloseHandle(pipe);
      gone = true;
      FileChanged();
      return -kEPIPE;
    }
    Lock l(&lock);
    free.push_back(pipe);
    return news->Get<int64_t>();
  }
  uint64_t Moves() override { return moves; }
  bool Gone() override { return gone; }
};

struct Answered {
  uint32_t failed = 0;
  Report news = {};
  std::string data;
  std::vector<uint64_t> objects;
  std::vector<FileRef> files;
};
enum Until { kForEver, kDone, kAnswer };

struct Relay {
  Near inner;
  Far outer;
  SRWLOCK refs = SRWLOCK_INIT;
  std::atomic<int> threads = 0, last = 0;

  static void Tell(Side& s, int tid, uint32_t command, uint32_t handle, uint64_t pointer = 0, uint64_t cookie = 0) {
    Packet orders, news;
    Order o = {command, handle};
    o.pointer = pointer;
    o.cookie = cookie;
    orders.Put(o);
    s.Ask(tid, orders, false, &news);
  }

  // Our numbers become addresses of stand-ins at the other side, and those numbers again.
  static bool Turn(std::string* data, const std::vector<uint64_t>& objects) {
    for (uint64_t at : objects) {
      Object o;
      if (at > data->size() || data->size() - at < sizeof o) return false;
      memcpy(&o, data->data() + at, sizeof o);
      if (o.type == kHandle || o.type == kWeakHandle) {
        o.type = o.type == kHandle ? kLocal : kWeakLocal;
        o.value = o.cookie = static_cast<uint32_t>(o.value) + kAddress;
      } else if ((o.type == kLocal || o.type == kWeakLocal) && (o.value || o.cookie)) {
        o.type = o.type == kLocal ? kHandle : kWeakHandle;
        o.value -= kAddress;
        o.cookie = 0;
      }
      memcpy(data->data() + at, &o, sizeof o);
    }
    return true;
  }

  // Side s needs an object of the other side, or does not need it any more.
  void Count(Side& s, int tid, const Report& n) {
    const uint32_t number = static_cast<uint32_t>(n.pointer - kAddress);
    const bool strong = n.what == kTellAcquire || n.what == kTellRelease, more = n.what == kTellAcquire || n.what == kTellIncRefs;
    Side& home = *s.other;
    {
      Lock lock(&refs);
      if (more) {
        Side::Count& c = home.kept[number];
        const bool first = c.strong == 0 && c.weak == 0;
        (strong ? c.strong : c.weak)++;
        Tell(home, tid, strong ? kAcquire : kIncRefs, number);
        if (first) Tell(home, tid, kWatchDeath, number, 0, number + kAddress);
      } else {
        const auto it = home.kept.find(number);
        if (it == home.kept.end()) return;  // it has ended meanwhile
        int& count = strong ? it->second.strong : it->second.weak;
        if (count == 0) return;
        if (--count == 0 && it->second.strong == 0 && it->second.weak == 0) {
          home.kept.erase(it);
          Tell(home, tid, kForgetDeath, number, 0, number + kAddress);
        }
        Tell(home, tid, strong ? kRelease : kDecRefs, number);
      }
    }
    if (more) Tell(s, tid, strong ? kAcquireDone : kIncRefsDone, 0, n.pointer, n.cookie);
  }

  // An object of side s has ended, and so does its stand-in.
  void Ended(Side& s, int tid, uint64_t address) {
    Tell(*s.other, tid, kNodeGone, 0, address);
    Lock lock(&refs);
    const uint32_t number = static_cast<uint32_t>(address - kAddress);
    Side::Count had;
    if (const auto it = s.kept.find(number); it != s.kept.end()) {
      had = it->second;
      s.kept.erase(it);
    }
    Tell(s, tid, kDeathDone, 0, 0, address);
    while (had.strong-- > 0) Tell(s, tid, kRelease, number);
    while (had.weak-- > 0) Tell(s, tid, kDecRefs, number);
  }

  // One thread at one side, until what it waits for is there.  False: that side has ended.
  bool Run(Side& s, int tid, Packet orders, Until until, Answered* out) {
    bool done = false;
    for (;;) {
      const uint32_t seen = FileChanges();
      Packet news;
      if (s.Ask(tid, orders, true, &news) != 0) return false;
      orders = Packet();
      const uint64_t moves = news.Get<uint64_t>();
      const bool none = news.at == news.bytes.size();
      while (news.at < news.bytes.size() && news.good) {
        const Report n = news.Get<Report>();
        switch (n.what) {
          case kTellIncRefs: case kTellAcquire: case kTellRelease: case kTellDecRefs: Count(s, tid, n); break;
          case kDeadBinder: Ended(s, tid, n.cookie); break;
          case kTransactionComplete: done = true; break;
          case kDeadReply: case kFailedReply:
            if (out) out->failed = n.what;
            if (until != kForEver) return true;
            break;
          case kTellTransaction: case kTellReply: {
            Answered a;
            a.news = n;
            a.data = news.bytes.substr(news.at, n.size);
            news.at += a.data.size();
            for (uint32_t i = 0; i < n.objects && news.good; i++) a.objects.push_back(news.Get<uint64_t>());
            for (uint32_t i = 0; i < n.files; i++) a.files.push_back(news.GetFile());
            if (n.what == kTellReply) {
              if (out) *out = std::move(a);
              return true;
            }
            Pass(s, tid, a);
            break;
          }
          default: break;
        }
      }
      if (until == kDone && done) return true;
      if (!none) continue;
      if (until == kForEver) s.idle++;
      for (uint32_t now = seen; s.Moves() == moves && !s.Gone(); now = FileChanges()) WaitForFileChange(now, UINT64_MAX);
      if (until == kForEver) s.idle--;
      if (s.Gone()) return false;
    }
  }

  static void Write(Packet* to, Order o, Answered& a) {
    o.size = a.data.size();
    o.objects = static_cast<uint32_t>(a.objects.size());
    o.files = static_cast<uint32_t>(a.files.size());
    to->Put(o);
    to->bytes += a.data;
    for (uint64_t at : a.objects) to->Put(at);
    to->files.insert(to->files.end(), a.files.begin(), a.files.end());
  }

  // Somebody at side s calls a stand-in: the same call goes to the object itself.
  void Pass(Side& s, int tid, Answered& call) {
    if (s.idle == 0 && threads < 32) Begin(s);
    Side& home = *s.other;
    const Report n = call.news;
    const bool one_way = n.flags & kOneWay;
    Answered answer;
    bool good = Turn(&call.data, call.objects);
    if (good) {
      Order o = {kTransaction, static_cast<uint32_t>(n.pointer - kAddress)};
      o.pointer = static_cast<uint32_t>(n.pid);
      o.cookie = n.user;
      o.code = n.code;
      o.flags = n.flags;
      Packet orders;
      Write(&orders, o, call);
      call.files.clear();
      good = Run(home, tid, std::move(orders), one_way ? kDone : kAnswer, &answer) && !answer.failed;
    }
    Packet orders;
    const uint64_t theirs = answer.news.buffer;
    if (!one_way) {
      Order o = {kReply};
      o.flags = answer.news.flags;
      if (good) good = Turn(&answer.data, answer.objects);
      if (!good) {
        const int32_t status = answer.failed == kDeadReply || home.Gone() ? kDeadObject : kFailedTransaction;
        answer.data.assign(reinterpret_cast<const char*>(&status), sizeof status);
        answer.objects.clear();
        answer.files.clear();
        o.flags = kStatusOnly;
      }
      Write(&orders, o, answer);
    }
    Order free = {kFreeBuffer};
    free.pointer = n.buffer;
    orders.Put(free);
    if (one_way) {
      Packet news;
      s.Ask(tid, orders, false, &news);
    } else {
      Run(s, tid, std::move(orders), kDone, nullptr);
      if (theirs) Tell(home, tid, kFreeBuffer, 0, theirs);
    }
  }

  void Begin(Side& s) {
    struct Start {
      Relay* relay;
      Side* side;
    };
    threads++;
    const HANDLE thread = CreateThread(nullptr, 1 << 20, [](void* data) -> DWORD {
      const Start start = *static_cast<Start*>(data);
      delete static_cast<Start*>(data);
      const int tid = ++start.relay->last;
      Packet orders;
      orders.Put(Order{kEnterLooper});
      start.relay->Run(*start.side, tid, std::move(orders), kForEver, nullptr);
      start.relay->threads--;
      return 0;
    }, new Start{this, &s}, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr);
    if (thread) CloseHandle(thread);
  }
};

SRWLOCK g_relay_lock = SRWLOCK_INIT;
Relay* g_relay;

}  // namespace

// The number of the list of apps, for this process.
int64_t NumberOfPhone(const std::string& app) {
  Lock lock(&g_relay_lock);
  if (g_relay && g_relay->outer.gone) {
    // What the app has of others is dead.  (Its threads may still look at it, so the rest of it stays.)
    CloseRelay(g_relay->inner.calls.get());
    g_relay = nullptr;
  }
  if (!g_relay) {
    std::string name;
    if (Boxed()) {
      if (AskOutside({"phone"}, &name) != 0) name.clear();
    } else {
      name = OpenPhone(app);
    }
    if (name.empty()) return -kECONNREFUSED;
    Relay* r = new Relay;
    r->inner.other = &r->outer;
    r->outer.other = &r->inner;
    r->outer.name.assign(name.begin(), name.end());
    r->outer.hello.PutText(app);
    const HANDLE news = r->outer.Open(kNews);
    if (news == INVALID_HANDLE_VALUE) {
      CloseRelay(r->inner.calls.get());
      delete r;
      return -kECONNREFUSED;
    }
    struct Heard {
      Far* outer;
      HANDLE pipe;
    };
    CloseHandle(CreateThread(nullptr, 256 << 10, [](void* data) -> DWORD {
      const Heard h = *static_cast<Heard*>(data);
      delete static_cast<Heard*>(data);
      for (uint64_t moves; ReadAll(h.pipe, &moves, sizeof moves); FileChanged()) h.outer->moves = moves;
      h.outer->gone = true;
      CloseHandle(h.pipe);
      FileChanged();
      // The stand-ins end with it, and who calls them hears that.
      Lock lock(&g_relay_lock);
      if (g_relay && &g_relay->outer == h.outer) {
        CloseRelay(g_relay->inner.calls.get());
        g_relay = nullptr;
      }
      return 0;
    }, new Heard{&r->outer, news}, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr));
    for (Side* s : {static_cast<Side*>(&r->inner), static_cast<Side*>(&r->outer)}) r->Begin(*s);
    g_relay = r;
  }
  return NumberOf(g_relay->inner.calls.get(), kAddress);  // number 0 of the phone
}
