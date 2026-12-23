// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.content.Context;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.io.File;
import java.nio.file.Files;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Text to speech. */
final class Voices {
    private static void must(boolean yes, String otherwise) {
        if (!yes) throw new AssertionError(otherwise);
    }

    static String check(Context context) throws Exception {
        LinkedBlockingQueue<String> news = new LinkedBlockingQueue<>();
        TextToSpeech speech = new TextToSpeech(context, status -> news.add("start " + status));
        try {
            String said = news.poll(20, TimeUnit.SECONDS);
            must("start 0".equals(said), "the engine: " + said);
            must(speech.setLanguage(Locale.US) == TextToSpeech.LANG_COUNTRY_AVAILABLE, "no English");
            must(speech.setLanguage(new Locale("tlh")) < 0, "it speaks Klingon");
            Voice voice = speech.getVoice();
            must(voice != null && voice.getLocale().getLanguage().equals("en"), "the voice: " + voice);
            speech.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}

                @Override public void onDone(String id) {
                    news.add("done " + id);
                }

                @Override public void onError(String id) {
                    news.add("error " + id);
                }
            });
            long[] sizes = new long[2];
            for (int i = 0; i < 2; i++) {  // the second time twice as fast
                File file = new File(context.getCacheDir(), "speech" + i + ".wav");
                speech.setSpeechRate(1 + i);
                must(speech.synthesizeToFile("Turn left < after & 200 meters. Then you are there.", new Bundle(), file, "file" + i) == 0, "not begun");
                said = news.poll(40, TimeUnit.SECONDS);
                must(("done file" + i).equals(said), "to a file: " + said);
                byte[] bytes = Files.readAllBytes(file.toPath());
                sizes[i] = bytes.length;
                int loudest = 0;
                for (int at = 44; at + 1 < bytes.length; at += 2) loudest = Math.max(loudest, Math.abs(bytes[at] & 0xFF | bytes[at + 1] << 8));
                must(bytes.length > 22050 * 2 && loudest > 1000, bytes.length + " bytes, the loudest " + loudest);
            }
            must(sizes[1] < sizes[0] * 3 / 4, "not faster: " + sizes[0] + " " + sizes[1]);
            speech.speak("Good evening.", TextToSpeech.QUEUE_FLUSH, null, "aloud");
            said = news.poll(40, TimeUnit.SECONDS);
            must("done aloud".equals(said), "aloud: " + said);
            return speech.getVoices().size() + " voices, " + voice.getName();
        } finally {
            speech.shutdown();
        }
    }
}
