// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Android.exe: what a person opens.  Without words it opens the phone; with a
// file it asks to install that app; with a link market://... it opens the store.
//   Android.exe [app.apk | market://... | package | --wake]
// It starts android-run.exe, which has a console for tests, without one.
#include <windows.h>
#include <shellapi.h>

#include <ctype.h>
#include <string.h>

#include <string>
#include <vector>

#include <wchar.h>

namespace {

std::wstring Folder() {
  wchar_t path[32768];
  GetModuleFileNameW(nullptr, path, 32768);
  *wcsrchr(path, L'\\') = 0;
  return path;
}

bool Hebrew() { return PRIMARYLANGID(GetUserDefaultUILanguage()) == LANG_HEBREW || PRIMARYLANGID(GetUserDefaultLangID()) == LANG_HEBREW; }

[[noreturn]] void Say(const wchar_t* hebrew, const wchar_t* english) {
  const bool he = Hebrew();
  MessageBoxW(nullptr, he ? hebrew : english, he ? L"הטלפון של Windows" : L"Phone for Windows",
              MB_ICONINFORMATION | MB_SETFOREGROUND | (he ? MB_RTLREADING | MB_RIGHT : 0));
  ExitProcess(1);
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

// For a value in the address of an intent.
std::wstring Escaped(const std::wstring& s) {
  char utf8[4096];
  const int n = WideCharToMultiByte(CP_UTF8, 0, s.c_str(), -1, utf8, sizeof utf8, nullptr, nullptr);
  std::wstring out;
  for (int i = 0; i + 1 < n; i++) {
    const unsigned char c = utf8[i];
    if (c < 128 && (isalnum(c) || strchr("._-/", c))) {
      out += static_cast<wchar_t>(c);
    } else {
      wchar_t hex[4];
      swprintf(hex, 4, L"%%%02X", c);
      out += hex;
    }
  }
  return out;
}

bool EndsWith(const std::wstring& s, const wchar_t* end) {
  const size_t n = wcslen(end);
  return s.size() >= n && _wcsicmp(s.c_str() + s.size() - n, end) == 0;
}

// Old files that were given and not installed.
void Clean(const std::wstring& folder) {
  WIN32_FIND_DATAW d;
  HANDLE h = FindFirstFileW((folder + L"\\*").c_str(), &d);
  if (h == INVALID_HANDLE_VALUE) return;
  FILETIME now;
  GetSystemTimeAsFileTime(&now);
  auto hours = [](FILETIME t) { return ((static_cast<uint64_t>(t.dwHighDateTime) << 32) | t.dwLowDateTime) / 36000000000ull; };
  do {
    if (!(d.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) && hours(now) > hours(d.ftCreationTime) + 12) {
      DeleteFileW((folder + L"\\" + d.cFileName).c_str());
    }
  } while (FindNextFileW(h, &d));
  FindClose(h);
}

}  // namespace

int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR, int) {
  int count;
  wchar_t** words = CommandLineToArgvW(GetCommandLineW(), &count);
  const std::wstring folder = Folder(), root = folder + L"\\root";
  const std::wstring word = count > 1 ? words[1] : L"";
  HANDLE list = CreateFileW((root + L"\\system\\etc\\boot_class_path.txt").c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr);
  if (list == INVALID_HANDLE_VALUE) {
    if (word == L"--wake") return 0;  // (nobody asked for it: Setup may be at work right now)
    if (GetFileAttributesW((folder + L"\\Setup.exe").c_str()) != INVALID_FILE_ATTRIBUTES) {
      ShellExecuteW(nullptr, nullptr, (folder + L"\\Setup.exe").c_str(), nullptr, nullptr, SW_SHOWNORMAL);
      return 0;
    }
    Say(L"אנדרואיד עדיין לא מותקן כאן. צריך להפעיל את תוכנת ההתקנה.", L"Android is not installed here yet. Run the setup.");
  }
  char text[16384];
  DWORD n = 0;
  ReadFile(list, text, sizeof text, &n, nullptr);
  CloseHandle(list);
  std::wstring boot(text, text + n);
  while (!boot.empty() && boot.back() <= L' ') boot.pop_back();
  boot += L":/system/framework/engine.jar";

  std::wstring app = L"engine.home", intent;
  const bool wakes = word == L"--wake";  // Windows starts it at the time that an app asked for (wake.cc)
  if (wakes) {
    app = word;
  } else if (word.compare(0, 9, L"market://") == 0) {
    intent = L"intent://" + word.substr(9) + L"#Intent;scheme=market;component=engine.home/.StoreActivity;end";
    for (wchar_t c : word) if (c <= L' ' || c == L'#' || c == L';' || c == L'"') return 1;
  } else if (EndsWith(word, L".apk") || EndsWith(word, L".apks") || EndsWith(word, L".xapk") || EndsWith(word, L".apkm")) {
    // The phone sees its own folder only, so the file gets another name there, or a copy.
    if (GetFileAttributesW(word.c_str()) == INVALID_FILE_ATTRIBUTES) Say(L"הקובץ לא נמצא.", L"The file was not found.");
    const std::wstring opened = root + L"\\data\\opened";
    CreateDirectoryW(opened.c_str(), nullptr);
    Clean(opened);
    const std::wstring name = std::to_wstring(GetTickCount64()) + L"-" + std::to_wstring(GetCurrentProcessId()) + word.substr(word.rfind(L'.'));
    if (!CopyFileW(word.c_str(), (opened + L"\\" + name).c_str(), TRUE)) {
      Say(L"אי אפשר לקרוא את הקובץ, או שאין מספיק מקום בדיסק.", L"The file cannot be read, or the disk is full.");
    }
    SetFileAttributesW((opened + L"\\" + name).c_str(), FILE_ATTRIBUTE_NORMAL);
    intent = L"intent:#Intent;component=engine.home/.InstallActivity;S.file=" + Escaped(L"/data/opened/" + name) +
             L";S.name=" + Escaped(word.substr(word.rfind(L'\\') + 1)) + L";end";
  } else if (!word.empty()) {
    for (wchar_t c : word) if (!(c < 128 && isalnum(c)) && c != L'.' && c != L'_') return 1;
    app = word;
  }
  // What the setup compiled for this PC, if that went well.
  const bool made = GetFileAttributesW((root + L"\\data\\boot\\made.txt").c_str()) != INVALID_FILE_ATTRIBUTES;
  // The heap of an app is as on a phone: 512 MB for one that asks for a large heap, 256 for all others.  Windows
  // sets aside twice that for each, used or not, so what is over the limit goes back when the app begins; and each
  // large object has memory of its own, instead of a place for 512 MB of them that is hardly ever used.
  std::wstring line;
  for (const std::wstring& w : {folder + L"\\android-run.exe", root, std::wstring(L"/apex/com.android.art/bin/dalvikvm64"),
                                L"-Xbootclasspath:" + boot, L"-Xbootclasspath-locations:" + boot, std::wstring(L"-Xusejit:false"),
                                std::wstring(L"-XX:NativeBridge=libengine_bridge.so"), std::wstring(L"-Xforce-nb-testing"),
                                std::wstring(made ? L"-Ximage:/data/boot/boot.art" : L"-Ximage:/none"), std::wstring(L"-Xmx512m"),
                                std::wstring(L"-XX:HeapGrowthLimit=256m"), std::wstring(L"-XX:LargeObjectSpace=map"), std::wstring(L"engine.Main"), std::wstring(L"--window")}) {
    Append(&line, w);
  }
  if (!intent.empty()) Append(&line, L"--intent=" + intent);
  Append(&line, app);
  STARTUPINFOW start = {};
  start.cb = sizeof start;
  PROCESS_INFORMATION process;
  if (!CreateProcessW((folder + L"\\android-run.exe").c_str(), line.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW, nullptr,
                      folder.c_str(), &start, &process)) {
    Say(L"המנוע לא נפתח. התקנה מחדש יכולה לתקן את זה.", L"The engine did not start. Installing again may repair it.");
  }
  if (wakes) return 0;
  AllowSetForegroundWindow(process.dwProcessId);
  // The pointer shows that something happens, until the window is there.
  WaitForInputIdle(process.hProcess, 8000);
  return 0;
}
