// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Html;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;

/** One app of the store. */
public final class AppActivity extends Activity implements Downloads.Watcher {
    private Catalog.Entry mApp;
    private LinearLayout mBody, mButtons;
    private TextView mState;
    private ProgressBar mProgress;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        mBody = Ui.page(this, getText(R.string.store));
        mBody.addView(Ui.text(this, getText(R.string.loading), 16, Tones.of(this, R.color.soft)));
        String name = String.valueOf(getIntent().getStringExtra("app"));
        Downloads.watch(this);
        new Thread(() -> {
            Catalog.Entry app = null;
            int problem = R.string.nothing;
            try {
                app = Catalog.get(getApplicationContext()).find(name);
            } catch (IOException e) {
                problem = R.string.no_catalog;
            }
            Catalog.Entry found = app;
            int words = problem;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                mBody.removeAllViews();
                if (found == null) {
                    mBody.addView(Ui.text(this, getText(words), 16, Tones.of(this, R.color.soft)));
                } else {
                    mApp = found;
                    fill();
                }
            });
        }, "app").start();
    }

    @Override protected void onResume() {
        super.onResume();
        if (mApp != null) buttons();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        Downloads.leave(this);
    }

    @Override public void changed(Downloads.Job job) {
        if (mApp == null || !job.app.name.equals(mApp.name)) return;
        buttons();
        if (job.state >= Downloads.DONE && job.message != null) {
            Ui.message(this, job.message);
            job.message = null;
        }
    }

    static void open(Activity a, String name) {
        Intent intent = a.getPackageManager().getLaunchIntentForPackage(name);
        if (intent != null) a.startActivity(intent);
    }

    private void fill() {
        LinearLayout head = Ui.row(this);
        ImageView icon = new ImageView(this);
        icon.setBackground(Ui.round(this, Tones.of(this, R.color.card), 22));
        Ui.corners(icon, 22);
        Pictures.icon(icon, mApp, Ui.dp(this, 80));
        head.addView(icon, new LinearLayout.LayoutParams(Ui.dp(this, 80), Ui.dp(this, 80)));
        LinearLayout words = Ui.column(this);
        words.addView(Ui.line(Ui.title(this, mApp.title(), 23), 2));
        String author = mApp.get("author");
        if (!author.isEmpty()) {
            words.addView(Ui.line(Ui.text(this, author, 14, Tones.of(this, R.color.accent)), 1),
                    Ui.margin(Ui.wide(), this, 0, 2, 0, 0));
        }
        words.addView(Ui.text(this, "\u2068" + getString(R.string.version, "\u2068" + mApp.get("version") + "\u2069")
                + "\u2069 · " + Ui.size(mApp.number("size")), 13, Tones.of(this, R.color.soft)),
                Ui.margin(Ui.wide(), this, 0, 3, 0, 0));
        head.addView(words, Ui.margin(Ui.rest(), this, 16, 0, 0, 0));
        mBody.addView(head, Ui.margin(Ui.wide(), this, 4, 6, 4, 16));

        mButtons = Ui.row(this);
        mBody.addView(mButtons, Ui.wide());
        mProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        mBody.addView(mProgress, Ui.margin(Ui.wide(), this, 4, 12, 4, 0));
        mState = Ui.text(this, "", 14, Tones.of(this, R.color.soft));
        mBody.addView(mState, Ui.margin(Ui.wide(), this, 4, 4, 4, 0));
        buttons();

        TextView summary = Ui.title(this, mApp.summary(), 17);
        mBody.addView(summary, Ui.margin(Ui.wide(), this, 4, 16, 4, 4));
        List<String> pictures = mApp.urls("screenshots");
        if (!pictures.isEmpty()) {
            LinearLayout row = Ui.row(this);
            for (String url : pictures) {
                ImageView picture = new ImageView(this);
                picture.setAdjustViewBounds(true);
                picture.setMinimumWidth(Ui.dp(this, 120));
                picture.setBackground(Ui.round(this, Tones.of(this, R.color.card), 14));
                Ui.corners(picture, 14);
                Pictures.show(picture, url, Ui.dp(this, 300));
                row.addView(picture, Ui.margin(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        Ui.dp(this, 300)), this, 0, 0, 10, 0));
            }
            HorizontalScrollView scroll = new HorizontalScrollView(this);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.addView(row);
            // The place is counted from the left.  In Hebrew the first picture is on the right, so when one
            // comes and makes the strip wider, the same pictures are in sight only further on.
            row.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                int wider = right - left - (oldRight - oldLeft);
                if (wider != 0 && oldRight != oldLeft && v.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) {
                    scroll.post(() -> scroll.scrollBy(wider, 0));
                }
            });
            mBody.addView(scroll, Ui.margin(Ui.wide(), this, 0, 10, 0, 0));
        }

        mBody.addView(Ui.heading(this, getText(R.string.about)));
        LinearLayout card = Ui.card(this);
        Ui.pad(card, 18, 16, 18, 16);
        TextView about = Ui.text(this, "…", 15, Tones.of(this, R.color.text));
        about.setLineSpacing(0, 1.2f);
        // The text may be in another language than the phone.
        about.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        about.setTextIsSelectable(true);
        card.addView(about, Ui.wide());
        mBody.addView(card, Ui.wide());
        String site = mApp.site(), license = mApp.get("license");
        StringBuilder more = new StringBuilder(site == null ? getText(R.string.source) : getString(R.string.source_site, "\u2068" + site + "\u2069"));
        if (!license.isEmpty()) more.append('\n').append(getString(R.string.license, "\u2068" + license + "\u2069"));
        if (mApp.number("updated") > 0) {
            more.append('\n').append(DateFormat.getDateInstance(DateFormat.LONG).format(new Date(mApp.number("updated") * 1000)));
        }
        String warnings = mApp.get("anti");
        if (!warnings.isEmpty()) more.append('\n').append(getString(R.string.warnings, "\u2068" + warnings.replace(",", ", ") + "\u2069"));
        mBody.addView(Ui.text(this, more, 13, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 6, 14, 6, 0));

        String name = mApp.name, place = name.substring(0, Math.min(2, name.length()));
        new Thread(() -> {
            CharSequence text;
            try {
                text = Html.fromHtml(new String(Catalog.fetch(Catalog.SOURCE + "about/" + place + "/" + name + ".html",
                        1 << 20), StandardCharsets.UTF_8), Html.FROM_HTML_MODE_COMPACT);
            } catch (IOException e) {
                text = mApp.summary();
            }
            CharSequence said = text;
            runOnUiThread(() -> about.setText(said));
        }, "about").start();
    }

    private void button(int words, boolean strong, View.OnClickListener click) {
        mButtons.addView(Ui.button(this, words, strong, click), Ui.margin(Ui.rest(), this,
                mButtons.getChildCount() == 0 ? 0 : 10, 0, 0, 0));
    }

    private void buttons() {
        if (mButtons == null) return;
        mButtons.removeAllViews();
        Downloads.Job job = Downloads.get(mApp.name);
        boolean runs = job != null && job.runs();
        mProgress.setVisibility(runs ? View.VISIBLE : View.GONE);
        mState.setVisibility(runs ? View.VISIBLE : View.GONE);
        if (runs) {
            boolean loads = job.state == Downloads.LOADS;
            mProgress.setIndeterminate(!loads);
            mProgress.setProgress(job.percent);
            mState.setText(loads ? getString(R.string.downloading, job.percent) : getText(R.string.checking));
            if (job.state != Downloads.INSTALLS) button(R.string.cancel, false, v -> Downloads.stop(job));
            return;
        }
        boolean here = Catalog.installed(this, mApp.name) != null;
        if (!here) button(R.string.install, true, v -> Downloads.start(this, mApp, false));
        if (here && Catalog.newer(this, mApp)) button(R.string.update, true, v -> Downloads.start(this, mApp, false));
        if (here) {
            button(R.string.open, !Catalog.newer(this, mApp), v -> open(this, mApp.name));
            button(R.string.remove, false, v -> startActivity(new Intent(Intent.ACTION_DELETE,
                    Uri.fromParts("package", mApp.name, null))));
        }
        button(R.string.save_apk, false, v -> Downloads.start(this, mApp, true));
    }
}
