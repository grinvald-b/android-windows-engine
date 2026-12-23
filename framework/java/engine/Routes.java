// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.media.IMediaRouter2;
import android.media.MediaRoute2Info;
import android.media.RoutingSessionInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * IMediaRouterService: where sound and pictures go.  There is one place, what Windows plays on; a person chooses
 * another one there.  Android gives every app a place of the system, and those that show a button for casting stop
 * without it.
 */
final class Routes {
    private static final String PROVIDER = "android/engine.Routes", SESSION = "SYSTEM_SESSION";
    private static final int MUSIC = 3;

    private final Audio mAudio;
    private final List<IMediaRouter2> mRouters = new ArrayList<>();

    Routes(Audio audio) {
        mAudio = audio;
    }

    private MediaRoute2Info place() {
        String name = android.content.res.Resources.getSystem().getString(com.android.internal.R.string.default_audio_route_name);
        return new MediaRoute2Info.Builder(MediaRoute2Info.ROUTE_ID_DEFAULT, name)
                .setProviderId(PROVIDER)
                .setSystemRoute(true)
                .setType(MediaRoute2Info.TYPE_BUILTIN_SPEAKER)
                .addFeature(MediaRoute2Info.FEATURE_LIVE_AUDIO)
                .addFeature(MediaRoute2Info.FEATURE_LIVE_VIDEO)
                .addFeature(MediaRoute2Info.FEATURE_LOCAL_PLAYBACK)
                .setConnectionState(MediaRoute2Info.CONNECTION_STATE_CONNECTED)
                .setVolumeHandling(MediaRoute2Info.PLAYBACK_VOLUME_VARIABLE)
                .setVolumeMax(mAudio.getStreamMaxVolume(MUSIC))
                .setVolume(mAudio.getStreamVolume(MUSIC))
                .build();
    }

    List<MediaRoute2Info> getSystemRoutes(String app, boolean proxy) {
        return new ArrayList<>(List.of(place()));
    }

    RoutingSessionInfo getSystemSessionInfo() {
        return new RoutingSessionInfo.Builder(SESSION, "")
                .setSystemSession(true)
                .addSelectedRoute(MediaRoute2Info.ROUTE_ID_DEFAULT)
                .setProviderId(PROVIDER)
                .setVolumeHandling(MediaRoute2Info.PLAYBACK_VOLUME_VARIABLE)
                .setVolumeMax(mAudio.getStreamMaxVolume(MUSIC))
                .setVolume(mAudio.getStreamVolume(MUSIC))
                .build();
    }

    RoutingSessionInfo getSystemSessionInfoForPackage(String caller, String app) {
        return new RoutingSessionInfo.Builder(getSystemSessionInfo()).setClientPackageName(app).build();
    }

    synchronized void registerRouter2(IMediaRouter2 router, String app) {
        mRouters.add(router);
    }

    synchronized void unregisterRouter2(IMediaRouter2 router) {
        mRouters.removeIf(one -> one.asBinder() == router.asBinder());
    }

    /** Only apps have other places, and none of them runs here for others. */
    void requestCreateSessionWithRouter2(IMediaRouter2 router, int request, long manager, RoutingSessionInfo old,
            MediaRoute2Info place, android.media.RoutingChangeInfo change, android.os.Bundle hints) {
        router.notifySessionCreated(request, null);
    }

    void setSessionVolumeWithRouter2(IMediaRouter2 router, String session, int volume) {
        volume(volume);
    }

    void setRouteVolumeWithRouter2(IMediaRouter2 router, MediaRoute2Info place, int volume) {
        volume(volume);
    }

    void requestSetVolume(android.media.IMediaRouterClient client, String place, int volume) {
        volume(volume);
    }

    void requestUpdateVolume(android.media.IMediaRouterClient client, String place, int direction) {
        volume(mAudio.getStreamVolume(MUSIC) + direction);
    }

    private void volume(int volume) {
        mAudio.setStreamVolume(MUSIC, volume, 0, null);
        List<IMediaRouter2> routers;
        synchronized (this) {
            routers = new ArrayList<>(mRouters);
        }
        for (IMediaRouter2 router : routers) {
            try {
                router.notifyRoutesUpdated(getSystemRoutes(null, false));
                router.notifySessionInfoChanged(getSystemSessionInfo());
            } catch (Exception e) {
                if (router.asBinder().isBinderAlive()) throw new IllegalStateException(e);
                unregisterRouter2(router);  // its process is no more
            }
        }
    }
}
