// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// A library that another library needs.
#include "base.h"

#include <stdexcept>
#include <vector>

int64_t base_count_primes(int below) {
  std::vector<bool> no(below, false);
  int64_t count = 0;
  for (int64_t i = 2; i < below; i++) {
    if (no[i]) continue;
    count++;
    for (int64_t j = i * i; j < below; j += i) no[j] = true;
  }
  return count;
}

__attribute__((noinline)) static void Deep(int depth, int what) {
  std::vector<int> held(depth + 1, what);
  if (depth == 0) throw std::out_of_range(std::to_string(what));
  Deep(depth - 1, what);
  if (held[0] != what) throw 1;
}

int base_catch(int what) {
  try {
    Deep(20, what);
  } catch (const std::out_of_range& e) {
    return atoi(e.what());
  }
  return -1;
}
