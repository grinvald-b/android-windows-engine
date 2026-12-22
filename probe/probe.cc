// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Measures what Windows allows, to choose how Android's own x86-64 binaries
// can run in a Windows process: segment bases, traps, and page mappings.

#include <immintrin.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <windows.h>

#include <atomic>
#include <thread>
#include <vector>

static DWORD g_slot;
static std::atomic<uint64_t> g_fs_faults, g_traps;
static thread_local int t_repeat;

static LONG CALLBACK Handler(EXCEPTION_POINTERS* e) {
  CONTEXT* c = e->ContextRecord;
  const EXCEPTION_RECORD* r = e->ExceptionRecord;
  const uint8_t* code = reinterpret_cast<const uint8_t*>(c->Rip);
  if (r->ExceptionCode == EXCEPTION_ACCESS_VIOLATION && code[0] == 0x64) {
    g_fs_faults++;
    if (++t_repeat > 1000) {  // The base never sticks: skip the instruction.
      c->Rip += 4;
      return EXCEPTION_CONTINUE_EXECUTION;
    }
    _writefsbase_u64(reinterpret_cast<uint64_t>(TlsGetValue(g_slot)));
    return EXCEPTION_CONTINUE_EXECUTION;
  }
  if (r->ExceptionCode == EXCEPTION_ILLEGAL_INSTRUCTION && code[0] == 0x0F && code[1] == 0x0B) {
    g_traps++;
    c->Rip += 2;
    c->Rax = 0x1234;
    return EXCEPTION_CONTINUE_EXECUTION;
  }
  return EXCEPTION_CONTINUE_SEARCH;
}

static uint64_t ReadFs(uint64_t offset) {
  uint64_t value = 0;
  asm volatile(".byte 0x64, 0x48, 0x8b, 0x01" : "=a"(value) : "c"(offset));
  return value;
}

static double Seconds() {
  LARGE_INTEGER f, t;
  QueryPerformanceFrequency(&f);
  QueryPerformanceCounter(&t);
  return static_cast<double>(t.QuadPart) / static_cast<double>(f.QuadPart);
}

static uint64_t CountLosses(uint64_t base, double seconds, int mode, uint64_t* loops) {
  uint64_t lost = 0;
  const double end = Seconds() + seconds;
  _writefsbase_u64(base);
  while (Seconds() < end) {
    for (int i = 0; i < 200; i++) {
      if (mode == 1) {
        Sleep(1);
        i += 50;
      } else if (mode == 2) {
        SwitchToThread();
      }
      if (_readfsbase_u64() != base) {
        lost++;
        _writefsbase_u64(base);
      }
      ++*loops;
    }
  }
  return lost;
}

static void Segments() {
  std::vector<uint64_t> data(1024, 0);
  data[0x100 / 8] = 0xABCDEF;
  const uint64_t base = reinterpret_cast<uint64_t>(data.data());
  TlsSetValue(g_slot, data.data());
  printf("fs base at start: %llx\n", static_cast<unsigned long long>(_readfsbase_u64()));
  const char* names[] = {"busy loop", "Sleep(1)", "SwitchToThread"};
  for (int mode = 0; mode < 3; mode++) {
    uint64_t loops = 0;
    uint64_t lost = CountLosses(base, 1.0, mode, &loops);
    printf("fs lost, %s: %llu of %llu\n", names[mode], static_cast<unsigned long long>(lost),
           static_cast<unsigned long long>(loops));
  }
  std::atomic<uint64_t> lost_total = 0, wrong = 0;
  std::vector<std::thread> threads;
  const unsigned count = std::thread::hardware_concurrency() * 4;
  for (unsigned t = 0; t < count; t++) {
    threads.emplace_back([&, t] {
      std::vector<uint64_t> mine(1024, 0);
      mine[0x100 / 8] = t + 1;
      TlsSetValue(g_slot, mine.data());
      _writefsbase_u64(reinterpret_cast<uint64_t>(mine.data()));
      const double end = Seconds() + 3;
      while (Seconds() < end) {
        for (int i = 0; i < 1000; i++) {
          t_repeat = 0;
          if (ReadFs(0x100) != t + 1) wrong++;
        }
      }
    });
  }
  g_fs_faults = 0;
  for (std::thread& t : threads) t.join();
  printf("fs under load, %u threads, 3 s: %llu faults repaired, %llu wrong values\n", count,
         static_cast<unsigned long long>(g_fs_faults.load()),
         static_cast<unsigned long long>(wrong.load()));

  g_fs_faults = 0;
  const double start = Seconds();
  int good = 0;
  for (int i = 0; i < 20000; i++) {
    t_repeat = 0;
    _writefsbase_u64(0);
    if (ReadFs(0x100) == 0xABCDEF) good++;
  }
  printf("fs repaired by the handler: %d of 20000, %.0f ns each\n", good,
         (Seconds() - start) / 20000 * 1e9);
}

static void Traps() {
  double start = Seconds();
  uint64_t rax = 0;
  int good = 0;
  for (int i = 0; i < 100000; i++) {
    asm volatile("ud2" : "=a"(rax));
    if (rax == 0x1234) good++;
  }
  printf("ud2 trap: %d of 100000, %.0f ns each\n", good, (Seconds() - start) / 100000 * 1e9);

  // The same on a stack Windows does not know about.
  uint8_t* stack = static_cast<uint8_t*>(
      VirtualAlloc(nullptr, 1 << 20, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE));
  uint8_t* top = stack + (1 << 20) - 4096;
  memset(top - 128, 0x5A, 128);
  asm volatile(
      "movq %%rsp, %%r12\n movq %1, %%rsp\n ud2\n movq %%r12, %%rsp\n"
      : "=a"(rax)
      : "r"(top)
      : "r12", "memory");
  int changed = 0;
  for (int i = 1; i <= 128; i++) changed += top[-i] != 0x5A;
  printf("trap on a foreign stack: %s, red zone bytes changed: %d\n",
         rax == 0x1234 ? "works" : "fails", changed);
}

static void Mappings() {
  HMODULE kb = GetModuleHandleW(L"kernelbase.dll");
  auto alloc2 = reinterpret_cast<PVOID(WINAPI*)(HANDLE, PVOID, SIZE_T, ULONG, ULONG, void*, ULONG)>(
      GetProcAddress(kb, "VirtualAlloc2"));
  auto map3 = reinterpret_cast<PVOID(WINAPI*)(HANDLE, HANDLE, PVOID, ULONG64, SIZE_T, ULONG, ULONG,
                                              void*, ULONG)>(GetProcAddress(kb, "MapViewOfFile3"));
  constexpr ULONG kReservePlaceholder = 0x40000, kReplacePlaceholder = 0x4000;
  constexpr DWORD kPreserve = 0x2;
  uint8_t* base = static_cast<uint8_t*>(alloc2(nullptr, nullptr, 1 << 20,
                                               MEM_RESERVE | kReservePlaceholder, PAGE_NOACCESS,
                                               nullptr, 0));
  printf("placeholder: %p\n", base);
  HANDLE section = CreateFileMappingW(INVALID_HANDLE_VALUE, nullptr, PAGE_EXECUTE_READWRITE, 0,
                                      1 << 20, nullptr);
  uint8_t* all = static_cast<uint8_t*>(MapViewOfFile(section, FILE_MAP_ALL_ACCESS, 0, 0, 0));
  all[0x5000] = 77;
  BOOL split = VirtualFree(base + 0x3000, 0x1000, MEM_RELEASE | kPreserve);
  printf("split at 4 KB: %d error %lu\n", split, GetLastError());
  SetLastError(0);
  uint8_t* view = static_cast<uint8_t*>(map3(section, nullptr, base + 0x3000, 0x5000, 0x1000,
                                             kReplacePlaceholder, PAGE_READWRITE, nullptr, 0));
  printf("shared view, 4 KB address and offset: %p error %lu value %d\n", view, GetLastError(),
         view ? view[0] : -1);
  split = VirtualFree(base + 0x7000, 0x2000, MEM_RELEASE | kPreserve);
  SetLastError(0);
  void* priv = alloc2(nullptr, base + 0x7000, 0x2000,
                      MEM_RESERVE | MEM_COMMIT | kReplacePlaceholder, PAGE_READWRITE, nullptr, 0);
  printf("private pages in a 4 KB placeholder: %p error %lu\n", priv, GetLastError());

  MEMORY_BASIC_INFORMATION info;
  uint64_t largest = 0, where = 0;
  for (uint64_t at = 0x10000; at < 0x100000000ull;) {
    if (VirtualQuery(reinterpret_cast<void*>(at), &info, sizeof(info)) == 0) break;
    uint64_t end = reinterpret_cast<uint64_t>(info.BaseAddress) + info.RegionSize;
    if (end > 0x100000000ull) end = 0x100000000ull;
    if (info.State == MEM_FREE && end - at > largest) {
      largest = end - at;
      where = at;
    }
    at = end;
  }
  printf("largest free range below 4 GB: %llu MB at %llx\n",
         static_cast<unsigned long long>(largest >> 20), static_cast<unsigned long long>(where));
}

int main() {
  setvbuf(stdout, nullptr, _IONBF, 0);
  g_slot = TlsAlloc();
  AddVectoredExceptionHandler(1, Handler);
  const bool fsgsbase = IsProcessorFeaturePresent(22);
  printf("wrfsbase allowed: %d, cpus: %u\n", fsgsbase, std::thread::hardware_concurrency());
  Traps();
  Mappings();
  if (fsgsbase) Segments();
  return 0;
}
