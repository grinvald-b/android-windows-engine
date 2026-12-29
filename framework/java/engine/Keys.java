// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.hardware.security.keymint.KeyParameter;
import android.hardware.security.keymint.KeyParameterValue;
import android.os.Parcel;
import android.os.ServiceSpecificException;
import android.security.keymaster.KeymasterDefs;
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
import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

/**
 * IKeystoreService: keys that apps use without holding them.
 *
 * A phone keeps them in a separate chip.  Here they are files in the data of
 * the person's Windows account, and apps that ask are told so: the level is
 * "software", and there is no certificate that says anything else.
 *
 * In the file the secret is closed by Windows, for this account and this app (runtime/seal.cc), and it is
 * opened when the key is first used.  A file that is not whole says so: the app gets an error for that key,
 * the other keys work, and the file stays until the app makes a new key of that name, and then beside it.
 */
final class Keys {
    static final String FOLDER = "/data/system/keys/";
    private static final String LIBRARY = "AndroidOpenSSL";
    private static final int SYSTEM_ERROR = 4, PERMISSION_DENIED = 6, KEY_NOT_FOUND = 7, VALUE_CORRUPTED = 8,
            PERMANENTLY_INVALIDATED = 17, TOO_MUCH_DATA = 21;  // ResponseCode
    private static final int APP = 0, KEY_ID = 4;  // Domain
    private static final int STRONGBOX = 2;  // SecurityLevel

    private static final class Entry {
        String alias;
        KeyMetadata about;
        byte[] secret;  // nothing until it is used
        byte[] closed;  // as it is kept; nothing if there is only a certificate

        boolean hasSecret() {
            return secret != null || closed != null;
        }
    }

    // A file: MAGIC, FORM, who closed the secret, how long the rest is; the rest (a name, the closed secret and what is
    // known of the key); and the SHA-256 of all that.  Until v0.8.0 it was the rest alone, with the open secret.
    private static final int MAGIC = 0x4B455953, FORM = 2, NOBODY = 0, WINDOWS = 1, HEAD = 16, SUM = 32;
    private static final String DAMAGED = ".damaged";

    /** A file that is not whole.  Perhaps it still says whose it was. */
    private static final class Damaged extends Exception {
        final String alias;

        Damaged(String alias, Object why) {
            super(String.valueOf(why));
            this.alias = alias == null || alias.isEmpty() ? null : alias;
        }
    }

    private final Map<Long, Entry> mEntries = new TreeMap<>();
    private final Map<String, File> mDamaged = new TreeMap<>();  // by the name of the key
    private boolean mUnread;  // Windows did not let us read one of the files
    private final String mApp;
    private final File mFolder;
    private final IKeystoreSecurityLevel mLevel = Services.make(IKeystoreSecurityLevel.class, new Level());

    Keys(String app) {
        mApp = app;
        mFolder = new File(FOLDER + app);
        File[] files = mFolder.listFiles();
        if (files == null) return;
        Set<Long> older = new HashSet<>();
        for (File file : files) {
            String name = file.getName();
            if (name.endsWith(Durable.PART)) {  // of a process that was ended while it wrote; another one may be writing now
                if (System.currentTimeMillis() - file.lastModified() > 60_000) file.delete();
                continue;
            }
            if (!name.matches("[0-9a-f]{1,16}")) continue;  // (also what is damaged and put aside)
            long id = Long.parseUnsignedLong(name, 16);
            try {
                Entry e = read(Files.readAllBytes(file.toPath()));
                if (e == null) {
                    mUnread = true;
                    System.err.println("engine: the key " + name + " is of a newer engine");
                    continue;
                }
                // Two of one name: the process was ended after the new one was there, and before the old one was away.
                Long other = mEntries.entrySet().stream().filter(o -> o.getValue().alias.equals(e.alias)).map(Map.Entry::getKey).findAny().orElse(null);
                if (other != null) older.add(mEntries.get(other).about.modificationTimeMs < e.about.modificationTimeMs ? other : id);
                if (other != null && older.contains(other)) mEntries.remove(other);
                if (older.contains(id)) continue;
                mEntries.put(id, e);
                if (e.secret != null) keepClosed(id, e);
            } catch (Damaged e) {
                System.err.println("engine: the key " + name + " is damaged, " + file.length() + " bytes: " + e.getMessage());
                if (e.alias != null) mDamaged.put(e.alias, file);
                else putAside(file);
            } catch (java.nio.file.NoSuchFileException e) {
                Main.step("the key " + name + " was deleted just now");
            } catch (IOException e) {
                mUnread = true;
                System.err.println("engine: the key " + name + " was not read: " + e);
            }
        }
        for (long id : older) {
            if (!new File(mFolder, Long.toHexString(id)).delete()) System.err.println("engine: an older key " + Long.toHexString(id) + " is still there");
        }
    }

    // ---------------------------------------------------------------- the files
    private static byte[] sum(byte[] bytes, int length) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(bytes, 0, length);
            return digest.digest();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Null: a newer engine wrote it, in a form that is not known here. */
    private static Entry read(byte[] bytes) throws Damaged {
        ByteBuffer head = ByteBuffer.wrap(bytes);
        boolean older = bytes.length < 4 || head.getInt() != MAGIC;
        int start = older ? 0 : HEAD, by = NOBODY;
        String wrong = null;
        if (!older && bytes.length < HEAD) throw new Damaged(null, "it ends in its head");
        if (!older) {
            int form = head.getInt(), length;
            by = head.getInt();
            length = head.getInt();
            if (form > FORM) return null;
            if (length != bytes.length - HEAD - SUM) wrong = "it is not as long as it says";
            else if (!Arrays.equals(sum(bytes, HEAD + length), Arrays.copyOfRange(bytes, HEAD + length, bytes.length))) wrong = "it was changed";
        }
        Parcel p = Parcel.obtain();
        Entry e = new Entry();
        try {
            p.unmarshall(bytes, start, bytes.length - start);
            p.setDataPosition(0);
            e.alias = p.readString();
            if (wrong != null) throw new Damaged(e.alias, wrong);
            byte[] secret = p.createByteArray();
            if (by == WINDOWS) e.closed = secret;
            else e.secret = secret;
            e.about = KeyMetadata.class.cast(p.readTypedObject(KeyMetadata.CREATOR));
        } catch (RuntimeException x) {
            throw new Damaged(e.alias, x);
        } finally {
            p.recycle();
        }
        if (e.alias == null || e.about == null) throw new Damaged(e.alias, "something is missing in it");
        return e;
    }

    private void save(long id, Entry e) {
        try {
            int by = e.closed != null ? WINDOWS : NOBODY;
            if (by == NOBODY && e.secret != null) {
                e.closed = Shell.seal(false, mApp, e.secret);
                if (e.closed != null) by = WINDOWS;
            }
            Parcel p = Parcel.obtain();
            p.writeString(e.alias);
            p.writeByteArray(by == WINDOWS ? e.closed : e.secret);
            p.writeTypedObject(e.about, 0);
            byte[] rest = p.marshall();
            p.recycle();
            ByteBuffer all = ByteBuffer.allocate(HEAD + rest.length + SUM);
            all.putInt(MAGIC).putInt(FORM).putInt(by).putInt(rest.length).put(rest);
            all.put(sum(all.array(), HEAD + rest.length));
            mFolder.mkdirs();
            Durable.write(new File(mFolder, Long.toHexString(id)), all.array());
        } catch (IOException | android.system.ErrnoException x) {
            System.err.println("engine: a key was not saved: " + x);
            throw error(SYSTEM_ERROR, x);
        }
    }

    /** A key that an older engine kept open. */
    private void keepClosed(long id, Entry e) {
        try {
            save(id, e);
            if (e.closed != null) {
                e.secret = null;
                Main.step("the key " + Long.toHexString(id) + " is closed now");
            }
        } catch (ServiceSpecificException x) {
            // It works as before, and the next start tries again.
            System.err.println("engine: the key " + Long.toHexString(id) + " is still open in its file: " + x);
        }
    }

    /** What makes the key work, which only this account of Windows can open. */
    private byte[] secret(Entry e) {
        synchronized (e) {
            if (e.secret != null) return e.secret;
            try {
                byte[] open = Shell.seal(true, mApp, e.closed);
                if (open == null) throw error(SYSTEM_ERROR, "Windows closed this key, and this is not Windows");
                return e.secret = open;
            } catch (android.system.ErrnoException x) {
                // As when the lock of a phone was taken away: the app has to make a new key.
                if (x.errno == android.system.OsConstants.EPERM) throw error(PERMANENTLY_INVALIDATED, "Windows cannot open it here");
                throw error(SYSTEM_ERROR, x);
            } catch (IOException x) {
                throw error(SYSTEM_ERROR, x);
            }
        }
    }

    private static void putAside(File file) {
        if (!file.renameTo(new File(file.getPath() + DAMAGED))) System.err.println("engine: " + file + " cannot be put aside");
    }

    static ServiceSpecificException error(int code, Object why) {
        Main.step("key error " + code + ": " + why);
        return new ServiceSpecificException(code, String.valueOf(why));
    }

    private static ServiceSpecificException error(Exception e) {
        if (e instanceof ServiceSpecificException) return (ServiceSpecificException) e;
        return error(e instanceof AEADBadTagException ? KeymasterDefs.KM_ERROR_VERIFICATION_FAILED
                : e instanceof GeneralSecurityException || e instanceof IllegalArgumentException
                ? KeymasterDefs.KM_ERROR_INVALID_ARGUMENT : KeymasterDefs.KM_ERROR_UNKNOWN_ERROR, e);
    }

    // ---------------------------------------------------------------- finding keys
    private Long id(KeyDescriptor key) {
        if (key.domain == KEY_ID) return mEntries.containsKey(key.nspace) ? key.nspace : null;
        for (Map.Entry<Long, Entry> e : mEntries.entrySet()) {
            if (e.getValue().alias.equals(key.alias)) return e.getKey();
        }
        return null;
    }

    private Entry find(KeyDescriptor key) {
        Long id = id(key);
        if (id != null) return mEntries.get(id);
        if (key.domain != KEY_ID && mDamaged.containsKey(key.alias)) throw error(VALUE_CORRUPTED, "the file of " + key.alias + " is damaged");
        // (An app that hears "not found" makes a new key, and then the old one is lost.)
        if (mUnread) throw error(SYSTEM_ERROR, "not all keys could be read");
        throw new ServiceSpecificException(KEY_NOT_FOUND);
    }

    private KeyMetadata add(KeyDescriptor key, Entry e) {
        if (key.alias == null) throw error(KeymasterDefs.KM_ERROR_INVALID_ARGUMENT, "a key without a name");
        Long old = id(key);
        long id = new SecureRandom().nextLong() >>> 1;
        e.alias = key.alias;
        e.about.key = new KeyDescriptor();
        e.about.key.domain = KEY_ID;
        e.about.key.nspace = id;
        e.about.modificationTimeMs = System.currentTimeMillis();
        save(id, e);
        mEntries.put(id, e);
        if (old != null) remove(old);
        forgetDamaged(key.alias);
        return e.about;
    }

    private boolean forgetDamaged(String alias) {
        File file = alias == null ? null : mDamaged.remove(alias);
        if (file != null) putAside(file);
        return file != null;
    }

    private void remove(long id) {
        File file = new File(mFolder, Long.toHexString(id));
        if (!file.delete() && file.exists()) throw error(SYSTEM_ERROR, file + " cannot be deleted");
        try {
            Durable.sync(mFolder);  // (or it is back after a power cut)
        } catch (IOException x) {
            throw error(SYSTEM_ERROR, x);
        }
        mEntries.remove(id);
    }

    IKeystoreSecurityLevel getSecurityLevel(int level) {
        if (level == STRONGBOX) throw error(KeymasterDefs.KM_ERROR_HARDWARE_TYPE_UNAVAILABLE, "there is no such chip");
        return mLevel;
    }

    synchronized KeyEntryResponse getKeyEntry(KeyDescriptor key) {
        Entry e = find(key);
        KeyEntryResponse r = new KeyEntryResponse();
        r.iSecurityLevel = e.hasSecret() ? mLevel : null;
        r.metadata = e.about;
        return r;
    }

    synchronized void updateSubcomponent(KeyDescriptor key, byte[] certificate, byte[] chain) {
        Long id = id(key);
        if (id == null) {
            Entry e = new Entry();
            e.about = new KeyMetadata();
            e.about.authorizations = new Authorization[0];
            e.about.certificate = certificate;
            e.about.certificateChain = chain;
            add(key, e);
            return;
        }
        Entry e = mEntries.get(id);
        e.about.certificate = certificate;
        e.about.certificateChain = chain;
        save(id, e);
    }

    KeyDescriptor[] listEntries(int domain, long space) {
        return listEntriesBatched(domain, space, null);
    }

    synchronized KeyDescriptor[] listEntriesBatched(int domain, long space, String after) {
        List<String> names = new ArrayList<>();
        for (Entry e : mEntries.values()) if (after == null || e.alias.compareTo(after) > 0) names.add(e.alias);
        names.sort(null);
        KeyDescriptor[] result = new KeyDescriptor[names.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = new KeyDescriptor();
            result[i].domain = APP;
            result[i].nspace = space;
            result[i].alias = names.get(i);
        }
        return result;
    }

    synchronized int getNumberOfEntries(int domain, long space) {
        return mEntries.size();
    }

    synchronized void deleteKey(KeyDescriptor key) {
        if (id(key) == null && key.domain != KEY_ID && forgetDamaged(key.alias)) return;
        find(key);
        remove(id(key));
    }

    KeyDescriptor grant(KeyDescriptor key, int user, int access) {
        throw error(PERMISSION_DENIED, "keys are not shared between apps");
    }

    // ---------------------------------------------------------------- what is asked of a key
    /** The values with one tag. */
    static List<Object> all(KeyParameter[] parameters, int tag) {
        List<Object> result = new ArrayList<>();
        try {
            for (KeyParameter p : parameters) {
                if (p.tag == tag) result.add(Native.field(KeyParameterValue.class, "_value").get(p.value));
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        return result;
    }

    static Object one(KeyParameter[] parameters, int tag, Object otherwise) {
        List<Object> found = all(parameters, tag);
        return found.isEmpty() ? otherwise : found.get(0);
    }

    static int number(KeyParameter[] parameters, int tag, int otherwise) {
        return ((Number) one(parameters, tag, otherwise)).intValue();
    }

    private static KeyParameter parameter(int tag, KeyParameterValue value) {
        KeyParameter p = new KeyParameter();
        p.tag = tag;
        p.value = value;
        return p;
    }

    private static KeyParameter[] parameters(Entry e) {
        KeyParameter[] result = new KeyParameter[e.about.authorizations.length];
        for (int i = 0; i < result.length; i++) result[i] = e.about.authorizations[i].keyParameter;
        return result;
    }

    private static String digest(int digest) {
        if (digest == KeymasterDefs.KM_DIGEST_MD5) return "MD5";
        if (digest == KeymasterDefs.KM_DIGEST_SHA1) return "SHA1";
        if (digest == KeymasterDefs.KM_DIGEST_SHA_2_224) return "SHA224";
        if (digest == KeymasterDefs.KM_DIGEST_SHA_2_256) return "SHA256";
        if (digest == KeymasterDefs.KM_DIGEST_SHA_2_384) return "SHA384";
        if (digest == KeymasterDefs.KM_DIGEST_SHA_2_512) return "SHA512";
        if (digest == KeymasterDefs.KM_DIGEST_NONE) return "NONE";
        throw error(KeymasterDefs.KM_ERROR_UNSUPPORTED_DIGEST, digest);
    }

    /** "SHA256" as the parameters of paddings write it: "SHA-256". */
    private static String dashed(String digest) {
        return digest.startsWith("SHA") ? "SHA-" + digest.substring(3) : digest;
    }

    // ---------------------------------------------------------------- new keys
    private final class Level {
        KeyMetadata generateKey(KeyDescriptor key, KeyDescriptor signer, KeyParameter[] wanted, int flags, byte[] entropy) {
            try {
                return create(key, wanted, null);
            } catch (GeneralSecurityException | RuntimeException e) {
                throw error(e);
            }
        }

        KeyMetadata importKey(KeyDescriptor key, KeyDescriptor signer, KeyParameter[] wanted, int flags, byte[] data) {
            try {
                return create(key, wanted, data);
            } catch (GeneralSecurityException | RuntimeException e) {
                throw error(e);
            }
        }

        KeyMetadata importWrappedKey(KeyDescriptor key, KeyDescriptor wrapping, byte[] mask, KeyParameter[] wanted,
                Object[] authenticators) {
            throw error(KeymasterDefs.KM_ERROR_UNIMPLEMENTED, "wrapped keys");
        }

        void deleteKey(KeyDescriptor key) {
            Keys.this.deleteKey(key);
        }

        CreateOperationResponse createOperation(KeyDescriptor key, KeyParameter[] wanted, boolean forced) {
            Entry e;
            synchronized (Keys.this) {
                e = find(key);
            }
            try {
                return operation(e, wanted);
            } catch (GeneralSecurityException | RuntimeException x) {
                throw error(x);
            }
        }
    }

    private synchronized KeyMetadata create(KeyDescriptor key, KeyParameter[] wanted, byte[] data)
            throws GeneralSecurityException {
        KeyRules.make(wanted, data != null);
        Entry e = new Entry();
        List<KeyParameter> known = new ArrayList<>(Arrays.asList(wanted));
        int algorithm = number(wanted, KeymasterDefs.KM_TAG_ALGORITHM, -1);
        int size = number(wanted, KeymasterDefs.KM_TAG_KEY_SIZE, 0);
        KeyPair pair = null;
        if (algorithm == KeymasterDefs.KM_ALGORITHM_RSA) {
            if (data == null) {
                KeyPairGenerator g = KeyPairGenerator.getInstance("RSA", LIBRARY);
                BigInteger exponent = BigInteger.valueOf(((Number) one(wanted,
                        KeymasterDefs.KM_TAG_RSA_PUBLIC_EXPONENT, 65537L)).longValue());
                g.initialize(new RSAKeyGenParameterSpec(size == 0 ? 2048 : size, exponent));
                pair = g.generateKeyPair();
            } else {
                KeyFactory f = KeyFactory.getInstance("RSA", LIBRARY);
                RSAPrivateCrtKey secret = (RSAPrivateCrtKey) f.generatePrivate(new PKCS8EncodedKeySpec(data));
                pair = new KeyPair(f.generatePublic(new RSAPublicKeySpec(secret.getModulus(),
                        secret.getPublicExponent())), secret);
                if (size == 0) known.add(parameter(KeymasterDefs.KM_TAG_KEY_SIZE,
                        KeyParameterValue.integer(secret.getModulus().bitLength())));
            }
        } else if (algorithm == KeymasterDefs.KM_ALGORITHM_EC) {
            int curve = number(wanted, KeymasterDefs.KM_TAG_EC_CURVE,
                    size == 224 ? 0 : size == 384 ? 2 : size == 521 ? 3 : 1);
            if (data != null) {
                pair = importEc(data);
                size = pair.getPrivate() instanceof ECPrivateKey
                        ? ((ECPrivateKey) pair.getPrivate()).getParams().getCurve().getField().getFieldSize() : 256;
                curve = !(pair.getPrivate() instanceof ECPrivateKey) ? 4
                        : size == 224 ? 0 : size == 384 ? 2 : size == 521 ? 3 : 1;
            } else if (curve == 4) {
                boolean agree = all(wanted, KeymasterDefs.KM_TAG_PURPOSE).contains(KeymasterDefs.KM_PURPOSE_AGREE_KEY);
                pair = KeyPairGenerator.getInstance(agree ? "XDH" : "Ed25519", LIBRARY).generateKeyPair();
            } else {
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC", LIBRARY);
                g.initialize(new ECGenParameterSpec(
                        new String[] {"secp224r1", "secp256r1", "secp384r1", "secp521r1"}[curve]));
                pair = g.generateKeyPair();
            }
            if (all(wanted, KeymasterDefs.KM_TAG_EC_CURVE).isEmpty()) {
                known.add(parameter(KeymasterDefs.KM_TAG_EC_CURVE, KeyParameterValue.ecCurve(curve)));
            }
            if (all(wanted, KeymasterDefs.KM_TAG_KEY_SIZE).isEmpty()) {
                known.add(parameter(KeymasterDefs.KM_TAG_KEY_SIZE, KeyParameterValue.integer(
                        new int[] {224, 256, 384, 521, 256}[curve])));
            }
        } else {
            if (data == null) {
                // (Of the 192 bits of 3DES 168 count, and the size is that.)
                e.secret = new byte[algorithm == KeymasterDefs.KM_ALGORITHM_3DES ? 24 : (size + 7) / 8];
                new SecureRandom().nextBytes(e.secret);
            } else {
                e.secret = data.clone();
                if (size == 0) known.add(parameter(KeymasterDefs.KM_TAG_KEY_SIZE,
                        KeyParameterValue.integer(algorithm == KeymasterDefs.KM_ALGORITHM_3DES ? 168 : data.length * 8)));
            }
            if (e.secret.length == 0) throw error(KeymasterDefs.KM_ERROR_UNSUPPORTED_KEY_SIZE, size);
        }
        e.about = new KeyMetadata();
        if (pair != null) {
            e.secret = pair.getPrivate().getEncoded();
            e.about.certificate = certificate(pair, wanted);
        }
        known.add(parameter(KeymasterDefs.KM_TAG_ORIGIN, KeyParameterValue.origin(
                data == null ? KeymasterDefs.KM_ORIGIN_GENERATED : KeymasterDefs.KM_ORIGIN_IMPORTED)));
        e.about.authorizations = new Authorization[known.size()];
        for (int i = 0; i < known.size(); i++) {
            e.about.authorizations[i] = new Authorization();
            e.about.authorizations[i].keyParameter = known.get(i);
        }
        return add(key, e);
    }

    private static KeyPair importEc(byte[] data) throws GeneralSecurityException {
        for (String kind : new String[] {"EC", "Ed25519", "XDH"}) {
            try {
                KeyFactory f = KeyFactory.getInstance(kind, LIBRARY);
                PrivateKey secret = f.generatePrivate(new PKCS8EncodedKeySpec(data));
                byte[] open = open(data);
                if (open == null) throw error(KeymasterDefs.KM_ERROR_INVALID_KEY_BLOB, "no public part");
                byte[] algorithm = kind.equals("EC")
                        ? der(0x30, OID_EC, curve(((ECPrivateKey) secret).getParams().getCurve().getField().getFieldSize()))
                        : der(0x30, kind.equals("XDH") ? OID_X25519 : OID_ED25519);
                return new KeyPair(f.generatePublic(new X509EncodedKeySpec(
                        der(0x30, algorithm, der(3, new byte[1], open)))), secret);
            } catch (java.security.spec.InvalidKeySpecException | java.security.NoSuchAlgorithmException e) {
                continue;  // another kind
            }
        }
        throw error(KeymasterDefs.KM_ERROR_INVALID_KEY_BLOB, "not a private key");
    }

    /** The public point that is written at the end of most private EC keys: [1] { BIT STRING }. */
    private static byte[] open(byte[] pkcs8) {
        for (int i = 0; i + 6 < pkcs8.length; i++) {
            if ((pkcs8[i] & 0xff) != 0xa1) continue;
            int at = i + 1, length = pkcs8[at++] & 0xff;
            if (length == 0x81) length = pkcs8[at++] & 0xff;
            if (at + length != pkcs8.length || pkcs8[at++] != 3) continue;
            length = pkcs8[at++] & 0xff;
            if (length == 0x81) length = pkcs8[at++] & 0xff;
            if (at + length == pkcs8.length && pkcs8[at] == 0) return Arrays.copyOfRange(pkcs8, at + 1, pkcs8.length);
        }
        return null;
    }

    // ---------------------------------------------------------------- certificates
    private static final byte[] OID_EC = {6, 7, 0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 2, 1};
    private static final byte[] OID_ED25519 = {6, 3, 0x2b, 0x65, 0x70}, OID_X25519 = {6, 3, 0x2b, 0x65, 0x6e};
    private static final byte[] OID_EC_SHA256 = {6, 8, 0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 4, 3, 2};
    private static final byte[] OID_RSA_SHA256 = {6, 9, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0xd, 1, 1, 0xb};

    private static byte[] curve(int size) {
        return size == 256 ? new byte[] {6, 8, 0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 3, 1, 7}
                : new byte[] {6, 5, 0x2b, (byte) 0x81, 4, 0, (byte) (size == 224 ? 0x21 : size == 384 ? 0x22 : 0x23)};
    }

    private static byte[] der(int tag, byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int length = 0;
        for (byte[] part : parts) length += part.length;
        out.write(tag);
        if (length > 0xffff) {
            out.write(0x83);
            out.write(length >> 16);
            out.write(length >> 8);
        } else if (length > 0xff) {
            out.write(0x82);
            out.write(length >> 8);
        } else if (length > 0x7f) {
            out.write(0x81);
        }
        out.write(length);
        for (byte[] part : parts) out.write(part, 0, part.length);
        return out.toByteArray();
    }

    private static byte[] time(Object millis) {
        Date date = new Date(((Number) millis).longValue());
        SimpleDateFormat format = new SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        String text = format.format(date);
        int year = Integer.parseInt(text.substring(0, 4));
        boolean brief = year >= 1950 && year < 2050;
        return der(brief ? 0x17 : 0x18, (brief ? text.substring(2) : text).getBytes(StandardCharsets.US_ASCII));
    }

    /** What Android wants to have the public key in.  The key signs it itself, so it proves nothing. */
    private static byte[] certificate(KeyPair pair, KeyParameter[] wanted) throws GeneralSecurityException {
        String kind = pair.getPrivate().getAlgorithm();
        boolean rsa = kind.equals("RSA"), ec = kind.equals("EC");
        byte[] algorithm = rsa ? der(0x30, OID_RSA_SHA256, new byte[] {5, 0})
                : der(0x30, ec ? OID_EC_SHA256 : OID_ED25519);
        byte[] name = (byte[]) one(wanted, KeymasterDefs.KM_TAG_CERTIFICATE_SUBJECT, null);
        if (name == null || name.length == 0) {
            name = der(0x30, der(0x31, der(0x30, new byte[] {6, 3, 0x55, 4, 3},
                    der(0x0c, "Android Keystore Key".getBytes(StandardCharsets.UTF_8)))));
        }
        byte[] serial = (byte[]) one(wanted, KeymasterDefs.KM_TAG_CERTIFICATE_SERIAL, null);
        if (serial == null || serial.length == 0) serial = new byte[] {1};
        byte[] body = der(0x30, der(0xa0, der(2, new byte[] {2})), der(2, new BigInteger(serial).toByteArray()),
                algorithm, name, der(0x30, time(one(wanted, KeymasterDefs.KM_TAG_CERTIFICATE_NOT_BEFORE, 0L)),
                time(one(wanted, KeymasterDefs.KM_TAG_CERTIFICATE_NOT_AFTER, 2461449600000L))),
                name, pair.getPublic().getEncoded());
        byte[] signature = new byte[64];  // a key that cannot sign leaves this empty
        if (rsa || ec || kind.startsWith("Ed")) {
            Signature s = Signature.getInstance(rsa ? "SHA256withRSA" : ec ? "SHA256withECDSA" : "Ed25519", LIBRARY);
            s.initSign(pair.getPrivate());
            s.update(body);
            signature = s.sign();
        }
        return der(0x30, body, algorithm, der(3, new byte[1], signature));
    }

    // ---------------------------------------------------------------- using keys
    /** IKeystoreOperation: one use of a key. */
    private abstract static class Operation {
        private static final int MOST = 0x8000;  // that keystore2 takes at once
        private boolean mOver;
        Runnable after = () -> {};  // when all went well, before the app has the result

        void add(byte[] more) throws GeneralSecurityException {
            throw new GeneralSecurityException("not for this key");
        }

        abstract byte[] more(byte[] input) throws GeneralSecurityException;

        abstract byte[] end(byte[] signature) throws GeneralSecurityException;

        /** Throws if it may not go on now.  It may later. */
        void allowed() {}

        /** It went well, it did not, or the app does not want it any more. */
        void over() {}

        private void ready(byte[]... given) {
            if (mOver) throw error(KeymasterDefs.KM_ERROR_INVALID_OPERATION_HANDLE, "this use of the key is over");
            for (byte[] one : given) if (one != null && one.length > MOST) throw error(TOO_MUCH_DATA, one.length);
            allowed();
        }

        private void close() {
            mOver = true;
            over();
        }

        private ServiceSpecificException failed(Exception e) {
            close();
            return error(e);
        }

        synchronized void updateAad(byte[] input) {
            ready(input);
            try {
                add(input);
            } catch (GeneralSecurityException | RuntimeException e) {
                throw failed(e);
            }
        }

        synchronized byte[] update(byte[] input) {
            ready(input);
            try {
                return more(input);
            } catch (GeneralSecurityException | RuntimeException e) {
                throw failed(e);
            }
        }

        synchronized byte[] finish(byte[] input, byte[] signature) {
            ready(input, signature);
            byte[] result;
            try {
                byte[] first = input == null || input.length == 0 ? null : more(input), last = end(signature);
                if (first == null || first.length == 0) {
                    result = last;
                } else if (last == null || last.length == 0) {
                    result = first;
                } else {
                    result = Arrays.copyOf(first, first.length + last.length);
                    System.arraycopy(last, 0, result, first.length, last.length);
                }
                after.run();
            } catch (GeneralSecurityException | RuntimeException e) {
                throw failed(e);
            }
            close();
            return result;
        }

        synchronized void abort() {
            if (mOver) throw error(KeymasterDefs.KM_ERROR_INVALID_OPERATION_HANDLE, "this use of the key is over");
            close();
        }
    }

    private interface Work {
        byte[] on(byte[] all) throws GeneralSecurityException;
    }

    /** For work that needs all of its input at once. */
    private static Operation atOnce(Work work) {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        return new Operation() {
            @Override byte[] more(byte[] input) {
                all.write(input, 0, input.length);
                return null;
            }

            @Override byte[] end(byte[] signature) throws GeneralSecurityException {
                return work.on(all.toByteArray());
            }
        };
    }

    /** Work that begins only once the person showed who they are, for this very use of the key. */
    private static Operation afterThePerson(Operation work, long use, int kinds) {
        return new Operation() {
            @Override void allowed() {
                if (!Who.allowed(use, kinds)) throw error(KeymasterDefs.KM_ERROR_KEY_USER_NOT_AUTHENTICATED, "the person was not asked");
            }

            @Override void over() {
                Who.used(use);
            }

            @Override void add(byte[] more) throws GeneralSecurityException {
                work.add(more);
            }

            @Override byte[] more(byte[] input) throws GeneralSecurityException {
                return work.more(input);
            }

            @Override byte[] end(byte[] signature) throws GeneralSecurityException {
                return work.end(signature);
            }
        };
    }

    /** What the key demands of the person before it is used.  The number is that of this use, or 0 if nothing is left to show. */
    private static long demanded(KeyParameter[] key, int kinds) {
        List<Object> ids = all(key, KeymasterDefs.KM_TAG_USER_SECURE_ID);
        if (ids.isEmpty()) return 0;
        boolean known = Who.lockId() != 0 && ids.contains(Who.lockId());
        for (long id : Who.bodyIds()) known |= ids.contains(id);
        if (!known) throw error(PERMANENTLY_INVALIDATED, "the lock that it was made for is gone");
        long seconds = ((Number) one(key, KeymasterDefs.KM_TAG_AUTH_TIMEOUT, 0)).longValue();
        if (seconds == 0) return new SecureRandom().nextLong() | 1;
        if (!Who.lately(kinds, seconds)) throw error(KeymasterDefs.KM_ERROR_KEY_USER_NOT_AUTHENTICATED, "the person was not asked lately");
        return 0;
    }

    private CreateOperationResponse operation(Entry e, KeyParameter[] wanted) throws GeneralSecurityException {
        KeyParameter[] key = parameters(e);
        int purpose = number(wanted, KeymasterDefs.KM_TAG_PURPOSE, -1);
        if (!e.hasSecret()) throw error(KeymasterDefs.KM_ERROR_INCOMPATIBLE_PURPOSE, purpose);  // only a certificate
        KeyRules.use(key, wanted);
        int kinds = number(key, KeymasterDefs.KM_TAG_USER_AUTH_TYPE, Who.CODE | Who.BODY);
        long use = demanded(key, kinds);
        int algorithm = number(key, KeymasterDefs.KM_TAG_ALGORITHM, -1);
        List<KeyParameter> tell = new ArrayList<>();
        Operation work;
        if (algorithm == KeymasterDefs.KM_ALGORITHM_AES || algorithm == KeymasterDefs.KM_ALGORITHM_3DES) {
            work = cipher(e, key, wanted, algorithm == KeymasterDefs.KM_ALGORITHM_AES ? "AES" : "DESede",
                    purpose == KeymasterDefs.KM_PURPOSE_ENCRYPT, tell);
        } else if (algorithm == KeymasterDefs.KM_ALGORITHM_HMAC) {
            work = mac(e, key, wanted);
        } else {
            boolean rsa = algorithm == KeymasterDefs.KM_ALGORITHM_RSA;
            int curve = number(key, KeymasterDefs.KM_TAG_EC_CURVE, 1);
            boolean agree = purpose == KeymasterDefs.KM_PURPOSE_AGREE_KEY;
            PrivateKey secret = KeyFactory.getInstance(rsa ? "RSA" : curve != 4 ? "EC" : agree ? "XDH" : "Ed25519", LIBRARY)
                    .generatePrivate(new PKCS8EncodedKeySpec(secret(e)));
            if (agree) {
                work = atOnce(other -> {
                    KeyAgreement a = KeyAgreement.getInstance(curve == 4 ? "XDH" : "ECDH", LIBRARY);
                    a.init(secret);
                    a.doPhase(KeyFactory.getInstance(curve == 4 ? "XDH" : "EC", LIBRARY)
                            .generatePublic(new X509EncodedKeySpec(other)), true);
                    return a.generateSecret();
                });
            } else if (purpose == KeymasterDefs.KM_PURPOSE_DECRYPT) {
                work = decrypt(secret, wanted);
            } else if (purpose == KeymasterDefs.KM_PURPOSE_SIGN) {
                work = sign(secret, rsa, curve, wanted);
            } else {
                throw error(KeymasterDefs.KM_ERROR_UNSUPPORTED_PURPOSE, purpose);
            }
        }
        CreateOperationResponse r = new CreateOperationResponse();
        Operation whole = use == 0 ? work : afterThePerson(work, use, kinds);
        if (!all(key, KeymasterDefs.KM_TAG_USAGE_COUNT_LIMIT).isEmpty()) whole.after = () -> used(e);
        r.iOperation = Services.make(IKeystoreOperation.class, whole);
        if (use != 0) {
            r.operationChallenge = new OperationChallenge();
            r.operationChallenge.challenge = use;
        }
        r.parameters = new KeyParameters();
        r.parameters.keyParameter = tell.toArray(new KeyParameter[0]);
        return r;
    }

    /** One use less is left, before the app has what came out of it.  The last one takes the key away. */
    private synchronized void used(Entry e) {
        long id = e.about.key.nspace;
        if (mEntries.get(id) != e) throw error(KeymasterDefs.KM_ERROR_INVALID_KEY_BLOB, "another use was the last one");
        int left = number(parameters(e), KeymasterDefs.KM_TAG_USAGE_COUNT_LIMIT, 0) - 1;
        if (left <= 0) {
            remove(id);
            return;
        }
        Authorization[] now = e.about.authorizations.clone();  // (the app may still look at what it was told)
        for (int i = 0; i < now.length; i++) {
            if (now[i].keyParameter.tag != KeymasterDefs.KM_TAG_USAGE_COUNT_LIMIT) continue;
            now[i] = new Authorization();
            now[i].securityLevel = e.about.authorizations[i].securityLevel;
            now[i].keyParameter = parameter(KeymasterDefs.KM_TAG_USAGE_COUNT_LIMIT, KeyParameterValue.integer(left));
        }
        e.about.authorizations = now;
        save(id, e);
    }

    private Operation cipher(Entry e, KeyParameter[] key, KeyParameter[] wanted, String name, boolean encrypt,
            List<KeyParameter> tell) throws GeneralSecurityException {
        int mode = number(wanted, KeymasterDefs.KM_TAG_BLOCK_MODE, -1);
        boolean gcm = mode == KeymasterDefs.KM_MODE_GCM;
        String way = gcm ? "GCM" : mode == KeymasterDefs.KM_MODE_CBC ? "CBC"
                : mode == KeymasterDefs.KM_MODE_CTR ? "CTR" : "ECB";
        boolean padded = number(wanted, KeymasterDefs.KM_TAG_PADDING, KeymasterDefs.KM_PAD_NONE)
                == KeymasterDefs.KM_PAD_PKCS7;
        byte[] nonce = (byte[]) one(wanted, KeymasterDefs.KM_TAG_NONCE, null);
        if (nonce == null && !way.equals("ECB")) {
            if (!encrypt) throw error(KeymasterDefs.KM_ERROR_MISSING_NONCE, way);
            nonce = new byte[gcm ? 12 : name.equals("AES") ? 16 : 8];
            new SecureRandom().nextBytes(nonce);
        }
        if (nonce != null && encrypt) {
            tell.add(parameter(KeymasterDefs.KM_TAG_NONCE, KeyParameterValue.blob(nonce)));
        }
        AlgorithmParameterSpec with = nonce == null || way.equals("ECB") ? null : gcm
                ? new GCMParameterSpec(number(wanted, KeymasterDefs.KM_TAG_MAC_LENGTH, 128), nonce)
                : new IvParameterSpec(nonce);
        Cipher c = Cipher.getInstance(name + "/" + way + (padded ? "/PKCS5Padding" : "/NoPadding"), LIBRARY);
        c.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(secret(e), name), with);
        return new Operation() {
            @Override void add(byte[] more) {
                c.updateAAD(more);
            }

            @Override byte[] more(byte[] input) {
                return c.update(input);
            }

            @Override byte[] end(byte[] signature) throws GeneralSecurityException {
                return c.doFinal();
            }
        };
    }

    private Operation mac(Entry e, KeyParameter[] key, KeyParameter[] wanted) throws GeneralSecurityException {
        int digest = number(wanted, KeymasterDefs.KM_TAG_DIGEST, number(key, KeymasterDefs.KM_TAG_DIGEST, -1));
        String name = "Hmac" + digest(digest);
        Mac mac = Mac.getInstance(name, LIBRARY);
        mac.init(new SecretKeySpec(secret(e), name));
        int length = number(wanted, KeymasterDefs.KM_TAG_MAC_LENGTH, mac.getMacLength() * 8) / 8;
        return new Operation() {
            @Override byte[] more(byte[] input) {
                mac.update(input);
                return null;
            }

            @Override byte[] end(byte[] signature) {
                byte[] result = Arrays.copyOf(mac.doFinal(), length);
                if (signature == null) return result;
                if (MessageDigest.isEqual(result, signature)) return null;
                throw error(KeymasterDefs.KM_ERROR_VERIFICATION_FAILED, "another signature");
            }
        };
    }

    private static Operation decrypt(PrivateKey secret, KeyParameter[] wanted) throws GeneralSecurityException {
        int padding = number(wanted, KeymasterDefs.KM_TAG_PADDING, KeymasterDefs.KM_PAD_NONE);
        Cipher c;
        if (padding == KeymasterDefs.KM_PAD_RSA_OAEP) {
            String main = dashed(digest(number(wanted, KeymasterDefs.KM_TAG_DIGEST, KeymasterDefs.KM_DIGEST_SHA1)));
            String mask = dashed(digest(number(wanted, KeymasterDefs.KM_TAG_RSA_OAEP_MGF_DIGEST,
                    KeymasterDefs.KM_DIGEST_SHA1)));
            c = Cipher.getInstance("RSA/ECB/OAEPPadding", LIBRARY);
            c.init(Cipher.DECRYPT_MODE, secret,
                    new OAEPParameterSpec(main, "MGF1", new MGF1ParameterSpec(mask), PSource.PSpecified.DEFAULT));
        } else {
            c = Cipher.getInstance(padding == KeymasterDefs.KM_PAD_RSA_PKCS1_1_5_ENCRYPT ? "RSA/ECB/PKCS1Padding"
                    : "RSA/ECB/NoPadding", LIBRARY);
            c.init(Cipher.DECRYPT_MODE, secret);
        }
        return atOnce(c::doFinal);
    }

    private static Operation sign(PrivateKey secret, boolean rsa, int curve, KeyParameter[] wanted)
            throws GeneralSecurityException {
        String digest = digest(number(wanted, KeymasterDefs.KM_TAG_DIGEST, KeymasterDefs.KM_DIGEST_NONE));
        int padding = number(wanted, KeymasterDefs.KM_TAG_PADDING, KeymasterDefs.KM_PAD_NONE);
        if (rsa && padding == KeymasterDefs.KM_PAD_NONE) {
            Cipher c = Cipher.getInstance("RSA/ECB/NoPadding", LIBRARY);
            c.init(Cipher.ENCRYPT_MODE, secret);
            return atOnce(c::doFinal);
        }
        boolean pss = rsa && padding == KeymasterDefs.KM_PAD_RSA_PSS;
        Signature s = Signature.getInstance(!rsa && curve == 4 ? "Ed25519"
                : digest + "with" + (rsa ? pss ? "RSA/PSS" : "RSA" : "ECDSA"), LIBRARY);
        s.initSign(secret);
        if (pss) {
            s.setParameter(new PSSParameterSpec(dashed(digest), "MGF1", new MGF1ParameterSpec(dashed(digest)),
                    MessageDigest.getInstance(dashed(digest)).getDigestLength(), 1));
        }
        return new Operation() {
            @Override byte[] more(byte[] input) throws GeneralSecurityException {
                s.update(input);
                return null;
            }

            @Override byte[] end(byte[] signature) throws GeneralSecurityException {
                return s.sign();
            }
        };
    }
}
