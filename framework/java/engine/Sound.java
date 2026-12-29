// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.Binder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.ServiceSpecificException;
import android.system.Os;

import java.io.FileDescriptor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The two services that android::AudioTrack asks: which output is there, and
 * memory for a track.  Playing is native/sound.c.
 */
final class Sound {
    private static final int RATE = 48000, FRAMES = 960, OUTPUT = 13, INPUT = 22;
    private static final int CONTROL = 232;  // audio_track_cblk_t, before the sound
    private static final int BAD = -22, CANNOT = -38;
    private static final AtomicInteger sNext = new AtomicInteger(2);

    private Sound() {}

    private static int id(int use) {
        return sNext.getAndIncrement() << 3 | use & 7;
    }

    // ---------------------------------------------------------------- parcels
    /** Enters a structure.  The result is where it ends. */
    static int enter(Parcel in) {
        if (in.readInt() == 0) throw new IllegalArgumentException("a part is missing");
        int start = in.dataPosition();
        return start + in.readInt();
    }

    private static final int SPEAKER = 2, MICROPHONE = 3;  // the numbers of the devices

    static int begin(Parcel out) {
        out.writeInt(1);
        int start = out.dataPosition();
        out.writeInt(0);
        return start;
    }

    static void end(Parcel out, int start) {
        int now = out.dataPosition();
        out.setDataPosition(start);
        out.writeInt(now - start);
        out.setDataPosition(now);
    }

    private static void writeFormat(Parcel out) {
        int start = begin(out);
        out.writeInt(1);  // PCM
        out.writeInt(4);  // of floats
        out.writeString("");
        end(out, start);
    }

    /** AudioPortExt */
    private static void writeDevice(Parcel out, boolean in) {
        out.writeInt(1);
        out.writeInt(1);  // it is a device
        int start = begin(out), device = begin(out), type = begin(out);
        out.writeInt(in ? 9 : 140);  // AudioDeviceType.IN_MICROPHONE, OUT_SPEAKER
        out.writeString("");
        end(out, type);
        out.writeInt(1);
        out.writeInt(0);
        out.writeString("");
        end(out, device);
        for (int i = 0; i < 5; i++) out.writeInt(0);  // flags, formats, two about capsules, where the speakers are
        end(out, start);
    }

    /** MicrophoneInfoFw: Windows does not tell where in the computer it is, nor how well it hears. */
    private static void writeMicrophone(Parcel out, int id, String name) {
        int all = begin(out), info = begin(out);
        out.writeString(name);
        int device = begin(out), type = begin(out);
        out.writeInt(9);  // AudioDeviceType.IN_MICROPHONE, as in writeDevice
        out.writeString("");
        end(out, type);
        out.writeInt(1);
        out.writeInt(0);
        out.writeString("");
        end(out, device);
        out.writeInt(1);  // on the body of the device
        out.writeInt(-1);  // of no group
        out.writeInt(-1);
        for (int i = 0; i < 5; i++) out.writeInt(0);  // sensitivity, directions, frequencies, position, orientation
        end(out, info);
        int now = begin(out);
        out.writeString(name);
        out.writeInt(1);
        out.writeInt(1);  // its one channel comes as it is
        end(out, now);
        out.writeInt(id);
        end(out, all);
    }

    /** AudioPortExtSys */
    private static void writeModule(Parcel out) {
        out.writeInt(1);
        out.writeInt(1);
        int start = begin(out);
        out.writeInt(1);
        end(out, start);
    }

    /** AudioPortFw: something that sound goes to or comes from. */
    private static void writePort(Parcel out, int id, String name, boolean in) {
        int port = begin(out), hal = begin(out);
        out.writeInt(id);
        out.writeString(name);
        out.writeInt(1);  // one profile
        int profile = begin(out);
        out.writeString("");
        writeFormat(out);
        out.writeInt(2);
        for (int mask : new int[] {1, 3}) {  // one channel, or two
            out.writeInt(1);
            out.writeInt(3);
            out.writeInt(mask);
        }
        out.writeInt(2);
        out.writeInt(44100);
        out.writeInt(48000);
        out.writeInt(0);
        end(out, profile);
        out.writeInt(1);
        out.writeInt(in ? 0 : 1);  // flags for the way in, or for the way out
        out.writeInt(0);
        out.writeInt(0);
        out.writeInt(0);
        writeDevice(out, in);
        end(out, hal);
        int sys = begin(out), role = in ? 1 : 2;
        out.writeInt(role);
        out.writeInt(1);
        out.writeInt(1);
        int more = begin(out);
        for (int i = 0; i < 3; i++) out.writeInt(0);
        end(out, more);
        out.writeInt(0);
        int config = begin(out), inside = begin(out);
        out.writeInt(id);
        out.writeInt(id);
        for (int i = 0; i < 5; i++) out.writeInt(0);  // rate, channels, format, gain, flags: not said
        writeDevice(out, in);
        end(out, inside);
        int rest = begin(out);
        out.writeInt(role);
        out.writeInt(1);
        writeModule(out);
        end(out, rest);
        end(out, config);
        writeModule(out);
        end(out, sys);
        end(out, port);
    }

    /** AudioConfigBase */
    private static void writeConfig(Parcel out, int rate, int kind, int mask, int format) {
        int start = begin(out);
        out.writeInt(rate);
        out.writeInt(1);
        out.writeInt(kind);
        out.writeInt(mask);
        int inside = begin(out);
        out.writeInt(1);
        out.writeInt(format);
        out.writeString("");
        end(out, inside);
        end(out, start);
    }

    static void refuse(Parcel out, int error) {
        out.setDataSize(0);
        out.setDataPosition(0);
        out.writeException(new ServiceSpecificException(error));
    }

    /** What most calls want: it worked, and there is nothing to say (0, false, or an empty list). */
    private static void nothing(Parcel out) {
        out.writeNoException();
        for (int i = 0; i < 4; i++) out.writeInt(0);
    }

    static int stream(int usage) {
        int[] known = {2, 0, 3, 8, 4, 4, 5, 5, 6, 2, 7, 5, 8, 5, 9, 5, 10, 5, 11, 10, 13, 1};
        for (int i = 0; i < known.length; i += 2) if (known[i] == usage) return known[i + 1];
        return 3;
    }

    abstract static class Base extends Binder {
        final String mName;

        Base(String name) {
            mName = name;
            attachInterface(null, name);
        }

        abstract void call(int code, Parcel in, Parcel out) throws Exception;

        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
            if (code < 1 || code > 0xFFFF) {
                try {
                    return super.onTransact(code, in, out, flags);
                } catch (Exception e) {
                    return false;
                }
            }
            in.enforceInterface(mName);
            if (out == null) return true;
            try {
                call(code, in, out);
            } catch (Exception e) {
                System.err.println("engine: sound, call " + code + ": " + e);
                refuse(out, CANNOT);
            }
            return true;
        }
    }

    // ---------------------------------------------------------------- one track
    private static final class Track extends Base {
        final long mSize;
        private FileDescriptor mFile;
        private long mNative;

        Track(int frames, int ring, int size, int channels, int layout, int format, int rate, int stream, int session,
                ParcelFileDescriptor fixed, long offset) throws Exception {
            super("android.media.IAudioTrack");
            mSize = CONTROL + (fixed != null ? 0 : (long) ring * size);
            mFile = Os.memfd_create("sound", 0);
            Os.ftruncate(mFile, mSize);
            try (ParcelFileDescriptor file = ParcelFileDescriptor.dup(mFile)) {
                mNative = Native.soundOpen(file.getFd(), mSize, frames, channels, layout, format, rate, stream, session,
                        fixed != null ? fixed.getFd() : -1, offset);
            }
            if (mNative == 0) throw new IllegalStateException("no track");
        }

        @Override void call(int code, Parcel in, Parcel out) throws Exception {
            switch (code) {
                case 1:  // getCblk
                    out.writeNoException();
                    int start = begin(out);
                    synchronized (this) {
                        try (ParcelFileDescriptor file = ParcelFileDescriptor.dup(mFile)) {
                            out.writeTypedObject(file, 0);
                        }
                    }
                    out.writeLong(0);
                    out.writeLong(mSize);
                    out.writeInt(1);
                    end(out, start);
                    return;
                case 2: Native.soundStart(mNative); break;
                case 3: Native.soundStop(mNative, false); break;
                case 4: Native.soundFlush(mNative); break;
                case 5: Native.soundStop(mNative, true); break;
                case 9:  // getTimestamp: the shared memory has it
                    out.writeNoException();
                    out.writeInt(CANNOT);
                    int time = begin(out);
                    out.writeLong(0);
                    out.writeLong(0);
                    out.writeInt(0);
                    end(out, time);
                    return;
                case 11:  // applyVolumeShaper
                    enter(in);
                    in.readInt();
                    int id = in.readInt();
                    out.writeNoException();
                    out.writeInt(id >= 0 ? id : sNext.getAndIncrement());
                    return;
                case 8: case 14: case 16: case 17: case 18:
                    refuse(out, CANNOT);
                    return;
                default:
            }
            nothing(out);
        }

        /** Nobody has it any more. */
        @Override protected void finalize() {
            if (mNative != 0) Native.soundClose(mNative);
            mNative = 0;
            try {
                if (mFile != null) Os.close(mFile);
            } catch (Exception e) {
                System.err.println("engine: a track was not closed: " + e);
            }
            mFile = null;
        }
    }

    // ---------------------------------------------------------------- one recording
    private static final class Recorder extends Base {
        final long mSize;
        final FileDescriptor mFile;
        private long mNative;

        Recorder(int frames, int ring, int size, int channels, int format, int rate) throws Exception {
            super("android.media.IAudioRecord");
            mSize = CONTROL + (long) ring * size;
            mFile = Os.memfd_create("recording", 0);
            Os.ftruncate(mFile, mSize);
            try (ParcelFileDescriptor file = ParcelFileDescriptor.dup(mFile)) {
                mNative = Native.hearOpen(file.getFd(), mSize, frames, channels, format, rate);
            }
            if (mNative == 0) throw new IllegalStateException("no recording");
        }

        @Override void call(int code, Parcel in, Parcel out) throws Exception {
            if (code == 1 || code == 2) Native.hearSwitch(mNative, code == 1);
            nothing(out);
        }

        @Override protected void finalize() {
            if (mNative != 0) Native.hearClose(mNative);
            mNative = 0;
            try {
                Os.close(mFile);
            } catch (Exception e) {
                System.err.println("engine: a recording was not closed: " + e);
            }
        }
    }

    // ---------------------------------------------------------------- android.media.IAudioFlingerService
    static final class Player extends Base {
        Player() {
            super("android.media.IAudioFlingerService");
        }

        private static void track(Parcel in, Parcel out) throws Exception {
            enter(in);
            int end = enter(in);  // AudioAttributes
            in.readInt();
            int stream = stream(in.readInt());
            in.setDataPosition(end);
            int config = enter(in);
            enter(in);
            int rate = in.readInt();
            in.readInt();
            int kind = in.readInt(), mask = in.readInt();
            enter(in);
            int type = in.readInt(), format = in.readInt();
            in.setDataPosition(config);
            in.setDataPosition(enter(in));  // AudioClient
            ParcelFileDescriptor fixed = null;
            long offset = 0, bytes = 0;
            if (in.readInt() != 0) {
                in.readInt();
                fixed = (ParcelFileDescriptor) in.readTypedObject(ParcelFileDescriptor.CREATOR);
                offset = in.readLong();
                bytes = in.readLong();
                in.readInt();
            }
            in.readInt();
            float speed = in.readFloat();
            in.readStrongBinder();
            in.readString();
            int flags = in.readInt();
            long frames = in.readLong(), told = in.readLong();
            in.readInt();
            int wanted = in.readInt(), session = wanted != 0 ? wanted : id(1);

            int channels = Integer.bitCount(mask), layout = kind == 3 ? mask : 0;
            if (rate == 0) rate = RATE;
            try {
                if (type != 1 || format < 0 || format > 5 || (kind != 2 && kind != 3) || channels < 1 || channels > 24
                        || rate < 100 || rate > 768000) {
                    Main.step("sound of another kind: type " + type + " " + format + ", channels " + kind + " " + mask
                            + ", " + rate + " Hz");
                    refuse(out, BAD);
                    return;
                }
                int size = channels * new int[] {1, 2, 4, 4, 4, 3}[format];
                if (fixed != null) {
                    if (frames <= 0 || frames * size > bytes) frames = bytes / size;
                } else {
                    long least = (long) Math.ceil(2.0 * FRAMES * rate / RATE * Math.max(1, speed));
                    frames = Math.max(frames, least);
                    if (told <= 0 || told > frames / 2) told = frames / 2;
                }
                if (frames <= 0 || frames * size > 1 << 28) {
                    refuse(out, BAD);
                    return;
                }
                int ring = Integer.highestOneBit((int) frames);
                if (ring < frames) ring <<= 1;
                Audio.loud();
                Track track = new Track((int) frames, ring, size, channels, layout, format, rate, stream, session, fixed, offset);
                long held = Native.hold(track);

                out.writeNoException();
                int start = begin(out);
                out.writeInt(flags & ~5);  // not direct, not fast
                out.writeLong(frames);
                out.writeLong(told);
                out.writeInt(0);  // devices
                out.writeInt(session);
                out.writeInt(rate);
                out.writeInt(stream);
                out.writeLong(FRAMES);
                out.writeInt(RATE);
                out.writeInt(1);
                out.writeInt(3);  // left and right
                out.writeInt(3);
                writeFormat(out);
                out.writeInt(Native.soundLate());
                out.writeInt(0);
                out.writeInt(OUTPUT);
                out.writeInt(id(7));
                out.writeStrongBinder(track);
                end(out, start);
                Native.letGo(held);  // the answer has it now
            } finally {
                if (fixed != null) fixed.close();
            }
        }

        private static void record(Parcel in, Parcel out) throws Exception {
            enter(in);
            in.setDataPosition(enter(in));  // AudioAttributes
            int config = enter(in);
            int rate = in.readInt();
            in.readInt();
            int kind = in.readInt(), mask = in.readInt();
            enter(in);
            int type = in.readInt(), format = in.readInt();
            in.setDataPosition(config);
            in.setDataPosition(enter(in));  // AudioClient
            in.readInt();
            in.readInt();
            int flags = in.readInt();
            long frames = in.readLong(), told = in.readLong();
            in.readInt();
            int session = in.readInt();

            if (Permissions.check("android.permission.RECORD_AUDIO") != 0) {
                refuse(out, -1);
                return;
            }
            int channels = Integer.bitCount(mask);
            if (rate == 0) rate = RATE;
            if (type != 1 || format < 0 || format > 5 || kind < 2 || kind > 4 || channels < 1 || channels > 8
                    || rate < 4000 || rate > 192000) {
                Main.step("a recording of another kind: type " + type + " " + format + ", channels " + kind + " " + mask
                        + ", " + rate + " Hz");
                refuse(out, BAD);
                return;
            }
            int size = channels * new int[] {1, 2, 4, 4, 4, 3}[format];
            frames = Math.max(frames, 2L * least(rate));
            if (frames * size > 1 << 26) {
                refuse(out, BAD);
                return;
            }
            if (told <= 0 || told > frames / 2) told = frames / 2;
            int ring = Integer.highestOneBit((int) frames);
            if (ring < frames) ring <<= 1;
            Recorder recorder = new Recorder((int) frames, ring, size, channels, format, rate);
            long held = Native.hold(recorder);

            out.writeNoException();
            int start = begin(out);
            out.writeInt(flags & ~5);  // not fast, not direct
            out.writeLong(frames);
            out.writeLong(told);
            out.writeInt(0);  // device
            out.writeInt(session != 0 ? session : id(1));
            out.writeInt(rate);
            out.writeInt(INPUT);
            int memory = begin(out);
            try (ParcelFileDescriptor file = ParcelFileDescriptor.dup(recorder.mFile)) {
                out.writeTypedObject(file, 0);
            }
            out.writeLong(0);
            out.writeLong(recorder.mSize);
            out.writeInt(1);
            end(out, memory);
            out.writeInt(0);  // the sound comes after the control block
            out.writeInt(id(7));
            out.writeStrongBinder(recorder);
            writeConfig(out, rate, kind, mask, format);
            writeConfig(out, rate, kind, mask, format);
            end(out, start);
            Native.letGo(held);
        }

        /** 20 ms */
        private static int least(int rate) {
            return (rate + 49) / 50;
        }

        /** How many bytes a recording needs at least. */
        private static void inputSize(Parcel in, Parcel out) {
            int rate = in.readInt(), end = enter(in), type = in.readInt(), format = in.readInt();
            in.setDataPosition(end);
            in.readInt();
            int kind = in.readInt(), channels = Integer.bitCount(in.readInt());
            boolean fine = type == 1 && format >= 0 && format <= 5 && kind >= 2 && kind <= 4 && channels > 0
                    && channels <= 8 && rate >= 4000 && rate <= 192000;
            out.writeNoException();
            out.writeLong(!fine ? 0 : (long) least(rate) * channels * new int[] {1, 2, 4, 4, 4, 3}[format]);
        }

        @Override void call(int code, Parcel in, Parcel out) throws Exception {
            switch (code) {
                case 1: track(in, out); return;
                case 2: record(in, out); return;
                case 21: inputSize(in, out); return;
                case 36: out.writeNoException(); out.writeInt(Effects.count()); return;
                case 37: Effects.describe(in.readInt(), out); return;
                case 38: Effects.describe(in, out); return;
                case 39: Effects.create(in, out, () -> id(3)); return;
                case 27: case 29: case 71: refuse(out, CANNOT); return;
                case 3: case 43: out.writeNoException(); out.writeInt(RATE); return;
                case 55:
                    out.writeNoException();
                    out.writeInt(1);
                    writeMicrophone(out, MICROPHONE, "Built-In Mic");
                    return;
                case 4: out.writeNoException(); writeFormat(out); return;
                case 5: case 44: case 54: out.writeNoException(); out.writeLong(FRAMES); return;
                case 6: out.writeNoException(); out.writeInt(Native.soundLate()); return;
                case 9: out.writeNoException(); out.writeFloat(1); return;
                case 19: out.writeNoException(); out.writeString(""); return;
                case 31:
                    out.writeNoException();
                    int start = begin(out);
                    out.writeInt(0);
                    out.writeInt(0);
                    end(out, start);
                    return;
                case 33: out.writeNoException(); out.writeInt(id(in.readInt())); return;
                default: nothing(out);
            }
        }
    }

    // ---------------------------------------------------------------- android.media.IAudioPolicyService
    static final class Policy extends Base {
        Policy() {
            super("android.media.IAudioPolicyService");
        }

        @Override void call(int code, Parcel in, Parcel out) throws Exception {
            switch (code) {
                case 8: out.writeNoException(); out.writeInt(OUTPUT); return;
                case 9: case 14: refuse(out, CANNOT); return;
                case 21: out.writeNoException(); out.writeInt(Audio.volume(in.readInt())); return;
                case 33:  // the loudspeaker
                    out.writeNoException();
                    out.writeInt(1);
                    int device = begin(out), type = begin(out);
                    out.writeInt(140);  // AudioDeviceType.OUT_SPEAKER
                    out.writeString("");
                    end(out, type);
                    out.writeInt(1);
                    out.writeInt(0);
                    out.writeString("");
                    end(out, device);
                    return;
                case 39: out.writeNoException(); out.writeInt(Native.soundActive() ? 1 : 0); return;
                case 51:  // what there is to hear and to speak with
                    out.writeNoException();
                    out.writeInt(0);
                    out.writeInt(2);
                    writePort(out, SPEAKER, "Speaker", false);
                    writePort(out, MICROPHONE, "Built-In Mic", true);
                    return;
                case 87:
                    int stream = in.readInt();
                    int[] usages = {2, 13, 6, 1, 4, 5, 2, 13, 3, 1, 11};
                    out.writeNoException();
                    int start = begin(out);
                    out.writeInt(0);
                    out.writeInt(stream >= 0 && stream < usages.length ? usages[stream] : 1);
                    out.writeInt(0);
                    out.writeInt(0);
                    out.writeInt(0);
                    end(out, start);
                    return;
                case 88:
                    enter(in);
                    in.readInt();
                    int usage = in.readInt();
                    out.writeNoException();
                    out.writeInt(stream(usage));
                    return;
                case 107:
                    out.writeNoException();
                    int none = begin(out);
                    out.writeStrongBinder(null);
                    end(out, none);
                    return;
                default: nothing(out);
            }
        }
    }
}
