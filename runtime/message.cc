// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What an app tells the person comes as a message of Windows, like that of any other program: with the name and the picture
// of the app, its buttons, and a place to answer.  It stays in the list of Windows until the app or the person takes it away.
//
// An app in a box does not speak with Windows: the process outside does, and it says itself whose message that is.  Windows
// knows an app by a name that is written in HKCU\Software\Classes\AppUserModelId, and goes when the app is removed.
#include "ask_windows.h"

#include <wincodec.h>
#include <windows.foundation.h>

#include <map>
#include <string>
#include <vector>

namespace {

constexpr wchar_t kNames[] = L"Software\\Classes\\AppUserModelId";

// What the headers do not have (Windows.UI.Notifications and Windows.Data.Xml.Dom).
struct Xml : IInspectable {};
struct XmlIn : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE LoadXml(HSTRING text) = 0;
};
struct Message : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE get_Content(void**) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_ExpirationTime(void*) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_ExpirationTime(void**) = 0;
  virtual HRESULT STDMETHODCALLTYPE add_Dismissed(IUnknown* heard, int64_t* token) = 0;
  virtual HRESULT STDMETHODCALLTYPE remove_Dismissed(int64_t token) = 0;
  virtual HRESULT STDMETHODCALLTYPE add_Activated(IUnknown* heard, int64_t* token) = 0;
  virtual HRESULT STDMETHODCALLTYPE remove_Activated(int64_t token) = 0;
  virtual HRESULT STDMETHODCALLTYPE add_Failed(IUnknown* heard, int64_t* token) = 0;
  virtual HRESULT STDMETHODCALLTYPE remove_Failed(int64_t token) = 0;
};
struct MessageTag : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE put_Tag(HSTRING tag) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_Tag(HSTRING*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_Group(HSTRING group) = 0;
};
struct Messages : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE CreateToastNotification(Xml* content, Message** made) = 0;
};
struct Teller : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE Show(Message* message) = 0;
  virtual HRESULT STDMETHODCALLTYPE Hide(Message* message) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_Setting(int32_t* setting) = 0;
};
struct Tellers : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE CreateToastNotifier(Teller**) = 0;
  virtual HRESULT STDMETHODCALLTYPE CreateToastNotifierWithId(HSTRING id, Teller** teller) = 0;
};
struct Shown : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE RemoveGroup(HSTRING) = 0;
  virtual HRESULT STDMETHODCALLTYPE RemoveGroupWithId(HSTRING, HSTRING) = 0;
  virtual HRESULT STDMETHODCALLTYPE RemoveGroupedTagWithId(HSTRING tag, HSTRING group, HSTRING id) = 0;
  virtual HRESULT STDMETHODCALLTYPE RemoveGroupedTag(HSTRING, HSTRING) = 0;
  virtual HRESULT STDMETHODCALLTYPE Remove(HSTRING) = 0;
  virtual HRESULT STDMETHODCALLTYPE Clear() = 0;
  virtual HRESULT STDMETHODCALLTYPE ClearWithId(HSTRING id) = 0;
};
struct Tellers2 : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE get_History(Shown** shown) = 0;
};
struct Pressed : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE get_Arguments(HSTRING* what) = 0;
};
struct Pressed2 : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE get_UserInput(IInspectable** fields) = 0;
};
struct Fields : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE Lookup(HSTRING name, IInspectable** value) = 0;
};
struct Failure : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE get_ErrorCode(HRESULT* why) = 0;
};

constexpr IID kXml = {0xf7f3a506, 0x1e87, 0x42d6, {0xbc, 0xfb, 0xb8, 0xc8, 0x09, 0xfa, 0x54, 0x94}};
constexpr IID kXmlIn = {0x6cd0e74e, 0xee65, 0x4489, {0x9e, 0xbf, 0xca, 0x43, 0xe8, 0x7b, 0xa6, 0x37}};
constexpr IID kMessageTag = {0x9dfb9fd1, 0x143a, 0x490e, {0x90, 0xbf, 0xb9, 0xfb, 0xa7, 0x13, 0x2d, 0xe7}};
constexpr IID kMessages = {0x04124b20, 0x82c6, 0x4229, {0xb1, 0x09, 0xfd, 0x9e, 0xd4, 0x66, 0x2b, 0x53}};
constexpr IID kTellers = {0x50ac103f, 0xd235, 0x4598, {0xbb, 0xef, 0x98, 0xfe, 0x4d, 0x1a, 0x3a, 0xd4}};
constexpr IID kTellers2 = {0x7ab93c52, 0x0e48, 0x4750, {0xba, 0x9d, 0x1a, 0x41, 0x13, 0x98, 0x18, 0x47}};
constexpr IID kPressed = {0xe3bf92f3, 0xc197, 0x436f, {0x82, 0x65, 0x06, 0x25, 0x82, 0x4f, 0x8d, 0xac}};
constexpr IID kPressed2 = {0xab7da512, 0xcc61, 0x568e, {0x81, 0xbe, 0x30, 0x4a, 0xc3, 0x10, 0x38, 0xfa}};
constexpr IID kFields = {0x1b0d3570, 0x0877, 0x5ec2, {0x8a, 0x2c, 0x3b, 0x95, 0x39, 0x50, 0x6a, 0xca}};
constexpr IID kValue = {0x4bd682dd, 0x7554, 0x40e9, {0x9a, 0x9b, 0x82, 0x65, 0x4e, 0xde, 0x7e, 0x62}};
constexpr IID kFailure = {0x35176862, 0xcfd4, 0x44f8, {0xad, 0x64, 0xf5, 0x00, 0xfd, 0x89, 0x6c, 0x3b}};
constexpr IID kHearsPressed = {0xab54de2d, 0x97d9, 0x5528, {0xb6, 0xad, 0x10, 0x5a, 0xfe, 0x15, 0x65, 0x30}};
constexpr IID kHearsFailed = {0x95e3e803, 0xc969, 0x5e3a, {0x97, 0x53, 0xea, 0x2a, 0xd2, 0x2a, 0x9a, 0x33}};
constexpr IID kAnyThread = {0x94ea2b94, 0xe9cc, 0x49e0, {0xc0, 0xff, 0xee, 0x64, 0xca, 0x8f, 0x5b, 0x90}};
constexpr IID kUnknown = {0x00000000, 0, 0, {0xc0, 0, 0, 0, 0, 0, 0, 0x46}};

constexpr wchar_t kManager[] = L"Windows.UI.Notifications.ToastNotificationManager";

std::wstring Wide(const std::string& s) {
  const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
  std::wstring w(n, 0);
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), n);
  return w;
}

std::string Utf8(const std::wstring& w) {
  const int n = WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), nullptr, 0, nullptr, nullptr);
  std::string s(n, 0);
  WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), s.data(), n, nullptr, nullptr);
  return s;
}

SRWLOCK g_lock = SRWLOCK_INIT;
std::wstring g_id;          // the name by which Windows knows this app; "": nothing was told yet
Teller* g_teller;
Shown* g_shown;
std::map<int, Message*> g_all;  // (Windows says what the person pressed only as long as they are here)

std::wstring Of(HSTRING text) {
  UINT32 n = 0;
  const wchar_t* all = WindowsGetStringRawBuffer(text, &n);
  return std::wstring(all, n);
}

// The window of the app hears what the person did, as when they do it in the list of the home screen.
void Choose(int number, int what, const std::string& words) {
  const HWND window = ShellShown();
  DWORD process = 0;
  if (!window || !GetWindowThreadProcessId(window, &process)) return;
  AllowSetForegroundWindow(process);
  const int32_t chosen[2] = {number, what};
  std::string all(reinterpret_cast<const char*>(chosen), sizeof chosen);
  all += words;
  COPYDATASTRUCT data = {words.empty() ? kNoticeChosen : kNoticeAnswered, static_cast<DWORD>(all.size()), all.data()};
  DWORD_PTR result = 0;
  if (!SendMessageTimeoutW(window, WM_COPYDATA, 0, reinterpret_cast<LPARAM>(&data), SMTO_ABORTIFHUNG, 3000, &result) || !result) {
    Log("the app did not hear what was pressed in message %d: error %lu", number, GetLastError());
  }
}

struct Handler : IUnknown {  // (it has no destructor of its own here: Windows expects Invoke right after Release)
  virtual HRESULT STDMETHODCALLTYPE Invoke(Message* message, IInspectable* what) = 0;
};
class Hears final : public Handler {
 public:
  Hears(const IID& kind, int number) : kind_(kind), number_(number) {}

  HRESULT STDMETHODCALLTYPE QueryInterface(REFIID id, void** out) override {
    const bool known = IsEqualIID(id, kUnknown) || IsEqualIID(id, kAnyThread) || IsEqualIID(id, kind_);
    *out = known ? this : nullptr;
    if (known) AddRef();
    return known ? S_OK : E_NOINTERFACE;
  }
  ULONG STDMETHODCALLTYPE AddRef() override { return ++count_; }
  ULONG STDMETHODCALLTYPE Release() override {
    const ULONG left = --count_;
    if (left == 0) delete this;
    return left;
  }
  HRESULT STDMETHODCALLTYPE Invoke(Message*, IInspectable* what) override {
    if (IsEqualIID(kind_, kHearsFailed)) {
      Held<Failure> failure;
      HRESULT why = E_FAIL;
      if (SUCCEEDED(what->QueryInterface(kFailure, reinterpret_cast<void**>(&failure.one)))) failure->get_ErrorCode(&why);
      Log("Windows does not show message %d: %lx", number_, static_cast<unsigned long>(why));
      return S_OK;
    }
    Held<Pressed> pressed;
    HSTRING said = nullptr;
    HRESULT hr = what->QueryInterface(kPressed, reinterpret_cast<void**>(&pressed.one));
    if (SUCCEEDED(hr)) hr = pressed->get_Arguments(&said);
    if (FAILED(hr)) {
      Log("what was pressed in message %d is not known: %lx", number_, static_cast<unsigned long>(hr));
      return S_OK;
    }
    const std::wstring button = Of(said);
    WindowsDeleteString(said);
    const bool asks = button.find(L'?') != std::wstring::npos;
    const std::string answer = asks ? Answer(what) : "";
    Choose(number_, asks && answer.empty() ? -1 : _wtoi(button.c_str()), answer);  // (without words: the person writes in the app)
    return S_OK;
  }

 private:
  // What the person wrote, or "".
  static std::string Answer(IInspectable* what) {
    Held<Pressed2> pressed;
    Held<IInspectable> all, one;
    Held<Fields> fields;
    Held<ABI::Windows::Foundation::IPropertyValue> value;
    const Name name(L"answer");
    HSTRING text = nullptr;
    if (FAILED(what->QueryInterface(kPressed2, reinterpret_cast<void**>(&pressed.one))) || FAILED(pressed->get_UserInput(&all.one)) || !all.one ||
        FAILED(all->QueryInterface(kFields, reinterpret_cast<void**>(&fields.one))) || FAILED(fields->Lookup(name.text, &one.one)) || !one.one ||
        FAILED(one->QueryInterface(kValue, reinterpret_cast<void**>(&value.one))) || FAILED(value->GetString(&text))) {
      return "";
    }
    const std::wstring words = Of(text);
    WindowsDeleteString(text);
    return Utf8(words);
  }

  const IID kind_;
  const int number_;
  std::atomic<ULONG> count_{1};
};

std::wstring Escaped(const std::wstring& text) {
  std::wstring all;
  for (size_t i = 0; i < text.size() && i < 4000; i++) {
    const wchar_t c = text[i];
    const bool first = c >= 0xD800 && c < 0xDC00, second = c >= 0xDC00 && c < 0xE000;
    if (first && i + 1 < text.size() && text[i + 1] >= 0xDC00 && text[i + 1] < 0xE000) {
      all += c;
      all += text[++i];
    } else if (first || second || c == 0xFFFE || c == 0xFFFF || (c < 32 && c != L'\n' && c != L'\t')) {
      all += L' ';  // (no letter of XML)
    } else if (c == L'&') {
      all += L"&amp;";
    } else if (c == L'<') {
      all += L"&lt;";
    } else if (c == L'>') {
      all += L"&gt;";
    } else if (c == L'"') {
      all += L"&quot;";
    } else {
      all += c;
    }
  }
  return all;
}

// The picture of the app, as its window has it.
HRESULT SavePicture(HWND window, const std::wstring& place) {
  constexpr CLSID kFactory = {0xcacaf262, 0x9370, 0x4615, {0xa1, 0x3b, 0x9f, 0x55, 0x39, 0xda, 0x4c, 0x0a}};
  constexpr IID kFactoryIs = {0xec5ec8a9, 0xc395, 0x4314, {0x9c, 0x77, 0x54, 0xd7, 0xa9, 0x35, 0xff, 0x70}};
  constexpr GUID kPng = {0x1b7cfaf4, 0x713f, 0x473c, {0xbb, 0xcd, 0x61, 0x37, 0x42, 0x5f, 0xae, 0xaf}};
  GUID pixels = {0x6fddc324, 0x4e03, 0x4bfe, {0xb1, 0x85, 0x3d, 0x77, 0x76, 0x8d, 0xc9, 0x0f}};  // blue, green, red, alpha
  DWORD_PTR icon = 0;
  if (!SendMessageTimeoutW(window, WM_GETICON, ICON_BIG, 0, SMTO_ABORTIFHUNG, 1000, &icon) || !icon) return HRESULT_FROM_WIN32(ERROR_NOT_FOUND);
  Held<IWICImagingFactory> factory;
  Held<IWICBitmap> bitmap;
  Held<IWICStream> stream;
  Held<IWICBitmapEncoder> encoder;
  Held<IWICBitmapFrameEncode> frame;
  UINT width = 0, height = 0;
  HRESULT hr = CoCreateInstance(kFactory, nullptr, CLSCTX_INPROC_SERVER, kFactoryIs, reinterpret_cast<void**>(&factory.one));
  if (SUCCEEDED(hr)) hr = factory->CreateBitmapFromHICON(reinterpret_cast<HICON>(icon), &bitmap.one);
  if (SUCCEEDED(hr)) hr = bitmap->GetSize(&width, &height);
  if (SUCCEEDED(hr)) hr = factory->CreateStream(&stream.one);
  if (SUCCEEDED(hr)) hr = stream->InitializeFromFilename(place.c_str(), GENERIC_WRITE);
  if (SUCCEEDED(hr)) hr = factory->CreateEncoder(kPng, nullptr, &encoder.one);
  if (SUCCEEDED(hr)) hr = encoder->Initialize(stream.one, WICBitmapEncoderNoCache);
  if (SUCCEEDED(hr)) hr = encoder->CreateNewFrame(&frame.one, nullptr);
  if (SUCCEEDED(hr)) hr = frame->Initialize(nullptr);
  if (SUCCEEDED(hr)) hr = frame->SetSize(width, height);
  if (SUCCEEDED(hr)) hr = frame->SetPixelFormat(&pixels);
  if (SUCCEEDED(hr)) hr = frame->WriteSource(bitmap.one, nullptr);
  if (SUCCEEDED(hr)) hr = frame->Commit();
  if (SUCCEEDED(hr)) hr = encoder->Commit();
  return hr;
}

// (Windows shows no picture whose path begins with \\?\.)
std::wstring PictureOf(const std::wstring& id) {
  const std::wstring& root = HostRoot();
  return root.substr(root.compare(0, 4, L"\\\\?\\") == 0 ? 4 : 0) + L"\\data\\system\\messages\\" + id + L".png";
}

// Windows shall know whose messages these are.  (The window may get its picture a little after its first message.)
HRESULT SetName(const std::wstring& id, HWND window) {
  static bool named = false;
  if (named) return S_OK;
  wchar_t title[128] = L"";
  GetWindowTextW(window, title, 128);
  const std::wstring key = std::wstring(kNames) + L"\\" + id, place = PictureOf(id);
  LSTATUS e = RegSetKeyValueW(HKEY_CURRENT_USER, key.c_str(), L"DisplayName", REG_SZ, title, static_cast<DWORD>((wcslen(title) + 1) * sizeof(wchar_t)));
  if (e) return HRESULT_FROM_WIN32(e);
  CreateDirectoryW((HostRoot() + L"\\data\\system\\messages").c_str(), nullptr);
  const HRESULT hr = SavePicture(window, place);
  if (FAILED(hr)) {
    Log("the messages of %ls have no picture yet: %lx", title, static_cast<unsigned long>(hr));
    return S_OK;
  }
  named = true;
  e = RegSetKeyValueW(HKEY_CURRENT_USER, key.c_str(), L"IconUri", REG_SZ, place.c_str(), static_cast<DWORD>((place.size() + 1) * sizeof(wchar_t)));
  return HRESULT_FROM_WIN32(e);
}

// Once for this process.  (With g_lock.)
HRESULT Begin(const std::wstring& id, HWND window) {
  if (!g_id.empty()) return SetName(id, window);
  // Windows calls back on threads of its own, for as long as one thread stays that has said so.
  static const bool ready = [] {
    const HANDLE said = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    const HANDLE thread = CreateThread(nullptr, 1 << 16, [](void* event) -> DWORD {
      const HRESULT hr = RoInitialize(RO_INIT_MULTITHREADED);
      SetEvent(event);
      if (SUCCEEDED(hr)) Sleep(INFINITE);
      return 0;
    }, said, 0, nullptr);
    if (!thread) return false;
    WaitForSingleObject(said, INFINITE);
    CloseHandle(thread);
    CloseHandle(said);
    return true;
  }();
  if (!ready) return E_FAIL;
  HRESULT hr = SetName(id, window);
  const Name manager(kManager), name(id.c_str());
  Held<Tellers> tellers;
  Held<Tellers2> more;
  Teller* teller = nullptr;
  Shown* shown = nullptr;
  if (SUCCEEDED(hr)) hr = RoGetActivationFactory(manager.text, kTellers, reinterpret_cast<void**>(&tellers.one));
  if (SUCCEEDED(hr)) hr = tellers->QueryInterface(kTellers2, reinterpret_cast<void**>(&more.one));
  if (SUCCEEDED(hr)) hr = more->get_History(&shown);
  if (SUCCEEDED(hr)) hr = tellers->CreateToastNotifierWithId(name.text, &teller);
  if (FAILED(hr)) {
    if (shown) shown->Release();
    return hr;
  }
  shown->ClearWithId(name.text);  // (of a process that was ended: nobody would hear what is pressed there)
  g_teller = teller;
  g_shown = shown;
  g_id = id;
  return S_OK;
}

void Drop(int number) {  // (with g_lock)
  if (const auto old = g_all.find(number); old != g_all.end()) {
    old->second->Release();
    g_all.erase(old);
  }
}

// The face of who writes, or the cover of what plays: the app wrote it down before it told (Notices.saveFace).
std::wstring FaceOf(const std::string& app, int number) {
  const std::wstring place = HostRoot() + L"\\data\\system\\boxes\\" + Wide(app) + L"\\face-" + std::to_wstring(number) + L".png";
  if (GetFileAttributesW(place.c_str()) == INVALID_FILE_ATTRIBUTES) return L"";
  std::wstring name = L"file:///";
  for (wchar_t c : place.substr(place.compare(0, 4, L"\\\\?\\") == 0 ? 4 : 0)) {
    if (c == L'%' || c == L'#' || c == L' ') {
      name += c == L'%' ? L"%25" : c == L'#' ? L"%23" : L"%20";
    } else {
      name += c == L'\\' ? L'/' : c;
    }
  }
  return name;
}

HRESULT Show(const std::string& app, int number, const std::vector<std::string>& words) {
  std::wstring fields, buttons;
  for (size_t i = 2; i < words.size() && i < 7; i++) {  // (Windows shows five)
    const bool asks = !words[i].empty() && words[i][0] == kAsksForWords;
    const std::wstring name = Escaped(Wide(asks ? words[i].substr(1) : words[i]));
    if (asks && fields.empty()) fields = L"<input id=\"answer\" type=\"text\" placeHolderContent=\"" + name + L"\"/>";
    buttons += L"<action content=\"" + name + L"\" arguments=\"" + std::to_wstring(i - 2) + (asks ? L"?\" hint-inputId=\"answer\"/>" : L"\"/>");
  }
  std::wstring text = L"<toast launch=\"-1\"><visual><binding template=\"ToastGeneric\"><text>" + Escaped(Wide(words[0])) + L"</text>";
  if (!words[1].empty()) text += L"<text>" + Escaped(Wide(words[1])) + L"</text>";
  if (const std::wstring face = FaceOf(app, number); !face.empty()) text += L"<image placement=\"appLogoOverride\" hint-crop=\"circle\" src=\"" + Escaped(face) + L"\"/>";
  text += L"</binding></visual>";
  if (!buttons.empty()) text += L"<actions>" + fields + buttons + L"</actions>";
  text += L"</toast>";

  const Name of_xml(L"Windows.Data.Xml.Dom.XmlDocument"), of_message(L"Windows.UI.Notifications.ToastNotification"), all(text.c_str()), group(L"notices");
  const std::wstring tag = std::to_wstring(number);
  const Name name(tag.c_str());
  Held<IInspectable> made;
  Held<XmlIn> in;
  Held<Xml> xml;
  Held<Messages> messages;
  Held<MessageTag> tags;
  Message* message = nullptr;
  HRESULT hr = RoActivateInstance(of_xml.text, &made.one);
  if (SUCCEEDED(hr)) hr = made->QueryInterface(kXmlIn, reinterpret_cast<void**>(&in.one));
  if (SUCCEEDED(hr)) hr = in->LoadXml(all.text);
  if (SUCCEEDED(hr)) hr = made->QueryInterface(kXml, reinterpret_cast<void**>(&xml.one));
  if (SUCCEEDED(hr)) hr = RoGetActivationFactory(of_message.text, kMessages, reinterpret_cast<void**>(&messages.one));
  if (SUCCEEDED(hr)) hr = messages->CreateToastNotification(xml.one, &message);
  if (FAILED(hr)) return hr;
  Held<Hears> pressed, failed;
  pressed.one = new Hears(kHearsPressed, number);
  failed.one = new Hears(kHearsFailed, number);
  int64_t token;
  hr = message->add_Activated(pressed.one, &token);
  if (SUCCEEDED(hr)) hr = message->add_Failed(failed.one, &token);
  if (SUCCEEDED(hr)) hr = message->QueryInterface(kMessageTag, reinterpret_cast<void**>(&tags.one));
  if (SUCCEEDED(hr)) hr = tags->put_Tag(name.text);
  if (SUCCEEDED(hr)) hr = tags->put_Group(group.text);
  if (SUCCEEDED(hr)) hr = g_teller->Show(message);
  if (FAILED(hr)) {
    message->Release();
    return hr;
  }
  Drop(number);
  g_all[number] = message;
  return S_OK;
}

}  // namespace

bool MessageShow(HWND window, const std::string& app, int number, const std::vector<std::string>& words) {
  if (words.size() < 2 || !window || app.empty()) return false;
  Lock lock(&g_lock);
  HRESULT hr = Begin(NameOfBox(app), window);
  if (SUCCEEDED(hr)) hr = Show(app, number, words);
  if (FAILED(hr)) Log("Windows does not take a message of %s: %lx", app.c_str(), static_cast<unsigned long>(hr));
  return SUCCEEDED(hr);
}

void MessageGone(int number) {
  Lock lock(&g_lock);
  if (g_all.find(number) == g_all.end()) return;
  const std::wstring tag = std::to_wstring(number);
  const Name name(tag.c_str()), group(L"notices"), id(g_id.c_str());
  g_shown->RemoveGroupedTagWithId(name.text, group.text, id.text);  // (it may be away already: the person cleared it)
  Drop(number);
}

void MessagesEnd() {
  if (!TryAcquireSRWLockExclusive(&g_lock)) return;  // the process ends, maybe in the middle of something
  if (!g_id.empty()) g_shown->ClearWithId(Name(g_id.c_str()).text);
  ReleaseSRWLockExclusive(&g_lock);
}

bool ForgetMessages(const std::wstring& id) {
  const LSTATUS e = RegDeleteTreeW(HKEY_CURRENT_USER, (std::wstring(kNames) + L"\\" + id).c_str());
  DeleteFileW(PictureOf(id).c_str());
  if (e && e != ERROR_FILE_NOT_FOUND) Log("the name of the messages of %ls stays: %ld", id.c_str(), e);
  return !e || e == ERROR_FILE_NOT_FOUND;
}

std::vector<std::wstring> MessageNames(const std::wstring& phone) {
  std::vector<std::wstring> all;
  HKEY key;
  if (RegOpenKeyExW(HKEY_CURRENT_USER, kNames, 0, KEY_READ, &key)) return all;
  wchar_t name[256];
  for (DWORD i = 0, n = 256; !RegEnumKeyExW(key, i, name, &n, nullptr, nullptr, nullptr, nullptr); i++, n = 256) {
    if (wcsncmp(name, phone.c_str(), phone.size()) == 0) all.push_back(name);
  }
  RegCloseKey(key);
  return all;
}
