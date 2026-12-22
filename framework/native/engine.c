// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Starts Android's native framework code in this process, and gives the calls
// that would reach other parts of a phone (the screen, the touch panel) to
// engine.Hooks in Java.
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <stdatomic.h>
#include <string.h>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "engine", __VA_ARGS__)

static jclass g_hooks;

// ---------------------------------------------------------------- simple ones
// They fit native methods with any parameters.  Whole numbers and pointers are
// returned in one register, and floating point numbers in another.
__attribute__((naked)) static void Zero(void) { __asm__("xorl %eax, %eax\nxorps %xmm0, %xmm0\nret"); }
static jlong One(void) { return 1; }
static jlong First(JNIEnv* env, jclass c, jlong first) { return first; }
static jlong NewId(void) {
  static atomic_long next = 0x1000;
  return atomic_fetch_add(&next, 16);
}
static void Nothing(void* p) {}
static jlong Finalizer(void) { return (jlong)&Nothing; }

// ---------------------------------------------------------------- those in Java
#define HOOK(kind, result, name, signature, parameters, ...)                              \
  static result name parameters {                                                         \
    static jmethodID id;                                                                  \
    if (!id) id = (*env)->GetStaticMethodID(env, g_hooks, #name, signature);              \
    return (*env)->CallStatic##kind##Method(env, g_hooks, id, __VA_ARGS__);               \
  }
HOOK(Long, jlong, lockCanvas, "(JLandroid/graphics/Canvas;Landroid/graphics/Rect;)J",
     (JNIEnv* env, jclass c, jlong s, jobject canvas, jobject dirty), s, canvas, dirty)
HOOK(Void, void, unlockCanvas, "(JLandroid/graphics/Canvas;)V",
     (JNIEnv* env, jclass c, jlong s, jobject canvas), s, canvas)
HOOK(Int, jint, surfaceWidth, "(J)I", (JNIEnv* env, jclass c, jlong s), s)
HOOK(Int, jint, surfaceHeight, "(J)I", (JNIEnv* env, jclass c, jlong s), s)
HOOK(Object, jobject, queueSurface, "(JZ)Landroid/view/Surface;",
     (JNIEnv* env, jclass c, jlong q, jboolean handle), q, handle)
HOOK(Void, void, queueUpdate, "(JJJJI)V",
     (JNIEnv* env, jclass c, jlong q, jlong s, jlong w, jlong h, jint format), q, s, w, h, format)
HOOK(Boolean, jboolean, queueIsSame, "(JJ)Z", (JNIEnv* env, jclass c, jlong q, jlong s), q, s)
HOOK(Long, jlong, frameReceiver, "(Ljava/lang/ref/WeakReference;)J",
     (JNIEnv* env, jclass c, jobject receiver), receiver)
HOOK(Void, void, scheduleFrame, "(J)V", (JNIEnv* env, jclass c, jlong r), r)
HOOK(Object, jobject, latestFrame, "(J)Ljava/lang/Object;", (JNIEnv* env, jclass c, jlong r), r)
HOOK(Long, jlong, inputReceiver, "(Ljava/lang/ref/WeakReference;Landroid/view/InputChannel;)J",
     (JNIEnv* env, jclass c, jobject receiver, jobject channel), receiver, channel)
HOOK(Void, void, inputDisposed, "(J)V", (JNIEnv* env, jclass c, jlong r), r)

static const struct { const char* name; void* function; } kFunctions[] = {
#define F(name) {#name, (void*)name}
    F(Zero), F(One), F(First), F(NewId), F(Finalizer), F(lockCanvas), F(unlockCanvas),
    F(surfaceWidth), F(surfaceHeight), F(queueSurface), F(queueUpdate), F(queueIsSame),
    F(frameReceiver), F(scheduleFrame), F(latestFrame), F(inputReceiver), F(inputDisposed),
};

// Makes `function` the code of a native method.
JNIEXPORT void JNICALL Java_engine_Native_replace(JNIEnv* env, jclass c, jclass where, jstring name,
                                                  jstring signature, jstring function) {
  const char* n = (*env)->GetStringUTFChars(env, name, 0);
  const char* s = (*env)->GetStringUTFChars(env, signature, 0);
  const char* f = (*env)->GetStringUTFChars(env, function, 0);
  void* code = 0;
  for (size_t i = 0; i < sizeof(kFunctions) / sizeof(kFunctions[0]); i++) {
    if (!strcmp(kFunctions[i].name, f)) code = kFunctions[i].function;
  }
  JNINativeMethod method = {(char*)n, (char*)s, code};
  if (!code || (*env)->RegisterNatives(env, where, &method, 1) != 0) LOGE("cannot replace %s%s", n, s);
  (*env)->ReleaseStringUTFChars(env, name, n);
  (*env)->ReleaseStringUTFChars(env, signature, s);
  (*env)->ReleaseStringUTFChars(env, function, f);
}

JNIEXPORT void JNICALL Java_engine_Native_setStatic(JNIEnv* env, jclass c, jclass where, jstring name,
                                                    jstring signature, jobject value) {
  const char* n = (*env)->GetStringUTFChars(env, name, 0);
  const char* s = (*env)->GetStringUTFChars(env, signature, 0);
  jfieldID field = (*env)->GetStaticFieldID(env, where, n, s);
  if (field) (*env)->SetStaticObjectField(env, where, field, value);
  (*env)->ReleaseStringUTFChars(env, name, n);
  (*env)->ReleaseStringUTFChars(env, signature, s);
}

JNIEXPORT jlong JNICALL Java_engine_Native_nothing(JNIEnv* env, jclass c) { return Finalizer(); }

JNIEXPORT jint JNICALL Java_engine_Native_start(JNIEnv* env, jclass c) {
  g_hooks = (*env)->NewGlobalRef(env, (*env)->FindClass(env, "engine/Hooks"));
  void* runtime = dlopen("libandroid_runtime.so", RTLD_NOW | RTLD_GLOBAL);
  if (!runtime) {
    LOGE("%s", dlerror());
    return -1;
  }
  JavaVM** vm = dlsym(runtime, "_ZN7android14AndroidRuntime7mJavaVME");
  jint (*registerAll)(JNIEnv*) = dlsym(runtime, "registerFrameworkNatives");
  if (!vm || !registerAll) {
    LOGE("libandroid_runtime.so: vm %p, register %p", vm, registerAll);
    return -2;
  }
  (*env)->GetJavaVM(env, vm);
  return registerAll(env);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) { return JNI_VERSION_1_6; }
