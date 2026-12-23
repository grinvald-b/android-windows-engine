// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The equalizers and compressors work on frequencies: pieces of 1024 samples that overlap by
// half are taken apart by a Fourier transform, each frequency gets its gain, and they are put
// together again.  Both sides are transformed at once, as one complex signal.  So what is heard
// comes 21 ms later; the gain and the limiter alone need no such time.

#include "dynamics.h"

#include <math.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

enum { kRate = 48000, kSize = 1024, kHop = kSize / 2, kMost = 128 };
enum {  // the parts, as in DynamicsProcessing.java
  kInputGain = 0x20, kArchitecture = 0x30, kPreEq = 0x40, kPreEqBand = 0x45, kMbc = 0x50, kMbcBand = 0x55,
  kPostEq = 0x60, kPostEqBand = 0x65, kLimiter = 0x70
};

struct Band {
  int on;
  float cutoff;  // it goes from the cutoff of the band before to this one
  float gain;    // of an equalizer
  float attack, release, ratio, threshold, knee, gate, expander, pre, post;  // of a compressor
  float power;   // what the compressor hears, slowed by attack and release
};
struct Stage {
  int on, count;
  struct Band band[kMost];
};
struct Limiter {
  int on, group;
  float attack, release, ratio, threshold, post;
  float peak;
};
struct Side {
  float gain;  // in dB, as all gains here
  struct Stage pre, mbc, post;
  struct Limiter limiter;
};
struct Dynamics {
  struct Side side[2];
  float in[kSize][2], sum[kSize][2];
  int at;
};

static float g_cos[kSize / 2], g_sin[kSize / 2], g_window[kSize];
static pthread_once_t g_once = PTHREAD_ONCE_INIT;

static void Tables(void) {
  for (int i = 0; i < kSize / 2; i++) {
    g_cos[i] = cosf(2 * (float)M_PI * i / kSize);
    g_sin[i] = sinf(2 * (float)M_PI * i / kSize);
  }
  // (Its squares, half a piece apart, are 1 together.)
  for (int i = 0; i < kSize; i++) g_window[i] = sinf((float)M_PI * i / kSize);
}

struct Dynamics* DynamicsNew(void) {
  pthread_once(&g_once, Tables);
  return calloc(1, sizeof(struct Dynamics));
}

void DynamicsFree(struct Dynamics* d) { free(d); }

void DynamicsStart(struct Dynamics* d) {
  memset(d->in, 0, sizeof d->in);
  memset(d->sum, 0, sizeof d->sum);
  d->at = 0;
  for (int s = 0; s < 2; s++) {
    d->side[s].limiter.peak = 0;
    for (int b = 0; b < kMost; b++) d->side[s].mbc.band[b].power = 0;
  }
}

static float AsFloat(int32_t v) {
  float f;
  memcpy(&f, &v, 4);
  return isfinite(f) ? f : 0;
}

void DynamicsSet(struct Dynamics* d, int part, int side, int band, const int32_t* v, int count) {
  if (part == kArchitecture) {  // all else is told after that
    memset(d->side, 0, sizeof d->side);
    DynamicsStart(d);
    return;
  }
  if (side < 0 || side > 1 || band < 0 || band >= kMost) return;
  struct Side* s = &d->side[side];
  struct Stage* stage = part < kMbc ? &s->pre : part < kPostEq ? &s->mbc : &s->post;
  struct Band* b = &stage->band[band];
  if (part == kInputGain && count == 1) {
    s->gain = AsFloat(v[0]);
  } else if ((part == kPreEq || part == kMbc || part == kPostEq) && count == 3) {
    stage->on = v[0] && v[1];
    stage->count = v[2] < 0 ? 0 : v[2] > kMost ? kMost : v[2];
  } else if ((part == kPreEqBand || part == kPostEqBand) && count == 3) {
    b->on = v[0];
    b->cutoff = AsFloat(v[1]);
    b->gain = AsFloat(v[2]);
  } else if (part == kMbcBand && count == 11) {
    b->on = v[0];
    b->cutoff = AsFloat(v[1]);
    b->attack = AsFloat(v[2]);
    b->release = AsFloat(v[3]);
    b->ratio = AsFloat(v[4]);
    b->threshold = AsFloat(v[5]);
    b->knee = AsFloat(v[6]);
    b->gate = AsFloat(v[7]);
    b->expander = AsFloat(v[8]);
    b->pre = AsFloat(v[9]);
    b->post = AsFloat(v[10]);
  } else if (part == kLimiter && count == 8) {
    struct Limiter* l = &s->limiter;
    l->on = v[0] && v[1];
    l->group = v[2];
    l->attack = AsFloat(v[3]);
    l->release = AsFloat(v[4]);
    l->ratio = AsFloat(v[5]);
    l->threshold = AsFloat(v[6]);
    l->post = AsFloat(v[7]);
  }
}

static float Gain(float db) { return powf(10, db / 20); }

// How much of the last value stays after `time` ms, if a change takes `ms`.
static float Stays(float time, float ms) { return ms > 0.01f ? expf(-time / ms) : 0; }

// In place, back too (without the division by the size).
static void Transform(float (*x)[2], int back) {
  for (int i = 1, j = 0; i < kSize; i++) {
    int bit = kSize / 2;
    for (; j & bit; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i >= j) continue;
    const float re = x[i][0], im = x[i][1];
    x[i][0] = x[j][0], x[i][1] = x[j][1];
    x[j][0] = re, x[j][1] = im;
  }
  for (int half = 1; half < kSize; half *= 2) {
    const int step = kSize / 2 / half;
    for (int from = 0; from < kSize; from += 2 * half) {
      for (int i = 0; i < half; i++) {
        const float c = g_cos[i * step], s = back ? g_sin[i * step] : -g_sin[i * step];
        float* a = x[from + i];
        float* b = x[from + i + half];
        const float re = b[0] * c - b[1] * s, im = b[0] * s + b[1] * c;
        b[0] = a[0] - re, b[1] = a[1] - im;
        a[0] += re, a[1] += im;
      }
    }
  }
}

// The first frequency that is above the band.  The last band also has what is above it.
static int EndOf(const struct Stage* stage, int band, int from) {
  if (band == stage->count - 1) return kHop + 1;
  const int end = (int)(stage->band[band].cutoff * kSize / kRate) + 1;
  return end < from ? from : end > kHop + 1 ? kHop + 1 : end;
}

static void Equal(const struct Stage* stage, float* gain) {
  if (!stage->on) return;
  for (int b = 0, k = 0; b < stage->count; b++) {
    const int end = EndOf(stage, b, k);
    const float g = stage->band[b].on ? Gain(stage->band[b].gain) : 1;
    for (; k < end; k++) gain[k] *= g;
  }
}

// By how many dB a compressor changes what is `level` dB loud.
static float Compress(const struct Band* b, float level) {
  float change = 0;
  const float over = level - b->threshold, half = b->knee / 2, slope = b->ratio > 0 ? 1 / b->ratio - 1 : 0;
  if (over > half) change = over * slope;
  else if (half > 0 && over > -half) change = slope * (over + half) * (over + half) / (4 * half);
  if (level < b->gate && b->expander > 1) change += fmaxf((level - b->gate) * (b->expander - 1), -90);
  return change;
}

static void Compressors(struct Stage* stage, const float* power, float* gain) {
  if (!stage->on) return;
  for (int i = 0, k = 0; i < stage->count; i++) {
    struct Band* b = &stage->band[i];
    const int from = k, end = EndOf(stage, i, k);
    float sum = 0;
    for (; k < end; k++) sum += power[k] * gain[k] * gain[k];
    if (!b->on) continue;
    const float time = 1000.0f * kHop / kRate, stays = Stays(time, sum > b->power ? b->attack : b->release);
    b->power = sum + (b->power - sum) * stays;
    const float level = 10 * log10f(b->power + 1e-15f) + b->pre;
    const float g = Gain(b->pre + Compress(b, level) + b->post);
    for (k = from; k < end; k++) gain[k] *= g;
  }
}

static void Piece(struct Dynamics* d) {
  float x[kSize][2], gain[2][kHop + 1], power[kHop + 1];
  for (int i = 0; i < kSize; i++) for (int s = 0; s < 2; s++) x[i][s] = d->in[i][s] * g_window[i];
  Transform(x, 0);
  for (int s = 0; s < 2; s++) {
    for (int k = 0; k <= kHop; k++) {
      // One side is the even part of the transform, and the other one the odd part.
      const float *a = x[k], *b = x[(kSize - k) % kSize], sign = s ? -1 : 1;
      const float re = (a[0] + sign * b[0]) / 2, im = (a[1] - sign * b[1]) / 2;
      power[k] = (re * re + im * im) * 4 / ((float)kSize * kSize);  // (their sum is the mean of the squares)
      gain[s][k] = 1;
    }
    Equal(&d->side[s].pre, gain[s]);
    Compressors(&d->side[s].mbc, power, gain[s]);
    Equal(&d->side[s].post, gain[s]);
  }
  for (int k = 0; k <= kHop; k++) {
    const int other = (kSize - k) % kSize;
    const float ar = x[k][0], ai = x[k][1], br = x[other][0], bi = x[other][1];
    const float l = gain[0][k] / 2, r = gain[1][k] / 2;
    x[k][0] = l * (ar + br) + r * (ar - br);
    x[k][1] = l * (ai - bi) + r * (ai + bi);
    x[other][0] = l * (br + ar) + r * (br - ar);
    x[other][1] = l * (bi - ai) + r * (bi + ai);
  }
  Transform(x, 1);
  for (int i = 0; i < kSize; i++) for (int s = 0; s < 2; s++) d->sum[i][s] += x[i][s] * g_window[i] / kSize;
}

static void Limit(struct Dynamics* d, float* sound, int frames) {
  struct Limiter *l[2] = {&d->side[0].limiter, &d->side[1].limiter};
  const int linked = l[0]->on && l[1]->on && l[0]->group == l[1]->group;
  float attack[2], release[2], from[2], post[2], slope[2];
  for (int s = 0; s < 2; s++) {
    attack[s] = Stays(1000.0f / kRate, l[s]->attack);
    release[s] = Stays(1000.0f / kRate, l[s]->release);
    from[s] = Gain(l[s]->threshold);
    post[s] = Gain(l[s]->post);
    slope[s] = l[s]->ratio > 0 ? 1 / l[s]->ratio - 1 : 0;
  }
  for (int i = 0; i < frames; i++) {
    float now[2] = {fabsf(sound[2 * i]), fabsf(sound[2 * i + 1])};
    if (linked) now[0] = now[1] = fmaxf(now[0], now[1]);
    for (int s = 0; s < 2; s++) {
      if (!l[s]->on) continue;
      const float peak = now[s] + (l[s]->peak - now[s]) * (now[s] > l[s]->peak ? attack[s] : release[s]);
      l[s]->peak = peak < 1e-15f ? 0 : peak;
      sound[2 * i + s] *= peak > from[s] ? post[s] * powf(peak / from[s], slope[s]) : post[s];
    }
  }
}

void DynamicsRun(struct Dynamics* d, float* sound, int frames) {
  int parts = 0;
  for (int s = 0; s < 2; s++) {
    const struct Side* side = &d->side[s];
    parts |= side->pre.on | side->mbc.on | side->post.on;
    const float gain = Gain(side->gain);
    for (int i = 0; i < frames; i++) sound[2 * i + s] *= gain;
  }
  for (int i = 0; parts && i < frames; i++) {
    for (int s = 0; s < 2; s++) {
      d->in[kHop + d->at][s] = sound[2 * i + s];
      sound[2 * i + s] = d->sum[d->at][s];
    }
    if (++d->at < kHop) continue;
    d->at = 0;
    memmove(d->sum, d->sum + kHop, sizeof d->sum / 2);
    memset(d->sum + kHop, 0, sizeof d->sum / 2);
    Piece(d);
    memmove(d->in, d->in + kHop, sizeof d->in / 2);
  }
  Limit(d, sound, frames);
}
