// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// /dev/engine/shell: opens things in Windows.  One write is one request, words
// with a zero byte between them:
//   app <package> [options]   another app, in a process of its own
//   web <address>             a page, a mail address or a page of the settings of Windows
// framework/java/engine/Shell.java is the other side.
#include "engine.h"

#include <shellapi.h>

namespace {

std::wstring Wide(const std::string& s) {
  const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
  std::wstring w(n, 0);
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), n);
  return w;
}

// One word of a command line, as CommandLineToArgvW reads it.
void Append(std::wstring* line, const std::wstring& word) {
  if (!line->empty()) *line += L' ';
  *line += L'"';
  size_t slashes = 0;
  for (wchar_t c : word) {
    if (c == L'\\') {
      slashes++;
    } else {
      if (c == L'"') line->append(slashes + 1, L'\\');
      slashes = 0;
    }
    *line += c;
  }
  line->append(slashes, L'\\');
  *line += L'"';
}

int64_t OpenApp(const std::vector<std::string>& request) {
  if (request.size() < 2) return -kEINVAL;
  int count;
  wchar_t** own = CommandLineToArgvW(GetCommandLineW(), &count);
  if (!own) return -kENOMEM;
  // The same engine, up to the class that opens apps.
  std::wstring line;
  bool found = false;
  for (int i = 0; i < count && !found; i++) {
    Append(&line, own[i]);
    found = wcscmp(own[i], L"engine.Main") == 0;
  }
  LocalFree(own);
  if (!found) return -kEINVAL;
  Append(&line, L"--window");
  for (size_t i = 2; i < request.size(); i++) Append(&line, Wide(request[i]));
  Append(&line, Wide(request[1]));
  if (line.size() >= 32767) return -7;  // E2BIG
  wchar_t program[32768];
  GetModuleFileNameW(nullptr, program, 32768);
  STARTUPINFOW start = {};
  start.cb = sizeof start;
  PROCESS_INFORMATION process;
  if (!CreateProcessW(program, line.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW, nullptr, nullptr, &start,
                      &process)) {
    return -kEINVAL;
  }
  // It was opened by the person, so its window may come to the front.
  AllowSetForegroundWindow(process.dwProcessId);
  CloseHandle(process.hThread);
  CloseHandle(process.hProcess);
  return 0;
}

int64_t OpenAddress(const std::string& address) {
  // Only what a web browser, a mail program or the settings of Windows open: never
  // a program or a file.
  bool good = false;
  for (const char* scheme : {"http://", "https://", "mailto:", "ms-settings:"}) {
    good |= _strnicmp(address.c_str(), scheme, strlen(scheme)) == 0;
  }
  for (unsigned char c : address) good &= c > ' ' && c != '"';
  if (!good) return -kEINVAL;
  SHELLEXECUTEINFOW info = {};
  info.cbSize = sizeof info;
  info.fMask = SEE_MASK_NOASYNC | SEE_MASK_FLAG_NO_UI;
  const std::wstring wide = Wide(address);
  info.lpFile = wide.c_str();
  info.nShow = SW_SHOWNORMAL;
  return ShellExecuteExW(&info) ? 0 : -kEINVAL;
}

class Shell : public File {
 public:
  int64_t Read(void*, uint64_t, int64_t) override { return 0; }

  int64_t Write(const void* data, uint64_t size, int64_t) override {
    if (size > 65536) return -kEINVAL;
    std::vector<std::string> request(1);
    for (uint64_t i = 0; i < size; i++) {
      const char c = static_cast<const char*>(data)[i];
      if (c) {
        request.back() += c;
      } else {
        request.emplace_back();
      }
    }
    int64_t result = -kEINVAL;
    if (request[0] == "app") result = OpenApp(request);
    if (request[0] == "web" && request.size() == 2) result = OpenAddress(request[1]);
    return result < 0 ? result : static_cast<int64_t>(size);
  }

  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 3;
    out->nlink = 1;
    out->mode = 0020666;
    out->rdev = 0x0A00 | 201;
    out->blksize = 4096;
    return 0;
  }
};

}  // namespace

FileRef NewShell() { return std::make_shared<Shell>(); }
