// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import java.io.PrintStream;
import java.util.Map;

/** Notices when the app no longer answers, and writes down what it was doing. */
final class Watch extends Thread {
    private final long mLate;
    private volatile long mAnswered;

    private Watch(long late) {
        super("engine watch");
        mLate = late;
        setDaemon(true);
    }

    static void begin(long late) {
        new Watch(late).start();
    }

    @Override public void run() {
        boolean told = false;
        long asked = 0;
        mAnswered = 1;
        while (true) {
            long now = android.os.SystemClock.uptimeMillis();
            if (mAnswered >= asked) {  // (also the first time)
                if (told) Main.step("the app answers again, after " + (now - asked) + " ms");
                told = false;
                asked = now;
                long question = now;
                Main.post(() -> mAnswered = question);
            } else if (!told && now - asked > mLate) {
                told = true;
                tell("the app does not answer");
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    static void tell(String why) {
        StringBuilder all = new StringBuilder("engine: " + why + "\n");
        Thread main = android.os.Looper.getMainLooper().getThread();
        add(all, main, main.getStackTrace());
        for (Map.Entry<Thread, StackTraceElement[]> one : Thread.getAllStackTraces().entrySet()) {
            String name = one.getKey().getName();
            if (one.getKey() == main || one.getKey() == Thread.currentThread() || name.endsWith("Daemon")) continue;
            boolean idle = false;  // waits for work
            for (StackTraceElement at : one.getValue()) {
                idle |= at.getMethodName().equals("getTask") && at.getClassName().endsWith("ThreadPoolExecutor")
                        || at.getMethodName().equals("nativePollOnce") || at.getMethodName().equals("awaitWork");
            }
            if (!idle) add(all, one.getKey(), one.getValue());
        }
        if (Main.sVerbose) {
            System.err.print(all);
            Shell.threads();
        }
        try (PrintStream out = new PrintStream("/data/system/last_hang.txt", "UTF-8")) {
            out.print(all);
        } catch (Exception e) {
            // then only the log has it
        }
    }

    private static void add(StringBuilder all, Thread thread, StackTraceElement[] stack) {
        all.append("  thread ").append(thread.getName()).append(", ").append(thread.getState()).append('\n');
        for (int i = 0; i < stack.length && i < 25; i++) all.append("\tat ").append(stack[i]).append('\n');
    }
}
