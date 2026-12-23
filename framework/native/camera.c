// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Takes pictures from /dev/engine/camera-... and puts them on the surfaces of an
// app, in the size and the kind of pixels that each wants.  Cameras.java decides
// when, and which part of the picture.

#include <android/hardware_buffer.h>
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "engine-camera", __VA_ARGS__)

// ---------------------------------------------------------------- a window of Android
// system/window.h and nativebase.h of Android: the layout is fixed, vendors' drivers rely on it.
struct Base {
  int magic, version;
  void* reserved[4];
  void (*hold)(struct Base*);
  void (*letGo)(struct Base*);
};

struct Picture;  // ANativeWindowBuffer

struct Window {
  struct Base common;
  uint32_t flags;
  int least_interval, most_interval;
  float xdpi, ydpi;
  intptr_t oem[4];
  int (*setSwapInterval)(struct Window*, int);
  int (*oldDequeue)(struct Window*, struct Picture**);
  int (*oldLock)(struct Window*, struct Picture*);
  int (*oldQueue)(struct Window*, struct Picture*);
  int (*query)(const struct Window*, int, int*);
  int (*perform)(struct Window*, int, ...);
  int (*oldCancel)(struct Window*, struct Picture*);
  int (*dequeue)(struct Window*, struct Picture**, int*);
  int (*queue)(struct Window*, struct Picture*, int);
  int (*cancel)(struct Window*, struct Picture*, int);
};

enum { kQueryFormat = 2, kQueryLeastKept = 3 };
enum {
  kSetCount = 4, kSetTurn = 6, kSetTime = 7, kSetSize = 8, kSetFormat = 9, kSetScaling = 10, kConnect = 13, kDisconnect = 14,
  kSetSpace = 19, kSetUsage = 30, kSetPatience = 37
};
enum { kApiCamera = 4, kScaleToWindow = 1 };
enum { kRgba = 1, kBlob = 0x21, kYuv = 0x23 };
enum { kWrites = 0x30, kFromCamera = 0x20000 };
enum { kSpaceUnknown = 0, kSpaceJfif = 0x8C20000 };

static struct {
  struct Window* (*fromSurface)(JNIEnv*, jobject);
  AHardwareBuffer* (*memory)(struct Picture*);
  int (*lock)(AHardwareBuffer*, uint64_t, int32_t, const ARect*, void**);
  int (*lockPlanes)(AHardwareBuffer*, uint64_t, int32_t, const ARect*, AHardwareBuffer_Planes*);
  int (*unlock)(AHardwareBuffer*, int32_t*);
  void (*describe)(const AHardwareBuffer*, AHardwareBuffer_Desc*);
} calls;

static void Find(void) {
  void* android = dlopen("libandroid.so", RTLD_NOW);
  void* windows = dlopen("libnativewindow.so", RTLD_NOW);
  *(void**)&calls.fromSurface = dlsym(android, "ANativeWindow_fromSurface");
  *(void**)&calls.memory = dlsym(windows, "ANativeWindowBuffer_getHardwareBuffer");
  *(void**)&calls.lock = dlsym(windows, "AHardwareBuffer_lock");
  *(void**)&calls.lockPlanes = dlsym(windows, "AHardwareBuffer_lockPlanes");
  *(void**)&calls.unlock = dlsym(windows, "AHardwareBuffer_unlock");
  *(void**)&calls.describe = dlsym(windows, "AHardwareBuffer_describe");
}

// ---------------------------------------------------------------- the picture of the camera
// NV12: a plane of light, then one of colour at half the size.
struct Camera {
  int width, height;
  size_t size;
  uint8_t* picture;
};

JNIEXPORT jlong JNICALL Java_engine_Native_cameraOpen(JNIEnv* env, jclass c, jint width, jint height) {
  struct Camera* camera = calloc(1, sizeof *camera);
  camera->width = width;
  camera->height = height;
  camera->size = (size_t)width * height + (size_t)((width + 1) / 2) * ((height + 1) / 2) * 2;
  camera->picture = calloc(1, camera->size);
  return (jlong)camera;
}

JNIEXPORT void JNICALL Java_engine_Native_cameraClose(JNIEnv* env, jclass c, jlong camera) {
  free(((struct Camera*)camera)->picture);
  free((struct Camera*)camera);
}

// Waits for the next picture.  0 or an error number.
JNIEXPORT jint JNICALL Java_engine_Native_cameraRead(JNIEnv* env, jclass c, jlong handle, jint file) {
  struct Camera* camera = (struct Camera*)handle;
  const ssize_t size = TEMP_FAILURE_RETRY(read(file, camera->picture, camera->size));
  if (size < 0) return errno;
  return (size_t)size == camera->size ? 0 : EIO;
}

// ---------------------------------------------------------------- another size
// Where a dot of the result comes from: a mix of two dots of the source.
struct Step {
  uint32_t a, b, part;  // part of b, of 256
};

// `count` dots out of `size` dots that begin at `from`; `all` is how many there are.
static void Steps(struct Step* steps, int count, double from, double size, int all, int flip) {
  const double step = size / count;
  for (int i = 0; i < count; i++) {
    const double middle = from + (i + 0.5) * step - 0.5;
    double first = middle, second = middle + 1, part = 0;
    if (step >= 1.5) {  // much smaller: two dots from both halves, or thin lines would vanish
      first = middle - step / 4 + 0.5;
      second = middle + step / 4 + 0.5;
      part = 0.5;
    } else {
      const double whole = (double)(int64_t)(middle + 1) - 1;  // (rounded down, also just below 0)
      part = middle - whole;
      first = whole;
      second = whole + 1;
    }
    const int a = first < 0 ? 0 : first > all - 1 ? all - 1 : (int)first;
    const int b = second < 0 ? 0 : second > all - 1 ? all - 1 : (int)second;
    steps[flip ? count - 1 - i : i] = (struct Step){a, b, (uint32_t)(part * 256)};
  }
}

struct Part {  // of the picture, in its dots
  double x, y, width, height;
  int flip;
};

// `parts` numbers for each dot: 1 for light, 2 for colour.
static void Resize(const uint8_t* from, int all_width, int all_height, const struct Part* p, int parts, uint8_t* to,
                   int width, int height, struct Step* across) {
  struct Step* down = across + width;
  Steps(across, width, p->x, p->width, all_width, p->flip);
  Steps(down, height, p->y, p->height, all_height, 0);
  const size_t row = (size_t)all_width * parts;
  int same = p->x == (int)p->x && p->width == width && !p->flip;
  for (int y = 0; y < height; y++) {
    const uint8_t *one = from + down[y].a * row, *two = from + down[y].b * row;
    const uint32_t lower = down[y].part, upper = 256 - lower;
    uint8_t* out = to + (size_t)y * width * parts;
    if (same && lower == 0) {
      memcpy(out, one + (size_t)across[0].a * parts, (size_t)width * parts);
      continue;
    }
    for (int x = 0; x < width; x++) {
      const uint32_t a = across[x].a * parts, b = across[x].b * parts, right = across[x].part, left = 256 - right;
      for (int k = 0; k < parts; k++) {
        const uint32_t top = one[a + k] * left + one[b + k] * right;
        const uint32_t bottom = two[a + k] * left + two[b + k] * right;
        *out++ = (top * upper + bottom * lower + 0x8000) >> 16;
      }
    }
  }
}

// ---------------------------------------------------------------- a surface
struct Sink {
  struct Window* window;
  int width, height, format;
  uint8_t *light, *colour;  // a picture in the size of the surface
  struct Step* steps;
  jlong patience;
};

static void FitInto(struct Sink* sink, const struct Camera* camera, const struct Part* part) {
  Resize(camera->picture, camera->width, camera->height, part, 1, sink->light, sink->width, sink->height, sink->steps);
  const struct Part half = {part->x / 2, part->y / 2, part->width / 2, part->height / 2, part->flip};
  Resize(camera->picture + (size_t)camera->width * camera->height, (camera->width + 1) / 2, (camera->height + 1) / 2,
         &half, 2, sink->colour, (sink->width + 1) / 2, (sink->height + 1) / 2, sink->steps);
}

static struct Sink* NewSink(int width, int height) {
  struct Sink* sink = calloc(1, sizeof *sink);
  sink->width = width;
  sink->height = height;
  sink->light = malloc((size_t)width * height);
  sink->colour = malloc((size_t)((width + 1) / 2) * ((height + 1) / 2) * 2);
  sink->steps = malloc(sizeof(struct Step) * ((size_t)width + height));
  return sink;
}

static void FreeSink(struct Sink* sink) {
  free(sink->light);
  free(sink->colour);
  free(sink->steps);
  free(sink);
}

// {the sink, its format}, or null: the surface cannot be used (its owner closed it, or another writes to it).
JNIEXPORT jlongArray JNICALL Java_engine_Native_sinkOpen(JNIEnv* env, jclass c, jobject surface, jint width, jint height) {
  static pthread_once_t once = PTHREAD_ONCE_INIT;
  pthread_once(&once, Find);
  struct Window* window = calls.fromSurface(env, surface);
  if (!window) return NULL;
  int format = 0, kept = 0;
  int wrong = window->query(window, kQueryFormat, &format);
  if (!wrong) wrong = window->query(window, kQueryLeastKept, &kept);
  if (!wrong) wrong = window->perform(window, kConnect, kApiCamera);
  if (wrong) {
    LOGE("a surface cannot be used: %s", strerror(-wrong));
    window->common.letGo(&window->common);
    return NULL;
  }
  if (format != kBlob && format != kYuv) format = kRgba;
  const int blob = format == kBlob;
  // (A photo takes less room than its dots do.)
  const int across = blob ? width * height * 3 / 2 + 65536 : width, down = blob ? 1 : height;
  wrong = window->perform(window, kSetSize, across, down);
  if (!wrong) wrong = window->perform(window, kSetFormat, format);
  if (!wrong) wrong = window->perform(window, kSetSpace, format == kRgba ? kSpaceUnknown : kSpaceJfif);
  if (!wrong) wrong = window->perform(window, kSetUsage, (uint64_t)(kWrites | kFromCamera));
  if (!wrong) wrong = window->perform(window, kSetScaling, kScaleToWindow);
  if (!wrong) wrong = window->perform(window, kSetCount, (size_t)(kept + 3));
  if (wrong) {
    LOGE("a surface of %dx%d, format %d, cannot be set up: %s", width, height, format, strerror(-wrong));
    window->perform(window, kDisconnect, kApiCamera);
    window->common.letGo(&window->common);
    return NULL;
  }
  struct Sink* sink = NewSink(width, height);
  sink->window = window;
  sink->format = format;
  const jlong result[] = {(jlong)sink, format};
  const jlongArray array = (*env)->NewLongArray(env, 2);
  (*env)->SetLongArrayRegion(env, array, 0, 2, result);
  return array;
}

JNIEXPORT void JNICALL Java_engine_Native_sinkClose(JNIEnv* env, jclass c, jlong handle) {
  struct Sink* sink = (struct Sink*)handle;
  sink->window->perform(sink->window, kDisconnect, kApiCamera);
  sink->window->common.letGo(&sink->window->common);
  FreeSink(sink);
}

// How the preview is shown.  (The numbers are those of ANativeWindowTransform.)
JNIEXPORT void JNICALL Java_engine_Native_sinkTurn(JNIEnv* env, jclass c, jlong handle, jint degrees) {
  struct Sink* sink = (struct Sink*)handle;
  const int wrong = sink->window->perform(sink->window, kSetTurn, degrees == 90 ? 4 : degrees == 180 ? 3 : degrees == 270 ? 7 : 0);
  if (wrong) LOGE("the preview cannot be turned: %s", strerror(-wrong));
}

static uint8_t Limit(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

static void PutRgba(const struct Sink* sink, uint8_t* to, size_t row) {
  const int width = sink->width, half = (width + 1) / 2;
  for (int y = 0; y < sink->height; y++) {
    const uint8_t *light = sink->light + (size_t)y * width, *colour = sink->colour + (size_t)(y / 2) * half * 2;
    uint8_t* out = to + y * row;
    for (int x = 0; x < width; x++, out += 4) {
      const int l = (light[x] << 16) + 0x8000, u = colour[x & ~1] - 128, v = colour[x | 1] - 128;
      out[0] = Limit((l + 91881 * v) >> 16);
      out[1] = Limit((l - 22554 * u - 46802 * v) >> 16);
      out[2] = Limit((l + 116130 * u) >> 16);
      out[3] = 255;
    }
  }
}

static void PutYuv(const struct Sink* sink, const AHardwareBuffer_Planes* to) {
  const int width = sink->width, half = (width + 1) / 2;
  for (int y = 0; y < sink->height; y++) {
    memcpy((uint8_t*)to->planes[0].data + (size_t)y * to->planes[0].rowStride, sink->light + (size_t)y * width, width);
  }
  for (int k = 0; k < 2; k++) {
    const AHardwareBuffer_Plane* plane = &to->planes[1 + k];
    for (int y = 0; y < sink->height / 2; y++) {
      const uint8_t* from = sink->colour + (size_t)y * half * 2 + k;
      uint8_t* out = (uint8_t*)plane->data + (size_t)y * plane->rowStride;
      for (int x = 0; x < width / 2; x++) out[(size_t)x * plane->pixelStride] = from[x * 2];
    }
  }
}

// Gives the surface its next picture.  0 or an error number; ETIMEDOUT: all its pictures are still in use.
static int Put(JNIEnv* env, struct Sink* sink, jbyteArray photo, jint length, jlong time, jlong patience) {
  struct Window* window = sink->window;
  if (sink->patience != patience) {
    const int wrong = window->perform(window, kSetPatience, (int64_t)patience);
    if (wrong) return -wrong;
    sink->patience = patience;
  }
  struct Picture* picture = NULL;
  int fence = -1;
  int wrong = window->dequeue(window, &picture, &fence);
  if (wrong) return wrong < 0 ? -wrong : EIO;
  AHardwareBuffer* memory = calls.memory(picture);
  AHardwareBuffer_Desc facts;
  calls.describe(memory, &facts);
  if (sink->format == kYuv) {
    AHardwareBuffer_Planes planes;
    wrong = calls.lockPlanes(memory, kWrites, fence, NULL, &planes);
    if (!wrong && planes.planeCount != 3) {
      calls.unlock(memory, NULL);
      wrong = -EINVAL;
    }
    if (!wrong) PutYuv(sink, &planes);
  } else {
    void* data;
    wrong = calls.lock(memory, kWrites, fence, NULL, &data);
    if (!wrong && sink->format == kRgba) PutRgba(sink, data, (size_t)facts.stride * 4);
    if (!wrong && sink->format == kBlob) {
      const uint32_t end[] = {0xFF, length};  // CameraBlob: where ImageReader finds how long the photo is
      (*env)->GetByteArrayRegion(env, photo, 0, length, data);
      memcpy((uint8_t*)data + facts.width - sizeof end, end, sizeof end);
    }
  }
  if (wrong) {
    LOGE("a picture cannot be written: %s", strerror(-wrong));
    window->cancel(window, picture, -1);
    return wrong < 0 ? -wrong : EIO;
  }
  calls.unlock(memory, NULL);
  window->perform(window, kSetTime, (int64_t)time);
  wrong = window->queue(window, picture, -1);
  return wrong < 0 ? -wrong : wrong;
}

JNIEXPORT jint JNICALL Java_engine_Native_sinkPut(JNIEnv* env, jclass c, jlong handle, jlong camera, jdouble x, jdouble y,
                                                  jdouble width, jdouble height, jboolean flip, jlong time, jlong patience) {
  struct Sink* sink = (struct Sink*)handle;
  const struct Part part = {x, y, width, height, flip};
  FitInto(sink, (struct Camera*)camera, &part);
  return Put(env, sink, NULL, 0, time, patience);
}

JNIEXPORT jint JNICALL Java_engine_Native_sinkPutPhoto(JNIEnv* env, jclass c, jlong handle, jbyteArray photo, jint length,
                                                       jlong time, jlong patience) {
  struct Sink* sink = (struct Sink*)handle;
  if (length < 0 || length + 8 > sink->width * sink->height * 3 / 2 + 65536) return EFBIG;
  return Put(env, sink, photo, length, time, patience);
}

// The picture as NV21, which YuvImage makes a photo of.  Both numbers are even.
JNIEXPORT void JNICALL Java_engine_Native_cameraCopy(JNIEnv* env, jclass c, jlong camera, jdouble x, jdouble y,
                                                     jdouble part_width, jdouble part_height, jboolean flip,
                                                     jbyteArray to, jint width, jint height) {
  struct Sink* sink = NewSink(width, height);
  const struct Part part = {x, y, part_width, part_height, flip};
  FitInto(sink, (struct Camera*)camera, &part);
  const size_t light = (size_t)width * height;
  for (size_t i = 0; i < light / 2; i += 2) {
    const uint8_t blue = sink->colour[i];
    sink->colour[i] = sink->colour[i + 1];
    sink->colour[i + 1] = blue;
  }
  (*env)->SetByteArrayRegion(env, to, 0, light, (const jbyte*)sink->light);
  (*env)->SetByteArrayRegion(env, to, light, light / 2, (const jbyte*)sink->colour);
  FreeSink(sink);
}

// ---------------------------------------------------------------- android.hardware.Camera
// Its native methods call those of engine.OldCamera that have the same names.
#define SELF "Landroid/hardware/Camera;"
#define OLD(kind, result, name, signature, parameters, ...)                                 \
  static result name parameters {                                                           \
    static jclass where;                                                                    \
    static jmethodID id;                                                                    \
    if (!id) {                                                                              \
      const jclass found = (*env)->FindClass(env, "engine/OldCamera");                      \
      if (!found) return (result)0;                                                         \
      where = (*env)->NewGlobalRef(env, found);                                             \
      id = (*env)->GetStaticMethodID(env, where, #name, signature);                         \
      if (!id) return (result)0;                                                            \
    }                                                                                       \
    return (result)(*env)->CallStatic##kind##Method(env, where, id, ##__VA_ARGS__);         \
  }
#define ME JNIEnv *env, jobject self
OLD(Int, jint, _getNumberOfCameras, "()I", (JNIEnv* env, jclass c, jobject client, jint policy))
OLD(Void, void, _getCameraInfo, "(ILandroid/hardware/Camera$CameraInfo;)V",
    (JNIEnv* env, jclass c, jint id_, jobject compatibility, jobject client, jint policy, jobject info), id_, info)
OLD(Int, jint, native_setup, "(" SELF "Ljava/lang/Object;I)I",
    (ME, jobject app, jint id_, jobject compatibility, jboolean slow, jobject client, jint policy), self, app, id_)
OLD(Void, void, native_release, "(" SELF ")V", (ME), self)
OLD(Void, void, setPreviewSurface, "(" SELF "Landroid/view/Surface;)V", (ME, jobject surface), self, surface)
OLD(Void, void, setPreviewTexture, "(" SELF "Landroid/graphics/SurfaceTexture;)V", (ME, jobject texture), self, texture)
OLD(Void, void, startPreview, "(" SELF ")V", (ME), self)
OLD(Void, void, _stopPreview, "(" SELF ")V", (ME), self)
OLD(Boolean, jboolean, previewEnabled, "(" SELF ")Z", (ME), self)
OLD(Void, void, setHasPreviewCallback, "(" SELF "ZZ)V", (ME, jboolean installed, jboolean buffers), self, installed, buffers)
OLD(Void, void, _addCallbackBuffer, "(" SELF "[BI)V", (ME, jbyteArray buffer, jint what), self, buffer, what)
OLD(Void, void, setPreviewCallbackSurface, "(" SELF "Landroid/view/Surface;)V", (ME, jobject surface), self, surface)
OLD(Void, void, native_autoFocus, "(" SELF ")V", (ME), self)
OLD(Void, void, native_takePicture, "(" SELF "I)V", (ME, jint messages), self, messages)
OLD(Void, void, startSmoothZoom, "(" SELF "I)V", (ME, jint value), self, value)
OLD(Void, void, setDisplayOrientation, "(" SELF "I)V", (ME, jint degrees), self, degrees)
OLD(Void, void, _startFaceDetection, "(" SELF "I)V", (ME, jint kind), self, kind)
OLD(Void, void, native_setParameters, "(" SELF "Ljava/lang/String;)V", (ME, jstring text), self, text)
OLD(Object, jstring, native_getParameters, "(" SELF ")Ljava/lang/String;", (ME), self)

// ---------------------------------------------------------------- android.media.MediaRecorder
// Android's recorder asks its camera service for the pictures of an old camera.  Here the camera draws on the
// recorder's surface instead, as that of Camera2 does.
extern void* g_originals[8];  // engine.c
enum { kSetSource = 1, kStart, kStop, kReset, kRelease };  // places in it: OldCamera.RECORDER
#define RECORDER "Landroid/media/MediaRecorder;"
#define ORIGINAL(which) ((void (*)(JNIEnv*, jobject))g_originals[which])(env, self)
OLD(Void, void, recorderCamera, "(" RECORDER SELF ")V", (ME, jobject camera), self, camera)
OLD(Boolean, jboolean, recorderFilms, "(" RECORDER ")Z", (ME), self)
OLD(Void, void, recorderBegins, "(" RECORDER ")V", (ME), self)
OLD(Void, void, recorderEnds, "(" RECORDER ")V", (ME), self)
OLD(Void, void, recorderForgets, "(" RECORDER ")V", (ME), self)

static void recorderSource(ME, jint source) {
  if (source >= 0 && source <= 1 && recorderFilms(env, self)) source = 2;  // the camera, or the usual one: a surface
  ((void (*)(JNIEnv*, jobject, jint))g_originals[kSetSource])(env, self, source);
}

static void recorderStart(ME) {
  recorderBegins(env, self);
  if ((*env)->ExceptionCheck(env)) return;
  ORIGINAL(kStart);
  const jthrowable wrong = (*env)->ExceptionOccurred(env);
  if (!wrong) return;
  (*env)->ExceptionClear(env);
  recorderEnds(env, self);
  (*env)->Throw(env, wrong);
}

static void recorderStop(ME) {
  recorderEnds(env, self);
  ORIGINAL(kStop);
}

static void recorderReset(ME) {
  recorderForgets(env, self);
  ORIGINAL(kReset);
}

static void recorderRelease(ME) {
  recorderForgets(env, self);
  ORIGINAL(kRelease);
}

void* OldCameraFunction(const char* name) {
  static const struct { const char* name; void* function; } all[] = {
#define F(name) {#name, (void*)name}
      F(_getNumberOfCameras), F(_getCameraInfo), F(native_setup), F(native_release), F(setPreviewSurface), F(setPreviewTexture),
      F(startPreview), F(_stopPreview), F(previewEnabled), F(setHasPreviewCallback), F(_addCallbackBuffer),
      F(setPreviewCallbackSurface), F(native_autoFocus), F(native_takePicture), F(startSmoothZoom), F(setDisplayOrientation),
      F(_startFaceDetection), F(native_setParameters), F(native_getParameters),
      F(recorderCamera), F(recorderSource), F(recorderStart), F(recorderStop), F(recorderReset), F(recorderRelease),
#undef F
  };
  for (size_t i = 0; i < sizeof(all) / sizeof(all[0]); i++) if (!strcmp(all[i].name, name)) return all[i].function;
  return NULL;
}
