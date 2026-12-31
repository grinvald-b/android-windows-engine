// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// /dev/engine/window: a window of Windows, for the Android side.  Opening the
// file opens the window.  Writing gives it a picture, a title or an icon, and
// reading tells what the person did with it.  framework/java/engine/Desktop.java
// is the other side and has the same numbers.
//
// The window has a thread of its own, so it can always be moved and closed,
// even while the app is busy.
#include <dwmapi.h>
#include <shellapi.h>
#include <windowsx.h>

#include <algorithm>
#include <cmath>
#include <deque>

#include "engine.h"

namespace {

enum { kSize = 1, kTouch, kWheel, kKey, kText, kClose, kFocus, kOpen, kCopied, kNotice, kShown, kChanged, kHold, kFinger, kPinch, kMedia, kDrag, kSmall };  // Event::kind
enum { kPicture = 1, kTitle, kIcon, kMinimize, kPost, kSecret, kTurn, kPlays, kAwake, kShrink };  // Message::kind
enum { kDown, kUp, kMove, kCancel };                              // MotionEvent.ACTION_*

struct Event {
  int32_t kind, a, b, c, d, e;
  int64_t time;  // milliseconds, as SystemClock.uptimeMillis()
};
static_assert(sizeof(Event) == 32);

struct Message {
  int32_t kind, width, height, size;  // and then `size` bytes
};

constexpr int kFirstWidth = 400, kFirstHeight = 720, kLeast = 200;  // for 96 dots per inch
constexpr UINT kNewTitle = WM_APP, kNewIcon = WM_APP + 1, kNewNotice = WM_APP + 2, kTray = WM_APP + 3, kHide = WM_APP + 4, kFront = WM_APP + 5, kTurned = WM_APP + 6, kStay = WM_APP + 7, kSmaller = WM_APP + 8;
enum { kSmallFull, kSmallClosed, kSmallAway, kSmallHidden };  // how a small window ends, as in Pip.java
enum { kSmallLeft, kSmallOver, kSmallWanted };                // what Pip.java hears of it: the mouse, and that the app shall come
constexpr UINT_PTR kCloseTimer = 1;

// A notification of the app.  Message::width is its number; Message::height is one of kPost*;
// the rest is the title, the text and the names of its buttons, with a zero byte between them.
struct Notice {
  int id, how;
  std::vector<std::wstring> words;
  std::vector<std::string> said;  // the same words, for Windows (message.cc)
  bool told = false;              // Windows shows it as a message
};
enum { kPostLoud, kPostQuiet, kPostGone };   // quiet: only in the list, as when a download goes on
enum { kNoticeOpened = -1, kNoticeClosed = -2, kEndApp = -3 };  // Event::b; otherwise the number of a button

class Window : public File {
 public:
  Window() {
    ready_ = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    CloseHandle(CreateThread(nullptr, 1 << 20, Main, this, 0, nullptr));
    WaitForSingleObject(ready_, INFINITE);
  }

  int64_t Read(void* data, uint64_t size, int64_t) override {
    if (size < sizeof(Event)) return -kEINVAL;
    Lock lock(&lock_);
    while (events_.empty()) {
      if (flags & 04000) return -kEAGAIN;
      WaitChanged(&changed_, &lock_);
    }
    const size_t n = std::min<uint64_t>(size / sizeof(Event), events_.size());
    std::copy_n(events_.begin(), n, static_cast<Event*>(data));
    events_.erase(events_.begin(), events_.begin() + n);
    return n * sizeof(Event);
  }

  int64_t Write(const void* data, uint64_t size, int64_t) override {
    Message m;
    if (size < sizeof m) return -kEINVAL;
    memcpy(&m, data, sizeof m);
    if (m.size < 0 || size != sizeof m + m.size) return -kEINVAL;
    const uint8_t* rest = static_cast<const uint8_t*>(data) + sizeof m;
    const bool pixels = m.kind == kPicture || m.kind == kIcon;
    if (pixels && (m.width <= 0 || m.height <= 0 || m.width > 16384 || m.height > 16384 ||
                   m.size != static_cast<int64_t>(m.width) * m.height * 4)) {
      return -kEINVAL;
    }
    if (m.kind == kPicture) {
      {
        Lock lock(&lock_);
        picture_.resize(static_cast<size_t>(m.width) * m.height);
        Swap(rest, picture_.data(), picture_.size());
        width_ = m.width;
        height_ = m.height;
      }
      InvalidateRect(window_, nullptr, FALSE);
    } else if (m.kind == kIcon) {
      std::vector<uint32_t> icon(static_cast<size_t>(m.width) * m.height);
      Swap(rest, icon.data(), icon.size());
      HBITMAP color = CreateBitmap(m.width, m.height, 1, 32, icon.data());
      HBITMAP mask = CreateBitmap(m.width, m.height, 1, 1, nullptr);
      ICONINFO info = {TRUE, 0, 0, mask, color};
      PostMessageW(window_, kNewIcon, m.width > 32 ? ICON_BIG : ICON_SMALL,
                   reinterpret_cast<LPARAM>(CreateIconIndirect(&info)));
      DeleteObject(color);
      DeleteObject(mask);
    } else if (m.kind == kTitle) {
      const char* text = reinterpret_cast<const char*>(rest);
      const int n = MultiByteToWideChar(CP_UTF8, 0, text, m.size, nullptr, 0);
      wchar_t* title = new wchar_t[n + 1];
      MultiByteToWideChar(CP_UTF8, 0, text, m.size, title, n);
      title[n] = 0;
      PostMessageW(window_, kNewTitle, 0, reinterpret_cast<LPARAM>(title));
    } else if (m.kind == kPost) {
      Notice* notice = new Notice{m.width, m.height, {L""}, {""}};
      const char* text = reinterpret_cast<const char*>(rest);
      const int n = MultiByteToWideChar(CP_UTF8, 0, text, m.size, nullptr, 0);
      std::wstring all(n, 0);
      MultiByteToWideChar(CP_UTF8, 0, text, m.size, all.data(), n);
      for (wchar_t c : all) {
        if (c) {
          notice->words.back() += c;
        } else {
          notice->words.emplace_back();
        }
      }
      notice->words.resize(std::max<size_t>(notice->words.size(), 2));
      for (int i = 0; i < m.size; i++) {
        if (text[i]) {
          notice->said.back() += text[i];
        } else {
          notice->said.emplace_back();
        }
      }
      notice->said.resize(std::max<size_t>(notice->said.size(), 2));
      Lock lock(&lock_);
      telling_.push_back(notice);
      if (!tells_) CloseHandle(CreateThread(nullptr, 1 << 20, Tells, this, 0, nullptr));
      tells_ = true;
      WakeAllConditionVariable(&told_);
    } else if (m.kind == kMinimize) {
      if (m.width == 2) {
        PostMessageW(window_, kFront, 0, 0);  // an alarm clock rings
      } else if (m.width) {
        PostMessageW(window_, kHide, 0, 0);  // the app goes on without a window, next to the clock
      } else if (small_) {
        PostMessageW(window_, kSmaller, 0, kSmallAway);
      } else {
        ShowWindowAsync(window_, SW_MINIMIZE);
      }
    } else if (m.kind == kPlays) {  // a title, who plays it, and a picture, with a zero byte between them
      const char* text = reinterpret_cast<const char*>(rest);
      std::string part[2];
      int at = 0;
      for (std::string& one : part) {
        while (at < m.size && text[at]) one += text[at++];
        at++;
      }
      MediaNow(window_, m.width, m.height, part[0], part[1], at < m.size ? std::string(text + at, m.size - at) : std::string(),
               [](void* self, int button) { static_cast<Window*>(self)->Tell(kMedia, button); }, this);
    } else if (m.kind == kTurn) {
      // Not only posted: when the app goes on, the window has its new size and has said it.
      DWORD_PTR done = 0;
      if (!SendMessageTimeoutW(window_, kTurned, m.width, 0, SMTO_NORMAL, 2000, &done)) Log("the window does not turn: %lu", GetLastError());
    } else if (m.kind == kShrink) {
      PostMessageW(window_, kSmaller, static_cast<WPARAM>(m.width), m.height);
    } else if (m.kind == kAwake) {
      PostMessageW(window_, kStay, m.width, 0);  // (Windows keeps it for the thread that asks, and that of the window stays)
    } else if (m.kind == kSecret) {  // what the app shows is only for the eye: pictures and films of the screen have black there
      DWORD now = WDA_NONE;
      if (!SetWindowDisplayAffinity(window_, m.width ? WDA_MONITOR : WDA_NONE) || !GetWindowDisplayAffinity(window_, &now)) {
        Log("the window cannot be kept from pictures: %lu", GetLastError());
      } else {
        Log("pictures of the screen show %s", now == WDA_NONE ? "the window" : "black in place of the window");
      }
    } else {
      return -kEINVAL;
    }
    return size;
  }

  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 2;
    out->nlink = 1;
    out->mode = 0020666;
    out->rdev = 0x0A00 | 200;
    out->blksize = 4096;
    return 0;
  }

  int Poll(int events) override {
    Lock lock(&lock_);
    return (events_.empty() ? 4 : 5) & events;
  }

 private:
  static void Swap(const uint8_t* from, uint32_t* to, size_t count) {  // RGBA to BGRA
    for (size_t i = 0; i < count; i++) {
      uint32_t v;
      memcpy(&v, from + 4 * i, 4);
      to[i] = (v & 0xFF00FF00) | (v >> 16 & 0xFF) | (v & 0xFF) << 16;
    }
  }

  void Tell(int kind, int a = 0, int b = 0, int c = 0, int d = 0, int e = 0) {
    const Event event = {kind, a, b, c, d, e, static_cast<int64_t>(Nanoseconds(1) / 1000000)};
    {
      Lock lock(&lock_);
      // A slow app gets the newest place, and not every one on the way.
      if (kind == kFinger && a == kMove) {
        for (auto e = events_.rbegin(); e != events_.rend() && e->kind == kFinger && e->a == kMove; ++e) {
          if (e->b != b) continue;
          *e = event;
          return;
        }
      }
      if (!events_.empty() && events_.back().kind == kind &&
          (kind == kSize || (kind == kTouch && a == kMove && events_.back().a == kMove))) {
        events_.back() = event;
      } else {
        events_.push_back(event);
      }
    }
    WakeAllConditionVariable(&changed_);
    FileChanged();
  }

  void TellSize() {
    RECT r;
    GetClientRect(window_, &r);
    if (r.right > 0 && r.bottom > 0) Tell(kSize, r.right, r.bottom, GetDpiForWindow(window_));
  }

  // ---- where the window is

  // The same place, but all of the window on one screen and not behind the task bar.
  RECT Inside(RECT r) {
    // Windows counts an invisible border, which may be outside.
    RECT whole, seen, border = {};
    if (GetWindowRect(window_, &whole) &&
        SUCCEEDED(DwmGetWindowAttribute(window_, DWMWA_EXTENDED_FRAME_BOUNDS, &seen, sizeof seen)) &&
        seen.right > seen.left) {
      border = {std::clamp<LONG>(seen.left - whole.left, 0, 30), std::clamp<LONG>(seen.top - whole.top, 0, 30),
                std::clamp<LONG>(whole.right - seen.right, 0, 30),
                std::clamp<LONG>(whole.bottom - seen.bottom, 0, 30)};
    }
    MONITORINFO info = {};
    info.cbSize = sizeof info;
    GetMonitorInfoW(MonitorFromRect(&r, MONITOR_DEFAULTTONEAREST), &info);
    const RECT work = {info.rcWork.left - border.left, info.rcWork.top - border.top,
                       info.rcWork.right + border.right, info.rcWork.bottom + border.bottom};
    const LONG width = std::min(r.right - r.left, work.right - work.left);
    const LONG height = std::min(r.bottom - r.top, work.bottom - work.top);
    r.left = std::clamp(r.left, work.left, work.right - width);
    r.top = std::clamp(r.top, work.top, work.bottom - height);
    r.right = r.left + width;
    r.bottom = r.top + height;
    return r;
  }

  void KeepInside() {
    if (IsIconic(window_) || IsZoomed(window_)) return;
    RECT now;
    GetWindowRect(window_, &now);
    const RECT r = Inside(now);
    if (!EqualRect(&now, &r)) {
      SetWindowPos(window_, nullptr, r.left, r.top, r.right - r.left, r.bottom - r.top,
                   SWP_NOZORDER | SWP_NOACTIVATE);
    }
  }

  // The app wants its screen wide, as a phone that is held on its side, or not any more.  A window that the person made
  // wide or that fills the screen stays, and so does one whose size the person changed meanwhile.
  // A film keeps the screen on for as long as it is seen, and work that has to end keeps the computer from sleep.
  void Stay() {
    const bool screen = seen_ && (awake_ & 2);
    const EXECUTION_STATE state = ES_CONTINUOUS | (screen ? ES_DISPLAY_REQUIRED : 0) | (screen || (awake_ & 1) ? ES_SYSTEM_REQUIRED : 0);
    if (state == stays_) return;
    if (!SetThreadExecutionState(state)) Log("the computer cannot be kept awake: %lu", GetLastError());
    stays_ = state;
  }

  // ---- picture in picture
  // The window gets small, without a frame and over all others, in the shape that the app says.  What a click does there is
  // for the app's process (Pip.java); that the window is moved and pulled larger is for Windows.

  void Small(int wide, int high) {
    if (wide <= 0 || high <= 0) {
      Large(high);
      return;
    }
    const int dpi = GetDpiForWindow(window_);
    MONITORINFO info = {};
    info.cbSize = sizeof info;
    GetMonitorInfoW(MonitorFromWindow(window_, MONITOR_DEFAULTTONEAREST), &info);
    ratio_ = std::clamp(static_cast<double>(wide) / high, 1 / 2.39, 2.39);
    const LONG gap = MulDiv(16, dpi, 96);
    RECT now;
    GetWindowRect(window_, &now);
    double area = 73000.0 * dpi * dpi / (96 * 96);  // 360 x 203 for a film
    if (small_) area = static_cast<double>(now.right - now.left) * (now.bottom - now.top);
    const LONG width = lround(sqrt(area * ratio_)), height = lround(width / ratio_);
    RECT r = {info.rcWork.right - gap - width, info.rcWork.bottom - gap - height, 0, 0};
    if (small_) {  // (the corner stays that is nearest to one of the screen)
      const bool left = now.left + now.right < info.rcWork.left + info.rcWork.right, top = now.top + now.bottom < info.rcWork.top + info.rcWork.bottom;
      r = {left ? now.left : now.right - width, top ? now.top : now.bottom - height, 0, 0};
    }
    changing_ = true;
    if (!small_) {
      full_.length = sizeof full_;
      GetWindowPlacement(window_, &full_);
      Cloak(true);  // (nobody sees the way there)
      if (IsIconic(window_)) ShowWindow(window_, SW_SHOWNOACTIVATE);
      ShowWindow(window_, SW_HIDE);
      small_ = true;
      // The frame, which WM_NCCALCSIZE takes away, is only there so that Windows lets the person pull at the edges.
      SetWindowLongPtrW(window_, GWL_STYLE, WS_POPUP | WS_THICKFRAME | WS_CLIPSIBLINGS);
      SetWindowLongPtrW(window_, GWL_EXSTYLE, GetWindowLongPtrW(window_, GWL_EXSTYLE) | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
    }
    SetWindowPos(window_, HWND_TOPMOST, r.left, r.top, width, height, SWP_NOACTIVATE | SWP_FRAMECHANGED | SWP_SHOWWINDOW);
    changing_ = false;
    Cloak(false);
    See(true);
  }

  void Large(int how) {
    if (!small_) return;
    changing_ = true;
    Cloak(true);
    ShowWindow(window_, SW_HIDE);
    small_ = over_ = false;
    SetWindowLongPtrW(window_, GWL_STYLE, WS_OVERLAPPEDWINDOW | WS_CLIPSIBLINGS);
    SetWindowLongPtrW(window_, GWL_EXSTYLE, GetWindowLongPtrW(window_, GWL_EXSTYLE) & ~(WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE));
    SetWindowPos(window_, HWND_NOTOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_FRAMECHANGED);
    const bool zoomed = full_.showCmd == SW_SHOWMAXIMIZED || (full_.showCmd == SW_SHOWMINIMIZED && (full_.flags & WPF_RESTORETOMAXIMIZED));
    full_.showCmd = how == kSmallAway ? SW_SHOWMINNOACTIVE : how != kSmallFull ? SW_HIDE : zoomed ? SW_SHOWMAXIMIZED : SW_SHOWNORMAL;
    SetWindowPlacement(window_, &full_);
    changing_ = false;
    Cloak(false);
    See(how == kSmallFull);
    if (how == kSmallFull) ShellFront(window_);
    if (how == kSmallClosed) Close(0);
  }

  void Cloak(bool on) {
    const BOOL value = on;
    DwmSetWindowAttribute(window_, DWMWA_CLOAK, &value, sizeof value);
  }

  // What the app hears after the window has changed as a whole.
  void See(bool seen) {
    if (seen) TellSize();
    if (seen == seen_) return;
    seen_ = seen;
    Tell(kShown, seen_);
    Stay();
  }

  // Which edge the mouse is at.
  LRESULT Edge(int x, int y) {
    RECT r;
    GetWindowRect(window_, &r);
    const int edge = MulDiv(7, GetDpiForWindow(window_), 96);
    const int across = x < r.left + edge ? 0 : x >= r.right - edge ? 2 : 1, down = y < r.top + edge ? 0 : y >= r.bottom - edge ? 2 : 1;
    static const LRESULT kEdges[3][3] = {{HTTOPLEFT, HTTOP, HTTOPRIGHT}, {HTLEFT, HTCLIENT, HTRIGHT}, {HTBOTTOMLEFT, HTBOTTOM, HTBOTTOMRIGHT}};
    return kEdges[down][across];
  }

  // It keeps its shape while the person pulls at it.
  void KeepShape(WPARAM edge, RECT* r) {
    if (edge == WMSZ_TOP || edge == WMSZ_BOTTOM) {
      r->right = r->left + lround((r->bottom - r->top) * ratio_);
    } else {
      const LONG height = lround((r->right - r->left) / ratio_);
      if (edge == WMSZ_TOPLEFT || edge == WMSZ_TOPRIGHT) {
        r->top = r->bottom - height;
      } else {
        r->bottom = r->top + height;
      }
    }
  }

  // What the mouse does over the small window.  Whether that is all.
  bool SmallMouse(UINT message, int x, int y) {
    if (message == WM_RBUTTONDOWN || message == WM_RBUTTONUP || message == WM_MOUSEWHEEL || message == WM_MOUSEHWHEEL) return true;
    if (message == WM_LBUTTONDOWN) pressed_ = {x, y};
    if (message != WM_MOUSEMOVE) return false;
    if (!over_) {
      TRACKMOUSEEVENT track = {sizeof track, TME_LEAVE, window_, 0};
      TrackMouseEvent(&track);
      over_ = true;
      Tell(kSmall, kSmallOver);
    }
    if (!touching_ || (abs(x - pressed_.x) <= GetSystemMetrics(SM_CXDRAG) && abs(y - pressed_.y) <= GetSystemMetrics(SM_CYDRAG))) return false;
    ReleaseCapture();  // (the app hears that it was no click)
    POINT p = {x, y};
    ClientToScreen(window_, &p);
    // Windows moves it from here on, and what the mouse went until now is made up for.
    RECT r;
    GetWindowRect(window_, &r);
    SetWindowPos(window_, nullptr, r.left + x - pressed_.x, r.top + y - pressed_.y, 0, 0, SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);
    SendMessageW(window_, WM_NCLBUTTONDOWN, HTCAPTION, MAKELPARAM(p.x, p.y));
    return true;
  }

  void Turn(bool wide) {
    if (small_ || IsZoomed(window_) || IsIconic(window_)) return;
    RECT now, inside;
    GetWindowRect(window_, &now);
    RECT r = before_;
    if (wide) {
      GetClientRect(window_, &inside);
      if (inside.right >= inside.bottom) return;
      before_ = now;
      r = {0, 0, inside.bottom, inside.right};
      AdjustWindowRectExForDpi(&r, WS_OVERLAPPEDWINDOW, FALSE, 0, GetDpiForWindow(window_));
    } else {
      const bool same = turned_.right - turned_.left == now.right - now.left && turned_.bottom - turned_.top == now.bottom - now.top;
      turned_ = {};
      if (!same) return;
    }
    // (Its middle stays where it is.)
    OffsetRect(&r, (now.left + now.right - r.left - r.right) / 2, (now.top + now.bottom - r.top - r.bottom) / 2);
    r = Inside(r);
    SetWindowPos(window_, nullptr, r.left, r.top, r.right - r.left, r.bottom - r.top, SWP_NOZORDER | SWP_NOACTIVATE);
    if (wide) GetWindowRect(window_, &turned_);
  }

  void FirstPlace() {
    POINT mouse;
    GetCursorPos(&mouse);
    MONITORINFO info = {};
    info.cbSize = sizeof info;
    GetMonitorInfoW(MonitorFromPoint(mouse, MONITOR_DEFAULTTOPRIMARY), &info);
    // On that screen first, for its number of dots per inch.
    SetWindowPos(window_, nullptr, info.rcWork.left, info.rcWork.top, 100, 100, SWP_NOZORDER | SWP_NOACTIVATE);
    const int dpi = GetDpiForWindow(window_);
    RECT r = {0, 0, MulDiv(kFirstWidth, dpi, 96), MulDiv(kFirstHeight, dpi, 96)};
    AdjustWindowRectExForDpi(&r, WS_OVERLAPPEDWINDOW, FALSE, 0, dpi);
    const LONG width = r.right - r.left, height = r.bottom - r.top;
    OffsetRect(&r, (info.rcWork.left + info.rcWork.right - width) / 2 - r.left,
               (info.rcWork.top + info.rcWork.bottom - height) / 2 - r.top);
    r = Inside(r);
    SetWindowPos(window_, nullptr, r.left, r.top, r.right - r.left, r.bottom - r.top,
                 SWP_NOZORDER | SWP_NOACTIVATE);
  }

  // ---- keys

  static int KeyCode(int key, bool extended) {  // KeyEvent.KEYCODE_*
    if (key >= 'A' && key <= 'Z') return 29 + key - 'A';
    if (key >= '0' && key <= '9') return 7 + key - '0';
    if (key >= VK_NUMPAD0 && key <= VK_NUMPAD9) return 144 + key - VK_NUMPAD0;
    if (key >= VK_F1 && key <= VK_F12) return 131 + key - VK_F1;
    switch (key) {
      case VK_ESCAPE: case VK_BROWSER_BACK: return 4;  // back
      case VK_UP: return 19;
      case VK_DOWN: return 20;
      case VK_LEFT: return 21;
      case VK_RIGHT: return 22;
      case VK_OEM_COMMA: return 55;
      case VK_OEM_PERIOD: return 56;
      case VK_MENU: return extended ? 58 : 57;
      case VK_SHIFT: return 59;
      case VK_TAB: return 61;
      case VK_SPACE: return 62;
      case VK_RETURN: return extended ? 160 : 66;
      case VK_BACK: return 67;
      case VK_OEM_3: return 68;
      case VK_OEM_MINUS: return 69;
      case VK_OEM_PLUS: return 70;
      case VK_OEM_4: return 71;
      case VK_OEM_6: return 72;
      case VK_OEM_5: return 73;
      case VK_OEM_1: return 74;
      case VK_OEM_7: return 75;
      case VK_OEM_2: return 76;
      case VK_APPS: return 82;
      case VK_PRIOR: return 92;
      case VK_NEXT: return 93;
      case VK_DELETE: return 112;
      case VK_CONTROL: return extended ? 114 : 113;
      case VK_CAPITAL: return 115;
      case VK_HOME: return 122;
      case VK_END: return 123;
      case VK_INSERT: return 124;
      case VK_NUMLOCK: return 143;
      case VK_MEDIA_PLAY_PAUSE: return MediaHears() ? 0 : 85;  // (once, and not by both ways)
      case VK_MEDIA_STOP: return MediaHears() ? 0 : 86;
      case VK_MEDIA_NEXT_TRACK: return MediaHears() ? 0 : 87;
      case VK_MEDIA_PREV_TRACK: return MediaHears() ? 0 : 88;
      case VK_DIVIDE: return 154;
      case VK_MULTIPLY: return 155;
      case VK_SUBTRACT: return 156;
      case VK_ADD: return 157;
      case VK_DECIMAL: return 158;
      default: return 0;
    }
  }

  static int Meta() {  // KeyEvent.META_*
    auto down = [](int key) { return GetKeyState(key) < 0; };
    int meta = 0;
    if (down(VK_LSHIFT)) meta |= 0x41;
    if (down(VK_RSHIFT)) meta |= 0x81;
    if (down(VK_LMENU)) meta |= 0x12;
    if (down(VK_RMENU)) meta |= 0x22;
    if (down(VK_LCONTROL)) meta |= 0x3000;
    if (down(VK_RCONTROL)) meta |= 0x5000;
    if (GetKeyState(VK_CAPITAL) & 1) meta |= 0x100000;
    if (GetKeyState(VK_NUMLOCK) & 1) meta |= 0x200000;
    return meta;
  }

  void Character(wchar_t c) {
    if (c >= 0xD800 && c < 0xDC00) {
      high_ = c;
    } else if (c >= 0xDC00 && c < 0xE000) {
      if (high_) Tell(kText, 0x10000 + ((high_ - 0xD800) << 10) + (c - 0xDC00));
      high_ = 0;
    } else if (c >= 32 && c != 127) {
      Tell(kText, c);
    }
  }

  void Key(bool down, WPARAM key, LPARAM info) {
    const bool extended = info >> 24 & 1;
    const int code = KeyCode(static_cast<int>(key), extended);
    // What the key types in the person's keyboard language is the next message.
    wchar_t typed = 0;
    MSG next;
    if (down && PeekMessageW(&next, window_, WM_CHAR, WM_CHAR, PM_REMOVE)) {
      typed = static_cast<wchar_t>(next.wParam);
      if (typed >= 0xD800 && typed < 0xE000) {
        Character(typed);
        return;
      }
      if (typed < 32 || typed == 127) typed = 0;
    }
    const int repeat = down && (info >> 30 & 1) ? (info & 0xFFFF) : 0;
    if (code != 0) {
      Tell(kKey, down ? 0 : 1, code, Meta(), repeat, typed);
    } else if (typed) {
      Tell(kText, typed);
    }
  }

  // ---- notifications: a picture next to the clock, for as long as there are any

  NOTIFYICONDATAW Tray() {
    NOTIFYICONDATAW tray = {};
    tray.cbSize = sizeof tray;
    tray.hWnd = window_;
    tray.uID = 1;
    return tray;
  }

  static void Fit(wchar_t* to, size_t room, const std::wstring& from) {
    size_t n = std::min(from.size(), room - 1);
    if (n < from.size() && n > 1) {
      if (from[n - 2] >= 0xD800 && from[n - 2] < 0xDC00) n--;  // not half a character
      wmemcpy(to, from.data(), n - 1);
      to[n - 1] = L'\u2026';
    } else {
      wmemcpy(to, from.data(), n);
    }
    to[n] = 0;
  }

  void ShowTray(const Notice* loud) {
    NOTIFYICONDATAW tray = Tray();
    if (notices_.empty()) {
      if (in_tray_) TrayIcon(NIM_DELETE, &tray);
      in_tray_ = false;
      return;
    }
    tray.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP | NIF_SHOWTIP;
    tray.uCallbackMessage = kTray;
    tray.hIcon = reinterpret_cast<HICON>(SendMessageW(window_, WM_GETICON, ICON_SMALL, 0));
    if (!tray.hIcon) tray.hIcon = LoadIconW(nullptr, reinterpret_cast<LPCWSTR>(IDI_APPLICATION));
    wchar_t title[128];
    GetWindowTextW(window_, title, 128);
    Fit(tray.szTip, 128, title);
    if (!in_tray_) {
      in_tray_ = TrayIcon(NIM_ADD, &tray);
      tray.uVersion = NOTIFYICON_VERSION_4;
      if (in_tray_) TrayIcon(NIM_SETVERSION, &tray);
    } else {
      TrayIcon(NIM_MODIFY, &tray);
    }
    if (!loud) return;
    last_ = loud->id;
    if (loud->told) return;
    // (Windows did not take it as a message, and message.cc said why: the older kind has no buttons.)
    NOTIFYICONDATAW balloon = Tray();
    balloon.uFlags = NIF_INFO;
    balloon.dwInfoFlags = NIIF_USER | NIIF_LARGE_ICON | NIIF_RESPECT_QUIET_TIME;
    balloon.hBalloonIcon = reinterpret_cast<HICON>(SendMessageW(window_, WM_GETICON, ICON_BIG, 0));
    if (!balloon.hBalloonIcon) balloon.dwInfoFlags = NIIF_INFO | NIIF_RESPECT_QUIET_TIME;
    Fit(balloon.szInfoTitle, 64, loud->words[0].empty() ? title : loud->words[0]);
    Fit(balloon.szInfo, 256, loud->words[1].empty() ? L" " : loud->words[1]);
    TrayIcon(NIM_MODIFY, &balloon);
  }

  // Windows may take its time for a message, and it asks this window for its picture: that is for a thread of its own.
  static DWORD WINAPI Tells(void* data) {
    Window* self = static_cast<Window*>(data);
    for (;;) {
      AcquireSRWLockExclusive(&self->lock_);
      while (self->telling_.empty()) SleepConditionVariableSRW(&self->told_, &self->lock_, INFINITE, 0);
      Notice* notice = self->telling_.front();
      self->telling_.pop_front();
      ReleaseSRWLockExclusive(&self->lock_);
      if (notice->how == kPostLoud) notice->told = ShellTells(self->window_, notice->id, notice->said);
      if (notice->how == kPostGone) ShellTellsNoMore(notice->id);
      PostMessageW(self->window_, kNewNotice, 0, reinterpret_cast<LPARAM>(notice));
    }
  }

  void TakeNotice(Notice* notice) {
    const auto old = std::find_if(notices_.begin(), notices_.end(), [&](const Notice& n) { return n.id == notice->id; });
    if (notice->how == kPostGone) {
      if (old != notices_.end()) notices_.erase(old);
      ShowTray(nullptr);
    } else {
      if (old != notices_.end()) {
        *old = *notice;
      } else {
        if (notices_.size() >= 50) notices_.erase(notices_.begin());
        notices_.push_back(*notice);
      }
      ShowTray(notice->how == kPostLoud ? notice : nullptr);
    }
    delete notice;
  }

  void ToFront() {
    KillTimer(window_, kCloseTimer);  // (the person wants it again)
    if (small_) {
      Tell(kSmall, kSmallWanted);
      return;
    }
    if (!IsWindowVisible(window_)) ShowWindow(window_, SW_SHOW);
    if (IsIconic(window_)) ShowWindow(window_, SW_RESTORE);
    ShellFront(window_);
  }

  void OpenNotice(int id) {
    ToFront();
    Tell(kNotice, id, kNoticeOpened);
  }

  // All notifications, the newest first, each with its buttons.
  void NoticeMenu(int x, int y) {
    HMENU menu = CreatePopupMenu();
    struct Choice { int id, what; };
    std::vector<Choice> choices;
    const auto name = [](const std::wstring& text) {
      std::wstring line;
      for (wchar_t c : text.substr(0, 80)) {
        if (c == L'&') line += L'&';
        line += c < 32 ? L' ' : c;
      }
      return line;
    };
    for (auto n = notices_.rbegin(); n != notices_.rend(); ++n) {
      std::wstring line = name(n->words[0]);
      if (!n->words[1].empty()) line += (line.empty() ? L"" : L" \u2013 ") + name(n->words[1]);
      choices.push_back({n->id, kNoticeOpened});
      AppendMenuW(menu, MF_STRING, choices.size(), line.empty() ? L"\u2026" : line.c_str());
      for (size_t i = 2; i < n->words.size(); i++) {
        choices.push_back({n->id, static_cast<int>(i) - 2});
        AppendMenuW(menu, MF_STRING, choices.size(), (L"      " + name(n->words[i])).c_str());
      }
      AppendMenuW(menu, MF_SEPARATOR, 0, nullptr);
    }
    const bool hebrew = PRIMARYLANGID(GetUserDefaultUILanguage()) == LANG_HEBREW;
    choices.push_back({0, kNoticeClosed});
    AppendMenuW(menu, MF_STRING, choices.size(), hebrew ? L"\u05E0\u05D9\u05E7\u05D5\u05D9 \u05D4\u05DB\u05D5\u05DC" : L"Clear all");
    if (!IsWindowVisible(window_)) {
      choices.push_back({0, kEndApp});
      AppendMenuW(menu, MF_STRING, choices.size(), hebrew ? L"\u05E1\u05D2\u05D9\u05E8\u05EA \u05D4\u05D0\u05E4\u05DC\u05D9\u05E7\u05E6\u05D9\u05D4" : L"Close the app");
    }
    SetForegroundWindow(window_);  // or the menu would stay when the person clicks elsewhere
    const UINT chosen = TrackPopupMenu(menu, TPM_RETURNCMD | TPM_RIGHTBUTTON | (hebrew ? TPM_LAYOUTRTL : 0), x, y, 0,
                                       window_, nullptr);
    DestroyMenu(menu);
    if (chosen == 0 || chosen > choices.size()) return;
    const Choice c = choices[chosen - 1];
    if (c.what == kNoticeOpened) {
      OpenNotice(c.id);
    } else if (c.what == kEndApp) {
      Close(1);
    } else {
      Tell(kNotice, c.id, c.what);  // the app says which notices go away
    }
  }

  // The app saves what it has to and ends, or goes on without a window (not if "all" is 1).
  // One that hangs is ended.
  void Close(int all) {
    Tell(kClose, all);
    closing_ = resting_ = 0;
    worked_ = Work();
    SetTimer(window_, kCloseTimer, 1000, nullptr);
  }

  // Milliseconds of work of the whole program.
  static uint64_t Work() {
    FILETIME began, ended, kernel, user;
    if (!GetProcessTimes(GetCurrentProcess(), &began, &ended, &kernel, &user)) return 0;
    return ((static_cast<uint64_t>(kernel.dwHighDateTime) << 32 | kernel.dwLowDateTime) +
            (static_cast<uint64_t>(user.dwHighDateTime) << 32 | user.dwLowDateTime)) / 10000;
  }

  // Once a second until the app has taken it that it is closed.  One that rests for 4 seconds hangs.  One that
  // works comes to it later, for 90 seconds at most; the person does not have to look at it until then.
  void StillCloses() {
    const uint64_t now = Work();
    resting_ = now - worked_ < 80 ? resting_ + 1 : 0;
    worked_ = now;
    if (resting_ >= 4 || ++closing_ >= 90) {
      Log("the app does not answer; it is ended");
      TerminateProcess(GetCurrentProcess(), 1);
    }
    if (closing_ == 4) ShowWindow(window_, SW_HIDE);
  }

  void TrayEvent(UINT what, int x, int y) {
    switch (what) {
      case NIN_BALLOONUSERCLICK:
        if (std::any_of(notices_.begin(), notices_.end(), [&](const Notice& n) { return n.id == last_; })) {
          OpenNotice(last_);
        } else {
          ToFront();
        }
        break;
      case NIN_SELECT:
      case NIN_KEYSELECT:
        if (notices_.size() == 1 && notices_[0].words.size() == 2) {
          OpenNotice(notices_[0].id);
          break;
        }
        [[fallthrough]];
      case WM_CONTEXTMENU: NoticeMenu(x, y); break;
    }
  }

  // ---- messages

  void Paint() {
    PAINTSTRUCT p;
    HDC dc = BeginPaint(window_, &p);
    RECT r;
    GetClientRect(window_, &r);
    {
      Lock lock(&lock_);
      if (picture_.empty()) {
        FillRect(dc, &r, static_cast<HBRUSH>(GetStockObject(WHITE_BRUSH)));
      } else {
        BITMAPINFO info = {};
        info.bmiHeader.biSize = sizeof info.bmiHeader;
        info.bmiHeader.biWidth = width_;
        info.bmiHeader.biHeight = -height_;  // from the top
        info.bmiHeader.biPlanes = 1;
        info.bmiHeader.biBitCount = 32;
        SetStretchBltMode(dc, COLORONCOLOR);
        // (Another size only until the app has drawn itself again.)
        StretchDIBits(dc, 0, 0, r.right, r.bottom, 0, 0, width_, height_, picture_.data(), &info,
                      DIB_RGB_COLORS, SRCCOPY);
      }
    }
    EndPaint(window_, &p);
  }

  LRESULT Handle(UINT message, WPARAM w, LPARAM l) {
    static const UINT new_task_bar = RegisterWindowMessageW(L"TaskbarCreated");
    if (message == new_task_bar) {
      in_tray_ = false;
      ShowTray(nullptr);
      return 0;
    }
    const int x = GET_X_LPARAM(l), y = GET_Y_LPARAM(l);
    if (small_ && message >= WM_MOUSEFIRST && message <= WM_MOUSELAST && SmallMouse(message, x, y)) return 0;
    switch (message) {
      case WM_NCCALCSIZE:
        if (small_ && w) return 0;
        break;
      case WM_NCHITTEST:
        if (small_) return Edge(x, y);
        break;
      case WM_SIZING:
        if (!small_) break;
        KeepShape(w, reinterpret_cast<RECT*>(l));
        return TRUE;
      case WM_MOUSELEAVE:
        if (over_) Tell(kSmall, kSmallLeft);
        over_ = false;
        return 0;
      case kDropped: Tell(kDrag); return 0;
      case kSmaller: Small(static_cast<int>(w), static_cast<int>(l)); return 0;
      case WM_PAINT: Paint(); return 0;
      case WM_ERASEBKGND: return 1;
      case WM_SIZE:
        if (changing_) return 0;
        if ((w == SIZE_MINIMIZED) == seen_) {
          seen_ = !seen_;
          Tell(kShown, seen_);
          Stay();
        }
        if (seen_) TellSize();
        return 0;
      case WM_GETMINMAXINFO: {
        const int dpi = GetDpiForWindow(window_);
        MINMAXINFO* info = reinterpret_cast<MINMAXINFO*>(l);
        if (small_) {
          const LONG least = MulDiv(108, dpi, 96);  // (as Android has it, for the shorter side)
          info->ptMinTrackSize = {lround(least * std::max(ratio_, 1.0)), lround(least * std::max(1 / ratio_, 1.0))};
          return 0;
        }
        RECT r = {0, 0, MulDiv(kLeast, dpi, 96), MulDiv(kLeast, dpi, 96)};
        AdjustWindowRectExForDpi(&r, WS_OVERLAPPEDWINDOW, FALSE, 0, dpi);
        info->ptMinTrackSize = {r.right - r.left, r.bottom - r.top};
        return 0;
      }
      case WM_ENTERSIZEMOVE: moving_ = true; return 0;
      case WM_EXITSIZEMOVE:
        moving_ = false;
        KeepInside();
        return 0;
      case WM_WINDOWPOSCHANGING: {
        // Another program, or Windows, moves it.  (0x8000: maximized, and the like.)
        WINDOWPOS* p = reinterpret_cast<WINDOWPOS*>(l);
        const UINT both = SWP_NOMOVE | SWP_NOSIZE;
        if (placed_ && !moving_ && !changing_ && !IsIconic(window_) && !IsZoomed(window_) && !(p->flags & 0x8000) &&
            (p->flags & both) != both) {
          RECT now;
          GetWindowRect(window_, &now);
          const int left = p->flags & SWP_NOMOVE ? now.left : p->x, top = p->flags & SWP_NOMOVE ? now.top : p->y;
          const int width = p->flags & SWP_NOSIZE ? now.right - now.left : p->cx;
          const int height = p->flags & SWP_NOSIZE ? now.bottom - now.top : p->cy;
          const RECT r = Inside({left, top, left + width, top + height});
          p->x = r.left;
          p->y = r.top;
          p->cx = r.right - r.left;
          p->cy = r.bottom - r.top;
          p->flags &= ~both;
        }
        break;
      }
      case WM_DPICHANGED: {
        const RECT* r = reinterpret_cast<const RECT*>(l);
        SetWindowPos(window_, nullptr, r->left, r->top, r->right - r->left, r->bottom - r->top,
                     SWP_NOZORDER | SWP_NOACTIVATE);
        TellSize();
        return 0;
      }
      case WM_DISPLAYCHANGE:
      case WM_SETTINGCHANGE:
        KeepInside();
        break;
      case WM_SETFOCUS: Tell(kFocus, 1); return 0;
      case WM_KILLFOCUS: Tell(kFocus, 0); return 0;

      // The left button is a finger.  The right one is a finger that stays: that opens the menus of a phone.
      case WM_LBUTTONDOWN:
      case WM_RBUTTONDOWN:
        if (touching_) return 0;
        SetCapture(window_);
        touching_ = message == WM_LBUTTONDOWN ? kTouch : kHold;
        Tell(touching_, kDown, x, y);
        return 0;
      case WM_MOUSEMOVE:
        if (touching_) Tell(touching_, kMove, x, y);
        return 0;
      case WM_LBUTTONUP:
      case WM_RBUTTONUP:
        if (touching_ == (message == WM_LBUTTONUP ? kTouch : kHold)) {
          Tell(touching_, kUp, x, y);
          touching_ = 0;
          ReleaseCapture();
        }
        return 0;
      case WM_CAPTURECHANGED:
        if (touching_) Tell(touching_, kCancel);
        touching_ = 0;
        return 0;

      // A screen that is touched: each finger is one of the app.  (Of a pen Windows makes a mouse.)
      case WM_POINTERDOWN:
      case WM_POINTERUPDATE:
      case WM_POINTERUP: {
        if (small_) break;  // (Windows makes a mouse of it)
        const UINT32 id = GET_POINTERID_WPARAM(w);
        POINTER_INPUT_TYPE type = PT_POINTER;
        if (!GetPointerType(id, &type) || type != PT_TOUCH) break;
        POINT p = {x, y};
        ScreenToClient(window_, &p);
        const bool gone = IS_POINTER_CANCELED_WPARAM(w);
        if (message == WM_POINTERUPDATE && !gone && !IS_POINTER_INCONTACT_WPARAM(w)) return 0;
        Tell(kFinger, gone ? kCancel : message == WM_POINTERDOWN ? kDown : message == WM_POINTERUP ? kUp : kMove, id, p.x, p.y);
        return 0;
      }
      case WM_POINTERCAPTURECHANGED: Tell(kFinger, kCancel, GET_POINTERID_WPARAM(w)); return 0;
      case WM_MOUSEWHEEL:
      case WM_MOUSEHWHEEL: {
        POINT p = {x, y};
        ScreenToClient(window_, &p);
        const int by = GET_WHEEL_DELTA_WPARAM(w);
        // As in other programs: with Ctrl it makes larger (so do two fingers on a touchpad), with Shift it goes sideways.
        const bool sideways = message == WM_MOUSEHWHEEL;
        if (!sideways && (w & MK_CONTROL)) Tell(kPinch, p.x, p.y, by);
        else if (!sideways && (w & MK_SHIFT)) Tell(kWheel, p.x, p.y, 0, -by);
        else Tell(kWheel, p.x, p.y, sideways ? 0 : by, sideways ? by : 0);
        return 0;
      }
      case WM_XBUTTONUP:
        if (GET_XBUTTON_WPARAM(w) == XBUTTON1) {
          Tell(kKey, 0, 4);
          Tell(kKey, 1, 4);
        }
        return TRUE;

      case WM_KEYDOWN:
      case WM_KEYUP: Key(message == WM_KEYDOWN, w, l); return 0;
      case WM_SYSKEYDOWN:
      case WM_SYSKEYUP:
        if (w != VK_F4 && w != VK_SPACE) Key(message == WM_SYSKEYDOWN, w, l);
        break;  // Windows needs Alt too
      case WM_CHAR: Character(static_cast<wchar_t>(w)); return 0;

      case WM_CLOSE:
        Close(0);
        return 0;
      case WM_TIMER:
        if (w == kCloseTimer) StillCloses();
        return 0;
      case WM_COPYDATA:  // the app is opened again, from another process
      {
        const auto* sent = reinterpret_cast<const COPYDATASTRUCT*>(l);
        if (sent->dwData == kNoticeChosen) {
          int32_t chosen[2];
          if (sent->cbData != sizeof chosen) return FALSE;
          memcpy(chosen, sent->lpData, sizeof chosen);
          if (chosen[1] == kNoticeOpened) {
            OpenNotice(chosen[0]);
          } else {
            Tell(kNotice, chosen[0], chosen[1]);
          }
          return TRUE;
        }
        if (sent->dwData == kNoticeAnswered) {
          int32_t chosen[2];
          if (sent->cbData < sizeof chosen || sent->cbData > 65536) return FALSE;
          memcpy(chosen, sent->lpData, sizeof chosen);
          ShellAnswered(std::string(static_cast<const char*>(sent->lpData) + sizeof chosen, sent->cbData - sizeof chosen));
          Tell(kNotice, chosen[0], chosen[1]);
          return TRUE;
        }
        if (ShellAsked(reinterpret_cast<const COPYDATASTRUCT*>(l))) Tell(kOpen);
        return TRUE;
      }
      case WM_CLIPBOARDUPDATE: Tell(kCopied); return 0;
      case WM_QUERYENDSESSION: Tell(kClose, 1); return TRUE;
      case WM_ENDSESSION:  // Windows ends this process when this returns, or after five seconds: the app saves until then
        if (w) Sleep(4700);
        return 0;

      case kSettingsChanged: Tell(kChanged); return 0;
      case kEndNow:  // (the app is not asked: it may be the reason)
        Log("the person stopped the app");
        if (in_tray_) {
          NOTIFYICONDATAW tray = Tray();
          TrayIcon(NIM_DELETE, &tray);
        }
        TerminateProcess(GetCurrentProcess(), 0);
        return 0;
      case kFront: ToFront(); return 0;
      case kTurned: Turn(w != 0); return 0;
      case kStay: awake_ = static_cast<int>(w); Stay(); return 0;
      case kHide:
        KillTimer(window_, kCloseTimer);
        if (small_) Large(kSmallHidden);
        ShowWindow(window_, SW_HIDE);
        return 0;
      case WM_SHOWWINDOW:
        if (l == 0 && placed_ && !changing_ && (w != 0) != seen_ && !IsIconic(window_)) {
          seen_ = w != 0;
          if (seen_) TellSize();  // (it may be another one than before it went)
          Tell(kShown, seen_);
        }
        break;
      case kNewNotice: TakeNotice(reinterpret_cast<Notice*>(l)); return 0;
      case kTray: TrayEvent(LOWORD(l), GET_X_LPARAM(w), GET_Y_LPARAM(w)); return 0;
      case kNewTitle: {
        wchar_t* title = reinterpret_cast<wchar_t*>(l);
        SetWindowTextW(window_, title);
        delete[] title;
        return 0;
      }
      case kNewIcon: {
        HICON old = reinterpret_cast<HICON>(SendMessageW(window_, WM_SETICON, w, l));
        if (old) DestroyIcon(old);
        return 0;
      }
    }
    return DefWindowProcW(window_, message, w, l);
  }

  static LRESULT CALLBACK Procedure(HWND window, UINT message, WPARAM w, LPARAM l) {
    if (message == WM_NCCREATE) {
      Window* self = static_cast<Window*>(reinterpret_cast<CREATESTRUCTW*>(l)->lpCreateParams);
      self->window_ = window;
      SetWindowLongPtrW(window, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(self));
    }
    Window* self = reinterpret_cast<Window*>(GetWindowLongPtrW(window, GWLP_USERDATA));
    return self ? self->Handle(message, w, l) : DefWindowProcW(window, message, w, l);
  }

  static DWORD WINAPI Main(void* argument) {
    Window* self = static_cast<Window*>(argument);
    SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    WNDCLASSEXW c = {};
    c.cbSize = sizeof c;
    c.lpfnWndProc = Procedure;
    c.hInstance = GetModuleHandleW(nullptr);
    c.hCursor = LoadCursorW(nullptr, reinterpret_cast<LPCWSTR>(IDC_ARROW));
    c.lpszClassName = L"AndroidEngineWindow";
    RegisterClassExW(&c);
    if (!CreateWindowExW(0, c.lpszClassName, L"", WS_OVERLAPPEDWINDOW, 0, 0, 100, 100, nullptr, nullptr,
                         c.hInstance, self)) {
      Die("no window: error %lu", GetLastError());
    }
    ShellWindow(self->window_);
    AddClipboardFormatListener(self->window_);
    self->FirstPlace();
    // An app that Windows opened for what it does later (wake.cc) has no window until the person wants it.
    int count = 0;
    wchar_t** words = CommandLineToArgvW(GetCommandLineW(), &count);
    for (int i = 0; words && i < count; i++) if (wcscmp(words[i], L"--woken") == 0) self->seen_ = false;
    LocalFree(words);
    if (self->seen_) {
      ShowWindow(self->window_, SW_SHOW);
      SetForegroundWindow(self->window_);
    }
    self->KeepInside();  // now the borders are known
    self->placed_ = true;
    self->TellSize();
    SetEvent(self->ready_);
    MSG m;
    while (GetMessageW(&m, nullptr, 0, 0) > 0) {
      TranslateMessage(&m);
      DispatchMessageW(&m);
    }
    return 0;
  }

  HWND window_ = nullptr;
  HANDLE ready_;
  bool placed_ = false, moving_ = false;
  bool small_ = false, changing_ = false, over_ = false;  // picture in picture; on the way there or back; the mouse is over it
  double ratio_ = 1;           // its shape
  WINDOWPLACEMENT full_ = {};  // and where the window was before
  POINT pressed_ = {};
  RECT before_ = {}, turned_ = {};  // the window before it was turned, and since then
  int touching_ = 0;  // kTouch or kHold while a button of the mouse is down
  int closing_ = 0, resting_ = 0;  // seconds since it was closed, and how many of them without work
  uint64_t worked_ = 0;
  wchar_t high_ = 0;
  bool seen_ = true, in_tray_ = false;  // (these are of the thread of the window)
  std::vector<Notice> notices_;
  int last_ = 0;

  SRWLOCK lock_ = SRWLOCK_INIT;  // for the rest
  CONDITION_VARIABLE changed_ = CONDITION_VARIABLE_INIT;
  std::deque<Event> events_;
  CONDITION_VARIABLE told_ = CONDITION_VARIABLE_INIT;
  std::deque<Notice*> telling_;
  bool tells_ = false;
  std::vector<uint32_t> picture_;
  int width_ = 0, height_ = 0;
  int awake_ = 0;  // 1: work goes on, 2: somebody looks at the screen without touching anything
  EXECUTION_STATE stays_ = ES_CONTINUOUS;
};

}  // namespace

FileRef NewWindow() {
  // The window lives as long as the program, even if the file is closed.
  static const FileRef window = std::make_shared<Window>();
  return window;
}
