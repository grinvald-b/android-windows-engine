// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;

/** A green screen over that of the checks. */
public class CoverActivity extends Activity {
    static java.util.concurrent.CompletableFuture<CoverActivity> sShown;
    View mView;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        mView = new View(this);
        mView.setBackgroundColor(Color.GREEN);
        setContentView(mView);
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        if (focus) sShown.complete(this);
    }
}
