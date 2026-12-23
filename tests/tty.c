// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// A terminal app, a shell and its jobs, as Termux and bash are: what each types and
// shows must be the same as on Linux.  "tty" alone is the app; "tty shell" and
// "tty job" are what it starts.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static void Escaped(const char* text, long size) {
  for (long i = 0; i < size; i++) {
    const unsigned char c = text[i];
    if (c == '\n') printf("\\n\n");
    else if (c == '\r') printf("\\r");
    else if (c < 32 || c == 127) printf("<%02x>", c);
    else putchar(c);
  }
}

// ---------------------------------------------------------------- the shell
static volatile sig_atomic_t interrupts, sizes;
static void OnInterrupt(int s) { (void)s; interrupts++; }
static void OnSize(int s) { (void)s; sizes++; }

static void Line(void) {
  char text[256];
  const long n = read(0, text, sizeof text);
  char all[1024] = "";
  int at = 0;
  for (long i = 0; i < n; i++) at += snprintf(all + at, sizeof all - at, "%02x ", (unsigned char)text[i]);
  dprintf(1, "[%ld: %s%s]\n", n, all, n < 0 ? strerror(errno) : "");
}

// Waits for a line or a signal.  The signals are blocked until it waits, so none can come too early.
static void Patient(void) {
  sigset_t none;
  sigemptyset(&none);
  struct pollfd p = {0, POLLIN, 0};
  if (ppoll(&p, 1, NULL, &none) < 0) dprintf(1, "[%s]\n", strerror(errno));
  else Line();
}

static int Job(const char* self, const char* what) {
  const pid_t child = fork();
  if (child == 0) {
    setpgid(0, 0);
    tcsetpgrp(0, getpid());  // (SIGTTOU is ignored)
    signal(SIGTTOU, SIG_DFL);
    execl(self, self, "job", what, NULL);
    _exit(127);
  }
  setpgid(child, child);
  tcsetpgrp(0, child);
  return child;
}

static void Wait(pid_t child, const char* what) {
  int status = 0;
  const pid_t who = waitpid(child, &status, WUNTRACED);
  tcsetpgrp(0, getpgrp());
  if (who != child) dprintf(1, "%s: wait gives %d\n", what, who);
  else if (WIFSTOPPED(status)) dprintf(1, "%s: stopped by %d\n", what, WSTOPSIG(status));
  else if (WIFSIGNALED(status)) dprintf(1, "%s: ended by %d\n", what, WTERMSIG(status));
  else dprintf(1, "%s: exit %d\n", what, WEXITSTATUS(status));
}

static int Shell(const char* self) {
  struct winsize size = {};
  ioctl(0, TIOCGWINSZ, &size);
  dprintf(1, "terminal %d%d%d, %d lines of %d, leader %d, in front %d\n", isatty(0), isatty(1), isatty(2), size.ws_row,
          size.ws_col, getsid(0) == getpid(), tcgetpgrp(0) == getpgrp());
  const int own = open("/dev/tty", O_RDWR);
  dprintf(own, "own terminal %d, same %d\n", own >= 0, ttyname(0) != NULL && strncmp(ttyname(0), "/dev/pts/", 9) == 0);
  close(own);

  dprintf(1, "1> "); Line();
  dprintf(1, "2> "); Line();
  dprintf(1, "3> "); Line();
  dprintf(1, "4> "); Line();
  dprintf(1, "5> "); Line();

  struct termios was, raw;
  tcgetattr(0, &was);
  raw = was;
  cfmakeraw(&raw);
  raw.c_oflag |= OPOST | ONLCR;
  tcsetattr(0, TCSADRAIN, &raw);
  dprintf(1, "raw> "); Line();
  raw.c_cc[VMIN] = 0;
  raw.c_cc[VTIME] = 2;
  tcsetattr(0, TCSANOW, &raw);
  Line();  // nothing comes
  int waits = -1;
  struct pollfd p = {0, POLLIN, 0};
  const int ready = poll(&p, 1, 50);
  ioctl(0, FIONREAD, &waits);
  dprintf(1, "poll %d, waiting %d\n", ready, waits);
  tcsetattr(0, TCSADRAIN, &was);

  struct sigaction act = {};
  act.sa_handler = OnInterrupt;
  sigaction(SIGINT, &act, NULL);
  act.sa_handler = OnSize;
  sigaction(SIGWINCH, &act, NULL);
  sigset_t both;
  sigemptyset(&both);
  sigaddset(&both, SIGINT);
  sigaddset(&both, SIGWINCH);
  sigprocmask(SIG_BLOCK, &both, NULL);
  dprintf(1, "break> "); Patient();
  dprintf(1, "interrupts %d\n", interrupts);
  dprintf(1, "size> "); Patient();
  ioctl(0, TIOCGWINSZ, &size);
  dprintf(1, "sizes %d, %d lines of %d\n", sizes, size.ws_row, size.ws_col);
  sigprocmask(SIG_UNBLOCK, &both, NULL);
  // A read ends too.  Only here can nobody know when it has begun, so Ctrl+C comes until it has ended.
  struct termios quiet = was;
  quiet.c_lflag &= ~ECHO;
  tcsetattr(0, TCSANOW, &quiet);
  dprintf(1, "read> ");
  char text[16];
  const long n = read(0, text, sizeof text);
  const int error = errno;
  signal(SIGINT, SIG_IGN);
  dprintf(1, "%ld %s\n", n, strerror(error));
  dprintf(1, "past> "); Line();  // (one more Ctrl+C may have come before this)
  tcsetattr(0, TCSANOW, &was);
  signal(SIGINT, SIG_DFL);

  signal(SIGTTOU, SIG_IGN);
  signal(SIGTSTP, SIG_IGN);
  pid_t job = Job(self, "a");
  Wait(job, "a");  // Ctrl+Z
  dprintf(1, "back> "); Line();
  tcsetpgrp(0, job);
  kill(-job, SIGCONT);
  Wait(job, "a");
  job = Job(self, "b");
  Wait(job, "b");  // Ctrl+C
  job = Job(self, "c");
  Wait(job, "c");  // Ctrl+\ would leave a core; so it ends itself
  dprintf(1, "the end\n");
  return 7;
}

static int RunJob(const char* what) {
  signal(SIGTSTP, SIG_DFL);
  dprintf(1, "job %s, leader %d, in front %d\n", what, getpgrp() == getpid(), tcgetpgrp(0) == getpgrp());
  if (*what == 'c') {
    raise(SIGTERM);
    return 1;
  }
  dprintf(1, "%s> ", what);
  Line();
  return 3;
}

// ---------------------------------------------------------------- the app
static char all[65536];
static long count, seen;

static void Until(int fd, const char* words) {
  while (strstr(all + seen, words) == NULL) {
    struct pollfd p = {fd, POLLIN, 0};
    if (poll(&p, 1, 10000) <= 0) {
      Escaped(all, count);
      printf("\n!! \"%s\" does not come\n", words);
      exit(1);
    }
    const long n = read(fd, all + count, sizeof all - 1 - count);
    if (n <= 0) {
      Escaped(all, count);
      printf("\n!! read gives %ld %s before \"%s\"\n", n, strerror(errno), words);
      exit(1);
    }
    count += n;
    all[count] = 0;
  }
  seen = strstr(all + seen, words) - all + strlen(words);
}

static void Type(int fd, const char* words);

// Types it until something comes.
static void Insist(int fd, const char* words) {
  struct pollfd p = {fd, POLLIN, 0};
  for (int i = 0; i < 100; i++) {
    Type(fd, words);
    if (poll(&p, 1, 100) > 0) return;
  }
}

static void Type(int fd, const char* words) {
  if (write(fd, words, strlen(words)) != (long)strlen(words)) printf("write: %s\n", strerror(errno));
}

int main(int argc, char** argv) {
  setvbuf(stdout, NULL, _IOFBF, 65536);
  if (argc > 1 && strcmp(argv[1], "shell") == 0) return Shell(argv[0]);
  if (argc > 2 && strcmp(argv[1], "job") == 0) return RunJob(argv[2]);

  const int fd = open("/dev/ptmx", O_RDWR | O_CLOEXEC);
  char name[64] = "";
  if (fd < 0 || grantpt(fd) != 0) return printf("no terminal: %s\n", strerror(errno)), 1;
  const int locked = open(ptsname(fd), O_RDWR | O_NOCTTY);
  printf("before it is unlocked: %d %s\n", locked, strerror(errno));
  if (unlockpt(fd) != 0 || ptsname_r(fd, name, sizeof name) != 0) return printf("no name: %s\n", strerror(errno)), 1;
  struct termios t;
  tcgetattr(fd, &t);
  printf("at first %o %o %o %o\n", t.c_iflag, t.c_oflag, t.c_cflag, t.c_lflag);
  t.c_iflag |= IUTF8;
  t.c_iflag &= ~(IXON | IXOFF);  // as Termux
  tcsetattr(fd, TCSANOW, &t);
  struct winsize size = {24, 80, 0, 0};
  ioctl(fd, TIOCSWINSZ, &size);

  const pid_t child = fork();
  if (child == 0) {
    setsid();
    const int theirs = open(name, O_RDWR);
    if (theirs < 0) _exit(126);
    for (int i = 0; i < 3; i++) dup2(theirs, i);
    if (theirs > 2) close(theirs);
    execl(argv[0], argv[0], "shell", NULL);
    _exit(127);
  }
  Until(fd, "1> "); Type(fd, "abX\177c\r");
  Until(fd, "2> "); Type(fd, "\xd7\xa9\xd7\x9c\xd7\x95\177\xd7\x95\xd7\x9d\r");
  Until(fd, "3> "); Type(fd, "one  two\027three\ta\177\177b\025again\r");
  Until(fd, "4> "); Type(fd, "\004");
  Until(fd, "5> "); Type(fd, "a\026\003b\002\r");
  Until(fd, "raw> "); Type(fd, "\033[A\r\003");
  Until(fd, "break> "); Type(fd, "lost\003");
  Until(fd, "size> ");
  size.ws_row = 30; size.ws_col = 100;
  ioctl(fd, TIOCSWINSZ, &size);
  Until(fd, "read> "); Insist(fd, "\003");
  Until(fd, "past> "); Type(fd, "ok\r");
  Until(fd, "a> "); Type(fd, "\032");
  Until(fd, "back> "); Type(fd, "go on\r");
  Until(fd, "]"); Until(fd, "\n"); Type(fd, "job reads\r");
  Until(fd, "b> "); Type(fd, "\003");
  Until(fd, "the end\r\n");
  long n;
  while ((n = read(fd, all + count, sizeof all - 1 - count)) > 0) count += n;
  printf("at the end: %ld %s\n", n, strerror(errno));
  int status = 0;
  const pid_t who = waitpid(child, &status, 0);
  printf("shell: %d, status %x\n", who == child, status);
  Escaped(all, count);
  return 0;
}
