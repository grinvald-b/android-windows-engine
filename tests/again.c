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
#include <sys/epoll.h>
#include <sys/select.h>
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

// Signals while the other thread waits, and then what it waits for.  When that thread is really in its call
// nobody can tell from outside.  So a call that goes on gets the second signal once the first was heard; and one
// that ends gets them again and again until it has ended.
static volatile sig_atomic_t g_ends, g_over;
static void* Disturb(void* signal) {
  const int s = (int)(long)signal;
  if (g_ends) {
    while (!g_over) {
      Sleep(50);
      if (!g_over) pthread_kill(g_main, s);
    }
    return NULL;
  }
  for (int i = 0; i < 2; i++) {
    Sleep(200);
    pthread_kill(g_main, s);
    while (g_first + g_second <= i) Sleep(5);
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

static void Ends(const char* what, long result) {
  const int error = errno;
  g_over = 1;
  printf("%s: %s, signals: %d\n", what, result < 0 ? strerror(error) : "it did not", g_first + g_second > 0);
}

static pthread_t Start(int signal, int ends) {
  pthread_t t;
  g_word = 0;
  g_ends = ends;
  g_over = 0;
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

// A signal may come at any moment of a call that is about to wait, and must not get lost there.  Each time the
// other thread sends one, a little later than the last time.  (That thread waits for nothing but this one.)
enum { ROUNDS = 20000 };
static volatile int g_turn, g_heard;
static void OnTurn(int s) {
  (void)s;
  g_heard = 1;
}
static void* Turns(void* unused) {
  for (int i = 1; i <= ROUNDS; i++) {
    while (__atomic_load_n(&g_turn, __ATOMIC_SEQ_CST) < i) {}
    if (g_turn > ROUNDS) break;
    for (volatile int wait = i % 400 * 8; wait > 0; wait--) {}
    pthread_kill(g_main, SIGUSR2);
  }
  return unused;
}

static void AtAnyMoment(const char* what, int kind) {
  const struct timespec most = {3, 0};
  sigset_t none, usr2;
  sigemptyset(&none);
  sigemptyset(&usr2);
  sigaddset(&usr2, SIGUSR2);
  Use(SIGUSR2, OnTurn, 0);
  if (kind != 0) sigprocmask(SIG_BLOCK, &usr2, NULL);
  g_turn = 0;
  pthread_t t;
  pthread_create(&t, NULL, Turns, NULL);
  int lost = 0;
  for (int i = 1; i <= ROUNDS && !lost; i++) {
    g_heard = 0;
    __atomic_store_n(&g_turn, i, __ATOMIC_SEQ_CST);
    while (!g_heard && !lost) {
      errno = 0;
      if (kind == 0) lost = syscall(SYS_futex, &g_heard, FUTEX_WAIT_PRIVATE, 0, &most, NULL, 0) < 0 && errno == ETIMEDOUT;
      else lost = ppoll(NULL, 0, &most, &none) == 0;
    }
  }
  if (lost) __atomic_store_n(&g_turn, ROUNDS + 1, __ATOMIC_SEQ_CST);
  pthread_join(t, NULL);
  printf("%s, a signal at any moment: %s\n", what, lost ? "LOST" : "heard");
  if (kind != 0) sigprocmask(SIG_UNBLOCK, &usr2, NULL);
}

int main(void) {
  g_main = pthread_self();
  if (pipe(g_pipe)) return 1;
  Use(SIGUSR1, OnFirst, SA_RESTART);
  Use(SIGUSR2, OnSecond, 0);
  char text[16];

  pthread_t t = Start(SIGUSR1, 0);
  Tell("read, goes on", read(g_pipe[0], text, sizeof text));
  End(t);
  t = Start(SIGUSR2, 1);
  Ends("read, ends", read(g_pipe[0], text, sizeof text));
  End(t);

  t = Start(SIGUSR1, 0);
  Tell("futex, goes on", syscall(SYS_futex, &g_word, FUTEX_WAIT_PRIVATE, 0, NULL, NULL, 0));
  End(t);
  t = Start(SIGUSR1, 1);
  const struct timespec long_time = {20, 0};
  Ends("futex with a time, ends", syscall(SYS_futex, &g_word, FUTEX_WAIT_PRIVATE, 0, &long_time, NULL, 0));
  End(t);

  t = Start(SIGUSR1, 1);
  struct pollfd one = {.fd = g_pipe[0], .events = POLLIN};
  Ends("poll, ends", poll(&one, 1, 20000));
  End(t);

  int two[2];
  socketpair(AF_UNIX, SOCK_STREAM, 0, two);
  const int kept = g_pipe[1];
  g_pipe[1] = two[1];
  t = Start(SIGUSR1, 0);
  Tell("recv, goes on", recv(two[0], text, sizeof text, 0));
  End(t);
  g_pipe[1] = kept;

  // A mask for the time of the wait only: the signal that is there already ends it, and stays blocked before and after.
  sigset_t none, usr1, now;
  sigemptyset(&none);
  sigemptyset(&usr1);
  sigaddset(&usr1, SIGUSR1);
  sigprocmask(SIG_BLOCK, &usr1, NULL);
  const struct timespec at_once = {0, 0}, soon = {0, 50000000};
  struct epoll_event event;
  const int epoll = epoll_create1(0);
  for (int i = 0; i < 4; i++) {
    raise(SIGUSR1);
    g_first = 0;
    errno = 0;
    const long n = i == 0 ? ppoll(NULL, 0, NULL, &none) : i == 1 ? pselect(0, NULL, NULL, NULL, NULL, &none)
        : i == 2 ? epoll_pwait(epoll, &event, 1, -1, &none) : ppoll(NULL, 0, &at_once, &none);
    const int error = errno;
    sigprocmask(SIG_SETMASK, NULL, &now);
    printf("masked %d: %ld %s, %d signals, blocked again: %d\n", i, n, strerror(error), g_first, sigismember(&now, SIGUSR1));
  }
  raise(SIGUSR1);
  g_first = 0;
  printf("without a mask: %d, %d signals\n", ppoll(NULL, 0, &soon, NULL), g_first);
  sigprocmask(SIG_UNBLOCK, &usr1, NULL);
  printf("and then %d\n", g_first);
  g_first = 0;

  // select
  int ends[2];
  if (pipe(ends)) return 1;
  for (int i = 0; i < 3; i++) {
    fd_set in, out;
    FD_ZERO(&in);
    FD_ZERO(&out);
    FD_SET(ends[0], &in);
    if (i == 1) FD_SET(ends[1], &out);
    struct timeval time = {0, 50000};
    const int n = select(ends[1] + 1, &in, &out, NULL, &time);
    printf("select %d: %d, in %d, out %d, time left %d\n", i, n, FD_ISSET(ends[0], &in) != 0, FD_ISSET(ends[1], &out) != 0,
           time.tv_sec || time.tv_usec);
    if (i == 1 && write(ends[1], "x", 1) != 1) return 1;
  }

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
  AtAnyMoment("futex", 0);
  AtAnyMoment("ppoll", 1);
  return 0;
}
