// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The printers of Windows, for framework/java/engine/Print.java: /dev/engine/shell passes on what it asks.
// The person chooses the printer, the paper and the pages in the window of Windows; then the app lays its
// document out for that paper, and each page comes here as a picture in a file of the app's own.
// For an app in a box the process outside does this.
//
// ANDROID_RUN_PRINTER takes the place of the person, for tests: "<name of the printer>|<file to print to>".
#include "engine.h"

#include <commdlg.h>
#include <objbase.h>
#include <winspool.h>

#include <algorithm>
#include <functional>
#include <vector>

namespace {

std::wstring Wide(const std::string& s) {
  std::wstring w(MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0), 0);
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), static_cast<int>(w.size()));
  return w;
}

constexpr int64_t kNoPrinter = -kENODEV, kCanceled = -125;  // ECANCELED
constexpr DWORD kPatience = 15 * 60'000;               // for an app that began to print and says no more

// A DC lives only as long as the thread that made it, so one thread does all of a document.
SRWLOCK g_lock = SRWLOCK_INIT;
CONDITION_VARIABLE g_changed = CONDITION_VARIABLE_INIT;
bool g_alive = false;            // there is such a thread
std::function<int64_t()> g_work;  // what it is to do now
bool g_done = false;
int64_t g_result = 0;
HDC g_paper = nullptr;  // (only that thread uses it)

DWORD WINAPI Work(void*) {
  const HRESULT good = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
  AcquireSRWLockExclusive(&g_lock);
  do {
    while (!g_work) {
      if (!SleepConditionVariableSRW(&g_changed, &g_lock, kPatience, 0) && !g_work) {
        Log("the app does not go on printing");
        AbortDoc(g_paper);
        DeleteDC(g_paper);
        g_paper = nullptr;
        break;
      }
    }
    if (!g_work) break;
    const auto work = std::move(g_work);
    g_work = nullptr;
    ReleaseSRWLockExclusive(&g_lock);
    const int64_t result = work();
    AcquireSRWLockExclusive(&g_lock);
    g_result = result;
    g_done = true;
    if (!g_paper) g_alive = false;
    WakeAllConditionVariable(&g_changed);
  } while (g_paper);
  g_alive = false;
  ReleaseSRWLockExclusive(&g_lock);
  if (SUCCEEDED(good)) CoUninitialize();
  return 0;
}

int64_t Do(bool first, std::function<int64_t()> work) {
  static SRWLOCK one = SRWLOCK_INIT;  // who asks waits here for those before
  Waits waits;
  Lock turn(&one);
  Lock lock(&g_lock);
  if (g_alive == first) return first ? -kEBUSY : -kEINVAL;
  g_work = std::move(work);
  g_done = false;
  if (first) {
    const HANDLE thread = CreateThread(nullptr, 1 << 20, Work, nullptr, 0, nullptr);
    if (!thread) {
      g_work = nullptr;
      return -kENOMEM;
    }
    CloseHandle(thread);
    g_alive = true;
  }
  WakeAllConditionVariable(&g_changed);
  while (!g_done) SleepConditionVariableSRW(&g_changed, &g_lock, INFINITE, 0);
  return g_result;
}

void End(bool good) {
  if (good) {
    EndDoc(g_paper);
  } else {
    AbortDoc(g_paper);
  }
  DeleteDC(g_paper);
  g_paper = nullptr;
}

// The person chooses.  `last` stays 0 for all pages.
int64_t Choose(bool across, int* first, int* last) {
  PRINTDLGW d = {};
  d.lStructSize = sizeof d;
  d.Flags = PD_RETURNDEFAULT;
  if (PrintDlgW(&d) && d.hDevMode && across) {
    if (auto* mode = static_cast<DEVMODEW*>(GlobalLock(d.hDevMode))) {
      mode->dmFields |= DM_ORIENTATION;
      mode->dmOrientation = DMORIENT_LANDSCAPE;
      GlobalUnlock(d.hDevMode);
    }
  }
  d.hwndOwner = ShellShown();
  d.Flags = PD_RETURNDC | PD_USEDEVMODECOPIESANDCOLLATE | PD_NOSELECTION | PD_HIDEPRINTTOFILE;
  d.nMinPage = d.nFromPage = d.nToPage = 1;
  d.nMaxPage = 9999;
  const bool yes = PrintDlgW(&d);
  const DWORD why = yes ? 0 : CommDlgExtendedError();
  if (d.hDevMode) GlobalFree(d.hDevMode);
  if (d.hDevNames) GlobalFree(d.hDevNames);
  if (!yes || !d.hDC) {
    if (yes || why) Log("Windows has no printer to choose: %lx", why);  // (Windows has said so to the person.)
    return yes || why ? kNoPrinter : kCanceled;
  }
  if (d.Flags & PD_PAGENUMS) {
    *first = d.nFromPage;
    *last = d.nToPage;
  }
  g_paper = d.hDC;
  return 0;
}

int64_t Begin(const std::wstring& title, bool across, std::string* answer) {
  int first = 1, last = 0;
  wchar_t told[1024];
  const DWORD length = GetEnvironmentVariableW(L"ANDROID_RUN_PRINTER", told, ARRAYSIZE(told));
  wchar_t* file = length > 0 && length < ARRAYSIZE(told) ? wcschr(told, L'|') : nullptr;
  if (file) {
    *file++ = 0;
    g_paper = CreateDCW(L"WINSPOOL", told, nullptr, nullptr);
    if (!g_paper) {
      Log("no printer %ls: error %lu", told, GetLastError());
      return kNoPrinter;
    }
  } else if (const int64_t result = Choose(across, &first, &last); result != 0) {
    return result;
  }
  DOCINFOW about = {};
  about.cbSize = sizeof about;
  about.lpszDocName = title.c_str();
  about.lpszOutput = file;
  if (StartDocW(g_paper, &about) <= 0) {  // (A printer that makes files asks here for the name of the file.)
    const DWORD error = GetLastError();
    DeleteDC(g_paper);
    g_paper = nullptr;
    if (error == ERROR_CANCELLED || error == ERROR_PRINT_CANCELLED) return kCanceled;
    Log("the printer does not begin: error %lu", error);
    return -kEIO;
  }
  for (const int what : {LOGPIXELSX, LOGPIXELSY, PHYSICALWIDTH, PHYSICALHEIGHT, PHYSICALOFFSETX, PHYSICALOFFSETY, HORZRES, VERTRES}) {
    *answer += std::to_string(GetDeviceCaps(g_paper, what)) + " ";
  }
  const bool color = GetDeviceCaps(g_paper, BITSPIXEL) * GetDeviceCaps(g_paper, PLANES) > 1;
  *answer += std::to_string(first) + " " + std::to_string(last) + (color ? " 1" : " 0");
  return 0;
}

// The picture is of the whole paper, also of its edges that the printer does not reach.
int64_t Page(const std::string& path, int width, int height) {
  const HANDLE h = CreateFileW(PlaceOf(path).c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr,
                               OPEN_EXISTING, FILE_FLAG_SEQUENTIAL_SCAN, nullptr);
  if (h == INVALID_HANDLE_VALUE) return -kENOENT;
  const size_t line = (static_cast<size_t>(width) * 3 + 3) & ~size_t{3};
  std::vector<uint8_t> from(static_cast<size_t>(width) * 4), all(line * height);
  bool good = true;
  for (int y = 0; good && y < height; y++) {
    DWORD n = 0;
    good = ReadFile(h, from.data(), static_cast<DWORD>(from.size()), &n, nullptr) && n == from.size();
    uint8_t* to = all.data() + line * y;
    for (int x = 0; x < width; x++) {  // from red, green, blue and nothing to blue, green, red
      to[x * 3] = from[x * 4 + 2];
      to[x * 3 + 1] = from[x * 4 + 1];
      to[x * 3 + 2] = from[x * 4];
    }
  }
  CloseHandle(h);
  if (!good) return -kEINVAL;
  BITMAPINFO about = {};
  about.bmiHeader = {sizeof(BITMAPINFOHEADER), width, -height, 1, 24, BI_RGB, 0, 0, 0, 0, 0};
  good = StartPage(g_paper) > 0;
  if (good) {
    SetStretchBltMode(g_paper, HALFTONE);
    SetBrushOrgEx(g_paper, 0, 0, nullptr);
    const int lines = StretchDIBits(g_paper, -GetDeviceCaps(g_paper, PHYSICALOFFSETX), -GetDeviceCaps(g_paper, PHYSICALOFFSETY),
                                    GetDeviceCaps(g_paper, PHYSICALWIDTH), GetDeviceCaps(g_paper, PHYSICALHEIGHT), 0, 0, width, height,
                                    all.data(), &about, DIB_RGB_COLORS, SRCCOPY);
    good = lines != 0 && lines != static_cast<int>(GDI_ERROR);
    good = EndPage(g_paper) > 0 && good;
  }
  if (!good) Log("the printer does not take a page: error %lu", GetLastError());
  return good ? 0 : -kEIO;
}

}  // namespace

int64_t PrintAsks(const std::string& app, const std::vector<std::string>& words, std::string* answer) {
  answer->clear();
  int64_t result = -kEINVAL;
  if (words[0] == "printer" && words.size() == 3) {
    std::wstring title = Wide(words[1].substr(0, 200));
    std::replace_if(title.begin(), title.end(), [](wchar_t c) { return c < L' '; }, L' ');
    const bool across = words[2] == "1";
    result = Do(true, [&] { return Begin(title, across, answer); });
  }
  if (words[0] == "page" && words.size() == 4) {
    // Only what this app wrote: the process outside of a box could read more than the app may.
    const int width = atoi(words[2].c_str()), height = atoi(words[3].c_str());
    if (app.empty() || words[1].compare(0, 20 + app.size(), "/data/system/boxes/" + app + "/") != 0 || words[1].find("/../") != std::string::npos) return -kEACCES;
    if (width < 1 || height < 1 || width > 20'000 || height > 20'000) return -kEINVAL;
    result = Do(false, [&] { return Page(words[1], width, height); });
  }
  if (words[0] == "printed" && words.size() == 2) {
    const bool good = words[1] == "1";
    result = Do(false, [&] {
      End(good);
      return int64_t{0};
    });
  }
  if (answer->empty()) *answer = "ok";  // (Whoever asks reads something in any case.)
  return result;
}
