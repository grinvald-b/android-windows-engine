// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageParser;
import android.content.pm.verify.domain.DomainVerificationUserState;
import android.os.UserHandle;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;

/**
 * Which addresses of the web open in an app and not in the browser (App Links, IDomainVerificationManager).
 *
 * An app may say that it opens the addresses of any site.  It does only if the site says so too: in
 * https://site/.well-known/assetlinks.json, with the name of the app and who signed it.  Or if the person says so in
 * the settings.  Whoever installs apps asks the sites, outside of the boxes, and keeps the answers in a folder that
 * apps cannot change; the home screen asks again what had no answer, and all of them once a week.
 */
final class Links {
    static final String FOLDER = "/data/system/links/";
    private static final String OFF = "engine_links_off", ON = "engine_links_on";  // lists of apps, by the person
    private static final long WEEK = 7 * 24 * 3600_000L;
    private static final int MOST = 1 << 20, PATIENCE = 10_000;
    private static final String YES = "yes", NO = "no", LATER = "later";  // later: the site could not be asked

    // ---------------------------------------------------------------- what an app says
    private static boolean web(IntentFilter filter) {
        return filter.hasAction(Intent.ACTION_VIEW) && filter.hasCategory(Intent.CATEGORY_BROWSABLE)
                && (filter.hasDataScheme("http") || filter.hasDataScheme("https"));
    }

    /** The sites whose addresses the app opens, and whether it asks that they say so too. */
    private static Map<String, Boolean> claims(Installed app) {
        Map<String, Boolean> result = new TreeMap<>();
        for (PackageParser.Activity a : (List<PackageParser.Activity>) app.pkg.activities) {
            for (IntentFilter filter : (List<? extends IntentFilter>) a.intents) {
                if (!web(filter)) continue;
                for (int i = 0; i < filter.countDataAuthorities(); i++) {
                    String host = filter.getDataAuthority(i).getHost();
                    if (host.isEmpty() || host.equals("*")) continue;
                    result.merge(host.toLowerCase(Locale.ROOT), filter.getAutoVerify(), Boolean::logicalOr);
                }
            }
        }
        return result;
    }

    /** "*.site.com" is a matter of site.com. */
    private static String site(String claim) {
        return claim.startsWith("*.") ? claim.substring(2) : claim;
    }

    private static boolean covers(String claim, String host) {
        return claim.startsWith("*") ? host.endsWith(claim.substring(1)) : claim.equals(host);
    }

    // ---------------------------------------------------------------- what is known
    private static boolean among(String list, String app) {
        String all = Store.get("global", list);
        return all != null && List.of(all.split(" ")).contains(app);
    }

    private static String signer(Installed app) {
        try {
            return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(app.pkg.mSigningDetails.signatures[0].toByteArray()));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the sites said, by site.  Nothing if that was of an app of another author. */
    private static Map<String, String> answers(Installed app) {
        Map<String, String> result = new TreeMap<>();
        try {
            List<String> lines = Files.readAllLines(new File(FOLDER, app.app.packageName).toPath());
            if (lines.isEmpty() || !lines.get(0).equals(signer(app))) return result;
            for (String line : lines.subList(1, lines.size())) {
                String[] parts = line.split(" ");
                if (parts.length == 2) result.put(parts[1], parts[0]);
            }
        } catch (java.nio.file.NoSuchFileException e) {
            // nobody asked yet
        } catch (IOException e) {
            System.err.println("engine: what the sites say of " + app.app.packageName + " cannot be read: " + e);
        }
        return result;
    }

    /** Whether the addresses of this site open in the app. */
    static boolean opens(String name, String host) {
        Installed app = Installed.get(name);
        if (app == null || host == null || among(OFF, name)) return false;
        String wanted = host.toLowerCase(Locale.ROOT);
        Map<String, String> answers = null;
        for (String claim : claims(app).keySet()) {
            if (!covers(claim, wanted)) continue;
            if (among(ON, name)) return true;
            if (answers == null) answers = answers(app);
            if (YES.equals(answers.get(site(claim)))) return true;
        }
        return false;
    }

    /** For Packages.java: an address of the web, without a word for whom it is. */
    static boolean means(Intent intent) {
        return Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getComponent() == null && intent.getPackage() == null
                && ("http".equals(intent.getScheme()) || "https".equals(intent.getScheme()));
    }

    // ---------------------------------------------------------------- IDomainVerificationManager
    DomainVerificationUserState getDomainVerificationUserState(String name, int user) {
        Installed app = Installed.get(name);
        if (app == null) return null;
        Map<String, Boolean> claims = claims(app);
        if (claims.isEmpty()) return null;
        Map<String, String> answers = answers(app);
        Map<String, Integer> states = new TreeMap<>();
        for (String claim : claims.keySet()) {
            states.put(claim, YES.equals(answers.get(site(claim))) ? DomainVerificationUserState.DOMAIN_STATE_VERIFIED
                    : among(ON, name) ? DomainVerificationUserState.DOMAIN_STATE_SELECTED : DomainVerificationUserState.DOMAIN_STATE_NONE);
        }
        return new DomainVerificationUserState(UUID.nameUUIDFromBytes(app.pkg.codePath.getBytes(StandardCharsets.UTF_8)), name,
                UserHandle.of(user), !among(OFF, name), states);
    }

    // ---------------------------------------------------------------- asking the sites
    private static volatile Thread sAsks;

    /** An app was installed: all its sites are asked, without anybody who waits for that. */
    static void begin(String name) {
        Installed app = Installed.get(name);
        if (app == null) return;
        Thread asks = new Thread(() -> ask(app, true), "links");
        sAsks = asks;
        asks.start();
    }

    /** Before the process ends that installed one.  (What has no answer yet, the home screen asks again.) */
    static void finish(long patience) {
        Thread asks = sAsks;
        try {
            if (asks != null) asks.join(patience);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Of all apps, what is not known yet or not any more. */
    static void ask() {
        for (Installed app : Installed.all()) if (!app.system) ask(app, false);
    }

    private static void ask(Installed app, boolean again) {
        String name = app.app.packageName;
        List<String> sites = new ArrayList<>();
        for (Map.Entry<String, Boolean> claim : claims(app).entrySet()) {
            if (claim.getValue() && !sites.contains(site(claim.getKey()))) sites.add(site(claim.getKey()));
        }
        File file = new File(FOLDER, name);
        Map<String, String> before = answers(app);
        boolean old = again || System.currentTimeMillis() - file.lastModified() > WEEK;
        if (sites.isEmpty() || !old && before.keySet().containsAll(sites) && !before.containsValue(LATER)) return;
        String signer = signer(app);
        Map<String, String> now = new TreeMap<>();
        ExecutorService threads = Executors.newFixedThreadPool(6);
        for (String site : sites) {
            if (!old && before.containsKey(site) && !LATER.equals(before.get(site))) {
                now.put(site, before.get(site));
                continue;
            }
            threads.execute(() -> {
                String answer;
                try {
                    answer = says(new URL("https", site, "/.well-known/assetlinks.json"), name, signer, true) ? YES : NO;
                } catch (IOException e) {
                    Main.step(site + " cannot be asked about " + name + ": " + e);
                    answer = YES.equals(before.get(site)) ? YES : LATER;  // (it said so, and has not taken it back)
                }
                synchronized (now) {
                    now.put(site, answer);
                }
            });
        }
        threads.shutdown();
        try {
            if (!threads.awaitTermination(60, TimeUnit.SECONDS)) threads.shutdownNow();
        } catch (InterruptedException e) {
            threads.shutdownNow();
        }
        List<String> lines = new ArrayList<>(List.of(signer));
        synchronized (now) {
            for (String site : sites) lines.add(now.getOrDefault(site, LATER) + " " + site);
        }
        try {
            file.getParentFile().mkdirs();
            Durable.write(file, lines);
            Main.step("sites of " + name + ": " + String.join(", ", lines.subList(1, lines.size())));
        } catch (IOException e) {
            System.err.println("engine: what the sites say of " + name + " was not written: " + e);
        }
    }

    /** Whether the list of the site, or one that it names, has the app.  (As StatementService of Android asks.) */
    private static boolean says(URL list, String name, String signer, boolean more) throws IOException {
        HttpsURLConnection c = (HttpsURLConnection) list.openConnection();
        c.setConnectTimeout(PATIENCE);
        c.setReadTimeout(PATIENCE);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        String text;
        try {
            int code = c.getResponseCode();
            if (code >= 500) throw new IOException("the site answers " + code);
            String type = String.valueOf(c.getContentType()).toLowerCase(Locale.ROOT);
            if (code != 200 || !type.startsWith("application/json")) return false;
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] part = new byte[8192];
            try (InputStream in = c.getInputStream()) {
                for (int n; (n = in.read(part)) > 0;) {
                    all.write(part, 0, n);
                    if (all.size() > MOST) return false;
                }
            }
            text = all.toString(StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
        try {
            JSONArray statements = new JSONArray(text);
            for (int i = 0; i < statements.length(); i++) {
                JSONObject one = statements.getJSONObject(i);
                String other = one.optString("include");
                if (!other.isEmpty()) {
                    if (more && other.startsWith("https://") && says(new URL(other), name, signer, false)) return true;
                    continue;
                }
                JSONObject target = one.optJSONObject("target");
                if (target == null || !has(one.optJSONArray("relation"), "delegate_permission/common.handle_all_urls")) continue;
                if (!"android_app".equals(target.optString("namespace")) || !name.equals(target.optString("package_name"))) continue;
                if (has(target.optJSONArray("sha256_cert_fingerprints"), signer)) return true;
            }
        } catch (Exception e) {
            if (e instanceof IOException wrong) throw wrong;
            if (!(e instanceof JSONException)) throw new IllegalStateException(e);
            Main.step("the list of " + list.getHost() + " is none: " + e.getMessage());
        }
        return false;
    }

    private static boolean has(JSONArray all, String wanted) {
        for (int i = 0; all != null && i < all.length(); i++) {
            String one = all.optString(i);
            if (one.equals(wanted) || one.replace(":", "").equalsIgnoreCase(wanted)) return true;
        }
        return false;
    }
}
