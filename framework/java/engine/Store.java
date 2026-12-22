// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.AttributionSource;
import android.os.Bundle;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/** The provider "settings": what Settings.System, Secure and Global read and write. */
final class Store {
    // TODO: keep them in a file, and let the settings app of the engine change them.
    private final Map<String, TreeMap<String, String>> mTables = new HashMap<>();

    Store() {
        put("global", "device_provisioned", "1");
        put("global", "development_settings_enabled", "0");
        put("secure", "user_setup_complete", "1");
        put("system", "time_12_24", "24");
        put("system", "font_scale", "1.0");
    }

    private synchronized void put(String table, String name, String value) {
        mTables.computeIfAbsent(table, t -> new TreeMap<>()).put(name, value);
    }

    /** GET_system, PUT_global, DELETE_secure, LIST_config and so on. */
    synchronized Bundle call(AttributionSource who, String authority, String method, String name, Bundle extras) {
        Bundle result = new Bundle();
        int line = method.indexOf('_');
        if (line < 0) return result;
        TreeMap<String, String> table = mTables.computeIfAbsent(method.substring(line + 1), t -> new TreeMap<>());
        switch (method.substring(0, line)) {
            case "GET":
                result.putString("value", table.get(name));
                break;
            case "PUT":
                table.put(name, extras == null ? null : extras.getString("value"));
                break;
            case "DELETE":
                result.putInt("result_rows_deleted", table.remove(name) == null ? 0 : 1);
                break;
            case "LIST":
                HashMap<String, String> found = new HashMap<>();
                String prefix = extras == null ? null : extras.getString("_prefix");
                for (Map.Entry<String, String> entry : table.entrySet()) {
                    if (prefix == null || entry.getKey().startsWith(prefix)) found.put(entry.getKey(), entry.getValue());
                }
                result.putSerializable("value", found);
                break;
            default:
                break;
        }
        return result;
    }
}
