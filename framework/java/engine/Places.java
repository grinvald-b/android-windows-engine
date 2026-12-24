// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Criteria;
import android.location.GnssCapabilities;
import android.location.ILocationCallback;
import android.location.ILocationListener;
import android.location.LastLocationRequest;
import android.location.Location;
import android.location.LocationManager;
import android.location.LocationProvider;
import android.location.LocationRequest;
import android.location.provider.ForwardGeocodeRequest;
import android.location.provider.IGeocodeCallback;
import android.location.provider.ProviderProperties;
import android.location.provider.ReverseGeocodeRequest;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.ICancellationSignal;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.util.ArrayList;
import java.util.List;

/**
 * Where this computer is, as Windows says (runtime/place.cc).  Windows does not tell which of its ways it used, and so
 * all the providers of a phone give the same place.
 */
final class Places {
    static final List<String> FEATURES = List.of(PackageManager.FEATURE_LOCATION, PackageManager.FEATURE_LOCATION_GPS,
            PackageManager.FEATURE_LOCATION_NETWORK);
    private static final List<String> PROVIDERS = List.of(LocationManager.PASSIVE_PROVIDER,
            LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER);
    private static final String FINE = "android.permission.ACCESS_FINE_LOCATION",
            COARSE = "android.permission.ACCESS_COARSE_LOCATION";
    /** Android waits so long at most for one place. */
    private static final long MOST = 30_000;
    /** How exact a place is for an app that may only know about where it is. */
    private static final float ABOUT = 2000;

    /** Somebody who wants to know: one of the last three is there. */
    private static final class Wish {
        String provider;
        LocationRequest request;
        boolean fine;
        ILocationListener listener;
        PendingIntent intent;
        ILocationCallback once;
        long until;
        long last;  // when it got a place, or 0
        Location place;
        int count;
        boolean on = true;  // whether it was told that the provider works

        boolean passive() {
            return provider.equals(LocationManager.PASSIVE_PROVIDER) || request.getIntervalMillis() == LocationRequest.PASSIVE_INTERVAL;
        }

        IBinder key() {
            return listener != null ? listener.asBinder() : once != null ? once.asBinder() : intent.getTarget().asBinder();
        }
    }

    private final List<Wish> mWishes = new ArrayList<>();
    private Handler mHandler;
    private Location mLast;
    private Boolean mOn;

    /** Whether Windows tells programs where this computer is. */
    static boolean on() {
        try {
            return Shell.ask("located").equals("1");
        } catch (IllegalStateException e) {
            if (error(e) != OsConstants.ENOENT) throw e;
            return false;  // there is no Windows (the engine's own tests on Linux)
        }
    }

    private static int error(IllegalStateException e) {
        if (e.getCause() instanceof ErrnoException error) return error.errno;
        throw e;
    }

    // ---- What Android's service demands

    private static boolean has(String permission) {
        return Permissions.check(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean may() {
        return has(FINE) || has(COARSE);
    }

    private static void demand() {
        if (!may()) throw new SecurityException("uid " + android.os.Process.myUid() + " does not have " + COARSE + " or " + FINE + ".");
    }

    private static void known(String provider) {
        if (!PROVIDERS.contains(provider)) throw new IllegalArgumentException("provider \"" + provider + "\" does not exist");
    }

    // ---- Places

    /** The place that Windows gives now; null if it is not known.  A SecurityException: the person or Windows does not allow it. */
    private Location ask() {
        String[] words;
        try {
            words = Shell.ask("place").split(" ");
        } catch (IllegalStateException e) {
            int error = error(e);
            if (error == OsConstants.EACCES) throw new SecurityException("this place is not told");
            if (error == OsConstants.EAGAIN || error == OsConstants.ENODEV || error == OsConstants.ENOENT) return null;
            throw e;
        }
        Location place = new Location(LocationManager.FUSED_PROVIDER);
        place.setLatitude(Double.parseDouble(words[0]));
        place.setLongitude(Double.parseDouble(words[1]));
        place.setAccuracy(Float.parseFloat(words[2]));
        if (!words[3].equals("-")) place.setAltitude(Double.parseDouble(words[3]));
        if (!words[4].equals("-")) place.setVerticalAccuracyMeters(Float.parseFloat(words[4]));
        if (!words[5].equals("-")) place.setBearing(Float.parseFloat(words[5]));
        if (!words[6].equals("-")) place.setSpeed(Float.parseFloat(words[6]));
        long now = System.currentTimeMillis(), when = Math.min(now, Long.parseLong(words[7]));
        place.setTime(when);
        place.setElapsedRealtimeNanos(Math.max(1, SystemClock.elapsedRealtimeNanos() - (now - when) * 1_000_000));
        return place;
    }

    /** A place of its own for each app, as it may change it. */
    private static Location of(Location place, String provider, boolean fine) {
        if (place == null) return null;
        Location own = new Location(place);
        own.setProvider(provider);
        if (fine) return own;
        // The middle of a square of about two kilometres, always the same one.
        double high = ABOUT / 111_000;
        double latitude = Math.max(-90, Math.min(90, (Math.floor(place.getLatitude() / high) + 0.5) * high));
        own.setLatitude(latitude);
        double wide = high / Math.max(0.01, Math.cos(Math.toRadians(latitude)));
        own.setLongitude(Math.max(-180, Math.min(180, (Math.floor(place.getLongitude() / wide) + 0.5) * wide)));
        own.setAccuracy(Math.max(ABOUT, place.getAccuracy()));
        own.removeAltitude();
        own.removeVerticalAccuracy();
        own.removeBearing();
        own.removeSpeed();
        return own;
    }

    Location getLastLocation(String provider, LastLocationRequest request, String name, String tag) {
        demand();
        if (!PROVIDERS.contains(provider)) return null;
        if (!on()) return null;
        Location now = ask();
        synchronized (mWishes) {
            if (now != null) mLast = now;
            return of(mLast, provider, has(FINE));
        }
    }

    // ---- Who wants to know

    private Wish wish(String provider, LocationRequest request) {
        demand();
        known(provider);
        Wish wish = new Wish();
        wish.provider = provider;
        wish.request = request;
        wish.fine = has(FINE);
        long now = SystemClock.elapsedRealtime(), most = request.getDurationMillis();
        wish.until = most > Long.MAX_VALUE - now ? Long.MAX_VALUE : now + most;
        return wish;
    }

    private void add(Wish wish) {
        synchronized (mWishes) {
            mWishes.removeIf(w -> w.key().equals(wish.key()) && w.provider.equals(wish.provider));
            mWishes.add(wish);
            if (mHandler == null) {
                HandlerThread thread = new HandlerThread("places");
                thread.start();
                mHandler = new Handler(thread.getLooper());
            }
            mHandler.removeCallbacks(mLook);
            mHandler.post(mLook);
        }
    }

    private void remove(IBinder key) {
        synchronized (mWishes) {
            mWishes.removeIf(w -> w.key().equals(key));
        }
    }

    void registerLocationListener(String provider, LocationRequest request, ILocationListener listener, String name,
            String tag, String id) {
        Wish wish = wish(provider, request);
        wish.listener = listener;
        add(wish);
    }

    void unregisterLocationListener(ILocationListener listener) {
        remove(listener.asBinder());
    }

    void registerLocationPendingIntent(String provider, LocationRequest request, PendingIntent intent, String name, String tag) {
        Wish wish = wish(provider, request);
        wish.intent = intent;
        add(wish);
    }

    void unregisterLocationPendingIntent(PendingIntent intent) {
        remove(intent.getTarget().asBinder());
    }

    ICancellationSignal getCurrentLocation(String provider, LocationRequest request, ILocationCallback callback, String name,
            String tag, String id) {
        Wish wish = wish(provider, request);
        wish.once = callback;
        wish.until = Math.min(wish.until, SystemClock.elapsedRealtime() + MOST);
        add(wish);
        ICancellationSignal cancel = CancellationSignal.createTransport();
        CancellationSignal.fromTransport(cancel).setOnCancelListener(() -> remove(callback.asBinder()));
        return cancel;
    }

    void requestListenerFlush(String provider, ILocationListener listener, int code) throws android.os.RemoteException {
        known(provider);
        listener.onFlushComplete(code);  // (nothing is kept back here)
    }

    void requestPendingIntentFlush(String provider, PendingIntent intent, int code) {
        known(provider);
        tell(intent, new Intent().putExtra(LocationManager.KEY_FLUSH_COMPLETE, code));
    }

    private static boolean tell(PendingIntent intent, Intent words) {
        try {
            intent.send(android.app.ActivityThread.currentApplication(), 0, words);
            return true;
        } catch (Exception e) {
            if (!(e instanceof PendingIntent.CanceledException)) throw e;
            return false;  // the app does not want it any more
        }
    }

    /** False: nobody is there any more. */
    private static boolean give(Wish wish, Location place) {
        try {
            if (wish.once != null) {
                wish.once.onLocation(place);
                return false;
            }
            if (wish.listener != null) {
                wish.listener.onLocationChanged(new ArrayList<>(List.of(place)), null);
                return true;
            }
        } catch (Exception e) {
            if (!(e instanceof android.os.RemoteException)) throw e;
            return false;  // its process ended
        }
        return tell(wish.intent, new Intent().putExtra(LocationManager.KEY_LOCATION_CHANGED, place));
    }

    private static boolean tell(Wish wish, boolean on) {
        if (wish.once != null) return true;
        if (wish.intent != null) return tell(wish.intent, new Intent().putExtra(LocationManager.KEY_PROVIDER_ENABLED, on));
        try {
            wish.listener.onProviderEnabledChanged(wish.provider, on);
            return true;
        } catch (Exception e) {
            if (!(e instanceof android.os.RemoteException)) throw e;
            return false;
        }
    }

    private final Runnable mLook = this::look;

    /** In the thread of this service, as long as somebody wants to know. */
    private void look() {
        boolean on = on(), wanted;
        synchronized (mWishes) {
            wanted = mWishes.stream().anyMatch(w -> !w.passive());
        }
        Location place = null;
        boolean refused = false;
        if (on && wanted) {
            try {
                place = ask();
            } catch (SecurityException e) {
                refused = true;  // it was taken from the app, or from all programs, right now
            }
        }
        if (mOn != null && mOn != on) {
            Intent mode = new Intent(LocationManager.MODE_CHANGED_ACTION).putExtra(LocationManager.EXTRA_LOCATION_ENABLED, on);
            Intent provider = new Intent(LocationManager.PROVIDERS_CHANGED_ACTION)
                    .putExtra(LocationManager.EXTRA_PROVIDER_NAME, LocationManager.GPS_PROVIDER)
                    .putExtra(LocationManager.EXTRA_PROVIDER_ENABLED, on);
            Main.post(() -> {
                Broadcasts.sThis.tell(mode);
                Broadcasts.sThis.tell(provider);
            });
        }
        mOn = on;
        List<Wish> now;
        synchronized (mWishes) {
            if (place != null) mLast = place;
            now = new ArrayList<>(mWishes);
        }
        List<Wish> done = new ArrayList<>();
        long time = SystemClock.elapsedRealtime(), next = Long.MAX_VALUE;
        for (Wish wish : now) {
            boolean stays = true;
            if (wish.on != on) {
                wish.on = on;
                stays = tell(wish, on);
            }
            if (place != null && time < wish.until && due(wish, place, time)) {
                wish.last = time;
                wish.place = place;
                wish.count++;
                stays = give(wish, of(place, wish.provider, wish.fine)) && wish.count < wish.request.getMaxUpdates();
            } else if (time >= wish.until || wish.once != null && (!on || refused)) {
                if (wish.once != null) give(wish, null);
                stays = false;
            }
            if (!stays) done.add(wish);
            else if (!wish.passive()) next = Math.min(next, wish.last == 0 ? 500 : Math.max(1000, wish.request.getIntervalMillis()));
        }
        synchronized (mWishes) {
            mWishes.removeAll(done);
            // (Somebody new may have come meanwhile, and that one already asked for another look.)
            if (!mWishes.isEmpty() && !mHandler.hasCallbacks(mLook)) {
                mHandler.postDelayed(mLook, !on || refused ? 5000 : Math.min(next, 60_000));
            }
        }
    }

    private static boolean due(Wish wish, Location place, long time) {
        if (wish.last == 0) return true;
        // (A tenth less: the waiting is not exact.)
        long least = Math.min(wish.request.getMinUpdateIntervalMillis(), wish.request.getIntervalMillis());
        if (time - wish.last < least - least / 10) return false;
        return wish.place.distanceTo(place) >= wish.request.getMinUpdateDistanceMeters();
    }

    // ---- The providers

    boolean hasProvider(String provider) {
        return PROVIDERS.contains(provider);
    }

    List<String> getAllProviders() {
        return new ArrayList<>(PROVIDERS);
    }

    List<String> getProviders(Criteria criteria, boolean enabledOnly) {
        List<String> result = new ArrayList<>();
        if (!may() || enabledOnly && !on()) return result;
        for (String name : PROVIDERS) {
            if (criteria == null || LocationProvider.propertiesMeetCriteria(name, getProviderProperties(name), criteria)) result.add(name);
        }
        return result;
    }

    String getBestProvider(Criteria criteria, boolean enabledOnly) {
        List<String> found = getProviders(criteria, enabledOnly);
        if (found.isEmpty()) found = getProviders(null, enabledOnly);
        for (String name : List.of(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (found.contains(name)) return name;
        }
        return found.isEmpty() ? null : found.get(0);
    }

    ProviderProperties getProviderProperties(String provider) {
        if (!PROVIDERS.contains(provider)) return null;
        boolean passive = provider.equals(LocationManager.PASSIVE_PROVIDER), network = provider.equals(LocationManager.NETWORK_PROVIDER);
        return new ProviderProperties.Builder().setHasNetworkRequirement(network)
                .setHasAltitudeSupport(!passive && !network).setHasSpeedSupport(!passive && !network)
                .setHasBearingSupport(!passive && !network)
                .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
                .setAccuracy(network || passive ? ProviderProperties.ACCURACY_COARSE : ProviderProperties.ACCURACY_FINE).build();
    }

    boolean isProviderEnabledForUser(String provider, int user) {
        return PROVIDERS.contains(provider) && on();
    }

    boolean isLocationEnabledForUser(int user) {
        return on();
    }

    // ---- What a computer does not have: the satellites themselves, and a way from places to addresses

    GnssCapabilities getGnssCapabilities() {
        return new GnssCapabilities.Builder().build();
    }

    boolean isGeocodeAvailable() {
        return false;
    }

    void reverseGeocode(ReverseGeocodeRequest request, IGeocodeCallback callback) throws android.os.RemoteException {
        callback.onError(null);
    }

    void forwardGeocode(ForwardGeocodeRequest request, IGeocodeCallback callback) throws android.os.RemoteException {
        callback.onError(null);
    }
}
