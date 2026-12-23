// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
#pragma once

#include <stdint.h>

// The effect "dynamics processing": for each side a gain, an equalizer, compressors for bands,
// another equalizer and a limiter.
struct Dynamics;
struct Dynamics* DynamicsNew(void);  // or 0
void DynamicsFree(struct Dynamics* d);
// Forgets what was heard before.
void DynamicsStart(struct Dynamics* d);
// The numbers of a part, as DynamicsProcessing.java sends them; some are float.
void DynamicsSet(struct Dynamics* d, int part, int side, int band, const int32_t* values, int count);
// Left and right, 48000 a second.
void DynamicsRun(struct Dynamics* d, float* sound, int frames);
