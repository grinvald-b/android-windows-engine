// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.Intent;
import android.content.IIntentReceiver;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;

import java.util.ArrayDeque;
import java.util.List;

/**
 * Broadcasts that receivers hear one after another (sendOrderedBroadcast, and what a PendingIntent sends if somebody waits
 * for it).  Each one sees what the one before it answered, may change that and may keep it from those after it, and who
 * sent it hears the last answer.  One such broadcast at a time: the next begins when this one is at its end.
 */
final class Turns {
    private static final int LONG = 60_000;  // as in Android for what is not urgent: who does not answer by then is passed over

    /** Somebody who hears it. */
    interface Ear {
        /** Tells it. */
        void hear(Turn turn) throws RemoteException;

        Kin.House house();

        int priority();
    }

    static final class Turn {
        Intent intent;
        List<Ear> ears;  // the first one first
        IIntentReceiver last;
        Kin.House from;  // the process of `last`
        int code, uid;
        String data, name;
        Bundle extras;
        private Kin.House where;  // the process that has still to answer
        private int heard;
    }

    private final ArrayDeque<Turn> mTurns = new ArrayDeque<>();
    private final Handler mClock = new Handler(Looper.getMainLooper());

    synchronized void add(Turn turn) {
        mTurns.add(turn);
        if (mTurns.size() == 1) next();
    }

    synchronized boolean busy() {
        return !mTurns.isEmpty();
    }

    private void next() {
        while (!mTurns.isEmpty()) {
            Turn turn = mTurns.peek();
            turn.where = null;
            while (!turn.ears.isEmpty()) {
                Ear ear = turn.ears.remove(0);
                int number = ++turn.heard;
                try {
                    turn.where = ear.house();
                    ear.hear(turn);
                } catch (RemoteException e) {
                    Main.step("a process that should hear " + turn.intent + " is gone");
                    continue;
                }
                mClock.postDelayed(() -> late(turn, number), LONG);
                return;
            }
            mTurns.remove();
            if (turn.last == null) continue;
            try {
                Broadcasts.finish(turn.from, turn.last, turn.intent, turn.code, turn.data, turn.extras, turn.uid, turn.name);
            } catch (RemoteException e) {
                Main.step("who sent " + turn.intent + " is gone");
            }
        }
    }

    private synchronized void late(Turn turn, int number) {
        if (mTurns.peek() != turn || turn.heard != number) return;
        System.err.println("engine: a receiver of " + turn.intent + " has not ended for " + LONG / 1000 + " seconds");
        next();
    }

    /** IActivityManager.finishReceiver.  who: the process of the receiver (its ApplicationThread), not the receiver. */
    synchronized void answered(IBinder who, int code, String data, Bundle extras, boolean kept) {
        Turn turn = mTurns.peek();
        if (turn == null || turn.where != Kin.of(android.app.IApplicationThread.Stub.asInterface(who))) return;  // (it was too late)
        turn.code = code;
        turn.data = data;
        turn.extras = extras;
        if (kept) turn.ears.clear();
        next();
    }

    /** A process of the app ended. */
    synchronized void gone(Kin.House house) {
        Turn turn = mTurns.peek();
        if (turn == null) return;
        for (Turn one : mTurns) one.ears.removeIf(ear -> ear.house() == house);
        if (turn.where == house) next();
    }
}
