// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyInfo;
import android.security.keystore.KeyProperties;
import android.security.keystore.StrongBoxUnavailableException;

import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.MGF1ParameterSpec;
import java.util.Arrays;
import java.util.Date;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;

/** What a key was not made for, it does not do. */
final class Limits {
    private static final int BOTH = KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT;

    private interface Try {
        void run() throws Exception;
    }

    private static void must(boolean yes, String otherwise) {
        if (!yes) throw new AssertionError(otherwise);
    }

    private static final java.util.List<String> sWrong = new java.util.ArrayList<>();  // (all of them are told, and not only the first)
    private static int sRefused;

    @SafeVarargs
    private static void refused(String what, Try use, Class<? extends Exception>... with) {
        try {
            use.run();
        } catch (Exception e) {
            for (Class<?> one : with) {
                if (!one.isInstance(e)) continue;
                sRefused++;
                return;
            }
            sWrong.add(what + ": " + e);
            return;
        }
        sWrong.add(what + " was allowed");
    }

    private static KeyGenParameterSpec.Builder spec(String name, int purposes) {
        return new KeyGenParameterSpec.Builder("limits " + name, purposes);
    }

    private static SecretKey secret(String algorithm, KeyGenParameterSpec.Builder spec) throws Exception {
        KeyGenerator g = KeyGenerator.getInstance(algorithm, "AndroidKeyStore");
        g.init(spec.build());
        return g.generateKey();
    }

    private static KeyPair pair(String algorithm, KeyGenParameterSpec.Builder spec) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance(algorithm, "AndroidKeyStore");
        g.initialize(spec.build());
        return g.generateKeyPair();
    }

    private static Cipher begin(String how, int mode, java.security.Key key, java.security.spec.AlgorithmParameterSpec... with) throws Exception {
        Cipher c = Cipher.getInstance(how);
        if (with.length == 0) c.init(mode, key);
        else c.init(mode, key, with[0]);
        return c;
    }

    static String check() throws Exception {
        sWrong.clear();
        sRefused = 0;
        try {
            all();
        } catch (Exception | AssertionError e) {
            if (sWrong.isEmpty()) throw e;
            throw new AssertionError(sWrong + ", and then " + e, e);
        }
        must(sWrong.isEmpty(), String.valueOf(sWrong));
        return sRefused + " uses refused";
    }

    private static void all() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        int before = store.size();

        // RSA: paddings and digests.
        KeyPair oaep = pair("RSA", spec("oaep", KeyProperties.PURPOSE_DECRYPT).setDigests("SHA-256")
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP));
        OAEPParameterSpec with = new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT);
        byte[] closed = begin("RSA/ECB/OAEPPadding", Cipher.ENCRYPT_MODE, oaep.getPublic(), with).doFinal(new byte[20]);
        must(Arrays.equals(begin("RSA/ECB/OAEPPadding", Cipher.DECRYPT_MODE, oaep.getPrivate(), with).doFinal(closed), new byte[20]), "OAEP");
        refused("PKCS1 of a key for OAEP", () -> begin("RSA/ECB/PKCS1Padding", Cipher.DECRYPT_MODE, oaep.getPrivate()), InvalidKeyException.class);
        refused("no padding at all", () -> begin("RSA/ECB/NoPadding", Cipher.DECRYPT_MODE, oaep.getPrivate()), InvalidKeyException.class);
        refused("OAEP with another digest", () -> begin("RSA/ECB/OAEPPadding", Cipher.DECRYPT_MODE, oaep.getPrivate(),
                new OAEPParameterSpec("SHA-512", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)), InvalidKeyException.class);
        refused("signing with a key to decrypt", () -> sign("SHA256withRSA", oaep.getPrivate()), InvalidKeyException.class);
        KeyPair rsa = pair("RSA", spec("rsa", KeyProperties.PURPOSE_SIGN).setDigests("SHA-256").setSignaturePaddings("PKCS1"));
        sign("SHA256withRSA", rsa.getPrivate());
        refused("another digest of RSA", () -> sign("SHA512withRSA", rsa.getPrivate()), InvalidKeyException.class);
        refused("another padding of RSA", () -> sign("SHA256withRSA/PSS", rsa.getPrivate()), InvalidKeyException.class);
        KeyPair ec = pair("EC", spec("ec", KeyProperties.PURPOSE_SIGN).setDigests("SHA-256"));
        sign("SHA256withECDSA", ec.getPrivate());
        refused("another digest of EC", () -> sign("SHA512withECDSA", ec.getPrivate()), InvalidKeyException.class);
        refused("no digest of EC", () -> sign("NONEwithECDSA", ec.getPrivate()), InvalidKeyException.class);

        // AES: modes, paddings, nonces, and how much of the sum is left.
        SecretKey gcm = secret("AES", spec("gcm", BOTH).setBlockModes("GCM").setEncryptionPaddings("NoPadding"));
        Cipher c = begin("AES/GCM/NoPadding", Cipher.ENCRYPT_MODE, gcm);
        byte[] nonce = c.getIV(), sealed = c.doFinal(new byte[70_000]);  // (more than goes at once)
        must(begin("AES/GCM/NoPadding", Cipher.DECRYPT_MODE, gcm, new GCMParameterSpec(128, nonce)).doFinal(sealed).length == 70_000, "GCM");
        refused("another mode", () -> begin("AES/CBC/NoPadding", Cipher.ENCRYPT_MODE, gcm), InvalidKeyException.class);
        refused("an own nonce", () -> begin("AES/GCM/NoPadding", Cipher.ENCRYPT_MODE, gcm, new GCMParameterSpec(128, new byte[12])),
                InvalidAlgorithmParameterException.class, InvalidKeyException.class);
        // (Android makes such keys for sums of 96 bits and more: AndroidKeyStoreAuthenticatedAESCipherSpi.)
        begin("AES/GCM/NoPadding", Cipher.DECRYPT_MODE, gcm, new GCMParameterSpec(96, nonce));
        refused("a short sum", () -> begin("AES/GCM/NoPadding", Cipher.DECRYPT_MODE, gcm, new GCMParameterSpec(88, nonce)),
                InvalidAlgorithmParameterException.class);
        SecretKey cbc = secret("AES", spec("cbc", KeyProperties.PURPOSE_ENCRYPT).setBlockModes("CBC").setEncryptionPaddings("PKCS7Padding"));
        byte[] first = begin("AES/CBC/PKCS7Padding", Cipher.ENCRYPT_MODE, cbc).getIV();
        refused("another padding", () -> begin("AES/CBC/NoPadding", Cipher.ENCRYPT_MODE, cbc), InvalidKeyException.class);
        refused("decrypting with a key to encrypt", () -> begin("AES/CBC/PKCS7Padding", Cipher.DECRYPT_MODE, cbc, new IvParameterSpec(first)),
                InvalidKeyException.class);
        SecretKey mac = secret("HmacSHA256", spec("mac", KeyProperties.PURPOSE_SIGN));
        refused("another digest of a mac", () -> Mac.getInstance("HmacSHA512").init(mac), InvalidKeyException.class);

        // Days.
        long day = 24 * 3600_000L, now = System.currentTimeMillis();
        SecretKey later = secret("AES", spec("later", BOTH).setBlockModes("GCM").setEncryptionPaddings("NoPadding").setKeyValidityStart(new Date(now + day)));
        refused("a key of tomorrow", () -> begin("AES/GCM/NoPadding", Cipher.ENCRYPT_MODE, later), InvalidKeyException.class);
        SecretKey ended = secret("AES", spec("ended", BOTH).setBlockModes("GCM").setEncryptionPaddings("NoPadding")
                .setKeyValidityForOriginationEnd(new Date(now - day)));
        refused("a key of yesterday", () -> begin("AES/GCM/NoPadding", Cipher.ENCRYPT_MODE, ended), InvalidKeyException.class);

        // A number of uses.  One that does not succeed is none.
        SecretKey twice = secret("AES", spec("twice", BOTH).setBlockModes("GCM").setEncryptionPaddings("NoPadding").setMaxUsageCount(2));
        SecretKeyFactory about = SecretKeyFactory.getInstance("AES", "AndroidKeyStore");
        must(((KeyInfo) about.getKeySpec(twice, KeyInfo.class)).getRemainingUsageCount() == 2, "2 uses are left");
        c = begin("AES/GCM/NoPadding", Cipher.ENCRYPT_MODE, twice);
        byte[] its = c.getIV();
        sealed = c.doFinal(new byte[9]);
        byte[] spoiled = sealed.clone();
        spoiled[3] ^= 1;
        refused("spoiled bytes", () -> begin("AES/GCM/NoPadding", Cipher.DECRYPT_MODE, twice, new GCMParameterSpec(128, its)).doFinal(spoiled),
                javax.crypto.AEADBadTagException.class);
        SecretKey again = (SecretKey) store.getKey("limits twice", null);
        int left = ((KeyInfo) about.getKeySpec(again, KeyInfo.class)).getRemainingUsageCount();
        must(left == 1, "1 use is left, not " + left);
        must(begin("AES/GCM/NoPadding", Cipher.DECRYPT_MODE, again, new GCMParameterSpec(128, its)).doFinal(sealed).length == 9, "the second use");
        refused("a third use", () -> begin("AES/GCM/NoPadding", Cipher.ENCRYPT_MODE, again).doFinal(new byte[9]), InvalidKeyException.class);
        must(!store.containsAlias("limits twice"), "a key that was used up is still there");
        KeyPair once = pair("EC", spec("once", KeyProperties.PURPOSE_SIGN).setDigests("SHA-256").setMaxUsageCount(1));
        Signature a = signer("SHA256withECDSA", once.getPrivate()), b = signer("SHA256withECDSA", once.getPrivate());  // both begin in time
        a.sign();
        refused("the second of two that began together", b::sign, java.security.SignatureException.class);

        // What there is none of.
        refused("a chip for keys", () -> secret("AES", spec("chip", BOTH).setBlockModes("GCM").setEncryptionPaddings("NoPadding").setIsStrongBoxBacked(true)),
                StrongBoxUnavailableException.class);
        for (String name : java.util.Collections.list(store.aliases())) if (name.startsWith("limits ")) store.deleteEntry(name);
        must(store.size() == before, "keys are left: " + java.util.Collections.list(store.aliases()));
    }

    private static Signature signer(String how, PrivateKey key) throws Exception {
        Signature s = Signature.getInstance(how);
        s.initSign(key);
        s.update(new byte[32]);
        return s;
    }

    private static void sign(String how, PrivateKey key) throws Exception {
        signer(how, key).sign();
    }
}
