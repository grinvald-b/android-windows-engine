// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Processes that fork made and that live on beside their parent, without another program:
// each has its own memory, files, signals and locks, and waits for the others.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>

enum { kSize = 4 << 20, kRounds = 40, kMany = 5 };
static unsigned char* heap;
static atomic_int* shared;
static int number = 1;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static volatile sig_atomic_t heard;
static void Hear(int signal) { heard += signal; }

static void Fill(int seed) {
  for (int i = 0; i < kSize; i += 512) heap[i] = (unsigned char)(i / 512 + seed);
}
static int Filled(int seed) {
  for (int i = 0; i < kSize; i += 512) {
    if (heap[i] != (unsigned char)(i / 512 + seed)) return 0;
  }
  return 1;
}
static void Send(int fd, int value) {
  if (write(fd, &value, sizeof value) != sizeof value) _exit(90);
}
static int Get(int fd) {  // -1: the end
  int value = 0;
  ssize_t n;
  while ((n = read(fd, &value, sizeof value)) < 0 && errno == EINTR) {}
  return n == sizeof value ? value : -1;
}
static int End(pid_t pid) {
  int status = -1;
  while (waitpid(pid, &status, 0) < 0 && errno == EINTR) {}
  return status;
}
static pid_t Fork(void) {
  fflush(stdout);
  const pid_t pid = fork();
  if (pid < 0) {
    perror("fork");
    exit(1);
  }
  return pid;
}

// bash does this: the child waits until its parent closes a pipe.
static void WaitsForParent(void) {
  int p[2];
  if (pipe(p)) exit(1);
  const pid_t pid = Fork();
  if (pid == 0) {
    close(p[1]);
    _exit(Get(p[0]) == -1 ? 11 : 12);
  }
  close(p[0]);
  usleep(20000);
  close(p[1]);
  printf("a child that waits for its parent: %x\n", End(pid));
}

static void TalkToAndFro(void) {
  int to[2], from[2];
  if (pipe(to) || pipe(from)) exit(1);
  Fill(3);
  const pid_t pid = Fork();
  if (pid == 0) {
    close(to[1]), close(from[0]);
    Fill(100);
    for (int value; (value = Get(to[0])) >= 0;) {
      number += value;
      Send(from[1], number);
    }
    _exit(Filled(100) ? 0 : 1);
  }
  close(to[0]), close(from[1]);
  int good = 0, sum = 1;
  for (int i = 0; i < kRounds; i++) {
    number = -i;
    Send(to[1], i);
    sum += i;
    good += Get(from[0]) == sum && number == -i;
  }
  close(to[1]);
  printf("%d answers of %d, the child %x, the parent has its own memory: %d\n", good, kRounds, End(pid), Filled(3));
  close(from[0]);
  number = 1;
}

// Neither calls the system while it works.
static void WorkAtOnce(void) {
  shared[0] = shared[1] = 0;
  const pid_t pid = Fork();
  if (pid == 0) {
    while (shared[0] < 1000) atomic_fetch_add(&shared[1], 1);
    _exit(21);
  }
  while (shared[1] < 1000) {}
  shared[0] = 1000;
  printf("both work: %x\n", End(pid));
}

static void Grandchild(void) {
  int gone[2], news[2];
  if (pipe(gone) || pipe(news)) exit(1);
  const pid_t pid = Fork();
  if (pid == 0) {
    if (fork() == 0) {
      close(gone[1]);
      const int left = Get(gone[0]);  // the end of its parent
      Send(news[1], left == -1 ? 77 : 78);
      _exit(0);
    }
    _exit(31);
  }
  close(gone[0]), close(gone[1]), close(news[1]);
  const int ended = End(pid);
  const int said = Get(news[0]), after = Get(news[0]);
  printf("the child %x, its child says %d and then %d, and is not ours: %d\n", ended, said, after,
         waitpid(-1, NULL, 0) == -1 && errno == ECHILD);
  close(news[0]);
}

static void StopAndGoOn(void) {
  int p[2], status = 0;
  if (pipe(p)) exit(1);
  shared[0] = 0;
  const pid_t pid = Fork();
  if (pid == 0) {
    close(p[1]);
    const int first = Get(p[0]);
    shared[0] = 1;
    _exit(first == 5 && Get(p[0]) == 6 ? 41 : 42);  // (not before its parent saw that it went on)
  }
  close(p[0]);
  kill(pid, SIGSTOP);
  const int stopped = waitpid(pid, &status, WUNTRACED) == pid && WIFSTOPPED(status) && WSTOPSIG(status) == SIGSTOP;
  Send(p[1], 5);
  usleep(50000);
  const int still = waitpid(pid, &status, WNOHANG) == 0 && shared[0] == 0;
  kill(pid, SIGCONT);
  const int goes_on = waitpid(pid, &status, WCONTINUED) == pid && WIFCONTINUED(status);
  Send(p[1], 6);
  printf("stopped %d, still %d, goes on %d, ends %x\n", stopped, still, goes_on, End(pid));
  close(p[1]);
}

static void EndedByOthers(void) {
  static const int signals[] = {SIGTERM, SIGKILL};
  for (int busy = 0; busy < 2; busy++) {
    for (int i = 0; i < 2; i++) {
      shared[0] = 0;
      const pid_t pid = Fork();
      if (pid == 0) {
        shared[0] = 1;
        while (busy) {}
        for (;;) pause();
      }
      while (shared[0] == 0) usleep(1000);
      kill(pid, signals[i]);
      printf("%s and signal %d: %x\n", busy ? "a busy one" : "one that waits", signals[i], End(pid));
    }
  }
}

static void* Add(void* to) {
  pthread_mutex_lock(&lock);
  ++*(int*)to;
  pthread_mutex_unlock(&lock);
  return to;
}
// The same lock at the same address is another one in each process.
static void ThreadsAndLocks(void) {
  int ready[2], go[2];
  if (pipe(ready) || pipe(go)) exit(1);
  const pid_t pid = Fork();
  if (pid == 0) {
    close(go[1]);
    pthread_t threads[4];
    int sum = 0;
    pthread_mutex_lock(&lock);
    for (int i = 0; i < 4; i++) pthread_create(&threads[i], NULL, Add, &sum);
    usleep(5000);
    Send(ready[1], 1);
    const int asked = Get(go[0]);
    const int before = sum;
    pthread_mutex_unlock(&lock);
    for (int i = 0; i < 4; i++) pthread_join(threads[i], NULL);
    void* library = dlopen("libz.so", RTLD_NOW);
    const char* (*version)(void) = library ? (const char* (*)(void))dlsym(library, "zlibVersion") : NULL;
    Send(ready[1], version && version()[0] == '1');
    if (fork() == 0) _exit(0);
    if (wait(NULL) < 0) _exit(53);
    _exit(asked == 9 && before == 0 && sum == 4 ? 51 : 52);
  }
  Get(ready[0]);
  int mine = 0;
  pthread_t thread;
  pthread_create(&thread, NULL, Add, &mine);
  pthread_join(thread, NULL);
  Send(go[1], 9);
  const int loaded = Get(ready[0]);
  void* library = dlopen("libz.so", RTLD_NOW);
  printf("a lock in each: %d, a library in both: %d %d, the child %x\n", mine, loaded, library != NULL, End(pid));
  close(ready[0]), close(ready[1]), close(go[0]), close(go[1]);
}

static void SignalsAndFolder(void) {
  char folder[100];
  signal(SIGUSR1, Hear);
  int p[2];
  if (pipe(p) || chdir("/data")) exit(1);
  const pid_t pid = Fork();
  if (pid == 0) {
    signal(SIGUSR1, SIG_IGN);
    if (chdir("/system")) _exit(1);
    raise(SIGUSR1);
    Send(p[1], heard);
    alarm(1);
    for (;;) pause();
  }
  const int theirs = Get(p[0]);
  raise(SIGUSR1);
  const int left = alarm(0);
  printf("heard %d there and %d here, folder %s, our alarm %d, ", theirs, (int)heard, getcwd(folder, sizeof folder), left);
  printf("theirs %x\n", End(pid));
  signal(SIGUSR1, SIG_DFL);
  close(p[0]), close(p[1]);
}

static void Many(void) {
  int to[kMany][2], from[2], sum = 0, good = 0;
  pid_t all[kMany];
  if (pipe(from)) exit(1);
  for (int i = 0; i < kMany; i++) {
    if (pipe(to[i])) exit(1);
    Fill(i);
    all[i] = Fork();
    if (all[i] == 0) {
      for (int k = 0; k <= i; k++) close(to[k][1]);
      char* mine = mmap(NULL, 1 << 20, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
      memset(mine, i + 1, 1 << 20);
      for (int value; (value = Get(to[i][0])) >= 0;) Send(from[1], value * (i + 1) + mine[value]);
      _exit(Filled(i) && mine[(1 << 20) - 1] == i + 1 ? 60 + i : 1);
    }
    close(to[i][0]);
  }
  for (int turn = 0; turn < 10; turn++) {
    for (int i = 0; i < kMany; i++) Send(to[i][1], turn);
    for (int i = 0; i < kMany; i++) sum += Get(from[0]);
  }
  for (int i = 0; i < kMany; i++) {
    close(to[i][1]);
    good += End(all[i]) == (60 + i) << 8;
  }
  printf("%d of %d children, the sum is %d\n", good, kMany, sum);
  close(from[0]), close(from[1]);
}

// A program that makes code keeps a range of addresses for it.  After a fork both have the same range, and both
// put a view of a file of their own at the same place in it, or a copy as those of libraries are.  In each page is a
// system call too, elsewhere for each value.
static int Code(int value) {  // a file with "mov eax, value; ret" at the start of each of its 4 pages
  const int fd = memfd_create("code", 0);
  if (fd < 0 || ftruncate(fd, 4 * 4096)) exit(1);
  unsigned char* to = mmap(NULL, 4 * 4096, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  for (int i = 0; i < 4; i++) {
    const unsigned char code[] = {0xB8, (unsigned char)(value + i), 0, 0, 0, 0xC3};
    memcpy(to + i * 4096, code, sizeof code);
    // mov eax, SYS_getpid; nop; syscall; ret; and a jump to that ret.
    const unsigned char ask[] = {0xB8, 39, 0, 0, 0, 0x90, 0x0F, 0x05, 0xC3, 0xEB, 0xFD};
    memcpy(to + i * 4096 + 64 + value / 10, ask, sizeof ask);
  }
  munmap(to, 4 * 4096);
  return fd;
}
static int Put(char* at, int pages, int fd, int from) {
  return mmap(at, pages * 4096, PROT_READ | PROT_EXEC, MAP_SHARED | MAP_FIXED, fd, from * 4096) == at;
}
static int Copy(char* at, int pages, int fd, int from) {
  return mmap(at, pages * 4096, PROT_READ | PROT_EXEC, MAP_PRIVATE | MAP_FIXED, fd, from * 4096) == at;
}
static int Run(char* at) { return ((int (*)(void))at)(); }
static int Asks(char* at, int value) { return Run(at + 64 + value / 10) == (int)syscall(SYS_getpid); }
static void TheSamePlace(void) {
  int to[2], from[2];
  if (pipe(to) || pipe(from)) exit(1);
  char* range = mmap(NULL, 32 * 4096, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  Put(range, 4, Code(10), 0);  // both have it
  char* own = range + 8 * 4096;
  mprotect(own, 4 * 4096, PROT_READ | PROT_WRITE);
  memset(own, 5, 4 * 4096);
  char *both = range + 12 * 4096, *later = range + 16 * 4096, *mixed = range + 20 * 4096;
  Copy(both, 4, Code(10), 0);
  const pid_t pid = Fork();
  if (pid == 0) {
    close(to[1]), close(from[0]);
    const int code = Code(100);
    int good = Put(range + 4 * 4096, 4, code, 0);  // where nothing was
    good &= Put(range + 4096, 1, code, 3);         // in the middle of a view that the parent has too
    good &= Put(own + 4096, 2, code, 1);           // where the parent has memory of its own
    good &= Copy(both + 4096, 1, code, 3) && Copy(later, 4, code, 0);
    good &= mprotect(mixed, 4 * 4096, PROT_READ | PROT_WRITE) == 0;  // where the parent has code
    for (int i; (i = Get(to[0])) >= 0;) {
      const int k = i % 4;
      good &= Run(both + k * 4096) == (k == 1 ? 103 : 10 + k) && Asks(both + k * 4096, k == 1 ? 100 : 10);
      good &= Run(later + k * 4096) == 100 + k && Asks(later + k * 4096, 100) && mixed[k * 4096 + 64] == (i ? i - 1 : 0);
      memset(mixed, i, 4 * 4096);
      Send(from[1], good * (Run(range + (4 + k) * 4096) * 1000 + Run(range + k * 4096)) + own[0] + own[3 * 4096] + Run(own + 4096));
      memset(own, i, 4096);
      memset(own + 3 * 4096, i + 1, 4096);
      if (i == 20) munmap(range + 4 * 4096, 4096), good &= Put(range + 4 * 4096, 1, code, 0);
    }
    _exit(good ? 3 : 4);
  }
  close(to[0]), close(from[1]);
  int good = 0, mine = 0, first = 5, last = 5;
  const int code = Code(50);
  Put(range + 4 * 4096, 4, code, 0), Copy(later, 4, code, 0), Copy(mixed, 4, code, 0);
  for (int i = 0; i < kRounds; i++) {
    const int k = i % 4;
    Send(to[1], i);
    good += Get(from[0]) == (100 + k) * 1000 + (k == 1 ? 103 : 10 + k) + first + last + 101;
    first = i, last = i + 1;
    int kept = 1;
    for (int at = 0; at < 4 * 4096; at += 256) kept &= own[at] == 5;
    kept &= Run(both + k * 4096) == 10 + k && Asks(both + k * 4096, 10);
    kept &= Run(later + k * 4096) == 50 + k && Asks(later + k * 4096, 50) && Run(mixed + k * 4096) == 50 + k && Asks(mixed + k * 4096, 50);
    if (i == 30) munmap(later, 4096), kept &= Copy(later, 1, code, 0);
    mine += kept && Run(range + (4 + k) * 4096) == 50 + k && Run(range + k * 4096) == 10 + k;
  }
  close(to[1]);
  printf("code at the same place: %d and %d of %d, the child %x\n", good, mine, kRounds, End(pid));
  close(from[0]);
}

int main(void) {
  heap = malloc(kSize);
  shared = mmap(NULL, 4096, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_ANONYMOUS, -1, 0);
  WaitsForParent();
  TalkToAndFro();
  WorkAtOnce();
  Grandchild();
  StopAndGoOn();
  EndedByOthers();
  ThreadsAndLocks();
  SignalsAndFolder();
  Many();
  TheSamePlace();
  return 0;
}
