// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Files and words that the person drags from another program of Windows into the window of an app.
//
// The window belongs to a process in a box, which may read none of these files, and what it says of a drop is only its
// word.  So it only notices that something is dragged over it (Hover), and asks the process outside.  That one puts a
// window that nobody sees over the one of the app, for as long as the button of the mouse is down: the drop itself
// happens there, and Windows tells it what the person let go.  The app gets these files, and no others.
#include "engine.h"

#include <ole2.h>
#include <shellapi.h>
#include <shellscalingapi.h>

#include <atomic>

namespace {

constexpr UINT kMostFiles = 500;
constexpr DWORD kPatience = 3000;  // until the mouse is over the window that takes it
constexpr size_t kMostWords = 1 << 20;

bool Holds(IDataObject* data, CLIPFORMAT format) {
  FORMATETC wanted = {format, nullptr, DVASPECT_CONTENT, -1, TYMED_HGLOBAL};
  return data && data->QueryGetData(&wanted) == S_OK;
}

class Target : public IDropTarget {
 public:
  Target(HWND app, Dropped* out) : app_(app), out_(out) {}

  HRESULT STDMETHODCALLTYPE QueryInterface(REFIID id, void** it) override {
    const bool known = IsEqualIID(id, IID_IUnknown) || IsEqualIID(id, IID_IDropTarget);
    *it = known ? this : nullptr;
    return known ? S_OK : E_NOINTERFACE;
  }
  // (It lives as long as the window, which is longer than anybody can hold it.)
  ULONG STDMETHODCALLTYPE AddRef() override { return 1; }
  ULONG STDMETHODCALLTYPE Release() override { return 1; }

  HRESULT STDMETHODCALLTYPE DragEnter(IDataObject* data, DWORD, POINTL, DWORD* effect) override {
    inside = true;
    good_ = Holds(data, CF_HDROP) || Holds(data, CF_UNICODETEXT);
    return Answer(effect);
  }
  HRESULT STDMETHODCALLTYPE DragOver(DWORD, POINTL, DWORD* effect) override { return Answer(effect); }
  HRESULT STDMETHODCALLTYPE DragLeave() override {
    over = true;
    return S_OK;
  }
  HRESULT STDMETHODCALLTYPE Drop(IDataObject* data, DWORD, POINTL where, DWORD* effect) override {
    over = true;
    Answer(effect);
    if (*effect == DROPEFFECT_NONE) return S_OK;
    POINT p = {where.x, where.y};
    ScreenToClient(app_, &p);
    out_->x = p.x;
    out_->y = p.y;
    if (!Files(data)) Words(data);
    return S_OK;
  }

  bool inside = false, over = false;

 private:
  // A copy: what the person drags stays where it is.
  HRESULT Answer(DWORD* effect) {
    *effect = good_ ? *effect & DROPEFFECT_COPY : DROPEFFECT_NONE;
    return S_OK;
  }

  bool Files(IDataObject* data) {
    FORMATETC wanted = {CF_HDROP, nullptr, DVASPECT_CONTENT, -1, TYMED_HGLOBAL};
    STGMEDIUM got = {};
    if (data->GetData(&wanted, &got) != S_OK) return false;
    out_->places = PlacesOf(got.hGlobal);
    ReleaseStgMedium(&got);
    return !out_->places.empty();
  }

  void Words(IDataObject* data) {
    FORMATETC wanted = {CF_UNICODETEXT, nullptr, DVASPECT_CONTENT, -1, TYMED_HGLOBAL};
    STGMEDIUM got = {};
    if (data->GetData(&wanted, &got) != S_OK) return;
    if (const auto* text = static_cast<const wchar_t*>(GlobalLock(got.hGlobal))) {
      const size_t most = std::min(GlobalSize(got.hGlobal) / sizeof *text, kMostWords);
      out_->words.assign(text, wcsnlen(text, most));
      GlobalUnlock(got.hGlobal);
    }
    ReleaseStgMedium(&got);
  }

  HWND app_;
  Dropped* out_;
  bool good_ = false;
};

struct Waiting {
  HWND app;
  Dropped* out;
};

bool ButtonDown() { return GetAsyncKeyState(VK_LBUTTON) < 0 || GetAsyncKeyState(VK_RBUTTON) < 0; }

DWORD WINAPI Cover(void* argument) {
  const Waiting& w = *static_cast<Waiting*>(argument);
  SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
  if (FAILED(OleInitialize(nullptr))) return 1;
  WNDCLASSEXW c = {};
  c.cbSize = sizeof c;
  c.lpfnWndProc = DefWindowProcW;
  c.hInstance = GetModuleHandleW(nullptr);
  c.lpszClassName = L"AndroidEngineDrop";
  RegisterClassExW(&c);
  RECT r = {};
  GetClientRect(w.app, &r);
  MapWindowPoints(w.app, nullptr, reinterpret_cast<POINT*>(&r), 2);
  const HWND window = CreateWindowExW(WS_EX_LAYERED | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE, c.lpszClassName, L"", WS_POPUP, r.left, r.top,
                                      r.right - r.left, r.bottom - r.top, nullptr, nullptr, c.hInstance, nullptr);
  if (window) {
    Target target(w.app, w.out);
    SetLayeredWindowAttributes(window, 0, 1, LWA_ALPHA);  // (with 0 the mouse would not find it)
    const HRESULT good = RegisterDragDrop(window, &target);
    if (FAILED(good)) Log("nothing can be dropped: %lx", static_cast<unsigned long>(good));
    // Right over the app, and under what lies over the app.
    const HWND before = GetWindow(w.app, GW_HWNDPREV);
    SetWindowPos(window, before ? before : HWND_TOP, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_SHOWWINDOW);
    const uint64_t since = GetTickCount64();
    int up = 0;
    while (SUCCEEDED(good) && !target.over && IsWindow(w.app)) {
      MsgWaitForMultipleObjects(0, nullptr, FALSE, 50, QS_ALLINPUT);
      for (MSG m; PeekMessageW(&m, nullptr, 0, 0, PM_REMOVE);) DispatchMessageW(&m);
      if (target.inside) continue;
      up = ButtonDown() ? 0 : up + 1;
      if (up > 2 || GetTickCount64() - since > kPatience) break;
    }
    Log("what was dragged over the app: %zu files, %zu letters%s, after %llu ms", w.out->places.size(), w.out->words.size(),
        target.over ? "" : target.inside ? ", and the app is gone" : ", it never came to the window that takes it", GetTickCount64() - since);
    RevokeDragDrop(window);
    DestroyWindow(window);
  } else {
    Log("no window to drop on: error %lu", GetLastError());
  }
  OleUninitialize();
  return 0;
}

// In the window of the app: it only says that something comes.
class Hover : public IDropTarget {
 public:
  explicit Hover(void (*tell)(void*), void* whom) : tell_(tell), whom_(whom) {}
  HRESULT STDMETHODCALLTYPE QueryInterface(REFIID id, void** it) override {
    const bool known = IsEqualIID(id, IID_IUnknown) || IsEqualIID(id, IID_IDropTarget);
    *it = known ? this : nullptr;
    return known ? S_OK : E_NOINTERFACE;
  }
  ULONG STDMETHODCALLTYPE AddRef() override { return 1; }
  ULONG STDMETHODCALLTYPE Release() override { return 1; }
  HRESULT STDMETHODCALLTYPE DragEnter(IDataObject*, DWORD, POINTL, DWORD* effect) override {
    *effect &= DROPEFFECT_COPY;
    Log("something of another program is dragged over the window");
    tell_(whom_);
    return S_OK;
  }
  HRESULT STDMETHODCALLTYPE DragOver(DWORD, POINTL, DWORD* effect) override {
    *effect &= DROPEFFECT_COPY;
    return S_OK;
  }
  HRESULT STDMETHODCALLTYPE DragLeave() override { return S_OK; }
  HRESULT STDMETHODCALLTYPE Drop(IDataObject*, DWORD, POINTL, DWORD* effect) override {  // (the other window did not come in time)
    *effect = DROPEFFECT_NONE;
    return S_OK;
  }

 private:
  void (*tell_)(void*);
  void* whom_;
};

}  // namespace

// The files that lie in a CF_HDROP, which is what the Explorer copies and drags.
std::vector<std::wstring> PlacesOf(HGLOBAL memory) {
  const HDROP all = static_cast<HDROP>(memory);
  const UINT count = std::min(DragQueryFileW(all, 0xFFFFFFFF, nullptr, 0), kMostFiles);
  std::vector<std::wstring> places;
  for (UINT i = 0; i < count; i++) {
    std::wstring place(DragQueryFileW(all, i, nullptr, 0), 0);
    if (!place.empty() && DragQueryFileW(all, i, place.data(), static_cast<UINT>(place.size()) + 1)) places.push_back(place);
  }
  return places;
}

// Waits until the person let go, or went away with it.  Not in a box.
bool WaitForDrop(HWND app, Dropped* out) {
  static std::atomic<bool> waits = false;
  if (!app || waits.exchange(true)) return false;
  Waiting w = {app, out};
  const HANDLE thread = CreateThread(nullptr, 1 << 20, Cover, &w, 0, nullptr);
  if (thread) {
    Waits waiting;
    WaitForSingleObject(thread, INFINITE);
    CloseHandle(thread);
  }
  waits = false;
  return !out->places.empty() || !out->words.empty();
}

// On the thread of the window, once.
void NoticeDrags(HWND window, void (*tell)(void*), void* whom) {
  HRESULT good = OleInitialize(nullptr);
  if (SUCCEEDED(good)) good = RegisterDragDrop(window, new Hover(tell, whom));
  if (FAILED(good)) Log("the window does not notice what is dragged over it: %lx", static_cast<unsigned long>(good));
}
