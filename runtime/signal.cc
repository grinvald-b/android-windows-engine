// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Linux signals, and Windows exceptions turned into them.

#include <immintrin.h>
#include <string.h>

#include <algorithm>
#include <map>
#include <set>

#include "engine.h"
#include "x86.h"

#include <psapi.h>
#include <tlhelp32.h>

namespace {

struct Action {
  uint64_t handler;  // 0: default, 1: ignore
  uint64_t flags;
  uint64_t restorer;
  uint64_t mask;
};
enum : uint64_t { kSaOnStack = 0x08000000, kSaRestart = 0x10000000, kSaNoDefer = 0x40000000, kSaResetHand = 0x80000000 };
enum { kSigIll = 4, kSigTrap = 5, kSigAbrt = 6, kSigBus = 7, kSigFpe = 8, kSigKill = 9, kSigSegv = 11,
       kSigStop = 19 };

SRWLOCK g_lock = SRWLOCK_INIT;
Action g_actions[65];
struct Actions {
  Action all[65];
};
// (A child of fork has its own.)
Action* ActionsOf(const Thread* t) {
  void* own = OwnActions(t);
  return own ? static_cast<Actions*>(own)->all : g_actions;
}

struct SignalContext {
  uint64_t r8, r9, r10, r11, r12, r13, r14, r15, rdi, rsi, rbp, rbx, rdx, rax, rcx, rsp, rip, flags;
  uint16_t cs, gs, fs, ss;
  uint64_t error, trap, old_mask, cr2, fpstate, reserved[8];
};
struct UserContext {
  uint64_t flags, link;
  uint64_t stack, stack_flags, stack_size;
  SignalContext m;
  uint64_t mask;
};
static_assert(sizeof(SignalContext) == 256 && sizeof(UserContext) == 304);
struct Frame {
  uint64_t restorer;
  UserContext context;
  uint8_t info[128];
};

uint64_t Bit(int signal) { return 1ull << (signal - 1); }

bool IgnoredByDefault(int signal) { return signal == 17 || signal == 18 || signal == 23 || signal == 28; }

// The name of the function there, from the list that a library has for others.
std::string Symbol(uint64_t address) {
  const uint64_t base = ModuleOf(address);
  uint8_t header[64];
  if (base == 0 || !ReadGuest(base, &header) || memcmp(header, "\177ELF\2", 5) != 0) return "";
  uint64_t parts, names = 0, symbols = 0, hash = 0, names_size = 0;
  uint16_t count;
  memcpy(&parts, header + 32, 8);
  memcpy(&count, header + 56, 2);
  for (int i = 0; i < count && i < 32; i++) {
    uint64_t part[7];
    if (!ReadGuest(base + parts + 56 * i, &part)) return "";
    if (static_cast<uint32_t>(part[0]) != 2) continue;  // PT_DYNAMIC
    for (uint64_t at = base + part[2];; at += 16) {
      uint64_t entry[2];
      if (!ReadGuest(at, &entry) || entry[0] == 0) break;
      if (entry[0] == 5) names = base + entry[1];
      if (entry[0] == 6) symbols = base + entry[1];
      if (entry[0] == 10) names_size = entry[1];
      if (entry[0] == 0x6ffffef5) hash = base + entry[1];
    }
  }
  uint32_t table[4];  // buckets, first symbol, words of the filter, shift
  if (!names || !symbols || !hash || !ReadGuest(hash, &table)) return "";
  const uint64_t buckets = hash + 16 + 8ull * table[2], chains = buckets + 4ull * table[0];
  if (!Usable(buckets, 4ull * table[0], kProtRead)) return "";
  uint32_t last = 0;
  for (uint32_t i = 0; i < table[0]; i++) last = std::max(last, reinterpret_cast<uint32_t*>(buckets)[i]);
  if (last < table[1]) return "";
  for (uint32_t link = 0; !(link & 1); last++) {
    if (!ReadGuest(chains + 4ull * (last - table[1]), &link)) return "";
  }
  struct Entry {
    uint32_t name;
    uint8_t info, other;
    uint16_t section;
    uint64_t value, size;
  };
  if (!Usable(symbols, 24ull * last, kProtRead) || !Usable(names, names_size, kProtRead)) return "";
  const Entry* all = reinterpret_cast<const Entry*>(symbols);
  const Entry* best = nullptr;
  for (uint32_t i = table[1]; i < last; i++) {
    if ((all[i].info & 15) != 2 || all[i].value > address - base) continue;
    if (!best || all[i].value > best->value) best = all + i;
  }
  if (!best || best->name >= names_size) return "";
  char text[200];
  const uint64_t inside = address - base - best->value;
  snprintf(text, sizeof text, " %s%.150s+%llx", inside < best->size ? "" : "after ",
           reinterpret_cast<const char*>(names + best->name), inside);
  return text;
}

void Stack(const Regs& r, int most) {
  for (int i = 0, shown = 0; i < 1024 && shown < most; i++) {
    uint64_t value;
    if (!ReadGuest(r.rsp + 8 * i, &value)) break;
    const std::string where = Describe(value);
    if (where.find("(x)") == std::string::npos) continue;
    Log("  stack+%x: %s%s", 8 * i, where.c_str(), Symbol(value).c_str());
    shown++;
  }
}

// Where a program for ARM64 is.  Its translated code keeps the state of that processor in memory, and the place of it
// in rbp (CPUState of native_bridge_support: 31 registers, sp at 264, the address of the instruction at 784).
// The registers there can be behind by a few instructions; the chain of frames is what the program itself wrote.
void TranslatedStack(uint64_t rip, uint64_t state) {
  uint64_t x[34], at;
  if (Describe(rip).compare(0, 10, "memfd:exec") != 0 || !ReadGuest(state, &x) || !ReadGuest(state + 784, &at)) return;
  if (Describe(at) == "?" || Describe(x[33]) == "?") return;
  Log("  ARM64: %s%s", Describe(at).c_str(), Symbol(at).c_str());
  Log("  called by %s%s", Describe(x[30]).c_str(), Symbol(x[30]).c_str());
  uint64_t frame[2] = {x[29], 0};
  for (int i = 0; i < 24; i++) {
    const uint64_t here = frame[0];
    if (here == 0 || here % 8 != 0 || !ReadGuest(here, &frame)) break;
    Log("  frame %d: %s%s", i, Describe(frame[1]).c_str(), Symbol(frame[1]).c_str());
    if (frame[0] <= here) break;  // (the stack grows down, so who called is above)
  }
}

void Dump(Thread* t, int signal, uint64_t address) {
  const Regs& r = t->r;
  Log("thread %d (%s), signal %d, address %llx", t->tid, t->name, signal, address);
  Log("rip %llx %s%s", r.rip, Describe(r.rip).c_str(), Symbol(r.rip).c_str());
  Log("rax %llx rbx %llx rcx %llx rdx %llx rsi %llx rdi %llx rbp %llx rsp %llx", r.rax, r.rbx,
      r.rcx, r.rdx, r.rsi, r.rdi, r.rbp, r.rsp);
  Log("r8 %llx r9 %llx r10 %llx r11 %llx r12 %llx r13 %llx r14 %llx r15 %llx fs %llx gs %llx", r.r8,
      r.r9, r.r10, r.r11, r.r12, r.r13, r.r14, r.r15, t->fs_base, t->gs_base);
  uint8_t code[16];
  if (ReadGuest(r.rip, &code)) {
    char text[64];
    for (int i = 0; i < 16; i++) snprintf(text + 3 * i, 4, "%02x ", code[i]);
    Log("code %s", text);
  }
  for (uint32_t i = t->call_count < 40 ? 0 : t->call_count - 40; i < t->call_count; i++) {
    const Thread::Call& c = t->calls[i % 40];
    Log("  call %lld(%llx, %llx, %llx, %llx) = %lld", c.number, c.words[0], c.words[1], c.words[2], c.words[3], c.result);
  }
  TranslatedStack(r.rip, r.rbp);
  Stack(r, 40);
}

[[noreturn]] void Fatal(Thread* t, int signal, uint64_t address) {
  if (t->fault != 0) {  // Android's handler has run since; what happened is of more use
    if (t->r.rip != t->fault_at.rip) {
      Log("thread %d (%s): signal %d, address %llx, at %s%s, while it dealt with this:", t->tid, t->name, signal, address,
          Describe(t->r.rip).c_str(), Symbol(t->r.rip).c_str());
      Log("rax %llx rbx %llx rcx %llx rdx %llx rsi %llx rdi %llx rsp %llx, its other stack %llx+%llx", t->r.rax, t->r.rbx, t->r.rcx,
          t->r.rdx, t->r.rsi, t->r.rdi, t->r.rsp, t->alt_stack, t->alt_size);
    }
    t->r = t->fault_at;
    signal = t->fault;
    address = t->fault_address;
  }
  Dump(t, signal, address);
  ShellCrashed();
  KilledBy(g_pid, signal);
  ExitAll(128 + signal);
}

// Those with which a program does not say that something is wrong with it.
bool OnlyEnds(int signal) {
  return !((signal >= kSigIll && signal <= kSigFpe) || signal == kSigSegv || signal == 24 || signal == 25 || signal == 31);
}

// What most signals do that no handler is for.
void EndBy(Thread* t, int signal, uint64_t address) {
  if (t->child) {  // After vfork the thread is the parent again.
    if (!Plays(t) && !OnlyEnds(signal)) Dump(t, signal, address);
    t->r.rax = EndChild(t, 0, signal);
    t->full = 1;
    return;
  }
  if (t->fault != 0 || !OnlyEnds(signal)) Fatal(t, signal, address);
  Log("signal %d ended it", signal);
  KilledBy(g_pid, signal);
  ExitAll(128 + signal);
}

void FromContext(const CONTEXT* c, Thread* t) {
  Regs& r = t->r;
  r = {c->Rax, c->Rbx, c->Rcx, c->Rdx, c->Rsi, c->Rdi, c->Rbp, c->Rsp, c->R8,  c->R9,
       c->R10, c->R11, c->R12, c->R13, c->R14, c->R15, c->Rip, c->EFlags};
  memcpy(t->fx, &c->FltSave, 512);
}

struct Told {
  uint32_t a, b, c, d;
};
Told Processor(uint32_t about, uint32_t part) {
  Told t;
  __asm__("cpuid" : "=a"(t.a), "=b"(t.b), "=c"(t.c), "=d"(t.d) : "a"(about), "c"(part));
  return t;
}

// How much xsave writes for these parts.
size_t WideSize(uint64_t parts) {
  size_t size = 576;
  for (int i = 2; i < 8; i++) {
    const Told one = Processor(13, i);
    if (parts & 1u << i) size = std::max<size_t>(size, one.b + one.a);
  }
  return size;
}

// All vector registers as Windows found them when the error came, in the form of xsave.
void WideFromContext(CONTEXT* c, Thread* t) {
  DWORD64 there = 0;
  if (t->wide_parts == 0 || (c->ContextFlags & CONTEXT_XSTATE) != CONTEXT_XSTATE || !GetXStateFeaturesMask(c, &there)) return;
  const uint64_t parts = (there & t->wide_parts) | 3;
  memcpy(t->wide, &c->FltSave, 512);
  memset(t->wide + 512, 0, 64);
  memcpy(t->wide + 512, &parts, 8);
  for (int i = 2; i < 8; i++) {
    if (!(parts & 1u << i)) continue;
    const Told one = Processor(13, i);
    DWORD size = 0;
    const void* from = LocateXStateFeature(c, i, &size);
    if (from == nullptr || size < one.a) return;
    memcpy(t->wide + one.b, from, one.a);
  }
  t->full = 2;
}

// The end of the floating-point part of a frame says that all vector registers follow, as Linux does it.
struct WideNote {
  uint32_t first, whole;  // kWideFirst, and the size with the word kWideLast after it
  uint64_t parts;
  uint32_t size;
};
constexpr uint32_t kWideFirst = 0x46505853, kWideLast = 0x46505845;
constexpr int kWideNoteAt = 464;

}  // namespace

// Those that xsave keeps: x87, SSE, AVX and AVX-512.  Where they are in it depends on the processor.
uint64_t WideParts() {
  static const uint64_t parts = [] {
    if (!(Processor(1, 0).c & 1u << 27)) return uint64_t{0};  // (Windows does not use it)
    uint32_t low, high;
    __asm__("xgetbv" : "=a"(low), "=d"(high) : "c"(0));
    static_cast<void>(high);
    const uint64_t on = low & 0xE7;
    return WideSize(on) <= sizeof(Thread::wide) ? on : on & 7;
  }();
  return parts;
}

void TakeOut(Thread* t, const CONTEXT& c) {
  FromContext(&c, t);
  t->interrupted = 0;
  t->full = t->wide_parts ? 2 : 1;
}

// It was taken out of Android code, because of a signal.
extern "C" void Interrupted(Thread* t) {
  ComesIn(t);
  DeliverPending(t);
  GoesOut(t);
}

namespace {

// Changes the registers so that the thread runs the handler.
void Deliver(Thread* t, int signal, const uint8_t* info, uint64_t trap, uint64_t error,
             uint64_t address, bool forced) {
  Action a;
  {
    Lock lock(&g_lock);
    Action* all = ActionsOf(t);
    a = all[signal];
    if (a.flags & kSaResetHand) all[signal].handler = 0;
  }
  if (signal == kSigKill && t->fault == 0) {  // Process.killProcess(Process.myPid()), with which many games end
    if (!t->child) Log("the app ended itself");
    EndBy(t, signal, address);
    return;
  }
  if (g_verbose) Dump(t, signal, address);
  if (forced && (a.handler == 1 || (t->signal_mask & Bit(signal)))) a.handler = 0;
  if (a.handler == 1 || (a.handler == 0 && IgnoredByDefault(signal))) return;
  if (a.handler == 0) {
    if (signal >= kSigStop && signal <= 22) StandStill(t, signal);
    else EndBy(t, signal, address);
    return;
  }
  if (forced || signal == kSigAbrt) {
    t->fault_at = t->r;
    t->fault = signal;
    t->fault_address = address;
  }

  const uint64_t after = t->suspended ? t->mask_after : t->signal_mask;
  t->suspended = false;

  uint64_t sp = t->r.rsp - 128;  // below the red zone
  const bool on_alt = sp >= t->alt_stack && sp < t->alt_stack + t->alt_size;
  if ((a.flags & kSaOnStack) && t->alt_flags == 0 && !on_alt) sp = t->alt_stack + t->alt_size;
  const bool wide = t->full == 2;
  static const size_t wide_size = WideSize(WideParts());
  const uint64_t fp = (sp - (wide ? wide_size + 4 : 512)) & ~63ull;
  const uint64_t frame_at = ((fp - sizeof(Frame)) & ~15ull) - 8;
  if (!Usable(frame_at, sp - frame_at, kProtWrite)) {
    Log("no room for the handler of signal %d at %llx, its other stack %llx+%llx", signal, frame_at, t->alt_stack, t->alt_size);
    Fatal(t, signal, address);
  }
  CommitMapping(frame_at);
  Frame f = {};
  if (wide) {
    const WideNote note = {kWideFirst, static_cast<uint32_t>(wide_size + 4), t->wide_parts, static_cast<uint32_t>(wide_size)};
    memcpy(t->wide + kWideNoteAt, &note, sizeof note);
    memcpy(reinterpret_cast<void*>(fp), t->wide, wide_size);
    memcpy(reinterpret_cast<void*>(fp + wide_size), &kWideLast, 4);
    f.context.flags = 1;  // UC_FP_XSTATE
  } else {
    memcpy(reinterpret_cast<void*>(fp), t->fx, 512);
  }
  f.restorer = a.restorer;
  f.context.stack = t->alt_stack;
  f.context.stack_flags = t->alt_flags;
  f.context.stack_size = t->alt_size;
  SignalContext& m = f.context.m;
  const Regs& r = t->r;
  m = {r.r8, r.r9, r.r10, r.r11, r.r12, r.r13, r.r14, r.r15, r.rdi, r.rsi, r.rbp, r.rbx,
       r.rdx, r.rax, r.rcx, r.rsp, r.rip, r.flags, 0x33, 0, 0, 0x2B, error, trap,
       after, address, fp, {}};
  // The first handler decides for the call that was interrupted; what comes on top of it interrupts only a handler.
  if (t->interrupted != 0 && (a.flags & kSaRestart)) f.context.m.reserved[7] = t->interrupted;
  t->interrupted = 0;
  f.context.mask = after;
  memcpy(f.info, info, 128);
  memcpy(reinterpret_cast<void*>(frame_at), &f, sizeof f);
  t->signal_mask |= a.mask;
  if (!(a.flags & kSaNoDefer)) t->signal_mask |= Bit(signal);
  t->signal_mask &= ~(Bit(kSigKill) | Bit(kSigStop));
  t->r.rdi = signal;
  t->r.rsi = frame_at + offsetof(Frame, info);
  t->r.rdx = frame_at + offsetof(Frame, context);
  t->r.rax = 0;
  t->r.rsp = frame_at;
  t->r.rip = a.handler;
  t->r.flags &= ~0x400ull;
  t->full = 1;
}

void ToContext(const Thread* t, CONTEXT* c) {
  const Regs& r = t->r;
  c->Rax = r.rax; c->Rbx = r.rbx; c->Rcx = r.rcx; c->Rdx = r.rdx;
  c->Rsi = r.rsi; c->Rdi = r.rdi; c->Rbp = r.rbp; c->Rsp = r.rsp;
  c->R8 = r.r8; c->R9 = r.r9; c->R10 = r.r10; c->R11 = r.r11;
  c->R12 = r.r12; c->R13 = r.r13; c->R14 = r.r14; c->R15 = r.r15;
  c->Rip = r.rip;
  c->EFlags = static_cast<DWORD>(r.flags);
}

constexpr int kFromKernel = 0x80;  // SI_KERNEL

// The thread is in the engine while it looks at an error of Android code.
struct Inside {
  Thread* thread;
  Inside(Thread* t) : thread(t && __atomic_load_n(&t->place, __ATOMIC_SEQ_CST) == kInGuest ? t : nullptr) {
    if (thread) ComesIn(thread);
  }
  ~Inside() {
    if (thread) GoesOut(thread);
  }
};

// The messenger may take a thread out (Fetch) when its code has just met an error of which Windows has not told yet.
// The error comes then with the place where the thread goes on, and what the thread had is in t->r already.
// The instruction did nothing: it runs again after the handler, and meets its error as any other does.  Only a
// breakpoint is over by then, so its signal joins those that wait.
bool WasTakenOut(Thread* t, const EXCEPTION_RECORD* x, CONTEXT* c) {
  const uint64_t leave = reinterpret_cast<uint64_t>(LeaveGuest);
  const bool breakpoint = x->ExceptionCode == EXCEPTION_BREAKPOINT;  // (Windows tells of it one byte before)
  if (t == nullptr || (c->Rip != leave && !(breakpoint && c->Rip + 1 == leave))) return false;
  c->Rip = leave;
  if (breakpoint) {
    uint8_t info[128] = {};
    memcpy(info + 8, &kFromKernel, 4);
    SendSignal(t, kSigTrap, info);
  }
  return true;
}

// Whether the instruction there uses fs.
bool UsesFs(uint64_t rip) {
  const uint8_t* at = reinterpret_cast<const uint8_t*>(rip);
  while (*at == 0x66 || *at == 0xf2 || *at == 0xf3) at++;
  return *at == 0x64;
}

LONG Handle(Thread* t, EXCEPTION_POINTERS* e) {
  const EXCEPTION_RECORD* x = e->ExceptionRecord;
  CONTEXT* c = e->ContextRecord;
  if (WasTakenOut(t, x, c)) return EXCEPTION_CONTINUE_EXECUTION;
  Inside inside(t);
  // (Or Windows had told of it, and the thread stayed: GoesOut calls the messenger again.)
  if (inside.thread != nullptr && IsProgram(c->Rip)) t->full = 0;
  if (t == nullptr && x->ExceptionCode == EXCEPTION_ACCESS_VIOLATION) {
    // A thread of the graphics driver may be the first to use memory of the program.
    const uint64_t kind = x->ExceptionInformation[0];
    const uint64_t address = x->ExceptionInformation[1];
    if (kind < 2 && IsGuest(address) && HandleFault(address, kind ? kProtWrite : kProtRead)) return EXCEPTION_CONTINUE_EXECUTION;
  }
  if (t == nullptr || (x->ExceptionCode >> 30) != 3) {
    if (t == nullptr || x->ExceptionCode != EXCEPTION_BREAKPOINT) return EXCEPTION_CONTINUE_SEARCH;
  }
  int signal = 0, code = 0;
  uint64_t address = c->Rip, trap = 0, error = 0;
  switch (x->ExceptionCode) {
    case EXCEPTION_ACCESS_VIOLATION: {
      address = x->ExceptionInformation[1];
      const uint64_t kind = x->ExceptionInformation[0];
      const int access = kind == 1 ? kProtWrite : kind == 8 ? kProtExec : kProtRead;
      if (_readfsbase_u64() != t->fs_base) {
        // Windows cleared it.  Our own code never uses it.
        _writefsbase_u64(t->fs_base);
        if (kind != 8 && IsGuest(c->Rip)) {
          if (g_shake && UsesFs(c->Rip)) {
            const uint64_t now = ++g_fs_cleared;
            if ((now & (now - 1)) == 0) Log("fs was cleared, and missed %llu times, now at %s", now, Describe(c->Rip).c_str());
          }
          return EXCEPTION_CONTINUE_EXECUTION;
        }
      }
      if (HandleFault(address, access)) return EXCEPTION_CONTINUE_EXECUTION;
      if (kind == 0) address = ProbeAddress(c->Rip, address);
      signal = kSigSegv;
      code = IsGuest(address) ? 2 : 1;  // SEGV_ACCERR, SEGV_MAPERR
      trap = 14;
      error = 4 | (kind == 1 ? 2 : 0) | (kind == 8 ? 16 : 0) | (code == 2 ? 1 : 0);
      break;
    }
    case EXCEPTION_ILLEGAL_INSTRUCTION:
    case EXCEPTION_PRIV_INSTRUCTION:
      if (uint64_t stub = FindStub(c->Rip)) {
        c->Rip = stub;
        return EXCEPTION_CONTINUE_EXECUTION;
      }
      signal = x->ExceptionCode == EXCEPTION_ILLEGAL_INSTRUCTION ? kSigIll : kSigSegv;
      code = 1;
      trap = 6;
      break;
    case EXCEPTION_BREAKPOINT:
      c->Rip++;  // (Linux tells where the program goes on)
      signal = kSigTrap;
      code = kFromKernel;
      address = 0;
      trap = 3;
      break;
    case EXCEPTION_INT_DIVIDE_BY_ZERO:
    case EXCEPTION_INT_OVERFLOW:
      signal = kSigFpe;
      code = 1;
      break;
    case EXCEPTION_DATATYPE_MISALIGNMENT:
    case EXCEPTION_IN_PAGE_ERROR:
      signal = kSigBus;
      code = 1;
      break;
    default:
      return EXCEPTION_CONTINUE_SEARCH;
  }
  if (!IsGuest(c->Rip) && !(signal == kSigSegv && address == c->Rip)) {
    HMODULE self = GetModuleHandleW(nullptr), there = nullptr;
    // Libraries of Windows may expect a fault, and handle it.
    if (HasGl() && GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                                      reinterpret_cast<const wchar_t*>(c->Rip), &there) && there != self) {
      if (g_verbose) Log("error %lx in a library of Windows at %llx, address %llx", x->ExceptionCode, c->Rip, address);
      return EXCEPTION_CONTINUE_SEARCH;
    }
    Log("error %lx in the engine at exe+%llx, address %llx, registers rcx %llx rdx %llx rsp %llx",
        x->ExceptionCode, c->Rip - reinterpret_cast<uint64_t>(self), address, c->Rcx, c->Rdx, c->Rsp);
    FromContext(c, t);
    Fatal(t, signal, address);
  }
  FromContext(c, t);
  uint8_t info[128] = {};
  memcpy(info, &signal, 4);
  memcpy(info + 8, &code, 4);
  memcpy(info + 16, &address, 8);
  t->full = 1;
  WideFromContext(c, t);
  Deliver(t, signal, info, trap, error, address, true);
  t->full = 0;
  ToContext(t, c);
  return EXCEPTION_CONTINUE_EXECUTION;
}

LONG CALLBACK OnException(EXCEPTION_POINTERS* e) {
  if (g_ending) Sleep(INFINITE);
  Thread* t = CurrentThread();
  const NT_TIB* own = reinterpret_cast<const NT_TIB*>(NtCurrentTeb());
  const uint64_t at = reinterpret_cast<uint64_t>(&own);
  const bool on_own = at >= reinterpret_cast<uint64_t>(own->StackLimit) && at < reinterpret_cast<uint64_t>(own->StackBase);
  return t == nullptr || on_own ? Handle(t, e) : OnHostStack(t, e, Handle);
}

}  // namespace

// Nobody handled it: a fault in a library of Windows, such as the driver of the graphics card.
LONG WINAPI Unhandled(EXCEPTION_POINTERS* e) {
  const EXCEPTION_RECORD* x = e->ExceptionRecord;
  Log("error %lx outside the program, thread %lu, address %llx", x->ExceptionCode, GetCurrentThreadId(),
      x->NumberParameters > 1 ? x->ExceptionInformation[1] : 0);
  CONTEXT c = *e->ContextRecord;
  uint8_t code[16] = {};
  SIZE_T had = 0;
  std::string bytes;
  ReadProcessMemory(GetCurrentProcess(), reinterpret_cast<void*>(c.Rip), code, sizeof code, &had);
  for (size_t i = 0; i < had; i++) {
    char two[4];
    snprintf(two, sizeof two, " %02x", code[i]);
    bytes += two;
  }
  Log("  in %s, code%s", GlCalled().c_str(), bytes.c_str());
  Log("  rax %llx rbx %llx rcx %llx rdx %llx rsi %llx rdi %llx rbp %llx rsp %llx", c.Rax, c.Rbx, c.Rcx, c.Rdx, c.Rsi,
      c.Rdi, c.Rbp, c.Rsp);
  Log("  r8 %llx r9 %llx r10 %llx r11 %llx r12 %llx r13 %llx r14 %llx r15 %llx", c.R8, c.R9, c.R10, c.R11, c.R12, c.R13,
      c.R14, c.R15);
  for (int i = 0; i < 32 && c.Rip != 0; i++) {
    HMODULE module = nullptr;
    wchar_t name[MAX_PATH] = L"?";
    if (GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                           reinterpret_cast<const wchar_t*>(c.Rip), &module)) {
      GetModuleFileNameW(module, name, MAX_PATH);
    }
    const wchar_t* last = wcsrchr(name, L'\\');
    Log("  %ls+%llx %s", last ? last + 1 : name, c.Rip - reinterpret_cast<uint64_t>(module), GlName(c.Rip).c_str());
    DWORD64 base, frame;
    void* data;
    if (RUNTIME_FUNCTION* f = RtlLookupFunctionEntry(c.Rip, &base, nullptr)) {
      RtlVirtualUnwind(UNW_FLAG_NHANDLER, base, c.Rip, f, &c, &data, &frame, nullptr);
    } else {
      uint64_t back = 0;
      if (!ReadProcessMemory(GetCurrentProcess(), reinterpret_cast<void*>(c.Rsp), &back, 8, nullptr)) break;
      c.Rip = back;
      c.Rsp += 8;
    }
  }
  if (!GlCalled().empty()) ShowGlCalls();
  ShellCrashed();
  ExitAll(128 + kSigSegv);
  return EXCEPTION_EXECUTE_HANDLER;
}

extern "C" EXCEPTION_DISPOSITION GateFault(EXCEPTION_RECORD* x, void*, CONTEXT* c, void*) {
  if (x->ExceptionFlags & 6) return ExceptionContinueSearch;  // the stack is being left
  if ((x->ExceptionCode >> 30) != 3) return ExceptionContinueExecution;  // a word for a debugger
  EXCEPTION_POINTERS e = {x, c};
  Unhandled(&e);
  return ExceptionContinueSearch;
}

// The thread starts Android's program that describes crashes.  Here the engine does that.
void Crashed(Thread* t) {
  if (t->fault != 0) Fatal(t, t->fault, t->fault_address);
}

// A place in the code of a library of Windows, by the function before it that has a name.  This must not wait for the
// lock that Windows holds while threads end and libraries come: one that waits for it may be what the report is about.
std::string HostPlace(uint64_t address) {
  MEMORY_BASIC_INFORMATION m;
  if (!VirtualQuery(reinterpret_cast<void*>(address), &m, sizeof m) || m.State != MEM_COMMIT || m.Type != MEM_IMAGE ||
      (m.Protect & 0xF0) == 0) {
    return "";
  }
  wchar_t name[MAX_PATH] = L"";
  K32GetMappedFileNameW(GetCurrentProcess(), m.AllocationBase, name, MAX_PATH);
  const wchar_t* file = wcsrchr(name, L'\\');
  const uint8_t* base = static_cast<const uint8_t*>(m.AllocationBase);
  const uint32_t place = static_cast<uint32_t>(address - reinterpret_cast<uint64_t>(base));
  const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS64*>(base + reinterpret_cast<const IMAGE_DOS_HEADER*>(base)->e_lfanew);
  const IMAGE_DATA_DIRECTORY& all = nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_EXPORT];
  uint32_t best = 0;
  const char* of = "";
  if (all.VirtualAddress != 0) {
    const auto* table = reinterpret_cast<const IMAGE_EXPORT_DIRECTORY*>(base + all.VirtualAddress);
    const auto* functions = reinterpret_cast<const uint32_t*>(base + table->AddressOfFunctions);
    const auto* names = reinterpret_cast<const uint32_t*>(base + table->AddressOfNames);
    const auto* numbers = reinterpret_cast<const uint16_t*>(base + table->AddressOfNameOrdinals);
    for (uint32_t i = 0; i < table->NumberOfNames; i++) {
      const uint32_t at = functions[numbers[i]];
      if (at > place || at < best) continue;
      best = at;
      of = reinterpret_cast<const char*>(base + names[i]);
    }
  }
  char text[400];
  snprintf(text, sizeof text, "%ls+%x (%s+%x)", file ? file + 1 : L"?", place, of, place - best);
  return text;
}

// Threads that Windows, its libraries or the engine started, those that are ending, and the one in a call of OpenGL.
void ShowHostThreads(DWORD inside) {
  std::set<DWORD> known;
  for (int tid : ThreadIds()) {
    if (const Thread* t = FindThread(tid); t && t->host != inside) known.insert(t->host);
  }
  const HANDLE list = CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
  if (list == INVALID_HANDLE_VALUE) return Log("no list of the threads of Windows: %lu", GetLastError());
  THREADENTRY32 one;
  one.dwSize = sizeof one;
  for (BOOL more = Thread32First(list, &one); more; more = Thread32Next(list, &one)) {
    if (one.th32OwnerProcessID != GetCurrentProcessId() || known.count(one.th32ThreadID) != 0 ||
        one.th32ThreadID == GetCurrentThreadId()) {
      continue;
    }
    const HANDLE h = OpenThread(THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT, FALSE, one.th32ThreadID);
    if (h == nullptr) continue;
    CONTEXT c = {};
    c.ContextFlags = CONTEXT_CONTROL;
    static uint64_t words[1024];
    SIZE_T had = 0;
    // (Nothing between these two may need a lock that the thread has.)
    const bool there = SuspendThread(h) != static_cast<DWORD>(-1);
    if (there && GetThreadContext(h, &c)) {
      for (SIZE_T size = sizeof words; had == 0 && size >= 256; size /= 2) {
        ReadProcessMemory(GetCurrentProcess(), reinterpret_cast<void*>(c.Rsp), words, size, &had);
      }
    }
    if (there) ResumeThread(h);
    CloseHandle(h);
    Log("thread %lu of Windows%s, at %s", one.th32ThreadID, one.th32ThreadID == inside ? ", which draws" : "", HostPlace(c.Rip).c_str());
    for (size_t i = 0, shown = 0; i < had / 8 && shown < 14; i++) {
      const std::string where = HostPlace(words[i]);
      if (where.empty()) continue;
      Log("  stack+%zx: %s", 8 * i, where.c_str());
      shown++;
    }
  }
  CloseHandle(list);
}

// Those that worked most since the last time first, and of the others only a little.
void ShowThreads() {
  static SRWLOCK lock_of = SRWLOCK_INIT;
  static std::map<int, uint64_t> before;
  Lock lock(&lock_of);
  std::vector<std::pair<uint64_t, int>> all;
  for (int tid : ThreadIds()) {
    uint64_t work = 0;
    const Thread* of = FindThread(tid);
    if (HANDLE h = of ? OpenThread(THREAD_QUERY_INFORMATION, FALSE, of->host) : nullptr) {
      FILETIME began, ended, kernel = {}, user = {};
      GetThreadTimes(h, &began, &ended, &kernel, &user);
      CloseHandle(h);
      work = (static_cast<uint64_t>(user.dwHighDateTime) << 32 | user.dwLowDateTime) +
             (static_cast<uint64_t>(kernel.dwHighDateTime) << 32 | kernel.dwLowDateTime);
    }
    all.push_back({work - before[tid], tid});
    before[tid] = work;
  }
  std::sort(all.rbegin(), all.rend());
  for (const auto& [worked, tid] : all) {
    Thread* t = FindThread(tid);
    if (t == nullptr) continue;
    const Thread::Call& c = t->calls[(t->call_count + 39) % 40];
    Log("thread %d (%s), at %s, last call %lld(%llx, %llx, %llx) = %lld", tid, t->name, Describe(t->r.rip).c_str(),
        c.number, c.words[0], c.words[1], c.words[2], c.result);
    Regs now = t->r;
    if (HANDLE h = OpenThread(THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT | THREAD_QUERY_INFORMATION, FALSE, t->host)) {
      // (Nothing between these two may need a lock that the thread has.)
      CONTEXT context = {};
      context.ContextFlags = CONTEXT_CONTROL | CONTEXT_INTEGER;
      const bool there = t->host != GetCurrentThreadId() && SuspendThread(h) != static_cast<DWORD>(-1);
      const bool known = there && GetThreadContext(h, &context);
      if (there) ResumeThread(h);
      FILETIME began, ended, kernel = {}, user = {};
      GetThreadTimes(h, &began, &ended, &kernel, &user);
      CloseHandle(h);
      Log("  %llu ms of work, %llu ms in Windows", (static_cast<uint64_t>(user.dwHighDateTime) << 32 | user.dwLowDateTime) / 10000,
          (static_cast<uint64_t>(kernel.dwHighDateTime) << 32 | kernel.dwLowDateTime) / 10000);
      if (known && IsGuest(context.Rip)) {  // it runs
        Log("  now at %s%s", Describe(context.Rip).c_str(), Symbol(context.Rip).c_str());
        now.rsp = context.Rsp;
        TranslatedStack(context.Rip, context.Rbp);
      } else if (known) {
        HMODULE module = nullptr;
        wchar_t name[MAX_PATH] = L"";
        if (GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                               reinterpret_cast<const wchar_t*>(context.Rip), &module)) {
          GetModuleFileNameW(module, name, MAX_PATH);
        }
        const wchar_t* file = wcsrchr(name, L'\\');
        Log("  now in %ls+%llx", file ? file + 1 : L"other code",
            static_cast<unsigned long long>(context.Rip - reinterpret_cast<uint64_t>(module)));
      }
    }
    Stack(now, worked > 100000 ? 24 : 7);  // (10 ms)
  }
  int64_t since = 0;
  std::string what;
  if (const DWORD inside = GlInside(&since, &what); inside != 0 && since > 1000) {
    Log("OpenGL: thread %lu is in %s since %lld ms", inside, what.c_str(), since);
    ShowHostThreads(inside);
  }
}

void SignalsInit() {
  AddVectoredExceptionHandler(1, OnException);
  SetUnhandledExceptionFilter(Unhandled);
}

int64_t SigAction(int signal, uint64_t action, uint64_t old) {
  if (signal < 1 || signal > 64) return -kEINVAL;
  Action a, before;
  if (action != 0) {
    if (signal == kSigKill || signal == kSigStop) return -kEINVAL;
    if (!ReadGuest(action, &a)) return -kEFAULT;
  }
  {
    Lock lock(&g_lock);
    Action* all = ActionsOf(CurrentThread());
    before = all[signal];
    if (action != 0) all[signal] = a;
  }
  if (old != 0 && !WriteGuest(old, before)) return -kEFAULT;
  return 0;
}

void* CopyActions(const Thread* t) {
  Lock lock(&g_lock);
  Actions* copy = new Actions;
  memcpy(copy->all, ActionsOf(t), sizeof copy->all);
  return copy;
}

void DropActions(void* copy) { delete static_cast<Actions*>(copy); }

int64_t SigReturn(Thread* t) {
  UserContext u;
  if (!ReadGuest(t->r.rsp, &u)) Die("bad signal frame");
  const SignalContext& m = u.m;
  t->r = {m.rax, m.rbx, m.rcx, m.rdx, m.rsi, m.rdi, m.rbp, m.rsp, m.r8, m.r9,
          m.r10, m.r11, m.r12, m.r13, m.r14, m.r15, m.rip, m.flags};
  t->full = 1;
  if (m.fpstate != 0 && Usable(m.fpstate, 512, kProtRead)) {
    memcpy(t->fx, reinterpret_cast<void*>(m.fpstate), 512);
    WideNote note;
    uint32_t last = 0;
    memcpy(&note, t->fx + kWideNoteAt, sizeof note);
    if (t->wide_parts != 0 && note.first == kWideFirst && note.size >= 576 && note.size <= sizeof t->wide &&
        ReadGuest(m.fpstate + note.size, &last) && last == kWideLast && Usable(m.fpstate, note.size, kProtRead)) {
      memcpy(t->wide, reinterpret_cast<void*>(m.fpstate), note.size);
      // (The processor refuses what it does not know.)
      uint64_t parts;
      memcpy(&parts, t->wide + 512, 8);
      parts &= t->wide_parts;
      memcpy(t->wide + 512, &parts, 8);
      memset(t->wide + 520, 0, 56);
      t->wide[26] = t->wide[27] = 0;
      t->full = 2;
    }
  }
  t->interrupted = m.reserved[7];
  t->signal_mask = u.mask;
  t->fault = 0;  // the program has dealt with it
  return m.rax;
}

// A signal that is blocked stays there: the program may ask for it, or change what it does.
bool Ignores(const Thread* t, int signal) {
  if (t->signal_mask & Bit(signal)) return false;
  Lock lock(&g_lock);
  const uint64_t handler = ActionsOf(t)[signal].handler;
  return handler == 1 || (handler == 0 && IgnoredByDefault(signal));
}

// Waits with another mask until a handler runs.  That one returns to the mask from before.
int64_t SigSuspend(Thread* t, uint64_t mask) {
  t->mask_after = t->signal_mask;
  t->suspended = true;
  t->signal_mask = mask & ~(Bit(kSigKill) | Bit(kSigStop));
  t->r.rax = -kEINTR;
  while (t->suspended) {
    const uint64_t pending = __atomic_load_n(&t->pending, __ATOMIC_SEQ_CST);
    if (t->child && (pending & Bit(kSigKill))) {  // the child ends (HandleSyscall)
      t->suspended = false;
      t->signal_mask = t->mask_after;
    } else if (pending & ~t->signal_mask) {
      DeliverPending(t);
    } else {
      Waits waits;
      WaitForSingleObject(t->event, INFINITE);
    }
  }
  return t->r.rax;
}

int64_t SendSignal(Thread* t, int signal, const void* info) {
  if (signal < 0 || signal > 64) return -kEINVAL;
  if (signal == 0) return 0;
  uint8_t data[128] = {};
  if (info != nullptr) {
    memcpy(data, info, 128);
  } else {
    const int code = -6;  // SI_TKILL
    memcpy(data + 8, &code, 4);
    const int self = ProcessOf(CurrentThread());
    memcpy(data + 16, &self, 4);
  }
  memcpy(data, &signal, 4);
  NoteSignal(ProcessOf(t), signal);
  Lock lock(&g_lock);
  memcpy(t->pending_info[signal - 1], data, 128);
  __atomic_or_fetch(&t->pending, Bit(signal), __ATOMIC_SEQ_CST);
  if (t->event != nullptr) SetEvent(t->event);
  if (Called(t) && __atomic_load_n(&t->place, __ATOMIC_SEQ_CST) == kInGuest) Interrupt(t);
  FileChanged();
  return 0;
}

void EndsAfterError(Thread* t) {
  if (t->fault == 0) return;
  t->r = t->fault_at;
  Log("the program ends itself after an error");
  Dump(t, t->fault, t->fault_address);
}

void DeliverPending(Thread* t) {
  for (;;) {
    const uint64_t ready = __atomic_load_n(&t->pending, __ATOMIC_SEQ_CST) & ~t->signal_mask;
    if (ready == 0) return;
    const int signal = __builtin_ctzll(ready) + 1;
    uint8_t info[128];
    {
      Lock lock(&g_lock);
      memcpy(info, t->pending_info[signal - 1], 128);
      __atomic_and_fetch(&t->pending, ~Bit(signal), __ATOMIC_SEQ_CST);
    }
    Deliver(t, signal, info, 0, 0, 0, false);
  }
}

int64_t SigTimedWait(Thread* t, uint64_t set, uint64_t info, uint64_t timeout) {
  uint64_t wanted;
  if (!ReadGuest(set, &wanted)) return -kEFAULT;
  uint64_t deadline = UINT64_MAX;
  if (timeout != 0) {
    int64_t ts[2];
    if (!ReadGuest(timeout, &ts)) return -kEFAULT;
    deadline = Nanoseconds(1) + ts[0] * 1000000000ull + ts[1];
  }
  for (;;) {
    const uint64_t pending = __atomic_load_n(&t->pending, __ATOMIC_SEQ_CST);
    if (pending & wanted) {
      const int signal = __builtin_ctzll(pending & wanted) + 1;
      uint8_t data[128];
      {
        Lock lock(&g_lock);
        memcpy(data, t->pending_info[signal - 1], 128);
        __atomic_and_fetch(&t->pending, ~Bit(signal), __ATOMIC_SEQ_CST);
      }
      if (info != 0) WriteGuest(info, data);
      return signal;
    }
    if (pending & ~t->signal_mask) return -kEINTR;
    if (deadline != UINT64_MAX && Nanoseconds(1) >= deadline) return -kEAGAIN;
    Waits waits;
    WaitUntil(t->event, deadline);
  }
}
