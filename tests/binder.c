// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Two processes that call each other through /dev/binder: each line as with Linux's own driver.
// "binder" alone is the one that others find; it starts "binder other", which calls it.
// Both write to the same output, so each says things only while the other one waits for it.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/android/binder.h>
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <unistd.h>

enum { kEcho = 1, kGiveFile, kCallMe, kLater, kTellCount, kKeep, kGiveMemory, kSlow, kEnd };

static int g_binder, g_other;
static const char* g_name;

struct Out {
  char bytes[2048];
  size_t size;
};
static void Add(struct Out* o, const void* data, size_t size) {
  memcpy(o->bytes + o->size, data, size);
  o->size += size;
}
static void AddWord(struct Out* o, uint32_t v) { Add(o, &v, 4); }

static __thread struct Out t_out;  // what goes with the next call
static __thread struct { int incs, acquires, releases, decs; } t_count;

struct Message {
  struct flat_binder_object objects[4];
  uint32_t words[4];
};
static __thread struct { struct Message data; binder_size_t offsets[4]; } t_sent[8];
static __thread int t_depth;

static void AddCall(uint32_t command, uint32_t handle, uint32_t code, uint32_t flags, const struct Message* m, int objects) {
  struct binder_transaction_data t = {};
  t.target.handle = handle;
  t.code = code;
  t.flags = flags;
  __typeof__(&t_sent[0]) s = &t_sent[t_depth++ % 8];
  if (m) {
    s->data = *m;
    t.data_size = sizeof *m;
    for (int i = 0; i < objects; i++) s->offsets[i] = offsetof(struct Message, objects) + i * sizeof(struct flat_binder_object);
    t.offsets_size = objects * sizeof(binder_size_t);
    t.data.ptr.buffer = (uintptr_t)&s->data;
    t.data.ptr.offsets = (uintptr_t)s->offsets;
  }
  AddWord(&t_out, command);
  Add(&t_out, &t, sizeof t);
}

static void AddFree(const struct binder_transaction_data* t) {
  AddWord(&t_out, BC_FREE_BUFFER);
  Add(&t_out, &t->data.ptr.buffer, 8);
}

static struct flat_binder_object File(int fd) {
  struct flat_binder_object o = {.hdr.type = BINDER_TYPE_FD};
  o.handle = fd;
  return o;
}
static struct flat_binder_object Own(uint64_t which) {
  struct flat_binder_object o = {.hdr.type = BINDER_TYPE_BINDER, .flags = 0x7F | FLAT_BINDER_FLAG_ACCEPTS_FDS};
  o.binder = which;
  o.cookie = which + 1;
  return o;
}

static int Serve(const struct binder_transaction_data* t);

// Until there is an answer, or (what = 0) something that nobody asked for; for the first of these, or "until".
static uint32_t Talk(uint32_t until, struct binder_transaction_data* answer) {
  static __thread char in[256];
  static __thread size_t have, at;
  for (;;) {
    if (at >= have) {
      struct binder_write_read w = {.write_size = t_out.size, .write_buffer = (uintptr_t)t_out.bytes, .read_size = sizeof in, .read_buffer = (uintptr_t)in};
      int e;
      while ((e = ioctl(g_binder, BINDER_WRITE_READ, &w)) < 0 && errno == EINTR) {}
      if (e < 0) {
        printf("%s: ioctl: %s\n", g_name, strerror(errno));
        exit(1);
      }
      t_out.size = 0;
      have = w.read_consumed;
      at = 0;
    }
    uint32_t what;
    memcpy(&what, in + at, 4);
    const char* data = in + at + 4;
    at += 4 + _IOC_SIZE(what);
    if (what == BR_NOOP || what == BR_TRANSACTION_COMPLETE || what == BR_SPAWN_LOOPER) {
    } else if (what == BR_INCREFS || what == BR_ACQUIRE) {
      *(what == BR_INCREFS ? &t_count.incs : &t_count.acquires) += 1;
      AddWord(&t_out, what == BR_INCREFS ? BC_INCREFS_DONE : BC_ACQUIRE_DONE);
      Add(&t_out, data, 16);
    } else if (what == BR_RELEASE) {
      t_count.releases++;
    } else if (what == BR_DECREFS) {
      t_count.decs++;
    } else if (what == BR_TRANSACTION) {
      struct binder_transaction_data t;
      memcpy(&t, data, sizeof t);
      if (Serve(&t)) return what;
    } else {
      if (what == BR_REPLY) memcpy(answer, data, sizeof *answer);
      if (what == BR_DEAD_BINDER || what == BR_CLEAR_DEATH_NOTIFICATION_DONE) memcpy(answer, data, 8);
      if (until == 0 || what == until || what == BR_REPLY || what == BR_FAILED_REPLY || what == BR_DEAD_REPLY) return what;
    }
    if (until && (what == until)) return what;
  }
}

static const char* Name(uint32_t what) {
  return what == BR_REPLY ? "reply" : what == BR_FAILED_REPLY ? "failed" : what == BR_DEAD_REPLY ? "dead" : what == BR_DEAD_BINDER ? "it has ended" :
         what == BR_CLEAR_DEATH_NOTIFICATION_DONE ? "forgotten" : "?";
}

static struct Message Call(const char* what, uint32_t handle, uint32_t code, struct Message m, int objects) {
  struct binder_transaction_data t = {};
  AddCall(BC_TRANSACTION, handle, code, TF_ACCEPT_FDS, &m, objects);
  const uint32_t r = Talk(BR_REPLY, &t);
  struct Message back = {};
  if (code == kTellCount) what = NULL;  // (it is asked until all have come)
  if (r == BR_REPLY && t.data_size == sizeof back) memcpy(&back, (void*)(uintptr_t)t.data.ptr.buffer, sizeof back);
  if (what) printf("%s: %s: %s, %d bytes, %d objects, %d %d %d %d\n", g_name, what, Name(r), (int)t.data_size, (int)(t.offsets_size / 8), back.words[0],
         back.words[1], back.words[2], back.words[3]);
  fflush(stdout);
  if (r == BR_REPLY) AddFree(&t);
  return back;
}

static uint32_t g_kept;
static int g_later, g_order = 1;

static int Serve(const struct binder_transaction_data* t) {
  struct Message m = {}, back = {};
  int objects = 0;
  if (t->data_size == sizeof m) memcpy(&m, (void*)(uintptr_t)t->data.ptr.buffer, sizeof m);
  const int one_way = t->flags & TF_ONE_WAY;
  if (!one_way && t->code != kTellCount) {
    printf("%s: asked %d of %d %d by %s user %d, %d bytes, %d objects\n", g_name, t->code, (int)t->target.ptr, (int)t->cookie,
           t->sender_pid == g_other ? "the other" : "whom?", t->sender_euid == getuid() ? 0 : -1, (int)t->data_size, (int)(t->offsets_size / 8));
    fflush(stdout);
  }
  switch (t->code) {
    case kEcho:
      for (int i = 0; i < 4; i++) back.words[i] = m.words[i] * 2;
      break;
    case kGiveFile: {  // writes to what came, and gives a socket back
      int two[2];
      back.words[0] = write(m.objects[0].handle, "from the first", 14);
      close(m.objects[0].handle);
      socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, two);
      write(two[0], "through a socket", 16);
      static int kept;
      kept = two[0];
      back.words[1] = kept > 0;
      back.objects[0] = File(two[1]);
      objects = 1;
      break;
    }
    case kGiveMemory: {
      char* p = mmap(NULL, 8192, PROT_READ | PROT_WRITE, MAP_SHARED, m.objects[0].handle, 0);
      if (p != MAP_FAILED) {
        back.words[0] = strcmp(p, "seen") == 0;
        strcpy(p + 4096, "written by the first");
      }
      break;
    }
    case kCallMe: {  // while the other one waits; the object is of one of the two, and a number for the first
      const int own = m.objects[0].hdr.type == BINDER_TYPE_BINDER;
      printf("%s: got %s\n", g_name, !own ? "a number" : m.objects[0].binder == 1000 && m.objects[0].cookie == 1001 ? "its own object" : "what?");
      back = Call("inside", own ? 0 : m.objects[0].handle, m.words[0] > 1 ? kCallMe : kEcho, (struct Message){.words = {m.words[0] - 1, 7}, .objects = {m.objects[0]}}, 1);
      back.words[2]++;
      break;
    }
    case kLater:
      if (m.words[0] != g_later) g_order = 0;
      g_later++;
      break;
    case kTellCount:
      back.words[0] = g_later;
      back.words[1] = g_order;
      break;
    case kKeep:  // the object, and wants to know when it ends
      g_kept = m.objects[0].handle;
      AddWord(&t_out, BC_ACQUIRE);
      AddWord(&t_out, g_kept);
      AddWord(&t_out, BC_REQUEST_DEATH_NOTIFICATION);
      struct { uint32_t handle; uint64_t cookie; } __attribute__((packed)) death = {g_kept, 77};
      Add(&t_out, &death, sizeof death);
      back.words[0] = g_kept > 0;
      break;
    case kSlow:
      usleep(100000);
      back.words[0] = 1;
      break;
  }
  AddFree(t);
  if (!one_way) AddCall(BC_REPLY, 0, 0, TF_ACCEPT_FDS, &back, objects);
  return t->code == kEnd;
}

static void Open(void) {
  g_binder = open("/dev/binder", O_RDWR | O_CLOEXEC);
  struct binder_version v = {};
  const int e = ioctl(g_binder, BINDER_VERSION, &v);
  uint32_t most = 1;
  ioctl(g_binder, BINDER_SET_MAX_THREADS, &most);
  if (g_binder < 0 || e < 0 || mmap(NULL, 1 << 20, PROT_READ, MAP_PRIVATE | MAP_NORESERVE, g_binder, 0) == MAP_FAILED) {
    printf("%s: no binder: %s\n", g_name, strerror(errno));
    exit(1);
  }
  if (g_other == getppid()) return;
  printf("version %d\n", v.protocol_version);
}

static void* Slow(void* unused) {
  (void)unused;
  struct binder_transaction_data t = {};
  struct Message m = {};
  AddCall(BC_TRANSACTION, 0, kSlow, 0, &m, 0);
  return (void*)(uintptr_t)(Talk(BR_REPLY, &t) == BR_REPLY);
}

static int Other(void) {
  g_name = "  other";
  g_other = getppid();
  Open();
  AddWord(&t_out, BC_ACQUIRE);
  AddWord(&t_out, 0);
  Call("echo", 0, kEcho, (struct Message){.words = {1, 2, 3, 4}}, 0);

  int two[2];
  char text[64] = "";
  pipe2(two, O_CLOEXEC);
  struct Message back = Call("a pipe", 0, kGiveFile, (struct Message){.objects = {File(two[1])}}, 1);
  close(two[1]);
  long n = read(two[0], text, sizeof text);
  printf("  other: %ld came: %s\n", n, text);
  printf("  other: then %ld\n", (long)read(two[0], text, sizeof text));  // both ends are closed
  memset(text, 0, sizeof text);
  n = read(back.objects[0].handle, text, sizeof text);
  printf("  other: %ld came: %s, closes on exec: %d\n", n, text, fcntl(back.objects[0].handle, F_GETFD) == FD_CLOEXEC);

  const int memory = memfd_create("shared", MFD_CLOEXEC);
  ftruncate(memory, 8192);
  char* p = mmap(NULL, 8192, PROT_READ | PROT_WRITE, MAP_SHARED, memory, 0);
  strcpy(p, "seen");
  Call("memory", 0, kGiveMemory, (struct Message){.objects = {File(memory)}}, 1);
  printf("  other: %s\n", p + 4096);

  // Calls inside of calls, on the threads that wait, and an object that comes home.
  Call("in turns", 0, kCallMe, (struct Message){.words = {3}, .objects = {Own(1000)}}, 1);

  for (uint32_t i = 0; i < 50; i++) {
    struct Message m = {.words = {i}};
    AddCall(BC_TRANSACTION, 0, kLater, TF_ONE_WAY, &m, 0);
    struct binder_transaction_data t;
    Talk(BR_TRANSACTION_COMPLETE, &t);
  }
  while ((back = Call("", 0, kTellCount, (struct Message){}, 0)).words[0] < 50) usleep(100000);
  printf("  other: %d without an answer, in order: %d\n", back.words[0], back.words[1]);

  Call("a number that is none", 99, kEcho, (struct Message){}, 0);
  Call("a file that is none", 0, kGiveFile, (struct Message){.objects = {File(999)}}, 1);
  Call("keep", 0, kKeep, (struct Message){.objects = {Own(2000)}}, 1);
  fflush(stdout);

  // Several threads at once.
  pthread_t all[4];
  int good = 0;
  for (int i = 0; i < 4; i++) pthread_create(&all[i], NULL, Slow, NULL);
  for (int i = 0; i < 4; i++) {
    void* result;
    pthread_join(all[i], &result);
    good += result != NULL;
  }
  (void)good;
  Call("end", 0, kEnd, (struct Message){}, 0);
  return 0;
}

int main(int count, char** words) {
  if (count > 1) return Other();
  g_name = "first";
  Open();
  int zero = 0;
  struct flat_binder_object all = {.hdr.type = BINDER_TYPE_BINDER, .flags = 0x7F | FLAT_BINDER_FLAG_ACCEPTS_FDS};
  printf("becomes the one that all find: %d\n", ioctl(g_binder, BINDER_SET_CONTEXT_MGR_EXT, &all));
  printf("again: %s\n", ioctl(g_binder, BINDER_SET_CONTEXT_MGR, &zero) < 0 ? strerror(errno) : "yes");
  fflush(stdout);
  g_other = fork();
  if (g_other == 0) {
    execl(words[0], words[0], "other", NULL);
    _exit(127);
  }
  AddWord(&t_out, BC_ENTER_LOOPER);
  struct binder_transaction_data t = {};
  while (Talk(BR_DEAD_BINDER, &t) != BR_TRANSACTION) {}
  uint32_t what = Talk(BR_DEAD_BINDER, &t);  // sends the last answer
  int status = -1;
  uint64_t cookie;
  memcpy(&cookie, &t, sizeof cookie);
  waitpid(g_other, &status, 0);
  printf("first: %s, %d, the other: %d\n", Name(what), (int)cookie, status);
  AddWord(&t_out, BC_DEAD_BINDER_DONE);
  Add(&t_out, &(uint64_t){77}, 8);
  Call("one that has ended", g_kept, kEcho, (struct Message){}, 0);
  AddWord(&t_out, BC_CLEAR_DEATH_NOTIFICATION);
  struct { uint32_t handle; uint64_t cookie; } __attribute__((packed)) death = {g_kept, 77};
  Add(&t_out, &death, sizeof death);
  printf("first: %s\n", Name(Talk(BR_CLEAR_DEATH_NOTIFICATION_DONE, &t)));
  return 0;
}
