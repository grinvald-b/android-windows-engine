// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// /dev/engine/shell: opens things in Windows.  One write is one request, words
// with a zero byte between them:
//   app <package> [options]   another app, in a process of its own
//   own <package> [intent] this process is the app.  EEXIST: it is open already, and
//                         that window comes to the front and gets the intent
//   running <package>        ENOENT if the app is not open
//   web <address>             a page, a mail address or a page of the settings of Windows
//   crash <package> <title> <text>   what to say if this process crashes
//   crashed                  says it, and opens the app again if the person wants that
// framework/java/engine/Shell.java is the other side.
//
// /dev/engine/clipboard: reading gives the text that Windows holds.  One write is a
// new text, after a letter: "t", or "s" for a secret.
#include "engine.h"

#include <shellapi.h>

#include <algorithm>
#include <deque>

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

// Each app is open once, as on a phone: two processes would spoil its files.  The
// process of an app has a piece of shared memory with the name of the app, and
// its window in it.
constexpr ULONG_PTR kOpen = 0x41574531;
SRWLOCK g_lock = SRWLOCK_INIT;
std::deque<std::string> g_asked;  // intents that other processes sent
LONG64 volatile* g_place;
HWND g_window;

std::wstring PlaceName(const std::string& app) {
  uint64_t hash = 14695981039346656037ull;  // of the folder: another copy of the engine is another phone
  for (wchar_t c : HostRoot()) hash = (hash ^ towlower(c)) * 1099511628211ull;
  wchar_t name[32];
  swprintf(name, 32, L"%016llx", static_cast<unsigned long long>(hash));
  return L"Local\\AndroidEngine-" + std::wstring(name) + L"-" + Wide(app);
}

// Brings the window of an open app to the front.
bool Forward(HANDLE memory, const std::string& intent) {
  const void* view = MapViewOfFile(memory, FILE_MAP_READ, 0, 0, 8);
  if (!view) return false;
  HWND window = reinterpret_cast<HWND>(*static_cast<const LONG64 volatile*>(view));
  UnmapViewOfFile(view);
  if (!window || !IsWindow(window)) return false;
  if (IsIconic(window)) ShowWindowAsync(window, SW_RESTORE);
  SetForegroundWindow(window);
  COPYDATASTRUCT data = {kOpen, static_cast<DWORD>(intent.size()), const_cast<char*>(intent.data())};
  DWORD_PTR result;
  SendMessageTimeoutW(window, WM_COPYDATA, 0, reinterpret_cast<LPARAM>(&data), SMTO_ABORTIFHUNG, 3000, &result);
  return true;
}

int64_t OwnApp(const std::vector<std::string>& request) {
  if (request.size() < 2 || request[1].empty() || request[1].size() > 200) return -kEINVAL;
  const std::string intent = request.size() > 2 ? request[2] : "";
  for (int i = 0; i < 60; i++) {
    HANDLE memory = CreateFileMappingW(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0, 8,
                                       PlaceName(request[1]).c_str());
    if (!memory) return -kENOMEM;
    if (GetLastError() != ERROR_ALREADY_EXISTS) {
      Lock lock(&g_lock);
      g_place = static_cast<LONG64 volatile*>(MapViewOfFile(memory, FILE_MAP_WRITE, 0, 0, 8));
      if (g_place && g_window) InterlockedExchange64(g_place, reinterpret_cast<LONG64>(g_window));
      return 0;  // the handle lives as long as the process
    }
    const bool found = Forward(memory, intent);
    CloseHandle(memory);
    if (found) break;
    Sleep(100);  // it is about to open its window, or to end
  }
  return -kEEXIST;
}

int64_t StartApp(const std::vector<std::string>& request) {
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

int64_t OpenApp(const std::vector<std::string>& request) {
  if (request.size() < 2) return -kEINVAL;
  if (HANDLE memory = OpenFileMappingW(FILE_MAP_READ, FALSE, PlaceName(request[1]).c_str())) {
    std::string intent;
    for (const std::string& word : request) {
      if (word.compare(0, 9, "--intent=") == 0) intent = word.substr(9);
    }
    const bool found = Forward(memory, intent);
    CloseHandle(memory);
    if (found) return 0;
  }
  return StartApp(request);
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

std::vector<std::string> g_crash;

class Shell : public File {
 public:
  // The next intent that another process sent; nothing if there is none.
  int64_t Read(void* data, uint64_t size, int64_t) override {
    Lock lock(&g_lock);
    if (g_asked.empty()) return 0;
    const std::string intent = g_asked.front();
    g_asked.pop_front();
    if (size < intent.size()) return -kEINVAL;
    memcpy(data, intent.data(), intent.size());
    return intent.size();
  }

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
    if (request[0] == "own") result = OwnApp(request);
    if (request[0] == "running" && request.size() == 2) {
      HANDLE memory = OpenFileMappingW(FILE_MAP_READ, FALSE, PlaceName(request[1]).c_str());
      result = memory ? 0 : -kENOENT;
      if (memory) CloseHandle(memory);
    }
    if (request[0] == "app") result = OpenApp(request);
    if (request[0] == "crash" && request.size() == 4) {
      Lock lock(&g_lock);
      g_crash = request;
      result = 0;
    }
    if (request[0] == "crashed") {
      ShellCrashed();
      result = 0;
    }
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

// Another program may have the clipboard open for a moment.
bool OpenIt(HWND owner) {
  for (int i = 0; i < 20; i++) {
    if (OpenClipboard(owner)) return true;
    Sleep(10);
  }
  return false;
}

HGLOBAL Copy(const void* data, size_t size) {
  HGLOBAL memory = GlobalAlloc(GMEM_MOVEABLE, size);
  if (memory) {
    memcpy(GlobalLock(memory), data, size);
    GlobalUnlock(memory);
  }
  return memory;
}

class Clipboard : public File {
 public:
  int64_t Read(void* data, uint64_t size, int64_t) override {
    if (at_ == 0) {
      text_.clear();
      if (!IsClipboardFormatAvailable(CF_UNICODETEXT)) return 0;
      if (!OpenIt(nullptr)) return -11;  // EAGAIN
      if (HANDLE memory = GetClipboardData(CF_UNICODETEXT)) {
        if (const wchar_t* wide = static_cast<const wchar_t*>(GlobalLock(memory))) {
          std::wstring lines(wide, wcsnlen(wide, GlobalSize(memory) / 2));
          GlobalUnlock(memory);
          std::wstring plain;
          for (size_t i = 0; i < lines.size(); i++) {
            if (lines[i] != L'\r' || i + 1 == lines.size() || lines[i + 1] != L'\n') plain += lines[i];
          }
          const int n = WideCharToMultiByte(CP_UTF8, 0, plain.data(), static_cast<int>(plain.size()), nullptr, 0,
                                            nullptr, nullptr);
          text_.resize(n);
          WideCharToMultiByte(CP_UTF8, 0, plain.data(), static_cast<int>(plain.size()), text_.data(), n, nullptr,
                              nullptr);
        }
      }
      CloseClipboard();
    }
    const size_t n = std::min<size_t>(size, text_.size() - at_);
    memcpy(data, text_.data() + at_, n);
    at_ += n;
    return n;
  }

  int64_t Write(const void* data, uint64_t size, int64_t) override {
    if (size == 0 || size > (64 << 20)) return -kEINVAL;
    HWND owner;
    {
      Lock lock(&g_lock);
      owner = g_window;
    }
    if (!owner) return -6;  // ENXIO: without a window nothing can be copied
    const std::wstring plain = Wide(std::string(static_cast<const char*>(data) + 1, size - 1));
    std::wstring lines;
    for (size_t i = 0; i < plain.size(); i++) {
      if (plain[i] == L'\n' && (i == 0 || plain[i - 1] != L'\r')) lines += L'\r';
      lines += plain[i];
    }
    if (!OpenIt(owner)) return -11;
    EmptyClipboard();
    HGLOBAL text = lines.empty() ? nullptr : Copy(lines.c_str(), 2 * (lines.size() + 1));
    if (text && !SetClipboardData(CF_UNICODETEXT, text)) GlobalFree(text);
    if (*static_cast<const char*>(data) == 's') {
      const DWORD none = 0;
      for (const wchar_t* name : {L"ExcludeClipboardContentFromMonitorProcessing", L"CanIncludeInClipboardHistory",
                                  L"CanUploadToCloudClipboard"}) {
        HGLOBAL no = Copy(&none, sizeof none);
        if (no && !SetClipboardData(RegisterClipboardFormatW(name), no)) GlobalFree(no);
      }
    }
    CloseClipboard();
    return size;
  }

  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 4;
    out->nlink = 1;
    out->mode = 0020666;
    out->rdev = 0x0A00 | 202;
    out->blksize = 4096;
    return 0;
  }

 private:
  std::string text_;
  size_t at_ = 0;
};

}  // namespace

FileRef NewClipboard() { return std::make_shared<Clipboard>(); }

// What the person allows desktop programs in the settings of Windows.
std::string WindowsAllows() {
  const auto allowed = [](const std::wstring& what) {
    const std::wstring place = L"Software\\Microsoft\\Windows\\CurrentVersion\\CapabilityAccessManager\\ConsentStore\\" + what;
    for (HKEY root : {HKEY_LOCAL_MACHINE, HKEY_CURRENT_USER}) {
      for (const wchar_t* part : {L"", L"\\NonPackaged"}) {
        wchar_t value[16] = L"";
        DWORD size = sizeof value;
        if (RegGetValueW(root, (place + part).c_str(), L"Value", RRF_RT_REG_SZ, nullptr, value, &size) == 0 &&
            _wcsicmp(value, L"Deny") == 0) {
          return false;
        }
      }
    }
    return true;
  };
  DWORD toasts = 1, size = sizeof toasts;
  RegGetValueW(HKEY_CURRENT_USER, L"Software\\Microsoft\\Windows\\CurrentVersion\\PushNotifications",
               L"ToastEnabled", RRF_RT_REG_DWORD, nullptr, &toasts, &size);
  std::string text;
  const auto add = [&text](const char* name, bool yes) { text += std::string(name) + "=" + (yes ? "1\n" : "0\n"); };
  add("camera", allowed(L"webcam"));
  add("microphone", allowed(L"microphone"));
  add("location", allowed(L"location"));
  add("notifications", toasts != 0);
  return text;
}

void ShellWindow(HWND window) {
  Lock lock(&g_lock);
  g_window = window;
  if (g_place) InterlockedExchange64(g_place, reinterpret_cast<LONG64>(window));
}

bool ShellAsked(const COPYDATASTRUCT* data) {
  if (data->dwData != kOpen || data->cbData > 65536) return false;
  if (data->cbData == 0) return false;  // only to the front
  Lock lock(&g_lock);
  g_asked.emplace_back(static_cast<const char*>(data->lpData), data->cbData);
  return true;
}

void ShellEnds() {
  if (HWND window = g_window) {
    NOTIFYICONDATAW tray = {};
    tray.cbSize = sizeof tray;
    tray.hWnd = window;
    tray.uID = 1;
    Shell_NotifyIconW(NIM_DELETE, &tray);
  }
}

void ShellCrashed() {
  std::vector<std::string> what;
  if (!TryAcquireSRWLockExclusive(&g_lock)) return;  // the crash may be anywhere
  what.swap(g_crash);  // once
  ReleaseSRWLockExclusive(&g_lock);
  if (what.empty() || !g_window) return;
  ShellEnds();
  const bool hebrew = PRIMARYLANGID(GetUserDefaultUILanguage()) == LANG_HEBREW;
  const int answer = MessageBoxW(nullptr, Wide(what[3]).c_str(), Wide(what[2]).c_str(),
                                 MB_YESNO | MB_ICONWARNING | MB_SETFOREGROUND | MB_TOPMOST |
                                     (hebrew ? MB_RTLREADING | MB_RIGHT : 0));
  if (answer != IDYES) return;
  if (g_place) InterlockedExchange64(g_place, 0);  // this process is not the app any more
  StartApp({"app", what[1]});
}

FileRef NewShell() { return std::make_shared<Shell>(); }
