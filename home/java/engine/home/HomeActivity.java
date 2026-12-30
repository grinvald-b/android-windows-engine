// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ShortcutInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The first screen: the time, a search, all apps, and below them the parts of the phone itself. */
public final class HomeActivity extends Activity {
    private static final class App {
        String label, name;
        ComponentName screen;
        Drawable icon;
        ShortcutInfo pin;  // not an app but a part of one, which the person put here
    }

    private static final int WIDGETS = 40;

    /** Kept between screens, by app and the time it was installed. */
    private static final Map<String, App> sApps = new HashMap<>();

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final List<App> mAll = new ArrayList<>(), mShown = new ArrayList<>();
    private final Apps mAdapter = new Apps();
    private TextView mClock, mDate, mEmpty;
    private EditText mSearch;
    private View mSearchPlace;
    private GridView mGrid;
    private Shade mShade;
    private Board mBoard;
    private String mWall;
    private static HomeActivity sSeen;  // while a person sees it
    private boolean mRead;
    private String mSeen = "";

    @Override protected void onCreate(Bundle state) {
        boolean live = LiveActivity.chosen(this) != null;
        if (live) LiveActivity.under(this);
        super.onCreate(state);
        LinearLayout all = Ui.column(this);
        mWall = Wallpaper.now(this);
        Tones.changed();
        all.setBackground(live ? Wallpaper.shade() : new Wallpaper(this, Tones.kept(this)));
        if (!live) getWindow().getDecorView().setBackgroundColor(Wallpaper.ground(night(), Tones.hue(Tones.kept(this))));

        mClock = Ui.text(this, "", 58, Color.WHITE);
        mClock.setTypeface(android.graphics.Typeface.create("sans-serif-light", 0));
        mClock.setIncludeFontPadding(false);
        mDate = Ui.text(this, "", 16, 0xF2FFFFFF);
        for (TextView t : new TextView[] {mClock, mDate}) {
            t.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            t.setShadowLayer(Ui.dp(this, 6), 0, Ui.dp(this, 1), 0x40000000);
        }
        all.addView(mClock, Ui.margin(Ui.wide(), this, 0, Shade.BAR, 0, 0));
        all.addView(mDate, Ui.margin(Ui.wide(), this, 0, 2, 0, 16));

        LinearLayout search = Ui.row(this);
        search.setBackground(Ui.round(this, night() ? 0x40FFFFFF : 0xF7FFFFFF, 24));
        Ui.pad(search, 16, 0, 8, 0);
        int color = night() ? Color.WHITE : 0xFF1B1A23, soft = night() ? 0xCCFFFFFF : 0xFF686676;
        ImageView glass = new ImageView(this);
        glass.setImageResource(R.drawable.search);
        glass.setImageTintList(android.content.res.ColorStateList.valueOf(soft));
        search.addView(glass, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        mSearch = new EditText(this);
        mSearch.setHint(R.string.search_apps);
        mSearch.setTextSize(16);
        mSearch.setTextColor(color);
        mSearch.setHintTextColor(soft);
        mSearch.setBackground(null);
        mSearch.setSingleLine();
        mSearch.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        mSearch.setImeOptions(EditorInfo.IME_ACTION_GO);
        mSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override public void afterTextChanged(Editable s) {
                filter();
            }
        });
        mSearch.setOnEditorActionListener((v, action, event) -> {
            if (!mShown.isEmpty() && mSearch.length() > 0) open(mShown.get(0));
            return true;
        });
        search.addView(mSearch, Ui.margin(Ui.rest(), this, 10, 0, 0, 0));
        LinearLayout middle = Ui.row(this);
        middle.setGravity(Gravity.CENTER);
        middle.addView(search, new LinearLayout.LayoutParams(searchWidth(), Ui.dp(this, 48)));
        mSearchPlace = search;
        all.addView(middle, Ui.wide());

        mBoard = new Board(this);
        all.addView(mBoard, Ui.margin(Ui.wide(), this, 0, 10, 0, 0));
        Board.background(all, () -> widgets(null));

        mEmpty = Ui.text(this, getText(R.string.empty_home), 16, Color.WHITE);
        mEmpty.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        mEmpty.setLineSpacing(0, 1.25f);
        mEmpty.setVisibility(View.GONE);
        Ui.pad(mEmpty, 40, 48, 40, 0);
        all.addView(mEmpty, Ui.wide());

        mGrid = new GridView(this);
        mGrid.setNumColumns(GridView.AUTO_FIT);
        mGrid.setColumnWidth(Ui.dp(this, 88));
        mGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        mGrid.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        mGrid.setClipToPadding(false);
        mGrid.setVerticalScrollBarEnabled(false);
        Ui.pad(mGrid, 12, 18, 12, 12);
        mGrid.setAdapter(mAdapter);
        android.view.GestureDetector held = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public void onLongPress(MotionEvent event) {
                if (mGrid.pointToPosition((int) event.getX(), (int) event.getY()) == GridView.INVALID_POSITION) widgets(null);
            }
        });
        mGrid.setOnTouchListener((v, event) -> {
            held.onTouchEvent(event);
            return false;
        });
        all.addView(mGrid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout dock = Ui.row(this);
        dock.setGravity(Gravity.CENTER);
        dock.setBackground(Ui.round(this, night() ? 0x2EFFFFFF : 0x4DFFFFFF, 28));
        Ui.pad(dock, 14, 10, 14, 10);
        dock(dock, R.drawable.store, 0xFF0F9D77, R.string.store, v -> startActivity(new Intent(this, StoreActivity.class)));
        dock(dock, R.drawable.globe, 0xFF2F74E8, R.string.browser, v -> browse());
        dock(dock, R.drawable.settings, 0xFF55607A, R.string.settings,
                v -> startActivity(new Intent(this, SettingsActivity.class)));
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        place.gravity = Gravity.CENTER_HORIZONTAL;
        all.addView(dock, Ui.margin(place, this, 0, 0, 0, 16));

        mShade = new Shade(this, all, mGrid);
        setContentView(mShade);
        mGrid.requestFocus();
        if (state != null && state.getBoolean("shade")) mShade.openNow();
        mTick.run();
        if (state == null) offered(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        offered(intent);
    }

    /** An app offers one of its widgets (requestPinAppWidget): only the person puts it here. */
    private void offered(Intent intent) {
        if (!"engine.WIDGET".equals(intent.getAction())) return;
        ComponentName provider = ComponentName.unflattenFromString(String.valueOf(intent.getStringExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER)));
        if (provider == null) return;
        for (AppWidgetProviderInfo info : AppWidgetManager.getInstance(this).getInstalledProvidersForPackage(provider.getPackageName(), null)) {
            if (!info.provider.equals(provider)) continue;
            CharSequence app = info.getActivityInfo().applicationInfo.loadLabel(getPackageManager());
            Ui.dialog(this).setTitle("\u2068" + info.loadLabel(getPackageManager()) + "\u2069")
                    .setMessage(getString(R.string.widget_offered, "\u2068" + app + "\u2069"))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.widget_add, (dialog, which) -> mBoard.add(provider)).show();
        }
    }

    /** What can be put on the home screen: of all apps, or of one. */
    private void widgets(String app) {
        startActivityForResult(new Intent(this, WidgetsActivity.class).putExtra(Intent.EXTRA_PACKAGE_NAME, app), WIDGETS);
    }

    @Override protected void onActivityResult(int asked, int result, Intent data) {
        super.onActivityResult(asked, result, data);
        if (asked == Board.CONFIGURE) mBoard.configured(result == RESULT_OK);
        else if (asked == WIDGETS && result == RESULT_OK) mBoard.add(data.getComponent());
    }

    @Override protected void onStart() {
        super.onStart();
        mBoard.listen(true);
    }

    @Override protected void onStop() {
        super.onStop();
        mBoard.listen(false);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("shade", mShade.open());  // (the switch for dark colours is in it)
    }

    /** As wide as is good for it. */
    private int searchWidth() {
        return Math.min(getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 40), Ui.dp(this, 560));
    }

    private boolean night() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override public void onConfigurationChanged(Configuration now) {
        super.onConfigurationChanged(now);
        mSearchPlace.getLayoutParams().width = searchWidth();  // (not recreate(): the person may be touching something)
        mSearchPlace.requestLayout();
    }

    /** There is another wallpaper.  From any thread. */
    static void repaint() {
        new Handler(Looper.getMainLooper()).post(() -> {
            if (sSeen != null) sSeen.recreate();
        });
    }

    @Override protected void onResume() {
        super.onResume();
        sSeen = this;
        if (!mWall.equals(Wallpaper.now(this))) {
            recreate();  // (the settings gave it another wallpaper, so other colours)
            return;
        }
        mMain.removeCallbacks(mTick);
        mTick.run();
        mMain.post(mLook);
        checkWindows();
    }

    /** Tells the person once when Windows blocks something, and again only if that changes. */
    private void checkWindows() {
        List<String> blocked = new ArrayList<>();
        List<CharSequence> words = new ArrayList<>();
        SettingsActivity.windowsAllows().forEach((group, yes) -> {
            if (yes) return;
            blocked.add(group);
            words.add(getText(SettingsActivity.words(group)));
        });
        android.content.SharedPreferences told = getSharedPreferences("home", MODE_PRIVATE);
        String now = String.join(",", blocked);
        if (now.equals(told.getString("blocked", ""))) return;
        told.edit().putString("blocked", now).apply();
        if (blocked.isEmpty()) return;
        Ui.dialog(this).setMessage(getString(R.string.blocked, String.join(", ", words)))
                .setPositiveButton(R.string.settings, (d, which) -> startActivity(new Intent(
                        android.provider.Settings.ACTION_PRIVACY_SETTINGS).setPackage(getPackageName())))
                .setNegativeButton(R.string.later, null).show();
    }

    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) mLook.run();
    }

    @Override protected void onPause() {
        super.onPause();
        if (sSeen == this) sSeen = null;
        mMain.removeCallbacks(mTick);
        mMain.removeCallbacks(mLook);
    }

    private final Runnable mTick = new Runnable() {
        @Override public void run() {
            Date now = new Date();
            mClock.setText(DateFormat.getTimeFormat(HomeActivity.this).format(now));
            mDate.setText(new java.text.SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(),
                    "EEEEdMMMM"), Locale.getDefault()).format(now));
            mShade.tick();
            mMain.removeCallbacks(this);
            mMain.postDelayed(this, 60000 - System.currentTimeMillis() % 60000 + 20);
        }
    };

    /** Another window may install an app at any time. */
    private final Runnable mLook = new Runnable() {
        @Override public void run() {
            new Thread(HomeActivity.this::read, "apps").start();
            if (!mShade.open()) mShade.notes();  // (open, it looks by itself)
            mMain.removeCallbacks(this);
            mMain.postDelayed(this, hasWindowFocus() ? 3000 : 15000);  // (work for the processor that nobody sees)
        }
    };

    private synchronized void read() {
        PackageManager packages = getPackageManager();
        List<ResolveInfo> found = packages.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        StringBuilder seen = new StringBuilder();
        for (ResolveInfo one : found) {
            seen.append(one.activityInfo.name).append(new java.io.File(one.activityInfo.applicationInfo.sourceDir).lastModified());
        }
        LauncherApps apps = getSystemService(LauncherApps.class);
        List<ShortcutInfo> pins = apps.getShortcuts(new LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED),
                Process.myUserHandle());
        for (ShortcutInfo one : pins) seen.append('\n').append(key(one));
        if (seen.toString().equals(mSeen)) return;
        mSeen = seen.toString();
        List<App> all = new ArrayList<>();
        for (ResolveInfo one : found) {
            String name = one.activityInfo.packageName;
            if (name.equals(getPackageName())) continue;
            String key = one.activityInfo.name + new java.io.File(one.activityInfo.applicationInfo.sourceDir).lastModified();
            App app = sApps.get(key);
            if (app == null) {
                app = new App();
                app.name = name;
                app.screen = new ComponentName(name, one.activityInfo.name);
                app.label = one.loadLabel(packages).toString();
                app.icon = icon(this, one.loadIcon(packages), 54);
                sApps.put(key, app);
            }
            all.add(app);
        }
        for (ShortcutInfo one : pins) {
            App app = sApps.get(key(one));
            if (app == null) {
                app = new App();
                app.name = one.getPackage();
                app.pin = one;
                app.label = one.getShortLabel().toString();
                Drawable picture = apps.getShortcutIconDrawable(one, getResources().getDisplayMetrics().densityDpi);
                try {
                    app.icon = icon(this, picture != null ? picture : packages.getApplicationIcon(app.name), 54);
                } catch (PackageManager.NameNotFoundException e) {
                    continue;  // just removed
                }
                sApps.put(key(one), app);
            }
            all.add(app);
        }
        Collator order = Collator.getInstance();
        all.sort((a, b) -> order.compare(a.label, b.label));
        mMain.post(() -> {
            mRead = true;
            mAll.clear();
            mAll.addAll(all);
            filter();
        });
    }

    private static String key(ShortcutInfo one) {
        return one.getPackage() + '\n' + one.getId() + '\n' + one.getShortLabel();
    }

    /** All icons get one shape: old ones that are not made for it stand on a white plate. */
    static Drawable icon(Context c, Drawable icon, int size) {
        int px = Ui.dp(c, size);
        Bitmap picture = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(picture);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Bitmap inside = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas in = new Canvas(inside);
        if (icon instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable parts = (AdaptiveIconDrawable) icon;
            int more = Math.round(px * AdaptiveIconDrawable.getExtraInsetFraction());
            for (Drawable part : new Drawable[] {parts.getBackground(), parts.getForeground()}) {
                if (part == null) continue;
                part.setBounds(-more, -more, px + more, px + more);
                part.draw(in);
            }
        } else {
            in.drawColor(Color.WHITE);
            int edge = Math.round(px * 0.13f);
            icon.setBounds(edge, edge, px - edge, px - edge);
            icon.draw(in);
        }
        paint.setShader(new android.graphics.BitmapShader(inside, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        float round = px * 0.29f;
        canvas.drawRoundRect(0, 0, px, px, round, round, paint);
        return new BitmapDrawable(c.getResources(), picture);
    }

    private void filter() {
        String words = mSearch.getText().toString().trim().toLowerCase(Locale.getDefault());
        mBoard.searching(!words.isEmpty());
        mShown.clear();
        for (App app : mAll) {
            if (words.isEmpty() || app.label.toLowerCase(Locale.getDefault()).contains(words)
                    || app.name.contains(words)) mShown.add(app);
        }
        boolean empty = mRead && mShown.isEmpty();
        mEmpty.setText(mAll.isEmpty() ? R.string.empty_home : R.string.nothing);
        mEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        mAdapter.notifyDataSetChanged();
    }

    private void open(App app) {
        if (app.pin != null) {
            open(app, getSystemService(LauncherApps.class), app.pin);
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(app.screen)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            Ui.message(this, app.label + ": " + e.getMessage());
        }
    }

    private void browse() {
        Intent own = getPackageManager().getLaunchIntentForPackage("engine.browser");
        startActivity(own != null ? own : new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/")));
    }

    private void dock(LinearLayout dock, int icon, int color, int words, View.OnClickListener click) {
        ImageView tile = Ui.tile(this, icon, color, 54);
        tile.setContentDescription(getText(words));
        tile.setTooltipText(getText(words));
        tile.setFocusable(true);
        tile.setOnClickListener(click);
        dock.addView(tile, Ui.margin((LinearLayout.LayoutParams) tile.getLayoutParams(), this, 9, 0, 9, 0));
    }

    /** What a long press on an app shows.  Its shortcuts are in files, which are not read on the thread of the screen. */
    private void menu(App app) {
        LauncherApps apps = getSystemService(LauncherApps.class);
        if (app.pin != null) {
            Ui.dialog(this).setTitle(app.label).setItems(new CharSequence[] {getText(R.string.open), getText(R.string.unpin)}, (dialog, which) -> {
                if (which == 0) open(app); else unpin(app, apps);
            }).show();
            return;
        }
        new Thread(() -> {
            List<ShortcutInfo> found = new ArrayList<>(apps.getShortcuts(new LauncherApps.ShortcutQuery().setPackage(app.name).setActivity(app.screen)
                    .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST | LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC),
                    Process.myUserHandle()));
            final boolean widgets = !android.appwidget.AppWidgetManager.getInstance(this)
                    .getInstalledProvidersForPackage(app.name, Process.myUserHandle()).isEmpty();
            mMain.post(() -> {
                if (!isFinishing() && !isDestroyed()) menu(app, apps, found, widgets);
            });
        }, "shortcuts").start();
    }

    private void unpin(App app, LauncherApps apps) {
        new Thread(() -> {
            List<String> stay = new ArrayList<>();
            for (ShortcutInfo one : apps.getShortcuts(new LauncherApps.ShortcutQuery().setPackage(app.name)
                    .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), Process.myUserHandle())) {
                if (!one.getId().equals(app.pin.getId())) stay.add(one.getId());
            }
            apps.pinShortcuts(app.name, stay, Process.myUserHandle());
            synchronized (this) {
                sApps.remove(key(app.pin));  // its picture may be another one the next time
            }
            read();
        }, "unpin").start();
    }

    private void menu(App app, LauncherApps apps, List<ShortcutInfo> shortcuts, boolean widgets) {
        shortcuts.sort(Comparator.comparing(ShortcutInfo::isDynamic).thenComparingInt(ShortcutInfo::getRank));  // (first those of its file)
        List<ShortcutInfo> own = shortcuts.subList(0, Math.min(shortcuts.size(), 4));  // as many as other home screens show
        List<CharSequence> words = new ArrayList<>(List.of(getText(R.string.open)));
        for (ShortcutInfo one : own) words.add(one.getShortLabel());
        words.addAll(List.of(getText(R.string.details), getText(R.string.save_apk), getText(R.string.remove)));
        if (widgets) words.add(getText(R.string.widgets));
        Ui.dialog(this).setTitle(app.label).setItems(words.toArray(new CharSequence[0]), (dialog, which) -> {
            Uri uri = Uri.fromParts("package", app.name, null);
            if (which == 0) open(app);
            else if (which <= own.size()) open(app, apps, own.get(which - 1));
            else if (which == own.size() + 1) startActivity(new Intent(this, SettingsActivity.class).setData(uri));
            else if (which == own.size() + 2) save(this, app.name);
            else if (which == own.size() + 3) startActivity(new Intent(Intent.ACTION_DELETE, uri));
            else widgets(app.name);
        }).show();
    }

    private void open(App app, LauncherApps apps, ShortcutInfo one) {
        try {
            apps.startShortcut(one, null, null);
        } catch (RuntimeException e) {
            Ui.message(this, app.label + ": " + e.getMessage());
        }
    }

    static void save(Activity a, String app) {
        new Thread(() -> {
            String words;
            try {
                words = a.getString(R.string.saved, "\u2068" + Downloads.keepInstalled(a, app) + "\u2069");
            } catch (Exception e) {
                words = a.getString(R.string.failed_save, e.getMessage());
            }
            String said = words;
            a.runOnUiThread(() -> Ui.message(a, said));
        }, "save").start();
    }

    private final class Apps extends BaseAdapter {
        @Override public int getCount() {
            return mShown.size();
        }

        @Override public App getItem(int at) {
            return mShown.get(at);
        }

        @Override public long getItemId(int at) {
            return at;
        }

        @Override public View getView(int at, View old, ViewGroup parent) {
            LinearLayout cell = (LinearLayout) old;
            if (cell == null) {
                cell = Ui.column(HomeActivity.this);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                Ui.pad(cell, 4, 10, 4, 8);
                cell.setBackground(Ui.touch(HomeActivity.this, 0x01FFFFFF, 18));
                cell.addView(new ImageView(HomeActivity.this), new LinearLayout.LayoutParams(
                        Ui.dp(HomeActivity.this, 54), Ui.dp(HomeActivity.this, 54)));
                TextView label = Ui.line(Ui.text(HomeActivity.this, "", 13, Color.WHITE), 1);
                label.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
                label.setShadowLayer(Ui.dp(HomeActivity.this, 3), 0, Ui.dp(HomeActivity.this, 1), 0x66000000);
                cell.addView(label, Ui.margin(Ui.wide(), HomeActivity.this, 0, 7, 0, 0));
            }
            App app = getItem(at);
            ((ImageView) cell.getChildAt(0)).setImageDrawable(app.icon);
            ((TextView) cell.getChildAt(1)).setText(app.label);
            cell.setContentDescription(app.label);
            cell.setOnClickListener(v -> open(app));
            cell.setOnLongClickListener(v -> {
                menu(app);
                return true;
            });
            cell.setOnContextClickListener(v -> {
                menu(app);
                return true;
            });
            cell.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() != MotionEvent.ACTION_DOWN
                        || (event.getButtonState() & MotionEvent.BUTTON_SECONDARY) == 0) return false;
                menu(app);
                return true;
            });
            return cell;
        }
    }
}
