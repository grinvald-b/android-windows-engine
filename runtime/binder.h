// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What passes between a Hub of binder (binder.cc) and the processes that it serves.
#ifndef RUNTIME_BINDER_H_
#define RUNTIME_BINDER_H_

#include "engine.h"

enum : uint32_t {
  // What a program writes
  kTransaction = 0x40406300,
  kReply = 0x40406301,
  kFreeBuffer = 0x40086303,
  kIncRefs = 0x40046304,
  kAcquire = 0x40046305,
  kRelease = 0x40046306,
  kDecRefs = 0x40046307,
  kIncRefsDone = 0x40106308,
  kAcquireDone = 0x40106309,
  kRegisterLooper = 0x630B,
  kEnterLooper = 0x630C,
  kExitLooper = 0x630D,
  kWatchDeath = 0x400C630E,
  kForgetDeath = 0x400C630F,
  kDeathDone = 0x40086310,
  kTransactionSg = 0x40486311,
  kReplySg = 0x40486312,
  // What it reads
  kTellTransaction = 0x80407202,
  kTellReply = 0x80407203,
  kDeadReply = 0x7205,
  kTransactionComplete = 0x7206,
  kTellIncRefs = 0x80107207,
  kTellAcquire = 0x80107208,
  kTellRelease = 0x80107209,
  kTellDecRefs = 0x8010720A,
  kNoop = 0x720C,
  kSpawnLooper = 0x720D,
  kDeadBinder = 0x8008720F,
  kDeathForgotten = 0x80087210,
  kFailedReply = 0x7211,
  // Calls of ioctl that the Hub hears of
  kMostThreads = 0x40046205,
  kContext = 0x40046207,
  kThreadExit = 0x40046208,
  kContextToo = 0x4018620D,
  // What only our own code says: the object with this address, of who says it, has ended.
  kNodeGone = 0x1,
};
constexpr uint32_t kLocal = 0x73622A85, kWeakLocal = 0x77622A85, kHandle = 0x73682A85, kWeakHandle = 0x77682A85, kFd = 0x66642A85;
constexpr uint32_t kOneWay = 1;
constexpr uint64_t kLargest = 1 << 20;  // of a call

struct WriteRead {
  uint64_t write_size, write_consumed, write_buffer, read_size, read_consumed, read_buffer;
};
struct TransactionData {
  uint64_t target, cookie;
  uint32_t code, flags;
  int pid;
  uint32_t user;
  uint64_t data_size, offsets_size, data, offsets;
};
static_assert(sizeof(TransactionData) == 64);
struct Object {
  uint32_t type, flags;
  uint64_t value, cookie;  // value: an address of the owner, a number, or an open file
};

// A command to the Hub; the data of a call and the places of its objects follow.
struct Order {
  uint32_t command, handle;
  uint64_t pointer, cookie;  // cookie of a call: the user that the thread acts as
  uint32_t code, flags;
  uint64_t size;
  uint32_t objects, files;
};
// What it tells a thread, followed by the same.
struct Report {
  uint32_t what, code;
  uint64_t pointer, cookie;
  uint32_t flags;
  int pid;
  uint32_t user, unused;
  uint64_t buffer, size;
  uint32_t objects, files;
};

// phone.cc: the calls between apps.
FileRef NewBinderOf(int pid, uint32_t user);  // one process in the Hub of this one; its calls come from this user, whatever it says
FileRef NewRelay();                           // one that calls for others: each call says for whom
void CloseRelay(File* relay);                 // (or one of the others) all its objects end; its Moves() are UINT64_MAX from then on
int OwnerOf(File* binder, uint32_t number);   // the process whose object this is, or 0 if that has ended
int64_t NumberOf(File* relay, uint64_t object);  // the number that this process gets for an object of the relay

#endif  // RUNTIME_BINDER_H_
