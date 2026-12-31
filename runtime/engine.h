// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Runs Android's own x86-64 programs inside a Windows process.
//
// The code runs directly on the processor.  Only two things in it cannot work
// on Windows, and code pages are rewritten for them as they are mapped:
//   - "syscall" instructions, which would reach the Windows kernel: they jump
//     to our own implementation of the Linux calls;
//   - "%gs:" operands, since Windows keeps its own thread data there: they use
//     a base that is kept in a Windows thread slot.
// "%fs:" is free on Windows, but is cleared whenever a thread is switched out.
// Its operands are changed in the same way in Android's own libraries, and in code
// of Go, whose stacks are too small for a fault.  In the other code of apps the
// access faults, and the exception handler puts the base back.

#pragma once
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <stddef.h>
#include <stdint.h>
#include <windows.h>

#include <atomic>
#include <algorithm>
#include <map>
#include <memory>
#include <string>
#include <vector>

constexpr uint64_t kPage = 4096;
inline uint64_t PageDown(uint64_t v) { return v & ~(kPage - 1); }
inline uint64_t PageUp(uint64_t v) { return (v + kPage - 1) & ~(kPage - 1); }

// ---------------------------------------------------------------- log.cc
extern int g_verbose;  // ANDROID_RUN_VERBOSE: 1 what is missing, 2 every call
void Log(const char* format, ...) __attribute__((format(printf, 1, 2)));
[[noreturn]] void Die(const char* format, ...) __attribute__((format(printf, 1, 2)));
HANDLE LogHandle();  // where Log writes
void LogTo(HANDLE where);  // instead of our own stderr: that of a program is for the app that started it

class Lock {
 public:
  explicit Lock(SRWLOCK* lock) : lock_(lock) { AcquireSRWLockExclusive(lock); }
  ~Lock() { ReleaseSRWLockExclusive(lock_); }
  Lock(const Lock&) = delete;

 private:
  SRWLOCK* lock_;
};

// ---------------------------------------------------------------- thread.cc
struct Regs {
  uint64_t rax, rbx, rcx, rdx, rsi, rdi, rbp, rsp;
  uint64_t r8, r9, r10, r11, r12, r13, r14, r15;
  uint64_t rip, flags;
};

struct alignas(64) Thread {
  // enter.S knows the offsets of these.
  void* entry;          // 0
  uint64_t host_stack;  // 8
  uint64_t fs_base;     // 16
  uint64_t gs_base;     // 24
  Regs r;               // 32
  uint64_t full;        // 176: 1: restore rcx, r11 and the flags too; 2: and all of "wide"
  uint64_t wide_parts;  // 184: which parts of the registers "wide" has, or 0 if the processor cannot save them so
  alignas(16) uint8_t fx[512];  // 192
  alignas(64) uint8_t wide[2752];  // 704: all vector registers, from xsave, when a signal came amid Android code

  int tid;
  DWORD host;             // its number in Windows.  (The main thread has that of the process as its tid.)
  HANDLE event;           // wakes the thread from a wait
  uint64_t clear_tid;     // zeroed, with a futex wake, when the thread ends
  uint64_t signal_mask;
  uint32_t acts_as;       // 1 + the effective user of this thread, or 0: g_user
  int nice;               // -20 (before all others) to 19
  uint64_t pending;       // signals waiting for delivery
  uint8_t pending_info[64][128];
  uint64_t alt_stack, alt_size;
  int alt_flags;
  char name[16];
  struct Child* child;    // process.cc: the thread plays a process that it made
  struct Call {
    uint64_t number, words[4];
    int64_t result;
  } calls[40];            // the last system calls, for the report of a crash
  uint32_t call_count;
  Regs fault_at;          // the last error that the program met, for that report too
  int fault;              // its signal, or 0
  uint64_t fault_address;
  int place;              // kInGuest, kInEngine or kWaits, for StopOthers
  bool suspended;         // in sigsuspend: after the next handler, mask_after is the mask
  uint64_t interrupted;   // 1 + the number of a call that may go on after a handler with SA_RESTART, or 0
  uint64_t mask_after;
  uint32_t image;         // whose memory it works in: 0, or a number for each child of fork
  bool gone;              // its process has ended: it ends too, as soon as it comes in
};
enum { kInGuest, kInEngine, kWaits };
static_assert(offsetof(Thread, r) == 32 && offsetof(Thread, full) == 176 &&
              offsetof(Thread, wide_parts) == 184 && offsetof(Thread, fx) == 192 && offsetof(Thread, wide) == 704);

extern int g_pid;
void ThreadsInit();
Thread* CurrentThread();
Thread* NewThread(int tid);
uint64_t WideParts();  // signal.cc: for Thread::wide_parts
Thread* FindThread(int tid);
std::vector<int> ThreadIds();    // of all processes that live here
std::vector<int> ThreadsHere();  // of the one that asks
int64_t Priority(Thread* t, int which, int who, const int* wanted);  // getpriority, or setpriority if "wanted" is there
int64_t Clone(Thread* t, uint64_t flags, uint64_t stack, uint64_t parent_tid, uint64_t child_tid,
              uint64_t tls);
[[noreturn]] void ExitThisThread(Thread* t, int code = 0);
// A child of fork is a process that lives here too, with a thread and memory of its own.
int64_t ForkThread(Thread* t, int pid, struct Child* child, uint64_t stack, uint64_t child_tid);
void EndOthers(Thread* t);  // the other threads of its process
void Leave(Thread* t);      // it is not one of its threads any more
[[noreturn]] void GoAway(Thread* t);  // after that
[[noreturn]] void ExitAll(int code);
void SetGsBase(Thread* t, uint64_t base);
void SetFsBase(Thread* t, uint64_t base);
extern "C" [[noreturn]] void EnterGuest(Thread* t);

// While a process gets a child, or stands still, all its other threads do: those in Android
// code are suspended, and those in the engine stop when they come out of a wait or begin a
// system call, never with a lock of the engine.  False if they did not come to a stop.
bool StopOthers(Thread* t);
void LetOthersGo(Thread* t);
void ComesIn(Thread* t);  // from Android code; stays here while another one is alone, or the memory of another process is there
extern int g_wanted;      // how many threads wait for the memory of their process
void Rests();             // tells those that a thread waits now
// Signals come when a system call ends.  A thread that is in Android code, and may make none for long, is taken
// out of there: another thread, the messenger, does that.  So whoever sends a signal looks where the thread is after
// that, and the thread looks for signals after it says that it goes out: one of them sees the other.
void Interrupt(Thread* t);
inline bool Called(const Thread* t) { return __atomic_load_n(&t->pending, __ATOMIC_SEQ_CST) & ~t->signal_mask; }
inline void GoesOut(Thread* t) {
  __atomic_store_n(&t->place, kInGuest, __ATOMIC_SEQ_CST);
  if (Called(t)) Interrupt(t);
}
// Around every wait that can be long.  No lock may be held.
class Waits {
 public:
  Waits() : thread_(CurrentThread()) {
    if (thread_) __atomic_store_n(&thread_->place, kWaits, __ATOMIC_SEQ_CST);
    if (thread_ && __atomic_load_n(&g_wanted, __ATOMIC_SEQ_CST)) Rests();
  }
  ~Waits() {
    if (thread_) ComesIn(thread_);
  }
  Waits(const Waits&) = delete;

 private:
  Thread* thread_;
};
// The same for a wait with a lock, which is not held while this thread stands still.
void WaitChanged(CONDITION_VARIABLE* changed, SRWLOCK* lock);

// ---------------------------------------------------------------- memory.cc
enum { kProtRead = 1, kProtWrite = 2, kProtExec = 4 };
enum {
  kMapShared = 1,
  kMapPrivate = 2,
  kMapFixed = 0x10,
  kMapAnonymous = 0x20,
  kMap32Bit = 0x40,
  kMapNoReplace = 0x100000,
};
class File;
void MemoryInit();
int64_t Map(uint64_t hint, uint64_t size, int prot, int flags, File* file, uint64_t offset);
int64_t Unmap(uint64_t address, uint64_t size);
int64_t Protect(uint64_t address, uint64_t size, int prot);
int64_t Advise(uint64_t address, uint64_t size, int advice);
int64_t Remap(uint64_t old, uint64_t old_size, uint64_t new_size, int flags, uint64_t to);
void NameMemory(uint64_t address, uint64_t size, const std::string& name);
// Makes the page usable if the program may use it so.  access: kProt*.
bool HandleFault(uint64_t address, int access);
// Commits the whole mapping, since the kernel cannot do so by itself when it
// needs the stack to report an exception.
void CommitMapping(uint64_t address);
// Whether the program may use the range so, and makes it usable by Windows
// calls, which fail on memory that is not there yet.
bool Usable(uint64_t address, uint64_t size, int access);
bool IsGuest(uint64_t address);
bool IsProgram(uint64_t address);  // guest memory, but not code that the engine made there
bool IsMapped(uint64_t address, uint64_t size);  // all of it
int64_t SyncMemory(uint64_t address, uint64_t size, int flags);  // msync
void FlushViews(HANDLE file);  // what was changed in shared mappings of it goes to Windows' cache of the file
// For processes that take turns in the same memory, while no thread runs: keeps it as it is for
// that one (false if Windows cannot), and brings what was kept, once.
bool KeepMemory(uint32_t image);
void BringMemory(uint32_t image);
uint64_t PrivateKey(uint64_t address);             // for futexes: of this process only
void EndViews();  // of files, when the program ends
extern volatile bool g_ending;
std::string MemoryMaps();
uint64_t SharedKey(uint64_t address);              // for futexes that are not private
std::string Describe(uint64_t address);  // "libc.so+0x1234"
extern std::atomic<uint64_t> g_fs_cleared;  // how often an access failed because Windows had cleared fs  (thread.cc)
extern "C" uint8_t g_shake;                 // for tests: fs is cleared after every call of the system  (enter.S)
uint64_t ModuleOf(uint64_t address);     // the start of the file that is mapped there, or 0
// Memory for our own code within reach of a 32-bit jump.
uint8_t* AllocateNear(uint64_t place, uint64_t size);

template <typename T>
bool ReadGuest(uint64_t address, T* out) {
  if (!Usable(address, sizeof(T), kProtRead)) return false;
  memcpy(out, reinterpret_cast<void*>(address), sizeof(T));
  return true;
}
template <typename T>
bool WriteGuest(uint64_t address, const T& value) {
  if (!Usable(address, sizeof(T), kProtWrite)) return false;
  memcpy(reinterpret_cast<void*>(address), &value, sizeof(T));
  return true;
}
bool ReadString(uint64_t address, std::string* out);

// ---------------------------------------------------------------- system.cc
// What a file of /proc or /sys about the processor and the memory says; what is in such a folder.
bool HardwareText(const std::string& path, std::string* out);
bool HardwareFolder(const std::string& path, std::vector<std::string>* folders, std::vector<std::string>* files);

// ---------------------------------------------------------------- patch.cc
// Rewrites the instructions of [code, code + size), which is still writable.
struct CodeOf {
  bool fs = false;      // also those that use fs, which work without it, though more slowly
  bool gs = true;       // those that use gs
  bool method = false;  // it is one method that Android's compiler made, with its numbers after the code
  bool go = false;      // it is code of Go
};
// readable: for code that the program made itself, of which nobody says where instructions
// begin and what are numbers: from where on it can be read.
// (Of code that the program made: from where to where it can be read around it.)
void PatchCode(uint8_t* code, uint64_t size, CodeOf of = {}, const uint8_t* readable = nullptr, const uint8_t* end = nullptr);
extern bool g_uses_gs;  // the program has given a thread a base for gs
// The same for a part of a file that starts at `offset` there.  A small library
// has its names and its code in one part; its section list tells them apart.
void PatchFile(uint8_t* data, uint64_t size, const std::string& name, uint64_t offset);
void NoteElf(File* file, uint64_t offset);  // an ELF file starts here
// A thread has one gs.  Where ART is, it keeps its own thread there, and nobody else can use it.  All code of
// ART comes from files (it runs without its JIT), so what looks like gs in code that was made meanwhile is a number.
bool ArtHasGs();
void ForgetPatches(uint64_t start, uint64_t end, bool gone = false);  // gone: nothing of the code is there
// Which instructions were replaced by a trap, as they are now; and to have those of before in some places again.
using Patches = std::shared_ptr<const std::map<uint64_t, uint64_t>>;
Patches KeepPatches();
void BringPatches(const Patches& before, const std::vector<std::pair<uint64_t, uint64_t>>& places);  // places: in order
// The replacement for an instruction that was too short for a jump, or 0.
uint64_t FindStub(uint64_t address);
// If the instruction at `rip` is a changed stack probe, the address that the
// program expects to see for it; or else `address`.
uint64_t ProbeAddress(uint64_t rip, uint64_t address);

// Thread slots that are used by generated code: gs:[0x1480 + 8 * index].
enum { kSlotFsBase = 59, kSlotThread = 60, kSlotGsBase = 61, kSlotTemp1 = 62, kSlotTemp2 = 63 };
constexpr uint32_t SlotOffset(int slot) { return 0x1480 + 8 * slot; }

// ---------------------------------------------------------------- signal.cc
void SignalsInit();
void Crashed(Thread* t);  // ends the process if the thread has met an error
void ShowThreads();  // where each thread waits, for the log
int64_t SigAction(int signal, uint64_t action, uint64_t old);
int64_t SigReturn(Thread* t);
// Sends a signal to a thread of this process.  info: 128 bytes or null.
int64_t SendSignal(Thread* t, int signal, const void* info);
enum { kSigChld = 17 };
bool Ignores(const Thread* t, int signal);  // it would do nothing there, now or later
// Runs handlers of waiting signals.  Called when a system call is done.
void DeliverPending(Thread* t);
void EndsAfterError(Thread* t);  // for the log, if the program ends in its own handler of an error
int64_t SigSuspend(Thread* t, uint64_t mask);
int64_t SigTimedWait(Thread* t, uint64_t set, uint64_t info, uint64_t timeout);

// ---------------------------------------------------------------- timer.cc
int64_t TimerCall(int number, uint64_t a, uint64_t b, uint64_t c, uint64_t d);
// Until the event is set (null: there is none) or the deadline, whichever comes first; or earlier, so whoever calls looks
// again.  It ends in time and not when Windows looks at its clock the next time, which is up to 16 ms later: a short wait
// has an exact timer, and a long one ends before its time, and the rest of it is a short one.
constexpr uint64_t kShortWait = 100000000;  // ns
constexpr DWORD LongWait(uint64_t left) { return static_cast<DWORD>(std::min<uint64_t>((left - kShortWait / 2) / 1000000, 1000000)); }
void WaitUntil(HANDLE event, uint64_t deadline);

// ---------------------------------------------------------------- futex.cc
int64_t Futex(Thread* t, uint64_t address, int op, uint32_t value, uint64_t timeout,
              uint64_t address2, uint32_t value3);
int FutexWake(uint64_t address, int count, uint32_t bits);

// ---------------------------------------------------------------- file.cc
struct Stat {
  uint64_t dev, ino, nlink;
  uint32_t mode, uid, gid, pad;
  uint64_t rdev, size, blksize, blocks;
  uint64_t atime, atime_ns, mtime, mtime_ns, ctime, ctime_ns, unused[3];
};
static_assert(sizeof(Stat) == 144);

struct RemoteState;
class File {
 public:
  enum { kPlain, kSocket, kBinder };
  virtual int Sort() { return kPlain; }
  virtual RemoteState* Elsewhere() { return nullptr; }  // wire.cc: another process has it
  virtual uint64_t Moves() { return 0; }  // grows with news that Poll does not show
  File();
  virtual ~File();
  virtual HANDLE Handle() { return nullptr; }  // if Windows can map it
  virtual HANDLE Stream() { return nullptr; }  // for programs of Windows, as it is
  // offset -1: at the current position, which moves.
  virtual int64_t Read(void* data, uint64_t size, int64_t offset) = 0;
  virtual int64_t Write(const void* data, uint64_t size, int64_t offset) = 0;
  virtual int64_t Seek(int64_t offset, int whence);
  virtual int64_t GetStat(Stat* out) = 0;
  virtual int64_t Truncate(uint64_t size);
  virtual int64_t Sync();  // what was written goes to the disk itself
  virtual int64_t ReadDir(void* data, uint64_t size);
  virtual int64_t Ioctl(uint64_t request, uint64_t argument);
  virtual int Poll(int events) { return events & 5; }
  virtual int Terminal() { return -1; }  // the number of the /dev/pts/... that it is
  std::string path;  // as the program sees it
  int flags = 0;     // O_*
  int seals = 1;     // F_SEAL_*: what may not be done with a memfd any more
  int whole = 0;     // what flock gave
  bool locked = false;               // it asked for locks of the process
  std::unique_ptr<struct FileLocks> locks;  // of this open file
};
using FileRef = std::shared_ptr<File>;

// ---------------------------------------------------------------- wire.cc: what processes of an app ask each other
struct Packet {
  std::string bytes;
  std::vector<FileRef> files;
  size_t at = 0, file = 0;  // what was read of both
  bool good = true;         // false: more was read than there is
  void Put(const void* data, size_t size);
  template <typename T>
  void Put(const T& value) {
    Put(&value, sizeof value);
  }
  void PutText(const std::string& text);
  bool Get(void* data, size_t size);
  template <typename T>
  T Get() {
    T value;
    Get(&value, sizeof value);
    return value;
  }
  std::string GetText();
  FileRef GetFile();
};
struct RemoteState {
  DWORD host = 0;
  uint64_t id = 0;
  int sort = 0, mask = 0;
  uint64_t moves = 0, version = 0;
  int links = 0;
  bool gone = false;  // that process has ended
};
// An open file of another process, as long as this lives.
class RemoteLink {
 public:
  RemoteLink() = default;
  explicit RemoteLink(std::shared_ptr<RemoteState> state) : state_(std::move(state)) {}
  RemoteLink(RemoteLink&& other) noexcept;
  RemoteLink& operator=(RemoteLink&& other) noexcept;
  ~RemoteLink();
  RemoteState* get() const { return state_.get(); }
  RemoteState* operator->() const { return state_.get(); }
  int Mask() const;  // as from Poll
  uint64_t Moves() const;
  bool Gone() const;
  int64_t Ask(const Packet& question, Packet* answer);  // the result, or that it has gone
  int64_t AskItsSort(Packet& question, Packet* answer);  // for AnswerSocket or AnswerBinder there
  // Tries whenever one of these events is there.  gone: the result when that process has ended.
  template <typename F>
  int64_t Until(int events, bool wait, F attempt, int64_t gone, uint64_t deadline = UINT64_MAX);

 private:
  std::shared_ptr<RemoteState> state_;
};
bool WireServes();  // from now on this process answers
bool Served();      // this thread does it: it may not wait for anything
inline bool MayWait(const File& file) { return !(file.flags & 04000) && !Served(); }  // O_NONBLOCK
bool AskProcess(DWORD host, const Packet& question, Packet* answer);
FileRef AskForBinder(DWORD host, int pid);
// The open files, with their numbers, that a program gets from the one that starts it: what that one writes for it, and
// what the new one does with it.
std::string GiveFiles(DWORD host, const std::vector<std::pair<int, FileRef>>& files);
void TakeFiles(const std::string& all);
SECURITY_ATTRIBUTES* RightsOfFamily(PSID box);  // for what the processes of one app may open; box: theirs, or null
SECURITY_ATTRIBUTES* FamilyRights();            // the same, for this process
FileRef FromHandle(HANDLE handle);    // file.cc: a file of Windows
FileRef NewRemoteSocket(RemoteLink link);  // net.cc
int64_t AnswerSocket(File* file, Packet& question, Packet* answer);
FileRef NewRemoteBinder(RemoteLink link);  // binder.cc
FileRef NewBinderFor(int pid);
int64_t AnswerBinder(File* file, Packet& question, Packet* answer);

void FilesInit(const std::wstring& root);
bool CutsLeft();  // files that could not be cut yet, because they are mapped
void TryCuts();
int AddFile(FileRef file, bool close_on_exec, int lowest = 0);
FileRef GetFile(int fd);
int64_t CloseFile(int fd);
int64_t DupFile(int fd, int to, bool close_on_exec);  // to: exact number
int GetFdFlags(int fd);
void SetFdFlags(int fd, int flags);
std::vector<int> OpenFds();
int64_t OpenPath(int dir, const std::string& path, int flags, int mode, FileRef* out);
int64_t StatPath(int dir, const std::string& path, bool follow, Stat* out);
int64_t StatFile(File* file, Stat* out);  // of an open one
int64_t StatFsPath(const std::string& path, uint64_t out);
int64_t DiskOf(const std::string& path, uint64_t out);  // the same, of a whole path without links
int64_t ReadLink(int dir, const std::string& path, std::string* out);
int64_t MakeDir(int dir, const std::string& path);
int64_t MakeNode(int dir, const std::string& path, uint32_t mode);
int64_t MakeLink(const std::string& target, int dir, const std::string& name);  // a symbolic one
int64_t RemovePath(int dir, const std::string& path, bool directory);
int64_t RenamePath(int from_dir, const std::string& from, int to_dir, const std::string& to, uint32_t flags);
int64_t ChangeMode(int dir, const std::string& name, uint32_t mode);
int64_t AccessPath(int dir, const std::string& name, int wanted);  // R_OK, W_OK, X_OK
int64_t ChangeDir(const std::string& path);
// times: seconds and nanoseconds of the last use and the last change.
int64_t SetTimes(int dir, const std::string& name, bool follow, const int64_t* times);
std::string CurrentDir();
FileRef NewPipeEnd(FileRef* other);
// lock.cc: fcntl's F_*LK*, flock, and the end of a file that had any.
int64_t LockRange(File* file, int command, uint64_t argument);
int64_t LockWhole(File* file, int operation);
void EndLocks(File* file);
FileRef NewEventFd(uint64_t value, bool semaphore);
FileRef NewTimer(int clock);
int64_t SetTimer(File* timer, bool absolute, const uint64_t* wanted);  // {every, first} in nanoseconds
int64_t GetTimer(File* timer, uint64_t* left);
void* CopyFds(const struct Child* owner);  // the file table and the folder, for a child of this process
void DropFds(void* fds);
void CloseFds();  // all of the program itself, whose children go on
FileRef NewMemoryFile(const std::string& name);
// watch.cc: who hears what changes in a folder.
FileRef NewNotify();
int64_t AddWatch(File* notify, const std::string& path, uint32_t mask);
int64_t RemoveWatch(File* notify, int number);
void WriterCame(const std::string& path);  // this program opened the file to write, or closed it
void WriterLeft(const std::string& path);
void MoveBegins(const std::string& from, const std::string& to);
void MoveFailed(const std::string& from, const std::string& to);
void FolderLeaves(const std::string& path);  // Windows neither moves nor deletes a folder in which somebody listens
void FolderLeft(const std::string& path, const std::string& to);  // to: where it is now, or empty: it is deleted
int64_t WholePath(const std::string& name, bool follow, std::string* out);
std::string ProgramName(const std::wstring& name);  // of one in a folder of Windows
bool HiddenPath(const std::string& path);           // it belongs to another app
bool Interrupted();                                  // a signal has come for this thread
FileRef NewEpoll();
int64_t EpollControl(File* epoll, int operation, int fd, uint64_t event);
int64_t EpollWait(Thread* t, File* epoll, uint64_t events, int most, uint64_t deadline);
// Who waits for several files looks at each, and then sleeps until something
// has changed since `seen`, at any file or signal, or until the deadline.
uint32_t FileChanges();
void FileChanged();
void WaitForFileChange(uint32_t seen, uint64_t deadline);
// Exactly at this time it will be as if a file had changed, unless it is taken back.
void TellAt(uint64_t deadline);
void TellNoMore(uint64_t deadline);
int64_t StatSpecial(uint32_t mode, Stat* out);  // of something that is not a file of Windows
FileRef NewBinder(bool of_hardware);  // binder.cc
FileRef NewWindow();  // window.cc
FileRef NewShell();
FileRef NewClipboard();
// For an app in a box, outside of it: gives Windows what the app copied, which is still in the memory of its process.
int64_t CopyOutside(const std::vector<std::string>& words, HANDLE process, std::string* answer);
FileRef NewPicture();
FileRef NewGl();       // gl.cc: null if there is none
FileRef NewSound();    // sound.cc: null if there is no loudspeaker
FileRef NewMicrophone(const std::string& name);  // "16000-1": rate and channels; null if there is none
FileRef NewSpeech(bool list);  // speech.cc: the voices of Windows, or one that speaks
FileRef NewCamera(const std::string& name);  // camera.cc: "s" is their list, "s-there" whether there are any, "-0-640x480" the pictures of the first
// For an app in a box, on a connection to it: what "s" and "s-there" say, and the pictures of a camera until it has enough.
std::string CameraLines(const std::string& name);
void LendCamera(const std::string& name, HANDLE connection);
void LendMicrophone(const std::string& name, HANDLE connection);
bool HasGl();
void ShowGlCalls();                               // the last calls of all threads
unsigned long GlInside(int64_t* milliseconds, std::string* what);  // the thread of Windows that is in a call now, or 0
std::string GlCalled();                         // the one that this thread called last
std::string GlName(uint64_t address);             // the function of OpenGL ES that this may be in
// box.cc: each app in an AppContainer of Windows, and a process outside that helps it
// The process outside comes back only when the box has ended, with true and its exit code.
bool RunInBox(int count, wchar_t** words, DWORD* code);
bool OfBox(HWND window);  // whether it is a window of our box
bool Boxed();  // whether this process is inside
std::wstring NameOfPhone();              // of this Android folder, for Windows
PSID SidOfPhone();                       // what every box of it has
PSID SidOfApp(const std::string& app);   // its box
std::wstring NameOfBox(const std::string& app);  // for Windows; no other Android folder has it
bool ForgetBox(const std::string& app);  // it was removed
int ForgetBoxes();                       // all those of this Android folder; an exit code
// Inside: asks the process outside.  Its result; Windows' last error is set as it was there.
int64_t AskOutside(const std::vector<std::string>& words, std::string* answer = nullptr, HANDLE* handle = nullptr);
// The longest that is asked at once: an intent of Android's own limit, a mebibyte, as text (Extras.java).
constexpr uint32_t kMostAsked = 2 << 20;
// The same for what goes on for longer: the connection after the question, or INVALID_HANDLE_VALUE.
HANDLE CallOutside(const std::vector<std::string>& words);
bool ReadAll(HANDLE h, void* data, size_t size);
bool WriteAll(HANDLE h, const void* data, size_t size);
// Windows' functions for files, by the whole path there, also for files that only the process outside reaches.
struct HostEntry {
  std::wstring name;
  DWORD attributes;
};
HANDLE OpenHost(const std::wstring& place, DWORD access, DWORD share, DWORD how, DWORD flags);
DWORD HostAttributes(const std::wstring& place);
bool SetHostAttributes(const std::wstring& place, DWORD attributes);
bool DeleteHost(const std::wstring& place);
bool MakeHostFolder(const std::wstring& place);
bool RemoveHostFolder(const std::wstring& place);
bool MoveHost(const std::wstring& from, const std::wstring& to);
bool ListHost(const std::wstring& place, std::vector<HostEntry>* out);
struct HostSpace {
  uint64_t all, free, mine;  // in bytes; mine: what this person may still use
};
bool SpaceOfHost(const std::wstring& place, HostSpace* out);  // of its disk
std::wstring TemporaryFolder();  // with a backslash at its end
// The access lists of Windows, and files by their whole path there.
constexpr DWORD kChange = FILE_GENERIC_READ | FILE_GENERIC_EXECUTE | FILE_GENERIC_WRITE | DELETE | FILE_DELETE_CHILD;
DWORD SetAccess(const std::wstring& place, PACL list, bool alone);
bool GiveAccess(const std::wstring& place, PSID who, DWORD what, DWORD below, bool alone = false);
bool HasAccess(const std::wstring& place, PSID who);
bool RealPlace(const std::wstring& what, std::wstring* out);
bool MoveAs(const std::wstring& from, const std::wstring& to, DWORD more);
// shared.cc: outside, who may do what in the shared storage
void ServeShared(const std::string& app, PSID who);
bool ShareStorage(const std::wstring& place, PSID all);
// What a box asks about files (box.cc); 1, or 0 with Windows' last error.
int64_t SharedFile(const std::vector<std::string>& words, const std::wstring& place, const std::wstring& to, HANDLE* handle, std::string* answer);
bool SharedPlaces(const std::vector<std::string>& paths, std::vector<std::wstring>* out);  // false: one of them is no such file
void ShareAgreed(const std::vector<std::wstring>& places);  // the app may change these until it ends
bool SharedFolder(const std::string& path, std::wstring* out);  // below the storage; false: nobody can give it
std::string ShareFolder(const std::wstring& below);             // all that the app has now, a line for each
// shell.cc
void ShellServes(const std::string& app);         // outside: whom this process helps
bool ShellAsksWithoutBox(const std::string& app);  // whether the person opens it although Windows makes no box for it
void ShellTellsBlocked(const std::string& what);   // "webcam", "microphone" or "location": Windows' own switch keeps it from all programs
int64_t ShellAnswers(const std::vector<std::string>& words, std::string* answer);
bool Replace(const std::string& path, const std::string& text);  // the whole file, or it stays as it was; for processes outside of boxes
std::string TextOf(const std::string& path);
bool WindowsIsDark();
int64_t WindowsPanel(const std::vector<std::string>& words, std::string* answer);  // panel.cc: volume, brightness, Wi-Fi, Bluetooth
constexpr uint32_t kSettingsChanged = 0x8010;  // WM_APP + 16, to the windows of all apps

// ---------------------------------------------------------------- seal.cc: secrets that only this person's Windows opens
int64_t Seal(const std::vector<std::string>& words, std::string* answer);
int64_t SealFor(bool close, const std::string& owner, const std::string& from, std::string* to);

// ---------------------------------------------------------------- keeper.cc: the keys of apps, outside of their boxes
int64_t KeeperAnswers(const std::string& app, const std::string& asked, std::string* answer);

constexpr uint32_t kEndNow = 0x8011;  // the person stops this app in the settings
constexpr uintptr_t kNoticeChosen = 0x41574532;  // WM_COPYDATA between the windows of apps: two int32_t, the number of a notification and what
constexpr uintptr_t kNoticeAnswered = 0x41574533;  // the same, and then what the person wrote
struct _NOTIFYICONDATAW;
bool TrayIcon(DWORD what, struct _NOTIFYICONDATAW* data);  // Shell_NotifyIconW
bool MayUse(const std::string& what);              // whether the person gave the app the permission for "camera"
std::string WindowsAllows();                       // lines such as "camera=1"
// place.cc: where this computer is, as a line of words; EAGAIN while Windows looks for it.
int64_t WherePlace(std::string* answer);
bool PlaceIsOn();  // whether Windows tells it to programs
// who.cc: Windows Hello.
// certificates.cc
int64_t CertificateAsk(const std::string& app, HWND owner, const std::wstring& title, const std::wstring& words, const std::string& kinds,
                       const std::string& by, std::string* answer);
bool CertificateGiven(const std::string& app, uint64_t id, std::string* one, std::string* above);
bool CertificateSigns(const std::string& app, uint64_t id, const wchar_t* digest, bool pss, const std::string& what, std::string* out);
bool CertificateRaw(const std::string& app, uint64_t id, const std::string& block, std::string* out);

// proxy.cc
int64_t ProxyIs(const std::string& last, std::string* answer);  // waits until it is something else than the last time
int64_t ProxyFor(const std::string& script, const std::string& url, std::string* answer);
uint64_t ProxyHere(int port, const std::string& kind);          // a socket that is connected to a proxy on this computer
void ProxyHeard(const std::string& answer);                     // in a box: what the two above answered outside
bool ProxyIsHere(int port);
std::string WhoKnows();  // UserConsentVerifierAvailability, the parts of the body that Windows knows of the person, and WhoIds()
void WhoIds(uint64_t* lock, uint64_t* body);  // Android's numbers for them, or 0 if they are gone
bool WhoAllowed(uint64_t use, int kinds);     // kinds: 1 is the code, 2 is the body
void WhoUsed(uint64_t use);
bool WhoLately(int kinds, int64_t seconds);
int64_t WhoAsk(const std::string& app, const std::string& title, bool body, uint64_t use);  // shows its window; EBUSY: it is open already
std::string WhoSaid();   // UserConsentVerificationResult, or "-" while the person is asked
void WhoStop();
// media.cc: what plays, in the controls of Windows for it.  status: 0 nothing, 3 plays, 4 paused.  pressed() comes from any thread.
void MediaNow(HWND window, int status, int buttons, std::string title, std::string artist, std::string picture, void (*pressed)(void*, int), void* self);
bool MediaHears();  // the media keys of keyboards come that way now

// print.cc: the printers of Windows.
int64_t PrintAsks(const std::string& app, const std::vector<std::string>& words, std::string* answer);
// Brings an app to the front: its window, or the question that is open over it.
void ShellFront(HWND window);
// drop.cc: what the person drags in from other programs.
struct Dropped {
  int x = 0, y = 0;                  // in the window
  std::vector<std::wstring> places;  // files and folders, or
  std::wstring words;
};
std::vector<std::wstring> PlacesOf(HGLOBAL files);
constexpr UINT kDropped = WM_APP + 20;  // the window of the app hears that something was let go over it
void WatchDrops(HWND app);             // not in a box
bool TakeDropped(Dropped* out);        // once
HWND ShellShown();                                // the window of the app, also of one in a box
void ShellWindow(HWND window);                    // the window of this process
bool ShellAsked(const COPYDATASTRUCT* data);     // another process sent an intent
void ShellEnds();                                 // before the process ends
// What an app tells, as a message of Windows: the title, the text and its buttons.  False: Windows does not take it.
bool ShellTells(HWND window, int number, const std::vector<std::string>& words);
void ShellTellsNoMore(int number);
void ShellAnswered(const std::string& words);     // the app finds there what the person wrote
// message.cc: the same outside of a box.
constexpr char kAsksForWords = 1;                 // before the name of a button that wants an answer of the person
bool MessageShow(HWND window, const std::string& app, int number, const std::vector<std::string>& words);
void MessageGone(int number);
void MessagesEnd();                               // the process ends, and nobody would hear what is pressed
bool ForgetMessages(const std::wstring& box);     // it was removed
std::vector<std::wstring> MessageNames(const std::wstring& begin);  // the boxes that Windows knows messages of
void ShellCrashed();                              // tells the person
HWND WindowOfApp(const std::string& app, DWORD* process);  // null: it is not open
int64_t OpenAppWithoutWindow(const std::string& app, const char* why);  // why: "--booted", "--asked" (by another app) or nullptr

// wake.cc: apps that are closed, and want to work later.
void TellOfDoor(const std::string& app);  // it runs: others want to call it
bool IsKeyboard(const std::string& app);  // whether the person chose it to type with, in any app
bool FillsPasswords(const std::string& app);  // whether the person chose it to fill in passwords, in any app
std::string StoredValue(const std::string& table, const std::string& what);  // a setting of the phone (Store.java), or ""
bool ReadsNotices(const std::string& app);  // whether the person lets it read the notifications of others
int64_t PlanWakes();                     // reads what all of them want
int ForgetWakes();                       // an exit code
int Wake();                              // opens those whose time has come; an exit code
std::map<std::string, int64_t> ReadNumbers(const std::wstring& path);
bool WriteNumbers(const std::wstring& path, const std::map<std::string, int64_t>& all);
// phone.cc: the calls between apps, which a process outside of all boxes passes on
// Android's number for the user that an app is: one for each, and it stays.  Outside of boxes.  asks: the app that wants to know.
int64_t UserOfApp(const std::string& app, const std::string& asks);
int RunPhone();                                    // that process; an exit code
int64_t StartPhone();                           // shell.cc: starts it
std::string OpenPhone(const std::string& app);  // outside: it is there, and knows this app; the name of its pipe, or ""
int64_t NumberOfPhone(const std::string& app);  // in the first process of an app: what binder calls the list of apps
void SeeOnly(const std::string& app);            // from now on the private folders of other apps are not there
const std::string& OnlyApp();
const std::wstring& HostRoot();                  // the Android folder
void AddMount(const std::string& path, const std::wstring& place);  // a file or folder of Windows
std::vector<std::pair<std::string, std::wstring>> Mounts();         // all of them, and where they are
std::wstring PlaceOf(const std::string& path);   // where it is in Windows, as \\\\?\\...
// Who the program is: a number that programs look at.  Windows has other users and rights.
extern uint32_t g_user, g_saved_user, g_group;  // syscall.cc
uint32_t ActsAs(const Thread* t);               // the effective user, which every thread has for itself
// Extended attributes: small named values that a program keeps with a file.
int64_t SetAttribute(int dir, const std::string& path, bool follow, const std::string& name,
                     const std::string& value, int flags);
int64_t GetAttribute(int dir, const std::string& path, bool follow, const std::string& name,
                     std::string* value);
int64_t RemoveAttribute(int dir, const std::string& path, bool follow, const std::string& name);
// ---------------------------------------------------------------- family.cc
// The number of a process, its group, its session and signals to others.  `host` is its process of Windows.
void JoinFamily();
struct Relative {
  int pid, parent, group, session, terminal;
  bool stopped;
  std::string name;
};
std::vector<Relative> Relatives();  // the processes of this app that live, and this one
void SayName(const std::string& name);  // of this process, for the others
DWORD FirstProcess();  // of Windows, that runs the first one of our family; 0: it has ended
int NewProcess(int parent);  // a child is born; its number, or an error
void HandOver(int pid, DWORD host);  // from now on it runs there, or (0) has ended
void Reaped(int pid);
void KilledBy(int pid, int signal);
int WhatKilled(int pid);
int ParentOf(int pid);
int GroupOf(int pid);
int SessionOf(int pid);
int TerminalOf(int pid);  // the number of its /dev/pts/..., or -1
void SetTerminal(int session, int number);
int64_t SetGroup(int self, int pid, int group);
int64_t NewSession(int self);
bool OrphanedGroup(int group);  // nobody would let it go on again
int64_t SignalProcesses(int self, int target, int signal);  // target: as for kill
uint64_t TakeSignals(int pid, uint64_t which);
void NoteSignal(int pid, int signal);
void StandStill(Thread* t, int signal);  // until SIGCONT
enum { kStopped = 2, kGoesOn = 8 };
int News(int pid, int wanted, bool keep, int* signal);  // what wait has not told of it
HANDLE ProcessEvent(DWORD host);  // as long as somebody has it, the process counts as living
bool ProcessLives(DWORD host);
void WakeProcess(DWORD host);  // it looks at its signals and terminals

// ---------------------------------------------------------------- tty.cc
FileRef OpenTerminal(const std::string& path, int flags, int64_t* error);  // null and no error: it is something else
bool StatTerminal(const std::string& path, Stat* out, int64_t* error);
int ForegroundOf(int number);                // the group in front of it, or -1
void LeaveTerminals(DWORD host);            // that program has ended
void GiveTerminal(int number, DWORD host);  // an open end of it for a program that begins
FileRef TakeTerminal(int number);           // there
// ---------------------------------------------------------------- process.cc
int ProcessOf(const Thread* t);  // the number of the process that this thread belongs to, or plays
bool Plays(const Thread* t);     // a child of vfork: it is its parent again when that runs a program
void ChildrenGoOn(Thread* t);    // the program ends; returns when those that fork made have ended too
void* OwnActions(const Thread* t);  // of a child of fork: from CopyActions; otherwise null
void SignalsArrive();            // from other processes
Thread* WhoListens(Thread* t, int signal);  // who of its process gets that
int64_t StartChild(Thread* t, uint64_t stack, bool fork = false, uint64_t child_tid = 0);
void* CopyActions(const Thread* t);  // signal.cc: what its process does at each signal
void DropActions(void* copy);
int64_t EndChild(Thread* t, int code, int signal = 0);
int64_t Execute(Thread* t, const std::string& program, uint64_t words, uint64_t environment);
// Starts this program once more, with other words after `last` (and what is before it stays).
int64_t StartAnother(const std::string& last, const std::vector<std::string>& words);
int64_t WaitChild(Thread* t, int pid, uint64_t status, int options);
int64_t WaitId(Thread* t, int kind, int pid, uint64_t info, int options);
int64_t Kill(Thread* t, int pid, int signal);

void AddWindowsRoots();  // roots.cc
// The address of this computer on its way to the internet, as text.  Nothing is sent for it.  Lines with
// what else is known of that network follow: "via" a router, "dns" a server for names, "dhcp" the one that gave the address.  (net.cc)
bool OwnAddress(std::string* out);
// The system calls about sockets (net.cc).
int64_t SocketCall(int number, uint64_t a, uint64_t b, uint64_t c, uint64_t d, uint64_t e, uint64_t f);
extern std::vector<std::string> g_environment;  // that this program began with
extern std::string g_program;                    // its path
extern std::string g_command_line;  // for /proc/self/cmdline, with zero bytes
extern std::string g_program;
extern uint64_t g_stack_start, g_words_start, g_words_end;

// ---------------------------------------------------------------- syscall.cc
extern "C" void HandleSyscall(Thread* t);
extern "C" void SyscallEntry();
extern "C" LONG OnHostStack(Thread* t, EXCEPTION_POINTERS* e, LONG (*handle)(Thread*, EXCEPTION_POINTERS*));
extern "C" void LeaveGuest();  // where a thread goes on that was taken out of Android code: to Interrupted
void TakeOut(Thread* t, const CONTEXT& c);  // signal.cc: c is what it had there
uint64_t Nanoseconds(int clock);

enum {
  kEPERM = 1, kENOENT = 2, kESRCH = 3, kEINTR = 4, kEIO = 5, kENXIO = 6, kEBADF = 9, kEAGAIN = 11,
  kENOMEM = 12, kEACCES = 13, kEFAULT = 14, kEBUSY = 16, kEEXIST = 17, kEXDEV = 18, kENODEV = 19, kENOTDIR = 20, kEISDIR = 21,
  kEINVAL = 22, kENODATA = 61, kEOPNOTSUPP = 95, kEMFILE = 24, kENOTTY = 25, kENOSPC = 28, kESPIPE = 29, kEROFS = 30, kEPIPE = 32, kECONNREFUSED = 111,
  kERANGE = 34, kENAMETOOLONG = 36, kENOSYS = 38, kENOTEMPTY = 39, kELOOP = 40,
  kEAFNOSUPPORT = 97, kENOTSOCK = 88, kETIMEDOUT = 110, kENETUNREACH = 101,
};

template <typename F>
int64_t RemoteLink::Until(int events, bool wait, F attempt, int64_t gone, uint64_t deadline) {
  const Thread* t = CurrentThread();
  for (;;) {
    const uint32_t seen = FileChanges();
    if (Gone()) return gone;
    if (Mask() & (events | 0x18)) {
      const int64_t result = attempt();
      if (Gone()) return gone;
      if (result != -kEAGAIN) return result;
    }
    if (!wait || Nanoseconds(1) >= deadline) return -kEAGAIN;
    if (t && (t->pending & ~t->signal_mask)) return -kEINTR;
    WaitForFileChange(seen, deadline);
  }
}
