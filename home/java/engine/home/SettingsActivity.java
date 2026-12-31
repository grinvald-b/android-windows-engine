// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.Activity;
import android.app.UiModeManager;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The settings of the phone.  What belongs to Windows opens in the settings of Windows. */
public final class SettingsActivity extends Activity {
    private static final String PAGE = "page";
    /** Which page an app asks for. */
    private static final Map<String, String> ACTIONS = new java.util.HashMap<>();

    private static void actions(String page, String... names) {
        for (String name : names) ACTIONS.put("android.settings." + name, page);
    }

    static {
        actions("wifi", "WIFI_SETTINGS", "panel.action.WIFI");
        actions("bluetooth", "BLUETOOTH_SETTINGS");
        actions("network", "WIRELESS_SETTINGS", "AIRPLANE_MODE_SETTINGS", "DATA_ROAMING_SETTINGS", "DATA_USAGE_SETTINGS",
                "panel.action.INTERNET_CONNECTIVITY");
        actions("display", "DISPLAY_SETTINGS");
        actions("access", "ACCESSIBILITY_SETTINGS");
        actions("sound", "SOUND_SETTINGS", "panel.action.VOLUME");
        actions("notifications", "ALL_APPS_NOTIFICATION_SETTINGS", "NOTIFICATION_SETTINGS", "ZEN_MODE_SETTINGS");
        actions("battery", "BATTERY_SAVER_SETTINGS");
        actions("apps", "APPLICATION_SETTINGS", "MANAGE_APPLICATIONS_SETTINGS", "MANAGE_ALL_APPLICATIONS_SETTINGS",
                "MANAGE_DEFAULT_APPS_SETTINGS",
                "MANAGE_UNKNOWN_APP_SOURCES", "action.MANAGE_OVERLAY_PERMISSION",
                "action.MANAGE_WRITE_SETTINGS", "REQUEST_SCHEDULE_EXACT_ALARM", "IGNORE_BATTERY_OPTIMIZATION_SETTINGS");
        actions("privacy", "PRIVACY_SETTINGS", "LOCATION_SOURCE_SETTINGS", "SECURITY_SETTINGS");
        actions("storage", "INTERNAL_STORAGE_SETTINGS", "MEMORY_CARD_SETTINGS");
        actions("time", "DATE_SETTINGS", "LOCALE_SETTINGS", "HARD_KEYBOARD_SETTINGS");
        actions("keyboards", "INPUT_METHOD_SETTINGS", "INPUT_METHOD_SUBTYPE_SETTINGS");
        actions("passwords", "REQUEST_SET_AUTOFILL_SERVICE");
        actions("language", "APP_LOCALE_SETTINGS");
        actions("listeners", "ACTION_NOTIFICATION_LISTENER_SETTINGS", "NOTIFICATION_LISTENER_DETAIL_SETTINGS");
        actions("files", "MANAGE_ALL_FILES_ACCESS_PERMISSION", "MANAGE_APP_ALL_FILES_ACCESS_PERMISSION");
        actions("about", "DEVICE_INFO_SETTINGS");
        actions("accounts", "SYNC_SETTINGS", "ADD_ACCOUNT_SETTINGS");
    }

    private static final String ALL_FILES = "android.permission.MANAGE_EXTERNAL_STORAGE";
    /** The groups of permissions: the name in the engine, words and a colour. */
    private static final Object[][] GROUPS = {
            {"camera", R.string.camera, 0xFF0F9D77}, {"microphone", R.string.microphone, 0xFFE8505B},
            {"location", R.string.location, 0xFF2F74E8}, {"files", R.string.storage_files, 0xFFB9791B},
            {"contacts", R.string.contacts, 0xFF8A5CE0}, {"calendar", R.string.calendar, 0xFFEE7B30},
            {"phone", R.string.phone, 0xFF1F9D76}, {"notifications", R.string.notifications, 0xFFD64C8B},
            {"nearby", R.string.nearby, 0xFF2A9BB5}, {"body", R.string.body, 0xFF4E8F3A}};

    private LinearLayout mBody;
    private String mPage, mApp;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        Uri uri = intent.getData();
        mApp = uri != null && "package".equals(uri.getScheme()) ? uri.getSchemeSpecificPart() : null;
        if (mApp == null) mApp = intent.getStringExtra(Settings.EXTRA_APP_PACKAGE);  // (its notifications)
        String page = intent.getStringExtra(PAGE);
        String asked = ACTIONS.get(String.valueOf(intent.getAction()));
        if ("language".equals(asked) && mApp == null) asked = "apps";
        boolean ofApp = "language".equals(asked) || "files".equals(asked) || "passwords".equals(asked);  // (pages that one app has too)
        mPage = page != null ? page : mApp != null && !ofApp ? "app" : asked != null ? asked : "main";
        // (Another app asks to remove it.  The person decides in the question that comes.)
        if (state == null && mApp != null && intent.getBooleanExtra("engine.remove", false)) {
            startActivity(new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", mApp, null)));
        }
    }

    @Override protected void onResume() {
        super.onResume();
        fill();  // (again each time: Windows or another window may have changed things)
    }

    private void fill() {
        int scroll = mBody == null ? 0 : ((View) mBody.getParent().getParent()).getScrollY();
        switch (mPage) {
            case "network": network(); break;
            case "wifi": case "bluetooth": radio(); break;
            case "notifications": notifications(); break;
            case "battery": battery(); break;
            case "display": display(); break;
            case "access": access(); break;
            case "sound": sound(); break;
            case "apps": apps(); break;
            case "app": app(); break;
            case "language": language(); break;
            case "files": files(); break;
            case "privacy": privacy(); break;
            case "storage": storage(); break;
            case "screen": screen(); break;
            case "past": past(); break;
            case "listeners": listeners(); break;
            case "keyboards": keyboards(); break;
            case "passwords": passwords(); break;
            case "time": time(); break;
            case "about": about(); break;
            case "accounts": accounts(); break;
            default: main(); break;
        }
        View scroller = (View) mBody.getParent().getParent();
        scroller.post(() -> scroller.setScrollY(scroll));
    }

    // ---------------------------------------------------------------- the pieces
    private void page(int title) {
        mBody = Ui.page(this, getText(title));
    }

    private LinearLayout card() {
        LinearLayout card = Ui.column(this);
        Ui.corners(card, 24);
        mBody.addView(card, Ui.margin(Ui.wide(), this, 0, 6, 0, 10));
        return card;
    }

    private void line(LinearLayout card, View item) {
        int color = Tones.of(this, R.color.card);
        item.setBackground(item.hasOnClickListeners() ? Ui.touch(this, color, 5) : Ui.round(this, color, 5));
        card.addView(item, Ui.margin(Ui.wide(), this, 0, card.getChildCount() > 0 ? 2 : 0, 0, 0));
    }

    private void note(CharSequence words) {
        mBody.addView(Ui.text(this, words, 13, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 8, 4, 8, 8));
    }

    private void go(LinearLayout card, int icon, int color, int words, CharSequence more, String page) {
        line(card, Ui.item(this, Ui.tile(this, icon, color, 38), getText(words), more, null,
                v -> startActivity(new Intent(this, SettingsActivity.class).putExtra(PAGE, page))));
    }

    /** A line that opens a page of the settings of Windows. */
    private void windows(LinearLayout card, int icon, int color, int words, CharSequence more, String page) {
        line(card, Ui.item(this, Ui.tile(this, icon, color, 38), getText(words), more, null, v -> openWindows(this, page)));
    }

    static void openWindows(Activity a, String page) {
        open(a, "ms-settings:" + page);
    }

    /** Something that Windows itself shows. */
    static void open(Activity a, String address) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address)));
        } catch (RuntimeException e) {
            android.util.Log.w("settings", "Windows does not open " + address, e);
            Ui.message(a, a.getText(R.string.windows_cannot));
        }
    }

    private Switch toggle(boolean on) {
        Switch s = Ui.toggle(this);
        s.setChecked(on);
        s.setClickable(false);  // the whole line is the button
        s.setFocusable(false);
        return s;
    }

    private void choice(LinearLayout card, int words, boolean chosen, Runnable click) {
        choice(card, getText(words), chosen, click);
    }

    private void choice(LinearLayout card, CharSequence words, boolean chosen, Runnable click) {
        line(card, Ui.item(this, radio(chosen), words, null, null, v -> click.run()));
    }

    private RadioButton radio(boolean chosen) {
        RadioButton button = new RadioButton(this);
        button.setButtonTintList(new android.content.res.ColorStateList(new int[][] {{android.R.attr.state_checked}, {}},
                new int[] {Tones.of(this, R.color.accent), Tones.of(this, R.color.soft)}));
        button.setChecked(chosen);
        button.setClickable(false);  // the whole line is the button
        button.setFocusable(false);
        return button;
    }

    // ---------------------------------------------------------------- the pages
    /** All that can be found, by the words in it: a name, more words, a picture, a colour, and a page here or "ms-settings:" and one of Windows. */
    private static final Object[][] FIND = {
            {R.string.wifi, R.string.find_network, R.drawable.wifi, 0xFF2F74E8, "wifi"},
            {R.string.bluetooth_short, R.string.find_bluetooth, R.drawable.bluetooth, 0xFF2A9BB5, "bluetooth"},
            {R.string.network, R.string.find_network, R.drawable.globe, 0xFF1E8E5A, "network"},
            {R.string.links, R.string.find_browser, R.drawable.globe, 0xFF1E8E5A, "network"},
            {R.string.vpn, R.string.find_network, R.drawable.lock, 0xFF55607A, "ms-settings:network-vpn"},
            {R.string.hotspot, R.string.find_network, R.drawable.wifi, 0xFF55607A, "ms-settings:network-mobilehotspot"},
            {R.string.printers, R.string.find_none, R.drawable.settings, 0xFF55607A, "ms-settings:printers"},
            {R.string.brightness, R.string.find_display, R.drawable.sun, 0xFF8A5CE0, "display"},
            {R.string.theme, R.string.find_display, R.drawable.moon, 0xFF8A5CE0, "display"},
            {R.string.wallpaper, R.string.find_display, R.drawable.palette, 0xFF8A5CE0, "display"},
            {R.string.text_size, R.string.find_display, R.drawable.palette, 0xFF8A5CE0, "display"},
            {R.string.moves, R.string.find_moves, R.drawable.palette, 0xFF8A5CE0, "display"},
            {R.string.access, R.string.find_access, R.drawable.person, 0xFF2A9BB5, "access"},
            {R.string.bold, R.string.find_access, R.drawable.person, 0xFF2A9BB5, "access"},
            {R.string.contrast, R.string.find_access, R.drawable.person, 0xFF2A9BB5, "access"},
            {R.string.magnifier, R.string.find_access, R.drawable.search, 0xFF55607A, "ms-settings:easeofaccess-magnifier"},
            {R.string.narrator, R.string.find_access, R.drawable.volume, 0xFF55607A, "ms-settings:easeofaccess-narrator"},
            {R.string.color_filters, R.string.find_access, R.drawable.palette, 0xFF55607A, "ms-settings:easeofaccess-colorfilter"},
            {R.string.captions, R.string.find_access, R.drawable.info, 0xFF55607A, "ms-settings:easeofaccess-closedcaptioning"},
            {R.string.night_light, R.string.find_display, R.drawable.sun, 0xFF55607A, "ms-settings:nightlight"},
            {R.string.volume, R.string.find_sound, R.drawable.volume, 0xFFEE7B30, "sound"},
            {R.string.microphone, R.string.find_permission, R.drawable.lock, 0xFFE8505B, "privacy"},
            {R.string.camera, R.string.find_permission, R.drawable.lock, 0xFFE8505B, "privacy"},
            {R.string.location, R.string.find_permission, R.drawable.place, 0xFFE8505B, "privacy"},
            {R.string.hello, R.string.find_permission, R.drawable.lock, 0xFFE8505B, "privacy"},
            {R.string.quiet, R.string.find_sound, R.drawable.quiet, 0xFFD64C8B, "notifications"},
            {R.string.notifications, R.string.find_sound, R.drawable.bell, 0xFFD64C8B, "notifications"},
            {R.string.app_list, R.string.find_apps, R.drawable.apps, 0xFF0F9D77, "apps"},
            {R.string.screen, R.string.find_screen, R.drawable.lamp, 0xFF8A5CE0, "screen"},
            {R.string.past, R.string.find_past, R.drawable.clock, 0xFFD64C8B, "past"},
            {R.string.listeners, R.string.find_listeners, R.drawable.bell, 0xFF2A9BB5, "listeners"},
            {R.string.keyboards, R.string.find_keyboards, R.drawable.keyboard, 0xFF6C5CE7, "keyboards"},
            {R.string.passwords, R.string.find_passwords, R.drawable.lock, 0xFF0F9D77, "passwords"},
            {R.string.battery, R.string.find_battery, R.drawable.battery, 0xFF1E8E5A, "battery"},
            {R.string.battery_saver, R.string.find_battery, R.drawable.battery, 0xFF55607A, "ms-settings:batterysaver"},
            {R.string.storage, R.string.find_storage, R.drawable.storage, 0xFFB9791B, "storage"},
            {R.string.accounts, R.string.find_accounts, R.drawable.person, 0xFF2F74E8, "accounts"},
            {R.string.time, R.string.find_time, R.drawable.clock, 0xFFD64C8B, "time"},
            {R.string.hours, R.string.find_time, R.drawable.clock, 0xFFD64C8B, "time"},
            {R.string.about_phone, R.string.find_about, R.drawable.info, 0xFF55607A, "about"}};

    private String mFind = "";

    private void main() {
        page(R.string.settings);
        LinearLayout search = Ui.row(this);
        search.setBackground(Ui.round(this, Tones.of(this, R.color.card), 28));
        Ui.pad(search, 18, 0, 14, 0);
        ImageView glass = new ImageView(this);
        glass.setImageResource(R.drawable.search);
        glass.setImageTintList(android.content.res.ColorStateList.valueOf(Tones.of(this, R.color.soft)));
        search.addView(glass, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        android.widget.EditText field = new android.widget.EditText(this);
        field.setHint(R.string.find_settings);
        field.setHintTextColor(Tones.of(this, R.color.soft));
        field.setTextColor(Tones.of(this, R.color.text));
        field.setTextSize(16);
        field.setBackground(null);
        field.setSingleLine();
        field.setText(mFind);
        search.addView(field, Ui.margin(Ui.rest(), this, 10, 0, 0, 0));
        mBody.addView(search, Ui.margin(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 52)), this, 0, 2, 0, 8));
        LinearLayout list = Ui.column(this);
        mBody.addView(list, Ui.wide());
        LinearLayout page = mBody;
        Runnable show = () -> {
            list.removeAllViews();
            mBody = list;  // (where card() puts its cards)
            if (mFind.isBlank()) all();
            else found(mFind.trim());
            mBody = page;
        };
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override public void afterTextChanged(android.text.Editable now) {
                mFind = now.toString();
                show.run();
            }
        });
        show.run();
        mBody.setFocusableInTouchMode(true);
        mBody.requestFocus();  // (the keyboard belongs to the field only once it is touched)
    }

    private void all() {
        Account[] accounts = AccountManager.get(this).getAccounts();
        LinearLayout card = card();
        go(card, R.drawable.person, 0xFF2F74E8, R.string.accounts, accounts.length > 0 ? "\u2066" + accounts[0].name + "\u2069"
                : getText(R.string.accounts_note), "accounts");
        card = card();
        go(card, R.drawable.wifi, 0xFF2F74E8, R.string.wifi, getText(online() ? R.string.network_on : R.string.network_off), "wifi");
        go(card, R.drawable.bluetooth, 0xFF2A9BB5, R.string.bluetooth_short, getText(R.string.bluetooth_note), "bluetooth");
        go(card, R.drawable.globe, 0xFF1E8E5A, R.string.network, getText(R.string.network_more), "network");
        card = card();
        go(card, R.drawable.bell, 0xFFD64C8B, R.string.notifications, getText(quiet(this) ? R.string.quiet_on : R.string.notifications_note), "notifications");
        go(card, R.drawable.volume, 0xFFEE7B30, R.string.sound, getText(R.string.sound_note), "sound");
        go(card, R.drawable.palette, 0xFF8A5CE0, R.string.display, getText(R.string.display_more), "display");
        card = card();
        go(card, R.drawable.apps, 0xFF0F9D77, R.string.app_list, getString(R.string.app_count, installed().size()), "apps");
        go(card, R.drawable.lock, 0xFFE8505B, R.string.privacy, getText(R.string.privacy_note), "privacy");
        card = card();
        go(card, R.drawable.lamp, 0xFF8A5CE0, R.string.screen, getText(R.string.screen_note), "screen");
        go(card, R.drawable.storage, 0xFFB9791B, R.string.storage, free(), "storage");
        go(card, R.drawable.battery, 0xFF1E8E5A, R.string.battery, battery(power()), "battery");
        card = card();
        go(card, R.drawable.person, 0xFF2A9BB5, R.string.access, getText(R.string.access_note), "access");
        go(card, R.drawable.clock, 0xFFD64C8B, R.string.time, null, "time");
        go(card, R.drawable.info, 0xFF55607A, R.string.about_phone, "\u2066" + Build.MODEL + "\u2069", "about");
    }

    private void found(String words) {
        String wanted = words.toLowerCase(java.util.Locale.ROOT).replace('\u2011', '-');
        LinearLayout card = card();
        for (Object[] one : FIND) {
            String all = (getText((int) one[0]) + " " + getText((int) one[1])).toLowerCase(java.util.Locale.ROOT).replace('\u2011', '-');
            if (!all.contains(wanted)) continue;
            String page = (String) one[4];
            if (page.startsWith("ms-settings:")) windows(card, (int) one[2], (int) one[3], (int) one[0], getText(R.string.in_windows), page.substring(12));
            else go(card, (int) one[2], (int) one[3], (int) one[0], null, page);
        }
        PackageManager packages = getPackageManager();
        for (ApplicationInfo app : installed()) {
            String label = app.loadLabel(packages).toString();
            if (label.toLowerCase(java.util.Locale.ROOT).contains(wanted)) app(card, app, label, null);
        }
        if (card.getChildCount() == 0) note(getString(R.string.nothing_found, "\u2068" + words + "\u2069"));
    }

    // ---------------------------------------------------------------- what comes from the computer
    private void radio() {
        boolean wifi = mPage.equals("wifi");
        page(wifi ? R.string.wifi : R.string.bluetooth_short);
        mBody.addView(new Nets(this, wifi), Ui.wide());
    }

    private Intent power() {
        return registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }

    private CharSequence battery(Intent now) {
        if (now == null || !now.getBooleanExtra(android.os.BatteryManager.EXTRA_PRESENT, false)) return getText(R.string.battery_none);
        int percent = now.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 0) * 100 / Math.max(1, now.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100));
        return getString(now.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0 ? R.string.battery_plugged : R.string.battery_is, percent);
    }

    /** A bar that only shows how much of something there is. */
    private View bar(int percent, int color) {
        android.widget.ProgressBar bar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(percent);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(color));
        bar.setLayoutParams(Ui.wide());
        return bar;
    }

    private void battery() {
        page(R.string.battery);
        Intent now = power();
        LinearLayout card = card(), column = Ui.column(this);
        Ui.pad(column, 18, 18, 18, 18);
        column.addView(Ui.title(this, battery(now), 22), Ui.wide());
        if (now != null && now.getBooleanExtra(android.os.BatteryManager.EXTRA_PRESENT, false)) {
            int percent = now.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 0) * 100
                    / Math.max(1, now.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100));
            column.addView(bar(percent, Tones.of(this, percent <= 15 ? R.color.bad : R.color.good)), Ui.margin(Ui.wide(), this, 0, 12, 0, 0));
            int status = now.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, 0);
            column.addView(Ui.text(this, getText(status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ? R.string.battery_charging
                    : status == android.os.BatteryManager.BATTERY_STATUS_FULL ? R.string.battery_full
                    : status == android.os.BatteryManager.BATTERY_STATUS_NOT_CHARGING ? R.string.battery_waits : R.string.battery_used), 14,
                    Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 0, 8, 0, 0));
        }
        line(card, column);
        card = card();
        windows(card, R.drawable.battery, 0xFF1E8E5A, R.string.battery_saver, getText(R.string.in_windows), "batterysaver");
        windows(card, R.drawable.settings, 0xFF55607A, R.string.battery_sleep, getText(R.string.in_windows), "powersleep");
        note(getText(R.string.battery_note));
    }

    /** "Do not disturb", by hand or by its hours. */
    static boolean quiet(Activity a) {
        return a.getSystemService(android.app.NotificationManager.class).getCurrentInterruptionFilter()
                != android.app.NotificationManager.INTERRUPTION_FILTER_ALL;
    }

    static void quiet(Activity a, boolean on) {
        Settings.Global.putString(a.getContentResolver(), "zen_mode", on ? "1" : "0");
        Settings.Global.putString(a.getContentResolver(), "engine_quiet_off", on ? null : String.valueOf(System.currentTimeMillis()));
    }

    /** The apps that do nothing while they are closed.  (runtime/wake.cc reads it.) */
    private static final String ASLEEP = "engine_asleep_apps";

    /** Whether the notifications of an app come without a sound and without a window. */
    static boolean silent(Activity a, String app) {
        return isAmong(a, "engine_silent_apps", app);
    }

    static void silent(Activity a, String app, boolean yes) {
        among(a, "engine_silent_apps", app, yes);
    }

    private static boolean isAmong(Activity a, String list, String app) {
        String all = Settings.Global.getString(a.getContentResolver(), list);
        return all != null && List.of(all.split(" ")).contains(app);
    }

    private static void among(Activity a, String list, String app, boolean yes) {
        String all = Settings.Global.getString(a.getContentResolver(), list);
        java.util.TreeSet<String> now = new java.util.TreeSet<>(all == null ? List.of() : List.of(all.split(" ")));
        if (yes) now.add(app);
        else now.remove(app);
        Settings.Global.putString(a.getContentResolver(), list, now.isEmpty() ? null : String.join(" ", now));
    }

    /** The hours of "do not disturb", in minutes of the day, or null. */
    private int[] hours() {
        String kept = Settings.Global.getString(getContentResolver(), "engine_quiet_hours");
        if (kept == null) return null;
        String[] parts = kept.split("-");
        return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
    }

    private void hours(int[] hours) {
        Settings.Global.putString(getContentResolver(), "engine_quiet_off", null);
        put("engine_quiet_hours", hours == null ? null : hours[0] + "-" + hours[1]);
    }

    private String clock(int minutes) {
        java.util.Calendar time = java.util.Calendar.getInstance();
        time.set(java.util.Calendar.HOUR_OF_DAY, minutes / 60);
        time.set(java.util.Calendar.MINUTE, minutes % 60);
        return "\u2066" + android.text.format.DateFormat.getTimeFormat(this).format(time.getTime()) + "\u2069";
    }

    private void hour(LinearLayout card, int words, int[] hours, int which) {
        line(card, Ui.item(this, null, getText(words), clock(hours[which]), null, v -> new android.app.TimePickerDialog(this, (picker, hour, minute) -> {
            hours[which] = hour * 60 + minute;
            hours(hours);
        }, hours[which] / 60, hours[which] % 60, android.text.format.DateFormat.is24HourFormat(this)).show()));
    }

    private void quiet(LinearLayout card) {
        boolean on = quiet(this);
        line(card, Ui.item(this, Ui.tile(this, R.drawable.quiet, 0xFFD64C8B, 38), getText(R.string.quiet), getText(R.string.quiet_note), toggle(on),
                v -> {
                    quiet(this, !on);
                    fill();
                }));
        int[] hours = hours();
        line(card, Ui.item(this, null, getText(R.string.quiet_hours), getText(R.string.quiet_hours_note), toggle(hours != null),
                v -> hours(hours == null ? new int[] {22 * 60, 7 * 60} : null)));
        if (hours == null) return;
        hour(card, R.string.quiet_from, hours, 0);
        hour(card, R.string.quiet_until, hours, 1);
    }

    private void notifications() {
        page(R.string.notifications);
        quiet(card());
        go(card(), R.drawable.clock, 0xFFD64C8B, R.string.past, getText(R.string.past_short), "past");
        go(card(), R.drawable.bell, 0xFF2A9BB5, R.string.listeners, getText(R.string.listeners_short), "listeners");
        PackageManager packages = getPackageManager();
        Map<String, ApplicationInfo> sorted = new TreeMap<>(Collator.getInstance());
        for (ApplicationInfo app : installed()) sorted.put(app.loadLabel(packages) + "\0" + app.packageName, app);
        mBody.addView(Ui.heading(this, getText(R.string.notifications_apps)));
        LinearLayout card = card();
        sorted.forEach((label, app) -> {
            List<String> names;
            try {
                names = groups(packages.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)).get("notifications");
            } catch (PackageManager.NameNotFoundException e) {
                return;  // it was removed right now
            }
            if (names == null) return;
            Switch toggle = toggle(packages.checkPermission(names.get(0), app.packageName) == PackageManager.PERMISSION_GRANTED);
            line(card, Ui.item(this, picture(app), label.substring(0, label.indexOf('\0')), null, toggle, v -> {
                boolean want = !toggle.isChecked();
                Phone.permission(this, app.packageName, names.get(0), want);
                toggle.setChecked(want);
            }));
        });
        if (card.getChildCount() == 0) note(getText(R.string.notifications_none));
        windows(card(), R.drawable.settings, 0xFF55607A, R.string.notifications_windows, null, "notifications");
    }

    private boolean online() {
        ConnectivityManager network = getSystemService(ConnectivityManager.class);
        return network != null && network.getActiveNetwork() != null;
    }

    private String free() {
        return getString(R.string.storage_free, Ui.size(Environment.getDataDirectory().getUsableSpace()));
    }

    private void network() {
        page(R.string.network);
        LinearLayout card = card();
        line(card, Ui.item(this, Ui.tile(this, R.drawable.wifi, online() ? 0xFF1E8E5A : 0xFFC4314B, 38),
                getText(online() ? R.string.network_on : R.string.network_off), getText(R.string.network_note), null, null));
        windows(card, R.drawable.settings, 0xFF2F74E8, R.string.network_open, null, "network");
        windows(card, R.drawable.lock, 0xFF55607A, R.string.vpn, getText(R.string.in_windows), "network-vpn");
        windows(card, R.drawable.wifi, 0xFF55607A, R.string.hotspot, getText(R.string.in_windows), "network-mobilehotspot");
        windows(card, R.drawable.settings, 0xFF55607A, R.string.printers, getText(R.string.in_windows), "printers");
        Intent devices = getPackageManager().getLaunchIntentForPackage("engine.devices");
        if (devices != null) {
            line(card, Ui.item(this, Ui.tile(this, R.drawable.wifi, 0xFFF2A33A, 38), getText(R.string.devices),
                    getText(R.string.devices_note), null, v -> startActivity(devices)));
        }
        mBody.addView(Ui.heading(this, getText(R.string.links)));
        card = card();
        String chosen = Settings.Global.getString(getContentResolver(), "engine_links");
        Map<String, CharSequence> others = new TreeMap<>();  // the other browsers: who opens any address
        for (android.content.pm.ResolveInfo one : getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_VIEW,
                Uri.parse("http://www.example.com/")).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_DEFAULT_ONLY)) {
            String name = one.activityInfo.packageName;
            if (!name.equals("engine.browser")) others.put(name, one.activityInfo.applicationInfo.loadLabel(getPackageManager()));
        }
        boolean there = "windows".equals(chosen), other = chosen != null && others.containsKey(chosen);
        choice(card, R.string.links_here, !there && !other, () -> put("engine_links", "phone"));
        for (Map.Entry<String, CharSequence> one : others.entrySet()) {
            choice(card, one.getValue(), one.getKey().equals(chosen), () -> put("engine_links", one.getKey()));
        }
        choice(card, R.string.links_windows, there, () -> put("engine_links", "windows"));
    }

    private void put(String name, String value) {
        Settings.Global.putString(getContentResolver(), name, value);
        fill();
    }

    private void display() {
        page(R.string.display);
        UiModeManager modes = getSystemService(UiModeManager.class);
        // (The service tells what there is now; "as Windows is" is known only here.)
        int now = Settings.Secure.getInt(getContentResolver(), "ui_night_mode", UiModeManager.MODE_NIGHT_AUTO);
        mBody.addView(new Loud(this, "brightness"), Ui.margin(Ui.wide(), this, 0, 6, 0, 0));
        mBody.addView(Ui.heading(this, getText(R.string.wallpaper)));
        walls(card());
        mBody.addView(Ui.heading(this, getText(R.string.theme)));
        LinearLayout card = card();
        choice(card, R.string.theme_auto, now == UiModeManager.MODE_NIGHT_AUTO,
                () -> modes.setNightMode(UiModeManager.MODE_NIGHT_AUTO));
        choice(card, R.string.theme_light, now == UiModeManager.MODE_NIGHT_NO,
                () -> modes.setNightMode(UiModeManager.MODE_NIGHT_NO));
        choice(card, R.string.theme_dark, now == UiModeManager.MODE_NIGHT_YES,
                () -> modes.setNightMode(UiModeManager.MODE_NIGHT_YES));
        textSize();
        card = card();
        moves(card);
        boolean fast = !"0".equals(Settings.Global.getString(getContentResolver(), "engine_graphics"));
        line(card, Ui.item(this, Ui.tile(this, R.drawable.palette, 0xFF2A9BB5, 38), getText(R.string.graphics),
                getText(R.string.graphics_note), toggle(fast), v -> put("engine_graphics", fast ? "0" : "1")));
        windows(card, R.drawable.sun, 0xFF55607A, R.string.night_light, getText(R.string.in_windows), "nightlight");
    }

    /** For people who see or hear less, or whom movement disturbs. */
    private void access() {
        page(R.string.access);
        textSize();
        LinearLayout card = card();
        secure(card, R.string.bold, R.string.bold_note, "font_weight_adjustment", "300");
        secure(card, R.string.contrast, R.string.contrast_note, "high_text_contrast_enabled", "1");
        moves(card);
        mBody.addView(Ui.heading(this, getText(R.string.by_windows)));
        card = card();
        windows(card, R.drawable.search, 0xFF2F74E8, R.string.magnifier, getText(R.string.magnifier_note), "easeofaccess-magnifier");
        windows(card, R.drawable.volume, 0xFFEE7B30, R.string.narrator, getText(R.string.narrator_note), "easeofaccess-narrator");
        windows(card, R.drawable.palette, 0xFF8A5CE0, R.string.color_filters, getText(R.string.color_filters_note), "easeofaccess-colorfilter");
        windows(card, R.drawable.info, 0xFF55607A, R.string.captions, getText(R.string.captions_note), "easeofaccess-closedcaptioning");
    }

    private void secure(LinearLayout card, int words, int more, String name, String value) {
        boolean on = value.equals(Settings.Secure.getString(getContentResolver(), name));
        line(card, Ui.item(this, null, getText(words), getText(more), toggle(on), v -> {
            Settings.Secure.putString(getContentResolver(), name, on ? "0" : value);
            fill();
        }));
    }

    private void moves(LinearLayout card) {
        boolean moves = Settings.Global.getFloat(getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1) != 0;
        line(card, Ui.item(this, Ui.tile(this, R.drawable.palette, 0xFF8A5CE0, 38), getText(R.string.moves),
                getText(R.string.moves_note), toggle(moves), v -> put(Settings.Global.ANIMATOR_DURATION_SCALE, moves ? "0" : "1")));
    }

    private void textSize() {
        mBody.addView(Ui.heading(this, getText(R.string.text_size)));
        LinearLayout card = card();
        float size = Settings.System.getFloat(getContentResolver(), Settings.System.FONT_SCALE, 1);
        int[] words = {R.string.small, R.string.normal, R.string.large, R.string.huge};
        float[] sizes = {0.85f, 1, 1.2f, 1.45f};
        for (int i = 0; i < sizes.length; i++) {
            float value = sizes[i];
            choice(card, words[i], Math.abs(size - value) < 0.05f, () -> Settings.System.putFloat(
                    getContentResolver(), Settings.System.FONT_SCALE, value));
        }
        note(getText(R.string.text_example));
    }

    // (247 is the violet that the phone comes with.)
    private static final int[] WALLS = {Tones.FIRST, 210, 165, 120, 25, 335};
    private static final int[] WALL_NAMES = {R.string.wall_violet, R.string.wall_blue, R.string.wall_sea, R.string.wall_green,
            R.string.wall_orange, R.string.wall_pink};

    /** The wallpapers, side by side; the colours of all screens go by the one that is chosen. */
    private void walls(LinearLayout card) {
        String now = Tones.kept(this);
        LinearLayout row = Ui.row(this);
        Ui.pad(row, 12, 14, 12, 14);
        for (int i = 0; i < WALLS.length; i++) {
            int hue = WALLS[i];
            boolean chosen = !now.startsWith("p") && !now.startsWith("l") && Tones.hue(now) == hue;
            ImageView one = new ImageView(this);
            one.setImageDrawable(new Wallpaper(this, String.valueOf(hue)));
            Ui.corners(one, chosen ? 14 : 24);  // (chosen, it has another shape too)
            android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
            int edge = Ui.dp(this, 4);
            frame.setPadding(edge, edge, edge, edge);
            frame.addView(one, new android.widget.FrameLayout.LayoutParams(-1, -1));
            if (chosen) frame.setBackground(Ui.round(this, Tones.of(this, R.color.accent), 18));
            frame.setContentDescription(getText(WALL_NAMES[i]));
            frame.setSelected(chosen);
            frame.setFocusable(true);
            frame.setOnClickListener(v -> wall(String.valueOf(hue)));
            row.addView(frame, Ui.margin(new LinearLayout.LayoutParams(0, Ui.dp(this, 72), 1), this, 3, 0, 3, 0));
        }
        line(card, row);
        line(card, Ui.item(this, Ui.tile(this, R.drawable.palette, 0xFF0F9D77, 38), getText(R.string.wall_own),
                getText(now.startsWith("p") ? R.string.wall_own_now : R.string.wall_own_note), null,
                v -> startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), PICTURE)));
        line(card, Ui.item(this, Ui.tile(this, R.drawable.palette, 0xFF8A5CE0, 38), getText(R.string.live),
                getText(now.startsWith("l") ? R.string.live_now : R.string.live_note), null,
                v -> startActivity(new Intent(this, LiveActivity.class))));
    }

    private static final int PICTURE = 1, RING = 16;  // (and the kind of the sound)

    private void wall(String kept) {
        Settings.Global.putString(getContentResolver(), Tones.KEPT, kept);
        Tones.changed();
        fill();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request >= RING && result == RESULT_OK && data != null) {
            android.media.RingtoneManager.setActualDefaultRingtoneUri(this, request - RING,
                    data.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI, android.net.Uri.class));
            fill();
            return;
        }
        if (request != PICTURE || result != RESULT_OK || data == null || data.getData() == null) return;
        new Thread(() -> {
            try {
                String kept = Wallpaper.take(this, data.getData());
                runOnUiThread(() -> wall(kept));
            } catch (java.io.IOException | RuntimeException e) {
                android.util.Log.w("settings", "no wallpaper of it", e);
                runOnUiThread(() -> Ui.message(this, getText(R.string.wall_failed)));
            }
        }, "wallpaper").start();
    }

    /** How loud one kind of sound of the phone is, on top of the loudness of the computer. */
    private void stream(LinearLayout card, int words, int stream) {
        android.media.AudioManager audio = getSystemService(android.media.AudioManager.class);
        int most = audio.getStreamMaxVolume(stream);
        LinearLayout column = Ui.column(this);
        Ui.pad(column, 18, 14, 18, 16);
        column.addView(Ui.text(this, getText(words), 15, Tones.of(this, R.color.text)), Ui.margin(Ui.wide(), this, 0, 0, 0, 8));
        Thick bar = new Thick(this, R.drawable.volume, R.drawable.mute, getText(words), value -> {
            int wanted = Math.round(value * most / 100f);
            if (wanted != audio.getStreamVolume(stream)) audio.setStreamVolume(stream, wanted, 0);
        });
        bar.set(audio.getStreamVolume(stream) * 100 / Math.max(1, most));
        column.addView(bar, Ui.wide());
        line(card, column);
    }

    /** The sound that apps play for one kind of news, unless they have one of their own.  The list is the one that apps open too. */
    private void ring(LinearLayout card, int words, int kind) {
        android.net.Uri now = android.media.RingtoneManager.getActualDefaultRingtoneUri(this, kind);
        android.media.Ringtone sound = now == null ? null : android.media.RingtoneManager.getRingtone(this, now);
        line(card, Ui.item(this, null, getText(words), sound == null ? getText(R.string.ring_none) : sound.getTitle(this), null,
                v -> startActivityForResult(new Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER)
                        .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE, kind)
                        .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TITLE, getText(words))
                        .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
                        .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, now), RING + kind)));
    }

    private void sound() {
        page(R.string.sound);
        mBody.addView(Ui.heading(this, getText(R.string.sound_computer)));
        mBody.addView(new Loud(this, "volume"), Ui.margin(Ui.wide(), this, 0, 2, 0, 8));
        mBody.addView(Ui.heading(this, getText(R.string.sound_phone)));
        LinearLayout card = card();
        stream(card, R.string.sound_media, android.media.AudioManager.STREAM_MUSIC);
        stream(card, R.string.notifications, android.media.AudioManager.STREAM_NOTIFICATION);
        stream(card, R.string.sound_ring, android.media.AudioManager.STREAM_RING);
        stream(card, R.string.sound_alarm, android.media.AudioManager.STREAM_ALARM);
        card = card();
        ring(card, R.string.ring_calls, android.media.RingtoneManager.TYPE_RINGTONE);
        ring(card, R.string.ring_notes, android.media.RingtoneManager.TYPE_NOTIFICATION);
        ring(card, R.string.ring_alarms, android.media.RingtoneManager.TYPE_ALARM);
        quiet(card());
        windows(card(), R.drawable.settings, 0xFF55607A, R.string.sound_open, getText(R.string.sound_open_note), "sound");
    }

    private void time() {
        page(R.string.time);
        java.util.Date now = new java.util.Date();
        LinearLayout card = card();
        line(card, Ui.item(this, Ui.tile(this, R.drawable.clock, 0xFFD64C8B, 38),
                android.text.format.DateFormat.getTimeFormat(this).format(now),
                android.text.format.DateFormat.getLongDateFormat(this).format(now) + "\n"
                        + java.util.TimeZone.getDefault().getDisplayName(), null, null));
        boolean all = android.text.format.DateFormat.is24HourFormat(this);
        line(card, Ui.item(this, null, getText(R.string.hours), all ? "\u206613:00\u2069" : "\u20661:00 PM\u2069", toggle(all), v -> {
            Settings.System.putString(getContentResolver(), Settings.System.TIME_12_24, all ? "12" : "24");
            fill();
        }));
        card = card();
        go(card, R.drawable.keyboard, 0xFF6C5CE7, R.string.keyboards, getText(R.string.keyboards_short), "keyboards");
        card = card();
        windows(card, R.drawable.clock, 0xFF55607A, R.string.time_open, null, "dateandtime");
        windows(card, R.drawable.globe, 0xFF55607A, R.string.language_windows, getText(R.string.language_windows_note), "regionlanguage");
    }

    // ---------------------------------------------------------------- how long each app was in front
    private int mAgo;  // the day that is shown: 0 is today

    /** What each app wrote about itself (framework/java/engine/Front.java), by day. */
    private Map<ApplicationInfo, Map<String, Long>> fronts() {
        Map<ApplicationInfo, Map<String, Long>> all = new java.util.LinkedHashMap<>();
        for (ApplicationInfo app : getPackageManager().getInstalledApplications(0)) {  // (also the browser and the files)
            if (app.packageName.equals(getPackageName())) continue;
            Map<String, Long> days = front(app.packageName);
            if (days != null) all.put(app, days);
        }
        return all;
    }

    /** Null: it was never there. */
    private static Map<String, Long> front(String app) {
        File file = new File("/data/system/boxes/" + app, "front.txt");
        if (!file.exists()) return null;
        Map<String, Long> days = new java.util.HashMap<>();
        try {
            for (String line : java.nio.file.Files.readAllLines(file.toPath())) {
                String[] parts = line.split(" ");
                days.put(parts[0], Long.parseLong(parts[1]));
            }
        } catch (java.io.IOException | RuntimeException e) {
            android.util.Log.w("settings", "the times of " + app, e);
        }
        return days;
    }

    /** The notifications of the last day that each app wrote down (framework/java/engine/Notices.java), the newest first. */
    /** The apps that may read the notifications of all others.  On a phone too this is no question in a window: the person has to come here. */
    private void listeners() {
        page(R.string.listeners);
        note(getText(R.string.listeners_note));
        PackageManager packages = getPackageManager();
        String kept = Settings.Secure.getString(getContentResolver(), LISTENERS);
        java.util.TreeSet<String> now = new java.util.TreeSet<>(kept == null ? List.of() : List.of(kept.split(":")));
        LinearLayout list = null;
        for (android.content.pm.ResolveInfo one : packages.queryIntentServices(new Intent("android.service.notification.NotificationListenerService"), 0)) {
            if (!"android.permission.BIND_NOTIFICATION_LISTENER_SERVICE".equals(one.serviceInfo.permission)) continue;
            ApplicationInfo app = one.serviceInfo.applicationInfo;
            String name = new android.content.ComponentName(app.packageName, one.serviceInfo.name).flattenToString();
            boolean on = now.contains(name);
            String label = app.loadLabel(packages).toString(), part = one.loadLabel(packages).toString();
            if (list == null) list = card();
            line(list, Ui.item(this, picture(app), label, part.equals(label) ? null : part, toggle(on), v -> {
                if (on) {
                    now.remove(name);
                    listeners(now);
                    return;
                }
                Ui.dialog(this).setTitle(label).setMessage(R.string.listeners_ask).setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.listeners_allow, (d, which) -> {
                            now.add(name);
                            listeners(now);
                        }).show();
            }));
        }
        if (list == null) note(getText(R.string.listeners_none));
    }

    private void listeners(java.util.Set<String> now) {
        Settings.Secure.putString(getContentResolver(), LISTENERS, now.isEmpty() ? null : String.join(":", now));
        fill();
    }

    private static final String LISTENERS = "enabled_notification_listeners";

    /** The keyboard of the computer, and those of apps, of which one can be on the screen too.  (framework/java/engine/Keyboards.java) */
    private void keyboards() {
        page(R.string.keyboards);
        note(getText(R.string.keyboards_note));
        PackageManager packages = getPackageManager();
        String kept = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        android.content.ComponentName chosen = kept == null ? null : android.content.ComponentName.unflattenFromString(kept);
        LinearLayout list = null, none = card();
        boolean any = false;
        for (android.content.pm.ResolveInfo one : packages.queryIntentServices(new Intent(android.view.inputmethod.InputMethod.SERVICE_INTERFACE), PackageManager.GET_META_DATA)) {
            if (!"android.permission.BIND_INPUT_METHOD".equals(one.serviceInfo.permission)) continue;
            android.view.inputmethod.InputMethodInfo info;
            try {
                info = new android.view.inputmethod.InputMethodInfo(this, one);
            } catch (Exception e) {  // (an app can have anything in its file for that)
                android.util.Log.w("home", one.serviceInfo + " is no keyboard: " + e);
                continue;
            }
            android.content.ComponentName name = info.getComponent();
            boolean on = name.equals(chosen);
            any |= on;
            String label = one.loadLabel(packages).toString(), app = one.serviceInfo.applicationInfo.loadLabel(packages).toString();
            if (list == null) list = card();
            line(list, Ui.item(this, picture(one.serviceInfo.applicationInfo), label, app.equals(label) ? null : app, toggle(on), v -> {
                if (on) keyboard(null);
                else Ui.dialog(this).setTitle(label).setMessage(R.string.keyboards_ask).setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.keyboards_use, (d, which) -> keyboard(name.flattenToShortString())).show();
            }));
            if (on && info.getSettingsActivity() != null) {
                line(list, Ui.item(this, null, getText(R.string.keyboards_settings), null, null, v -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_MAIN).setClassName(name.getPackageName(), info.getSettingsActivity()));
                    } catch (android.content.ActivityNotFoundException | SecurityException e) {
                        android.widget.Toast.makeText(this, R.string.keyboards_no_settings, android.widget.Toast.LENGTH_LONG).show();
                    }
                }));
            }
        }
        line(none, Ui.item(this, Ui.tile(this, R.drawable.keyboard, 0xFF55607A, 38), getText(R.string.keyboards_computer),
                getText(any ? R.string.keyboards_too : R.string.keyboards_only), null, null));
        if (list == null) note(getText(R.string.keyboards_none));
    }

    /** The apps that keep passwords, of which one can fill them into other apps.  (framework/java/engine/Autofill.java) */
    private void passwords() {
        page(R.string.passwords);
        note(getText(R.string.passwords_note));
        PackageManager packages = getPackageManager();
        String kept = Settings.Secure.getString(getContentResolver(), "autofill_service");
        android.content.ComponentName chosen = kept == null ? null : android.content.ComponentName.unflattenFromString(kept);
        LinearLayout list = null;
        for (android.content.pm.ResolveInfo one : packages.queryIntentServices(
                new Intent(android.service.autofill.AutofillService.SERVICE_INTERFACE), PackageManager.GET_META_DATA)) {
            if (!android.Manifest.permission.BIND_AUTOFILL_SERVICE.equals(one.serviceInfo.permission)) continue;
            android.content.ComponentName name = new android.content.ComponentName(one.serviceInfo.packageName, one.serviceInfo.name);
            boolean on = name.equals(chosen);
            String label = one.loadLabel(packages).toString(), app = one.serviceInfo.applicationInfo.loadLabel(packages).toString();
            Runnable ask = () -> Ui.dialog(this).setTitle(label).setMessage(R.string.passwords_ask).setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.passwords_use, (d, which) -> passwords(name.flattenToShortString())).show();
            if (list == null) list = card();
            line(list, Ui.item(this, picture(one.serviceInfo.applicationInfo), label, app.equals(label) ? null : app, toggle(on), v -> {
                if (on) passwords(null);
                else ask.run();
            }));
            if (on) setResult(name.getPackageName().equals(mApp) ? RESULT_OK : RESULT_CANCELED);
            else if (name.getPackageName().equals(mApp) && !mAsked) {  // (that app sent the person here for it)
                mAsked = true;
                ask.run();
            }
        }
        if (list == null) note(getText(R.string.passwords_none));
    }

    private boolean mAsked;

    /** Null: none. */
    private void passwords(String name) {
        Settings.Secure.putString(getContentResolver(), "autofill_service", name);
        setResult(RESULT_CANCELED);
        fill();
    }

    /** Null: only that of the computer. */
    private void keyboard(String name) {
        android.content.ContentResolver to = getContentResolver();
        Settings.Secure.putString(to, Settings.Secure.ENABLED_INPUT_METHODS, name);
        // (Else a keyboard of Android stays away, because the computer has keys.)
        Settings.Secure.putString(to, "show_ime_with_hard_keyboard", name == null ? null : "1");
        Settings.Secure.putString(to, Settings.Secure.DEFAULT_INPUT_METHOD, name);
        fill();
    }

    private void past() {
        page(R.string.past);
        String name = "notification_history_enabled";
        boolean on = Settings.Secure.getInt(getContentResolver(), name, 0) == 1;
        List<ApplicationInfo> apps = installed();
        line(card(), Ui.item(this, Ui.tile(this, R.drawable.clock, 0xFFD64C8B, 38), getText(R.string.past_keep), getText(R.string.past_note), toggle(on), v -> {
            Settings.Secure.putInt(getContentResolver(), name, on ? 0 : 1);
            if (on) for (ApplicationInfo app : apps) new File("/data/system/boxes/" + app.packageName, "past.txt").delete();
            fill();
        }));
        if (!on) return;
        List<Object[]> all = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (ApplicationInfo app : apps) {
            File file = new File("/data/system/boxes/" + app.packageName, "past.txt");
            if (!file.exists()) continue;
            try {
                for (String line : java.nio.file.Files.readAllLines(file.toPath())) {
                    org.json.JSONObject one = new org.json.JSONObject(line);
                    if (now - one.getLong("time") < 86_400_000) all.add(new Object[] {one.getLong("time"), app, one.getString("title"), one.getString("text")});
                }
            } catch (java.io.IOException | org.json.JSONException e) {
                android.util.Log.w("settings", "the notifications of " + app.packageName, e);
            }
        }
        if (all.isEmpty()) {
            note(getText(R.string.past_none));
            return;
        }
        java.util.Collections.reverse(all);  // (each app wrote the newest last)
        all.sort((x, y) -> Long.compare((long) y[0], (long) x[0]));
        LinearLayout list = card();
        for (Object[] one : all) {
            ApplicationInfo app = (ApplicationInfo) one[1];
            String label = app.loadLabel(getPackageManager()).toString();
            line(list, Ui.item(this, picture(app), "\u2068" + one[2] + "\u2069", "\u2068" + one[3] + "\u2069\n\u2068" + label + "\u2069 · "
                    + Notes.when(this, (long) one[0]), null, null));
        }
    }

    private CharSequence time(long time) {
        long minutes = time / 60000;
        if (minutes == 0) return getText(time == 0 ? R.string.screen_none : R.string.screen_less);
        android.icu.text.MeasureFormat format = android.icu.text.MeasureFormat.getInstance(getResources().getConfiguration().getLocales().get(0),
                android.icu.text.MeasureFormat.FormatWidth.SHORT);
        android.icu.util.Measure hour = new android.icu.util.Measure(minutes / 60, android.icu.util.MeasureUnit.HOUR),
                minute = new android.icu.util.Measure(minutes % 60, android.icu.util.MeasureUnit.MINUTE);
        return minutes < 60 ? format.formatMeasures(minute) : minutes % 60 == 0 ? format.formatMeasures(hour) : format.formatMeasures(hour, minute);
    }

    private void screen() {
        page(R.string.screen);
        Map<ApplicationInfo, Map<String, Long>> all = fronts();
        java.time.LocalDate today = java.time.LocalDate.now();
        long[] sums = new long[7];
        long most = 1;
        for (int ago = 0; ago < 7; ago++) {
            for (Map<String, Long> days : all.values()) sums[ago] += days.getOrDefault(today.minusDays(ago).toString(), 0L);
            most = Math.max(most, sums[ago]);
        }
        java.util.Locale language = getResources().getConfiguration().getLocales().get(0);
        LinearLayout card = card(), column = Ui.column(this);
        Ui.pad(column, 18, 18, 18, 14);
        java.time.LocalDate shown = today.minusDays(mAgo);
        column.addView(Ui.title(this, time(sums[mAgo]), 26), Ui.wide());
        column.addView(Ui.text(this, mAgo == 0 ? getText(R.string.today) : shown.format(java.time.format.DateTimeFormatter.ofPattern(
                android.text.format.DateFormat.getBestDateTimePattern(language, "EEEEdMMMM"), language)), 14, Tones.of(this, R.color.soft)),
                Ui.margin(Ui.wide(), this, 0, 2, 0, 14));
        LinearLayout week = Ui.row(this);
        week.setGravity(android.view.Gravity.BOTTOM);
        for (int ago = 6; ago >= 0; ago--) {
            int chosen = ago;
            LinearLayout day = Ui.column(this);
            day.setGravity(android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
            View bar = new View(this);
            bar.setBackground(Ui.round(this, Tones.of(this, ago == mAgo ? R.color.accent : R.color.accent_soft), 8));
            day.addView(bar, new LinearLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 6 + Math.round(94f * sums[ago] / most))));
            java.time.LocalDate date = today.minusDays(ago);
            TextView name = Ui.text(this, date.getDayOfWeek().getDisplayName(java.time.format.TextStyle.NARROW, language), 12,
                    Tones.of(this, ago == mAgo ? R.color.text : R.color.soft));
            name.setGravity(android.view.Gravity.CENTER);
            day.addView(name, Ui.margin(Ui.wide(), this, 0, 6, 0, 0));
            day.setContentDescription(date.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, language) + ", " + time(sums[ago]));
            day.setFocusable(true);
            day.setOnClickListener(v -> {
                mAgo = chosen;
                fill();
            });
            week.addView(day, new LinearLayout.LayoutParams(0, Ui.dp(this, 126), 1));
        }
        column.addView(week, Ui.wide());
        line(card, column);
        List<ApplicationInfo> apps = new ArrayList<>(all.keySet());
        String day = shown.toString();
        apps.removeIf(app -> all.get(app).getOrDefault(day, 0L) == 0);
        apps.sort((x, y) -> Long.compare(all.get(y).get(day), all.get(x).get(day)));
        if (!apps.isEmpty()) {
            LinearLayout list = card();
            for (ApplicationInfo app : apps) app(list, app, app.loadLabel(getPackageManager()).toString(), time(all.get(app).get(day)));
        }
        note(getText(R.string.screen_how));
    }

    private void storage() {
        page(R.string.storage);
        LinearLayout card = card(), column = Ui.column(this);
        Ui.pad(column, 18, 18, 18, 18);
        File disk = Environment.getDataDirectory();
        long total = Math.max(1, disk.getTotalSpace()), left = disk.getUsableSpace();
        column.addView(Ui.title(this, free(), 22), Ui.wide());
        column.addView(bar((int) (100 * (total - left) / total), Tones.of(this, R.color.accent)), Ui.margin(Ui.wide(), this, 0, 12, 0, 0));
        column.addView(Ui.text(this, getString(R.string.storage_used, Ui.size(total - left), Ui.size(total)), 14, Tones.of(this, R.color.soft)),
                Ui.margin(Ui.wide(), this, 0, 8, 0, 0));
        line(card, column);
        mBody.addView(Ui.heading(this, getText(R.string.storage_apps)));
        LinearLayout list = card();
        TextView waits = Ui.text(this, getText(R.string.storage_counts), 14, Tones.of(this, R.color.soft));
        Ui.pad(waits, 18, 16, 18, 16);
        line(list, waits);
        windows(card(), R.drawable.settings, 0xFF55607A, R.string.storage_open, null, "storagesense");
        List<ApplicationInfo> apps = installed();
        new Thread(() -> {
            Map<ApplicationInfo, Long> sizes = new java.util.HashMap<>();
            for (ApplicationInfo app : apps) {
                sizes.put(app, measure(new File(app.sourceDir).getParentFile()) + measure(new File(app.dataDir))
                        + measure(new File(Environment.getExternalStorageDirectory(), "Android/data/" + app.packageName)));
            }
            apps.sort((x, y) -> Long.compare(sizes.get(y), sizes.get(x)));
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                list.removeAllViews();
                for (ApplicationInfo app : apps) app(list, app, app.loadLabel(getPackageManager()).toString(), Ui.size(sizes.get(app)));
                if (apps.isEmpty()) line(list, Ui.item(this, null, getText(R.string.empty_home), null, null, null));
            });
        }, "measure").start();
    }

    private View picture(ApplicationInfo app) {
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(HomeActivity.icon(this, app.loadIcon(getPackageManager()), 38));
        icon.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 38), Ui.dp(this, 38)));
        return icon;
    }

    /** An app, whose page opens. */
    private void app(LinearLayout card, ApplicationInfo app, String label, CharSequence more) {
        line(card, Ui.item(this, picture(app), label, more, null, v -> startActivity(new Intent(this, SettingsActivity.class)
                .setData(Uri.fromParts("package", app.packageName, null)))));
    }

    private void fact(LinearLayout card, int words, String what) {
        if (what == null || what.isBlank()) return;
        line(card, Ui.item(this, null, getText(words), "\u2066" + what + "\u2069", null, null));
    }

    private void about() {
        page(R.string.about_phone);
        LinearLayout card = card();
        line(card, Ui.item(this, Ui.tile(this, R.drawable.info, 0xFF55607A, 38),
                getString(R.string.android, "\u2068" + Build.VERSION.RELEASE + "\u2069"),
                "\u2066" + Build.DISPLAY + "\u2069", null, null));
        fact(card, R.string.about_model, Build.MODEL);
        fact(card, R.string.about_patch, Build.VERSION.SECURITY_PATCH);
        fact(card, R.string.about_sdk, String.valueOf(Build.VERSION.SDK_INT));
        fact(card, R.string.about_code, String.join(", ", Build.SUPPORTED_ABIS));
        mBody.addView(Ui.heading(this, getText(R.string.about_computer)));
        card = card();
        String processor = null;
        try {
            for (String one : Files.readAllLines(new File("/proc/cpuinfo").toPath(), StandardCharsets.UTF_8)) {
                if (one.startsWith("model name")) processor = one.substring(one.indexOf(':') + 1).trim();
            }
        } catch (java.io.IOException e) {
            android.util.Log.w("settings", "the processor is not known: " + e);  // (its line is left out)
        }
        fact(card, R.string.about_processor, processor);
        android.app.ActivityManager.MemoryInfo memory = new android.app.ActivityManager.MemoryInfo();
        getSystemService(android.app.ActivityManager.class).getMemoryInfo(memory);
        line(card, Ui.item(this, null, getText(R.string.about_memory), getString(R.string.about_memory_free, Ui.size(memory.availMem), Ui.size(memory.totalMem)), null, null));
        android.util.DisplayMetrics screen = getResources().getDisplayMetrics();
        fact(card, R.string.about_window, screen.widthPixels + " × " + screen.heightPixels + ", " + screen.densityDpi + " dpi");
        fact(card, R.string.about_up, android.text.format.DateUtils.formatElapsedTime(android.os.SystemClock.elapsedRealtime() / 1000));
        windows(card, R.drawable.settings, 0xFF55607A, R.string.about_windows, null, "about");
        note(getText(R.string.about_note));
    }

    // ---------------------------------------------------------------- accounts
    /** What takes the place of Google's services, and its page to sign in. */
    private static final String SERVICES = "com.google.android.gms", COMPANION = "com.android.vending",
            LOGIN = "org.microg.gms.auth.login.LoginActivity";

    private void accounts() {
        page(R.string.accounts);
        AccountManager manager = AccountManager.get(this);
        Account[] all = manager.getAccounts();
        boolean there = Catalog.installed(this, SERVICES) != null;
        if (all.length > 0) {
            LinearLayout card = card();
            for (Account account : all) {
                line(card, Ui.item(this, Ui.tile(this, R.drawable.person, 0xFF2F74E8, 38), "\u2066" + account.name + "\u2069",
                        account.type.equals("com.google") ? "Google" : "\u2066" + account.type + "\u2069", null,
                        v -> Ui.dialog(this)
                                .setMessage(getString(R.string.account_remove, "\u2068" + account.name + "\u2069"))
                                .setNegativeButton(R.string.cancel, null)
                                .setPositiveButton(R.string.remove, (dialog, which) -> {
                                    manager.removeAccountExplicitly(account);
                                    fill();
                                }).show()));
            }
        }
        mBody.addView(Ui.heading(this, "Google"));
        LinearLayout card = card();
        if (there) {
            line(card, Ui.item(this, Ui.tile(this, R.drawable.person, 0xFF0F9D77, 38), getText(R.string.account_add),
                    getText(R.string.account_add_note), null, v -> {
                try {
                    startActivity(new Intent().setClassName(SERVICES, LOGIN));
                } catch (RuntimeException e) {
                    Ui.message(this, String.valueOf(e.getMessage()));
                }
            }));
        }
        part(card, SERVICES, "\u2068" + getString(R.string.google_services) + "\u2069");
        if (there) {
            line(card, Ui.item(this, Ui.tile(this, R.drawable.settings, 0xFF55607A, 38), getText(R.string.google_settings),
                    getText(R.string.google_settings_note), null, v -> {
                try {
                    startActivity(new Intent().setClassName(SERVICES, "org.microg.gms.ui.MainSettingsActivity"));
                } catch (RuntimeException e) {
                    Ui.message(this, String.valueOf(e.getMessage()));
                }
            }));
        }
        part(card, COMPANION, "\u2066microG Companion\u2069");
        note(getText(R.string.google_note));
    }

    /** A part of microG: whether it is there.  Its page in the store installs and removes it. */
    private void part(LinearLayout card, String name, CharSequence label) {
        PackageInfo info = Catalog.installed(this, name);
        line(card, Ui.item(this, Ui.tile(this, R.drawable.store, 0xFF8A5CE0, 38), label,
                info == null ? getText(R.string.google_get) : getString(R.string.version, "\u2068" + info.versionName + "\u2069"),
                null, v -> startActivity(new Intent(this, AppActivity.class).putExtra("app", name))));
    }

    // ---------------------------------------------------------------- apps
    private List<ApplicationInfo> installed() {
        List<ApplicationInfo> result = new ArrayList<>();
        for (ApplicationInfo app : getPackageManager().getInstalledApplications(0)) {
            if ((app.flags & ApplicationInfo.FLAG_SYSTEM) == 0) result.add(app);
        }
        return result;
    }

    private void apps() {
        page(R.string.app_list);
        PackageManager packages = getPackageManager();
        Map<String, ApplicationInfo> sorted = new TreeMap<>(Collator.getInstance());
        for (ApplicationInfo app : installed()) sorted.put(app.loadLabel(packages) + "\0" + app.packageName, app);
        if (sorted.isEmpty()) {
            note(getText(R.string.empty_home));
            return;
        }
        LinearLayout card = card();
        sorted.forEach((label, app) -> {
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(HomeActivity.icon(this, app.loadIcon(packages), 38));
            icon.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 38), Ui.dp(this, 38)));
            line(card, Ui.item(this, icon, label.substring(0, label.indexOf('\0')), null, null,
                    v -> startActivity(new Intent(this, SettingsActivity.class)
                            .setData(Uri.fromParts("package", app.packageName, null)))));
        });
    }

    /** The sites whose addresses this app can open, or null. */
    private android.content.pm.verify.domain.DomainVerificationUserState sites() {
        try {
            return getSystemService(android.content.pm.verify.domain.DomainVerificationManager.class).getDomainVerificationUserState(mApp);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private void app() {
        page(R.string.details);
        PackageManager packages = getPackageManager();
        PackageInfo info;
        try {
            info = packages.getPackageInfo(mApp, PackageManager.GET_PERMISSIONS);
        } catch (PackageManager.NameNotFoundException e) {
            finish();  // it was removed
            return;
        }
        boolean own = (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        String label = info.applicationInfo.loadLabel(packages).toString();
        LinearLayout head = Ui.row(this);
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(HomeActivity.icon(this, info.applicationInfo.loadIcon(packages), 64));
        head.addView(icon, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 64)));
        LinearLayout words = Ui.column(this);
        words.addView(Ui.line(Ui.title(this, label, 21), 2));
        words.addView(Ui.text(this, getString(R.string.version, "\u2068" + info.versionName + "\u2069"), 13,
                Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 0, 2, 0, 0));
        head.addView(words, Ui.margin(Ui.rest(), this, 16, 0, 0, 0));
        mBody.addView(head, Ui.margin(Ui.wide(), this, 6, 8, 6, 16));
        LinearLayout buttons = Ui.row(this);
        buttons.addView(Ui.button(this, R.string.open, true, v -> AppActivity.open(this, mApp)), Ui.rest());
        if (!own) {
            buttons.addView(Ui.button(this, R.string.remove, false, v -> startActivity(new Intent(Intent.ACTION_DELETE,
                    Uri.fromParts("package", mApp, null)))), Ui.margin(Ui.rest(), this, 10, 0, 0, 0));
        }
        if (!mApp.equals(getPackageName()) && Phone.runs(this, mApp)) {
            buttons.addView(Ui.button(this, R.string.stop_app, false, v -> {
                v.setEnabled(false);
                new Thread(() -> {
                    String wrong = null;
                    try {
                        Phone.stop(this, mApp);
                    } catch (RuntimeException e) {
                        wrong = String.valueOf(e.getMessage());
                    }
                    String said = wrong;
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        if (said != null) Ui.message(this, said);
                        fill();
                    });
                }, "stop").start();
            }), Ui.margin(Ui.rest(), this, 10, 0, 0, 0));
        }
        mBody.addView(buttons, Ui.margin(Ui.wide(), this, 0, 0, 0, 12));

        Map<String, Long> days = front(mApp);
        if (days != null) {
            line(card(), Ui.item(this, null, getText(R.string.screen), getString(R.string.screen_today,
                    time(days.getOrDefault(java.time.LocalDate.now().toString(), 0L))), null,
                    v -> startActivity(new Intent(this, SettingsActivity.class).putExtra(PAGE, "screen"))));
        }

        mBody.addView(Ui.heading(this, getText(R.string.privacy)));
        LinearLayout card = card();
        Map<String, List<String>> groups = groups(info);
        for (Object[] group : GROUPS) {
            List<String> names = groups.get(group[0]);
            if (names == null) continue;
            boolean on = packages.checkPermission(names.get(0), mApp) == PackageManager.PERMISSION_GRANTED;
            Switch toggle = toggle(on);
            line(card, Ui.item(this, null, getText((int) group[1]), null, toggle, v -> {
                boolean want = !toggle.isChecked();
                try {
                    Phone.permission(this, mApp, names.get(0), want);
                    toggle.setChecked(want);
                } catch (RuntimeException e) {
                    Ui.message(this, String.valueOf(e.getMessage()));
                }
            }));
        }
        if (asks(info, ALL_FILES)) files(card, null, getText(R.string.all_files), mApp);
        if (!packages.queryBroadcastReceivers(new Intent(android.app.admin.DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED).setPackage(mApp), 0).isEmpty()) {
            boolean on = Phone.admin(this, mApp);
            line(card, Ui.item(this, null, getText(R.string.admin), getText(R.string.admin_note), toggle(on), v -> {
                Phone.permission(this, mApp, "android.permission.BIND_DEVICE_ADMIN", !on);
                fill();
            }));
        }
        if (card.getChildCount() == 0) line(card, Ui.item(this, null, getText(R.string.not_asked), null, null, null));
        if (groups.get("notifications") != null) {
            boolean silent = silent(this, mApp);
            line(card, Ui.item(this, null, getText(R.string.notices_quiet), getText(R.string.notices_quiet_note), toggle(silent), v -> {
                silent(this, mApp, !silent);
                fill();
            }));
        }

        if (!own) {
            boolean asleep = isAmong(this, ASLEEP, mApp);
            line(card(), Ui.item(this, null, getText(R.string.works_closed), getText(R.string.works_closed_note), toggle(!asleep), v -> {
                among(this, ASLEEP, mApp, !asleep);
                fill();
            }));
        }

        android.content.pm.verify.domain.DomainVerificationUserState sites = sites();
        if (sites != null) {
            boolean opens = sites.isLinkHandlingAllowed() && sites.getHostToStateMap().values().stream().anyMatch(one -> one > 0);
            java.util.Set<String> hosts = sites.getHostToStateMap().keySet();
            String all = hosts.stream().limit(3).collect(java.util.stream.Collectors.joining(", ")) + (hosts.size() > 3 ? "\u2026" : "");
            line(card(), Ui.item(this, null, getText(R.string.links_app), "\u2068" + all + "\u2069", toggle(opens), v -> {
                among(this, "engine_links_off", mApp, opens);
                // (If the sites do not say so themselves, the person does.)
                among(this, "engine_links_on", mApp, !opens && sites.getHostToStateMap().values().stream().noneMatch(one -> one == 2));
                fill();
            }));
        }

        if (languages() != null) {
            android.os.LocaleList chosen = getSystemService(android.app.LocaleManager.class).getApplicationLocales(mApp);
            line(card(), Ui.item(this, null, getText(R.string.language), chosen.isEmpty() ? getText(R.string.language_phone) : name(chosen.get(0)),
                    null, v -> startActivity(new Intent(this, SettingsActivity.class).putExtra(PAGE, "language")
                            .setData(Uri.fromParts("package", mApp, null)))));
        }

        mBody.addView(Ui.heading(this, getText(R.string.storage)));
        LinearLayout data = card();
        TextView kept = Ui.text(this, "…", 15, Tones.of(this, R.color.text));
        Ui.pad(kept, 16, 14, 16, 14);
        kept.setLineSpacing(0, 1.25f);
        line(data, kept);
        File[] caches = {new File(info.applicationInfo.dataDir, "cache"), new File(info.applicationInfo.dataDir, "code_cache"),
                new File(Environment.getExternalStorageDirectory(), "Android/data/" + mApp + "/cache")};
        line(data, Ui.item(this, null, getText(R.string.clear_cache), getText(R.string.clear_cache_note), null, v -> new Thread(() -> {
            for (File cache : caches) empty(cache);
            runOnUiThread(() -> {
                if (!isDestroyed()) fill();
            });
        }, "cache").start()));
        if (!own) line(data, Ui.item(this, null, getText(R.string.clear), null, null, v -> askClear(label)));
        line(data, Ui.item(this, null, getText(R.string.save_apk), null, null, v -> HomeActivity.save(this, mApp)));
        String place = new File(info.applicationInfo.sourceDir).getParent(), folder = info.applicationInfo.dataDir;
        new Thread(() -> {
            long code = measure(new File(place)), used = measure(new File(folder))
                    + measure(new File(Environment.getExternalStorageDirectory(), "Android/data/" + mApp));
            long cached = 0;
            for (File cache : caches) cached += measure(cache);
            String sizes = getString(R.string.size, Ui.size(code)) + "\n" + getString(R.string.data, Ui.size(Math.max(0, used - cached)))
                    + "\n" + getString(R.string.cache, Ui.size(cached));
            runOnUiThread(() -> kept.setText(sizes));
        }, "measure").start();
    }

    /** Deletes what is in a folder, and not what a link in it points to.  What the app holds open now stays. */
    private static void empty(File folder) {
        if (java.nio.file.Files.isSymbolicLink(folder.toPath())) return;
        File[] all = folder.listFiles();
        if (all == null) return;
        for (File one : all) {
            empty(one);
            one.delete();
        }
    }

    /** The languages that the app says it has, or null. */
    private android.os.LocaleList languages() {
        try {
            android.os.LocaleList all = new android.app.LocaleConfig(createPackageContext(mApp, 0)).getSupportedLocales();
            return all == null || all.isEmpty() ? null : all;
        } catch (PackageManager.NameNotFoundException e) {
            finish();  // it was removed
            return null;
        }
    }

    private static String name(java.util.Locale language) {
        return language.getDisplayName(language);
    }

    private void language() {
        page(R.string.language);
        android.os.LocaleList all = languages();
        if (all == null) {
            note(getText(R.string.language_none));
            return;
        }
        android.os.LocaleList chosen = getSystemService(android.app.LocaleManager.class).getApplicationLocales(mApp);
        LinearLayout card = card();
        language(card, getText(R.string.language_phone), chosen.isEmpty(), android.os.LocaleList.getEmptyLocaleList());
        Map<String, java.util.Locale> sorted = new TreeMap<>(Collator.getInstance());
        for (int i = 0; i < all.size(); i++) sorted.put(name(all.get(i)), all.get(i));
        sorted.forEach((name, one) -> language(card, name, !chosen.isEmpty() && one.equals(chosen.get(0)), new android.os.LocaleList(one)));
    }

    // ---------------------------------------------------------------- all files, which no app can ask for by itself
    private static boolean asks(PackageInfo app, String permission) {
        return app.requestedPermissions != null && java.util.Arrays.asList(app.requestedPermissions).contains(permission);
    }

    private boolean seesAll(String app) {
        return getPackageManager().checkPermission(ALL_FILES, app) == PackageManager.PERMISSION_GRANTED;
    }

    /** A line that leads to the page of one app. */
    private void files(LinearLayout card, View icon, CharSequence words, String app) {
        line(card, Ui.item(this, icon, words, getText(seesAll(app) ? R.string.allowed : R.string.not_allowed), null,
                v -> startActivity(new Intent(this, SettingsActivity.class).putExtra(PAGE, "files")
                        .setData(Uri.fromParts("package", app, null)))));
    }

    /** One app and one switch, or all the apps that want this. */
    private void files() {
        page(R.string.all_files);
        PackageManager packages = getPackageManager();
        Map<String, ApplicationInfo> sorted = new TreeMap<>(Collator.getInstance());
        for (ApplicationInfo app : installed()) {
            try {
                if ((mApp == null || mApp.equals(app.packageName)) && asks(packages.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS), ALL_FILES)) {
                    sorted.put(app.loadLabel(packages) + "\0" + app.packageName, app);
                }
            } catch (PackageManager.NameNotFoundException e) {
                // It was removed right now.
            }
        }
        if (sorted.isEmpty()) {
            note(getText(mApp == null ? R.string.no_app : R.string.all_files_not_asked));
            return;
        }
        LinearLayout card = card();
        sorted.forEach((label, app) -> {
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(HomeActivity.icon(this, app.loadIcon(packages), 38));
            icon.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 38), Ui.dp(this, 38)));
            CharSequence name = label.substring(0, label.indexOf('\0'));
            if (mApp == null) {
                files(card, icon, name, app.packageName);
                return;
            }
            boolean on = seesAll(mApp);
            line(card, Ui.item(this, icon, name, getText(R.string.all_files_allow), toggle(on), v -> {
                try {
                    Phone.permission(this, mApp, ALL_FILES, !on);
                    fill();
                } catch (RuntimeException e) {
                    Ui.message(this, String.valueOf(e.getMessage()));
                }
            }));
        });
        note(getText(R.string.all_files_note));
    }

    private void language(LinearLayout card, CharSequence name, boolean chosen, android.os.LocaleList languages) {
        line(card, Ui.item(this, radio(chosen), name, null, null, v -> {
            Phone.languages(this, mApp, languages);
            fill();
        }));
    }

    private static long measure(File file) {
        File[] inside = file.listFiles();
        if (inside == null) return file.length();
        long all = 0;
        for (File one : inside) all += measure(one);
        return all;
    }

    private void askClear(String label) {
        Ui.dialog(this).setMessage(getString(R.string.clear_ask, "\u2068" + label + "\u2069"))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    Phone.clear(this, mApp);
                    fill();
                }).show();
    }

    /** The permissions that an app asks for, by the groups in which a person decides. */
    private Map<String, List<String>> groups(PackageInfo info) {
        Map<String, List<String>> result = new TreeMap<>();
        if (info.requestedPermissions == null) return result;
        for (String name : info.requestedPermissions) {
            try {
                PermissionInfo one = getPackageManager().getPermissionInfo(name, 0);
                if (one.group == null || !one.group.startsWith("android.permission-group.")) continue;
                result.computeIfAbsent(one.group.substring(25), g -> new ArrayList<>()).add(name);
            } catch (PackageManager.NameNotFoundException e) {
                // One that only another app knows.
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- what Windows allows
    /** By the names in GROUPS.  Empty where the engine does not run on Windows. */
    static Map<String, Boolean> windowsAllows() {
        Map<String, Boolean> result = new TreeMap<>();
        try {
            for (String line : new String(Files.readAllBytes(new File("/sys/engine/allowed").toPath()),
                    StandardCharsets.UTF_8).split("\n")) {
                String[] parts = line.split("=");
                if (parts.length == 2) result.put(parts[0], parts[1].equals("1"));
            }
        } catch (java.io.IOException e) {
            android.util.Log.i("settings", "nothing is known about Windows: " + e);
        }
        return result;
    }

    static String windowsPage(String group) {
        return switch (group) {
            case "camera" -> "privacy-webcam";
            case "notifications" -> "notifications";
            default -> "privacy-" + group;
        };
    }

    /** Words for the group of a permission, or null if nobody has to be asked for it. */
    static Integer group(android.content.Context c, String permission) {
        try {
            PermissionInfo one = c.getPackageManager().getPermissionInfo(permission, 0);
            if (one.group == null || !one.group.startsWith("android.permission-group.")) return null;
            for (Object[] group : GROUPS) if (one.group.endsWith("." + group[0])) return (Integer) group[1];
        } catch (PackageManager.NameNotFoundException e) {
            // One that only another app knows.
        }
        return null;
    }

    static int words(String group) {
        for (Object[] one : GROUPS) if (one[0].equals(group)) return (int) one[1];
        return R.string.privacy;
    }

    private void privacy() {
        page(R.string.privacy);
        Map<String, Boolean> allows = windowsAllows();
        mBody.addView(Ui.heading(this, getText(R.string.windows_allows)));
        LinearLayout card = card();
        for (String group : new String[] {"camera", "microphone", "location", "notifications"}) {
            Boolean yes = allows.get(group);
            TextView state = Ui.text(this, yes == null ? "" : getText(yes ? R.string.allowed : R.string.not_allowed), 14,
                    Tones.of(this, yes == null || yes ? R.color.good : R.color.bad));
            state.setTypeface(Ui.MEDIUM);
            line(card, Ui.item(this, null, getText(words(group)), getText(R.string.open_windows), state,
                    v -> openWindows(this, windowsPage(group))));
        }
        note(getText(R.string.windows_allows_note));
        go(card(), R.drawable.lock, 0xFF0F9D77, R.string.passwords, getText(R.string.passwords_short), "passwords");
        boolean set = getSystemService(android.app.KeyguardManager.class).isDeviceSecure();
        TextView hello = Ui.text(this, getText(set ? R.string.hello_set : R.string.hello_not_set), 14, Tones.of(this, set ? R.color.good : R.color.soft));
        hello.setTypeface(Ui.MEDIUM);
        mBody.addView(Ui.heading(this, getText(R.string.hello)));
        line(card(), Ui.item(this, Ui.tile(this, R.drawable.lock, 0xFF2F74E8, 38), getText(R.string.hello_name), getText(R.string.hello_note), hello,
                v -> openWindows(this, "signinoptions")));
        mBody.addView(Ui.heading(this, getText(R.string.app_list)));
        apps(card());
        line(card(), Ui.item(this, null, getText(R.string.all_files), getText(R.string.all_files_list), null,
                v -> startActivity(new Intent(this, SettingsActivity.class).putExtra(PAGE, "files"))));
    }

    /** Each group, and which apps have it. */
    private void apps(LinearLayout card) {
        PackageManager packages = getPackageManager();
        for (Object[] group : GROUPS) {
            List<String> have = new ArrayList<>();
            for (ApplicationInfo app : installed()) {
                try {
                    List<String> names = groups(packages.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)).get(group[0]);
                    if (names != null && packages.checkPermission(names.get(0), app.packageName)
                            == PackageManager.PERMISSION_GRANTED) have.add("\u2068" + app.loadLabel(packages) + "\u2069");
                } catch (PackageManager.NameNotFoundException e) {
                    // It was removed right now.
                }
            }
            line(card, Ui.item(this, null, getText((int) group[1]), have.isEmpty() ? getText(R.string.no_app)
                    : String.join(", ", have), null, null));
        }
    }
}
