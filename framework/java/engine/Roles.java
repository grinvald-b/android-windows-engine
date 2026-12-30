// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;

import java.util.List;

/**
 * IRoleManager: which app is the one for something.  The person chooses here only the browser that opens links, in the
 * settings or when a browser asks for it.  The home screen, the contacts and the calendar are those of the phone, and
 * for calls and messages there is no app, as on a tablet without a card: these roles are not to be had.
 */
final class Roles {
    private static final String BROWSER = "android.app.role.BROWSER", HOME = "android.app.role.HOME";

    /** Who opens the addresses of the web, or null if that is the browser of Windows. */
    static String browser() {
        String chosen = Store.get("global", "engine_links");
        if ("windows".equals(chosen)) return null;
        return chosen == null || chosen.equals("phone") || Installed.get(chosen) == null ? "engine.browser" : chosen;
    }

    private static String holder(String role) {
        return BROWSER.equals(role) ? browser() : HOME.equals(role) ? "engine.home" : null;
    }

    boolean isRoleAvailableAsUser(String role, int user) {
        return BROWSER.equals(role);
    }

    boolean isRoleHeldAsUser(String role, String app, int user) {
        return app.equals(holder(role));
    }

    List<String> getRoleHoldersAsUser(String role, int user) {
        String holder = holder(role);
        return holder == null ? List.of() : List.of(holder);
    }

    String getDefaultApplicationAsUser(String role, int user) {
        return holder(role);
    }

    String getBrowserRoleHolder(int user) {
        return browser();
    }

    boolean isRoleVisibleAsUser(String role, int user) {
        return BROWSER.equals(role);
    }

    /** An app wants a role (RoleManager.createRequestRoleIntent).  False: it is another intent. */
    static boolean open(Intent intent, Pick.Result result) {
        if (!android.app.role.RoleManager.ACTION_REQUEST_ROLE.equals(intent.getAction())) return false;
        String role = intent.getStringExtra(Intent.EXTRA_ROLE_NAME), app = Packages.sThis.mApp.packageName;
        Main.post(() -> {
            Activity front = Activities.front();
            // (Whoever cannot open an address cannot have the role, as on a phone; and only for a window is the person asked.)
            if (!BROWSER.equals(role) || front == null || front.isFinishing() || front.getPackageManager().queryIntentActivities(
                    new Intent(Intent.ACTION_VIEW, Uri.parse("http://www.example.com/")).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(app), 0).isEmpty()) {
                Main.step("no role " + role + " for " + app);
                result.give(Activity.RESULT_CANCELED, null);
            } else if (app.equals(browser())) {
                result.give(Activity.RESULT_OK, null);
            } else {
                ask(front, app, result);
            }
        });
        return true;
    }

    private static void ask(Activity front, String app, Pick.Result result) {
        boolean hebrew = Installer.hebrew();
        String label = String.valueOf(front.getApplicationInfo().loadLabel(front.getPackageManager()));
        if (Shell.boxed()) {  // Code of the app runs here too, and could press the button itself.
            new Thread(() -> {
                boolean yes = Shell.browser(hebrew, label);
                Main.post(() -> result.give(yes ? Activity.RESULT_OK : Activity.RESULT_CANCELED, null));
            }, "ask").start();
            return;
        }
        boolean[] yes = {false};
        Installer.dialog(front).setMessage(hebrew ? "לפתוח קישורים מהאינטרנט תמיד באפליקציה \u2068" + label + "\u2069?" : "Always open web links in " + label + "?")
                .setPositiveButton(hebrew ? "אישור" : "Allow", (dialog, which) -> yes[0] = true)
                .setNegativeButton(hebrew ? "לא" : "Don't allow", null)
                .setOnDismissListener(dialog -> {
                    if (yes[0]) Store.set("global", "engine_links", app);
                    result.give(yes[0] ? Activity.RESULT_OK : Activity.RESULT_CANCELED, null);
                }).show();
    }
}
