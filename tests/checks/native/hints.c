// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Asks for the manager of performance hints as games do, from a thread of native code.
#include <android/sensor.h>
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <semaphore.h>
#include <stdint.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

typedef struct {
  void* (*get)(void);
  void* (*create)(void*, const int32_t*, size_t, int64_t);
  int (*report)(void*, int64_t);
  void (*close)(void*);
  void* manager;
  int sensors;
  int error;
  JavaVM* vm;
  sem_t done;
} Hints;

static void* Ask(void* argument) {
  Hints* h = argument;
  h->manager = h->get();
  const int32_t thread = gettid();
  void* session = h->manager ? h->create(h->manager, &thread, 1, 16666666) : NULL;
  if (session) {  // (else this phone takes no hints)
    h->error = h->report(session, 10000000);
    h->close(session);
  }
  // Another service, which was there before this one.
  ASensorList list;
  h->sensors = ASensorManager_getSensorList(ASensorManager_getInstanceForPackage("org.example.checks"), &list);
  // The thread may be one of Java for a while, as the app wants, and it calls again after that.
  JNIEnv* mine;
  if ((*h->vm)->AttachCurrentThread(h->vm, &mine, NULL) == JNI_OK) (*h->vm)->DetachCurrentThread(h->vm);
  if (h->sensors >= 0) h->sensors = ASensorManager_getSensorList(ASensorManager_getInstanceForPackage("org.example.checks"), &list);
  sem_post(&h->done);
  return NULL;
}

JNIEXPORT jstring JNICALL Java_org_example_checks_ChecksActivity_askForHints(JNIEnv* env, jclass type) {
  // (They are newer than the oldest Android that this app is for.)
  void* library = dlopen("libandroid.so", RTLD_NOW);
  Hints* h = calloc(1, sizeof *h);
  h->get = (void* (*)(void))dlsym(library, "APerformanceHint_getManager");
  h->create = (void* (*)(void*, const int32_t*, size_t, int64_t))dlsym(library, "APerformanceHint_createSession");
  h->report = (int (*)(void*, int64_t))dlsym(library, "APerformanceHint_reportActualWorkDuration");
  h->close = (void (*)(void*))dlsym(library, "APerformanceHint_closeSession");
  if (!h->get || !h->create || !h->report || !h->close) return (*env)->NewStringUTF(env, "libandroid.so lacks them");
  (*env)->GetJavaVM(env, &h->vm);
  sem_init(&h->done, 0, 0);
  pthread_t thread;
  struct timespec until;
  clock_gettime(CLOCK_REALTIME, &until);
  until.tv_sec += 20;
  pthread_create(&thread, NULL, Ask, h);
  if (sem_timedwait(&h->done, &until)) return (*env)->NewStringUTF(env, "it waits without an end");  // (and h stays)
  pthread_join(thread, NULL);
  sem_destroy(&h->done);
  const char* wrong = h->manager == NULL ? "no manager" : h->error ? "a report was refused" : h->sensors < 0 ? "no list of sensors" : NULL;
  free(h);
  return wrong ? (*env)->NewStringUTF(env, wrong) : NULL;
}
