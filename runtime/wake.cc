// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What an app wants to do later goes on when it is closed, as on a phone: an alarm clock, a
// reminder, the mail of the last hour.  Nothing waits in the background for it.  Each app writes
// down when it wants to work again (Alarms.java), and Windows has one task, for the earliest of
// them all: it starts Android.exe --wake, which opens the apps whose time has come, without a window.
//
// An app that waited in the background when the computer was turned off, with a notification that says so, goes on when
// the person is there again: Windows opens Android.exe --wake then too, as long as there is such an app.  It is one of
// the programs that Windows shows as beginning with the computer, where the person can turn it off.
//
// An exact time is kept to the second.  The rest waits for others, and the longer the person did
// not use an app the longer: every app that is opened costs the processor some seconds.
#include <windows.h>
#include <taskschd.h>

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <algorithm>
#include <map>
#include <string>
#include <vector>

#include "engine.h"

namespace {

constexpr int64_t kNever = INT64_MAX, kSecond = 1000, kMinute = 60 * kSecond, kHour = 60 * kMinute, kDay = 24 * kHour;
constexpr int64_t kTogether = 5 * kMinute;  // what is not exact begins at the same minutes for all apps
constexpr int64_t kEarly = 8 * kSecond;      // an app needs some seconds to begin; then it waits for its exact time (Alarms.java)
constexpr int kMostAtOnce = 4;              // of those; the others are next
constexpr int kMostAnHour = 10;             // so often one app is opened for an exact time, as on a phone (WORKING_SET); alarm clocks always

int64_t Now() {  // as in Android: milliseconds since 1970
  FILETIME t;
  GetSystemTimePreciseAsFileTime(&t);
  return static_cast<int64_t>((static_cast<uint64_t>(t.dwHighDateTime) << 32 | t.dwLowDateTime) / 10000) - 11644473600000;
}

std::wstring Folder() { return HostRoot() + L"\\data\\system\\boxes\\"; }
std::wstring Notes() { return HostRoot() + L"\\data\\system\\wake.txt"; }

std::string ReadText(const std::wstring& path) {
  HANDLE h = CreateFileW(path.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr, OPEN_EXISTING,
                         FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
  if (h == INVALID_HANDLE_VALUE) return "";
  std::string text(262144, 0);
  DWORD n = 0;
  if (!ReadFile(h, text.data(), static_cast<DWORD>(text.size()), &n, nullptr)) n = 0;
  CloseHandle(h);
  text.resize(n);
  return text;
}

// (Store.java has the form of the file.)
std::string Setting(const std::string& table, const std::string& what) {
  const std::string text = "\n" + ReadText(HostRoot() + L"\\data\\system\\settings.txt"), name = "\n" + table + "\t" + what + "\t";
  const size_t at = text.find(name);
  return at == std::string::npos ? "" : text.substr(at + name.size(), text.find('\n', at + 1) - at - name.size());
}

// The apps that the person does not want to work while they are closed, each between two spaces.
// (SettingsActivity.java writes them.)
std::string Asleep() {
  std::string apps = Setting("global", "engine_asleep_apps");
  if (apps.empty()) return "";
  for (size_t i; (i = apps.find("%20")) != std::string::npos;) apps.replace(i, 3, " ");
  return " " + apps + " ";
}

}  // namespace

std::string StoredValue(const std::string& table, const std::string& what) {
  const std::string text = Setting(table, what);
  std::string out;
  for (size_t i = 0; i < text.size(); i++) {
    if (text[i] == '%' && i + 2 < text.size()) {
      out += static_cast<char>(strtol(text.substr(i + 1, 2).c_str(), nullptr, 16));
      i += 2;
    } else {
      out += text[i];
    }
  }
  return out;
}

bool IsKeyboard(const std::string& app) {
  return Setting("secure", "default_input_method").rfind(app + "%2F", 0) == 0;
}

bool FillsPasswords(const std::string& app) {
  return Setting("secure", "autofill_service").rfind(app + "%2F", 0) == 0;
}

// The person lets this app read the notifications of others: <app>/<class>, one after the other.  (Listeners.java)
bool ReadsNotices(const std::string& app) {
  return ("%3A" + Setting("secure", "enabled_notification_listeners")).find("%3A" + app + "%2F") != std::string::npos;
}

// Lines with a word and a number.  An app may have written them, so nothing is believed but that.
std::map<std::string, int64_t> ReadNumbers(const std::wstring& path) {
  std::map<std::string, int64_t> all;
  const std::string text = ReadText(path);
  for (size_t at = 0; at < text.size();) {
    size_t end = text.find('\n', at);
    if (end == std::string::npos) end = text.size();
    const std::string line = text.substr(at, end - at);
    const size_t space = line.find(' ');
    if (space != std::string::npos) all[line.substr(0, space)] = strtoll(line.c_str() + space + 1, nullptr, 10);
    at = end + 1;
  }
  return all;
}

bool WriteNumbers(const std::wstring& path, const std::map<std::string, int64_t>& all) {
  std::string text;
  for (const auto& one : all) text += one.first + " " + std::to_string(one.second) + "\n";
  const std::wstring part = path + L".new";
  HANDLE h = CreateFileW(part.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) return false;
  DWORD n = 0;
  const bool good = WriteFile(h, text.data(), static_cast<DWORD>(text.size()), &n, nullptr) && n == text.size() && FlushFileBuffers(h);
  CloseHandle(h);
  // (Others may read the old one at this very moment; they keep it.)
  if (good && MoveAs(part, path, MOVEFILE_WRITE_THROUGH)) return true;
  Log("a table of numbers is not written: error %lu", GetLastError());
  return false;
}

namespace {

struct Due {
  std::string app;
  int64_t exact, later;  // when it may work
  bool rings;            // the exact one is an alarm clock: the computer wakes up for it
  bool boots;            // it goes on when the person comes back to the computer
};

bool IsRunning(const std::string& app) {
  DWORD process;
  return WindowOfApp(app, &process) != nullptr;
}

// What all apps wait for.  `notes`: when each was opened for it the last time.
std::vector<Due> ReadAll(const std::map<std::string, int64_t>& notes, int64_t now) {
  std::vector<Due> all;
  const std::string asleep = Asleep();
  WIN32_FIND_DATAW d;
  HANDLE h = FindFirstFileW((Folder() + L"*").c_str(), &d);
  if (h == INVALID_HANDLE_VALUE) return all;
  do {
    if (!(d.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) || (d.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) || d.cFileName[0] == L'.') continue;
    std::string app;
    for (const wchar_t* c = d.cFileName; *c; c++) app += *c < 128 ? static_cast<char>(*c) : '?';
    if (app.find('?') != std::string::npos) continue;  // (packages have only letters of English)
    if (asleep.find(" " + app + " ") != std::string::npos) continue;
    std::map<std::string, int64_t> said = ReadNumbers(Folder() + d.cFileName + L"\\due.txt");
    const auto last = notes.find(app);
    const int64_t before = last == notes.end() ? 0 : std::min(last->second, now), used = std::min(said["used"], now);
    Due due = {app, kNever, kNever, false, said["boots"] == 1};
    // (An app that was opened for a time, and still waits for it, came to its end before: it is not tried every minute.)
    if (said["exact"] > before) {
      due.exact = std::max(said["exact"], before + kMinute);
      due.rings = said["rings"] == said["exact"];
      const auto hour = notes.find("hour:" + app), times = notes.find("times:" + app);
      if (!due.rings && hour != notes.end() && times != notes.end() && times->second >= kMostAnHour && hour->second <= now && now - hour->second < kHour) {
        due.exact = std::max(due.exact, hour->second + kHour);
      }
    } else if (said["exact"] > 0) {
      said["later"] = said["exact"];
    }
    if (said["later"] > 0) {
      const int64_t rest = now - used < kDay ? kHour : now - used < 7 * kDay ? 8 * kHour : kDay;
      due.later = (std::max(said["later"], before + rest) + kTogether - 1) / kTogether * kTogether;
    }
    // (Some libraries have an alarm in ten years, only to see whether it is still there.)
    if (std::min(due.exact, due.later) >= now + 366 * kDay) due.exact = due.later = kNever;
    if (due.exact != kNever || due.later != kNever || due.boots) all.push_back(due);
  } while (FindNextFileW(h, &d));
  FindClose(h);
  return all;
}

// ---------------------------------------------------------------- the task of Windows
std::wstring Escaped(const std::wstring& s) {
  std::wstring out;
  for (wchar_t c : s) {
    if (c == L'&') out += L"&amp;";
    else if (c == L'<') out += L"&lt;";
    else if (c == L'>') out += L"&gt;";
    else if (c == L'"') out += L"&quot;";
    else out += c;
  }
  return out;
}

struct Task {
  int64_t when;  // 0: there is nothing to wait for
  int64_t number, before;  // of this task, and of the last one
  bool rings;
  HRESULT result;
};

// What all names begin with.
std::wstring TaskName() {
  uint64_t hash = 14695981039346656037ull;  // of the folder: another copy of the engine is another phone
  for (wchar_t c : HostRoot()) hash = (hash ^ towlower(c)) * 1099511628211ull;
  wchar_t name[64];
  swprintf(name, 64, L"Android Engine %016llx", static_cast<unsigned long long>(hash));
  return name;
}

// The program that a person opens has no console.  It is next to this one, and knows the folder "root" next to it.
std::wstring Opener() {
  wchar_t own[32768];
  GetModuleFileNameW(nullptr, own, 32768);
  *(wcsrchr(own, L'\\') + 1) = 0;
  return own + std::wstring(L"Android.exe");
}

// Each time has a task of its own.  Windows may keep the trigger of a task that was changed as it ran, also when the task
// is deleted; a new task with that name then has no trigger that works.
std::wstring NameOf(int64_t number) { return TaskName() + L" " + std::to_wstring(number); }

HRESULT DeleteTask(ITaskFolder* folder, const std::wstring& name) {
  BSTR text = SysAllocString(name.c_str());
  const HRESULT r = folder->DeleteTask(text, 0);
  SysFreeString(text);
  return r == HRESULT_FROM_WIN32(ERROR_FILE_NOT_FOUND) ? S_OK : r;
}

// Deletes all tasks of this folder but one.  (Older versions of the engine had one without a number.)
HRESULT DeleteTasks(ITaskFolder* folder, const std::wstring& but, const std::wstring& before) {
  std::vector<std::wstring> names = {before};  // (Windows does not list a task whose trigger it did not take)
  IRegisteredTaskCollection* all = nullptr;
  HRESULT r = folder->GetTasks(TASK_ENUM_HIDDEN, &all);
  if (SUCCEEDED(r)) {
    LONG count = 0;
    r = all->get_Count(&count);
    for (LONG i = 1; i <= count; i++) {
      VARIANT index;
      VariantInit(&index);
      index.vt = VT_I4;
      index.lVal = i;
      IRegisteredTask* one = nullptr;
      BSTR name = nullptr;
      if (FAILED(all->get_Item(index, &one))) continue;  // (somebody else's, and gone since)
      if (SUCCEEDED(one->get_Name(&name)) && wcsncmp(name, TaskName().c_str(), TaskName().size()) == 0) names.push_back(name);
      SysFreeString(name);
      one->Release();
    }
    all->Release();
  }
  for (const std::wstring& name : names) {
    if (name == but) continue;
    const HRESULT e = DeleteTask(folder, name);
    if (SUCCEEDED(r)) r = e;
  }
  return r;
}

HRESULT SetTask(const Task& task) {
  ITaskService* service = nullptr;
  HRESULT r = CoCreateInstance(CLSID_TaskScheduler, nullptr, CLSCTX_INPROC_SERVER, IID_ITaskService, reinterpret_cast<void**>(&service));
  if (FAILED(r)) return r;
  VARIANT none;
  VariantInit(&none);
  ITaskFolder* folder = nullptr;
  BSTR top = SysAllocString(L"\\"), name = SysAllocString(NameOf(task.number).c_str());
  r = service->Connect(none, none, none, none);
  if (SUCCEEDED(r)) r = service->GetFolder(top, &folder);
  if (SUCCEEDED(r) && task.when == 0) {
    r = DeleteTasks(folder, L"", NameOf(task.before));
  } else if (SUCCEEDED(r)) {
    const uint64_t ticks = static_cast<uint64_t>(task.when + 11644473600000) * 10000;
    const FILETIME t = {static_cast<DWORD>(ticks), static_cast<DWORD>(ticks >> 32)};
    SYSTEMTIME s;
    FileTimeToSystemTime(&t, &s);
    wchar_t when[64];
    swprintf(when, 64, L"%04d-%02d-%02dT%02d:%02d:%02dZ", s.wYear, s.wMonth, s.wDay, s.wHour, s.wMinute, s.wSecond);
    const std::wstring program = Opener();
    // (Priority 5 is that of a program that the person opens; without it all of this would have the one of the background.)
    const std::wstring xml = L"<Task version=\"1.2\" xmlns=\"http://schemas.microsoft.com/windows/2004/02/mit/task\"><RegistrationInfo><Description>"
        L"Alarm clocks, reminders and mail of Android apps that are closed.</Description></RegistrationInfo><Triggers><TimeTrigger><StartBoundary>" +
        std::wstring(when) + L"</StartBoundary><Enabled>true</Enabled></TimeTrigger></Triggers><Principals><Principal id=\"Author\">"
        L"<LogonType>InteractiveToken</LogonType><RunLevel>LeastPrivilege</RunLevel></Principal></Principals><Settings>"
        L"<MultipleInstancesPolicy>Parallel</MultipleInstancesPolicy><DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>"
        L"<StopIfGoingOnBatteries>false</StopIfGoingOnBatteries><StartWhenAvailable>true</StartWhenAvailable><WakeToRun>" +
        (task.rings ? L"true" : L"false") + L"</WakeToRun><ExecutionTimeLimit>PT0S</ExecutionTimeLimit><Priority>5</Priority></Settings>"
        L"<Actions Context=\"Author\"><Exec><Command>" + Escaped(program) + L"</Command><Arguments>--wake</Arguments><WorkingDirectory>" +
        Escaped(program.substr(0, program.rfind(L'\\'))) + L"</WorkingDirectory></Exec></Actions></Task>";
    BSTR text = SysAllocString(xml.c_str());
    IRegisteredTask* made = nullptr;
    r = folder->RegisterTask(name, text, TASK_CREATE_OR_UPDATE, none, none, TASK_LOGON_INTERACTIVE_TOKEN, none, &made);
    if (made) made->Release();
    SysFreeString(text);
    if (r == S_OK) {  // (SCHED_S_SOME_TRIGGERS_FAILED is no error for Windows, and nothing would ever begin)
      // An old one that stays only looks what there is to do, and finds nothing.
      const HRESULT e = DeleteTasks(folder, name, NameOf(task.before));
      if (FAILED(e)) Log("an old task of Windows stays: 0x%08lx", static_cast<unsigned long>(e));
    } else {
      DeleteTask(folder, name);
    }
  }
  SysFreeString(top);
  SysFreeString(name);
  if (folder) folder->Release();
  service->Release();
  return r;
}

DWORD WINAPI SetTaskThread(void* data) {
  Task* task = static_cast<Task*>(data);
  task->result = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
  if (FAILED(task->result)) return 0;
  task->result = SetTask(*task);
  CoUninitialize();
  return 0;
}

// (A thread of its own: whoever asks may be a thread of the app, or have COM in another way.)
HRESULT SetTaskOf(int64_t when, bool rings, int64_t number, int64_t before) {
  Task task = {when, number, before, rings, E_FAIL};
  HANDLE thread = CreateThread(nullptr, 1 << 20, SetTaskThread, &task, 0, nullptr);
  if (!thread) return HRESULT_FROM_WIN32(GetLastError());
  WaitForSingleObject(thread, INFINITE);
  CloseHandle(thread);
  return task.result;
}

// The programs that begin with the computer, for this person.
constexpr wchar_t kBegins[] = L"Software\\Microsoft\\Windows\\CurrentVersion\\Run";

LSTATUS SetBegins(bool on) {
  const std::wstring name = TaskName(), line = L"\"" + Opener() + L"\" --wake";
  if (!on) {
    const LSTATUS e = RegDeleteKeyValueW(HKEY_CURRENT_USER, kBegins, name.c_str());
    return e == ERROR_FILE_NOT_FOUND ? ERROR_SUCCESS : e;
  }
  wchar_t now[32768];
  DWORD size = sizeof now;
  if (RegGetValueW(HKEY_CURRENT_USER, kBegins, name.c_str(), RRF_RT_REG_SZ, nullptr, now, &size) == ERROR_SUCCESS && line == now) return ERROR_SUCCESS;
  return RegSetKeyValueW(HKEY_CURRENT_USER, kBegins, name.c_str(), REG_SZ, line.c_str(), static_cast<DWORD>((line.size() + 1) * sizeof(wchar_t)));
}

// Is it the first time since the person came to the computer?  Windows forgets this key when they leave.  (How long the
// computer is on does not say it: when it is turned off, Windows usually keeps its core for the next time.)
bool FirstSinceLogon() {
  HKEY key;
  DWORD how = 0;
  const LSTATUS e = RegCreateKeyExW(HKEY_CURRENT_USER, (L"Volatile Environment\\" + TaskName()).c_str(), 0, nullptr, REG_OPTION_VOLATILE, KEY_READ, nullptr, &key, &how);
  if (e != ERROR_SUCCESS) {
    Log("whether the computer was off is not known: error %ld", static_cast<long>(e));
    return false;
  }
  RegCloseKey(key);
  return how == REG_CREATED_NEW_KEY;
}

class OneAtATime {
 public:
  OneAtATime() : mutex_(CreateMutexW(nullptr, FALSE, (L"Local\\" + TaskName()).c_str())) { WaitForSingleObject(mutex_, 60000); }
  ~OneAtATime() {
    ReleaseMutex(mutex_);
    CloseHandle(mutex_);
  }

 private:
  HANDLE mutex_;
};

// Sets the task for the earliest time.  Apps that are open and late do it themselves.
int64_t Plan(std::map<std::string, int64_t>* notes, int64_t now) {
  int64_t when = 0;
  bool rings = false, boots = false;
  for (const Due& due : ReadAll(*notes, now)) {
    boots |= due.boots;
    const int64_t exact = due.exact == kNever ? kNever : due.exact - kEarly, first = std::min(exact, due.later);
    if (first == kNever) continue;
    if (first <= now && IsRunning(due.app)) continue;
    if (when == 0 || first < when) {
      when = first;
      rings = due.rings && first == exact;
    }
  }
  if (when != 0) when = std::max(when, now + 3 * kSecond);  // (Windows takes a time that has passed for one that was missed, and waits minutes)
  if (const LSTATUS e = SetBegins(boots)) Log("Windows does not open the apps that wait when the computer starts: error %ld", static_cast<long>(e));
  auto& before = (*notes)["task"];
  auto& before_rings = (*notes)["rings"];
  if (when == before && rings == (before_rings != 0)) return 0;
  const int64_t number = Now();
  const HRESULT r = SetTaskOf(when, rings, number, (*notes)["number"]);
  if (r != S_OK) {
    Log("Windows does not take the time of what apps do later: 0x%08lx", static_cast<unsigned long>(r));
    return -kEIO;
  }
  before = when;
  before_rings = rings;
  (*notes)["number"] = number;
  if (g_verbose) Log("the next app is opened in %lld s", static_cast<long long>(when ? (when - now) / kSecond : -1));
  return WriteNumbers(Notes(), *notes) ? 0 : -kEIO;
}

}  // namespace

int64_t PlanWakes() {
  if (GetFileAttributesW(Opener().c_str()) == INVALID_FILE_ATTRIBUTES) return -kENOENT;  // (a test, without what a person has)
  OneAtATime one;
  std::map<std::string, int64_t> notes = ReadNumbers(Notes());
  return Plan(&notes, Now());
}

int ForgetWakes() {
  OneAtATime one;
  const int64_t before = ReadNumbers(Notes())["number"];
  DeleteFileW(Notes().c_str());
  if (const LSTATUS e = SetBegins(false)) Log("Android stays among the programs that begin with the computer: error %ld", static_cast<long>(e));
  const HRESULT r = SetTaskOf(0, false, 0, before);
  if (FAILED(r)) Log("the task of Windows stays: 0x%08lx", static_cast<unsigned long>(r));
  return FAILED(r);
}

int Wake() {
  OneAtATime one;
  std::map<std::string, int64_t> notes = ReadNumbers(Notes());
  const int64_t now = Now();
  notes.erase("task");  // (it has begun, and does not come again)
  std::vector<Due> all = ReadAll(notes, now);
  // First those that have a time.
  std::sort(all.begin(), all.end(), [](const Due& a, const Due& b) { return a.exact != b.exact ? a.exact < b.exact : a.later < b.later; });
  const bool first = FirstSinceLogon();
  int opened = 0;
  for (const Due& due : all) {
    const bool boots = first && due.boots;  // (all of them: nothing else would open them)
    const bool exact = due.exact <= now + kEarly + 2 * kSecond, later = due.later <= now + 2 * kSecond;
    if (!exact && !boots && (!later || opened >= kMostAtOnce) || IsRunning(due.app)) continue;
    if (!exact && opened > 0) Sleep(3000);  // (one after the other: the person may work on something)
    const int64_t r = OpenAppWithoutWindow(due.app, boots ? "--booted" : nullptr);
    Log("%s is opened %s: %lld", due.app.c_str(), boots ? "as it waited when the computer was turned off" : "for what it does later", static_cast<long long>(r));
    notes[due.app] = now;
    if (exact && !due.rings) {
      int64_t &hour = notes["hour:" + due.app], &times = notes["times:" + due.app];
      if (now - hour >= kHour || hour > now) hour = now, times = 0;
      times++;
    }
    opened++;
  }
  WriteNumbers(Notes(), notes);
  return Plan(&notes, Now()) == 0 ? 0 : 1;
}
