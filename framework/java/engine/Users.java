// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.pm.UserInfo;
import android.content.pm.UserProperties;
import android.os.Bundle;
import android.os.UserHandle;

import java.util.List;

/** IUserManager, IRestrictionsManager and what ILauncherApps says of users: there is one user, who is at work. */
final class Users {
    private static final int ONE = 0;

    private static boolean known(int user) {
        return user == ONE || user == UserHandle.USER_CURRENT;
    }

    boolean isUserUnlocked(int user) {
        return true;
    }

    boolean isUserUnlockingOrUnlocked(int user) {
        return true;
    }

    boolean isUserRunning(int user) {
        return true;
    }

    boolean isUserForeground(int user) {
        return true;
    }

    boolean isUserVisible(int user) {
        return known(user);
    }

    boolean isAdminUser(int user) {
        return known(user);
    }

    UserInfo getUserInfo(int user) {
        return !known(user) ? null : new UserInfo(ONE, "Owner", null, UserInfo.FLAG_PRIMARY | UserInfo.FLAG_ADMIN
                | UserInfo.FLAG_INITIALIZED | UserInfo.FLAG_FULL | UserInfo.FLAG_SYSTEM | UserInfo.FLAG_MAIN,
                android.os.UserManager.USER_TYPE_FULL_SYSTEM);
    }

    List<UserInfo> getUsers(boolean excludeDying) {
        return List.of(getUserInfo(ONE));
    }

    List<UserInfo> getProfiles(int user, boolean enabledOnly) {
        return known(user) ? getUsers(true) : List.of();
    }

    int[] getProfileIds(int user, boolean enabledOnly) {
        return known(user) ? new int[] {ONE} : new int[0];
    }

    int[] getProfileIdsExcludingHidden(int user, boolean enabledOnly) {
        return getProfileIds(user, enabledOnly);
    }

    UserProperties getUserPropertiesCopy(int user) {
        // (Android's own words for it; UserManager answers "no" then.)
        if (!known(user)) throw new IllegalArgumentException("Cannot access properties for user " + user);
        return new UserProperties.Builder().build();
    }

    int getUserSerialNumber(int user) {
        return known(user) ? ONE : -1;
    }

    int getUserHandle(int number) {
        return number == ONE ? ONE : UserHandle.USER_NULL;
    }

    /** Nobody manages this phone, so nothing is forbidden, and no app was given rules. */
    Bundle getUserRestrictions(int user) {
        return new Bundle();
    }

    Bundle getApplicationRestrictions(String app) {
        return new Bundle();
    }

    Bundle getApplicationRestrictionsForUser(String app, int user) {
        return new Bundle();
    }

    /** ILauncherApps */
    List<UserHandle> getUserProfiles() {
        return List.of(UserHandle.of(ONE));
    }
}
