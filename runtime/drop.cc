// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Files and words that the person drags from another program of Windows into the window of an app.
//
// The window belongs to a process in a box.  It may read none of these files, and the program that drags cannot even
// call it (OLE does not get into a box: nothing ever arrived there).  So the process outside does it.  Windows tells it
// when another program takes the mouse, which is how dragging begins, and as long as the button is down it holds a window
// that nobody sees over the one of the app: the drop itself happens there, and Windows tells it what the person let go.
// The app gets these files, and no others.  While nobody holds the mouse nothing of this runs.
#include "engine.h"

#include <ole2.h>
#include <shellapi.h>
#include <shellscalingapi.h>

#include <atomic>
#include <utility>

namespace {

constexpr UINT kMostFiles = 500;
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

bool ButtonDown() { return GetAsyncKeyState(VK_LBUTTON) < 0 || GetAsyncKeyState(VK_RBUTTON) < 0; }

constexpr wchar_t kClass[] = L"AndroidEngineDrop";

// Until the person let go, or went on with it to another window.  True: something is in *out.
bool Cover(HWND app, Dropped* out) {
  RECT r = {};
  GetClientRect(app, &r);
  MapWindowPoints(app, nullptr, reinterpret_cast<POINT*>(&r), 2);
  const HWND window = CreateWindowExW(WS_EX_LAYERED | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE, kClass, L"", WS_POPUP, r.left, r.top,
                                      r.right - r.left, r.bottom - r.top, nullptr, nullptr, GetModuleHandleW(nullptr), nullptr);
  if (window) {
    Target target(app, out);
    SetLayeredWindowAttributes(window, 0, 1, LWA_ALPHA);  // (with 0 the mouse would not find it)
    const HRESULT good = RegisterDragDrop(window, &target);
    if (FAILED(good)) Log("nothing can be dropped: %lx", static_cast<unsigned long>(good));
    // Right over the app, and under what lies over the app.
    const HWND before = GetWindow(app, GW_HWNDPREV);
    SetWindowPos(window, before ? before : HWND_TOP, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_SHOWWINDOW);
    int up = 0;
    while (SUCCEEDED(good) && !target.over && IsWindow(app)) {
      MsgWaitForMultipleObjects(0, nullptr, FALSE, 50, QS_ALLINPUT);
      for (MSG m; PeekMessageW(&m, nullptr, 0, 0, PM_REMOVE);) DispatchMessageW(&m);
      if (target.inside) continue;
      up = ButtonDown() ? 0 : up + 1;
      if (up > 2) break;
    }
    if (target.inside) Log("dragged over the app: %zu files, %zu letters", out->places.size(), out->words.size());
    RevokeDragDrop(window);
    DestroyWindow(window);
  } else {
    Log("no window to drop on: error %lu", GetLastError());
  }
  return !out->places.empty() || !out->words.empty();
}

std::atomic<HWND> g_app;  // its window
SRWLOCK g_lock = SRWLOCK_INIT;
Dropped g_dropped;

bool Over(HWND app) {
  POINT p;
  if (!GetCursorPos(&p)) return false;
  const HWND there = WindowFromPoint(p);
  return there && GetAncestor(there, GA_ROOT) == app;
}

// Whether OLE of the other program holds the mouse: then something is dragged.
bool Drags(HWND window) {
  wchar_t name[32] = L"";
  GetClassNameW(window, name, 32);
  return wcscmp(name, L"CLIPBRDWNDCLASS") == 0;
}

// Another program took the mouse.  (Mostly for a click of its own, and then this ends with the click.)
void Follow(HWND from) {
  bool drags = Drags(from);
  for (int up = 0; up < 3;) {
    const HWND app = g_app;
    if (!app || !IsWindowVisible(app) || IsIconic(app)) return;
    if (drags || Over(app)) {
      Dropped d;
      if (Cover(app, &d)) {
        {
          Lock lock(&g_lock);
          g_dropped = std::move(d);
        }
        PostMessageW(app, kDropped, 0, 0);
        return;
      }
    }
    up = ButtonDown() ? 0 : up + 1;
    MsgWaitForMultipleObjects(0, nullptr, FALSE, 60, QS_ALLINPUT);
    for (MSG m; PeekMessageW(&m, nullptr, 0, 0, PM_REMOVE);) {
      if (m.message == WM_APP) drags = drags || Drags(reinterpret_cast<HWND>(m.wParam));
      else DispatchMessageW(&m);
    }
  }
}

void CALLBACK Begins(HWINEVENTHOOK, DWORD, HWND window, LONG, LONG, DWORD, DWORD) {
  DWORD whose = 0, own = 0;
  GetWindowThreadProcessId(window, &whose);
  GetWindowThreadProcessId(g_app, &own);
  if (window && whose != own) PostThreadMessageW(GetCurrentThreadId(), WM_APP, reinterpret_cast<WPARAM>(window), 0);
}

DWORD WINAPI Watch(void*) {
  SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
  if (FAILED(OleInitialize(nullptr))) return 1;
  WNDCLASSEXW c = {};
  c.cbSize = sizeof c;
  c.lpfnWndProc = DefWindowProcW;
  c.hInstance = GetModuleHandleW(nullptr);
  c.lpszClassName = kClass;
  RegisterClassExW(&c);
  if (!SetWinEventHook(EVENT_SYSTEM_CAPTURESTART, EVENT_SYSTEM_CAPTURESTART, nullptr, Begins, 0, 0, WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS)) {
    Log("nothing can be dragged into the window: error %lu", GetLastError());
    return 1;
  }
  for (MSG m; GetMessageW(&m, nullptr, 0, 0) > 0;) {
    if (m.message == WM_APP) Follow(reinterpret_cast<HWND>(m.wParam));
    else DispatchMessageW(&m);
  }
  return 0;
}

}  // namespace


// The files that lie in a CF_HDROP, which is what the Explorer copies and drags.
std::vector<std::wstring> PlacesOf(HGLOBAL memory) {
  const HDROP all = static_cast<HDROP>(memory);
  const UINT count = std::min(DragQueryFileW(all, 0xFFFFFFFF, nullptr, 0), kMostFiles);
  std::vector<std::wstring> places;
  for (UINT i = 0; i < count; i++) {
    std::wstring place(DragQueryFileW(all, i, nullptr, 0), 0);
    if (place.empty() || !DragQueryFileW(all, i, place.data(), static_cast<UINT>(place.size()) + 1)) continue;
    // As Windows itself writes it: another program may give "a/b" or "a\.\b", and what is lent to a box (Given) is compared letter by letter.
    std::wstring whole(GetFullPathNameW(place.c_str(), 0, nullptr, nullptr), 0);
    if (whole.empty()) continue;
    whole.resize(GetFullPathNameW(place.c_str(), static_cast<DWORD>(whole.size()), whole.data(), nullptr));
    if (!whole.empty()) places.push_back(whole);
  }
  return places;
}

void WatchDrops(HWND app) {
  static std::atomic<bool> watches = false;
  g_app = app;
  if (app && !watches.exchange(true)) CloseHandle(CreateThread(nullptr, 1 << 20, Watch, nullptr, 0, nullptr));
}

bool TakeDropped(Dropped* out) {
  Lock lock(&g_lock);
  *out = std::exchange(g_dropped, {});
  return !out->places.empty() || !out->words.empty();
}
