// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What a player tells the app (IMediaPlayerClient::notify): that it is ready, paused, at its end.
//
// On a phone the player is a program of its own, and its news come as one-way calls: they wait in a
// queue, and another thread gives them to the app, one after the other.  Here the player is in the
// process of the app and would call straight into it, often while the app is still in its own call,
// say pause(), and holds the lock that the news want too: it would wait for ever.  So the news go
// into a queue here as well.

#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <sys/mman.h>
#include <sys/prctl.h>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "engine", __VA_ARGS__)

typedef void (*Notify)(void* player, int what, int one, int two, const void* more);

struct News {
  struct News* next;
  void* player;
  int what, one, two;
  _Alignas(16) char more[1024];  // a Parcel, which is smaller
};

static Notify g_notify;  // MediaPlayer's own
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_some = PTHREAD_COND_INITIALIZER;
static struct News *g_first, **g_last = &g_first;

static struct {
  void (*hold)(const void*, const void*);
  void (*letGo)(const void*, const void*);
  void (*make)(void*);
  void (*end)(void*);
  size_t (*size)(const void*);
  int (*append)(void*, const void*, size_t, size_t);
  int (*rewind)(const void*, size_t);
} calls;

// RefBase is a virtual base: its place is written before the table of functions.
static void* Counted(void* player) { return (char*)player + (*(intptr_t**)player)[-3]; }

static void Later(void* player, int what, int one, int two, const void* more) {
  struct News* news = calloc(1, sizeof *news);
  if (!news) abort();  // (Android's own code does the same.)
  calls.hold(Counted(player), news);
  news->player = player;
  news->what = what;
  news->one = one;
  news->two = two;
  calls.make(news->more);
  const size_t size = more ? calls.size(more) : 0;
  if (size) calls.append(news->more, more, 0, size);
  calls.rewind(news->more, 0);
  pthread_mutex_lock(&g_lock);
  *g_last = news;
  g_last = &news->next;
  pthread_cond_signal(&g_some);
  pthread_mutex_unlock(&g_lock);
}

static void* Tell(void* unused) {
  prctl(PR_SET_NAME, "player news");
  for (;;) {
    pthread_mutex_lock(&g_lock);
    while (!g_first) pthread_cond_wait(&g_some, &g_lock);
    struct News* news = g_first;
    g_first = news->next;
    if (!g_first) g_last = &g_first;
    pthread_mutex_unlock(&g_lock);
    g_notify(news->player, news->what, news->one, news->two, news->more);
    calls.end(news->more);
    calls.letGo(Counted(news->player), news);
    free(news);
  }
  return 0;
}

/** Puts the queue between the player and the app; once, before there is a player. */
JNIEXPORT jboolean JNICALL Java_engine_Native_playerNews(JNIEnv* env, jclass c) {
  void* media = dlopen("libmedia.so", RTLD_NOW);
  void* utils = dlopen("libutils.so", RTLD_NOW);
  void* binder = dlopen("libbinder.so", RTLD_NOW);
  if (!media || !utils || !binder) {
    LOGE("no libraries for players: %s", dlerror());
    return JNI_FALSE;
  }
  void** table = dlsym(media, "_ZTVN7android11MediaPlayerE");
  void* notify = dlsym(media, "_ZN7android11MediaPlayer6notifyEiiiPKNS_6ParcelE");
  *(void**)&calls.hold = dlsym(utils, "_ZNK7android7RefBase9incStrongEPKv");
  *(void**)&calls.letGo = dlsym(utils, "_ZNK7android7RefBase9decStrongEPKv");
  *(void**)&calls.make = dlsym(binder, "_ZN7android6ParcelC1Ev");
  *(void**)&calls.end = dlsym(binder, "_ZN7android6ParcelD1Ev");
  *(void**)&calls.size = dlsym(binder, "_ZNK7android6Parcel8dataSizeEv");
  *(void**)&calls.append = dlsym(binder, "_ZN7android6Parcel10appendFromEPKS0_mm");
  *(void**)&calls.rewind = dlsym(binder, "_ZNK7android6Parcel15setDataPositionEm");
  if (!table || !notify || !calls.hold || !calls.letGo || !calls.make || !calls.end || !calls.size ||
      !calls.append || !calls.rewind) {
    LOGE("players of another shape: %p %p, %p %p, %p %p %p %p %p", table, notify, calls.hold, calls.letGo,
         calls.make, calls.end, calls.size, calls.append, calls.rewind);
    return JNI_FALSE;
  }
  // The table begins with places of bases; the functions of IMediaPlayerClient are the first ones.
  int at = 0;
  while (at < 40 && table[at] != notify) at++;
  if (at == 40) {
    LOGE("MediaPlayer's table has no notify");
    return JNI_FALSE;
  }
  pthread_t thread;
  if (pthread_create(&thread, 0, Tell, 0)) return JNI_FALSE;
  pthread_detach(thread);
  g_notify = (Notify)notify;
  void* page = (void*)((uintptr_t)&table[at] & ~4095ul);
  if (mprotect(page, 4096, PROT_READ | PROT_WRITE)) return JNI_FALSE;
  table[at] = (void*)Later;
  mprotect(page, 4096, PROT_READ);  // as the linker leaves it
  return JNI_TRUE;
}
