// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.os.Bundle;

/** Another app asks something of the clock: see Asked. */
public final class ClockAskedActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        new Asked(this).take(getIntent());
        finish();
    }
}
