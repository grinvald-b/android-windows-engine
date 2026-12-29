// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Whether the person is who they should be, for framework/java/engine/Who.java: /dev/engine/shell
// passes on what it asks.  Windows Hello shows its own window and looks at a finger, a face or a
// PIN; the engine and the app hear only yes or no.  An app in a box does not ask Windows: the
// process outside does, says in that window which app wants it, and does so only while the person
// has that app in front.
//
// ANDROID_RUN_WHO names a file that takes the place of Windows, for tests: three numbers, which
// are what WhoKnows() says and what the person then answers (UserConsentVerificationResult).
#include "ask_windows.h"

#include <stdio.h>

#include <bcrypt.h>
#include <wtsapi32.h>

#include <algorithm>
#include <map>
#include <memory>
#include <set>

namespace {

constexpr IID kVerifiers = {0xaf4f3f91, 0x564c, 0x4ddc, {0xb8, 0xb5, 0x97, 0x34, 0x47, 0x62, 0x7c, 0x65}};
constexpr IID kOfWindow = {0x39e050c3, 0x4e74, 0x441a, {0x8d, 0xc0, 0xb8, 0x11, 0x04, 0xdf, 0x94, 0x9c}};
constexpr IID kAnswer = {0xfd596ffd, 0x2318, 0x558f, {0x9d, 0xbe, 0xd2, 0x1d, 0xf4, 0x37, 0x64, 0xa5}};  // IAsyncOperation of the result
constexpr wchar_t kVerifier[] = L"Windows.Security.Credentials.UI.UserConsentVerifier";

struct Verifiers : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE CheckAvailabilityAsync(NumberLater** operation) = 0;
  virtual HRESULT STDMETHODCALLTYPE RequestVerificationAsync(HSTRING message, NumberLater** operation) = 0;
};
struct OfWindow : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE RequestVerificationForWindowAsync(HWND window, HSTRING message, REFIID kind, void** operation) = 0;
};

std::wstring Wide(const std::string& s) {
  std::wstring w(MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0), 0);
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), static_cast<int>(w.size()));
  return w;
}

// UserConsentVerifierAvailability and UserConsentVerificationResult
enum : int32_t { kThere = 0, kNoDevice = 1, kBusy = 4 };
enum : int32_t { kCanceled = 6 };

SRWLOCK g_lock = SRWLOCK_INIT;
bool g_asks = false;  // the window of Windows is open
int32_t g_said = -1;  // what came of the last one
uint64_t g_for;       // the use of a key that it is for (keeper.cc), or 0
int g_shows;          // what the person shows with it: 1 for the code, 2 for the body
std::map<int, ULONGLONG> g_when;         // when the person showed it
std::map<uint64_t, int> g_allowed;       // uses of keys, and what the person showed for them
std::atomic<bool> g_stop = false;

// For tests, a file says it all: what Windows answers, the parts of the body, what the person does, and the fingers.
bool Told(int* there, int* kinds, int* answer, std::set<int>* fingers = nullptr) {
  wchar_t path[MAX_PATH];
  const DWORD length = GetEnvironmentVariableW(L"ANDROID_RUN_WHO", path, MAX_PATH);
  if (length == 0 || length >= MAX_PATH) return false;
  char text[64] = "";
  DWORD n = 0;
  const HANDLE h = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr, OPEN_EXISTING, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) return false;
  if (!ReadFile(h, text, sizeof text - 1, &n, nullptr)) n = 0;
  CloseHandle(h);
  int at = 0;
  if (sscanf(text, "%d %d %d%n", there, kinds, answer, &at) != 3) return false;
  for (int finger, more; fingers && sscanf(text + at, "%d%n", &finger, &more) == 1; at += more) fingers->insert(finger);
  return true;
}

struct Identity {  // WINBIO_IDENTITY
  ULONG type, size;
  UCHAR sid[SECURITY_MAX_SID_SIZE];
};

template <typename T>
T From(HMODULE library, const char* name) { return reinterpret_cast<T>(reinterpret_cast<void*>(GetProcAddress(library, name))); }

// Which fingers of this person Windows knows.  False if it does not say.
bool Fingers(HMODULE library, Identity* who, std::set<int>* fingers) {
  constexpr ULONG kFinger = 8, kSystemPool = 1;
  constexpr size_t kUnit = 5 * 4 + 5 * 512 + 8;  // WINBIO_UNIT_SCHEMA, which begins with the number of the unit
  const auto units = From<HRESULT(WINAPI*)(ULONG, UCHAR**, SIZE_T*)>(library, "WinBioEnumBiometricUnits");
  const auto open = From<HRESULT(WINAPI*)(ULONG, ULONG, ULONG, ULONG*, SIZE_T, GUID*, ULONG*)>(library, "WinBioOpenSession");
  const auto enrolled = From<HRESULT(WINAPI*)(ULONG, ULONG, Identity*, UCHAR**, SIZE_T*)>(library, "WinBioEnumEnrollments");
  const auto close = From<HRESULT(WINAPI*)(ULONG)>(library, "WinBioCloseSession");
  const auto release = From<HRESULT(WINAPI*)(void*)>(library, "WinBioFree");
  if (!units || !open || !enrolled || !close || !release) return false;
  UCHAR* all = nullptr;
  SIZE_T count = 0;
  ULONG session = 0;
  if (FAILED(units(kFinger, &all, &count))) return false;
  bool said = count != 0 && SUCCEEDED(open(kFinger, kSystemPool, 0, nullptr, 0, nullptr, &session));
  for (SIZE_T i = 0; said && i < count; i++) {
    ULONG unit;
    memcpy(&unit, all + i * kUnit, sizeof unit);
    UCHAR* parts = nullptr;
    SIZE_T n = 0;
    const HRESULT hr = enrolled(session, unit, who, &parts, &n);
    constexpr HRESULT kNoneThere = static_cast<HRESULT>(0x80098003);  // WINBIO_E_UNKNOWN_ID
    said = SUCCEEDED(hr) || hr == kNoneThere;
    for (SIZE_T k = 0; SUCCEEDED(hr) && k < n; k++) fingers->insert(parts[k]);
    if (parts) release(parts);
  }
  if (session) close(session);
  if (all) release(all);
  return said;
}

// Which parts of the body Windows knows of this person: 8 for a finger, 2 for the face, 16 for the eyes.
// *said: 0 if it does not say; 1 if it does not say which fingers.
ULONG Kinds(std::set<int>* fingers, int* said) {
  *said = 0;
  using Enrolled = HRESULT(WINAPI*)(Identity*, ULONG*);
  const HMODULE library = LoadLibraryExW(L"winbio.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
  if (!library) return 0;
  ULONG kinds = 0;
  HANDLE token = nullptr;
  if (const auto enrolled = reinterpret_cast<Enrolled>(reinterpret_cast<void*>(GetProcAddress(library, "WinBioGetEnrolledFactors")));
      enrolled && OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) {
    alignas(TOKEN_USER) char room[sizeof(TOKEN_USER) + SECURITY_MAX_SID_SIZE];
    DWORD size = 0;
    Identity who = {3, 0, {}};  // WINBIO_ID_TYPE_SID
    if (GetTokenInformation(token, TokenUser, room, sizeof room, &size)) {
      const PSID sid = reinterpret_cast<TOKEN_USER*>(room)->User.Sid;
      who.size = GetLengthSid(sid);
      if (!CopySid(sizeof who.sid, who.sid, sid) || FAILED(enrolled(&who, &kinds))) kinds = 0;
      else *said = (kinds & 8) == 0 || Fingers(library, &who, fingers) ? 2 : 1;
    }
    CloseHandle(token);
  }
  FreeLibrary(library);
  return kinds;
}

DWORD WINAPI Look(void* result) {
  const HRESULT good = RoInitialize(RO_INIT_MULTITHREADED);
  int32_t there = kNoDevice;
  {
    const Name name(kVerifier);
    Held<Verifiers> all;
    Held<NumberLater> asks;
    HRESULT hr = RoGetActivationFactory(name.text, kVerifiers, reinterpret_cast<void**>(&all.one));
    if (SUCCEEDED(hr)) hr = all->CheckAvailabilityAsync(&asks.one);
    if (SUCCEEDED(hr)) hr = Finish(asks.one, 5'000);
    if (SUCCEEDED(hr)) hr = asks->GetResults(&there);
    if (FAILED(hr)) {
      Log("Windows does not say whether it can recognize the person: %lx", static_cast<unsigned long>(hr));
      there = kNoDevice;
    }
  }
  if (SUCCEEDED(good)) RoUninitialize();
  *static_cast<int32_t*>(result) = there;
  return 0;
}

// The window of the app, once the person has it in front.
HWND Front() {
  for (int i = 0; i < 60 && !g_stop; i++, Sleep(50)) {
    const HWND window = ShellShown();
    if (window && GetForegroundWindow() == window) return window;
  }
  return nullptr;
}

LRESULT CALLBACK Locks(HWND window, UINT message, WPARAM w, LPARAM l);

int32_t Ask(const std::wstring& words) {
  const HWND app = Front();
  if (!app) {
    Log("Windows Hello is not shown: the person does not have the app in front");
    return kCanceled;
  }
  // Windows wants a window of this process, and the one of an app in a box is of another.
  RECT r = {};
  GetWindowRect(app, &r);
  const HWND own = CreateWindowExW(WS_EX_TOOLWINDOW, L"STATIC", L"", WS_POPUP | WS_VISIBLE, (r.left + r.right) / 2, (r.top + r.bottom) / 2, 1, 1,
                                   nullptr, nullptr, nullptr, nullptr);
  if (!own) return kNoDevice;
  SetForegroundWindow(own);
  SetWindowLongPtrW(own, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(Locks));
  WTSRegisterSessionNotification(own, NOTIFY_FOR_THIS_SESSION);
  const Name name(kVerifier), message(words.c_str());
  Held<OfWindow> all;
  Held<NumberLater> asks;
  int32_t said = kNoDevice;
  HRESULT hr = RoGetActivationFactory(name.text, kOfWindow, reinterpret_cast<void**>(&all.one));
  if (SUCCEEDED(hr)) hr = all->RequestVerificationForWindowAsync(own, message.text, kAnswer, reinterpret_cast<void**>(&asks.one));
  if (SUCCEEDED(hr)) hr = Finish(asks.one, 300'000, &g_stop);
  if (SUCCEEDED(hr)) hr = asks->GetResults(&said);
  if (hr == HRESULT_FROM_WIN32(WAIT_TIMEOUT)) {
    said = kCanceled;
  } else if (FAILED(hr)) {
    Log("Windows Hello did not work: %lx", static_cast<unsigned long>(hr));
    said = kNoDevice;
  }
  WTSUnRegisterSessionNotification(own);
  DestroyWindow(own);
  SetForegroundWindow(app);
  return said;
}

DWORD WINAPI AskThread(void* arg) {
  const std::unique_ptr<std::wstring> words(static_cast<std::wstring*>(arg));
  int there, kinds, said;
  if (Told(&there, &kinds, &said)) {
    for (int i = 0; i < 14 && !g_stop; i++) Sleep(50);  // (a person is not faster)
    if (g_stop) said = kCanceled;
  } else {
    const HRESULT good = RoInitialize(RO_INIT_MULTITHREADED);
    said = Ask(*words);
    if (SUCCEEDED(good)) RoUninitialize();
  }
  Lock lock(&g_lock);
  constexpr int32_t kVerified = 0;
  if (said == kVerified && g_shows) g_when[g_shows] = GetTickCount64();
  if (said == kVerified && g_shows && g_for) g_allowed[g_for] = g_shows;
  g_said = said;
  g_asks = false;
  return 0;
}

// Android's numbers for the lock and for the body that a key can be made for.  The key is of no use any more when the
// lock was taken away, or when somebody taught the phone another finger.
struct Ids {
  uint64_t lock = 0, body = 0;
  std::set<std::string> parts;  // what the body was then: "k8" for a kind, "f3" for a finger
};

constexpr uint64_t kFirst = 0x456e67696e65;  // of the lock, as long as nothing changed
constexpr int kNotSet = 2;                   // UserConsentVerifierAvailability: the person has no PIN

// What was so the last time is in a file, which only processes outside of boxes write.
Ids Numbers(int there, ULONG kinds, const std::set<int>& fingers, int said) {
  constexpr char kFile[] = "/data/system/lock.txt";
  static SRWLOCK one = SRWLOCK_INIT;
  Lock lock(&one);
  const HANDLE turn = CreateMutexW(nullptr, FALSE, L"Local\\AndroidEngineLock");
  const DWORD waited = turn ? WaitForSingleObject(turn, 10'000) : WAIT_FAILED;
  const std::string before = TextOf(kFile);
  Ids ids = {kFirst, 0, {}};
  size_t at = 0;
  const auto word = [&] {
    const size_t end = std::min(before.find_first_of(" \n", at), before.size());
    const std::string found = before.substr(at, end - at);
    at = std::min(end + 1, before.size());
    return found;
  };
  if (!before.empty()) {
    ids.lock = strtoull(word().c_str(), nullptr, 16);
    ids.body = strtoull(word().c_str(), nullptr, 16);
    for (std::string part = word(); !part.empty(); part = word()) ids.parts.insert(part);
  }
  const auto another = [] {
    uint64_t n = 0;
    BCryptGenRandom(nullptr, reinterpret_cast<PUCHAR>(&n), sizeof n, BCRYPT_USE_SYSTEM_PREFERRED_RNG);
    return (n >> 1) | 1;
  };
  if (there == kNotSet) ids = {};
  if ((there == kThere || there == kBusy) && ids.lock == 0) ids.lock = another();
  if (there == kThere && said != 0) {
    std::set<std::string> now;
    for (ULONG bit = 1; bit <= kinds; bit <<= 1) if (kinds & bit) now.insert("k" + std::to_string(bit));
    for (const int finger : fingers) now.insert("f" + std::to_string(finger));
    if (said == 1) for (const std::string& part : ids.parts) if (part[0] == 'f') now.insert(part);
    const bool more = std::any_of(now.begin(), now.end(), [&](const std::string& part) { return !ids.parts.count(part); });
    // (What an older engine gave for this body, and which fingers those were it did not know.)
    if (now.empty()) ids.body = 0;
    else if (before.empty()) ids.body = kFirst << 8 | kinds;
    else if (more) ids.body = another();
    ids.parts = now;
  }
  char text[40];
  snprintf(text, sizeof text, "%llx %llx", static_cast<unsigned long long>(ids.lock), static_cast<unsigned long long>(ids.body));
  std::string after = text;
  for (const std::string& part : ids.parts) after += " " + part;
  after += "\n";
  if (after != before && !Replace(kFile, after)) Log("the numbers of the lock are not written");
  if (waited == WAIT_OBJECT_0 || waited == WAIT_ABANDONED) ReleaseMutex(turn);
  if (turn) CloseHandle(turn);
  return ids;
}

// What Windows knows of this person: whether it can ask them, the parts of the body, and the numbers for keys.
Ids Known(int* there, int* kinds) {
  int answer;
  std::set<int> told;
  if (Told(there, kinds, &answer, &told)) return Numbers(*there, static_cast<ULONG>(*kinds), told, 2);
  {
    static SRWLOCK once = SRWLOCK_INIT;
    static ULONGLONG when = 0;
    static int32_t known = kNoDevice;
    static ULONG parts = 0;
    static Ids numbers;
    Lock lock(&once);
    if (when == 0 || GetTickCount64() - when > 10'000) {
      // (A thread of its own: the one that asks may be of the app, and Windows leaves things in it.)
      const HANDLE thread = CreateThread(nullptr, 0, Look, &known, 0, nullptr);
      if (!thread) {
        *there = kBusy;
        *kinds = 0;
        return numbers;
      }
      WaitForSingleObject(thread, INFINITE);  // (Look() waits no longer than 5 s.)
      CloseHandle(thread);
      int said = 0;
      std::set<int> fingers;
      parts = known == kThere ? Kinds(&fingers, &said) : 0;
      numbers = Numbers(known, parts, fingers, said);
      when = GetTickCount64();
    }
    *there = known;
    *kinds = static_cast<int>(parts);
    return numbers;
  }
}

// The person locks the computer: nobody is there who could be asked.
LRESULT CALLBACK Locks(HWND window, UINT message, WPARAM w, LPARAM l) {
  if (message == WM_WTSSESSION_CHANGE && w == WTS_SESSION_LOCK) g_stop = true;
  return DefWindowProcW(window, message, w, l);
}

}  // namespace

std::string WhoKnows() {
  int there, kinds;
  const Ids ids = Known(&there, &kinds);
  const uint64_t lock = there == kThere || there == kBusy ? ids.lock : 0, body = there == kThere && kinds != 0 ? ids.body : 0;
  return std::to_string(there) + " " + std::to_string(kinds) + " " + std::to_string(lock) + " " + std::to_string(body);
}

void WhoIds(uint64_t* lock, uint64_t* body) {
  int there, kinds;
  const Ids ids = Known(&there, &kinds);
  *lock = ids.lock;
  *body = ids.body;
}

// `body`: the app wants the body and not only the code.  `use`: the use of a key that this is for, or 0.
// (Windows lets the person use the code instead of the body and does not say which it was.)
int64_t WhoAsk(const std::string& app, const std::string& title, bool body, uint64_t use) {
  int there, kinds;
  Known(&there, &kinds);
  Lock lock(&g_lock);
  if (g_asks) return -kEBUSY;
  g_shows = body && there == kThere && kinds != 0 ? 2 : 1;
  g_for = use;
  // The name of the app comes first and from here: the rest is what the app says.
  std::string words = app + "\n" + title.substr(0, 200);
  std::replace_if(words.begin() + app.size() + 1, words.end(), [](char c) { return static_cast<unsigned char>(c) < ' '; }, ' ');
  auto text = std::make_unique<std::wstring>(Wide(words));
  g_stop = false;
  g_said = -1;
  const HANDLE thread = CreateThread(nullptr, 0, AskThread, text.get(), 0, nullptr);
  if (!thread) return -kENOMEM;
  text.release();
  CloseHandle(thread);
  g_asks = true;
  return 0;
}

std::string WhoSaid() {
  Lock lock(&g_lock);
  return g_asks ? "-" : std::to_string(g_said);
}

void WhoStop() { g_stop = true; }

// For the keeper of keys: whether the person showed one of these for this use of a key, or in the last seconds.
bool WhoAllowed(uint64_t use, int kinds) {
  Lock lock(&g_lock);
  const auto found = g_allowed.find(use);
  return found != g_allowed.end() && (found->second & kinds) != 0;
}

void WhoUsed(uint64_t use) {
  Lock lock(&g_lock);
  g_allowed.erase(use);
}

bool WhoLately(int kinds, int64_t seconds) {
  Lock lock(&g_lock);
  const int64_t now = static_cast<int64_t>(GetTickCount64());
  return std::any_of(g_when.begin(), g_when.end(), [&](const auto& one) {
    return (one.first & kinds) != 0 && now - static_cast<int64_t>(one.second) <= seconds * 1000;
  });
}
