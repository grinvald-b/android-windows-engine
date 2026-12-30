// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageParser;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ImeTracker;
import android.view.inputmethod.InputBinding;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodSubtype;

import com.android.internal.infra.AndroidFuture;
import com.android.internal.inputmethod.IInputMethod;
import com.android.internal.inputmethod.IInputMethodClient;
import com.android.internal.inputmethod.IInputMethodPrivilegedOperations;
import com.android.internal.inputmethod.IInputMethodSession;
import com.android.internal.inputmethod.IInputMethodSessionCallback;
import com.android.internal.inputmethod.IRemoteInputConnection;
import com.android.internal.inputmethod.InputBindResult;
import com.android.internal.inputmethod.InputMethodInfoSafeList;
import com.android.internal.inputmethod.InputMethodSubtypeSafeList;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * IInputMethodManager.  The keyboard of the computer types without any of this (Windows.java).  A person who wants the
 * keyboard of an app on the screen too chooses it in the settings (InputMethodService); until then nothing here happens.
 *
 * It runs in its own process and box as always, without a window.  Its windows are drawn into a file in its box
 * (Frames.java), which the app that the person types in gets with the first word, and puts over its own windows.  That one
 * also passes the touches on.  What is typed goes from the keyboard to the field by Android's own IRemoteInputConnection.
 */
final class Keyboards {
    // What an app says to the keyboard (Door.keys), and what the keyboard says to it (Seat).
    static final int START = 1, SHOW = 2, HIDE = 3, SIZE = 4, FINISH = 5, TOUCH = 6;
    private static final int READY = IBinder.FIRST_CALL_TRANSACTION, PICTURE = READY + 1, PLACE = READY + 2, WANTS = READY + 3;
    private static final String SERVICE = "android.view.InputMethod", PERMISSION = "android.permission.BIND_INPUT_METHOD";
    static final String FOLDER = "keyboard";
    private static final int EVERY = 16;

    private static String own() {
        return Packages.sThis.mPackage.packageName;
    }

    // ---------------------------------------------------------------- which ones there are
    /** The one that the person chose, or null. */
    static ComponentName chosen() {
        String kept = Store.get("secure", "default_input_method");
        ComponentName name = kept == null || kept.isEmpty() ? null : ComponentName.unflattenFromString(kept);
        return name == null || part(name) == null ? null : name;
    }

    /** The part of an app that is a keyboard, if only the system may bind it, as Android wants it. */
    private static PackageParser.Service part(ComponentName name) {
        Installed app = Installed.get(name.getPackageName());
        if (app != null) for (PackageParser.Service one : (List<PackageParser.Service>) app.pkg.services) {
            if (one.getComponentName().equals(name) && PERMISSION.equals(one.info.permission)) return one;
        }
        return null;
    }

    private static List<InputMethodInfo> all(boolean enabled) {
        String kept = ":" + Store.get("secure", "enabled_input_methods") + ":";
        List<InputMethodInfo> all = new ArrayList<>();
        for (Installed app : Installed.all()) {
            for (PackageParser.Service one : (List<PackageParser.Service>) app.pkg.services) {
                if (!PERMISSION.equals(one.info.permission) || !one.info.enabled) continue;
                // (Each keyboard there may have its kinds of it after a semicolon.)
                String name = one.getComponentName().flattenToShortString();
                if (enabled && !kept.contains(":" + name + ":") && !kept.contains(":" + name + ";")) continue;
                InputMethodInfo info = info(one);
                if (info != null) all.add(info);
            }
        }
        return all;
    }

    private static InputMethodInfo info(PackageParser.Service one) {
        ResolveInfo found = new ResolveInfo();
        found.serviceInfo = new android.content.pm.ServiceInfo(one.info);
        found.serviceInfo.metaData = one.metaData;
        try {
            return new InputMethodInfo(android.app.ActivityThread.currentApplication(), found);
        } catch (Exception e) {  // (an app can have anything there)
            System.err.println("engine: " + one.getComponentName() + " is no keyboard: " + e);
            return null;
        }
    }

    InputMethodInfoSafeList getInputMethodList(int user, int direct) {
        return InputMethodInfoSafeList.create(all(false));
    }

    InputMethodInfoSafeList getEnabledInputMethodList(int user) {
        return InputMethodInfoSafeList.create(all(true));
    }

    InputMethodInfo getCurrentInputMethodInfoAsUser(int user) {
        ComponentName name = chosen();
        return name == null ? null : info(part(name));
    }

    InputMethodSubtypeSafeList getEnabledInputMethodSubtypeList(String id, boolean implicitly, int user) {
        ComponentName name = id == null ? chosen() : ComponentName.unflattenFromString(id);
        InputMethodInfo info = name == null || part(name) == null ? null : info(part(name));
        List<InputMethodSubtype> all = new ArrayList<>();
        InputMethodSubtype one = info == null ? null : subtype(info);
        if (one != null) all.add(one);
        return InputMethodSubtypeSafeList.create(all);
    }

    InputMethodSubtype getCurrentInputMethodSubtype(int user) {
        InputMethodInfo info = getCurrentInputMethodInfoAsUser(user);
        return info == null ? null : subtype(info);
    }

    /** The kind for the language of the phone, or the first one. */
    private static InputMethodSubtype subtype(InputMethodInfo info) {
        InputMethodSubtype first = null;
        String language = java.util.Locale.getDefault().getLanguage();
        for (int i = 0; i < info.getSubtypeCount(); i++) {
            InputMethodSubtype one = info.getSubtypeAt(i);
            if (one.isAuxiliary() || !"keyboard".equals(one.getMode())) continue;
            if (first == null) first = one;
            String of = one.getLanguageTag().isEmpty() ? one.getLocale().replace('_', '-') : one.getLanguageTag();
            if (java.util.Locale.forLanguageTag(of).getLanguage().equals(language)) return one;
        }
        return first;
    }

    void showInputMethodPickerFromClient(IInputMethodClient client, int how) {
        Main.post(() -> android.app.ActivityThread.currentApplication().startActivity(
                new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
    }

    int getInputMethodWindowVisibleHeight(IInputMethodClient client) {
        return shown() ? Screen.sHeight - sTop : 0;
    }

    // ---------------------------------------------------------------- the app that the person types in
    private static IInputMethodClient sClient;
    private static volatile IBinder sActive;  // the client that knows that there is a keyboard
    private static Seat sSeat;
    private static boolean sWanted;  // the window with the focus wants the keyboard
    private static boolean sAsked;  // and the keyboard was told so
    private static int sTop;  // where the app has to end
    private static Region sTouchable = new Region();
    private static Frames sFrames;
    private static Bitmap sPicture;
    private static int sNumber;
    private static long sTypes;
    private static boolean sTouching, sMoving;
    // (What goes to a field of this app may wait for its main thread.)
    private static final Executor sWords = Executors.newSingleThreadExecutor(run -> {
        Thread thread = new Thread(run, "engine keyboard");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * What the key at the corner of a keyboard on the screen does in this field ("search", "send", "done"), or 0 when it begins a
     * new line there or is an ordinary Enter.
     */
    static int corner(android.widget.TextView view) {
        EditorInfo field;
        try {  // (what belongs to the connection that Windows.field gives: the system hears of it later)
            field = (EditorInfo) Native.field(android.view.inputmethod.InputMethodManager.class, "mCurrentEditorInfo")
                    .get(view.getContext().getSystemService(android.view.inputmethod.InputMethodManager.class));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        if (field == null || field.fieldId != view.getId() || (field.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return 0;
        int action = field.actionLabel != null ? field.actionId : field.imeOptions & EditorInfo.IME_MASK_ACTION;
        return action == EditorInfo.IME_ACTION_NONE ? 0 : action;
    }

    void addClient(IInputMethodClient client, IRemoteInputConnection fallback, int display) {
        synchronized (Keyboards.class) {
            sClient = client;
        }
    }

    void startInputOrWindowGainedFocus(int reason, IInputMethodClient client, IBinder window, int flags, int mode, int windowFlags,
            EditorInfo field, IRemoteInputConnection words, com.android.internal.inputmethod.IRemoteAccessibilityInputConnection help,
            com.android.internal.inputmethod.IRemoteComputerControlInputConnection other, int sdk, int user, ResultReceiver back, boolean restarts, int number) {
        boolean typing = field != null && words != null;
        ComponentName keyboard = chosen();
        if (keyboard == null) {
            if (sSeat != null) leave();
            return;
        }
        Seat seat;
        synchronized (Keyboards.class) {
            sClient = client;
            if (sSeat != null && !sSeat.keyboard.equals(keyboard)) leave();
            if (sSeat == null && typing) sSeat = new Seat(keyboard);
            seat = sSeat;
            if (seat != null) seat.number = number;
        }
        if (sActive != client.asBinder()) sWords.execute(() -> {
            try {
                sActive = client.asBinder();
                client.setActive(true, false);
            } catch (Exception e) {
                System.err.println("engine: the field does not hear of the keyboard: " + e);
            }
        });
        if (!typing) {
            if (seat != null) Door.keys(keyboard.getPackageName(), FINISH, in -> {});
            return;
        }
        EditorInfo about = field;
        Rect screen = new Rect(0, 0, Screen.sWidth, Screen.sHeight);
        int density = Screen.sDensity;
        Door.keys(keyboard.getPackageName(), START, in -> {
            in.writeStrongBinder(seat);
            in.writeString(keyboard.getClassName());
            in.writeTypedObject(screen, 0);
            in.writeInt(density);
            in.writeInt(number);
            in.writeTypedObject(about, 0);
            in.writeStrongBinder(words.asBinder());
            in.writeTypedObject(back, 0);
        });
        int state = mode & WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE;
        boolean gained = window != null && (flags & com.android.internal.inputmethod.StartInputFlags.WINDOW_GAINED_FOCUS) != 0;
        if (gained && (state == WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE || state == WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)) want(true);
        else look();
    }

    /** Tells the app that its keyboard shall be there or not.  Android's own classes there then ask for it (types()). */
    private static void want(boolean there) {
        IInputMethodClient client;
        synchronized (Keyboards.class) {
            client = sClient;
        }
        if (client != null) sWords.execute(() -> {
            try {
                client.setImeVisibility(there, ImeTracker.Token.empty());
            } catch (Exception e) {
                System.err.println("engine: the app does not hear of the keyboard: " + e);
            }
        });
    }

    /** What the window with the focus wants to see: Windows.focus() and updateRequestedVisibleTypes(). */
    static void types(boolean wanted) {
        synchronized (Keyboards.class) {
            sWanted = wanted;
        }
        look();
    }

    private static void look() {
        Seat seat;
        boolean show;
        synchronized (Keyboards.class) {
            seat = sSeat;
            if (seat == null || sAsked == sWanted) return;
            show = sAsked = sWanted;
        }
        Main.step(show ? "the keyboard comes" : "the keyboard goes");
        Door.keys(seat.keyboard.getPackageName(), show ? SHOW : HIDE, in -> {});
        changed();  // (its picture and its place may be those from before: then nothing else tells the windows)
    }

    private static void leave() {
        Seat seat;
        synchronized (Keyboards.class) {
            seat = sSeat;
            sSeat = null;
            sAsked = false;
            sFrames = null;
            sPicture = null;
            sTop = 0;
        }
        if (seat != null) Door.keys(seat.keyboard.getPackageName(), FINISH, in -> {});
        changed();
    }

    /** The app of the keyboard has ended.  It is asked again with the next field. */
    static void ended(String app) {
        Seat seat;
        synchronized (Keyboards.class) {
            seat = sSeat;
            if (seat == null || !seat.keyboard.getPackageName().equals(app)) return;
            sSeat = null;
            sAsked = false;
            sFrames = null;
            sPicture = null;
            sTop = 0;
        }
        System.err.println("engine: the keyboard " + app + " has ended");
        want(false);
        changed();
    }

    static synchronized boolean shown() {
        return sAsked && sPicture != null && sTop > 0;
    }

    /** What the windows of the app hear: where the keyboard begins, or 0. */
    static synchronized int top() {
        return shown() ? sTop : 0;
    }

    private static void changed() {
        Main.post(() -> {
            Windows.tellSize();
            Windows.compose();
        });
    }

    /** Over all windows of the app. */
    static void draw(Canvas canvas) {
        Bitmap picture;
        synchronized (Keyboards.class) {
            picture = shown() ? sPicture : null;
        }
        if (picture != null) canvas.drawBitmap(picture, 0, 0, null);
    }

    /** Whether the touch was for the keyboard.  In the places of this window; the keyboard has the same ones. */
    static boolean touch(int action, float x, float y, long down, long time) {
        Seat seat;
        synchronized (Keyboards.class) {
            if (action == MotionEvent.ACTION_DOWN) sTouching = shown() && sTouchable.contains((int) x, (int) y);
            if (!sTouching) return false;
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) sTouching = false;
            if (action == MotionEvent.ACTION_MOVE && sMoving) return true;  // (as many as it can take)
            if (action == MotionEvent.ACTION_MOVE) sMoving = true;
            seat = sSeat;
        }
        if (seat == null) return true;
        Door.keys(seat.keyboard.getPackageName(), TOUCH, in -> {
            in.writeInt(action);
            in.writeFloat(x);
            in.writeFloat(y);
            in.writeLong(down);
            in.writeLong(time);
            synchronized (Keyboards.class) {
                sMoving = false;
            }
        });
        return true;
    }

    /** The window of this app has another size. */
    static void resized() {
        Seat seat;
        synchronized (Keyboards.class) {
            seat = sSeat;
            sFrames = null;
            sPicture = null;
        }
        if (seat == null) return;
        Rect screen = new Rect(0, 0, Screen.sWidth, Screen.sHeight);
        int density = Screen.sDensity;
        Door.keys(seat.keyboard.getPackageName(), SIZE, in -> {
            in.writeTypedObject(screen, 0);
            in.writeInt(density);
        });
    }

    /** What the keyboard says to the app.  Only that one has it. */
    private static final class Seat extends Binder {
        final ComponentName keyboard;
        volatile int number;

        Seat(ComponentName keyboard) {
            this.keyboard = keyboard;
        }

        private boolean here() {
            synchronized (Keyboards.class) {
                return sSeat == this;
            }
        }

        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
            if (code < READY || code > WANTS) return super.onTransact(code, in, out, flags);
            if (!here()) return true;
            if (code == READY) {
                int answers = in.readInt();
                IInputMethodSession session = IInputMethodSession.Stub.asInterface(in.readStrongBinder());
                IInputMethodClient client;
                synchronized (Keyboards.class) {
                    client = sClient;
                }
                if (client == null || answers != number) return true;  // (the person is in another field by now)
                sWords.execute(() -> {
                    try {
                        client.onStartInputResult(new InputBindResult(0, session, new SparseArray(), null, keyboard.flattenToShortString(), answers, false), answers);
                    } catch (Exception e) {
                        System.err.println("engine: the field does not hear of the keyboard: " + e);
                    }
                });
            } else if (code == PICTURE) {
                int width = in.readInt(), height = in.readInt(), at = in.readInt();
                ParcelFileDescriptor file = in.readInt() == 0 ? null : (ParcelFileDescriptor) in.readTypedObject(ParcelFileDescriptor.CREATOR);
                arrived(width, height, at, file);
            } else if (code == PLACE) {
                int top = in.readInt();
                Region region = (Region) in.readTypedObject(Region.CREATOR);
                boolean other;
                synchronized (Keyboards.class) {
                    other = top != sTop;
                    sTop = top;
                    sTouchable = region;
                }
                if (other) changed();
            } else {
                want(in.readInt() != 0);
            }
            return true;
        }

        private void arrived(int width, int height, int at, ParcelFileDescriptor file) {
            boolean first;
            try {
                synchronized (Keyboards.class) {
                    if (file != null) sFrames = new Frames(file, width, height);
                    if (width != Screen.sWidth || height != Screen.sHeight || sFrames == null) return;
                    Bitmap picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    sFrames.read(at, picture);
                    first = sPicture == null;
                    sPicture = picture;
                    if (first) Main.step("the first picture of the keyboard");
                }
            } catch (Exception e) {
                System.err.println("engine: no picture of the keyboard: " + e);
                return;
            }
            if (first) changed();
            else Main.post(Windows::compose);
        }
    }

    // ---------------------------------------------------------------- the app of the keyboard
    private static volatile Host sHost;  // (changed on the main thread)

    /** Whether this app is the keyboard of another one now. */
    static boolean serves() {
        return sHost != null;
    }

    static int asked(String by, int what, Parcel in) throws Exception {
        Activities.given();
        if (what == START) {
            IBinder seat = in.readStrongBinder();
            ComponentName name = new ComponentName(own(), in.readString());
            Rect screen = (Rect) in.readTypedObject(Rect.CREATOR);
            int density = in.readInt(), number = in.readInt();
            EditorInfo field = (EditorInfo) in.readTypedObject(EditorInfo.CREATOR);
            IRemoteInputConnection words = IRemoteInputConnection.Stub.asInterface(in.readStrongBinder());
            ResultReceiver back = (ResultReceiver) in.readTypedObject(ResultReceiver.CREATOR);
            if (!name.equals(chosen())) throw new SecurityException(name + " is not the keyboard that the person chose");
            Main.post(() -> {
                if (sHost == null || !sHost.name.equals(name) || sHost.mEnded) {
                    if (sHost != null) sHost.end();
                    sHost = new Host(name);
                    sHost.begin();
                }
                sHost.start(by, seat, screen, density, number, field, words, back);
            });
            return 0;
        }
        if (what == TOUCH) {
            int action = in.readInt();
            float x = in.readFloat(), y = in.readFloat();
            long down = in.readLong(), time = in.readLong();
            Main.post(() -> {
                if (of(by)) Windows.keyboardTouch(action, x, y, down, time);
            });
            return 0;
        }
        Rect screen = what == SIZE ? (Rect) in.readTypedObject(Rect.CREATOR) : null;
        int density = what == SIZE ? in.readInt() : 0;
        Main.post(() -> {
            if (!of(by)) return;
            if (what == SHOW) sHost.show(true);
            else if (what == HIDE) sHost.show(false);
            else if (what == SIZE) sHost.size(screen, density);
            else if (what == FINISH) sHost.finish();
        });
        return 0;
    }

    private static boolean of(String app) {
        return sHost != null && app.equals(sHost.mApp);
    }

    private interface Words {
        void to(IInputMethod method) throws Exception;
    }

    /** Binds an InputMethodService of this app and speaks to it as InputMethodManagerService does. */
    private static final class Host extends android.app.IServiceConnection.Stub {
        final ComponentName name;
        final Binder token = new Binder();
        private final List<Words> mLater = new ArrayList<>();
        private String mApp;
        private IBinder mSeat;
        private IInputMethod mMethod;
        private IInputMethodSession mSession;
        private int mNumber;
        private boolean mEnded, mShown;
        private Rect mScreen = new Rect();
        private Frames mOut;
        private boolean mTold;  // the app has the file
        private long mPut;
        private boolean mSoon;
        private final Executor mSay = Executors.newSingleThreadExecutor(run -> {
            Thread thread = new Thread(run, "engine keyboard");
            thread.setDaemon(true);
            return thread;
        });

        Host(ComponentName name) {
            this.name = name;
        }

        void begin() {
            try {
                Workers.sThis.bindFrom(new Intent(SERVICE).setComponent(name), null, this, android.content.Context.BIND_AUTO_CREATE);
            } catch (Exception e) {
                System.err.println("engine: the keyboard " + name + " does not begin: " + e);
            }
        }

        @Override public void connected(ComponentName which, IBinder service, android.app.IBinderSession session, boolean dead) {
            Main.post(() -> {
                if (dead || service == null || mEnded || mMethod != null) return;
                mMethod = IInputMethod.Stub.asInterface(service);
                Main.step("keyboard " + name.flattenToShortString());
                List<Words> later = new ArrayList<>(mLater);
                mLater.clear();
                say(method -> {
                    IInputMethod.InitParams first = new IInputMethod.InitParams();
                    first.token = token;
                    first.privilegedOperations = new Rights(this);
                    method.initializeInternal(first);
                    method.createSession(null, new IInputMethodSessionCallback.Stub() {
                        @Override public void sessionCreated(IInputMethodSession made) {
                            Main.post(() -> {
                                mSession = made;
                                say(m -> m.setSessionEnabled(made, true));
                                ready();
                            });
                        }
                    });
                });
                for (Words one : later) say(one);
            });
        }

        private void say(Words words) {
            if (mMethod == null) {
                mLater.add(words);
                return;
            }
            try {
                words.to(mMethod);
            } catch (Exception e) {
                System.err.println("engine: the keyboard " + name + " does not hear: " + e);
            }
        }

        private void ready() {
            IInputMethodSession session = mSession;
            int number = mNumber;
            if (session != null) tell(READY, out -> {
                out.writeInt(number);
                out.writeStrongBinder(session.asBinder());
            });
        }

        void start(String app, IBinder seat, Rect screen, int density, int number, EditorInfo field, IRemoteInputConnection words, ResultReceiver back) {
            if (seat != mSeat) {
                show(false);
                mApp = app;
                mSeat = seat;
                mTold = false;
                try {
                    seat.linkToDeath(() -> Main.post(() -> {
                        if (mSeat == seat) end();
                    }), 0);
                } catch (Exception e) {  // (it has ended)
                    end();
                    return;
                }
                Main.step("keyboard for " + app);
                say(method -> method.unbindInput());
                say(method -> method.bindInput(new InputBinding(null, new Binder(), Binder.getCallingUid(), android.os.Process.myPid())));
            }
            size(screen, density);
            mNumber = number;
            say(method -> {
                IInputMethod.StartInputParams start = new IInputMethod.StartInputParams();
                start.startInputToken = new Binder();
                start.remoteInputConnection = words;
                start.editorInfo = field;
                start.imeBackCallbackReceiver = back;
                method.startInput(start);
            });
            ready();
        }

        void size(Rect screen, int density) {
            if (screen.equals(mScreen)) return;
            mScreen = screen;
            mTold = false;
            try {
                Frames.make(FOLDER, screen.width(), screen.height());
                mOut = new Frames(Frames.file(FOLDER, own(), screen.width(), screen.height()), screen.width(), screen.height(), true);
            } catch (IOException e) {
                System.err.println("engine: the keyboard has no place for its picture: " + e);
                mOut = null;
            }
            if (!Desktop.there()) Activities.sThis.resize(screen.width(), screen.height(), density);
            Main.post(Windows::tellSize);
        }

        void show(boolean shown) {
            if (mShown == shown) return;
            mShown = shown;
            Main.step(shown ? "shows the keyboard" : "hides the keyboard");
            say(method -> {
                if (shown) method.showSoftInput(ImeTracker.Token.empty());
                else method.hideSoftInput(ImeTracker.Token.empty());
            });
        }

        void finish() {
            show(false);
            IInputMethodSession session = mSession;
            try {
                if (session != null) session.finishInput();
            } catch (Exception e) {
                System.err.println("engine: the keyboard " + name + " does not hear: " + e);
            }
        }

        void end() {
            if (mEnded) return;
            finish();
            say(method -> method.unbindInput());
            mEnded = true;
            if (sHost == this) sHost = null;
            try {
                Workers.sThis.unbindService(this);
            } catch (Exception e) {
                System.err.println("engine: the keyboard " + name + " does not end: " + e);
            }
        }

        /** To the app, one after the other.  Nobody waits for it. */
        void tell(int what, java.util.function.Consumer<Parcel> words) {
            IBinder seat = mSeat;
            if (seat != null) mSay.execute(() -> {
                Parcel out = Parcel.obtain();
                try {
                    words.accept(out);
                    seat.transact(what, out, null, IBinder.FLAG_ONEWAY);
                } catch (Exception e) {
                    System.err.println("engine: " + mApp + " does not hear of its keyboard: " + e);
                } finally {
                    out.recycle();
                }
            });
        }

        /** With the lock of Layers. */
        void put(Bitmap picture) {
            Frames to = mOut;
            if (to == null || picture.getWidth() != to.width || picture.getHeight() != to.height) return;
            int number = to.write(picture);
            boolean first = !mTold;
            mTold = true;
            tell(PICTURE, out -> {
                out.writeInt(to.width);
                out.writeInt(to.height);
                out.writeInt(number);
                out.writeInt(first ? 1 : 0);
                if (!first) return;
                try (ParcelFileDescriptor file = ParcelFileDescriptor.open(Frames.file(FOLDER, own(), to.width, to.height), ParcelFileDescriptor.MODE_READ_ONLY)) {
                    out.writeTypedObject(file, 0);
                }
            });
        }
    }

    /** The screen of the app that the person types in, for the windows of the keyboard; null if this is no keyboard now. */
    static Rect room() {
        Host host = sHost;
        return host == null || host.mScreen.isEmpty() ? null : new Rect(host.mScreen);
    }

    /** Whether the picture shall be drawn now, or a little later. */
    static boolean due() {
        Host host = sHost;
        if (host == null) return false;
        long now = SystemClock.uptimeMillis();
        if (now - host.mPut >= EVERY - 2) {
            host.mPut = now;
            host.mSoon = false;
            return true;
        }
        if (!host.mSoon) Main.handler().postDelayed(Windows::compose, EVERY - (now - host.mPut));
        host.mSoon = true;
        return false;
    }

    static void put(Bitmap picture) {
        Host host = sHost;
        if (host != null) host.put(picture);
    }

    /** Where the keyboard is on its screen (InputMethodService.onComputeInsets), and where it wants to be touched. */
    static void place(int top, Region touchable) {
        Host host = sHost;
        if (host != null) host.tell(PLACE, out -> {
            out.writeInt(top);
            out.writeTypedObject(touchable, 0);
        });
    }

    /** What a keyboard may ask of the system. */
    private static final class Rights extends IInputMethodPrivilegedOperations.Stub {
        private final Host mHost;

        Rights(Host host) {
            mHost = host;
        }

        private void wants(boolean there) {
            mHost.tell(WANTS, out -> out.writeInt(there ? 1 : 0));
        }

        @Override public void hideMySoftInput(ImeTracker.Token about, AndroidFuture done) {
            wants(false);
            done.complete(null);
        }

        @Override public void showMySoftInput(ImeTracker.Token about, AndroidFuture done) {
            wants(true);
            done.complete(null);
        }

        // Which keyboard it is, the person says in the settings.
        @Override public void setInputMethod(String id, AndroidFuture done) {
            settings();
            done.complete(null);
        }

        @Override public void setInputMethodAndSubtype(String id, InputMethodSubtype kind, AndroidFuture done) {
            if (!mHost.name.equals(ComponentName.unflattenFromString(id))) settings();
            done.complete(null);
        }

        @Override public void switchToPreviousInputMethod(AndroidFuture done) {
            done.complete(false);
        }

        @Override public void switchToNextInputMethod(boolean own, AndroidFuture done) {
            done.complete(false);
        }

        @Override public void shouldOfferSwitchingToNextInputMethod(AndroidFuture done) {
            done.complete(false);
        }

        @Override public void onImeSwitchButtonClickFromClient(int display) {
            settings();
        }

        private static void settings() {
            Main.post(() -> android.app.ActivityThread.currentApplication().startActivity(
                    new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        }

        @Override public void createInputContentUriToken(android.net.Uri uri, String app, AndroidFuture done) {
            done.complete(null);  // (a picture from a keyboard: the app gets no right to read it)
        }

        @Override public void notifyUserActionAsync() {}

        @Override public void onStylusHandwritingReady(int request, int pid) {}

        @Override public void reportFullscreenModeAsync(boolean full) {}

        @Override public void reportStartInputAsync(IBinder start) {}

        @Override public void resetStylusHandwriting(int request) {}

        @Override public void setHandwritingSurfaceNotTouchable(boolean not) {}

        @Override public void setHandwritingTouchableRegion(Region region) {}

        @Override public void setImeWindowStatusAsync(int seen, int back) {}

        @Override public void switchKeyboardLayoutAsync(int direction) {}

        @Override public void updateStatusIconAsync(String app, int icon) {}
    }
}
