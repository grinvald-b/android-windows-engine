// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What AudioFlinger's mixer is on a phone: takes the sound of all tracks of the
// app from the memory that they share with android::AudioTrack, and gives one
// stream to /dev/engine/sound.  Sound.java answers the calls about tracks.

#include "effects.h"

#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <limits.h>
#include <linux/futex.h>
#include <linux/soundcard.h>
#include <math.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "engine-sound", __VA_ARGS__)

enum { kRate = 48000, kBlock = 480, kFifo = 16384 };
enum { kLoopCycle = 0x20, kLoopFinal = 0x40, kBufferEnd = 0x80, kStreamEnd = 0x400, kFutexWake = 1 };
enum { kIdle = 0, kActive = 6 };
enum { kU8, kS16, kS32, kQ8_24, kFloat, kS24 };  // PcmType of Android

// audio_track_cblk_t of Android 17, for a process of 64 bits.
struct Shared {
  uint32_t server, unused;
  _Atomic int32_t futex;
  uint32_t minimum;
  uint32_t volume;  // two small floats
  uint32_t rate;
  struct {
    _Atomic int32_t seen, sequence;
    float speed, pitch;
    int32_t mode, fallback;
  } playback;
  uint16_t send, unused2;
  struct {
    _Alignas(8) _Atomic int32_t seen;
    _Atomic int32_t sequence;
    struct {
      int64_t position[5], time[5], base[2], flushed;
    } value;
  } stamp;
  uint32_t buffer_size, threshold;
  _Atomic int32_t flags, state;
  union {
    struct {
      _Atomic int32_t front, rear, flush, stop;
      _Atomic uint32_t missing, underruns;
    } stream;
    struct {
      _Atomic int32_t seen, sequence;
      struct {
        uint32_t loop_start, loop_end;
        int32_t loops;
        uint32_t loop_sequence, position, position_sequence;
      } wanted;
      _Atomic int32_t seen2, sequence2;
      struct {
        uint32_t position;
        int32_t loops;
      } now;
    } fixed;
  } u;
};
_Static_assert(sizeof(struct Shared) == 232 && offsetof(struct Shared, u) == 184, "the layout of Android");

struct Track {
  struct Track* next;
  struct Shared* shared;
  size_t size, fixed_size;
  const uint8_t* data;
  void* fixed_map;  // of a track whose sound is there from the start
  uint32_t frames, ring;
  int channels, layout, format, bytes, rate, stream, session;
  int on, stopping, filling, missing, mixed;
  int32_t flush, stop_seen, playback_seen, wanted_seen;
  uint32_t position, loop_start, loop_end, loop_sequence, position_sequence;
  int32_t loops;
  int64_t taken, flushed;
  int64_t mixed_until, heard;  // see Stamp
  float speed, pitch;
  void* stretch;
  float fifo[kFifo * 2];
  int ready;     // frames in the fifo
  double phase;  // where between them the next frame lies
};

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_work = PTHREAD_COND_INITIALIZER;
static struct Track* g_tracks;
static int g_running;
static int64_t g_mixed;       // frames, since the start
static _Atomic int g_unheard = kRate * 40 / 1000;  // of them, written and not heard yet.  Windows says it once it plays.
static float g_volume[16] = {1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1};  // of each stream

// libsonic of Android, for other speeds without another pitch.
static struct {
  void* (*create)(int, int);
  void (*destroy)(void*);
  void (*speed)(void*, float);
  void (*pitch)(void*, float);
  int (*write)(void*, const float*, int);
  int (*read)(void*, float*, int);
} sonic;

static int64_t Now(void) {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec * 1000000000ll + t.tv_nsec;
}

static float Volume(uint32_t v) {
  const int mantissa = v & 8191, exponent = v >> 13 & 7;
  return ldexpf((exponent ? 8192 | mantissa : mantissa << 1) / 16384.0f, exponent - 6);
}

static uint32_t RoundUp(uint32_t v) {
  uint32_t r = 1;
  while (r < v) r <<= 1;
  return r;
}

static void Wake(struct Track* t) {
  if (!(atomic_fetch_or(&t->shared->futex, kFutexWake) & kFutexWake)) {
    syscall(__NR_futex, &t->shared->futex, FUTEX_WAKE, INT_MAX, 0, 0, 0);
  }
}

// ---------------------------------------------------------------- sound that the app writes on and on
static void Flush(struct Track* t) {
  struct Shared* s = t->shared;
  const int32_t flush = atomic_load(&s->u.stream.flush);
  if (flush == t->flush) return;
  const int32_t rear = atomic_load(&s->u.stream.rear), front = atomic_load(&s->u.stream.front);
  const int32_t over = (int32_t)(t->ring << 1), mask = over - 1;
  int32_t now = (front & ~mask) | (flush & mask);
  int32_t filled = (int32_t)((uint32_t)rear - (uint32_t)now);
  if (filled >= over) now += over, filled -= over;
  if (filled < 0 || (uint32_t)filled > t->frames) now = rear;
  t->flush = flush;
  atomic_store(&s->u.stream.front, now);
  t->flushed += (uint32_t)(now - front) & mask;
  t->ready = 0;
  t->phase = 0;
  Wake(t);
}

static int32_t Rear(struct Track* t) {
  struct Shared* s = t->shared;
  const int32_t stop = atomic_load(&s->u.stream.stop), rear = atomic_load(&s->u.stream.rear);
  if (stop == t->stop_seen) return rear;
  const int32_t front = atomic_load(&s->u.stream.front), over = (int32_t)(t->ring << 1), mask = over - 1;
  int32_t now = (rear & ~mask) | (stop & mask);
  int32_t filled = (int32_t)((uint32_t)now - (uint32_t)front);
  if (filled >= over) now -= over, filled -= over;
  return filled >= 0 && (uint32_t)filled <= t->frames ? now : rear;
}

static uint32_t Filled(struct Track* t) {
  Flush(t);
  const int32_t n = (int32_t)((uint32_t)Rear(t) - (uint32_t)atomic_load(&t->shared->u.stream.front));
  return n < 0 || (uint32_t)n > t->frames ? 0 : (uint32_t)n;
}

// Any format and channels -> two floats for a frame.
static void Convert(const struct Track* t, const uint8_t* from, float* to, int frames) {
  for (int i = 0; i < frames; i++, from += t->bytes * t->channels, to += 2) {
    float left = 0, right = 0;
    int bit = 0;
    for (int c = 0; c < t->channels; c++) {
      const uint8_t* p = from + c * t->bytes;
      float v;
      switch (t->format) {
        case kU8: v = (p[0] - 128) / 128.0f; break;
        case kS16: v = *(const int16_t*)p / 32768.0f; break;
        case kS32: v = *(const int32_t*)p / 2147483648.0f; break;
        case kQ8_24: v = *(const int32_t*)p / 8388608.0f; break;
        case kS24: v = (int32_t)((uint32_t)p[0] << 8 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 24) / 2147483648.0f; break;
        default: v = *(const float*)p;
      }
      if (t->channels == 1) {
        left = right = v;
      } else if (t->channels == 2) {
        *(c ? &right : &left) = v;
      } else {  // front left, front right, centre, low, back left, back right...
        while (bit < 30 && !(t->layout >> bit & 1)) bit++;
        const int b = t->layout ? bit++ : c;
        if (b == 2 || b == 3 || b == 8 || b == 11 || b == 13 || b == 16) {
          left += v * 0.5f, right += v * 0.5f;
        } else if (b == 0 || b == 4 || b == 6 || b == 9 || b == 12 || b == 15 || b == 18) {
          left += v * (b ? 0.5f : 1);
        } else {
          right += v * (b == 1 ? 1 : 0.5f);
        }
      }
    }
    to[0] = left;
    to[1] = right;
  }
}

static int TakeStream(struct Track* t, float* to, int wanted) {
  struct Shared* s = t->shared;
  const uint32_t filled = Filled(t);
  if (t->filling) {
    uint32_t enough = s->threshold && s->threshold < t->frames ? s->threshold : t->frames;
    if (s->buffer_size && s->buffer_size < enough) enough = s->buffer_size;
    if (filled < enough && !t->stopping) return 0;
    t->filling = 0;
  }
  const int n = filled < (uint32_t)wanted ? (int)filled : wanted;
  const int32_t front = atomic_load(&s->u.stream.front);
  for (int done = 0; done < n;) {
    const uint32_t at = ((uint32_t)front + done) & (t->ring - 1);
    int part = (int)(t->ring - at);
    if (part > n - done) part = n - done;
    Convert(t, t->data + (size_t)at * t->bytes * t->channels, to + 2 * done, part);
    done += part;
  }
  if (n) {
    atomic_store(&s->u.stream.front, (int32_t)((uint32_t)front + n));
    s->server += n;
    uint32_t half = t->frames / 2 ? t->frames / 2 : 1, minimum = s->minimum;
    if (!minimum || minimum > half) minimum = half;
    if (t->frames - filled + n >= minimum) Wake(t);
  }
  if (n < wanted && !t->stopping) {
    if (!t->missing) atomic_fetch_add(&s->u.stream.underruns, 1);
    t->missing = 1;
    atomic_fetch_add(&s->u.stream.missing, wanted - n);
  } else {
    t->missing = 0;
  }
  if (n < wanted && t->stopping) t->on = 0;
  return n;
}

// ---------------------------------------------------------------- sound that is there from the start
static void SayPosition(struct Track* t) {
  struct Shared* s = t->shared;
  const int32_t n = atomic_load(&s->u.fixed.sequence2);
  atomic_store(&s->u.fixed.sequence2, n + 1);
  s->u.fixed.now.position = t->position;
  s->u.fixed.now.loops = t->loops;
  atomic_store(&s->u.fixed.sequence2, n + 2);
}

static void ReadWishes(struct Track* t) {
  struct Shared* s = t->shared;
  __typeof__(s->u.fixed.wanted) w;
  const int32_t n = atomic_load(&s->u.fixed.sequence);
  if (n == t->wanted_seen || n & 1) return;
  w = s->u.fixed.wanted;
  if (atomic_load(&s->u.fixed.sequence) != n) return;
  atomic_store(&s->u.fixed.seen, n);
  t->wanted_seen = n;
  for (int i = 0; i < 2; i++) {
    // The newer wish is done last.
    const int loop = i == ((int32_t)(w.loop_sequence - w.position_sequence) < 0 ? 0 : 1);
    if (loop && w.loop_sequence != t->loop_sequence) {
      if (w.loops && (w.loop_start >= w.loop_end || w.loop_end > t->frames)) continue;
      if (w.loops && t->position >= w.loop_end) t->position = w.loop_start;
      t->loops = w.loops;
      t->loop_start = w.loop_start;
      t->loop_end = w.loop_end;
      t->loop_sequence = w.loop_sequence;
    } else if (!loop && w.position_sequence != t->position_sequence) {
      if (w.position > t->frames) continue;
      if (t->loops && w.position >= t->loop_end) t->loops = 0;
      t->position = w.position;
      t->position_sequence = w.position_sequence;
    }
  }
  SayPosition(t);
}

static int TakeFixed(struct Track* t, float* to, int wanted) {
  struct Shared* s = t->shared;
  ReadWishes(t);
  int done = 0;
  while (done < wanted) {
    const uint32_t end = t->loops ? t->loop_end : t->frames;
    if (t->position >= end) break;
    uint32_t part = end - t->position;
    if (part > (uint32_t)(wanted - done)) part = wanted - done;
    Convert(t, t->data + (size_t)t->position * t->bytes * t->channels, to + 2 * done, part);
    done += part;
    t->position += part;
    int flags = 0;
    if (t->loops && t->position == t->loop_end) {
      t->position = t->loop_start;
      flags = t->loops == -1 || --t->loops ? kLoopCycle : kLoopFinal;
    }
    if (t->position == t->frames) flags |= kBufferEnd;
    if (flags) atomic_fetch_or(&s->flags, flags);
  }
  if (done) {
    s->server += done;
    SayPosition(t);
  }
  if (done < wanted) t->on = 0;
  Wake(t);
  return done;
}

// ---------------------------------------------------------------- the mixer
static int Take(struct Track* t, float* to, int wanted) {
  const int n = t->fixed_map ? TakeFixed(t, to, wanted) : TakeStream(t, to, wanted);
  t->taken += n;
  return n;
}

static void ReadSpeed(struct Track* t) {
  struct Shared* s = t->shared;
  const int32_t n = atomic_load(&s->playback.sequence);
  if (n != t->playback_seen && !(n & 1)) {
    const float speed = s->playback.speed, pitch = s->playback.pitch;
    if (atomic_load(&s->playback.sequence) == n) {
      atomic_store(&s->playback.seen, n);
      t->playback_seen = n;
      if (speed >= 0.01f && speed <= 20) t->speed = speed;
      if (pitch >= 0.01f && pitch <= 20) t->pitch = pitch;
    }
  }
}

static void Fill(struct Track* t, int needed) {
  float block[2 * 1024];
  const int other = fabsf(t->speed - 1) > 0.001f || fabsf(t->pitch - 1) > 0.001f;
  if (other && !t->stretch) {
    static int tried;
    if (!tried) {
      tried = 1;
      void* l = dlopen("libsonic.so", RTLD_NOW);
      *(void**)&sonic.create = dlsym(l, "sonicCreateStream");
      *(void**)&sonic.destroy = dlsym(l, "sonicDestroyStream");
      *(void**)&sonic.speed = dlsym(l, "sonicSetSpeed");
      *(void**)&sonic.pitch = dlsym(l, "sonicSetPitch");
      *(void**)&sonic.write = dlsym(l, "sonicWriteFloatToStream");
      *(void**)&sonic.read = dlsym(l, "sonicReadFloatFromStream");
      if (!sonic.read) LOGE("no libsonic: other speeds change the pitch");
    }
    if (sonic.read && sonic.write && sonic.create) t->stretch = sonic.create(t->rate, 2);
  }
  if (t->stretch) {
    sonic.speed(t->stretch, t->speed);
    sonic.pitch(t->stretch, t->pitch);
  }
  while (t->ready < needed && t->on) {
    int part = t->stretch ? 256 : needed - t->ready;
    if (part > 1024) part = 1024;
    const int n = Take(t, block, part);
    if (t->stretch) {
      if (n) sonic.write(t->stretch, block, n);
      t->ready += sonic.read(t->stretch, t->fifo + 2 * t->ready, kFifo - t->ready);
    } else {
      memcpy(t->fifo + 2 * t->ready, block, n * 2 * sizeof(float));
      t->ready += n;
    }
    if (n < part) break;
  }
}

// What was heard of a track by now: what it gave, without what has not left the loudspeaker yet.  A film shows its
// pictures by this.
static void Stamp(struct Track* t, int64_t now) {
  struct Shared* s = t->shared;
  const int32_t n = atomic_load(&s->stamp.sequence);
  const uint32_t rate = s->rate >= 100 && s->rate <= 768000 ? s->rate : (uint32_t)t->rate;
  // (Another sound may have been mixed after the last of this one.)
  const int64_t later = atomic_load(&g_unheard) + kBlock - (g_mixed - t->mixed_until);
  double left = later > 0 ? (double)later * rate / kRate * t->speed : 0;
  if (t->ready > t->phase) left += (t->ready - t->phase) * (t->stretch ? t->speed : 1);
  const int64_t heard = t->taken - (int64_t)left;
  if (heard > t->heard) t->heard = heard;  // (it stands still when another loudspeaker is slower)
  atomic_store(&s->stamp.sequence, n + 1);
  atomic_thread_fence(memory_order_seq_cst);
  for (int i = 0; i < 5; i++) s->stamp.value.time[i] = -1;
  s->stamp.value.position[1] = t->taken;
  s->stamp.value.time[1] = now;
  if (t->heard > 0) {
    s->stamp.value.position[2] = t->heard;
    s->stamp.value.time[2] = now;
  }
  s->stamp.value.flushed = t->flushed;
  atomic_store(&s->stamp.sequence, n + 2);
}

static void Mix(struct Track* t, float* mix, int64_t now) {
  struct Shared* s = t->shared;
  ReadSpeed(t);
  const uint32_t rate = s->rate >= 100 && s->rate <= 768000 ? s->rate : (uint32_t)t->rate;
  double step = (double)rate / kRate;
  if (!t->stretch && !sonic.read) step *= t->speed;
  int needed = (int)(t->phase + step * kBlock) + 3;
  if (needed > kFifo - 1024) needed = kFifo - 1024;
  Fill(t, needed);
  const float left = Volume(s->volume & 0xFFFF) * g_volume[t->stream], right = Volume(s->volume >> 16) * g_volume[t->stream];
  // Four points, so that high tones stay clean.  Frame 0 of the fifo is the one before.
  for (int i = 0; i < kBlock; i++) {
    const int at = (int)t->phase;
    if (at + 3 >= t->ready && t->on) break;
    if (at >= t->ready) break;
    const float x = (float)(t->phase - at);
    for (int c = 0; c < 2; c++) {
#define AT(k) (at + (k) < t->ready ? t->fifo[2 * (at + (k)) + c] : 0)
      const float a = AT(0), b = AT(1), d = AT(2), e = AT(3);
      const float v = step == 1 && x == 0 ? b
          : b + 0.5f * x * (d - a + x * (2 * a - 5 * b + 4 * d - e + x * (3 * (b - d) + e - a)));
      mix[2 * i + c] += v * (c ? right : left);
    }
    t->phase += step;
  }
  const int gone = (int)t->phase < t->ready ? (int)t->phase : t->ready;
  if (gone > 0) {
    memmove(t->fifo, t->fifo + 2 * gone, (size_t)(t->ready - gone) * 2 * sizeof(float));
    t->ready -= gone;
    t->phase -= gone;
    if (t->phase > 1 || t->phase < 0) t->phase = 0;
  }
  t->mixed_until = g_mixed;
  Stamp(t, now);
  if (!t->on) {
    if (t->stopping) atomic_fetch_or(&s->flags, kStreamEnd);
    atomic_store(&s->state, kIdle);
    t->ready = 0;
    t->phase = 0;
    Wake(t);
  }
}

static void* Run(void* unused) {
  prctl(PR_SET_NAME, "sound");
  int out = -1, silent = 0, pause = 0;
  // Tests hear with this file.
  const int record = open("/data/system/sound.raw", O_WRONLY | O_APPEND | O_CLOEXEC);
  int64_t next = Now();
  pthread_mutex_lock(&g_lock);
  for (;;) {
    float mix[kBlock * 2] = {0};
    int any = 0;
    const int64_t now = Now();
    g_mixed += kBlock;
    for (struct Track* t = g_tracks; t; t = t->next) {
      t->mixed = !t->on;
      if (!t->on && t->heard < t->taken) Stamp(t, now);  // its end is still to be heard
    }
    for (struct Track* t = g_tracks; t; t = t->next) {
      if (t->mixed) continue;
      any = 1;
      if (!EffectsOn(t->session)) {
        Mix(t, mix, now);
        continue;
      }
      // The tracks of a session go through its effects together.
      float part[kBlock * 2] = {0};
      for (struct Track* o = t; o; o = o->next) {
        if (o->mixed || o->session != t->session) continue;
        o->mixed = 1;
        Mix(o, part, now);
      }
      EffectsRun(t->session, part, kBlock);
      for (int i = 0; i < kBlock * 2; i++) mix[i] += part[i];
    }
    if (any && EffectsOn(0)) EffectsRun(0, mix, kBlock);
    silent = any ? 0 : silent + 1;
    if (silent > 100) {  // a second: let Windows rest
      if (out >= 0) close(out);
      out = -1;
      pause = 0;
      while (1) {
        for (struct Track* t = g_tracks; t; t = t->next) any |= t->on;
        if (any) break;
        pthread_cond_wait(&g_work, &g_lock);
      }
      silent = 0;
      next = Now();
      continue;
    }
    pthread_mutex_unlock(&g_lock);
    for (int i = 0; i < kBlock * 2; i++) mix[i] = mix[i] > 1 ? 1 : mix[i] < -1 ? -1 : mix[i];
    if (record >= 0 && any) write(record, mix, sizeof mix);
    if (out < 0 && --pause < 0) {
      out = open("/dev/engine/sound", O_WRONLY | O_CLOEXEC);
      pause = 100;  // try again in a second: there may be a loudspeaker by then
      next = Now();
    }
    next += kBlock * 1000000000ll / kRate;
    // The device waits until it has room.  Without one the time passes in silence.
    if (out < 0 || write(out, mix, sizeof mix) != sizeof mix) {
      if (out >= 0) close(out);
      out = -1;
      const struct timespec until = {next / 1000000000, next % 1000000000};
      clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &until, 0);
    }
    int unheard = 0;
    if (out >= 0 && ioctl(out, SNDCTL_DSP_GETODELAY, &unheard) != 0) LOGE("how late the sound is: %s", strerror(errno));
    atomic_store(&g_unheard, unheard / (2 * (int)sizeof(float)));
    pthread_mutex_lock(&g_lock);
  }
  return 0;
}

// ---------------------------------------------------------------- calls of Sound.java
#define CALL(type, name, ...) JNIEXPORT type JNICALL Java_engine_Native_##name(JNIEnv* env, jclass c, ##__VA_ARGS__)

CALL(jlong, soundOpen, jint file, jlong size, jint frames, jint channels, jint layout, jint format, jint rate,
     jint stream, jint session, jint fixed, jlong offset) {
  static const int kBytes[] = {1, 2, 4, 4, 4, 3};
  if (format < 0 || format > 5 || channels < 1 || channels > 32 || frames < 1 || rate < 100) return 0;
  struct Track* t = calloc(1, sizeof *t);
  t->bytes = kBytes[format];
  t->shared = mmap(0, size, PROT_READ | PROT_WRITE, MAP_SHARED, file, 0);
  t->size = size;
  if (t->shared == MAP_FAILED) {
    LOGE("no memory for a track: %s", strerror(errno));
    free(t);
    return 0;
  }
  t->data = (const uint8_t*)(t->shared + 1);
  if (fixed >= 0) {
    const int64_t start = offset & ~4095ll;
    t->fixed_size = offset - start + (size_t)frames * t->bytes * channels;
    t->fixed_map = mmap(0, t->fixed_size, PROT_READ, MAP_SHARED, fixed, start);
    if (t->fixed_map == MAP_FAILED) {
      LOGE("no sound of a track: %s", strerror(errno));
      munmap(t->shared, size);
      free(t);
      return 0;
    }
    t->data = (const uint8_t*)t->fixed_map + (offset - start);
  }
  t->frames = frames;
  t->ring = RoundUp(frames);
  t->channels = channels;
  t->layout = layout;
  t->format = format;
  t->rate = rate;
  t->stream = stream & 15;
  t->session = session;
  t->speed = t->pitch = 1;
  t->shared->volume = 0xE000E000;
  t->shared->threshold = frames;
  for (int i = 0; i < 5; i++) t->shared->stamp.value.time[i] = -1;
  pthread_mutex_lock(&g_lock);
  t->next = g_tracks;
  g_tracks = t;
  if (!g_running) {
    pthread_t thread;
    g_running = !pthread_create(&thread, 0, Run, 0);
  }
  pthread_mutex_unlock(&g_lock);
  return (jlong)t;
}

CALL(void, soundStart, jlong track) {
  struct Track* t = (struct Track*)track;
  pthread_mutex_lock(&g_lock);
  if (!t->fixed_map) {
    t->stop_seen = atomic_load(&t->shared->u.stream.stop);
    if (!t->on) t->filling = 1;
  }
  t->stopping = 0;
  t->on = 1;
  atomic_store(&t->shared->state, kActive);
  pthread_cond_signal(&g_work);
  pthread_mutex_unlock(&g_lock);
}

// Stopping plays what is there already; a pause keeps it.
CALL(void, soundStop, jlong track, jboolean pause) {
  struct Track* t = (struct Track*)track;
  pthread_mutex_lock(&g_lock);
  if (t->on && !pause && !t->fixed_map) {
    t->stopping = 1;
  } else {
    t->on = 0;
    atomic_store(&t->shared->state, kIdle);
    Wake(t);
  }
  pthread_mutex_unlock(&g_lock);
}

CALL(void, soundFlush, jlong track) {
  struct Track* t = (struct Track*)track;
  pthread_mutex_lock(&g_lock);
  if (!t->on && !t->fixed_map) Flush(t);
  t->ready = 0;
  t->phase = 0;
  pthread_mutex_unlock(&g_lock);
}

CALL(void, soundClose, jlong track) {
  struct Track* t = (struct Track*)track;
  pthread_mutex_lock(&g_lock);
  for (struct Track** at = &g_tracks; *at; at = &(*at)->next) {
    if (*at != t) continue;
    *at = t->next;
    break;
  }
  pthread_mutex_unlock(&g_lock);
  if (t->stretch) sonic.destroy(t->stretch);
  if (t->fixed_map) munmap(t->fixed_map, t->fixed_size);
  munmap(t->shared, t->size);
  free(t);
}

CALL(void, soundVolume, jint stream, jfloat volume) { g_volume[stream & 15] = volume; }

// From the mixer to the ear, in ms.
CALL(jint, soundLate) { return (atomic_load(&g_unheard) + kBlock) * 1000 / kRate; }

CALL(jboolean, soundActive) {
  int any = 0;
  pthread_mutex_lock(&g_lock);
  for (struct Track* t = g_tracks; t; t = t->next) any |= t->on;
  pthread_mutex_unlock(&g_lock);
  return any;
}

// ---------------------------------------------------------------- the microphone
// The other way round: this side writes, and android::AudioRecord reads.
struct Recorder {
  struct Shared* shared;
  size_t size;
  uint8_t* data;
  uint32_t frames, ring;
  int channels, format, bytes, rate;
  pthread_t thread;
  int threaded, on, closing;  // with g_lock
  pthread_cond_t work;
  int64_t taken;
};

static void Put(uint8_t* p, int format, float v) {
  v = v > 1 ? 1 : v < -1 ? -1 : v;
  int32_t whole = (int32_t)fmin(v * 2147483648.0, 2147483647.0);
  switch (format) {
    case kU8: *p = (uint8_t)((whole >> 24) + 128); break;
    case kS16: *(int16_t*)p = (int16_t)(whole >> 16); break;
    case kS32: *(int32_t*)p = whole; break;
    case kQ8_24: *(int32_t*)p = whole >> 8; break;
    case kS24: p[0] = whole >> 8, p[1] = whole >> 16, p[2] = whole >> 24; break;
    default: *(float*)p = v;
  }
}

// What does not fit is lost, as on a phone.
static void Give(struct Recorder* r, const float* from, int frames, int channels) {
  struct Shared* s = r->shared;
  const int32_t rear = atomic_load(&s->u.stream.rear), front = atomic_load(&s->u.stream.front);
  const uint32_t filled = (uint32_t)rear - (uint32_t)front;
  if (filled > r->frames) return;
  if ((uint32_t)frames > r->frames - filled) frames = r->frames - filled;
  for (int i = 0; i < frames; i++) {
    uint8_t* to = r->data + (size_t)(((uint32_t)rear + i) & (r->ring - 1)) * r->bytes * r->channels;
    for (int c = 0; c < r->channels; c++) Put(to + c * r->bytes, r->format, from[i * channels + c % channels]);
  }
  if (frames > 0) {
    r->taken += frames;
    s->server += frames;
    const int32_t n = atomic_load(&s->stamp.sequence);
    atomic_store(&s->stamp.sequence, n + 1);
    atomic_thread_fence(memory_order_seq_cst);
    for (int i = 0; i < 5; i++) s->stamp.value.time[i] = -1;
    s->stamp.value.position[1] = s->stamp.value.position[2] = r->taken;
    s->stamp.value.time[1] = s->stamp.value.time[2] = Now();
    atomic_store(&s->stamp.sequence, n + 2);
    atomic_store(&s->u.stream.rear, (int32_t)((uint32_t)rear + frames));
  }
  if (!(atomic_fetch_or(&s->futex, kFutexWake) & kFutexWake)) {
    syscall(__NR_futex, &s->futex, FUTEX_WAKE, INT_MAX, 0, 0, 0);
  }
}

static void* Hear(void* which) {
  struct Recorder* r = which;
  prctl(PR_SET_NAME, "microphone");
  const int channels = r->channels == 1 ? 1 : 2, block = r->rate / 100;
  const size_t size = sizeof(float) * block * channels;
  float* heard = malloc(size);
  char name[64];
  snprintf(name, sizeof name, "/dev/engine/microphone-%d-%d", r->rate, channels);
  // Tests speak with this file (one channel).
  const int test = channels == 1 ? open("/data/system/microphone.raw", O_RDONLY | O_CLOEXEC) : -1;
  int in = -1, pause = 0;
  int64_t next = Now();
  pthread_mutex_lock(&g_lock);
  while (!r->closing) {
    if (!r->on) {
      if (in >= 0) {
        pthread_mutex_unlock(&g_lock);
        close(in);
        in = -1;
        pthread_mutex_lock(&g_lock);
        continue;
      }
      pthread_cond_wait(&r->work, &g_lock);
      next = Now();
      pause = 0;
      continue;
    }
    pthread_mutex_unlock(&g_lock);
    if (in < 0 && test < 0 && --pause < 0) {
      in = open(name, O_RDONLY | O_CLOEXEC);
      pause = 100;  // there may be one in a second
      next = Now();
    }
    next += block * 1000000000ll / r->rate;
    if (in < 0 || read(in, heard, size) != (ssize_t)size) {
      if (in >= 0) close(in);
      in = -1;
      memset(heard, 0, size);
      if (test >= 0 && read(test, heard, size) != (ssize_t)size) lseek(test, 0, SEEK_SET);
      const struct timespec until = {next / 1000000000, next % 1000000000};
      clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &until, 0);
    }
    pthread_mutex_lock(&g_lock);
    if (r->on) Give(r, heard, block, channels);
  }
  pthread_mutex_unlock(&g_lock);
  if (in >= 0) close(in);
  if (test >= 0) close(test);
  free(heard);
  return 0;
}

CALL(jlong, hearOpen, jint file, jlong size, jint frames, jint channels, jint format, jint rate) {
  static const int kBytes[] = {1, 2, 4, 4, 4, 3};
  if (format < 0 || format > 5 || channels < 1 || channels > 8 || frames < 1 || rate < 4000) return 0;
  struct Recorder* r = calloc(1, sizeof *r);
  r->shared = mmap(0, size, PROT_READ | PROT_WRITE, MAP_SHARED, file, 0);
  if (r->shared == MAP_FAILED) {
    LOGE("no memory for a recording: %s", strerror(errno));
    free(r);
    return 0;
  }
  r->size = size;
  r->data = (uint8_t*)(r->shared + 1);
  r->bytes = kBytes[format];
  r->frames = frames;
  r->ring = RoundUp(frames);
  r->channels = channels;
  r->format = format;
  r->rate = rate;
  r->shared->volume = 0xE000E000;
  for (int i = 0; i < 5; i++) r->shared->stamp.value.time[i] = -1;
  pthread_cond_init(&r->work, 0);
  return (jlong)r;
}

CALL(void, hearSwitch, jlong recorder, jboolean on) {
  struct Recorder* r = (struct Recorder*)recorder;
  pthread_mutex_lock(&g_lock);
  r->on = on;
  atomic_store(&r->shared->state, on ? kActive : kIdle);
  if (on && !r->threaded) r->threaded = !pthread_create(&r->thread, 0, Hear, r);
  pthread_cond_signal(&r->work);
  pthread_mutex_unlock(&g_lock);
}

CALL(void, hearClose, jlong recorder) {
  struct Recorder* r = (struct Recorder*)recorder;
  pthread_mutex_lock(&g_lock);
  r->closing = 1;
  r->on = 0;
  pthread_cond_signal(&r->work);
  pthread_mutex_unlock(&g_lock);
  if (r->threaded) pthread_join(r->thread, 0);
  pthread_cond_destroy(&r->work);
  munmap(r->shared, r->size);
  free(r);
}
