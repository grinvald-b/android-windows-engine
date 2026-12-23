// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.IBinder;

import java.util.HashSet;
import java.util.Set;

/**
 * Players, codecs and what they need: on a phone each is a program of its own.
 * Here Android's libraries for them run in the app's process, once it asks.
 */
final class Players {
    static final String CODECS = "android.hardware.media.c2.IComponentStore/software";
    private static final Set<String> sStarted = new HashSet<>();

    private static String[] program(String name) {
        switch (name) {
            case "media.player":
                return new String[] {"libmediaplayerservice.so", "_ZN7android18MediaPlayerService11instantiateEv"};
            case "media.resource_manager":
                return new String[] {"libresourcemanagerservice.so", "_ZN7android22ResourceManagerService11instantiateEv"};
            case "media.extractor":
                return new String[] {null, "extractors"};
            case CODECS:
                return new String[] {"libmedia_codecserviceregistrant.so", "RegisterCodecServices"};
            default:
                return null;
        }
    }

    /** MediaPlayer sends some questions as a parcel, which here comes to the player unread. */
    private static void questions() {
        try {
            Class<?> player = Class.forName("android.media.MediaPlayer");
            Native.keepOriginal(Native.method(player, "native_invoke", android.os.Parcel.class, android.os.Parcel.class), 0);
            Native.replaceSome(player, java.util.Map.of("native_invoke", "playerInvoke"));
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean known(String name) {
        return program(name) != null;
    }

    /** The service of that name, once it is there. */
    static IBinder find(String name) {
        String[] program = program(name);
        if (program == null) return null;
        synchronized (sStarted) {
            if (sStarted.add(name)) {
                if (name.equals("media.player")) {
                    questions();
                    if (!Native.playerNews()) throw new IllegalStateException("the news of players have no queue");
                }
                Thread thread = new Thread(() -> {
                    if (program[0] == null) {
                        IBinder made = Native.extractors();
                        if (made != null) NativeServices.put(name, made);
                        return;
                    }
                    Main.step("starts " + name);
                    if (!Native.run(program[0], program[1])) Main.step("no " + program[1] + " in " + program[0]);
                    Main.step("started " + name);
                }, name);  // some of them stay in there
                thread.setDaemon(true);
                thread.start();
            }
        }
        return NativeServices.await(name, 10000);
    }
}
