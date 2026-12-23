// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// libGLES_engine.so: the graphics driver of the phone.  OpenGL ES itself is
// done by ANGLE of Windows, which every PC has as a part of its web view
// (libEGL.dll, libGLESv2.dll) and which uses the graphics card through
// Direct3D.  runtime/gl.cc gives the addresses of its functions.
//
// Windows knows nothing of Android's pictures (buffer.h), so EGL is done here:
// a window is drawn in a surface that nobody sees, and its pixels go to a
// buffer of the window when the program shows it.
//
// Where there is no Windows, or no ANGLE, there is no display, and apps draw
// without a graphics card.
#define EGL_EGLEXT_PROTOTYPES
#define GL_GLEXT_PROTOTYPES
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES/gl.h>
#include <GLES/glext.h>
#include <GLES3/gl32.h>
#include <GLES2/gl2ext.h>
#include <android/log.h>
#include <android/native_window.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

#include "buffer.h"

#define HOST __attribute__((ms_abi))
#define EXPORT __attribute__((visibility("default")))
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "engine-gl", __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "engine-gl", __VA_ARGS__)
#pragma clang diagnostic ignored "-Wdeprecated-declarations"

#include "gl_all.h"

// EGL of Windows.
#define EGL_FUNCTIONS(F)                                                                         \
  F(EGLDisplay, eglGetPlatformDisplayEXT, (EGLenum, void*, const EGLint*))                       \
  F(EGLBoolean, eglInitialize, (EGLDisplay, EGLint*, EGLint*))                                   \
  F(const char*, eglQueryString, (EGLDisplay, EGLint))                                           \
  F(EGLBoolean, eglGetConfigs, (EGLDisplay, EGLConfig*, EGLint, EGLint*))                        \
  F(EGLBoolean, eglChooseConfig, (EGLDisplay, const EGLint*, EGLConfig*, EGLint, EGLint*))       \
  F(EGLBoolean, eglGetConfigAttrib, (EGLDisplay, EGLConfig, EGLint, EGLint*))                    \
  F(EGLSurface, eglCreatePbufferSurface, (EGLDisplay, EGLConfig, const EGLint*))                 \
  F(EGLBoolean, eglDestroySurface, (EGLDisplay, EGLSurface))                                     \
  F(EGLBoolean, eglQuerySurface, (EGLDisplay, EGLSurface, EGLint, EGLint*))                      \
  F(EGLBoolean, eglBindTexImage, (EGLDisplay, EGLSurface, EGLint))                               \
  F(EGLBoolean, eglReleaseTexImage, (EGLDisplay, EGLSurface, EGLint))                            \
  F(EGLContext, eglCreateContext, (EGLDisplay, EGLConfig, EGLContext, const EGLint*))            \
  F(EGLBoolean, eglDestroyContext, (EGLDisplay, EGLContext))                                     \
  F(EGLBoolean, eglMakeCurrent, (EGLDisplay, EGLSurface, EGLSurface, EGLContext))                \
  F(EGLBoolean, eglQueryContext, (EGLDisplay, EGLContext, EGLint, EGLint*))                      \
  F(EGLBoolean, eglBindAPI, (EGLenum))                                                           \
  F(EGLBoolean, eglReleaseThread, (void))                                                        \
  F(EGLBoolean, eglWaitClient, (void))                                                           \
  F(EGLint, eglGetError, (void))                                                                 \
  F(EGLImageKHR, eglCreateImageKHR, (EGLDisplay, EGLContext, EGLenum, EGLClientBuffer, const EGLint*)) \
  F(EGLBoolean, eglDestroyImageKHR, (EGLDisplay, EGLImageKHR))
#define FIELD(result, name, parameters) result(HOST* name) parameters;
static struct { EGL_FUNCTIONS(FIELD) } egl;

// android/native_window.h of the system, and what it gives to programs that show pictures.
struct ANativeWindowBuffer {
  struct {
    int magic, version;
    void* reserved[4];
    void (*incRef)(void*);
    void (*decRef)(void*);
  } common;
  int width, height, stride, format, usage_deprecated;
  uintptr_t layerCount;
  void* reserved[1];
  const struct Handle* handle;
  uint64_t usage;
};
static struct {
  int (*dequeueBuffer)(ANativeWindow*, struct ANativeWindowBuffer**, int*);
  int (*queueBuffer)(ANativeWindow*, struct ANativeWindowBuffer*, int);
  int (*cancelBuffer)(ANativeWindow*, struct ANativeWindowBuffer*, int);
  int (*setUsage)(ANativeWindow*, uint64_t);
  int32_t (*getWidth)(ANativeWindow*);
  int32_t (*getHeight)(ANativeWindow*);
  void (*acquire)(ANativeWindow*);
  void (*release)(ANativeWindow*);
  struct Buffer* (*buffer)(const struct Handle*);
} window_calls;

static EGLDisplay g_display;  // of Windows
static EGLContext g_helper;   // for pictures
static int g_reverse;         // GL_ANGLE_pack_reverse_row_order
static __thread EGLint t_error = EGL_SUCCESS;

static EGLBoolean Fail(EGLint error) {
  t_error = error;
  return EGL_FALSE;
}

HOST static uint64_t Missing(void) { return 0; }

struct Question { const char* name; void* address; };

static void* Address(int device, const char* name) {
  struct Question q = {name, NULL};
  return ioctl(device, 0x4701, &q) == 0 ? q.address : NULL;
}

static int WindowCalls(void) {
  void* w = dlopen("libnativewindow.so", RTLD_NOW);
  void* m = dlopen("mapper.engine.so", RTLD_NOW);
  if (!w || !m) return 0;
  *(void**)&window_calls.dequeueBuffer = dlsym(w, "ANativeWindow_dequeueBuffer");
  *(void**)&window_calls.queueBuffer = dlsym(w, "ANativeWindow_queueBuffer");
  *(void**)&window_calls.cancelBuffer = dlsym(w, "ANativeWindow_cancelBuffer");
  *(void**)&window_calls.setUsage = dlsym(w, "ANativeWindow_setUsage");
  *(void**)&window_calls.getWidth = dlsym(w, "ANativeWindow_getWidth");
  *(void**)&window_calls.getHeight = dlsym(w, "ANativeWindow_getHeight");
  *(void**)&window_calls.acquire = dlsym(w, "ANativeWindow_acquire");
  *(void**)&window_calls.release = dlsym(w, "ANativeWindow_release");
  *(void**)&window_calls.buffer = dlsym(m, "engine_buffer");
  void* const* all = (void* const*)&window_calls;
  for (size_t i = 0; i < sizeof window_calls / sizeof *all; i++) {
    if (!all[i]) return 0;
  }
  return 1;
}

static void BeforeRead(struct Buffer* b);
static void Gone(uint64_t id);

static void Start(void) {
  const int device = open("/dev/engine/gl", O_RDWR | O_CLOEXEC);
  if (device < 0) return;
#define ASK(result, name, parameters) \
  if (!(*(void**)&egl.name = Address(device, #name))) LOGE("ANGLE has no " #name);
  EGL_FUNCTIONS(ASK)
  void** all = (void**)&host;
  int missing = 0;
  for (size_t i = 0; i < sizeof kFunctions / sizeof *kFunctions; i++) {
    all[i] = Address(device, kFunctions[i].name);
    if (!all[i]) {
      all[i] = (void*)Missing;
      missing++;
    }
  }
  close(device);
  if (!egl.eglGetPlatformDisplayEXT || !egl.eglInitialize || !WindowCalls()) return;
  for (EGLint device_type = 0x320A; device_type <= 0x320B && !g_display; device_type++) {  // the graphics card, or without one
    const EGLint how[] = {0x3203, 0x3208, 0x3209, device_type, EGL_NONE};
    EGLDisplay d = egl.eglGetPlatformDisplayEXT(0x3202, EGL_DEFAULT_DISPLAY, how);
    if (d && egl.eglInitialize(d, NULL, NULL)) g_display = d;
  }
  if (!g_display) {
    LOGE("ANGLE does not start: %x", egl.eglGetError());
    return;
  }
  egl.eglBindAPI(EGL_OPENGL_ES_API);
  const EGLint want[] = {EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RED_SIZE, 8, EGL_NONE};
  const EGLint three[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
  EGLConfig config;
  EGLint n = 0;
  if (egl.eglChooseConfig(g_display, want, &config, 1, &n) && n) g_helper = egl.eglCreateContext(g_display, config, EGL_NO_CONTEXT, three);
  if (!g_helper || !egl.eglMakeCurrent(g_display, EGL_NO_SURFACE, EGL_NO_SURFACE, g_helper)) {
    LOGE("ANGLE has no OpenGL ES 3: %x", egl.eglGetError());
    g_display = NULL;
    return;
  }
  const char* extensions = (const char*)host.glGetString(GL_EXTENSIONS);
  g_reverse = strstr(extensions, "GL_ANGLE_pack_reverse_row_order") != NULL;
  LOGI("%s, %s; %d functions are missing", host.glGetString(GL_RENDERER), host.glGetString(GL_VERSION), missing);
  egl.eglMakeCurrent(g_display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
  void (*hooks)(const struct BufferHooks*) = dlsym(dlopen("mapper.engine.so", RTLD_NOW), "engine_buffer_hooks");
  if (hooks) hooks(&(struct BufferHooks){BeforeRead, Gone});
}

static EGLDisplay Display(void) {
  static pthread_once_t once = PTHREAD_ONCE_INIT;
  pthread_once(&once, Start);
  return g_display;
}

// ---------------------------------------------------------------- surfaces
struct Surface {
  EGLSurface host;
  EGLConfig config;
  ANativeWindow* window;  // or NULL: nobody sees it
  int width, height, interval;
  int64_t next;  // when the screen can show another picture
};
static __thread struct Surface *t_draw, *t_read;
static __thread EGLContext t_context;
static __thread unsigned t_group;  // of that context: the same number is another texture for contexts that share nothing
static __thread int t_old;  // it is one of OpenGL ES 1, which has no separate framebuffer for reading

static EGLSurface HostSurface(const struct Surface* s) { return s ? s->host : EGL_NO_SURFACE; }

static void Restore(void) {
  egl.eglMakeCurrent(g_display, HostSurface(t_draw), HostSurface(t_read), t_context);
}

static EGLSurface MakeHost(EGLConfig config, int width, int height) {
  const EGLint size[] = {EGL_WIDTH, width, EGL_HEIGHT, height, EGL_NONE};
  return egl.eglCreatePbufferSurface(g_display, config, size);
}

// The window may have another size now.
static void Fit(struct Surface* s) {
  if (!s || !s->window) return;
  const int width = window_calls.getWidth(s->window), height = window_calls.getHeight(s->window);
  if (width <= 0 || height <= 0 || (width == s->width && height == s->height)) return;
  EGLSurface now = MakeHost(s->config, width, height);
  if (!now) return;
  EGLSurface old = s->host;
  s->host = now;
  s->width = width;
  s->height = height;
  if (t_draw == s || t_read == s) Restore();
  egl.eglDestroySurface(g_display, old);
}

EXPORT EGLSurface eglCreateWindowSurface(EGLDisplay d, EGLConfig config, EGLNativeWindowType window, const EGLint* attributes) {
  if (!window) return Fail(EGL_BAD_NATIVE_WINDOW), EGL_NO_SURFACE;
  struct Surface* s = calloc(1, sizeof *s);
  s->config = config;
  s->window = window;
  s->interval = 1;
  s->width = window_calls.getWidth(window);
  s->height = window_calls.getHeight(window);
  if (s->width <= 0) s->width = 1;
  if (s->height <= 0) s->height = 1;
  s->host = MakeHost(config, s->width, s->height);
  if (!s->host) {
    LOGE("no surface of %dx%d", s->width, s->height);
    free(s);
    return EGL_NO_SURFACE;
  }
  window_calls.acquire(window);
  window_calls.setUsage(window, 0x333);  // the processor and the graphics card read and write it
  return s;
}

EXPORT EGLSurface eglCreatePbufferSurface(EGLDisplay d, EGLConfig config, const EGLint* attributes) {
  EGLint keep[32];
  int n = 0;
  struct Surface* s = calloc(1, sizeof *s);
  for (const EGLint* a = attributes; a && *a != EGL_NONE && n < 28; a += 2) {
    if (a[0] == EGL_WIDTH) s->width = a[1];
    if (a[0] == EGL_HEIGHT) s->height = a[1];
    if (a[0] == EGL_WIDTH || a[0] == EGL_HEIGHT || a[0] == EGL_LARGEST_PBUFFER || a[0] == EGL_TEXTURE_FORMAT ||
        a[0] == EGL_TEXTURE_TARGET || a[0] == EGL_MIPMAP_TEXTURE) {
      keep[n++] = a[0];
      keep[n++] = a[1];
    }
  }
  keep[n] = EGL_NONE;
  s->config = config;
  s->host = egl.eglCreatePbufferSurface(g_display, config, keep);
  if (!s->host) {
    free(s);
    return EGL_NO_SURFACE;
  }
  return s;
}

EXPORT EGLSurface eglCreatePixmapSurface(EGLDisplay d, EGLConfig c, EGLNativePixmapType p, const EGLint* a) {
  return Fail(EGL_BAD_NATIVE_PIXMAP), EGL_NO_SURFACE;
}

EXPORT EGLBoolean eglDestroySurface(EGLDisplay d, EGLSurface surface) {
  struct Surface* s = surface;
  if (!s) return Fail(EGL_BAD_SURFACE);
  // (Android's libEGL destroys a surface only once it is not current any more.)
  if (t_draw == s) t_draw = NULL;
  if (t_read == s) t_read = NULL;
  egl.eglDestroySurface(g_display, s->host);
  if (s->window) window_calls.release(s->window);
  free(s);
  return EGL_TRUE;
}

EXPORT EGLBoolean eglQuerySurface(EGLDisplay d, EGLSurface surface, EGLint what, EGLint* value) {
  struct Surface* s = surface;
  if (!s) return Fail(EGL_BAD_SURFACE);
  switch (what) {
    case EGL_WIDTH: Fit(s); *value = s->width; return EGL_TRUE;
    case EGL_HEIGHT: Fit(s); *value = s->height; return EGL_TRUE;
    case EGL_BUFFER_AGE_EXT: *value = 1; return EGL_TRUE;  // the hidden surface keeps its picture
    case EGL_SWAP_BEHAVIOR: *value = EGL_BUFFER_PRESERVED; return EGL_TRUE;
    case EGL_RENDER_BUFFER: *value = EGL_BACK_BUFFER; return EGL_TRUE;
    case EGL_HORIZONTAL_RESOLUTION: case EGL_VERTICAL_RESOLUTION: case EGL_PIXEL_ASPECT_RATIO:
      *value = EGL_UNKNOWN; return EGL_TRUE;
    default: return egl.eglQuerySurface(g_display, s->host, what, value);
  }
}

EXPORT EGLBoolean eglSurfaceAttrib(EGLDisplay d, EGLSurface s, EGLint what, EGLint value) { return EGL_TRUE; }
EXPORT EGLBoolean eglBindTexImage(EGLDisplay d, EGLSurface s, EGLint b) {
  return egl.eglBindTexImage(g_display, HostSurface(s), b);
}
EXPORT EGLBoolean eglReleaseTexImage(EGLDisplay d, EGLSurface s, EGLint b) {
  return egl.eglReleaseTexImage(g_display, HostSurface(s), b);
}
EXPORT EGLBoolean eglSwapInterval(EGLDisplay d, EGLint interval) {
  if (t_draw) t_draw->interval = interval < 0 ? 0 : interval;
  return EGL_TRUE;
}

// Reads the picture that is bound for reading, with the top row first if `flip`.
static void ReadInto(uint8_t* to, int stride, int width, int height, int flip) {
  if (t_old) {  // it knows nothing of rows in another length
    GLint alignment = 4;
    uint8_t* all = malloc(4l * width * height);
    host.glGetIntegerv(GL_PACK_ALIGNMENT, &alignment);
    host.glPixelStorei(GL_PACK_ALIGNMENT, 4);
    host.glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, all);
    host.glPixelStorei(GL_PACK_ALIGNMENT, alignment);
    for (int y = 0; y < height; y++) memcpy(to + 4l * stride * y, all + 4l * width * (flip ? height - 1 - y : y), 4l * width);
    free(all);
    return;
  }
  GLint alignment, row, skip_rows, skip_pixels, buffer;
  host.glGetIntegerv(GL_PACK_ALIGNMENT, &alignment);
  host.glGetIntegerv(GL_PACK_ROW_LENGTH, &row);
  host.glGetIntegerv(GL_PACK_SKIP_ROWS, &skip_rows);
  host.glGetIntegerv(GL_PACK_SKIP_PIXELS, &skip_pixels);
  host.glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &buffer);
  if (buffer) host.glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
  host.glPixelStorei(GL_PACK_ALIGNMENT, 4);
  host.glPixelStorei(GL_PACK_ROW_LENGTH, stride);
  host.glPixelStorei(GL_PACK_SKIP_ROWS, 0);
  host.glPixelStorei(GL_PACK_SKIP_PIXELS, 0);
  if (flip && g_reverse) host.glPixelStorei(0x93A4, 1);
  host.glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, to);
  if (flip && g_reverse) host.glPixelStorei(0x93A4, 0);
  if (flip && !g_reverse) {
    uint8_t* line = malloc(4 * width);
    for (int y = 0; y < height / 2; y++) {
      uint8_t *a = to + 4l * stride * y, *b = to + 4l * stride * (height - 1 - y);
      memcpy(line, a, 4 * width);
      memcpy(a, b, 4 * width);
      memcpy(b, line, 4 * width);
    }
    free(line);
  }
  host.glPixelStorei(GL_PACK_ALIGNMENT, alignment);
  host.glPixelStorei(GL_PACK_ROW_LENGTH, row);
  host.glPixelStorei(GL_PACK_SKIP_ROWS, skip_rows);
  host.glPixelStorei(GL_PACK_SKIP_PIXELS, skip_pixels);
  if (buffer) host.glBindBuffer(GL_PIXEL_PACK_BUFFER, buffer);
}

static void Pace(struct Surface* s) {
  if (s->interval <= 0) return;
  struct timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  const int64_t now = ts.tv_sec * 1000000000ll + ts.tv_nsec, frame = 16666667ll * s->interval;
  if (s->next < now - frame || s->next > now + 2 * frame) {
    s->next = now + frame;
    return;  // the first after a pause
  }
  if (s->next > now) {
    ts = (struct timespec){s->next / 1000000000, s->next % 1000000000};
    clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &ts, NULL);
  }
  s->next += frame;
}

static __thread int t_pictures, t_drawn[2];
static atomic_int g_debug = -1;

// For tests: where it draws.
static void Drawn(void) {
  if (g_debug <= 0 || t_old) return;
  GLint to = 0;
  host.glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &to);
  t_drawn[to != 0]++;
}
EXPORT void glDrawArrays(GLenum mode, GLint first, GLsizei count) {
  host.glDrawArrays(mode, first, count);
  Drawn();
}
EXPORT void glDrawElements(GLenum mode, GLsizei count, GLenum type, const void* indices) {
  host.glDrawElements(mode, count, type, indices);
  Drawn();
}

// For tests: what ANGLE says against the app's use of OpenGL.
static void Complaints(void) {
  static atomic_int said = 0;
  if (g_debug < 0) g_debug = access("/data/system/gl_debug", F_OK) == 0;
  if (!g_debug || said > 40 || t_old) return;
  host.glEnable(0x92E0);  // GL_DEBUG_OUTPUT
  char text[600];
  // What is in the picture, for some of them.
  const int number = ++t_pictures;
  if (number <= 3 || (number <= 600 && number % 60 == 0)) {
    GLint view[4], bound = 0;
    uint8_t some[4 * 16 * 16];
    long sum[4] = {0};
    host.glGetIntegerv(GL_VIEWPORT, view);
    host.glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &bound);
    host.glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
    host.glReadPixels(t_draw->width / 2 - 8, t_draw->height / 2 - 8, 16, 16, GL_RGBA, GL_UNSIGNED_BYTE, some);
    host.glBindFramebuffer(GL_READ_FRAMEBUFFER, bound);
    for (int i = 0; i < (int)sizeof some; i++) sum[i & 3] += some[i];
    LOGE("OpenGL: picture %d of %dx%d: %d drawings on it and %d elsewhere, view %d,%d %dx%d, the middle is %ld,%ld,%ld,%ld, error %x", number,
         t_draw->width, t_draw->height, t_drawn[0], t_drawn[1], view[0], view[1], view[2], view[3], sum[0] / 256, sum[1] / 256,
         sum[2] / 256, sum[3] / 256, host.glGetError());
  }
  t_drawn[0] = t_drawn[1] = 0;
  GLenum source, type, severity;
  GLuint id;
  GLsizei length = 0;
  while (said < 40 && host.glGetDebugMessageLogKHR(1, sizeof text, &source, &type, &id, &severity, &length, text) == 1) {
    if (type != 0x824C && severity == 0x826B) continue;  // (only a remark)
    LOGE("OpenGL: %s", text);
    said++;
  }
}

EXPORT EGLBoolean eglSwapBuffers(EGLDisplay d, EGLSurface surface) {
  struct Surface* s = surface;
  if (!s || s != t_draw) return Fail(EGL_BAD_SURFACE);
  Complaints();
  if (!s->window) return EGL_TRUE;
  struct ANativeWindowBuffer* b = NULL;
  int fence = -1;
  const int wrong = window_calls.dequeueBuffer(s->window, &b, &fence);
  if (wrong || !b) {
    LOGE("the window gives no buffer: %d", wrong);
    return Fail(EGL_BAD_NATIVE_WINDOW);
  }
  if (fence >= 0) close(fence);
  struct Buffer* to = window_calls.buffer(b->handle);
  if (!to || (to->format != 1 && to->format != 2 && to->format != 4 && to->format != 0x2B)) {
    LOGE("a buffer in format %d", to ? to->format : -1);
    window_calls.cancelBuffer(s->window, b, -1);
    return Fail(EGL_BAD_NATIVE_WINDOW);
  }
  GLint bound = 0, from = GL_BACK;
  if (t_old) {
    host.glGetIntegerv(GL_FRAMEBUFFER_BINDING_OES, &bound);
    if (bound) host.glBindFramebufferOES(GL_FRAMEBUFFER_OES, 0);
  } else {
    host.glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &bound);
    if (bound) host.glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
    host.glGetIntegerv(GL_READ_BUFFER, &from);
  }
  if (from != GL_BACK) host.glReadBuffer(GL_BACK);
  uint8_t* pixels = (uint8_t*)to + kBufferPixels;
  const int width = s->width < (int)to->width ? s->width : (int)to->width;
  const int height = s->height < (int)to->height ? s->height : (int)to->height;
  if (width != (int)to->width || height != (int)to->height) memset(pixels, 0, to->size);
  if (to->format == 4) {  // 16 bits a dot
    uint8_t* all = malloc(4l * width * height);
    ReadInto(all, width, width, height, 1);
    for (int y = 0; y < height; y++) {
      const uint8_t* p = all + 4l * width * y;
      uint16_t* out = (uint16_t*)pixels + (long)to->stride * y;
      for (int x = 0; x < width; x++, p += 4) out[x] = (uint16_t)((p[0] >> 3) << 11 | (p[1] >> 2) << 5 | p[2] >> 3);
    }
    free(all);
  } else {
    ReadInto(pixels, to->stride, width, height, 1);
    if (to->format == 0x2B) {  // 10 bits a colour
      for (int y = 0; y < height; y++) {
        uint32_t* p = (uint32_t*)pixels + (long)to->stride * y;
        for (int x = 0; x < width; x++) {
          const uint32_t v = p[x], r = v & 255, g = v >> 8 & 255, b = v >> 16 & 255;
          p[x] = (r << 2 | r >> 6) | (g << 2 | g >> 6) << 10 | (b << 2 | b >> 6) << 20 | v >> 30 << 30;
        }
      }
    }
  }
  if (from != GL_BACK) host.glReadBuffer(from);
  if (bound && t_old) host.glBindFramebufferOES(GL_FRAMEBUFFER_OES, bound);
  else if (bound) host.glBindFramebuffer(GL_READ_FRAMEBUFFER, bound);
  atomic_fetch_add(&to->written, 1);
  if (window_calls.queueBuffer(s->window, b, -1)) return Fail(EGL_BAD_NATIVE_WINDOW);
  Pace(s);
  Fit(s);
  return EGL_TRUE;
}

EXPORT EGLBoolean eglSwapBuffersWithDamageKHR(EGLDisplay d, EGLSurface s, const EGLint* rects, EGLint n) {
  return eglSwapBuffers(d, s);
}
EXPORT EGLBoolean eglSetDamageRegionKHR(EGLDisplay d, EGLSurface s, EGLint* rects, EGLint n) { return EGL_TRUE; }
EXPORT EGLBoolean eglCopyBuffers(EGLDisplay d, EGLSurface s, EGLNativePixmapType p) { return Fail(EGL_BAD_NATIVE_PIXMAP); }

// ---------------------------------------------------------------- the display and its configurations
EXPORT EGLDisplay eglGetDisplay(EGLNativeDisplayType which) { return Display(); }

EXPORT EGLBoolean eglInitialize(EGLDisplay d, EGLint* major, EGLint* minor) {
  if (!Display()) return Fail(EGL_NOT_INITIALIZED);
  if (major) *major = 1;
  if (minor) *minor = 4;
  return EGL_TRUE;
}
// Pictures stay in use by others.
EXPORT EGLBoolean eglTerminate(EGLDisplay d) { return EGL_TRUE; }

EXPORT const char* eglQueryString(EGLDisplay d, EGLint name) {
  static char list[2048];
  switch (name) {
    case EGL_VENDOR: return "Android engine";
    case EGL_VERSION: return "1.4 Android engine";
    case EGL_CLIENT_APIS: return "OpenGL_ES";
    case EGL_EXTENSIONS: break;
    default: return Fail(EGL_BAD_PARAMETER), NULL;
  }
  if (!Display()) return Fail(EGL_NOT_INITIALIZED), NULL;
  if (!*list) {
    static const char* const kSame[] = {"EGL_KHR_gl_texture_2D_image", "EGL_KHR_gl_texture_cubemap_image",
        "EGL_KHR_gl_renderbuffer_image", "EGL_KHR_surfaceless_context",
        "EGL_KHR_create_context", "EGL_EXT_create_context_robustness", "EGL_KHR_no_config_context", "EGL_KHR_get_all_proc_addresses", "EGL_KHR_image_base"};
    char all[2048] = "EGL_KHR_image EGL_ANDROID_image_native_buffer EGL_ANDROID_recordable EGL_ANDROID_framebuffer_target "
                     "EGL_EXT_buffer_age EGL_KHR_partial_update EGL_KHR_swap_buffers_with_damage EGL_KHR_fence_sync EGL_KHR_wait_sync ";
    const char* theirs = egl.eglQueryString(g_display, EGL_EXTENSIONS);
    for (size_t i = 0; i < sizeof kSame / sizeof *kSame; i++) {
      if (theirs && strstr(theirs, kSame[i])) strcat(strcat(all, kSame[i]), " ");
    }
    strcpy(list, all);
  }
  return list;
}

EXPORT EGLBoolean eglGetConfigs(EGLDisplay d, EGLConfig* out, EGLint room, EGLint* n) {
  return egl.eglGetConfigs(g_display, out, room, n);
}

EXPORT EGLBoolean eglChooseConfig(EGLDisplay d, const EGLint* wanted, EGLConfig* out, EGLint room, EGLint* count) {
  EGLint keep[80];
  int n = 0, visual = 0, deep = 0;
  if (!count) return Fail(EGL_BAD_PARAMETER);
  for (const EGLint* a = wanted; a && *a != EGL_NONE && n < 76; a += 2) {
    EGLint value = a[1];
    if (a[0] == EGL_RECORDABLE_ANDROID || a[0] == EGL_FRAMEBUFFER_TARGET_ANDROID || a[0] == EGL_NATIVE_RENDERABLE ||
        a[0] == EGL_NATIVE_VISUAL_TYPE) continue;
    if (a[0] == EGL_NATIVE_VISUAL_ID) {
      visual = value == EGL_DONT_CARE ? 0 : value;
      continue;
    }
    if (a[0] == EGL_RED_SIZE && value > 8) deep = 1;
    if (a[0] == EGL_SURFACE_TYPE && value != EGL_DONT_CARE) value = value & (EGL_WINDOW_BIT | EGL_PBUFFER_BIT) ? EGL_PBUFFER_BIT : 0;
    keep[n++] = a[0];
    keep[n++] = value;
  }
  keep[n] = EGL_NONE;
  EGLConfig all[512];
  EGLint found = 0;
  if (!egl.eglChooseConfig(g_display, keep, all, 512, &found)) return EGL_FALSE;
  int kept = 0;
  for (int i = 0; i < found; i++) {
    EGLint id = 0;
    if (!eglGetConfigAttrib(d, all[i], EGL_NATIVE_VISUAL_ID, &id)) continue;
    if (visual ? id != visual : id > 4 && !deep) continue;  // (the deepest colours come first, and few want them)
    if (out && kept < room) out[kept] = all[i];
    kept++;
  }
  *count = out && kept > room ? room : kept;
  return EGL_TRUE;
}

EXPORT EGLBoolean eglGetConfigAttrib(EGLDisplay d, EGLConfig config, EGLint what, EGLint* value) {
  EGLint red = 0, alpha = 0;
  switch (what) {
    case EGL_NATIVE_VISUAL_ID:
      egl.eglGetConfigAttrib(g_display, config, EGL_RED_SIZE, &red);
      egl.eglGetConfigAttrib(g_display, config, EGL_ALPHA_SIZE, &alpha);
      *value = red == 5 ? 4 : red == 10 ? 0x2B : red == 16 ? 0x16 : alpha ? 1 : 2;
      return EGL_TRUE;
    case EGL_RECORDABLE_ANDROID: case EGL_FRAMEBUFFER_TARGET_ANDROID: *value = EGL_TRUE; return EGL_TRUE;
    case EGL_NATIVE_RENDERABLE: *value = EGL_FALSE; return EGL_TRUE;
    case EGL_NATIVE_VISUAL_TYPE: *value = EGL_NONE; return EGL_TRUE;
    case EGL_SURFACE_TYPE:
      if (!egl.eglGetConfigAttrib(g_display, config, what, value)) return EGL_FALSE;
      *value = *value & EGL_PBUFFER_BIT ? EGL_PBUFFER_BIT | EGL_WINDOW_BIT | EGL_SWAP_BEHAVIOR_PRESERVED_BIT : 0;
      return EGL_TRUE;
    default: return egl.eglGetConfigAttrib(g_display, config, what, value);
  }
}

// ---------------------------------------------------------------- contexts
struct Member {
  struct Member* next;
  EGLContext context;
  unsigned group;
};
static struct Member* g_members;
static pthread_mutex_t g_members_lock = PTHREAD_MUTEX_INITIALIZER;

static unsigned GroupOf(EGLContext c) {
  unsigned group = 0;
  pthread_mutex_lock(&g_members_lock);
  for (struct Member* m = g_members; m && !group; m = m->next) {
    if (m->context == c) group = m->group;
  }
  pthread_mutex_unlock(&g_members_lock);
  return group;
}
static void Leave(EGLContext c) {
  pthread_mutex_lock(&g_members_lock);
  for (struct Member** at = &g_members; *at;) {
    struct Member* m = *at;
    if (m->context == c) {
      *at = m->next;
      free(m);
    } else {
      at = &m->next;
    }
  }
  pthread_mutex_unlock(&g_members_lock);
}
static void Join(EGLContext c, EGLContext share) {
  static unsigned last;
  const unsigned with = share ? GroupOf(share) : 0;
  struct Member* m = malloc(sizeof *m);
  Leave(c);  // (the number of one that was destroyed)
  pthread_mutex_lock(&g_members_lock);
  *m = (struct Member){g_members, c, with ? with : ++last};
  g_members = m;
  pthread_mutex_unlock(&g_members_lock);
}

EXPORT EGLContext eglCreateContext(EGLDisplay d, EGLConfig config, EGLContext share, const EGLint* wanted) {
  EGLint keep[9] = {EGL_CONTEXT_CLIENT_VERSION, 1, EGL_CONTEXT_MINOR_VERSION_KHR, 0, EGL_NONE};
  int n = 4;
  for (const EGLint* a = wanted; a && *a != EGL_NONE; a += 2) {
    if (a[0] == EGL_CONTEXT_CLIENT_VERSION) keep[1] = a[1];
    if (a[0] == EGL_CONTEXT_MINOR_VERSION_KHR) keep[3] = a[1];
    // Whether the program is told when the graphics card starts anew.  Android's web view has WebGL only then.
    if ((a[0] == EGL_CONTEXT_OPENGL_ROBUST_ACCESS_EXT || a[0] == EGL_CONTEXT_OPENGL_RESET_NOTIFICATION_STRATEGY_EXT) && n < 8) {
      keep[n++] = a[0];
      keep[n++] = a[1];
    }
  }
  keep[n] = EGL_NONE;
  const int two = keep[1] == 2;
  if (two) keep[1] = 3;  // it can do all of 2, and pictures need it
  EGLContext c = egl.eglCreateContext(g_display, config, share, keep);
  if (!c) LOGE("no context for OpenGL ES %d.%d: %x", two ? 2 : keep[1], keep[3], t_error = egl.eglGetError());
  if (c) Join(c, share);
  return c;
}
EXPORT EGLBoolean eglDestroyContext(EGLDisplay d, EGLContext c) {
  const EGLBoolean done = egl.eglDestroyContext(g_display, c);
  if (done) Leave(c);
  return done;
}
EXPORT EGLBoolean eglQueryContext(EGLDisplay d, EGLContext c, EGLint what, EGLint* value) {
  return egl.eglQueryContext(g_display, c, what, value);
}
EXPORT EGLBoolean eglMakeCurrent(EGLDisplay d, EGLSurface draw, EGLSurface read, EGLContext c) {
  if (c) {
    Fit(draw);
    if (read != draw) Fit(read);
  }
  if (!egl.eglMakeCurrent(g_display, HostSurface(draw), HostSurface(read), c)) return EGL_FALSE;
  t_draw = c ? draw : NULL;
  t_read = c ? read : NULL;
  if (c != t_context) {
    EGLint version = 0;
    t_old = c && egl.eglQueryContext(g_display, c, EGL_CONTEXT_CLIENT_VERSION, &version) && version == 1;
    t_group = c ? GroupOf(c) : 0;
  }
  t_context = c;
  return EGL_TRUE;
}
EXPORT EGLContext eglGetCurrentContext(void) { return t_context; }
EXPORT EGLSurface eglGetCurrentSurface(EGLint which) { return which == EGL_READ ? t_read : t_draw; }
EXPORT EGLDisplay eglGetCurrentDisplay(void) { return t_context ? g_display : EGL_NO_DISPLAY; }
EXPORT EGLBoolean eglBindAPI(EGLenum api) { return api == EGL_OPENGL_ES_API ? EGL_TRUE : Fail(EGL_BAD_PARAMETER); }
EXPORT EGLenum eglQueryAPI(void) { return EGL_OPENGL_ES_API; }
EXPORT EGLBoolean eglWaitGL(void) { return egl.eglWaitClient(); }
EXPORT EGLBoolean eglWaitClient(void) { return egl.eglWaitClient(); }
EXPORT EGLBoolean eglWaitNative(EGLint engine) { return EGL_TRUE; }
EXPORT EGLBoolean eglReleaseThread(void) {
  t_draw = t_read = NULL;
  t_context = EGL_NO_CONTEXT;
  t_error = EGL_SUCCESS;
  return g_display ? egl.eglReleaseThread() : EGL_TRUE;
}
EXPORT EGLint eglGetError(void) {
  const EGLint error = t_error;
  t_error = EGL_SUCCESS;
  if (error != EGL_SUCCESS || !g_display) return error;
  return egl.eglGetError();
}
EXPORT EGLSurface eglCreatePbufferFromClientBuffer(EGLDisplay d, EGLenum t, EGLClientBuffer b, EGLConfig c, const EGLint* a) {
  return Fail(EGL_BAD_PARAMETER), EGL_NO_SURFACE;
}

// While one thread waits inside of ANGLE nobody else could draw (runtime/gl.cc), so it asks again and again.
#define WAIT(ask, late, time)                                                 \
  struct timespec ts;                                                         \
  clock_gettime(CLOCK_MONOTONIC, &ts);                                        \
  const uint64_t start = ts.tv_sec * 1000000000ull + ts.tv_nsec;              \
  for (int turn = 0;; turn++) {                                               \
    const __typeof__(ask) now = ask;                                          \
    if (now != late) return now;                                              \
    clock_gettime(CLOCK_MONOTONIC, &ts);                                      \
    if (ts.tv_sec * 1000000000ull + ts.tv_nsec - start >= time) return now;   \
    nanosleep(&(struct timespec){0, turn < 20 ? 50000 : 500000}, NULL);       \
  }
EXPORT GLenum glClientWaitSync(GLsync s, GLbitfield flags, GLuint64 time) {
  WAIT(host.glClientWaitSync(s, flags, 0), GL_TIMEOUT_EXPIRED, time)
}

// ---------------------------------------------------------------- pictures as textures
// A buffer that the graphics card uses has a copy there.  Whoever wrote last
// has the right pixels: `written` of the buffer against `seen` here.
struct Copy {
  struct Copy* next;
  uint64_t id;
  struct ANativeWindowBuffer* native;  // held while there are images of it
  struct Buffer* buffer;
  GLuint texture;     // of the helper
  EGLImageKHR image;  // of Windows
  uint32_t seen;
  int images;
  int target, dirty;  // the card draws into it; the card has written into it
};
struct Image {
  struct Copy* copy;  // or
  EGLImageKHR host;   // an image of something in OpenGL
};
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static struct Copy* g_copies;
static atomic_int g_count;
// Which textures of programs are images: those of buffers have a copy, others are of something else in OpenGL.
// As many as there are: one that is forgotten would be written without its buffer hearing of it.
static struct Bound { GLuint texture; unsigned group; int used; struct Copy* copy; } *g_bound;
static int g_bounds;
static atomic_int g_any;  // there has been one

static int Clamp(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

// YUV of video and cameras (BT.601) to RGB.
static uint8_t* Colours(const struct Buffer* b) {
  const uint8_t* y = (const uint8_t*)b + kBufferPixels;
  const int s = b->stride, w = b->width, h = b->height, planar = b->format == 0x32315659;
  const int half = planar ? (s / 2 + 15) & ~15 : s, step = planar ? 1 : 2;
  const uint8_t* second = y + (size_t)s * h;
  const uint8_t *u = second, *v = second + 1;
  if (b->format == 0x11) u = second + 1, v = second;
  if (planar) v = second, u = second + (size_t)half * ((h + 1) / 2);
  uint8_t *out = malloc((size_t)w * h * 4), *to = out;
  for (int row = 0; row < h; row++) {
    for (int x = 0; x < w; x++, to += 4) {
      const int l = 298 * (y[(size_t)s * row + x] - 16) + 128;
      const size_t at = (size_t)half * (row / 2) + x / 2 * step;
      const int cb = u[at] - 128, cr = v[at] - 128;
      to[0] = Clamp((l + 409 * cr) >> 8);
      to[1] = Clamp((l - 100 * cb - 208 * cr) >> 8);
      to[2] = Clamp((l + 516 * cb) >> 8);
      to[3] = 255;
    }
  }
  return out;
}

static int PixelFormat(int format, GLenum* inside, GLenum* order, GLenum* type) {
  *type = GL_UNSIGNED_BYTE;
  switch (format) {
    case 1: case 2: case 0x22: *inside = GL_RGBA8; *order = GL_RGBA; return 1;
    case 5: *inside = GL_RGBA8; *order = GL_RGBA; return 1;
    case 3: *inside = GL_RGB8; *order = GL_RGB; return 1;
    case 4: *inside = GL_RGB565; *order = GL_RGB; *type = GL_UNSIGNED_SHORT_5_6_5; return 1;
    case 0x16: *inside = GL_RGBA16F; *order = GL_RGBA; *type = GL_HALF_FLOAT; return 1;
    case 0x2B: *inside = GL_RGB10_A2; *order = GL_RGBA; *type = GL_UNSIGNED_INT_2_10_10_10_REV; return 1;
    case 0x38: *inside = GL_R8; *order = GL_RED; return 1;
    case 0x11: case 0x23: case 0x32315659: *inside = GL_RGBA8; *order = GL_RGBA; return 1;
    default: return 0;
  }
}

static int IsYuv(int format) { return format == 0x11 || format == 0x23 || format == 0x32315659; }

// With the lock, and the helper current.
static void Upload(struct Copy* c) {
  struct Buffer* b = c->buffer;
  GLenum inside, order, type;
  if (!PixelFormat(b->format, &inside, &order, &type)) return;
  const uint32_t written = atomic_load(&b->written);
  uint8_t* converted = IsYuv(b->format) ? Colours(b) : NULL;
  host.glBindTexture(GL_TEXTURE_2D, c->texture);
  host.glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
  // (rows of 3 bytes a dot are packed as well)
  host.glPixelStorei(GL_UNPACK_ROW_LENGTH, converted ? 0 : b->stride);
  host.glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, b->width, b->height, order, type,
                       converted ? converted : (uint8_t*)b + kBufferPixels);
  free(converted);
  c->seen = written;
  c->dirty = 0;
}

static void Helper(void) { egl.eglMakeCurrent(g_display, EGL_NO_SURFACE, EGL_NO_SURFACE, g_helper); }

// EGL_KHR_fence_sync and EGL_KHR_wait_sync, which ANGLE does not have on Direct3D 11.  All contexts there give
// their commands to one queue at once, so a fence that the helper puts into it comes after everything that any
// context has drawn so far, and can be asked for by a thread without a context.
struct Sync {
  struct Sync* next;
  GLsync fence;
  int users;  // the program, and those who wait
  int signaled;
};
static struct Sync* g_syncs;  // with the lock

// With the lock.  The same, if it is still there.
static struct Sync* Known(EGLSyncKHR s) {
  struct Sync* one = g_syncs;
  while (one && one != s) one = one->next;
  return one;
}

// With the lock.
static void LetSyncGo(struct Sync* s) {
  if (--s->users) return;
  Helper();
  host.glDeleteSync(s->fence);
  Restore();
  free(s);
}

// With the lock.  Whether the card has come to it.
static int Reached(struct Sync* s, int flush) {
  if (s->signaled) return 1;
  Helper();
  const GLenum now = host.glClientWaitSync(s->fence, flush ? GL_SYNC_FLUSH_COMMANDS_BIT : 0, 0);
  // (A card that was lost has nothing more to do.)
  s->signaled = now != GL_TIMEOUT_EXPIRED;
  if (now == GL_WAIT_FAILED) LOGE("a fence is lost: %x", host.glGetError());
  Restore();
  return s->signaled;
}

EXPORT EGLSyncKHR eglCreateSyncKHR(EGLDisplay d, EGLenum type, const EGLint* a) {
  if (type != EGL_SYNC_FENCE_KHR || (a && *a != EGL_NONE)) return Fail(EGL_BAD_ATTRIBUTE), EGL_NO_SYNC_KHR;
  if (t_context == EGL_NO_CONTEXT) return Fail(EGL_BAD_MATCH), EGL_NO_SYNC_KHR;
  struct Sync* s = calloc(1, sizeof *s);
  if (!s) return Fail(EGL_BAD_ALLOC), EGL_NO_SYNC_KHR;
  pthread_mutex_lock(&g_lock);
  Helper();
  s->fence = host.glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
  Restore();
  if (s->fence) {
    s->users = 1;
    s->next = g_syncs;
    g_syncs = s;
  }
  pthread_mutex_unlock(&g_lock);
  if (s->fence) return s;
  free(s);
  return Fail(EGL_BAD_ALLOC), EGL_NO_SYNC_KHR;
}

EXPORT EGLBoolean eglDestroySyncKHR(EGLDisplay d, EGLSyncKHR which) {
  pthread_mutex_lock(&g_lock);
  struct Sync* s = Known(which);
  if (s) {
    struct Sync** at = &g_syncs;
    while (*at != s) at = &(*at)->next;
    *at = s->next;
    LetSyncGo(s);
  }
  pthread_mutex_unlock(&g_lock);
  return s ? EGL_TRUE : Fail(EGL_BAD_PARAMETER);
}

static int Asked(struct Sync* s, int flush) {
  pthread_mutex_lock(&g_lock);
  const int reached = Reached(s, flush);
  pthread_mutex_unlock(&g_lock);
  return reached;
}
static EGLint WaitFor(struct Sync* s, EGLint flags, EGLTimeKHR time) {
  WAIT((EGLint)(Asked(s, flags & EGL_SYNC_FLUSH_COMMANDS_BIT_KHR) ? EGL_CONDITION_SATISFIED_KHR : EGL_TIMEOUT_EXPIRED_KHR),
       EGL_TIMEOUT_EXPIRED_KHR, time)
}
EXPORT EGLint eglClientWaitSyncKHR(EGLDisplay d, EGLSyncKHR which, EGLint flags, EGLTimeKHR time) {
  pthread_mutex_lock(&g_lock);
  struct Sync* s = Known(which);
  if (s) s->users++;
  pthread_mutex_unlock(&g_lock);
  if (!s) return Fail(EGL_BAD_PARAMETER);
  const EGLint result = WaitFor(s, flags, time);
  pthread_mutex_lock(&g_lock);
  LetSyncGo(s);
  pthread_mutex_unlock(&g_lock);
  return result;
}

// What this context draws from now on is in the queue after the fence already.
EXPORT EGLint eglWaitSyncKHR(EGLDisplay d, EGLSyncKHR which, EGLint flags) {
  if (t_context == EGL_NO_CONTEXT) return Fail(EGL_BAD_MATCH);
  pthread_mutex_lock(&g_lock);
  const int known = Known(which) != NULL;
  pthread_mutex_unlock(&g_lock);
  return known && !flags ? EGL_TRUE : Fail(EGL_BAD_PARAMETER);
}

EXPORT EGLBoolean eglGetSyncAttribKHR(EGLDisplay d, EGLSyncKHR which, EGLint what, EGLint* value) {
  pthread_mutex_lock(&g_lock);
  struct Sync* s = Known(which);
  EGLint error = s && value ? EGL_SUCCESS : EGL_BAD_PARAMETER;
  if (error == EGL_SUCCESS) switch (what) {
    case EGL_SYNC_TYPE_KHR: *value = EGL_SYNC_FENCE_KHR; break;
    case EGL_SYNC_CONDITION_KHR: *value = EGL_SYNC_PRIOR_COMMANDS_COMPLETE_KHR; break;
    case EGL_SYNC_STATUS_KHR: *value = Reached(s, 0) ? EGL_SIGNALED_KHR : EGL_UNSIGNALED_KHR; break;
    default: error = EGL_BAD_ATTRIBUTE;
  }
  pthread_mutex_unlock(&g_lock);
  return error == EGL_SUCCESS ? EGL_TRUE : Fail(error);
}

// The way back.  With the lock, and the helper current.
static void Download(struct Copy* c) {
  struct Buffer* b = c->buffer;
  GLenum inside, order, type;
  if (!(c->dirty || c->target) || c->seen != atomic_load(&b->written) || IsYuv(b->format) ||
      !PixelFormat(b->format, &inside, &order, &type)) return;
  GLuint frame;
  host.glGenFramebuffers(1, &frame);
  host.glBindFramebuffer(GL_READ_FRAMEBUFFER, frame);
  host.glFramebufferTexture2D(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, c->texture, 0);
  host.glPixelStorei(GL_PACK_ALIGNMENT, 1);
  host.glPixelStorei(GL_PACK_ROW_LENGTH, b->stride);
  host.glReadPixels(0, 0, b->width, b->height, order, type, (uint8_t*)b + kBufferPixels);
  host.glDeleteFramebuffers(1, &frame);
  c->dirty = 0;
}

// The mapper asks this before a program looks at the memory.
static void BeforeRead(struct Buffer* b) {
  if (atomic_load(&g_count) == 0) return;
  pthread_mutex_lock(&g_lock);
  struct Copy* c = g_copies;
  while (c && c->id != b->id) c = c->next;
  if (c && (c->dirty || c->target)) {
    Helper();
    Download(c);
    Restore();
  }
  pthread_mutex_unlock(&g_lock);
}

static void Gone(uint64_t id) {}  // its images hold a buffer

static struct Copy* CopyOf(struct ANativeWindowBuffer* native) {
  struct Buffer* b = window_calls.buffer(native->handle);
  GLenum inside, order, type;
  if (!b || !PixelFormat(b->format, &inside, &order, &type)) {
    LOGE("no texture of a buffer in format %d", b ? b->format : -1);
    return NULL;
  }
  struct Copy* c = g_copies;
  while (c && c->id != b->id) c = c->next;
  if (!c) {
    c = calloc(1, sizeof *c);
    c->id = b->id;
    c->native = native;
    c->buffer = b;
    native->common.incRef(&native->common);
    Helper();
    host.glGenTextures(1, &c->texture);
    host.glBindTexture(GL_TEXTURE_2D, c->texture);
    host.glTexStorage2D(GL_TEXTURE_2D, 1, inside, b->width, b->height);
    host.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    host.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    host.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    Upload(c);
    c->image = egl.eglCreateImageKHR(g_display, g_helper, EGL_GL_TEXTURE_2D_KHR, (EGLClientBuffer)(uintptr_t)c->texture, NULL);
    const GLenum wrong = host.glGetError();
    if (!c->image) LOGE("no image of %ux%u: %x %x", b->width, b->height, egl.eglGetError(), wrong);
    Restore();
    c->next = g_copies;
    g_copies = c;
    atomic_fetch_add(&g_count, 1);
  }
  c->images++;
  return c;
}

static void Drop(struct Copy* c) {
  if (--c->images) return;
  for (struct Copy** p = &g_copies; *p; p = &(*p)->next) {
    if (*p == c) {
      *p = c->next;
      break;
    }
  }
  for (int i = 0; i < g_bounds; i++) {
    if (g_bound[i].copy == c) g_bound[i].copy = NULL;
  }
  Helper();
  Download(c);
  if (c->image) egl.eglDestroyImageKHR(g_display, c->image);
  host.glDeleteTextures(1, &c->texture);
  Restore();
  c->native->common.decRef(&c->native->common);
  free(c);
  atomic_fetch_sub(&g_count, 1);
}

EXPORT EGLImageKHR eglCreateImageKHR(EGLDisplay d, EGLContext c, EGLenum target, EGLClientBuffer from, const EGLint* a) {
  struct Image image = {0};
  if (target == EGL_NATIVE_BUFFER_ANDROID) {
    struct ANativeWindowBuffer* native = (struct ANativeWindowBuffer*)from;
    if (!native) return Fail(EGL_BAD_PARAMETER), EGL_NO_IMAGE_KHR;
    pthread_mutex_lock(&g_lock);
    image.copy = CopyOf(native);
    pthread_mutex_unlock(&g_lock);
    if (!image.copy) return Fail(EGL_BAD_PARAMETER), EGL_NO_IMAGE_KHR;
  } else {
    image.host = egl.eglCreateImageKHR(g_display, c, target, from, a);
    if (!image.host) return EGL_NO_IMAGE_KHR;
  }
  struct Image* result = malloc(sizeof *result);
  *result = image;
  return result;
}

EXPORT EGLBoolean eglDestroyImageKHR(EGLDisplay d, EGLImageKHR which) {
  struct Image* image = which;
  if (!image) return Fail(EGL_BAD_PARAMETER);
  if (image->copy) {
    pthread_mutex_lock(&g_lock);
    Drop(image->copy);
    pthread_mutex_unlock(&g_lock);
  } else {
    egl.eglDestroyImageKHR(g_display, image->host);
  }
  free(image);
  return EGL_TRUE;
}

// The image of Windows, with the newest pixels.
static EGLImageKHR Newest(struct Image* image) {
  if (!image) return EGL_NO_IMAGE_KHR;
  struct Copy* c = image->copy;
  if (!c) return image->host;
  if (c->seen != atomic_load(&c->buffer->written)) {
    Helper();
    Upload(c);
    host.glFlush();
    Restore();
  }
  return c->image;
}

EXPORT void glEGLImageTargetTexture2DOES(GLenum target, GLeglImageOES which) {
  struct Image* image = which;
  pthread_mutex_lock(&g_lock);
  host.glEGLImageTargetTexture2DOES(target, Newest(image));
  if (image) {
    GLint texture = 0;
    host.glGetIntegerv(target == GL_TEXTURE_EXTERNAL_OES ? GL_TEXTURE_BINDING_EXTERNAL_OES : GL_TEXTURE_BINDING_2D, &texture);
    int at = 0, free_one = -1;
    for (; at < g_bounds && !(g_bound[at].texture == (GLuint)texture && g_bound[at].group == t_group); at++) {
      if (free_one < 0 && !g_bound[at].used) free_one = at;
    }
    if (at == g_bounds && free_one >= 0) at = free_one;
    if (at == g_bounds) {
      const int more = g_bounds ? g_bounds * 2 : 64;
      struct Bound* all = realloc(g_bound, more * sizeof *all);
      if (!all) {
        LOGE("no memory for %d textures", more);
        abort();
      }
      memset(all + g_bounds, 0, (more - g_bounds) * sizeof *all);
      g_bound = all;
      g_bounds = more;
    }
    g_bound[at].texture = texture;
    g_bound[at].group = t_group;
    g_bound[at].used = 1;
    atomic_store(&g_any, 1);
    g_bound[at].copy = image->copy;
  }
  pthread_mutex_unlock(&g_lock);
}

EXPORT void glEGLImageTargetRenderbufferStorageOES(GLenum target, GLeglImageOES which) {
  struct Image* image = which;
  pthread_mutex_lock(&g_lock);
  host.glEGLImageTargetRenderbufferStorageOES(target, Newest(image));
  if (image && image->copy) image->copy->target = 1;
  pthread_mutex_unlock(&g_lock);
}
EXPORT void glEGLImageTargetTexStorageEXT(GLenum target, GLeglImageOES image, const GLint* attributes) {
  glEGLImageTargetTexture2DOES(target, image);
}
EXPORT void glEGLImageTargetTextureStorageEXT(GLuint texture, GLeglImageOES image, const GLint* attributes) {}

// The card writes into a buffer through the texture that is its image.
static void Wrote(GLuint texture, int target) {
  pthread_mutex_lock(&g_lock);
  for (int i = 0; i < g_bounds; i++) {
    if (g_bound[i].copy && g_bound[i].texture == texture && g_bound[i].group == t_group) {
      g_bound[i].copy->dirty = 1;
      g_bound[i].copy->target |= target;
    }
  }
  pthread_mutex_unlock(&g_lock);
}
static void WroteBound(GLenum target) {
  if (target != GL_TEXTURE_2D || atomic_load(&g_count) == 0) return;
  GLint texture = 0;
  host.glGetIntegerv(GL_TEXTURE_BINDING_2D, &texture);
  if (texture) Wrote(texture, 0);
}

EXPORT void glFramebufferTexture2D(GLenum target, GLenum attachment, GLenum kind, GLuint texture, GLint level) {
  host.glFramebufferTexture2D(target, attachment, kind, texture, level);
  if (texture && atomic_load(&g_count)) Wrote(texture, 1);
}
EXPORT void glTexSubImage2D(GLenum target, GLint level, GLint x, GLint y, GLsizei width, GLsizei height, GLenum format,
                            GLenum type, const void* pixels) {
  host.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels);
  WroteBound(target);
}

// The number of this texture if it is an image, or 0.
static GLuint BoundImage(GLenum target) {
  if (target != GL_TEXTURE_2D || !atomic_load(&g_any)) return 0;
  GLint texture = 0;
  GLuint found = 0;
  host.glGetIntegerv(GL_TEXTURE_BINDING_2D, &texture);
  pthread_mutex_lock(&g_lock);
  for (int i = 0; i < g_bounds && texture && !found; i++) {
    if (g_bound[i].used && g_bound[i].texture == (GLuint)texture && g_bound[i].group == t_group) found = texture;
  }
  pthread_mutex_unlock(&g_lock);
  return found;
}
static void Forget(GLuint texture) {
  pthread_mutex_lock(&g_lock);
  for (int i = 0; i < g_bounds; i++) {
    if (g_bound[i].texture == texture && g_bound[i].group == t_group) {
      g_bound[i].copy = NULL;
      g_bound[i].used = 0;
    }
  }
  pthread_mutex_unlock(&g_lock);
}
// A texture gets memory of its own again.
static void OwnAgain(GLenum target) {
  const GLuint texture = BoundImage(target);
  if (texture) Forget(texture);
}
EXPORT void glDeleteTextures(GLsizei n, const GLuint* textures) {
  for (GLsizei i = 0; atomic_load(&g_any) && textures && i < n; i++) Forget(textures[i]);
  host.glDeleteTextures(n, textures);
}
EXPORT void glCopyTexImage2D(GLenum target, GLint level, GLenum inside, GLint x, GLint y, GLsizei width, GLsizei height,
                             GLint border) {
  OwnAgain(target);
  host.glCopyTexImage2D(target, level, inside, x, y, width, height, border);
}

// ANGLE takes the memory of every texture for one of its own kind when it copies out of a framebuffer
// (Renderer11::copyImage2D: TextureStorage11_EGLImage as TextureStorage11_2D), and crashes with images.
// A blit gives the same pixels, and finds its target by the way that drawing takes.
EXPORT void glCopyTexSubImage2D(GLenum target, GLint level, GLint to_x, GLint to_y, GLint x, GLint y, GLsizei width,
                                GLsizei height) {
  const GLuint texture = t_old ? 0 : BoundImage(target);  // (OpenGL ES 1 has no blit)
  if (!texture) {
    host.glCopyTexSubImage2D(target, level, to_x, to_y, x, y, width, height);
    return;
  }
  GLint before = 0;
  GLuint frame = 0;
  const GLboolean cut = host.glIsEnabled(GL_SCISSOR_TEST);
  host.glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &before);
  host.glGenFramebuffers(1, &frame);
  host.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, frame);
  host.glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, level);
  if (cut) host.glDisable(GL_SCISSOR_TEST);
  host.glBlitFramebuffer(x, y, x + width, y + height, to_x, to_y, to_x + width, to_y + height,
                         GL_COLOR_BUFFER_BIT, GL_NEAREST);
  if (cut) host.glEnable(GL_SCISSOR_TEST);
  host.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, before);
  host.glDeleteFramebuffers(1, &frame);
  Wrote(texture, 0);
}

EXPORT void glTexImage2D(GLenum target, GLint level, GLint inside, GLsizei width, GLsizei height, GLint border,
                         GLenum format, GLenum type, const void* pixels) {
  OwnAgain(target);
  host.glTexImage2D(target, level, inside, width, height, border, format, type, pixels);
}

// Every phone knows ETC1, and games come with nothing else.  Here it is read as
// ETC2, whose first half it is.
static GLenum Packed(GLenum format) { return format == GL_ETC1_RGB8_OES ? GL_COMPRESSED_RGB8_ETC2 : format; }
EXPORT void glCompressedTexImage2D(GLenum target, GLint level, GLenum inside, GLsizei width, GLsizei height, GLint border,
                                   GLsizei size, const void* data) {
  host.glCompressedTexImage2D(target, level, Packed(inside), width, height, border, size, data);
}
EXPORT void glCompressedTexSubImage2D(GLenum target, GLint level, GLint x, GLint y, GLsizei width, GLsizei height,
                                      GLenum format, GLsizei size, const void* data) {
  host.glCompressedTexSubImage2D(target, level, x, y, width, height, Packed(format), size, data);
  WroteBound(target);
}

// ---------------------------------------------------------------- names
EXPORT void glDebugMessageCallback(GLDEBUGPROC callback, const void* user) {}
EXPORT void glDebugMessageCallbackKHR(GLDEBUGPROCKHR callback, const void* user) {}

// Without what only programs of Windows know.
static const char* Extensions(const char* theirs) {
  static struct { const char* theirs; char* ours; } cache[16];
  static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
  pthread_mutex_lock(&lock);
  int i = 0;
  while (i < 15 && cache[i].theirs && cache[i].theirs != theirs) i++;
  if (cache[i].theirs != theirs) {
    char* all = strdup(theirs);
    char* list = calloc(1, strlen(theirs) + 200);
    for (char *rest = all, *word; (word = strsep(&rest, " "));) {
      if (!*word || strstr(word, "_ANGLE_") || strstr(word, "_CHROMIUM_") || !strcmp(word, "GL_KHR_debug") ||
          !strcmp(word, "GL_OES_EGL_image") || !strncmp(word, "GL_OES_EGL_image_external", 25) ||
          !strncmp(word, "GL_EXT_EGL_image", 16) || !strncmp(word, "GL_NV_EGL_", 10)) continue;
      strcat(strcat(list, word), " ");
    }
    if (!strstr(list, "GL_OES_compressed_ETC1_RGB8_texture ")) strcat(list, "GL_OES_compressed_ETC1_RGB8_texture ");
    strcat(list, "GL_OES_EGL_image GL_OES_EGL_image_external GL_OES_EGL_image_external_essl3");
    free(all);
    cache[i].theirs = theirs;
    cache[i].ours = list;  // (never freed: programs may keep it)
  }
  const char* result = cache[i].ours;
  pthread_mutex_unlock(&lock);
  return result;
}

// The same list, one by one.
static int Extension(int number, char* out, size_t room) {
  const char* theirs = (const char*)host.glGetString(GL_EXTENSIONS);
  int count = 0;
  for (const char* at = theirs ? Extensions(theirs) : ""; *at; count++) {
    const size_t n = strcspn(at, " ");
    if (count == number && n < room) snprintf(out, room, "%.*s", (int)n, at);
    at += n;
    while (*at == ' ') at++;
  }
  return count;
}
EXPORT const GLubyte* glGetStringi(GLenum name, GLuint number) {
  static __thread char text[128];
  if (name != GL_EXTENSIONS || (int)number < 0) return host.glGetStringi(name, number);
  *text = 0;
  if ((int)number >= Extension(number, text, sizeof text)) return host.glGetStringi(name, ~0u);  // (which is an error)
  // What it gives must stay: each name is kept once.
  static const char* kept[512];
  static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
  pthread_mutex_lock(&lock);
  int i = 0;
  while (i < 511 && kept[i] && strcmp(kept[i], text)) i++;
  if (!kept[i]) kept[i] = strdup(text);
  const char* result = kept[i];
  pthread_mutex_unlock(&lock);
  return (const GLubyte*)result;
}
EXPORT void glGetIntegerv(GLenum name, GLint* out) {
  if (name == GL_NUM_EXTENSIONS && out) {
    *out = Extension(-1, NULL, 0);
    return;
  }
  host.glGetIntegerv(name, out);
  if (name == GL_NUM_COMPRESSED_TEXTURE_FORMATS && out) ++*out;
  if (name == GL_COMPRESSED_TEXTURE_FORMATS && out) {
    GLint count = 0;
    host.glGetIntegerv(GL_NUM_COMPRESSED_TEXTURE_FORMATS, &count);
    out[count] = GL_ETC1_RGB8_OES;
  }
}

EXPORT const GLubyte* glGetString(GLenum name) {
  const char* theirs = (const char*)host.glGetString(name);
  if (!theirs) return NULL;
  switch (name) {
    case GL_EXTENSIONS: return (const GLubyte*)Extensions(theirs);
    case GL_VENDOR: return (const GLubyte*)"Android engine";
    case GL_VERSION: {
      // "OpenGL ES 3.0.0 (ANGLE ...)": programs that see that name expect its other functions.
      static __thread char text[64];
      snprintf(text, sizeof text, "%.13s Android engine", theirs);
      return (const GLubyte*)text;
    }
    case GL_RENDERER: {
      static char text[128];
      const char* comma = strchr(theirs, ',');
      if (!*text) snprintf(text, sizeof text, "%.*s", 100, comma ? comma + 2 : theirs);
      return (const GLubyte*)text;
    }
    default: return (const GLubyte*)theirs;
  }
}

EXPORT __eglMustCastToProperFunctionPointerType eglGetProcAddress(const char* name) {
  if (!strncmp(name, "egl", 3)) {
    static void* self;
    Dl_info info;
    if (!self && dladdr((void*)eglGetProcAddress, &info)) self = dlopen(info.dli_fname, RTLD_NOW);
    return self ? (__eglMustCastToProperFunctionPointerType)dlsym(self, name) : NULL;
  }
  Display();
  int low = 0, high = sizeof kFunctions / sizeof *kFunctions - 1;
  while (low <= high) {
    const int middle = (low + high) / 2, order = strcmp(name, kFunctions[middle].name);
    if (order == 0) {
      const void* theirs = ((void**)&host)[middle];
      return theirs && theirs != (void*)Missing ? (__eglMustCastToProperFunctionPointerType)kFunctions[middle].ours : NULL;
    }
    if (order < 0) high = middle - 1; else low = middle + 1;
  }
  return NULL;
}
