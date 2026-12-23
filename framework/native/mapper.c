// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// mapper.engine.so: reads and writes pictures.  The interface is Android's
// android/hardware/graphics/mapper/IMapper.h, version 5.
#include <android/log.h>
#include <errno.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#include "buffer.h"

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "engine", __VA_ARGS__)

enum { kOk = 0, kBadBuffer = 2, kBadValue = 3, kNoResources = 5, kUnsupported = 7 };

typedef struct { const char* name; int64_t value; } MetadataType;
typedef struct { MetadataType type; const char* description; int gettable, settable; } MetadataDescription;
typedef struct { int32_t left, top, right, bottom; } Rect;

static struct BufferHooks g_hooks;
void engine_buffer_hooks(const struct BufferHooks* hooks) { g_hooks = *hooks; }

static uint64_t Two(const struct Handle* h, int at) {
  return (uint32_t)h->data[1 + at] | (uint64_t)(uint32_t)h->data[2 + at] << 32;
}
static void SetTwo(struct Handle* h, int at, uint64_t v) {
  h->data[1 + at] = (int)v;
  h->data[2 + at] = (int)(v >> 32);
}

struct Buffer* engine_buffer(const struct Handle* h) {
  if (!h || h->files != 1 || h->ints != kHandleInts || h->data[1 + kHandleMagic] != kBufferMagic) return NULL;
  return (struct Buffer*)Two(h, kHandleMapLow);
}

static int Import(const struct Handle* raw, const struct Handle** out) {
  if (!raw || raw->files != 1 || raw->ints != kHandleInts || raw->data[1 + kHandleMagic] != kBufferMagic) return kBadBuffer;
  const uint64_t size = Two(raw, kHandleSizeLow);
  const int file = dup(raw->data[0]);
  if (file < 0) return kNoResources;
  void* map = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_SHARED, file, 0);
  if (map == MAP_FAILED) {
    LOGE("a picture of %llu bytes cannot be mapped: %s", (unsigned long long)size, strerror(errno));
    close(file);
    return kNoResources;
  }
  struct Buffer* b = map;
  if (b->magic != kBufferMagic || b->size + kBufferPixels > size) {
    munmap(map, size);
    close(file);
    return kBadBuffer;
  }
  struct Handle* h = malloc(sizeof *h);
  *h = *raw;
  h->version = 12;
  h->data[0] = file;
  h->data[1 + kHandleLocked] = 0;
  SetTwo(h, kHandleMapLow, (uint64_t)map);
  atomic_fetch_add(&b->users, 1);
  *out = h;
  return kOk;
}

static int Free(const struct Handle* handle) {
  struct Buffer* b = engine_buffer(handle);
  if (!b) return kBadBuffer;
  const uint64_t id = b->id;
  const int last = atomic_fetch_sub(&b->users, 1) == 1;
  munmap(b, Two(handle, kHandleSizeLow));
  close(handle->data[0]);
  free((void*)handle);
  if (last && g_hooks.gone) g_hooks.gone(id);
  return kOk;
}

static int TransportSize(const struct Handle* h, uint32_t* files, uint32_t* ints) {
  if (!engine_buffer(h)) return kBadBuffer;
  *files = 1;
  *ints = kHandleInts;
  return kOk;
}

static int LockBuffer(const struct Handle* h, uint64_t usage, Rect region, int fence, void** out) {
  struct Buffer* b = engine_buffer(h);
  if (fence >= 0) close(fence);
  if (!b) return kBadBuffer;
  if (g_hooks.before) g_hooks.before(b);
  if (usage & 0xF0) ((struct Handle*)h)->data[1 + kHandleLocked] = 1;  // CPU_WRITE_MASK
  *out = (uint8_t*)b + kBufferPixels;
  return kOk;
}

static int Unlock(const struct Handle* h, int* fence) {
  struct Buffer* b = engine_buffer(h);
  if (!b) return kBadBuffer;
  *fence = -1;
  if (h->data[1 + kHandleLocked]) atomic_fetch_add(&b->written, 1);
  ((struct Handle*)h)->data[1 + kHandleLocked] = 0;
  return kOk;
}

static int Flush(const struct Handle* h) {
  struct Buffer* b = engine_buffer(h);
  if (!b) return kBadBuffer;
  atomic_fetch_add(&b->written, 1);
  return kOk;
}

static int Reread(const struct Handle* h) {
  struct Buffer* b = engine_buffer(h);
  if (b && g_hooks.before) g_hooks.before(b);
  return b ? kOk : kBadBuffer;
}

// ---------------------------------------------------------------- facts about a buffer
static const char kStandard[] = "android.hardware.graphics.common.StandardMetadataType";
static const char kPlaneType[] = "android.hardware.graphics.common.PlaneLayoutComponentType";

typedef struct { uint8_t* to; size_t room; int32_t size; } Writer;
static void Put(Writer* w, const void* data, size_t size) {
  if (w->room >= size && w->to) {
    memcpy(w->to, data, size);
    w->to += size;
    w->room -= size;
  } else {
    w->room = 0;
  }
  w->size += size;
}
static void Put64(Writer* w, int64_t v) { Put(w, &v, 8); }
static void Put32(Writer* w, int32_t v) { Put(w, &v, 4); }
static void PutText(Writer* w, const char* text) {
  Put64(w, strlen(text));
  Put(w, text, strlen(text));
}

enum { kY = 1, kCb = 2, kCr = 4, kR = 1024, kG = 2048, kB = 4096, kA = 1 << 30 };

// Where the colours of a pixel begin, and how many bits they have.
struct Places { int at[4], bits[4]; };
static const struct Places k8 = {{0, 8, 16, 24}, {8, 8, 8, 8}}, k16 = {{0, 16, 32, 48}, {16, 16, 16, 16}},
                           k10 = {{0, 10, 20, 30}, {10, 10, 10, 2}}, k565 = {{11, 5, 0}, {5, 6, 5}};

// A plane of pixels of `parts` colours.
static void PutPlane(Writer* w, int parts, const int* types, const struct Places* places, int64_t offset, int step,
                     int64_t stride, int width, int height, int shrink) {
  Put64(w, parts);
  for (int i = 0; i < parts; i++) {
    PutText(w, kPlaneType);
    Put64(w, types[i]);
    Put64(w, places->at[i]);
    Put64(w, places->bits[i]);
  }
  Put64(w, offset);
  Put64(w, step);
  Put64(w, stride);
  Put64(w, width);
  Put64(w, height);
  Put64(w, stride * height);
  Put64(w, shrink);
  Put64(w, shrink);
}

static int32_t Planes(const struct Buffer* b, Writer* w) {
  static const int kRgba[] = {kR, kG, kB, kA}, kBgra[] = {kB, kG, kR, kA};
  const int s = b->stride, width = b->width, height = b->height;
  switch (b->format) {
    case 1: case 2: case 5:
      Put64(w, 1);
      PutPlane(w, b->format == 2 ? 3 : 4, b->format == 5 ? kBgra : kRgba, &k8, 0, 32, s * 4, width, height, 1);
      return w->size;
    case 3:
      Put64(w, 1);
      PutPlane(w, 3, kRgba, &k8, 0, 24, s * 3, width, height, 1);
      return w->size;
    case 4:
      Put64(w, 1);
      PutPlane(w, 3, kRgba, &k565, 0, 16, s * 2, width, height, 1);
      return w->size;
    case 0x2B:
      Put64(w, 1);
      PutPlane(w, 4, kRgba, &k10, 0, 32, s * 4, width, height, 1);
      return w->size;
    case 0x21: case 0x38:  // bytes, such as those of a photo; one colour
      Put64(w, 1);
      PutPlane(w, 1, kRgba, &k8, 0, 8, s, width, height, 1);
      return w->size;
    case 0x16:
      Put64(w, 1);
      PutPlane(w, 4, kRgba, &k16, 0, 64, s * 8, width, height, 1);
      return w->size;
    case 0x11: case 0x23: case 0x32315659: {  // luminance, then colour at a quarter of the size
      static const int kLuma[] = {kY}, kBlue[] = {kCb}, kRed[] = {kCr};
      const int planar = b->format == 0x32315659;
      const int64_t luma = (int64_t)s * height, half = (s / 2 + 15) & ~15, rows = (height + 1) / 2;
      Put64(w, 3);
      PutPlane(w, 1, kLuma, &k8, 0, 8, s, width, height, 1);
      if (planar) {
        PutPlane(w, 1, kBlue, &k8, luma + half * rows, 8, half, width / 2, rows, 2);
        PutPlane(w, 1, kRed, &k8, luma, 8, half, width / 2, rows, 2);
      } else {
        const int red_first = b->format == 0x11;
        PutPlane(w, 1, kBlue, &k8, luma + red_first, 16, s, width / 2, rows, 2);
        PutPlane(w, 1, kRed, &k8, luma + !red_first, 16, s, width / 2, rows, 2);
      }
      return w->size;
    }
    default: return -kUnsupported;
  }
}

static uint32_t FourCc(int format) {
  switch (format) {
    case 1: return 0x34324241;   // AB24
    case 2: return 0x34324258;   // XB24
    case 3: return 0x34324742;   // BG24
    case 4: return 0x36314752;   // RG16
    case 5: return 0x34325241;   // AR24
    case 0x16: return 0x48344241;  // AB4H
    case 0x2B: return 0x30334241;  // AB30
    case 0x11: return 0x3132564E;  // NV21
    case 0x23: return 0x3231564E;  // NV12
    default: return format > 0xFFFF ? format : 0;
  }
}

static int32_t GetStandard(const struct Handle* h, int64_t type, void* to, size_t room) {
  const struct Buffer* b = engine_buffer(h);
  if (!b) return -kBadBuffer;
  Writer w = {to, room, 0};
  PutText(&w, kStandard);
  Put64(&w, type);
  switch (type) {
    case 1: Put64(&w, b->id); break;
    case 2: PutText(&w, "picture"); break;
    case 3: Put64(&w, b->width); break;
    case 4: Put64(&w, b->height); break;
    case 5: Put64(&w, b->layers); break;
    case 6: Put32(&w, b->format); break;
    case 7: Put32(&w, FourCc(b->format)); break;
    case 8: Put64(&w, 0); break;  // rows one after the other
    case 9: Put64(&w, b->usage); break;
    case 10: Put64(&w, b->size); break;
    case 11: Put64(&w, 0); break;
    case 12: PutText(&w, "android.hardware.graphics.common.Compression"); Put64(&w, 0); break;
    case 13: PutText(&w, "android.hardware.graphics.common.Interlaced"); Put64(&w, 0); break;
    case 14: PutText(&w, "android.hardware.graphics.common.ChromaSiting"); Put64(&w, 0); break;
    case 15: return Planes(b, &w);
    case 16:
      Put64(&w, b->layers);
      for (uint32_t i = 0; i < b->layers; i++) {
        if (b->crop_set) {
          for (int k = 0; k < 4; k++) Put32(&w, b->crop[k]);
        } else {
          Put32(&w, 0);
          Put32(&w, 0);
          Put32(&w, b->width);
          Put32(&w, b->height);
        }
      }
      break;
    case 17: Put32(&w, b->dataspace); break;
    case 18: Put32(&w, b->blend); break;
    case 19: case 20: case 21: case 22: return 0;  // none was set
    case 23: Put32(&w, b->stride); break;
    default: return -kUnsupported;
  }
  return w.size;
}

static int32_t Get(const struct Handle* h, MetadataType type, void* to, size_t room) {
  if (!type.name || strcmp(type.name, kStandard)) return -kUnsupported;
  return GetStandard(h, type.value, to, room);
}

static int SetStandard(const struct Handle* h, int64_t type, const void* data, size_t size) {
  struct Buffer* b = engine_buffer(h);
  if (!b) return kBadBuffer;
  const size_t header = 8 + strlen(kStandard) + 8;
  if (type != 16 && type != 17 && type != 18) return kUnsupported;
  if (size < header + 4 || memcmp((const char*)data + 8, kStandard, strlen(kStandard))) return kBadValue;
  const uint8_t* value = (const uint8_t*)data + header;
  if (type == 17) memcpy(&b->dataspace, value, 4);
  if (type == 18) memcpy(&b->blend, value, 4);
  if (type == 16) {
    if (size < header + 24) return kBadValue;
    memcpy(b->crop, value + 8, 16);
    b->crop_set = 1;
  }
  return kOk;
}

static int Set(const struct Handle* h, MetadataType type, const void* data, size_t size) {
  if (!type.name || strcmp(type.name, kStandard)) return kUnsupported;
  return SetStandard(h, type.value, data, size);
}

static int List(const MetadataDescription** out, size_t* count) {
  static MetadataDescription all[24];
  for (int i = 0; i < 18; i++) all[i] = (MetadataDescription){{kStandard, i + 1}, NULL, 1, i + 1 >= 16};
  all[18] = (MetadataDescription){{kStandard, 23}, NULL, 1, 0};
  *out = all;
  *count = 19;
  return kOk;
}

static int Dump(const struct Handle* h, void (*say)(void*, MetadataType, const void*, size_t), void* context) {
  return engine_buffer(h) ? kOk : kBadBuffer;
}
static int DumpAll(void (*begin)(void*), void (*say)(void*, MetadataType, const void*, size_t), void* context) {
  return kOk;
}
static int Reserved(const struct Handle* h, void** out, uint64_t* size) {
  if (!engine_buffer(h)) return kBadBuffer;
  *out = NULL;
  *size = 0;
  return kUnsupported;
}

static struct {
  uint32_t version;
  void* functions[20];
} g_mapper = {5, {Import, Free, TransportSize, LockBuffer, Unlock, Flush, Reread, Get, GetStandard, Set, SetStandard,
                  List, Dump, DumpAll, Reserved}};

int AIMapper_loadIMapper(void** out) {
  *out = &g_mapper;
  return kOk;
}
const int32_t ANDROID_HAL_MAPPER_VERSION = 5;
