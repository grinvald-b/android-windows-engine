// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.text.Collator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** All widgets that the apps have, or (EXTRA_PACKAGE_NAME) those of one app.  The home screen gets the one that the person chose. */
public final class WidgetsActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout page = Ui.page(this, getText(R.string.widgets));
        String only = getIntent().getStringExtra(Intent.EXTRA_PACKAGE_NAME);
        PackageManager packages = getPackageManager();
        Map<String, List<AppWidgetProviderInfo>> all = new TreeMap<>(Collator.getInstance());
        for (AppWidgetProviderInfo info : AppWidgetManager.getInstance(this).getInstalledProviders()) {
            if (only != null && !only.equals(info.provider.getPackageName())) continue;
            String app = info.getActivityInfo().applicationInfo.loadLabel(packages).toString();
            all.computeIfAbsent(app, k -> new java.util.ArrayList<>()).add(info);
        }
        if (all.isEmpty()) page.addView(Ui.text(this, getText(R.string.widgets_none), 16, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 4, 24, 4, 0));
        all.forEach((app, widgets) -> {
            page.addView(Ui.heading(this, app));
            LinearLayout card = Ui.card(this);
            for (AppWidgetProviderInfo info : widgets) card.addView(line(info, packages));
            page.addView(card, Ui.wide());
        });
    }

    private View line(AppWidgetProviderInfo info, PackageManager packages) {
        int[] size = Board.wants(this, info);
        LinearLayout line = Ui.column(this);
        Ui.pad(line, 16, 14, 16, 14);
        FrameLayout room = new FrameLayout(this);
        FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        room.addView(Board.preview(this, info), place);
        room.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        line.addView(room, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, Math.min(size[1], 3) * 64)));
        String name = info.loadLabel(packages);
        line.addView(Ui.text(this, name, 16, Tones.of(this, R.color.text)), Ui.margin(Ui.wide(), this, 0, 10, 0, 0));
        CharSequence more = info.loadDescription(this);
        String cells = "\u2066" + size[0] + " × " + size[1] + "\u2069";
        line.addView(Ui.text(this, more == null ? cells : cells + "  ·  " + more, 13, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 0, 2, 0, 0));
        View add = Ui.button(this, R.string.widget_add, true, v -> {
            setResult(RESULT_OK, new Intent().setComponent(info.provider));
            finish();
        });
        add.setContentDescription(getText(R.string.widget_add) + ": " + name);
        line.addView(add, Ui.margin(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), this, 0, 10, 0, 0));
        return line;
    }
}
