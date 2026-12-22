// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.hello;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.widget.TextView;

public class HelloActivity extends Activity {
    private int mCount;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.hello);
        TextView text = findViewById(R.id.text);
        findViewById(R.id.press).setOnClickListener(v -> text.setText(getString(R.string.pressed, ++mCount)));
        findViewById(R.id.ask).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(R.string.ask).setMessage(R.string.greeting)
                .setPositiveButton(android.R.string.ok, null).show());
    }
}
