// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityThread;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.Rating;
import android.media.session.IActiveSessionsListener;
import android.media.session.ISession;
import android.media.session.ISessionCallback;
import android.media.session.ISessionController;
import android.media.session.ISessionControllerCallback;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.ParcelableListBinder;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ISessionManager: what an app plays, and who may say "play" or "next" to it.  The buttons of the app itself often do so by
 * this way, and so do the notification, the keys of a keyboard or of headphones, and the controls of Windows (runtime/media.cc).
 */
final class Sessions {
    private static final List<Session> sAll = new ArrayList<>();  // the one that was used last is the first
    private static final List<IActiveSessionsListener> sListeners = new CopyOnWriteArrayList<>();

    private interface Tell {
        void run(ISessionControllerCallback one) throws RemoteException;
    }

    private interface Ask {
        void run(ISessionCallback app) throws RemoteException;
    }

    /** `other`: the system plays in the name of that app. */
    ISession createSession(String app, String other, ISessionCallback callback, String tag, Bundle info, int user) {
        Session session = new Session(app, callback, tag, info == null ? null : new Bundle(info));
        synchronized (sAll) {
            sAll.add(session);
        }
        return session.mSide = Services.make(ISession.class, session);
    }

    // ---------------------------------------------------------------- who asks for all of them
    /** On a phone only an app that the person lets read notifications may see what others play.  Here it sees what is its own. */
    List<MediaSession.Token> getSessions(ComponentName listener, int user, String only) {
        if (!Listeners.any() && Permissions.check("android.permission.MEDIA_CONTENT_CONTROL") != 0) {
            throw new SecurityException("Missing permission to control media.");
        }
        return only == null || only.equals(Packages.sThis.mApp.packageName) ? active() : new ArrayList<>();
    }

    void addSessionsListener(IActiveSessionsListener listener, ComponentName whose, int user, String only) {
        getSessions(whose, user, only);
        sListeners.add(listener);
    }

    void removeSessionsListener(IActiveSessionsListener listener) {
        sListeners.removeIf(one -> one.asBinder() == listener.asBinder());
    }

    private static List<MediaSession.Token> active() {
        List<MediaSession.Token> all = new ArrayList<>();
        synchronized (sAll) {
            for (Session one : sAll) if (one.mActive) all.add(new MediaSession.Token(Process.myUid(), one.mController));
        }
        return all;
    }

    private static void activeChanged() {
        List<MediaSession.Token> all = active();
        for (IActiveSessionsListener listener : sListeners) try {
            listener.onActiveSessionsChanged(all);
        } catch (Exception e) {  // (its process has ended)
            sListeners.remove(listener);
        }
    }

    boolean isTrusted(String app, int process, int user) {
        return user == Process.myUid() || user == Process.SYSTEM_UID;
    }

    MediaSession.Token getMediaKeyEventSession(String app) {
        Session one = first();
        return one == null ? null : new MediaSession.Token(Process.myUid(), one.mController);
    }

    String getMediaKeyEventSessionPackageName(String app) {
        Session one = first();
        return one == null ? "" : one.mApp;
    }

    // ---------------------------------------------------------------- keys
    void dispatchMediaKeyEvent(String app, boolean system, KeyEvent event, boolean awake) {
        key(event);
    }

    /** What plays hears it, or else what the app used last. */
    private static void key(KeyEvent event) {
        key(first(), event);
    }

    private static void key(Session one, KeyEvent event) {
        if (one == null) {
            Main.step("a key for media, and nothing plays: " + event.getKeyCode());
            return;
        }
        Main.step("a key for media: " + KeyEvent.keyCodeToString(event.getKeyCode()) + " for " + one.mTag);
        one.ask(cb -> cb.onMediaButton("android", Process.myPid(), Process.SYSTEM_UID, button(event), 0, null));
    }

    private static Intent button(KeyEvent event) {
        return new Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, event);
    }

    void dispatchAdjustVolume(String app, String other, int stream, int delta, int flags) {
        AudioManager audio = audio();
        audio.adjustStreamVolume(stream < 0 ? AudioManager.STREAM_MUSIC : stream, delta, flags);
    }

    private static AudioManager audio() {
        return (AudioManager) ActivityThread.currentApplication().getSystemService(android.content.Context.AUDIO_SERVICE);
    }

    private static Session first() {
        synchronized (sAll) {
            for (Session one : sAll) if (one.mActive && one.plays()) return one;
            for (Session one : sAll) if (one.mActive) return one;
            return null;
        }
    }

    // ---------------------------------------------------------------- the controls of Windows
    private static final int PLAY = 1, PAUSE = 2, STOP = 4, NEXT = 8, PREVIOUS = 16, FORWARD = 32, BACK = 64;  // as in runtime/media.cc
    private static final int NOTHING = 0, STOPPED = 2, PLAYS = 3, PAUSED = 4;  // Windows.Media.MediaPlaybackStatus
    private static final int[] KEYS = {KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_RECORD,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS};
    private static final Runnable sTell = Sessions::tell;
    private static String sTold = "";
    private static Bitmap sPicture;
    private static byte[] sPng = {};

    /** Somebody pressed a button there, or a key for media: SystemMediaTransportControlsButton. */
    static void pressed(int button) {
        pressed(first(), button);
    }

    static final int GO = 0, HOLD = 1, AFTER = 6, BEFORE = 7;  // of KEYS

    /** The buttons for what plays now, in their order. */
    static int[] now() {
        Session one = first();
        PlaybackState state = one == null ? null : one.mState;
        if (state == null || state.getState() == PlaybackState.STATE_NONE) return new int[0];
        int can = buttons(state), middle = one.plays() ? HOLD : GO;
        List<Integer> all = new ArrayList<>();
        if ((can & PREVIOUS) != 0) all.add(BEFORE);
        if ((can & (middle == HOLD ? PAUSE : PLAY)) != 0) all.add(middle);
        if ((can & NEXT) != 0) all.add(AFTER);
        return all.stream().mapToInt(Integer::intValue).toArray();
    }

    private static void pressed(Session one, int button) {
        if (button < 0 || button >= KEYS.length) return;
        long now = SystemClock.uptimeMillis();
        for (int action = 0; action < 2; action++) key(one, new KeyEvent(now, now, action, KEYS[button], 0));
    }

    // ---------------------------------------------------------------- the panel of the home screen (home/java/engine/home/Player.java)
    static final int BUTTON = -100;  // and below: these buttons, among what a person chooses of a notification

    /** The one that a notification is about, or null. */
    private static Session of(android.app.Notification notice) {
        Object token = notice.extras.getParcelable(android.app.Notification.EXTRA_MEDIA_SESSION);
        if (!(token instanceof MediaSession.Token its)) return null;
        synchronized (sAll) {
            for (Session one : sAll) if (its.getBinder() != null && its.getBinder().asBinder() == one.mController.asBinder()) return one;
        }
        return null;
    }

    /** Somebody pressed one there. */
    static void pressed(android.app.Notification notice, int button) {
        pressed(of(notice), button);
    }

    static org.json.JSONObject card(android.app.Notification notice) throws org.json.JSONException {
        Session one = of(notice);
        PlaybackState state = one == null ? null : one.mState;
        if (state == null || state.getState() == PlaybackState.STATE_NONE) return null;
        MediaMetadata song = one.mSong;
        Bitmap cover = cover(song);
        if (cover != one.mCover) {
            one.mCover = cover;
            one.mSmall = cover == null ? null : android.util.Base64.encodeToString(Notices.small(cover, 180), android.util.Base64.NO_WRAP);
        }
        return new org.json.JSONObject().put("active", one.plays()).put("can", buttons(state)).put("title", title(song)).put("artist", artist(song))
                .put("long", song == null ? 0 : song.getLong(MediaMetadata.METADATA_KEY_DURATION)).put("at", place(state)).put("since", System.currentTimeMillis())
                .put("speed", (double) state.getPlaybackSpeed()).put("cover", one.mSmall);
    }

    static Bundle read(org.json.JSONObject from) throws org.json.JSONException {
        Bundle song = new Bundle();
        song.putBoolean("plays", from.getBoolean("active"));
        song.putInt("can", from.getInt("can"));
        song.putString("title", from.getString("title"));
        song.putString("artist", from.getString("artist"));
        song.putLong("long", from.getLong("long"));
        song.putLong("at", from.getLong("at"));
        song.putLong("since", from.getLong("since"));
        song.putFloat("speed", (float) from.getDouble("speed"));
        if (from.has("cover")) {
            byte[] cover = android.util.Base64.decode(from.getString("cover"), 0);
            song.putParcelable("cover", android.graphics.BitmapFactory.decodeByteArray(cover, 0, cover.length));
        }
        return song;
    }

    /** Where it is now, in thousandths of a second. */
    private static long place(PlaybackState state) {
        if (!state.isActive() || state.getLastPositionUpdateTime() == 0) return Math.max(0, state.getPosition());
        return Math.max(0, state.getPosition() + (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed()));
    }

    /** Whether the panel shows something else now than it would by itself: it knows how a song goes on. */
    private static boolean news() {
        List<Session> all;
        synchronized (sAll) {
            all = new ArrayList<>(sAll);
        }
        boolean news = false;
        for (Session one : all) {
            PlaybackState state = one.mState;
            if (state == null) continue;
            String sign = state.getState() + " " + buttons(state) + " " + title(one.mSong) + "\n" + artist(one.mSong) + "\n" + System.identityHashCode(cover(one.mSong));
            float speed = state.getPlaybackSpeed();
            long begin = one.plays() && speed > 0 ? System.currentTimeMillis() - (long) (place(state) / speed) : -place(state);
            if (sign.equals(one.mSign) && Math.abs(begin - one.mBegin) < 1500) continue;
            one.mSign = sign;
            one.mBegin = begin;
            news = true;
        }
        return news;
    }

    private static int buttons(PlaybackState state) {
        long can = state.getActions();
        boolean both = (can & PlaybackState.ACTION_PLAY_PAUSE) != 0;
        int buttons = 0;
        if (both || (can & PlaybackState.ACTION_PLAY) != 0) buttons |= PLAY;
        if (both || (can & PlaybackState.ACTION_PAUSE) != 0) buttons |= PAUSE;
        if ((can & PlaybackState.ACTION_STOP) != 0) buttons |= STOP;
        if ((can & PlaybackState.ACTION_SKIP_TO_NEXT) != 0) buttons |= NEXT;
        if ((can & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0) buttons |= PREVIOUS;
        if ((can & PlaybackState.ACTION_FAST_FORWARD) != 0) buttons |= FORWARD;
        if ((can & PlaybackState.ACTION_REWIND) != 0) buttons |= BACK;
        return buttons;
    }

    private static String title(MediaMetadata song) {
        String title = song == null ? "" : words(song, MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE);
        return title.isEmpty() ? String.valueOf(Packages.sThis.mApp.loadLabel(ActivityThread.currentApplication().getPackageManager())) : title;
    }

    private static String artist(MediaMetadata song) {
        return song == null ? "" : words(song, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
    }

    private static Bitmap cover(MediaMetadata song) {
        Bitmap picture = null;
        for (String key : new String[] {MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON}) {
            if (picture == null && song != null) picture = song.getBitmap(key);
        }
        return picture;
    }

    /** (Apps tell their place in a song many times in a second, and Windows wants to know only what is new.) */
    private static void changed() {
        Main.handler().removeCallbacks(sTell);
        Main.handler().postDelayed(sTell, 100);
    }

    private static void tell() {
        if (news()) Notices.plays();
        Session one = first();
        PlaybackState state = one == null ? null : one.mState;
        int status = one == null || state == null || state.getState() == PlaybackState.STATE_NONE ? NOTHING : one.plays() ? PLAYS
                : state.getState() == PlaybackState.STATE_STOPPED || state.getState() == PlaybackState.STATE_ERROR ? STOPPED : PAUSED;
        String title = "", artist = "";
        int buttons = 0;
        Bitmap picture = null;
        if (status != NOTHING) {
            buttons = buttons(state);
            title = title(one.mSong);
            artist = artist(one.mSong);
            picture = cover(one.mSong);
        }
        if (picture != sPicture) {
            sPicture = picture;
            sPng = picture == null ? new byte[0] : Notices.small(picture, 300);
        }
        if (Pip.on()) Layers.later();
        String told = status + " " + buttons + " " + title + "\n" + artist + "\n" + System.identityHashCode(picture);
        if (told.equals(sTold) || status == NOTHING && sTold.isEmpty()) return;
        sTold = told;
        Main.step("what plays: " + status + " " + title + " / " + artist);
        Desktop.plays(status, buttons, title, artist, sPng);
    }

    private static String words(MediaMetadata song, String... keys) {
        for (String key : keys) {
            CharSequence words = song.getText(key);
            if (words != null && words.length() > 0) return words.toString();
        }
        return "";
    }

    // ---------------------------------------------------------------- one of them: ISession, the side of the app that plays
    private static final class Session {
        final String mApp, mTag;
        final Bundle mInfo;
        final ISessionCallback mPlayer;
        final ISessionController mController = Services.make(ISessionController.class, new Controller(this));
        final List<ISessionControllerCallback> mHear = new CopyOnWriteArrayList<>();
        ISession mSide;
        volatile boolean mActive, mGone;
        volatile PlaybackState mState;
        volatile MediaMetadata mSong;
        volatile List<MediaSession.QueueItem> mQueue;
        volatile CharSequence mQueueTitle;
        volatile Bundle mExtras;
        volatile int mFlags, mRating, mKind = MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL, mControl, mMost, mVolume;
        volatile String mControlId;
        volatile AudioAttributes mSound = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build();
        volatile PendingIntent mScreen;
        Bitmap mCover;  // the last one that the panel got, and as text
        String mSmall, mSign;
        long mBegin;

        Session(String app, ISessionCallback player, String tag, Bundle info) {
            mApp = app;
            mPlayer = player;
            mTag = tag;
            mInfo = info;
        }

        private boolean plays() {
            PlaybackState state = mState;
            return state != null && state.isActive();
        }

        private void ask(Ask what) {
            if (mGone) return;
            try {
                what.run(mPlayer);
            } catch (RemoteException e) {
                System.err.println("engine: what plays does not hear: " + e);
            }
        }

        private void say(Tell what) {
            for (ISessionControllerCallback one : mHear) try {
                what.run(one);
            } catch (RemoteException e) {
                mHear.remove(one);  // (its process has ended)
            }
        }

        private void first() {
            synchronized (sAll) {
                if (sAll.remove(this)) sAll.add(0, this);
            }
        }

        ISessionController getController() {
            return mController;
        }

        void sendEvent(String event, Bundle data) {
            say(one -> one.onEvent(event, data));
        }

        void setFlags(int flags) {
            mFlags = flags;
        }

        void setActive(boolean active) {
            if (mActive == active) return;
            mActive = active;
            if (active) first();
            changed();
            activeChanged();
        }

        // (These would begin an app that has ended when a key is pressed.  Here a key goes to what is open.)
        void setMediaButtonReceiver(PendingIntent receiver) {}

        void setMediaButtonBroadcastReceiver(ComponentName receiver) {}

        void setLaunchPendingIntent(PendingIntent screen) {
            mScreen = screen;
        }

        void destroySession() {
            if (mGone) return;
            mGone = true;
            boolean active = mActive;
            mActive = false;
            synchronized (sAll) {
                sAll.remove(this);
            }
            say(ISessionControllerCallback::onSessionDestroyed);
            mHear.clear();
            changed();
            if (active) activeChanged();
        }

        void setMetadata(MediaMetadata song, long duration, String description) {
            mSong = song;
            say(one -> one.onMetadataChanged(song));
            changed();
        }

        void setPlaybackState(PlaybackState state) {
            boolean before = plays();
            mState = state;
            if (!before && plays()) first();
            say(one -> one.onPlaybackStateChanged(state));
            changed();
        }

        void resetQueue() {
            mQueue = null;
            say(one -> one.onQueueChanged(null));
        }

        IBinder getBinderForSetQueue() {
            return new ParcelableListBinder(MediaSession.QueueItem.class, list -> {
                mQueue = (List<MediaSession.QueueItem>) list;
                say(one -> one.onQueueChanged(queue()));
            });
        }

        private android.content.pm.ParceledListSlice queue() {
            List<MediaSession.QueueItem> queue = mQueue;
            return queue == null ? null : new android.content.pm.ParceledListSlice(queue);
        }

        void setQueueTitle(CharSequence title) {
            mQueueTitle = title;
            say(one -> one.onQueueTitleChanged(title));
        }

        void setExtras(Bundle extras) {
            mExtras = extras == null ? null : new Bundle(extras);
            say(one -> one.onExtrasChanged(extras));
        }

        void setRatingType(int type) {
            mRating = type;
        }

        void setPlaybackToLocal(AudioAttributes sound) {
            mKind = MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL;
            mSound = sound;
            say(one -> one.onVolumeInfoChanged(volume()));
        }

        void setPlaybackToRemote(int control, int most, String id) {
            mKind = MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE;
            mControl = control;
            mMost = most;
            mControlId = id;
            say(one -> one.onVolumeInfoChanged(volume()));
        }

        void setCurrentVolume(int volume) {
            mVolume = volume;
            say(one -> one.onVolumeInfoChanged(volume()));
        }

        private MediaController.PlaybackInfo volume() {
            if (mKind == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
                return new MediaController.PlaybackInfo(mKind, mControl, mMost, mVolume, mSound, mControlId);
            }
            AudioManager audio = audio();
            return new MediaController.PlaybackInfo(mKind, android.media.VolumeProvider.VOLUME_CONTROL_ABSOLUTE,
                    audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), audio.getStreamVolume(AudioManager.STREAM_MUSIC), mSound, null);
        }
    }

    // ---------------------------------------------------------------- ISessionController, the side of whoever says "play"
    private static final class Controller {
        private final Session mOf;

        Controller(Session of) {
            mOf = of;
        }

        private static int user() {
            return Services.caller();
        }

        private static int process() {
            return android.os.Binder.getCallingPid();
        }

        void sendCommand(String app, String command, Bundle more, ResultReceiver back) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onCommand(app, process, user, command, more, back));
        }

        boolean sendMediaButton(String app, KeyEvent event) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onMediaButtonFromController(app, process, user, button(event)));
            return true;
        }

        void registerCallback(String app, ISessionControllerCallback callback) {
            if (mOf.mGone) {
                try {
                    callback.onSessionDestroyed();
                } catch (Exception e) {
                    Main.step("nobody hears of the end of what played: " + e);
                }
                return;
            }
            unregisterCallback(callback);
            mOf.mHear.add(callback);
        }

        void unregisterCallback(ISessionControllerCallback callback) {
            mOf.mHear.removeIf(one -> one.asBinder() == callback.asBinder());
        }

        String getPackageName() {
            return mOf.mApp;
        }

        String getTag() {
            return mOf.mTag;
        }

        Bundle getSessionInfo() {
            return mOf.mInfo;
        }

        PendingIntent getLaunchPendingIntent() {
            return mOf.mScreen;
        }

        long getFlags() {
            return mOf.mFlags;
        }

        MediaController.PlaybackInfo getVolumeAttributes() {
            return mOf.volume();
        }

        void adjustVolume(String app, String other, int direction, int flags) {
            if (mOf.mKind == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
                int process = process(), user = user();
                mOf.ask(cb -> cb.onAdjustVolume(app, process, user, direction));
                return;
            }
            audio().adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, flags);
        }

        void setVolumeTo(String app, String other, int value, int flags) {
            if (mOf.mKind == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
                int process = process(), user = user();
                mOf.ask(cb -> cb.onSetVolumeTo(app, process, user, value));
                return;
            }
            audio().setStreamVolume(AudioManager.STREAM_MUSIC, value, flags);
        }

        void prepare(String app) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onPrepare(app, process, user));
        }

        void prepareFromMediaId(String app, String id, Bundle more) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onPrepareFromMediaId(app, process, user, id, more));
        }

        void prepareFromSearch(String app, String words, Bundle more) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onPrepareFromSearch(app, process, user, words, more));
        }

        void prepareFromUri(String app, Uri uri, Bundle more) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onPrepareFromUri(app, process, user, uri, more));
        }

        void play(String app) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onPlay(app, process, user));
        }

        void playFromMediaId(String app, String id, Bundle more) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onPlayFromMediaId(app, process, user, id, more));
        }

        void playFromSearch(String app, String words, Bundle more) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onPlayFromSearch(app, process, user, words, more));
        }

        void playFromUri(String app, Uri uri, Bundle more) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onPlayFromUri(app, process, user, uri, more));
        }

        void skipToQueueItem(String app, long id) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onSkipToTrack(app, process, user, id));
        }

        void pause(String app) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onPause(app, process, user));
        }

        void stop(String app) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onStop(app, process, user));
        }

        void next(String app) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onNext(app, process, user));
        }

        void previous(String app) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onPrevious(app, process, user));
        }

        void fastForward(String app) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onFastForward(app, process, user));
        }

        void rewind(String app) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onRewind(app, process, user));
        }

        void seekTo(String app, long place) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onSeekTo(app, process, user, place));
        }

        void rate(String app, Rating rating) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onRate(app, process, user, rating));
        }

        void setPlaybackSpeed(String app, float speed) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onSetPlaybackSpeed(app, process, user, speed));
        }

        void sendCustomAction(String app, String action, Bundle more) {
            int process = process(), user = user();
            mOf.ask(cb -> cb.onCustomAction(app, process, user, action, more));
        }

        MediaMetadata getMetadata() {
            return mOf.mSong;
        }

        /** The place in the song is that of this moment, and not of when the app said it. */
        PlaybackState getPlaybackState() {
            PlaybackState state = mOf.mState;
            MediaMetadata song = mOf.mSong;
            long now = SystemClock.elapsedRealtime(), then = state == null ? 0 : state.getLastPositionUpdateTime();
            if (then <= 0 || state.getState() != PlaybackState.STATE_PLAYING && state.getState() != PlaybackState.STATE_FAST_FORWARDING
                    && state.getState() != PlaybackState.STATE_REWINDING) return state;
            long place = Math.max(0, state.getPosition() + (long) (state.getPlaybackSpeed() * (now - then)));
            long whole = song == null ? 0 : song.getLong(MediaMetadata.METADATA_KEY_DURATION);
            return new PlaybackState.Builder(state).setState(state.getState(), whole > 0 ? Math.min(place, whole) : place, state.getPlaybackSpeed(), now).build();
        }

        android.content.pm.ParceledListSlice getQueue() {
            return mOf.queue();
        }

        CharSequence getQueueTitle() {
            return mOf.mQueueTitle;
        }

        Bundle getExtras() {
            return mOf.mExtras;
        }

        int getRatingType() {
            return mOf.mRating;
        }
    }
}
