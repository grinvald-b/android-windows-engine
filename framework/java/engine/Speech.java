// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.net.Uri;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;
import android.speech.tts.Voice;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;

/**
 * Text to speech with the voices of Windows (runtime/speech.cc).  On a phone it is a service of an app
 * that came with it.  Here each app has it in its own process, and it looks as a part of our home app.
 */
public final class Speech extends TextToSpeechService {
    static final ComponentName NAME = new ComponentName("engine.home", "engine.Speech");
    private static final int RATE = 22050;

    private record One(String id, String name, Locale locale) {
        String full() {
            return name + " (" + locale.toLanguageTag() + ")";
        }

        String language() {
            return code(locale, true);
        }

        String country() {
            return code(locale, false);
        }

        /** With three letters, as this part of Android wants them. */
        private static String code(Locale locale, boolean language) {
            try {
                return language ? locale.getISO3Language() : locale.getISO3Country();
            } catch (MissingResourceException e) {  // (one that has none)
                return language ? locale.getLanguage() : locale.getCountry();
            }
        }
    }

    private static List<One> sAll;

    private One mVoice;
    private volatile boolean mStopped;

    private static synchronized List<One> all() {
        if (sAll != null) return sAll;
        List<One> all = new ArrayList<>();
        try (FileInputStream in = new FileInputStream("/dev/engine/voices")) {
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String[] parts = line.split("\t");
                if (parts.length >= 3) all.add(new One(parts[0], parts[1], Locale.forLanguageTag(parts[2])));
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        Main.step("voices: " + all.size());
        return sAll = all;
    }

    // ---------------------------------------------------------------- how apps find it
    static boolean means(Intent intent) {
        if (NAME.equals(intent.getComponent())) return true;
        return intent.getComponent() == null && TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE.equals(intent.getAction())
                && (intent.getPackage() == null || intent.getPackage().equals(NAME.getPackageName())) && !all().isEmpty();
    }

    static ResolveInfo found() {
        ServiceInfo info = new ServiceInfo();
        info.packageName = NAME.getPackageName();
        info.name = NAME.getClassName();
        info.exported = info.enabled = true;
        info.nonLocalizedLabel = "Windows";
        info.applicationInfo = new ApplicationInfo(Packages.sThis.mApp);
        info.applicationInfo.flags |= ApplicationInfo.FLAG_SYSTEM;
        info.processName = info.applicationInfo.processName;
        ResolveInfo found = new ResolveInfo();
        found.serviceInfo = info;
        found.match = android.content.IntentFilter.MATCH_CATEGORY_EMPTY;
        found.isDefault = true;
        return found;
    }

    /** What an app opens for the voices.  It asks which ones there are: the answer; otherwise null, or a page of Windows. */
    static Intent open(Intent intent) {
        String action = String.valueOf(intent.getAction());
        if (action.equals(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA) || action.equals("com.android.settings.TTS_SETTINGS")) {
            Shell.web(Uri.parse("ms-settings:speech"));
        } else if (!action.equals(TextToSpeech.Engine.ACTION_CHECK_TTS_DATA) || all().isEmpty()) {
            return null;
        }
        ArrayList<String> names = new ArrayList<>();
        for (One one : all()) {
            String name = one.language() + (one.country().isEmpty() ? "" : "-" + one.country());
            if (!names.contains(name)) names.add(name);
        }
        return new Intent().putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, names)
                .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, new ArrayList<>());
    }

    // ---------------------------------------------------------------- the service
    /** The best voice for a language: of that country, or of the one of the phone, or any. */
    private static One best(String language, String country) {
        One best = null;
        for (One one : all()) {
            if (!one.language().equals(language)) continue;
            if (one.country().equals(country)) return one;
            if (best == null || country.isEmpty() && one.locale.getCountry().equals(Locale.getDefault().getCountry())) best = one;
        }
        return best;
    }

    private static One named(String name) {
        for (One one : all()) if (one.full().equals(name)) return one;
        return null;
    }

    @Override protected int onIsLanguageAvailable(String language, String country, String variant) {
        One one = best(language, country);
        return one == null ? TextToSpeech.LANG_NOT_SUPPORTED : one.country().equals(country) && !country.isEmpty()
                ? TextToSpeech.LANG_COUNTRY_AVAILABLE : TextToSpeech.LANG_AVAILABLE;
    }

    @Override protected synchronized String[] onGetLanguage() {
        One one = mVoice != null ? mVoice : all().get(0);
        return new String[] {one.language(), one.country(), ""};
    }

    @Override protected synchronized int onLoadLanguage(String language, String country, String variant) {
        One one = best(language, country);
        if (one != null) mVoice = one;
        return onIsLanguageAvailable(language, country, variant);
    }

    @Override public List<Voice> onGetVoices() {
        List<Voice> voices = new ArrayList<>();
        for (One one : all()) {
            voices.add(new Voice(one.full(), one.locale, Voice.QUALITY_HIGH, Voice.LATENCY_LOW, false, new HashSet<>()));
        }
        return voices;
    }

    @Override public String onGetDefaultVoiceNameFor(String language, String country, String variant) {
        One one = best(language, country);
        return one == null ? null : one.full();
    }

    @Override public int onIsValidVoiceName(String name) {
        return named(name) == null ? TextToSpeech.ERROR : TextToSpeech.SUCCESS;
    }

    @Override public synchronized int onLoadVoice(String name) {
        One one = named(name);
        if (one == null) return TextToSpeech.ERROR;
        mVoice = one;
        return TextToSpeech.SUCCESS;
    }

    @Override protected void onStop() {
        mStopped = true;
    }

    @Override protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        mStopped = false;
        One one = named(request.getVoiceName());
        if (one == null) one = best(request.getLanguage(), request.getCountry());
        if (one == null) {
            callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET);
            return;
        }
        if (callback.start(RATE, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return;
        String text = request.getCharSequenceText().toString();
        // One sentence after the other, so that the first is heard at once.
        BreakIterator ends = BreakIterator.getSentenceInstance(one.locale);
        ends.setText(text);
        try {
            for (int from = ends.first(), to = ends.next(); to != BreakIterator.DONE; from = to, to = ends.next()) {
                if (!say(one, request, text.substring(from, to), callback)) return;
            }
        } catch (IOException e) {
            System.err.println("engine: " + one.full() + " did not speak: " + e);
            callback.error(TextToSpeech.ERROR_SYNTHESIS);
            return;
        }
        callback.done();
    }

    private boolean say(One one, SynthesisRequest request, String text, SynthesisCallback callback) throws IOException {
        if (text.isBlank()) return true;
        try (RandomAccessFile windows = new RandomAccessFile("/dev/engine/speech", "rw")) {
            windows.write((one.id + '\0' + request.getSpeechRate() + '\0' + request.getPitch() + '\0' + text).getBytes(StandardCharsets.UTF_8));
            byte[] part = new byte[Math.min(8192, callback.getMaxBufferSize() & ~1)];
            for (int size; (size = windows.read(part)) > 0; ) {
                if (mStopped || callback.audioAvailable(part, 0, size) != TextToSpeech.SUCCESS) return false;
            }
        }
        return true;
    }
}
