// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Copies out of a framebuffer into many textures that are images of one buffer.
#define EGL_EGLEXT_PROTOTYPES
#define GL_GLEXT_PROTOTYPES
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <android/hardware_buffer.h>
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum { kSide = 4 };

static void Colour(int i, GLubyte* out) {
  out[0] = i & 255;
  out[1] = (i >> 8) * 40 + 20;
  out[2] = 7;
  out[3] = 255;
}

static GLuint Frame(GLuint texture) {
  GLuint frame;
  glGenFramebuffers(1, &frame);
  glBindFramebuffer(GL_FRAMEBUFFER, frame);
  glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
  return frame;
}

// Whether the texture has this colour all over.
static int Has(GLuint texture, const GLubyte* wanted, GLubyte* seen) {
  static GLubyte all[kSide * kSide][4];
  GLuint frame = Frame(texture);
  memset(all, 0, sizeof all);
  glReadPixels(0, 0, kSide, kSide, GL_RGBA, GL_UNSIGNED_BYTE, all);
  glDeleteFramebuffers(1, &frame);
  for (int i = 0; i < kSide * kSide; i++) {
    memcpy(seen, all[i], 4);
    if (memcmp(all[i], wanted, 4)) return 0;
  }
  return 1;
}

static void Work(int count, EGLDisplay display, char* out, size_t size) {
  AHardwareBuffer_Desc want = {.width = kSide, .height = kSide, .layers = 1, .format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
      .usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT | AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN};
  AHardwareBuffer* buffer = NULL;
  if (AHardwareBuffer_allocate(&want, &buffer)) {
    snprintf(out, size, "no buffer");
    return;
  }
  const EGLint keep[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
  EGLImageKHR image = eglCreateImageKHR(display, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, eglGetNativeClientBufferANDROID(buffer), keep);
  if (!image) snprintf(out, size, "no image: %x", eglGetError());
  GLuint source, from, *textures = calloc(count, sizeof *textures);
  glGenTextures(1, &source);
  glBindTexture(GL_TEXTURE_2D, source);
  glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, kSide, kSide, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
  from = Frame(source);
  glGenTextures(count, textures);
  for (int i = 0; i < count && !*out; i++) {
    glBindTexture(GL_TEXTURE_2D, textures[i]);
    glEGLImageTargetTexture2DOES(GL_TEXTURE_2D, image);
  }
  GLubyte wanted[4] = {0}, seen[4];
  GLenum error = glGetError();
  if (error && !*out) snprintf(out, size, "binding: error %x", error);
  // The first ones too, after all of them are there.
  for (int i = 0; i < count && !*out; i++) {
    Colour(i, wanted);
    glBindFramebuffer(GL_FRAMEBUFFER, from);
    glClearColor(wanted[0] / 255.f, wanted[1] / 255.f, wanted[2] / 255.f, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    glBindTexture(GL_TEXTURE_2D, textures[i]);
    glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, kSide, kSide);
    error = glGetError();
    if (error || !Has(textures[i], wanted, seen)) {
      snprintf(out, size, "texture %d: error %x, %d,%d,%d,%d for %d,%d,%d,%d", i, error, seen[0], seen[1], seen[2], seen[3],
               wanted[0], wanted[1], wanted[2], wanted[3]);
    }
  }
  if (!*out && !Has(textures[0], wanted, seen)) snprintf(out, size, "the first does not see what the last got");
  glFinish();
  void* data = NULL;
  if (!*out && (AHardwareBuffer_lock(buffer, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, NULL, &data) || memcmp(data, wanted, 4))) {
    snprintf(out, size, "the buffer has not got the last copy");
  }
  if (data) AHardwareBuffer_unlock(buffer, NULL);
  glDeleteTextures(count, textures);
  glDeleteTextures(1, &source);
  glDeleteFramebuffers(1, &from);
  if (image) eglDestroyImageKHR(display, image);
  AHardwareBuffer_release(buffer);
  free(textures);
}

JNIEXPORT jstring JNICALL Java_org_example_checks_ChecksActivity_copyIntoImages(JNIEnv* env, jclass type, jint version, jint count) {
  char out[300] = "";
  EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
  const EGLint want[] = {EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_RED_SIZE, 8,
                         EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
  const EGLint which[] = {EGL_CONTEXT_CLIENT_VERSION, version, EGL_NONE}, side[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
  EGLConfig config;
  EGLint n = 0;
  if (!eglInitialize(display, NULL, NULL) || !eglChooseConfig(display, want, &config, 1, &n) || !n) {
    return (*env)->NewStringUTF(env, "no configuration");
  }
  EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, which);
  EGLSurface surface = eglCreatePbufferSurface(display, config, side);
  if (eglMakeCurrent(display, surface, surface, context)) {
    Work(count, display, out, sizeof out);
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
  } else {
    snprintf(out, sizeof out, "no context: %x", eglGetError());
  }
  eglDestroySurface(display, surface);
  eglDestroyContext(display, context);
  return *out ? (*env)->NewStringUTF(env, out) : NULL;
}
