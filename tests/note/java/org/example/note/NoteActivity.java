// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.note;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;

/** An app without native code that keeps what is written in it.  It tells the test about it. */
public class NoteActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String kept = getPreferences(MODE_PRIVATE).getString("text", "");
        say("NOTE kept [" + kept + "]");
        EditText text = new EditText(this);
        text.setText(kept);
        text.setSelection(kept.length());
        text.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable now) {
                getPreferences(MODE_PRIVATE).edit().putString("text", now.toString()).commit();
                say("NOTE now [" + now + "]");
            }
        });
        setContentView(text);
        text.requestFocus();
    }

    private static void say(String words) {
        System.out.println(words);
        System.out.flush();
    }
}
