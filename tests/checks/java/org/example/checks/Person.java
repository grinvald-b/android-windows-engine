// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.app.KeyguardManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.security.keystore.UserNotAuthenticatedException;

import java.security.GeneralSecurityException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** What a bank does before it opens: asks for the finger or the code, and for a key that works only after that. */
final class Person {
    static final int REQUEST = 71;
    private static final int BODY = BiometricManager.Authenticators.BIOMETRIC_STRONG, CODE = BiometricManager.Authenticators.DEVICE_CREDENTIAL;
    private static final SynchronousQueue<Integer> sAnswer = new SynchronousQueue<>();

    static void answered(int result) {
        new Thread(() -> {
            try {
                sAnswer.offer(result, 5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }).start();
    }

    private static void must(boolean yes, String otherwise) {
        if (!yes) throw new AssertionError(otherwise);
    }

    /** "yes 2" and the kind of the answer, or "no" and the number of the error. */
    static String ask(Activity a, int kinds, BiometricPrompt.CryptoObject object, long stopAfter) throws InterruptedException {
        SynchronousQueue<String> said = new SynchronousQueue<>();
        BiometricPrompt.Builder b = new BiometricPrompt.Builder(a).setTitle("כניסה לחשבון").setAllowedAuthenticators(kinds);
        if ((kinds & CODE) == 0) b.setNegativeButton("ביטול", Runnable::run, (dialog, which) -> {});
        BiometricPrompt.AuthenticationCallback answer = new BiometricPrompt.AuthenticationCallback() {
            private void tell(String words) {
                try {
                    said.offer(words, 5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }

            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                tell(result.getCryptoObject() == object ? "yes " + result.getAuthenticationType() : "another object");
            }

            @Override public void onAuthenticationError(int code, CharSequence words) {
                tell("no " + code);
            }
        };
        CancellationSignal stop = new CancellationSignal();
        java.util.concurrent.Executor other = work -> new Thread(work).start();
        a.runOnUiThread(() -> {
            if (object == null) b.build().authenticate(stop, other, answer);
            else b.build().authenticate(object, stop, other, answer);
        });
        if (stopAfter != 0) {
            Thread.sleep(stopAfter);
            stop.cancel();
        }
        return String.valueOf(said.poll(15, TimeUnit.SECONDS));
    }

    private static SecretKey key(String name, int seconds, int kinds) throws GeneralSecurityException {
        KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT).setBlockModes("GCM").setEncryptionPaddings("NoPadding")
                .setUserAuthenticationRequired(true).setUserAuthenticationParameters(seconds, kinds).build());
        return g.generateKey();
    }

    private static Cipher cipher(SecretKey key) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        return c;
    }

    static String check(Activity a) throws Exception {
        BiometricManager b = a.getSystemService(BiometricManager.class);
        KeyguardManager k = a.getSystemService(KeyguardManager.class);
        int body = b.canAuthenticate(BODY), code = b.canAuthenticate(CODE);
        String has = "body " + body + ", code " + code;
        must(k.isDeviceSecure() == (code == 0) && k.isKeyguardSecure() == (code == 0), has + ", but secure: " + k.isDeviceSecure());
        must(!k.isDeviceLocked() && !k.isKeyguardLocked(), "it is locked");
        must((k.createConfirmDeviceCredentialIntent("x", "y") != null) == (code == 0), "the older question");
        if (code != 0) {
            try {
                key("locked", 0, KeyProperties.AUTH_DEVICE_CREDENTIAL);
                throw new AssertionError("a key for a lock that is not there");
            } catch (GeneralSecurityException | IllegalStateException e) {
                // as it should be
            }
            String said = ask(a, BODY | CODE, null, 0);
            must(said.equals(body == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ? "no 11" : "no 14"), has + ", and it said " + said);
            return "no lock: " + has;
        }
        if (body != 0) return "no reader: " + has;
        SecretKey each = key("each", 0, KeyProperties.AUTH_BIOMETRIC_STRONG);
        SecretKey lately = key("lately", 20, KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL);
        try {
            cipher(lately);
            throw new AssertionError("nobody was asked, and the key works");
        } catch (UserNotAuthenticatedException e) {
            // as it should be
        }
        Cipher early = cipher(each);
        try {
            early.doFinal(new byte[10]);
            throw new AssertionError("nobody was asked, and the key for one use works");
        } catch (GeneralSecurityException e) {
            // as it should be
        }
        String stopped = ask(a, BODY, null, 150);
        must(stopped.equals("no 5"), "stopped by the app: " + stopped);
        Cipher c = cipher(each);
        String yes = ask(a, BODY, new BiometricPrompt.CryptoObject(c), 0);
        must(yes.equals("yes 2"), "the finger: " + yes);
        must(c.doFinal(new byte[10]).length == 26, "length");
        must(cipher(lately).doFinal(new byte[10]).length == 26, "length");
        try {
            cipher(each).doFinal(new byte[10]);
            throw new AssertionError("one answer was enough for two uses");
        } catch (GeneralSecurityException e) {
            // as it should be
        }
        a.runOnUiThread(() -> a.startActivityForResult(k.createConfirmDeviceCredentialIntent("x", "y"), REQUEST));
        Integer older = sAnswer.poll(15, TimeUnit.SECONDS);
        must(older != null && older == Activity.RESULT_OK, "the older question: " + older);
        return "keys open only after the person: " + has;
    }

    // Three starts of the app; between them tests/keys.ps1 changes what Windows knows of the person.
    static String keysMade() throws Exception {
        cipher(key("of the body", 0, KeyProperties.AUTH_BIOMETRIC_STRONG));
        cipher(key("of the lock", 0, KeyProperties.AUTH_DEVICE_CREDENTIAL));
        return "2 keys";
    }

    /** What the body had to open is closed for good when it has another finger, and all is when the lock is another. */
    static String keysAfter(boolean finger) throws Exception {
        java.security.KeyStore store = java.security.KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        for (String name : new String[] {"of the body", "of the lock"}) {
            SecretKey key = (SecretKey) store.getKey(name, null);
            must(key != null, name + " is not there");
            boolean works;
            try {
                cipher(key);
                works = true;
            } catch (android.security.keystore.KeyPermanentlyInvalidatedException e) {
                works = false;
            }
            must(works == (finger && name.equals("of the lock")), "the key " + name + (works ? " works" : " does not work"));
        }
        return finger ? "only the key of the lock works" : "none works";
    }

    private Person() {}
}
