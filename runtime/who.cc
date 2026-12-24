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

#include <algorithm>
#include <memory>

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
std::atomic<bool> g_stop = false;

bool Told(int* there, int* kinds, int* answer) {
  wchar_t path[MAX_PATH];
  const DWORD length = GetEnvironmentVariableW(L"ANDROID_RUN_WHO", path, MAX_PATH);
  if (length == 0 || length >= MAX_PATH) return false;
  char text[64] = "";
  DWORD n = 0;
  const HANDLE h = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr, OPEN_EXISTING, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) return false;
  if (!ReadFile(h, text, sizeof text - 1, &n, nullptr)) n = 0;
  CloseHandle(h);
  return sscanf(text, "%d %d %d", there, kinds, answer) == 3;
}

// Which parts of the body Windows knows of this person: 8 for a finger, 2 for the face, 16 for the eyes.
ULONG Kinds() {
  struct Identity {  // WINBIO_IDENTITY
    ULONG type, size;
    UCHAR sid[SECURITY_MAX_SID_SIZE];
  };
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
  g_said = said;
  g_asks = false;
  return 0;
}

}  // namespace

std::string WhoKnows() {
  int there, kinds, said;
  if (!Told(&there, &kinds, &said)) {
    static SRWLOCK once = SRWLOCK_INIT;
    static ULONGLONG when = 0;
    static int32_t known = kNoDevice;
    static ULONG parts = 0;
    Lock lock(&once);
    if (when == 0 || GetTickCount64() - when > 10'000) {
      // (A thread of its own: the one that asks may be of the app, and Windows leaves things in it.)
      const HANDLE thread = CreateThread(nullptr, 0, Look, &known, 0, nullptr);
      if (!thread) return std::to_string(kBusy) + " 0";
      WaitForSingleObject(thread, INFINITE);  // (Look() waits no longer than 5 s.)
      CloseHandle(thread);
      parts = known == kThere ? Kinds() : 0;
      when = GetTickCount64();
    }
    there = known;
    kinds = static_cast<int>(parts);
  }
  return std::to_string(there) + " " + std::to_string(kinds);
}

int64_t WhoAsk(const std::string& app, const std::string& title) {
  Lock lock(&g_lock);
  if (g_asks) return -kEBUSY;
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
