// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.database.IContentObserver;
import android.net.Uri;
import android.os.IBinder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IContentService: who wants to know when the data of a provider changes.  All of them are in this process; the keepers
 * of what all apps share tell all that are open (Door.changed).
 */
@Kin.Shared
final class Content {
    private static final int LEAF_ONLY = 1 << 1;  // ContentResolver.NOTIFY_SKIP_NOTIFY_FOR_DESCENDANTS

    private static final class Wish {
        final Uri uri;
        final boolean below;  // also what is inside of it
        final IContentObserver observer;

        Wish(Uri uri, boolean below, IContentObserver observer) {
            this.uri = uri;
            this.below = below;
            this.observer = observer;
        }

        /** As ContentService.ObserverNode: the thing itself, what holds it, and all that is in it. */
        boolean wants(Uri changed, int flags) {
            return covers(uri, below, changed, flags);
        }
    }

    static boolean covers(Uri uri, boolean below, Uri changed, int flags) {
        if (!String.valueOf(uri.getAuthority()).equals(changed.getAuthority())) return false;
        List<String> mine = uri.getPathSegments(), other = changed.getPathSegments();
        int both = Math.min(mine.size(), other.size());
        if (!mine.subList(0, both).equals(other.subList(0, both))) return false;
        if (mine.size() < other.size()) return below;
        return mine.size() > other.size() || !below || (flags & LEAF_ONLY) == 0;
    }

    private final Map<IBinder, List<Wish>> mWishes = new LinkedHashMap<>();
    static Content sThis;

    Content() {
        sThis = this;
    }

    /** One of the keepers says it of what is its own. */
    void heard(String app, Uri[] uris, int flags) {
        if (!Guests.keeps(Installed.get(app))) throw new SecurityException(app + " keeps nothing for others");
        for (Uri uri : uris) {
            android.content.pm.ProviderInfo info = Packages.sThis.resolveContentProvider(uri.getAuthority(), 0, 0);
            if (info == null || !info.packageName.equals(app)) throw new SecurityException(uri + " is not of " + app);
        }
        tell(uris, null, true, flags);
    }

    synchronized void registerContentObserver(Uri uri, boolean below, IContentObserver observer, int user, int target) {
        if (uri == null || observer == null) throw new IllegalArgumentException("You must pass a valid uri and observer");
        mWishes.computeIfAbsent(observer.asBinder(), b -> new ArrayList<>()).add(new Wish(uri, below, observer));
    }

    synchronized void unregisterContentObserver(IContentObserver observer) {
        if (observer == null) throw new IllegalArgumentException("You must pass a valid observer");
        mWishes.remove(observer.asBinder());
    }

    void notifyChange(Uri[] uris, IContentObserver from, boolean self, int flags, int user, int target, String app) {
        tell(uris, from, self, flags);
        if (Guests.keeps(Installed.get(Packages.sThis.mPackage.packageName))) {
            Door.changed(uris, flags);
            Dates.changed();
        }
    }

    private void tell(Uri[] uris, IContentObserver from, boolean self, int flags) {
        Map<IBinder, List<Uri>> told = new LinkedHashMap<>();
        Map<IBinder, IContentObserver> who = new LinkedHashMap<>();
        IBinder own = from == null ? null : from.asBinder();
        synchronized (this) {
            for (Map.Entry<IBinder, List<Wish>> one : mWishes.entrySet()) {
                if (one.getKey() == own && !self) continue;
                for (Uri uri : uris) {
                    for (Wish wish : one.getValue()) {
                        if (uri == null || !wish.wants(uri, flags)) continue;
                        told.computeIfAbsent(one.getKey(), b -> new ArrayList<>()).add(uri);
                        who.put(one.getKey(), wish.observer);
                        break;
                    }
                }
            }
        }
        Jobs.sThis.changed(uris, flags);
        told.forEach((binder, all) -> {
            try {
                who.get(binder).onChangeEtc(binder == own, all.toArray(new Uri[0]), flags, 0);
            } catch (Exception e) {
                System.err.println("engine: an observer failed: " + e);
            }
        });
    }
}
