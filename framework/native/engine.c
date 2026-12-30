// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Starts Android's native framework code in this process, and gives the calls
// that would reach other parts of a phone (the screen, the touch panel) to
// engine.Hooks in Java.
#define _GNU_SOURCE
#include <android/bitmap.h>
#include <android/hardware_buffer.h>
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <link.h>
#include <malloc.h>
#include <pthread.h>
#include <signal.h>
#include <media/NdkImage.h>
#include <media/NdkImageReader.h>
#include <time.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <sys/system_properties.h>
#include <sys/wait.h>
#include <unistd.h>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "engine", __VA_ARGS__)

static jclass g_hooks, g_layers;
static JavaVM* g_vm;

// ---------------------------------------------------------------- simple ones
// They fit native methods with any parameters.  Whole numbers and pointers are
// returned in one register, and floating point numbers in another.
__attribute__((naked)) static void Zero(void) { __asm__("xorl %eax, %eax\nxorps %xmm0, %xmm0\nret"); }
static jlong One(void) { return 1; }
static jint FullKeyboard(void) { return 4; }  // KeyCharacterMap.FULL
static jlong First(JNIEnv* env, jclass c, jlong first) { return first; }
// The numbers that stand for native objects are none that an address can be, and tell what they are.
#define KIND(id) ((uint64_t)(id) >> 56)
enum { kOther = 0x7A, kLayer = 0x7B };  // (kLayer: also in Layers.java)
static jlong NewId(void) {
  static atomic_long next = (long)kOther << 56;
  return atomic_fetch_add(&next, 16) + 16;
}
static void Nothing(void* p) {}
static jlong Finalizer(void) { return (jlong)&Nothing; }

// ---------------------------------------------------------------- those in Java
// A JNIEnv on any thread, also on one that Java does not know yet.
static pthread_key_t g_attached;
static void Leave(void* ignored) { (*g_vm)->DetachCurrentThread(g_vm); }
static void MakeKey(void) { pthread_key_create(&g_attached, Leave); }
static jint EnvHere(JavaVM* ignored, void** env, jint version) {
  static pthread_once_t once = PTHREAD_ONCE_INIT;
  jint result = (*g_vm)->GetEnv(g_vm, env, version);
  if (result != JNI_EDETACHED) return result;
  pthread_once(&once, MakeKey);
  char name[16] = "native";
  prctl(PR_GET_NAME, name);  // (it keeps its name: Java gives the thread the one that it is told)
  JavaVMAttachArgs facts = {JNI_VERSION_1_6, name, 0};
  result = (*g_vm)->AttachCurrentThreadAsDaemon(g_vm, (JNIEnv**)env, &facts);
  if (result == JNI_OK) pthread_setspecific(g_attached, g_vm);
  return result;
}

// The JavaVM that AndroidRuntime has.  Services such as the media player are in this process and not in one
// of their own, so their threads call Java directly, and Java has to know them first.
static jint RuntimeDestroy(JavaVM* ignored) { return JNI_ERR; }
static jint RuntimeAttach(JavaVM* ignored, JNIEnv** env, void* facts) { return (*g_vm)->AttachCurrentThread(g_vm, env, facts); }
static jint RuntimeDetach(JavaVM* ignored) { return (*g_vm)->DetachCurrentThread(g_vm); }
static jint RuntimeDaemon(JavaVM* ignored, JNIEnv** env, void* facts) {
  return (*g_vm)->AttachCurrentThreadAsDaemon(g_vm, env, facts);
}
static const struct JNIInvokeInterface kRuntime = {.DestroyJavaVM = RuntimeDestroy, .AttachCurrentThread = RuntimeAttach,
    .DetachCurrentThread = RuntimeDetach, .GetEnv = EnvHere, .AttachCurrentThreadAsDaemon = RuntimeDaemon};
static const struct JNIInvokeInterface* g_runtime = &kRuntime;

// On a phone the services are in another process, and so any thread may call them.  Here they are objects of Java in
// this one, and Android's code asks the JavaVM for the JNIEnv of whoever calls: a thread that Java does not know yet
// becomes one of its threads then.  An app that asks is told the truth, as it attaches and detaches by the answer.
static uintptr_t g_android, g_android_end;  // libandroid_runtime.so
static jint (*g_get_env)(JavaVM*, void**, jint);

static int AndroidPart(struct dl_phdr_info* info, size_t size, void* ignored) {
  const char* name = info->dlpi_name ? strrchr(info->dlpi_name, '/') : 0;
  if (!name || strcmp(name, "/libandroid_runtime.so")) return 0;
  g_android = info->dlpi_addr;
  for (int i = 0; i < info->dlpi_phnum; i++) {
    const ElfW(Phdr)* part = &info->dlpi_phdr[i];
    const uintptr_t end = info->dlpi_addr + part->p_vaddr + part->p_memsz;
    if (part->p_type == PT_LOAD && end > g_android_end) g_android_end = end;
  }
  return 1;
}

static jint GetEnvOf(JavaVM* vm, void** env, jint version) {
  const uintptr_t who = (uintptr_t)__builtin_return_address(0);
  const jint result = g_get_env(vm, env, version);
  return result == JNI_EDETACHED && who >= g_android && who < g_android_end ? EnvHere(vm, env, version) : result;
}

static void KnowJava(JNIEnv* env) {
  static struct JNIInvokeInterface table;
  if (g_vm) return;
  (*env)->GetJavaVM(env, &g_vm);
  dlopen("libandroid_runtime.so", RTLD_NOW | RTLD_GLOBAL);
  if (!dl_iterate_phdr(AndroidPart, 0)) LOGE("no libandroid_runtime.so: services are only for threads of Java");
  table = **g_vm;
  g_get_env = table.GetEnv;
  table.GetEnv = GetEnvOf;
  *g_vm = &table;
}

#define HOOK_IN(where, kind, result, name, method, signature, parameters, ...)            \
  static result name parameters {                                                         \
    static jmethodID id;                                                                  \
    if (!id) id = (*env)->GetStaticMethodID(env, where, method, signature);               \
    return (*env)->CallStatic##kind##Method(env, where, id, ##__VA_ARGS__);               \
  }
#define HOOK(kind, result, name, signature, parameters, ...) \
  HOOK_IN(g_hooks, kind, result, name, #name, signature, parameters, __VA_ARGS__)
#define LAYER(kind, result, name, method, signature, parameters, ...) \
  HOOK_IN(g_layers, kind, result, name, method, signature, parameters, ##__VA_ARGS__)
#define TX JNIEnv *env, jclass c, jlong t, jlong s
LAYER(Void, void, layerLetGo, "letGo", "(J)V", (JNIEnv* env, jclass c, jlong s), s)
LAYER(Long, jlong, layerCopy, "copy", "(J)J", (JNIEnv* env, jclass c, jlong s), s)
LAYER(Long, jlong, layerMirror, "create", "(IJ)J", (JNIEnv* env, jclass c, jlong s), 0, (jlong)0)
// Frees the native object of a Java object.  Where ours are only numbers, some
// classes still hold the function that frees a real one.
static void Free(JNIEnv* env, jclass c, jlong function, jlong object) {
  if (KIND(object) == kLayer) {
    layerLetGo(env, c, object);
  } else if (KIND(object) != kOther && object >= 0x10000000) {  // (such as the 1 of One)
    ((void (*)(void*))function)((void*)object);
  }
}
LAYER(Long, jlong, layerCreate, "create", "(IJ)J",
      (JNIEnv* env, jclass c, jobject session, jstring name, jint w, jint h, jint format, jint flags, jlong parent,
       jobject facts), flags, parent)
LAYER(Void, void, layerOrder, "order", "(JI)V", (TX, jint z), s, z)
LAYER(Void, void, layerBeside, "order", "(JJI)V", (TX, jlong beside, jint z), s, beside, z)
LAYER(Void, void, layerPlace, "place", "(JFF)V", (TX, jfloat x, jfloat y), s, x, y)
LAYER(Void, void, layerScale, "matrix", "(JFFFF)V", (TX, jfloat x, jfloat y), s, x, 0.0, 0.0, y)
LAYER(Void, void, layerMatrix, "matrix", "(JFFFF)V", (TX, jfloat dsdx, jfloat dtdx, jfloat dtdy, jfloat dsdy),
      s, dsdx, dtdx, dtdy, dsdy)
LAYER(Void, void, layerAlpha, "alpha", "(JF)V", (TX, jfloat alpha), s, alpha)
LAYER(Void, void, layerFlags, "flags", "(JII)V", (TX, jint flags, jint mask), s, flags, mask)
LAYER(Void, void, layerWindowCrop, "crop", "(JFFFF)V", (TX, jint left, jint top, jint right, jint bottom),
      s, (double)left, (double)top, (double)right, (double)bottom)
LAYER(Void, void, layerCrop, "crop", "(JFFFF)V", (TX, jfloat left, jfloat top, jfloat right, jfloat bottom),
      s, left, top, right, bottom)
LAYER(Void, void, layerColor, "color", "(J[F)V", (TX, jfloatArray color), s, color)
LAYER(Void, void, layerParent, "parent", "(JJ)V", (TX, jlong parent), s, parent)
LAYER(Long, jlong, queueCreate, "queueCreate", "()J", (JNIEnv* env, jclass c, jstring name, jboolean update))
LAYER(Void, void, queueDestroy, "queueDestroy", "(J)V", (JNIEnv* env, jclass c, jlong q), q)
LAYER(Object, jobject, queueSurface, "queueSurface", "(J)Landroid/view/Surface;",
      (JNIEnv* env, jclass c, jlong q, jboolean handle), q)
LAYER(Void, void, queueUpdate, "queueUpdate", "(JJJJ)V",
      (JNIEnv* env, jclass c, jlong q, jlong s, jlong w, jlong h, jint format), q, s, w, h)
LAYER(Boolean, jboolean, queueIsSame, "queueIsSame", "(JJ)Z", (JNIEnv* env, jclass c, jlong q, jlong s), q, s)
LAYER(Long, jlong, queueWindowOf, "queueWindow", "(JJ)J", (JNIEnv* env, jclass c, jlong own, jlong q), q, own)
LAYER(Object, jobject, queueChanges, "changes", "()Landroid/view/SurfaceControl$Transaction;",
      (JNIEnv* env, jclass c, jlong renderer, jlong frame))

// ---------------------------------------------------------------- pictures that arrive
#define MEDIA(F) F(AImageReader_newWithUsage) F(AImageReader_getWindow) F(AImageReader_setImageListener) \
  F(AImageReader_acquireNextImage) F(AImageReader_delete) F(AImage_getHardwareBuffer) F(AImage_getCropRect) F(AImage_getTimestamp) \
  F(AImage_delete)
#define FIELD(name) __typeof__(&name) name;
static struct { MEDIA(FIELD) } media;
static struct {
  void (*describe)(const AHardwareBuffer*, AHardwareBuffer_Desc*);
  int (*lock)(AHardwareBuffer*, uint64_t, int32_t, const ARect*, void**);
  int (*unlock)(AHardwareBuffer*, int32_t*);
  jobject (*toSurface)(JNIEnv*, ANativeWindow*);
  int (*lockPixels)(JNIEnv*, jobject, void**);
  int (*unlockPixels)(JNIEnv*, jobject);
} calls;

static void FindCalls(void) {
  if (media.AImage_delete) return;
  void* library = dlopen("libmediandk.so", RTLD_NOW);
  if (!library) LOGE("%s", dlerror());
#define FIND(name) media.name = (__typeof__(&name))dlsym(library, #name);
  MEDIA(FIND)
  void* w = dlopen("libnativewindow.so", RTLD_NOW);
  *(void**)&calls.describe = dlsym(w, "AHardwareBuffer_describe");
  *(void**)&calls.lock = dlsym(w, "AHardwareBuffer_lock");
  *(void**)&calls.unlock = dlsym(w, "AHardwareBuffer_unlock");
  *(void**)&calls.toSurface = dlsym(dlopen("libandroid.so", RTLD_NOW), "ANativeWindow_toSurface");
  void* g = dlopen("libjnigraphics.so", RTLD_NOW);
  *(void**)&calls.lockPixels = dlsym(g, "AndroidBitmap_lockPixels");
  *(void**)&calls.unlockPixels = dlsym(g, "AndroidBitmap_unlockPixels");
}

static const int kHolder;  // the name by which a reference is held
static uint32_t Mix(uint32_t rgb) { return rgb | 0xFF000000; }

static void CopyRow(uint32_t* to, const uint8_t* from, int width, uint32_t format) {
  switch (format) {
    case AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM: memcpy(to, from, 4 * width); break;
    case AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM:
      for (int x = 0; x < width; x++) to[x] = Mix(((const uint32_t*)from)[x]);
      break;
    case AHARDWAREBUFFER_FORMAT_R8G8B8_UNORM:
      for (int x = 0; x < width; x++) to[x] = Mix(from[3 * x] | from[3 * x + 1] << 8 | from[3 * x + 2] << 16);
      break;
    case AHARDWAREBUFFER_FORMAT_R5G6B5_UNORM:
      for (int x = 0; x < width; x++) {
        const uint32_t v = ((const uint16_t*)from)[x], r = v >> 11, g = v >> 5 & 63, b = v & 31;
        to[x] = Mix((r << 3 | r >> 2) | (g << 2 | g >> 4) << 8 | (b << 3 | b >> 2) << 16);
      }
      break;
    default: memset(to, 0, 4 * width);
  }
}

static uint32_t Clamp(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

// Video: brightness for each dot, and colours for every four (BT.601).
static void CopyYuv(uint32_t* to, const uint8_t* all, const AHardwareBuffer_Desc* d, int left, int row, int width) {
  const int planar = d->format == 0x32315659, stride = d->stride;
  const int half = planar ? (stride / 2 + 15) & ~15 : stride, step = planar ? 1 : 2;
  const uint8_t *second = all + (size_t)stride * d->height, *u = second, *v = second + 1;
  if (d->format == 0x11) u = second + 1, v = second;
  if (planar) v = second, u = second + (size_t)half * ((d->height + 1) / 2);
  for (int x = left; x < left + width; x++) {
    const int l = 298 * (all[(size_t)stride * row + x] - 16) + 128;
    const size_t at = (size_t)half * (row / 2) + x / 2 * step;
    const int cb = u[at] - 128, cr = v[at] - 128;
    to[x - left] = Mix(Clamp((l + 409 * cr) >> 8) | Clamp((l - 100 * cb - 208 * cr) >> 8) << 8 | Clamp((l + 516 * cb) >> 8) << 16);
  }
}

// AImageReader_delete waits for the thread that calls Arrived, and holds a lock
// that Arrived needs.  So once "closed" is there, Arrived does not touch the reader.
struct Feed {
  jlong queue;
  pthread_mutex_t lock;
  int closed;
  AImage* next;  // that was taken already, and whose time had not come
};

// A player hands over a picture before its time, and says when that is.  How long until then, or 0: now, or no time that
// can be meant (SurfaceFlinger does not wait for one that is more than a second away either).
static int64_t Until(AImage* image) {
  int64_t when = 0;
  struct timespec now;
  if (media.AImage_getTimestamp(image, &when) != AMEDIA_OK) return 0;
  clock_gettime(CLOCK_MONOTONIC, &now);
  when -= now.tv_sec * 1000000000LL + now.tv_nsec;
  return when > 0 && when < 1000000000 ? when : 0;
}

// The one that is to be seen next.  Those are left out after which another one's time has come, too.
static AImage* Take(struct Feed* feed, AImageReader* reader) {
  AImage *image = feed->next, *next = 0;
  feed->next = 0;
  if (!image && media.AImageReader_acquireNextImage(reader, &image) != AMEDIA_OK) return 0;
  while (image && !Until(image) && media.AImageReader_acquireNextImage(reader, &next) == AMEDIA_OK && next) {
    if (Until(next)) {
      feed->next = next;  // (Arrived is called for each: this one's turn comes)
      break;
    }
    media.AImage_delete(image);
    image = next;
    next = 0;
  }
  return image;
}

static void Arrived(void* context, AImageReader* reader) {
  struct Feed* feed = context;
  int came = 0;
  JNIEnv* env = 0;
  if (EnvHere(0, (void**)&env, JNI_VERSION_1_6) != JNI_OK) return;
  static jmethodID room, arrived;
  if (!arrived) {
    room = (*env)->GetStaticMethodID(env, g_layers, "room", "(JII)Landroid/graphics/Bitmap;");
    arrived = (*env)->GetStaticMethodID(env, g_layers, "arrived", "(J)V");
  }
  AImage* image = 0;
  pthread_mutex_lock(&feed->lock);
  if (feed->closed || !(image = Take(feed, reader))) {
    pthread_mutex_unlock(&feed->lock);
    return;
  }
  AHardwareBuffer* buffer = 0;
  AHardwareBuffer_Desc d;
  AImageCropRect crop;
  void *from = 0, *to = 0;
  media.AImage_getCropRect(image, &crop);
  const int width = crop.right - crop.left, height = crop.bottom - crop.top;
  if (width > 0 && height > 0 && media.AImage_getHardwareBuffer(image, &buffer) == AMEDIA_OK &&
      !calls.lock(buffer, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, 0, &from)) {
    calls.describe(buffer, &d);
    const jobject bitmap = (*env)->CallStaticObjectMethod(env, g_layers, room, feed->queue, width, height);
    if (bitmap && !calls.lockPixels(env, bitmap, &to)) {
      const int size = d.format == AHARDWAREBUFFER_FORMAT_R5G6B5_UNORM ? 2 : d.format == AHARDWAREBUFFER_FORMAT_R8G8B8_UNORM ? 3 : 4;
      const int yuv = d.format == 0x11 || d.format == 0x23 || d.format == 0x32315659;
      for (int y = 0; y < height; y++) {
        uint32_t* line = (uint32_t*)to + (size_t)width * y;
        if (yuv) {
          CopyYuv(line, from, &d, crop.left, crop.top + y, width);
        } else {
          CopyRow(line, (uint8_t*)from + ((size_t)d.stride * (crop.top + y) + crop.left) * size, width, d.format);
        }
      }
      calls.unlockPixels(env, bitmap);
    }
    calls.unlock(buffer, 0);
    came = to != 0;
    if (bitmap) (*env)->DeleteLocalRef(env, bitmap);
  }
  const jlong queue = feed->queue;
  const int64_t wait = came ? Until(image) : 0;
  media.AImage_delete(image);
  pthread_mutex_unlock(&feed->lock);  // (the feed may be gone now)
  if (wait) nanosleep(&(struct timespec){0, wait}, 0);
  if (came && !(*env)->ExceptionCheck(env)) (*env)->CallStaticVoidMethod(env, g_layers, arrived, queue);
  if ((*env)->ExceptionCheck(env)) {
    (*env)->ExceptionDescribe(env);
    (*env)->ExceptionClear(env);
  }
}

JNIEXPORT jlongArray JNICALL Java_engine_Native_openReader(JNIEnv* env, jclass c, jint width, jint height, jlong queue) {
  FindCalls();
  AImageReader* reader = 0;
  ANativeWindow* window = 0;
  if (!media.AImageReader_newWithUsage ||
      media.AImageReader_newWithUsage(width, height, AIMAGE_FORMAT_RGBA_8888,
                                       AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY, 3, &reader) ||
      media.AImageReader_getWindow(reader, &window)) {
    LOGE("no queue of %dx%d", width, height);
    return 0;
  }
  struct Feed* feed = calloc(1, sizeof *feed);
  feed->queue = queue;
  pthread_mutex_init(&feed->lock, 0);
  AImageReader_ImageListener listener = {feed, Arrived};
  media.AImageReader_setImageListener(reader, &listener);
  // Its consumer can change the size later, but the library does not offer it.
  uintptr_t consumer = 0;
  const uintptr_t kind = (uintptr_t)dlsym(dlopen("libgui.so", RTLD_NOW), "_ZTVN7android18BufferItemConsumerE");
  uintptr_t* fields = (uintptr_t*)reader;
  for (int i = 1; kind && i < 48 && !consumer; i++) {
    const uintptr_t p = fields[i];
    if (p < 0x10000 || p & 7 || p >> 47) continue;
    int near = 0;  // to the window, where only pointers are
    for (int k = -1; k < 4; k++) near |= k != 0 && fields[i + k] == (uintptr_t)window;
    if (!near) continue;
    const uintptr_t table = *(uintptr_t*)p;
    if (table > kind && table < kind + 256) consumer = p;
  }
  if (!consumer) LOGE("the consumer of a queue was not found");
  const jlong all[4] = {(jlong)reader, (jlong)window, (jlong)consumer, (jlong)feed};
  const jlongArray result = (*env)->NewLongArray(env, 4);
  (*env)->SetLongArrayRegion(env, result, 0, 4, all);
  return result;
}

JNIEXPORT void JNICALL Java_engine_Native_resizeReader(JNIEnv* env, jclass c, jlongArray reader, jint width, jint height) {
  static int (*resize)(void*, uint32_t, uint32_t);
  if (!resize) resize = dlsym(dlopen("libgui.so", RTLD_NOW), "_ZN7android12ConsumerBase20setDefaultBufferSizeEjj");
  jlong all[3];
  (*env)->GetLongArrayRegion(env, reader, 0, 3, all);
  if (resize && all[2]) {
    resize((void*)all[2], width, height);
  } else {
    LOGE("a queue keeps its size");
  }
}

JNIEXPORT void JNICALL Java_engine_Native_closeReader(JNIEnv* env, jclass c, jlongArray reader) {
  jlong all[4];
  (*env)->GetLongArrayRegion(env, reader, 0, 4, all);
  struct Feed* feed = (struct Feed*)all[3];
  pthread_mutex_lock(&feed->lock);
  feed->closed = 1;
  if (feed->next) media.AImage_delete(feed->next);
  feed->next = 0;
  pthread_mutex_unlock(&feed->lock);
  media.AImageReader_delete((AImageReader*)all[0]);  // no more calls after it
  pthread_mutex_destroy(&feed->lock);
  free(feed);
}

JNIEXPORT jobject JNICALL Java_engine_Native_toSurface(JNIEnv* env, jclass c, jlong window) {
  return calls.toSurface(env, (ANativeWindow*)window);
}

// The native object of a Surface that writes to a queue.  "own" is the one it already has.
// It is not the address of the window: only android::Surface itself knows where that lies in it.
static jlong queueWindow(JNIEnv* env, jclass c, jlong own, jlong q) {
  static jfieldID field;
  static jclass kind;
  static void (*hold)(const void*, const void*);
  const jlong window = queueWindowOf(env, c, own, q);
  if (!window) return 0;
  if (!hold) {
    kind = (*env)->NewGlobalRef(env, (*env)->FindClass(env, "android/view/Surface"));
    field = (*env)->GetFieldID(env, kind, "mNativeObject", "J");
    hold = dlsym(dlopen("libutils.so", RTLD_NOW), "_ZNK7android7RefBase9incStrongEPKv");
  }
  const jobject surface = calls.toSurface(env, (ANativeWindow*)window);
  if (!surface) return 0;
  const jlong object = (*env)->GetLongField(env, surface, field);
  if (object != own) hold((void*)object, &kHolder);
  (*env)->DeleteLocalRef(env, surface);
  return object;
}

HOOK(Long, jlong, frameReceiver, "(Ljava/lang/ref/WeakReference;)J",
     (JNIEnv* env, jclass c, jobject receiver), receiver)
HOOK(Void, void, scheduleFrame, "(J)V", (JNIEnv* env, jclass c, jlong r), r)
HOOK(Object, jobject, latestFrame, "(J)Ljava/lang/Object;", (JNIEnv* env, jclass c, jlong r), r)
HOOK(Long, jlong, inputReceiver, "(Ljava/lang/ref/WeakReference;Landroid/view/InputChannel;)J",
     (JNIEnv* env, jclass c, jobject receiver, jobject channel), receiver, channel)
HOOK(Void, void, inputDisposed, "(J)V", (JNIEnv* env, jclass c, jlong r), r)
HOOK(Long, jlong, frameObserver, "(J)J", (JNIEnv* env, jclass c, jlong r), r)

// ---------------------------------------------------------------- other programs
// java.lang.UNIXProcess, with vfork: fork would copy the memory, which Windows cannot do.
static int Pipe(int wanted, int pipe[2]) {
  pipe[0] = pipe[1] = -1;
  return wanted == -1 ? pipe2(pipe, O_CLOEXEC) : 0;
}

static char** Split(char* block, int count, char* first) {
  char** out = calloc(count + 2, sizeof(char*));
  int n = 0;
  if (first) out[n++] = first;
  for (int i = 0; i < count; i++, block += strlen(block) + 1) out[n++] = block;
  return out;
}

static char* Bytes(JNIEnv* env, jbyteArray from) {
  const jsize n = from ? (*env)->GetArrayLength(env, from) : 0;
  char* out = calloc(n + 1, 1);
  if (from) (*env)->GetByteArrayRegion(env, from, 0, n, (jbyte*)out);
  return out;
}

static jint startProcess(JNIEnv* env, jobject self, jbyteArray program, jbyteArray words, jint word_count,
                         jbyteArray environment, jint environment_count, jbyteArray folder, jintArray files,
                         jboolean together) {
  jint fd[3];
  int in[2], out[2], err[2] = {-1, -1};
  (*env)->GetIntArrayRegion(env, files, 0, 3, fd);
  volatile int failed = 0;
  if (Pipe(fd[0], in) || Pipe(fd[1], out) || (!together && Pipe(fd[2], err))) failed = errno;
  char *name = Bytes(env, program), *word_block = Bytes(env, words), *env_block = Bytes(env, environment),
       *place = folder ? Bytes(env, folder) : 0;
  char **argv = Split(word_block, word_count, name), **envp = environment ? Split(env_block, environment_count, 0) : environ;
  const char* path = getenv("PATH");
  char full[4096];
  const pid_t pid = failed ? -1 : vfork();
  if (pid == 0) {
    dup2(in[0] == -1 ? fd[0] : in[0], 0);
    dup2(out[1] == -1 ? fd[1] : out[1], 1);
    dup2(together ? 1 : err[1] == -1 ? fd[2] : err[1], 2);
    syscall(436, 3, ~0u, 4);  // close_range, at exec
    if (place && chdir(place)) {
      failed = errno;
      _exit(127);
    }
    if (strchr(name, '/')) {
      execve(name, argv, envp);
      failed = errno;
      _exit(127);
    }
    int denied = 0;
    for (const char* at = path ? path : "/system/bin"; *at;) {
      const size_t n = strcspn(at, ":");
      if (n && n + strlen(name) + 2 < sizeof full) {
        memcpy(full, at, n);
        full[n] = '/';
        strcpy(full + n + 1, name);
        execve(full, argv, envp);
        if (errno == EACCES) denied = 1;
      }
      at += n + (at[n] == ':');
    }
    failed = denied ? EACCES : ENOENT;
    _exit(127);
  }
  if (pid < 0 && !failed) failed = errno;
  if (pid > 0 && failed) waitpid(pid, 0, 0);
  if (in[0] != -1) close(in[0]);
  if (out[1] != -1) close(out[1]);
  if (err[1] != -1) close(err[1]);
  if (failed) {
    if (in[1] != -1) close(in[1]);
    if (out[0] != -1) close(out[0]);
    if (err[0] != -1) close(err[0]);
    char text[200];
    snprintf(text, sizeof text, "error=%d, %s", failed, strerror(failed));
    (*env)->ThrowNew(env, (*env)->FindClass(env, "java/io/IOException"), text);
  } else {
    fd[0] = in[1];
    fd[1] = out[0];
    fd[2] = err[0];
    (*env)->SetIntArrayRegion(env, files, 0, 3, fd);
  }
  if (envp != environ) free(envp);
  free(argv);
  free(name);
  free(word_block);
  free(env_block);
  free(place);
  return failed ? -1 : pid;
}

// A phone's player gets a question from another process: the parcel is then at its start, and the name
// of the interface has been read.
void* g_originals[8];  // the code that native methods had before: Native.keepOriginal
static jint playerInvoke(JNIEnv* env, jobject player, jobject question, jobject answer) {
  jclass parcel = (*env)->GetObjectClass(env, question);
  (*env)->CallVoidMethod(env, question, (*env)->GetMethodID(env, parcel, "setDataPosition", "(I)V"), 0);
  (*env)->CallVoidMethod(env, question, (*env)->GetMethodID(env, parcel, "enforceInterface", "(Ljava/lang/String;)V"),
                         (*env)->NewStringUTF(env, "android.media.IMediaPlayer"));
  if ((*env)->ExceptionCheck(env)) return -22;
  return ((jint (*)(JNIEnv*, jobject, jobject, jobject))g_originals[0])(env, player, question, answer);
}

JNIEXPORT void JNICALL Java_engine_Native_keepOriginal(JNIEnv* env, jclass c, jlong method, jint place) {
  g_originals[place] = *(void**)(method + 16);
}

// ---------------------------------------------------------------- the clock of the drawing thread
// Without SurfaceFlinger that thread asks a "DummyVsyncSource" for the next picture.  That one
// says it is due at the end of time, and work then starts after a quarter of the time that is
// left: never.  So what moves without the app, such as the circle of a touch or a GIF, stood
// still.  Here the end of time in that call becomes 0, which means at once.
static int EarlyPart(struct dl_phdr_info* info, size_t size, void* done) {
  if (!info->dlpi_name || !strstr(info->dlpi_name, "/libhwui.so")) return 0;
  static const uint8_t kFrame[] = {0x41, 0xB8, 0x00, 0x24, 0xF4, 0x00};  // mov r8d, 16000000: the time of a picture
  static const uint8_t kNever[] = {0x48, 0xBA, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x7F};  // mov rdx, INT64_MAX
  for (int i = 0; i < info->dlpi_phnum; i++) {
    const ElfW(Phdr)* part = &info->dlpi_phdr[i];
    if (part->p_type != PT_LOAD || !(part->p_flags & PF_X)) continue;
    uint8_t* code = (uint8_t*)info->dlpi_addr + part->p_vaddr;
    for (size_t at = 64; at + 64 < part->p_memsz; at++) {
      if (code[at] != 0x41 || memcmp(code + at, kFrame, sizeof kFrame)) continue;
      for (uint8_t* p = code + at - 48; p < code + at + 48; p++) {
        if (memcmp(p, kNever, sizeof kNever)) continue;
        uint8_t* page = (uint8_t*)((uintptr_t)p & ~4095ul);
        const size_t length = (p + sizeof kNever > page + 4096) ? 8192 : 4096;
        if (mprotect(page, length, PROT_READ | PROT_WRITE)) return 1;
        memset(p + 2, 0, 8);
        if (mprotect(page, length, PROT_READ | PROT_EXEC)) abort();
        ++*(int*)done;
      }
    }
  }
  return 1;
}

JNIEXPORT jint JNICALL Java_engine_Native_early(JNIEnv* env, jclass c) {
  int done = 0;
  dl_iterate_phdr(EarlyPart, &done);
  return done;
}

// ---------------------------------------------------------------- an app that ends itself
// The name of the process is written over the words that it was started with, for whoever reads its command line.
static void setArgV0(JNIEnv* env, jclass c, jstring name) {
  char line[1024] = "";
  const int fd = open("/proc/self/stat", O_RDONLY | O_CLOEXEC);
  const ssize_t n = fd < 0 ? -1 : read(fd, line, sizeof line - 1);
  close(fd);
  const char* at = n > 0 ? strrchr(line, ')') : 0;  // (after the 2nd of the fields)
  for (int field = 2; at && field < 48; field++) at = strchr(at + 1, ' ');
  unsigned long start = 0, end = 0;
  if (!at || sscanf(at, "%lu %lu", &start, &end) != 2 || start == 0 || end <= start) {
    LOGE("the name of the process is not set: %s", line);
    return;
  }
  const char* text = (*env)->GetStringUTFChars(env, name, 0);
  memset((void*)start, 0, end - start);
  strlcpy((char*)start, text, end - start);
  const size_t length = strlen(text);
  pthread_setname_np(pthread_self(), text + (length > 15 ? length - 15 : 0));
  (*env)->ReleaseStringUTFChars(env, name, text);
}

static void sendSignal(JNIEnv* env, jclass c, jint pid, jint number) {
  if (pid == getpid() && number == SIGKILL) {
    const jmethodID id = (*env)->GetStaticMethodID(env, g_hooks, "ending", "()V");
    (*env)->CallStaticVoidMethod(env, g_hooks, id);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
  }
  if (pid > 0) kill(pid, number);
}

// SystemProperties.native_get(), for a process that may have less memory than /dev/__properties__ says: that file is the
// same on all computers, and how much an app may have is not (open.cc).
static char g_heap[16];
static void KeepProperty(void* cookie, const char* name, const char* value, uint32_t serial) { *(char**)cookie = strdup(value); }

static jstring getProperty(JNIEnv* env, jclass c, jstring key, jstring otherwise) {
  if (!key) {
    (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/NullPointerException"), "key");
    return 0;
  }
  const char* name = (*env)->GetStringUTFChars(env, key, 0);
  if (!name) return 0;
  char* value = 0;
  if (!strcmp(name, "dalvik.vm.heapsize")) {
    value = strdup(g_heap);
  } else {
    const prop_info* there = __system_property_find(name);
    if (there) __system_property_read_callback(there, KeepProperty, &value);
  }
  (*env)->ReleaseStringUTFChars(env, key, name);
  jstring said = value && *value ? (*env)->NewStringUTF(env, value) : otherwise ? otherwise : (*env)->NewStringUTF(env, "");
  free(value);
  return said;
}

JNIEXPORT void JNICALL Java_engine_Native_setHeap(JNIEnv* env, jclass c, jint megabytes) {
  snprintf(g_heap, sizeof g_heap, "%dm", megabytes);
}

static const struct { const char* name; void* function; } kFunctions[] = {
#define F(name) {#name, (void*)name}
    F(getProperty), F(sendSignal), F(setArgV0), F(Zero), F(One), F(FullKeyboard), F(First), F(NewId), F(Finalizer), F(layerCreate), F(layerCopy), F(layerMirror), F(layerOrder), F(layerBeside),
    F(layerPlace), F(layerScale), F(layerMatrix), F(layerAlpha), F(layerFlags), F(layerWindowCrop), F(layerCrop),
    F(layerColor), F(layerParent), F(queueCreate), F(queueDestroy), F(queueSurface), F(queueUpdate), F(queueIsSame), F(queueChanges),
    F(queueWindow), F(startProcess), F(playerInvoke),
    F(frameReceiver), F(scheduleFrame), F(latestFrame), F(inputReceiver), F(inputDisposed), F(frameObserver),
};

void* OldCameraFunction(const char* name);  // camera.c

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
  if (!strncmp(f, "old:", 4)) code = OldCameraFunction(f + 4);
  JNINativeMethod method = {(char*)n, (char*)s, code};
  if (!code || (*env)->RegisterNatives(env, where, &method, 1) != 0) LOGE("cannot replace %s%s", n, s);
  (*env)->ReleaseStringUTFChars(env, name, n);
  (*env)->ReleaseStringUTFChars(env, signature, s);
  (*env)->ReleaseStringUTFChars(env, function, f);
}

// ---------------------------------------------------------------- services for native code
// engine.NativeServices takes the place of the service manager.  Android's own
// C++ code has functions for that; a sp<> is one pointer.
// The native side of a Java service, for ever.
static void Keep(JNIEnv* env, jobject binder, void** native) {
  static void (*toNative)(void**, JNIEnv*, jobject);
  if (!toNative) toNative = dlsym(dlopen("libandroid_runtime.so", RTLD_NOW), "_ZN7android20ibinderForJavaObjectEP7_JNIEnvP8_jobject");
  if (toNative) toNative(native, env, binder);
}

JNIEXPORT void JNICALL Java_engine_Native_keep(JNIEnv* env, jclass c, jobject binder) {
  void* native = 0;
  KnowJava(env);
  Keep(env, binder, &native);
}

// ---------------------------------------------------------------- other processes of the app
JNIEXPORT jboolean JNICALL Java_engine_Native_first(JNIEnv* env, jclass c, jobject binder) {
  void* library = dlopen("libbinder.so", RTLD_NOW);
  void* (*thread)(void) = dlsym(library, "_ZN7android14IPCThreadState4selfEv");
  void (*process)(void**) = dlsym(library, "_ZN7android12ProcessState4selfEv");  // (a sp<> comes back through a pointer)
  void (*object)(void*, void* const*) =
      dlsym(library, "_ZN7android14IPCThreadState19setTheContextObjectERKNS_2spINS_7BBinderEEE");
  _Bool (*become)(void*) = dlsym(library, "_ZN7android12ProcessState20becomeContextManagerEv");
  if (!thread || !process || !object || !become) {
    LOGE("no binder: %p %p %p %p", thread, process, object, become);
    return JNI_FALSE;
  }
  void *native = 0, *state = 0;  // both are kept for ever
  KnowJava(env);
  Keep(env, binder, &native);
  process(&state);
  object(thread(), &native);
  return native && state && become(state) ? JNI_TRUE : JNI_FALSE;
}

// The object that others call by this number.
JNIEXPORT jobject JNICALL Java_engine_Native_numbered(JNIEnv* env, jclass c, jint number) {
  void* library = dlopen("libbinder.so", RTLD_NOW);
  void* runtime = dlopen("libandroid_runtime.so", RTLD_NOW);
  void (*process)(void**) = dlsym(library, "_ZN7android12ProcessState4selfEv");
  void (*find)(void**, void*, int32_t) = dlsym(library, "_ZN7android12ProcessState23getStrongProxyForHandleEi");
  jobject (*toJava)(JNIEnv*, void* const*) =
      dlsym(runtime, "_ZN7android20javaObjectForIBinderEP7_JNIEnvRKNS_2spINS_7IBinderEEE");
  if (!process || !find || !toJava) {
    LOGE("no binder: %p %p %p", process, find, toJava);
    return 0;
  }
  void *state = 0, *binder = 0;
  KnowJava(env);
  process(&state);
  find(&binder, state, number);
  return binder ? toJava(env, &binder) : 0;
}

// The user of an app.  The first process keeps 1000, the system, aside: see actAs.
JNIEXPORT jboolean JNICALL Java_engine_Native_becomeApp(JNIEnv* env, jclass c, jint user, jint kept) {
  return syscall(SYS_setresuid, user, user, kept) == 0;
}

// Only for this thread; libc has no name for that.
JNIEXPORT jboolean JNICALL Java_engine_Native_actAs(JNIEnv* env, jclass c, jint user) {
  return syscall(SYS_setresuid, -1, user, -1) == 0;
}

JNIEXPORT void JNICALL Java_engine_Native_serve(JNIEnv* env, jclass c) {
  void* library = dlopen("libbinder.so", RTLD_NOW);
  void* (*thread)(void) = dlsym(library, "_ZN7android14IPCThreadState4selfEv");
  void (*join)(void*, _Bool) = dlsym(library, "_ZN7android14IPCThreadState14joinThreadPoolEb");
  if (!thread || !join) {
    LOGE("no binder threads: %p %p", thread, join);
    return;
  }
  join(thread(), 1);
}

// Like keep, but only until letGo; after that it lives as long as native code has it.
JNIEXPORT jlong JNICALL Java_engine_Native_hold(JNIEnv* env, jclass c, jobject binder) {
  void* native = 0;
  KnowJava(env);
  Keep(env, binder, &native);
  return (jlong)native;
}

JNIEXPORT void JNICALL Java_engine_Native_letGo(JNIEnv* env, jclass c, jlong native) {
  static void (*dec)(const void*, const void*);
  if (!dec) *(void**)&dec = dlsym(dlopen("libutils.so", RTLD_NOW), "_ZNK7android7RefBase9decStrongEPKv");
  if (!native || !dec) return;
  // RefBase is a virtual base of IBinder: its place is written before the table of functions.
  const intptr_t offset = (*(intptr_t**)native)[-3];
  if (offset > 0 && offset < 4096) {
    dec((char*)native + offset, 0);
  } else {
    LOGE("a service of another shape: %ld", (long)offset);
  }
}

// A codec asks to be told when the app dies, and holds a lock while it asks.  The app is in this
// process, so the answer is "no" at once, by a call that wants the same lock: it would wait for
// ever.  Here the codec hears "yes"; there is nothing to tell, since both end together.
static int LinkToDeath(void* binder, void* recipient, void* cookie) { return 0; }

static int DeathPart(struct dl_phdr_info* info, size_t size, void* done) {
  const char* name = info->dlpi_name ? strrchr(info->dlpi_name, '/') : 0;
  if (!name || strncmp(name, "/libcodec2_", 11) || !strstr(name, "aidl")) return 0;
  const ElfW(Dyn)* d = 0;
  for (int i = 0; i < info->dlpi_phnum; i++) {
    if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) d = (const void*)(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
  }
  const ElfW(Rela)* calls = 0;
  const ElfW(Sym)* symbols = 0;
  const char* names = 0;
  size_t length = 0;
  for (; d && d->d_tag != DT_NULL; d++) {
    if (d->d_tag == DT_JMPREL) calls = (const void*)(info->dlpi_addr + d->d_un.d_ptr);
    if (d->d_tag == DT_PLTRELSZ) length = d->d_un.d_val / sizeof *calls;
    if (d->d_tag == DT_SYMTAB) symbols = (const void*)(info->dlpi_addr + d->d_un.d_ptr);
    if (d->d_tag == DT_STRTAB) names = (const void*)(info->dlpi_addr + d->d_un.d_ptr);
  }
  if (!calls || !symbols || !names) return 0;
  for (size_t i = 0; i < length; i++) {
    if (strcmp(names + symbols[ELF64_R_SYM(calls[i].r_info)].st_name, "AIBinder_linkToDeath")) continue;
    void** place = (void**)(info->dlpi_addr + calls[i].r_offset);
    if (*place == (void*)LinkToDeath) return 0;
    void* page = (void*)((uintptr_t)place & ~4095ul);
    if (mprotect(page, 4096, PROT_READ | PROT_WRITE)) return 0;
    *place = (void*)LinkToDeath;
    mprotect(page, 4096, PROT_READ);  // as the linker leaves it
    ++*(int*)done;
  }
  return 0;
}

JNIEXPORT jboolean JNICALL Java_engine_Native_run(JNIEnv* env, jclass c, jstring library, jstring function) {
  const char* l = (*env)->GetStringUTFChars(env, library, 0);
  const char* f = (*env)->GetStringUTFChars(env, function, 0);
  void* opened = dlopen(l, RTLD_NOW);
  if (!opened) LOGE("%s", dlerror());
  void (*code)(void) = opened ? dlsym(opened, f) : 0;
  (*env)->ReleaseStringUTFChars(env, library, l);
  (*env)->ReleaseStringUTFChars(env, function, f);
  int done = 0;
  dl_iterate_phdr(DeathPart, &done);
  if (done) __android_log_print(ANDROID_LOG_INFO, "engine", "%d codec libraries do not ask about the end of the app", done);
  if (code) code();
  return code ? JNI_TRUE : JNI_FALSE;
}

// Android's service that opens films, songs and pictures.  Its library has all but the
// function that makes one.
JNIEXPORT jobject JNICALL Java_engine_Native_extractors(JNIEnv* env, jclass c) {
  void* library = dlopen("libmediaextractorservice.so", RTLD_NOW);
  void* binders = dlopen("libbinder.so", RTLD_NOW);
  void* runtime = dlopen("libandroid_runtime.so", RTLD_NOW);
  void (*make)(void*) = library ? dlsym(library, "_ZN7android21MediaExtractorServiceC1Ev") : 0;
  void (*asBinder)(void**, const void*) = dlsym(binders, "_ZN7android10IInterface8asBinderEPKS0_");
  jobject (*toJava)(JNIEnv*, void* const*) =
      dlsym(runtime, "_ZN7android20javaObjectForIBinderEP7_JNIEnvRKNS_2spINS_7IBinderEEE");
  if (!make || !asBinder || !toJava) {
    LOGE("no extractors: %p %p %p", make, asBinder, toJava);
    return 0;
  }
  void* service = calloc(1, 4096);  // more than it needs; it lives for ever
  make(service);
  void (*inc)(const void*, const void*) = dlsym(dlopen("libutils.so", RTLD_NOW), "_ZNK7android7RefBase9incStrongEPKv");
  const intptr_t offset = (*(intptr_t**)service)[-3];  // as in letGo
  if (!inc || offset <= 0 || offset >= 4096) {
    LOGE("a service of another shape: %ld", (long)offset);
    return 0;
  }
  inc((char*)service + offset, 0);
  void* binder = 0;
  asBinder(&binder, service);
  return binder ? toJava(env, &binder) : 0;
}

JNIEXPORT void JNICALL Java_engine_Native_serviceManager(JNIEnv* env, jclass c, jobject binder) {
  KnowJava(env);
  void* library = dlopen("libbinder.so", RTLD_NOW);
  void (*asInterface)(void**, void* const*) =
      dlsym(library, "_ZN7android2os15IServiceManager11asInterfaceERKNS_2spINS_7IBinderEEE");
  void (*wrap)(void**, void* const*) =
      dlsym(library, "_ZN7android51getServiceManagerShimFromAidlServiceManagerForTestsERKNS_2spINS_2os15IServiceManagerEEE");
  void (*set)(void* const*) = dlsym(library, "_ZN7android24setDefaultServiceManagerERKNS_2spINS_15IServiceManagerEEE");
  if (!asInterface || !wrap || !set) {
    LOGE("no native services: %p %p %p", asInterface, wrap, set);
    return;
  }
  void *native = 0, *manager = 0, *all = 0;  // they are kept for ever
  Keep(env, binder, &native);
  asInterface(&manager, &native);
  wrap(&all, &manager);
  set(&all);
}

// The code of a method in the interpreter: a header of 16 bytes, then its words.
JNIEXPORT jboolean JNICALL Java_engine_Native_patch(JNIEnv* env, jclass c, jlong method, jshortArray before,
                                                    jshortArray after, jlong interpreted) {
  uint8_t* code = *(uint8_t**)(method + 16);
  jshort from[16], to[16];
  const jsize n = (*env)->GetArrayLength(env, before);
  if (n > 16 || n != (*env)->GetArrayLength(env, after) || !code || (uintptr_t)code & 1) return JNI_FALSE;
  (*env)->GetShortArrayRegion(env, before, 0, n, from);
  (*env)->GetShortArrayRegion(env, after, 0, n, to);
  if (*(uint32_t*)(code + 12) != (uint32_t)n || memcmp(code + 16, from, 2 * n)) return JNI_FALSE;
  const uintptr_t page = (uintptr_t)code & ~4095ul;
  if (mprotect((void*)page, 8192, PROT_READ | PROT_WRITE)) return JNI_FALSE;
  memcpy(code + 16, to, 2 * n);
  // Where a call begins (entry_point_from_quick_compiled_code_): not in compiled code of the old words.
  *(void**)(method + 24) = *(void**)(interpreted + 24);
  return JNI_TRUE;
}

// The threads that Android's libraries make may call Java, such as those of a binder pool, which begins
// when an app or the binder driver wants it.  (On a phone AndroidRuntime::startReg sees to that.)
typedef int (*ThreadWork)(void*);
typedef int (*RawThread)(ThreadWork, void*, const char*, int32_t, size_t, void**);
static RawThread g_raw_thread;

typedef struct {
  ThreadWork work;
  void* data;
  char name[];
} JavaThread;

static int RunJavaThread(void* data) {
  JavaThread* t = data;
  JNIEnv* env;
  JavaVMAttachArgs who = {JNI_VERSION_1_6, t->name, NULL};
  int result = -1;
  if ((*g_vm)->AttachCurrentThread(g_vm, &env, &who) == JNI_OK) {
    result = t->work(t->data);
    (*g_vm)->DetachCurrentThread(g_vm);
  } else {
    LOGE("the thread %s does not come to Java", t->name);
  }
  free(t);
  return result;
}

static int MakeJavaThread(ThreadWork work, void* data, const char* name, int32_t priority, size_t stack, void** id) {
  const size_t size = strlen(name) + 1;
  JavaThread* t = malloc(sizeof *t + size);
  if (!t) return 0;
  t->work = work;
  t->data = data;
  memcpy(t->name, name, size);
  const int made = g_raw_thread(RunJavaThread, t, name, priority, stack, id);
  if (!made) free(t);
  return made;
}

#ifndef M_LOG_STATS
#define M_LOG_STATS (-205)  // (of Android 15)
#endif
JNIEXPORT void JNICALL Java_engine_Native_tellMemory(JNIEnv* env, jclass c) {
  if (!mallopt(M_LOG_STATS, 0)) LOGE("the allocator does not tell what it holds");
}

JNIEXPORT void JNICALL Java_engine_Native_giveBack(JNIEnv* env, jclass c) {
  if (!mallopt(M_PURGE_ALL, 0) && !mallopt(M_PURGE, 0)) LOGE("free memory stays with the app");
}

JNIEXPORT jint JNICALL Java_engine_Native_start(JNIEnv* env, jclass c) {
  // As in every process of an app on a phone (PreApplicationInit of its Zygote): what is free goes back to the
  // system from time to time.  Without it the allocator keeps all that was ever used.
  if (!mallopt(M_DECAY_TIME, 1)) LOGE("free memory stays with the app");
  g_hooks = (*env)->NewGlobalRef(env, (*env)->FindClass(env, "engine/Hooks"));
  g_layers = (*env)->NewGlobalRef(env, (*env)->FindClass(env, "engine/Layers"));
  KnowJava(env);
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
  *vm = (JavaVM*)&g_runtime;
  void* utils = dlopen("libutils.so", RTLD_NOW);
  g_raw_thread = dlsym(utils, "androidCreateRawThreadEtc");
  void (*setMaker)(void*) = dlsym(utils, "androidSetCreateThreadFunc");
  if (!g_raw_thread || !setMaker) {
    LOGE("libutils.so: thread %p, maker %p", g_raw_thread, setMaker);
    return -4;
  }
  setMaker(MakeJavaThread);
  const JNINativeMethod kFree = {"applyFreeFunction", "(JJ)V", (void*)Free};
  jclass registry = (*env)->FindClass(env, "libcore/util/NativeAllocationRegistry");
  if (!registry || (*env)->RegisterNatives(env, registry, &kFree, 1) != 0) return -3;
  return registerAll(env);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) { return JNI_VERSION_1_6; }
