// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** The store: kinds of apps, a search, and a list. */
public final class StoreActivity extends Activity implements Downloads.Watcher {
    /** What the list shows: a group, or one of these. */
    private static final int RECOMMENDED = -1, ALL = -2, UPDATES = -3, OFFICIAL = -4;

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final List<Catalog.Entry> mShown = new ArrayList<>();
    private final Rows mAdapter = new Rows();
    private Catalog mCatalog;
    private int mKind = RECOMMENDED;
    private int mAsked;
    private LinearLayout mKinds, mMessage;
    private EditText mSearch;
    private ListView mList;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) mKind = state.getInt("kind", RECOMMENDED);
        LinearLayout all = Ui.column(this);
        all.setBackgroundColor(Tones.of(this, R.color.bg));
        all.addView(Ui.bar(this, getText(R.string.store)));

        LinearLayout search = Ui.row(this);
        search.setBackground(Ui.round(this, Tones.of(this, R.color.card), 24));
        Ui.pad(search, 16, 0, 8, 0);
        ImageView glass = new ImageView(this);
        glass.setImageResource(R.drawable.search);
        glass.setImageTintList(ColorStateList.valueOf(Tones.of(this, R.color.soft)));
        search.addView(glass, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        mSearch = new EditText(this);
        mSearch.setHint(R.string.search_store);
        mSearch.setTextSize(16);
        mSearch.setTextColor(Tones.of(this, R.color.text));
        mSearch.setHintTextColor(Tones.of(this, R.color.soft));
        mSearch.setBackground(null);
        mSearch.setSingleLine();
        mSearch.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        mSearch.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        mSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override public void afterTextChanged(Editable s) {
                mMain.removeCallbacks(mFill);
                mMain.postDelayed(mFill, 200);
            }
        });
        search.addView(mSearch, Ui.margin(Ui.rest(), this, 10, 0, 0, 0));
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 48));
        all.addView(search, Ui.margin(place, this, 16, 4, 16, 8));

        mKinds = Ui.row(this);
        Ui.pad(mKinds, 12, 2, 12, 8);
        HorizontalScrollView kinds = new HorizontalScrollView(this);
        kinds.setHorizontalScrollBarEnabled(false);
        kinds.addView(mKinds);
        all.addView(kinds, Ui.wide());

        mMessage = Ui.column(this);
        mMessage.setGravity(Gravity.CENTER);
        Ui.pad(mMessage, 32, 48, 32, 0);
        all.addView(mMessage, Ui.wide());

        mList = new ListView(this);
        mList.setDivider(null);
        mList.setClipToPadding(false);
        Ui.pad(mList, 8, 0, 8, 24);
        mList.setAdapter(mAdapter);
        mList.setOnItemClickListener((parent, view, at, id) -> show(mShown.get(at).name));
        all.addView(mList, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Ui.insets(all);
        mList.requestFocus();
        setContentView(all);
        Downloads.watch(this);
        load();
        follow(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        follow(intent);
    }

    /** market://details?id=<package> and market://search?q=<words>, from other apps. */
    private void follow(Intent intent) {
        Uri uri = intent.getData();
        if (uri == null || !uri.isHierarchical()) return;
        String name = uri.getQueryParameter("id"), words = uri.getQueryParameter("q");
        if (name != null) {
            show(name);
        } else if (words != null) {
            mSearch.setText(words);
        }
    }

    private void show(String name) {
        startActivity(new Intent(this, AppActivity.class).putExtra("app", name));
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("kind", mKind);
    }

    @Override protected void onResume() {
        super.onResume();
        if (mCatalog != null) kinds();
        mAdapter.notifyDataSetChanged();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        Downloads.leave(this);
        mMain.removeCallbacks(mFill);
    }

    @Override public void onConfigurationChanged(Configuration now) {
        super.onConfigurationChanged(now);
        mAdapter.notifyDataSetChanged();
    }

    @Override public void changed(Downloads.Job job) {
        mAdapter.notifyDataSetChanged();
    }

    private void load() {
        message(R.string.loading, true, false);
        new Thread(() -> {
            try {
                Catalog catalog = Catalog.get(getApplicationContext());
                mMain.post(() -> {
                    if (isDestroyed()) return;
                    mCatalog = catalog;
                    kinds();
                    mFill.run();
                });
            } catch (IOException e) {
                android.util.Log.w("store", "no list of apps", e);
                mMain.post(() -> {
                    if (!isDestroyed()) message(R.string.no_catalog, false, true);
                });
            }
        }, "catalog").start();
    }

    private void message(int words, boolean wait, boolean again) {
        mMessage.removeAllViews();
        mMessage.setVisibility(words == 0 ? View.GONE : View.VISIBLE);
        if (words == 0) return;
        if (wait) mMessage.addView(new ProgressBar(this));
        TextView text = Ui.text(this, getText(words), 16, Tones.of(this, R.color.soft));
        text.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        mMessage.addView(text, Ui.margin(Ui.wide(), this, 0, 14, 0, 0));
        if (!again) return;
        TextView why = Ui.text(this, getText(R.string.failed_net), 14, Tones.of(this, R.color.soft));
        why.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        mMessage.addView(why, Ui.margin(Ui.wide(), this, 0, 8, 0, 18));
        mMessage.addView(Ui.button(this, R.string.again, true, v -> load()), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    // ---------------------------------------------------------------- the kinds
    private void kinds() {
        int updates = mCatalog.updates(this).size();
        if (updates == 0 && mKind == UPDATES) mKind = RECOMMENDED;
        mKinds.removeAllViews();
        if (updates > 0) kind(UPDATES, getText(R.string.updates) + " (" + updates + ")", Tones.of(this, R.color.good));
        kind(RECOMMENDED, getText(R.string.recommended), Tones.of(this, R.color.accent));
        if (!mCatalog.official().isEmpty()) kind(OFFICIAL, getText(R.string.official), Tones.of(this, R.color.accent));
        for (Catalog.Group group : Catalog.Group.values()) kind(group.ordinal(), getText(group.title), group.color);
        kind(ALL, getText(R.string.all), Tones.of(this, R.color.accent));
        // The strip was empty when it got its place, and so it stands at its left end, which in Hebrew is the last kind.
        mKinds.post(() -> {
            for (int i = 0; i < mKinds.getChildCount(); i++) {
                View chip = mKinds.getChildAt(i);
                if (chip.isSelected()) chip.requestRectangleOnScreen(new android.graphics.Rect(0, 0, chip.getWidth(), chip.getHeight()), true);
            }
        });
    }

    private void kind(int kind, CharSequence words, int color) {
        boolean chosen = kind == mKind;
        TextView chip = Ui.text(this, words, 14, chosen ? kind < 0 ? Tones.of(this, R.color.on_accent) : 0xFFFFFFFF
                : Tones.of(this, R.color.text));
        chip.setTypeface(Ui.MEDIUM);
        chip.setGravity(Gravity.CENTER);
        chip.setBackground(Ui.touch(this, chosen ? color : Tones.of(this, R.color.card), 18));
        chip.setMinHeight(Ui.dp(this, 36));
        Ui.pad(chip, 15, 6, 15, 6);
        chip.setSelected(chosen);
        chip.setFocusable(true);
        chip.setOnClickListener(v -> {
            mKind = kind;
            if (mSearch.length() > 0) mSearch.setText("");
            kinds();
            mFill.run();
        });
        mKinds.addView(chip, Ui.margin(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), this, 4, 0, 4, 0));
    }

    /** Looks for what the list should show; only the last question gets an answer. */
    private final Runnable mFill = new Runnable() {
        @Override public void run() {
            Catalog catalog = mCatalog;
            if (catalog == null) return;
            String words = mSearch.getText().toString().trim();
            int kind = mKind, asked = ++mAsked;
            new Thread(() -> {
                List<Catalog.Entry> found = !words.isEmpty() ? catalog.search(words)
                        : kind == RECOMMENDED ? catalog.popular()
                        : kind == OFFICIAL ? catalog.official()
                        : kind == UPDATES ? catalog.updates(StoreActivity.this)
                        : catalog.group(kind == ALL ? null : Catalog.Group.values()[kind]);
                mMain.post(() -> {
                    if (asked != mAsked || isDestroyed()) return;
                    mShown.clear();
                    mShown.addAll(found);
                    mAdapter.notifyDataSetChanged();
                    mList.setSelection(0);
                    message(found.isEmpty() ? R.string.nothing : 0, false, false);
                });
            }, "find").start();
        }
    };

    // ---------------------------------------------------------------- the list
    private static final class Row {
        ImageView icon;
        TextView title, summary, button;
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() {
            return mShown.size();
        }

        @Override public Catalog.Entry getItem(int at) {
            return mShown.get(at);
        }

        @Override public long getItemId(int at) {
            return at;
        }

        @Override public View getView(int at, View old, ViewGroup parent) {
            StoreActivity a = StoreActivity.this;
            LinearLayout line = (LinearLayout) old;
            if (line == null) {
                line = Ui.row(a);
                Ui.pad(line, 10, 10, 10, 10);
                Row row = new Row();
                row.icon = new ImageView(a);
                row.icon.setBackground(Ui.round(a, Tones.of(this, R.color.card), 15));
                row.icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                Ui.corners(row.icon, 15);
                line.addView(row.icon, new LinearLayout.LayoutParams(Ui.dp(a, 54), Ui.dp(a, 54)));
                LinearLayout words = Ui.column(a);
                row.title = Ui.line(Ui.title(a, "", 16), 1);
                row.summary = Ui.line(Ui.text(a, "", 13, Tones.of(this, R.color.soft)), 2);
                words.addView(row.title);
                words.addView(row.summary, Ui.margin(Ui.wide(), a, 0, 2, 0, 0));
                line.addView(words, Ui.margin(Ui.rest(), a, 14, 0, 10, 0));
                row.button = Ui.button(a, R.string.install, false, null);
                line.addView(row.button);
                line.setTag(row);
            }
            Row row = (Row) line.getTag();
            Catalog.Entry app = getItem(at);
            row.title.setText(app.title());
            row.summary.setText(app.summary());
            Pictures.icon(row.icon, app, Ui.dp(a, 54));
            Downloads.Job job = Downloads.get(app.name);
            // (A button in a row must not take the focus, or the row gets no clicks.)
            row.button.setFocusable(false);
            row.button.setEnabled(job == null || !job.runs());
            if (job != null && job.runs()) {
                row.button.setText(job.state == Downloads.LOADS ? "\u2066" + job.percent + "%\u2069" : "…");
            } else if (Catalog.installed(a, app.name) == null) {
                row.button.setText(R.string.install);
                row.button.setOnClickListener(v -> Downloads.start(a, app, false));
            } else if (Catalog.newer(a, app)) {
                row.button.setText(R.string.update);
                row.button.setOnClickListener(v -> Downloads.start(a, app, false));
            } else {
                row.button.setText(R.string.open);
                row.button.setOnClickListener(v -> AppActivity.open(a, app.name));
            }
            return line;
        }
    }
}
