// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.hardware.security.keymint.KeyParameter;
import android.security.keymaster.KeymasterDefs;

import java.util.List;
import java.util.Set;

/**
 * What a key may be made for, and used for.  An app says so when it makes the key, and may ask for anything later: it
 * is here that a use is refused, and nowhere else.  The rules and the errors are those of KeyMint and keystore2 in
 * AOSP (common/src/tag.rs, keystore2/src/enforcements.rs), whose names the tags have.
 */
final class KeyRules {
    private static final Set<Integer> RSA_SIZES = Set.of(512, 768, 1024, 2048, 3072, 4096);

    private static boolean has(KeyParameter[] key, int tag, int value) {
        for (Object one : Keys.all(key, tag)) if (((Number) one).intValue() == value) return true;
        return false;
    }

    /** What is asked for with this tag, which has to be there. */
    private static int must(KeyParameter[] wanted, int tag, int otherwise) {
        List<Object> found = Keys.all(wanted, tag);
        if (found.isEmpty()) throw Keys.error(otherwise, "nothing says " + tag);
        return ((Number) found.get(0)).intValue();
    }

    private static void need(boolean yes, int otherwise, Object what) {
        if (!yes) throw Keys.error(otherwise, what);
    }

    // ---------------------------------------------------------------- a new key
    static void make(KeyParameter[] wanted, boolean imported) {
        int algorithm = must(wanted, KeymasterDefs.KM_TAG_ALGORITHM, KeymasterDefs.KM_ERROR_UNSUPPORTED_ALGORITHM);
        int size = Keys.number(wanted, KeymasterDefs.KM_TAG_KEY_SIZE, 0);
        boolean sized = size != 0 || !imported;  // (an imported one has the size that it has)
        if (algorithm == KeymasterDefs.KM_ALGORITHM_RSA) {
            need(!sized || RSA_SIZES.contains(size), KeymasterDefs.KM_ERROR_UNSUPPORTED_KEY_SIZE, size);
        } else if (algorithm == KeymasterDefs.KM_ALGORITHM_AES) {
            need(!sized || size == 128 || size == 192 || size == 256, KeymasterDefs.KM_ERROR_UNSUPPORTED_KEY_SIZE, size);
            if (has(wanted, KeymasterDefs.KM_TAG_BLOCK_MODE, KeymasterDefs.KM_MODE_GCM)) least(wanted, 96, 128);
        } else if (algorithm == KeymasterDefs.KM_ALGORITHM_3DES) {
            need(!sized || size == 168, KeymasterDefs.KM_ERROR_UNSUPPORTED_KEY_SIZE, size);
        } else if (algorithm == KeymasterDefs.KM_ALGORITHM_HMAC) {
            need(!sized || size % 8 == 0 && size >= 64 && size <= 1024, KeymasterDefs.KM_ERROR_UNSUPPORTED_KEY_SIZE, size);
            int digest = must(wanted, KeymasterDefs.KM_TAG_DIGEST, KeymasterDefs.KM_ERROR_UNSUPPORTED_DIGEST);
            need(digest != KeymasterDefs.KM_DIGEST_NONE, KeymasterDefs.KM_ERROR_UNSUPPORTED_DIGEST, digest);
            least(wanted, 64, 512);
        }
    }

    private static void least(KeyParameter[] wanted, int from, int to) {
        int bits = must(wanted, KeymasterDefs.KM_TAG_MIN_MAC_LENGTH, KeymasterDefs.KM_ERROR_MISSING_MIN_MAC_LENGTH);
        need(bits % 8 == 0 && bits >= from && bits <= to, KeymasterDefs.KM_ERROR_UNSUPPORTED_MIN_MAC_LENGTH, bits);
    }

    // ---------------------------------------------------------------- one use of a key
    static void use(KeyParameter[] key, KeyParameter[] wanted) {
        int purpose = must(wanted, KeymasterDefs.KM_TAG_PURPOSE, KeymasterDefs.KM_ERROR_UNSUPPORTED_PURPOSE);
        int algorithm = Keys.number(key, KeymasterDefs.KM_TAG_ALGORITHM, -1);
        boolean encrypt = purpose == KeymasterDefs.KM_PURPOSE_ENCRYPT, decrypt = purpose == KeymasterDefs.KM_PURPOSE_DECRYPT;
        boolean sign = purpose == KeymasterDefs.KM_PURPOSE_SIGN, agree = purpose == KeymasterDefs.KM_PURPOSE_AGREE_KEY;
        // (What needs only the public part of a pair, the app does by itself.)
        need(algorithm == KeymasterDefs.KM_ALGORITHM_RSA ? sign || decrypt
                        : algorithm == KeymasterDefs.KM_ALGORITHM_EC ? sign || agree
                        : algorithm == KeymasterDefs.KM_ALGORITHM_HMAC ? sign : encrypt || decrypt,
                KeymasterDefs.KM_ERROR_UNSUPPORTED_PURPOSE, purpose);
        need(has(key, KeymasterDefs.KM_TAG_PURPOSE, purpose), KeymasterDefs.KM_ERROR_INCOMPATIBLE_PURPOSE, purpose);
        long now = System.currentTimeMillis();
        need(date(key, KeymasterDefs.KM_TAG_ACTIVE_DATETIME, 0) <= now, KeymasterDefs.KM_ERROR_KEY_NOT_YET_VALID, "too early");
        need(!(encrypt || sign) || date(key, KeymasterDefs.KM_TAG_ORIGINATION_EXPIRE_DATETIME, Long.MAX_VALUE) >= now,
                KeymasterDefs.KM_ERROR_KEY_EXPIRED, "too late to make something");
        need(!decrypt || date(key, KeymasterDefs.KM_TAG_USAGE_EXPIRE_DATETIME, Long.MAX_VALUE) >= now,
                KeymasterDefs.KM_ERROR_KEY_EXPIRED, "too late to open something");
        byte[] nonce = (byte[]) Keys.one(wanted, KeymasterDefs.KM_TAG_NONCE, null);
        need(nonce == null || !(encrypt || sign) || !Keys.all(key, KeymasterDefs.KM_TAG_CALLER_NONCE).isEmpty(),
                KeymasterDefs.KM_ERROR_CALLER_NONCE_PROHIBITED, "the app chose the nonce");

        if (algorithm == KeymasterDefs.KM_ALGORITHM_RSA) rsa(key, wanted, sign);
        if (algorithm == KeymasterDefs.KM_ALGORITHM_EC && sign) ec(key, wanted);
        if (algorithm == KeymasterDefs.KM_ALGORITHM_HMAC) {
            int digest = digest(key, wanted);
            length(key, wanted, bits(digest));
        }
        if (algorithm == KeymasterDefs.KM_ALGORITHM_AES || algorithm == KeymasterDefs.KM_ALGORITHM_3DES) {
            blocks(key, wanted, nonce, algorithm == KeymasterDefs.KM_ALGORITHM_AES);
        }
    }

    private static long date(KeyParameter[] key, int tag, long otherwise) {
        return ((Number) Keys.one(key, tag, otherwise)).longValue();
    }

    private static int digest(KeyParameter[] key, KeyParameter[] wanted) {
        int digest = must(wanted, KeymasterDefs.KM_TAG_DIGEST, KeymasterDefs.KM_ERROR_UNSUPPORTED_DIGEST);
        need(has(key, KeymasterDefs.KM_TAG_DIGEST, digest), KeymasterDefs.KM_ERROR_INCOMPATIBLE_DIGEST, digest);
        return digest;
    }

    private static int padding(KeyParameter[] key, KeyParameter[] wanted) {
        int padding = must(wanted, KeymasterDefs.KM_TAG_PADDING, KeymasterDefs.KM_ERROR_UNSUPPORTED_PADDING_MODE);
        need(has(key, KeymasterDefs.KM_TAG_PADDING, padding), KeymasterDefs.KM_ERROR_INCOMPATIBLE_PADDING_MODE, padding);
        return padding;
    }

    private static void rsa(KeyParameter[] key, KeyParameter[] wanted, boolean sign) {
        int padding = padding(key, wanted);
        boolean none = padding == KeymasterDefs.KM_PAD_NONE;
        if (sign) {
            boolean pss = padding == KeymasterDefs.KM_PAD_RSA_PSS;
            need(none || pss || padding == KeymasterDefs.KM_PAD_RSA_PKCS1_1_5_SIGN,
                    KeymasterDefs.KM_ERROR_UNSUPPORTED_PADDING_MODE, padding);
            int digest = digest(key, wanted);
            need(!none || digest == KeymasterDefs.KM_DIGEST_NONE, KeymasterDefs.KM_ERROR_INCOMPATIBLE_DIGEST, digest);
            need(!pss || Keys.number(key, KeymasterDefs.KM_TAG_KEY_SIZE, 0) >= 2 * bits(digest) + 9,
                    KeymasterDefs.KM_ERROR_INCOMPATIBLE_DIGEST, digest);
            return;
        }
        boolean oaep = padding == KeymasterDefs.KM_PAD_RSA_OAEP;
        need(none || oaep || padding == KeymasterDefs.KM_PAD_RSA_PKCS1_1_5_ENCRYPT,
                KeymasterDefs.KM_ERROR_UNSUPPORTED_PADDING_MODE, padding);
        if (!oaep) return;
        bits(digest(key, wanted));
        // The digest of the mask is SHA-1 if nobody says anything.  (Keys of older versions of Android say nothing of it.)
        List<Object> said = Keys.all(wanted, KeymasterDefs.KM_TAG_RSA_OAEP_MGF_DIGEST);
        int mask = said.isEmpty() ? KeymasterDefs.KM_DIGEST_SHA1 : ((Number) said.get(0)).intValue();
        need(mask != KeymasterDefs.KM_DIGEST_NONE, KeymasterDefs.KM_ERROR_UNSUPPORTED_MGF_DIGEST, mask);
        need(said.isEmpty() && Keys.all(key, KeymasterDefs.KM_TAG_RSA_OAEP_MGF_DIGEST).isEmpty()
                || has(key, KeymasterDefs.KM_TAG_RSA_OAEP_MGF_DIGEST, mask), KeymasterDefs.KM_ERROR_INCOMPATIBLE_MGF_DIGEST, mask);
    }

    private static void ec(KeyParameter[] key, KeyParameter[] wanted) {
        int digest = digest(key, wanted);
        need(digest != KeymasterDefs.KM_DIGEST_MD5, KeymasterDefs.KM_ERROR_UNSUPPORTED_DIGEST, digest);
        need(Keys.number(key, KeymasterDefs.KM_TAG_EC_CURVE, -1) != 4 || digest == KeymasterDefs.KM_DIGEST_NONE,
                KeymasterDefs.KM_ERROR_UNSUPPORTED_DIGEST, digest);
    }

    private static void blocks(KeyParameter[] key, KeyParameter[] wanted, byte[] nonce, boolean aes) {
        int mode = must(wanted, KeymasterDefs.KM_TAG_BLOCK_MODE, KeymasterDefs.KM_ERROR_UNSUPPORTED_BLOCK_MODE);
        boolean gcm = mode == KeymasterDefs.KM_MODE_GCM, ctr = mode == KeymasterDefs.KM_MODE_CTR;
        boolean cbc = mode == KeymasterDefs.KM_MODE_CBC, ecb = mode == KeymasterDefs.KM_MODE_ECB;
        need(cbc || ecb || aes && (gcm || ctr), KeymasterDefs.KM_ERROR_UNSUPPORTED_BLOCK_MODE, mode);
        need(has(key, KeymasterDefs.KM_TAG_BLOCK_MODE, mode), KeymasterDefs.KM_ERROR_INCOMPATIBLE_BLOCK_MODE, mode);
        int padding = padding(key, wanted);
        need(padding == KeymasterDefs.KM_PAD_NONE || padding == KeymasterDefs.KM_PAD_PKCS7 && (cbc || ecb),
                KeymasterDefs.KM_ERROR_INCOMPATIBLE_PADDING_MODE, padding);
        if (gcm) length(key, wanted, 128);
        need(nonce == null || !ecb && nonce.length == (gcm ? 12 : aes ? 16 : 8), KeymasterDefs.KM_ERROR_INVALID_NONCE,
                nonce == null ? 0 : nonce.length);
    }

    /** How much of a sum there will be: less of it is easier to guess, so the key says how little is enough. */
    private static void length(KeyParameter[] key, KeyParameter[] wanted, int most) {
        int bits = must(wanted, KeymasterDefs.KM_TAG_MAC_LENGTH, KeymasterDefs.KM_ERROR_MISSING_MAC_LENGTH);
        need(bits % 8 == 0 && bits <= most, KeymasterDefs.KM_ERROR_UNSUPPORTED_MAC_LENGTH, bits);
        need(bits >= must(key, KeymasterDefs.KM_TAG_MIN_MAC_LENGTH, KeymasterDefs.KM_ERROR_MISSING_MIN_MAC_LENGTH),
                KeymasterDefs.KM_ERROR_INVALID_MAC_LENGTH, bits);
    }

    private static int bits(int digest) {
        if (digest == KeymasterDefs.KM_DIGEST_MD5) return 128;
        if (digest == KeymasterDefs.KM_DIGEST_SHA1) return 160;
        if (digest == KeymasterDefs.KM_DIGEST_SHA_2_224) return 224;
        if (digest == KeymasterDefs.KM_DIGEST_SHA_2_256) return 256;
        if (digest == KeymasterDefs.KM_DIGEST_SHA_2_384) return 384;
        if (digest == KeymasterDefs.KM_DIGEST_SHA_2_512) return 512;
        throw Keys.error(KeymasterDefs.KM_ERROR_INCOMPATIBLE_DIGEST, digest);
    }
}
