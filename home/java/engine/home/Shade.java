// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.UiModeManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.BatteryManager;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.service.quicksettings.TileService;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The home screen with what a phone has above it: a line with the time, the network and the battery, and
 * the panel that is pulled down from there, with switches, two bars and the notifications of all apps.
 * While it is closed it asks for nothing but the notifications, and that only as often as HomeActivity does.
 */
final class Shade extends FrameLayout {
    static final int BAR = 30;
    private static final String TILES = "tiles";
    private static final int OFTEN = 1500;

    private final Activity mActivity;
    private final View mBehind, mScrolls;  // the home screen, and the list in it
    private final LinearLayout mBar, mIcons, mTiles, mBody, mMain;
    private final FrameLayout mPanel;
    private final ScrollView mScroll;
    private final TextView mTime, mPower, mClock, mDate, mNone;
    private final ImageView mNet, mQuiet;
    private final View mHeading;
    private final Notes mNotes;
    private final Loud mVolume, mBrightness;
    private final SharedPreferences mKept;
    private final int mSlop;
    private final Runnable mLook = this::look;
    private final OnBackInvokedCallback mBack = this::back;

    private float mOpen, mX, mY, mFrom;
    private boolean mStarts, mDrags, mHeard, mAsks;
    private VelocityTracker mSpeed;
    private ValueAnimator mMoves;
    private String mPage = "";
    private int mWifi = -2, mBluetooth = -2;  // -2: not asked yet, -1: this computer has none
    private String mName = "";  // of the network
    private boolean mOnline;

    Shade(Activity a, View behind, View scrolls) {
        super(a);
        mActivity = a;
        mBehind = behind;
        mScrolls = scrolls;
        mSlop = ViewConfiguration.get(a).getScaledTouchSlop();
        mKept = a.getSharedPreferences("home", Context.MODE_PRIVATE);
        addView(behind, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- the line at the top
        mBar = Ui.row(a);
        Ui.pad(mBar, 18, 0, 16, 0);
        mTime = Ui.text(a, "", 14, Color.WHITE);
        mTime.setTypeface(Ui.MEDIUM);
        mBar.addView(mTime);
        mIcons = Ui.row(a);
        mBar.addView(mIcons, Ui.margin(Ui.rest(), a, 8, 0, 8, 0));
        mQuiet = small(R.drawable.quiet);
        mQuiet.setContentDescription(a.getText(R.string.quiet));
        mNet = small(R.drawable.wifi);
        mPower = Ui.text(a, "", 11, 0xFF1B1A23);
        mPower.setTypeface(Ui.MEDIUM);
        mPower.setIncludeFontPadding(false);
        Ui.pad(mPower, 7, 2, 7, 2);
        mPower.setVisibility(GONE);
        mBar.addView(mPower, Ui.margin(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), a, 6, 0, 0, 0));
        mBar.setContentDescription(a.getText(R.string.shade));
        mBar.setFocusable(true);
        mBar.setOnClickListener(v -> settle(true));
        addView(mBar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, BAR)));

        // ---- the panel
        mPanel = new FrameLayout(a);
        mPanel.setBackgroundColor(Tones.of(a, R.color.shade));
        mPanel.setVisibility(INVISIBLE);
        mPanel.setClickable(true);
        mScroll = new ScrollView(a);
        mScroll.setFillViewport(true);
        mScroll.setVerticalScrollBarEnabled(false);
        FrameLayout middle = new FrameLayout(a);
        mBody = Ui.column(a);
        Ui.pad(mBody, 16, 14, 16, 40);
        middle.addView(mBody, new LayoutParams(width(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.TOP));
        middle.setOnClickListener(v -> settle(false));  // (the empty part)
        mScroll.addView(middle, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mPanel.addView(mScroll);
        View handle = new View(a);
        handle.setBackground(Ui.round(a, Tones.of(a, R.color.soft), 3));
        FrameLayout grip = new FrameLayout(a);
        grip.addView(handle, new LayoutParams(Ui.dp(a, 72), Ui.dp(a, 5), Gravity.CENTER));
        grip.setBackgroundColor(Tones.of(a, R.color.shade));
        grip.setContentDescription(a.getText(R.string.close));
        grip.setFocusable(true);
        grip.setOnClickListener(v -> settle(false));
        mPanel.addView(grip, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 28), Gravity.BOTTOM));
        addView(mPanel, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mMain = Ui.column(a);
        LinearLayout head = Ui.row(a);
        LinearLayout when = Ui.column(a);
        mClock = Ui.title(a, "", 34);
        mClock.setIncludeFontPadding(false);
        mDate = Ui.text(a, "", 14, Tones.of(a, R.color.soft));
        when.addView(mClock);
        when.addView(mDate, Ui.margin(Ui.wide(), a, 0, 2, 0, 0));
        head.addView(when, Ui.margin(Ui.rest(), a, 6, 0, 0, 0));
        head.addView(round(R.drawable.edit, R.string.tiles_choose, v -> choose()));
        head.addView(round(R.drawable.settings, R.string.settings, v -> leave(new Intent(a, SettingsActivity.class))));
        mMain.addView(head, Ui.wide());
        mBrightness = new Loud(a, "brightness");
        mMain.addView(mBrightness, Ui.margin(Ui.wide(), a, 0, 14, 0, 0));
        mTiles = Ui.column(a);
        mMain.addView(mTiles, Ui.margin(Ui.wide(), a, 0, 8, 0, 0));
        mVolume = new Loud(a, "volume");
        mMain.addView(mVolume, Ui.margin(Ui.wide(), a, 0, 14, 0, 0));
        LinearLayout heading = Ui.row(a);
        heading.addView(Ui.title(a, a.getText(R.string.notifications), 16), Ui.margin(Ui.rest(), a, 6, 0, 0, 0));
        mNotes = new Notes(a, () -> settle(false));
        TextView clear = Ui.button(a, R.string.clear_all, false, v -> {
            mNotes.clear();
            notes();
        });
        clear.setMinHeight(Ui.dp(a, 36));
        heading.addView(clear);
        mHeading = clear;
        mMain.addView(heading, Ui.margin(Ui.wide(), a, 0, 20, 0, 0));
        mMain.addView(mNotes, Ui.wide());
        mNone = Ui.text(a, a.getText(R.string.no_notifications), 14, Tones.of(a, R.color.soft));
        mNone.setTextAlignment(TEXT_ALIGNMENT_CENTER);
        Ui.pad(mNone, 0, 26, 0, 26);
        mMain.addView(mNone, Ui.wide());
        mBody.addView(mMain, Ui.wide());

        setOnApplyWindowInsetsListener((view, i) -> {
            android.graphics.Insets in = i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            view.setPadding(in.left, in.top, in.right, in.bottom);
            return WindowInsets.CONSUMED;
        });
        tick();
        notes();
    }

    private int width() {
        return Math.min(getResources().getDisplayMetrics().widthPixels, Ui.dp(mActivity, 620));
    }

    private ImageView small(int icon) {
        ImageView v = new ImageView(mActivity);
        v.setImageResource(icon);
        v.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        v.setVisibility(GONE);
        mBar.addView(v, Ui.margin(new LinearLayout.LayoutParams(Ui.dp(mActivity, 16), Ui.dp(mActivity, 16)), mActivity, 6, 0, 0, 0));
        return v;
    }

    private View round(int icon, int words, OnClickListener click) {
        ImageView v = new ImageView(mActivity);
        v.setImageResource(icon);
        v.setImageTintList(ColorStateList.valueOf(Tones.of(mActivity, R.color.text)));
        v.setBackground(Ui.touch(mActivity, Tones.of(mActivity, R.color.card), 22));
        int inside = Ui.dp(mActivity, 11);
        v.setPadding(inside, inside, inside, inside);
        v.setContentDescription(mActivity.getText(words));
        v.setTooltipText(mActivity.getText(words));
        v.setFocusable(true);
        v.setOnClickListener(click);
        v.setLayoutParams(Ui.margin(new LinearLayout.LayoutParams(Ui.dp(mActivity, 44), Ui.dp(mActivity, 44)), mActivity, 8, 0, 0, 0));
        return v;
    }

    // ---------------------------------------------------------------- what others tell
    private final BroadcastReceiver mBattery = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent now) {
            boolean there = now.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false);
            int percent = now.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / Math.max(1, now.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
            boolean plugged = now.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            mPower.setVisibility(there ? VISIBLE : GONE);
            mPower.setText(String.valueOf(percent));
            mPower.setContentDescription(mActivity.getString(plugged ? R.string.battery_plugged : R.string.battery_is, percent));
            mPower.setBackground(Ui.round(mActivity, plugged ? 0xFF8CF0B5 : percent <= 15 ? 0xFFFF9C9C : Color.WHITE, 9));
        }
    };

    private final ConnectivityManager.NetworkCallback mNetwork = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) {
            post(() -> online(true));
        }

        @Override public void onLost(Network network) {
            post(() -> online(false));
        }
    };

    private void online(boolean on) {
        mOnline = on;
        mNet.setVisibility(on ? VISIBLE : GONE);
        mNet.setContentDescription(mActivity.getText(R.string.network_on));
        if (mOpen > 0) computer();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mActivity.registerReceiver(mBattery, new IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED);
        ConnectivityManager network = mActivity.getSystemService(ConnectivityManager.class);
        online(network.getActiveNetwork() != null);
        network.registerDefaultNetworkCallback(mNetwork);
        mHeard = true;
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(mLook);
        if (!mHeard) return;
        mHeard = false;
        mActivity.unregisterReceiver(mBattery);
        mActivity.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(mNetwork);
    }

    /** Another minute. */
    void tick() {
        Date now = new Date();
        String time = DateFormat.getTimeFormat(mActivity).format(now);
        mTime.setText(time);
        mClock.setText(time);
        mDate.setText(new java.text.SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM"), Locale.getDefault()).format(now));
    }

    /** Reads the notifications, on another thread. */
    void notes() {
        if (mAsks) return;
        mAsks = true;
        new Thread(() -> {
            List<StatusBarNotification> all = Notes.now(mActivity);
            post(() -> {
                mAsks = false;
                if (!mActivity.isDestroyed()) show(all);
            });
        }, "notes").start();
    }

    private void show(List<StatusBarNotification> all) {
        mNotes.set(all);
        mQuiet.setVisibility(quiet() ? VISIBLE : GONE);
        mNone.setVisibility(mNotes.count() == 0 ? VISIBLE : GONE);
        mHeading.setVisibility(mNotes.clears() ? VISIBLE : INVISIBLE);
        Set<String> apps = new LinkedHashSet<>();
        for (StatusBarNotification one : all) apps.add(one.getPackageName());
        boolean same = mIcons.getChildCount() == Math.min(5, apps.size());
        int i = 0;
        for (String app : apps) if (i < 5) same &= mIcons.getChildAt(i++) instanceof ImageView v && app.equals(v.getTag());
        if (same) return;
        mIcons.removeAllViews();
        for (String app : apps) {
            if (mIcons.getChildCount() == 5) break;
            ImageView icon = new ImageView(mActivity);
            icon.setImageDrawable(Notes.icon(mActivity, app).getConstantState().newDrawable());
            icon.setTag(app);
            mIcons.addView(icon, Ui.margin(new LinearLayout.LayoutParams(Ui.dp(mActivity, 17), Ui.dp(mActivity, 17)), mActivity, 0, 0, 5, 0));
        }
        mBar.setContentDescription(all.isEmpty() ? mActivity.getText(R.string.shade) : mActivity.getString(R.string.shade_n, all.size()));
    }

    // ---------------------------------------------------------------- the switches
    /** act: what a touch on the picture does (null: nothing now); open: what one on the rest does, or null if that is the same; picture: of an app. */
    private record Tile(String id, int icon, CharSequence title, CharSequence more, boolean on, Runnable act, Runnable open, Icon picture) {
        Tile(String id, int icon, CharSequence title, CharSequence more, boolean on, Runnable act, Runnable open) {
            this(id, icon, title, more, on, act, open, null);
        }
    }

    /** The buttons of apps that the person has in the panel, <app>/<class>.  An app can ask for one too, so it is a setting. */
    private static final String APPS = "engine_tiles";

    private Set<String> chosenOfApps() {
        String all = Settings.Global.getString(mActivity.getContentResolver(), APPS);
        return all == null || all.isEmpty() ? new LinkedHashSet<>() : new LinkedHashSet<>(List.of(all.split(" ")));
    }

    private Tile ofApp(String name) {
        Object[] look = Phone.tileLook(name);
        if (look == null) return null;
        int state = (int) look[2];
        CharSequence more = look[1] != null && !look[1].toString().isBlank() ? "\u2068" + look[1] + "\u2069"
                : text(state == android.service.quicksettings.Tile.STATE_ACTIVE ? R.string.on : R.string.off);
        return new Tile(name, 0, "\u2068" + look[0] + "\u2069", more, state == android.service.quicksettings.Tile.STATE_ACTIVE,
                state == android.service.quicksettings.Tile.STATE_UNAVAILABLE ? null : () -> Phone.tileClick(name), null, (Icon) look[3]);
    }

    /** The apps with buttons in the panel hear that it is open, and what they say comes into it. */
    private void apps() {
        Phone.tilesOpen(mActivity, chosenOfApps().toArray(new String[0]), this::tiles, () -> settle(false));
    }

    private CharSequence text(int words) {
        return mActivity.getText(words);
    }

    private void windows(String page) {
        SettingsActivity.openWindows(mActivity, page);
        settle(false);
    }

    private void leave(Intent to) {
        mActivity.startActivity(to);
        settle(false);
    }

    private boolean night() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private boolean quiet() {
        return SettingsActivity.quiet(mActivity);
    }

    private static final String[] ALL = {"wifi", "bluetooth", "quiet", "dark", "flight", "place", "devices", "files",
            "shot", "cast", "hotspot", "night"};

    private Tile tile(String id) {
        Activity a = mActivity;
        switch (id) {
            case "wifi":
                if (mWifi < 0) return new Tile(id, R.drawable.globe, text(R.string.internet), text(mOnline ? R.string.connected : R.string.network_off),
                        mOnline, () -> windows("network"), null);
                return new Tile(id, R.drawable.wifi, text(R.string.wifi), mWifi == 0 ? text(R.string.off) : mName.isEmpty()
                        ? text(R.string.on) : "\u2068" + mName + "\u2069", mWifi == 1, () -> radio("wifi", mWifi != 1), () -> page("wifi"));
            case "bluetooth":
                if (mBluetooth < 0) return null;
                return new Tile(id, R.drawable.bluetooth, text(R.string.bluetooth_short), text(mBluetooth == 1 ? R.string.on : R.string.off),
                        mBluetooth == 1, () -> radio("bluetooth", mBluetooth != 1), () -> page("bluetooth"));
            case "flight": {
                if (mWifi < 0 && mBluetooth < 0) return null;
                boolean off = mWifi != 1 && mBluetooth != 1;
                return new Tile(id, R.drawable.flight, text(R.string.flight), text(off ? R.string.on : R.string.off), off, () -> flight(!off), null);
            }
            case "quiet": {
                boolean on = quiet();
                return new Tile(id, R.drawable.quiet, text(R.string.quiet), text(on ? R.string.on : R.string.off), on, () -> {
                    SettingsActivity.quiet(a, !on);
                    tiles();
                }, null);
            }
            case "dark":
                return new Tile(id, R.drawable.moon, text(R.string.dark), text(night() ? R.string.on : R.string.off), night(), () ->
                        a.getSystemService(UiModeManager.class).setNightMode(night() ? UiModeManager.MODE_NIGHT_NO : UiModeManager.MODE_NIGHT_YES), null);
            case "place": {
                Boolean yes = SettingsActivity.windowsAllows().get("location");
                boolean on = yes != null && yes;
                return new Tile(id, R.drawable.place, text(R.string.location), text(on ? R.string.on : R.string.off), on, () -> windows("privacy-location"), null);
            }
            case "devices": {
                Intent to = a.getPackageManager().getLaunchIntentForPackage("engine.devices");
                return to == null ? null : new Tile(id, R.drawable.lamp, text(R.string.devices), null, false, () -> leave(to), null);
            }
            case "files": {
                Intent to = a.getPackageManager().getLaunchIntentForPackage("engine.files");
                return to == null ? null : new Tile(id, R.drawable.folder, text(R.string.storage_files), null, false, () -> leave(to), null);
            }
            // These Windows does; it is asked, and shows what comes of it.
            case "shot":
                return new Tile(id, R.drawable.shot, text(R.string.tile_shot), null, false, () -> {
                    settle(false);
                    postDelayed(() -> SettingsActivity.open(a, "ms-screenclip:"), 600);  // (without the panel in the picture)
                }, null);
            case "cast":
                return new Tile(id, R.drawable.cast, text(R.string.tile_cast), null, false, () -> {
                    SettingsActivity.open(a, "ms-settings-connectabledevices:devicediscovery");
                    settle(false);
                }, null);
            case "hotspot":
                return new Tile(id, R.drawable.hotspot, text(R.string.hotspot), null, false, () -> windows("network-mobilehotspot"), null);
            case "night":
                return new Tile(id, R.drawable.sun, text(R.string.night_light), null, false, () -> windows("nightlight"), null);
            default:
                return null;
        }
    }

    private void radio(String what, boolean on) {
        if (what.equals("wifi")) mWifi = on ? 1 : 0;
        else mBluetooth = on ? 1 : 0;
        if (!on && what.equals("wifi")) mName = "";
        tiles();
        Computer.ask(mActivity, what, on ? "1" : "0", text -> {
            if (Computer.number(text) != (on ? 1 : 0)) Ui.message(mActivity, text(R.string.radio_refused));
            computer();
        });
    }

    /** Both radios off; and then those that were on before. */
    private void flight(boolean on) {
        if (on) {
            mKept.edit().putString("flight", (mWifi == 1 ? "wifi " : "") + (mBluetooth == 1 ? "bluetooth" : "")).apply();
            if (mWifi == 1) radio("wifi", false);
            if (mBluetooth == 1) radio("bluetooth", false);
            return;
        }
        String before = mKept.getString("flight", "wifi bluetooth");
        if (mWifi == 0 && (before.contains("wifi") || mBluetooth < 0)) radio("wifi", true);
        if (mBluetooth == 0 && (before.contains("bluetooth") || mWifi < 0)) radio("bluetooth", true);
    }

    private Set<String> chosen() {
        return mKept.getStringSet(TILES, Set.of("wifi", "bluetooth", "quiet", "dark", "flight", "devices"));
    }

    private void choose() {
        PackageManager packages = mActivity.getPackageManager();
        List<ResolveInfo> apps = packages.queryIntentServices(new Intent(TileService.ACTION_QS_TILE), 0);
        apps.removeIf(one -> !"android.permission.BIND_QUICK_SETTINGS_TILE".equals(one.serviceInfo.permission));
        List<CharSequence> names = new ArrayList<>(List.of(text(R.string.internet), text(R.string.bluetooth_short), text(R.string.quiet), text(R.string.dark),
                text(R.string.flight), text(R.string.location), text(R.string.devices), text(R.string.storage_files),
                text(R.string.tile_shot), text(R.string.tile_cast), text(R.string.hotspot), text(R.string.night_light)));
        boolean[] on = new boolean[ALL.length + apps.size()];
        for (int i = 0; i < ALL.length; i++) on[i] = chosen().contains(ALL[i]);
        for (int i = 0; i < apps.size(); i++) {
            ResolveInfo one = apps.get(i);
            String label = one.loadLabel(packages).toString(), app = one.serviceInfo.applicationInfo.loadLabel(packages).toString();
            names.add("\u2068" + label + "\u2069" + (label.equals(app) ? "" : " (\u2068" + app + "\u2069)"));
            on[ALL.length + i] = chosenOfApps().contains(name(one));
        }
        Ui.dialog(mActivity).setTitle(R.string.tiles_choose).setMultiChoiceItems(names.toArray(new CharSequence[0]), on, (dialog, which, yes) -> on[which] = yes)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.tiles_save, (dialog, which) -> {
                    Set<String> now = new LinkedHashSet<>();
                    for (int i = 0; i < ALL.length; i++) if (on[i]) now.add(ALL[i]);
                    mKept.edit().putStringSet(TILES, now).apply();
                    Set<String> ofApps = chosenOfApps();  // (those stay where they are, and new ones come after them)
                    for (int i = 0; i < apps.size(); i++) {
                        if (on[ALL.length + i]) ofApps.add(name(apps.get(i)));
                        else ofApps.remove(name(apps.get(i)));
                    }
                    Settings.Global.putString(mActivity.getContentResolver(), APPS, ofApps.isEmpty() ? null : String.join(" ", ofApps));
                    tiles();
                    apps();
                }).show();
    }

    private static String name(ResolveInfo one) {
        return new android.content.ComponentName(one.serviceInfo.packageName, one.serviceInfo.name).flattenToString();
    }

    private void tiles() {
        Activity a = mActivity;
        mTiles.removeAllViews();
        Set<String> chosen = chosen();
        List<Tile> all = new ArrayList<>();
        for (String id : ALL) {
            Tile one = chosen.contains(id) ? tile(id) : null;
            if (one != null) all.add(one);
        }
        for (String name : chosenOfApps()) {
            Tile one = ofApp(name);
            if (one != null) all.add(one);
        }
        int across = width() >= Ui.dp(a, 560) ? 3 : 2;
        LinearLayout row = null;
        for (int i = 0; i < (all.size() + across - 1) / across * across; i++) {
            if (i % across == 0) mTiles.addView(row = Ui.row(a), Ui.margin(Ui.wide(), a, 0, 8, 0, 0));
            LinearLayout.LayoutParams place = Ui.margin(new LinearLayout.LayoutParams(0, Ui.dp(a, 68), 1), a, i % across == 0 ? 0 : 8, 0, 0, 0);
            row.addView(i < all.size() ? view(all.get(i)) : new View(a), place);
        }
    }

    private View view(Tile t) {
        Activity a = mActivity;
        int ink = Tones.of(a, t.on ? R.color.on_accent : R.color.text), soft = t.on ? ink & 0xFFFFFF | 0xCC000000 : Tones.of(a, R.color.soft);
        LinearLayout tile = Ui.row(a);
        // One that is on is another colour and also another shape.
        tile.setBackground(Ui.touch(a, Tones.of(a, t.on ? R.color.accent : R.color.card), t.on ? 20 : 34));
        ImageView icon = new ImageView(a);
        if (t.picture == null) icon.setImageResource(t.icon);
        else icon.setImageDrawable(t.picture.loadDrawable(a));
        icon.setImageTintList(ColorStateList.valueOf(ink));
        int inside = Ui.dp(a, 11);
        icon.setPadding(inside, inside, inside, inside);
        if (t.open != null) {  // two parts: the picture switches, and the rest shows more
            icon.setBackground(Ui.touch(a, t.on ? 0x33FFFFFF : Tones.of(a, R.color.accent_soft), t.on ? 14 : 23));
            icon.setContentDescription(t.title + ", " + text(t.on ? R.string.turn_off : R.string.turn_on));
            icon.setFocusable(true);
            icon.setOnClickListener(v -> t.act.run());
        }
        tile.addView(icon, Ui.margin(new LinearLayout.LayoutParams(Ui.dp(a, 46), Ui.dp(a, 46)), a, 11, 0, 8, 0));
        LinearLayout words = Ui.column(a);
        TextView title = Ui.line(Ui.text(a, t.title, 15, ink), t.more == null ? 2 : 1);
        title.setTypeface(Ui.MEDIUM);
        words.addView(title, Ui.wide());
        if (t.more != null) words.addView(Ui.line(Ui.text(a, t.more, 12, soft), 1), Ui.wide());
        tile.addView(words, Ui.margin(Ui.rest(), a, 0, 0, 10, 0));
        tile.setFocusable(true);
        tile.setContentDescription(t.title + (t.more == null ? "" : ", " + t.more));
        if (t.act != null) tile.setOnClickListener(v -> (t.open != null ? t.open : t.act).run());
        tile.setAlpha(t.act != null ? 1 : 0.5f);
        return tile;
    }

    /** Asks the computer, for what the panel shows. */
    private void computer() {
        Computer.ask(mActivity, "wifi", null, wifi -> {
            mWifi = Computer.number(wifi);
            if (mWifi != 1) mName = "";
            tiles();
            if (mWifi == 1) Computer.ask(mActivity, "networks", null, list -> {
                String name = "";
                for (String line : list.split("\n")) {
                    String[] parts = line.split("\t", -1);
                    if (parts.length == 6 && parts[5].equals("1")) name = parts[1];
                }
                if (name.equals(mName)) return;
                mName = name;
                tiles();
            });
        });
        Computer.ask(mActivity, "bluetooth", null, bluetooth -> {
            mBluetooth = Computer.number(bluetooth);
            tiles();
        });
    }

    private void page(String name) {
        if (name.equals(mPage)) return;
        mPage = name;
        mBody.removeAllViews();
        mScroll.setScrollY(0);
        if (name.isEmpty()) {
            mBody.addView(mMain, Ui.wide());
            computer();
            return;
        }
        LinearLayout bar = Ui.row(mActivity);
        ImageView back = (ImageView) round(R.drawable.back, R.string.back, v -> page(""));
        bar.addView(back);
        bar.addView(Ui.title(mActivity, text(name.equals("wifi") ? R.string.wifi : R.string.bluetooth_short), 22), Ui.margin(Ui.rest(), mActivity, 12, 0, 0, 0));
        mBody.addView(bar, Ui.margin(Ui.wide(), mActivity, 0, 0, 0, 10));
        mBody.addView(new Nets(mActivity, name.equals("wifi")), Ui.wide());
    }

    // ---------------------------------------------------------------- opening and closing
    boolean open() {
        return mOpen > 0;
    }

    /** At once, as after the colours have changed. */
    void openNow() {
        post(() -> {
            begins();
            set(1);
            ends(true);
        });
    }

    private void back() {
        if (mPage.isEmpty()) settle(false);
        else page("");
    }

    private void look() {
        removeCallbacks(mLook);
        if (mOpen == 0 || !isAttachedToWindow() || getWindowVisibility() != VISIBLE) return;
        if (mPage.isEmpty()) notes();
        postDelayed(mLook, OFTEN);
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        look();
    }

    /** It is about to be seen. */
    private void begins() {
        if (mPanel.getVisibility() == VISIBLE) return;
        mPanel.setVisibility(VISIBLE);
        android.view.inputmethod.InputMethodManager keys = mActivity.getSystemService(android.view.inputmethod.InputMethodManager.class);
        keys.hideSoftInputFromWindow(getWindowToken(), 0);
        tick();
        apps();
        tiles();
        notes();
        computer();
        mVolume.look();
        mBrightness.look();
        mActivity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, mBack);
    }

    private void set(float open) {
        mOpen = Math.max(0, Math.min(1, open));
        mPanel.setTranslationY((mOpen - 1) * Math.max(1, mPanel.getHeight()));
        mBar.setAlpha(1 - mOpen);
    }

    private void ends(boolean open) {
        if (open) {
            mPanel.requestFocus();
            mBehind.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            mBehind.setVisibility(INVISIBLE);  // (nothing draws what nobody sees)
            look();
            return;
        }
        if (mPanel.getVisibility() != VISIBLE) return;
        mPanel.setVisibility(INVISIBLE);
        mNotes.closed();
        Phone.tilesClose();
        page("");
        mScroll.setScrollY(0);
        removeCallbacks(mLook);
        mActivity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(mBack);
    }

    private void seeBehind() {
        mBehind.setVisibility(VISIBLE);
        mBehind.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    void settle(boolean open) {
        if (mMoves != null) mMoves.cancel();
        if (open) begins();
        seeBehind();
        ValueAnimator moves = ValueAnimator.ofFloat(mOpen, open ? 1 : 0);
        moves.setDuration(Math.round(90 + 230 * Math.abs((open ? 1 : 0) - mOpen)));
        moves.setInterpolator(new PathInterpolator(0.2f, 0, 0, 1));
        moves.addUpdateListener(m -> set((float) m.getAnimatedValue()));
        moves.addListener(new android.animation.AnimatorListenerAdapter() {
            private boolean mStopped;

            @Override public void onAnimationCancel(android.animation.Animator animation) {
                mStopped = true;
            }

            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (mMoves == animation) mMoves = null;
                if (!mStopped) ends(open);
            }
        });
        mMoves = moves;
        moves.start();
    }

    private boolean begins(MotionEvent event) {
        float dx = event.getX() - mX, dy = event.getY() - mY;
        if (!mStarts || Math.abs(dy) < mSlop || Math.abs(dy) < 1.5f * Math.abs(dx)) return false;
        mStarts = false;
        if (dy > 0 == mOpen > 0) return false;  // open and down, or closed and up
        if (mMoves != null) mMoves.cancel();
        if (dy > 0) begins();
        seeBehind();
        mFrom = mOpen;
        mY = event.getY();
        mDrags = true;
        return true;
    }

    private void down(MotionEvent event) {
        mX = event.getX();
        mY = event.getY();
        mDrags = false;
        // From the top, or anywhere on the home screen where its list has nothing above; and closed from the end of the panel.
        mStarts = mOpen > 0 ? !mScroll.canScrollVertically(1) || mY > getHeight() - Ui.dp(mActivity, 36)
                : mY < Ui.dp(mActivity, BAR + 14) || !mScrolls.canScrollVertically(-1);
        if (mSpeed != null) mSpeed.recycle();
        mSpeed = VelocityTracker.obtain();
        mSpeed.addMovement(event);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: down(event); return false;
            case MotionEvent.ACTION_MOVE:
                if (mSpeed != null) mSpeed.addMovement(event);
                return begins(event);
            default: return false;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (mSpeed != null) mSpeed.addMovement(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                if (mDrags || begins(event)) set(mFrom + (event.getY() - mY) / Math.max(1, getHeight()));
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!mDrags) return true;
                mDrags = false;
                float speed = 0;
                if (mSpeed != null) {
                    mSpeed.computeCurrentVelocity(1000);
                    speed = mSpeed.getYVelocity();
                    mSpeed.recycle();
                    mSpeed = null;
                }
                int fast = Ui.dp(mActivity, 500);
                settle(speed > fast || speed > -fast && mOpen > (mFrom > 0.5f ? 0.7f : 0.25f));
                return true;
            default:
                return true;
        }
    }

    @Override protected void onConfigurationChanged(Configuration now) {
        super.onConfigurationChanged(now);
        mBody.getLayoutParams().width = width();
        mBody.requestLayout();
        if (mOpen > 0) tiles();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        post(() -> set(mOpen));
    }
}
