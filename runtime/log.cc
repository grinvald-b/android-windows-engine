// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

#include <stdarg.h>
#include <stdio.h>

#include "engine.h"

int g_verbose = 0;

static HANDLE g_log = nullptr;

HANDLE LogHandle() {
  return g_log ? g_log : GetStdHandle(STD_ERROR_HANDLE);
}

void LogTo(HANDLE where) {
  g_log = where;
}

static void Print(const char* format, va_list args) {
  char text[2048];
  int n = snprintf(text, sizeof text, "[engine %lu] ", GetCurrentThreadId());
  int m = vsnprintf(text + n, sizeof text - n - 2, format, args);
  if (m < 0) m = 0;
  n += m;
  if (n > static_cast<int>(sizeof text) - 2) n = sizeof text - 2;
  text[n++] = '\n';
  DWORD written;
  WriteFile(LogHandle(), text, n, &written, nullptr);
}

void Log(const char* format, ...) {
  va_list args;
  va_start(args, format);
  Print(format, args);
  va_end(args);
}

void Die(const char* format, ...) {
  va_list args;
  va_start(args, format);
  Print(format, args);
  va_end(args);
  TerminateProcess(GetCurrentProcess(), 125);
  __builtin_trap();
}
