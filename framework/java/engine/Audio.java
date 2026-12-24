// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.media.AudioAttributes;
import android.media.IAudioFocusDispatcher;
import android.media.PlayerBase;
import android.media.audiopolicy.IAudioPolicyCallback;
import android.os.IBinder;

import java.util.ArrayList;
import java.util.List;

/** IAudioService: how loud each kind of sound is, and which part of the app may be heard. */
final class Audio {
    private static final int MOST = 15, NORMAL = 2;
    private static final int GAIN = 1, LOSS = -1;

    private int mLast, mMode;
    private boolean mSpeaker;

    // ---------------------------------------------------------------- how loud
    /** Every stream has its own name in the settings; Windows has the volume of all of them. */
    static int volume(int stream) {
        String saved = Store.get("system", "engine_volume_" + stream);
        try {
            return saved == null ? MOST : Math.max(0, Math.min(MOST, Integer.parseInt(saved)));
        } catch (NumberFormatException e) {
            return MOST;
        }
    }

    private static boolean mute(int stream) {
        return "1".equals(Store.get("system", "engine_mute_" + stream));
    }

    /** Tells native code.  Half of the way is a third as loud, as on a phone. */
    static void loud() {
        for (int stream = 0; stream < 11; stream++) {
            float part = mute(stream) ? 0 : volume(stream) / (float) MOST;
            float db = part >= 0.6f ? (part - 1) * 42.5f : part >= 0.2f ? -17 - (0.6f - part) * 57.5f : -40 - (0.2f - part) * 90;
            Native.soundVolume(stream, part == 0 ? 0 : (float) Math.pow(10, db / 20));
        }
    }

    int getStreamVolume(int stream) {
        return mute(stream) ? 0 : volume(stream);
    }

    int getLastAudibleStreamVolume(int stream) {
        return volume(stream);
    }

    int getStreamMinVolume(int stream) {
        return stream == 0 || stream == 4 ? 1 : 0;
    }

    int getStreamMaxVolume(int stream) {
        return MOST;
    }

    boolean isStreamMute(int stream) {
        return mute(stream);
    }

    boolean isStreamAffectedByMute(int stream) {
        return true;
    }

    void setStreamVolume(int stream, int index, int flags, String app) {
        Store.set("system", "engine_volume_" + stream,
                String.valueOf(Math.max(getStreamMinVolume(stream), Math.min(MOST, index))));
        if (index > 0) Store.set("system", "engine_mute_" + stream, null);
        loud();
    }

    void setStreamVolumeWithAttribution(int stream, int index, int flags, String app, String tag) {
        setStreamVolume(stream, index, flags, app);
    }

    void adjustStreamVolume(int stream, int direction, int flags, String app) {
        boolean mute = mute(stream);
        if (direction == 1 || direction == -1) {
            setStreamVolume(stream, volume(stream) + direction, flags, app);
        } else if (direction != 0) {  // -100: be silent, 100: be heard, 101: the other one
            boolean wanted = direction == -100 || direction == 101 && !mute;
            Store.set("system", "engine_mute_" + stream, wanted ? "1" : null);
            loud();
        }
    }

    void adjustStreamVolumeWithAttribution(int stream, int direction, int flags, String app, String tag) {
        adjustStreamVolume(stream, direction, flags, app);
    }

    void adjustSuggestedStreamVolume(int direction, int stream, int flags) {
        adjustStreamVolume(stream < 0 ? 3 : stream, direction, flags, null);
    }

    void adjustVolume(int direction, int flags) {
        adjustStreamVolume(3, direction, flags, null);
    }

    // ---------------------------------------------------------------- facts
    int getRingerModeExternal() {
        String saved = Store.get("global", "mode_ringer");
        return saved == null ? NORMAL : saved.equals("0") ? 0 : saved.equals("1") ? 1 : NORMAL;
    }

    int getRingerModeInternal() {
        return getRingerModeExternal();
    }

    void setRingerModeExternal(int mode, String app) {
        if (isValidRingerMode(mode)) Store.set("global", "mode_ringer", String.valueOf(mode));
    }

    void setRingerModeInternal(int mode, String app) {
        setRingerModeExternal(mode, app);
    }

    boolean isValidRingerMode(int mode) {
        return mode >= 0 && mode <= NORMAL;
    }

    int getMode() {
        return mMode;
    }

    void setMode(int mode, IBinder who, String app) {
        mMode = mode;
    }

    boolean isSpeakerphoneOn() {
        return mSpeaker;
    }

    void setSpeakerphoneOn(IBinder who, boolean on, android.content.AttributionSource source) {
        mSpeaker = on;
    }

    // A computer has one place for a talk: its loudspeaker, which is whatever Windows plays by.
    private static final android.media.AudioDeviceAttributes SPEAKER =
            new android.media.AudioDeviceAttributes(android.media.AudioSystem.DEVICE_OUT_SPEAKER, "");

    List<android.media.AudioDeviceAttributes> getAvailableCommunicationDevices() {
        return new ArrayList<>(List.of(SPEAKER));
    }

    android.media.AudioDeviceAttributes getCommunicationDevice() {
        return SPEAKER;
    }

    /** null: the app does not care any more. */
    boolean setCommunicationDevice(IBinder who, android.media.AudioDeviceAttributes device, android.content.AttributionSource source) {
        return device == null || device.getInternalType() == SPEAKER.getInternalType();
    }

    int getAllowedCapturePolicy() {
        return AudioAttributes.ALLOW_CAPTURE_BY_ALL;
    }

    boolean isMusicActive(boolean elsewhere) {
        return !elsewhere && Native.soundActive();
    }

    synchronized int trackPlayer(PlayerBase.PlayerIdCard card) {
        return ++mLast;
    }

    synchronized int trackRecorder(IBinder recorder) {
        return ++mLast;
    }

    // ---------------------------------------------------------------- who may be heard
    // Windows lets all programs be heard together, so this is only between the parts of one app.
    private static final class Focus {
        String client;
        IAudioFocusDispatcher to;
        int kind, lost;
    }

    private final List<Focus> mFocus = new ArrayList<>();  // the last one has it

    private static void tell(Focus focus, int change) {
        focus.lost = change == GAIN ? 0 : change;
        try {
            if (focus.to != null) focus.to.dispatchAudioFocusChange(change, focus.client);
        } catch (Exception e) {
            System.err.println("engine: a player does not listen: " + e);
        }
    }

    private Focus top() {
        return mFocus.isEmpty() ? null : mFocus.get(mFocus.size() - 1);
    }

    int requestAudioFocus(AudioAttributes attributes, int kind, IBinder who, IAudioFocusDispatcher to, String client,
            String app, String tag, int flags, IAudioPolicyCallback policy, int sdk, IBinder token) {
        List<Focus> losers = new ArrayList<>();
        synchronized (mFocus) {
            mFocus.removeIf(f -> f.client.equals(client));
            if (kind == GAIN) {  // for good: nobody gets it back
                losers.addAll(mFocus);
                mFocus.clear();
            } else if (top() != null) {
                losers.add(top());
            }
            Focus now = new Focus();
            now.client = client;
            now.to = to;
            now.kind = kind;
            mFocus.add(now);
        }
        for (Focus one : losers) tell(one, kind == GAIN ? LOSS : kind == 3 ? -3 : -2);
        return 1;
    }

    int abandonAudioFocus(IAudioFocusDispatcher to, String client, AudioAttributes attributes, String app, IBinder token) {
        Focus next = null;
        synchronized (mFocus) {
            Focus top = top();
            mFocus.removeIf(f -> f.client.equals(client));
            if (top != null && top.client.equals(client)) next = top();
        }
        if (next != null && next.lost != 0) tell(next, GAIN);
        return 1;
    }

    void unregisterAudioFocusClient(String client) {
        abandonAudioFocus(null, client, null, null, null);
    }

    int getCurrentAudioFocus(IBinder token) {
        synchronized (mFocus) {
            return mFocus.isEmpty() ? 0 : top().kind;
        }
    }
}
