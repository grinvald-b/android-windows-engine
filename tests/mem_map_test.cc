// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Checks compat/mem_map_windows.cc through ART's own MemMap class.

#include "base/mem_map.h"

#include <fcntl.h>
#include <io.h>
#include <stdio.h>
#include <string.h>
#include <windows.h>

#include <atomic>
#include <string>
#include <thread>
#include <vector>

#include "base/mman.h"

using art::MemMap;

static int failures = 0;
#define EXPECT(condition)                                              \
  do {                                                                 \
    if (!(condition)) {                                                \
      failures++;                                                      \
      printf("FAIL  line %d: %s  %s\n", __LINE__, #condition, error.c_str()); \
    }                                                                  \
  } while (0)

static DWORD State(const void* address) {
  MEMORY_BASIC_INFORMATION info = {};
  VirtualQuery(address, &info, sizeof(info));
  return info.State;
}

static DWORD Protection(const void* address) {
  MEMORY_BASIC_INFORMATION info = {};
  VirtualQuery(address, &info, sizeof(info));
  return info.Protect;
}

static bool AllZero(const uint8_t* data, size_t size) {
  for (size_t i = 0; i < size; i++) {
    if (data[i] != 0) return false;
  }
  return true;
}

static void Anonymous() {
  std::string error;
  constexpr size_t kSize = 300 * 1024 + 5;
  uint8_t* begin;
  {
    MemMap map = MemMap::MapAnonymous("test", kSize, PROT_READ | PROT_WRITE, false, &error);
    EXPECT(map.IsValid());
    if (!map.IsValid()) return;
    begin = map.Begin();
    EXPECT(AllZero(begin, kSize));
    memset(begin, 0xAB, kSize);
    EXPECT(begin[kSize - 1] == 0xAB);
  }
  EXPECT(State(begin) == MEM_FREE);
}

static void Protect() {
  std::string error;
  MemMap map = MemMap::MapAnonymous("test", 40000, PROT_READ | PROT_WRITE, false, &error);
  EXPECT(map.IsValid());
  if (!map.IsValid()) return;
  map.Begin()[39999] = 9;
  EXPECT(map.Protect(PROT_READ));
  EXPECT(Protection(map.Begin()) == PAGE_READONLY);
  EXPECT(Protection(map.Begin() + 39999) == PAGE_READONLY);
  EXPECT(map.Begin()[39999] == 9);
  EXPECT(map.Protect(PROT_NONE));
  EXPECT(Protection(map.Begin()) == PAGE_NOACCESS);
  EXPECT(map.Protect(PROT_READ | PROT_WRITE));
  map.Begin()[0] = 8;
  EXPECT(map.Begin()[0] == 8 && map.Begin()[39999] == 9);
}

static void Shrink() {
  std::string error;
  constexpr size_t kPage = 4096;
  MemMap map = MemMap::MapAnonymous("test", 8 * kPage, PROT_READ | PROT_WRITE, false, &error);
  EXPECT(map.IsValid());
  if (!map.IsValid()) return;
  uint8_t* begin = map.Begin();
  memset(begin, 1, 8 * kPage);
  map.SetSize(3 * kPage);
  EXPECT(begin[3 * kPage - 1] == 1);
  EXPECT(State(begin + 3 * kPage) != MEM_COMMIT);
  map.Reset();
  EXPECT(State(begin) == MEM_FREE);
}

static void Reservation() {
  std::string error;
  constexpr size_t kPage = 4096;
  MemMap whole = MemMap::MapAnonymous("whole", 32 * kPage, PROT_NONE, false, &error);
  EXPECT(whole.IsValid());
  if (!whole.IsValid()) return;
  uint8_t* begin = whole.Begin();
  // Takes the first pages out of the reservation, at the same address.
  MemMap part =
      MemMap::MapAnonymous("part", 4 * kPage, PROT_READ | PROT_WRITE, false, &whole, &error);
  EXPECT(part.IsValid());
  if (!part.IsValid()) return;
  EXPECT(part.Begin() == begin);
  EXPECT(whole.Begin() == begin + 4 * kPage);
  EXPECT(AllZero(begin, 4 * kPage));
  memset(begin, 7, 4 * kPage);
  whole.Reset();
  EXPECT(begin[0] == 7);
  part.Reset();
  EXPECT(State(begin) == MEM_FREE);
}

// Many threads mapping, splitting and freeing at once. Each checks that nobody
// else touched its memory.
static void Threads() {
  std::atomic<int> errors = 0;
  std::vector<std::thread> threads;
  for (int id = 1; id <= 8; id++) {
    threads.emplace_back([id, &errors] {
      uint32_t random = static_cast<uint32_t>(id) * 2654435761u;
      for (int i = 0; i < 2000; i++) {
        random = random * 1664525u + 1013904223u;
        const size_t pages = 1 + (random >> 8) % 40;
        std::string error;
        MemMap map =
            MemMap::MapAnonymous("t", pages * 4096, PROT_READ | PROT_WRITE, false, &error);
        if (!map.IsValid() || !AllZero(map.Begin(), map.Size())) {
          errors++;
          return;
        }
        memset(map.Begin(), id, map.Size());
        if (pages > 1) map.SetSize((pages / 2) * 4096);
        if (!map.Protect(PROT_READ)) errors++;
        for (size_t at = 0; at < map.Size(); at += 512) {
          if (map.Begin()[at] != id) errors++;
        }
      }
    });
  }
  for (std::thread& thread : threads) thread.join();
  std::string error = std::to_string(errors) + " errors";
  EXPECT(errors == 0);
}

// Mapping a file again and again must not use up handles or addresses.
static void NoLeaks(const char* path) {
  std::string error;
  int fd = _open(path, _O_CREAT | _O_TRUNC | _O_RDWR | _O_BINARY, 0600);
  EXPECT(fd >= 0);
  if (fd < 0) return;
  std::vector<char> data(300 * 1024, 'x');
  _write(fd, data.data(), static_cast<unsigned>(data.size()));
  DWORD handles_before = 0;
  DWORD handles_after = 0;
  MEMORYSTATUSEX memory_before = {sizeof(MEMORYSTATUSEX)};
  MEMORYSTATUSEX memory_after = {sizeof(MEMORYSTATUSEX)};
  GetProcessHandleCount(GetCurrentProcess(), &handles_before);
  GlobalMemoryStatusEx(&memory_before);
  for (int i = 0; i < 5000; i++) {
    MemMap map = MemMap::MapFile(100000, PROT_READ, MAP_PRIVATE, fd, 4096 * (i % 40), false,
                                 path, &error);
    if (!map.IsValid() || map.Begin()[99999] != 'x') {
      EXPECT(!"mapping failed");
      break;
    }
  }
  GetProcessHandleCount(GetCurrentProcess(), &handles_after);
  GlobalMemoryStatusEx(&memory_after);
  EXPECT(handles_after <= handles_before + 5);
  EXPECT(memory_before.ullAvailVirtual - memory_after.ullAvailVirtual < 16 * 1024 * 1024 ||
         memory_after.ullAvailVirtual > memory_before.ullAvailVirtual);
  _close(fd);
  remove(path);
}

static void File(const char* path) {
  std::string error;
  std::vector<uint8_t> data(200 * 1024 + 123);
  for (size_t i = 0; i < data.size(); i++) data[i] = static_cast<uint8_t>(i * 31 + (i >> 8));
  int fd = _open(path, _O_CREAT | _O_TRUNC | _O_RDWR | _O_BINARY, 0600);
  EXPECT(fd >= 0);
  if (fd < 0) return;
  EXPECT(_write(fd, data.data(), static_cast<unsigned>(data.size())) ==
         static_cast<int>(data.size()));

  // Offsets that are, and are not, multiples of a page and of 64 KiB.
  for (size_t offset : {size_t{0}, size_t{5}, size_t{4096}, size_t{65536}, size_t{70001},
                        size_t{131072 + 8192}}) {
    const size_t size = data.size() - offset;
    uint8_t* begin;
    {
      MemMap map = MemMap::MapFile(size, PROT_READ, MAP_PRIVATE, fd, static_cast<off_t>(offset),
                                   false, path, &error);
      EXPECT(map.IsValid());
      if (!map.IsValid()) continue;
      begin = map.Begin();
      EXPECT(memcmp(begin, data.data() + offset, size) == 0);
    }
    EXPECT(State(begin) == MEM_FREE);
  }
  // A short range in the middle must be released too.
  {
    MemMap map = MemMap::MapFile(100, PROT_READ, MAP_PRIVATE, fd, 70001, false, path, &error);
    EXPECT(map.IsValid());
    uint8_t* begin = map.Begin();
    map.Reset();
    EXPECT(State(begin) == MEM_FREE);
  }
  // Private changes stay out of the file.
  {
    MemMap map = MemMap::MapFile(data.size(), PROT_READ | PROT_WRITE, MAP_PRIVATE, fd, 0, false,
                                 path, &error);
    EXPECT(map.IsValid());
    if (map.IsValid()) {
      map.Begin()[10] = static_cast<uint8_t>(data[10] + 1);
      EXPECT(map.Protect(PROT_READ));
      EXPECT(map.Begin()[10] == static_cast<uint8_t>(data[10] + 1));
      EXPECT(map.Protect(PROT_READ | PROT_WRITE));
      map.Begin()[20000] = static_cast<uint8_t>(data[20000] + 1);
    }
  }
  uint8_t byte = 0;
  _lseek(fd, 10, SEEK_SET);
  EXPECT(_read(fd, &byte, 1) == 1 && byte == data[10]);
  _lseek(fd, 20000, SEEK_SET);
  EXPECT(_read(fd, &byte, 1) == 1 && byte == data[20000]);
  // Shared changes reach it.
  {
    MemMap map = MemMap::MapFile(data.size(), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0, false,
                                 path, &error);
    EXPECT(map.IsValid());
    if (map.IsValid()) {
      map.Begin()[10] = static_cast<uint8_t>(data[10] + 1);
      EXPECT(map.Sync());
    }
  }
  _lseek(fd, 10, SEEK_SET);
  EXPECT(_read(fd, &byte, 1) == 1 && byte == static_cast<uint8_t>(data[10] + 1));
  _close(fd);
  EXPECT(remove(path) == 0);
}

int main(int argc, char** argv) {
  MemMap::Init();
  Anonymous();
  Protect();
  Shrink();
  Reservation();
  const char* path = argc > 1 ? argv[1] : "mem_map_test.tmp";
  File(path);
  NoLeaks(path);
  Threads();
  printf(failures == 0 ? "ok\n" : "%d failed\n", failures);
  return failures == 0 ? 0 : 1;
}
