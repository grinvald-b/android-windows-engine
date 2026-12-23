// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// /dev/engine/gl: OpenGL ES of Windows, for framework/native/gl.c.  It is ANGLE,
// which comes with the web view of Windows.  ioctl(0x4701) with {name, 0} gives
// the address of code that calls the function of that name, from any thread of
// Android and with the calling convention of Windows.
#include "engine.h"

#include <algorithm>

extern "C" void HostGate();  // enter.S

namespace {

HMODULE g_egl, g_gles;
FARPROC(WINAPI* g_find)(const char*);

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
  uint64_t result = 0;
  if (function) {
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

bool HasGl() { return g_gles != nullptr; }

FileRef NewGl() {
  static const bool there = Start();
  return there ? std::make_shared<Gl>() : nullptr;
}
