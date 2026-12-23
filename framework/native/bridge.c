// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// ART's way to code for another processor.  Android starts its translator in the
// process of an app that needs it; here ART starts before anybody knows which app
// it is.  So ART gets this small library, which starts the real translator
// (libberberis_arm64.so) once somebody asks for a library for ARM64.  Apps that
// have none pay nothing.
//
// The order of the functions is that of NativeBridgeCallbacks in AOSP's
// art/libnativebridge/include/nativebridge/native_bridge.h.

#include <android/log.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "bridge", __VA_ARGS__)
#define TRANSLATOR "/system/lib64/libberberis_arm64.so"

typedef struct Space Space;  // native_bridge_namespace_t

typedef struct {
  uint32_t version;
  bool (*initialize)(const void* runtime, const char* folder, const char* isa);
  void* (*load)(const char* path, int flags);
  void* (*trampoline)(void* handle, const char* name, const char* shorty, uint32_t length);
  bool (*supported)(const char* path);
  const void* (*environment)(const char* isa);
  bool (*compatible)(uint32_t version);
  void* (*signal_handler)(int signal);
  int (*unload)(void* handle);
  const char* (*error)(void);
  bool (*path_supported)(const char* path);
  bool (*anonymous)(const char* names, const char* path);
  Space* (*create)(const char* name, const char* path, const char* default_path, uint64_t type,
                   const char* permitted, Space* parent);
  bool (*link)(Space* from, Space* to, const char* names);
  void* (*load_in)(const char* path, int flags, Space* space);
  Space* (*vendor)(void);
  Space* (*exported)(const char* name);
  void (*before_fork)(void);
  void* (*trampoline_for)(void* handle, const char* name, const char* shorty, uint32_t length, int type);
  void* (*trampoline_for_pointer)(const void* method, const char* shorty, uint32_t length, int type);
  bool (*is_translated)(const void* method);
} Bridge;

static const void* g_runtime;
static const Bridge* g_real;  // once it runs
static pthread_once_t g_once = PTHREAD_ONCE_INIT;

static void Start(void) {
  void* library = dlopen(TRANSLATOR, RTLD_NOW);
  const Bridge* real = library ? dlsym(library, "NativeBridgeItf") : NULL;
  if (!real) {
    LOG("no translator: %s", dlerror());
    return;
  }
  if (real->version < 8) {
    LOG("the translator is too old: %u", real->version);
    return;
  }
  // (Main gives the folder of the app.)
  if (!real->initialize(g_runtime, getenv("ENGINE_CODE_CACHE"), "arm64")) {
    LOG("the translator did not start");
    return;
  }
  __atomic_store_n(&g_real, real, __ATOMIC_RELEASE);
  LOG("the translator runs");
}

static const Bridge* Real(void) {
  pthread_once(&g_once, Start);
  return g_real;
}

static const Bridge* Running(void) { return __atomic_load_n(&g_real, __ATOMIC_ACQUIRE); }

static bool Initialize(const void* runtime, const char* folder, const char* isa) {
  g_runtime = runtime;
  return true;
}
// Apps catch the error of a library that does not load, and stop later with another one.  So it is
// told here, and kept for ART, since the translator tells it only once.
static char g_why[1024];
static void* Told(void* handle, const char* path) {
  if (!handle && Running()) {
    const char* why = g_real->error();
    strlcpy(g_why, why ? why : "no reason was given", sizeof g_why);
    __android_log_print(ANDROID_LOG_WARN, "bridge", "%s does not load: %s", path, g_why);
  }
  return handle;
}
static void* Load(const char* path, int flags) { return Real() ? Told(g_real->load(path, flags), path) : NULL; }
static void* TrampolineFor(void* handle, const char* name, const char* shorty, uint32_t length, int type) {
  return Real() ? g_real->trampoline_for(handle, name, shorty, length, type) : NULL;
}
static void* Trampoline(void* handle, const char* name, const char* shorty, uint32_t length) {
  return TrampolineFor(handle, name, shorty, length, 1);
}
static bool PathSupported(const char* path) {
  return path && strstr(path, "/lib/arm64") && access(TRANSLATOR, R_OK) == 0;
}
static bool Supported(const char* path) { return PathSupported(path); }
static const void* Environment(const char* isa) { return NULL; }
static bool Compatible(uint32_t version) { return version >= 2 && version <= 8; }
static void* SignalHandler(int signal) { return NULL; }
static int Unload(void* handle) { return Running() ? g_real->unload(handle) : 0; }
static const char* Error(void) {
  if (!Running()) return "there is no translator for ARM64 code";
  return g_why[0] ? g_why : g_real->error();
}
static bool Anonymous(const char* names, const char* path) { return Real() && g_real->anonymous(names, path); }
static Space* Create(const char* name, const char* path, const char* default_path, uint64_t type,
                     const char* permitted, Space* parent) {
  return Real() ? g_real->create(name, path, default_path, type, permitted, parent) : NULL;
}
static bool Link(Space* from, Space* to, const char* names) { return Real() && g_real->link(from, to, names); }
static void* LoadIn(const char* path, int flags, Space* space) {
  return Real() ? Told(g_real->load_in(path, flags, space), path) : NULL;
}
static Space* Exported(const char* name) {
  // (The engine has all of the system in "default"; see tools/ld.config.txt.)
  return strcmp(name, "default") == 0 && Real() ? g_real->exported(name) : NULL;
}
static Space* Vendor(void) { return NULL; }
static void BeforeFork(void) {}
static void* TrampolineForPointer(const void* method, const char* shorty, uint32_t length, int type) {
  return Running() ? g_real->trampoline_for_pointer(method, shorty, length, type) : (void*)method;
}
static bool IsTranslated(const void* method) { return Running() && g_real->is_translated(method); }

__attribute__((visibility("default"))) const Bridge NativeBridgeItf = {
    8, Initialize, Load, Trampoline, Supported, Environment, Compatible, SignalHandler, Unload, Error,
    PathSupported, Anonymous, Create, Link, LoadIn, Vendor, Exported, BeforeFork, TrampolineFor,
    TrampolineForPointer, IsTranslated};
