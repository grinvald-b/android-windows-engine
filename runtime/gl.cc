// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// /dev/engine/gl: OpenGL ES of Windows, for framework/native/gl.c.  It is ANGLE,
// which comes with the web view of Windows.  ioctl(0x4701) with {name, 0} gives
// the address of code that calls the function of that name, from any thread of
// Android and with the calling convention of Windows.
#include "engine.h"

#include <algorithm>
#include <type_traits>

extern "C" void HostGate();  // enter.S

namespace {

HMODULE g_egl, g_gles;
FARPROC(WINAPI* g_find)(const char*);
using EGLDisplay = void*;
using EGLSurface = void*;
using EGLContext = void*;
using EGLBoolean = unsigned;
SRWLOCK g_names_lock = SRWLOCK_INIT;
std::map<uint64_t, std::string> g_names;  // of the functions that were asked for

// ---------------------------------------------------------------- one at a time
// All contexts of ANGLE draw through the one device of Direct3D 11, which is not
// made for several threads: ANGLE keeps what it last set there, and believes that
// nobody else changed it.  In an Android app several threads draw at once.  So
// each call waits for its turn, and a thread that comes after another one makes
// its context current again, after which ANGLE sets everything anew.
struct Current {
  EGLDisplay display;
  EGLSurface draw, read;
  EGLContext context;
};
SRWLOCK g_card = SRWLOCK_INIT;
DWORD g_owner;            // the thread whose context the device has
int64_t g_since, g_last;  // when it began, and its last call
std::map<DWORD, Current> g_current;
struct Doomed {
  EGLDisplay display;
  void* object;
  bool surface;
};
std::vector<Doomed> g_doomed;  // destroyed while current somewhere
EGLBoolean(WINAPI* g_make_current)(EGLDisplay, EGLSurface, EGLSurface, EGLContext);
EGLBoolean(WINAPI* g_destroy_surface)(EGLDisplay, EGLSurface);
EGLBoolean(WINAPI* g_destroy_context)(EGLDisplay, EGLContext);
EGLBoolean(WINAPI* g_release_thread)();

// Gone with the thread.  (Its number may be given to another one.)
struct Leaving {
  bool used = false;
  ~Leaving();
};
thread_local Leaving t_leaving;

bool InUse(void* object) {
  for (const auto& [thread, c] : g_current) {
    if (c.draw == object || c.read == object || c.context == object) return true;
  }
  return false;
}

void Bury() {
  for (size_t i = 0; i < g_doomed.size();) {
    const Doomed d = g_doomed[i];
    if (InUse(d.object)) {
      i++;
      continue;
    }
    g_doomed.erase(g_doomed.begin() + i);
    d.surface ? g_destroy_surface(d.display, d.object) : g_destroy_context(d.display, d.object);
  }
}

Leaving::~Leaving() {
  if (!used) return;
  // (Nothing of ANGLE here: Windows holds a lock of its own while a thread ends.)
  Lock lock(&g_card);
  g_current.erase(GetCurrentThreadId());
  if (g_owner == GetCurrentThreadId()) g_owner = 0;
}

int64_t Ticks() {
  LARGE_INTEGER t;
  QueryPerformanceCounter(&t);
  return t.QuadPart;
}

// These four are called with the lock, through the gate.
EGLBoolean WINAPI MakeCurrent(EGLDisplay display, EGLSurface draw, EGLSurface read, EGLContext context) {
  const EGLBoolean done = g_make_current(display, draw, read, context);
  if (!done) return done;
  t_leaving.used = true;
  if (context) {
    g_current[GetCurrentThreadId()] = {display, draw, read, context};
  } else {
    g_current.erase(GetCurrentThreadId());
  }
  if (!g_doomed.empty()) Bury();
  return done;
}

EGLBoolean WINAPI ReleaseThread() {
  const EGLBoolean done = g_release_thread();
  g_current.erase(GetCurrentThreadId());
  if (!g_doomed.empty()) Bury();
  return done;
}

EGLBoolean WINAPI DestroySurface(EGLDisplay display, EGLSurface surface) {
  if (!InUse(surface)) return g_destroy_surface(display, surface);
  g_doomed.push_back({display, surface, true});
  return 1;
}

EGLBoolean WINAPI DestroyContext(EGLDisplay display, EGLContext context) {
  if (!InUse(context)) return g_destroy_context(display, context);
  g_doomed.push_back({display, context, false});
  return 1;
}

FARPROC Ours(const std::string& name, FARPROC real) {
  const auto take = [real](auto* theirs, auto ours) {
    *theirs = reinterpret_cast<std::remove_pointer_t<decltype(theirs)>>(reinterpret_cast<void*>(real));
    return reinterpret_cast<FARPROC>(reinterpret_cast<void*>(ours));
  };
  if (!real) return real;
  if (name == "eglMakeCurrent") return take(&g_make_current, &MakeCurrent);
  if (name == "eglReleaseThread") return take(&g_release_thread, &ReleaseThread);
  if (name == "eglDestroySurface") return take(&g_destroy_surface, &DestroySurface);
  if (name == "eglDestroyContext") return take(&g_destroy_context, &DestroyContext);
  return real;
}

// The newest version in a folder such as ...\EdgeWebView\Application\131.0.2903.70.
std::wstring Newest(const std::wstring& folder) {
  WIN32_FIND_DATAW found;
  HANDLE find = FindFirstFileW((folder + L"\\*").c_str(), &found);
  if (find == INVALID_HANDLE_VALUE) return L"";
  std::wstring best;
  std::vector<int> version;
  do {
    std::vector<int> now;
    const wchar_t* at = found.cFileName;
    while (*at >= L'0' && *at <= L'9') {
      now.push_back(_wtoi(at));
      while (*at >= L'0' && *at <= L'9') at++;
      if (*at == L'.') at++;
    }
    if (now.size() != 4 || *at || now <= version) continue;
    const std::wstring place = folder + L"\\" + found.cFileName;
    if (GetFileAttributesW((place + L"\\libGLESv2.dll").c_str()) == INVALID_FILE_ATTRIBUTES) continue;
    version = now;
    best = place;
  } while (FindNextFileW(find, &found));
  FindClose(find);
  return best;
}

bool Load(const std::wstring& folder) {
  if (folder.empty()) return false;
  // (libEGL.dll looks for the other one by its name.)
  g_gles = LoadLibraryExW((folder + L"\\libGLESv2.dll").c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
  if (g_gles) g_egl = LoadLibraryExW((folder + L"\\libEGL.dll").c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
  if (!g_egl) return false;
  g_find = reinterpret_cast<decltype(g_find)>(reinterpret_cast<void*>(GetProcAddress(g_egl, "eglGetProcAddress")));
  if (g_verbose) Log("OpenGL ES from %ls", folder.c_str());
  return g_find != nullptr;
}

bool Start() {
  if (GetEnvironmentVariableW(L"ENGINE_NO_GL", nullptr, 0) != 0) return false;
  wchar_t own[MAX_PATH * 4];
  const DWORD n = GetModuleFileNameW(nullptr, own, MAX_PATH * 4);
  std::wstring mine(own, n);
  mine = mine.substr(0, mine.find_last_of(L'\\')) + L"\\angle";
  if (GetFileAttributesW((mine + L"\\libGLESv2.dll").c_str()) != INVALID_FILE_ATTRIBUTES && Load(mine)) return true;
  for (const wchar_t* variable : {L"ProgramFiles(x86)", L"ProgramFiles", L"LOCALAPPDATA"}) {
    wchar_t base[MAX_PATH];
    if (!GetEnvironmentVariableW(variable, base, MAX_PATH)) continue;
    for (const wchar_t* place : {L"EdgeWebView\\Application", L"Edge\\Application", L"EdgeCore"}) {
      if (Load(Newest(std::wstring(base) + L"\\Microsoft\\" + place))) return true;
    }
  }
  Log("no OpenGL ES: neither the web view of Windows nor Edge is there");
  return false;
}

// mov $function, %r11; mov $HostGate, %r10; jmp *%r10
uint64_t Stub(const char* name) {
  static SRWLOCK lock_of = SRWLOCK_INIT;
  static std::map<std::string, uint64_t> known;
  static uint8_t *page, *end;
  Lock lock(&lock_of);
  if (const auto it = known.find(name); it != known.end()) return it->second;
  FARPROC function = GetProcAddress(strncmp(name, "egl", 3) == 0 ? g_egl : g_gles, name);
  if (!function) function = g_find(name);
  function = Ours(name, function);
  uint64_t result = 0;
  if (function) {
    {
      Lock names(&g_names_lock);
      g_names[reinterpret_cast<uint64_t>(function)] = name;
    }
    if (end - page < 32) {
      constexpr size_t kSize = 65536;
      page = static_cast<uint8_t*>(VirtualAlloc(nullptr, kSize, MEM_RESERVE | MEM_COMMIT, PAGE_EXECUTE_READWRITE));
      if (!page) return 0;
      end = page + kSize;
    }
    uint8_t code[23] = {0x49, 0xBB, 0, 0, 0, 0, 0, 0, 0, 0, 0x49, 0xBA, 0, 0, 0, 0, 0, 0, 0, 0, 0x41, 0xFF, 0xE2};
    const uint64_t to = reinterpret_cast<uint64_t>(function), gate = reinterpret_cast<uint64_t>(&HostGate);
    memcpy(code + 2, &to, 8);
    memcpy(code + 12, &gate, 8);
    memcpy(page, code, sizeof code);
    FlushInstructionCache(GetCurrentProcess(), page, sizeof code);
    result = reinterpret_cast<uint64_t>(page);
    page += 32;
  }
  known[name] = result;
  return result;
}

class Gl : public File {
 public:
  int64_t Read(void*, uint64_t, int64_t) override { return 0; }
  int64_t Write(const void*, uint64_t, int64_t) override { return -kEINVAL; }
  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    uint64_t question[2];
    std::string name;
    if (request != 0x4701) return -kEINVAL;
    if (!ReadGuest(argument, &question) || !ReadString(question[0], &name)) return -kEFAULT;
    question[1] = Stub(name.c_str());
    if (!WriteGuest(argument, question)) return -kEFAULT;
    return question[1] ? 0 : -kENOENT;
  }
  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 5;
    out->nlink = 1;
    out->mode = 0020666;
    out->rdev = 0x0A00 | 203;
    out->blksize = 4096;
    return 0;
  }
};

}  // namespace

// Before and after each call of ANGLE (enter.S).
extern "C" void GateEnter() {
  static const int64_t second = [] {
    LARGE_INTEGER f;
    QueryPerformanceFrequency(&f);
    return f.QuadPart;
  }();
  const DWORD me = GetCurrentThreadId();
  for (int turns = 0;; turns++) {
    AcquireSRWLockExclusive(&g_card);
    if (g_owner == me) return;
    const int64_t now = Ticks();
    // Changing takes long, so whoever draws keeps the device for a while.
    if (g_owner != 0 && now - g_last < second / 10000 && now - g_since < second / 250) {
      ReleaseSRWLockExclusive(&g_card);
      if (turns < 50) {
        YieldProcessor();
      } else {
        SwitchToThread();
      }
      continue;
    }
    g_owner = me;
    g_since = g_last = now;
    if (const auto it = g_current.find(me); it != g_current.end()) {
      const Current c = it->second;
      // (ANGLE does nothing if a thread asks for the context that it has.)
      g_make_current(c.display, nullptr, nullptr, nullptr);
      if (!g_make_current(c.display, c.draw, c.read, c.context)) Log("a context is lost");
    }
    return;
  }
}

extern "C" void GateLeave() {
  g_last = Ticks();
  ReleaseSRWLockExclusive(&g_card);
}

bool HasGl() { return g_gles != nullptr; }

std::string GlName(uint64_t address) {
  if (!TryAcquireSRWLockShared(&g_names_lock)) return "";
  auto it = g_names.upper_bound(address);
  std::string name = it == g_names.begin() ? "" : std::prev(it)->second;
  if (!name.empty() && address - std::prev(it)->first > 0x1000) name.clear();
  ReleaseSRWLockShared(&g_names_lock);
  return name;
}

FileRef NewGl() {
  static const bool there = Start();
  return there ? std::make_shared<Gl>() : nullptr;
}
