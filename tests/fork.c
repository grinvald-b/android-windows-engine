// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// fork in a program with several threads: nothing of what a child does to its memory
// may be seen in its parent, and the other threads go on as if nothing had happened.
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/wait.h>
#include <unistd.h>

enum { kThreads = 3, kTimes = 30, kSize = 4 << 20, kPart = 1 << 20 };
static atomic_long counts[kThreads];
static atomic_int stop, woken;
static int in_child, number = 1234;
static int pipe_of_waiter[2];

static void* Work(void* argument) {
  atomic_long* mine = argument;
  while (!stop) {
    char* p = malloc(100 + *mine % 5000);
    p[0] = 1;
    free(p);
    atomic_fetch_add(mine, 1);
  }
  return NULL;
}
static void* Wait(void* argument) {
  char c;
  if (read(pipe_of_waiter[0], &c, 1) == 1 && c == 'x') woken = 1;
  return argument;
}
static void InChild(void) { in_child = 1; }

static char *heap, *taken, *emptied, *sealed;
static int* shared;

static int Intact(void) {
  int bad = 0;
  for (int i = 0; i < kSize; i += 64) bad += heap[i] != (char)(i >> 6);
  for (int i = 0; i < kPart; i += 512) bad += taken[i] != 7 || emptied[i] != 8 || sealed[i] != 9;
  return bad == 0;
}

static void Spoil(int turn) {
  char stack[20000];
  memset(stack, turn, sizeof stack);
  memset(heap, 0x55, kSize);
  number = stack[turn];
  munmap(taken, kPart);
  madvise(emptied, kPart, MADV_DONTNEED);
  mprotect(sealed, kPart, PROT_READ | PROT_WRITE);
  memset(sealed, 1, kPart);
  char* fresh = mmap(NULL, kPart, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  memset(fresh, 2, kPart);
  shared[0]++;
}

static volatile sig_atomic_t heard;
static siginfo_t last;
static void Hear(int signal, siginfo_t* info, void* context) {
  (void)signal, (void)context;
  heard++;
  last = *info;
}

// What a shell does: SIGCHLD is blocked, and sigsuspend waits for it.
static int Blocked(void) {
  sigset_t now;
  sigprocmask(SIG_SETMASK, NULL, &now);
  return sigismember(&now, SIGCHLD);
}
static void Listen(void) {
  struct sigaction act = {.sa_flags = SA_SIGINFO | SA_RESTART};
  act.sa_sigaction = Hear;
  sigaction(SIGCHLD, &act, NULL);
  sigset_t child, none, now;
  sigemptyset(&none);
  sigemptyset(&child);
  sigaddset(&child, SIGCHLD);
  sigprocmask(SIG_BLOCK, &child, NULL);
  for (int turn = 0; turn < 6; turn++) {
    if (turn == 4) {  // one that has ended, and that nobody has asked for yet, is not told to the next child
      if (fork() == 0) _exit(0);
      do {
        usleep(1000);
        sigpending(&now);
      } while (!sigismember(&now, SIGCHLD));
      const pid_t next = fork();
      if (next == 0) {
        sigpending(&now);
        _exit(sigismember(&now, SIGCHLD) || heard != 4 ? 1 : 0);
      }
      int status = -1;
      waitpid(next, &status, 0);
      sigpending(&now);
      printf("a child of a parent with a signal: %x, and the parent still has it: %d\n", status, sigismember(&now, SIGCHLD));
    }
    pid_t pid = 0;
    if (turn != 4 && (pid = fork()) == 0) {
      if (turn % 2) execl("/system/bin/toybox", "toybox", "false", (char*)NULL);
      if (turn == 2) raise(SIGKILL);
      _exit(turn);
    }
    const int before = heard;
    while (heard == before) sigsuspend(&none);
    printf("SIGCHLD %d: the right child %d, code %d, status %d, blocked again %d\n", (int)heard,
           turn == 4 || last.si_pid == pid, last.si_code, last.si_status, Blocked());
    while (waitpid(-1, NULL, WNOHANG) > 0) {}
  }
  signal(SIGCHLD, SIG_DFL);
}

int main(void) {
  pthread_t threads[kThreads], waiter;
  pthread_atfork(NULL, NULL, InChild);
  heap = malloc(kSize);
  for (int i = 0; i < kSize; i++) heap[i] = (char)(i >> 6);
  taken = mmap(NULL, kPart, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  emptied = mmap(NULL, kPart, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  sealed = mmap(NULL, kPart, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  shared = mmap(NULL, 4096, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_ANONYMOUS, -1, 0);
  memset(taken, 7, kPart);
  memset(emptied, 8, kPart);
  memset(sealed, 9, kPart);
  mprotect(sealed, kPart, PROT_READ);
  if (pipe(pipe_of_waiter)) return 1;
  pthread_create(&waiter, NULL, Wait, NULL);
  for (int i = 0; i < kThreads; i++) pthread_create(&threads[i], NULL, Work, &counts[i]);

  int ended = 0, good = 0, went_on = 0;
  for (int turn = 0; turn < kTimes; turn++) {
    int here[100];
    for (int i = 0; i < 100; i++) here[i] = turn + i;
    const pid_t pid = fork();
    if (pid < 0) {
      perror("fork");
      return 1;
    }
    if (pid == 0) {
      if (!in_child || !Intact()) _exit(99);
      memset(here, 0, sizeof here);
      if (turn % 3 == 0) {  // a child of the child
        const pid_t inner = fork();
        if (inner == 0) {
          Spoil(turn);
          _exit(6);
        }
        int status;
        if (waitpid(inner, &status, 0) != inner || !WIFEXITED(status) || WEXITSTATUS(status) != 6 || !Intact() || number != 1234) _exit(98);
      }
      Spoil(turn);
      if (turn % 2) execl("/system/bin/toybox", "toybox", "true", (char*)NULL);
      _exit(turn % 2 ? 97 : 5);
    }
    int status = 0;
    const int waited = waitpid(pid, &status, 0) == pid;
    if (waited && WIFEXITED(status) && WEXITSTATUS(status) == (turn % 2 ? 0 : 5)) {
      ended++;
    } else {
      printf("turn %d: status %x\n", turn, status);
    }
    int same = 1;
    for (int i = 0; i < 100; i++) same &= here[i] == turn + i;
    if (same && !in_child && number == 1234 && Intact()) good++;
    const long before = counts[turn % kThreads];
    for (int i = 0; i < 5000 && counts[turn % kThreads] == before; i++) usleep(1000);
    went_on += counts[turn % kThreads] != before;
  }
  printf("%d children ended well, the parent was as before %d times, its threads went on %d times\n", ended, good, went_on);
  printf("what is shared was written %d times\n", shared[0]);
  printf("the thread that waits: %s\n", woken ? "woken" : "waits still");
  if (write(pipe_of_waiter[1], "x", 1) != 1) return 1;
  pthread_join(waiter, NULL);
  stop = 1;
  for (int i = 0; i < kThreads; i++) pthread_join(threads[i], NULL);
  printf("and then: %s\n", woken ? "woken" : "not woken");
  Listen();
  return 0;
}
