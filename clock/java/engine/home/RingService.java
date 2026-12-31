// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Something rings: the sound, and the notification that opens the screen for it. */
public final class RingService extends Service {
    static final String WHAT = "what", END = "engine.clock.END", SNOOZE = "engine.clock.SNOOZE", MORE = "engine.clock.MORE";
    private static final String CHANNEL = "rings";
    private static final int NOTICE = 1;

    /** The one that rings now, or null; and who wants to hear when that changes (the screen). */
    static RingService sThis;
    static Runnable sChanged;

    final List<Kept.Alarm> alarms = new ArrayList<>();
    final List<Kept.Timer> timers = new ArrayList<>();
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mNobody = this::nobody, mLouder = this::louder;
    private MediaPlayer mPlayer;
    private ToneGenerator mTone;
    private float mVolume;

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String action = intent.getAction();
        if (action != null) {
            if (sThis == null) stopSelf();  // (a button of a notification from before)
            else if (END.equals(action)) end();
            else if (SNOOZE.equals(action)) snooze();
            else if (MORE.equals(action)) more();
            return START_REDELIVER_INTENT;
        }
        sThis = this;
        for (String what : intent.getStringArrayListExtra(WHAT)) {
            int number = Integer.parseInt(what.substring(6));
            if (what.startsWith("alarm ")) {
                for (Kept.Alarm a : Kept.alarms(this)) if (a.id == number && alarms.stream().noneMatch(b -> b.id == number)) alarms.add(a);
            } else {
                for (Kept.Timer t : Kept.timers(this)) if (t.id == number && timers.stream().noneMatch(b -> b.id == number)) timers.add(t);
            }
        }
        getSystemService(NotificationManager.class).createNotificationChannel(channel());
        startForeground(NOTICE, notice());
        if (alarms.isEmpty() && timers.isEmpty()) {  // (it was deleted in this moment)
            finish();
            return START_REDELIVER_INTENT;
        }
        System.err.println("clock: rings: " + title());
        sound();
        mHandler.removeCallbacks(mNobody);
        mHandler.postDelayed(mNobody, Rings.LATE);
        if (ClockActivity.sSeen != null) ClockActivity.sSeen.startActivity(new Intent(this, RingActivity.class));
        if (sChanged != null) sChanged.run();
        return START_REDELIVER_INTENT;
    }

    private NotificationChannel channel() {
        NotificationChannel channel = new NotificationChannel(CHANNEL, getString(R.string.alarms), NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(null, null);  // (the sound is played here, as long as nobody stops it)
        channel.setBypassDnd(true);
        return channel;
    }

    String title() {
        for (Kept.Alarm a : alarms) if (!a.name.isEmpty()) return a.name;
        for (Kept.Timer t : timers) if (!t.name.isEmpty()) return t.name;
        return getString(alarms.isEmpty() ? R.string.time_is_up : R.string.alarm);
    }

    private Notification notice() {
        PendingIntent screen = PendingIntent.getActivity(this, 1, new Intent(this, RingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL).setSmallIcon(alarms.isEmpty() ? R.drawable.sand : R.drawable.alarm).setContentTitle(title())
                .setContentText(Rings.hour(this, System.currentTimeMillis())).setCategory(Notification.CATEGORY_ALARM).setOngoing(true)
                .setContentIntent(screen).setFullScreenIntent(screen, true).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (!alarms.isEmpty()) b.addAction(button(R.string.snooze, SNOOZE));
        else b.addAction(button(R.string.one_minute_more, MORE));
        return b.addAction(button(R.string.end_it, END)).build();
    }

    private Notification.Action button(int words, String action) {
        return new Notification.Action.Builder(null, getString(words), PendingIntent.getService(this, 0, new Intent(this, RingService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE)).build();
    }

    // ---- The sound: it begins softly, and is as loud as it gets after half a minute.
    private void sound() {
        silence();
        String wanted = alarms.isEmpty() ? null : alarms.get(alarms.size() - 1).sound;
        if (wanted != null && wanted.isEmpty()) return;
        if (wanted != null && play(Uri.parse(wanted)) || play(Settings.System.DEFAULT_ALARM_ALERT_URI)) return;
        // The file is gone, or this phone has none.  An alarm that nobody hears is none, so the phone makes a sound itself.
        mTone = new ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME);
        mTone.startTone(ToneGenerator.TONE_SUP_RINGTONE);
    }

    private boolean play(Uri sound) {
        MediaPlayer player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            player.setDataSource((Context) this, sound);
            player.setLooping(true);
            player.prepare();
            mPlayer = player;
            mVolume = 0.15f;
            louder();
            player.start();
            return true;
        } catch (IOException | RuntimeException e) {
            System.err.println("clock: cannot play " + sound + ": " + e);
            player.release();
            mPlayer = null;
            return false;
        }
    }

    private void louder() {
        if (mPlayer == null) return;
        mPlayer.setVolume(mVolume, mVolume);
        if (mVolume >= 1) return;
        mVolume = Math.min(1, mVolume + 0.03f);
        mHandler.postDelayed(mLouder, 1000);
    }

    private void silence() {
        mHandler.removeCallbacks(mLouder);
        if (mPlayer != null) mPlayer.release();
        if (mTone != null) mTone.release();
        mPlayer = null;
        mTone = null;
    }

    // ---- What the person does.
    void end() {
        List<Kept.Timer> all = Kept.timers(this);
        for (Kept.Timer mine : timers) {
            all.removeIf(t -> t.id == mine.id && t.once);
            for (Kept.Timer t : all) if (t.id == mine.id && t.ends == 0) t.reset();
        }
        Kept.saveTimers(this, all);
        finish();
    }

    void snooze() {
        List<Kept.Alarm> all = Kept.alarms(this);
        for (Kept.Alarm mine : alarms) {
            for (Kept.Alarm a : all) {
                if (a.id != mine.id) continue;
                a.on = true;
                a.snoozed = System.currentTimeMillis() + Kept.SNOOZE;
            }
        }
        Kept.saveAlarms(this, all);
        end();
    }

    void more() {
        List<Kept.Timer> all = Kept.timers(this);
        for (Kept.Timer mine : timers) {
            for (Kept.Timer t : all) {
                if (t.id != mine.id) continue;
                t.left = 60000;
                t.go();
            }
        }
        Kept.saveTimers(this, all);
        finish();
    }

    /** It rang for a long time, and nobody came. */
    private void nobody() {
        for (Kept.Alarm a : alarms) Rings.missed(this, a.id, System.currentTimeMillis() - Rings.LATE);
        end();
    }

    private void finish() {
        System.err.println("clock: quiet");
        sThis = null;
        silence();
        mHandler.removeCallbacks(mNobody);
        alarms.clear();
        timers.clear();
        Rings.plan(this);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        if (sChanged != null) sChanged.run();
    }

    @Override public void onDestroy() {
        silence();
        mHandler.removeCallbacks(mNobody);
        if (sThis == this) sThis = null;
        if (sChanged != null) sChanged.run();
    }
}
