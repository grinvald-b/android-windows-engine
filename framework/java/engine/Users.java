// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

/** IUserManager: there is one user, who is at work. */
final class Users {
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
}
