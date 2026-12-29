// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.security.keystore.KeyProtection;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.UnrecoverableKeyException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Keys that are used again after the app was closed, whatever happened to it.  tests/keys.ps1 does that to it. */
final class Kept {
    /** tests/keys.ps1 looks for these 32 bytes in the files. */
    private static final String KNOWN = "these 32 bytes are in no file!!!";
    private static final String[] NAMES = {"known", "ec", "rsa", "mac"};

    private static void must(boolean yes, String otherwise) {
        if (!yes) throw new AssertionError(otherwise);
    }

    private static KeyStore store() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }

    private static byte[] encrypt(SecretKey key, byte[] what) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        byte[] closed = c.doFinal(what), all = Arrays.copyOf(c.getIV(), 12 + closed.length);
        System.arraycopy(closed, 0, all, 12, closed.length);
        return all;
    }

    private static byte[] decrypt(SecretKey key, byte[] all) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, all, 0, 12));
        return c.doFinal(all, 12, all.length - 12);
    }

    private static KeyGenParameterSpec aes(String name) {
        return new KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setKeySize(256).build();
    }

    static String make(Activity app) throws Exception {
        KeyStore store = store();
        for (String name : Collections.list(store.aliases())) store.deleteEntry(name);
        store.setEntry("known", new KeyStore.SecretKeyEntry(new SecretKeySpec(KNOWN.getBytes("UTF-8"), "AES")),
                new KeyProtection.Builder(KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());
        for (String kind : new String[] {"EC", "RSA"}) {
            KeyPairGenerator g = KeyPairGenerator.getInstance(kind, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(kind.toLowerCase(java.util.Locale.ROOT), KeyProperties.PURPOSE_SIGN)
                    .setDigests("SHA-256").setSignaturePaddings("PKCS1").build());
            g.generateKeyPair();
        }
        KeyGenerator m = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore");
        m.init(new KeyGenParameterSpec.Builder("mac", KeyProperties.PURPOSE_SIGN).build());
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(m.generateKey());
        Files.write(new File(app.getFilesDir(), "mac").toPath(), mac.doFinal(new byte[9]));
        Files.write(new File(app.getFilesDir(), "sealed").toPath(), encrypt((SecretKey) store.getKey("known", null), "סוד".getBytes("UTF-8")));
        new File(app.getFilesDir(), "many").delete();
        return there(app);
    }

    private static void others(Activity app, KeyStore store) throws Exception {
        for (String kind : new String[] {"ec", "rsa"}) {
            Signature s = Signature.getInstance("SHA256with" + (kind.equals("ec") ? "ECDSA" : "RSA"));
            s.initSign((PrivateKey) store.getKey(kind, null));
            s.update(new byte[5]);
            byte[] signed = s.sign();
            s.initVerify(store.getCertificate(kind).getPublicKey());
            s.update(new byte[5]);
            must(s.verify(signed), "not its signature: " + kind);
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(store.getKey("mac", null));
        must(Arrays.equals(mac.doFinal(new byte[9]), Files.readAllBytes(new File(app.getFilesDir(), "mac").toPath())), "another mac");
    }

    static String there(Activity app) throws Exception {
        KeyStore store = store();
        byte[] sealed = Files.readAllBytes(new File(app.getFilesDir(), "sealed").toPath());
        must(new String(decrypt((SecretKey) store.getKey("known", null), sealed), "UTF-8").equals("סוד"), "another secret");
        // (What the key is, is known; so this shows that it is that one.)
        must(new String(decrypt(new SecretKeySpec(KNOWN.getBytes("UTF-8"), "AES"), sealed), "UTF-8").equals("סוד"), "another key");
        others(app, store);
        must(Collections.list(store.aliases()).containsAll(Arrays.asList(NAMES)), "aliases " + Collections.list(store.aliases()));
        return "4 keys work";
    }

    /** The file of "known" is not whole.  That is an error of this key, and none of the others. */
    static String damaged(Activity app) throws Exception {
        KeyStore store = store();
        for (int i = 0; i < 2; i++) {
            try {
                must(store.getKey("known", null) != null, "a damaged key looks as if there never was one");
                throw new AssertionError("a damaged key was read");
            } catch (UnrecoverableKeyException e) {
                // as it should be, and also when it is asked again
            }
        }
        others(app, store);
        KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        g.init(aes("known"));
        g.generateKey();
        SecretKey now = (SecretKey) store.getKey("known", null);
        must(decrypt(now, encrypt(now, new byte[7])).length == 7, "the new key");
        return "an error, 3 others work, and a new one in its place";
    }

    /** Makes keys until the process is ended.  All that were ready before that must be there the next time. */
    static String many(Activity app) throws Exception {
        KeyStore store = store();
        File list = new File(app.getFilesDir(), "many");
        List<String> before = list.exists() ? Files.readAllLines(list.toPath()) : Collections.emptyList();
        for (String name : before) {
            SecretKey key = (SecretKey) store.getKey(name, null);
            must(key != null, name + " is not there, of " + before.size());
            must(decrypt(key, encrypt(key, new byte[7])).length == 7, name);
        }
        say("MANY " + before.size() + " are there");
        KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        try (FileOutputStream out = new FileOutputStream(list, true)) {
            long end = SystemClock.uptimeMillis() + 20_000;
            for (int i = 0; SystemClock.uptimeMillis() < end; i++) {
                String name = "many " + before.size() + " " + i;
                g.init(aes(name));
                g.generateKey();
                out.write((name + "\n").getBytes());
                // (The keys of one start are changed again and again, so that files go away as well.)
                g.init(aes("changes"));
                g.generateKey();
                if (i == 0) say("MANY begins");
            }
        }
        return "nobody ended it";
    }

    private static void say(String words) {
        System.out.println(words);
        System.out.flush();
    }
}
