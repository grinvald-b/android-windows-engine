// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
#pragma once

// Is there an effect of this session that is on?
int EffectsOn(int session);
// Runs them over left and right, 48000 a second.
void EffectsRun(int session, float* sound, int frames);
