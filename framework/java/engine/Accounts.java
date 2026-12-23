// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.accounts.AuthenticatorDescription;
import android.accounts.IAccountAuthenticator;
import android.accounts.IAccountAuthenticatorResponse;
import android.accounts.IAccountManagerResponse;
import android.app.Activity;
import android.app.ActivityThread;
import android.app.AlertDialog;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.res.TypedArray;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcelable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;

/**
 * IAccountManager: the accounts of the phone, which all apps share as far as the person
 * lets them.  Whoever makes accounts of a kind (Google's are made by microG) has a service
 * that does it; this class finds it, asks it, and keeps the accounts in a file.
 */
final class Accounts {
    static final String FOLDER = "/data/system/accounts";
    /** The page of microG where a person signs in to Google. */
    static final String LOGIN = "org.microg.gms.auth.login.LoginActivity";
    private static final int USER_VISIBLE = 2, USER_NOT_VISIBLE = 4;  // AccountManager.VISIBILITY_USER_MANAGED_...
    static Accounts sThis;
    private final Packages mPackages;
    private final ExecutorService mWork = Executors.newCachedThreadPool(run -> {
        Thread thread = new Thread(run, "accounts");
        thread.setDaemon(true);
        return thread;
    });

    Accounts(Packages packages) {
        mPackages = packages;
        sThis = this;
        // (Once the first screen is there.  Only the app itself knows which accounts are its own.)
        if (SHARED.exists()) Main.handler().postDelayed(() -> mWork.execute(this::tidy), 5000);
    }

    // ---------------------------------------------------------------- the file
    private static final class Kept {
        File file;
        Account account;
        String password, before;
        final Map<String, String> data = new HashMap<>(), tokens = new HashMap<>();
        final Map<String, Integer> visible = new HashMap<>();
    }

    /**
     * Google's accounts are for every app that the person lets use them.  Those that an app makes itself are in
     * its own folder, which no other box can open.  (The settings see them all.)
     */
    private static final File SHARED = new File(FOLDER, "accounts.json");
    private static final File BOXES = new File("/data/system/boxes");
    private String mStamp;
    private List<Kept> mKept = new ArrayList<>();

    private static File of(String app) {
        return new File(new File(BOXES, app), "accounts.json");
    }

    private List<File> files() {
        List<File> all = new ArrayList<>(List.of(SHARED));
        String own = mPackages.mPackage.packageName;
        String[] apps = own.equals("engine.home") ? BOXES.list() : new String[] {own};
        if (apps != null) for (String app : apps) all.add(of(app));
        return all;
    }

    /** Where accounts of this kind belong, or null if nobody here makes them. */
    private File place(String type) {
        Maker maker = maker(type);
        return maker == null ? null : maker.owner.equals(Guests.SERVICES) ? SHARED : of(maker.owner);
    }

    private static String stamp(List<File> files) {
        StringBuilder all = new StringBuilder();
        for (File file : files) all.append(file.lastModified()).append(' ').append(file.length()).append('\n');
        return all.toString();
    }

    private static void put(JSONObject to, String name, Map<String, ?> values) throws JSONException {
        if (!values.isEmpty()) to.put(name, new JSONObject(values));
    }

    private static void strings(JSONObject from, String name, Map<String, String> to) throws JSONException {
        JSONObject all = from.optJSONObject(name);
        if (all == null) return;
        for (Iterator<String> i = (Iterator<String>) all.keys(); i.hasNext();) {
            String key = (String) i.next();
            to.put(key, all.getString(key));
        }
    }

    private synchronized List<Kept> kept() {
        List<File> files = files();
        String now = stamp(files);
        if (now.equals(mStamp)) return mKept;
        List<Kept> result = new ArrayList<>();
        try {
            for (File file : files) if (file.exists()) read(file, result);
        } catch (IOException | JSONException e) {
            System.err.println("engine: the accounts were not read: " + e);
            return mKept;
        }
        mStamp = now;
        return mKept = result;
    }

    private static void read(File file, List<Kept> to) throws IOException, JSONException {
        JSONArray all = new JSONArray(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        for (int i = 0; i < all.length(); i++) {
            JSONObject one = all.getJSONObject(i);
            Kept k = new Kept();
            k.file = file;
            k.account = new Account(one.getString("name"), one.getString("type"));
            k.password = one.has("password") ? one.getString("password") : null;
            k.before = one.has("before") ? one.getString("before") : null;
            strings(one, "data", k.data);
            strings(one, "tokens", k.tokens);
            JSONObject visible = one.optJSONObject("visible");
            if (visible != null) for (Iterator<String> v = (Iterator<String>) visible.keys(); v.hasNext();) {
                String key = (String) v.next();
                k.visible.put(key, visible.getInt(key));
            }
            to.add(k);
        }
    }

    /** Changes the list, while no other app does.  Whether `change` said that something is new. */
    private synchronized boolean change(Predicate<List<Kept>> change) {
        // (Who makes which accounts is asked before others have to wait.)
        Map<String, File> places = new HashMap<>();
        for (Maker maker : makers()) places.put(maker.type, place(maker.type));
        try (RandomAccessFile guard = new RandomAccessFile(new File(FOLDER, "lock"), "rw");
                FileLock lock = guard.getChannel().lock()) {
            mStamp = null;
            List<Kept> all = kept();
            if (mStamp == null) return false;  // it could not be read, and must not be written over
            if (!change.test(all)) return false;
            mStamp = null;
            Map<File, JSONArray> out = new HashMap<>();
            for (File file : files()) if (file.exists()) out.put(file, new JSONArray());
            for (Kept k : all) {
                JSONObject one = new JSONObject().put("name", k.account.name).put("type", k.account.type);
                if (k.password != null) one.put("password", k.password);
                if (k.before != null) one.put("before", k.before);
                put(one, "data", k.data);
                put(one, "tokens", k.tokens);
                put(one, "visible", k.visible);
                File place = places.get(k.account.type);  // (an older version had them all in one file)
                out.computeIfAbsent(place != null ? place : k.file, f -> new JSONArray()).put(one);
            }
            // First where an account comes to, and then where it was.
            List<File> order = new ArrayList<>(out.keySet());
            order.sort((x, y) -> Boolean.compare(x.equals(SHARED), y.equals(SHARED)));
            for (File file : order) write(file, out.get(file).toString().getBytes(StandardCharsets.UTF_8));
            kept();
        } catch (IOException | JSONException e) {
            System.err.println("engine: the accounts were not kept: " + e);
            mStamp = null;
            return false;
        }
        return true;
    }

    private static void write(File file, byte[] text) throws IOException {
        if (file.exists() && java.util.Arrays.equals(Files.readAllBytes(file.toPath()), text)) return;
        file.getParentFile().mkdirs();
        File part = new File(file.getPath() + ".part");
        Files.write(part.toPath(), text);
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    /** Accounts of this app that an older version kept where all apps read them go to its own folder. */
    void tidy() {
        change(all -> all.stream().anyMatch(k -> {
            File place = place(k.account.type);
            return place != null && !place.equals(k.file);
        }));
    }

    private Kept get(Account account) {
        return account == null ? null : in(kept(), account);
    }

    private static Kept in(List<Kept> all, Account account) {
        for (Kept k : all) if (k.account.equals(account)) return k;
        return null;
    }

    private void tell() {
        Main.post(() -> {
            Broadcasts.sThis.tell(new Intent("android.accounts.action.VISIBLE_ACCOUNTS_CHANGED"));
            Broadcasts.sThis.tell(new Intent(AccountManager.LOGIN_ACCOUNTS_CHANGED_ACTION));
        });
    }

    // ---------------------------------------------------------------- who makes accounts
    private static final class Maker {
        String type, owner;
        ComponentName service;
        boolean ownTokens;  // it keeps them itself
        AuthenticatorDescription description;
    }

    /** android:label, icon, accountType, smallIcon, accountPreferences, customTokens. */
    private static final int[] WORDS = {0x01010001, 0x01010002, 0x0101028f, 0x0101029e, 0x0101029f, 0x0101033b};
    private List<Maker> mMakers;
    private long mLooked;

    private synchronized List<Maker> makers() {
        long now = android.os.SystemClock.uptimeMillis();
        if (mMakers != null && now - mLooked < 5000) return mMakers;
        List<Maker> result = new ArrayList<>();
        Context context = ActivityThread.currentApplication();
        if (context == null) return result;
        PackageManager packages = context.getPackageManager();
        String action = AccountManager.ACTION_AUTHENTICATOR_INTENT;
        for (ResolveInfo found : mPackages.find(Packages.SERVICE, new Intent(action), null, PackageManager.GET_META_DATA | Packages.SYSTEM)) {
            ServiceInfo info = found.serviceInfo;
            try (android.content.res.XmlResourceParser xml = info.loadXmlMetaData(packages, action)) {
                if (xml == null) continue;
                while (xml.getEventType() != XmlPullParser.START_TAG) xml.next();
                TypedArray words = packages.getResourcesForApplication(info.applicationInfo).obtainAttributes(xml, WORDS);
                Maker maker = new Maker();
                maker.type = words.getString(2);
                maker.owner = info.packageName;
                maker.service = new ComponentName(info.packageName, info.name);
                maker.ownTokens = words.getBoolean(5, false) || info.metaData.getInt(action + ".customTokens", 0) != 0;
                maker.description = new AuthenticatorDescription(maker.type, info.packageName, words.getResourceId(0, 0),
                        words.getResourceId(1, 0), words.getResourceId(3, 0), words.getResourceId(4, 0), maker.ownTokens);
                words.recycle();
                if (maker.type != null) result.add(maker);
            } catch (Exception e) {
                System.err.println("engine: the accounts of " + info.name + ": " + e);
            }
        }
        mLooked = now;
        return mMakers = result;
    }

    private Maker maker(String type) {
        for (Maker maker : makers()) if (maker.type.equals(type)) return maker;
        return null;
    }

    AuthenticatorDescription[] getAuthenticatorTypes(int user) {
        return makers().stream().map(m -> m.description).toArray(AuthenticatorDescription[]::new);
    }

    /** Whether the code that asks makes the accounts of this kind.  The settings may do all with them. */
    private boolean manages(String type) {
        if (type == null) return false;
        if (mPackages.mPackage.packageName.equals("engine.home")) return true;
        Maker maker = maker(type);
        if (maker == null) return false;
        String guest = Guests.caller();
        return maker.owner.equals(guest != null ? guest : mPackages.mPackage.packageName);
    }

    private void mine(Account account) {
        if (account == null) throw new IllegalArgumentException("account is null");
        if (!manages(account.type)) throw new SecurityException("the app does not manage accounts of " + account.type);
    }

    // ---------------------------------------------------------------- what they keep
    String getPassword(Account account) {
        mine(account);
        Kept k = get(account);
        return k == null ? null : k.password;
    }

    String getUserData(Account account, String key) {
        mine(account);
        Kept k = get(account);
        return k == null ? null : k.data.get(key);
    }

    String peekAuthToken(Account account, String kind) {
        mine(account);
        Kept k = get(account);
        return k == null ? null : k.tokens.get(kind);
    }

    private static boolean set(Map<String, String> map, String key, String value) {
        return !Objects.equals(value == null ? map.remove(key) : map.put(key, value), value);
    }

    void setUserData(Account account, String key, String value) {
        mine(account);
        change(all -> in(all, account) != null && set(in(all, account).data, key, value));
    }

    void setAuthToken(Account account, String kind, String token) {
        mine(account);
        change(all -> in(all, account) != null && set(in(all, account).tokens, kind, token));
    }

    void setPassword(Account account, String password) {
        mine(account);
        change(all -> {
            Kept k = in(all, account);
            if (k == null) return false;
            k.password = password;
            k.tokens.clear();
            return true;
        });
        tell();
    }

    void clearPassword(Account account) {
        setPassword(account, null);
    }

    void invalidateAuthToken(String type, String token) {
        if (token == null) return;
        change(all -> {
            boolean done = false;
            for (Kept k : all) if (k.account.type.equals(type)) done |= k.tokens.values().removeIf(token::equals);
            return done;
        });
    }

    boolean addAccountExplicitly(Account account, String password, Bundle data, String caller) {
        return addAccountExplicitlyWithVisibility(account, password, data, null, caller);
    }

    boolean addAccountExplicitlyWithVisibility(Account account, String password, Bundle data, Map visible, String caller) {
        mine(account);
        boolean done = change(all -> {
            if (in(all, account) != null || account.name.length() > 200) return false;
            Kept k = new Kept();
            k.file = place(account.type);
            k.account = new Account(account.name, account.type);
            k.password = password;
            if (data != null) for (String key : (java.util.Set<String>) data.keySet()) {
                String value = data.getString((String) key);
                if (value != null) k.data.put((String) key, value);
            }
            if (visible != null) k.visible.putAll((Map<String, Integer>) visible);
            all.add(k);
            return true;
        });
        if (done) tell();
        return done;
    }

    private boolean remove(Account account) {
        boolean done = change(all -> all.removeIf(k -> k.account.equals(account)));
        if (done) tell();
        return done;
    }

    boolean removeAccountExplicitly(Account account) {
        mine(account);
        return remove(account);
    }

    boolean accountAuthenticated(Account account) {
        mine(account);
        return get(account) != null;
    }

    String getPreviousName(Account account) {
        Kept k = get(account);
        return k == null ? null : k.before;
    }

    void renameAccount(IAccountManagerResponse answer, Account account, String name) throws Exception {
        mine(account);
        change(all -> {
            Kept k = in(all, account);
            if (k == null || in(all, new Account(name, account.type)) != null) return false;
            k.before = account.name;
            k.account = new Account(name, account.type);
            return true;
        });
        tell();
        answer.onResult(facts(new Account(name, account.type)));
    }

    // ---------------------------------------------------------------- who may see them
    private int visible(Kept k, String name) {
        Integer said = k.visible.get(name);
        if (said != null && said != 0) return said;
        Maker maker = maker(k.account.type);
        if (maker != null && maker.owner.equals(name)) return AccountManager.VISIBILITY_VISIBLE;
        said = k.visible.get(AccountManager.PACKAGE_NAME_KEY_LEGACY_NOT_VISIBLE);
        return said != null && said != 0 ? said : USER_NOT_VISIBLE;
    }

    private boolean sees(Kept k, String name) {
        int how = visible(k, name);
        return how == AccountManager.VISIBILITY_VISIBLE || how == USER_VISIBLE;
    }

    private Account[] seen(String type, String name) {
        List<Account> result = new ArrayList<>();
        for (Kept k : kept()) {
            if (type != null && !type.equals(k.account.type)) continue;
            if (manages(k.account.type) || sees(k, name)) result.add(k.account);
        }
        return result.toArray(new Account[0]);
    }

    /** The one who asks, as it says.  It can only be somebody in this process. */
    private String asks(String said) {
        return said != null && Guests.has(said) && Guests.caller() != null ? said : mPackages.mPackage.packageName;
    }

    Account[] getAccountsAsUser(String type, int user, String caller) {
        return seen(type, asks(caller));
    }

    Account[] getAccountsForPackage(String name, int uid, String caller) {
        List<Account> result = new ArrayList<>();
        for (Kept k : kept()) if (manages(k.account.type) && sees(k, name)) result.add(k.account);
        return result.toArray(new Account[0]);
    }

    Account[] getAccountsByTypeForPackage(String type, String name, String caller) {
        List<Account> result = new ArrayList<>();
        for (Kept k : kept()) {
            if ((type == null || type.equals(k.account.type)) && sees(k, name)) result.add(k.account);
        }
        return result.toArray(new Account[0]);
    }

    boolean setAccountVisibility(Account account, String name, int how) {
        mine(account);
        return show(account, name, how);
    }

    private boolean show(Account account, String name, int how) {
        boolean done = change(all -> {
            Kept k = in(all, account);
            return k != null && !Integer.valueOf(how).equals(k.visible.put(name, how));
        });
        if (done) tell();
        return get(account) != null;
    }

    int getAccountVisibility(Account account, String name) {
        mine(account);
        Kept k = get(account);
        return k == null ? 0 : k.visible.containsKey(name) || !name.startsWith("android:") ? visible(k, name) : 0;
    }

    Map getPackagesAndVisibilityForAccount(Account account) {
        mine(account);
        Kept k = get(account);
        return k == null ? null : new HashMap<>(k.visible);
    }

    Map getAccountsAndVisibilityForPackage(String name, String type) {
        Map<Account, Integer> result = new HashMap<>();
        for (Kept k : kept()) {
            if ((type == null || type.equals(k.account.type)) && manages(k.account.type)) result.put(k.account, visible(k, name));
        }
        return result;
    }

    boolean hasAccountAccess(Account account, String name, android.os.UserHandle user) {
        Kept k = get(account);
        return k != null && sees(k, name);
    }

    boolean someUserHasAccount(Account account) {
        return get(account) != null;
    }

    // ---------------------------------------------------------------- what the maker of accounts is asked
    private interface Question {
        void ask(IAccountAuthenticator maker, IAccountAuthenticatorResponse answer) throws Exception;
    }

    private interface Answer {
        /** Another bundle for the app that asked, or null if it gets nothing. */
        Bundle got(Bundle result) throws Exception;
    }

    private static final Answer SAME = result -> result;

    /** One question.  Methods with the names of those of the interfaces that call them. */
    private final class Session {
        final IAccountManagerResponse app;
        final Answer change;
        boolean done;
        IServiceConnection connection;

        Session(IAccountManagerResponse app, Answer change) {
            this.app = app;
            this.change = change;
        }

        // IAccountAuthenticatorResponse
        public void onResult(Bundle result) {
            // With an intent the person has to do something first, and then a second answer comes.
            boolean more = result != null && result.getParcelable(AccountManager.KEY_INTENT) != null;
            synchronized (this) {
                if (done) return;
                done = !more;
            }
            try {
                if (result == null) {
                    app.onError(AccountManager.ERROR_CODE_INVALID_RESPONSE, "null bundle returned");
                } else if (!more && result.containsKey(AccountManager.KEY_ERROR_CODE)
                        && result.getInt(AccountManager.KEY_ERROR_CODE) != 0) {
                    app.onError(result.getInt(AccountManager.KEY_ERROR_CODE), result.getString(AccountManager.KEY_ERROR_MESSAGE));
                } else {
                    Bundle told = more ? result : change.got(result);
                    if (told != null) app.onResult(told);
                }
            } catch (Exception e) {
                System.err.println("engine: accounts: " + e);
            }
            if (!more) close();
        }

        public void onRequestContinued() {}

        public void onError(int code, String words) {
            synchronized (this) {
                if (done) return;
                done = true;
            }
            try {
                app.onError(code, words);
            } catch (Exception e) {
                System.err.println("engine: accounts: " + e);
            }
            close();
        }

        private void close() {
            if (connection == null) return;
            try {
                Workers.sThis.unbindService(connection);
            } catch (Exception e) {
                System.err.println("engine: accounts: " + e);
            }
        }
    }

    private void ask(IAccountManagerResponse app, String type, Answer change, Question question) throws Exception {
        if (app == null) throw new IllegalArgumentException("response is null");
        Session session = new Session(app, change);
        Maker maker = maker(type);
        if (maker == null) {
            mWork.execute(() -> session.onError(AccountManager.ERROR_CODE_BAD_ARGUMENTS, "nobody makes accounts of " + type));
            return;
        }
        IAccountAuthenticatorResponse answer = Services.make(IAccountAuthenticatorResponse.class, session);
        session.connection = Services.make(IServiceConnection.class, new Object() {
            private boolean mAsked;

            void connected(ComponentName name, IBinder service, Object more, boolean dead) {
                if (mAsked || service == null) return;
                mAsked = true;
                mWork.execute(() -> {
                    Permissions.sSystem.set(true);
                    try {
                        question.ask(IAccountAuthenticator.Stub.asInterface(service), answer);
                    } catch (Exception e) {
                        System.err.println("engine: accounts of " + type + ": " + e);
                        session.onError(AccountManager.ERROR_CODE_REMOTE_EXCEPTION, String.valueOf(e.getMessage()));
                    } finally {
                        Permissions.sSystem.remove();
                    }
                });
            }
        });
        Intent intent = new Intent(AccountManager.ACTION_AUTHENTICATOR_INTENT).setComponent(maker.service);
        if (Workers.sThis.bindService(null, null, intent, null, session.connection, Context.BIND_AUTO_CREATE, null, 0) == 0) {
            session.onError(AccountManager.ERROR_CODE_REMOTE_EXCEPTION, "bind failure");
        }
    }

    private static Bundle facts(Account account) {
        Bundle facts = new Bundle();
        if (account != null) {
            facts.putString(AccountManager.KEY_ACCOUNT_NAME, account.name);
            facts.putString(AccountManager.KEY_ACCOUNT_TYPE, account.type);
        }
        return facts;
    }

    private Bundle options(Bundle said) {
        Bundle options = said == null ? new Bundle() : new Bundle(said);
        options.putInt(AccountManager.KEY_CALLER_UID, Main.UID);
        options.putInt(AccountManager.KEY_CALLER_PID, android.os.Process.myPid());
        options.putString(AccountManager.KEY_ANDROID_PACKAGE_NAME,
                asks(said == null ? null : said.getString(AccountManager.KEY_ANDROID_PACKAGE_NAME)));
        return options;
    }

    void getAuthToken(IAccountManagerResponse answer, Account account, String kind, boolean notify, boolean opens,
            Bundle said) throws Exception {
        Kept k = get(account);
        Maker maker = account == null ? null : maker(account.type);
        if (k == null || kind == null) {
            answer.onError(AccountManager.ERROR_CODE_BAD_ARGUMENTS, "no such account or token");
            return;
        }
        boolean keeps = maker != null && !maker.ownTokens;
        Bundle options = options(said);
        if (keeps && !manages(account.type)) {
            // TODO: a phone asks the person here.
            answer.onError(AccountManager.ERROR_CODE_BAD_AUTHENTICATION, "this app may not use the account");
            return;
        }
        String known = keeps ? k.tokens.get(kind) : null;
        if (known != null) {
            Bundle result = facts(account);
            result.putString(AccountManager.KEY_AUTHTOKEN, known);
            answer.onResult(result);
            return;
        }
        ask(answer, account.type, result -> {
            String token = result.getString(AccountManager.KEY_AUTHTOKEN);
            if (keeps && token != null) change(all -> in(all, account) != null && set(in(all, account).tokens, kind, token));
            return result;
        }, (m, to) -> m.getAuthToken(to, account, kind, options));
    }

    void addAccount(IAccountManagerResponse answer, String type, String kind, String[] features, boolean opens,
            Bundle said) throws Exception {
        Bundle options = options(said);
        ask(answer, type, SAME, (m, to) -> m.addAccount(to, type, kind, features, options));
    }

    void addAccountAsUser(IAccountManagerResponse answer, String type, String kind, String[] features, boolean opens,
            Bundle said, int user) throws Exception {
        addAccount(answer, type, kind, features, opens, said);
    }

    void updateCredentials(IAccountManagerResponse answer, Account account, String kind, boolean opens, Bundle options)
            throws Exception {
        ask(answer, account.type, SAME, (m, to) -> m.updateCredentials(to, account, kind, options));
    }

    void confirmCredentialsAsUser(IAccountManagerResponse answer, Account account, Bundle options, boolean opens, int user)
            throws Exception {
        ask(answer, account.type, SAME, (m, to) -> m.confirmCredentials(to, account, options));
    }

    void editProperties(IAccountManagerResponse answer, String type, boolean opens) throws Exception {
        ask(answer, type, SAME, (m, to) -> m.editProperties(to, type));
    }

    void getAuthTokenLabel(IAccountManagerResponse answer, String type, String kind) throws Exception {
        ask(answer, type, SAME, (m, to) -> m.getAuthTokenLabel(to, kind));
    }

    void startAddAccountSession(IAccountManagerResponse answer, String type, String kind, String[] features, boolean opens,
            Bundle said) throws Exception {
        Bundle options = options(said);
        ask(answer, type, SAME, (m, to) -> m.startAddAccountSession(to, type, kind, features, options));
    }

    void startUpdateCredentialsSession(IAccountManagerResponse answer, Account account, String kind, boolean opens,
            Bundle options) throws Exception {
        ask(answer, account.type, SAME, (m, to) -> m.startUpdateCredentialsSession(to, account, kind, options));
    }

    void finishSessionAsUser(IAccountManagerResponse answer, Bundle session, boolean opens, Bundle app, int user)
            throws Exception {
        String type = session == null ? null : session.getString(AccountManager.KEY_ACCOUNT_TYPE);
        ask(answer, type, SAME, (m, to) -> m.finishSession(to, type, session));
    }

    void isCredentialsUpdateSuggested(IAccountManagerResponse answer, Account account, String status) throws Exception {
        ask(answer, account.type, SAME, (m, to) -> m.isCredentialsUpdateSuggested(to, account, status));
    }

    void removeAccountAsUser(IAccountManagerResponse answer, Account account, boolean opens, int user) throws Exception {
        mine(account);
        ask(answer, account.type, result -> {
            if (result.getBoolean(AccountManager.KEY_BOOLEAN_RESULT, false)) remove(account);
            return result;
        }, (m, to) -> m.getAccountRemovalAllowed(to, account));
    }

    void hasFeatures(IAccountManagerResponse answer, Account account, String[] features, int user, String caller)
            throws Exception {
        ask(answer, account.type, SAME, (m, to) -> m.hasFeatures(to, account, features));
    }

    private interface Found {
        void found(List<Account> accounts) throws Exception;
    }

    /** Those that have the features: asks about one after the other. */
    private void filter(List<Account> from, int at, String[] features, List<Account> result, Found then) throws Exception {
        if (features == null || features.length == 0) {
            then.found(from);
            return;
        }
        if (at == from.size()) {
            then.found(result);
            return;
        }
        Account one = from.get(at);
        IAccountManagerResponse next = Services.make(IAccountManagerResponse.class, new Object() {
            void onResult(Bundle said) throws Exception {
                if (said.getBoolean(AccountManager.KEY_BOOLEAN_RESULT, false)) result.add(one);
                filter(from, at + 1, features, result, then);
            }

            void onError(int code, String words) throws Exception {
                filter(from, at + 1, features, result, then);
            }
        });
        hasFeatures(next, one, features, 0, null);
    }

    void getAccountsByFeatures(IAccountManagerResponse answer, String type, String[] features, String caller) throws Exception {
        filter(Arrays.asList(seen(type, asks(caller))), 0, features, new ArrayList<>(), accounts -> {
            Bundle result = new Bundle();
            result.putParcelableArray(AccountManager.KEY_ACCOUNTS, accounts.toArray(new Account[0]));
            answer.onResult(result);
        });
    }

    void getAccountByTypeAndFeatures(IAccountManagerResponse answer, String type, String[] features, String caller)
            throws Exception {
        filter(Arrays.asList(seen(type, asks(caller))), 0, features, new ArrayList<>(), accounts -> {
            if (accounts.size() <= 1) {
                answer.onResult(facts(accounts.isEmpty() ? null : accounts.get(0)));
                return;
            }
            Main.post(() -> pick(accounts, null, null, chosen -> {
                try {
                    if (chosen == null) answer.onError(AccountManager.ERROR_CODE_CANCELED, "canceled");
                    else answer.onResult(facts(chosen));
                } catch (Exception e) {
                    System.err.println("engine: accounts: " + e);
                }
            }));
        });
    }

    // ---------------------------------------------------------------- the person chooses
    interface Result {
        void done(int code, Intent data);
    }

    private interface Chosen {
        void chosen(Account account);
    }

    private static String words(String hebrew, String english) {
        return Installer.hebrew() ? hebrew : english;
    }

    /** A list of accounts, with "another account" if somebody can make one.  On the main thread. */
    private void pick(List<Account> accounts, String[] types, Bundle options, Chosen then) {
        Activity front = Activities.front();
        if (front == null || front.isFinishing()) {
            then.chosen(null);
            return;
        }
        List<Maker> makers = new ArrayList<>();
        if (types != null) for (String type : types) if (maker(type) != null) makers.add(maker(type));
        if (accounts.isEmpty() && makers.isEmpty()) {
            Pick.tell(words("אין במכשיר חשבון שמתאים לאפליקציה הזאת. לחשבון Google צריך להתקין מהחנות את „שירותי Google (microG)”.",
                    "There is no account for this app on this device. A Google account needs \"Google services (microG)\" from the store."));
            then.chosen(null);
            return;
        }
        if (accounts.isEmpty() && makers.size() == 1) {
            add(front, makers.get(0), options, then);
            return;
        }
        List<CharSequence> lines = new ArrayList<>();
        for (Account account : accounts) lines.add("\u2068" + account.name + "\u2069");
        for (Maker maker : makers) {
            CharSequence label = null;
            try {
                label = front.getPackageManager().getResourcesForApplication(maker.owner).getText(maker.description.labelId);
            } catch (Exception e) {
                // Then without its name.
            }
            lines.add(words("הוספת חשבון", "Add an account") + (label == null ? "" : ": \u2068" + label + "\u2069"));
        }
        boolean[] said = new boolean[1];
        new AlertDialog.Builder(front).setTitle(words("בחירת חשבון", "Choose an account"))
                .setItems(lines.toArray(new CharSequence[0]), (dialog, which) -> {
                    said[0] = true;
                    if (which < accounts.size()) then.chosen(accounts.get(which));
                    else add(front, makers.get(which - accounts.size()), options, then);
                })
                .setOnDismissListener(dialog -> {
                    if (!said[0]) then.chosen(null);
                })
                .show();
    }

    private void add(Activity front, Maker maker, Bundle options, Chosen then) {
        AccountManager.get(front).addAccount(maker.type, null, null, options, front, future -> {
            Account made = null;
            try {
                Bundle result = (Bundle) future.getResult();
                String name = result.getString(AccountManager.KEY_ACCOUNT_NAME);
                if (name != null) made = new Account(name, maker.type);
            } catch (Exception e) {
                System.err.println("engine: no new account: " + e);
            }
            then.chosen(made);
        }, null);
    }

    /** What the screens of Android itself do: ChooseTypeAndAccountActivity and its like.  On the main thread. */
    void choose(Intent intent, Result result) {
        String[] types = intent.getStringArrayExtra("allowableAccountTypes");
        ArrayList<?> some = intent.getParcelableArrayListExtra("allowableAccounts");
        List<Account> accounts = new ArrayList<>();
        for (Kept k : kept()) {
            if (some != null && !some.contains(k.account)) continue;
            if (types == null || Arrays.asList(types).contains(k.account.type)) accounts.add(k.account);
        }
        if (types == null) types = makers().stream().map(m -> m.type).toArray(String[]::new);
        pick(accounts, types, intent.getBundleExtra("addAccountOptions"), chosen -> {
            if (chosen == null) {
                result.done(Activity.RESULT_CANCELED, null);
                return;
            }
            // Now the app may know it.
            show(chosen, mPackages.mPackage.packageName, USER_VISIBLE);
            result.done(Activity.RESULT_OK, new Intent().putExtras(facts(chosen)));
        });
    }

    /** Opens the page of microG in its own process, and waits until an account comes from there. */
    void login(Intent intent, Result result) {
        Parcelable to = intent.getParcelableExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE);
        android.accounts.AccountAuthenticatorResponse answer = to instanceof android.accounts.AccountAuthenticatorResponse
                ? (android.accounts.AccountAuthenticatorResponse) to : null;
        Map<Account, String> before = passwords();
        Intent open = new Intent(intent);
        open.removeExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE);
        if (!Shell.app(Guests.SERVICES, open)) {
            if (answer != null) answer.onError(AccountManager.ERROR_CODE_REMOTE_EXCEPTION, "no window");
            result.done(Activity.RESULT_CANCELED, null);
            return;
        }
        mWork.execute(() -> {
            Account made = null;
            int gone = 0;
            for (int i = 0; i < 3600 && made == null && gone < 3; i++) {
                android.os.SystemClock.sleep(500);
                for (Map.Entry<Account, String> now : passwords().entrySet()) {
                    if (!Objects.equals(before.get(now.getKey()), now.getValue())) made = now.getKey();
                }
                // (It takes a while until the other process is there.)
                gone = i < 40 || Shell.running(Guests.SERVICES) ? 0 : gone + 1;
            }
            Account account = made;
            Main.post(() -> {
                if (account != null) tell();
                if (answer != null && account != null) answer.onResult(facts(account));
                if (answer != null && account == null) answer.onError(AccountManager.ERROR_CODE_CANCELED, "canceled");
                result.done(account != null ? Activity.RESULT_OK : Activity.RESULT_CANCELED, null);
            });
        });
    }

    private Map<Account, String> passwords() {
        Map<Account, String> result = new HashMap<>();
        for (Kept k : kept()) if (k.account.type.equals("com.google")) result.put(k.account, String.valueOf(k.password));
        return result;
    }
}
