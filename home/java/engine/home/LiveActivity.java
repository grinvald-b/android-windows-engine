// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.app.WallpaperInfo;
import android.app.WallpaperManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.service.wallpaper.WallpaperService;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;

/** The wallpapers that apps draw: all of them, or one (EXTRA_LIVE_WALLPAPER_COMPONENT) as it would look, and the person says yes. */
public final class LiveActivity extends Activity {
    private ComponentName mName;

    static List<WallpaperInfo> all(Context c) {
        List<WallpaperInfo> all = new ArrayList<>();
        for (ResolveInfo one : c.getPackageManager().queryIntentServices(new Intent(WallpaperService.SERVICE_INTERFACE), PackageManager.GET_META_DATA)) {
            if (!"android.permission.BIND_WALLPAPER".equals(one.serviceInfo.permission)) continue;  // (as Android wants it)
            try {
                all.add(new WallpaperInfo(c, one));
            } catch (Exception e) {  // (XmlPullParserException, IOException: the app describes it wrongly)
                android.util.Log.w("home", "no wallpaper of " + one, e);
            }
        }
        return all;
    }

    /** What draws the wallpaper now, or null. */
    static ComponentName chosen(Context c) {
        String kept = Tones.kept(c);
        ComponentName name = kept.startsWith("l") ? ComponentName.unflattenFromString(kept.substring(kept.indexOf(' ') + 1)) : null;
        if (name != null) for (WallpaperInfo one : all(c)) if (one.getComponent().equals(name)) return name;
        return null;  // (its app may be gone)
    }

    /** The window has no ground of its own, and the engine puts the wallpaper under it. */
    static void under(Activity a) {
        a.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
        a.getWindow().setFormat(android.graphics.PixelFormat.TRANSLUCENT);
        a.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
    }

    /** The engine shows it from now on.  look: only while the person looks at it here.  (Walls.java) */
    private boolean set(ComponentName name, boolean look) {
        Bundle how = new Bundle();
        how.putBoolean("look", look);
        try {
            getContentResolver().call(android.provider.Settings.Global.CONTENT_URI, "WALLPAPER", name == null ? null : name.flattenToString(), how);
            return true;
        } catch (SecurityException e) {  // (the app is another one by now)
            android.util.Log.w("home", "no wallpaper " + name, e);
            return false;
        }
    }

    @Override protected void onCreate(Bundle state) {
        mName = (ComponentName) getIntent().getParcelableExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT);
        if (mName != null) under(this);
        super.onCreate(state);
        if (mName == null) {
            list();
            return;
        }
        for (WallpaperInfo one : all(this)) if (one.getComponent().equals(mName)) {
            show(one);
            return;
        }
        mName = null;
        Ui.message(this, getText(R.string.live_gone));
        finish();
    }

    private void list() {
        LinearLayout page = Ui.page(this, getText(R.string.live)), card = Ui.card(this);
        PackageManager packages = getPackageManager();
        List<WallpaperInfo> all = all(this);
        ComponentName now = chosen(this);
        for (WallpaperInfo one : all) {
            ImageView picture = new ImageView(this);
            Drawable small = one.loadThumbnail(packages);
            picture.setImageDrawable(small != null ? small : one.loadIcon(packages));
            picture.setScaleType(small != null ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
            Ui.corners(picture, 10);
            picture.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 60)));
            CharSequence more = one.getServiceInfo().applicationInfo.loadLabel(packages);
            card.addView(Ui.item(this, picture, one.loadLabel(packages), one.getComponent().equals(now) ? getText(R.string.live_now) : more, null,
                    v -> startActivity(new Intent(this, LiveActivity.class).putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, one.getComponent()))));
        }
        if (all.isEmpty()) page.addView(Ui.text(this, getText(R.string.live_none), 16, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 4, 24, 4, 0));
        else page.addView(card, Ui.margin(Ui.wide(), this, 0, 12, 0, 0));
    }

    private void show(WallpaperInfo info) {
        FrameLayout all = new FrameLayout(this);
        LinearLayout bar = Ui.column(this);
        bar.setBackground(Ui.round(this, Tones.of(this, R.color.bg), 24));
        Ui.pad(bar, 20, 16, 20, 16);
        bar.addView(Ui.title(this, info.loadLabel(getPackageManager()), 18));
        CharSequence more = null;
        try {
            more = info.loadDescription(getPackageManager());
        } catch (android.content.res.Resources.NotFoundException e) {
            android.util.Log.i("home", "a wallpaper without a description");  // (that is how Android says it)
        }
        if (more != null) bar.addView(Ui.line(Ui.text(this, more, 14, Tones.of(this, R.color.soft)), 3), Ui.margin(Ui.wide(), this, 0, 4, 0, 0));
        LinearLayout row = Ui.row(this);
        row.addView(Ui.button(this, R.string.live_set, true, v -> {
            if (!set(mName, false)) {
                Ui.message(this, getText(R.string.live_gone));
                return;
            }
            Tones.changed();
            setResult(RESULT_OK);
            finish();
        }), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (info.getSettingsActivity() != null) {
            Intent settings = new Intent().setClassName(info.getPackageName(), info.getSettingsActivity()).putExtra("android.service.wallpaper.PREVIEW_MODE", true);
            row.addView(Ui.button(this, R.string.settings, false, v -> {
                try {
                    startActivity(settings);
                } catch (android.content.ActivityNotFoundException | SecurityException e) {
                    Ui.message(this, getText(R.string.live_no_settings));
                }
            }), Ui.margin(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), this, 10, 0, 0, 0));
        }
        bar.addView(row, Ui.margin(Ui.wide(), this, 0, 14, 0, 0));
        FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        int edge = Ui.dp(this, 14);
        place.setMargins(edge, edge, edge, edge);
        all.addView(bar, place);
        setContentView(all);
    }

    @Override protected void onStart() {
        super.onStart();
        if (mName != null) set(mName, true);
    }

    @Override protected void onStop() {
        super.onStop();
        if (mName != null) set(null, true);
    }
}
