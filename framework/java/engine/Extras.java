// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.Intent;
import android.os.Bundle;
import android.os.Parcel;
import android.os.TransactionTooLargeException;
import android.util.Base64;

/**
 * An intent on its way to another process, as the text of Intent.toUri().  That text has only extras that are a word or a
 * number, and a letter that is not English takes six in it.  If there are others (a component, a list, an intent in an
 * intent) or if they are long, they go along as Android itself writes them, in one extra in place of all, and the process
 * that shows the screen takes them out of it.
 */
final class Extras {
    private static final String WHOLE = "engine.extras";
    private static final int SHORT = 4000;
    /** What Android gives another process at once is a mebibyte.  (These are its letters in Base64; engine.h has room for them.) */
    private static final int MOST = 1400000;

    static String text(Intent intent) {
        String text = words(intent);
        // As on a phone, the app hears of it.
        if (text.length() > MOST) throw new RuntimeException("Failure from system", new TransactionTooLargeException("data parcel size " + text.length() + " bytes"));
        return text;
    }

    private static String words(Intent intent) {
        Bundle extras = intent.getExtras();
        boolean simple = true;
        Bundle whole = new Bundle();
        if (extras != null) for (String key : (java.util.Set<String>) extras.keySet()) {
            try {
                Object value = extras.get(key);
                if (!(value == null || value instanceof String || value instanceof Number || value instanceof Boolean || value instanceof Character)) simple = false;
                bytes(value);
                whole.putAll(only(extras, key));
            } catch (RuntimeException e) {  // (an object of this process or a file, which no text can have, or of a class that is not here)
                System.err.println("engine: the other app does not get " + key + ": " + e);
            }
        }
        if (simple) {
            String text = intent.toUri(Intent.URI_INTENT_SCHEME);
            if (text.length() <= SHORT) return text;
        }
        Intent other = new Intent(intent).replaceExtras((Bundle) null);
        // (This one is for the engine there and not for the app: Pick.received().)
        String files = whole.getString(Pick.STREAMS);
        if (files != null) {
            whole.remove(Pick.STREAMS);
            other.putExtra(Pick.STREAMS, files);
        }
        return other.putExtra(WHOLE, Base64.encodeToString(bytes(whole), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING))
                .toUri(Intent.URI_INTENT_SCHEME);
    }

    /** The other side of text(), for an app that is open and for one that opens. */
    static Intent read(String text) {
        try {
            return Pick.received(Intent.parseUri(text, Intent.URI_INTENT_SCHEME));
        } catch (Exception e) {  // (no intent: URISyntaxException)
            throw new IllegalArgumentException(e);
        }
    }

    private static Bundle only(Bundle all, String key) {
        Bundle one = new Bundle(all);
        for (String other : (java.util.Set<String>) all.keySet()) if (!other.equals(key)) one.remove(other);
        return one;
    }

    private static byte[] bytes(Object value) {
        Parcel parcel = Parcel.obtain();
        try {
            if (value instanceof Bundle) ((Bundle) value).writeToParcel(parcel, 0);
            else parcel.writeValue(value);
            return parcel.marshall();
        } finally {
            parcel.recycle();
        }
    }

    /** For a screen of this app.  They stay as they came until the app reads them, with its own classes. */
    static void take(Intent intent) {
        String words = intent.getStringExtra(WHOLE);
        if (words == null) return;
        intent.removeExtra(WHOLE);
        byte[] bytes = Base64.decode(words, Base64.URL_SAFE);
        Parcel parcel = Parcel.obtain();
        try {
            parcel.unmarshall(bytes, 0, bytes.length);
            parcel.setDataPosition(0);
            Bundle whole = (Bundle) Bundle.CREATOR.createFromParcel(parcel);
            // (Files that were sent have other addresses here: Pick.received().)
            if (intent.hasExtra(Intent.EXTRA_STREAM)) whole.putAll(intent.getExtras());
            intent.replaceExtras(whole);
        } finally {
            parcel.recycle();
        }
    }
}
