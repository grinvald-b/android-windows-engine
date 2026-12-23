// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Pseudo-terminals: /dev/ptmx, /dev/pts/1 and on, and /dev/tty.  A terminal app holds the master end
// and shows what comes out of it; shells and their programs have the other end for their input and
// output.  Between the two is what Linux calls the line discipline: a line can be corrected until
// Enter, Ctrl+C is a signal, and so on.  Several processes have the same terminal open, so all of it
// is in memory that they share, which is gone with the last of them.
#include "engine.h"

#include <string.h>

#include <algorithm>

namespace {

enum : uint32_t {
  kIStrip = 0x20, kInlCr = 0x40, kIgnCr = 0x80, kICrNl = 0x100, kIXon = 0x400, kIXAny = 0x800, kIUtf8 = 0x4000,
  kOPost = 1, kONlCr = 4, kOCrNl = 8, kTabs = 0x1800,
  kISig = 1, kICanon = 2, kEcho = 8, kEchoE = 0x10, kEchoK = 0x20, kEchoNl = 0x40, kNoFlush = 0x80, kToStop = 0x100,
  kEchoCtl = 0x200, kEchoKe = 0x800, kIExten = 0x8000,
};
enum { kIntr, kQuit, kErase, kKill, kEof, kTime, kMin, kStart = 8, kStop, kSusp, kEol, kWErase = 14, kLNext, kEol2 };
enum : uint16_t { kLineEnds = 0x100, kEnd = 0x200 };  // with a character of the input; and instead of one
enum { kNonBlock = 04000, kNoCtty = 0400 };

struct Termios {  // of Linux
  uint32_t input = kICrNl | kIXon, output = kOPost | kONlCr, control = 0xBF,
           local = kISig | kICanon | kEcho | kEchoE | kEchoK | kEchoCtl | kEchoKe | kIExten;
  uint8_t line = 0, keys[19] = {3, 28, 127, 21, 4, 0, 1, 0, 17, 19, 26, 0, 18, 15, 23, 22, 0, 0, 0};
};
static_assert(sizeof(Termios) == 36);

constexpr uint32_t kIn = 4096, kOut = 65536;
constexpr int kMost = 250;  // terminals
struct Seat {
  DWORD host;
  int ends[2];  // open masters and slaves
};
struct Shared {
  bool made, locked, opened, held, literal;  // opened: a slave was; held: Ctrl+S; literal: after Ctrl+V
  Termios is;
  uint16_t size[4];
  int session, foreground, column, line_column;
  uint32_t in_from, in_line, in_to;  // what can be read ends at in_line; the rest is still being written
  uint32_t out_from, out_to;
  Seat seats[64];
  uint16_t in[kIn];
  uint8_t out[kOut];
};

struct Pty {
  int number;
  HANDLE memory, mutex;
  Shared* s;
  ~Pty() {
    UnmapViewOfFile(s);
    CloseHandle(memory);
    CloseHandle(mutex);
  }
};

class Holds {
 public:
  explicit Holds(const Pty* p) : p_(p) { WaitForSingleObject(p_->mutex, INFINITE); }
  ~Holds() { ReleaseMutex(p_->mutex); }
  Holds(const Holds&) = delete;

 private:
  const Pty* p_;
};

// Opens the terminal with that number, or makes it.
std::shared_ptr<Pty> Connect(int number, bool make) {
  const std::wstring name = L"Local\\engine-pty-" + std::to_wstring(number);
  const HANDLE memory = make ? CreateFileMappingW(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0, sizeof(Shared), name.c_str())
                             : OpenFileMappingW(FILE_MAP_ALL_ACCESS, FALSE, name.c_str());
  if (memory == nullptr) return nullptr;
  if (make && GetLastError() == ERROR_ALREADY_EXISTS) {
    CloseHandle(memory);
    return nullptr;
  }
  Shared* s = static_cast<Shared*>(MapViewOfFile(memory, FILE_MAP_ALL_ACCESS, 0, 0, sizeof(Shared)));
  const HANDLE mutex = CreateMutexW(nullptr, FALSE, (name + L"-lock").c_str());
  if (s == nullptr || mutex == nullptr) {
    Log("no terminal: error %lu", GetLastError());
    if (s) UnmapViewOfFile(s);
    if (mutex) CloseHandle(mutex);
    CloseHandle(memory);
    return nullptr;
  }
  return std::shared_ptr<Pty>(new Pty{number, memory, mutex, s});
}

// Everybody who waits for this terminal looks again.  Without the lock.
void Tell(const Pty& p) {
  std::vector<DWORD> hosts;
  {
    Holds holds(&p);
    for (const Seat& seat : p.s->seats) {
      if (seat.host != 0 && seat.host != GetCurrentProcessId()) hosts.push_back(seat.host);
    }
  }
  FileChanged();
  for (DWORD host : hosts) WakeProcess(host);
}

// The rest is with the lock.
Seat* SeatOf(Shared* s, DWORD host) {
  Seat* empty = nullptr;
  for (Seat& seat : s->seats) {
    if (seat.host == host) return &seat;
    if (seat.host == 0 && !empty) empty = &seat;
  }
  if (empty) *empty = {host, {0, 0}};
  return empty;
}

// How many of these ends are open in programs that still run.
int Open(Shared* s, int which) {
  int count = 0;
  for (Seat& seat : s->seats) {
    if (seat.host == 0 || seat.ends[which] == 0) continue;
    if (ProcessLives(seat.host)) count += seat.ends[which];
    else seat = Seat();
  }
  return count;
}

// A line that is longer than all the room does not end it: what is too much is not taken.
bool RoomIn(const Shared* s) { return s->in_to - s->in_from < kIn - 2 || ((s->is.local & kICanon) && s->in_from == s->in_line); }
uint32_t RoomOut(const Shared* s) { return kOut - (s->out_to - s->out_from); }

void PutRaw(Shared* s, uint8_t c) {
  if (RoomOut(s) == 0) return;  // (only echo comes here with no room)
  s->out[s->out_to++ % kOut] = c;
}

// What programs write, and echo: with the changes that the program wants.
void PutOut(Shared* s, uint8_t c) {
  if (s->is.output & kOPost) {
    if (c == '\n' && (s->is.output & kONlCr)) {
      PutRaw(s, '\r');
      s->column = 0;
    } else if (c == '\r' && (s->is.output & kOCrNl)) {
      c = '\n';
    } else if (c == '\t' && (s->is.output & kTabs) == kTabs) {
      for (int n = 8 - s->column % 8; n > 0; n--, s->column++) PutRaw(s, ' ');
      return;
    }
  }
  if (c == '\r') s->column = 0;
  else if (c == '\b') s->column -= s->column > 0;
  else if (c == '\t') s->column += 8 - s->column % 8;
  else if (c >= 32 && (c & 0xC0) != 0x80) s->column++;  // (the other bytes of a letter in UTF-8 take no place)
  PutRaw(s, c);
}

bool IsControl(uint8_t c) { return (c < 32 && c != '\t' && c != '\n') || c == 127; }

void Echo(Shared* s, uint8_t c) {
  if (!(s->is.local & kEcho) && !(c == '\n' && (s->is.local & kEchoNl))) return;
  if (IsControl(c) && (s->is.local & kEchoCtl)) {
    PutOut(s, '^');
    PutOut(s, c ^ 0x40);
  } else {
    PutOut(s, c);
  }
}

// How many places the echo of it takes.
int Width(const Shared* s, uint8_t c, int column) {
  if (c == '\t') return 8 - column % 8;
  if (IsControl(c)) return s->is.local & kEchoCtl ? 2 : 0;
  return (c & 0xC0) != 0x80;
}

// Takes the last letter of the line that is being written away.  Its first byte, or -1.
int Rub(Shared* s) {
  if (s->in_to == s->in_line) return -1;
  uint8_t c = static_cast<uint8_t>(s->in[--s->in_to % kIn]);
  while ((s->is.input & kIUtf8) && (c & 0xC0) == 0x80 && s->in_to != s->in_line) c = static_cast<uint8_t>(s->in[--s->in_to % kIn]);
  if ((s->is.local & kEcho) && (s->is.local & kEchoE)) {
    int column = s->line_column;  // where that letter began
    for (uint32_t at = s->in_line; at != s->in_to; at++) column += Width(s, static_cast<uint8_t>(s->in[at % kIn]), column);
    for (int n = Width(s, c, column); n > 0; n--) {
      PutOut(s, '\b');
      if (c == '\t') continue;  // nothing is written there
      PutOut(s, ' ');
      PutOut(s, '\b');
    }
  } else if (s->is.local & kEcho) {
    Echo(s, s->is.keys[kErase]);
  }
  return c;
}

void Push(Shared* s, uint16_t c) {
  if (s->in_to == s->in_line) s->line_column = s->column;
  if (s->in_to - s->in_from < kIn) s->in[s->in_to++ % kIn] = c;
}

// One byte from the keyboard.  Returns the signal that it is for the program in front, or 0.
int Type(Shared* s, uint8_t c) {
  const Termios& is = s->is;
  const auto key = [&is, c](int which) { return is.keys[which] != 0 && c == is.keys[which]; };
  if (is.input & kIStrip) c &= 0x7F;
  if (s->literal) {
    s->literal = false;
    Push(s, c);
    Echo(s, c);
    if (!(is.local & kICanon)) s->in_line = s->in_to;
    return 0;
  }
  if (is.local & kISig) {
    const int signal = key(kIntr) ? 2 : key(kQuit) ? 3 : key(kSusp) ? 20 : 0;
    if (signal != 0) {
      if (!(is.local & kNoFlush)) {
        s->in_from = s->in_line = s->in_to;
        s->out_from = s->out_to;
      }
      s->held = false;
      Echo(s, c);
      return signal;
    }
  }
  if (is.input & kIXon) {
    if (key(kStart)) return s->held = false, 0;
    if (key(kStop)) return s->held = true, 0;
    if (is.input & kIXAny) s->held = false;
  }
  if (c == '\r') {
    if (is.input & kIgnCr) return 0;
    if (is.input & kICrNl) c = '\n';
  } else if (c == '\n' && (is.input & kInlCr)) {
    c = '\r';
  }
  if (!(is.local & kICanon)) {
    Push(s, c);
    Echo(s, c);
    s->in_line = s->in_to;
    return 0;
  }
  const bool more = is.local & kIExten;
  if (key(kErase)) {
    Rub(s);
  } else if (more && key(kWErase)) {
    const auto last = [s] { return s->in_to == s->in_line ? 0 : s->in[(s->in_to - 1) % kIn]; };
    while (last() == ' ' || last() == '\t') Rub(s);
    while (last() != 0 && last() != ' ' && last() != '\t') Rub(s);
  } else if (key(kKill)) {
    while (Rub(s) >= 0) {}
  } else if (more && key(kLNext)) {
    s->literal = true;
    if ((is.local & kEcho) && (is.local & kEchoCtl)) {
      PutOut(s, '^');  // what comes now is written over it
      PutOut(s, '\b');
    }
  } else if (key(kEof)) {
    Push(s, kEnd);
    s->in_line = s->in_to;
  } else if (c == '\n' || key(kEol) || (more && key(kEol2))) {
    Push(s, c | kLineEnds);
    s->in_line = s->in_to;
    Echo(s, c);
  } else if (s->in_to - s->in_from >= kIn - 2) {
    PutRaw(s, 7);  // no more fits into a line
  } else {
    Push(s, c);
    Echo(s, c);
  }
  return 0;
}

class PtyEnd : public File {
 public:
  // counted: whoever started this program has counted this end already.
  PtyEnd(std::shared_ptr<Pty> pty, bool master, bool counted) : p_(std::move(pty)), master_(master) {
    Holds holds(p_.get());
    if (!counted) {
      if (Seat* seat = SeatOf(p_->s, GetCurrentProcessId())) seat->ends[!master_]++;
    }
    if (!master_) p_->s->opened = true;
  }
  ~PtyEnd() override {
    int session = 0, foreground = 0;
    {
      Holds holds(p_.get());
      Shared* s = p_->s;
      for (Seat& seat : s->seats) {
        if (seat.host != GetCurrentProcessId()) continue;
        seat.ends[!master_]--;
        if (seat.ends[0] <= 0 && seat.ends[1] <= 0) seat = Seat();
      }
      if (master_ && Open(s, 0) == 0) {
        session = s->session;
        foreground = s->foreground;
      }
    }
    Tell(*p_);
    if (session == 0) return;
    // The window is closed.
    SetTerminal(session, -1);
    SignalProcesses(session, session, 1);
    SignalProcesses(session, session, 18);
    if (foreground != 0 && foreground != session) SignalProcesses(session, -foreground, 1);
  }

  int64_t Read(void* data, uint64_t size, int64_t) override {
    if (size == 0) return 0;
    uint8_t* out = static_cast<uint8_t*>(data);
    uint64_t got = 0, deadline = UINT64_MAX;
    const Thread* t = CurrentThread();
    for (;;) {
      const uint32_t seen = FileChanges();
      if (!master_) {
        if (int64_t e = Behind(21)) return e;
      }
      bool done;
      {
        Holds holds(p_.get());
        const uint64_t before = got;
        done = master_ ? Shown(out, size, &got) : Typed(out, size, &got);
        if (!done && !master_ && !(p_->s->is.local & kICanon)) {
          const uint8_t least = p_->s->is.keys[kMin], time = p_->s->is.keys[kTime];
          if (least == 0 && time == 0) done = true;
          // (With VMIN the clock runs from one byte to the next.)
          if (time != 0 && (least == 0 ? deadline == UINT64_MAX : got != before)) deadline = Nanoseconds(1) + time * 100000000ull;
        }
        if (!done && Open(p_->s, master_ ? 1 : 0) == 0 && (!master_ || p_->s->opened)) {
          if (got == 0 && master_) return -kEIO;
          done = true;
        }
      }
      if (done) break;
      if (flags & kNonBlock) {
        if (got == 0) return -kEAGAIN;
        break;
      }
      if (deadline != UINT64_MAX && Nanoseconds(1) >= deadline) break;
      if (t && (t->pending & ~t->signal_mask)) {
        if (got == 0) return -kEINTR;
        break;
      }
      WaitForFileChange(seen, deadline);
    }
    Tell(*p_);  // there is room again
    return got;
  }

  int64_t Write(const void* data, uint64_t size, int64_t) override {
    const uint8_t* in = static_cast<const uint8_t*>(data);
    uint64_t done = 0;
    const Thread* t = CurrentThread();
    while (done < size) {
      const uint32_t seen = FileChanges();
      if (!master_) {
        bool stops;
        {
          Holds holds(p_.get());
          stops = p_->s->is.local & kToStop;
        }
        if (int64_t e = stops ? Behind(22) : 0) return e;
      }
      const uint64_t before = done;
      int signal = 0, foreground = 0;
      {
        Holds holds(p_.get());
        Shared* s = p_->s;
        if (!master_ && Open(s, 0) == 0) return -kEIO;
        if (master_) {
          while (done < size && signal == 0 && RoomIn(s)) signal = Type(s, in[done++]);
          foreground = s->foreground;
        } else if (!s->held) {
          while (done < size && RoomOut(s) >= 8) PutOut(s, in[done++]);
        }
      }
      if (done != before) Tell(*p_);
      if (signal != 0 && foreground != 0) SignalProcesses(foreground, -foreground, signal);
      if (done != before) continue;
      if (flags & kNonBlock) return done ? static_cast<int64_t>(done) : -kEAGAIN;
      if (t && (t->pending & ~t->signal_mask)) return done ? static_cast<int64_t>(done) : -kEINTR;
      WaitForFileChange(seen, UINT64_MAX);
    }
    return done;
  }

  int Poll(int events) override {
    Holds holds(p_.get());
    Shared* s = p_->s;
    int ready = 0;
    if (master_) {
      if (s->out_to != s->out_from) ready |= 1;
      if (RoomIn(s)) ready |= 4;
      if (s->opened && Open(s, 1) == 0) ready |= 0x10;
    } else {
      const uint32_t least = s->is.local & kICanon || s->is.keys[kTime] ? 1 : std::max<uint32_t>(1, s->is.keys[kMin]);
      if (s->in_line - s->in_from >= least) ready |= 1;
      if (RoomOut(s) >= 8 && !s->held) ready |= 4;
      if (Open(s, 0) == 0) ready |= 0x1D;
    }
    return ready & (events | 0x18);
  }

  int64_t GetStat(Stat* out) override {
    *out = Stat();
    out->dev = 0x18;
    out->ino = master_ ? 2 : 3 + p_->number;
    out->nlink = 1;
    out->mode = 0020000 | (master_ ? 0666 : 0620);
    out->uid = g_user;
    out->gid = g_group;
    out->rdev = master_ ? 0x502 : 0x8800 | p_->number;
    out->blksize = 1024;
    return 0;
  }

  int Terminal() override { return master_ ? -1 : p_->number; }

  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    const int self = ProcessOf(CurrentThread());
    Shared* s = p_->s;
    switch (static_cast<uint32_t>(request)) {
      case 0x5401: {  // TCGETS
        Termios now;
        {
          Holds holds(p_.get());
          now = s->is;
        }
        return WriteGuest(argument, now) ? 0 : -kEFAULT;
      }
      case 0x5402:
      case 0x5403:
      case 0x5404: {  // TCSETS: now, or when all is written, or with the input forgotten
        Termios now;
        if (!ReadGuest(argument, &now)) return -kEFAULT;
        if (!master_) {
          if (int64_t e = Behind(22)) return e;
        }
        {
          Holds holds(p_.get());
          if (request == 0x5404) s->in_from = s->in_line = s->in_to;
          // What was typed of a line can be read at once when there are no more lines.
          if ((s->is.local & kICanon) && !(now.local & kICanon)) s->in_line = s->in_to;
          s->is = now;
          if (!(now.input & kIXon)) s->held = false;
        }
        Tell(*p_);
        return 0;
      }
      case 0x5409: case 0x5425: return 0;  // TCSBRK, TCSBRKP
      case 0x540A:                         // TCXONC
      case 0x540B: {                       // TCFLSH
        {
          Holds holds(p_.get());
          if (request == 0x540A) {
            if (argument < 2) s->held = argument == 0;
          } else {
            if (argument > 2) return -kEINVAL;
            const bool input = argument != 1, output = argument != 0;
            if (master_ ? output : input) s->in_from = s->in_line = s->in_to;
            if (master_ ? input : output) s->out_from = s->out_to;
          }
        }
        Tell(*p_);
        return 0;
      }
      case 0x540C: case 0x540D: return 0;  // TIOCEXCL, TIOCNXCL
      case 0x540E: {                       // TIOCSCTTY
        if (SessionOf(self) != self) return -kEPERM;
        return Belongs(self) ? 0 : -kEPERM;
      }
      case 0x540F: {  // TIOCGPGRP
        int group;
        {
          Holds holds(p_.get());
          if (!master_ && (s->session == 0 || s->session != SessionOf(self))) return -kENOTTY;
          group = s->foreground;
        }
        return WriteGuest(argument, group) ? 0 : -kEFAULT;
      }
      case 0x5410: {  // TIOCSPGRP
        int group;
        if (!ReadGuest(argument, &group)) return -kEFAULT;
        if (group <= 0) return -kEINVAL;
        if (!master_) {
          if (int64_t e = Behind(22)) return e;
        }
        Holds holds(p_.get());
        if (s->session == 0 || s->session != SessionOf(self)) return -kENOTTY;
        s->foreground = group;
        return 0;
      }
      case 0x5411: {  // TIOCOUTQ
        int waits;
        {
          Holds holds(p_.get());
          waits = master_ ? 0 : static_cast<int>(s->out_to - s->out_from);
        }
        return WriteGuest(argument, waits) ? 0 : -kEFAULT;
      }
      case 0x5413: {  // TIOCGWINSZ
        uint16_t size[4];
        {
          Holds holds(p_.get());
          memcpy(size, s->size, sizeof size);
        }
        return WriteGuest(argument, size) ? 0 : -kEFAULT;
      }
      case 0x5414: {  // TIOCSWINSZ
        uint16_t size[4];
        if (!ReadGuest(argument, &size)) return -kEFAULT;
        int group = 0;
        {
          Holds holds(p_.get());
          if (memcmp(s->size, size, sizeof size) != 0) group = s->foreground;
          memcpy(s->size, size, sizeof size);
        }
        if (group != 0) SignalProcesses(group, -group, 28);
        return 0;
      }
      case 0x541B: {  // FIONREAD
        int there;
        {
          Holds holds(p_.get());
          there = static_cast<int>(master_ ? s->out_to - s->out_from : s->in_line - s->in_from);
        }
        return WriteGuest(argument, there) ? 0 : -kEFAULT;
      }
      case 0x5422: {  // TIOCNOTTY
        if (TerminalOf(self) != p_->number) return -kENOTTY;
        const int session = SessionOf(self);
        if (session == self) {
          SetTerminal(session, -1);
          Holds holds(p_.get());
          s->session = s->foreground = 0;
        }
        return 0;
      }
      case 0x5429: {  // TIOCGSID
        int session;
        {
          Holds holds(p_.get());
          session = s->session;
        }
        if (session == 0) return -kENOTTY;
        return WriteGuest(argument, session) ? 0 : -kEFAULT;
      }
      case 0x80045430: return !master_ ? -kENOTTY : WriteGuest(argument, p_->number) ? 0 : -kEFAULT;  // TIOCGPTN
      case 0x40045431: {  // TIOCSPTLCK
        int lock;
        if (!master_) return -kENOTTY;
        if (!ReadGuest(argument, &lock)) return -kEFAULT;
        Holds holds(p_.get());
        s->locked = lock != 0;
        return 0;
      }
      case 0x5441: {  // TIOCGPTPEER
        if (!master_) return -kENOTTY;
        int64_t error = 0;
        FileRef other = OpenTerminal("/dev/pts/" + std::to_string(p_->number), static_cast<int>(argument), &error);
        if (other == nullptr) return error;
        other->path = "/dev/pts/" + std::to_string(p_->number);
        other->flags = static_cast<int>(argument) & ~02000000;
        return AddFile(other, argument & 02000000);
      }
      default: return -kENOTTY;
    }
  }

  // It becomes the terminal of the session of `self`, which has none.
  bool Belongs(int self) {
    const int now = TerminalOf(self);
    {
      Holds holds(p_.get());
      if (p_->s->session == self) return true;
      if (p_->s->session != 0 || now >= 0) return false;
      p_->s->session = self;
      p_->s->foreground = GroupOf(self);
    }
    SetTerminal(self, p_->number);
    return true;
  }

 private:
  // Only the group in front may read, and change things: others are stopped with that signal.
  int64_t Behind(int signal) {
    const Thread* t = CurrentThread();
    const int self = ProcessOf(t);
    const int group = GroupOf(self);
    {
      Holds holds(p_.get());
      if (p_->s->session == 0 || p_->s->session != SessionOf(self) || p_->s->foreground == group) return 0;
    }
    if (t && (Ignores(t, signal) || (t->signal_mask & 1ull << (signal - 1)))) return signal == 21 ? -kEIO : 0;
    // (A child of vfork cannot stand still while its parent waits for it; family.cc)
    const bool plays = t && Plays(t);
    if (plays && signal == 22) return 0;
    if (OrphanedGroup(group) || plays) return -kEIO;
    SignalProcesses(self, -group, signal);
    return -kEINTR;
  }

  // For the master: what the programs wrote.  True if that is all for now.
  bool Shown(uint8_t* out, uint64_t size, uint64_t* got) {
    Shared* s = p_->s;
    while (*got < size && s->out_from != s->out_to) out[(*got)++] = s->out[s->out_from++ % kOut];
    return *got > 0;
  }

  bool Typed(uint8_t* out, uint64_t size, uint64_t* got) {
    Shared* s = p_->s;
    const bool lines = s->is.local & kICanon;
    while (*got < size && s->in_from != s->in_line) {
      const uint16_t c = s->in[s->in_from++ % kIn];
      if (c == kEnd) return true;
      out[(*got)++] = static_cast<uint8_t>(c);
      if (lines && (c & kLineEnds)) return true;
    }
    if (lines) return *got > 0;
    return *got > 0 && *got >= std::min<uint64_t>(size, s->is.keys[kMin]);
  }

  const std::shared_ptr<Pty> p_;
  const bool master_;
};

// The number in /dev/pts/5, or -1.  (0 is where a program of Windows shows what programs say; file.cc)
int NumberOf(const std::string& path) {
  if (!path.starts_with("/dev/pts/") || path.size() < 10 || path.size() > 12) return -1;
  int number = 0;
  for (size_t i = 9; i < path.size(); i++) {
    if (path[i] < '0' || path[i] > '9') return -1;
    number = number * 10 + path[i] - '0';
  }
  return number > 0 ? number : -1;
}

}  // namespace

FileRef OpenTerminal(const std::string& path, int flags, int64_t* error) {
  *error = 0;
  if (path == "/dev/ptmx" || path == "/dev/pts/ptmx") {
    for (int number = 1; number < kMost; number++) {
      const std::shared_ptr<Pty> p = Connect(number, true);
      if (p == nullptr) continue;
      {
        Holds holds(p.get());
        p->s->is = Termios();
        p->s->locked = true;
        p->s->made = true;
      }
      return std::make_shared<PtyEnd>(p, true, false);
    }
    *error = -kENOSPC;
    return nullptr;
  }
  const int self = ProcessOf(CurrentThread());
  int number = NumberOf(path);
  if (path == "/dev/tty") {
    number = TerminalOf(self);
    if (number < 0) *error = -kENXIO;
  }
  if (number < 0) return nullptr;
  const std::shared_ptr<Pty> p = Connect(number, false);
  if (p == nullptr) {
    *error = path == "/dev/tty" ? -kENXIO : -kENOENT;
    return nullptr;
  }
  {
    Holds holds(p.get());
    if (!p->s->made || p->s->locked || Open(p->s, 0) == 0) {
      *error = -kEIO;
      return nullptr;
    }
  }
  auto file = std::make_shared<PtyEnd>(p, false, false);
  if (!(flags & kNoCtty) && SessionOf(self) == self) file->Belongs(self);
  return file;
}

bool StatTerminal(const std::string& path, Stat* out, int64_t* error) {
  const int number = NumberOf(path);
  const bool master = path == "/dev/ptmx" || path == "/dev/pts/ptmx", own = path == "/dev/tty";
  if (number < 0 && !master && !own) return false;
  *error = 0;
  if (number > 0 && Connect(number, false) == nullptr) {
    *error = -kENOENT;
    return true;
  }
  *out = Stat();
  out->dev = number > 0 ? 0x18 : 5;
  out->ino = number > 0 ? 3 + number : master ? 2 : 1;
  out->nlink = 1;
  out->mode = 0020000 | (number > 0 ? 0620 : 0666);
  out->uid = number > 0 ? g_user : 0;
  out->gid = number > 0 ? g_group : 0;
  out->rdev = number > 0 ? 0x8800 | number : master ? 0x502 : 0x500;
  out->blksize = 1024;
  return true;
}

int ForegroundOf(int number) {
  const std::shared_ptr<Pty> p = number > 0 ? Connect(number, false) : nullptr;
  if (p == nullptr) return -1;
  Holds holds(p.get());
  return p->s->foreground;
}

void LeaveTerminals(DWORD host) {
  for (int number = 1; number < kMost; number++) {
    const std::shared_ptr<Pty> p = Connect(number, false);
    if (p == nullptr) continue;
    bool had = false;
    {
      Holds holds(p.get());
      for (Seat& seat : p->s->seats) {
        if (seat.host != host) continue;
        seat = Seat();
        had = true;
      }
    }
    if (had) Tell(*p);  // the other end may wait for just this
  }
}

void GiveTerminal(int number, DWORD host) {
  const std::shared_ptr<Pty> p = Connect(number, false);
  if (p == nullptr) return;
  Holds holds(p.get());
  if (Seat* seat = SeatOf(p->s, host)) seat->ends[1]++;
}

FileRef TakeTerminal(int number) {
  const std::shared_ptr<Pty> p = Connect(number, false);
  if (p == nullptr) return nullptr;
  auto file = std::make_shared<PtyEnd>(p, false, true);
  file->path = "/dev/pts/" + std::to_string(number);
  file->flags = 2;
  return file;
}
