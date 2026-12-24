// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.hardware.biometrics.IBiometricServiceReceiver;
import android.hardware.biometrics.PromptInfo;
import android.net.Uri;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * IAuthService: whether the person is who they should be.  Windows Hello finds that out, in its own window
 * (runtime/who.cc), and the app hears only what came of it.
 *
 * The lock of this phone is the PIN of Windows Hello, and its reader the finger or the face that Windows knows.
 * Windows lets the person use the PIN instead of them and does not say which it was, so an app that wants only
 * the body hears "body" for both: it is the same person, but less than what a phone promises.
 */
final class Who {
    /** KeyProperties.AUTH_...: what a key of the app can demand. */
    static final int CODE = 1, BODY = 2;
    // UserConsentVerifierAvailability and UserConsentVerificationResult of Windows
    private static final int THERE = 0, NOT_SET = 2, BUSY = 4;
    private static final int VERIFIED = 0, RETRIES_EXHAUSTED = 5, CANCELED = 6;
    private static final long LOCK_ID = 0x456e67696e65L;

    interface Answer {
        void give(int result) throws RemoteException;
    }

    private static final class Question {
        IBinder token;
        long id;
        volatile boolean stopped;
    }

    /** Where an app sends the person to teach the phone a finger, or to choose a code. */
    private static final Set<String> SETS = Set.of(Settings.ACTION_BIOMETRIC_ENROLL, Settings.ACTION_FINGERPRINT_ENROLL,
            DevicePolicyManager.ACTION_SET_NEW_PASSWORD);

    private static Question sOpen;
    private static long sIds;
    private static final Map<Integer, Long> sWhen = new HashMap<>();  // by CODE and BODY
    private static final Map<Long, Integer> sAllowed = new HashMap<>();  // uses of keys, and what the person showed

    // ---- What Windows knows

    /** UserConsentVerifierAvailability, and the parts of the body that it knows. */
    private static int[] known() {
        try {
            String[] words = Shell.ask("who").split(" ");
            return new int[] {Integer.parseInt(words[0]), Integer.parseInt(words[1])};
        } catch (IllegalStateException e) {
            // There is no Windows (the engine's own tests on Linux).
            if (e.getCause() instanceof ErrnoException error && error.errno == OsConstants.ENOENT) return new int[] {1, 0};
            throw e;
        }
    }

    /** Whether there is a PIN. */
    static boolean locked() {
        int there = known()[0];
        return there == THERE || there == BUSY;
    }

    /** What the secure ids of Android say: 0 without a lock; the one of the body changes with what Windows knows. */
    static long lockId() {
        return locked() ? LOCK_ID : 0;
    }

    static long[] bodyIds() {
        int[] known = known();
        return known[0] == THERE && known[1] != 0 ? new long[] {LOCK_ID << 8 | known[1]} : new long[0];
    }

    /** What the phone has, in the words of PackageManager. */
    static List<String> features() {
        int kinds = known()[1];
        List<String> result = new ArrayList<>();
        if ((kinds & 8) != 0) result.add(PackageManager.FEATURE_FINGERPRINT);
        if ((kinds & 2) != 0) result.add(PackageManager.FEATURE_FACE);
        if ((kinds & 16) != 0) result.add(PackageManager.FEATURE_IRIS);
        return result;
    }

    // ---- IAuthService

    private static boolean code(int wanted) {
        return (wanted & BiometricManager.Authenticators.DEVICE_CREDENTIAL) != 0;
    }

    private static boolean body(int wanted) {
        return (wanted & BiometricManager.Authenticators.BIOMETRIC_WEAK) != 0;
    }

    int canAuthenticate(String app, int user, int wanted, int display) {
        int[] known = known();
        if (known[0] == BUSY) return BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE;
        if (known[0] == THERE && (code(wanted) || body(wanted) && known[1] != 0)) return BiometricManager.BIOMETRIC_SUCCESS;
        // A code would do and could be set, or else there is nothing that reads.
        return code(wanted) || known[0] == NOT_SET ? BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
                : BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE;
    }

    boolean hasEnrolledBiometrics(int user, String app) {
        return bodyIds().length != 0;
    }

    long[] getAuthenticatorIds(int user) {
        return bodyIds();
    }

    long getLastAuthenticationTime(int user, int wanted) {
        long last = -1;  // BIOMETRIC_NO_AUTHENTICATION
        synchronized (Who.class) {
            if (code(wanted)) last = Math.max(last, sWhen.getOrDefault(CODE, -1L));
            if (body(wanted)) last = Math.max(last, sWhen.getOrDefault(BODY, -1L));
        }
        return last;
    }

    long authenticate(IBinder token, long session, int user, IBiometricServiceReceiver receiver, String app, PromptInfo wanted)
            throws RemoteException {
        int kinds = wanted.getAuthenticators();
        if (kinds == 0) kinds = BiometricManager.Authenticators.BIOMETRIC_WEAK;
        if (wanted.isDeviceCredentialAllowed()) kinds |= BiometricManager.Authenticators.DEVICE_CREDENTIAL;
        int can = canAuthenticate(app, user, kinds, 0);
        if (can != BiometricManager.BIOMETRIC_SUCCESS) {
            // A reader that nobody taught anything comes before a code that is not there (PreAuthInfo of Android).
            boolean code = code(kinds) && !(body(kinds) && canAuthenticate(app, user, BiometricManager.Authenticators.BIOMETRIC_WEAK, 0)
                    == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED);
            receiver.onError(code ? 1 : 0,  // TYPE_CREDENTIAL, TYPE_NONE
                    can == BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ? BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE
                    : code ? BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL
                    : can == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ? BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS
                    : BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT, 0);
            return session;
        }
        int shown = body(kinds) && bodyIds().length != 0 ? BODY : CODE;
        return ask(token, String.valueOf(wanted.getTitle()), result -> {
            Main.step("the person " + (result == VERIFIED ? "is who they should be" : "was not recognized: " + result));
            if (result == VERIFIED) {
                synchronized (Who.class) {
                    sWhen.put(shown, SystemClock.elapsedRealtime());
                    if (session != 0) sAllowed.put(session, shown);
                }
                receiver.onAuthenticationSucceeded(shown == BODY ? BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC
                        : BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL);
            } else {
                receiver.onError(0, result == CANCELED ? BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                        : result == RETRIES_EXHAUSTED ? BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT
                        : result < 0 ? BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                        : BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE, 0);
            }
        });
    }

    void cancelAuthentication(IBinder token, String app, long id) {
        synchronized (Who.class) {
            if (sOpen != null && sOpen.id == id && sOpen.token == token) sOpen.stopped = true;
        }
    }

    /** Asks the person.  The answer is UserConsentVerificationResult, or -1 if the app wants to know no more. */
    private static long ask(IBinder token, String title, Answer answer) {
        Question q = new Question();
        synchronized (Who.class) {
            if (sOpen != null) sOpen.stopped = true;  // as on a phone: the new question takes the place of the old one
            sOpen = q;
            q.token = token;
            q.id = ++sIds;
        }
        new Thread(() -> {
            int result;
            try {
                result = wait(q, title);
            } catch (InterruptedException | RuntimeException e) {
                System.err.println("engine: the person was not asked: " + e);
                result = 1;  // DeviceNotPresent
            }
            synchronized (Who.class) {
                if (sOpen == q) sOpen = null;
            }
            try {
                answer.give(q.stopped ? -1 : result);
            } catch (RemoteException e) {
                System.err.println("engine: the app does not hear whether it is the person: " + e);
            }
        }, "who").start();
        return q.id;
    }

    private static int wait(Question q, String title) throws InterruptedException {
        for (;; Thread.sleep(100)) {  // until the window of the last question is closed
            if (q.stopped) return CANCELED;
            try {
                Shell.ask("verify", title);
                break;
            } catch (IllegalStateException e) {
                if (!(e.getCause() instanceof ErrnoException error) || error.errno != OsConstants.EBUSY) throw e;
            }
        }
        for (boolean told = false;; Thread.sleep(100)) {
            String said = Shell.ask("verified");
            if (!said.equals("-")) return Integer.parseInt(said);
            if (q.stopped && !told) Shell.ask("unverify");
            told |= q.stopped;
        }
    }

    /** KeyguardManager.createConfirmDeviceCredentialIntent(): the older way to ask.  False: it is another intent. */
    static boolean open(Intent intent, Pick.Result result) {
        if (SETS.contains(String.valueOf(intent.getAction()))) {
            Shell.web(Uri.parse("ms-settings:signinoptions"));
            result.give(Activity.RESULT_CANCELED, null);  // (as when the person only went back; the app looks again by itself)
            return true;
        }
        if (!"android.app.action.CONFIRM_DEVICE_CREDENTIAL".equals(intent.getAction())) return false;
        if (!locked()) {
            result.give(Activity.RESULT_CANCELED, null);
            return true;
        }
        CharSequence title = intent.getCharSequenceExtra("android.app.extra.TITLE");
        ask(null, title == null ? "" : title.toString(), said -> {
            if (said == VERIFIED) {
                synchronized (Who.class) {
                    sWhen.put(CODE, SystemClock.elapsedRealtime());
                }
            }
            result.give(said == VERIFIED ? Activity.RESULT_OK : Activity.RESULT_CANCELED, null);
        });
        return true;
    }

    // ---- For Keys.java

    /** Whether the person showed one of these for this use of a key. */
    static synchronized boolean allowed(long use, int kinds) {
        return (sAllowed.getOrDefault(use, 0) & kinds) != 0;
    }

    static synchronized void used(long use) {
        sAllowed.remove(use);
    }

    /** Whether the person showed one of these in the last seconds. */
    static synchronized boolean lately(int kinds, long seconds) {
        for (Map.Entry<Integer, Long> e : sWhen.entrySet()) {
            if ((e.getKey() & kinds) != 0 && SystemClock.elapsedRealtime() - e.getValue() <= seconds * 1000) return true;
        }
        return false;
    }

    /** IGateKeeperService, ITrustManager, ILockSettings and IWindowManager: what they say of the lock. */
    static final class Lock {
        long getSecureUserId(int user) {
            return lockId();
        }

        boolean isDeviceSecure(int user, int device) {
            return locked();
        }

        boolean isKeyguardSecure(int user) {
            return locked();
        }

        int getCredentialType(int user) {
            return locked() ? com.android.internal.widget.LockPatternUtils.CREDENTIAL_TYPE_PIN
                    : com.android.internal.widget.LockPatternUtils.CREDENTIAL_TYPE_NONE;
        }
    }
}
