// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.KeyEvent;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A player whose buttons speak with it as in most music apps: by a MediaController. */
final class Playing {
    private static final long CAN = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
            | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO;

    private static PlaybackState state(int state, long at) {
        return new PlaybackState.Builder().setActions(CAN).setState(state, at, 1).build();
    }

    private static MediaMetadata song() {
        Bitmap cover = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        cover.eraseColor(Color.GREEN);
        return new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "a song").putString(MediaMetadata.METADATA_KEY_ARTIST, "somebody")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 60_000).putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover).build();
    }

    private static MediaSession make(Activity activity, Handler handler, java.util.function.Consumer<String> says) {
        MediaSession session = new MediaSession(activity, "checks");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() {
                session.setPlaybackState(state(PlaybackState.STATE_PLAYING, 10_000));
                says.accept("play");
            }

            @Override public void onPause() {
                session.setPlaybackState(state(PlaybackState.STATE_PAUSED, 20_000));
                says.accept("pause");
            }

            @Override public void onSkipToNext() {
                says.accept("next");
            }

            @Override public void onSeekTo(long to) {
                says.accept("seek " + to);
            }

            @Override public void onSkipToQueueItem(long id) {
                says.accept("item " + id);
            }

            @Override public void onCustomAction(String action, Bundle more) {
                says.accept("custom " + action + " " + more.getInt("n"));
            }
        }, handler);
        session.setMetadata(song());
        session.setPlaybackState(state(PlaybackState.STATE_PAUSED, 0));
        session.setActive(true);
        return session;
    }

    /** For tests/hands.ps1. */
    static void begin(Activity activity) {
        MediaSession session = make(activity, new Handler(activity.getMainLooper()), what -> {
            System.out.println("PLAYS " + what);
            System.out.flush();
        });
        session.setPlaybackState(state(PlaybackState.STATE_PLAYING, 0));
        android.app.NotificationManager notices = activity.getSystemService(android.app.NotificationManager.class);
        notices.createNotificationChannel(new android.app.NotificationChannel("plays", "Plays", android.app.NotificationManager.IMPORTANCE_LOW));
        notices.notify(7, new android.app.Notification.Builder(activity, "plays").setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("a song").setOngoing(true)
                .setStyle(new android.app.Notification.MediaStyle().setMediaSession(session.getSessionToken())).build());
        activity.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);  // as with a film
        System.out.println("PLAYS ready");
        System.out.flush();
    }

    private static void next(BlockingQueue<String> said, String what) throws InterruptedException {
        String now = said.poll(5, TimeUnit.SECONDS);
        if (!what.equals(now)) throw new AssertionError("waited for " + what + " and it was " + now);
    }

    static String session(Activity activity) throws Exception {
        BlockingQueue<String> player = new LinkedBlockingQueue<>(), hears = new LinkedBlockingQueue<>();
        HandlerThread thread = new HandlerThread("player");
        thread.start();
        MediaSession session = make(activity, new Handler(thread.getLooper()), player::add);
        try {
            MediaController screen = new MediaController(activity, session.getSessionToken());
            screen.registerCallback(new MediaController.Callback() {
                @Override public void onPlaybackStateChanged(PlaybackState now) {
                    hears.add("state " + now.getState());
                }

                @Override public void onQueueChanged(List<MediaSession.QueueItem> queue) {
                    hears.add("queue " + (queue == null ? 0 : queue.size()));
                }

                @Override public void onSessionDestroyed() {
                    hears.add("gone");
                }
            }, new Handler(thread.getLooper()));
            if (screen.getMetadata() == null) throw new AssertionError("the player told of its song, and the screen hears of none");
            if (!"a song".equals(screen.getMetadata().getString(MediaMetadata.METADATA_KEY_TITLE))) throw new AssertionError("the song");
            if (!activity.getPackageName().equals(screen.getPackageName())) throw new AssertionError("whose it is: " + screen.getPackageName());
            screen.getTransportControls().play();
            next(player, "play");
            next(hears, "state " + PlaybackState.STATE_PLAYING);
            Thread.sleep(300);
            long at = screen.getPlaybackState().getPosition();
            if (at < 10_200 || at > 15_000) throw new AssertionError("it stands at " + at);
            // A key: the first press of "play or pause" is "pause" while it plays.
            AudioManager audio = activity.getSystemService(AudioManager.class);
            for (int action = 0; action < 2; action++) audio.dispatchMediaKeyEvent(new KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PAUSE));
            next(player, "pause");
            next(hears, "state " + PlaybackState.STATE_PAUSED);
            screen.getTransportControls().seekTo(33_000);
            next(player, "seek 33000");
            java.util.ArrayList<MediaSession.QueueItem> queue = new java.util.ArrayList<>();
            for (int i = 1; i <= 300; i++) {
                queue.add(new MediaSession.QueueItem(new MediaDescription.Builder().setMediaId("m" + i).setTitle("song number " + i).build(), i));
            }
            session.setQueue(queue);
            next(hears, "queue 300");
            List<MediaSession.QueueItem> there = screen.getQueue();
            if (there == null || there.size() != 300 || !"m300".contentEquals(there.get(299).getDescription().getMediaId())) throw new AssertionError("the queue");
            screen.getTransportControls().skipToQueueItem(300);
            next(player, "item 300");
            Bundle more = new Bundle();
            more.putInt("n", 5);
            screen.getTransportControls().sendCustomAction("like", more);
            next(player, "custom like 5");
            MediaController.PlaybackInfo sound = screen.getPlaybackInfo();
            if (sound.getMaxVolume() <= 0 || sound.getPlaybackType() != MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL) throw new AssertionError("volume " + sound);
        } finally {
            session.release();
        }
        next(hears, "gone");
        thread.quitSafely();
        return "play, pause, seek, a queue of 300, a key and an action";
    }

    private Playing() {}
}
