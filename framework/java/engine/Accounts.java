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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;

/**
 * IAccountManager: the accounts of the phone, which apps see as far as the person lets them.  Whoever makes accounts of a
 * kind (Google's are made by microG) has a service that does it, and keeps them: its own process answers for them, and
 * all other apps ask that one (Door.java).  So the word that opens an account is nowhere but in the box of its maker.
 */
@Kin.Shared
final class Accounts implements Services.Elsewhere {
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
        // (Once the first screen is there.  No box can open that folder.)
        if (own().equals(HOME) && SHARED.exists()) Main.handler().postDelayed(() -> mWork.execute(this::move), 5000);
    }

    // ---------------------------------------------------------------- the file
    private static final class Kept {
        File file;
        Account account;
        String password, before;
        final Map<String, String> data = new HashMap<>(), tokens = new HashMap<>();
        final Map<String, Integer> visible = new HashMap<>();
    }

    private static final String HOME = "engine.home";  // the settings, which may do all with accounts
    /** Where an older engine had Google's accounts, for all apps to read. */
    private static final File SHARED = new File("/data/system/accounts/accounts.json");
    private static final File BOXES = new File("/data/system/boxes");
    private static final String SEALED = "sealed:";
    private String mStamp;
    private List<Kept> mKept = new ArrayList<>();

    private String own() {
        return mPackages.mPackage.packageName;
    }

    /** What an app makes itself is in its own folder, which no other box can open. */
    private static File of(String app) {
        return new File(new File(BOXES, app), "accounts.json");
    }

    /** (The settings see those of all apps; Google's services are asked for theirs.) */
    private List<File> files() {
        List<File> all = new ArrayList<>();
        String[] apps = own().equals(HOME) ? BOXES.list() : new String[] {own()};
        if (apps != null) for (String app : apps) if (!Door.leadsTo(app)) all.add(of(app));
        return all;
    }

    /** Where accounts of this kind belong, or null if nobody here makes them. */
    private File place(String type) {
        Maker maker = maker(type);
        if (maker != null) return Door.leadsTo(maker.owner) ? null : of(maker.owner);
        for (Kept k : kept()) if (k.account.type.equals(type)) return k.file;
        return null;
    }

    // ---------------------------------------------------------------- those of other apps
    /** Who makes accounts of this kind in another process, or null. */
    private String elsewhere(String type) {
        Maker maker = type == null ? null : maker(type);
        return maker != null && Door.leadsTo(maker.owner) ? maker.owner : null;
    }

    /** Of which kind of accounts a question is that only their maker can answer.  (Lists are put together here.) */
    private static String kind(String question, Object[] values) {
        if (values == null) return null;
        for (Object value : values) if (value instanceof Account account) return account.type;
        switch (question) {
            case "addAccount": case "addAccountAsUser": case "editProperties": case "getAuthTokenLabel": case "startAddAccountSession":
                return (String) values[1];
            case "invalidateAuthToken": case "getAccountsByTypeForPackage":
                return (String) values[0];
            case "finishSessionAsUser":
                return values[1] == null ? null : ((Bundle) values[1]).getString(AccountManager.KEY_ACCOUNT_TYPE);
            default:
                return null;
        }
    }

    @Override public boolean goes(String question, Object[] values) {
        return elsewhere(kind(question, values)) != null;
    }

    @Override public Object go(java.lang.reflect.Method question, Object[] values) throws Throwable {
        return go(question, values, elsewhere(kind(question.getName(), values)));
    }

    private static Object go(java.lang.reflect.Method question, Object[] values, String app) throws Throwable {
        for (int i = 0; ; i++) {
            try {
                return question.invoke(Door.accounts(app), values);
            } catch (java.lang.reflect.InvocationTargetException e) {
                // (Its process may have ended just now.  It is opened again, as those of a phone are.)
                if (!(e.getCause() instanceof android.os.DeadObjectException) || i > 0) throw e.getCause();
            }
        }
    }

    /** What the makers of accounts elsewhere let this app see. */
    private void more(String type, String name, List<Account> to) {
        for (Maker maker : makers()) {
            if (type != null && !type.equals(maker.type) || !Door.leadsTo(maker.owner) || !Shell.accounts()) continue;
            try {
                java.lang.reflect.Method list = android.accounts.IAccountManager.class.getMethod("getAccountsAsUser", String.class, int.class, String.class);
                to.addAll(Arrays.asList((Account[]) go(list, new Object[] {maker.type, 0, name}, maker.owner)));
            } catch (Throwable e) {
                if (e instanceof RuntimeException wrong) throw wrong;
                throw new IllegalStateException(maker.owner + " does not say which accounts there are", e);
            }
        }
    }

    // ---------------------------------------------------------------- the file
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
        JSONArray all = new JSONArray(open(file, new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)));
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

    /** What opens Google's accounts is closed by Windows for its services alone, as the keys of apps are (runtime/seal.cc). */
    private static String open(File file, String text) throws IOException {
        if (!text.startsWith(SEALED)) return text;
        try {
            byte[] open = Shell.seal(true, Guests.SERVICES, HexFormat.of().parseHex(text.substring(SEALED.length())));
            if (open == null) throw new IOException("Windows closed it, and this is not Windows");
            return new String(open, StandardCharsets.UTF_8);
        } catch (android.system.ErrnoException e) {
            if (e.errno != android.system.OsConstants.EPERM) throw new IOException(e);
            // Another Windows account closed it, and nobody can open it here.  The person signs in again.
            File aside = new File(file.getPath() + ".closed");
            Files.move(file.toPath(), aside.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            System.err.println("engine: Windows does not open the accounts of Google here; they are kept as " + aside);
            return "[]";
        }
    }

    private static byte[] close(File file, String text) throws IOException {
        if (file.equals(of(Guests.SERVICES))) try {
            byte[] closed = Shell.seal(false, Guests.SERVICES, text.getBytes(StandardCharsets.UTF_8));
            if (closed != null) text = SEALED + HexFormat.of().formatHex(closed);
        } catch (android.system.ErrnoException e) {
            throw new IOException(e);
        }
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** Changes the accounts of one kind, while no other app does.  Whether `change` said that something is new. */
    private synchronized boolean change(String type, Predicate<List<Kept>> change) {
        File place = place(type);  // (who makes them is asked before others have to wait)
        if (place == null) return false;
        place.getParentFile().mkdirs();
        try (RandomAccessFile guard = new RandomAccessFile(new File(place.getPath() + ".lock"), "rw");
                FileLock lock = guard.getChannel().lock()) {
            mStamp = null;
            List<Kept> all = kept();
            if (mStamp == null) return false;  // it could not be read, and must not be written over
            if (!change.test(all)) return false;
            mStamp = null;
            JSONArray out = new JSONArray();
            for (Kept k : all) {
                if (!k.file.equals(place)) continue;
                JSONObject one = new JSONObject().put("name", k.account.name).put("type", k.account.type);
                if (k.password != null) one.put("password", k.password);
                if (k.before != null) one.put("before", k.before);
                put(one, "data", k.data);
                put(one, "tokens", k.tokens);
                put(one, "visible", k.visible);
                out.put(one);
            }
            if (out.length() == 0) Files.deleteIfExists(place.toPath());
            else Durable.write(place, close(place, out.toString()));
            kept();
        } catch (IOException | JSONException e) {
            System.err.println("engine: the accounts were not kept: " + e);
            mStamp = null;
            return false;
        }
        return true;
    }

    /** Google's accounts from an older engine go to Google's services, and to no other place. */
    private void move() {
        List<Kept> old = new ArrayList<>();
        try {
            read(SHARED, old);
            AccountManager manager = AccountManager.get(ActivityThread.currentApplication());
            for (Kept k : old) {
                if (elsewhere(k.account.type) == null) {
                    Main.step("nobody here makes " + k.account.type + "; its accounts stay where they were");
                    return;
                }
                Bundle data = new Bundle();
                k.data.forEach(data::putString);
                if (!manager.addAccountExplicitly(k.account, k.password, data)
                        && !Arrays.asList(manager.getAccountsByType(k.account.type)).contains(k.account)) {
                    throw new IOException("an account was not taken");
                }
                k.tokens.forEach((kind, token) -> manager.setAuthToken(k.account, kind, token));
                k.visible.forEach((name, how) -> manager.setAccountVisibility(k.account, name, how));
            }
            Files.delete(SHARED.toPath());
            Main.step(old.size() + " accounts of Google are now with its services");
        } catch (IOException | JSONException | RuntimeException e) {
            System.err.println("engine: the accounts of an older engine stay where they were: " + e);
        }
    }

    private Kept get(Account account) {
        return account == null ? null : in(kept(), account);
    }

    private static Kept in(List<Kept> all, Account account) {
        for (Kept k : all) if (k.account.equals(account)) return k;
        return null;
    }

    private void tell() {
        for (String action : new String[] {"android.accounts.action.VISIBLE_ACCOUNTS_CHANGED", AccountManager.LOGIN_ACCOUNTS_CHANGED_ACTION}) {
            Main.post(() -> Broadcasts.sThis.tell(new Intent(action)));
            Door.tellAll(new Intent(action));
        }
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
        // (Other apps ask before this one has its Application, and that nobody makes accounts would be a wrong answer.)
        Context system = ActivityThread.currentActivityThread().getSystemContext();
        PackageManager packages = system.getPackageManager();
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

    /** The app that asks: this one, or another that came by the door. */
    private String asker() {
        int user = Services.caller();
        if (user == android.os.Process.myUid()) return own();
        String[] names = mPackages.getPackagesForUid(user);
        if (names == null) throw new SecurityException("user " + user + " is no app");
        return names[0];
    }

    /** Whether the app that asks makes the accounts of this kind.  The settings may do all with them. */
    private boolean manages(String type) {
        if (type == null) return false;
        String app = asker();
        Maker maker = maker(type);
        return app.equals(HOME) || maker != null && maker.owner.equals(app);
    }

    private boolean knows(Kept k) {
        return k != null && (manages(k.account.type) || sees(k, asker()));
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
        change(account.type, all -> in(all, account) != null && set(in(all, account).data, key, value));
    }

    void setAuthToken(Account account, String kind, String token) {
        mine(account);
        change(account.type, all -> in(all, account) != null && set(in(all, account).tokens, kind, token));
    }

    void setPassword(Account account, String password) {
        mine(account);
        change(account.type, all -> {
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
        change(type, all -> {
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
        boolean done = change(account.type, all -> {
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
        boolean done = change(account.type, all -> all.removeIf(k -> k.account.equals(account)));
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
        return knows(k) ? k.before : null;
    }

    void renameAccount(IAccountManagerResponse answer, Account account, String name) throws Exception {
        mine(account);
        change(account.type, all -> {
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
        more(type, name, result);
        return result.toArray(new Account[0]);
    }

    Account[] getAccountsAsUser(String type, int user, String caller) {
        return seen(type, asker());
    }

    Account[] getAccountsForPackage(String name, int uid, String caller) {
        List<Account> result = new ArrayList<>();
        for (Kept k : kept()) if (manages(k.account.type) && sees(k, name)) result.add(k.account);
        return result.toArray(new Account[0]);
    }

    Account[] getAccountsByTypeForPackage(String type, String name, String caller) {
        List<Account> result = new ArrayList<>();
        for (Kept k : kept()) {
            if ((type == null || type.equals(k.account.type)) && sees(k, name) && knows(k)) result.add(k.account);
        }
        return result.toArray(new Account[0]);
    }

    boolean setAccountVisibility(Account account, String name, int how) {
        mine(account);
        return show(account, name, how);
    }

    private boolean show(Account account, String name, int how) {
        boolean done = change(account.type, all -> {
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
        return knows(k) && sees(k, name);
    }

    boolean someUserHasAccount(Account account) {
        return knows(get(account));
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
        int user = Services.caller();
        options.putInt(AccountManager.KEY_CALLER_UID, user);
        options.putInt(AccountManager.KEY_CALLER_PID, user == android.os.Process.myUid() ? android.os.Process.myPid() : android.os.Binder.getCallingPid());
        options.putString(AccountManager.KEY_ANDROID_PACKAGE_NAME, asker());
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
            if (keeps && token != null) change(account.type, all -> in(all, account) != null && set(in(all, account).tokens, kind, token));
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
        String app = elsewhere(account.type);
        if (app != null) {  // (one of a list that was put together here)
            Door.accounts(app).hasFeatures(answer, account, features, user, caller);
            return;
        }
        if (!knows(get(account))) {
            answer.onError(AccountManager.ERROR_CODE_BAD_ARGUMENTS, "no such account");
            return;
        }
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
        filter(Arrays.asList(seen(type, asker())), 0, features, new ArrayList<>(), accounts -> {
            Bundle result = new Bundle();
            result.putParcelableArray(AccountManager.KEY_ACCOUNTS, accounts.toArray(new Account[0]));
            answer.onResult(result);
        });
    }

    void getAccountByTypeAndFeatures(IAccountManagerResponse answer, String type, String[] features, String caller)
            throws Exception {
        filter(Arrays.asList(seen(type, asker())), 0, features, new ArrayList<>(), accounts -> {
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
        Installer.dialog(front).setTitle(words("בחירת חשבון", "Choose an account"))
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

    /** This app asks the person for an account.  If others make some that may be meant, the list is theirs: this app may not see it. */
    void choose(Intent intent, Result result) {
        String[] types = intent.getStringArrayExtra("allowableAccountTypes");
        for (Maker maker : makers()) {
            if (types != null && !Arrays.asList(types).contains(maker.type) || !Door.leadsTo(maker.owner)) continue;
            ArrayList<Account> own = new ArrayList<>();
            for (Kept k : kept()) if (types == null || Arrays.asList(types).contains(k.account.type)) own.add(k.account);
            Door.screen(maker.owner, new Intent(intent).putParcelableArrayListExtra(MORE, own), null, (code, data) -> {
                Account chosen = code != Activity.RESULT_OK || data == null ? null
                        : new Account(data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME), data.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE));
                if (own.contains(chosen)) show(chosen, own(), USER_VISIBLE);
                result.done(code, data);
            });
            return;
        }
        choose(own(), intent, result);
    }

    private static final String MORE = "engine.accounts";  // those of the app that asks

    /** What the screens of Android itself do: ChooseTypeAndAccountActivity and its like.  by: the app that asks.  On the main thread. */
    void choose(String by, Intent intent, Result result) {
        String[] types = intent.getStringArrayExtra("allowableAccountTypes");
        ArrayList<?> some = intent.getParcelableArrayListExtra("allowableAccounts");
        List<Account> accounts = new ArrayList<>();
        for (Kept k : kept()) {
            if (some != null && !some.contains(k.account)) continue;
            if (types == null || Arrays.asList(types).contains(k.account.type)) accounts.add(k.account);
        }
        ArrayList<Account> theirs = intent.getParcelableArrayListExtra(MORE);
        if (theirs != null) for (Account one : theirs) if (some == null || some.contains(one)) accounts.add(one);
        if (types == null) types = makers().stream().map(m -> m.type).toArray(String[]::new);
        pick(accounts, types, intent.getBundleExtra("addAccountOptions"), chosen -> {
            if (chosen == null) {
                result.done(Activity.RESULT_CANCELED, null);
                return;
            }
            // Now the app may know it.
            show(chosen, by, USER_VISIBLE);
            result.done(Activity.RESULT_OK, new Intent().putExtras(facts(chosen)));
        });
    }
}
