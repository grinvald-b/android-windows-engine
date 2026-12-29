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

/** IContentService: who wants to know when the data of a provider changes.  All of them are in this process. */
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

    synchronized void registerContentObserver(Uri uri, boolean below, IContentObserver observer, int user, int target) {
        if (uri == null || observer == null) throw new IllegalArgumentException("You must pass a valid uri and observer");
        mWishes.computeIfAbsent(observer.asBinder(), b -> new ArrayList<>()).add(new Wish(uri, below, observer));
    }

    synchronized void unregisterContentObserver(IContentObserver observer) {
        if (observer == null) throw new IllegalArgumentException("You must pass a valid observer");
        mWishes.remove(observer.asBinder());
    }

    void notifyChange(Uri[] uris, IContentObserver from, boolean self, int flags, int user, int target, String app) {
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
