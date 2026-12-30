// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// inotify: what a program hears of a folder and of a file.  The same on Linux and here.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

static int g_fd;
static unsigned g_cookie;

static void Say(const char* what, long result) { printf("%s: %s\n", what, result < 0 ? strerror(errno) : "yes"); }

static void Put(const char* path, const char* text) {
  const int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
  if (fd < 0 || write(fd, text, strlen(text)) < 0) Say(path, -1);
  close(fd);
}

// All that comes until it is quiet.  How often a file is written in one go, each system counts by itself.
static void Hear(const char* after) {
  static const struct { unsigned bit; const char* name; } kNames[] = {
      {IN_MODIFY, "modify"}, {IN_CLOSE_WRITE, "close"}, {IN_MOVED_FROM, "from"}, {IN_MOVED_TO, "to"}, {IN_CREATE, "create"},
      {IN_DELETE, "delete"}, {IN_DELETE_SELF, "delete-self"}, {IN_MOVE_SELF, "move-self"}, {IN_IGNORED, "ignored"},
      {IN_Q_OVERFLOW, "overflow"}, {IN_ISDIR, "folder"}};
  char last[256] = "";
  printf("%s:", after);
  struct pollfd p = {g_fd, POLLIN, 0};
  while (poll(&p, 1, 700) > 0) {
    _Alignas(8) char room[4096];
    const long n = read(g_fd, room, sizeof room);
    if (n <= 0) break;
    for (long at = 0; at < n;) {
      const struct inotify_event* e = (const void*)(room + at);
      char text[256];
      int size = snprintf(text, sizeof text, " %d", e->wd);
      for (size_t i = 0; i < sizeof kNames / sizeof *kNames; i++) {
        if (e->mask & kNames[i].bit) size += snprintf(text + size, sizeof text - size, "-%s", kNames[i].name);
      }
      if (e->len) snprintf(text + size, sizeof text - size, "(%s)", e->name);
      if (e->mask & IN_MOVED_FROM) g_cookie = e->cookie;
      if ((e->mask & IN_MOVED_TO) && (e->cookie == 0 || e->cookie != g_cookie)) strcat(text, "?");
      if (strcmp(text, last)) printf("%s", text);
      strcpy(last, text);
      at += sizeof *e + e->len;
    }
  }
  printf("\n");
  fflush(stdout);
}

static void* Later(void* unused) {
  usleep(200000);
  Put("d/late", "x");
  return unused;
}

int main(void) {
  char base[64];
  snprintf(base, sizeof base, "/data/local/tmp/watch%d", getpid());
  if (mkdir(base, 0700) < 0) {
    snprintf(base, sizeof base, "/tmp/watch%d", getpid());
    if (mkdir(base, 0700) < 0) snprintf(base, sizeof base, "/data/watch%d", getpid()), mkdir(base, 0700);
  }
  if (chdir(base) < 0) return 1;
  mkdir("d", 0700);
  mkdir("other", 0700);
  const unsigned kMost = IN_MODIFY | IN_CLOSE_WRITE | IN_MOVE | IN_CREATE | IN_DELETE | IN_DELETE_SELF | IN_MOVE_SELF;
  g_fd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
  Say("begin", g_fd);
  char one[512];
  Say("nothing yet", read(g_fd, one, sizeof one));
  printf("folder %d\n", inotify_add_watch(g_fd, "d", kMost));
  printf("again %d\n", inotify_add_watch(g_fd, "d/", kMost));
  Say("not there", inotify_add_watch(g_fd, "none", kMost));
  Put("f", "x");
  Say("only a folder", inotify_add_watch(g_fd, "f", kMost | IN_ONLYDIR));
  Say("no events", inotify_add_watch(g_fd, "d", 0));
  Put("d/new", "text");
  Hear("a new file");
  const int fd = open("d/new", O_WRONLY | O_APPEND);
  if (write(fd, "more", 4) != 4) Say("write", -1);
  fsync(fd);
  Hear("written and open");
  close(fd);
  Hear("closed");
  Put("d/B", "large");
  Hear("large letter");
  mkdir("d/sub", 0700);
  Hear("folder");
  rename("d/new", "d/second");
  Hear("other name");
  rename("d/second", "d/B");
  Hear("over another");
  rename("d/B", "other/B");
  Hear("away");
  rename("other/B", "d/in");
  Hear("in");
  if (fork() == 0) {
    Put("d/child", "x");
    _exit(0);
  }
  wait(NULL);
  Hear("another process");
  unlink("d/child");
  rmdir("d/sub");
  Hear("deleted");
  printf("file %d\n", inotify_add_watch(g_fd, "f", kMost));
  Put("f", "changed");
  Hear("the file");
  rename("f", "g");
  Hear("the file moves");
  unlink("g");
  Hear("the file goes");
  printf("inside %d\n", inotify_add_watch(g_fd, "other", kMost));
  rename("other", "moved");
  Put("moved/x", "x");
  Hear("a watched folder moves");
  rename("d", "e");
  mkdir("d", 0700);
  Put("e/y", "y");
  Hear("and the first one");
  Say("stop", inotify_rm_watch(g_fd, 1));
  Say("stop again", inotify_rm_watch(g_fd, 1));
  Put("e/z", "z");
  Hear("no more");
  unlink("moved/x");
  rmdir("moved");
  Hear("a watched folder goes");
  printf("once %d\n", inotify_add_watch(g_fd, "d", IN_CREATE | IN_ONESHOT));
  Put("d/1", "1");
  Put("d/2", "2");
  Hear("once");
  printf("new %d\n", inotify_add_watch(g_fd, "d", IN_CLOSE_WRITE));
  fcntl(g_fd, F_SETFL, 0);
  pthread_t t;
  pthread_create(&t, NULL, Later, NULL);
  const long n = read(g_fd, one, 16);
  Say("too small", n);
  const long all = read(g_fd, one, sizeof one);
  printf("waited: %s\n", all > 0 ? ((struct inotify_event*)one)->name : strerror(errno));
  pthread_join(t, NULL);
  Say("closed", close(g_fd));
  return 0;
}
