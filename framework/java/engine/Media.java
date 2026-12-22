// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

/** IMediaMetricsManager: players count what they play, and must have a name for each time. */
final class Media {
    private int mLast;

    private synchronized String next() {
        return "engine-" + ++mLast;
    }

    String getPlaybackSessionId(int user) {
        return next();
    }

    String getRecordingSessionId(int user) {
        return next();
    }

    String getTranscodingSessionId(int user) {
        return next();
    }

    String getEditingSessionId(int user) {
        return next();
    }

    String getBundleSessionId(int user) {
        return next();
    }
}
