// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The files that Android programs see.  "/" is a Windows folder, plus the
// parts of /dev, /proc and /sys that programs need, made here.

#include <ctype.h>
#include <stdio.h>
#include <string.h>

#include <algorithm>
#include <atomic>
#include <deque>
#include <map>
#include <set>

#include "engine.h"

#include <psapi.h>

std::string g_command_line, g_program;
std::vector<std::string> g_environment;
uint64_t g_stack_start, g_words_start, g_words_end;

namespace {

enum {
  kWrOnly = 1, kRdWr = 2, kCreat = 0100, kExcl = 0200, kTrunc = 01000, kAppend = 02000,
  kNonBlock = 04000, kDirectory = 0200000, kNoFollow = 0400000, kPath = 010000000,
  kTmpFile = 020000000,
};
enum : uint32_t { kFifo = 0010000, kChr = 0020000, kDirMode = 0040000, kReg = 0100000,
                  kLnk = 0120000 };

std::wstring g_root;
// Folders that are somewhere else in Windows, such as the person's downloads:
// the path here and there.  From mounts.txt, next to links.txt; the setup makes it.
std::vector<std::pair<std::string, std::wstring>> g_mounts;  // only added to
SRWLOCK g_mounts_lock = SRWLOCK_INIT;
std::map<std::string, std::string> g_links;  // symbolic links: path -> target
SRWLOCK g_lock = SRWLOCK_INIT;               // descriptors, links, folder
struct Descriptor {
  FileRef file;
  int flags = 0;  // FD_CLOEXEC
};
std::vector<Descriptor> g_fds;
// A thread that plays a child process has a table of its own.
std::vector<Descriptor>& Fds();
std::string g_cwd = "/";
std::string& Cwd();  // and a folder

int64_t LastError() {
  switch (GetLastError()) {
    case ERROR_FILE_NOT_FOUND:
    case ERROR_PATH_NOT_FOUND:
    case ERROR_INVALID_NAME:
    case ERROR_BAD_PATHNAME: return -kENOENT;
    case ERROR_ACCESS_DENIED:
    case ERROR_SHARING_VIOLATION: return -kEACCES;
    case ERROR_ALREADY_EXISTS:
    case ERROR_FILE_EXISTS: return -kEEXIST;
    case ERROR_NOT_SAME_DEVICE: return -kEXDEV;
    case ERROR_DIR_NOT_EMPTY: return -kENOTEMPTY;
    case ERROR_DISK_FULL: return -kENOSPC;
    case ERROR_DIRECTORY: return -kENOTDIR;
    case ERROR_BROKEN_PIPE:
    case ERROR_NO_DATA: return -kEPIPE;
    case ERROR_NOACCESS: return -kEFAULT;
    case ERROR_FILENAME_EXCED_RANGE: return -kENAMETOOLONG;
    default:
      if (g_verbose) Log("Windows error %lu", GetLastError());
      return -kEIO;
  }
}

std::wstring Wide(const std::string& s) {
  const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
  std::wstring out(n, 0);
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), out.data(), n);
  return out;
}

std::string Narrow(const wchar_t* s) {
  std::wstring w = s;
  for (wchar_t& c : w) {
    if (c >= 0xF000 && c < 0xF080) c -= 0xF000;
  }
  const int n = WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), nullptr, 0,
                                    nullptr, nullptr);
  std::string out(n, 0);
  WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), out.data(), n, nullptr,
                      nullptr);
  return out;
}

// In the folder of an app "a" and "A" are two files, as on every phone, and for Windows they are one.
// So a name there that has large letters goes to Windows with a mark behind it, which says where they
// are.  (What apps share, as pictures and downloads, does not tell them apart on phones either.)
constexpr wchar_t kLetters = 0xF100;

void MarkLetters(std::wstring* name, size_t start) {
  std::wstring mark;
  for (size_t i = start; i < name->size(); i++) {
    const wchar_t c = (*name)[i];
    if (c < L'A' || reinterpret_cast<uintptr_t>(CharLowerW(reinterpret_cast<LPWSTR>(static_cast<uintptr_t>(c)))) == c) continue;
    const size_t at = (i - start) / 12;
    if (mark.size() <= at) mark.resize(at + 1, 0xE000);
    mark[at] |= 1 << (i - start) % 12;
  }
  if (!mark.empty()) *name += kLetters + mark;
}

std::wstring NameWithout(const std::wstring& name) { return name.substr(0, name.find(kLetters)); }

// Where the names begin that are told apart, in the path of Windows below its root: \data\user\0\<app>\...
size_t OwnNames(const std::wstring& w) {
  if (!w.starts_with(L"\\data\\user\\") && !w.starts_with(L"\\data\\user_de\\")) return std::wstring::npos;
  size_t at = 0;
  for (int i = 0; i < 4 && at != std::wstring::npos; i++) at = w.find(L'\\', at + 1);
  return at;
}

// Characters that Windows does not allow in names go to a private range.
std::wstring HostPath(const std::string& path) {
  size_t cut = 0;
  std::wstring there;
  AcquireSRWLockShared(&g_mounts_lock);
  for (const auto& m : g_mounts) {
    const size_t n = m.first.size();
    if (n > cut && path.compare(0, n, m.first) == 0 && (path.size() == n || path[n] == '/')) {
      cut = n;
      there = m.second;
    }
  }
  ReleaseSRWLockShared(&g_mounts_lock);
  std::wstring w = Wide(path.substr(cut));
  for (size_t i = 0; i < w.size(); i++) {
    const wchar_t c = w[i];
    const bool ends = i + 1 == w.size() || w[i + 1] == L'/';
    if (c == L'/') {
      w[i] = L'\\';
    } else if (c < 32 || wcschr(L"<>:\"|?*\\", c) || (ends && (c == L'.' || c == L' '))) {
      w[i] = c + 0xF000;
    }
  }
  while (!w.empty() && w.back() == L'\\') w.pop_back();
  if (cut) return there + w;
  const size_t own = OwnNames(w);
  if (own == std::wstring::npos) return g_root + w;
  std::wstring out = g_root + w.substr(0, own);
  for (size_t at = own; at < w.size();) {
    const size_t end = std::min(w.find(L'\\', at + 1), w.size()), start = out.size() + 1;
    out += w.substr(at, end - at);
    MarkLetters(&out, start);
    at = end;
  }
  return out;
}

uint64_t UnixTime(const FILETIME& t, uint64_t* ns) {
  const uint64_t v = (static_cast<uint64_t>(t.dwHighDateTime) << 32 | t.dwLowDateTime);
  const uint64_t since = v > 116444736000000000ull ? v - 116444736000000000ull : 0;
  *ns = since % 10000000 * 100;
  return since / 10000000;
}

uint32_t ModeOf(const std::string& path, bool directory) {
  if (directory) return kDirMode | 0755;
  const bool program = path.find("/bin/") != std::string::npos || path.compare(0, 14, "/data/app-lib/") == 0 ||
                       (path.compare(0, 10, "/data/app/") == 0 && path.find("/lib/") != std::string::npos);
  const bool data = path.compare(0, 6, "/data/") == 0;
  return kReg | (program ? 0755 : data ? 0600 : 0644);
}

constexpr DWORD kProgramMark = FILE_ATTRIBUTE_NOT_CONTENT_INDEXED;

// Linux cuts a file also while it is mapped, Windows only when no view of it is left.
// Until then its new end is remembered here, and what comes after it is zero.
struct Cut {
  uint64_t size;
  HANDLE handle;
  bool failed;  // Windows refused it for another reason than a view, which was told
};
SRWLOCK g_cuts_lock = SRWLOCK_INIT;
std::map<uint64_t, Cut> g_cuts;
std::atomic<int> g_cut_count = 0;

uint64_t FileId(HANDLE h) {
  BY_HANDLE_FILE_INFORMATION i;
  if (!GetFileInformationByHandle(h, &i)) return 0;
  return (static_cast<uint64_t>(i.nFileIndexHigh) << 32 | i.nFileIndexLow) ^ static_cast<uint64_t>(i.dwVolumeSerialNumber) << 20;
}

bool SetEnd(HANDLE h, uint64_t size) {
  FILE_END_OF_FILE_INFO info;
  info.EndOfFile.QuadPart = size;
  return SetFileInformationByHandle(h, FileEndOfFileInfo, &info, sizeof info);
}

// The size as the program sees it.
uint64_t SeenSize(HANDLE h, uint64_t size) {
  if (g_cut_count == 0) return size;
  const uint64_t id = FileId(h);
  Lock lock(&g_cuts_lock);
  const auto it = g_cuts.find(id);
  return it == g_cuts.end() ? size : std::min(size, it->second.size);
}

// With the lock, when it is done or another one takes its place.
std::map<uint64_t, Cut>::iterator ForgetCut(std::map<uint64_t, Cut>::iterator it) {
  CloseHandle(it->second.handle);
  g_cut_count--;
  return g_cuts.erase(it);
}

int64_t CutFile(HANDLE h, uint64_t size) {
  const bool done = SetEnd(h, size);
  if (done && g_cut_count == 0) return 0;
  const DWORD error = GetLastError();
  const uint64_t id = FileId(h);
  Lock lock(&g_cuts_lock);
  const auto it = g_cuts.find(id);
  if (done) {
    if (it != g_cuts.end()) ForgetCut(it);
    return 0;
  }
  // Until the new end is remembered the one before it stays true.
  LARGE_INTEGER now;
  if (error != ERROR_USER_MAPPED_FILE || !GetFileSizeEx(h, &now)) {
    SetLastError(error);
    return LastError();
  }
  static const char kZero[65536] = {};
  for (uint64_t at = size; at < static_cast<uint64_t>(now.QuadPart);) {
    DWORD n = 0;
    OVERLAPPED o = {};
    o.Offset = static_cast<DWORD>(at);
    o.OffsetHigh = static_cast<DWORD>(at >> 32);
    if (!WriteFile(h, kZero, static_cast<DWORD>(std::min<uint64_t>(sizeof kZero, now.QuadPart - at)), &n, &o) || n == 0) return LastError();
    at += n;
  }
  HANDLE own;
  if (!DuplicateHandle(GetCurrentProcess(), h, GetCurrentProcess(), &own, 0, FALSE, DUPLICATE_SAME_ACCESS)) return LastError();
  if (it != g_cuts.end()) ForgetCut(it);
  g_cuts[id] = {size, own, false};
  g_cut_count++;
  return 0;
}

int64_t StatHandle(HANDLE h, const std::string& path, Stat* s) {
  BY_HANDLE_FILE_INFORMATION i;
  if (!GetFileInformationByHandle(h, &i)) return LastError();
  *s = Stat();
  s->dev = 0xFD00;
  s->ino = static_cast<uint64_t>(i.nFileIndexHigh) << 32 | i.nFileIndexLow;
  s->nlink = 1;
  const bool directory = i.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY;
  s->mode = ModeOf(path, directory);
  if (!directory && (i.dwFileAttributes & kProgramMark)) s->mode |= (s->mode & 0444) >> 2;
  if (!directory && (i.dwFileAttributes & FILE_ATTRIBUTE_READONLY)) s->mode &= ~0222;
  if (!directory && (i.dwFileAttributes & FILE_ATTRIBUTE_SYSTEM)) s->mode = kFifo | (s->mode & 0777);
  s->size = directory ? 4096 : SeenSize(h, static_cast<uint64_t>(i.nFileSizeHigh) << 32 | i.nFileSizeLow);
  s->blksize = 4096;
  s->blocks = (s->size + 511) / 512;
  s->mtime = UnixTime(i.ftLastWriteTime, &s->mtime_ns);
  s->atime = UnixTime(i.ftLastAccessTime, &s->atime_ns);
  s->ctime = s->mtime;
  s->ctime_ns = s->mtime_ns;
  return 0;
}

struct DirEntry {
  std::string name;
  uint8_t type;
};

class HostFile : public File {
 public:
  explicit HostFile(HANDLE h) : handle_(h) {}
  ~HostFile() override {
    EndLocks(this);
    CloseHandle(handle_);
    if (!written_.empty()) WriterLeft(written_);
  }
  void Writes(const std::string& name) { WriterCame(written_ = name); }
  HANDLE Handle() override { return handle_; }
  int64_t Read(void* data, uint64_t size, int64_t offset) override {
    Lock lock(&lock_);
    DWORD n = 0;
    const uint64_t at = offset < 0 ? position_ : offset;
    OVERLAPPED o = At(at);
    if (g_cut_count != 0) {
      const uint64_t end = SeenSize(handle_, UINT64_MAX);
      size = at >= end ? 0 : std::min(size, end - at);
    }
    if (!ReadFile(handle_, data, Limit(size), &n, &o) && GetLastError() != ERROR_HANDLE_EOF) {
      return LastError();
    }
    if (offset < 0) position_ += n;
    return n;
  }
  int64_t Write(const void* data, uint64_t size, int64_t offset) override {
    Lock lock(&lock_);
    if (flags & kAppend) {
      LARGE_INTEGER end;
      GetFileSizeEx(handle_, &end);
      position_ = SeenSize(handle_, end.QuadPart);
      offset = -1;
    }
    DWORD n = 0;
    const uint64_t at = offset < 0 ? position_ : offset;
    OVERLAPPED o = At(at);
    if (!WriteFile(handle_, data, Limit(size), &n, &o)) {
      return GetLastError() == ERROR_ACCESS_DENIED ? -kEBADF : LastError();
    }
    if (g_cut_count != 0) {
      const uint64_t id = FileId(handle_);
      Lock cuts(&g_cuts_lock);
      const auto it = g_cuts.find(id);
      if (it != g_cuts.end()) it->second.size = std::max(it->second.size, at + n);
    }
    if (offset < 0) position_ += n;
    return n;
  }
  int64_t Seek(int64_t offset, int whence) override {
    Lock lock(&lock_);
    int64_t base = whence == 1 ? position_ : 0;
    LARGE_INTEGER end;
    if (!GetFileSizeEx(handle_, &end)) return LastError();
    end.QuadPart = SeenSize(handle_, end.QuadPart);
    if (whence == 2) base = end.QuadPart;
    if (whence == 3 || whence == 4) {  // SEEK_DATA, SEEK_HOLE: no holes
      if (offset >= end.QuadPart) return -6;
      return position_ = whence == 3 ? offset : end.QuadPart;
    }
    if (whence > 4 || base + offset < 0) return -kEINVAL;
    return position_ = base + offset;
  }
  int64_t GetStat(Stat* out) override { return StatHandle(handle_, path, out); }
  int64_t Truncate(uint64_t size) override { return CutFile(handle_, size); }
  int64_t Sync() override {
    FlushViews(handle_);  // (what the program changed in memory, Windows does not count as written)
    if (FlushFileBuffers(handle_)) return 0;
    if (GetLastError() != ERROR_ACCESS_DENIED) return LastError();
    // It is open only to be read, and in Linux that is enough.  (Windows writes no file that is marked as read-only:
    // Durable.java does so before it marks one.)
    const HANDLE h = ReOpenFile(handle_, GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, 0);
    if (h == INVALID_HANDLE_VALUE) return GetLastError() == ERROR_ACCESS_DENIED ? 0 : LastError();  // (nothing in it is of this program)
    const int64_t result = FlushFileBuffers(h) ? 0 : LastError();
    CloseHandle(h);
    return result;
  }

 private:
  static DWORD Limit(uint64_t size) { return static_cast<DWORD>(std::min<uint64_t>(size, 1 << 30)); }
  static OVERLAPPED At(uint64_t offset) {
    OVERLAPPED o = {};
    o.Offset = static_cast<DWORD>(offset);
    o.OffsetHigh = static_cast<DWORD>(offset >> 32);
    return o;
  }
  HANDLE handle_;
  std::string written_;  // its name, if it was opened to write
  SRWLOCK lock_ = SRWLOCK_INIT;
  uint64_t position_ = 0;
};

class Directory : public File {
 public:
  Directory(std::string name, std::vector<DirEntry> entries) : entries_(std::move(entries)) {
    path = std::move(name);
  }
  int64_t Read(void*, uint64_t, int64_t) override { return -kEISDIR; }
  int64_t Write(const void*, uint64_t, int64_t) override { return -kEBADF; }
  int64_t Seek(int64_t offset, int) override { return at_ = offset; }
  int64_t GetStat(Stat* out) override { return StatPath(-1, path, true, out); }
  // Names that came, went or changed.  (To Windows, making a file in a folder is what writing it is.)
  int64_t Sync() override {
    const HANDLE h = CreateFileW(HostPath(path).c_str(), FILE_ADD_FILE | FILE_ADD_SUBDIRECTORY, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                                 nullptr, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS, nullptr);
    if (h == INVALID_HANDLE_VALUE) {
      if (GetLastError() == ERROR_ACCESS_DENIED) return 0;  // this program changes no names in it
      return LastError();
    }
    const int64_t result = FlushFileBuffers(h) ? 0 : LastError();
    if (result) Log("%s is not flushed: %lld", path.c_str(), result);
    CloseHandle(h);
    return result;
  }
  int64_t ReadDir(void* data, uint64_t size) override {
    uint8_t* out = static_cast<uint8_t*>(data);
    uint64_t used = 0;
    for (; at_ < entries_.size(); at_++) {
      const DirEntry& e = entries_[at_];
      const uint16_t length = static_cast<uint16_t>((19 + e.name.size() + 1 + 7) & ~7ull);
      if (used + length > size) return used ? used : -kEINVAL;
      memset(out + used, 0, length);
      const uint64_t ino = std::hash<std::string>()(path + "/" + e.name) | 1, next = at_ + 1;
      memcpy(out + used, &ino, 8);
      memcpy(out + used + 8, &next, 8);
      memcpy(out + used + 16, &length, 2);
      out[used + 18] = e.type;
      memcpy(out + used + 19, e.name.data(), e.name.size());
      used += length;
    }
    return used;
  }

 private:
  std::vector<DirEntry> entries_;
  size_t at_ = 0;
};

// Text that is made when the file is opened, as in /proc; or memfd.
class MemoryFile : public File {
 public:
  MemoryFile(std::string text, uint32_t mode) : data_(std::move(text)), mode_(mode) {}
  int64_t Read(void* data, uint64_t size, int64_t offset) override {
    Lock lock(&lock_);
    const uint64_t at = offset < 0 ? position_ : offset;
    if (at >= data_.size()) return 0;
    const uint64_t n = std::min<uint64_t>(size, data_.size() - at);
    memcpy(data, data_.data() + at, n);
    if (offset < 0) position_ += n;
    return n;
  }
  int64_t Write(const void* data, uint64_t size, int64_t offset) override {
    if ((mode_ & 0200) == 0) return -kEACCES;
    Lock lock(&lock_);
    const uint64_t at = offset < 0 ? position_ : offset;
    if (data_.size() < at + size) data_.resize(at + size);
    memcpy(data_.data() + at, data, size);
    if (offset < 0) position_ += size;
    return size;
  }
  int64_t Seek(int64_t offset, int whence) override {
    Lock lock(&lock_);
    const int64_t base = whence == 1 ? position_ : whence == 2 ? data_.size() : 0;
    if (whence > 2 || base + offset < 0) return -kEINVAL;
    return position_ = base + offset;
  }
  int64_t GetStat(Stat* out) override {
    StatSpecial(mode_, out);
    if (mode_ & 0200) out->size = data_.size();  // files in /proc say 0
    return 0;
  }
  int64_t Sync() override { return 0; }  // it is on no disk
  int64_t Truncate(uint64_t size) override {
    Lock lock(&lock_);
    data_.resize(size);
    return 0;
  }

 private:
  SRWLOCK lock_ = SRWLOCK_INIT;
  std::string data_;
  uint32_t mode_;
  uint64_t position_ = 0;
};

extern "C" BOOLEAN NTAPI SystemFunction036(PVOID, ULONG);  // RtlGenRandom

class Device : public File {
 public:
  enum Kind { kNull, kZero, kRandom };
  explicit Device(Kind kind) : kind_(kind) {}
  int64_t Read(void* data, uint64_t size, int64_t) override {
    if (kind_ == kNull) return 0;
    if (kind_ == kZero) {
      memset(data, 0, size);
    } else if (!SystemFunction036(data, static_cast<ULONG>(size))) {
      return -kEIO;
    }
    return size;
  }
  int64_t Write(const void*, uint64_t size, int64_t) override { return size; }
  int64_t Seek(int64_t, int) override { return 0; }
  int64_t GetStat(Stat* out) override {
    StatSpecial(kChr | 0666, out);
    out->rdev = 0x100 | (kind_ == kNull ? 3 : kind_ == kZero ? 5 : 9);
    return 0;
  }

 private:
  Kind kind_;
};

class Console : public File {
 public:
  explicit Console(HANDLE h) : handle_(h) {
    DWORD mode;
    terminal_ = GetConsoleMode(h, &mode);
  }
  HANDLE Stream() override { return handle_; }
  int64_t Read(void* data, uint64_t size, int64_t) override {
    DWORD n = 0;
    if (!ReadFile(handle_, data, static_cast<DWORD>(std::min<uint64_t>(size, 1 << 20)), &n,
                  nullptr)) {
      return GetLastError() == ERROR_BROKEN_PIPE ? 0 : LastError();
    }
    return n;
  }
  int64_t Write(const void* data, uint64_t size, int64_t) override {
    DWORD n = 0;
    if (!WriteFile(handle_, data, static_cast<DWORD>(std::min<uint64_t>(size, 1 << 30)), &n,
                   nullptr)) {
      return LastError();
    }
    return n;
  }
  int64_t GetStat(Stat* out) override {
    return StatSpecial(terminal_ ? kChr | 0620 : kFifo | 0600, out);
  }
  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    if (!terminal_) return -kENOTTY;
    if (request == 0x5401) {  // TCGETS
      uint8_t termios[36] = {};
      return WriteGuest(argument, termios) ? 0 : -kEFAULT;
    }
    if (request == 0x5413) {  // TIOCGWINSZ
      CONSOLE_SCREEN_BUFFER_INFO i;
      uint16_t size[4] = {25, 80, 0, 0};
      if (GetConsoleScreenBufferInfo(handle_, &i)) {
        size[0] = i.srWindow.Bottom - i.srWindow.Top + 1;
        size[1] = i.srWindow.Right - i.srWindow.Left + 1;
      }
      return WriteGuest(argument, size) ? 0 : -kEFAULT;
    }
    return -kENOTTY;
  }

 private:
  HANDLE handle_;
  BOOL terminal_;
};

// A signal waits for this thread: a call that would wait ends then.
struct PipeData {
  SRWLOCK lock = SRWLOCK_INIT;
  std::deque<char> bytes;
  int ends[2] = {};     // readers, writers
  bool written = false;  // there was a writer
};

class PipeEnd : public File {
 public:
  PipeEnd(std::shared_ptr<PipeData> data, bool reads, bool writes)
      : d_(std::move(data)), reads_(reads), writes_(writes) {
    Lock lock(&d_->lock);
    d_->ends[0] += reads_;
    d_->ends[1] += writes_;
    d_->written |= writes_;
    FileChanged();
  }
  ~PipeEnd() override {
    Lock lock(&d_->lock);
    d_->ends[0] -= reads_;
    d_->ends[1] -= writes_;
    FileChanged();
  }
  int64_t Read(void* data, uint64_t size, int64_t) override {
    if (!reads_) return -kEBADF;
    for (;;) {
      const uint32_t seen = FileChanges();
      {
        Lock lock(&d_->lock);
        if (const size_t n = std::min<uint64_t>(size, d_->bytes.size())) {
          std::copy_n(d_->bytes.begin(), n, static_cast<char*>(data));
          d_->bytes.erase(d_->bytes.begin(), d_->bytes.begin() + n);
          FileChanged();
          return n;
        }
        if (size == 0 || d_->ends[1] == 0) return 0;
      }
      if (!MayWait(*this)) return -kEAGAIN;
      if (Interrupted()) return -kEINTR;
      WaitForFileChange(seen, UINT64_MAX);
    }
  }
  int64_t Write(const void* data, uint64_t size, int64_t) override {
    if (!writes_) return -kEBADF;
    for (;;) {
      const uint32_t seen = FileChanges();
      {
        Lock lock(&d_->lock);
        if (d_->ends[0] == 0) return -kEPIPE;
        if (d_->bytes.size() < 65536) {
          const char* p = static_cast<const char*>(data);
          d_->bytes.insert(d_->bytes.end(), p, p + size);
          FileChanged();
          return size;
        }
      }
      if (!MayWait(*this)) return -kEAGAIN;
      if (Interrupted()) return -kEINTR;
      WaitForFileChange(seen, UINT64_MAX);
    }
  }
  int64_t GetStat(Stat* out) override { return StatSpecial(kFifo | 0600, out); }
  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    if (request != 0x541B) return -kENOTTY;  // FIONREAD
    Lock lock(&d_->lock);
    return WriteGuest(argument, static_cast<int>(d_->bytes.size())) ? 0 : -kEFAULT;
  }
  int Poll(int events) override {
    Lock lock(&d_->lock);
    int ready = 0;
    if (reads_ && !d_->bytes.empty()) ready |= 1;
    if (writes_ && d_->bytes.size() < 65536) ready |= 4;
    if (reads_ && d_->ends[1] == 0 && d_->written) ready |= 0x10;
    if (writes_ && d_->ends[0] == 0) ready |= 8;
    return ready & (events | 0x18);
  }

 private:
  std::shared_ptr<PipeData> d_;
  const bool reads_, writes_;
};

// Pipes that have a name.  In Windows an empty file with this mark holds the name.
constexpr DWORD kPipeMark = FILE_ATTRIBUTE_SYSTEM;
SRWLOCK g_pipes_lock = SRWLOCK_INIT;
std::map<std::string, std::weak_ptr<PipeData>> g_pipes;

int64_t OpenNamedPipe(const std::string& path, int flags, FileRef* out) {
  std::shared_ptr<PipeData> data;
  {
    Lock lock(&g_pipes_lock);
    data = g_pipes[path].lock();
    if (data == nullptr) g_pipes[path] = data = std::make_shared<PipeData>();
  }
  const int access = flags & 3;
  const bool reads = access != kWrOnly, writes = access != 0;
  if (writes && !reads && (flags & kNonBlock)) {
    Lock lock(&data->lock);
    if (data->ends[0] == 0) return -6;  // ENXIO
  }
  *out = std::make_shared<PipeEnd>(data, reads, writes);
  if (!(flags & kNonBlock) && !(reads && writes)) {  // until somebody is at the other end
    for (;;) {
      const uint32_t seen = FileChanges();
      {
        Lock lock(&data->lock);
        if (reads ? data->written : data->ends[0] != 0) return 0;
      }
      if (Interrupted()) return -kEINTR;
      WaitForFileChange(seen, UINT64_MAX);
    }
  }
  return 0;
}

class EventFd : public File {
 public:
  EventFd(uint64_t value, bool semaphore) : value_(value), semaphore_(semaphore) {}
  int64_t Read(void* data, uint64_t size, int64_t) override {
    if (size < 8) return -kEINVAL;
    for (;;) {
      const uint32_t seen = FileChanges();
      {
        Lock lock(&lock_);
        if (value_ != 0) {
          const uint64_t n = semaphore_ ? 1 : value_;
          value_ -= n;
          memcpy(data, &n, 8);
          return 8;
        }
      }
      if (!MayWait(*this)) return -kEAGAIN;
      if (Interrupted()) return -kEINTR;
      WaitForFileChange(seen, UINT64_MAX);
    }
  }
  int64_t Write(const void* data, uint64_t size, int64_t) override {
    if (size < 8) return -kEINVAL;
    uint64_t n;
    memcpy(&n, data, 8);
    Lock lock(&lock_);
    value_ += n;
    FileChanged();
    return 8;
  }
  int64_t GetStat(Stat* out) override { return StatSpecial(0600, out); }
  int Poll(int events) override {
    Lock lock(&lock_);
    return (value_ ? 5 : 4) & events;
  }

 private:
  SRWLOCK lock_ = SRWLOCK_INIT;
  uint64_t value_;
  bool semaphore_;
};

// timerfd: can be read when its time has come.
class Timer : public File {
 public:
  explicit Timer(int clock) : clock_(clock) { alarm_ = CreateThreadpoolTimer(Ring, this, nullptr); }
  ~Timer() override {
    TellNoMore(told_);
    SetThreadpoolTimer(alarm_, nullptr, 0, 0);
    WaitForThreadpoolTimerCallbacks(alarm_, TRUE);
    CloseThreadpoolTimer(alarm_);
  }
  int64_t Read(void* data, uint64_t size, int64_t) override {
    if (size < 8) return -kEINVAL;
    for (;;) {
      const uint32_t seen = FileChanges();
      {
        Lock lock(&lock_);
        if (const uint64_t n = Times()) {
          due_ = every_ ? due_ + n * every_ : 0;
          Arm();
          memcpy(data, &n, 8);
          return 8;
        }
      }
      if (!MayWait(*this)) return -kEAGAIN;
      if (Interrupted()) return -kEINTR;
      WaitForFileChange(seen, UINT64_MAX);
    }
  }
  int64_t Write(const void*, uint64_t, int64_t) override { return -kEINVAL; }
  int64_t GetStat(Stat* out) override { return StatSpecial(0600, out); }
  int Poll(int events) override {
    Lock lock(&lock_);
    return Times() ? events & 1 : 0;
  }
  void Set(bool absolute, const uint64_t* wanted) {
    Lock lock(&lock_);
    every_ = wanted[0];
    due_ = wanted[1] == 0 ? 0 : absolute ? wanted[1] : Nanoseconds(clock_) + wanted[1];
    Arm();
  }
  void Get(uint64_t* left) {
    Lock lock(&lock_);
    const uint64_t now = Nanoseconds(clock_);
    left[0] = every_;
    left[1] = due_ == 0 ? 0 : due_ > now ? due_ - now : every_ ? every_ - (now - due_) % every_ : 0;
  }

 private:
  uint64_t Times() const {
    const uint64_t now = Nanoseconds(clock_);
    return due_ == 0 || now < due_ ? 0 : every_ ? 1 + (now - due_) / every_ : 1;
  }
  // The next moment at which somebody who waits must look.
  void Arm() {
    TellNoMore(told_);
    if (due_ == 0) {
      SetThreadpoolTimer(alarm_, nullptr, 0, 0);
      return;
    }
    const uint64_t now = Nanoseconds(clock_);
    const uint64_t next = now < due_ ? due_ : every_ ? due_ + (1 + (now - due_) / every_) * every_ : now;
    TellAt(told_ = Nanoseconds(1) + (next - now));
    // (The alarm of Windows is late.  It is for the times after this one that nobody reads, and for a clock that is changed.)
    if (every_ == 0 && clock_ == 1) {
      SetThreadpoolTimer(alarm_, nullptr, 0, 0);
      return;
    }
    LARGE_INTEGER wait;
    wait.QuadPart = -static_cast<int64_t>((next - now + 99) / 100);
    FILETIME when = {wait.LowPart, static_cast<DWORD>(wait.HighPart)};
    SetThreadpoolTimer(alarm_, &when, 0, 0);
  }
  static void CALLBACK Ring(PTP_CALLBACK_INSTANCE, void* me, PTP_TIMER) {
    Timer* t = static_cast<Timer*>(me);
    {
      Lock lock(&t->lock_);
      if (t->due_ != 0 && (t->every_ || Nanoseconds(t->clock_) < t->due_)) t->Arm();
    }
    FileChanged();
  }

  const int clock_;
  PTP_TIMER alarm_;
  SRWLOCK lock_ = SRWLOCK_INIT;
  uint64_t due_ = 0, every_ = 0, told_ = 0;
};

class Epoll : public File {
 public:
#pragma pack(push, 1)
  struct Event {
    uint32_t events;
    uint64_t data;
  };
#pragma pack(pop)
  int64_t Read(void*, uint64_t, int64_t) override { return -kEINVAL; }
  int64_t Write(const void*, uint64_t, int64_t) override { return -kEINVAL; }
  int64_t GetStat(Stat* out) override { return StatSpecial(0600, out); }
  int Poll(int events) override {
    Event e;
    return Ready(&e, 1, false) ? events & 1 : 0;
  }

  int64_t Control(int operation, int fd, const Event& event) {
    const FileRef file = GetFile(fd);
    if (file == nullptr) return -kEBADF;
    if (file.get() == this) return -kEINVAL;
    Lock lock(&lock_);
    auto it = watched_.find(fd);
    if (it != watched_.end() && it->second.file.lock() != file) {  // closed, and the number used again
      watched_.erase(it);
      it = watched_.end();
    }
    if (operation == 1) {
      if (it != watched_.end()) return -kEEXIST;
      watched_[fd] = {file, event};
    } else if (it == watched_.end()) {
      return -kENOENT;
    } else if (operation == 2) {
      watched_.erase(it);
    } else if (operation == 3) {
      it->second.event = event;
    } else {
      return -kEINVAL;
    }
    FileChanged();
    return 0;
  }

  int Ready(Event* out, int most, bool take) {
    Lock lock(&lock_);
    int n = 0;
    for (auto it = watched_.begin(); it != watched_.end() && n < most;) {
      const FileRef file = it->second.file.lock();
      if (file == nullptr) {
        it = watched_.erase(it);
        continue;
      }
      Event& e = it->second.event;
      const uint32_t wanted = e.events & 0xFFFF;
      const uint32_t ready = wanted ? file->Poll(wanted) & (wanted | 0x18) : 0;
      if (ready) {
        out[n++] = {ready, e.data};
        if (take && (e.events & 1u << 30)) e.events = 0;  // EPOLLONESHOT
      }
      ++it;
    }
    return n;
  }

 private:
  struct Watched {
    std::weak_ptr<File> file;
    Event event;
  };
  SRWLOCK lock_ = SRWLOCK_INIT;
  std::map<int, Watched> watched_;
};

// ---- paths

std::string Join(const std::string& dir, const std::string& name) {
  if (!name.empty() && name[0] == '/') return name;
  return dir == "/" ? "/" + name : dir + "/" + name;
}

int64_t BaseDir(int dir, const std::string& path, std::string* out) {
  if (!path.empty() && path[0] == '/') {
    *out = "/";
  } else if (dir == -100 || dir == -1) {
    *out = CurrentDir();
  } else {
    FileRef f = GetFile(dir);
    if (f == nullptr) return -kEBADF;
    *out = f->path;
  }
  return 0;
}

bool ProcFd(const std::string& path, FileRef* out) {
  static const std::string kSelf = "/proc/self/fd/";
  if (path.compare(0, kSelf.size(), kSelf) != 0) return false;
  *out = GetFile(atoi(path.c_str() + kSelf.size()));
  return true;
}

// The private folders of apps.  An app sees its own; for it the others are not there.
std::string g_only;  // the app of this process, or nothing if it may see all
bool Foreign(const std::string& path) {
  if (g_only.empty()) return false;
  constexpr char kAccounts[] = "/data/system/accounts";  // (of an older engine: Google's, which only the home screen takes from there)
  if (_strnicmp(path.c_str(), kAccounts, sizeof kAccounts - 1) == 0 && (path.size() == sizeof kAccounts - 1 || path[sizeof kAccounts - 1] == '/')) return true;
  for (const char* folder : {"/data/user/0/", "/data/user_de/0/", "/data/data/", "/data/system/keys/", "/data/system/boxes/",
                             "/storage/emulated/0/Android/data/", "/storage/emulated/0/Android/obb/"}) {
    // (For Windows big and small letters are the same.)
    const size_t n = strlen(folder);
    if (path.size() <= n || _strnicmp(path.c_str(), folder, n) != 0) continue;
    const std::string name = path.substr(n, path.find('/', n) - n);
    return name != g_only;
  }
  return false;
}

// A symbolic link that a program made is a small file with these attributes and this start.  (Links of
// Windows need a right that people do not have.)  A pipe with a name has the first attribute alone.
constexpr DWORD kLinkFile = FILE_ATTRIBUTE_SYSTEM | FILE_ATTRIBUTE_HIDDEN;
constexpr char kLinkMark[] = "!<symlink>";
constexpr size_t kLongestLink = 4095;

bool IsLink(DWORD attributes) {
  return attributes != INVALID_FILE_ATTRIBUTES && (attributes & (kLinkFile | FILE_ATTRIBUTE_DIRECTORY)) == kLinkFile;
}

bool ReadLinkFile(const std::wstring& host, std::string* target) {
  HANDLE h = OpenHost(host, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL);
  if (h == INVALID_HANDLE_VALUE) return false;
  char text[sizeof kLinkMark + kLongestLink];
  constexpr size_t kStart = sizeof kLinkMark - 1;
  DWORD n = 0;
  const bool good = ReadFile(h, text, sizeof text, &n, nullptr) && n > kStart && memcmp(text, kLinkMark, kStart) == 0;
  CloseHandle(h);
  if (good) target->assign(text + kStart, n - kStart);
  return good;
}

// The first link on the way to a path, and what comes after it.
bool FirstLink(const std::string& path, bool follow, std::string* at, std::string* target, std::string* rest) {
  for (size_t end = path.find('/', 1);; end = path.find('/', end + 1)) {
    if (end == std::string::npos && !follow) return false;
    *at = path.substr(0, end);
    const std::wstring host = HostPath(*at);
    const DWORD attributes = HostAttributes(host);
    if (attributes == INVALID_FILE_ATTRIBUTES) return false;
    if (IsLink(attributes) && ReadLinkFile(host, target)) {
      *rest = end == std::string::npos ? "" : path.substr(end + 1);
      return true;
    }
    if (end == std::string::npos) return false;
  }
}

// Whether programs can have made links there.
bool MayHoldLinks(const std::string& path) { return path.starts_with("/data/") || path.starts_with("/storage/"); }

// The path without "..", "." and symbolic links.
int64_t Resolve(int dir, const std::string& path, bool follow, std::string* out) {
  if (path.empty()) return -kENOENT;
  std::string done;
  if (int64_t e = BaseDir(dir, path, &done)) return e;
  std::deque<std::string> parts;
  auto push = [&parts](const std::string& p) {  // in front, in order
    std::vector<std::string> list;
    for (size_t at = 0; at < p.size();) {
      size_t end = p.find('/', at);
      if (end == std::string::npos) end = p.size();
      if (end > at) list.push_back(p.substr(at, end - at));
      at = end + 1;
    }
    parts.insert(parts.begin(), list.begin(), list.end());
  };
  push(path);
  if (path.back() == '/') follow = true;
  const int self = ProcessOf(CurrentThread());
  const std::string pid = "/proc/" + std::to_string(self);
  int links = 0;
  for (;;) {
    // Links that programs made: Windows is asked once, about the whole path, as long as there are none.
    if (MayHoldLinks(done) && (parts.empty() || parts.front() == "..")) {
      const bool last = parts.empty() && !follow;
      const DWORD attributes = HostAttributes(HostPath(done));
      const bool none = attributes == INVALID_FILE_ATTRIBUTES ? GetLastError() == ERROR_FILE_NOT_FOUND : last || !IsLink(attributes);
      std::string at, target, rest;
      if (!none && FirstLink(done, !last, &at, &target, &rest)) {
        if (++links > 40) return -kELOOP;
        const size_t slash = at.rfind('/');
        done = target[0] == '/' || slash == 0 ? "/" : at.substr(0, slash);
        push(rest);
        push(target);
        continue;
      }
    }
    if (parts.empty()) break;
    const std::string part = parts.front();
    parts.pop_front();
    if (part == ".") continue;
    if (part == "..") {
      const size_t slash = done.rfind('/');
      done = slash == 0 ? "/" : done.substr(0, slash);
      continue;
    }
    std::string next = Join(done, part);
    if (next == pid || next == "/proc/thread-self") next = "/proc/self";
    if (next == "/proc/self/task/" + std::to_string(self)) next = "/proc/self";
    if (!parts.empty() || follow) {
      std::string target;
      if (next == "/proc/self/exe") {
        target = g_program;
      } else {
        FileRef f;
        if (ProcFd(next, &f)) {
          if (f == nullptr) return -kENOENT;
          target = f->path;
        } else {
          Lock lock(&g_lock);
          auto it = g_links.find(next);
          if (it != g_links.end()) target = it->second;
        }
      }
      if (!target.empty()) {
        if (++links > 40) return -kELOOP;
        if (target[0] == '/') done = "/";
        push(target);
        continue;
      }
    }
    done = next;
  }
  if (Foreign(done)) return -kENOENT;
  *out = done;
  return 0;
}

std::string RandomId() {
  uint8_t b[16];
  SystemFunction036(b, sizeof b);
  b[6] = (b[6] & 0x0F) | 0x40;
  b[8] = (b[8] & 0x3F) | 0x80;
  std::string id;
  for (int i = 0; i < 16; i++) {
    static const char kHex[] = "0123456789abcdef";
    if (i == 4 || i == 6 || i == 8 || i == 10) id += '-';
    id += kHex[b[i] >> 4];
    id += kHex[b[i] & 15];
  }
  return id + "\n";
}

struct Memory {
  unsigned long long reserved, peak, resident, most, shared;  // in bytes
};

// (Windows counts what the process has asked for; what others could share is the rest of what is in memory.)
Memory MemoryOfProcess() {
  PROCESS_MEMORY_COUNTERS_EX c = {};
  c.cb = sizeof c;
  if (!K32GetProcessMemoryInfo(GetCurrentProcess(), reinterpret_cast<PROCESS_MEMORY_COUNTERS*>(&c), sizeof c)) return {};
  return {c.PrivateUsage, c.PeakPagefileUsage, c.WorkingSetSize, c.PeakWorkingSetSize,
          c.WorkingSetSize > c.PrivateUsage ? c.WorkingSetSize - c.PrivateUsage : 0};
}

// /proc/<number>/<what> of another process of this app.  (Those of other apps are not seen, as on a phone.)
bool TextOfRelative(const std::string& path, std::string* out) {
  const size_t slash = path.find('/', 6);
  if (path.compare(0, 6, "/proc/") != 0 || slash == std::string::npos || !isdigit(static_cast<uint8_t>(path[6]))) return false;
  const int pid = atoi(path.c_str() + 6);
  const std::string what = path.substr(slash + 1);
  for (const Relative& one : Relatives()) {
    if (one.pid != pid) continue;
    const size_t last = one.name.rfind('/');
    const std::string name = one.name.substr(last == std::string::npos ? 0 : last + 1).substr(0, 15);
    const char state = one.stopped ? 'T' : 'S';
    char text[320];
    if (what == "cmdline") {
      *out = one.name + '\0';
    } else if (what == "stat") {
      snprintf(text, sizeof text, "%d (%s) %c %d %d %d %d %d 0 0 0 0 0 1 1 0 0 20 0 1 0 1 0 0 18446744073709551615 0 0 0 0 0 0 0 0 0 0 0 0 17 0 0 0 0 0 0 0 0 0 0 0 0 0 0\n",
               pid, name.c_str(), state, one.parent, one.group, one.session, one.terminal < 0 ? 0 : 0x8800 | one.terminal, ForegroundOf(one.terminal));
      *out = text;
    } else if (what == "status") {
      snprintf(text, sizeof text, "Name:\t%s\nState:\t%c (%s)\nTgid:\t%d\nPid:\t%d\nPPid:\t%d\nTracerPid:\t0\nUid:\t%u\t%u\t%u\t%u\nGid:\t%u\t%u\t%u\t%u\nThreads:\t1\n",
               name.c_str(), state, one.stopped ? "stopped" : "sleeping", pid, pid, one.parent, g_user, g_user, g_user, g_user, g_group, g_group, g_group, g_group);
      *out = text;
    } else {
      return false;
    }
    return true;
  }
  return false;
}

bool SystemText(const std::string& path, std::string* out) {
  if (TextOfRelative(path, out)) return true;
  const int self = ProcessOf(CurrentThread());
  if (path == "/proc/self/maps") {
    *out = MemoryMaps();
    return true;
  }
  if (path == "/proc/self/cmdline") {
    // A program may write over its own words, and Android does: then they are its name.
    if (!Usable(g_words_start, g_words_end - g_words_start, kProtRead)) return false;
    out->assign(reinterpret_cast<const char*>(g_words_start), g_words_end - g_words_start);
    return true;
  }
  if (path == "/proc/self/stat") {
    // Field 28 is where the main stack starts, 48 and 49 are where the words of the program are.
    char line[320];
    snprintf(line, sizeof line, "%d (main) R %d %d %d %d %d 0 0 0 0 0 1 1 0 0 20 0 %zu 0 1 0 0 "
             "18446744073709551615 0 0 %llu 0 0 0 0 0 0 0 0 0 17 0 0 0 0 0 0 0 0 0 %llu %llu 0 0 0\n",
             self, ParentOf(self), GroupOf(self), SessionOf(self), TerminalOf(self) < 0 ? 0 : 0x8800 | TerminalOf(self),
             ForegroundOf(TerminalOf(self)), ThreadsHere().size(), g_stack_start, g_words_start, g_words_end);
    *out = line;
    return true;
  }
  if (path == "/proc/self/status") {
    const auto ids = [](const char* what, uint32_t id) {
      const std::string one = "\t" + std::to_string(id);
      return what + (":" + one + one + one + one + "\n");
    };
    const Memory m = MemoryOfProcess();
    const auto kilobytes = [](const char* what, uint64_t bytes) { return std::string(what) + ":\t" + std::to_string(bytes >> 10) + " kB\n"; };
    *out = "Name:\tmain\nState:\tR (running)\nTgid:\t" + std::to_string(self) + "\nPid:\t" +
           std::to_string(self) + "\nPPid:\t" + std::to_string(ParentOf(self)) + "\nTracerPid:\t0\n" + ids("Uid", g_user) + ids("Gid", g_group) +
           kilobytes("VmPeak", m.peak) + kilobytes("VmSize", m.reserved) + kilobytes("VmHWM", m.most) + kilobytes("VmRSS", m.resident) +
           kilobytes("RssAnon", m.resident - m.shared) + kilobytes("RssFile", m.shared) + kilobytes("VmData", m.reserved) +
           "Threads:\t" + std::to_string(ThreadsHere().size()) + "\n";
    return true;
  }
  if (path == "/proc/self/statm") {
    const Memory m = MemoryOfProcess();
    char line[128];
    snprintf(line, sizeof line, "%llu %llu %llu 0 0 %llu 0\n", m.reserved >> 12, m.resident >> 12, m.shared >> 12, m.reserved >> 12);
    *out = line;
    return true;
  }
  if (path == "/sys/engine/allowed") {
    *out = WindowsAllows();
    return true;
  }
  if (path == "/proc/meminfo") {
    MEMORYSTATUSEX m = {sizeof m};
    GlobalMemoryStatusEx(&m);
    char text[256];
    snprintf(text, sizeof text, "MemTotal: %15llu kB\nMemFree: %16llu kB\nMemAvailable: %11llu kB\n",
             m.ullTotalPhys >> 10, m.ullAvailPhys >> 10, m.ullAvailPhys >> 10);
    *out = text;
    return true;
  }
  if (path.compare(0, 16, "/proc/self/task/") == 0 && path.size() > 21 &&
      path.compare(path.size() - 5, 5, "/comm") == 0) {
    Thread* t = FindThread(atoi(path.c_str() + 16));
    if (t == nullptr) return false;
    *out = std::string(t->name) + "\n";
    return true;
  }
  // A start of the engine is what a start of the device is for Android.
  static const std::string kBoot = RandomId();
  if (path == "/proc/sys/kernel/random/boot_id") {
    *out = kBoot;
    return true;
  }
  if (path == "/proc/sys/kernel/random/uuid") {
    *out = RandomId();
    return true;
  }
  return HardwareText(path, out);
}

// What is in a folder that only we have.
bool ListOwn(const std::string& path, std::vector<DirEntry>* out) {
  if (path == "/proc") {
    for (const Relative& one : Relatives()) out->push_back({std::to_string(one.pid), 4});
    for (const char* one : {"self", "thread-self"}) out->push_back({one, 10});
    for (const char* one : {"cpuinfo", "meminfo", "mounts"}) out->push_back({one, 8});
    return true;
  }
  if (path.size() > 6 && path.compare(0, 6, "/proc/") == 0 && (path == "/proc/self" || path.find_first_not_of("0123456789", 6) == std::string::npos)) {
    const int pid = atoi(path.c_str() + 6);
    if (path == "/proc/self") {
      for (const char* one : {"fd", "task"}) out->push_back({one, 4});
      for (const char* one : {"maps", "statm", "oom_score_adj"}) out->push_back({one, 8});
    } else {
      bool there = false;
      for (const Relative& one : Relatives()) there |= one.pid == pid;
      if (!there) return false;
    }
    for (const char* one : {"cmdline", "stat", "status"}) out->push_back({one, 8});
    return true;
  }
  if (path == "/proc/self/task") {
    for (int tid : ThreadsHere()) out->push_back({std::to_string(tid), 4});
    return true;
  }
  if (path == "/proc/self/fd") {
    for (int fd : OpenFds()) out->push_back({std::to_string(fd), 10});
    return true;
  }
  std::vector<std::string> folders, files;
  if (!HardwareFolder(path, &folders, &files)) return false;
  for (const std::string& one : folders) out->push_back({one, 4});
  for (const std::string& one : files) out->push_back({one, 8});
  return true;
}

bool List(const std::string& path, std::vector<DirEntry>* out) {
  out->push_back({".", 4});
  out->push_back({"..", 4});
  if (ListOwn(path, out)) return true;
  std::vector<HostEntry> entries;
  if (!ListHost(HostPath(path), &entries)) return false;
  for (const HostEntry& e : entries) {
    const std::string name = Narrow(NameWithout(e.name).c_str());
    if (name == "." || name == ".." || Foreign(Join(path, name))) continue;
    out->push_back({name, static_cast<uint8_t>(
                              e.attributes & FILE_ATTRIBUTE_DIRECTORY ? 4
                              : IsLink(e.attributes) ? 10
                              : e.attributes & kPipeMark ? 1 : 8)});
  }
  const std::string prefix = path == "/" ? "/" : path + "/";
  Lock lock(&g_lock);
  for (auto it = g_links.lower_bound(prefix);
       it != g_links.end() && it->first.compare(0, prefix.size(), prefix) == 0; ++it) {
    const std::string name = it->first.substr(prefix.size());
    if (name.find('/') == std::string::npos) out->push_back({name, 10});
  }
  return true;
}

FileRef OpenDevice(const std::string& path) {
  if (path == "/dev/null") return std::make_shared<Device>(Device::kNull);
  if (path == "/dev/zero") return std::make_shared<Device>(Device::kZero);
  if (path == "/dev/binder" || path == "/dev/hwbinder") return NewBinder(path == "/dev/hwbinder");
  if (path == "/dev/engine/window") return NewWindow();
  if (path == "/dev/engine/shell") return NewShell();
  if (path == "/dev/engine/clipboard") return NewClipboard();
  if (path == "/dev/engine/picture") return NewPicture();
  if (path == "/dev/engine/gl") return NewGl();
  if (path == "/dev/engine/sound") return NewSound();
  if (path == "/dev/engine/voices" || path == "/dev/engine/speech") return NewSpeech(path == "/dev/engine/voices");
  if (path.starts_with("/dev/engine/microphone-")) return NewMicrophone(path.substr(23));
  if (path.starts_with("/dev/engine/camera")) return NewCamera(path.substr(18));
  if (path == "/dev/urandom" || path == "/dev/random") {
    return std::make_shared<Device>(Device::kRandom);
  }
  return nullptr;
}

}  // namespace

int64_t File::Seek(int64_t, int) { return -kESPIPE; }
bool CutsLeft() { return g_cut_count != 0; }
bool Interrupted() {
  const Thread* t = CurrentThread();
  return t && (__atomic_load_n(&t->pending, __ATOMIC_SEQ_CST) & ~t->signal_mask);
}
int64_t WholePath(const std::string& name, bool follow, std::string* out) { return Resolve(-100, name, follow, out); }
std::string ProgramName(const std::wstring& name) { return Narrow(NameWithout(name).c_str()); }
bool HiddenPath(const std::string& path) { return Foreign(path); }

void TryCuts() {
  Lock lock(&g_cuts_lock);
  for (auto it = g_cuts.begin(); it != g_cuts.end();) {
    if (SetEnd(it->second.handle, it->second.size)) {
      it = ForgetCut(it);
      continue;
    }
    // The program goes on seeing the end that it made, whatever Windows says.
    const DWORD error = GetLastError();
    if (error != ERROR_USER_MAPPED_FILE && !it->second.failed) {
      it->second.failed = true;
      Log("a file cannot be cut at %llu: error %lu; it is tried again", it->second.size, error);
    }
    ++it;
  }
}

int64_t File::Truncate(uint64_t) { return -kEINVAL; }
int64_t File::Sync() { return -kEINVAL; }
int64_t File::ReadDir(void*, uint64_t) { return -kENOTDIR; }
int64_t StatSpecial(uint32_t mode, Stat* s) {
  *s = Stat();
  s->dev = 5;
  s->ino = mode;
  s->nlink = 1;
  s->mode = mode;
  s->blksize = 4096;
  return 0;
}

// How much is left to read of a plain file, whatever holds it; every other kind says that itself.  (AtomicFile reads as
// many bytes as this says.)
int64_t File::Ioctl(uint64_t request, uint64_t argument) {
  Stat s;
  if (request != 0x541B || GetStat(&s) != 0 || (s.mode & 0170000) != kReg) return -kENOTTY;  // FIONREAD
  const int64_t at = Seek(0, 1);
  if (at < 0) return at;
  return WriteGuest(argument, static_cast<int>(static_cast<int64_t>(s.size) - at)) ? 0 : -kEFAULT;
}

const std::wstring& HostRoot() { return g_root; }

const std::string& OnlyApp() { return g_only; }
// Before the app runs, and once: afterwards nothing can widen it.
void SeeOnly(const std::string& app) {
  Stat s;
  if (!g_only.empty() || app.empty()) return;
  if (app == "engine.home" && StatPath(-100, "/system/app/engine.home", true, &s) == 0) return;  // it installs and removes apps
  g_only = app;
}

void AddMount(const std::string& path, const std::wstring& place) {
  Lock lock(&g_mounts_lock);
  for (const auto& m : g_mounts) if (m.first == path) return;
  g_mounts.emplace_back(path, L"\\\\?\\" + place);
}

std::vector<std::pair<std::string, std::wstring>> Mounts() {
  Lock lock(&g_mounts_lock);
  return g_mounts;
}

std::wstring PlaceOf(const std::string& path) { return HostPath(path); }

void FilesInit(const std::wstring& root) {
  wchar_t full[32768];
  GetFullPathNameW(root.c_str(), 32768, full, nullptr);
  // Paths can be long.  A program that an app starts gets the folder in this form already.
  g_root = full;
  if (g_root.compare(0, 4, L"\\\\?\\") != 0) {
    const bool share = g_root.compare(0, 2, L"\\\\") == 0;
    g_root = share ? L"\\\\?\\UNC" + g_root.substr(1) : L"\\\\?\\" + g_root;
  }
  while (g_root.back() == L'\\' || g_root.back() == L'/') g_root.pop_back();
  HANDLE h = CreateFileW((g_root + L"\\links.txt").c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
                         OPEN_EXISTING, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) Die("not an Android folder (no links.txt): %s", Narrow(root.c_str()).c_str());
  std::string text(GetFileSize(h, nullptr), 0);
  DWORD n;
  ReadFile(h, text.data(), static_cast<DWORD>(text.size()), &n, nullptr);
  CloseHandle(h);
  for (size_t at = 0; at < text.size();) {
    size_t end = text.find('\n', at);
    if (end == std::string::npos) end = text.size();
    const size_t tab = text.find('\t', at);
    if (tab < end) g_links[text.substr(at, tab - at)] = text.substr(tab + 1, end - tab - 1);
    at = end + 1;
  }
  // What a phone puts together when it starts, so that no image has it: many programs know these names by heart.
  g_links.emplace("/data/data", "/data/user/0");
  for (const char* name : {"/sdcard", "/mnt/sdcard", "/storage/self/primary"}) g_links.emplace(name, "/storage/emulated/0");
  h = CreateFileW((g_root + L"\\mounts.txt").c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING,
                  0, nullptr);
  if (h != INVALID_HANDLE_VALUE) {
    text.resize(GetFileSize(h, nullptr));
    ReadFile(h, text.data(), static_cast<DWORD>(text.size()), &n, nullptr);
    CloseHandle(h);
    for (size_t at = 0; at < text.size();) {
      size_t end = text.find('\n', at);
      if (end == std::string::npos) end = text.size();
      const size_t tab = text.find('\t', at);
      if (tab < end) {
        std::wstring place = Wide(text.substr(tab + 1, end - tab - 1));
        while (!place.empty() && (place.back() == L'\r' || place.back() == L'\\')) place.pop_back();
        g_mounts.emplace_back(text.substr(at, tab - at), L"\\\\?\\" + place);
      }
      at = end + 1;
    }
  }
  const DWORD kStd[] = {STD_INPUT_HANDLE, STD_OUTPUT_HANDLE, STD_ERROR_HANDLE};
  for (DWORD id : kStd) {
    HANDLE std_handle = GetStdHandle(id);
    FileRef f;
    if (std_handle == nullptr || std_handle == INVALID_HANDLE_VALUE) {
      f = OpenDevice("/dev/null");
    } else {
      f = std::make_shared<Console>(std_handle);
    }
    f->path = "/dev/pts/0";
    f->flags = id == STD_INPUT_HANDLE ? 0 : kWrOnly;
    AddFile(f, false);
  }
}

namespace {
struct ChildFds {
  std::vector<Descriptor> all;
  std::string cwd;
  const Child* owner;
  ChildFds* next;
};
ChildFds* g_child_fds;
ChildFds* OfChild() {
  if (g_child_fds == nullptr) return nullptr;
  const Thread* me = CurrentThread();
  for (ChildFds* c = me && me->child ? g_child_fds : nullptr; c; c = c->next) {
    if (c->owner == me->child) return c;
  }
  return nullptr;
}
std::vector<Descriptor>& Fds() {
  ChildFds* c = OfChild();
  return c ? c->all : g_fds;
}
std::string& Cwd() {
  ChildFds* c = OfChild();
  return c ? c->cwd : g_cwd;
}
}  // namespace

void* CopyFds(const Child* owner) {
  Lock lock(&g_lock);
  g_child_fds = new ChildFds{Fds(), Cwd(), owner, g_child_fds};
  return g_child_fds;
}

void CloseFds() {
  std::vector<Descriptor> old;  // (closed without the lock)
  {
    Lock lock(&g_lock);
    old.swap(g_fds);
  }
}

void DropFds(void* fds) {
  ChildFds* old = static_cast<ChildFds*>(fds);
  {
    Lock lock(&g_lock);
    for (ChildFds** at = &g_child_fds; *at; at = &(*at)->next) {
      if (*at != old) continue;
      *at = old->next;
      break;
    }
  }
  delete old;  // closes what only the child had
}

int AddFile(FileRef file, bool close_on_exec, int lowest) {
  Lock lock(&g_lock);
  size_t fd = lowest;
  while (fd < Fds().size() && Fds()[fd].file != nullptr) fd++;
  if (fd >= 32768) return -kEMFILE;
  if (fd >= Fds().size()) Fds().resize(fd + 1);
  Fds()[fd].file = std::move(file);
  Fds()[fd].flags = close_on_exec;
  return static_cast<int>(fd);
}

FileRef GetFile(int fd) {
  Lock lock(&g_lock);
  if (fd < 0 || static_cast<size_t>(fd) >= Fds().size()) return nullptr;
  return Fds()[fd].file;
}

int64_t CloseFile(int fd) {
  FileRef old;  // destroyed after the lock
  Lock lock(&g_lock);
  if (fd < 0 || static_cast<size_t>(fd) >= Fds().size() || !Fds()[fd].file) return -kEBADF;
  old.swap(Fds()[fd].file);
  return 0;
}

int64_t DupFile(int fd, int to, bool close_on_exec) {
  FileRef f = GetFile(fd), old;
  if (f == nullptr || to < 0 || to >= 32768) return -kEBADF;
  Lock lock(&g_lock);
  if (static_cast<size_t>(to) >= Fds().size()) Fds().resize(to + 1);
  old.swap(Fds()[to].file);
  Fds()[to].file = std::move(f);
  Fds()[to].flags = close_on_exec;
  return to;
}

int GetFdFlags(int fd) {
  Lock lock(&g_lock);
  return static_cast<size_t>(fd) < Fds().size() ? Fds()[fd].flags : 0;
}
void SetFdFlags(int fd, int flags) {
  Lock lock(&g_lock);
  if (static_cast<size_t>(fd) < Fds().size()) Fds()[fd].flags = flags;
}
std::vector<int> OpenFds() {
  Lock lock(&g_lock);
  std::vector<int> out;
  for (size_t i = 0; i < Fds().size(); i++) {
    if (Fds()[i].file) out.push_back(static_cast<int>(i));
  }
  return out;
}

int64_t OpenPath(int dir, const std::string& name, int flags, int, FileRef* out) {
  std::string path;
  if (int64_t e = Resolve(dir, name, !(flags & kNoFollow), &path)) return e;
  int64_t wrong = 0;
  FileRef f = OpenTerminal(path, flags, &wrong);
  if (wrong != 0) return wrong;
  if (f == nullptr) f = OpenDevice(path);
  if (f == nullptr) {
    std::string text;
    std::vector<DirEntry> entries;
    if (path == "/proc" || path.compare(0, 6, "/proc/") == 0 || path.compare(0, 5, "/sys/") == 0) {
      if (SystemText(path, &text)) {
        f = std::make_shared<MemoryFile>(text, kReg | 0444);
      } else if (ListOwn(path, &entries)) {
        entries.insert(entries.begin(), {{".", 4}, {"..", 4}});
        f = std::make_shared<Directory>(path, entries);
      } else {
        return -kENOENT;
      }
    }
  }
  if (f == nullptr) {
    const std::wstring host = HostPath(path);
    const DWORD attributes = HostAttributes(host);
    const bool exists = attributes != INVALID_FILE_ATTRIBUTES;
    const int access = flags & 3;
    if (!exists) {
      Lock lock(&g_lock);
      if (g_links.count(path)) return -kELOOP;  // O_NOFOLLOW
    }
    if (IsLink(attributes)) return (flags & kCreat) && (flags & kExcl) ? -kEEXIST : -kELOOP;  // O_NOFOLLOW
    if (exists && (attributes & FILE_ATTRIBUTE_DIRECTORY)) {
      if ((flags & kTmpFile) == kTmpFile) return -95;  // EOPNOTSUPP
      if (access != 0 || (flags & kCreat)) return -kEISDIR;
      std::vector<DirEntry> entries;
      if (!List(path, &entries)) return LastError();
      f = std::make_shared<Directory>(path, entries);
    } else {
      if (exists && (flags & kDirectory)) return -kENOTDIR;
      if (exists && (attributes & kPipeMark)) {
        if ((flags & kCreat) && (flags & kExcl)) return -kEEXIST;
        if (int64_t e = OpenNamedPipe(path, flags, &f)) return e;
        f->path = path;
        f->flags = flags & ~(kCreat | kExcl | kTrunc | 02000000);
        *out = std::move(f);
        return 0;
      }
      DWORD wanted = access == 0 ? GENERIC_READ
                     : access == kWrOnly ? GENERIC_WRITE
                                         : GENERIC_READ | GENERIC_WRITE;
      DWORD how = OPEN_EXISTING;
      if (flags & kCreat) {
        how = flags & kExcl ? CREATE_NEW : flags & kTrunc ? CREATE_ALWAYS : OPEN_ALWAYS;
      } else if ((flags & kTrunc) && access != 0) {
        how = TRUNCATE_EXISTING;
        wanted |= GENERIC_WRITE;
      }
      HANDLE h = OpenHost(host, wanted, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, how, FILE_ATTRIBUTE_NORMAL);
      if (h == INVALID_HANDLE_VALUE) return LastError();
      const auto opened = std::make_shared<HostFile>(h);
      if (access != 0) opened->Writes(path);
      f = opened;
    }
  }
  f->path = path;
  f->flags = flags & ~(kCreat | kExcl | kTrunc | 02000000);
  *out = std::move(f);
  return 0;
}

// What only we have has numbers too, since programs compare them to know whether two
// names are the same file: /proc/self/exe and /proc/self/fd/5, for example.
static int64_t Number(int64_t result, const std::string& path, const void* other, Stat* s) {
  constexpr uint64_t kSpecial = 5;
  if (result == 0 && s->dev == kSpecial) {
    s->ino = path.empty() ? reinterpret_cast<uint64_t>(other) : std::hash<std::string>()(path) | 1;
  }
  return result;
}

int64_t StatFile(File* file, Stat* out) { return Number(file->GetStat(out), file->path, file, out); }

static int64_t StatResolved(int dir, const std::string& name, const std::string& path, bool follow, Stat* out);

int64_t StatPath(int dir, const std::string& name, bool follow, Stat* out) {
  std::string path;
  if (int64_t e = Resolve(dir, name, follow, &path)) return e;
  return Number(StatResolved(dir, name, path, follow, out), path, nullptr, out);
}

static int64_t StatResolved(int dir, const std::string& name, const std::string& path, bool follow, Stat* out) {
  if (!follow) {
    std::string target;
    if (ReadLink(dir, name, &target) >= 0) {
      StatSpecial(kLnk | 0777, out);
      out->size = target.size();
      return 0;
    }
  }
  int64_t wrong = 0;
  if (StatTerminal(path, out, &wrong)) return wrong;
  if (FileRef f = OpenDevice(path)) return f->GetStat(out);
  // (Codecs see here that their memory comes from engine.Buffers.  Without it they map it as
  // memory of Linux' DMA heaps, which is not there.)
  if (path == "/dev/ion") return StatSpecial(kChr | 0666, out);
  // (net.cc serves it.  The runtime of Go looks whether it is there before it tells why it stops.)
  if (path == "/dev/socket/logdw" && GetEnvironmentVariableW(L"ANDROID_RUN_LOG", nullptr, 0) != 0) {
    return StatSpecial(0140000 | 0222, out);  // a socket
  }
  std::string text;
  if (path == "/proc" || path == "/proc/self" || path == "/proc/self/fd" || path == "/proc/self/task") {
    return StatSpecial(kDirMode | 0555, out);
  }
  if (path.compare(0, 6, "/proc/") == 0 || path.compare(0, 5, "/sys/") == 0) {
    std::vector<DirEntry> entries;
    if (ListOwn(path, &entries)) return StatSpecial(kDirMode | 0555, out);
    return SystemText(path, &text) ? StatSpecial(kReg | 0444, out) : -kENOENT;
  }
  HANDLE h = OpenHost(HostPath(path), FILE_READ_ATTRIBUTES, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                      OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS);
  if (h == INVALID_HANDLE_VALUE) return LastError();
  const int64_t result = StatHandle(h, path, out);
  CloseHandle(h);
  return result;
}

int64_t ReadLink(int dir, const std::string& name, std::string* out) {
  std::string path;
  if (int64_t e = Resolve(dir, name, false, &path)) return e;
  if (path == "/proc/self/exe") {
    *out = g_program;
    return 0;
  }
  FileRef f;
  if (ProcFd(path, &f)) {
    if (f == nullptr) return -kENOENT;
    *out = f->path;
    return 0;
  }
  {
    Lock lock(&g_lock);
    auto it = g_links.find(path);
    if (it != g_links.end()) {
      *out = it->second;
      return 0;
    }
  }
  const std::wstring host = HostPath(path);
  const DWORD attributes = HostAttributes(host);
  if (attributes == INVALID_FILE_ATTRIBUTES) return LastError();
  return IsLink(attributes) && ReadLinkFile(host, out) ? 0 : -kEINVAL;
}

int64_t MakeLink(const std::string& target, int dir, const std::string& name) {
  if (target.empty()) return -kENOENT;
  if (target.size() > kLongestLink) return -kENAMETOOLONG;
  std::string path;
  if (int64_t e = Resolve(dir, name, false, &path)) return e;
  if (path.starts_with("/system/") || path.starts_with("/apex/")) return -kEACCES;
  {
    Lock lock(&g_lock);
    if (g_links.count(path)) return -kEEXIST;
  }
  if (!MayHoldLinks(path)) return -1;  // EPERM, as of a file system that has none
  const std::wstring host = HostPath(path);
  HANDLE h = OpenHost(host, GENERIC_WRITE, FILE_SHARE_DELETE, CREATE_NEW, kLinkFile);
  if (h == INVALID_HANDLE_VALUE) return LastError();
  const std::string text = kLinkMark + target;
  DWORD n = 0;
  const bool good = WriteFile(h, text.data(), static_cast<DWORD>(text.size()), &n, nullptr) && n == text.size();
  const int64_t error = good ? 0 : LastError();
  CloseHandle(h);
  if (!good) DeleteHost(host);
  return error;
}

int64_t MakeDir(int dir, const std::string& name) {
  std::string path;
  if (int64_t e = Resolve(dir, name, true, &path)) return e;
  return MakeHostFolder(HostPath(path)) ? 0 : LastError();
}

// mknod: files and pipes; an app may not make devices.
int64_t MakeNode(int dir, const std::string& name, uint32_t mode) {
  const uint32_t kind = mode & 0170000;
  if (kind != 0 && kind != kReg && kind != kFifo) return -1;  // EPERM
  std::string path;
  if (int64_t e = Resolve(dir, name, true, &path)) return e;
  HANDLE h = OpenHost(HostPath(path), GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, CREATE_NEW,
                      kind == kFifo ? kPipeMark : FILE_ATTRIBUTE_NORMAL);
  if (h == INVALID_HANDLE_VALUE) return LastError();
  CloseHandle(h);
  return 0;
}

static bool SetWritable(const std::wstring& host) {
  const DWORD now = HostAttributes(host);
  if (now == INVALID_FILE_ATTRIBUTES || !(now & FILE_ATTRIBUTE_READONLY)) return false;
  const DWORD want = now & ~FILE_ATTRIBUTE_READONLY;
  return SetHostAttributes(host, want ? want : FILE_ATTRIBUTE_NORMAL);
}

int64_t RemovePath(int dir, const std::string& name, bool directory) {
  std::string path;
  if (int64_t e = Resolve(dir, name, false, &path)) return e;
  {
    Lock lock(&g_lock);
    if (!directory && g_links.erase(path)) return 0;
  }
  const std::wstring host = HostPath(path);
  if (directory) {
    FolderLeaves(path);
    const int64_t e = RemoveHostFolder(host) ? 0 : LastError();
    FolderLeft(path, e ? path : "");
    return e;
  }
  const DWORD what = HostAttributes(host);
  if (what != INVALID_FILE_ATTRIBUTES && (what & FILE_ATTRIBUTE_DIRECTORY)) return -kEISDIR;
  if (DeleteHost(host)) return 0;
  // In Linux the rights of the folder count here, and not those of the file.
  const DWORD error = GetLastError();
  if (error == ERROR_ACCESS_DENIED && SetWritable(host) && DeleteHost(host)) return 0;
  if (g_verbose && error != ERROR_FILE_NOT_FOUND && error != ERROR_PATH_NOT_FOUND) Log("%s is not deleted: Windows error %lu", path.c_str(), error);
  SetLastError(error);
  return LastError();
}

static int64_t MoveTo(const std::string& a, const std::wstring& host_a, const std::wstring& host_b, bool folder, bool onto_folder) {
  // Linux replaces an empty folder; Windows wants it to be gone.
  if (onto_folder && !RemoveHostFolder(host_b)) return LastError();
  if (MoveHost(host_a, host_b)) return 0;
  const DWORD error = GetLastError();
  if (error == ERROR_ACCESS_DENIED && SetWritable(host_b) && MoveHost(host_a, host_b)) return 0;
  if (onto_folder) MakeHostFolder(host_b);
  if (folder) Log("rename: Windows moves no folder with an open file in it: %s, error %lu", a.c_str(), error);
  SetLastError(error);
  return LastError();
}

int64_t RenamePath(int from_dir, const std::string& from, int to_dir, const std::string& to, uint32_t flags) {
  constexpr uint32_t kNoReplace = 1, kExchange = 2;
  if (flags != 0 && flags != kNoReplace && flags != kExchange) return -kEINVAL;
  for (const std::string& name : {from, to}) {
    const std::string last = name.substr(name.rfind('/') + 1);
    if (last == "." || last == "..") return -kEBUSY;
  }
  std::string a, b;
  if (int64_t e = Resolve(from_dir, from, false, &a)) return e;
  if (int64_t e = Resolve(to_dir, to, false, &b)) return e;
  const std::wstring host_a = HostPath(a), host_b = HostPath(b);
  const DWORD what = HostAttributes(host_a);
  if (what == INVALID_FILE_ATTRIBUTES) return LastError();
  const DWORD there = HostAttributes(host_b);
  const bool exists = there != INVALID_FILE_ATTRIBUTES;
  const bool folder = what & FILE_ATTRIBUTE_DIRECTORY, onto_folder = exists && (there & FILE_ATTRIBUTE_DIRECTORY);
  if (a == b) return flags & kNoReplace ? -kEEXIST : 0;
  if (folder && b.starts_with(a + "/")) return -kEINVAL;
  // Another case only, in a folder where Windows does not tell letters apart: there is nothing to replace.
  const bool same = _wcsicmp(host_a.c_str(), host_b.c_str()) == 0;
  if (exists && !same) {
    if (flags & kNoReplace) return -kEEXIST;
    if (!(flags & kExchange) && folder && !onto_folder) return -kENOTDIR;
    if (!(flags & kExchange) && !folder && onto_folder) return -kEISDIR;
  }
  if (flags & kExchange) {
    if (!exists) return -kENOENT;
    const std::wstring aside = host_a + L".\xF03F" + std::to_wstring(g_pid);  // (a name that no program can give)
    if (!MoveHost(host_a, aside)) return LastError();
    if (!MoveHost(host_b, host_a)) {
      const int64_t e = LastError();
      MoveHost(aside, host_a);
      return e;
    }
    return MoveHost(aside, host_b) ? 0 : LastError();
  }
  if (folder) FolderLeaves(a);
  MoveBegins(a, b);
  const int64_t moved = MoveTo(a, host_a, host_b, folder, onto_folder && !same);
  if (moved) MoveFailed(a, b);
  if (folder) FolderLeft(a, moved ? a : b);
  if (moved) return moved;
  if (folder) {  // whoever stands in it goes with it
    Lock lock(&g_lock);
    const auto go = [&](std::string* cwd) {
      if (*cwd == a || cwd->starts_with(a + "/")) *cwd = b + cwd->substr(a.size());
    };
    go(&g_cwd);
    for (ChildFds* c = g_child_fds; c; c = c->next) go(&c->cwd);
  }
  return 0;
}

// Of the rights of a file, Windows keeps whether it can be written.  That it is a program is in an
// attribute which means nothing else for a file of ours.
int64_t ChangeMode(int dir, const std::string& name, uint32_t mode) {
  std::string path;
  if (int64_t e = Resolve(dir, name, true, &path)) return e;
  if (path.compare(0, 5, "/dev/") == 0 || path.compare(0, 6, "/proc/") == 0) return 0;
  const std::wstring host = HostPath(path);
  const DWORD now = HostAttributes(host);
  if (now == INVALID_FILE_ATTRIBUTES) return LastError();
  if (now & FILE_ATTRIBUTE_DIRECTORY) return 0;
  const DWORD writable = mode & 0222 ? now & ~FILE_ATTRIBUTE_READONLY : now | FILE_ATTRIBUTE_READONLY;
  const DWORD want = mode & 0111 ? writable | kProgramMark : writable & ~kProgramMark;
  return want == now || SetHostAttributes(host, want ? want : FILE_ATTRIBUTE_NORMAL)
             ? 0
             : LastError();
}

int64_t SetTimes(int dir, const std::string& name, bool follow, const int64_t* times) {
  std::string path;
  if (int64_t e = Resolve(dir, name, follow, &path)) return e;
  if (path.compare(0, 5, "/dev/") == 0 || path.compare(0, 6, "/proc/") == 0) return 0;
  HANDLE h = OpenHost(HostPath(path), FILE_WRITE_ATTRIBUTES, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                      OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS);
  if (h == INVALID_HANDLE_VALUE) return LastError();
  FILETIME when[2];
  bool set[2];
  for (int i = 0; i < 2; i++) {
    constexpr int64_t kNow = (1 << 30) - 1, kOmit = (1 << 30) - 2;
    set[i] = times[2 * i + 1] != kOmit;
    if (times[2 * i + 1] == kNow) {
      GetSystemTimePreciseAsFileTime(&when[i]);
      continue;
    }
    const uint64_t v = times[2 * i] * 10000000 + times[2 * i + 1] / 100 + 116444736000000000ll;
    when[i] = {static_cast<DWORD>(v), static_cast<DWORD>(v >> 32)};
  }
  const bool good = SetFileTime(h, nullptr, set[0] ? &when[0] : nullptr, set[1] ? &when[1] : nullptr);
  const int64_t error = good ? 0 : LastError();
  CloseHandle(h);
  return error;
}

// statfs of a whole path without links; what is not in Windows, such as /proc, is as the root.
int64_t DiskOf(const std::string& path, uint64_t out) {
  std::wstring place = HostPath(path);
  if (HostAttributes(place) == INVALID_FILE_ATTRIBUTES) place = HostPath("/");
  HostSpace s;
  if (!SpaceOfHost(place, &s)) return LastError();
  constexpr uint64_t kBlock = 4096;
  // Windows has no fixed number of files: as many as there are blocks.
  const uint64_t v[15] = {0xEF53, kBlock, s.all / kBlock, s.free / kBlock, s.mine / kBlock, s.all / kBlock, s.free / kBlock,
                          1, 255, kBlock, 0};
  return WriteGuest(out, v) ? 0 : -kEFAULT;
}

int64_t StatFsPath(const std::string& name, uint64_t out) {
  Stat s;
  if (int64_t e = StatPath(-100, name, true, &s)) return e;
  std::string path;
  if (int64_t e = Resolve(-100, name, true, &path)) return e;
  return DiskOf(path, out);
}

int64_t AccessPath(int dir, const std::string& name, int wanted) {
  Stat s;
  if (int64_t e = StatPath(dir, name, true, &s)) return e;
  if (!(wanted & 2) || (s.mode & 0170000) != kReg) return 0;
  std::string path;
  Resolve(dir, name, true, &path);
  // The parts of Android belong to its root user.
  const bool system = path.compare(0, 8, "/system/") == 0 || path.compare(0, 6, "/apex/") == 0;
  return system || !(s.mode & 0222) ? -kEACCES : 0;
}

int64_t ChangeDir(const std::string& name) {
  Stat s;
  if (int64_t e = StatPath(-100, name, true, &s)) return e;
  if ((s.mode & 0170000) != kDirMode) return -kENOTDIR;
  std::string path;
  Resolve(-100, name, true, &path);
  Lock lock(&g_lock);
  Cwd() = path;
  return 0;
}

std::string CurrentDir() {
  Lock lock(&g_lock);
  return Cwd();
}

FileRef NewPipeEnd(FileRef* other) {
  auto data = std::make_shared<PipeData>();
  *other = std::make_shared<PipeEnd>(data, false, true);
  (*other)->path = "pipe:[1]";
  FileRef reader = std::make_shared<PipeEnd>(data, true, false);
  reader->path = "pipe:[1]";
  return reader;
}
FileRef NewEventFd(uint64_t value, bool semaphore) {
  FileRef f = std::make_shared<EventFd>(value, semaphore);
  f->path = "anon_inode:[eventfd]";
  return f;
}
FileRef NewTimer(int clock) {
  FileRef f = std::make_shared<Timer>(clock);
  f->path = "anon_inode:[timerfd]";
  return f;
}
int64_t SetTimer(File* timer, bool absolute, const uint64_t* wanted) {
  Timer* t = dynamic_cast<Timer*>(timer);
  if (t == nullptr) return -kEINVAL;
  t->Set(absolute, wanted);
  FileChanged();
  return 0;
}
int64_t GetTimer(File* timer, uint64_t* left) {
  Timer* t = dynamic_cast<Timer*>(timer);
  if (t == nullptr) return -kEINVAL;
  t->Get(left);
  return 0;
}
FileRef FromHandle(HANDLE handle) { return std::make_shared<HostFile>(handle); }

FileRef NewMemoryFile(const std::string& name) {
  // A file that Windows keeps in memory if it can, since programs map it.
  static std::atomic<int> number = 0;
  const std::wstring file = TemporaryFolder() + L"mem" + std::to_wstring(GetCurrentProcessId()) + L"-" + std::to_wstring(number++) + L".tmp";
  HANDLE h = CreateFileW(file.c_str(), GENERIC_READ | GENERIC_WRITE | GENERIC_EXECUTE | DELETE,
                         FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr, CREATE_ALWAYS,
                         FILE_ATTRIBUTE_TEMPORARY | FILE_FLAG_DELETE_ON_CLOSE, nullptr);
  FileRef f;
  if (h != INVALID_HANDLE_VALUE) {
    f = std::make_shared<HostFile>(h);
  } else {
    f = std::make_shared<MemoryFile>("", kReg | 0777);
  }
  f->path = "/memfd:" + name + " (deleted)";
  f->flags = kRdWr;
  return f;
}

// In a second stream of the file, which NTFS has for such things.
static int64_t AttributeStream(int dir, const std::string& name, bool follow, const std::string& key,
                               std::wstring* out) {
  if (key.empty() || key.find_first_of(":/\\") != std::string::npos) return -kEOPNOTSUPP;
  std::string path;
  if (int64_t e = Resolve(dir, name, follow, &path)) return e;
  const std::wstring host = HostPath(path);
  if (HostAttributes(host) == INVALID_FILE_ATTRIBUTES) return LastError();
  *out = host + L":" + std::wstring(key.begin(), key.end());
  return 0;
}

int64_t SetAttribute(int dir, const std::string& path, bool follow, const std::string& name,
                     const std::string& value, int flags) {
  std::wstring stream;
  if (int64_t e = AttributeStream(dir, path, follow, name, &stream)) return e;
  const DWORD how = flags & 1 ? CREATE_NEW : flags & 2 ? TRUNCATE_EXISTING : CREATE_ALWAYS;
  HANDLE h = OpenHost(stream, GENERIC_WRITE, 7, how, 0);
  if (h == INVALID_HANDLE_VALUE) {
    if (flags & 2) return -kENODATA;
    return flags & 1 && GetLastError() == ERROR_FILE_EXISTS ? -kEEXIST : -kEOPNOTSUPP;
  }
  DWORD n;
  const bool good = WriteFile(h, value.data(), static_cast<DWORD>(value.size()), &n, nullptr);
  CloseHandle(h);
  return good ? 0 : -kENOSPC;
}

int64_t GetAttribute(int dir, const std::string& path, bool follow, const std::string& name,
                     std::string* value) {
  std::wstring stream;
  if (int64_t e = AttributeStream(dir, path, follow, name, &stream)) return e == -kEOPNOTSUPP ? -kENODATA : e;
  HANDLE h = OpenHost(stream, GENERIC_READ, 7, OPEN_EXISTING, 0);
  if (h == INVALID_HANDLE_VALUE) return -kENODATA;
  value->resize(std::min<DWORD>(GetFileSize(h, nullptr), 65536));
  DWORD n = 0;
  ReadFile(h, value->data(), static_cast<DWORD>(value->size()), &n, nullptr);
  value->resize(n);
  CloseHandle(h);
  return n;
}

int64_t RemoveAttribute(int dir, const std::string& path, bool follow, const std::string& name) {
  std::wstring stream;
  if (int64_t e = AttributeStream(dir, path, follow, name, &stream)) return e == -kEOPNOTSUPP ? -kENODATA : e;
  return DeleteHost(stream) ? 0 : -kENODATA;
}

FileRef NewEpoll() { return std::make_shared<Epoll>(); }

int64_t EpollControl(File* epoll, int operation, int fd, uint64_t event) {
  Epoll* e = dynamic_cast<Epoll*>(epoll);
  if (e == nullptr) return -kEINVAL;
  Epoll::Event value = {};
  if (operation != 2 && !ReadGuest(event, &value)) return -kEFAULT;
  return e->Control(operation, fd, value);
}

int64_t EpollWait(Thread* t, File* epoll, uint64_t events, int most, uint64_t deadline) {
  Epoll* e = dynamic_cast<Epoll*>(epoll);
  if (e == nullptr || most <= 0) return -kEINVAL;
  most = std::min(most, 1024);
  if (!Usable(events, most * sizeof(Epoll::Event), kProtWrite)) return -kEFAULT;
  for (;;) {
    const uint32_t seen = FileChanges();
    const int n = e->Ready(reinterpret_cast<Epoll::Event*>(events), most, true);
    if (n || Nanoseconds(1) >= deadline) return n;
    if (t->pending & ~t->signal_mask) return -kEINTR;
    WaitForFileChange(seen, deadline);
  }
}

static volatile uint32_t g_changes;

uint32_t FileChanges() { return __atomic_load_n(&g_changes, __ATOMIC_SEQ_CST); }

void FileChanged() {
  __atomic_add_fetch(&g_changes, 1, __ATOMIC_SEQ_CST);
  WakeByAddressAll(const_cast<uint32_t*>(&g_changes));
}

// Whoever waits for files does so at one address, with everybody else, and there Windows is as late as its clock.  One
// thread looks for the next deadline that is near, exactly, and then it is as if a file had changed.
namespace {
SRWLOCK g_due_lock = SRWLOCK_INIT;
std::multiset<uint64_t> g_due;
HANDLE g_due_sooner;

DWORD WINAPI TellDue(void*) {
  for (;;) {
    uint64_t next = UINT64_MAX;
    bool come = false;
    {
      Lock lock(&g_due_lock);
      for (const uint64_t now = Nanoseconds(1); !g_due.empty() && *g_due.begin() <= now; come = true) g_due.erase(g_due.begin());
      if (!g_due.empty()) next = *g_due.begin();
    }
    if (come) FileChanged();
    WaitUntil(g_due_sooner, next);
  }
}

}  // namespace

void TellAt(uint64_t deadline) {
  bool sooner;
  {
    Lock lock(&g_due_lock);
    if (g_due_sooner == nullptr) {
      g_due_sooner = CreateEventW(nullptr, FALSE, FALSE, nullptr);
      CloseHandle(CreateThread(nullptr, 1 << 16, TellDue, nullptr, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr));
    }
    sooner = g_due.empty() || deadline < *g_due.begin();
    g_due.insert(deadline);
  }
  if (sooner) SetEvent(g_due_sooner);
}

void TellNoMore(uint64_t deadline) {
  Lock lock(&g_due_lock);
  if (const auto it = g_due.find(deadline); it != g_due.end()) g_due.erase(it);
}

void WaitForFileChange(uint32_t seen, uint64_t deadline) {
  DWORD wait = INFINITE;
  bool soon = false;
  if (deadline != UINT64_MAX) {
    const uint64_t now = Nanoseconds(1);
    if (now >= deadline) return;
    soon = deadline - now <= kShortWait;
    wait = soon ? static_cast<DWORD>((deadline - now + 999999) / 1000000) : LongWait(deadline - now);
    if (soon) TellAt(deadline);
  }
  Waits waits;
  WaitOnAddress(&g_changes, &seen, sizeof seen, wait);
  if (soon) TellNoMore(deadline);
}
