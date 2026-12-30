// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Timers that send a signal when they are due: timer_create, setitimer, alarm.
// (Those that are files are in file.cc.)

#include "engine.h"

#include <string.h>

#include <algorithm>
#include <map>
#include <memory>

namespace {

// (A timer of this kind costs something while it waits.)
struct ExactTimer {
  ~ExactTimer() {
    if (handle) CloseHandle(handle);
  }
  HANDLE handle = CreateWaitableTimerExW(nullptr, nullptr, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, TIMER_ALL_ACCESS);
};

struct Notice {  // struct sigevent
  uint64_t value;
  int signal, how, tid, unused[11];
};
static_assert(sizeof(Notice) == 64);
enum { kSignal = 0, kNothing = 1, kToThread = 4 };

class SignalTimer {
 public:
  SignalTimer(int id, int clock, const Notice& notice, int code)
      // (The time of one thread cannot be asked from another; that of the process is near.)
      : id_(id), clock_(clock == 3 || clock < 0 ? 2 : clock), code_(code), notice_(notice) {
    alarm_ = CreateThreadpoolTimer(Ring, this, nullptr);
    near_ = CreateThreadpoolWait(RingNear, this, nullptr);
  }
  ~SignalTimer() {
    {
      Lock lock(&lock_);
      due_ = 0;
    }
    Rest();
    WaitForThreadpoolTimerCallbacks(alarm_, TRUE);
    WaitForThreadpoolWaitCallbacks(near_, TRUE);
    CloseThreadpoolTimer(alarm_);
    CloseThreadpoolWait(near_);
  }
  void Set(bool absolute, uint64_t every, uint64_t first) {
    Lock lock(&lock_);
    every_ = every;
    due_ = first == 0 ? 0 : absolute ? first : Nanoseconds(clock_) + first;
    missed_ = 0;
    Arm();
  }
  void Get(uint64_t* every, uint64_t* left) {
    Lock lock(&lock_);
    const uint64_t now = Nanoseconds(clock_);
    *every = every_;
    *left = due_ == 0 ? 0 : due_ > now ? due_ - now : 1;
  }
  int Overrun() {
    Lock lock(&lock_);
    return reported_;
  }

 private:
  void Rest() {
    SetThreadpoolTimer(alarm_, nullptr, 0, 0);
    SetThreadpoolWait(near_, nullptr, nullptr);
    if (exact_.handle) CancelWaitableTimer(exact_.handle);
  }

  // The alarm of Windows is up to 16 ms late.  So it comes before the time, and an exact timer has the rest, as in WaitUntil().
  void Arm() {
    if (due_ == 0) {
      Rest();
      return;
    }
    const uint64_t now = Nanoseconds(clock_);
    uint64_t left = due_ > now ? due_ - now : 0;
    if (clock_ == 2) left = std::clamp<uint64_t>(left, 1000000, 10000000);  // it runs at a pace of its own
    LARGE_INTEGER wait;
    wait.QuadPart = -static_cast<int64_t>((left + 99) / 100);
    if (clock_ != 2 && left <= kShortWait && exact_.handle && SetWaitableTimer(exact_.handle, &wait, 0, nullptr, nullptr, FALSE)) {
      SetThreadpoolTimer(alarm_, nullptr, 0, 0);
      SetThreadpoolWait(near_, exact_.handle, nullptr);
      return;
    }
    if (clock_ != 2 && left > kShortWait) wait.QuadPart += kShortWait / 2 / 100;
    SetThreadpoolWait(near_, nullptr, nullptr);
    FILETIME when = {wait.LowPart, static_cast<DWORD>(wait.HighPart)};
    SetThreadpoolTimer(alarm_, &when, 0, 0);
  }

  // Any thread may get a signal to the process: the main one, unless it does not want it now.
  Thread* Target() const {
    if (notice_.how == kToThread) return FindThread(notice_.tid);
    const uint64_t bit = 1ull << (notice_.signal - 1);
    Thread* main = FindThread(pid_);
    if (main != nullptr && !(main->signal_mask & bit)) return main;
    for (int tid : ThreadIds()) {
      Thread* t = FindThread(tid);
      if (t != nullptr && ProcessOf(t) == pid_ && !(t->signal_mask & bit)) return t;
    }
    return main;
  }

  static void CALLBACK Ring(PTP_CALLBACK_INSTANCE, void* me, PTP_TIMER) { static_cast<SignalTimer*>(me)->Due(); }
  static void CALLBACK RingNear(PTP_CALLBACK_INSTANCE, void* me, PTP_WAIT, TP_WAIT_RESULT) { static_cast<SignalTimer*>(me)->Due(); }
  void Due() {
    Lock lock(&lock_);
    if (due_ == 0) return;
    const uint64_t now = Nanoseconds(clock_);
    if (now < due_) {
      Arm();
      return;
    }
    const uint64_t times = every_ ? 1 + (now - due_) / every_ : 1;
    due_ = every_ ? due_ + times * every_ : 0;
    Arm();
    if (notice_.how == kNothing) return;
    Thread* t = Target();
    if (t == nullptr) return;
    if (t->pending & 1ull << (notice_.signal - 1)) {  // the last one has not come yet
      missed_ += times;
      return;
    }
    reported_ = static_cast<int>(std::min<uint64_t>(missed_ + times - 1, INT32_MAX));
    missed_ = 0;
    uint8_t info[128] = {};
    memcpy(info + 8, &code_, 4);
    if (code_ == -2) {  // SI_TIMER
      memcpy(info + 16, &id_, 4);
      memcpy(info + 20, &reported_, 4);
      memcpy(info + 24, &notice_.value, 8);
    }
    SendSignal(t, notice_.signal, info);
  }

  const int pid_ = ProcessOf(CurrentThread());  // whose it is
  const int id_, clock_, code_;
  const Notice notice_;
  PTP_TIMER alarm_;
  PTP_WAIT near_;
  const ExactTimer exact_;
  SRWLOCK lock_ = SRWLOCK_INIT;
  uint64_t due_ = 0, every_ = 0, missed_ = 0;
  int reported_ = 0;
};

SRWLOCK g_lock = SRWLOCK_INIT;
std::map<std::pair<int, int>, std::shared_ptr<SignalTimer>> g_timers;  // of a process; -1 to -3: those of setitimer
int g_next = 0;

std::shared_ptr<SignalTimer> Find(int id) {
  Lock lock(&g_lock);
  auto it = g_timers.find({ProcessOf(CurrentThread()), id});
  return it == g_timers.end() ? nullptr : it->second;
}

// The timer that every process has for one of three clocks.
std::shared_ptr<SignalTimer> OfProcess(int which) {
  static const int signals[] = {14, 26, 27};  // SIGALRM, SIGVTALRM, SIGPROF
  Lock lock(&g_lock);
  auto& t = g_timers[{ProcessOf(CurrentThread()), -1 - which}];
  if (t == nullptr) t = std::make_shared<SignalTimer>(0, which == 0 ? 1 : 2, Notice{0, signals[which], kSignal}, 0x80);
  return t;
}

}  // namespace

void WaitUntil(HANDLE event, uint64_t deadline) {
  if (deadline == UINT64_MAX) {
    WaitForSingleObject(event, INFINITE);
    return;
  }
  const uint64_t now = Nanoseconds(1);
  if (now >= deadline) return;
  const uint64_t left = deadline - now;
  if (left <= kShortWait) {
    static thread_local const ExactTimer timer;
    LARGE_INTEGER due;
    due.QuadPart = -static_cast<int64_t>((left + 99) / 100);
    if (timer.handle && SetWaitableTimer(timer.handle, &due, 0, nullptr, nullptr, FALSE)) {
      const HANDLE both[] = {timer.handle, event};
      WaitForMultipleObjects(event ? 2 : 1, both, FALSE, INFINITE);
      return;
    }
  }
  const DWORD wait = left > kShortWait ? LongWait(left) : static_cast<DWORD>((left + 999999) / 1000000);
  if (event) WaitForSingleObject(event, wait);
  else ::Sleep(wait);
}

int64_t TimerCall(int number, uint64_t a, uint64_t b, uint64_t c, uint64_t d) {
  constexpr uint64_t kSecond = 1000000000;
  const int id = static_cast<int>(a);
  uint64_t every, left;
  switch (number) {
    case 36:    // getitimer
    case 38: {  // setitimer
      if (a > 2) return -kEINVAL;
      const auto t = OfProcess(id);
      const uint64_t old_at = number == 36 ? b : c;
      t->Get(&every, &left);
      if (number == 38) {
        uint64_t given[4] = {};
        if (b != 0 && !ReadGuest(b, &given)) return -kEFAULT;
        if (given[1] >= 1000000 || given[3] >= 1000000) return -kEINVAL;
        t->Set(false, given[0] * kSecond + given[1] * 1000, given[2] * kSecond + given[3] * 1000);
      }
      const uint64_t old[4] = {every / kSecond, every % kSecond / 1000, left / kSecond, left % kSecond / 1000};
      return old_at == 0 || WriteGuest(old_at, old) ? 0 : -kEFAULT;
    }
    case 37: {  // alarm
      const auto t = OfProcess(0);
      t->Get(&every, &left);
      t->Set(false, 0, static_cast<uint32_t>(a) * kSecond);
      return (left + kSecond - 1) / kSecond;
    }
    case 222: {  // timer_create
      if (id > 11 || id == 4 || id == 5 || id == 6 || id == 10) return -kEINVAL;
      Notice notice = {0, 14, kSignal};
      if (b != 0 && !ReadGuest(b, &notice)) return -kEFAULT;
      if (notice.how != kSignal && notice.how != kNothing && notice.how != kToThread) return -kEINVAL;
      if (notice.how != kNothing && (notice.signal < 1 || notice.signal > 64)) return -kEINVAL;
      if (notice.how == kToThread && FindThread(notice.tid) == nullptr) return -kEINVAL;
      int made;
      {
        Lock lock(&g_lock);
        made = g_next++;
        if (b == 0) notice.value = made;
        g_timers[{ProcessOf(CurrentThread()), made}] = std::make_shared<SignalTimer>(made, id, notice, -2);
      }
      return WriteGuest(c, made) ? 0 : -kEFAULT;
    }
    case 226: {  // timer_delete
      std::shared_ptr<SignalTimer> t;  // (it ends without the lock)
      Lock lock(&g_lock);
      auto it = id < 0 ? g_timers.end() : g_timers.find({ProcessOf(CurrentThread()), id});
      if (it == g_timers.end()) return -kEINVAL;
      t = std::move(it->second);
      g_timers.erase(it);
      return 0;
    }
  }
  const auto t = id < 0 ? nullptr : Find(id);
  if (t == nullptr) return -kEINVAL;
  if (number == 225) return t->Overrun();
  t->Get(&every, &left);
  const uint64_t old_at = number == 223 ? d : b;
  if (number == 223) {  // timer_settime
    uint64_t given[4];
    if (!ReadGuest(c, &given)) return -kEFAULT;
    if (given[1] >= kSecond || given[3] >= kSecond) return -kEINVAL;
    t->Set(b & 1, given[0] * kSecond + given[1], given[2] * kSecond + given[3]);
  }
  const uint64_t old[4] = {every / kSecond, every % kSecond, left / kSecond, left % kSecond};
  return old_at == 0 || WriteGuest(old_at, old) ? 0 : -kEFAULT;
}
