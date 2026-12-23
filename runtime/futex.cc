// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

#include <algorithm>
#include <list>
#include <unordered_map>

#include "engine.h"

namespace {

struct Waiter {
  HANDLE event;
  uint64_t address;  // its PrivateKey or SharedKey
  uint32_t bits;
  bool woken;
};
SRWLOCK g_lock = SRWLOCK_INIT;
std::unordered_map<uint64_t, std::list<Waiter*>> g_waiters;

int WakeLocked(uint64_t address, int count, uint32_t bits) {
  auto it = g_waiters.find(address);
  if (it == g_waiters.end()) return 0;
  int woken = 0;
  for (auto w = it->second.begin(); w != it->second.end() && woken < count;) {
    if ((*w)->bits & bits) {
      (*w)->woken = true;
      SetEvent((*w)->event);
      w = it->second.erase(w);
      woken++;
    } else {
      ++w;
    }
  }
  if (it->second.empty()) g_waiters.erase(it);
  return woken;
}

int64_t Wait(Thread* t, uint64_t address, uint64_t key, uint32_t value, uint32_t bits, uint64_t deadline) {
  Waiter w{t->event, key, bits, false};
  if (!Usable(address, 4, kProtRead)) return -kEFAULT;
  ResetEvent(t->event);
  {
    Lock lock(&g_lock);
    if (__atomic_load_n(reinterpret_cast<uint32_t*>(address), __ATOMIC_SEQ_CST) != value) {
      return -kEAGAIN;
    }
    g_waiters[key].push_back(&w);
  }
  for (;;) {
    DWORD wait = INFINITE;
    if (deadline != UINT64_MAX) {
      const uint64_t now = Nanoseconds(1);
      wait = now >= deadline ? 0
                             : static_cast<DWORD>(std::min<uint64_t>(
                                   (deadline - now + 999999) / 1000000, 1000000));
    }
    DWORD result;
    {
      Waits waits;
      result = WaitForSingleObject(t->event, wait);
    }
    Lock lock(&g_lock);
    if (w.woken) return 0;
    const bool signal = (t->pending & ~t->signal_mask) != 0;
    const bool late = result == WAIT_TIMEOUT && deadline != UINT64_MAX && Nanoseconds(1) >= deadline;
    if (!signal && !late) continue;
    auto it = g_waiters.find(w.address);
    it->second.remove(&w);
    if (it->second.empty()) g_waiters.erase(it);
    return signal ? -kEINTR : -kETIMEDOUT;
  }
}

}  // namespace

int FutexWake(uint64_t address, int count, uint32_t bits) {
  Lock lock(&g_lock);
  return WakeLocked(address, count, bits);
}

int64_t Futex(Thread* t, uint64_t address, int op, uint32_t value, uint64_t timeout,
              uint64_t address2, uint32_t value3) {
  const int command = op & 127;
  if (address & 3) return -kEINVAL;
  const auto key = [op](uint64_t a) { return op & 128 ? PrivateKey(a) : SharedKey(a); };
  switch (command) {
    case 0:    // WAIT: the timeout is relative
    case 9: {  // WAIT_BITSET: it is a point in time
      uint64_t deadline = UINT64_MAX;
      if (timeout != 0) {
        int64_t ts[2];
        if (!ReadGuest(timeout, &ts)) return -kEFAULT;
        if (ts[0] < 0 || ts[1] < 0 || ts[1] >= 1000000000) return -kEINVAL;
        const uint64_t ns = ts[0] > 4000000000 ? UINT64_MAX / 2 : ts[0] * 1000000000ull + ts[1];
        const uint64_t now = Nanoseconds(1);
        if (command == 0) {
          deadline = now + ns;
        } else if (op & 256) {  // CLOCK_REALTIME
          const uint64_t real = Nanoseconds(0);
          deadline = ns > real ? now + (ns - real) : now;
        } else {
          deadline = ns;
        }
      }
      if (command == 9 && value3 == 0) return -kEINVAL;
      return Wait(t, address, key(address), value, command == 9 ? value3 : ~0u, deadline);
    }
    case 1: return FutexWake(key(address), static_cast<int>(value), ~0u);
    case 10: return FutexWake(key(address), static_cast<int>(value), value3);
    case 5: {  // WAKE_OP: changes the second word, and wakes those who wait for either (Qt's semaphores)
      if (!Usable(address, 4, kProtRead) || !Usable(address2, 4, kProtWrite) || (address2 & 3)) return -kEFAULT;
      const uint64_t from = key(address), next = key(address2);
      const uint32_t what = value3 >> 28 & 7, compare = value3 >> 24 & 15;
      int32_t with = static_cast<int32_t>(value3 << 8) >> 20;
      const int32_t against = static_cast<int32_t>(value3 << 20) >> 20;
      if (value3 >> 31) with = static_cast<int32_t>(1u << (with & 31));
      if (what > 4 || compare > 5) return -kENOSYS;
      auto* word = reinterpret_cast<int32_t*>(address2);
      Lock lock(&g_lock);
      int32_t before = 0;
      switch (what) {
        case 0: before = __atomic_exchange_n(word, with, __ATOMIC_SEQ_CST); break;
        case 1: before = __atomic_fetch_add(word, with, __ATOMIC_SEQ_CST); break;
        case 2: before = __atomic_fetch_or(word, with, __ATOMIC_SEQ_CST); break;
        case 3: before = __atomic_fetch_and(word, ~with, __ATOMIC_SEQ_CST); break;
        case 4: before = __atomic_fetch_xor(word, with, __ATOMIC_SEQ_CST); break;
      }
      const bool too = compare == 0   ? before == against
                       : compare == 1 ? before != against
                       : compare == 2 ? before < against
                       : compare == 3 ? before <= against
                       : compare == 4 ? before > against
                                      : before >= against;
      int done = WakeLocked(from, static_cast<int>(value), ~0u);
      if (too) done += WakeLocked(next, static_cast<int>(timeout), ~0u);  // (as many as "timeout" says)
      return done;
    }
    case 3:    // REQUEUE
    case 4: {  // CMP_REQUEUE
      if (!Usable(address, 4, kProtRead)) return -kEFAULT;
      const uint64_t from = key(address), next = key(address2);
      Lock lock(&g_lock);
      if (command == 4 &&
          __atomic_load_n(reinterpret_cast<uint32_t*>(address), __ATOMIC_SEQ_CST) != value3) {
        return -kEAGAIN;
      }
      int done = WakeLocked(from, static_cast<int>(value), ~0u);
      auto it = g_waiters.find(from);
      const int limit = static_cast<int>(timeout);  // the argument has another meaning here
      if (it != g_waiters.end() && from != next) {
        std::list<Waiter*> moved;
        for (int i = 0; i < limit && !it->second.empty(); i++, done++) {
          it->second.front()->address = next;
          moved.splice(moved.end(), it->second, it->second.begin());
        }
        if (it->second.empty()) g_waiters.erase(it);
        if (!moved.empty()) {
          auto& to = g_waiters[next];
          to.splice(to.end(), moved);
        }
      }
      return done;
    }
    default:
      Log("futex operation %d is not supported yet", op);
      return -kENOSYS;
  }
}
