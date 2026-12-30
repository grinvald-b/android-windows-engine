// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

/** A keyboard for the screen with three keys: a letter, one that says what is before the cursor, and one that puts it away.  (tests/phone.ps1) */
public class Typing extends InputMethodService {
    private Button mSays;

    @Override public View onCreateInputView() {
        LinearLayout keys = new LinearLayout(this);
        keys.setBackgroundColor(0xFF263238);
        keys.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        int height = getResources().getDisplayMetrics().heightPixels * 3 / 10;
        key(keys, "\u05e9", height, v -> {
            InputConnection field = getCurrentInputConnection();
            field.beginBatchEdit();
            field.setComposingText("\u05e9\u05dc", 1);
            field.commitText("\u05e9\u05dc\u05d5\u05dd ", 1);
            field.endBatchEdit();
        });
        mSays = key(keys, "?", height, v -> mSays.setText("<" + getCurrentInputConnection().getTextBeforeCursor(20, 0) + ">"));
        key(keys, "X", height, v -> requestHideSelf(0));
        return keys;
    }

    private Button key(LinearLayout keys, String name, int height, View.OnClickListener does) {
        Button key = new Button(this);
        key.setText(name);
        key.setAllCaps(false);
        key.setTextSize(22);
        key.setOnClickListener(does);
        keys.addView(key, new LinearLayout.LayoutParams(0, height, 1));
        return key;
    }

    @Override public void onStartInputView(EditorInfo field, boolean again) {
        System.out.println("KEYBOARD for " + field.packageName + " " + field.hintText);
    }

    @Override public void onUpdateSelection(int wasStart, int wasEnd, int start, int end, int from, int to) {
        super.onUpdateSelection(wasStart, wasEnd, start, end, from, to);
        System.out.println("KEYBOARD cursor " + start);
    }

    /** A field at the top and a line at the bottom, which has to stay over the keyboard. */
    static void field(Activity a) {
        LinearLayout all = new LinearLayout(a);
        all.setOrientation(LinearLayout.VERTICAL);
        EditText field = new EditText(a);
        field.setHint("write here");
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int at, int count, int after) {}

            @Override public void onTextChanged(CharSequence text, int at, int before, int count) {}

            @Override public void afterTextChanged(Editable text) {
                System.out.println("FIELD text [" + text + "]");
            }
        });
        View middle = new View(a), bottom = new View(a);
        bottom.setBackgroundColor(Color.RED);
        all.addView(field, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.getResources().getDisplayMetrics().heightPixels / 5));
        all.addView(middle, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        all.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 20));
        all.setOnApplyWindowInsetsListener((v, insets) -> {
            int keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
            v.setPadding(0, 0, 0, keyboard);
            System.out.println("FIELD keyboard " + (keyboard * 100 / a.getResources().getDisplayMetrics().heightPixels) + " " + insets.isVisible(WindowInsets.Type.ime()));
            return insets;
        });
        a.setContentView(all);
        a.getWindow().setDecorFitsSystemWindows(false);
    }
}
