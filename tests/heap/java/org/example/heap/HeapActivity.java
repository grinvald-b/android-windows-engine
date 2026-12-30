// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.heap;

import android.app.Activity;
import android.app.ActivityManager;
import android.os.Bundle;
import android.widget.TextView;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Keeps as much in the Java heap as the test asks for (the word hold, in MB), and looks at every byte of it again
 * each time it comes to the front.  What it finds is written to files/heap.txt, a line each time, for tests/heap.ps1.
 */
public class HeapActivity extends Activity {
    private final List<byte[]> mKept = new ArrayList<>();
    private final byte[] mPattern = new byte[1 << 20];
    private int mShown;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(new TextView(this));
        new Random(1).nextBytes(mPattern);
        ActivityManager manager = getSystemService(ActivityManager.class);
        tell("MOST " + (Runtime.getRuntime().maxMemory() >> 20) + " class " + manager.getMemoryClass()
                + " large " + manager.getLargeMemoryClass() + (state == null ? "" : " again"));
        int hold = Integer.parseInt(getIntent().getStringExtra("hold"));
        try {
            for (int i = 0; i < hold; i++) {
                byte[] one = new byte[1 << 20];
                write(one, i);
                mKept.add(one);
            }
            tell("HOLDS " + mKept.size());
        } catch (OutOfMemoryError e) {
            int held = mKept.size();
            mKept.clear();
            tell("FULL at " + held);
            return;
        }
        // More than all of its heap is refused, as on a phone, and what it has stays.
        try {
            byte[] all = new byte[(int) Math.min(Integer.MAX_VALUE - 8, Runtime.getRuntime().maxMemory())];
            tell("TOO MUCH " + all.length);
        } catch (OutOfMemoryError e) {
            tell("REFUSED");
        }
    }

    @Override protected void onStart() {
        super.onStart();
        mShown++;
        int wrong = 0;
        byte[] right = new byte[1 << 20];
        for (int i = 0; i < mKept.size(); i++) {
            write(right, i);
            if (!java.util.Arrays.equals(right, mKept.get(i))) wrong++;
        }
        tell("SHOWN " + mShown + " holds " + mKept.size() + " wrong " + wrong);
    }

    @Override protected void onStop() {
        super.onStop();
        tell("HIDDEN " + mShown);
    }

    /** What piece i has in it: the same everywhere, but for the number of the piece in each page. */
    private void write(byte[] piece, int i) {
        System.arraycopy(mPattern, 0, piece, 0, piece.length);
        for (int at = 0; at < piece.length; at += 4096) {
            piece[at] = (byte) i;
            piece[at + 1] = (byte) (i >> 8);
        }
    }

    private void tell(String words) {
        System.out.println(words);
        System.out.flush();
        try (FileOutputStream out = openFileOutput("heap.txt", MODE_APPEND)) {
            out.write((words + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        ((TextView) ((android.view.ViewGroup) findViewById(android.R.id.content)).getChildAt(0)).append(words + "\n");
    }
}
