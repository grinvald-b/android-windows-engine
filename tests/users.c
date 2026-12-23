// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The user of a program: from the one that may do everything to the one of an app, and what is not possible then.
#define _GNU_SOURCE
#include <errno.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>

static void Say(const char* when) {
  uid_t r, e, s;
  gid_t rg, eg, sg;
  getresuid(&r, &e, &s);
  getresgid(&rg, &eg, &sg);
  printf("%s: %d %d %d, %d and %d; %d %d %d\n", when, r, e, s, getuid(), geteuid(), rg, eg, sg);
}

static void Try(const char* what, long result) {
  printf("%s: %s\n", what, result ? strerror(errno) : "yes");
}

static void* Other(void* when) {
  Say(when);
  return NULL;
}

static void InThread(const char* when) {
  pthread_t t;
  pthread_create(&t, NULL, Other, (void*)when);
  pthread_join(t, NULL);
}

static pthread_barrier_t g_both;
static void* Beside(void* unused) {
  pthread_barrier_wait(&g_both);  // the other one acts as the system now
  Say("beside it");
  pthread_barrier_wait(&g_both);
  return NULL;
}

int main(void) {
  setvbuf(stdout, NULL, _IOLBF, 0);
  Say("at first");
  Try("group of an app", setresgid(10057, 10057, 10057));
  Try("user of an app", setresuid(10057, 10057, 1000));
  Say("an app");
  InThread("its thread");

  pthread_t t;
  pthread_barrier_init(&g_both, NULL, 2);
  pthread_create(&t, NULL, Beside, NULL);
  Try("acts as the system", syscall(SYS_setresuid, -1, 1000, -1));
  Say("the system");
  pthread_barrier_wait(&g_both);
  pthread_barrier_wait(&g_both);
  pthread_join(t, NULL);
  InThread("a thread of the system");
  Try("back", syscall(SYS_setresuid, -1, 10057, -1));
  Say("again an app");

  Try("root", setuid(0));
  Try("another app", setresuid(-1, 10058, -1));
  Try("another group", setgid(0));
  Try("only an app", setresuid(10057, 10057, 10057));
  Try("the system again", syscall(SYS_setresuid, -1, 1000, -1));
  Say("at the end");
  const pid_t child = fork();
  if (child == 0) {
    Say("child");
    _exit(0);
  }
  waitpid(child, NULL, 0);
  return 0;
}
