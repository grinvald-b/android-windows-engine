// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
//   android-run <Android folder> <program> [arguments]
//
// Runs an Android x86-64 program.  Its environment is android.env, next to
// links.txt in the folder.  Variables of our own:
//   ANDROID_RUN_LOG=1       show the Android log (logcat)
//   ANDROID_RUN_VERBOSE=1   report what is missing; 2: every system call
//   ANDROID_RUN_NOTES=C:\x  a folder for what processes say that this one opens (other apps)
//   ANDROID_RUN_STUCK=60    report every 60 s where each thread is

#include "engine.h"

#include <shellapi.h>
#include <stdio.h>
#include <string.h>

#include <algorithm>

namespace {

struct ElfHeader {
  uint8_t id[16];
  uint16_t type, machine;
  uint32_t version;
  uint64_t entry, phoff, shoff;
  uint32_t flags;
  uint16_t ehsize, phentsize, phnum, shentsize, shnum, shstrndx;
};
struct Segment {
  uint32_t type, flags;
  uint64_t offset, vaddr, paddr, filesz, memsz, align;
};

struct Dynamic {
  uint64_t tag, value;
};
struct Symbol {
  uint32_t name;
  uint8_t info, other;
  uint16_t section;
  uint64_t value, size;
};

struct Loaded {
  uint64_t base, entry, headers, header_count;
  std::string interpreter;
};

Loaded Load(const std::string& path) {
  FileRef file;
  if (int64_t e = OpenPath(-100, path, 0, 0, &file)) Die("cannot open %s: %lld", path.c_str(), -e);
  ElfHeader h;
  if (file->Read(&h, sizeof h, 0) != sizeof h || memcmp(h.id, "\177ELF\2\1", 6) != 0 ||
      h.machine != 62 || h.phentsize != sizeof(Segment)) {
    Die("%s is not an x86-64 Android program", path.c_str());
  }
  std::vector<Segment> segments(h.phnum);
  const int64_t size = h.phnum * sizeof(Segment);
  if (file->Read(segments.data(), size, h.phoff) != size) Die("%s is damaged", path.c_str());
  uint64_t low = UINT64_MAX, high = 0;
  Loaded out = {};
  for (const Segment& s : segments) {
    if (s.type == 1) {
      low = std::min(low, PageDown(s.vaddr));
      high = std::max(high, PageUp(s.vaddr + s.memsz));
    } else if (s.type == 3) {
      out.interpreter.resize(s.filesz);
      file->Read(out.interpreter.data(), s.filesz, s.offset);
      out.interpreter.resize(strlen(out.interpreter.c_str()));
    }
  }
  if (h.type != 3 || high <= low) Die("%s is not position independent", path.c_str());
  const int64_t at = Map(0, high - low, 0, kMapPrivate | kMapAnonymous, nullptr, 0);
  if (at < 0) Die("no memory for %s", path.c_str());
  const uint64_t bias = at - low;
  for (const Segment& s : segments) {
    if (s.type != 1) continue;
    const int prot = (s.flags & 4 ? kProtRead : 0) | (s.flags & 2 ? kProtWrite : 0) |
                     (s.flags & 1 ? kProtExec : 0);
    const uint64_t start = PageDown(s.vaddr) + bias, skip = s.vaddr & (kPage - 1);
    const uint64_t file_end = s.vaddr + bias + s.filesz, end = PageUp(s.vaddr + bias + s.memsz);
    if (s.filesz != 0) {
      const int64_t r = Map(start, s.filesz + skip, prot, kMapPrivate | kMapFixed, file.get(),
                            s.offset - skip);
      if (r < 0) Die("cannot map %s: %lld", path.c_str(), -r);
      if (prot & kProtWrite) {
        memset(reinterpret_cast<void*>(file_end), 0, PageUp(file_end) - file_end);
      }
    }
    const uint64_t rest = s.filesz != 0 ? PageUp(file_end) : start;
    if (end > rest) {
      Map(rest, end - rest, prot, kMapPrivate | kMapAnonymous | kMapFixed, nullptr, 0);
    }
    if (h.phoff >= s.offset && h.phoff < s.offset + s.filesz) {
      out.headers = h.phoff - s.offset + s.vaddr + bias;
    }
  }
  out.base = bias;
  out.entry = h.entry + bias;
  out.header_count = h.phnum;
  return out;
}

// The linker looks for a name first in the program and then in the library that asks for it.  In a
// phone the program that apps run in, app_process64, shows no name of its own.  dalvikvm64, which is
// in its place here, shows its main: games whose code has one too, and calls it, came to that one.
void HideMain(const Loaded& program) {
  const auto* segments = reinterpret_cast<const Segment*>(program.headers);
  const Dynamic* d = nullptr;
  for (uint64_t i = 0; i < program.header_count; i++) {
    if (segments[i].type == 2) d = reinterpret_cast<const Dynamic*>(program.base + segments[i].vaddr);
  }
  const char* names = nullptr;
  Symbol* symbols = nullptr;
  const uint32_t* hash = nullptr;
  for (; d && d->tag != 0; d++) {
    if (d->tag == 5) names = reinterpret_cast<const char*>(program.base + d->value);
    if (d->tag == 6) symbols = reinterpret_cast<Symbol*>(program.base + d->value);
    if (d->tag == 0x6ffffef5) hash = reinterpret_cast<const uint32_t*>(program.base + d->value);
  }
  if (!names || !symbols || !hash) return;
  uint32_t wanted = 5381;
  for (const char* c = "main"; *c; c++) wanted = wanted * 33 + *c;
  const uint32_t count = hash[0], first = hash[1];
  const uint32_t* buckets = hash + 4 + 2 * hash[2];
  const uint32_t* chains = buckets + count;
  for (uint32_t i = buckets[wanted % count]; i >= first; i++) {
    const uint32_t link = chains[i - first];
    if ((link | 1) == (wanted | 1) && strcmp(names + symbols[i].name, "main") == 0) {
      const uint64_t page = PageDown(reinterpret_cast<uint64_t>(symbols + i));
      const uint64_t size = PageUp(reinterpret_cast<uint64_t>(symbols + i + 1)) - page;
      if (Protect(page, size, kProtRead | kProtWrite) != 0) Die("cannot change the names of the program");
      symbols[i].info &= 15;  // STB_LOCAL
      Protect(page, size, kProtRead);
      return;
    }
    if (link & 1) return;
  }
}

std::string Utf8(const wchar_t* w) {
  const int n = WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr);
  std::string s(n, 0);
  WideCharToMultiByte(CP_UTF8, 0, w, -1, s.data(), n, nullptr, nullptr);
  s.pop_back();
  return s;
}

std::vector<std::string> Environment() {
  std::vector<std::string> out = {"PATH=/system/bin"};
  FileRef file;
  if (OpenPath(-100, "/android.env", 0, 0, &file) != 0) return out;
  std::string text(65536, 0);
  text.resize(std::max<int64_t>(0, file->Read(text.data(), text.size(), 0)));
  for (size_t at = 0; at < text.size();) {
    size_t end = text.find('\n', at);
    if (end == std::string::npos) end = text.size();
    if (end > at && text[at] != '#') out.push_back(text.substr(at, end - at));
    at = end + 1;
  }
  // The name that Windows has for the time zone; engine.Main knows Android's.
  // ANDROID_RUN_TIMEZONE, for tests, is a name of Android.
  wchar_t zone[128];
  DYNAMIC_TIME_ZONE_INFORMATION z;
  if (GetEnvironmentVariableW(L"ANDROID_RUN_TIMEZONE", zone, 128)) {
    out.push_back("TZ=" + Utf8(zone));
  } else if (GetDynamicTimeZoneInformation(&z) != TIME_ZONE_ID_INVALID) {
    out.push_back("WINDOWS_TIMEZONE=" + Utf8(z.TimeZoneKeyName));
  }
  // Whether apps are light or dark in Windows.
  if (WindowsIsDark()) out.push_back("WINDOWS_DARK=1");
  return out;
}

// A file that is read once, and then it is not there any more.
bool ReadAway(const std::wstring& name, std::string* text) {
  HANDLE h = CreateFileW(name.c_str(), GENERIC_READ, 0, nullptr, OPEN_EXISTING, FILE_FLAG_DELETE_ON_CLOSE, nullptr);
  if (h == INVALID_HANDLE_VALUE) return false;
  text->resize(GetFileSize(h, nullptr));
  DWORD n = 0;
  ReadFile(h, text->data(), static_cast<DWORD>(text->size()), &n, nullptr);
  CloseHandle(h);
  return true;
}

// What process.cc wrote for a program that another one starts.
bool ReadTask(const wchar_t* name, std::string* program, std::vector<std::string>* arguments,
              std::vector<std::string>* environment, std::string* terminals, bool* ours) {
  std::string text;
  if (!ReadAway(name, &text)) return false;
  std::vector<std::string> all;
  for (size_t at = 0, end; (end = text.find('\0', at)) != std::string::npos; at = end + 1) {
    all.push_back(text.substr(at, end - at));
  }
  constexpr size_t kWords = 11;
  if (all.size() < kWords) return false;
  const size_t count = kWords + atoi(all[kWords - 1].c_str());
  if (all.size() < count || count == kWords) return false;
  SeeOnly(all[4]);  // (a program sees what the app that started it sees)
  *program = all[0];
  ChangeDir(all[1]);
  g_user = g_saved_user = static_cast<uint32_t>(strtoul(all[2].c_str(), nullptr, 10));
  g_group = static_cast<uint32_t>(strtoul(all[3].c_str(), nullptr, 10));
  g_pid = atoi(all[5].c_str());
  for (int i = 0; i < 3; i++) terminals[i] = all[6 + i];
  *ours = all[9] == "1";
  arguments->assign(all.begin() + kWords, all.begin() + count);
  environment->assign(all.begin() + count, all.end());
  return true;
}

}  // namespace

int main() {
  int count;
  wchar_t** words = CommandLineToArgvW(GetCommandLineW(), &count);
  if (count < 3) {
    fprintf(stderr, "usage: android-run <Android folder> <program> [arguments]\n");
    return 2;
  }
  wchar_t verbose[8] = L"";
  GetEnvironmentVariableW(L"ANDROID_RUN_VERBOSE", verbose, 8);
  g_verbose = _wtoi(verbose);
  wchar_t stuck[8] = L"";
  if (GetEnvironmentVariableW(L"ANDROID_RUN_STUCK", stuck, 8) && _wtoi(stuck) > 0) {
    CloseHandle(CreateThread(nullptr, 0, [](void* seconds) -> DWORD {
      for (;;) {
        Sleep(static_cast<DWORD>(reinterpret_cast<uintptr_t>(seconds)) * 1000);
        ShowThreads();
      }
    }, reinterpret_cast<void*>(static_cast<uintptr_t>(_wtoi(stuck))), 0, nullptr));
  }
  g_shake = GetEnvironmentVariableW(L"ANDROID_RUN_SHAKE", nullptr, 0) != 0;
  if (!IsProcessorFeaturePresent(22)) {  // PF_RDWRFSGSBASE_AVAILABLE
    Die("this processor or version of Windows is too old (no wrfsbase)");
  }
  SetConsoleOutputCP(CP_UTF8);
  ThreadsInit();
  MemoryInit();
  // (What runs in a box starts in the Android folder itself, wherever the one who asked for it was.)
  const bool whole = words[1][0] == L'\\' || words[1][0] == L'/' || (words[1][0] && words[1][1] == L':');
  FilesInit(!whole && GetEnvironmentVariableW(L"ENGINE_BOX", nullptr, 0) != 0 ? L"." : words[1]);
  if (wcscmp(words[2], L"--forget-boxes") == 0) return ForgetBoxes() | ForgetWakes();  // (Setup removes everything)
  if (wcscmp(words[count - 1], L"--wake") == 0) return Wake();
  if (wcscmp(words[count - 1], L"--phone") == 0) return RunPhone();
  DWORD code = 0;
  if (RunInBox(count, words, &code)) return static_cast<int>(code);
  if (!Boxed()) AddWindowsRoots();
  std::vector<std::string> arguments, environment;
  std::string program_path, terminals[3];
  if (words[2][0] == L'@') {
    bool ours = false;  // a part of the app itself: what it says to the log is for whoever reads ours
    if (!ReadTask(words[2] + 1, &program_path, &arguments, &environment, terminals, &ours)) Die("no task in %s", Utf8(words[2] + 1).c_str());
    if (terminals[2].empty() && !ours) SetEnvironmentVariableW(L"ANDROID_RUN_LOG", nullptr);  // the app reads what this program writes
  } else {
    for (int i = 2; i < count; i++) arguments.push_back(Utf8(words[i]));
    program_path = arguments[0];
    environment = Environment();
  }
  for (const std::string& s : arguments) g_command_line += s + '\0';
  g_environment = environment;

  Thread* t = NewThread(g_pid);
  strcpy(t->name, "main");
  TlsSetValue(kSlotThread, t);
  SignalsInit();
  JoinFamily();
  for (int i = 0; i < 3; i++) {
    if (terminals[i].empty()) continue;
    FileRef file = terminals[i][0] == '=' ? GetFile(terminals[i][1] - '0') : TakeTerminal(atoi(terminals[i].c_str()));
    if (file == nullptr) Die("terminal %s is not there", terminals[i].c_str());
    const int fd = AddFile(file, false);
    DupFile(fd, i, false);
    CloseFile(fd);
  }
  if (std::string open; words[2][0] == L'@' && ReadAway(std::wstring(words[2] + 1) + L".files", &open)) TakeFiles(open);
  SignalsArrive();  // what was sent while it began

  const Loaded program = Load(program_path);
  {
    FileRef f;
    OpenPath(-100, program_path, 0, 0, &f);
    g_program = f->path;
  }
  if (g_program.ends_with("/dalvikvm64")) HideMain(program);
  Loaded linker = {};
  if (!program.interpreter.empty()) linker = Load(program.interpreter);

  constexpr uint64_t kStack = 8 << 20;
  const int64_t stack = Map(0, kStack, kProtRead | kProtWrite, kMapPrivate | kMapAnonymous, nullptr, 0);
  if (stack < 0) Die("no memory for the stack");
  CommitMapping(stack);
  NameMemory(stack, kStack, "[stack]");
  uint64_t sp = stack + kStack - 64;
  auto push = [&sp](const void* data, size_t size) {
    sp -= size;
    memcpy(reinterpret_cast<void*>(sp), data, size);
    return sp;
  };
  std::vector<uint64_t> argv, envp;
  std::string line;  // one after the other, as in Linux
  for (const std::string& s : arguments) {
    argv.push_back(line.size());
    line += s + '\0';
  }
  g_words_start = push(line.data(), line.size());
  g_words_end = g_words_start + line.size();
  for (uint64_t& at : argv) at += g_words_start;
  for (const std::string& s : environment) envp.push_back(push(s.c_str(), s.size() + 1));
  const uint64_t platform = push("x86_64", 7), name = push(g_program.c_str(), g_program.size() + 1);
  uint8_t random[16];
  FileRef source;
  OpenPath(-100, "/dev/urandom", 0, 0, &source);
  source->Read(random, 16, 0);
  const uint64_t random_at = push(random, 16);
  const uint64_t auxv[] = {
      3,  program.headers, 4,  sizeof(Segment), 5,  program.header_count, 6,  kPage,
      7,  linker.base,     8,  0,               9,  program.entry,        11, 0,
      12, 0,               13, 0,               14, 0,                    16, 0x178BFBFF,
      17, 100,             23, 0,               25, random_at,            26, 0,
      31, name,            15, platform,        0,  0};
  std::vector<uint64_t> top = {argv.size()};
  top.insert(top.end(), argv.begin(), argv.end());
  top.push_back(0);
  top.insert(top.end(), envp.begin(), envp.end());
  top.push_back(0);
  top.insert(top.end(), std::begin(auxv), std::end(auxv));
  sp = (sp - top.size() * 8) & ~15ull;
  memcpy(reinterpret_cast<void*>(sp), top.data(), top.size() * 8);
  g_stack_start = sp;

  t->r.rsp = sp;
  t->r.rip = linker.entry ? linker.entry : program.entry;
  t->r.flags = 0x202;
  GoesOut(t);
  EnterGuest(t);
}
