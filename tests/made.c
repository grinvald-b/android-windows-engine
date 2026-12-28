// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Code that a program makes itself, as the JavaScript of a browser does: a page at a time may
// be written, and then run.  In its numbers there are bytes that look like a system call, and
// they must stay as they are; real system calls between them must work.  So must uses of gs.  But
// where ART is, gs is its own: with "art" there are only numbers that look exactly like them.
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>

#include "made_code.h"

int main(int count, char** words) {
  if (count > 1 && !strcmp(words[1], "art")) {
    const int file = open("/apex/com.android.art/lib64/libart.so", O_RDONLY);
    if (file < 0 || mmap(NULL, 4096, PROT_READ, MAP_PRIVATE, file, 0) == MAP_FAILED) return 2;
    close(file);
    with_gs = 0;
  }
  code = mmap(NULL, kSize, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  MakeAll();
  if (syscall(SYS_arch_prctl, 0x1001 /* ARCH_SET_GS */, of_gs)) return 1;
  int wrong = 0;
  for (int round = 0; round < 2; round++) {
    // A page, or two: each time only what was changed.
    for (int page = 0; page < kPages; page += 1 + (page + round) % 2) {
      const int pages = (page + round) % 2 && page + 1 < kPages ? 2 : 1;
      mprotect(code + page * 4096, pages * 4096, PROT_READ | PROT_WRITE);
      mprotect(code + page * 4096, pages * 4096, PROT_READ | PROT_EXEC);
    }
    for (int i = 0; i < made; i++) {
      const uint64_t got = ((uint64_t(*)(void))(code + all[i].at))();
      if (got == all[i].wanted) continue;
      if (wrong++ < 5) printf("function %d at %x: %llx, not %llx\n", i, all[i].at, (long long)got, (long long)all[i].wanted);
    }
  }
  printf("%d functions, %d wrong\n", made, wrong);
  return 0;
}
