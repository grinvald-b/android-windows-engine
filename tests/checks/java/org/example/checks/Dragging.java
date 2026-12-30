// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.view.DragEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** What is dragged (tests/hands.ps1): from the first part to the second, and from another program of Windows to any of the three. */
final class Dragging {
    static void show(Activity activity) {
        LinearLayout all = new LinearLayout(activity);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setBackgroundColor(Color.WHITE);
        TextView from = new TextView(activity);
        from.setText("from");
        from.setBackgroundColor(0xFFFF8800);
        from.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) System.out.println("HANDS the finger is taken away");
            if (e.getActionMasked() != MotionEvent.ACTION_DOWN) return true;
            boolean begun = v.startDragAndDrop(ClipData.newPlainText("a word", "dragged"), new View.DragShadowBuilder(v), "mine", 0);
            System.out.println("HANDS drag begun " + begun);
            return true;
        });
        TextView to = new TextView(activity);
        to.setText("to");
        to.setOnDragListener((v, e) -> {
            switch (e.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED:
                    System.out.println("HANDS drag started " + (e.getClipDescription() == null ? "of nothing" : e.getClipDescription().getMimeType(0)));
                    return true;
                case DragEvent.ACTION_DRAG_ENTERED:
                    System.out.println("HANDS drag entered");
                    return true;
                case DragEvent.ACTION_DROP:
                    StringBuilder words = new StringBuilder("HANDS drop at " + (int) e.getX() + "," + (int) e.getY() + " local " + e.getLocalState());
                    for (int i = 0; i < e.getClipData().getItemCount(); i++) words.append(", ").append(what(activity, e.getClipData().getItemAt(i)));
                    System.out.println(words);
                    return true;
                case DragEvent.ACTION_DRAG_ENDED:
                    System.out.println("HANDS drag ended " + e.getResult());
                    return true;
                default:
                    return true;
            }
        });
        EditText field = new EditText(activity);
        field.setHint("a field");
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                System.out.println("HANDS the field has " + s);
            }
        });
        for (View one : new View[] {from, to, field}) all.addView(one, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        activity.setContentView(all);
    }

    /** Another app, or a person with the mouse, gives this one a file. */
    static void shared(Activity activity, Intent intent) {
        Uri one = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        System.out.println("HANDS shared " + (one == null ? intent.getStringExtra(Intent.EXTRA_TEXT) : what(activity, new ClipData.Item(one))));
        activity.finish();
    }

    private static String what(Activity activity, ClipData.Item item) {
        if (item.getUri() == null) return "words " + item.getText();
        String name = "no name";
        try (Cursor c = activity.getContentResolver().query(item.getUri(), new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        }
        try (BufferedReader in = new BufferedReader(new InputStreamReader(activity.getContentResolver().openInputStream(item.getUri()), StandardCharsets.UTF_8))) {
            return "file " + name + " with " + in.readLine();
        } catch (Exception e) {
            return "file " + name + ": " + e;
        }
    }

    private Dragging() {}
}
