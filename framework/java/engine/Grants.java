// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;

import java.util.HashMap;
import java.util.Map;

/**
 * What another app may read or change of what this one keeps although it has no permission for all of it: one address,
 * which somebody who may has given it (FLAG_GRANT_READ_URI_PERMISSION).  As one contact that the person chose for it.
 * It ends with this process.
 */
final class Grants {
    static final int MODES = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private static final Map<String, Map<Uri, Integer>> sGiven = new HashMap<>();

    /** The owner of an address, or null. */
    private static ProviderInfo owner(Uri uri) {
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()) || uri.getAuthority() == null) return null;
        return Packages.sThis.resolveContentProvider(android.content.ContentProvider.getAuthorityWithoutUserId(uri.getAuthority()), 0, 0);
    }

    private static boolean own(ProviderInfo info) {
        return info != null && info.packageName.equals(Packages.sThis.mPackage.packageName);
    }

    /** `from` gives `to` this address of what this app keeps. */
    static void give(String from, String to, Uri uri, int mode) {
        ProviderInfo info = owner(uri);
        if (!own(info)) throw new SecurityException(uri + " is not kept here");
        if (!info.grantUriPermissions && !info.forceUriPermissions) throw new SecurityException(info.name + " lets nobody give what it keeps");
        if (!from.equals(info.packageName) && ((mode & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0 && !may(from, info.readPermission)
                || (mode & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0 && !may(from, info.writePermission))) {
            throw new SecurityException(from + " may not give " + uri);
        }
        synchronized (sGiven) {
            sGiven.computeIfAbsent(to, t -> new HashMap<>()).merge(android.content.ContentProvider.getUriWithoutUserId(uri), mode & MODES, (a, b) -> a | b);
        }
        Main.step(to + " gets one address of " + info.name + " from " + from);
    }

    private static boolean may(String app, String permission) {
        return permission == null || Permissions.check(app, permission) == PackageManager.PERMISSION_GRANTED;
    }

    static void take(String app, Uri uri, int mode) {
        synchronized (sGiven) {
            for (Map.Entry<String, Map<Uri, Integer>> one : sGiven.entrySet()) {
                if (app == null || app.equals(one.getKey())) one.getValue().computeIfPresent(uri, (u, had) -> (had & ~mode) == 0 ? null : had & ~mode);
            }
        }
    }

    /** Whether the app was given anything of this provider. */
    static boolean any(String app, String authority) {
        synchronized (sGiven) {
            for (Uri uri : sGiven.getOrDefault(app, Map.of()).keySet()) if (authority.equals(uri.getAuthority())) return true;
            return false;
        }
    }

    static int check(Uri uri, int user, int mode) {
        if (user == android.os.Process.myUid() || user == Main.UID || user == 0 || user == android.os.Process.SYSTEM_UID) return PackageManager.PERMISSION_GRANTED;
        String[] names = android.os.Process.isIsolatedUid(user) ? null : Packages.sThis.getPackagesForUid(user);
        if (names == null || uri == null) return PackageManager.PERMISSION_DENIED;
        Uri plain = android.content.ContentProvider.getUriWithoutUserId(uri);
        synchronized (sGiven) {
            for (String name : names) {
                int had = sGiven.getOrDefault(name, Map.of()).getOrDefault(plain, 0);
                if ((mode & MODES) != 0 && (had & mode & MODES) == (mode & MODES)) return PackageManager.PERMISSION_GRANTED;
            }
        }
        return PackageManager.PERMISSION_DENIED;
    }

    /** An app gives something of its own, or what it got: whoever keeps it writes that down. */
    static void pass(String to, Uri uri, int mode) {
        ProviderInfo info = owner(uri);
        if (info == null || (mode & MODES) == 0) return;
        if (own(info)) give(info.packageName, to, uri, mode);
        else if (Guests.keeps(Installed.get(info.packageName))) Door.grant(info.packageName, to, uri, mode & MODES);
    }

    private Grants() {}
}
