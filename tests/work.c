// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// How much threads worked, and which of them go first: each line as on Linux.
#define _GNU_SOURCE
#include <errno.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <sys/times.h>
#include <time.h>
#include <unistd.h>

static pthread_barrier_t both;
static int number;  // of the other thread

static const char* Result(long result) { return result < 0 ? strerror(errno) : "yes"; }

static double Clock(clockid_t clock) {
  struct timespec t;
  return clock_gettime(clock, &t) ? -1 : t.tv_sec + t.tv_nsec / 1e9;
}

static void Work(double seconds) {
  const double until = Clock(CLOCK_THREAD_CPUTIME_ID) + seconds;
  while (Clock(CLOCK_THREAD_CPUTIME_ID) < until) {}
}

static int Nice(int of) {
  errno = 0;
  const int nice = getpriority(PRIO_PROCESS, of);
  return errno ? -100 - errno : nice;
}

static void* Child(void* unused) {
  printf("a thread begins with the priority of the one that made it: %d\n", Nice(0));
  return unused;
}

static void* Other(void* unused) {
  number = gettid();
  Work(0.5);
  printf("priority 5: %s", Result(setpriority(PRIO_PROCESS, 0, 5)));
  printf(", it is %d\n", Nice(0));
  pthread_t child;
  pthread_create(&child, NULL, Child, NULL);
  pthread_join(child, NULL);
  pthread_barrier_wait(&both);
  pthread_barrier_wait(&both);
  printf("others gave it %d\n", Nice(0));
  return unused;
}

int main(void) {
  setvbuf(stdout, NULL, _IONBF, 0);
  pthread_t other;
  pthread_barrier_init(&both, NULL, 2);
  pthread_create(&other, NULL, Other, NULL);
  pthread_barrier_wait(&both);
  clockid_t clock;
  printf("its clock: %d\n", pthread_getcpuclockid(other, &clock));
  const double its = Clock(clock), mine = Clock(CLOCK_THREAD_CPUTIME_ID), all = Clock(CLOCK_PROCESS_CPUTIME_ID);
  printf("it worked: %d, I did not: %d, both together: %d\n", its >= 0.5 && its < 5, mine < 0.4, all >= its);
  printf("its priority from outside: %d, mine: %d\n", Nice(number), Nice(0));
  printf("20 for it: %s", Result(setpriority(PRIO_PROCESS, number, 20)));
  printf(", it is %d, mine: %d\n", Nice(number), Nice(0));
  printf("the best of the process: %d\n", getpriority(PRIO_PGRP, 0));
  pthread_barrier_wait(&both);
  pthread_join(other, NULL);
  struct timespec t;
  printf("no such thread: %s, ", Result(setpriority(PRIO_PROCESS, 0x3FFFFFF0, 5)));
  printf("%s, ", Result(clock_gettime((clockid_t)(~0x3FFFFFu << 3 | 6), &t)));
  printf("no such kind: %s, ", Result(setpriority(7, 0, 5)));
  printf("no such clock: %s\n", Result(syscall(SYS_clock_gettime, 77, &t)));
  struct rusage self, thread, children;
  printf("resources: %s", Result(getrusage(RUSAGE_SELF, &self)));
  printf(", %s", Result(getrusage(RUSAGE_THREAD, &thread)));
  printf(", %s", Result(getrusage(RUSAGE_CHILDREN, &children)));
  printf(", %s\n", Result(syscall(SYS_getrusage, 5, &self)));
  const double sum = self.ru_utime.tv_sec + self.ru_stime.tv_sec + (self.ru_utime.tv_usec + self.ru_stime.tv_usec) / 1e6;
  printf("time: %d, of this thread: %d, memory: %d, pages: %d\n", sum >= 0.45, thread.ru_utime.tv_sec == 0,
         self.ru_maxrss > 500 && self.ru_maxrss < 4000000, self.ru_minflt > 50);
  printf("children: %ld s\n", (long)children.ru_utime.tv_sec);
  struct tms ticks;
  const clock_t now = times(&ticks);
  printf("ticks: %d, of work: %d\n", now != (clock_t)-1, ticks.tms_utime + ticks.tms_stime >= 45);
  return 0;
}
