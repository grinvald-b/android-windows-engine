// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;

/**
 * Every kind of key that apps make, in use: what the key of the phone signed or closed, a key outside of it understands, and
 * the other way round.  So a mistake that is the same on both sides is seen, too.
 */
final class Kinds {
    private static final byte[] TEXT = "a text that is a little longer than one block of any cipher".getBytes();
    private static final StringBuilder sWrong = new StringBuilder();
    private static int sGood;

    private interface Attempt { void run() throws Exception; }

    private static void must(boolean yes, String otherwise) {
        if (!yes) throw new AssertionError(otherwise);
    }

    private static void one(String name, Attempt what) {
        try {
            what.run();
            sGood++;
        } catch (Throwable e) {
            sWrong.append(name).append(": ").append(e).append(e.getCause() == null ? "" : " <- " + e.getCause()).append("; ");
        }
    }

    private static KeyGenParameterSpec.Builder spec(int purposes) {
        return new KeyGenParameterSpec.Builder("kind", purposes);
    }

    private static KeyPair pair(String kind, KeyGenParameterSpec.Builder how) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance(kind, "AndroidKeyStore");
        g.initialize(how.build());
        return g.generateKeyPair();
    }

    /** The key as anyone else has it who only got its bytes. */
    private static PublicKey sent(PublicKey key, String kind) throws Exception {
        return KeyFactory.getInstance(kind).generatePublic(new X509EncodedKeySpec(key.getEncoded()));
    }

    private static void signs(PrivateKey own, PublicKey sent, String name, AlgorithmParameterSpec how) throws Exception {
        Signature s = Signature.getInstance(name);
        s.initSign(own);
        // (A key of the phone takes no parameters for PSS, there and here: it signs with the usual ones, which are these.)
        s.update(TEXT);
        byte[] signed = s.sign();
        for (int spoil = 0; spoil < 2; spoil++) {
            Signature v = Signature.getInstance(name);
            v.initVerify(sent);
            if (how != null) v.setParameter(how);
            byte[] text = TEXT.clone();
            text[3] ^= spoil;
            v.update(text);
            must(v.verify(signed) == (spoil == 0), spoil == 0 ? "not its signature" : "a signature of another text is good");
        }
    }

    private static void rsa(int size) {
        one("RSA " + size, () -> {
            KeyPair pair = pair("RSA", spec(KeyProperties.PURPOSE_SIGN).setDigests("SHA-256", "SHA-512").setSignaturePaddings("PKCS1", "PSS")
                    .setAlgorithmParameterSpec(new RSAKeyGenParameterSpec(size, RSAKeyGenParameterSpec.F4)));
            PublicKey sent = sent(pair.getPublic(), "RSA");
            must(((java.security.interfaces.RSAPublicKey) sent).getModulus().bitLength() == size, "another size");
            signs(pair.getPrivate(), sent, "SHA256withRSA", null);
            signs(pair.getPrivate(), sent, "SHA512withRSA", null);
            signs(pair.getPrivate(), sent, "SHA256withRSA/PSS", new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1));
        });
        one("RSA " + size + " OAEP", () -> {
            KeyPair pair = pair("RSA", spec(KeyProperties.PURPOSE_DECRYPT).setDigests("SHA-256", "SHA-1").setEncryptionPaddings("OAEPPadding", "PKCS1Padding")
                    .setKeySize(size));
            PublicKey sent = sent(pair.getPublic(), "RSA");
            AlgorithmParameterSpec how = new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT);
            for (String name : new String[] {"RSA/ECB/OAEPWithSHA-256AndMGF1Padding", "RSA/ECB/PKCS1Padding"}) {
                Cipher c = Cipher.getInstance(name);
                if (name.contains("OAEP")) c.init(Cipher.ENCRYPT_MODE, sent, how); else c.init(Cipher.ENCRYPT_MODE, sent);
                byte[] closed = c.doFinal(TEXT);
                c = Cipher.getInstance(name);
                if (name.contains("OAEP")) c.init(Cipher.DECRYPT_MODE, pair.getPrivate(), how); else c.init(Cipher.DECRYPT_MODE, pair.getPrivate());
                must(Arrays.equals(c.doFinal(closed), TEXT), name);
            }
        });
    }

    private static void curve(String curve, String digest) {
        one("ECDSA " + curve, () -> {
            KeyPair pair = pair("EC", spec(KeyProperties.PURPOSE_SIGN).setDigests(digest).setAlgorithmParameterSpec(new ECGenParameterSpec(curve)));
            signs(pair.getPrivate(), sent(pair.getPublic(), "EC"), digest.replace("-", "") + "withECDSA", null);
        });
        one("ECDH " + curve, () -> {
            KeyPair pair = pair("EC", spec(KeyProperties.PURPOSE_AGREE_KEY).setAlgorithmParameterSpec(new ECGenParameterSpec(curve)));
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec(curve));
            agree("ECDH", pair, sent(pair.getPublic(), "EC"), g.generateKeyPair());
        });
    }

    private static void agree(String way, KeyPair own, PublicKey sent, KeyPair other) throws Exception {
        KeyAgreement a = KeyAgreement.getInstance(way, "AndroidKeyStore");
        a.init(own.getPrivate());
        a.doPhase(other.getPublic(), true);
        KeyAgreement b = KeyAgreement.getInstance(way);
        b.init(other.getPrivate());
        b.doPhase(sent, true);
        byte[] secret = a.generateSecret();
        must(secret.length >= 32 && Arrays.equals(secret, b.generateSecret()), "two sides, two secrets");
    }

    private static void cipher(String kind, int size, String mode, String padding) {
        one(kind + " " + size + " " + mode, () -> {
            KeyGenerator g = KeyGenerator.getInstance(kind, "AndroidKeyStore");
            g.init(spec(KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT).setKeySize(size).setBlockModes(mode).setEncryptionPaddings(padding)
                    .setRandomizedEncryptionRequired(!mode.equals("ECB")).build());
            SecretKey key = g.generateKey();
            Cipher c = Cipher.getInstance(kind + "/" + mode + "/" + padding);
            c.init(Cipher.ENCRYPT_MODE, key);
            byte[] closed = c.doFinal(TEXT), iv = c.getIV();
            must(!Arrays.equals(Arrays.copyOf(closed, 16), Arrays.copyOf(TEXT, 16)), "it is not closed");
            AlgorithmParameterSpec how = mode.equals("ECB") ? null : mode.equals("GCM") ? new javax.crypto.spec.GCMParameterSpec(128, iv) : new IvParameterSpec(iv);
            c = Cipher.getInstance(kind + "/" + mode + "/" + padding);
            c.init(Cipher.DECRYPT_MODE, key, how);
            // (In parts, as apps read files.)
            java.io.ByteArrayOutputStream open = new java.io.ByteArrayOutputStream();
            for (int i = 0; i < closed.length; i += 7) {
                byte[] part = c.update(closed, i, Math.min(7, closed.length - i));
                if (part != null) open.write(part);
            }
            open.write(c.doFinal());
            must(Arrays.equals(open.toByteArray(), TEXT), "another text");
        });
    }

    static String check() throws Exception {
        for (int size : new int[] {2048, 3072, 4096}) rsa(size);
        curve("secp256r1", "SHA-256");
        curve("secp384r1", "SHA-384");
        curve("secp521r1", "SHA-512");
        one("Ed25519", () -> {
            KeyPair pair = pair("EC", spec(KeyProperties.PURPOSE_SIGN).setDigests("NONE").setAlgorithmParameterSpec(new ECGenParameterSpec("ed25519")));
            signs(pair.getPrivate(), sent(pair.getPublic(), "Ed25519"), "Ed25519", null);
        });
        one("X25519", () -> {
            KeyPair pair = pair("XDH", spec(KeyProperties.PURPOSE_AGREE_KEY).setAlgorithmParameterSpec(new ECGenParameterSpec("x25519")));
            agree("XDH", pair, sent(pair.getPublic(), "XDH"), KeyPairGenerator.getInstance("XDH").generateKeyPair());
        });
        for (int size : new int[] {128, 256}) {
            cipher("AES", size, "GCM", "NoPadding");
            cipher("AES", size, "CBC", "PKCS7Padding");
            cipher("AES", size, "CTR", "NoPadding");
            cipher("AES", size, "ECB", "PKCS7Padding");
        }
        for (String name : new String[] {"HmacSHA1", "HmacSHA256", "HmacSHA512"}) {
            one(name, () -> {
                byte[] known = "a key that both sides have, of 40 bytes.".getBytes();
                KeyStore store = KeyStore.getInstance("AndroidKeyStore");
                store.load(null);
                store.setEntry("kind", new KeyStore.SecretKeyEntry(new javax.crypto.spec.SecretKeySpec(known, name)),
                        new android.security.keystore.KeyProtection.Builder(KeyProperties.PURPOSE_SIGN).build());
                Mac a = Mac.getInstance(name), b = Mac.getInstance(name);
                a.init(store.getKey("kind", null));
                b.init(new javax.crypto.spec.SecretKeySpec(known, name));
                must(Arrays.equals(a.doFinal(TEXT), b.doFinal(TEXT)), "another sum");
            });
        }
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        store.deleteEntry("kind");
        must(sWrong.length() == 0, sGood + " are good, but " + sWrong);
        return sGood + " kinds";
    }
}
