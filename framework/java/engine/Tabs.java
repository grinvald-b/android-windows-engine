// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;

import java.util.ArrayList;
import java.util.List;

/**
 * The service of a browser by which apps show a page of the web and hear what becomes of it ("Custom Tabs", with
 * androidx.browser as the other side).  It is a part of each app, so an app that only gets ready for a page starts no
 * browser.  What there is not (messages to the page, Auth Tab, loading ahead) is refused as the interface has it, and
 * apps then go on without.
 */
final class Tabs extends Binder {
    static final ComponentName NAME = new ComponentName("engine.browser", "engine.home.TabsService");
    private static final String ACTION = "android.support.customtabs.action.CustomTabsService";
    private static final String SERVICE = "android.support.customtabs.ICustomTabsService", CALLBACK = "android.support.customtabs.ICustomTabsCallback";
    private static final String SESSION = "android.support.customtabs.extra.SESSION";
    // The numbers of the calls in the interfaces, which count from FIRST_CALL_TRANSACTION.
    private static final int WARMUP = 1, NEW_SESSION = 2, MAY_LAUNCH = 3, EXTRA_COMMAND = 4, UPDATE_VISUALS = 5, CHANNEL = 6, POST_MESSAGE = 7,
            VALIDATE = 8, NEW_SESSION_WITH = 9, CHANNEL_WITH = 10, RECEIVE_FILE = 11, SIGNALS = 12, SET_SIGNALS = 13, PREFETCH = 14,
            PREFETCH_ALL = 15, NEW_AUTH_TAB = 17;
    private static final int ON_NAVIGATION = 1, ON_WARMUP = 8;
    private static final int TAB_SHOWN = 5, TAB_HIDDEN = 6, DISALLOWED = -1;

    private static final Tabs sThis = new Tabs();
    private static final List<IBinder> sSessions = new ArrayList<>();
    private static IBinder sShown;  // whose page is before the person
    private static boolean sLeft;  // whether this app was left for it

    static boolean means(Intent intent) {
        return intent.getComponent() == null ? ACTION.equals(intent.getAction()) && NAME.getPackageName().equals(intent.getPackage())
                : intent.getComponent().equals(NAME);
    }

    /** Null: there is no browser. */
    static ResolveInfo found() {
        Installed browser = Installed.get(NAME.getPackageName());
        if (browser == null) return null;
        ServiceInfo info = new ServiceInfo();
        info.packageName = NAME.getPackageName();
        info.name = NAME.getClassName();
        info.exported = info.enabled = true;
        info.applicationInfo = browser.app;
        ResolveInfo found = new ResolveInfo();
        found.serviceInfo = info;
        return found;
    }

    static IBinder service() {
        return sThis;
    }

    @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
        int call = code - FIRST_CALL_TRANSACTION;
        if (code == INTERFACE_TRANSACTION) {
            out.writeString(SERVICE);
            return true;
        }
        if (call < WARMUP || call > NEW_AUTH_TAB || call == 16) return super.onTransact(code, in, out, flags);
        in.enforceInterface(SERVICE);
        int answer = 0;
        if (call == WARMUP) {
            answer = 1;
        } else if (call == NEW_SESSION || call == NEW_SESSION_WITH) {
            IBinder session = in.readStrongBinder();
            synchronized (sSessions) {
                if (session != null && !sSessions.contains(session)) sSessions.add(session);
            }
            answer = 1;
        } else if (call == MAY_LAUNCH) {
            answer = known(in.readStrongBinder()) ? 1 : 0;  // (it says what may come, and nobody has to do anything about it)
        } else if (call == POST_MESSAGE) {
            answer = DISALLOWED;
        }
        if (out != null) {
            out.writeNoException();
            // (Null for EXTRA_COMMAND, false for the rest.)
            if (call != PREFETCH && call != PREFETCH_ALL) out.writeInt(answer);
        }
        if (call == WARMUP) {
            List<IBinder> all;
            synchronized (sSessions) {
                all = new ArrayList<>(sSessions);
            }
            for (IBinder one : all) tell(one, ON_WARMUP, 0);
        }
        return true;
    }

    private static boolean known(IBinder session) {
        synchronized (sSessions) {
            return session != null && sSessions.contains(session);
        }
    }

    /** The browser opens for this app. */
    static void opened(Intent intent) {
        Bundle extras = intent.getExtras();
        IBinder session = extras == null ? null : extras.getBinder(SESSION);
        if (!known(session)) return;
        sShown = session;
        sLeft = false;
        tell(session, ON_NAVIGATION, TAB_SHOWN);
    }

    /** The window of this app is the one that the person works in, or no longer (on the main thread). */
    static void active(boolean active) {
        if (sShown == null) return;
        if (!active) {
            sLeft = true;
        } else if (sLeft) {
            tell(sShown, ON_NAVIGATION, TAB_HIDDEN);
            sShown = null;
        }
    }

    private static void tell(IBinder session, int call, int event) {
        Main.step("a tab of the browser: " + (call == ON_WARMUP ? "ready" : event == TAB_SHOWN ? "shown" : "hidden"));
        Parcel words = Parcel.obtain();
        try {
            words.writeInterfaceToken(CALLBACK);
            if (call == ON_NAVIGATION) words.writeInt(event);
            words.writeTypedObject(Bundle.EMPTY, 0);
            session.transact(FIRST_CALL_TRANSACTION + call, words, null, FLAG_ONEWAY);
        } catch (Exception e) {  // DeadObjectException (the classes to compile with do not say what a method throws)
            System.err.println("engine: a tab of the browser: " + e);
        } finally {
            words.recycle();
        }
    }
}
