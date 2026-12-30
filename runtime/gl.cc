// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// /dev/engine/gl: OpenGL ES of Windows, for framework/native/gl.c.  It is ANGLE,
// which comes with the web view of Windows.  ioctl(0x4701) with {name, 0} gives
// the address of code that calls the function of that name, from any thread of
// Android and with the calling convention of Windows.
#include "engine.h"

#include <d3dcompiler.h>

#include <algorithm>
#include <set>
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
int64_t g_entered;        // when the call began that runs now
DWORD g_inside;           // and its thread
std::map<DWORD, Current> g_current;
struct Doomed {
  EGLDisplay display;
  void* object;
  bool surface;
};
std::vector<Doomed> g_doomed;  // destroyed while current somewhere
// Programs for drawing that were linked, and may still be made: ANGLE does that on threads of its own.
struct Making {
  EGLContext context;
  unsigned program;
};
std::vector<Making> g_making;
std::set<uint64_t> g_of_program;  // the functions whose first word is a program, and which wait until it is made
void(WINAPI* g_link_program)(unsigned);
void(WINAPI* g_program_value)(unsigned, unsigned, int*);
uint8_t(WINAPI* g_is_program)(unsigned);
const uint8_t*(WINAPI* g_words)(unsigned);
constexpr unsigned kCompletionStatus = 0x91B1, kExtensions = 0x1F03;  // GL_KHR_parallel_shader_compile
EGLBoolean(WINAPI* g_make_current)(EGLDisplay, EGLSurface, EGLSurface, EGLContext);
EGLBoolean(WINAPI* g_destroy_surface)(EGLDisplay, EGLSurface);
EGLBoolean(WINAPI* g_destroy_context)(EGLDisplay, EGLContext);
EGLBoolean(WINAPI* g_release_thread)();
EGLBoolean(WINAPI* g_initialize)(EGLDisplay, int*, int*);

// Gone with the thread.  (Its number may be given to another one.)
struct Leaving {
  bool used = false;
  ~Leaving();
};
thread_local Leaving t_leaving;
thread_local uint64_t t_function;  // that this thread called last

// The last calls of all threads, for the report of a crash.  With g_card.
struct GlCall {
  uint64_t function;
  DWORD thread;
  uint64_t words[4];
};
constexpr size_t kCalls = 256;
GlCall g_calls[kCalls];
size_t g_call_count;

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

const int64_t g_second = [] {
  LARGE_INTEGER f;
  QueryPerformanceFrequency(&f);
  return f.QuadPart;
}();

// These are called with the lock, through the gate.
EGLBoolean WINAPI MakeCurrent(EGLDisplay display, EGLSurface draw, EGLSurface read, EGLContext context) {
  const EGLBoolean done = g_make_current(display, draw, read, context);
  if (!done) {
    static int told = 0;
    if (told < 5) {
      told++;
      Log("eglMakeCurrent(%p, %p) refused", draw, context);
      for (const auto& [thread, c] : g_current) Log("  thread %lu has %p, %p", thread, c.draw, c.context);
      for (const Doomed& d : g_doomed) Log("  %p was destroyed", d.object);
    }
    return done;
  }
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
  std::erase_if(g_making, [context](const Making& m) { return m.context == context; });
  if (!InUse(context)) return g_destroy_context(display, context);
  g_doomed.push_back({display, context, false});
  return 1;
}

void WINAPI LinkProgram(unsigned program) {
  g_link_program(program);
  static const bool tells = [] {
    const char* all = reinterpret_cast<const char*>(g_words(kExtensions));
    const bool has = all != nullptr && strstr(all, "GL_KHR_parallel_shader_compile") != nullptr;
    if (!has) Log("OpenGL does not tell when a program is made");
    return has;
  }();
  const auto it = g_current.find(GetCurrentThreadId());
  if (!tells || it == g_current.end()) return;
  for (const Making& m : g_making) {
    if (m.program == program && m.context == it->second.context) return;
  }
  g_making.push_back({it->second.context, program});
}

// Whether this call would wait for a program that is still made.  Windows may need minutes for a large one, and
// whoever waits must not have the device in that time: everything else that the app draws would wait too.
bool MustWait(uint64_t function, const uint64_t* words) {
  if (g_making.empty() || g_of_program.count(function) == 0) return false;
  const unsigned program = static_cast<unsigned>(words[0]);
  if (function == reinterpret_cast<uint64_t>(g_program_value) && static_cast<unsigned>(words[1]) == kCompletionStatus) return false;
  const auto current = g_current.find(GetCurrentThreadId());
  if (current == g_current.end()) return false;
  bool asked = false, waits = false;
  std::erase_if(g_making, [&](const Making& m) {
    if (m.program != program) return false;
    if (!asked) {
      asked = true;
      // (The number may be of a program that this context does not know, and to ask about that one is an error.)
      int made = 1;
      if (g_is_program(program)) g_program_value(program, kCompletionStatus, &made);
      waits = !made;
    }
    return !waits && m.context == current->second.context;
  });
  return waits;
}

// ---------------------------------------------------------------- what is kept
// Making machine code of an app's drawing programs takes seconds, so ANGLE gives us
// the result to keep, for the next time and for other apps.
std::wstring KeptAt(const void* key, intptr_t size) {
  static const std::wstring folder = [] {
    // (What one app keeps must not run in another: in a box it is the app's own.)
    std::wstring f = Boxed() ? TemporaryFolder() + L"cache" : HostRoot() + L"\\data\\cache";
    CreateDirectoryW(f.c_str(), nullptr);
    f += L"\\gl";
    CreateDirectoryW(f.c_str(), nullptr);
    // What nobody has used for a month goes, and everything if it is too much.
    WIN32_FIND_DATAW found;
    HANDLE find = FindFirstFileW((f + L"\\*").c_str(), &found);
    uint64_t all = 0;
    FILETIME now;
    GetSystemTimeAsFileTime(&now);
    const auto number = [](const FILETIME& t) { return static_cast<uint64_t>(t.dwHighDateTime) << 32 | t.dwLowDateTime; };
    if (find != INVALID_HANDLE_VALUE) {
      do {
        if (found.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) continue;
        all += found.nFileSizeLow;
        if (all > 256 << 20 || number(found.ftLastWriteTime) + 30ull * 86400 * 10000000 < number(now)) {
          DeleteFileW((f + L"\\" + found.cFileName).c_str());
        }
      } while (FindNextFileW(find, &found));
      FindClose(find);
    }
    return f;
  }();
  uint64_t a = 14695981039346656037ull, b = 0x9E3779B97F4A7C15ull;
  for (intptr_t i = 0; i < size; i++) {
    const uint8_t c = static_cast<const uint8_t*>(key)[i];
    a = (a ^ c) * 1099511628211ull;
    b = (b + c) * 0xD6E8FEB86659FD93ull;
    b ^= b >> 32;
  }
  wchar_t name[40];
  swprintf(name, 40, L"\\%016llx%016llx", static_cast<unsigned long long>(a), static_cast<unsigned long long>(b));
  return folder + name;
}

void WINAPI Keep(const void* key, intptr_t key_size, const void* value, intptr_t size) {
  if (size <= 0 || size > 16 << 20) return;
  const std::wstring place = KeptAt(key, key_size), part = place + L"." + std::to_wstring(GetCurrentThreadId());
  HANDLE h = CreateFileW(part.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
  if (h == INVALID_HANDLE_VALUE) return;
  DWORD n = 0;
  const bool done = WriteFile(h, value, static_cast<DWORD>(size), &n, nullptr) && n == size;
  CloseHandle(h);
  if (!done || !MoveFileExW(part.c_str(), place.c_str(), MOVEFILE_REPLACE_EXISTING)) DeleteFileW(part.c_str());
}

// Asked twice: how much there is, and for it.
intptr_t WINAPI Kept(const void* key, intptr_t key_size, void* value, intptr_t room) {
  HANDLE h = CreateFileW(KeptAt(key, key_size).c_str(), GENERIC_READ | FILE_WRITE_ATTRIBUTES,
                         FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr, OPEN_EXISTING, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) return 0;
  LARGE_INTEGER size;
  intptr_t result = GetFileSizeEx(h, &size) && size.QuadPart <= 16 << 20 ? size.QuadPart : 0;
  if (value != nullptr && result != 0 && room >= result) {
    DWORD n = 0;
    if (!ReadFile(h, value, static_cast<DWORD>(result), &n, nullptr) || n != result) result = 0;
    FILETIME now;
    GetSystemTimeAsFileTime(&now);
    SetFileTime(h, nullptr, nullptr, &now);
  }
  CloseHandle(h);
  return result;
}

EGLBoolean WINAPI Initialize(EGLDisplay display, int* major, int* minor) {
  const EGLBoolean done = g_initialize(display, major, minor);
  static EGLDisplay told;
  if (done && told != display) {
    told = display;
    const auto keep = reinterpret_cast<void(WINAPI*)(EGLDisplay, decltype(&Keep), decltype(&Kept))>(
        reinterpret_cast<void*>(g_find("eglSetBlobCacheFuncsANDROID")));
    if (keep) keep(display, &Keep, &Kept);
    if (g_verbose) Log("drawing programs are %s", keep ? "kept" : "not kept");
  }
  return done;
}

FARPROC Ours(const std::string& name, FARPROC real) {
  const auto take = [real](auto* theirs, auto ours) {
    *theirs = reinterpret_cast<std::remove_pointer_t<decltype(theirs)>>(reinterpret_cast<void*>(real));
    return reinterpret_cast<FARPROC>(reinterpret_cast<void*>(ours));
  };
  if (!real) return real;
  if (name == "eglMakeCurrent") return take(&g_make_current, &MakeCurrent);
  if (name == "eglInitialize") return take(&g_initialize, &Initialize);
  if (name == "eglReleaseThread") return take(&g_release_thread, &ReleaseThread);
  if (name == "eglDestroySurface") return take(&g_destroy_surface, &DestroySurface);
  if (name == "eglDestroyContext") return take(&g_destroy_context, &DestroyContext);
  if (name == "glLinkProgram") {
    const auto find = [](auto* to, const char* which) {
      *to = reinterpret_cast<std::remove_pointer_t<decltype(to)>>(reinterpret_cast<void*>(GetProcAddress(g_gles, which)));
      return *to != nullptr;
    };
    if (find(&g_program_value, "glGetProgramiv") && find(&g_is_program, "glIsProgram") && find(&g_words, "glGetString")) {
      return take(&g_link_program, &LinkProgram);
    }
  }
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

// ---------------------------------------------------------------- the compiler of Windows
// ANGLE wants every program for drawing optimized.  For a very long one that takes minutes (four, for one of 150000 letters),
// and 15 seconds without; whatever draws with it waits, and the driver of the graphics card optimizes the result anyway.
constexpr SIZE_T kLongProgram = 100000;
decltype(&D3DCompile) g_compile;

HRESULT WINAPI Compile(const void* text, SIZE_T size, const char* name, const D3D_SHADER_MACRO* macros, ID3DInclude* include,
                       const char* entry, const char* target, UINT flags, UINT more, ID3DBlob** code, ID3DBlob** errors) {
  if (size > kLongProgram) {
    const UINT quick = (flags & ~(D3DCOMPILE_OPTIMIZATION_LEVEL0 | D3DCOMPILE_OPTIMIZATION_LEVEL2 | D3DCOMPILE_OPTIMIZATION_LEVEL3)) |
                       D3DCOMPILE_SKIP_OPTIMIZATION;
    const int64_t began = Ticks();
    const HRESULT result = g_compile(text, size, name, macros, include, entry, target, quick, more, code, errors);
    Log("a program for drawing of %zu letters was compiled in %lld ms, not optimized: %lx", static_cast<size_t>(size),
        (Ticks() - began) * 1000 / g_second, static_cast<unsigned long>(result));
    if (SUCCEEDED(result)) return result;
    // (Not optimized it may need more than there is of something: then as ANGLE asked.)
    for (ID3DBlob** one : {code, errors}) {
      if (one && *one) (*one)->Release();
      if (one) *one = nullptr;
    }
  }
  return g_compile(text, size, name, macros, include, entry, target, flags, more, code, errors);
}

FARPROC WINAPI FindForAngle(HMODULE module, const char* name) {
  const FARPROC there = GetProcAddress(module, name);
  if (there == nullptr || reinterpret_cast<uintptr_t>(name) <= 0xFFFF || strcmp(name, "D3DCompile") != 0) return there;
  g_compile = reinterpret_cast<decltype(g_compile)>(reinterpret_cast<void*>(there));
  return reinterpret_cast<FARPROC>(reinterpret_cast<void*>(&Compile));
}

// ANGLE looks for the compiler with GetProcAddress, when it needs it: it gets ours.
bool TakeCompiler() {
  auto* base = reinterpret_cast<uint8_t*>(g_gles);
  const auto* nt = reinterpret_cast<IMAGE_NT_HEADERS64*>(base + reinterpret_cast<IMAGE_DOS_HEADER*>(base)->e_lfanew);
  const IMAGE_DATA_DIRECTORY& imports = nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_IMPORT];
  if (imports.VirtualAddress == 0) return false;
  for (auto* d = reinterpret_cast<IMAGE_IMPORT_DESCRIPTOR*>(base + imports.VirtualAddress); d->Name; d++) {
    if (d->OriginalFirstThunk == 0) continue;
    auto* names = reinterpret_cast<IMAGE_THUNK_DATA64*>(base + d->OriginalFirstThunk);
    auto* places = reinterpret_cast<IMAGE_THUNK_DATA64*>(base + d->FirstThunk);
    for (; names->u1.AddressOfData; names++, places++) {
      if (IMAGE_SNAP_BY_ORDINAL64(names->u1.Ordinal)) continue;
      const char* name = reinterpret_cast<IMAGE_IMPORT_BY_NAME*>(base + names->u1.AddressOfData)->Name;
      if (strcmp(name, "GetProcAddress") != 0) continue;
      DWORD old;
      if (!VirtualProtect(places, sizeof *places, PAGE_READWRITE, &old)) return false;
      places->u1.Function = reinterpret_cast<uint64_t>(&FindForAngle);
      VirtualProtect(places, sizeof *places, old, &old);
      return true;
    }
  }
  return false;
}

bool Load(const std::wstring& folder) {
  if (folder.empty()) return false;
  // (libEGL.dll looks for the other one by its name.)
  g_gles = LoadLibraryExW((folder + L"\\libGLESv2.dll").c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
  if (g_gles) g_egl = LoadLibraryExW((folder + L"\\libEGL.dll").c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
  if (!g_egl) return false;
  if (!TakeCompiler()) Log("the compiler for drawing stays as it is: long programs take minutes");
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

bool OfProgram(const char* name) {
  if (strncmp(name, "glCreate", 8) == 0 || strcmp(name, "glIsProgram") == 0) return false;
  if (strncmp(name, "gl", 2) == 0 && strstr(name, "Program") != nullptr && strstr(name, "Pipeline") == nullptr) return true;
  for (const char* one : {"glGetActive", "glGetUniform", "glGetnUniform", "glGetAttribLocation", "glGetFragData", "glGetAttachedShaders",
                          "glAttachShader", "glDetachShader", "glBindAttribLocation", "glUniformBlockBinding", "glTransformFeedbackVaryings"}) {
    if (strncmp(name, one, strlen(one)) == 0) return true;
  }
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
    if (OfProgram(name)) {
      Lock card(&g_card);
      g_of_program.insert(reinterpret_cast<uint64_t>(function));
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

// The device is of this thread after this, with its context.
static void TakeCard() {
  const int64_t second = g_second;
  const DWORD me = GetCurrentThreadId();
  for (int turns = 0;; turns++) {
    AcquireSRWLockExclusive(&g_card);
    const int64_t now = g_entered = Ticks();
    g_inside = me;
    if (g_owner == me) return;
    // Changing takes long, so whoever draws keeps the device for a while.
    if (g_owner != 0 && now - g_last < second / 10000 && now - g_since < second / 250) {
      g_inside = 0;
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

// Before and after each call of ANGLE (enter.S).
extern "C" void GateEnter(uint64_t function, const uint64_t* words) {
  ComesIn(CurrentThread());
  t_function = function;
  TakeCard();
  for (int64_t began = 0; MustWait(function, words); TakeCard()) {
    const int64_t now = Ticks();
    if (began == 0) began = now;
    g_last = 0;  // (whoever draws need not leave it to this thread for a while)
    g_inside = 0;
    ReleaseSRWLockExclusive(&g_card);
    Waits waits;
    WaitUntil(nullptr, Nanoseconds(1) + (now - began < g_second / 5 ? 500000 : 10000000));  // (most are made at once)
  }
  g_calls[g_call_count++ % kCalls] = {function, GetCurrentThreadId(), {words[0], words[1], words[2], words[3]}};
}

extern "C" void GateLeave() {
  const int64_t began = g_entered;
  g_last = Ticks();
  if (g_last - began > 2 * g_second) Log("OpenGL needed %lld ms for %s", (g_last - began) * 1000 / g_second, GlCalled().c_str());
  g_inside = 0;
  ReleaseSRWLockExclusive(&g_card);
  GoesOut(CurrentThread());
}

bool HasGl() { return g_gles != nullptr; }

// (Read without the lock, which that thread has.)
unsigned long GlInside(int64_t* milliseconds, std::string* what) {
  const DWORD inside = g_inside;
  if (inside == 0) return 0;
  *milliseconds = (Ticks() - g_entered) * 1000 / g_second;
  *what = GlName(g_calls[(g_call_count + kCalls - 1) % kCalls].function);
  return inside;
}

std::string GlCalled() { return t_function ? GlName(t_function) : ""; }

// Only while the program ends: the lock may be held by the thread that crashed.
void ShowGlCalls() {
  const size_t end = g_call_count;
  for (size_t i = end > kCalls ? end - kCalls : 0; i < end; i++) {
    const GlCall& c = g_calls[i % kCalls];
    Log("  %lu %s(%llx, %llx, %llx, %llx)", c.thread, GlName(c.function).c_str(), c.words[0], c.words[1], c.words[2],
        c.words[3]);
  }
}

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
