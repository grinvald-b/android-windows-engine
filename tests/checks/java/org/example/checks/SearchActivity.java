// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.app.SearchManager;
import android.app.SearchableInfo;
import android.os.Bundle;
import android.widget.SearchView;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** What the app searches: a field for that opens it. */
public final class SearchActivity extends Activity {
    private static final BlockingQueue<String> sAsked = new LinkedBlockingQueue<>();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        sAsked.add(getIntent().getAction() + " " + getIntent().getStringExtra(SearchManager.QUERY));
        finish();
    }

    static String check(Activity activity) throws Exception {
        SearchableInfo info = activity.getSystemService(SearchManager.class).getSearchableInfo(activity.getComponentName());
        if (info == null || !info.getSearchActivity().getClassName().equals(SearchActivity.class.getName())) throw new AssertionError("who searches: " + info);
        activity.runOnUiThread(() -> {
            SearchView field = new SearchView(activity);
            field.setSearchableInfo(info);
            field.setQuery("two words", true);
        });
        String asked = sAsked.poll(10, TimeUnit.SECONDS);
        if (!"android.intent.action.SEARCH two words".equals(asked)) throw new AssertionError("it was asked: " + asked);
        return "ok";
    }
}
