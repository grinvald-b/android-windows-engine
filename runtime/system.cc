// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What Linux tells in /proc and /sys about the processor, the memory of the program and its
// storage, as far as an app on a phone may read it.  All of it is asked from the processor
// itself or from Windows; what neither knows is not there.

#include <stdio.h>
#include <string.h>

#include <algorithm>
#include <map>

#include "engine.h"

#include <psapi.h>

namespace {

struct Told {
  uint32_t a, b, c, d;
};
Told Ask(uint32_t about, uint32_t part = 0) {
  Told t;
  __asm__("cpuid" : "=a"(t.a), "=b"(t.b), "=c"(t.c), "=d"(t.d) : "a"(about), "c"(part));
  return t;
}

// The names that Linux gives to what a processor can do, by the bit (cpufeatures.h).
struct Ability {
  uint32_t about;
  char where;  // the register
  int bit;
  const char* name;
};
constexpr Ability kAbilities[] = {
    {1, 'd', 0, "fpu"}, {1, 'd', 1, "vme"}, {1, 'd', 2, "de"}, {1, 'd', 3, "pse"}, {1, 'd', 4, "tsc"},
    {1, 'd', 5, "msr"}, {1, 'd', 6, "pae"}, {1, 'd', 7, "mce"}, {1, 'd', 8, "cx8"}, {1, 'd', 9, "apic"},
    {1, 'd', 11, "sep"}, {1, 'd', 12, "mtrr"}, {1, 'd', 13, "pge"}, {1, 'd', 14, "mca"}, {1, 'd', 15, "cmov"},
    {1, 'd', 16, "pat"}, {1, 'd', 17, "pse36"}, {1, 'd', 19, "clflush"}, {1, 'd', 21, "dts"}, {1, 'd', 22, "acpi"},
    {1, 'd', 23, "mmx"}, {1, 'd', 24, "fxsr"}, {1, 'd', 25, "sse"}, {1, 'd', 26, "sse2"}, {1, 'd', 27, "ss"},
    {1, 'd', 28, "ht"}, {1, 'd', 29, "tm"}, {1, 'd', 31, "pbe"},
    {0x80000001, 'd', 11, "syscall"}, {0x80000001, 'd', 20, "nx"}, {0x80000001, 'd', 26, "pdpe1gb"},
    {0x80000001, 'd', 27, "rdtscp"}, {0x80000001, 'd', 29, "lm"},
    {1, 'c', 0, "pni"}, {1, 'c', 1, "pclmulqdq"}, {1, 'c', 3, "monitor"}, {1, 'c', 5, "vmx"}, {1, 'c', 9, "ssse3"},
    {1, 'c', 12, "fma"}, {1, 'c', 13, "cx16"}, {1, 'c', 17, "pcid"}, {1, 'c', 19, "sse4_1"}, {1, 'c', 20, "sse4_2"},
    {1, 'c', 21, "x2apic"}, {1, 'c', 22, "movbe"}, {1, 'c', 23, "popcnt"}, {1, 'c', 25, "aes"}, {1, 'c', 26, "xsave"},
    {1, 'c', 28, "avx"}, {1, 'c', 29, "f16c"}, {1, 'c', 30, "rdrand"}, {1, 'c', 31, "hypervisor"},
    {0x80000001, 'c', 0, "lahf_lm"}, {0x80000001, 'c', 2, "svm"}, {0x80000001, 'c', 5, "abm"}, {0x80000001, 'c', 6, "sse4a"},
    {7, 'b', 0, "fsgsbase"}, {7, 'b', 3, "bmi1"}, {7, 'b', 5, "avx2"}, {7, 'b', 7, "smep"}, {7, 'b', 8, "bmi2"},
    {7, 'b', 9, "erms"}, {7, 'b', 10, "invpcid"}, {7, 'b', 16, "avx512f"}, {7, 'b', 17, "avx512dq"},
    {7, 'b', 18, "rdseed"}, {7, 'b', 19, "adx"}, {7, 'b', 20, "smap"}, {7, 'b', 21, "avx512ifma"},
    {7, 'b', 23, "clflushopt"}, {7, 'b', 24, "clwb"}, {7, 'b', 28, "avx512cd"}, {7, 'b', 29, "sha_ni"},
    {7, 'b', 30, "avx512bw"}, {7, 'b', 31, "avx512vl"},
    {7, 'c', 1, "avx512vbmi"}, {7, 'c', 2, "umip"}, {7, 'c', 8, "gfni"}, {7, 'c', 9, "vaes"}, {7, 'c', 10, "vpclmulqdq"},
    {7, 'c', 22, "rdpid"},
};

struct Processors {
  int count = 1, cores = 1;
  std::vector<int> core;            // of each processor
  uint32_t cache = 0;               // the largest one, in KB
  std::vector<uint32_t> most, now;  // MHz of each processor; empty: Windows does not tell
};

Processors AskWindows() {
  Processors p;
  SYSTEM_INFO system;
  GetSystemInfo(&system);
  p.count = static_cast<int>(system.dwNumberOfProcessors);
  p.core.assign(p.count, 0);
  DWORD size = 0;
  GetLogicalProcessorInformation(nullptr, &size);
  std::vector<SYSTEM_LOGICAL_PROCESSOR_INFORMATION> parts(size / sizeof(SYSTEM_LOGICAL_PROCESSOR_INFORMATION));
  if (!parts.empty() && GetLogicalProcessorInformation(parts.data(), &size)) {
    int cores = 0;
    for (const auto& one : parts) {
      if (one.Relationship == RelationProcessorCore) {
        for (int i = 0; i < p.count && i < 64; i++) {
          if (one.ProcessorMask >> i & 1) p.core[i] = cores;
        }
        cores++;
      } else if (one.Relationship == RelationCache) {
        p.cache = std::max<uint32_t>(p.cache, one.Cache.Size >> 10);
      }
    }
    p.cores = std::max(1, cores);
  }
  struct Power {  // PROCESSOR_POWER_INFORMATION, which no header has
    ULONG number, most, now, limit, most_idle, idle;
  };
  constexpr int kOfProcessors = 11;  // ProcessorInformation
  using Tell = LONG(WINAPI*)(int, void*, ULONG, void*, ULONG);
  static const auto tell = reinterpret_cast<Tell>(
      reinterpret_cast<void*>(GetProcAddress(LoadLibraryW(L"powrprof.dll"), "CallNtPowerInformation")));
  std::vector<Power> power(p.count);
  if (tell && tell(kOfProcessors, nullptr, 0, power.data(), static_cast<ULONG>(power.size() * sizeof(Power))) == 0) {
    for (const Power& one : power) {
      p.most.push_back(one.most);
      p.now.push_back(one.now);
    }
  }
  return p;
}

std::string CpuInfo() {
  const Processors p = AskWindows();
  const Told first = Ask(0), one = Ask(1);
  const uint32_t most = first.a, most_more = Ask(0x80000000).a;
  char vendor[13] = {};
  memcpy(vendor, &first.b, 4);
  memcpy(vendor + 4, &first.d, 4);
  memcpy(vendor + 8, &first.c, 4);
  int family = one.a >> 8 & 15, model = one.a >> 4 & 15;
  if (family == 6 || family == 15) model |= (one.a >> 16 & 15) << 4;
  if (family == 15) family += one.a >> 20 & 255;
  std::string name;
  if (most_more >= 0x80000004) {
    char words[49] = {};
    for (int i = 0; i < 3; i++) {
      const Told t = Ask(0x80000002 + i);
      memcpy(words + 16 * i, &t, 16);
    }
    name = words;
    name.erase(0, name.find_first_not_of(' '));
    name.erase(name.find_last_not_of(' ') + 1);
  }
  std::string flags;
  for (const Ability& a : kAbilities) {
    if (a.about > (a.about >= 0x80000000 ? most_more : most)) continue;
    const Told t = Ask(a.about);
    if ((a.where == 'b' ? t.b : a.where == 'c' ? t.c : t.d) >> a.bit & 1) flags += std::string(flags.empty() ? "" : " ") + a.name;
  }
  std::string out;
  for (int i = 0; i < p.count; i++) {
    char text[640];
    snprintf(text, sizeof text,
             "processor\t: %d\nvendor_id\t: %s\ncpu family\t: %d\nmodel\t\t: %d\nmodel name\t: %s\nstepping\t: %d\n",
             i, vendor, family, model, name.c_str(), static_cast<int>(one.a & 15));
    out += text;
    if (!p.now.empty()) out += "cpu MHz\t\t: " + std::to_string(p.now[i]) + ".000\n";
    if (p.cache != 0) out += "cache size\t: " + std::to_string(p.cache) + " KB\n";
    snprintf(text, sizeof text,
             "physical id\t: 0\nsiblings\t: %d\ncore id\t\t: %d\ncpu cores\t: %d\napicid\t\t: %d\nfpu\t\t: yes\nfpu_exception\t: yes\n"
             "cpuid level\t: %u\nwp\t\t: yes\n", p.count, p.core[i], p.cores, i, most);
    out += text;
    out += "flags\t\t: " + flags + "\n";
    if (!p.most.empty()) out += "bogomips\t: " + std::to_string(2 * p.most[i]) + ".00\n";
    out += "clflush size\t: " + std::to_string((one.b >> 8 & 255) * 8) + "\n";
    if (most_more >= 0x80000008) {
      const uint32_t sizes = Ask(0x80000008).a;
      snprintf(text, sizeof text, "address sizes\t: %u bits physical, %u bits virtual\n", sizes & 255, sizes >> 8 & 255);
      out += text;
    }
    out += "\n";
  }
  return out;
}

const std::string kCpu = "/sys/devices/system/cpu";

// "/sys/devices/system/cpu/cpu3/cpufreq/x" -> 3 and "cpufreq/x"; -1: not of a processor that is there
int WhichCpu(const std::string& path, std::string* rest) {
  if (path.compare(0, kCpu.size() + 4, kCpu + "/cpu") != 0) return -1;
  size_t at = kCpu.size() + 4;
  int n = 0, digits = 0;
  for (; at < path.size() && path[at] >= '0' && path[at] <= '9' && digits < 4; at++, digits++) n = 10 * n + path[at] - '0';
  SYSTEM_INFO system;
  GetSystemInfo(&system);
  if (digits == 0 || n >= static_cast<int>(system.dwNumberOfProcessors) || (at < path.size() && path[at] != '/')) return -1;
  *rest = at < path.size() ? path.substr(at + 1) : "";
  return n;
}

struct Pages {
  uint64_t all = 0, resident = 0, proportional = 0, shared_clean = 0, private_clean = 0, private_dirty = 0;  // in KB
};

// A page of a file that nobody else has now is private and clean, as Linux counts it.
Pages Count(uint64_t start, uint64_t end, bool any) {
  Pages p;
  p.all = (end - start) >> 10;
  if (!any) return p;  // nobody may touch it: it can be very large, and has no pages
  static constexpr size_t kMany = 4096;
  std::vector<PSAPI_WORKING_SET_EX_INFORMATION> pages(kMany);
  double proportional = 0;
  for (uint64_t at = start; at < end;) {
    const size_t n = std::min<uint64_t>(kMany, (end - at) / 4096);
    if (n == 0) break;
    for (size_t i = 0; i < n; i++) pages[i] = {reinterpret_cast<void*>(at + 4096 * i), {}};
    at += 4096 * n;
    if (!K32QueryWorkingSetEx(GetCurrentProcess(), pages.data(), static_cast<DWORD>(n * sizeof pages[0]))) continue;
    for (size_t i = 0; i < n; i++) {
      const auto& a = pages[i].VirtualAttributes;
      if (!a.Valid) continue;
      p.resident += 4;
      const int who = std::max<int>(1, a.ShareCount);
      proportional += 4.0 / who;
      if (!a.Shared) p.private_dirty += 4;
      else if (who == 1) p.private_clean += 4;
      else p.shared_clean += 4;
    }
  }
  p.proportional = static_cast<uint64_t>(proportional);
  return p;
}

std::string Words(const Pages& p) {
  char text[900];
  snprintf(text, sizeof text,
           "Rss:            %8llu kB\nPss:            %8llu kB\nPss_Dirty:      %8llu kB\nShared_Clean:   %8llu kB\n"
           "Shared_Dirty:          0 kB\nPrivate_Clean:  %8llu kB\nPrivate_Dirty:  %8llu kB\nReferenced:     %8llu kB\n"
           "Anonymous:      %8llu kB\nLazyFree:              0 kB\nAnonHugePages:         0 kB\nShmemPmdMapped:        0 kB\n"
           "FilePmdMapped:         0 kB\nShared_Hugetlb:        0 kB\nPrivate_Hugetlb:       0 kB\nSwap:                  0 kB\n"
           "SwapPss:               0 kB\nLocked:                0 kB\n",
           p.resident, p.proportional, p.private_dirty, p.shared_clean, p.private_clean, p.private_dirty, p.resident, p.private_dirty);
  return text;
}

// The lines of /proc/self/maps, each with what is in memory of it; or all of it together.
std::string MemorySizes(bool together) {
  const std::string maps = MemoryMaps();
  std::string out;
  Pages sum;
  uint64_t first = 0, last = 0;
  for (size_t at = 0; at < maps.size();) {
    const size_t line_end = maps.find('\n', at);
    if (line_end == std::string::npos) break;
    const std::string line = maps.substr(at, line_end - at);
    at = line_end + 1;
    unsigned long long start = 0, end = 0;
    char may[5] = {};
    if (sscanf(line.c_str(), "%llx-%llx %4s", &start, &end, may) != 3) continue;
    const Pages p = Count(start, end, strncmp(may, "---", 3) != 0);
    if (first == 0) first = start;
    last = end;
    if (together) {
      sum.resident += p.resident, sum.proportional += p.proportional, sum.shared_clean += p.shared_clean;
      sum.private_clean += p.private_clean, sum.private_dirty += p.private_dirty;
      continue;
    }
    char text[128];
    snprintf(text, sizeof text, "Size:           %8llu kB\nKernelPageSize:        4 kB\nMMUPageSize:           4 kB\n", p.all);
    out += line + "\n" + text + Words(p) + "VmFlags:";
    for (int i = 0; i < 3; i++) {
      if (may[i] != '-') out += std::string(" ") + (i == 0 ? "rd" : i == 1 ? "wr" : "ex");
    }
    out += may[3] == 's' ? " sh mr mw me\n" : " mr mw me\n";
  }
  if (together) {
    char text[96];
    snprintf(text, sizeof text, "%012llx-%012llx ---p 00000000 00:00 0                          [rollup]\n", first, last);
    out = text + Words(sum);
  }
  return out;
}

}  // namespace

// What programs for ARM64 read instead of /proc/cpuinfo: the translator opens this file for them.  The abilities are
// those that it tells them in AT_HWCAP (tests/arm compares the two), and as many processors as there are.
constexpr char kArmCpuInfo[] = "/system/etc/cpuinfo.arm64.txt";

bool Computed(const std::string& path) {
  return path.compare(0, 6, "/proc/") == 0 || path.compare(0, 5, "/sys/") == 0 || path == kArmCpuInfo;
}

bool HardwareText(const std::string& path, std::string* out) {
  if (path == kArmCpuInfo) {
    out->clear();
    for (int i = 0; i < AskWindows().count; i++) {
      *out += "processor\t: " + std::to_string(i) +
              "\nBogoMIPS\t: 48.00\nFeatures\t: fp asimd aes pmull sha1 sha2 crc32 atomics\nCPU implementer\t: 0x41\n"
              "CPU architecture: 8\nCPU variant\t: 0x6\nCPU part\t: 0x802\nCPU revision\t: 13\n\n";
    }
    return true;
  }
  if (path == "/proc/cpuinfo") {
    *out = CpuInfo();
    return true;
  }
  if (path == "/proc/self/smaps" || path == "/proc/self/smaps_rollup") {
    *out = MemorySizes(path.back() == 'p');
    return true;
  }
  if (path == "/proc/self/mounts" || path == "/proc/mounts") {
    // (One disk, as statfs tells too.)
    *out = "/dev/root / ext4 rw,seclabel,relatime 0 0\n";
    return true;
  }
  if (path == "/proc/self/oom_score_adj") {  // of the app that a person sees
    *out = "0\n";
    return true;
  }
  if (path == kCpu + "/online" || path == kCpu + "/possible" || path == kCpu + "/present") {
    SYSTEM_INFO system;
    GetSystemInfo(&system);
    *out = system.dwNumberOfProcessors == 1 ? "0\n" : "0-" + std::to_string(system.dwNumberOfProcessors - 1) + "\n";
    return true;
  }
  std::string rest;
  const int cpu = WhichCpu(path, &rest);
  if (cpu < 0) return false;
  const Processors p = AskWindows();
  if (rest == "topology/core_id") {
    *out = std::to_string(p.core[cpu]) + "\n";
    return true;
  }
  if (rest == "topology/physical_package_id") {
    *out = "0\n";
    return true;
  }
  if (p.most.empty() || p.most[cpu] == 0) return false;
  if (rest == "cpufreq/cpuinfo_max_freq" || rest == "cpufreq/scaling_max_freq") {
    *out = std::to_string(p.most[cpu] * 1000) + "\n";
    return true;
  }
  if (rest == "cpufreq/scaling_cur_freq") {
    *out = std::to_string(p.now[cpu] * 1000) + "\n";
    return true;
  }
  return false;
}

bool HardwareFolder(const std::string& path, std::vector<std::string>* folders, std::vector<std::string>* files) {
  if (path == kCpu) {
    SYSTEM_INFO system;
    GetSystemInfo(&system);
    for (DWORD i = 0; i < system.dwNumberOfProcessors; i++) folders->push_back("cpu" + std::to_string(i));
    *files = {"online", "possible", "present"};
    return true;
  }
  std::string rest;
  const int cpu = WhichCpu(path, &rest);
  if (cpu < 0) return false;
  const Processors p = AskWindows();
  const bool speed = !p.most.empty() && p.most[cpu] != 0;
  if (rest.empty()) {
    *folders = {"topology"};
    if (speed) folders->push_back("cpufreq");
    return true;
  }
  if (rest == "topology") *files = {"core_id", "physical_package_id"};
  if (rest == "cpufreq" && speed) *files = {"cpuinfo_max_freq", "scaling_cur_freq", "scaling_max_freq"};
  return !files->empty();
}
