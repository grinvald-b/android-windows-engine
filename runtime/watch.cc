// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// inotify: programs hear what changes in a folder or in a file (android.os.FileObserver).
//
// Windows tells it too, of whole folders and whoever makes the change: this program, another one of the app, another
// app or the person in Explorer.  Three things are different and are made here:
//  - Windows tells no end of writing (IN_CLOSE_WRITE).  It is when nobody has the changed file open any more.
//  - A file that comes from another folder is a new one for Windows.  Of moves of this program we know better.
//  - Windows moves no folder in which somebody listens.  So we stop, and go on at the new place.
// Not told: IN_OPEN, IN_ACCESS, IN_CLOSE_NOWRITE and IN_ATTRIB, of which Windows says nothing.
#include <string.h>

#include <algorithm>
#include <atomic>
#include <deque>
#include <map>
#include <memory>
#include <set>

#include "engine.h"

#include <winternl.h>

namespace {

enum : uint32_t {
  kModify = 2, kCloseWrite = 8, kMovedFrom = 0x40, kMovedTo = 0x80, kCreate = 0x100, kDelete = 0x200, kDeleteSelf = 0x400,
  kMoveSelf = 0x800, kAllEvents = 0xFFF, kOverflow = 0x4000, kIgnored = 0x8000, kOnlyFolder = 0x01000000, kNoFollow = 0x02000000,
  kMaskCreate = 0x10000000, kMaskAdd = 0x20000000, kIsFolder = 0x40000000, kOnce = 0x80000000,
};
constexpr uint64_t kMs = 1000000;
constexpr uint64_t kQuiet = 5 * kMs;     // so long nothing more comes: then what came belongs together
constexpr uint64_t kLatest = 50 * kMs;   // but later than this nobody hears of it
constexpr uint64_t kClosed = 20 * kMs;   // after the last change it is looked whether the file is still open
constexpr size_t kMostEvents = 16384;    // as in Linux

class Notify;
struct Watch;

// One request to Windows.  It lives until Windows has answered it, also when nobody wants that any more.
struct Ear {
  OVERLAPPED asked;
  HANDLE folder;
  Watch* of;  // null: nobody
  bool plain;  // this disk does not tell the attributes
  alignas(8) uint8_t room[16384];
};

struct Change {
  DWORD action;
  std::wstring name;
  bool folder;
};

struct Due {
  uint64_t when;
  int tries;
};

struct Watch {
  Notify* of;
  int number;
  uint32_t mask;
  std::string path;
  bool folder;
  Ear* ear = nullptr;
  std::vector<Change> heard;
  uint64_t first = 0, last = 0;       // when `heard` began, and when the last one came
  std::map<std::string, Due> written;  // files that changed, and whose end of writing is to come
};

struct Event {
  int number;
  uint32_t mask, cookie;
  std::string name;
};

struct Move {
  uint32_t cookie;
  uint64_t when;
  bool from;
  std::set<const Watch*> told;
};

SRWLOCK g_watch_lock = SRWLOCK_INIT;  // all of these
std::set<const File*> g_all;
std::map<std::string, Move> g_moves;  // between folders, by this program
uint32_t g_cookie;
bool g_told;
HANDLE g_port;
std::atomic<int> g_count;  // of watches
constexpr ULONG_PTR kLook = 1, kDrain = 2;

SRWLOCK g_writers_lock = SRWLOCK_INIT;
std::map<std::string, int> g_writers;  // files that this program has open to write

std::string FolderOf(const Watch& w) {
  if (w.folder) return w.path;
  const size_t slash = w.path.rfind('/');
  return slash == 0 ? "/" : w.path.substr(0, slash);
}
std::string In(const std::string& folder, const std::string& name) { return folder == "/" ? folder + name : folder + "/" + name; }

class Notify : public File {
 public:
  Notify() {
    Lock lock(&g_watch_lock);
    g_all.insert(this);
  }
  ~Notify() override;
  int64_t Read(void* data, uint64_t size, int64_t) override {
    for (;;) {
      const uint32_t seen = FileChanges();
      {
        Lock lock(&g_watch_lock);
        uint64_t used = 0;
        while (!events.empty()) {
          const Event& e = events.front();
          const uint32_t length = e.name.empty() ? 0 : static_cast<uint32_t>((e.name.size() + 16) & ~15ull);
          if (used + 16 + length > size) break;
          uint8_t* out = static_cast<uint8_t*>(data) + used;
          memset(out, 0, 16 + length);
          memcpy(out, &e.number, 4);
          memcpy(out + 4, &e.mask, 4);
          memcpy(out + 8, &e.cookie, 4);
          memcpy(out + 12, &length, 4);
          memcpy(out + 16, e.name.data(), e.name.size());
          used += 16 + length;
          events.pop_front();
        }
        if (used) return static_cast<int64_t>(used);
        if (!events.empty()) return -kEINVAL;
      }
      if (!MayWait(*this)) return -kEAGAIN;
      if (Interrupted()) return -kEINTR;
      WaitForFileChange(seen, UINT64_MAX);
    }
  }
  int64_t Write(const void*, uint64_t, int64_t) override { return -kEBADF; }
  int64_t GetStat(Stat* out) override { return StatSpecial(0600, out); }
  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    if (request != 0x541B) return -kENOTTY;  // FIONREAD
    Lock lock(&g_watch_lock);
    int all = 0;
    for (const Event& e : events) all += 16 + (e.name.empty() ? 0 : static_cast<int>((e.name.size() + 16) & ~15ull));
    return WriteGuest(argument, all) ? 0 : -kEFAULT;
  }
  int Poll(int wanted) override {
    Lock lock(&g_watch_lock);
    return events.empty() ? 0 : wanted & 1;
  }

  std::map<int, std::unique_ptr<Watch>> watches;
  std::deque<Event> events;
  int last = 0;
};

// ---------------------------------------------------------------- all below: with g_watch_lock
void Put(Notify* to, Event e) {
  if (!to->events.empty()) {
    const Event& before = to->events.back();
    if (before.number == e.number && before.mask == e.mask && before.cookie == e.cookie && before.name == e.name) return;
    if (to->events.size() >= kMostEvents) {
      if (before.mask != kOverflow) to->events.push_back({-1, kOverflow, 0, ""});
      return;
    }
  }
  to->events.push_back(std::move(e));
  g_told = true;
}

void Stop(Watch* w) {
  if (!w->ear) return;
  w->ear->of = nullptr;
  CloseHandle(w->ear->folder);  // (Windows ends the request then, and that frees the rest)
  w->ear->folder = nullptr;
  w->ear = nullptr;
}

void End(Watch* w) {  // `w` is no more
  Notify* of = w->of;
  Stop(w);
  Put(of, {w->number, kIgnored, 0, ""});
  for (auto& m : g_moves) m.second.told.erase(w);
  g_count--;
  of->watches.erase(w->number);
}

// Whether the watch is still there.
bool Tell(Watch* w, uint32_t what, uint32_t cookie, const std::string& name) {
  if (!(what & w->mask & kAllEvents)) return true;
  Put(w->of, {w->number, what, cookie, name});
  if (!(w->mask & kOnce)) return true;
  End(w);
  return false;
}

bool Hear(Ear* ear) {
  using Ask = BOOL(WINAPI*)(HANDLE, void*, DWORD, BOOL, DWORD, DWORD*, OVERLAPPED*, LPOVERLAPPED_COMPLETION_ROUTINE, int);
  static const Ask ask = reinterpret_cast<Ask>(reinterpret_cast<void*>(GetProcAddress(GetModuleHandleW(L"kernel32.dll"), "ReadDirectoryChangesExW")));
  constexpr DWORD kWhat = FILE_NOTIFY_CHANGE_FILE_NAME | FILE_NOTIFY_CHANGE_DIR_NAME | FILE_NOTIFY_CHANGE_SIZE | FILE_NOTIFY_CHANGE_LAST_WRITE;
  ear->asked = {};
  if (!ear->plain && ask && ask(ear->folder, ear->room, sizeof ear->room, FALSE, kWhat, nullptr, &ear->asked, nullptr, 2)) return true;
  ear->plain = true;
  return ReadDirectoryChangesW(ear->folder, ear->room, sizeof ear->room, FALSE, kWhat, nullptr, &ear->asked, nullptr);
}

bool Listen(Watch* w) {
  const HANDLE h = OpenHost(PlaceOf(FolderOf(*w)), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, OPEN_EXISTING,
                            FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OVERLAPPED);
  if (h == INVALID_HANDLE_VALUE) return false;
  Ear* ear = new Ear;
  ear->folder = h;
  ear->of = w;
  ear->plain = false;
  if (!CreateIoCompletionPort(h, g_port, 0, 0) || !Hear(ear)) {
    const DWORD error = GetLastError();
    CloseHandle(h);
    delete ear;
    SetLastError(error);
    return false;
  }
  w->ear = ear;
  return true;
}

// Whether another program has the file open.  (If Windows does not say, nobody has.)
bool OpenElsewhere(const std::string& path) {
  using Query = NTSTATUS(NTAPI*)(HANDLE, IO_STATUS_BLOCK*, void*, ULONG, int);
  static const Query query = reinterpret_cast<Query>(reinterpret_cast<void*>(GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "NtQueryInformationFile")));
  const HANDLE h = OpenHost(PlaceOf(path), FILE_READ_ATTRIBUTES, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, OPEN_EXISTING, 0);
  if (h == INVALID_HANDLE_VALUE) return false;
  struct {
    ULONG count;
    ULONG_PTR ids[63];
  } who = {};
  IO_STATUS_BLOCK status = {};
  const bool said = query && query(h, &status, &who, sizeof who, 47) >= 0;  // FileProcessIdsUsingFileInformation
  CloseHandle(h);
  if (!said) return false;
  for (ULONG i = 0; i < std::min<ULONG>(who.count, 63); i++) {
    if (who.ids[i] != GetCurrentProcessId() && who.ids[i] > 4) return true;
  }
  return false;
}

const Move* Moved(const std::string& path, bool from, const Watch* w) {
  const auto it = g_moves.find(path);
  if (it == g_moves.end() || it->second.from != from || !it->second.told.insert(w).second) return nullptr;
  return &it->second;
}

void Written(Watch* w, const std::string& name) {
  if (w->mask & kCloseWrite) w->written[name] = {Nanoseconds(1) + kClosed, 0};
}

// What came together.  Whether the watch is still there.
bool Say(Watch* w) {
  const std::vector<Change> all = std::move(w->heard);
  w->heard.clear();
  const std::string folder = FolderOf(*w);
  for (size_t i = 0; i < all.size(); i++) {
    const Change& c = all[i];
    const std::string name = ProgramName(c.name), path = In(folder, name);
    if (c.name.find(L".\xF03F") != std::wstring::npos || HiddenPath(path)) continue;
    const uint32_t kind = c.folder ? kIsFolder : 0;
    if (!w->folder) {
      if (path != w->path) continue;
      if (c.action == FILE_ACTION_MODIFIED) {
        Written(w, "");
        if (!Tell(w, kModify, 0, "")) return false;
      } else if (c.action == FILE_ACTION_RENAMED_OLD_NAME) {  // the watch goes with the file
        if (i + 1 < all.size() && all[i + 1].action == FILE_ACTION_RENAMED_NEW_NAME) {
          w->path = In(folder, ProgramName(all[i + 1].name));
          i++;
        }
        if (!Tell(w, kMoveSelf, 0, "")) return false;
      } else if (c.action == FILE_ACTION_REMOVED || c.action == FILE_ACTION_RENAMED_NEW_NAME) {  // (or another one took its name)
        if (Tell(w, kDeleteSelf, 0, "")) End(w);
        return false;
      }
      continue;
    }
    bool there = true;
    switch (c.action) {
      case FILE_ACTION_ADDED:
        if (const Move* m = Moved(path, false, w)) {
          there = Tell(w, kMovedTo | kind, m->cookie, name);
        } else {
          if (!c.folder) Written(w, name);
          there = Tell(w, kCreate | kind, 0, name);
        }
        break;
      case FILE_ACTION_REMOVED: {
        // Linux says nothing of a file whose name another one takes.
        bool replaced = false;
        for (size_t k = i + 1; k < all.size() && k <= i + 2; k++) replaced |= all[k].action == FILE_ACTION_RENAMED_NEW_NAME && all[k].name == c.name;
        w->written.erase(name);
        if (replaced) break;
        const Move* m = Moved(path, true, w);
        there = m ? Tell(w, kMovedFrom | kind, m->cookie, name) : Tell(w, kDelete | kind, 0, name);
        break;
      }
      case FILE_ACTION_MODIFIED:
        if (c.folder) break;  // (what is in it changed, and that Linux tells who watches it)
        Written(w, name);
        there = Tell(w, kModify, 0, name);
        break;
      case FILE_ACTION_RENAMED_OLD_NAME:
        w->written.erase(name);
        there = Tell(w, kMovedFrom | kind, ++g_cookie, name);
        break;
      case FILE_ACTION_RENAMED_NEW_NAME:
        there = Tell(w, kMovedTo | kind, i > 0 && all[i - 1].action == FILE_ACTION_RENAMED_OLD_NAME ? g_cookie : ++g_cookie, name);
        break;
    }
    if (!there) return false;
  }
  return true;
}

void Take(Ear* ear, DWORD size) {
  Watch* w = ear->of;
  const std::wstring folder = PlaceOf(FolderOf(*w)) + L"\\";
  for (DWORD at = 0; at < size;) {
    const uint8_t* p = ear->room + at;
    DWORD next, action, attributes = 0, length;
    memcpy(&next, p, 4);
    memcpy(&action, p + 4, 4);
    const uint8_t* name = p + 12;
    if (ear->plain) {
      memcpy(&length, p + 8, 4);
    } else {  // FILE_NOTIFY_EXTENDED_INFORMATION
      memcpy(&attributes, p + 56, 4);
      memcpy(&length, p + 80, 4);
      name = p + 84;
    }
    std::wstring text(length / 2, 0);
    memcpy(text.data(), name, length);
    if (ear->plain && action != FILE_ACTION_REMOVED) attributes = HostAttributes(folder + text);
    w->heard.push_back({action, text, attributes != INVALID_FILE_ATTRIBUTES && (attributes & FILE_ATTRIBUTE_DIRECTORY)});
    if (next == 0) break;
    at += next;
  }
  w->last = Nanoseconds(1);
  if (w->first == 0) w->first = w->last;
}

void Answered(Ear* ear, bool good, DWORD size) {
  Watch* w = ear->of;
  if (!w) {
    delete ear;
    return;
  }
  if (good) {
    if (size) Take(ear, size);
    else Put(w->of, {-1, kOverflow, 0, ""});
    if (Hear(ear)) return;
  }
  // The folder is gone, or its disk.
  CloseHandle(ear->folder);
  delete ear;
  w->ear = nullptr;
  if (!Say(w)) return;
  if (HostAttributes(PlaceOf(FolderOf(*w))) != INVALID_FILE_ATTRIBUTES && Listen(w)) return;
  if (Tell(w, kDeleteSelf, 0, "")) End(w);
}

// All that is due, and when the next is.
uint64_t Work() {
  const uint64_t now = Nanoseconds(1);
  uint64_t next = UINT64_MAX;
  for (auto it = g_moves.begin(); it != g_moves.end();) it = now - it->second.when > 2000 * kMs ? g_moves.erase(it) : std::next(it);
  for (const File* file : g_all) {
    Notify* n = static_cast<Notify*>(const_cast<File*>(file));
    std::vector<int> numbers;
    for (const auto& one : n->watches) numbers.push_back(one.first);
    for (int number : numbers) {
      Watch* w = n->watches[number].get();
      if (!w->heard.empty()) {
        const uint64_t when = std::min(w->last + kQuiet, w->first + kLatest);
        if (when > now) {
          next = std::min(next, when);
          continue;
        }
        w->first = 0;
        if (!Say(w)) continue;
      }
      bool there = true;
      for (auto it = w->written.begin(); there && it != w->written.end();) {
        Due& due = it->second;
        if (due.when > now) {
          if (due.when != UINT64_MAX) next = std::min(next, due.when);
          ++it;
          continue;
        }
        const std::string path = w->folder ? In(w->path, it->first) : w->path;
        bool here;
        {
          Lock lock(&g_writers_lock);
          here = g_writers.count(path) != 0;
          if (here) due.when = UINT64_MAX;  // (WriterLeft looks again)
        }
        if (here) {
          ++it;
          continue;
        }
        if (due.tries < 7 && OpenElsewhere(path)) {
          due.when = now + (kClosed << due.tries++);
          next = std::min(next, due.when);
          ++it;
          continue;
        }
        const std::string name = it->first;
        it = w->written.erase(it);
        there = Tell(w, kCloseWrite, 0, name);
      }
    }
  }
  return next;
}

DWORD WINAPI Watcher(void*) {
  uint64_t next = UINT64_MAX;
  for (;;) {
    const uint64_t now = Nanoseconds(1);
    const DWORD wait = next == UINT64_MAX ? INFINITE : next <= now ? 0 : static_cast<DWORD>(std::min<uint64_t>((next - now) / kMs + 1, 60000));
    DWORD size = 0;
    ULONG_PTR key = 0;
    OVERLAPPED* asked = nullptr;
    const bool good = GetQueuedCompletionStatus(g_port, &size, &key, &asked, wait);
    if (key == kDrain) {  // (twice: what Windows kept meanwhile comes behind the first one)
      if (size > 0) PostQueuedCompletionStatus(g_port, size - 1, kDrain, asked);
      else SetEvent(reinterpret_cast<HANDLE>(asked));
      continue;
    }
    bool told;
    {
      Lock lock(&g_watch_lock);
      if (asked) Answered(reinterpret_cast<Ear*>(asked), good, size);
      next = Work();
      told = g_told;
      g_told = false;
    }
    if (told) FileChanged();
  }
}

Notify::~Notify() {
  Lock lock(&g_watch_lock);
  g_all.erase(this);
  for (auto& one : watches) {
    Stop(one.second.get());
    for (auto& m : g_moves) m.second.told.erase(one.second.get());
    g_count--;
  }
}

Notify* Of(File* file) { return g_all.count(file) ? static_cast<Notify*>(file) : nullptr; }

bool Under(const std::string& path, const std::string& folder) { return path == folder || path.starts_with(folder + "/"); }

template <typename F>
void Each(F work) {
  for (const File* file : g_all) {
    std::vector<Watch*> all;
    for (const auto& one : static_cast<Notify*>(const_cast<File*>(file))->watches) all.push_back(one.second.get());
    for (Watch* w : all) work(w);
  }
}

}  // namespace

FileRef NewNotify() { return std::make_shared<Notify>(); }

int64_t AddWatch(File* file, const std::string& name, uint32_t mask) {
  if (!(mask & kAllEvents) || ((mask & kMaskAdd) && (mask & kMaskCreate))) return -kEINVAL;
  std::string path;
  if (int64_t e = WholePath(name, !(mask & kNoFollow), &path)) return e;
  Stat s;
  if (int64_t e = StatPath(-1, path, false, &s)) return e;
  const bool folder = (s.mode & 0170000) == 0040000;
  if ((mask & kOnlyFolder) && !folder) return -kENOTDIR;
  Lock lock(&g_watch_lock);
  Notify* n = Of(file);
  if (!n) return -kEINVAL;
  for (auto& one : n->watches) {
    if (one.second->path != path) continue;
    if (mask & kMaskCreate) return -kEEXIST;
    one.second->mask = mask & kMaskAdd ? one.second->mask | mask : mask;
    return one.first;
  }
  if (!g_port) {
    g_port = CreateIoCompletionPort(INVALID_HANDLE_VALUE, nullptr, 0, 1);
    CloseHandle(CreateThread(nullptr, 1 << 18, Watcher, nullptr, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr));
  }
  auto w = std::make_unique<Watch>();
  w->of = n;
  w->number = n->last + 1;
  w->mask = mask;
  w->path = path;
  w->folder = folder;
  // (What is made when it is read, as /proc, has no place in Windows, and nothing is told of it in Linux either.)
  const bool made = Under(path, "/proc") || Under(path, "/sys") || Under(path, "/dev");
  if (!made && !Listen(w.get())) {
    const DWORD error = GetLastError();
    if (g_verbose) Log("%s is not watched: Windows error %lu", path.c_str(), error);
    return error == ERROR_ACCESS_DENIED ? -kEACCES : error == ERROR_FILE_NOT_FOUND || error == ERROR_PATH_NOT_FOUND ? -kENOENT : -kENOSPC;
  }
  g_count++;
  n->watches[++n->last] = std::move(w);
  return n->last;
}

int64_t RemoveWatch(File* file, int number) {
  {
    Lock lock(&g_watch_lock);
    Notify* n = Of(file);
    if (!n || !n->watches.count(number)) return -kEINVAL;
    End(n->watches[number].get());
  }
  FileChanged();
  return 0;
}

void WriterCame(const std::string& path) {
  Lock lock(&g_writers_lock);
  g_writers[path]++;
}

void WriterLeft(const std::string& path) {
  {
    Lock lock(&g_writers_lock);
    const auto it = g_writers.find(path);
    if (it == g_writers.end() || --it->second > 0) return;
    g_writers.erase(it);
  }
  if (g_count == 0) return;
  Lock lock(&g_watch_lock);
  bool waits = false;
  Each([&](Watch* w) {
    const std::string folder = w->folder ? In(w->path, "") : "";
    const std::string name = w->folder ? (path.starts_with(folder) ? path.substr(folder.size()) : "/") : (path == w->path ? "" : "/");
    const auto it = w->written.find(name);
    if (it == w->written.end()) return;
    it->second.when = Nanoseconds(1) + kClosed;  // (the last changes come only now)
    waits = true;
  });
  if (waits) PostQueuedCompletionStatus(g_port, 0, kLook, nullptr);
}

void MoveBegins(const std::string& from, const std::string& to) {
  if (g_count == 0 || from.substr(0, from.rfind('/')) == to.substr(0, to.rfind('/'))) return;
  Lock lock(&g_watch_lock);
  const uint32_t cookie = ++g_cookie;
  g_moves[from] = {cookie, Nanoseconds(1), true, {}};
  g_moves[to] = {cookie, Nanoseconds(1), false, {}};
}

void MoveFailed(const std::string& from, const std::string& to) {
  if (g_count == 0) return;
  Lock lock(&g_watch_lock);
  g_moves.erase(from);
  g_moves.erase(to);
}

void FolderLeaves(const std::string& path) {
  if (g_count == 0) return;
  bool any = false;
  {
    Lock lock(&g_watch_lock);
    Each([&](Watch* w) { any |= w->ear && Under(FolderOf(*w), path); });
  }
  if (!any) return;
  // First comes what Windows has to tell until now.
  if (const HANDLE done = CreateEventW(nullptr, FALSE, FALSE, nullptr)) {
    PostQueuedCompletionStatus(g_port, 2, kDrain, reinterpret_cast<OVERLAPPED*>(done));
    WaitForSingleObject(done, INFINITE);
    CloseHandle(done);
  }
  Lock lock(&g_watch_lock);
  Each([&](Watch* w) {
    if (Under(FolderOf(*w), path)) Stop(w);
  });
}

void FolderLeft(const std::string& path, const std::string& to) {
  if (g_count == 0) return;
  {
    Lock lock(&g_watch_lock);
    Each([&](Watch* w) {
      if (w->ear || !Under(FolderOf(*w), path)) return;
      const bool itself = w->path == path;
      if (!Say(w)) return;
      if (to != path && !to.empty()) {
        w->path = to + w->path.substr(path.size());
        if (itself && !Tell(w, kMoveSelf, 0, "")) return;
      }
      if (!to.empty() && Listen(w)) return;
      if (Tell(w, kDeleteSelf, 0, "")) End(w);
    });
  }
  FileChanged();
}
