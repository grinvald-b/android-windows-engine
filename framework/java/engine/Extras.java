// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.Intent;
import android.os.Bundle;
import android.os.Parcel;
import android.util.Base64;

/**
 * An intent on its way to another process, as the text of Intent.toUri().  That text has only extras that are a word or a
 * number.  If there are others (a component, a list, an intent in an intent), all extras go along as Android itself
 * writes them, in one more extra, and the process that shows the screen takes them out of it.
 */
final class Extras {
    private static final String WHOLE = "engine.extras";
    /** A new process gets the intent on its command line, which has at most 32767 letters in Windows. */
    private static final int MOST = 24000;

    static String text(Intent intent) {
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
        if (simple) return intent.toUri(Intent.URI_INTENT_SCHEME);
        String words = Base64.encodeToString(bytes(whole), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        if (words.length() > MOST) {
            System.err.println("engine: the other app gets only the words and numbers of " + intent + ": the rest is too long, " + words.length());
            return intent.toUri(Intent.URI_INTENT_SCHEME);
        }
        return new Intent(intent).putExtra(WHOLE, words).toUri(Intent.URI_INTENT_SCHEME);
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
