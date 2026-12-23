// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.speed;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Work that apps do, each kind always the same, and how long it takes.  Lines begin with SPEED. */
public class SpeedActivity extends Activity {
    private interface Work {
        long run() throws Exception;
    }

    private ListView mList;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        mList = new ListView(this);
        mList.setAdapter(new Rows());
        setContentView(mList);
        new Thread(() -> {
            time("numbers", 78498, SpeedActivity::numbers);
            time("floating point", 1000, SpeedActivity::floating);
            time("objects", 499500, SpeedActivity::objects);
            time("text", 175557, SpeedActivity::text);
            time("maps and sorting", 50000, SpeedActivity::maps);
            time("calls", 832040, () -> fibonacci(30));
            time("json", 4000, SpeedActivity::json);
            runOnUiThread(this::scroll);
        }).start();
    }

    private static void say(String words) {
        System.out.println(words);
        System.out.flush();
    }

    private static void time(String name, long wanted, Work work) {
        long start = SystemClock.elapsedRealtimeNanos(), got;
        try {
            got = work.run();
        } catch (Exception e) {
            say("FAIL " + name + ": " + e);
            return;
        }
        long time = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000;
        say(got == wanted ? "SPEED " + name + ": " + time + " ms" : "FAIL " + name + ": " + got + ", not " + wanted);
    }

    private static long numbers() {
        boolean[] no = new boolean[1_000_000];
        int count = 0;
        for (int i = 2; i < no.length; i++) {
            if (no[i]) continue;
            count++;
            for (long j = (long) i * i; j < no.length; j += i) no[(int) j] = true;
        }
        return count;
    }

    private static long floating() {
        double[] a = new double[1000];
        for (int i = 0; i < a.length; i++) a[i] = 1;
        for (int round = 0; round < 1000; round++) {
            for (int i = 0; i < a.length; i++) a[i] = Math.sqrt(a[i] * a[i] * 4) / 2;
        }
        double sum = 0;
        for (double one : a) sum += one;
        return Math.round(sum);
    }

    private static class Node {
        final int value;
        Node next;

        Node(int value) {
            this.value = value;
        }

        int value() {
            return value;
        }
    }

    private static long objects() {
        long sum = 0;
        for (int round = 0; round < 300; round++) {
            Node first = null;
            for (int i = 0; i < 1000; i++) {
                Node one = new Node(i);
                one.next = first;
                first = one;
            }
            sum = 0;
            for (Node one = first; one != null; one = one.next) sum += one.value();
        }
        return sum;
    }

    private static long text() {
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < 20000; i++) all.append(i).append(i % 3 == 0 ? " שלום" : " abc").append(',');
        long count = 0;
        for (String one : all.toString().split(",")) count += one.trim().length();
        return count;
    }

    private static long maps() {
        Map<Integer, String> map = new HashMap<>();
        for (int i = 0; i < 50000; i++) map.put(i * 7919 % 1000003, "v" + i);
        List<Integer> keys = new ArrayList<>(map.keySet());
        Collections.sort(keys, (a, b) -> Integer.compare(b, a));
        for (int i = 1; i < keys.size(); i++) if (keys.get(i) >= keys.get(i - 1)) return -1;
        return keys.size();
    }

    private static int fibonacci(int n) {
        return n < 2 ? n : fibonacci(n - 1) + fibonacci(n - 2);
    }

    private static long json() throws Exception {
        org.json.JSONArray all = new org.json.JSONArray();
        for (int i = 0; i < 2000; i++) all.put(new org.json.JSONObject().put("name", "שורה " + i).put("n", i));
        org.json.JSONArray read = new org.json.JSONArray(all.toString());
        long count = 0;
        for (int i = 0; i < read.length(); i++) {
            org.json.JSONObject one = read.getJSONObject(i);
            if (one.getInt("n") == i && one.getString("name").endsWith(" " + i)) count += 2;
        }
        return count;
    }

    // ---------------------------------------------------------------- how smoothly a list moves
    private final long[] mFrames = new long[2000];
    private int mCount;

    private void scroll() {
        long start = SystemClock.uptimeMillis();
        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            @Override public void doFrame(long now) {
                if (mCount < mFrames.length) mFrames[mCount++] = System.nanoTime();
                mList.scrollListBy(23);
                if (SystemClock.uptimeMillis() - start < 5000) {
                    Choreographer.getInstance().postFrameCallback(this);
                    return;
                }
                long[] times = new long[mCount - 1];
                for (int i = 0; i < times.length; i++) times[i] = mFrames[i + 1] - mFrames[i];
                Arrays.sort(times);
                say("SPEED scrolling: " + (mCount - 1) / 5 + " frames a second, a slow one takes " + times[times.length * 99 / 100] / 1_000_000 + " ms");
                // How far it came depends on the speed; its last picture must not, for it is compared.
                mList.setSelection(50);
                say("SPEED end");
            }
        });
    }

    /** A row that is laid out and drawn by the app's own code. */
    private static class Row extends ViewGroup {
        private final TextView mName, mMore;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        int number;

        Row(android.content.Context context) {
            super(context);
            addView(mName = new TextView(context));
            addView(mMore = new TextView(context));
            setWillNotDraw(false);
        }

        @Override protected void onMeasure(int width, int height) {
            measureChildren(MeasureSpec.makeMeasureSpec(300, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
            setMeasuredDimension(MeasureSpec.getSize(width), 96);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            mName.layout(80, 12, 80 + mName.getMeasuredWidth(), 12 + mName.getMeasuredHeight());
            mMore.layout(80, 48, 80 + mMore.getMeasuredWidth(), 48 + mMore.getMeasuredHeight());
        }

        @Override protected void onDraw(Canvas canvas) {
            for (int i = 0; i < 12; i++) {
                mPaint.setColor(0xFF000000 | (number * 40503 + i * 9973) * 2654435 >>> 8);
                canvas.drawCircle(40 + (i % 4 - 1.5f) * 14, 48 + (i / 4 - 1) * 14, 6, mPaint);
            }
        }
    }

    private class Rows extends BaseAdapter {
        @Override public int getCount() {
            return 100000;
        }

        @Override public Object getItem(int position) {
            return position;
        }

        @Override public long getItemId(int position) {
            return position;
        }

        @Override public View getView(int position, View old, ViewGroup parent) {
            Row row = old != null ? (Row) old : new Row(SpeedActivity.this);
            row.number = position;
            row.mName.setText("שורה מספר " + position);
            row.mMore.setText(String.format("%,d", position * 7919L));
            row.invalidate();
            return row;
        }
    }
}
