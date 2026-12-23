// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// A program, not a library.  Some apps have one beside their libraries and run it.
#include <stdio.h>
#include <stdlib.h>

#include "base.h"

int main(int argc, char** argv) {
  char line[64] = "";
  if (!fgets(line, sizeof line, stdin)) return 2;
  printf("%lld primes, %d words, %s", static_cast<long long>(base_count_primes(atoi(argv[1]))), argc, line);
  return 3;
}
