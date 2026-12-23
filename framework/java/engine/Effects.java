// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.system.Os;

import java.io.FileDescriptor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * What AudioFlinger answers about effects of sound.  native/effects.c does them.  All that an app makes for one
 * session and of one kind is one effect: who has the highest priority decides, and the others only look.
 */
final class Effects {
    private static final int BAD = -22, NOT_ALLOWED = -38, NONE = -2;
    private static final int BANDS = 5, MOST = 1500;
    private static final int[] CENTERS = {60, 230, 910, 3600, 14000}, EDGES = {30, 120, 460, 1800, 7000, 20000};

    private record Preset(String name, int... levels) {}

    private static final Preset[] PRESETS = {
        new Preset("Flat", 0, 0, 0, 0, 0), new Preset("Bass", 700, 400, 0, 0, 0), new Preset("Treble", 0, 0, 0, 400, 700),
        new Preset("Voice", -400, 0, 400, 300, -200), new Preset("Rock", 500, 200, -200, 200, 500),
        new Preset("Pop", -100, 200, 400, 200, -100), new Preset("Classical", 300, 100, 0, 200, 300),
        new Preset("Dance", 600, 300, 100, 300, 200), new Preset("Night", -600, -200, 200, 200, -300)};

    private enum Kind {  // in the order of native/effects.c
        EQUALIZER("0bed4300-ddd6-11db-8f34-0002a5d5c51b", "Equalizer", 8 | 64),
        BASS("0634f220-ddd4-11db-a0fc-0002a5d5c51b", "Bass Boost", 8 | 64),
        WIDE("37cc2c00-dddd-11db-8577-0002a5d5c51b", "Virtualizer", 16 | 64),
        LOUD("fe3199be-aed0-413f-87bb-11260eb63cf1", "Loudness Enhancer", 8),
        DYNAMICS("7261676f-6d75-7369-6364-28e2fd3ac39e", "Dynamics Processing", 16),
        WAVE("e46b26a0-dddd-11db-8afd-0002a5d5c51b", "Visualizer", 8);

        final UUID type, own;
        final String name;
        final int flags;  // it is one of a session, whether it comes first or last there, and that it heeds the volume

        Kind(String type, String name, int flags) {
            this.type = UUID.fromString(type);
            this.own = new UUID(0x616e64726f696400L | ordinal(), 0x8000656e67696e65L);
            this.name = name;
            this.flags = flags;
        }

        void write(Parcel out) {
            int start = Sound.begin(out);
            write(out, type);
            write(out, own);
            out.writeInt(0x20000);  // the version of all effects
            out.writeInt(flags);
            out.writeInt(0);
            out.writeInt(0);
            out.writeString(name);
            out.writeString("android-windows-engine");
            Sound.end(out, start);
        }

        private static void write(Parcel out, UUID id) {
            int start = Sound.begin(out);
            long high = id.getMostSignificantBits(), low = id.getLeastSignificantBits();
            out.writeInt((int) (high >>> 32));
            out.writeInt((int) (high >>> 16 & 0xFFFF));
            out.writeInt((int) (high & 0xFFFF));
            out.writeInt((int) (low >>> 48));
            byte[] node = new byte[6];
            for (int i = 0; i < 6; i++) node[i] = (byte) (low >>> 40 - 8 * i);
            out.writeByteArray(node);
            Sound.end(out, start);
        }

        static UUID read(Parcel in) {
            int end = Sound.enter(in);
            long high = in.readInt() & 0xFFFFFFFFL;
            high = high << 16 | in.readInt() & 0xFFFF;
            high = high << 16 | in.readInt() & 0xFFFF;
            long low = in.readInt() & 0xFFFF;
            for (byte b : in.createByteArray()) low = low << 8 | b & 0xFF;
            in.setDataPosition(end);
            return new UUID(high, low);
        }

        private static final UUID ANY = UUID.fromString("ec7178ec-e5e1-4432-a3f4-4657e6795210");  // EFFECT_UUID_NULL

        static Kind of(UUID type, UUID own) {
            for (Kind kind : values()) {
                if (own.equals(ANY) ? kind.type.equals(type) : kind.own.equals(own)) return kind;
            }
            return null;
        }
    }

    private static final List<Effect> sAll = new ArrayList<>();

    private Effects() {}

    /** One that is there, for all who asked for it. */
    private static final class Effect {
        final Kind kind;
        final int session, id;
        final long nativeOne;
        final List<Handle> handles = new ArrayList<>();  // the first decides
        boolean on;
        final int[] levels = new int[BANDS];  // of the equalizer; the first is the strength of others
        int preset = 0, size = 1024, late, measures;
        boolean full = true;
        final java.util.Map<List<Integer>, int[]> numbers = new java.util.HashMap<>();  // of the dynamics: by part, side and band

        Effect(Kind kind, int session, int id) {
            this.kind = kind;
            this.session = session;
            this.id = id;
            nativeOne = Native.effectOpen(session, kind.ordinal());
            if (nativeOne == 0) throw new IllegalStateException("no memory for an effect");
        }

        void level(int which, int value) {
            levels[which] = value;
            Native.effectSet(nativeOne, which, value);
        }

        void turn(boolean to, Handle by) {
            if (on == to) return;
            on = to;
            Native.effectSwitch(nativeOne, to);
            for (Handle other : handles) if (other != by) other.tell(2, to);  // enableStatusChanged
        }

        /** How many numbers a part of the dynamics has (DynamicsProcessing.java), or 0: there is no such part. */
        private static int numbersOf(int part, int side, int band) {
            if (side < 0 || side > 1 || band < 0 || band >= 128) return 0;
            switch (part) {
                case 0x20: return 1;  // the gain
                case 0x30: return 9;  // which parts there are
                case 0x40: case 0x45: case 0x50: case 0x60: case 0x65: return 3;  // equalizers, compressors, bands of equalizers
                case 0x55: return 11;  // a compressor
                case 0x70: return 8;  // the limiter
                default: return 0;
            }
        }

        // ------------------------------------------------------------ what each kind can be asked
        /** The answer to a question, or null: it is none. */
        private ByteBuffer get(ByteBuffer what, int most) {
            int name = what.getInt(), which = what.remaining() >= 4 ? what.getInt() : 0;
            ByteBuffer out = ByteBuffer.allocate(Math.max(most, 64)).order(ByteOrder.LITTLE_ENDIAN);
            switch (kind) {
                case EQUALIZER:
                    if (name >= 2 && name <= 4 && (which < 0 || which >= BANDS)) return null;
                    if (name == 8 && (which < 0 || which >= PRESETS.length)) return null;
                    switch (name) {
                        case 0: return out.putShort((short) BANDS);
                        case 1: return out.putShort((short) -MOST).putShort((short) MOST);
                        case 2: return out.putShort((short) levels[which]);
                        case 3: return out.putInt(CENTERS[which] * 1000);  // thousandths of Hz
                        case 4: return out.putInt(EDGES[which] * 1000 + (which == 0 ? 0 : 1)).putInt(EDGES[which + 1] * 1000);
                        case 5:
                            for (int i = 0; i < BANDS; i++) {
                                if (which >= EDGES[i] * 1000 && which <= EDGES[i + 1] * 1000) return out.putShort((short) i);
                            }
                            return null;
                        case 6: return out.putShort((short) preset);
                        case 7: return out.putShort((short) PRESETS.length);
                        case 8:
                            byte[] text = PRESETS[which].name.getBytes(StandardCharsets.ISO_8859_1);
                            return out.put(text, 0, Math.min(text.length, Math.max(0, most - 1))).put((byte) 0);
                        case 9:
                            out.putShort((short) preset).putShort((short) BANDS);
                            for (int level : levels) out.putShort((short) level);
                            return out;
                        default: return null;
                    }
                case BASS:
                    return name == 0 ? out.putInt(1) : name == 1 ? out.putShort((short) levels[0]) : null;
                case WIDE:
                    // (its angles are for sound of many channels, which comes here as two)
                    return name == 0 ? out.putInt(1) : name == 1 ? out.putShort((short) levels[0])
                            : name == 4 ? out.putInt(on ? 2 : 1) : null;  // VIRTUALIZATION_MODE_BINAURAL, or OFF
                case LOUD:
                    return name == 0 ? out.putInt(levels[0]) : null;
                case DYNAMICS:
                    if (name == 0x10) return out.putInt(2);  // left and right
                    int band = what.remaining() >= 4 ? what.getInt() : 0, count = numbersOf(name, which, band);
                    if (count == 0) return null;
                    for (int n : numbers.getOrDefault(List.of(name, which, band), new int[count])) out.putInt(n);
                    return out;
                default:
                    return name == 0 ? out.putInt(size) : name == 1 ? out.putInt(full ? 0 : 1) : name == 3 ? out.putInt(measures) : null;
            }
        }

        private int set(ByteBuffer what, ByteBuffer value) {
            int name = what.getInt(), which = what.remaining() >= 4 ? what.getInt() : 0, room = value.remaining();
            switch (kind) {
                case EQUALIZER:
                    if (room < 2) return BAD;
                    int first = value.getShort();
                    if (name == 2) {
                        if (which < 0 || which >= BANDS || Math.abs(first) > MOST) return BAD;
                        preset = -1;
                        level(which, first);
                        return 0;
                    }
                    if (name == 9 && first < 0) {  // levels of its own
                        if (room < 4 + 2 * BANDS || value.getShort() != BANDS) return BAD;
                        int[] all = new int[BANDS];
                        for (int i = 0; i < BANDS; i++) if (Math.abs(all[i] = value.getShort()) > MOST) return BAD;
                        preset = -1;
                        for (int i = 0; i < BANDS; i++) level(i, all[i]);
                        return 0;
                    }
                    if (name != 6 && name != 9 || first < 0 || first >= PRESETS.length) return BAD;
                    preset = first;
                    for (int i = 0; i < BANDS; i++) level(i, PRESETS[first].levels[i]);
                    return 0;
                case BASS: case WIDE:
                    if (name == 3 && kind == Kind.WIDE && room >= 4) {  // to which it is held: by itself, or for ears
                        int mode = value.getInt();
                        return mode >= 0 && mode <= 2 ? 0 : BAD;
                    }
                    if (name != 1 || room < 2) return BAD;
                    int strength = value.getShort();
                    if (strength < 0 || strength > 1000) return BAD;
                    level(0, strength);
                    return 0;
                case LOUD:
                    if (name != 0 || room < 4) return BAD;
                    level(0, Math.max(-9600, Math.min(9600, value.getInt())));
                    return 0;
                case DYNAMICS:
                    int band = what.remaining() >= 4 ? what.getInt() : 0, count = numbersOf(name, which, band);
                    if (count == 0 || room != 4 * count) return BAD;
                    int[] these = new int[count];
                    for (int i = 0; i < count; i++) these[i] = value.getInt();
                    if (name == 0x30) numbers.clear();  // (all others are told again after that)
                    numbers.put(List.of(name, which, band), these);
                    Native.effectNumbers(nativeOne, name, which, band, these);
                    return 0;
                default:
                    if (room < 4) return BAD;
                    int number = value.getInt();
                    switch (name) {
                        case 0:
                            if (number < 128 || number > 1024) return BAD;
                            size = number;
                            return 0;
                        case 1: full = number == 0; return 0;
                        case 2: late = Math.max(0, number); return 0;
                        case 3: measures = number; return 0;
                        default: return BAD;
                    }
            }
        }
    }

    /** android.media.IEffect: what one AudioEffect of the app has. */
    private static final class Handle extends Sound.Base implements IBinder.DeathRecipient {
        private static final int ROOM = 4096;  // for effect_param_cblk_t
        final Effect effect;
        final IBinder client;
        final int priority;
        private FileDescriptor mFile;
        private boolean mGone;

        Handle(Effect effect, IBinder client, int priority) throws Exception {
            super("android.media.IEffect");
            this.effect = effect;
            this.client = client;
            this.priority = priority;
            mFile = Os.memfd_create("effect", 0);
            Os.ftruncate(mFile, ROOM);
            if (client != null) client.linkToDeath(this, 0);
        }

        @Override public void binderDied() {
            leave();
        }

        private boolean decides() {
            return !mGone && effect.handles.get(0) == this;
        }

        /** One of the calls of IEffectClient.  Nobody waits for it, so that no lock of an app is met here. */
        void tell(int code, boolean yes) {
            if (client != null) Main.post(() -> say(code, yes));
        }

        /** (The classes that this is compiled with do not say what they throw.) */
        private void send(int code, Parcel in) throws android.os.RemoteException {
            client.transact(code, in, null, FLAG_ONEWAY);
        }

        private void say(int code, boolean yes) {
            Parcel in = Parcel.obtain();
            try {
                in.writeInterfaceToken("android.media.IEffectClient");
                in.writeBoolean(yes);
                send(code, in);
            } catch (android.os.RemoteException e) {  // (its process has ended, and binderDied comes)
                Main.step("an effect of a process that ended");
            } finally {
                in.recycle();
            }
        }

        private void leave() {
            synchronized (sAll) {
                if (mGone) return;
                boolean decided = decides();
                mGone = true;
                effect.handles.remove(this);
                if (effect.handles.isEmpty()) {
                    sAll.remove(effect);
                    Native.effectClose(effect.nativeOne);
                } else if (decided) {
                    effect.handles.get(0).tell(1, true);  // controlStatusChanged
                }
            }
            if (client != null) client.unlinkToDeath(this, 0);
        }

        @Override void call(int code, Parcel in, Parcel out) throws Exception {
            synchronized (sAll) {
                switch (code) {
                    case 1: case 2:  // enable, disable
                        boolean may = decides();
                        if (may) effect.turn(code == 1, this);
                        out.writeNoException();
                        out.writeInt(may ? 0 : NOT_ALLOWED);
                        return;
                    case 3:
                        int command = in.readInt();
                        byte[] data = in.createByteArray();
                        int most = in.readInt();
                        command(command, data == null ? new byte[0] : data, most, out);
                        return;
                    case 4: break;  // disconnect
                    case 5:  // getCblk
                        out.writeNoException();
                        int start = Sound.begin(out);
                        try (ParcelFileDescriptor file = ParcelFileDescriptor.dup(mFile)) {
                            out.writeTypedObject(file, 0);
                        }
                        out.writeLong(0);
                        out.writeLong(ROOM);
                        out.writeInt(1);
                        Sound.end(out, start);
                        return;
                    default:
                        Sound.refuse(out, NOT_ALLOWED);
                        return;
                }
            }
            leave();
            out.writeNoException();
        }

        private static void answer(Parcel out, int status, byte[] data) {
            out.writeNoException();
            out.writeInt(status);
            out.writeByteArray(data);
        }

        private static byte[] number(int... all) {
            ByteBuffer out = ByteBuffer.allocate(4 * all.length).order(ByteOrder.LITTLE_ENDIAN);
            for (int n : all) out.putInt(n);
            return out.array();
        }

        /** The commands of audio_effect.h. */
        private void command(int command, byte[] data, int most, Parcel out) {
            byte[] none = new byte[0];
            if (mGone) {
                answer(out, NOT_ALLOWED, none);
                return;
            }
            // effect_param_t: a status, two sizes, the question filled up to whole numbers, and the value
            ByteBuffer in = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int question = 0, value = 0, from = 0;
            if (command == 5 || command == 8) {
                if (data.length < 16) {
                    answer(out, BAD, none);
                    return;
                }
                question = in.getInt(4);
                value = in.getInt(8);
                from = 12 + (question + 3) / 4 * 4;
                if (question < 4 || value < 0 || value > 1 << 16 || 12 + question > data.length
                        || command == 5 && (from < 0 || from + value > data.length)) {
                    answer(out, BAD, none);
                    return;
                }
            }
            switch (command) {
                case 0: case 1: case 2:  // INIT, SET_CONFIG, RESET
                    answer(out, 0, most >= 4 ? number(0) : none);
                    return;
                case 5:  // SET_PARAM
                    if (!decides()) {
                        answer(out, NOT_ALLOWED, none);
                        return;
                    }
                    int result = effect.set(slice(data, 12, question), slice(data, from, value));
                    answer(out, 0, number(result));
                    return;
                case 8:  // GET_PARAM
                    ByteBuffer found = effect.get(slice(data, 12, question), value);
                    int size = found == null ? 0 : found.position();
                    if (found != null && size > value) found = null;
                    ByteBuffer all = ByteBuffer.allocate(from + (found == null ? 0 : size)).order(ByteOrder.LITTLE_ENDIAN);
                    all.putInt(found == null ? BAD : 0).putInt(question).putInt(found == null ? 0 : size).put(data, 12, question);
                    all.position(from);
                    if (found != null) all.put(found.array(), 0, size);
                    answer(out, 0, all.array());
                    return;
                case 0x10000:
                    if (effect.kind != Kind.WAVE || most < effect.size) break;
                    byte[] wave = new byte[effect.size];
                    // (what the app says of the way to the loudspeaker, in thousandths)
                    Native.effectWave(effect.nativeOne, wave, effect.late * 48, effect.full);
                    answer(out, 0, wave);
                    return;
                case 0x10001:
                    if (effect.kind != Kind.WAVE || most < 8) break;
                    int[] levels = new int[2];
                    Native.effectLevels(effect.nativeOne, levels);
                    answer(out, 0, number(levels));
                    return;
                default:
            }
            answer(out, BAD, none);
        }

        private static ByteBuffer slice(byte[] data, int from, int size) {
            return ByteBuffer.wrap(data, from, size).slice().order(ByteOrder.LITTLE_ENDIAN);
        }

        /** Nobody has it any more. */
        @Override protected void finalize() {
            leave();
            try {
                if (mFile != null) Os.close(mFile);
            } catch (Exception e) {
                System.err.println("engine: an effect was not closed: " + e);
            }
            mFile = null;
        }
    }

    // ---------------------------------------------------------------- what IAudioFlingerService passes here
    static int count() {
        return Kind.values().length;
    }

    static void describe(int which, Parcel out) {
        if (which < 0 || which >= count()) {
            Sound.refuse(out, BAD);
            return;
        }
        out.writeNoException();
        Kind.values()[which].write(out);
    }

    static void describe(Parcel in, Parcel out) {
        UUID own = Kind.read(in), type = Kind.read(in);
        Kind kind = Kind.of(type, own);
        if (kind == null) {
            Sound.refuse(out, NONE);
            return;
        }
        out.writeNoException();
        kind.write(out);
    }

    static void create(Parcel in, Parcel out, java.util.function.IntSupplier numbers) throws Exception {
        Sound.enter(in);
        int end = Sound.enter(in);  // EffectDescriptor
        UUID type = Kind.read(in), own = Kind.read(in);
        in.setDataPosition(end);
        IBinder client = in.readStrongBinder();
        int priority = in.readInt();
        in.readInt();
        int session = in.readInt();
        in.setDataPosition(Sound.enter(in));  // the device
        in.setDataPosition(Sound.enter(in));  // who asks
        boolean probe = in.readBoolean();
        Kind kind = Kind.of(type, own);
        if (kind == null || session < 0) {
            Main.step("no effect of sound " + type + " " + own + " for " + session);
            Sound.refuse(out, session < 0 ? BAD : NONE);
            return;
        }
        Handle handle = null;
        boolean first, on = false;
        int id = 0;
        long held = 0;
        synchronized (sAll) {
            Effect effect = null;
            for (Effect one : sAll) if (one.kind == kind && one.session == session) effect = one;
            first = effect == null || effect.handles.get(0).priority < priority;
            if (!probe) {
                boolean made = effect == null;
                if (made) effect = new Effect(kind, session, numbers.getAsInt());
                try {
                    handle = new Handle(effect, client, priority);
                } finally {
                    if (handle == null && made) Native.effectClose(effect.nativeOne);
                }
                if (made) sAll.add(effect);
                int at = 0;
                while (at < effect.handles.size() && effect.handles.get(at).priority >= priority) at++;
                if (at == 0 && !made) effect.handles.get(0).tell(1, false);
                effect.handles.add(at, handle);
                held = Native.hold(handle);
                id = effect.id;
                on = effect.on;
            }
        }
        out.writeNoException();
        int start = Sound.begin(out);
        out.writeInt(id);
        out.writeBoolean(on);
        out.writeStrongBinder(handle);
        kind.write(out);
        out.writeBoolean(!first);
        Sound.end(out, start);
        if (held != 0) Native.letGo(held);  // the answer has it now
    }
}
