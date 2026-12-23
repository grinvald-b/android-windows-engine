// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Pictures that the parts of Android hand to each other ("gralloc" buffers).
// engine.Buffers in Java makes them, mapper.c lets programs read and write
// them, and gl.c lets the graphics processor do so.
//
// A buffer is a piece of shared memory: one page about it, then the pixels.
#pragma once
#include <stdatomic.h>
#include <stdint.h>

enum { kBufferMagic = 0x474E4541, kBufferPixels = 4096 };

struct Buffer {
  // Written by engine.Buffers, in this order.
  uint32_t magic, width, height, layers;
  int32_t format;
  uint32_t stride;  // in pixels
  uint64_t usage, id, size;
  // Facts that programs attach to it.
  int32_t dataspace, blend;
  int32_t crop_set, crop[4];
  // Who has the newest pixels.
  atomic_uint written;  // counts writes to the memory
  atomic_int users;     // how many handles are in use
};

// What a handle has after its one file: ints.
enum { kHandleMagic, kHandleSizeLow, kHandleSizeHigh, kHandleMapLow, kHandleMapHigh, kHandleLocked, kHandleInts };

struct Handle {  // native_handle_t
  int version, files, ints;
  int data[1 + kHandleInts];
};

struct BufferHooks {
  // Before a program looks at the memory: the pixels may be elsewhere.
  void (*before)(struct Buffer* b);
  void (*gone)(uint64_t id);
};
// In mapper.engine.so.
struct Buffer* engine_buffer(const struct Handle* handle);
void engine_buffer_hooks(const struct BufferHooks* hooks);
