// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Where this computer is, for framework/java/engine/Places.java: /dev/engine/shell passes on what it
// asks.  Windows finds that out by the networks around, or by a receiver for satellites if the
// computer has one, and tells it to programs only if the person allows that in its settings.  An
// app in a box does not ask Windows: the process outside does, and only if the person said yes to
// that app too.
//
// The answer is one line: latitude, longitude, how exact (metres), height and how exact that is,
// direction (degrees), speed (metres a second), and when (milliseconds since 1970).  "-" is what
// nobody knows.
//
// ANDROID_RUN_PLACE names a file with such a line that takes the place of Windows, for tests, which
// may change it at any time; or "off" is in it, as if Windows did not allow it.
#include "engine.h"

#include <inspectable.h>
#include <asyncinfo.h>
#include <roapi.h>
#include <windows.devices.geolocation.h>
#include <winstring.h>

#include <math.h>
#include <stdio.h>

#include <vector>

namespace {

namespace geo = ABI::Windows::Devices::Geolocation;

constexpr IID kLocator = {0xa9c3bf62, 0x4524, 0x4989, {0x8a, 0xa9, 0xde, 0x01, 0x9d, 0x2e, 0x55, 0x1f}};
constexpr IID kLocators = {0x9a8e7571, 0x2df5, 0x4591, {0x9f, 0x87, 0xeb, 0x5f, 0xd8, 0x94, 0xe9, 0xb7}};
constexpr IID kAsync = {0x00000036, 0, 0, {0xc0, 0, 0, 0, 0, 0, 0, 0x46}};

// What the headers do not have.  (Asking is what makes Windows ask the person, where it does that.)
struct Access : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE put_Completed(void* handler) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_Completed(void** handler) = 0;
  virtual HRESULT STDMETHODCALLTYPE GetResults(int32_t* status) = 0;  // 0: not said, 1: allowed, 2: denied
};
struct Locators : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE RequestAccessAsync(Access** operation) = 0;
};

// Lets go of it at the end.
template <typename T>
struct Held {
  T* one = nullptr;
  Held() = default;
  Held(const Held&) = delete;
  ~Held() {
    if (one) one->Release();
  }
  T* operator->() const { return one; }
};

// Until Windows is done with it.
HRESULT Finish(IUnknown* operation, DWORD most) {
  Held<IAsyncInfo> info;
  HRESULT hr = operation->QueryInterface(kAsync, reinterpret_cast<void**>(&info.one));
  if (FAILED(hr)) return hr;
  AsyncStatus status = static_cast<AsyncStatus>(0);  // started
  for (const ULONGLONG start = GetTickCount64(); SUCCEEDED(hr = info->get_Status(&status)) && static_cast<int>(status) == 0; Sleep(50)) {
    if (GetTickCount64() - start > most) {
      info->Cancel();
      return HRESULT_FROM_WIN32(WAIT_TIMEOUT);
    }
  }
  if (FAILED(hr) || static_cast<int>(status) == 1) return hr;  // done
  HRESULT why = E_FAIL;
  info->get_ErrorCode(&why);
  return FAILED(why) ? why : E_ABORT;
}

struct Name {
  HSTRING text = nullptr;
  HSTRING_HEADER room;
  Name() {
    static constexpr wchar_t kName[] = L"Windows.Devices.Geolocation.Geolocator";
    WindowsCreateStringReference(kName, ARRAYSIZE(kName) - 1, &room, &text);
  }
};

HRESULT Begin(geo::IGeolocator** locator) {
  const Name name;
  Held<Locators> all;
  HRESULT hr = RoGetActivationFactory(name.text, kLocators, reinterpret_cast<void**>(&all.one));
  if (FAILED(hr)) return hr;
  Held<Access> asks;
  int32_t said = 0;
  // (A person may take long to answer.)
  if (SUCCEEDED(all->RequestAccessAsync(&asks.one)) && SUCCEEDED(Finish(asks.one, 120'000)) && SUCCEEDED(asks->GetResults(&said)) && said == 2) {
    return E_ACCESSDENIED;
  }
  Held<IInspectable> made;
  hr = RoActivateInstance(name.text, &made.one);
  if (SUCCEEDED(hr)) hr = made->QueryInterface(kLocator, reinterpret_cast<void**>(locator));
  if (SUCCEEDED(hr)) hr = (*locator)->put_DesiredAccuracy(geo::PositionAccuracy_High);
  return hr;
}

std::string Number(double value, const char* how) {
  if (!isfinite(value)) return "-";
  char text[64];
  snprintf(text, sizeof text, how, value);
  return text;
}

std::string Maybe(HRESULT hr, const Held<ABI::Windows::Foundation::IReference<DOUBLE>>& value) {
  double is = NAN;
  if (FAILED(hr) || !value.one || FAILED(value->get_Value(&is))) return "-";
  return Number(is, "%.2f");
}

HRESULT Find(geo::IGeolocator* locator, std::string* line) {
  Held<ABI::Windows::Foundation::IAsyncOperation<geo::Geoposition*>> asks;
  const ABI::Windows::Foundation::TimeSpan age = {5 * 10'000'000ll}, most = {30 * 10'000'000ll};
  HRESULT hr = locator->GetGeopositionAsyncWithAgeAndTimeout(age, most, &asks.one);
  if (SUCCEEDED(hr)) hr = Finish(asks.one, 40'000);
  Held<geo::IGeoposition> position;
  if (SUCCEEDED(hr)) hr = asks->GetResults(&position.one);
  if (SUCCEEDED(hr) && !position.one) hr = E_POINTER;
  Held<geo::IGeocoordinate> at;
  if (SUCCEEDED(hr)) hr = position->get_Coordinate(&at.one);
  double latitude = 0, longitude = 0, exact = 0;
  ABI::Windows::Foundation::DateTime when = {};
  if (SUCCEEDED(hr)) hr = at->get_Latitude(&latitude);
  if (SUCCEEDED(hr)) hr = at->get_Longitude(&longitude);
  if (SUCCEEDED(hr)) hr = at->get_Accuracy(&exact);
  if (SUCCEEDED(hr)) hr = at->get_Timestamp(&when);
  if (FAILED(hr)) return hr;
  Held<ABI::Windows::Foundation::IReference<DOUBLE>> height, within, way, speed;
  *line = Number(latitude, "%.7f") + " " + Number(longitude, "%.7f") + " " + Number(exact, "%.1f");
  *line += " " + Maybe(at->get_Altitude(&height.one), height);
  *line += " " + Maybe(at->get_AltitudeAccuracy(&within.one), within);
  *line += " " + Maybe(at->get_Heading(&way.one), way);
  *line += " " + Maybe(at->get_Speed(&speed.one), speed);
  *line += " " + std::to_string(when.UniversalTime / 10'000 - 11'644'473'600'000ll);  // (Windows counts from 1601.)
  return S_OK;
}

int64_t Meaning(HRESULT hr) {
  if (SUCCEEDED(hr)) return 0;
  if (hr == E_ACCESSDENIED || hr == HRESULT_FROM_WIN32(ERROR_SERVICE_DISABLED)) return -kEACCES;
  if (hr == HRESULT_FROM_WIN32(WAIT_TIMEOUT) || hr == E_ABORT || hr == HRESULT_FROM_WIN32(ERROR_TIMEOUT)) return -kEAGAIN;
  return -kENODEV;
}

SRWLOCK g_lock = SRWLOCK_INIT;
bool g_looks = false;      // a thread asks Windows
ULONGLONG g_asked = 0;     // when somebody wanted to know last
int64_t g_result = -kEAGAIN;
std::string g_line;

// Asks Windows again and again, as long as somebody wants to know.
DWORD WINAPI Look(void*) {
  const bool good = SUCCEEDED(RoInitialize(RO_INIT_MULTITHREADED));
  {
    Held<geo::IGeolocator> locator;
    HRESULT before = S_OK;
    for (;;) {
      std::string line;
      HRESULT hr = locator.one ? S_OK : Begin(&locator.one);
      if (SUCCEEDED(hr)) hr = Find(locator.one, &line);
      if (FAILED(hr) && hr != before) Log("Windows does not say where this computer is: %lx", static_cast<unsigned long>(hr));
      before = hr;
      const int64_t result = Meaning(hr);
      if (result == -kEACCES) ShellTellsBlocked("location");
      {
        Lock lock(&g_lock);
        // (What was known stays known while Windows looks for something newer.)
        if (result != -kEAGAIN || g_result != 0) g_result = result;
        if (result == 0) g_line = line;
        if (GetTickCount64() - g_asked > 30'000) {
          g_looks = false;
          break;
        }
      }
      Sleep(result == 0 ? 1000 : 3000);
    }
  }
  if (good) RoUninitialize();
  return 0;
}

// True: a test says where this computer is.
bool Told(std::string* line) {
  wchar_t path[MAX_PATH];
  const DWORD length = GetEnvironmentVariableW(L"ANDROID_RUN_PLACE", path, MAX_PATH);
  if (length == 0 || length >= MAX_PATH) return false;
  char text[256] = "";
  DWORD n = 0;
  const HANDLE h = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr, OPEN_EXISTING, 0, nullptr);
  if (h != INVALID_HANDLE_VALUE) {
    if (!ReadFile(h, text, sizeof text - 1, &n, nullptr)) n = 0;
    CloseHandle(h);
  }
  line->assign(text, n);
  line->resize(line->find_last_not_of(" \r\n") + 1);
  FILETIME now;
  GetSystemTimeAsFileTime(&now);
  const int64_t ticks = static_cast<int64_t>(now.dwHighDateTime) << 32 | now.dwLowDateTime;
  if (*line != "off") *line += " " + std::to_string(ticks / 10'000 - 11'644'473'600'000ll);
  return true;
}

}  // namespace

bool PlaceIsOn() {
  std::string line;
  if (Told(&line)) return line != "off";
  return WindowsAllows().find("location=1") != std::string::npos;
}

int64_t WherePlace(std::string* answer) {
  if (!MayUse("location")) return -kEACCES;
  if (Told(answer)) {
    if (*answer != "off") return 0;
    answer->clear();
    return -kEACCES;
  }
  Lock lock(&g_lock);
  g_asked = GetTickCount64();
  if (!g_looks) {
    const HANDLE thread = CreateThread(nullptr, 0, Look, nullptr, 0, nullptr);
    if (!thread) return -kENOMEM;
    CloseHandle(thread);
    g_looks = true;
    g_result = -kEAGAIN;  // (what was known may be old)
  }
  if (g_result == 0) *answer = g_line;
  return g_result;
}
