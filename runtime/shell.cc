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
//   pick <kind> <name> <endings>  the person chooses files or a folder ("open", "many",
//                             "save", "folder"); reading then gives their paths
//   file <path>               shows a file of /data/sent with its program in Windows
//   crash <package> <title> <text>   what to say if this process crashes
//   crashed                  says it, and opens the app again if the person wants that
//   process <options>        one more process of this app, for its services; reading then gives its number
//   battery                  reading then gives four numbers: percent (-1: there is none), whether it is plugged
//                            in, whether it charges, and whether Windows saves power
//   place                    reading then gives where this computer is (place.cc); EACCES: the person or Windows
//                            does not allow it, EAGAIN: it is not known yet, ENODEV: Windows cannot say
//   located                  whether Windows tells it to programs: "1" or "0"
//   printer <title> <across>  the person chooses a printer; reading then gives its paper (print.cc).  ECANCELED: none
//   page <file> <width> <height>  prints a picture, and "printed <good>" ends the document
//   boxed                    whether this process is in a box (box.cc)
//   allow <group> <language> <label>  in a box: the process outside asks the person whether the app may
//                            use the camera and so on, and writes the answer down
//   setting <table> <name> <value>    in a box: one of the few settings that every app may change
// framework/java/engine/Shell.java is the other side.
//
// /dev/engine/clipboard: reading gives the text that Windows holds.  One write is a
// new text, after a letter: "t", or "s" for a secret.
//
// /dev/engine/picture: the same for a picture (framework/java/engine/Pasted.java).  Reading gives the
// number of that copy and then a PNG or a BMP file, or nothing when there is no picture that another
// program copied.  One write is width, height, the points (RGBA, from the top) and the same as a PNG file.
#include "engine.h"

#include <commctrl.h>
#include <shellapi.h>
#include <shobjidl.h>

#include <algorithm>
#include <atomic>
#include <deque>
#include <map>

extern "C" BOOLEAN NTAPI SystemFunction036(PVOID, ULONG);  // RtlGenRandom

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
  // First what it is opened for, then the front: an app that is only in front again takes it that the person came back
  // with nothing, as from a site where they did not sign in.
  COPYDATASTRUCT data = {kOpen, static_cast<DWORD>(intent.size()), const_cast<char*>(intent.data())};
  DWORD_PTR result;
  SendMessageTimeoutW(window, WM_COPYDATA, 0, reinterpret_cast<LPARAM>(&data), SMTO_ABORTIFHUNG, 3000, &result);
  if (!IsWindowVisible(window)) ShowWindowAsync(window, SW_SHOW);
  if (IsIconic(window)) ShowWindowAsync(window, SW_RESTORE);
  ShellFront(window);
  return true;
}

// The window of an app that is open, and its process; null if it has none now.
HWND WindowOf(const std::string& app, DWORD* process) {
  const HANDLE memory = OpenFileMappingW(FILE_MAP_READ, FALSE, PlaceName(app).c_str());
  if (!memory) return nullptr;
  const void* view = MapViewOfFile(memory, FILE_MAP_READ, 0, 0, 8);
  HWND window = view ? reinterpret_cast<HWND>(*static_cast<const LONG64 volatile*>(view)) : nullptr;
  if (view) UnmapViewOfFile(view);
  CloseHandle(memory);
  return window && GetWindowThreadProcessId(window, process) ? window : nullptr;
}

// The person stops an app, as the settings of a phone do it.  It is not asked, and has no time to say anything.
int64_t EndApp(const std::string& app) {
  DWORD process = 0;
  HWND window = WindowOf(app, &process);
  // (The app itself wrote down which window it has, so this looks whether it is one of ours.)
  wchar_t kind[32] = L"";
  if (!window || !GetClassNameW(window, kind, 32) || wcscmp(kind, L"AndroidEngineWindow") != 0 || process == GetCurrentProcessId()) return -kENOENT;
  const HANDLE its = OpenProcess(SYNCHRONIZE | PROCESS_TERMINATE, FALSE, process);
  if (!its) return -kEPERM;
  PostMessageW(window, kEndNow, 0, 0);
  DWORD ended = WaitForSingleObject(its, 2000);
  if (ended != WAIT_OBJECT_0) {
    Log("%s does not end by itself", app.c_str());
    TerminateProcess(its, 0);
    ended = WaitForSingleObject(its, 3000);
  }
  CloseHandle(its);
  return ended == WAIT_OBJECT_0 ? 0 : -kEIO;
}

// An app shows a screen that another one asked for: it comes where that one is, as on a phone.  An app that the person
// does not see now cannot put a window of another one in front of them.
bool PlaceOver(const std::string& app, const std::string& asks) {
  DWORD process = 0;
  const HWND theirs = WindowOf(asks, &process), own = WindowOf(app, &process);
  for (HWND w : {theirs, own}) {
    wchar_t kind[32] = L"";
    if (!w || !GetClassNameW(w, kind, 32) || wcscmp(kind, L"AndroidEngineWindow") != 0) return false;
  }
  RECT r;
  if (!IsWindowVisible(theirs) || IsIconic(theirs) || !GetWindowRect(theirs, &r)) return false;
  if (!IsWindowVisible(own)) {
    SetWindowPos(own, HWND_TOP, r.left, r.top, r.right - r.left, r.bottom - r.top, SWP_NOACTIVATE | SWP_ASYNCWINDOWPOS);
  }
  return true;
}

// Whether Google's services have accounts.  Any app may ask that, and nothing more of them.
bool HasAccounts() {
  WIN32_FILE_ATTRIBUTE_DATA facts;
  return GetFileAttributesExW((HostRoot() + L"\\data\\system\\boxes\\com.google.android.gms\\accounts.json").c_str(), GetFileExInfoStandard, &facts) &&
         facts.nFileSizeLow != 0;
}

// The person chose a notification of an app in the list of the home screen: its window hears it
// as if it had been chosen next to the clock.  notice <package> <number> <what>
int64_t ChooseNotice(const std::vector<std::string>& request) {
  DWORD process = 0;
  HWND window = WindowOf(request[1], &process);
  if (!window) return -kENOENT;
  AllowSetForegroundWindow(process);  // (it may want to come to the front: the person sees this app now)
  int32_t chosen[2] = {atoi(request[2].c_str()), atoi(request[3].c_str())};
  COPYDATASTRUCT data = {kNoticeChosen, sizeof chosen, chosen};
  DWORD_PTR result = 0;
  return SendMessageTimeoutW(window, WM_COPYDATA, 0, reinterpret_cast<LPARAM>(&data), SMTO_ABORTIFHUNG, 3000, &result) && result ? 0 : -kEIO;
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

int64_t StartEngine(const std::vector<std::string>& more) {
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
  for (const std::string& word : more) Append(&line, Wide(word));
  if (line.size() >= 32767) return -7;  // E2BIG
  wchar_t program[32768];
  GetModuleFileNameW(nullptr, program, 32768);
  STARTUPINFOEXW all = {};
  STARTUPINFOW& start = all.StartupInfo;
  start.cb = sizeof all;
  PROCESS_INFORMATION process;
  // For tests: nobody sees what such a process says, so it goes to a file of its own.
  HANDLE notes = INVALID_HANDLE_VALUE;
  std::vector<char> list;
  wchar_t folder[MAX_PATH];
  const DWORD length = GetEnvironmentVariableW(L"ANDROID_RUN_NOTES", folder, MAX_PATH);
  if (length != 0 && length < MAX_PATH) {
    static std::atomic<int> number = 0;
    SECURITY_ATTRIBUTES passed = {sizeof passed, nullptr, TRUE};
    notes = CreateFileW((std::wstring(folder) + L"\\" + std::to_wstring(GetTickCount64()) + L"-" + std::to_wstring(GetCurrentProcessId()) + L"-" +
                         std::to_wstring(number++) + L".txt").c_str(),
                        FILE_APPEND_DATA | SYNCHRONIZE, FILE_SHARE_READ | FILE_SHARE_WRITE, &passed, CREATE_ALWAYS, 0, nullptr);
    if (notes != INVALID_HANDLE_VALUE) {
      start.dwFlags = STARTF_USESTDHANDLES;
      start.hStdOutput = start.hStdError = notes;
      // (Only this one: another app stays longer, and whoever listens to this app would wait for its end.)
      SIZE_T size = 0;
      InitializeProcThreadAttributeList(nullptr, 1, 0, &size);
      list.resize(size);
      all.lpAttributeList = reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(list.data());
      InitializeProcThreadAttributeList(all.lpAttributeList, 1, 0, &size);
      UpdateProcThreadAttribute(all.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST, &notes, sizeof notes, nullptr, nullptr);
    }
  }
  const bool started = CreateProcessW(program, line.data(), nullptr, nullptr, notes != INVALID_HANDLE_VALUE, CREATE_NO_WINDOW | EXTENDED_STARTUPINFO_PRESENT, nullptr, nullptr, &start, &process);
  if (all.lpAttributeList) DeleteProcThreadAttributeList(all.lpAttributeList);
  if (notes != INVALID_HANDLE_VALUE) CloseHandle(notes);
  if (!started) return -kEINVAL;
  // It was opened by the person, so its window may come to the front.
  AllowSetForegroundWindow(process.dwProcessId);
  CloseHandle(process.hThread);
  CloseHandle(process.hProcess);
  return 0;
}

// A command line of Windows has at most 32767 letters, and an intent may hold a whole article.  A long one waits in a file
// next to the Android folder, where no app can look.  The new process gets its name, which nobody can guess, and asks for
// it once.
std::wstring Waiting(const std::string& id) { return HostRoot() + L".waiting\\" + Wide(id); }

int64_t LeaveIntent(const std::string& intent, std::string* id) {
  unsigned char b[16];
  if (!SystemFunction036(b, sizeof b)) return -kEIO;
  for (unsigned char c : b) {
    id->push_back("0123456789abcdef"[c >> 4]);
    id->push_back("0123456789abcdef"[c & 15]);
  }
  CreateDirectoryW((HostRoot() + L".waiting").c_str(), nullptr);
  // Those that nobody came for: the process ended before.
  FILETIME now;
  GetSystemTimeAsFileTime(&now);
  const auto ticks = [](const FILETIME& t) { return static_cast<int64_t>(t.dwHighDateTime) << 32 | t.dwLowDateTime; };
  WIN32_FIND_DATAW one;
  const HANDLE all = FindFirstFileW(Waiting("*").c_str(), &one);
  for (bool more = all != INVALID_HANDLE_VALUE; more; more = FindNextFileW(all, &one)) {
    if (!(one.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) && ticks(now) - ticks(one.ftLastWriteTime) > 3600 * 10000000ll) {
      DeleteFileW((HostRoot() + L".waiting\\" + one.cFileName).c_str());
    }
  }
  if (all != INVALID_HANDLE_VALUE) FindClose(all);
  const HANDLE h = CreateFileW(Waiting(*id).c_str(), GENERIC_WRITE, 0, nullptr, CREATE_NEW, 0, nullptr);
  DWORD n = 0;
  const bool good = h != INVALID_HANDLE_VALUE && WriteFile(h, intent.data(), static_cast<DWORD>(intent.size()), &n, nullptr) && n == intent.size();
  if (h != INVALID_HANDLE_VALUE) CloseHandle(h);
  if (!good) DeleteFileW(Waiting(*id).c_str());
  return good ? 0 : -kEIO;
}

int64_t TakeIntent(const std::string& id, std::string* intent) {
  if (id.size() != 32 || id.find_first_not_of("0123456789abcdef") != std::string::npos) return -kEINVAL;
  const HANDLE h = CreateFileW(Waiting(id).c_str(), GENERIC_READ | DELETE, 0, nullptr, OPEN_EXISTING, FILE_FLAG_DELETE_ON_CLOSE, nullptr);
  if (h == INVALID_HANDLE_VALUE) return -kENOENT;
  DWORD n = 0;
  intent->resize(std::min<DWORD>(GetFileSize(h, nullptr), kMostAsked));
  const bool good = ReadFile(h, intent->data(), static_cast<DWORD>(intent->size()), &n, nullptr) && n == intent->size() && n != 0;
  CloseHandle(h);
  return good ? 0 : -kEIO;
}

int64_t StartApp(const std::vector<std::string>& request) {
  std::vector<std::string> words = {"--window"};
  if (GetEnvironmentVariableW(L"ANDROID_RUN_NOTES", nullptr, 0) != 0) words.push_back("--verbose");
  for (auto word = request.begin() + 2; word != request.end(); ++word) {
    if (word->size() > 8000 && word->compare(0, 9, "--intent=") == 0) {
      std::string id;
      if (const int64_t e = LeaveIntent(word->substr(9), &id)) return e;
      words.push_back("--waiting=" + id);
    } else {
      words.push_back(*word);
    }
  }
  words.push_back(request[1]);
  return StartEngine(words);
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

// Gives something to the program that Windows has for it.  Windows may ask the person first which one to use, or wait for
// one that begins slowly, so it has a thread of its own: the app goes on, as on a phone, and hears of what is refused at once.
int64_t GiveToWindows(const std::wstring& what) {
  struct Gift {
    std::wstring what;
    std::atomic<int> users = 2;
    bool taken = false;
  };
  auto* gift = new Gift{what};
  const HANDLE thread = CreateThread(nullptr, 1 << 20, [](void* arg) -> DWORD {
    auto* it = static_cast<Gift*>(arg);
    const bool com = SUCCEEDED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE));
    SHELLEXECUTEINFOW info = {};
    info.cbSize = sizeof info;
    info.fMask = SEE_MASK_NOASYNC | SEE_MASK_FLAG_NO_UI;
    info.lpFile = it->what.c_str();
    info.nShow = SW_SHOWNORMAL;
    it->taken = ShellExecuteExW(&info);
    if (com) CoUninitialize();
    if (it->users.fetch_sub(1) == 1) delete it;
    return 0;
  }, gift, 0, nullptr);
  if (!thread) {
    delete gift;
    return -kENOMEM;
  }
  Waits waits;
  const bool done = WaitForSingleObject(thread, 1500) == WAIT_OBJECT_0;
  CloseHandle(thread);
  const int64_t result = !done || gift->taken ? 0 : -kEINVAL;
  if (gift->users.fetch_sub(1) == 1) delete gift;
  return result;
}

int64_t OpenAddress(const std::string& address) {
  // Only what a web browser, a mail program, one for calls and messages (as "Phone Link") or the settings of Windows
  // open: never a program or a file.
  bool good = false;
  for (const char* scheme : {"http://", "https://", "mailto:", "tel:", "sms:", "ms-settings:", "ms-settings-connectabledevices:", "ms-screenclip:"}) {
    good |= _strnicmp(address.c_str(), scheme, strlen(scheme)) == 0;
  }
  for (unsigned char c : address) good &= c > ' ' && c != '"';
  return good ? GiveToWindows(Wide(address)) : -kEINVAL;
}

std::string g_app;  // the package of this process, or outside of a box that of the box

// What the person chose stays there for the app, also after a new start: a list
// next to the Android folder, where no app can write.  <package> <id> <place>
std::wstring PickedList() { return HostRoot() + L".picked.txt"; }

std::string Utf8(const std::wstring& w) {
  const int n = WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), nullptr, 0, nullptr, nullptr);
  std::string s(n, 0);
  WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), s.data(), n, nullptr, nullptr);
  return s;
}

std::string PickedPath(const std::string& id, const std::wstring& place) {
  const size_t slash = place.find_last_of(L'\\');
  std::string name = Utf8(place.substr(slash + 1));
  if (name.empty()) name = "disk " + Utf8(place.substr(0, 1));  // a whole disk
  return "/storage/picked/" + id + "/" + name;
}

void LoadPicked() {
  HANDLE h = CreateFileW(PickedList().c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_EXISTING, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) return;
  std::string text(std::min<DWORD>(GetFileSize(h, nullptr), 16 << 20), 0);
  DWORD n = 0;
  ReadFile(h, text.data(), static_cast<DWORD>(text.size()), &n, nullptr);
  CloseHandle(h);
  text.resize(n);
  for (size_t at = 0; at < text.size();) {
    const size_t end = std::min(text.find('\n', at), text.size());
    const std::string line = text.substr(at, end - at);
    at = end + 1;
    const size_t a = line.find('\t'), b = a == std::string::npos ? a : line.find('\t', a + 1);
    if (b == std::string::npos || line.substr(0, a) != g_app) continue;
    const std::wstring place = Wide(line.substr(b + 1));
    AddMount(PickedPath(line.substr(a + 1, b - a - 1), place), place);
  }
}

// `keeps`: also the next time that the app is open.
std::string AddPicked(const std::wstring& place, bool keeps = true) {
  uint64_t hash = 14695981039346656037ull;  // the same file has the same id again
  for (wchar_t c : Wide(g_app) + L"\t" + place) hash = (hash ^ towlower(c)) * 1099511628211ull;
  char id[20];
  snprintf(id, sizeof id, "%016llx", static_cast<unsigned long long>(hash));
  const std::string path = PickedPath(id, place);
  AddMount(path, place);
  if (!keeps) return path;
  HANDLE h = CreateFileW(PickedList().c_str(), FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_ALWAYS, 0, nullptr);
  if (h != INVALID_HANDLE_VALUE) {
    const std::string line = g_app + "\t" + id + "\t" + Utf8(place) + "\n";
    DWORD n;
    WriteFile(h, line.data(), static_cast<DWORD>(line.size()), &n, nullptr);
    CloseHandle(h);
  }
  return path;
}

struct Question {
  std::string kind;
  std::wstring name, endings;
  HWND owner;
  std::vector<std::wstring> places;
};

std::wstring PlaceOfItem(IShellItem* item) {
  wchar_t* text = nullptr;
  std::wstring place;
  if (SUCCEEDED(item->GetDisplayName(SIGDN_FILESYSPATH, &text))) {
    place = text;
    CoTaskMemFree(text);
  }
  while (place.size() > 1 && place.back() == L'\\') place.pop_back();
  return place;
}

DWORD WINAPI Choose(void* data) {
  Question& q = *static_cast<Question*>(data);
  if (FAILED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE))) return 1;
  const bool save = q.kind == "save", hebrew = PRIMARYLANGID(GetUserDefaultUILanguage()) == LANG_HEBREW;
  IFileDialog* dialog = nullptr;
  if (SUCCEEDED(CoCreateInstance(save ? CLSID_FileSaveDialog : CLSID_FileOpenDialog, nullptr, CLSCTX_INPROC_SERVER,
                                 IID_IFileDialog, reinterpret_cast<void**>(&dialog)))) {
    DWORD options = 0;
    dialog->GetOptions(&options);
    options |= FOS_FORCEFILESYSTEM | FOS_NOCHANGEDIR;
    if (q.kind == "folder") options |= FOS_PICKFOLDERS;
    if (q.kind == "many") options |= FOS_ALLOWMULTISELECT;
    dialog->SetOptions(options);
    std::wstring pattern;
    for (size_t at = 0; at < q.endings.size();) {
      const size_t end = std::min(q.endings.find(L';', at), q.endings.size());
      pattern += (pattern.empty() ? L"*." : L";*.") + q.endings.substr(at, end - at);
      at = end + 1;
    }
    const COMDLG_FILTERSPEC filters[] = {{hebrew ? L"מתאימים" : L"Suitable", pattern.c_str()}, {hebrew ? L"כל הקבצים" : L"All files", L"*.*"}};
    if (q.kind != "folder") dialog->SetFileTypes(pattern.empty() ? 1 : 2, pattern.empty() ? filters + 1 : filters);
    if (save) dialog->SetFileName(q.name.c_str());
    if (SUCCEEDED(dialog->Show(q.owner))) {
      IFileOpenDialog* open = nullptr;
      IShellItemArray* items = nullptr;
      IShellItem* item = nullptr;
      if (q.kind == "many" && SUCCEEDED(dialog->QueryInterface(IID_IFileOpenDialog, reinterpret_cast<void**>(&open)))) {
        DWORD count = 0;
        if (SUCCEEDED(open->GetResults(&items)) && SUCCEEDED(items->GetCount(&count))) {
          for (DWORD i = 0; i < count && i < 500; i++) {
            if (FAILED(items->GetItemAt(i, &item))) continue;
            q.places.push_back(PlaceOfItem(item));
            item->Release();
          }
        }
        if (items) items->Release();
        open->Release();
      } else if (SUCCEEDED(dialog->GetResult(&item))) {
        q.places.push_back(PlaceOfItem(item));
        item->Release();
      }
    }
    dialog->Release();
  }
  CoUninitialize();
  return 0;
}

// From the process outside: a path and a place in each line.
void TakePicked(const std::string& lines, std::string* paths) {
  for (size_t at = 0; at < lines.size();) {
    const size_t end = std::min(lines.find('\n', at), lines.size()), tab = lines.find('\t', at);
    if (tab < end) {
      const std::string path = lines.substr(at, tab - at);
      AddMount(path, Wide(lines.substr(tab + 1, end - tab - 1)));
      if (paths) *paths += path + "\n";
    }
    at = end + 1;
  }
}
// And there: these paths, or all.
std::string PickedLines(const std::string* paths) {
  std::string out;
  for (const auto& [path, place] : Mounts()) {
    if (path.compare(0, 16, "/storage/picked/") != 0) continue;
    if (paths == nullptr || ("\n" + *paths).find("\n" + path + "\n") != std::string::npos) out += path + "\t" + Utf8(place.substr(4)) + "\n";
  }
  return out;
}

// The paths of what the person dragged or copied, for as long as this process is there.
std::string LendFiles(std::vector<std::wstring>* places) {
  std::string paths;
  for (std::wstring& place : *places) {
    while (place.size() > 3 && place.back() == L'\\') place.pop_back();
    // (Not the engine's own folder: there one app could reach another.)
    if (_wcsnicmp(place.c_str(), HostRoot().c_str(), HostRoot().size()) != 0) paths += AddPicked(place, false) + "\n";
  }
  return paths;
}

bool OpenIt(HWND owner);

// Files that were copied in the Explorer.  The answer: the number of that copy in Windows, and then these.
int64_t TakeCopied(std::string* answer, bool lines) {
  const HWND window = ShellShown();
  if (!window || GetForegroundWindow() != window) return -kEPERM;  // (as on a phone, only the app in front may see what was copied)
  if (!OpenIt(nullptr)) return -11;
  const HANDLE memory = GetClipboardData(CF_HDROP);
  std::vector<std::wstring> places;
  if (memory) places = PlacesOf(memory);
  const DWORD number = GetClipboardSequenceNumber();
  CloseClipboard();
  const std::string paths = LendFiles(&places);
  if (paths.empty()) return -kENOENT;
  *answer = std::to_string(number) + "\n" + (lines ? PickedLines(&paths) : paths);
  return 0;
}

// What the person let go over the window.  The answer: where, "files" or "words", and then these.
int64_t TakeDrop(std::string* answer, bool lines) {
  Dropped d;
  if (!TakeDropped(&d)) return -125;  // ECANCELED
  const std::string paths = LendFiles(&d.places);
  if (!d.places.empty() && paths.empty()) return -kEPERM;
  *answer = std::to_string(d.x) + " " + std::to_string(d.y) + (d.places.empty() ? " words\n" + Utf8(d.words) : " files\n" + (lines ? PickedLines(&paths) : paths));
  return 0;
}

// A site wants to know who somebody is: the site, the kinds of keys, whom it trusts, the language.
int64_t AskCertificate(const std::vector<std::string>& request, std::string* answer) {
  HWND owner;
  {
    Lock lock(&g_lock);
    owner = g_window;
  }
  const bool hebrew = request[4] == "iw";
  std::string site = request[1].substr(0, 200);
  for (char& c : site) if (static_cast<unsigned char>(c) < ' ') c = ' ';
  const std::wstring words = hebrew ? L"הזדהות באתר \x2066" + Wide(site) + L"\x2069. האתר יראה את השם שבתעודה, והאפליקציה " + Wide(g_app) + L" תוכל להשתמש בה."
                                    : L"To say who you are at " + Wide(site) + L". The site sees the name in the certificate, and the app " + Wide(g_app) + L" may use it.";
  return CertificateAsk(g_app, owner, hebrew ? L"בחירת תעודה" : L"Choose a certificate", words, request[2], request[3], answer);
}

// Waits until the person has chosen.
int64_t PickFiles(const std::vector<std::string>& request, std::string* answer) {
  Question q = {request[1], Wide(request[2]), Wide(request[3]), nullptr, {}};
  {
    Lock lock(&g_lock);
    q.owner = g_window;
  }
  if (!q.owner) return -6;  // ENXIO
  HANDLE thread = CreateThread(nullptr, 1 << 20, Choose, &q, 0, nullptr);
  if (!thread) return -kENOMEM;
  {
    Waits waits;
    WaitForSingleObject(thread, INFINITE);
  }
  CloseHandle(thread);
  for (const std::wstring& place : q.places) {
    // Not the engine's own folder: there one app could reach another.
    if (place.empty() || _wcsnicmp(place.c_str(), HostRoot().c_str(), HostRoot().size()) == 0) continue;
    if (q.kind == "save") {
      HANDLE h = CreateFileW((L"\\\\?\\" + place).c_str(), GENERIC_WRITE, FILE_SHARE_READ, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
      if (h == INVALID_HANDLE_VALUE) continue;
      CloseHandle(h);
    }
    *answer += AddPicked(place) + "\n";
  }
  return answer->empty() ? -125 : 0;  // ECANCELED
}

int64_t ShowFile(const std::string& path) {
  static const char* const kSafe[] = {"pdf", "txt", "csv", "docx", "xlsx", "pptx", "odt", "ods", "odp", "rtf", "epub", "jpg", "jpeg",
      "png", "gif", "webp", "bmp", "heic", "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "mp4", "mkv", "webm", "mov", "avi",
      "3gp", "zip", "vcf", "ics"};  // nothing that Windows runs
  if (path.compare(0, 11, "/data/sent/") != 0 || path.find("/../") != std::string::npos) return -kEINVAL;
  const std::string end = path.substr(path.rfind('.') + 1);
  bool safe = false;
  for (const char* one : kSafe) safe |= _stricmp(end.c_str(), one) == 0;
  if (!safe) return -kEACCES;
  std::wstring place = PlaceOf(path);
  if (place.compare(0, 4, L"\\\\?\\") == 0) place = place.substr(4);
  // It comes from elsewhere, and programs such as Word should know.
  HANDLE h = CreateFileW((place + L":Zone.Identifier").c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, 0, nullptr);
  if (h != INVALID_HANDLE_VALUE) {
    const char zone[] = "[ZoneTransfer]\r\nZoneId=3\r\n";
    DWORD n;
    WriteFile(h, zone, sizeof zone - 1, &n, nullptr);
    CloseHandle(h);
  }
  return GiveToWindows(place);
}

// This process is the app from now on.  The answer is what was chosen for it before.
int64_t BecomeApp(const std::vector<std::string>& request) {
  int64_t result = 0;
  std::string picked;
  if (Boxed()) {
    result = AskOutside(request, &picked);
  } else if (request[0] == "own") {
    result = OwnApp(request);
  }
  if (result != 0 || !g_app.empty()) return result;  // (only the engine asks this, before the app runs)
  g_app = request[1];
  if (Boxed()) {
    TakePicked(picked, nullptr);
  } else {
    LoadPicked();
  }
  SeeOnly(g_app);
  return 0;
}

// What Windows does for an app and no box may do itself.
int64_t Outside(const std::vector<std::string>& request) {
  if (request.size() < 2) return -kEINVAL;
  if (request[0] == "running") {
    HANDLE memory = OpenFileMappingW(FILE_MAP_READ, FALSE, PlaceName(request[1]).c_str());
    if (memory) CloseHandle(memory);
    return memory ? 0 : -kENOENT;
  }
  if (request[0] == "app") return OpenApp(request);
  if (request[0] == "leaves") {
    if (g_place) InterlockedExchange64(g_place, 0);
    return 0;
  }
  if (request[0] == "again" && request.size() == 3) {
    if (g_place) InterlockedExchange64(g_place, 0);  // this process is not the app any more
    return StartApp(request);
  }
  if (request[0] == "file") return ShowFile(request[1]);
  if (request[0] == "web") return OpenAddress(request[1]);
  return -kEINVAL;
}

// Whether the person is who they should be (who.cc).
int64_t Verify(const std::vector<std::string>& words, std::string* answer) {
  *answer = "ok";  // (Whoever asks reads something in any case.)
  if (words[0] == "verify" && words.size() == 4) return WhoAsk(g_app, words[1], words[2] == "body", strtoull(words[3].c_str(), nullptr, 10));
  if (words.size() != 1) return -kEINVAL;
  if (words[0] == "who") *answer = WhoKnows();
  if (words[0] == "verified") *answer = WhoSaid();
  if (words[0] == "unverify") WhoStop();
  return 0;
}

std::vector<std::string> g_crash;

class Shell : public File {
 public:
  // The next intent that another process sent; nothing if there is none.
  int64_t Read(void* data, uint64_t size, int64_t) override {
    if (!answer_.empty()) {
      const size_t n = std::min<size_t>(size, answer_.size());
      memcpy(data, answer_.data(), n);
      answer_.erase(0, n);
      return n;
    }
    Lock lock(&g_lock);
    if (g_asked.empty()) return 0;
    const std::string intent = g_asked.front();
    g_asked.pop_front();
    if (size < intent.size()) return -kEINVAL;
    memcpy(data, intent.data(), intent.size());
    return intent.size();
  }

  int64_t Write(const void* data, uint64_t size, int64_t) override {
    if (size > kMostAsked) return -kEINVAL;
    // What is done with a key is bytes and not words.  So is the answer, and its length comes first.
    if (constexpr char kKeys[] = "keys"; size > sizeof kKeys && memcmp(data, kKeys, sizeof kKeys) == 0) {
      const std::string asked(static_cast<const char*>(data) + sizeof kKeys, size - sizeof kKeys);
      std::string answer;
      Waits waits;  // (a new pair of RSA takes seconds)
      const int64_t result = Boxed() ? AskOutside({"keys", asked}, &answer) : KeeperAnswers(g_app, asked, &answer);
      if (result != 0) return result;
      const uint32_t length = static_cast<uint32_t>(answer.size());
      answer_ = std::string(reinterpret_cast<const char*>(&length), sizeof length) + answer;
      return static_cast<int64_t>(size);
    }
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
    if (request[0] == "own" && request.size() >= 2) result = BecomeApp(request);
    if (request[0] == "name" && request.size() == 2 && !request[1].empty()) {  // as "own", for a test without a window
      result = !g_app.empty() ? 0 : BecomeApp(request);
      if (g_app != request[1]) result = -kEEXIST;
    }
    if (request[0] == "leaves" && request.size() == 2) result = Boxed() ? AskOutside(request) : Outside(request);
    if (request[0] == "running" || request[0] == "app" || request[0] == "again" || request[0] == "file" || request[0] == "web") {
      // The person sees this app now, and so the one outside may put a window in front of it.
      if (Boxed()) AllowSetForegroundWindow(ASFW_ANY);
      result = Boxed() ? AskOutside(request) : Outside(request);
    }
    if (request[0] == "process" && request.size() >= 2) {
      result = StartAnother("engine.Main", {request.begin() + 1, request.end()});
      if (result > 0) answer_ = std::to_string(result);
    }
    // Only the home screen, which has no box, asks for these.
    if (request[0] == "notice" && request.size() == 4 && !Boxed()) result = ChooseNotice(request);
    if (request[0] == "end" && request.size() == 2 && !Boxed()) {
      Waits waits;
      result = EndApp(request[1]);
    }
    if (request[0] == "changed" && !Boxed()) {
      for (HWND one = nullptr; (one = FindWindowExW(nullptr, one, L"AndroidEngineWindow", nullptr));) PostMessageW(one, kSettingsChanged, 0, 0);
      result = 0;
    }
    if (request[0] == "windows" && request.size() >= 2 && request.size() <= 3 && !Boxed()) {
      Waits waits;  // (a network may take many seconds)
      result = WindowsPanel(request, &answer_);
    }
    if (request[0] == "seal" || request[0] == "unseal") {
      result = Boxed() ? AskOutside(request, &answer_)
               : request.size() == 3 && (g_app.empty() || request[1] == g_app) ? Seal(request, &answer_) : -kEPERM;
    }
    if (request[0] == "user" && request.size() == 2) {
      if (Boxed()) {
        result = AskOutside(request, &answer_);
      } else {
        result = UserOfApp(request[1], g_app.empty() ? request[1] : g_app);  // (the engine asks for the app itself before it becomes that app)
        if (result >= 0) answer_ = std::to_string(result);
      }
    }
    if (request[0] == "waiting" && request.size() == 2) result = Boxed() ? AskOutside(request, &answer_) : TakeIntent(request[1], &answer_);
    if (request[0] == "over" && request.size() == 2) {
      result = Boxed() ? AskOutside(request, &answer_) : 0;
      if (!Boxed()) answer_ = PlaceOver(g_app, request[1]) ? "1" : "0";
    }
    if (request[0] == "accounts" && request.size() == 1) {
      result = Boxed() ? AskOutside(request, &answer_) : 0;
      if (!Boxed()) answer_ = HasAccounts() ? "1" : "0";
    }
    if (request[0] == "yield") {  // (another app is asked for a screen, and may come to the front)
      AllowSetForegroundWindow(ASFW_ANY);
      result = 0;
    }
    if (request[0] == "certificate" && request.size() == 5) {
      if (Boxed()) AllowSetForegroundWindow(ASFW_ANY);
      Waits waits;
      result = Boxed() ? AskOutside(request, &answer_) : AskCertificate(request, &answer_);
    }
    if ((request[0] == "proxy" && request.size() == 2) || (request[0] == "proxyfor" && request.size() == 3)) {
      Waits waits;
      result = Boxed() ? AskOutside(request, &answer_) : request.size() == 2 ? ProxyIs(request[1], &answer_) : ProxyFor(request[1], request[2], &answer_);
      if (Boxed()) ProxyHeard(answer_);
    }
    if (request[0] == "phone") {
      Waits waits;
      result = NumberOfPhone(g_app);
      if (result >= 0) answer_ = std::to_string(result);
    }
    if (request[0] == "due") result = Boxed() ? AskOutside(request) : PlanWakes();
    if (request[0] == "boxed") result = Boxed() ? 0 : -kENOENT;
    if (request[0] == "giveup" && request.size() == 2 && Boxed()) result = AskOutside(request);
    if (request[0] == "lock" && request.size() == 1) result = Boxed() ? AskOutside(request) : ShellAnswers(request, &answer_);
    if ((request[0] == "allow" || request[0] == "setting" || request[0] == "agree" || request[0] == "folder" || request[0] == "browser" || request[0] == "tile") && Boxed()) {
      AllowSetForegroundWindow(ASFW_ANY);
      Waits waits;
      result = AskOutside(request);
    }
    if (request[0] == "forget" && request.size() == 2 && !Boxed()) result = ForgetBox(request[1]) ? 0 : -kEIO;
    if (request[0] == "crash" && request.size() == 4) {
      Lock lock(&g_lock);
      g_crash = request;
      result = 0;
    }
    if (request[0] == "address") result = OwnAddress(&answer_) ? 0 : -kENETUNREACH;
    if (request[0] == "place" && request.size() == 1) result = Boxed() ? AskOutside(request, &answer_) : WherePlace(&answer_);
    if (request[0] == "located" && request.size() == 1) {
      result = Boxed() ? AskOutside(request, &answer_) : 0;
      if (!Boxed()) answer_ = PlaceIsOn() ? "1" : "0";
    }
    if (request[0] == "who" || request[0] == "verify" || request[0] == "verified" || request[0] == "unverify") {
      if (Boxed()) AllowSetForegroundWindow(ASFW_ANY);
      result = Boxed() ? AskOutside(request, &answer_) : Verify(request, &answer_);
    }
    if (request[0] == "printer" || request[0] == "page" || request[0] == "printed") {
      if (Boxed()) AllowSetForegroundWindow(ASFW_ANY);
      if (Boxed()) {
        Waits waits;
        result = AskOutside(request, &answer_);
      } else {
        result = PrintAsks(g_app, request, &answer_);
      }
    }
    if (request[0] == "battery") {
      SYSTEM_POWER_STATUS s = {};
      if (!GetSystemPowerStatus(&s)) return -kEIO;
      const bool none = s.BatteryFlag == 255 || (s.BatteryFlag & 128) || s.BatteryLifePercent > 100;
      answer_ = std::to_string(none ? -1 : s.BatteryLifePercent) + (none || s.ACLineStatus == 1 ? " 1" : " 0") +
                (!none && (s.BatteryFlag & 8) ? " 1" : " 0") + (s.SystemStatusFlag == 1 ? " 1" : " 0");
      result = 0;
    }
    if (request[0] == "memory") {
      // Windows says itself when hardly any memory is left.  And what it can promise all programs together may come
      // to its end before: then the file for it could not grow any more either.
      static const HANDLE low = CreateMemoryResourceNotification(LowMemoryResourceNotification);
      BOOL is_low = FALSE;
      MEMORYSTATUSEX m = {sizeof m};
      if (!low || !QueryMemoryResourceNotification(low, &is_low) || !GlobalMemoryStatusEx(&m)) return -kEIO;
      answer_ = is_low || m.ullAvailPageFile < m.ullTotalPageFile / 20 ? "low" : "enough";
      result = 0;
    }
    if (request[0] == "threads") {
      ShowThreads();
      result = 0;
    }
    if (request[0] == "crashed") {
      ShellCrashed();
      result = 0;
    }
    if (request[0] == "copied" && request.size() == 2) {
      if (!IsClipboardFormatAvailable(CF_HDROP)) {
        result = -kENOENT;
      } else if (std::to_string(GetClipboardSequenceNumber()) == request[1]) {
        result = -114;  // EALREADY: the app knows these
      } else if (Boxed()) {
        std::string copied;
        result = AskOutside({"copied"}, &copied);
        const size_t head = copied.find('\n') + 1;
        answer_ = copied.substr(0, head);
        if (head) TakePicked(copied.substr(head), &answer_);
      } else {
        result = TakeCopied(&answer_, false);
      }
    }
    if (request[0] == "drop" && request.size() == 1) {
      if (Boxed()) {
        std::string dropped;
        {
          Waits waits;
          result = AskOutside(request, &dropped);
        }
        const size_t head = dropped.find('\n') + 1;
        if (result == 0 && head > 6 && dropped.compare(head - 6, 5, "files") == 0) {
          answer_ = dropped.substr(0, head);
          TakePicked(dropped.substr(head), &answer_);
        } else {
          answer_ = dropped;
        }
      } else {
        result = TakeDrop(&answer_, false);
      }
    }
    if (request[0] == "pick" && request.size() == 4) {
      if (Boxed()) {
        std::string picked;
        Waits waits;
        result = AskOutside(request, &picked);
        TakePicked(picked, &answer_);
      } else {
        result = PickFiles(request, &answer_);
      }
    }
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

 private:
  std::string answer_;  // what was chosen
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

UINT PngFormat() {
  static const UINT format = RegisterClipboardFormatW(L"PNG");
  return format;
}

// What an app copies: 't' is text for Windows, 's' the same as a secret, 'p' a file of PNG and 'd' a picture as CF_DIB.
struct Copied {
  char kind;
  HGLOBAL memory;
};

SRWLOCK g_copying = SRWLOCK_INIT;  // while this app copies, and until it knows the number of that

// Gives all of them to Windows, as one copy with that number.
int64_t Give(HWND owner, const std::vector<Copied>& all, DWORD* number) {
  const bool open = OpenIt(owner) && EmptyClipboard();
  bool good = open, secret = false;
  if (!open) Log("the clipboard does not open for %p: %lu", static_cast<void*>(owner), GetLastError());
  for (const Copied& c : all) {
    const UINT format = c.kind == 'p' ? PngFormat() : c.kind == 'd' ? CF_DIB : CF_UNICODETEXT;
    secret = secret || c.kind == 's';
    if (open && c.memory && SetClipboardData(format, c.memory)) continue;
    if (open) Log("the clipboard does not take format %u: %lu", format, GetLastError());
    good = false;
    if (c.memory) GlobalFree(c.memory);
  }
  if (!open) {
    CloseClipboard();
    return -11;  // EAGAIN
  }
  if (secret) {
    const DWORD none = 0;
    for (const wchar_t* name : {L"ExcludeClipboardContentFromMonitorProcessing", L"CanIncludeInClipboardHistory",
                                L"CanUploadToCloudClipboard"}) {
      HGLOBAL no = Copy(&none, sizeof none);
      if (no && !SetClipboardData(RegisterClipboardFormatW(name), no)) GlobalFree(no);
    }
  }
  CloseClipboard();
  *number = GetClipboardSequenceNumber();
  return good ? 0 : -kEIO;
}

// An app copies.  Windows takes nothing from a program in a box ("access denied"), so there the process outside gives it.
int64_t GiveToWindows(const std::vector<Copied>& all, DWORD* number) {
  if (!Boxed()) {
    HWND owner;
    {
      Lock lock(&g_lock);
      owner = g_window;
    }
    if (owner) return Give(owner, all, number);
    for (const Copied& c : all) GlobalFree(c.memory);
    return -6;  // ENXIO: without a window nothing can be copied
  }
  std::vector<std::string> words = {"copy"};
  for (const Copied& c : all) {
    words.push_back(std::string(1, c.kind) + " " + std::to_string(reinterpret_cast<uint64_t>(c.memory ? GlobalLock(c.memory) : nullptr)) + " " +
                    std::to_string(c.memory ? GlobalSize(c.memory) : 0));
  }
  std::string answer;
  const int64_t result = AskOutside(words, &answer);
  *number = strtoul(answer.c_str(), nullptr, 10);
  for (const Copied& c : all) {
    if (!c.memory) continue;
    GlobalUnlock(c.memory);
    GlobalFree(c.memory);
  }
  return result;
}

// The text of the clipboard, with the lines of Android.  False: there is text, but Windows does not give it.
bool ReadText(std::string* text) {
  HANDLE memory = GetClipboardData(CF_UNICODETEXT);
  const wchar_t* wide = memory ? static_cast<const wchar_t*>(GlobalLock(memory)) : nullptr;
  if (!wide) return false;
  std::wstring lines(wide, wcsnlen(wide, GlobalSize(memory) / 2));
  GlobalUnlock(memory);
  std::wstring plain;
  for (size_t i = 0; i < lines.size(); i++) {
    if (lines[i] != L'\r' || i + 1 == lines.size() || lines[i + 1] != L'\n') plain += lines[i];
  }
  *text = Utf8(plain);
  return true;
}

class Clipboard : public File {
 public:
  int64_t Read(void* data, uint64_t size, int64_t) override {
    if (at_ == 0) {
      text_.clear();
      if (!IsClipboardFormatAvailable(CF_UNICODETEXT)) return 0;
      if (!OpenIt(nullptr)) return -11;  // EAGAIN
      const bool given = ReadText(&text_);
      const DWORD error = GetLastError();
      CloseClipboard();
      if (!given && Boxed()) {
        const int64_t e = AskOutside({"text"}, &text_);
        if (e == -11) return e;
        if (e != 0) Log("no text of the clipboard: error %lu, and outside %lld", error, static_cast<long long>(e));
      }
    }
    const size_t n = std::min<size_t>(size, text_.size() - at_);
    memcpy(data, text_.data() + at_, n);
    at_ += n;
    return n;
  }

  int64_t Write(const void* data, uint64_t size, int64_t) override {
    if (size == 0 || size > (64 << 20)) return -kEINVAL;
    const std::wstring plain = Wide(std::string(static_cast<const char*>(data) + 1, size - 1));
    std::wstring lines;
    for (size_t i = 0; i < plain.size(); i++) {
      if (plain[i] == L'\n' && (i == 0 || plain[i - 1] != L'\r')) lines += L'\r';
      lines += plain[i];
    }
    std::vector<Copied> all;
    if (!lines.empty()) all.push_back({*static_cast<const char*>(data) == 's' ? 's' : 't', Copy(lines.c_str(), 2 * (lines.size() + 1))});
    DWORD number = 0;
    const int64_t e = GiveToWindows(all, &number);
    return e ? e : static_cast<int64_t>(size);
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

namespace {

std::atomic<DWORD> g_own_picture;  // the number of the last one that this app copied

// As a file of PNG or BMP, if it is still the one with that number.
int64_t ReadPicture(DWORD number, std::string* all) {
  if (!OpenIt(nullptr)) return -11;  // EAGAIN
  const bool same = GetClipboardSequenceNumber() == number;
  HANDLE memory = same ? GetClipboardData(PngFormat()) : nullptr;
  const bool png = memory != nullptr;
  if (same && !png) memory = GetClipboardData(CF_DIB);
  if (!memory) Log("no picture of the clipboard: number %lu, now %lu, error %lu", number, GetClipboardSequenceNumber(), GetLastError());
  if (const char* from = memory ? static_cast<const char*>(GlobalLock(memory)) : nullptr) {
    const size_t size = GlobalSize(memory);
    if (png) {
      all->append(from, size);
    } else if (size > sizeof(BITMAPINFOHEADER)) {
      // In the clipboard it is a BMP file without its first 14 bytes, which say where the points begin.
      BITMAPINFOHEADER header;
      memcpy(&header, from, sizeof header);
      uint32_t begin = 14 + header.biSize;
      if (header.biSize == sizeof header && header.biCompression == BI_BITFIELDS) begin += 12;
      if (header.biBitCount <= 8) begin += 4 * (header.biClrUsed ? header.biClrUsed : 1u << header.biBitCount);
      const uint32_t whole = static_cast<uint32_t>(14 + size), none = 0;
      all->append("BM", 2).append(reinterpret_cast<const char*>(&whole), 4).append(reinterpret_cast<const char*>(&none), 4);
      all->append(reinterpret_cast<const char*>(&begin), 4).append(from, size);
    }
    GlobalUnlock(memory);
  }
  CloseClipboard();
  return 0;
}

class Picture : public File {
 public:
  int64_t Read(void* data, uint64_t size, int64_t) override {
    if (!known_) {
      Lock lock(&g_copying);
      number_ = GetClipboardSequenceNumber();
      known_ = true;
      if (number_ == 0 || number_ == g_own_picture || !(IsClipboardFormatAvailable(PngFormat()) || IsClipboardFormatAvailable(CF_DIB) || IsClipboardFormatAvailable(CF_BITMAP))) return 0;
      all_.assign(reinterpret_cast<const char*>(&number_), sizeof number_);
    }
    if (at_ == 4 && all_.size() == 4) {  // (who only wants the number does not wait for the points)
      if (const int64_t e = Take()) return e;
    }
    const size_t n = std::min<size_t>(size, all_.size() - at_);
    memcpy(data, all_.data() + at_, n);
    at_ += n;
    return n;
  }

  int64_t Write(const void* data, uint64_t size, int64_t) override {
    uint32_t wide = 0, high = 0;
    if (size > 8) {
      memcpy(&wide, data, 4);
      memcpy(&high, static_cast<const char*>(data) + 4, 4);
    }
    const uint64_t points = 4ull * wide * high;
    if (wide == 0 || high == 0 || wide > 16384 || high > 16384 || 8 + points >= size) return -kEINVAL;
    const uint8_t* from = static_cast<const uint8_t*>(data) + 8;
    HGLOBAL dib = GlobalAlloc(GMEM_MOVEABLE, sizeof(BITMAPINFOHEADER) + points);
    if (!dib) return -kENOMEM;
    BITMAPINFOHEADER header = {};
    header.biSize = sizeof header;
    header.biWidth = static_cast<LONG>(wide);
    header.biHeight = static_cast<LONG>(high);  // from the bottom: not every program knows the other way
    header.biPlanes = 1;
    header.biBitCount = 32;
    header.biSizeImage = static_cast<DWORD>(points);
    uint8_t* to = static_cast<uint8_t*>(GlobalLock(dib));
    memcpy(to, &header, sizeof header);
    to += sizeof header;
    for (uint32_t y = high; y-- > 0;) {
      for (const uint8_t* p = from + 4ull * wide * y, *end = p + 4ull * wide; p < end; p += 4, to += 4) {
        to[0] = p[2];
        to[1] = p[1];
        to[2] = p[0];
        to[3] = 0xFF;
      }
    }
    GlobalUnlock(dib);
    Lock lock(&g_copying);
    DWORD number = 0;
    const int64_t e = GiveToWindows({{'p', Copy(from + points, size - 8 - points)}, {'d', dib}}, &number);
    if (number) g_own_picture = number;
    return e ? e : static_cast<int64_t>(size);
  }

  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 4;
    out->nlink = 1;
    out->mode = 0020666;
    out->rdev = 0x0A00 | 203;
    out->blksize = 4096;
    return 0;
  }

 private:
  int64_t Take() {
    if (const int64_t e = ReadPicture(number_, &all_)) return e;
    if (all_.size() > 4 || !Boxed()) return 0;
    // Some programs give only a bitmap of GDI.  Windows makes the bytes of a file from it when they are asked for, but not
    // for a program in a box ("access denied"), so the process outside asks, if this app is the one in front.
    std::string bytes;
    const int64_t e = AskOutside({"picture", std::to_string(number_)}, &bytes);
    if (e == 0) all_ += bytes;
    return e == -11 ? e : 0;
  }

  std::string all_;
  size_t at_ = 0;
  DWORD number_ = 0;
  bool known_ = false;
};

}  // namespace

FileRef NewPicture() { return std::make_shared<Picture>(); }

int64_t CopyOutside(const std::vector<std::string>& words, HANDLE process, std::string* answer) {
  std::vector<Copied> all;
  int64_t result = 0;
  for (size_t i = 1; i < words.size() && result == 0; i++) {
    char* next = nullptr;
    const char kind = words[i].empty() ? 0 : words[i][0];
    const uint64_t address = kind ? strtoull(words[i].c_str() + 1, &next, 10) : 0;
    const uint64_t size = next ? strtoull(next, nullptr, 10) : 0;
    SIZE_T done = 0;
    if (!kind || !strchr("tspd", kind) || size == 0 || size > (3ull << 29)) {
      result = -kEINVAL;
      break;
    }
    HGLOBAL memory = GlobalAlloc(GMEM_MOVEABLE, size);
    if (!memory) {
      result = -kENOMEM;
      break;
    }
    if (!ReadProcessMemory(process, reinterpret_cast<const void*>(address), GlobalLock(memory), size, &done) || done != size) {
      Log("what the app copies is not to be read: %lu", GetLastError());
      result = -kEIO;
    }
    GlobalUnlock(memory);
    all.push_back({kind, memory});
  }
  // (Windows takes it only from the owner of a window.  Nobody sees this one, and what it gave stays.)
  const HWND owner = result ? nullptr : CreateWindowExW(0, L"STATIC", nullptr, 0, 0, 0, 0, 0, HWND_MESSAGE, nullptr, GetModuleHandleW(nullptr), nullptr);
  if (!owner) {
    for (const Copied& c : all) GlobalFree(c.memory);
    return result ? result : -kEIO;
  }
  DWORD number = 0;
  result = Give(owner, all, &number);
  DestroyWindow(owner);
  *answer = std::to_string(number);
  return result;
}

static bool allowed(const std::wstring& what) {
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
}

// What the person allows desktop programs in the settings of Windows.
std::string WindowsAllows() {
  if (Boxed()) {
    std::string text;
    AskOutside({"allows"}, &text);
    return text;
  }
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

bool WindowsIsDark() {
  if (Boxed()) return AskOutside({"dark"}) == 1;
  DWORD light = 1, size = sizeof light;
  RegGetValueW(HKEY_CURRENT_USER, L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
               L"AppsUseLightTheme", RRF_RT_REG_DWORD, nullptr, &light, &size);
  return !light;
}

bool TrayIcon(DWORD what, NOTIFYICONDATAW* data) {
  if (!Boxed()) return Shell_NotifyIconW(what, data);
  return AskOutside({"tray", std::to_string(what), std::string(reinterpret_cast<const char*>(data), sizeof *data)}) == 1;
}

bool ShellTells(HWND window, int number, const std::vector<std::string>& words) {
  if (!Boxed()) return MessageShow(window, g_app, number, words);
  std::vector<std::string> all = {"tell", std::to_string(number)};
  all.insert(all.end(), words.begin(), words.end());
  return AskOutside(all) == 1;
}

void ShellTellsNoMore(int number) {
  if (Boxed()) {
    AskOutside({"told", std::to_string(number)});
  } else {
    MessageGone(number);
  }
}

void ShellAnswered(const std::string& words) {
  const std::wstring place = HostRoot() + L"\\data\\system\\boxes\\" + Wide(g_app) + L"\\answer.txt";
  const HANDLE h = CreateFileW(place.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, 0, nullptr);
  DWORD n = 0;
  if (h == INVALID_HANDLE_VALUE || !WriteFile(h, words.data(), static_cast<DWORD>(words.size()), &n, nullptr) || n != words.size()) {
    Log("the app does not get what the person wrote: error %lu", GetLastError());
  }
  if (h != INVALID_HANDLE_VALUE) CloseHandle(h);
}

void ShellWindow(HWND window) {
  if (Boxed()) AskOutside({"window", std::to_string(reinterpret_cast<uint64_t>(window))});
  else WatchDrops(window);
  Lock lock(&g_lock);
  g_window = window;
  if (g_place) InterlockedExchange64(g_place, reinterpret_cast<LONG64>(window));
}

HWND ShellShown() {
  Lock lock(&g_lock);
  return g_window;
}

void ShellFront(HWND window) {
  // (While a question is open the window under it takes no input.)
  const HWND last = GetLastActivePopup(window);
  SetForegroundWindow(last && IsWindowVisible(last) ? last : window);
}

bool ShellAsked(const COPYDATASTRUCT* data) {
  if (data->dwData != kOpen || data->cbData > kMostAsked) return false;
  if (data->cbData == 0) return false;  // only to the front
  Lock lock(&g_lock);
  g_asked.emplace_back(static_cast<const char*>(data->lpData), data->cbData);
  return true;
}

void ShellEnds() {
  MessagesEnd();
  if (HWND window = g_window) {
    NOTIFYICONDATAW tray = {};
    tray.cbSize = sizeof tray;
    tray.hWnd = window;
    tray.uID = 1;
    TrayIcon(NIM_DELETE, &tray);
  }
}

namespace {

struct CrashNote {
  std::wstring title, words;  // what happened, an empty line, and the question
  int answer;
  const wchar_t *yes = nullptr, *no = nullptr;  // on the buttons
  int first = IDYES;                            // the button that Enter presses
  HWND owner = nullptr;
};

DWORD WINAPI Ask(void* arg) {
  CrashNote* q = static_cast<CrashNote*>(arg);
  const bool hebrew = std::any_of(q->words.begin(), q->words.end(), [](wchar_t c) { return c >= 0x5D0 && c <= 0x5EA; });
  const size_t gap = q->words.find(L"\n\n");
  const std::wstring first = q->words.substr(0, gap), second = gap == std::wstring::npos ? L"" : q->words.substr(gap + 2);
  const TASKDIALOG_BUTTON buttons[] = {{IDYES, q->yes ? q->yes : hebrew ? L"פתיחה מחדש" : L"Open again"},
                                       {IDNO, q->no ? q->no : hebrew ? L"סגירה" : L"Close"}};
  TASKDIALOGCONFIG c = {};
  c.cbSize = sizeof c;
  c.dwFlags = TDF_ALLOW_DIALOG_CANCELLATION | (hebrew ? TDF_RTL_LAYOUT : 0);
  c.pszWindowTitle = q->title.c_str();
  c.hwndParent = q->owner;
  c.pszMainIcon = q->yes ? TD_SHIELD_ICON : TD_WARNING_ICON;
  c.pszMainInstruction = first.c_str();
  c.pszContent = second.c_str();
  c.cButtons = 2;
  c.pButtons = buttons;
  c.nDefaultButton = q->first;
  c.pfCallback = [](HWND w, UINT what, WPARAM, LPARAM, LONG_PTR) -> HRESULT {
    if (what == TDN_CREATED) {
      // A question belongs to its app: it is over the window of the app, and not over the home screen and other apps.
      if (!GetWindow(w, GW_OWNER)) SetWindowPos(w, HWND_TOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE);
      SetForegroundWindow(w);
    }
    return S_OK;
  };
  // (Only the newer one of the two libraries of this name has it.)
  const auto show = reinterpret_cast<decltype(&TaskDialogIndirect)>(
      reinterpret_cast<void*>(GetProcAddress(LoadLibraryW(L"comctl32.dll"), "TaskDialogIndirect")));
  if (show == nullptr || FAILED(show(&c, &q->answer, nullptr, nullptr))) {
    q->answer = MessageBoxW(q->owner, q->words.c_str(), q->title.c_str(),
                            MB_YESNO | MB_ICONWARNING | MB_SETFOREGROUND | MB_TOPMOST | (q->first == IDNO ? MB_DEFBUTTON2 : 0) |
                                (hebrew ? MB_RTLREADING | MB_RIGHT : 0));
  }
  return 0;
}

}  // namespace

static void AskToOpenAgain(const std::string& app, const std::string& title, const std::string& words);

void ShellCrashed() {
  std::vector<std::string> what;
  if (!TryAcquireSRWLockExclusive(&g_lock)) return;  // the crash may be anywhere
  what.swap(g_crash);  // once
  ReleaseSRWLockExclusive(&g_lock);
  if (what.empty() || !g_window) return;
  ShellEnds();
  if (Boxed()) {
    AskOutside({"crashed", what[2], what[3]});
    return;
  }
  AskToOpenAgain(what[1], what[2], what[3]);
}

static void AskToOpenAgain(const std::string& app, const std::string& title, const std::string& words) {
  CrashNote question;
  question.title = Wide(title);
  question.words = Wide(words);
  question.answer = IDNO;
  // (In a thread of its own: this one crashed, and may have little stack left.)
  HANDLE thread = CreateThread(nullptr, 1 << 20, Ask, &question, 0, nullptr);
  if (thread == nullptr) return;
  WaitForSingleObject(thread, INFINITE);
  CloseHandle(thread);
  if (question.answer != IDYES) return;
  if (g_place) InterlockedExchange64(g_place, 0);  // this process is not the app any more
  StartApp({"app", app});
}

void ShellServes(const std::string& app) { g_app = app; }

int64_t StartPhone() { return StartEngine({"--phone"}); }

HWND WindowOfApp(const std::string& app, DWORD* process) { return WindowOf(app, process); }
void TellOfDoor(const std::string& app) { ChooseNotice({"notice", app, "0", "-5"}); }  // (OPEN, in Widgets.java)
int64_t OpenAppWithoutWindow(const std::string& app, const char* why) {
  return why ? StartApp({"app", app, "--woken", why}) : StartApp({"app", app, "--woken"});
}

bool ShellAsksWithoutBox(const std::string& app) {
  const bool hebrew = PRIMARYLANGID(GetUserDefaultUILanguage()) == LANG_HEBREW;
  CrashNote q;
  q.title = hebrew ? L"האפליקציה אינה מבודדת" : L"The app is not isolated";
  q.words = (hebrew ? L"Windows לא הצליח לבודד את האפליקציה. לפתוח אותה בכל זאת?" : L"Windows could not isolate this app. Open it anyway?");
  q.words += L"\n\n" + (hebrew ? L"בלי בידוד היא יכולה לקרוא את הקבצים שלך ואת הנתונים של אפליקציות אחרות.\n" + Wide(app)
                               : L"Without that it can read your files and what other apps keep.\n" + Wide(app));
  q.yes = hebrew ? L"פתיחה בלי בידוד" : L"Open without isolation";
  q.no = hebrew ? L"לא לפתוח" : L"Don't open";
  q.first = IDNO;
  q.answer = 0;
  Ask(&q);
  return q.answer == IDYES;
}

// (Permissions.java writes this file.)
bool MayUse(const std::string& what) {
  FileRef file;
  if (OpenPath(-100, "/data/system/permissions/" + g_app, 0, 0, &file) != 0) return false;
  std::string text(65536, 0);
  const int64_t size = file->Read(text.data(), text.size(), 0);
  return size > 0 && ("\n" + text.substr(0, size)).find("\n" + what + "=true") != std::string::npos;
}

namespace {

// What an app in a box may ask the person for.  (Permissions.java has the same words.)
struct Group {
  const char* name;
  const wchar_t *hebrew, *english;
};
constexpr Group kGroups[] = {
    {"location", L"לדעת איפה המחשב נמצא", L"access this device's location"},
    {"camera", L"לצלם תמונות ולהקליט וידאו", L"take pictures and record video"},
    {"microphone", L"להקליט קול", L"record audio"},
    {"contacts", L"לראות את אנשי הקשר", L"access your contacts"},
    {"calendar", L"לראות את היומן", L"access your calendar"},
    {"phone", L"להשתמש בטלפון ובהודעות", L"use the phone and messages"},
    {"files", L"לראות את התמונות והקבצים", L"access photos and files"},
    {"notifications", L"לשלוח התראות", L"send you notifications"},
    {"nearby", L"למצוא מכשירים קרובים ולהתחבר אליהם", L"find and connect to nearby devices"},
    {"body", L"לקבל נתונים על הפעילות הגופנית", L"access your physical activity"},
    {"admin", L"לנעול את המסך של המחשב, כמנהלת המכשיר", L"lock this computer's screen, as a device admin app"},
};

// Another process may read the file meanwhile: it finds the old one or the new one.
}  // namespace

bool Replace(const std::string& path, const std::string& text) {
  const std::wstring place = PlaceOf(path), part = place + L"." + std::to_wstring(GetCurrentProcessId());
  HANDLE h = CreateFileW(part.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) return false;
  DWORD n = 0;
  // (On the disk before the old one goes: else the new name may be there after a power cut, and nothing in the file.)
  const bool good = WriteFile(h, text.data(), static_cast<DWORD>(text.size()), &n, nullptr) && n == text.size() && FlushFileBuffers(h);
  CloseHandle(h);
  for (int i = 0; good && i < 20; i++) {
    if (MoveFileExW(part.c_str(), place.c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) return true;
    Sleep(25);
  }
  Log("%s is not written: error %lu", path.c_str(), GetLastError());
  DeleteFileW(part.c_str());
  return false;
}

std::string TextOf(const std::string& path) {
  FileRef file;
  if (OpenPath(-100, path, 0, 0, &file) != 0) return "";
  std::string text;
  char part[16384];
  for (int64_t n; (n = file->Read(part, sizeof part, text.size())) > 0;) text.append(part, n);
  return text;
}

namespace {

// The lines without those that begin so.
std::string Without(const std::string& text, const std::string& start) {
  std::string out;
  for (size_t at = 0; at < text.size();) {
    const size_t end = std::min(text.find('\n', at), text.size());
    if (end > at && text.compare(at, start.size(), start) != 0) out += text.substr(at, end - at) + "\n";
    at = end + 1;
  }
  return out;
}

// What an app says goes into a question of the engine: its own name, or that of a file.
std::wstring Said(const std::wstring& words, bool hebrew, size_t most) {
  std::wstring shown;
  for (wchar_t c : words) {
    if (c >= L' ' && !(c >= 0x200E && c <= 0x200F) && !(c >= 0x2028 && c <= 0x202E) && !(c >= 0x2066 && c <= 0x2069) && shown.size() < most) shown += c;
  }
  // (Windows shows the newer signs for the direction, U+2068, as boxes here.)
  const wchar_t* side = hebrew ? L"\u200F" : L"\u200E";
  return side + (L"\"" + (shown.empty() ? Wide(g_app) : shown)) + L"\"" + side;
}

// Shows a question over the window of the app and waits: 0 for yes, EPERM for no, or that nobody answered.
int64_t AskPerson(CrashNote* q) {
  {
    Lock window(&g_lock);
    q->owner = g_window;
  }
  if (!q->owner) return -6;  // ENXIO
  q->answer = 0;
  HANDLE thread = CreateThread(nullptr, 1 << 20, Ask, q, 0, nullptr);
  if (!thread) return -kENOMEM;
  WaitForSingleObject(thread, INFINITE);
  CloseHandle(thread);
  return q->answer == IDYES ? 0 : q->answer == IDNO ? -kEPERM : -kEAGAIN;
}

// An app wants to change files that it did not make (Library.java).  As on a phone the person is asked each time.
int64_t AgreeFiles(const std::string& what, bool on, bool hebrew, const std::string& label, const std::string& lines) {
  std::vector<std::string> paths;
  for (size_t at = 0; at < lines.size();) {
    const size_t end = std::min(lines.find('\n', at), lines.size());
    if (end > at) paths.push_back(lines.substr(at, end - at));
    at = end + 1;
  }
  std::vector<std::wstring> places;
  if (paths.size() > 2000 || !SharedPlaces(paths, &places)) return -kEACCES;
  static SRWLOCK one = SRWLOCK_INIT;  // question at a time
  Lock lock(&one);
  const std::wstring app = Said(Wide(label), hebrew, 60), n = std::to_wstring(places.size());
  const std::wstring items = places.size() == 1 ? (hebrew ? L"קובץ אחד" : L"one file") : n + (hebrew ? L" קבצים" : L" files");
  CrashNote q;
  q.title = hebrew ? L"הרשאה" : L"Permission";
  q.yes = hebrew ? L"אישור" : L"Allow";
  q.no = hebrew ? L"לא" : L"Don't allow";
  if (what == "delete") {
    q.words = hebrew ? L"לאפשר לאפליקציה " + app + L" למחוק " + items + L"? אי אפשר לבטל מחיקה." : L"Let " + app + L" delete " + items + L"? This cannot be undone.";
    q.yes = hebrew ? L"מחיקה" : L"Delete";
    q.first = IDNO;
  } else if (what == "trash") {
    q.words = on ? hebrew ? L"לאפשר לאפליקציה " + app + L" להעביר " + items + L" לאשפה?" : L"Let " + app + L" move " + items + L" to the trash?"
                 : hebrew ? L"לאפשר לאפליקציה " + app + L" להוציא " + items + L" מהאשפה?" : L"Let " + app + L" restore " + items + L" from the trash?";
  } else if (what == "write" || what == "favorite") {
    q.words = hebrew ? L"לאפשר לאפליקציה " + app + L" לשנות " + items + L"?" : L"Let " + app + L" change " + items + L"?";
  } else {
    return -kEINVAL;
  }
  q.words += L"\n\n" + Wide(g_app);
  for (size_t i = 0; i < places.size() && i < 5; i++) q.words += L"\n" + Said(places[i].substr(places[i].find_last_of(L'\\') + 1), hebrew, 60);
  if (places.size() > 5) q.words += L"\n\u2026";
  if (const int64_t e = AskPerson(&q)) return e;
  if (what == "favorite") return 0;  // (nothing in the file)
  if (what != "delete") {
    ShareAgreed(places);
    return 0;
  }
  // What the person agreed to is done here, and is no leave to change them.
  int64_t result = 0;
  for (const std::wstring& place : places) {
    if (!DeleteFileW(place.c_str())) {
      Log("%ls is not deleted: error %lu", place.c_str(), GetLastError());
      result = -kEIO;
    }
  }
  return result;
}

// An app wants a folder of the shared storage, with all that is and will be in it (Pick.java).
int64_t AgreeFolder(bool hebrew, const std::string& label, const std::string& path) {
  std::wstring below;
  if (!SharedFolder(path, &below)) return -kEACCES;
  static SRWLOCK one = SRWLOCK_INIT;
  Lock lock(&one);
  const std::wstring app = Said(Wide(label), hebrew, 60), where = Said(below, hebrew, 200);
  CrashNote q;
  q.title = hebrew ? L"הרשאה" : L"Permission";
  q.words = hebrew ? L"לתת לאפליקציה " + app + L" לקרוא, לשנות ולמחוק את כל מה שיש בתיקייה " + where + L" של המכשיר?"
                   : L"Let " + app + L" read, change and delete everything in this device's folder " + where + L"?";
  q.words += L"\n\n" + Wide(g_app);
  q.yes = hebrew ? L"שימוש בתיקייה" : L"Use this folder";
  q.no = hebrew ? L"לא" : L"Don't allow";
  if (const int64_t e = AskPerson(&q)) return e;
  return Replace("/data/system/folders/" + g_app, ShareFolder(below)) ? 0 : -kEIO;
}

// What the person allowed the app, and it wants no more: the next time it asks again.
int64_t GiveUp(const std::string& name) {
  const std::string path = "/data/system/permissions/" + g_app, before = TextOf(path);
  const std::string line = name + "=true\n";
  if (name != "admin" || ("\n" + before).find("\n" + line) == std::string::npos) return -kEINVAL;
  return Replace(path, Without(before, name + "=")) ? 0 : -kEIO;
}

// An app that the person made an admin of the device locks the computer.
int64_t LockComputer() {
  if (("\n" + TextOf("/data/system/permissions/" + g_app)).find("\nadmin=true\n") == std::string::npos) return -kEPERM;
  Log("%s locks the computer", g_app.c_str());
  // (A test has more to do in this session of Windows, and only wants to know: a file for it gets a line.)
  wchar_t test[MAX_PATH];
  const DWORD length = GetEnvironmentVariableW(L"ANDROID_RUN_LOCK", test, MAX_PATH);
  if (length != 0 && length < MAX_PATH) {
    const HANDLE h = CreateFileW(test, FILE_APPEND_DATA, FILE_SHARE_READ, nullptr, OPEN_ALWAYS, 0, nullptr);
    if (h == INVALID_HANDLE_VALUE) return -kEIO;
    const std::string line = g_app + "\n";
    DWORD n = 0;
    const bool good = WriteFile(h, line.data(), static_cast<DWORD>(line.size()), &n, nullptr);
    CloseHandle(h);
    return good ? 0 : -kEIO;
  }
  if (LockWorkStation()) return 0;
  Log("LockWorkStation: error %lu", GetLastError());
  return -kEIO;
}

int64_t Allow(const std::string& name, bool hebrew, const std::string& label) {
  const Group* group = std::find_if(std::begin(kGroups), std::end(kGroups), [&](const Group& g) { return name == g.name; });
  if (group == std::end(kGroups)) return -kEINVAL;
  static SRWLOCK one = SRWLOCK_INIT;  // question at a time
  static std::map<std::string, int> open;  // questions that got no answer
  Lock lock(&one);
  const std::string path = "/data/system/permissions/" + g_app;
  const std::string before = TextOf(path);
  const auto said = [&](const std::string& line) { return ("\n" + before).find("\n" + line + "\n") != std::string::npos; };
  if (said(name + "=true")) return 0;
  if (said(name + ".closed=true") || open[name] >= 3) return -kEPERM;
  CrashNote q;
  // The app says its own name, and so the name of its package is there too.
  const std::wstring shown = Said(Wide(label), hebrew, 60);
  q.title = hebrew ? L"הרשאה" : L"Permission";
  q.words = hebrew ? L"לאפשר לאפליקציה " + shown + L" " + group->hebrew + L"?" : L"Allow " + shown + L" to " + group->english + L"?";
  q.words += L"\n\n" + Wide(g_app);
  q.yes = hebrew ? L"אישור" : L"Allow";
  q.no = hebrew ? L"לא" : L"Don't allow";
  const int64_t answer = AskPerson(&q);
  if (answer == -kEAGAIN) open[name]++;
  if (answer != 0 && answer != -kEPERM) return answer;
  // The person said no twice: as on a phone, the app cannot ask any more, only the settings can.
  const bool yes = answer == 0, closed = !yes && said(name + "=false");
  const std::string text = Without(Without(TextOf(path), name + "="), name + ".closed=") + name + (yes ? "=true\n" : "=false\n") +
                           (closed ? name + ".closed=true\n" : "");
  if (!Replace(path, text)) return -kEIO;
  return yes ? 0 : -kEPERM;
}

// (Store.java has the form of the file.)
int64_t Write(const std::string& table, const std::string& name, const std::string& value) {
  static SRWLOCK one = SRWLOCK_INIT;
  Lock lock(&one);
  const std::string line = table + "\t" + name + "\t", path = "/data/system/settings.txt";
  return Replace(path, Without(TextOf(path), line) + (value.empty() ? "" : line + value + "\n")) ? 0 : -kEIO;
}

// The volume and the ringer.
int64_t ChangeSetting(const std::string& table, const std::string& name, const std::string& value) {
  const bool sound = table == "system" && (name.compare(0, 14, "engine_volume_") == 0 || name.compare(0, 12, "engine_mute_") == 0);
  const bool good = name.size() < 40 && value.size() < 10 &&
                    std::all_of(value.begin(), value.end(), [](char c) { return c >= '0' && c <= '9'; }) &&
                    name.find_first_not_of("abcdefghijklmnopqrstuvwxyz_0123456789") == std::string::npos;
  if (!good || (!sound && !(table == "global" && name == "mode_ringer"))) return -kEPERM;
  return Write(table, name, value);
}

// The app of this box wants to be the one that opens links (Roles.java).  After three times without a yes it is not asked any more
// until the app is opened anew.
int64_t BecomeBrowser(bool hebrew, const std::string& label) {
  static SRWLOCK one = SRWLOCK_INIT;  // question at a time
  static int refused = 0;
  Lock lock(&one);
  if (refused >= 3) return -kEPERM;
  const std::wstring shown = Said(Wide(label), hebrew, 60);
  CrashNote q;
  q.title = hebrew ? L"דפדפן ברירת מחדל" : L"Default browser";
  q.words = hebrew ? L"לפתוח קישורים מהאינטרנט תמיד באפליקציה " + shown + L"?" : L"Always open web links in " + shown + L"?";
  q.words += L"\n\n" + Wide(g_app);
  q.yes = hebrew ? L"אישור" : L"Allow";
  q.no = hebrew ? L"לא" : L"Don't allow";
  if (const int64_t answer = AskPerson(&q)) {
    refused++;
    return answer;
  }
  return Write("global", "engine_links", g_app);
}

// The value of a setting, as Uri.encode() of Android writes it.
std::string Encoded(const std::string& value) {
  std::string out;
  for (const char c : value) {
    if (c == ' ') out += "%20";
    else if (c == '/') out += "%2F";
    else if (c == '$') out += "%24";
    else out += c;  // (names of apps and of their parts have nothing else)
  }
  return out;
}

// The app of this box has a button for the quick panel of the home screen, and wants it there (Tiles.java).
int64_t AddTile(bool hebrew, const std::string& label, const std::string& part) {
  static SRWLOCK one = SRWLOCK_INIT;  // question at a time
  static int refused = 0;
  Lock lock(&one);
  const auto good = [](char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '$'; };
  if (part.empty() || part.size() > 300 || !std::all_of(part.begin(), part.end(), good)) return -kEINVAL;
  std::string all = StoredValue("global", "engine_tiles");
  const std::string name = g_app + "/" + part;
  if ((" " + all + " ").find(" " + name + " ") != std::string::npos) return 0;
  if (refused >= 3) return -kEPERM;
  const std::wstring shown = Said(Wide(label), hebrew, 60);
  CrashNote q;
  q.title = hebrew ? L"כפתור בלוח המהיר" : L"Button in the quick panel";
  q.words = hebrew ? L"להוסיף ללוח שלמעלה את הכפתור " + shown + L"?" : L"Add the button " + shown + L" to the panel at the top?";
  q.words += L"\n\n" + Wide(g_app);
  q.yes = hebrew ? L"הוספה" : L"Add";
  q.no = hebrew ? L"לא" : L"Don't add";
  if (const int64_t answer = AskPerson(&q)) {
    refused++;
    return answer;
  }
  all = StoredValue("global", "engine_tiles");  // (the person may have changed it meanwhile)
  return Write("global", "engine_tiles", Encoded(all.empty() ? name : all + " " + name));
}

}  // namespace

// The process outside answers whoever is in the box, and that may be bad code: only for the
// app of this box, and only what the person sees or what any app may do.
void ShellTellsBlocked(const std::string& what) {
  if (Boxed()) {
    AskOutside({"blocked", what});
    return;
  }
  struct Kind {
    const char* name;
    const wchar_t *key, *hebrew, *english, *page;
  };
  static constexpr Kind kKinds[] = {
      {"webcam", L"webcam", L"המצלמה כבויה בהגדרות Windows", L"The camera is off in Windows' settings", L"ms-settings:privacy-webcam"},
      {"microphone", L"microphone", L"המיקרופון כבוי בהגדרות Windows", L"The microphone is off in Windows' settings", L"ms-settings:privacy-microphone"},
      {"location", L"location", L"המיקום כבוי בהגדרות Windows", L"Location is off in Windows' settings", L"ms-settings:privacy-location"},
  };
  const Kind* kind = std::find_if(std::begin(kKinds), std::end(kKinds), [&](const Kind& k) { return what == k.name; });
  if (kind == std::end(kKinds) || allowed(kind->key)) return;
  static std::atomic<bool> told[std::size(kKinds)];
  if (told[kind - kKinds].exchange(true)) return;  // once is enough, and apps try again and again
  HANDLE thread = CreateThread(nullptr, 1 << 20, [](void* arg) -> DWORD {
    const Kind* k = static_cast<const Kind*>(arg);
    const bool hebrew = PRIMARYLANGID(GetUserDefaultUILanguage()) == LANG_HEBREW;
    CrashNote q;
    q.title = hebrew ? L"הרשאה" : L"Permission";
    q.words = hebrew ? k->hebrew : k->english;
    q.words += hebrew ? L"\n\nכדי שאפליקציות יוכלו להשתמש בזה, צריך להפעיל שם את הגישה לאפליקציות של שולחן העבודה."
                      : L"\n\nApps can use it once desktop apps have access there.";
    q.yes = hebrew ? L"פתיחת ההגדרות" : L"Open settings";
    q.no = hebrew ? L"לא עכשיו" : L"Not now";
    q.answer = 0;
    {
      Lock window(&g_lock);
      q.owner = g_window;
    }
    Ask(&q);
    if (q.answer == IDYES) ShellExecuteW(nullptr, nullptr, k->page, nullptr, nullptr, SW_SHOWNORMAL);
    return 0;
  }, const_cast<Kind*>(kind), 0, nullptr);
  if (thread) CloseHandle(thread);
}

int64_t ShellAnswers(const std::vector<std::string>& words, std::string* answer) {
  const std::string& what = words[0];
  if (what == "blocked" && words.size() == 2) {
    ShellTellsBlocked(words[1]);
    return 0;
  }
  if ((what == "own" || what == "name") && words.size() >= 2) {
    if (words[1] != g_app) return -kEPERM;
    static SRWLOCK once = SRWLOCK_INIT;
    Lock lock(&once);
    static bool open = false;
    const int64_t result = open || what == "name" ? 0 : OwnApp(words);
    if (result != 0) return result;
    if (!open) LoadPicked();
    open = true;
    *answer = PickedLines(nullptr);
    return 0;
  }
  if (what == "user" && words.size() == 2) {
    const int64_t user = UserOfApp(words[1], g_app);
    *answer = std::to_string(user);
    return user < 0 ? user : 0;
  }
  if (what == "accounts" && words.size() == 1) {
    *answer = HasAccounts() ? "1" : "0";
    return 0;
  }
  if (what == "over" && words.size() == 2) {
    *answer = PlaceOver(g_app, words[1]) ? "1" : "0";
    return 0;
  }
  if (what == "phone" && words.size() == 1) {
    *answer = OpenPhone(g_app);
    return answer->empty() ? -kECONNREFUSED : 0;
  }
  if (what == "window" && words.size() == 2) {
    const HWND window = reinterpret_cast<HWND>(strtoull(words[1].c_str(), nullptr, 10));
    if (!OfBox(window)) return -kEPERM;
    ShellWindow(window);
    return 0;
  }
  if (what == "tray" && words.size() == 3 && words[2].size() == sizeof(NOTIFYICONDATAW)) {
    NOTIFYICONDATAW data;
    memcpy(&data, words[2].data(), sizeof data);
    data.cbSize = sizeof data;
    data.uFlags &= ~static_cast<UINT>(NIF_GUID);
    return OfBox(data.hWnd) && data.uID == 1 && Shell_NotifyIconW(static_cast<DWORD>(strtoul(words[1].c_str(), nullptr, 10)), &data);
  }
  if (what == "tell" && words.size() >= 4 && words.size() < 64) {
    return MessageShow(ShellShown(), g_app, atoi(words[1].c_str()), {words.begin() + 2, words.end()});
  }
  if (what == "told" && words.size() == 2) {
    MessageGone(atoi(words[1].c_str()));
    return 0;
  }
  if (what == "picture" && words.size() == 2) {  // (as on a phone, only the app in front may see what was copied)
    const HWND window = ShellShown();
    if (!window || GetForegroundWindow() != window) return -kEPERM;
    return ReadPicture(strtoul(words[1].c_str(), nullptr, 10), answer);
  }
  if (what == "text" && words.size() == 1) {
    const HWND window = ShellShown();
    if (!window || GetForegroundWindow() != window) return -kEPERM;
    if (!OpenIt(nullptr)) return -11;
    const bool given = ReadText(answer);
    CloseClipboard();
    return given ? 0 : -kEIO;
  }
  if (what == "allows") {
    *answer = WindowsAllows();
    return 0;
  }
  if (what == "due" && words.size() == 1) return PlanWakes();
  if (what == "waiting" && words.size() == 2) return TakeIntent(words[1], answer);
  if (what == "agree" && words.size() == 6) return AgreeFiles(words[1], words[2] == "1", words[3] == "iw", words[4], words[5]);
  if (what == "folder" && words.size() == 4) return AgreeFolder(words[1] == "iw", words[2], words[3]);
  if (what == "dark") return WindowsIsDark();
  if (what == "who" || what == "verify" || what == "verified" || what == "unverify") return Verify(words, answer);
  if (what == "printer" || what == "page" || what == "printed") return PrintAsks(g_app, words, answer);
  if (what == "place" && words.size() == 1) return WherePlace(answer);
  if (what == "certificate" && words.size() == 5) return AskCertificate(words, answer);
  if (what == "proxy" && words.size() == 2) return ProxyIs(words[1], answer);
  if (what == "proxyfor" && words.size() == 3) return ProxyFor(words[1], words[2], answer);
  if (what == "keys" && words.size() == 2) return KeeperAnswers(g_app, words[1], answer);
  if (what == "seal" || what == "unseal") return words.size() == 3 && words[1] == g_app ? Seal(words, answer) : -kEPERM;
  if (what == "located" && words.size() == 1) {
    *answer = PlaceIsOn() ? "1" : "0";
    return 0;
  }
  if (what == "drop" && words.size() == 1) return TakeDrop(answer, true);
  if (what == "copied" && words.size() == 1) return TakeCopied(answer, true);
  if (what == "pick" && words.size() == 4) {
    std::string paths;
    const int64_t result = PickFiles(words, &paths);
    *answer = PickedLines(&paths);
    return result;
  }
  if (what == "giveup" && words.size() == 2) return GiveUp(words[1]);
  if (what == "lock" && words.size() == 1) return LockComputer();
  if (what == "allow" && words.size() == 4) return Allow(words[1], words[2] == "iw", words[3]);
  if (what == "browser" && words.size() == 3) return BecomeBrowser(words[1] == "iw", words[2]);
  if (what == "tile" && words.size() == 4) return AddTile(words[1] == "iw", words[2], words[3]);
  if (what == "setting" && words.size() == 4) return ChangeSetting(words[1], words[2], words[3]);
  if (what == "crashed" && words.size() == 3) {
    AskToOpenAgain(g_app, words[1], words[2]);
    return 0;
  }
  if (what == "app" || what == "again") {
    // No option of the engine but the intent, and no file: those the person opens.
    if (words.size() < 2 || words.size() > 3 || words[1].find_first_of("/\\: ") != std::string::npos || words[1][0] == '-') return -kEINVAL;
    if (words.size() == 3 && words[2].compare(0, 9, "--intent=") != 0) return -kEINVAL;
    if (what == "again" && words[1] != g_app) return -kEPERM;
  }
  return Outside(words);
}

FileRef NewShell() { return std::make_shared<Shell>(); }
