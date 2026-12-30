// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What plays in an app is in the controls of Windows for music and films, as that of any other player: its name, its
// picture, and the buttons, those of a keyboard or of headphones too, also while the window is behind others.
#include "ask_windows.h"

#include <shcore.h>
#include <shlwapi.h>

#include <string>

namespace {

// What the headers do not have (Windows.Media and Windows.Storage.Streams).
struct Now : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE get_Type(int32_t*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_Type(int32_t type) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_AppMediaId(HSTRING*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_AppMediaId(HSTRING) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_Thumbnail(IInspectable**) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_Thumbnail(IInspectable* picture) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_MusicProperties(IInspectable** music) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_VideoProperties(IInspectable**) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_ImageProperties(IInspectable**) = 0;
  virtual HRESULT STDMETHODCALLTYPE CopyFromFileAsync(int32_t, IInspectable*, IInspectable**) = 0;
  virtual HRESULT STDMETHODCALLTYPE ClearAll() = 0;
  virtual HRESULT STDMETHODCALLTYPE Update() = 0;
};
struct Controls : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE get_PlaybackStatus(int32_t*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_PlaybackStatus(int32_t status) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_DisplayUpdater(Now** now) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_SoundLevel(int32_t*) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsPlayEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsPlayEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsStopEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsStopEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsPauseEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsPauseEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsRecordEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsRecordEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsFastForwardEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsFastForwardEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsRewindEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsRewindEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsPreviousEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsPreviousEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsNextEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsNextEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsChannelUpEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsChannelUpEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_IsChannelDownEnabled(boolean*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_IsChannelDownEnabled(boolean) = 0;
  virtual HRESULT STDMETHODCALLTYPE add_ButtonPressed(IUnknown* heard, int64_t* token) = 0;
  virtual HRESULT STDMETHODCALLTYPE remove_ButtonPressed(int64_t token) = 0;
};
struct OfWindow : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE GetForWindow(HWND window, REFIID id, void** controls) = 0;
};
struct Music : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE get_Title(HSTRING*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_Title(HSTRING title) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_AlbumArtist(HSTRING*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_AlbumArtist(HSTRING) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_Artist(HSTRING*) = 0;
  virtual HRESULT STDMETHODCALLTYPE put_Artist(HSTRING artist) = 0;
};
struct Button : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE get_Button(int32_t* button) = 0;
};
struct References : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE CreateFromFile(IInspectable*, IInspectable**) = 0;
  virtual HRESULT STDMETHODCALLTYPE CreateFromUri(IInspectable*, IInspectable**) = 0;
  virtual HRESULT STDMETHODCALLTYPE CreateFromStream(IUnknown* stream, IInspectable** reference) = 0;
};

constexpr IID kControls = {0x99fa3ff4, 0x1742, 0x42a6, {0x90, 0x2e, 0x08, 0x7d, 0x41, 0xf9, 0x65, 0xec}};
constexpr IID kOfWindow = {0xddb0472d, 0xc911, 0x4a1f, {0x86, 0xd9, 0xdc, 0x3d, 0x71, 0xa9, 0x5f, 0x5a}};
constexpr IID kMusic = {0x6bbf0c59, 0xd0a0, 0x4d26, {0x92, 0xa0, 0xf9, 0x78, 0xe1, 0xd1, 0x8e, 0x7b}};
constexpr IID kButton = {0xb7f47116, 0xa56f, 0x4dc8, {0x9e, 0x11, 0x92, 0x03, 0x1f, 0x4a, 0x87, 0xc2}};
constexpr IID kReferences = {0x857309dc, 0x3fbf, 0x4e7d, {0x98, 0x6f, 0xef, 0x3b, 0x1a, 0x07, 0xa9, 0x64}};
constexpr IID kStream = {0x905a0fe1, 0xbc53, 0x11df, {0x8c, 0x49, 0x00, 0x1e, 0x4f, 0xc6, 0x86, 0xda}};
constexpr IID kHears = {0x0557e996, 0x7b23, 0x5bae, {0xaa, 0x81, 0xea, 0x0d, 0x67, 0x11, 0x43, 0xa4}};
constexpr IID kAnyThread = {0x94ea2b94, 0xe9cc, 0x49e0, {0xc0, 0xff, 0xee, 0x64, 0xca, 0x8f, 0x5b, 0x90}};
constexpr IID kUnknown = {0x00000000, 0, 0, {0xc0, 0, 0, 0, 0, 0, 0, 0x46}};

struct Hears : IUnknown {
  virtual HRESULT STDMETHODCALLTYPE Invoke(Controls*, Button* button) = 0;
};
class Heard final : public Hears {
 public:
  Heard(void (*pressed)(void*, int), void* self) : pressed_(pressed), self_(self) {}
  HRESULT STDMETHODCALLTYPE QueryInterface(REFIID id, void** out) override {
    const bool known = IsEqualIID(id, kUnknown) || IsEqualIID(id, kAnyThread) || IsEqualIID(id, kHears);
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
  HRESULT STDMETHODCALLTYPE Invoke(Controls*, Button* what) override {
    Held<Button> own;
    int32_t button = -1;
    if (SUCCEEDED(what->QueryInterface(kButton, reinterpret_cast<void**>(&own.one))) && SUCCEEDED(own->get_Button(&button))) pressed_(self_, button);
    return S_OK;
  }

 private:
  void (*pressed_)(void*, int);
  void* self_;
  std::atomic<ULONG> count_{1};
};

std::wstring Wide(const std::string& s) {
  const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
  std::wstring w(n, 0);
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), n);
  return w;
}

struct State {
  HWND window;
  int status, buttons;
  std::string title, artist, picture;
  void (*pressed)(void*, int);
  void* self;
};

SRWLOCK g_lock = SRWLOCK_INIT;
CONDITION_VARIABLE g_more = CONDITION_VARIABLE_INIT;
State* g_next;  // what Windows does not know yet: only the newest counts
bool g_works;
std::atomic<bool> g_hears;

HRESULT Begin(const State& state, Controls** controls) {
  const Name name(L"Windows.Media.SystemMediaTransportControls");
  Held<OfWindow> all;
  HRESULT hr = RoGetActivationFactory(name.text, kOfWindow, reinterpret_cast<void**>(&all.one));
  if (SUCCEEDED(hr)) hr = all->GetForWindow(state.window, kControls, reinterpret_cast<void**>(controls));
  int64_t token;
  if (SUCCEEDED(hr)) {
    Heard* heard = new Heard(state.pressed, state.self);
    hr = (*controls)->add_ButtonPressed(heard, &token);
    heard->Release();
  }
  return hr;
}

HRESULT Picture(const std::string& png, IInspectable** reference) {
  Held<IStream> bytes;
  Held<IUnknown> stream;
  Held<References> all;
  const Name name(L"Windows.Storage.Streams.RandomAccessStreamReference");
  bytes.one = SHCreateMemStream(reinterpret_cast<const BYTE*>(png.data()), static_cast<UINT>(png.size()));
  if (!bytes.one) return E_OUTOFMEMORY;
  HRESULT hr = CreateRandomAccessStreamOverStream(bytes.one, BSOS_DEFAULT, kStream, reinterpret_cast<void**>(&stream.one));
  if (SUCCEEDED(hr)) hr = RoGetActivationFactory(name.text, kReferences, reinterpret_cast<void**>(&all.one));
  if (SUCCEEDED(hr)) hr = all->CreateFromStream(stream.one, reference);
  return hr;
}

HRESULT Tell(Controls* controls, const State& state) {
  enum { kPlay = 1, kPause = 2, kStop = 4, kNext = 8, kPrevious = 16, kForward = 32, kBack = 64 };  // as in Sessions.java
  const int can = state.buttons;
  controls->put_IsPlayEnabled((can & kPlay) != 0);
  controls->put_IsPauseEnabled((can & kPause) != 0);
  controls->put_IsStopEnabled((can & kStop) != 0);
  controls->put_IsNextEnabled((can & kNext) != 0);
  controls->put_IsPreviousEnabled((can & kPrevious) != 0);
  controls->put_IsFastForwardEnabled((can & kForward) != 0);
  controls->put_IsRewindEnabled((can & kBack) != 0);
  HRESULT hr = controls->put_IsEnabled(state.status != 0);
  if (SUCCEEDED(hr)) hr = controls->put_PlaybackStatus(state.status);
  Held<Now> now;
  if (SUCCEEDED(hr)) hr = controls->get_DisplayUpdater(&now.one);
  if (FAILED(hr)) return hr;
  if (state.status == 0) {
    now->ClearAll();
    return now->Update();
  }
  Held<IInspectable> some, picture;
  Held<Music> music;
  now->put_Type(1);  // music
  hr = now->get_MusicProperties(&some.one);
  if (SUCCEEDED(hr)) hr = some->QueryInterface(kMusic, reinterpret_cast<void**>(&music.one));
  if (FAILED(hr)) return hr;
  const std::wstring title = Wide(state.title), artist = Wide(state.artist);
  const Name name(title.c_str()), who(artist.c_str());
  music->put_Title(name.text);
  music->put_Artist(who.text);
  if (!state.picture.empty()) {
    const HRESULT why = Picture(state.picture, &picture.one);
    if (FAILED(why)) Log("what plays has no picture: %lx", static_cast<unsigned long>(why));
  }
  now->put_Thumbnail(picture.one);
  return now->Update();
}

DWORD WINAPI Work(void*) {
  RoInitialize(RO_INIT_MULTITHREADED);
  Controls* controls = nullptr;
  bool tried = false;
  for (;;) {
    State* state;
    {
      Lock lock(&g_lock);
      while (!g_next) SleepConditionVariableSRW(&g_more, &g_lock, INFINITE, 0);
      state = g_next;
      g_next = nullptr;
    }
    HRESULT hr = S_OK;
    if (!tried) {
      tried = true;
      hr = Begin(*state, &controls);
      if (FAILED(hr) && controls) {
        controls->Release();
        controls = nullptr;
      }
      if (FAILED(hr)) Log("Windows has no controls for what plays: %lx", static_cast<unsigned long>(hr));
    }
    if (controls) {
      hr = Tell(controls, *state);
      g_hears = SUCCEEDED(hr) && state->status != 0;
      Log("what plays: status %d, buttons %x, picture %zu: %lx", state->status, state->buttons, state->picture.size(), static_cast<unsigned long>(hr));
    }
    delete state;
  }
}

}  // namespace

void MediaNow(HWND window, int status, int buttons, std::string title, std::string artist, std::string picture, void (*pressed)(void*, int), void* self) {
  State* state = new State{window, status, buttons, std::move(title), std::move(artist), std::move(picture), pressed, self};
  Lock lock(&g_lock);
  delete g_next;
  g_next = state;
  if (!g_works) {
    const HANDLE thread = CreateThread(nullptr, 1 << 20, Work, nullptr, 0, nullptr);
    if (thread) CloseHandle(thread);
    g_works = thread != nullptr;
  }
  WakeConditionVariable(&g_more);
}

bool MediaHears() { return g_hears; }
