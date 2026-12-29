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
        long began = SystemClock.uptimeMillis();
        for (String name : before) {
            SecretKey key = (SecretKey) store.getKey(name, null);
            must(key != null, name + " is not there, of " + before.size());
            must(decrypt(key, encrypt(key, new byte[7])).length == 7, name);
        }
        say("MANY " + before.size() + " are there, " + (SystemClock.uptimeMillis() - began) + " ms");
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

    // ---- Two processes of the app: neither knows something else of the keys than the other.
    /** In the process of Far.java. */
    static int far(String what, String name, int times) {
        try {
            KeyStore store = store();
            switch (what) {
                case "uses": return uses(name, times);
                case "there": return store.getKey(name, null) != null ? 1 : 0;
                case "makes":
                    KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
                    for (int i = 0; i < times; i++) {
                        g.init(aes(name));
                        g.generateKey();
                    }
                    return times;
                default: throw new IllegalArgumentException(what);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** How many of so many uses succeed. */
    private static int uses(String name, int times) throws Exception {
        KeyStore store = store();
        int good = 0;
        for (int i = 0; i < times; i++) {
            SecretKey key = (SecretKey) store.getKey(name, null);
            if (key == null) continue;
            try {
                encrypt(key, new byte[7]);
                good++;
            } catch (java.security.GeneralSecurityException | IllegalStateException e) {
                // it was used up
            }
        }
        return good;
    }

    private interface Other {
        int ask(String what, String name, int times) throws Exception;
    }

    private interface With {
        String run(Other other) throws Exception;
    }

    private static String with(Activity app, With what) throws Exception {
        java.util.concurrent.LinkedBlockingQueue<android.os.IBinder> found = new java.util.concurrent.LinkedBlockingQueue<>();
        android.content.ServiceConnection link = new android.content.ServiceConnection() {
            @Override public void onServiceConnected(android.content.ComponentName name, android.os.IBinder service) {
                found.add(service);
            }

            @Override public void onServiceDisconnected(android.content.ComponentName name) {}
        };
        must(app.bindService(new android.content.Intent(app, Far.class), link, Activity.BIND_AUTO_CREATE), "no other process");
        try {
            android.os.IBinder far = found.poll(60, java.util.concurrent.TimeUnit.SECONDS);
            must(far != null, "the other process did not come");
            return what.run((verb, name, times) -> {
                android.os.Parcel in = android.os.Parcel.obtain(), out = android.os.Parcel.obtain();
                in.writeString(verb);
                in.writeString(name);
                in.writeInt(times);
                must(far.transact(Far.KEY, in, out, 0), "no answer");
                out.readException();
                return out.readInt();
            });
        } finally {
            app.unbindService(link);
        }
    }

    static String both(Activity app) throws Exception {
        return with(app, other -> {
            KeyStore store = store();
            store.deleteEntry("of both");
            must(other.ask("there", "of both", 1) == 0, "it was deleted here, and is there");
            other.ask("makes", "of both", 1);
            must(store.containsAlias("of both") && store.getKey("of both", null) != null, "it was made there, and is not here");
            // While one makes it anew again and again, it is always there for the other.
            java.util.concurrent.FutureTask<Integer> makes = new java.util.concurrent.FutureTask<>(() -> other.ask("makes", "of both", 3000));
            new Thread(makes).start();
            int seen = 0;
            do {
                must(store.getKey("of both", null) != null, "it was not there, after " + seen);
                seen++;
            } while (!makes.isDone());
            must(makes.get() == 3000, "not all were made");
            must(Collections.frequency(Collections.list(store.aliases()), "of both") == 1, "aliases " + Collections.list(store.aliases()));
            store.deleteEntry("of both");
            must(other.ask("there", "of both", 1) == 0, "it was deleted here, and is there again");
            return "seen " + seen + " times while it changed";
        });
    }

    /** A key for five uses, of which one is before the app is ended. */
    static String counted() throws Exception {
        KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder("counted", KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setMaxUsageCount(5).build());
        g.generateKey();
        must(uses("counted", 1) == 1, "the first use");
        return "1 of 5";
    }

    /** Four threads in two processes want eight uses each, and together they have the four that are left. */
    static String countedAgain(Activity app) throws Exception {
        return with(app, other -> {
            List<java.util.concurrent.FutureTask<Integer>> all = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                boolean far = i % 2 == 0;
                all.add(new java.util.concurrent.FutureTask<>(() -> far ? other.ask("uses", "counted", 8) : uses("counted", 8)));
            }
            for (java.util.concurrent.FutureTask<Integer> one : all) new Thread(one).start();
            int good = 0;
            StringBuilder each = new StringBuilder();
            for (java.util.concurrent.FutureTask<Integer> one : all) {
                good += one.get();
                each.append(' ').append(one.get());
            }
            must(good == 4, "uses after the first:" + each);
            must(!store().containsAlias("counted") && other.ask("there", "counted", 1) == 0, "a key that was used up is still there");
            return "4 of 5:" + each;
        });
    }

    // ---- A key that a server closed for a key of this app (SecureKeyWrapper of KeyMint).
    private static byte[] der(int tag, byte[]... parts) {
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream(), out = new java.io.ByteArrayOutputStream();
        for (byte[] part : parts) all.write(part, 0, part.length);
        if (tag > 0xFFFF) out.write(tag >> 16);
        if (tag > 0xFF) out.write(tag >> 8);
        out.write(tag);
        int size = all.size();
        if (size > 0xFF) {
            out.write(0x82);
            out.write(size >> 8);
        } else if (size > 0x7F) {
            out.write(0x81);
        }
        out.write(size);
        out.write(all.toByteArray(), 0, size);
        return out.toByteArray();
    }

    private static byte[] number(int n) {
        return der(2, java.math.BigInteger.valueOf(n).toByteArray());
    }

    static String wrapped() throws Exception {
        KeyStore store = store();
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
        g.initialize(new KeyGenParameterSpec.Builder("wraps", KeyProperties.PURPOSE_WRAP_KEY).setDigests("SHA-256")
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP).setBlockModes(KeyProperties.BLOCK_MODE_ECB).build());
        java.security.PublicKey to = g.generateKeyPair().getPublic();
        java.security.SecureRandom random = new java.security.SecureRandom();
        byte[] key = new byte[32], way = new byte[32], nonce = new byte[12];
        random.nextBytes(key);
        random.nextBytes(way);
        random.nextBytes(nonce);
        byte[] about = der(0x30, number(3), der(0x30,  // raw bytes, and what the key is for
                der(0xA1, der(0x31, number(0), number(1))), der(0xA2, number(32)), der(0xA3, number(256)), der(0xA4, der(0x31, number(32))),
                der(0xA6, der(0x31, number(1))), der(0xA8, number(128)), der(0xBF8377, der(5))));
        Cipher c = Cipher.getInstance("RSA/ECB/OAEPPadding");
        c.init(Cipher.ENCRYPT_MODE, to, new javax.crypto.spec.OAEPParameterSpec("SHA-256", "MGF1", java.security.spec.MGF1ParameterSpec.SHA1,
                javax.crypto.spec.PSource.PSpecified.DEFAULT));
        byte[] closedWay = c.doFinal(way);
        c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(way, "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD(about);
        byte[] closed = c.doFinal(key);
        for (boolean spoiled : new boolean[] {true, false}) {
            byte[] sum = Arrays.copyOfRange(closed, 32, 48);
            if (spoiled) sum[5] ^= 1;
            byte[] all = der(0x30, number(0), der(4, closedWay), der(4, nonce), about, der(4, Arrays.copyOf(closed, 32)), der(4, sum));
            KeyStore.Entry entry = new android.security.keystore.WrappedKeyEntry(all, "wraps", "RSA/ECB/OAEPPadding",
                    new KeyGenParameterSpec.Builder("wraps", KeyProperties.PURPOSE_WRAP_KEY).setDigests("SHA-256").build());
            try {
                store.setEntry("from a server", entry, null);
                must(!spoiled, "a spoiled one was taken");
            } catch (java.security.KeyStoreException e) {
                if (!spoiled) throw e;
                must(!store.containsAlias("from a server"), "a spoiled one is there");
            }
        }
        byte[] sealed = encrypt((SecretKey) store.getKey("from a server", null), "סוד".getBytes("UTF-8"));
        must(new String(decrypt(new SecretKeySpec(key, "AES"), sealed), "UTF-8").equals("סוד"), "another key");
        store.deleteEntry("from a server");
        store.deleteEntry("wraps");
        return "it works, and a spoiled one is refused";
    }

    /** Each use goes to another process and back. */
    static String quickly() throws Exception {
        KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        g.init(aes("quick"));
        SecretKey key = g.generateKey();
        encrypt(key, new byte[1000]);
        long began = System.nanoTime();
        for (int i = 0; i < 200; i++) encrypt(key, new byte[1000]);
        double each = (System.nanoTime() - began) / 200e6;
        began = System.nanoTime();
        encrypt(key, new byte[4 << 20]);
        double large = (System.nanoTime() - began) / 1e6;
        store().deleteEntry("quick");
        String said = String.format(java.util.Locale.ROOT, "1 KB in %.2f ms, 4 MB in %.0f ms", each, large);
        must(each < 25 && large < 5000, said);
        return said;
    }

    private static void say(String words) {
        System.out.println(words);
        System.out.flush();
    }
}
