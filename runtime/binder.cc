// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// /dev/binder, through which processes of a phone call each other.  Here an app
// has all its services in its own process and calls them directly, so there is
// nobody at the other side: every call that does come here gets the answer that
// Linux gives when the other process has ended.
#include <algorithm>

#include "engine.h"

namespace {

enum : uint32_t {
  // What a program writes
  kTransaction = 0x40406300,
  kTransactionSg = 0x40486311,
  // What it reads
  kNoop = 0x720C,
  kDeadReply = 0x7205,
  kTransactionComplete = 0x7206,
};

struct WriteRead {
  uint64_t write_size, write_consumed, write_buffer, read_size, read_consumed, read_buffer;
};

class Binder : public File {
 public:
  int64_t Read(void*, uint64_t, int64_t) override { return 0; }  // an empty mapping
  int64_t Write(const void*, uint64_t, int64_t) override { return -kEINVAL; }
  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 1;
    out->nlink = 1;
    out->mode = 0020666;
    out->rdev = 0x0A00 | 57;
    out->blksize = 4096;
    return 0;
  }
  int Poll(int) override { return 0; }

  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    switch (static_cast<uint32_t>(request)) {
      case 0xC0046209: return WriteGuest(argument, int32_t{8}) ? 0 : -kEFAULT;  // the version
      case 0xC0306201: return Exchange(argument);
      case 0x40046205:  // most threads
      case 0x40046208:  // this thread ends
      case 0x40046210:  // report floods of calls
        return 0;
      default: return -kEINVAL;
    }
  }

 private:
  static int64_t Exchange(uint64_t argument) {
    WriteRead w;
    if (!ReadGuest(argument, &w)) return -kEFAULT;
    uint32_t answers[64] = {kNoop};
    size_t count = 1;
    while (w.write_consumed + 4 <= w.write_size) {
      const uint64_t at = w.write_buffer + w.write_consumed;
      uint32_t command;
      if (!ReadGuest(at, &command)) return -kEFAULT;
      if (command == kTransaction || command == kTransactionSg) {
        uint32_t flags;
        if (!ReadGuest(at + 4 + 20, &flags)) return -kEFAULT;
        const bool one_way = flags & 1;
        if (count < 64) answers[count++] = one_way ? kTransactionComplete : kDeadReply;
      }
      // Each command says how much data follows it.
      w.write_consumed += 4 + (command >> 16 & 0x3FFF);
    }
    int64_t result = 0;
    if (w.read_size >= 8) {
      if (count == 1) {
        // A thread that waits for calls from others.
        Waits waits;
        WaitForSingleObject(CurrentThread()->event, INFINITE);
        result = -kEINTR;
      } else {
        const uint64_t n = std::min<uint64_t>(count, w.read_size / 4);
        for (uint64_t i = 0; i < n; i++) {
          if (!WriteGuest(w.read_buffer + 4 * i, answers[i])) return -kEFAULT;
        }
        w.read_consumed = 4 * n;
      }
    }
    return WriteGuest(argument, w) ? result : -kEFAULT;
  }
};

}  // namespace

FileRef NewBinder() { return std::make_shared<Binder>(); }
