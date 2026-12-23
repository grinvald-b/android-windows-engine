// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What apps do to sound: an equalizer, more bass, a wider room, more loudness, all of
// dynamics.c, and the wave that they draw.  An effect belongs to a session, which is some of the
// tracks; session 0 is all that is heard.  sound.c mixes, and Effects.java answers
// the calls.

#include "effects.h"

#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "dynamics.h"

enum { kRate = 48000, kBands = 5, kHeard = 16384 };
enum { kEqualizer, kBass, kWide, kLoud, kDynamics, kWave };  // as in Effects.java
static const float kCenters[kBands] = {60, 230, 910, 3600, 14000};

// A filter of two poles, for left and right.
struct Filter {
  float b0, b1, b2, a1, a2;
  float z[2][2];
};

struct Effect {
  struct Effect* next;
  int session, kind, on;
  int value[kBands];  // hundredths of dB, or thousands for the strength of bass and room
  struct Filter filter[kBands];
  struct Dynamics* dynamics;
  float calm;  // how much this session is turned down, so that it does not crack
  // Of the wave: what was heard, one number for left and right.
  float* heard;
  uint32_t count;
  int64_t last;
};

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static struct Effect* g_effects;

static int64_t Now(void) {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec * 1000000000ll + t.tv_nsec;
}

// The usual formulas, from the "Audio EQ Cookbook" of Robert Bristow-Johnson.
static void Peak(struct Filter* f, float hertz, float db) {
  const float a = powf(10, db / 40), w = 2 * (float)M_PI * hertz / kRate, alpha = sinf(w) / (2 * 0.96f), a0 = 1 + alpha / a;
  f->b0 = (1 + alpha * a) / a0;
  f->b1 = f->a1 = -2 * cosf(w) / a0;
  f->b2 = (1 - alpha * a) / a0;
  f->a2 = (1 - alpha / a) / a0;
}

static void LowShelf(struct Filter* f, float hertz, float db) {
  const float a = powf(10, db / 40), w = 2 * (float)M_PI * hertz / kRate, c = cosf(w);
  const float s = 2 * sqrtf(a) * sinf(w) / 2 * sqrtf(2), a0 = (a + 1) + (a - 1) * c + s;
  f->b0 = a * ((a + 1) - (a - 1) * c + s) / a0;
  f->b1 = 2 * a * ((a - 1) - (a + 1) * c) / a0;
  f->b2 = a * ((a + 1) - (a - 1) * c - s) / a0;
  f->a1 = -2 * ((a - 1) + (a + 1) * c) / a0;
  f->a2 = ((a + 1) + (a - 1) * c - s) / a0;
}

static void Pass(struct Filter* f, float* sound, int frames) {
  for (int c = 0; c < 2; c++) {
    float z0 = f->z[c][0], z1 = f->z[c][1];
    for (int i = 0; i < frames; i++) {
      const float x = sound[2 * i + c], y = f->b0 * x + z0;
      z0 = f->b1 * x - f->a1 * y + z1;
      z1 = f->b2 * x - f->a2 * y;
      sound[2 * i + c] = y;
    }
    // (numbers next to nothing make a processor slow)
    f->z[c][0] = fabsf(z0) < 1e-15f ? 0 : z0;
    f->z[c][1] = fabsf(z1) < 1e-15f ? 0 : z1;
  }
}

// Louder than the loudest is turned down at once, and comes back within a second.
static void Calm(struct Effect* e, float* sound, int frames) {
  float most = 0;
  for (int i = 0; i < 2 * frames; i++) most = fmaxf(most, fabsf(sound[i]));
  const float from = e->calm, back = fminf(1, from + 0.01f), to = most * back > 1 ? 1 / most : back;
  // Down before the peak, and up slowly.
  const float start = fminf(from, to);
  for (int i = 0; i < frames; i++) {
    const float gain = start + (to - start) * (float)(i + 1) / (float)frames;
    sound[2 * i] *= gain;
    sound[2 * i + 1] *= gain;
  }
  e->calm = to;
}

int EffectsOn(int session) {
  int on = 0;
  pthread_mutex_lock(&g_lock);
  for (const struct Effect* e = g_effects; e && !on; e = e->next) on = e->session == session && e->on;
  pthread_mutex_unlock(&g_lock);
  return on;
}

void EffectsRun(int session, float* sound, int frames) {
  pthread_mutex_lock(&g_lock);
  struct Effect* changes = 0;
  for (int kind = kEqualizer; kind <= kWave; kind++) {
    if (kind == kWave && changes) Calm(changes, sound, frames);
    for (struct Effect* e = g_effects; e; e = e->next) {
      if (e->session != session || e->kind != kind || !e->on) continue;
      if (kind < kWave && !changes) changes = e;
      if (kind == kEqualizer) {
        for (int i = 0; i < kBands; i++) if (e->value[i]) Pass(&e->filter[i], sound, frames);
      } else if (kind == kBass) {
        if (e->value[0]) Pass(&e->filter[0], sound, frames);
      } else if (kind == kWide) {
        const float wide = 1 + e->value[0] / 1000.0f;  // up to twice the difference of left and right
        for (int i = 0; i < frames; i++) {
          const float middle = (sound[2 * i] + sound[2 * i + 1]) / 2, side = (sound[2 * i] - sound[2 * i + 1]) / 2 * wide;
          sound[2 * i] = middle + side;
          sound[2 * i + 1] = middle - side;
        }
      } else if (kind == kLoud) {
        const float gain = powf(10, e->value[0] / 2000.0f);
        for (int i = 0; i < 2 * frames; i++) sound[i] *= gain;
      } else if (kind == kDynamics) {
        DynamicsRun(e->dynamics, sound, frames);
      } else {
        for (int i = 0; i < frames; i++) e->heard[e->count++ % kHeard] = (sound[2 * i] + sound[2 * i + 1]) / 2;
        e->last = Now();
      }
    }
  }
  pthread_mutex_unlock(&g_lock);
}

// ---------------------------------------------------------------- calls of Effects.java
#define CALL(type, name, ...) JNIEXPORT type JNICALL Java_engine_Native_##name(JNIEnv* env, jclass c, ##__VA_ARGS__)

CALL(jlong, effectOpen, jint session, jint kind) {
  struct Effect* e = calloc(1, sizeof *e);
  if (!e) return 0;
  e->session = session;
  e->kind = kind;
  e->calm = 1;
  if ((kind == kWave && !(e->heard = calloc(kHeard, sizeof *e->heard))) || (kind == kDynamics && !(e->dynamics = DynamicsNew()))) {
    free(e);
    return 0;
  }
  pthread_mutex_lock(&g_lock);
  e->next = g_effects;
  g_effects = e;
  pthread_mutex_unlock(&g_lock);
  return (jlong)e;
}

CALL(void, effectClose, jlong effect) {
  struct Effect* e = (struct Effect*)effect;
  pthread_mutex_lock(&g_lock);
  for (struct Effect** at = &g_effects; *at; at = &(*at)->next) {
    if (*at != e) continue;
    *at = e->next;
    break;
  }
  pthread_mutex_unlock(&g_lock);
  free(e->heard);
  DynamicsFree(e->dynamics);
  free(e);
}

CALL(void, effectSwitch, jlong effect, jboolean on) {
  struct Effect* e = (struct Effect*)effect;
  pthread_mutex_lock(&g_lock);
  if (on && !e->on) {
    for (int i = 0; i < kBands; i++) memset(e->filter[i].z, 0, sizeof e->filter[i].z);
    e->calm = 1;
    if (e->dynamics) DynamicsStart(e->dynamics);
  }
  e->on = on;
  pthread_mutex_unlock(&g_lock);
}

CALL(void, effectSet, jlong effect, jint which, jint value) {
  struct Effect* e = (struct Effect*)effect;
  if (which < 0 || which >= kBands) return;
  pthread_mutex_lock(&g_lock);
  e->value[which] = value;
  if (e->kind == kEqualizer) Peak(&e->filter[which], kCenters[which], value / 100.0f);
  if (e->kind == kBass) LowShelf(&e->filter[0], 100, value * 0.012f);  // up to 12 dB
  pthread_mutex_unlock(&g_lock);
}

CALL(void, effectNumbers, jlong effect, jint part, jint side, jint band, jintArray values) {
  struct Effect* e = (struct Effect*)effect;
  jint all[16];
  const int count = (*env)->GetArrayLength(env, values);
  if (!e->dynamics || count > 16) return;
  (*env)->GetIntArrayRegion(env, values, 0, count, all);
  pthread_mutex_lock(&g_lock);
  DynamicsSet(e->dynamics, part, side, band, all, count);
  pthread_mutex_unlock(&g_lock);
}

// Copies the last ones that were heard; what is on its way to the loudspeaker is left out.
static int Last(struct Effect* e, float* to, int count, int late) {
  pthread_mutex_lock(&g_lock);
  const int fresh = Now() - e->last < 200000000 && e->count >= (uint32_t)(count + late);
  for (int i = 0; i < count; i++) to[i] = fresh ? e->heard[(e->count - late - count + i) % kHeard] : 0;
  pthread_mutex_unlock(&g_lock);
  return fresh;
}

// The wave as bytes around 128.  "full": quiet sound fills them too.
CALL(void, effectWave, jlong effect, jbyteArray to, jint late, jboolean full) {
  float sound[1024];
  jbyte bytes[1024];
  const int count = (*env)->GetArrayLength(env, to);
  if (count > 1024) return;
  Last((struct Effect*)effect, sound, count, late < 0 ? 0 : late > kHeard / 2 ? kHeard / 2 : late);
  float most = 0;
  for (int i = 0; i < count; i++) most = fmaxf(most, fabsf(sound[i]));
  const float gain = full && most > 1 / 32768.0f ? 1 / most : 1;
  for (int i = 0; i < count; i++) {
    const float v = sound[i] * gain;
    bytes[i] = (jbyte)(uint8_t)(128 + (int)lrintf(127 * (v > 1 ? 1 : v < -1 ? -1 : v)));
  }
  (*env)->SetByteArrayRegion(env, to, 0, count, bytes);
}

// The peak and the mean of the last 100 ms, in hundredths of dB.
CALL(void, effectLevels, jlong effect, jintArray to) {
  float sound[kRate / 10];
  Last((struct Effect*)effect, sound, kRate / 10, 0);
  float most = 0, sum = 0;
  for (int i = 0; i < kRate / 10; i++) {
    most = fmaxf(most, fabsf(sound[i]));
    sum += sound[i] * sound[i];
  }
  const float mean = sqrtf(sum / (kRate / 10));
  const jint levels[2] = {most < 1.6e-5f ? -9600 : (jint)(2000 * log10f(most)), mean < 1.6e-5f ? -9600 : (jint)(2000 * log10f(mean))};
  (*env)->SetIntArrayRegion(env, to, 0, 2, levels);
}
