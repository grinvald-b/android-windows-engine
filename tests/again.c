// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Calls that a signal interrupts: with SA_RESTART they go on, but not all of them.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/futex.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

static volatile sig_atomic_t g_first, g_second;
static int g_pipe[2], g_word;
static pthread_t g_main;

static void OnFirst(int s) { (void)s; g_first++; }
static void OnSecond(int s) { (void)s; g_second++; }

static void Use(int signal, void (*f)(int), int flags) {
  struct sigaction a = {.sa_handler = f, .sa_flags = flags};
  sigaction(signal, &a, NULL);
}

static void Sleep(int ms) { usleep(ms * 1000); }

// Twice a signal while the other thread waits, and then what it waits for.
static void* Disturb(void* signal) {
  for (int i = 0; i < 2; i++) {
    Sleep(200);
    pthread_kill(g_main, (int)(long)signal);
  }
  Sleep(200);
  g_word = 1;
  syscall(SYS_futex, &g_word, FUTEX_WAKE_PRIVATE, 1, NULL, NULL, 0);
  if (write(g_pipe[1], "text", 4) != 4) printf("cannot write\n");
  return NULL;
}

static void Tell(const char* what, long result) {
  if (result < 0) printf("%s: %s", what, strerror(errno));
  else printf("%s: %ld", what, result);
  printf(", %d and %d signals\n", g_first, g_second);
  g_first = g_second = 0;
}

static pthread_t Start(int signal) {
  pthread_t t;
  g_word = 0;
  pthread_create(&t, NULL, Disturb, (void*)(long)signal);
  return t;
}

static void End(pthread_t t) {
  char rest[16];
  pthread_join(t, NULL);
  fcntl(g_pipe[0], F_SETFL, O_NONBLOCK);
  while (read(g_pipe[0], rest, sizeof rest) > 0) {}
  fcntl(g_pipe[0], F_SETFL, 0);
  g_first = g_second = 0;
}

int main(void) {
  g_main = pthread_self();
  if (pipe(g_pipe)) return 1;
  Use(SIGUSR1, OnFirst, SA_RESTART);
  Use(SIGUSR2, OnSecond, 0);
  char text[16];

  pthread_t t = Start(SIGUSR1);
  Tell("read, goes on", read(g_pipe[0], text, sizeof text));
  End(t);
  t = Start(SIGUSR2);
  Tell("read, ends", read(g_pipe[0], text, sizeof text));
  End(t);

  t = Start(SIGUSR1);
  Tell("futex, goes on", syscall(SYS_futex, &g_word, FUTEX_WAIT_PRIVATE, 0, NULL, NULL, 0));
  End(t);
  t = Start(SIGUSR1);
  const struct timespec long_time = {20, 0};
  Tell("futex with a time, ends", syscall(SYS_futex, &g_word, FUTEX_WAIT_PRIVATE, 0, &long_time, NULL, 0));
  End(t);

  t = Start(SIGUSR1);
  struct pollfd one = {.fd = g_pipe[0], .events = POLLIN};
  Tell("poll, ends", poll(&one, 1, 20000));
  End(t);

  int two[2];
  socketpair(AF_UNIX, SOCK_STREAM, 0, two);
  const int kept = g_pipe[1];
  g_pipe[1] = two[1];
  t = Start(SIGUSR1);
  Tell("recv, goes on", recv(two[0], text, sizeof text, 0));
  End(t);
  g_pipe[1] = kept;

  // Nobody reads any more.
  int dead[2];
  if (pipe(dead)) return 1;
  close(dead[0]);
  Use(SIGPIPE, OnFirst, SA_RESTART);
  Tell("write to nobody", write(dead[1], "x", 1));
  close(two[1]);
  Tell("send to nobody", send(two[0], "x", 1, 0));
  Tell("send to nobody, quietly", send(two[0], "x", 1, MSG_NOSIGNAL));
  signal(SIGPIPE, SIG_IGN);
  Tell("ignored", write(dead[1], "x", 1));

  // The end of a child is a signal too.
  Use(SIGCHLD, OnFirst, SA_RESTART);
  const pid_t quick = fork();
  if (quick == 0) { Sleep(100); _exit(1); }
  const pid_t slow = fork();
  if (slow == 0) { Sleep(500); _exit(2); }
  int status = 0;
  const pid_t ended = waitpid(slow, &status, 0);
  printf("waitpid: the slow one: %d, status %d, a signal at least: %d\n", ended == slow, WEXITSTATUS(status), g_first > 0);
  waitpid(quick, &status, 0);
  printf("the quick one: %d\n", WEXITSTATUS(status));
  return 0;
}
