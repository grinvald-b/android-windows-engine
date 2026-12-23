// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.os.Bundle;

/** A screen that has itself made anew as soon as it is seen, once. */
public class AgainActivity extends Activity {
    static java.util.concurrent.CompletableFuture<AgainActivity> sLast;
    static int sMade, sResumed, sKept;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        sMade++;
        if (state != null && state.getBoolean("kept")) sKept++;
        setContentView(new android.view.View(this));
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("kept", true);
    }

    @Override protected void onResume() {
        super.onResume();
        sResumed++;
        if (sMade == 1) recreate(); else sLast.complete(this);
    }
}
