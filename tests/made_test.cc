// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Finds the system calls in much code of the kind that made.c runs, a page or two at a time as
// the engine does, and changes them as it would.  Every one has to be found, and nothing else.
#include "../runtime/made.h"

#include <stdio.h>
#include <stdlib.h>
#include <sys/mman.h>

#include <algorithm>
#include <set>

#include "made_code.h"

static std::set<const uint8_t*> changed;
bool WasChanged(const uint8_t* p) { return changed.count(p) != 0; }

int main(int, char** argv) {
  code = static_cast<unsigned char*>(mmap(nullptr, kSize, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0));
  long functions = 0, calls = 0, segments = 0, missed = 0, wrong = 0;
  for (int round = 0; round < atoi(argv[1]); round++) {
    with_gs = round % 2 == 0;
    MakeAll();
    changed.clear();
    std::set<uint32_t> real, found, none;
    for (int i = 0; i < made; i++) {
      if (all[i].syscall) real.insert(all[i].syscall);
      if (all[i].segment >= 0) real.insert(all[i].segment), segments++;
    }
    // (The second time all are changed already, and nothing more may be.)
    for (int page = 0, before = 0; page < kPages || !before; ) {
      if (page == kPages) page = 0, before = 1;
      const std::set<uint32_t>& expected = before ? none : real;
      const int pages = std::min<int>(kPages - page, 1 + Random() % 2);
      uint8_t *from = code + page * 4096, *last = from + pages * 4096;
      const uint8_t *readable = page ? from - kAround : from, *end = page + pages < kPages ? last + 16 : last;
      const auto is = [&](const uint8_t* p) {
        const uint32_t at = static_cast<uint32_t>(p - code);
        found.insert(at);
        if (!expected.count(at) && wrong++ < 10) {
          printf("wrong at %x, in %d:", at, page);
          for (const uint8_t* b = std::max<const uint8_t*>(code, p - 24); b < p + 12; b++) printf(b == p ? " [%02x" : " %02x", *b);
          printf("\n");
        }
      };
      ForEachSyscall(readable, from, last, end, with_gs, [&](uint8_t* p, uint8_t* mov) {
        is(p);
        changed.insert(p);
        *p = kShortTrap;
        if (mov) {
          const uint32_t distance = static_cast<uint32_t>(Random() & 0x7FFFFFF);
          *mov = 0xE9;
          memcpy(mov + 1, &distance, 4);
          memset(mov + 5, 0x90, p - mov - 5);
        }
      });
      if (with_gs) ForEachSegment(readable, from, last, end, [&](uint8_t* p, const Insn& in) {
        is(p);
        changed.insert(p);
        if (last - p >= in.length && in.length >= 6) {
          const uint32_t distance = static_cast<uint32_t>(Random() & 0x7FFFFFF);
          memset(p, kLongJump, in.length - 5);
          p[in.length - 5] = 0xE9;
          memcpy(p + in.length - 4, &distance, 4);
        } else {
          *p = kShortTrap;
        }
      });
      page += pages;
    }
    for (uint32_t at : real) {
      if (found.count(at) || missed++ >= 10) continue;
      printf("missed at %x:", at);
      for (const uint8_t* b = std::max(code, code + at - 24); b < code + at + 12; b++) printf(b == code + at ? " [%02x" : " %02x", *b);
      printf("\n");
    }
    functions += made;
    calls += static_cast<long>(real.size());
  }
  printf("made code: %ld functions with %ld system calls and uses of gs (%ld): %ld missed, %ld wrong\n", functions, calls, segments, missed, wrong);
  return missed || wrong;
}
