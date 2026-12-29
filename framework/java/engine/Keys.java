// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.hardware.security.keymint.KeyParameter;
import android.hardware.security.keymint.KeyParameterValue;
import android.os.Parcel;
import android.os.ServiceSpecificException;
import android.security.keymaster.KeymasterDefs;
import android.system.ErrnoException;
import android.system.keystore2.Authorization;
import android.system.keystore2.CreateOperationResponse;
import android.system.keystore2.IKeystoreOperation;
import android.system.keystore2.IKeystoreSecurityLevel;
import android.system.keystore2.KeyDescriptor;
import android.system.keystore2.KeyEntryResponse;
import android.system.keystore2.KeyMetadata;
import android.system.keystore2.KeyParameters;
import android.system.keystore2.OperationChallenge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * IKeystoreService: keys that apps use without holding them.
 *
 * A phone keeps them in a separate chip.  Here a process outside of the box of the app has them (runtime/keeper.cc), and
 * says itself what each may do and whether the person has to be asked.  This only puts the words of Android into its words.
 * Apps that ask are told the truth: the level is "software", and there is no certificate that says anything else.
 */
final class Keys {
    static final String FOLDER = "/data/system/keys/";
    private static final int SYSTEM_ERROR = 4, PERMISSION_DENIED = 6, KEY_NOT_FOUND = 7, VALUE_CORRUPTED = 8,
            PERMANENTLY_INVALIDATED = 17, TOO_MUCH_DATA = 21;  // ResponseCode
    private static final int APP = 0, GRANT = 1, KEY_ID = 4;  // Domain
    private static final int STRONGBOX = 2;  // SecurityLevel

    // What is asked of the keeper.
    private static final int LIST = 1, FIND = 2, MAKE = 3, IMPORT = 4, DELETE = 5, CERTIFY = 6, BEGIN = 7, ADD = 8, MORE = 9, END = 10,
            DROP = 11, ADOPT = 12, BROKEN = 13, IMPORT_WRAPPED = 14;
    // What comes of it, in the order of the keeper.
    private static final int OLDER = 6;
    private static final int[] SAID = {0, SYSTEM_ERROR, KEY_NOT_FOUND, VALUE_CORRUPTED, PERMANENTLY_INVALIDATED, TOO_MUCH_DATA, SYSTEM_ERROR,
            KeymasterDefs.KM_ERROR_UNSUPPORTED_PURPOSE, KeymasterDefs.KM_ERROR_INCOMPATIBLE_PURPOSE, KeymasterDefs.KM_ERROR_UNSUPPORTED_ALGORITHM,
            KeymasterDefs.KM_ERROR_UNSUPPORTED_KEY_SIZE, KeymasterDefs.KM_ERROR_UNSUPPORTED_BLOCK_MODE, KeymasterDefs.KM_ERROR_INCOMPATIBLE_BLOCK_MODE,
            KeymasterDefs.KM_ERROR_UNSUPPORTED_MAC_LENGTH, KeymasterDefs.KM_ERROR_UNSUPPORTED_PADDING_MODE, KeymasterDefs.KM_ERROR_INCOMPATIBLE_PADDING_MODE,
            KeymasterDefs.KM_ERROR_UNSUPPORTED_DIGEST, KeymasterDefs.KM_ERROR_INCOMPATIBLE_DIGEST, KeymasterDefs.KM_ERROR_INVALID_INPUT_LENGTH,
            KeymasterDefs.KM_ERROR_KEY_NOT_YET_VALID, KeymasterDefs.KM_ERROR_KEY_EXPIRED, KeymasterDefs.KM_ERROR_KEY_USER_NOT_AUTHENTICATED,
            KeymasterDefs.KM_ERROR_INVALID_OPERATION_HANDLE, KeymasterDefs.KM_ERROR_VERIFICATION_FAILED, KeymasterDefs.KM_ERROR_INVALID_KEY_BLOB,
            KeymasterDefs.KM_ERROR_INVALID_ARGUMENT, KeymasterDefs.KM_ERROR_MISSING_NONCE, KeymasterDefs.KM_ERROR_INVALID_NONCE,
            KeymasterDefs.KM_ERROR_MISSING_MAC_LENGTH, KeymasterDefs.KM_ERROR_CALLER_NONCE_PROHIBITED, KeymasterDefs.KM_ERROR_INVALID_MAC_LENGTH,
            KeymasterDefs.KM_ERROR_MISSING_MIN_MAC_LENGTH, KeymasterDefs.KM_ERROR_UNSUPPORTED_MIN_MAC_LENGTH, KeymasterDefs.KM_ERROR_UNSUPPORTED_MGF_DIGEST,
            KeymasterDefs.KM_ERROR_INCOMPATIBLE_MGF_DIGEST, KeymasterDefs.KM_ERROR_UNKNOWN_ERROR};

    private final IKeystoreSecurityLevel mLevel = Services.make(IKeystoreSecurityLevel.class, new Level());

    // ---------------------------------------------------------------- the keeper
    /** Numbers and bytes, as the keeper reads them. */
    private static final class Words {
        private final ByteArrayOutputStream mAll = new ByteArrayOutputStream();

        Words number(int n) {
            for (int i = 0; i < 32; i += 8) mAll.write(n >> i);
            return this;
        }

        Words large(long n) {
            return number((int) n).number((int) (n >> 32));
        }

        Words bytes(byte[] some) {
            byte[] all = some == null ? new byte[0] : some;
            number(all.length);
            mAll.write(all, 0, all.length);
            return this;
        }

        Words text(String text) {
            return bytes(text == null ? null : text.getBytes(StandardCharsets.UTF_8));
        }

        Words key(KeyDescriptor key) {
            // (What is given to an app that did not make it are certificates of Windows: Certificates.java.)
            boolean given = key.domain == GRANT && key.nspace < 0;
            if (key.domain == GRANT && !given) throw error(KEY_NOT_FOUND, "nobody gave this key");
            return number(key.domain == KEY_ID || given ? 1 : 0).large(key.nspace).text(key.alias);
        }

        Words parameters(KeyParameter[] some) {
            KeyParameter[] all = some == null ? new KeyParameter[0] : some;
            number(all.length);
            for (KeyParameter p : all) {
                number(p.tag);
                Object value;
                try {
                    value = Native.field(KeyParameterValue.class, "_value").get(p.value);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
                if (value instanceof byte[]) bytes((byte[]) value);
                else if (value instanceof Number) number(8).large(((Number) value).longValue());
                else bytes(null);  // (what is said of a key is "yes" or nothing)
            }
            return this;
        }
    }

    private static byte[] bytes(ByteBuffer in) {
        byte[] result = new byte[in.getInt()];
        in.get(result);
        return result;
    }

    private static byte[] orNull(byte[] bytes) {
        return bytes.length == 0 ? null : bytes;
    }

    private static ByteBuffer ask(int verb, Words what) {
        byte[] rest = what.mAll.toByteArray(), all = new Words().number(verb).mAll.toByteArray();
        all = Arrays.copyOf(all, 4 + rest.length);
        System.arraycopy(rest, 0, all, 4, rest.length);
        for (;;) {
            ByteBuffer answer;
            try {
                answer = ByteBuffer.wrap(Shell.keys(all)).order(ByteOrder.LITTLE_ENDIAN);
            } catch (ErrnoException | IOException e) {
                throw error(SYSTEM_ERROR, "nobody keeps the keys: " + e);
            } finally {
                Arrays.fill(rest, (byte) 0);  // (it may be a key that the app brings)
            }
            int said = answer.getInt();
            if (said == 0) return answer;
            if (said != OLDER) throw error(said < SAID.length ? SAID[said] : KeymasterDefs.KM_ERROR_UNKNOWN_ERROR, "the keeper says " + said + " to " + verb);
            // An older engine kept keys here, and they have to be the keeper's first.
            if (verb != LIST) answer = older();
            if (answer != null) adopt(answer);
        }
    }

    static ServiceSpecificException error(int code, Object why) {
        Main.step("key error " + code + ": " + why);
        return new ServiceSpecificException(code, String.valueOf(why));
    }

    // ---------------------------------------------------------------- keys of older engines
    // A file: MAGIC, 2, who closed the secret, how long the rest is; the rest (a name, the closed secret and what is known of
    // the key); and the SHA-256 of all that.  Until v0.8.0 it was the rest alone, with the open secret.
    private static final int MAGIC = 0x4B455953, NOBODY = 0, WINDOWS = 1, HEAD = 16, SUM = 32;

    /** The next of their files, or null if another process has taken care of them. */
    private static ByteBuffer older() {
        try {
            ByteBuffer answer = ByteBuffer.wrap(Shell.keys(new Words().number(LIST).mAll.toByteArray())).order(ByteOrder.LITTLE_ENDIAN);
            int said = answer.getInt();
            if (said != 0 && said != OLDER) throw error(SAID[said], "the older keys cannot be read");
            return said == 0 ? null : answer;
        } catch (ErrnoException | IOException e) {
            throw error(SYSTEM_ERROR, "nobody keeps the keys: " + e);
        }
    }

    private static void adopt(ByteBuffer files) {
        for (int i = files.getInt(); i > 0; i--) {
            long id = files.getLong();
            byte[] file = bytes(files);
            Words said = new Words().large(id);
            String wrong = read(file, said);
            if (wrong == null) {
                ask(ADOPT, said);
                Main.step("the key " + Long.toHexString(id) + " is with the keeper now");
            } else {
                System.err.println("engine: the key " + Long.toHexString(id) + " is damaged, " + file.length + " bytes: " + wrong);
                ask(BROKEN, new Words().large(id).text(name(file)));
            }
        }
    }

    private static boolean plain(byte[] bytes) {
        return bytes.length < 4 || ByteBuffer.wrap(bytes).getInt() != MAGIC;
    }

    /** The name of the key, if the file still says it. */
    private static String name(byte[] bytes) {
        int start = plain(bytes) ? 0 : HEAD;
        if (bytes.length <= start) return "";
        Parcel p = Parcel.obtain();
        try {
            p.unmarshall(bytes, start, bytes.length - start);
            p.setDataPosition(0);
            String name = p.readString();
            return name == null ? "" : name;
        } catch (RuntimeException e) {
            return "";
        } finally {
            p.recycle();
        }
    }

    /** Puts what the file says into the words for the keeper.  Otherwise it says what is wrong with it. */
    private static String read(byte[] bytes, Words to) {
        int start = 0, by = NOBODY;
        if (!plain(bytes)) {
            if (bytes.length < HEAD + SUM) return "it ends in its head";
            ByteBuffer head = ByteBuffer.wrap(bytes);
            by = head.getInt(8);
            int length = head.getInt(12);
            if (length != bytes.length - HEAD - SUM) return "it is not as long as it says";
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                digest.update(bytes, 0, HEAD + length);
                if (!Arrays.equals(digest.digest(), Arrays.copyOfRange(bytes, HEAD + length, bytes.length))) return "it was changed";
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
            start = HEAD;
        }
        Parcel p = Parcel.obtain();
        try {
            p.unmarshall(bytes, start, bytes.length - start);
            p.setDataPosition(0);
            String alias = p.readString();
            byte[] secret = p.createByteArray();
            KeyMetadata about = KeyMetadata.class.cast(p.readTypedObject(KeyMetadata.CREATOR));
            if (alias == null || alias.isEmpty() || about == null || about.authorizations == null) return "something is missing in it";
            KeyParameter[] rules = new KeyParameter[about.authorizations.length];
            for (int i = 0; i < rules.length; i++) rules[i] = about.authorizations[i].keyParameter;
            to.text(alias).large(about.modificationTimeMs).bytes(about.certificate).bytes(about.certificateChain).parameters(rules)
                    .number(secret == null ? 0 : by == WINDOWS ? 2 : 1).bytes(secret);
            return null;
        } catch (RuntimeException e) {
            return e.toString();
        } finally {
            p.recycle();
        }
    }

    // ---------------------------------------------------------------- what is known of a key
    private static KeyParameterValue of(int kind, long n, byte[] bytes) {
        switch (kind) {
            case 5:
            case 10: return KeyParameterValue.longInteger(n);
            case 6: return KeyParameterValue.dateTime(n);
            case 7: return KeyParameterValue.boolValue(true);
            case 8:
            case 9: return KeyParameterValue.blob(bytes);
            default: return KeyParameterValue.integer((int) n);
        }
    }

    private static KeyParameter parameter(int tag, byte[] bytes) {
        long n = bytes.length == 8 ? ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getLong() : 0;
        int small = (int) n;
        KeyParameter p = new KeyParameter();
        p.tag = tag;
        if (tag == KeymasterDefs.KM_TAG_PURPOSE) p.value = KeyParameterValue.keyPurpose(small);
        else if (tag == KeymasterDefs.KM_TAG_ALGORITHM) p.value = KeyParameterValue.algorithm(small);
        else if (tag == KeymasterDefs.KM_TAG_BLOCK_MODE) p.value = KeyParameterValue.blockMode(small);
        else if (tag == KeymasterDefs.KM_TAG_DIGEST || tag == KeymasterDefs.KM_TAG_RSA_OAEP_MGF_DIGEST) p.value = KeyParameterValue.digest(small);
        else if (tag == KeymasterDefs.KM_TAG_PADDING) p.value = KeyParameterValue.paddingMode(small);
        else if (tag == KeymasterDefs.KM_TAG_EC_CURVE) p.value = KeyParameterValue.ecCurve(small);
        else if (tag == KeymasterDefs.KM_TAG_ORIGIN) p.value = KeyParameterValue.origin(small);
        else if (tag == KeymasterDefs.KM_TAG_USER_AUTH_TYPE) p.value = KeyParameterValue.hardwareAuthenticatorType(small);
        else p.value = of(tag >>> 28, n, bytes);
        return p;
    }

    /** It is followed by whether there is more than a certificate. */
    private static KeyMetadata about(ByteBuffer in) {
        KeyMetadata about = new KeyMetadata();
        about.key = new KeyDescriptor();
        about.key.domain = KEY_ID;
        about.key.nspace = in.getLong();
        about.modificationTimeMs = in.getLong();
        about.certificate = orNull(bytes(in));
        about.certificateChain = orNull(bytes(in));
        about.authorizations = new Authorization[in.getInt()];
        for (int i = 0; i < about.authorizations.length; i++) {
            about.authorizations[i] = new Authorization();
            int tag = in.getInt();
            about.authorizations[i].keyParameter = parameter(tag, bytes(in));
        }
        return about;
    }

    // ---------------------------------------------------------------- IKeystoreService
    IKeystoreSecurityLevel getSecurityLevel(int level) {
        if (level == STRONGBOX) throw error(KeymasterDefs.KM_ERROR_HARDWARE_TYPE_UNAVAILABLE, "there is no such chip");
        return mLevel;
    }

    KeyEntryResponse getKeyEntry(KeyDescriptor key) {
        ByteBuffer in = ask(FIND, new Words().key(key));
        KeyEntryResponse r = new KeyEntryResponse();
        r.metadata = about(in);
        r.iSecurityLevel = in.getInt() != 0 ? mLevel : null;
        return r;
    }

    void updateSubcomponent(KeyDescriptor key, byte[] certificate, byte[] chain) {
        ask(CERTIFY, new Words().key(key).bytes(certificate).bytes(chain));
    }

    private static List<String> names() {
        ByteBuffer in = ask(LIST, new Words());
        List<String> names = new ArrayList<>();
        for (int i = in.getInt(); i > 0; i--) names.add(new String(bytes(in), StandardCharsets.UTF_8));
        names.sort(null);
        return names;
    }

    KeyDescriptor[] listEntries(int domain, long space) {
        return listEntriesBatched(domain, space, null);
    }

    KeyDescriptor[] listEntriesBatched(int domain, long space, String after) {
        List<KeyDescriptor> result = new ArrayList<>();
        for (String name : names()) {
            if (after != null && name.compareTo(after) <= 0) continue;
            KeyDescriptor one = new KeyDescriptor();
            one.domain = APP;
            one.nspace = space;
            one.alias = name;
            result.add(one);
        }
        return result.toArray(new KeyDescriptor[0]);
    }

    int getNumberOfEntries(int domain, long space) {
        return names().size();
    }

    void deleteKey(KeyDescriptor key) {
        ask(DELETE, new Words().key(key));
    }

    KeyDescriptor grant(KeyDescriptor key, int user, int access) {
        throw error(PERMISSION_DENIED, "keys are not shared between apps");
    }

    private final class Level {
        private String name(KeyDescriptor key) {
            if (key.alias == null) throw error(KeymasterDefs.KM_ERROR_INVALID_ARGUMENT, "a key without a name");
            return key.alias;
        }

        KeyMetadata generateKey(KeyDescriptor key, KeyDescriptor signer, KeyParameter[] wanted, int flags, byte[] entropy) {
            return about(ask(MAKE, new Words().text(name(key)).parameters(wanted).bytes(null)));
        }

        KeyMetadata importKey(KeyDescriptor key, KeyDescriptor signer, KeyParameter[] wanted, int flags, byte[] data) {
            return about(ask(IMPORT, new Words().text(name(key)).parameters(wanted).bytes(data)));
        }

        /** A key that a server closed for a key of this app: the app never sees it. */
        KeyMetadata importWrappedKey(KeyDescriptor key, KeyDescriptor wrapping, byte[] mask, KeyParameter[] wanted, Object[] authenticators) {
            return about(ask(IMPORT_WRAPPED, new Words().text(name(key)).key(wrapping).bytes(mask == null ? new byte[32] : mask).bytes(key.blob)));
        }

        void deleteKey(KeyDescriptor key) {
            Keys.this.deleteKey(key);
        }

        CreateOperationResponse createOperation(KeyDescriptor key, KeyParameter[] wanted, boolean forced) {
            ByteBuffer in = ask(BEGIN, new Words().key(key).parameters(wanted));
            CreateOperationResponse r = new CreateOperationResponse();
            r.iOperation = Services.make(IKeystoreOperation.class, new Operation(in.getLong()));
            long person = in.getLong();
            if (person != 0) {
                r.operationChallenge = new OperationChallenge();
                r.operationChallenge.challenge = person;
            }
            byte[] nonce = bytes(in);
            r.parameters = new KeyParameters();
            r.parameters.keyParameter = nonce.length == 0 ? new KeyParameter[0] : new KeyParameter[] {parameter(KeymasterDefs.KM_TAG_NONCE, nonce)};
            return r;
        }
    }

    /** IKeystoreOperation: one use of a key. */
    private static final class Operation {
        private final long mNumber;

        Operation(long number) {
            mNumber = number;
        }

        private byte[] go(int verb, byte[] input, byte[] signature) {
            return orNull(bytes(ask(verb, new Words().large(mNumber).bytes(input).bytes(signature))));
        }

        void updateAad(byte[] input) {
            go(ADD, input, null);
        }

        byte[] update(byte[] input) {
            return go(MORE, input, null);
        }

        byte[] finish(byte[] input, byte[] signature) {
            return go(END, input, signature);
        }

        void abort() {
            go(DROP, null, null);
        }
    }
}
