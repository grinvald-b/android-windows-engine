// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What the person moves in the panel at the top of the home screen, and what belongs to the
// computer and not to one app: how loud Windows is, how bright its screen, Wi-Fi and Bluetooth.
#include "ask_windows.h"

#include <initguid.h>
#include <bluetoothapis.h>
#include <endpointvolume.h>
#include <mmdeviceapi.h>
#include <wlanapi.h>

#include <stdio.h>

#include <algorithm>
#include <functional>
#include <iterator>
#include <type_traits>
#include <vector>

namespace {

// COM and screens want a thread that is theirs.
int OnThread(const std::function<int()>& work) {
  struct Job {
    const std::function<int()>* work;
    int result;
  } job = {&work, -1};
  HANDLE thread = CreateThread(nullptr, 1 << 20, [](void* arg) -> DWORD {
    Job* j = static_cast<Job*>(arg);
    j->result = (*j->work)();
    return 0;
  }, &job, 0, nullptr);
  if (!thread) return -1;
  WaitForSingleObject(thread, INFINITE);
  CloseHandle(thread);
  return job.result;
}

int Volume(int percent) {
  if (FAILED(CoInitializeEx(nullptr, COINIT_MULTITHREADED))) return -1;
  int result = -1;
  IMMDeviceEnumerator* devices = nullptr;
  IMMDevice* device = nullptr;
  IAudioEndpointVolume* volume = nullptr;
  if (SUCCEEDED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof(IMMDeviceEnumerator), reinterpret_cast<void**>(&devices))) &&
      SUCCEEDED(devices->GetDefaultAudioEndpoint(eRender, eConsole, &device)) &&
      SUCCEEDED(device->Activate(__uuidof(IAudioEndpointVolume), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(&volume)))) {
    if (percent >= 0) {
      volume->SetMasterVolumeLevelScalar(percent / 100.0f, nullptr);
      volume->SetMute(percent == 0, nullptr);
    }
    float now = 0;
    BOOL mute = FALSE;
    if (SUCCEEDED(volume->GetMasterVolumeLevelScalar(&now)) && SUCCEEDED(volume->GetMute(&mute))) result = mute ? 0 : static_cast<int>(now * 100 + 0.5f);
  }
  if (volume) volume->Release();
  if (device) device->Release();
  if (devices) devices->Release();
  CoUninitialize();
  return result;
}

// The screen of a laptop.  (The codes and the structure of ntddvdeo.h.)
constexpr DWORD kLevels = 0x230494, kGetLevel = 0x230498, kSetLevel = 0x23049C;
struct Brightness {
  uint8_t policy, plugged, battery;  // policy: 1 battery, 2 plugged, 3 both
};

int OwnScreen(int percent) {
  HANDLE screen = CreateFileW(L"\\\\.\\LCD", GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_EXISTING, 0, nullptr);
  if (screen == INVALID_HANDLE_VALUE) return -1;
  uint8_t levels[256];
  DWORD count = 0, n = 0;
  Brightness now = {};
  int result = -1;
  if (DeviceIoControl(screen, kLevels, nullptr, 0, levels, sizeof levels, &count, nullptr) && count > 1) {
    if (percent >= 0) {
      const uint8_t level = *std::min_element(levels, levels + count, [&](uint8_t a, uint8_t b) { return abs(a - percent) < abs(b - percent); });
      now = {3, level, level};
      DeviceIoControl(screen, kSetLevel, &now, sizeof now, nullptr, 0, &n, nullptr);
    }
    SYSTEM_POWER_STATUS power = {};
    if (DeviceIoControl(screen, kGetLevel, nullptr, 0, &now, sizeof now, &n, nullptr) && n >= sizeof now) {
      result = GetSystemPowerStatus(&power) && power.ACLineStatus == 0 ? now.battery : now.plugged;
    }
  }
  CloseHandle(screen);
  return result;
}

// Screens on a cable, which many of them hear by themselves (DDC/CI).
#pragma pack(push, 1)
struct Monitor {
  HANDLE handle;
  wchar_t name[128];
};
#pragma pack(pop)

int OtherScreens(int percent) {
  const HMODULE library = LoadLibraryExW(L"dxva2.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
  if (!library) return -1;
  const auto find = [&](const char* name) { return reinterpret_cast<void*>(GetProcAddress(library, name)); };
  const auto count = reinterpret_cast<BOOL(WINAPI*)(HMONITOR, DWORD*)>(find("GetNumberOfPhysicalMonitorsFromHMONITOR"));
  const auto open = reinterpret_cast<BOOL(WINAPI*)(HMONITOR, DWORD, Monitor*)>(find("GetPhysicalMonitorsFromHMONITOR"));
  const auto close = reinterpret_cast<BOOL(WINAPI*)(DWORD, Monitor*)>(find("DestroyPhysicalMonitors"));
  const auto get = reinterpret_cast<BOOL(WINAPI*)(HANDLE, DWORD*, DWORD*, DWORD*)>(find("GetMonitorBrightness"));
  const auto set = reinterpret_cast<BOOL(WINAPI*)(HANDLE, DWORD)>(find("SetMonitorBrightness"));
  if (!count || !open || !close || !get || !set) return -1;
  std::vector<HMONITOR> screens;
  EnumDisplayMonitors(nullptr, nullptr, [](HMONITOR one, HDC, RECT*, LPARAM to) -> BOOL {
    reinterpret_cast<std::vector<HMONITOR>*>(to)->push_back(one);
    return TRUE;
  }, reinterpret_cast<LPARAM>(&screens));
  int result = -1;
  for (HMONITOR screen : screens) {
    DWORD n = 0;
    if (!count(screen, &n) || n == 0) continue;
    std::vector<Monitor> monitors(n);
    if (!open(screen, n, monitors.data())) continue;
    for (const Monitor& one : monitors) {
      DWORD least = 0, now = 0, most = 0;
      if (!get(one.handle, &least, &now, &most) || most <= least) continue;
      if (percent >= 0 && set(one.handle, least + (most - least) * percent / 100)) now = least + (most - least) * percent / 100;
      if (result < 0) result = static_cast<int>((now - least) * 100 / (most - least));
    }
    close(n, monitors.data());
  }
  return result;
}

// ---- the radios for Wi-Fi and Bluetooth, which are those of the computer

constexpr wchar_t kRadio[] = L"Windows.Devices.Radios.Radio";
constexpr IID kRadios = {0x5fb6a12e, 0x67cb, 0x46ae, {0xaa, 0xe9, 0x65, 0x91, 0x9f, 0x86, 0xef, 0xf4}};
enum RadioKind : int32_t { kWifi = 1, kBluetooth = 3 };
enum RadioState : int32_t { kOn = 1, kOff = 2 };
constexpr int32_t kAllowed = 1;  // RadioAccessStatus

// What the headers do not have, from the metadata of Windows.
struct Radio : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE SetStateAsync(int32_t state, NumberLater** operation) = 0;
  virtual HRESULT STDMETHODCALLTYPE add_StateChanged(void* handler, int64_t* token) = 0;
  virtual HRESULT STDMETHODCALLTYPE remove_StateChanged(int64_t token) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_State(int32_t* state) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_Name(HSTRING* name) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_Kind(int32_t* kind) = 0;
};
struct RadioList : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE GetAt(uint32_t at, Radio** one) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_Size(uint32_t* size) = 0;
};
struct RadiosLater : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE put_Completed(void* handler) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_Completed(void** handler) = 0;
  virtual HRESULT STDMETHODCALLTYPE GetResults(RadioList** list) = 0;
};
struct Radios : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE GetRadiosAsync(RadiosLater** operation) = 0;
  virtual HRESULT STDMETHODCALLTYPE GetDeviceSelector(HSTRING* selector) = 0;
  virtual HRESULT STDMETHODCALLTYPE FromIdAsync(HSTRING id, void** operation) = 0;
  virtual HRESULT STDMETHODCALLTYPE RequestAccessAsync(NumberLater** operation) = 0;
};

// 1 or 0, or -1 if there is no such radio (or Windows does not let programs have it).
int RadioIs(int32_t kind, int wanted) {
  const HRESULT good = RoInitialize(RO_INIT_MULTITHREADED);
  int result = -1;
  {
    const Name name(kRadio);
    Held<Radios> all;
    Held<NumberLater> access;
    Held<RadiosLater> later;
    Held<RadioList> list;
    int32_t may = 0;
    uint32_t size = 0;
    HRESULT hr = RoGetActivationFactory(name.text, kRadios, reinterpret_cast<void**>(&all.one));
    if (SUCCEEDED(hr) && wanted >= 0) {
      hr = all->RequestAccessAsync(&access.one);
      if (SUCCEEDED(hr)) hr = Finish(access.one, 10'000);
      if (SUCCEEDED(hr)) hr = access->GetResults(&may);
      if (SUCCEEDED(hr) && may != kAllowed) hr = E_ACCESSDENIED;
    }
    if (SUCCEEDED(hr)) hr = all->GetRadiosAsync(&later.one);
    if (SUCCEEDED(hr)) hr = Finish(later.one, 10'000);
    if (SUCCEEDED(hr)) hr = later->GetResults(&list.one);
    if (SUCCEEDED(hr) && list.one) hr = list->get_Size(&size);
    for (uint32_t i = 0; SUCCEEDED(hr) && i < size; i++) {
      Held<Radio> one;
      int32_t is = 0, state = 0;
      if (FAILED(list->GetAt(i, &one.one)) || FAILED(one->get_Kind(&is)) || is != kind) continue;
      if (wanted >= 0) {
        Held<NumberLater> change;
        int32_t said = 0;
        HRESULT changed = one->SetStateAsync(wanted ? kOn : kOff, &change.one);
        if (SUCCEEDED(changed)) changed = Finish(change.one, 15'000);
        if (SUCCEEDED(changed)) changed = change->GetResults(&said);
        if (FAILED(changed) || said != kAllowed) Log("Windows does not switch the radio: %lx, %d", static_cast<unsigned long>(changed), said);
      }
      if (SUCCEEDED(one->get_State(&state))) result = std::max(result, state == kOn ? 1 : 0);
    }
    if (FAILED(hr)) Log("Windows does not tell of its radios: %lx", static_cast<unsigned long>(hr));
  }
  if (SUCCEEDED(good)) RoUninitialize();
  return result;
}

// ---- Wi-Fi networks

std::string Hex(const uint8_t* bytes, size_t size) {
  std::string text;
  char two[3];
  for (size_t i = 0; i < size; i++) {
    snprintf(two, sizeof two, "%02X", bytes[i]);
    text += two;
  }
  return text;
}

std::string Utf8Of(const wchar_t* words) {
  const int n = WideCharToMultiByte(CP_UTF8, 0, words, -1, nullptr, 0, nullptr, nullptr);
  std::string text(std::max(n, 1), 0);
  WideCharToMultiByte(CP_UTF8, 0, words, -1, text.data(), n, nullptr, nullptr);
  text.pop_back();
  return text;
}

std::wstring WideOf(const std::string& text) {
  const int n = MultiByteToWideChar(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), nullptr, 0);
  std::wstring words(n, 0);
  MultiByteToWideChar(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), words.data(), n);
  return words;
}

// A name in one line of the answer.
std::string Clean(std::string name) {
  std::replace_if(name.begin(), name.end(), [](char c) { return static_cast<unsigned char>(c) < ' '; }, ' ');
  return name;
}

// (A Windows for servers may not have the library.)
class Wlan {
 public:
  Wlan() {
    const HMODULE library = LoadLibraryExW(L"wlanapi.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!library) return;
    const auto find = [&](auto* to, const char* name) {
      *to = reinterpret_cast<std::remove_pointer_t<decltype(to)>>(reinterpret_cast<void*>(GetProcAddress(library, name)));
      return *to != nullptr;
    };
    decltype(&WlanOpenHandle) open;
    decltype(&WlanEnumInterfaces) all;
    if (!find(&open, "WlanOpenHandle") || !find(&all, "WlanEnumInterfaces") || !find(&close_, "WlanCloseHandle") || !find(&free, "WlanFreeMemory") ||
        !find(&scan, "WlanScan") || !find(&list, "WlanGetAvailableNetworkList") || !find(&set, "WlanSetProfile") || !find(&forget, "WlanDeleteProfile") ||
        !find(&connect, "WlanConnect") || !find(&disconnect, "WlanDisconnect")) {
      return;
    }
    DWORD version = 0;
    if (open(2, nullptr, &version, &handle) != ERROR_SUCCESS) {  // (its service does not run)
      handle = nullptr;
      return;
    }
    WLAN_INTERFACE_INFO_LIST* cards = nullptr;
    if (all(handle, nullptr, &cards) != ERROR_SUCCESS) return;
    if (cards->dwNumberOfItems > 0) {
      card = cards->InterfaceInfo[0].InterfaceGuid;
      there = true;
    }
    free(cards);
  }
  ~Wlan() {
    if (handle) close_(handle, nullptr);
  }
  bool there = false;
  HANDLE handle = nullptr;
  GUID card = {};
  decltype(&WlanFreeMemory) free = nullptr;
  decltype(&WlanScan) scan = nullptr;
  decltype(&WlanGetAvailableNetworkList) list = nullptr;
  decltype(&WlanSetProfile) set = nullptr;
  decltype(&WlanDeleteProfile) forget = nullptr;
  decltype(&WlanConnect) connect = nullptr;
  decltype(&WlanDisconnect) disconnect = nullptr;

 private:
  decltype(&WlanCloseHandle) close_ = nullptr;
};

struct Network {
  std::string id, name;  // id: the bytes of its name, in hex
  std::wstring profile;  // of Windows, which knows how to connect
  int signal = 0, lock = 0;  // lock: 0 none, 1 a password, 2 more than that, 3 a password in the way of WPA3
  bool on = false;
};

DWORD NetworksOf(const Wlan& wlan, std::vector<Network>* all) {
  WLAN_AVAILABLE_NETWORK_LIST* list = nullptr;
  const DWORD error = wlan.list(wlan.handle, &wlan.card, 0, nullptr, &list);
  if (error != ERROR_SUCCESS) return error;
  for (DWORD i = 0; i < list->dwNumberOfItems; i++) {
    const WLAN_AVAILABLE_NETWORK& n = list->Network[i];
    if (n.dot11Ssid.uSSIDLength == 0 || n.dot11Ssid.uSSIDLength > 32) continue;  // (it hides its name)
    const std::string id = Hex(n.dot11Ssid.ucSSID, n.dot11Ssid.uSSIDLength);
    // (There is one entry for the network and one for each profile.)
    auto old = std::find_if(all->begin(), all->end(), [&](const Network& o) { return o.id == id; });
    if (old == all->end()) old = all->insert(old, Network{});
    old->id = id;
    old->name = Clean(std::string(reinterpret_cast<const char*>(n.dot11Ssid.ucSSID), n.dot11Ssid.uSSIDLength));
    if (n.strProfileName[0]) old->profile = n.strProfileName;
    old->signal = std::max(old->signal, static_cast<int>(n.wlanSignalQuality));
    old->lock = !n.bSecurityEnabled ? 0 : n.dot11DefaultAuthAlgorithm == DOT11_AUTH_ALGO_RSNA_PSK ? 1 : static_cast<int>(n.dot11DefaultAuthAlgorithm) == 9 ? 3 : 2;
    old->on |= (n.dwFlags & WLAN_AVAILABLE_NETWORK_CONNECTED) != 0;
  }
  wlan.free(list);
  return ERROR_SUCCESS;
}

std::string Line(const Network& n) {
  return n.id + "\t" + n.name + "\t" + std::to_string(n.signal) + "\t" + std::to_string(n.lock == 3 ? 1 : n.lock) + "\t" +
         (n.profile.empty() ? "0" : "1") + "\t" + (n.on ? "1" : "0") + "\n";
}

std::string Networks(bool look) {
  const Wlan wlan;
  if (!wlan.there) return "none";
  if (look) wlan.scan(wlan.handle, &wlan.card, nullptr, nullptr, nullptr);
  std::vector<Network> all;
  const DWORD error = NetworksOf(wlan, &all);
  if (error == ERROR_ACCESS_DENIED) return "denied";  // (Windows keeps them for programs that may know the place)
  std::sort(all.begin(), all.end(), [](const Network& a, const Network& b) { return a.on != b.on ? a.on : a.signal > b.signal; });
  std::string text;
  for (const Network& n : all) text += Line(n);
  return text;
}

std::wstring Escaped(const std::wstring& words) {
  std::wstring text;
  for (wchar_t c : words) {
    switch (c) {
      case L'&': text += L"&amp;"; break;
      case L'<': text += L"&lt;"; break;
      case L'>': text += L"&gt;"; break;
      default: text += c;
    }
  }
  return text;
}

// "ok", "password" (it needs one, or another one), "windows" (only Windows itself can) or "failed".
std::string Join(const std::string& id, const std::string& password) {
  const Wlan wlan;
  std::vector<Network> all;
  if (!wlan.there || NetworksOf(wlan, &all) != ERROR_SUCCESS) return "failed";
  const auto one = std::find_if(all.begin(), all.end(), [&](const Network& n) { return n.id == id; });
  if (one == all.end()) return "failed";
  if (one->on) return "ok";
  const bool made = one->profile.empty() || !password.empty();
  std::wstring profile = one->profile;
  if (made) {
    if (one->lock == 2) return "windows";
    if (one->lock != 0 && (password.size() < 8 || password.size() > 64)) return "password";
    if (profile.empty()) profile = WideOf(one->name);
    std::wstring xml = L"<?xml version=\"1.0\"?><WLANProfile xmlns=\"http://www.microsoft.com/networking/WLAN/profile/v1\"><name>" + Escaped(profile) +
                       L"</name><SSIDConfig><SSID><hex>" + WideOf(id) + L"</hex></SSID></SSIDConfig><connectionType>ESS</connectionType>"
                       L"<connectionMode>auto</connectionMode><MSM><security><authEncryption><authentication>";
    xml += one->lock == 0 ? L"open" : one->lock == 3 ? L"WPA3SAE" : L"WPA2PSK";
    xml += one->lock == 0 ? L"</authentication><encryption>none" : L"</authentication><encryption>AES";
    xml += L"</encryption><useOneX>false</useOneX></authEncryption>";
    if (one->lock != 0) {
      xml += L"<sharedKey><keyType>passPhrase</keyType><protected>false</protected><keyMaterial>" + Escaped(WideOf(password)) + L"</keyMaterial></sharedKey>";
    }
    xml += L"</security></MSM></WLANProfile>";
    DWORD why = 0;
    const DWORD error = wlan.set(wlan.handle, &wlan.card, WLAN_PROFILE_USER, xml.c_str(), nullptr, TRUE, nullptr, &why);
    SecureZeroMemory(xml.data(), xml.size() * sizeof(wchar_t));
    if (error != ERROR_SUCCESS) {
      Log("Windows does not take the network: %lu, %lu", error, why);
      return one->lock != 0 ? "password" : "failed";
    }
  }
  WLAN_CONNECTION_PARAMETERS how = {};
  how.wlanConnectionMode = wlan_connection_mode_profile;
  how.strProfile = profile.c_str();
  how.dot11BssType = dot11_BSS_type_infrastructure;
  const DWORD error = wlan.connect(wlan.handle, &wlan.card, &how, nullptr);
  for (int i = 0; error == ERROR_SUCCESS && i < 40; i++) {
    Sleep(500);
    all.clear();
    if (NetworksOf(wlan, &all) == ERROR_SUCCESS && std::any_of(all.begin(), all.end(), [&](const Network& n) { return n.id == id && n.on; })) return "ok";
  }
  Log("Wi-Fi did not connect: %lu", error);
  if (made) wlan.forget(wlan.handle, &wlan.card, profile.c_str(), nullptr);  // (else Windows would go on trying a wrong password)
  return made && one->lock != 0 ? "password" : "failed";
}

std::string Leave() {
  const Wlan wlan;
  return wlan.there && wlan.disconnect(wlan.handle, &wlan.card, nullptr) == ERROR_SUCCESS ? "ok" : "failed";
}

// ---- the Bluetooth devices that Windows knows

std::string Devices() {
  const HMODULE library = LoadLibraryExW(L"bthprops.cpl", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
  if (!library) return "";
  const auto find = [&](const char* name) { return reinterpret_cast<void*>(GetProcAddress(library, name)); };
  const auto first = reinterpret_cast<decltype(&BluetoothFindFirstDevice)>(find("BluetoothFindFirstDevice"));
  const auto next = reinterpret_cast<decltype(&BluetoothFindNextDevice)>(find("BluetoothFindNextDevice"));
  const auto end = reinterpret_cast<decltype(&BluetoothFindDeviceClose)>(find("BluetoothFindDeviceClose"));
  if (!first || !next || !end) return "";
  BLUETOOTH_DEVICE_SEARCH_PARAMS which = {};
  which.dwSize = sizeof which;
  which.fReturnAuthenticated = which.fReturnRemembered = which.fReturnConnected = TRUE;
  BLUETOOTH_DEVICE_INFO one = {};
  one.dwSize = sizeof one;
  std::string text;
  const HBLUETOOTH_DEVICE_FIND search = first(&which, &one);
  if (!search) return "";
  do {
    // The class says what it is: 1 a computer, 2 a phone, 4 for sound, 5 a keyboard or mouse, 7 a watch.
    text += Clean(Utf8Of(one.szName)) + "\t" + std::to_string(one.ulClassofDevice >> 8 & 31) + "\t" + (one.fConnected ? "1" : "0") + "\n";
  } while (next(search, &one));
  end(search);
  return text;
}

// ---- for tests

// ANDROID_RUN_PANEL names a file that takes the place of the computer: lines such as "wifi=1",
// "volume=40", "network=<a line as in the answer>" and "device=<...>".  What is changed is
// changed there.  A network that is not known wants the password "password".
std::string PanelFile() {
  char path[MAX_PATH * 3];
  const DWORD n = GetEnvironmentVariableA("ANDROID_RUN_PANEL", path, sizeof path);
  return n == 0 || n >= sizeof path ? "" : path;
}

std::vector<std::string> Lines(const std::string& text) {
  std::vector<std::string> all;
  for (size_t at = 0; at < text.size();) {
    const size_t end = std::min(text.find('\n', at), text.size());
    std::string line = text.substr(at, end - at);
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (!line.empty()) all.push_back(line);
    at = end + 1;
  }
  return all;
}

std::string Pretend(const std::string& path, const std::string& what, const std::string* value) {
  static SRWLOCK one = SRWLOCK_INIT;
  Lock lock(&one);
  std::string text;
  if (FILE* f = fopen(path.c_str(), "rb")) {
    char room[4096];
    for (size_t n; (n = fread(room, 1, sizeof room, f)) > 0;) text.append(room, n);
    fclose(f);
  }
  std::vector<std::string> lines = Lines(text);
  const bool join = what == "join" || what == "leave";
  const std::string begins = (what == "networks" || what == "scan" || join ? "network" : what == "devices" ? "device" : what) + "=";
  std::string answer = join ? "failed" : "", id = join && value ? value->substr(0, value->find('\t')) : "";
  const std::string password = join && value && value->find('\t') != std::string::npos ? value->substr(value->find('\t') + 1) : "";
  bool found = false;
  for (const std::string& line : lines) {
    if (what != "join" || line.compare(0, begins.size() + id.size() + 1, begins + id + "\t") != 0) continue;
    const bool known = line[line.size() - 3] == '1';
    answer = known || line[line.size() - 5] == '0' || password == "password" ? "ok" : "password";
  }
  if (what == "leave") answer = "ok";
  for (std::string& line : lines) {
    if (line.compare(0, begins.size(), begins) != 0) continue;
    found = true;
    if (join) {
      if (answer != "ok") continue;
      const bool on = what == "join" && line.compare(begins.size(), id.size() + 1, id + "\t") == 0;
      line.back() = on ? '1' : '0';
      if (on) line[line.size() - 3] = '1';
    } else if (begins == "network=" || begins == "device=") {
      answer += line.substr(begins.size()) + "\n";
    } else {
      if (value) line = begins + *value;
      answer = line.substr(begins.size());
    }
  }
  if (!found && begins != "network=" && begins != "device=") answer = "-1";
  if (value) {
    if (FILE* f = fopen(path.c_str(), "wb")) {
      for (const std::string& line : lines) fprintf(f, "%s\n", line.c_str());
      fclose(f);
    }
  }
  return answer;
}

}  // namespace

// windows <what> [<value>]: what the computer has now, after it was changed if there is a value.
int64_t WindowsPanel(const std::vector<std::string>& words, std::string* answer) {
  static const char* const kWhat[] = {"volume", "brightness", "wifi", "bluetooth", "networks", "scan", "join", "leave", "devices"};
  const std::string& what = words[1];
  if (std::none_of(std::begin(kWhat), std::end(kWhat), [&](const char* one) { return what == one; })) return -kEINVAL;
  const std::string* value = words.size() > 2 ? &words[2] : nullptr;
  if (const std::string file = PanelFile(); !file.empty()) {
    *answer = Pretend(file, what, value);
  } else {
    OnThread([&] {
      const int percent = value ? std::clamp(atoi(value->c_str()), 0, 100) : -1;
      if (what == "volume") *answer = std::to_string(Volume(percent));
      if (what == "brightness") {
        const int own = OwnScreen(percent), other = OtherScreens(percent);
        *answer = std::to_string(own >= 0 ? own : other);
      }
      if (what == "wifi") *answer = std::to_string(RadioIs(kWifi, percent));
      if (what == "bluetooth") *answer = std::to_string(RadioIs(kBluetooth, percent));
      if (what == "networks" || what == "scan") *answer = Networks(what == "scan");
      if (what == "join" && value) *answer = Join(value->substr(0, value->find('\t')), value->find('\t') == std::string::npos ? "" : value->substr(value->find('\t') + 1));
      if (what == "leave") *answer = Leave();
      if (what == "devices") *answer = Devices();
      return 0;
    });
  }
  if (answer->empty()) *answer = "\n";  // (Whoever asks reads something in any case.)
  if (answer->size() > 30000) answer->resize(30000);
  return 0;
}
