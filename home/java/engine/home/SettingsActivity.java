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
        actions("network", "WIFI_SETTINGS", "WIRELESS_SETTINGS", "AIRPLANE_MODE_SETTINGS", "DATA_ROAMING_SETTINGS", "DATA_USAGE_SETTINGS");
        actions("display", "DISPLAY_SETTINGS", "ACCESSIBILITY_SETTINGS");
        actions("sound", "SOUND_SETTINGS");
        actions("apps", "APPLICATION_SETTINGS", "MANAGE_APPLICATIONS_SETTINGS", "MANAGE_ALL_APPLICATIONS_SETTINGS",
                "MANAGE_DEFAULT_APPS_SETTINGS", "ALL_APPS_NOTIFICATION_SETTINGS", "NOTIFICATION_SETTINGS",
                "MANAGE_ALL_FILES_ACCESS_PERMISSION", "MANAGE_UNKNOWN_APP_SOURCES", "action.MANAGE_OVERLAY_PERMISSION",
                "action.MANAGE_WRITE_SETTINGS", "REQUEST_SCHEDULE_EXACT_ALARM", "IGNORE_BATTERY_OPTIMIZATION_SETTINGS", "BATTERY_SAVER_SETTINGS");
        actions("privacy", "PRIVACY_SETTINGS", "LOCATION_SOURCE_SETTINGS", "SECURITY_SETTINGS");
        actions("storage", "INTERNAL_STORAGE_SETTINGS", "MEMORY_CARD_SETTINGS");
        actions("time", "DATE_SETTINGS", "LOCALE_SETTINGS", "INPUT_METHOD_SETTINGS", "HARD_KEYBOARD_SETTINGS");
        actions("language", "APP_LOCALE_SETTINGS");
        actions("about", "DEVICE_INFO_SETTINGS");
        actions("accounts", "SYNC_SETTINGS", "ADD_ACCOUNT_SETTINGS");
    }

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
        mPage = page != null ? page : mApp != null && !"language".equals(asked) ? "app" : asked != null ? asked : "main";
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
            case "display": display(); break;
            case "sound": sound(); break;
            case "apps": apps(); break;
            case "app": app(); break;
            case "language": language(); break;
            case "privacy": privacy(); break;
            case "storage": storage(); break;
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
        LinearLayout card = Ui.card(this);
        mBody.addView(card, Ui.margin(Ui.wide(), this, 0, 6, 0, 8));
        return card;
    }

    private void line(LinearLayout card, View item) {
        if (card.getChildCount() > 0) {
            View line = new View(this);
            line.setBackgroundColor(getColor(R.color.line));
            card.addView(line, Ui.margin(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1),
                    this, 16, 0, 16, 0));
        }
        card.addView(item, Ui.wide());
    }

    private void note(CharSequence words) {
        mBody.addView(Ui.text(this, words, 13, getColor(R.color.soft)), Ui.margin(Ui.wide(), this, 8, 4, 8, 8));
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
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("ms-settings:" + page)));
        } catch (RuntimeException e) {
            android.util.Log.w("settings", "no page " + page, e);
        }
    }

    private Switch toggle(boolean on) {
        Switch s = new Switch(this);
        s.setChecked(on);
        s.setClickable(false);  // the whole line is the button
        s.setFocusable(false);
        return s;
    }

    private void choice(LinearLayout card, int words, boolean chosen, Runnable click) {
        choice(card, getText(words), chosen, click);
    }

    private void choice(LinearLayout card, CharSequence words, boolean chosen, Runnable click) {
        RadioButton button = new RadioButton(this);
        button.setChecked(chosen);
        button.setClickable(false);
        button.setFocusable(false);
        line(card, Ui.item(this, button, words, null, null, v -> click.run()));
    }

    // ---------------------------------------------------------------- the pages
    private void main() {
        page(R.string.settings);
        LinearLayout card = card();
        go(card, R.drawable.wifi, 0xFF2F74E8, R.string.network, getText(online() ? R.string.network_on
                : R.string.network_off), "network");
        windows(card, R.drawable.apps, 0xFF2A9BB5, R.string.bluetooth, null, "bluetooth");
        card = card();
        go(card, R.drawable.palette, 0xFF8A5CE0, R.string.display, getText(R.string.display_note), "display");
        go(card, R.drawable.volume, 0xFFEE7B30, R.string.sound, null, "sound");
        card = card();
        go(card, R.drawable.apps, 0xFF0F9D77, R.string.app_list, getString(R.string.app_count, installed().size()), "apps");
        go(card, R.drawable.lock, 0xFFE8505B, R.string.privacy, getText(R.string.privacy_note), "privacy");
        card = card();
        go(card, R.drawable.person, 0xFF2F74E8, R.string.accounts, getText(R.string.accounts_note), "accounts");
        go(card, R.drawable.storage, 0xFFB9791B, R.string.storage, free(), "storage");
        go(card, R.drawable.clock, 0xFFD64C8B, R.string.time, null, "time");
        go(card, R.drawable.info, 0xFF55607A, R.string.about_phone, null, "about");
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
        mBody.addView(Ui.heading(this, getText(R.string.theme)));
        LinearLayout card = card();
        choice(card, R.string.theme_auto, now == UiModeManager.MODE_NIGHT_AUTO,
                () -> modes.setNightMode(UiModeManager.MODE_NIGHT_AUTO));
        choice(card, R.string.theme_light, now == UiModeManager.MODE_NIGHT_NO,
                () -> modes.setNightMode(UiModeManager.MODE_NIGHT_NO));
        choice(card, R.string.theme_dark, now == UiModeManager.MODE_NIGHT_YES,
                () -> modes.setNightMode(UiModeManager.MODE_NIGHT_YES));
        mBody.addView(Ui.heading(this, getText(R.string.text_size)));
        card = card();
        float size = Settings.System.getFloat(getContentResolver(), Settings.System.FONT_SCALE, 1);
        int[] words = {R.string.small, R.string.normal, R.string.large, R.string.huge};
        float[] sizes = {0.85f, 1, 1.2f, 1.45f};
        for (int i = 0; i < sizes.length; i++) {
            float value = sizes[i];
            choice(card, words[i], Math.abs(size - value) < 0.05f, () -> Settings.System.putFloat(
                    getContentResolver(), Settings.System.FONT_SCALE, value));
        }
        note(getText(R.string.text_example));
        card = card();
        boolean fast = !"0".equals(Settings.Global.getString(getContentResolver(), "engine_graphics"));
        line(card, Ui.item(this, Ui.tile(this, R.drawable.palette, 0xFF2A9BB5, 38), getText(R.string.graphics),
                getText(R.string.graphics_note), toggle(fast), v -> put("engine_graphics", fast ? "0" : "1")));
    }

    private void sound() {
        page(R.string.sound);
        windows(card(), R.drawable.volume, 0xFFEE7B30, R.string.sound_open, null, "sound");
    }

    private void time() {
        page(R.string.time);
        java.util.Date now = new java.util.Date();
        LinearLayout card = card();
        line(card, Ui.item(this, Ui.tile(this, R.drawable.clock, 0xFFD64C8B, 38),
                android.text.format.DateFormat.getTimeFormat(this).format(now),
                android.text.format.DateFormat.getLongDateFormat(this).format(now) + "\n"
                        + java.util.TimeZone.getDefault().getDisplayName(), null, null));
        windows(card, R.drawable.settings, 0xFF55607A, R.string.time_open, null, "dateandtime");
    }

    private void storage() {
        page(R.string.storage);
        LinearLayout card = card();
        line(card, Ui.item(this, Ui.tile(this, R.drawable.storage, 0xFFB9791B, 38), free(), null, null, null));
        windows(card, R.drawable.settings, 0xFF55607A, R.string.storage_open, null, "storagesense");
    }

    private void about() {
        page(R.string.about_phone);
        LinearLayout card = card();
        line(card, Ui.item(this, Ui.tile(this, R.drawable.info, 0xFF55607A, 38),
                getString(R.string.android, "\u2068" + Build.VERSION.RELEASE + "\u2069"),
                "\u2066" + Build.DISPLAY + "\u2069", null, null));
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
                getColor(R.color.soft)), Ui.margin(Ui.wide(), this, 0, 2, 0, 0));
        head.addView(words, Ui.margin(Ui.rest(), this, 16, 0, 0, 0));
        mBody.addView(head, Ui.margin(Ui.wide(), this, 6, 8, 6, 16));
        LinearLayout buttons = Ui.row(this);
        buttons.addView(Ui.button(this, R.string.open, true, v -> AppActivity.open(this, mApp)), Ui.rest());
        if (!own) {
            buttons.addView(Ui.button(this, R.string.remove, false, v -> startActivity(new Intent(Intent.ACTION_DELETE,
                    Uri.fromParts("package", mApp, null)))), Ui.margin(Ui.rest(), this, 10, 0, 0, 0));
        }
        mBody.addView(buttons, Ui.wide());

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
        if (card.getChildCount() == 0) line(card, Ui.item(this, null, getText(R.string.not_asked), null, null, null));

        if (languages() != null) {
            android.os.LocaleList chosen = getSystemService(android.app.LocaleManager.class).getApplicationLocales(mApp);
            line(card(), Ui.item(this, null, getText(R.string.language), chosen.isEmpty() ? getText(R.string.language_phone) : name(chosen.get(0)),
                    null, v -> startActivity(new Intent(this, SettingsActivity.class).putExtra(PAGE, "language")
                            .setData(Uri.fromParts("package", mApp, null)))));
        }

        mBody.addView(Ui.heading(this, getText(R.string.storage)));
        LinearLayout data = card();
        TextView kept = Ui.text(this, "…", 15, getColor(R.color.text));
        Ui.pad(kept, 16, 14, 16, 14);
        kept.setLineSpacing(0, 1.25f);
        line(data, kept);
        if (!own) line(data, Ui.item(this, null, getText(R.string.clear), null, null, v -> askClear(label)));
        line(data, Ui.item(this, null, getText(R.string.save_apk), null, null, v -> HomeActivity.save(this, mApp)));
        String place = new File(info.applicationInfo.sourceDir).getParent(), folder = info.applicationInfo.dataDir;
        new Thread(() -> {
            long code = measure(new File(place)), used = measure(new File(folder))
                    + measure(new File(Environment.getExternalStorageDirectory(), "Android/data/" + mApp));
            runOnUiThread(() -> kept.setText(getString(R.string.size, Ui.size(code)) + "\n"
                    + getString(R.string.data, Ui.size(used))));
        }, "measure").start();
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

    private void language(LinearLayout card, CharSequence name, boolean chosen, android.os.LocaleList languages) {
        RadioButton button = new RadioButton(this);
        button.setChecked(chosen);
        button.setClickable(false);
        button.setFocusable(false);
        line(card, Ui.item(this, button, name, null, null, v -> {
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
                    getColor(yes == null || yes ? R.color.good : R.color.bad));
            state.setTypeface(Ui.MEDIUM);
            line(card, Ui.item(this, null, getText(words(group)), getText(R.string.open_windows), state,
                    v -> openWindows(this, windowsPage(group))));
        }
        note(getText(R.string.windows_allows_note));
        boolean set = getSystemService(android.app.KeyguardManager.class).isDeviceSecure();
        TextView hello = Ui.text(this, getText(set ? R.string.hello_set : R.string.hello_not_set), 14, getColor(set ? R.color.good : R.color.soft));
        hello.setTypeface(Ui.MEDIUM);
        mBody.addView(Ui.heading(this, getText(R.string.hello)));
        line(card(), Ui.item(this, Ui.tile(this, R.drawable.lock, 0xFF2F74E8, 38), getText(R.string.hello_name), getText(R.string.hello_note), hello,
                v -> openWindows(this, "signinoptions")));
        mBody.addView(Ui.heading(this, getText(R.string.app_list)));
        apps(card());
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
