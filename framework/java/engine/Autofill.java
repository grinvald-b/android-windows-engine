// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.ActivityThread;
import android.app.IServiceConnection;
import android.app.assist.AssistContent;
import android.app.assist.AssistStructure;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageParser;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ICancellationSignal;
import android.os.Parcel;
import android.service.autofill.Dataset;
import android.service.autofill.FillContext;
import android.service.autofill.FillRequest;
import android.service.autofill.FillResponse;
import android.service.autofill.IAutoFillService;
import android.service.autofill.IFillCallback;
import android.service.autofill.ISaveCallback;
import android.service.autofill.SaveInfo;
import android.service.autofill.SaveRequest;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.autofill.AutofillId;
import android.view.autofill.AutofillManager;
import android.view.autofill.AutofillValue;
import android.view.autofill.IAutoFillManagerClient;
import android.view.autofill.IAutofillWindowPresenter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.android.internal.os.IResultReceiver;
import com.android.internal.util.SyncResultReceiver;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * IAutoFillManager: an app that keeps passwords fills them into the fields of other apps, and is asked whether it wants to
 * keep new ones.  The person chooses that app in the settings.  In the app with the fields this asks (Session); in the app
 * that keeps the passwords it answers (Keeper), and only there it is known for sure which app asks.
 */
final class Autofill {
    private static final String SERVICE = "android.service.autofill.AutofillService", RIGHT = "android.permission.BIND_AUTOFILL_SERVICE";
    private static final int NO_SESSION = Integer.MAX_VALUE, MOST = 10;
    private static final int FILL = 1, SAVE = 2;
    private static final int ENTERED = 2, LEFT = 3, CHANGED = 4;  // AutofillManager.ACTION_...
    private static final int FINISHED = 2;  // AutofillManager.STATE_FINISHED

    private final Map<Integer, Session> mSessions = java.util.Collections.synchronizedMap(new LinkedHashMap<>());  // (changed on the main thread)
    private final Map<IBinder, java.util.function.Consumer<AssistStructure>> mScreens = new HashMap<>();
    private final ExecutorService mWork = Executors.newSingleThreadExecutor(run -> new Thread(run, "autofill"));
    private int mLast;

    /** The part of an app that the person chose, or null. */
    private static ComponentName chosen() {
        String kept = Store.get("secure", "autofill_service");
        ComponentName name = kept == null || kept.isEmpty() ? null : ComponentName.unflattenFromString(kept);
        Installed app = name == null ? null : Installed.get(name.getPackageName());
        if (app != null) for (PackageParser.Service one : (List<PackageParser.Service>) app.pkg.services) {
            if (one.getComponentName().equals(name) && RIGHT.equals(one.info.permission)) return name;
        }
        return null;
    }

    private static String own() {
        return Packages.sThis.mPackage.packageName;
    }

    /** (An app does not fill its own fields.  And one that has several processes has its screens in the first.) */
    private static boolean on() {
        if (Kin.sName != null) return false;
        ComponentName name = chosen();
        return name != null && !name.getPackageName().equals(own());
    }

    // ---------------------------------------------------------------- IAutoFillManager.  The app waits for each `result`.
    void addClient(IAutoFillManagerClient client, ComponentName name, int user, IResultReceiver result, boolean credentials) throws Exception {
        result.send(on() ? AutofillManager.FLAG_ADD_CLIENT_ENABLED : 0, null);
    }

    void isServiceSupported(int user, IResultReceiver result) throws Exception {
        result.send(1, null);
    }

    void isServiceEnabled(int user, String app, IResultReceiver result) throws Exception {
        ComponentName name = chosen();
        result.send(name != null && name.getPackageName().equals(app) ? 1 : 0, null);
    }

    void getAutofillServiceComponentName(IResultReceiver result) throws Exception {
        ComponentName name = chosen();
        result.send(0, name == null ? null : SyncResultReceiver.bundleFor(name));
    }

    void getFillEventHistory(IResultReceiver result) throws Exception {
        result.send(0, null);
    }

    void getUserData(IResultReceiver result) throws Exception {
        result.send(0, null);
    }

    void getUserDataId(IResultReceiver result) throws Exception {
        result.send(0, null);
    }

    void isFieldClassificationEnabled(IResultReceiver result) throws Exception {
        result.send(0, null);
    }

    void getAvailableFieldClassificationAlgorithms(IResultReceiver result) throws Exception {
        result.send(0, null);
    }

    void getDefaultFieldClassificationAlgorithm(IResultReceiver result) throws Exception {
        result.send(0, null);
    }

    void setAugmentedAutofillWhitelist(List<String> packages, List<ComponentName> activities, IResultReceiver result) throws Exception {
        result.send(AutofillManager.RESULT_CODE_NOT_SERVICE, null);
    }

    void getNoiseInjectionMasterSeed(IResultReceiver result) throws Exception {
        result.send(0, null);
    }

    void startSession(IBinder token, IBinder client, AutofillId id, Rect place, AutofillValue value, int user, boolean hears, int flags,
            ComponentName name, boolean compatible, IResultReceiver result) throws Exception {
        if (!on()) {
            result.send(NO_SESSION, null);
            return;
        }
        Session made;
        synchronized (this) {
            made = new Session(++mLast, token, IAutoFillManagerClient.Stub.asInterface(client), name);
        }
        result.send(made.number, null);
        Main.post(() -> {
            mSessions.put(made.number, made);
            if (mSessions.size() > MOST) mSessions.values().iterator().next().end();  // (one of a screen that is long gone)
            made.enters(id, place, value, flags);
        });
    }

    /** The screen was made anew.  (That is on the main thread, which waits for the answer.) */
    void restoreSession(int number, IBinder token, IBinder client, IResultReceiver result) throws Exception {
        Session one = mSessions.get(number);
        if (one != null) {
            one.token = token;
            one.client = IAutoFillManagerClient.Stub.asInterface(client);
        }
        result.send(one == null ? 0 : 1, null);
    }

    private void with(int number, java.util.function.Consumer<Session> work) {
        Main.post(() -> {
            Session one = mSessions.get(number);
            if (one != null) work.accept(one);
        });
    }

    void updateSession(int number, AutofillId id, Rect place, AutofillValue value, int action, int flags, int user) {
        with(number, one -> {
            if (action == ENTERED) one.enters(id, place, value, flags);
            else if (action == LEFT) one.leaves(id);
            else if (action == CHANGED) one.changes(id, value);
        });
    }

    void finishSession(int number, int user, int why) {
        with(number, Session::commit);
    }

    void cancelSession(int number, int user) {
        with(number, Session::end);
    }

    void setAuthenticationResult(Bundle data, int number, int which, int user) {
        with(number, one -> one.unlocked(data, which));
    }

    // ---------------------------------------------------------------- what an app has on its screen
    /** IActivityTaskManager.  `ticket`: what was given with the question. */
    void reportAssistContextExtras(IBinder ticket, Bundle extras, AssistStructure structure, AssistContent content, Uri from) {
        java.util.function.Consumer<AssistStructure> wants;
        synchronized (mScreens) {
            wants = mScreens.remove(ticket);
        }
        if (wants != null) mWork.execute(() -> wants.accept(structure == null ? null : copy(structure)));
    }

    /**
     * What Android's system has of it: everything at once, so that later changes on the screen do not get into it.  Not on
     * the main thread: a page of the web says there what it has, and this waits for it.
     */
    private static AssistStructure copy(AssistStructure structure) {
        Parcel all = Parcel.obtain();
        try {
            structure.writeToParcel(all, 0);
            all.setDataPosition(0);
            AssistStructure copy = (AssistStructure) AssistStructure.CREATOR.createFromParcel(all);
            copy.ensureDataForAutofill();
            return copy;
        } finally {
            all.recycle();
        }
    }

    // ---------------------------------------------------------------- the app with the fields
    /** One thing that the person can choose. */
    private static final class Row {
        final RemoteViews look;
        final Runnable choose;

        Row(RemoteViews look, Runnable choose) {
            this.look = look;
            this.choose = choose;
        }
    }

    /** The fields of one screen, from the first that the person touched until the screen is done.  On the main thread. */
    private final class Session {
        final int number;
        IBinder token;
        IAutoFillManagerClient client;
        private final ComponentName mScreen, mKeeper = chosen();
        private final ArrayList<FillContext> mContexts = new ArrayList<>();
        private final List<FillResponse> mAnswers = new ArrayList<>();
        private final Map<AutofillId, AutofillValue> mFirst = new HashMap<>(), mNow = new HashMap<>(), mFilled = new HashMap<>();
        private final Set<AutofillId> mAsked = new HashSet<>();
        private final ArrayList<String> mUsed = new ArrayList<>();
        private Bundle mState;  // what the keeper wants to have again with the next question
        private AutofillId mField;
        private Rect mPlace;
        private int mRequests;
        private boolean mEnded, mSaves;
        private View mShown;
        private Presenter mPresenter;

        Session(int number, IBinder token, IAutoFillManagerClient client, ComponentName screen) {
            this.number = number;
            this.token = token;
            this.client = client;
            mScreen = screen;
        }

        void enters(AutofillId id, Rect place, AutofillValue value, int flags) {
            if (mField != null && !mField.equals(id)) hide();
            mField = id;
            mPlace = place;
            if (value != null) {
                mFirst.putIfAbsent(id, value);
                mNow.put(id, value);
            }
            boolean wanted = (flags & FillRequest.FLAG_MANUAL_REQUEST) != 0;
            if (!wanted && known(id)) show();
            else if (wanted || mAsked.add(id) && mRequests < MOST) ask(flags & (FillRequest.FLAG_MANUAL_REQUEST | FillRequest.FLAG_PASSWORD_INPUT_TYPE));
        }

        void leaves(AutofillId id) {
            if (id.equals(mField)) hide();
        }

        void changes(AutofillId id, AutofillValue value) {
            if (Objects.equals(value, mNow.get(id))) return;
            if (value == null) mNow.remove(id);
            else mNow.put(id, value);
            if (!id.equals(mField)) return;
            if (value != null && value.equals(mFilled.get(id))) hide();
            else if (known(id)) show();
        }

        private void ask(int flags) {
            int request = ++mRequests;
            Binder ticket = new Binder();
            AutofillId field = mField;
            synchronized (mScreens) {
                mScreens.put(ticket, structure -> {
                    if (structure == null) return;
                    name(structure);
                    structure.sanitizeForParceling(true, null);  // (what the person has typed goes there only to be kept)
                    Main.post(() -> {
                        if (mEnded) return;
                        mContexts.add(new FillContext(request, structure, field));
                        FillRequest question = new FillRequest(request, new ArrayList<>(mContexts), new ArrayList<>(), mState, flags, null, null);
                        Door.fill(mKeeper.getPackageName(), FILL, in -> {
                            in.writeTypedObject(mKeeper, 0);
                            in.writeTypedObject(question, 0);
                            in.writeStrongBinder(new IFillCallback.Stub() {
                                @Override public void onCancellable(ICancellationSignal signal) {}

                                @Override public void onSuccess(FillResponse response) {
                                    Main.post(() -> answered(response));
                                }

                                @Override public void onFailure(int which, CharSequence message) {
                                    System.err.println("engine: " + mKeeper.flattenToShortString() + " fills nothing: " + message);
                                    Main.post(() -> answered(null));
                                }
                            });
                        });
                    });
                });
            }
            try {
                Activities.app().requestAssistContextExtras(token, ticket, android.app.ActivityManager.ASSIST_CONTEXT_AUTOFILL, number, flags);
            } catch (Exception e) {
                throw new IllegalStateException(e);  // (it is in this process)
            }
        }

        /** What an app says of its screen does not say which screen that is.  Android's system knows, and writes it there. */
        private void name(AssistStructure structure) {
            Activity screen = ActivityThread.currentActivityThread().getActivity(token);
            if (screen != null) structure.setTaskId(screen.getTaskId());
            structure.setActivityComponent(mScreen);
            structure.setHomeActivity(false);
        }

        private void tell(Telling words) {
            try {
                words.to(client);
            } catch (Exception e) {
                System.err.println("engine: " + mScreen + " does not hear of its fields: " + e);
            }
        }

        private void answered(FillResponse response) {
            if (mEnded) return;
            Main.step(mKeeper.flattenToShortString() + (response == null ? " has nothing for these fields" : " knows something for these fields"));
            if (response != null && response.getDisableDuration() > 0) {
                tell(c -> c.notifyDisableAutofill(response.getDisableDuration(), mScreen));
                end();
                return;
            }
            if (response == null) {
                tell(c -> c.notifyNoFillUi(number, mField, 0));
                if (mAnswers.isEmpty()) {
                    end();
                    tell(c -> c.setSessionFinished(FINISHED, null));
                }
                return;
            }
            mAnswers.add(response);
            if (response.getClientState() != null) mState = response.getClientState();
            watch();
            if (known(mField)) show();
            else tell(c -> c.notifyNoFillUi(number, mField, 0));
        }

        /** The app says when those that are to be kept are not there any more. */
        private void watch() {
            Set<AutofillId> fills = new HashSet<>();
            for (FillResponse one : mAnswers) {
                if (one.getAuthenticationIds() != null) fills.addAll(Arrays.asList(one.getAuthenticationIds()));
                if (one.getDatasets() != null) for (Dataset set : (List<Dataset>) one.getDatasets()) fills.addAll(set.getFieldIds());
            }
            SaveInfo save = save();
            AutofillId[] keeps = save == null ? null : fields(save).toArray(new AutofillId[0]);
            tell(c -> c.setTrackedViews(number, keeps, save != null && (save.getFlags() & SaveInfo.FLAG_SAVE_ON_ALL_VIEWS_INVISIBLE) != 0,
                    save == null || (save.getFlags() & SaveInfo.FLAG_DONT_SAVE_ON_FINISH) == 0, fills.toArray(new AutofillId[0]),
                    save == null ? null : save.getTriggerId(), false));
        }

        private SaveInfo save() {
            for (int i = mAnswers.size() - 1; i >= 0; i--) if (mAnswers.get(i).getSaveInfo() != null) return mAnswers.get(i).getSaveInfo();
            return null;
        }

        private List<AutofillId> fields(SaveInfo save) {
            List<AutofillId> all = new ArrayList<>();
            if (save.getRequiredIds() != null) all.addAll(Arrays.asList(save.getRequiredIds()));
            if (save.getOptionalIds() != null) all.addAll(Arrays.asList(save.getOptionalIds()));
            return all;
        }

        /** The last answer that has something for a field, or -1. */
        private int answer(AutofillId id) {
            for (int i = mAnswers.size() - 1; i >= 0; i--) {
                FillResponse one = mAnswers.get(i);
                if (one.getAuthentication() != null && one.getAuthenticationIds() != null && Arrays.asList(one.getAuthenticationIds()).contains(id)) return i;
                if (one.getDatasets() != null) for (Dataset set : (List<Dataset>) one.getDatasets()) if (set.getFieldIds().contains(id)) return i;
            }
            return -1;
        }

        private boolean known(AutofillId id) {
            return answer(id) >= 0;
        }

        /** What fits to what is in the field already. */
        private List<Row> rows() {
            List<Row> all = new ArrayList<>();
            int which = answer(mField);
            FillResponse answer = mAnswers.get(which);
            if (answer.getAuthentication() != null) {
                if (answer.getPresentation() != null) all.add(new Row(answer.getPresentation(), () -> unlock(answer.getAuthentication(), which << 16)));
                return all;
            }
            AutofillValue value = mNow.get(mField);
            String typed = value != null && value.isText() ? value.getTextValue().toString().toLowerCase(Locale.ROOT) : "";
            List<Dataset> sets = (List<Dataset>) answer.getDatasets();
            for (int i = 0; i < sets.size(); i++) {
                Dataset set = sets.get(i);
                int field = set.getFieldIds().indexOf(mField), number = i + 1;
                RemoteViews look = field < 0 ? null : set.getFieldPresentation(field);
                if (look == null) continue;  // (for the bar of a keyboard only)
                if (!typed.isEmpty()) {
                    Dataset.DatasetFieldFilter filter = set.getFilter(field);
                    AutofillValue fills = (AutofillValue) set.getFieldValues().get(field);
                    if (filter != null) {
                        if (filter.pattern == null || !filter.pattern.matcher(typed).matches()) continue;
                    } else if (fills != null && (!fills.isText() || !fills.getTextValue().toString().toLowerCase(Locale.ROOT).startsWith(typed))) {
                        continue;
                    }
                }
                all.add(new Row(look, () -> {
                    if (set.getAuthentication() != null) unlock(set.getAuthentication(), which << 16 | number);
                    else fill(set);
                }));
            }
            return all;
        }

        // ------------------------------------------------------------ the list under the field
        private void show() {
            List<Row> rows = rows();
            hide();
            if (rows.isEmpty()) {
                tell(c -> c.notifyNoFillUi(number, mField, 0));
                return;
            }
            Context context = ActivityThread.currentApplication();
            boolean dark = (context.getResources().getConfiguration().uiMode & 0x30) == 0x20;
            // (On a phone the list is in another process.  Here Android would take the list for a window of the app, and
            // a touch on one of those closes the list before it is a click: ViewRootImpl asks the window's own context.)
            Context theme = new android.view.ContextThemeWrapper(context, dark ? android.R.style.Theme_DeviceDefault : android.R.style.Theme_DeviceDefault_Light) {
                @Override public Object getSystemService(String name) {
                    return name.equals(Context.AUTOFILL_MANAGER_SERVICE) ? null : super.getSystemService(name);
                }
            };
            float dp = context.getResources().getDisplayMetrics().density;
            LinearLayout list = new LinearLayout(theme);
            list.setOrientation(LinearLayout.VERTICAL);
            for (Row row : rows) {
                FrameLayout place = new FrameLayout(theme);
                View look;
                try {
                    look = row.look.apply(theme, place);
                } catch (RuntimeException e) {  // (of the other app: RemoteViews.ActionException, InflateException)
                    System.err.println("engine: a line of " + mKeeper.flattenToShortString() + " cannot be shown: " + e);
                    TextView name = new TextView(theme);
                    name.setText(label());
                    name.setPadding((int) (16 * dp), (int) (12 * dp), (int) (16 * dp), (int) (12 * dp));
                    look = name;
                }
                place.addView(look);
                place.setMinimumHeight((int) (44 * dp));
                place.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(dark ? 0x33FFFFFF : 0x1F000000), null,
                        new android.graphics.drawable.ColorDrawable(0xFFFFFFFF)));
                place.setOnClickListener(v -> {
                    hide();
                    row.choose.run();
                });
                list.addView(place, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            ScrollView all = new ScrollView(theme);
            all.addView(list);
            GradientDrawable card = new GradientDrawable();
            card.setColor(dark ? 0xFF2B2D33 : 0xFFFFFFFF);
            card.setCornerRadius(12 * dp);
            card.setStroke(Math.max(1, (int) dp), dark ? 0x33FFFFFF : 0x22000000);
            all.setBackground(card);
            all.setClipToOutline(true);
            Rect screen = ((WindowManager) context.getSystemService(WindowManager.class)).getCurrentWindowMetrics().getBounds();
            int widest = screen.width() * 9 / 10;
            all.measure(View.MeasureSpec.makeMeasureSpec(widest, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(screen.height() / 2, View.MeasureSpec.AT_MOST));
            int width = Math.min(widest, Math.max(all.getMeasuredWidth(), (int) (240 * dp))), height = all.getMeasuredHeight();
            AutofillId field = mField;
            all.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() != MotionEvent.ACTION_OUTSIDE) return false;
                hide();
                return true;
            });
            mShown = all;
            mPresenter = new Presenter(all);
            tell(c -> c.requestShowFillUi(number, field, width, height, mPlace, mPresenter));
        }

        private void hide() {
            if (mShown == null) return;
            mShown = null;
            Presenter shown = mPresenter;
            mPresenter = null;
            tell(c -> c.requestHideFillUi(number, mField));
            shown.away();  // (also if the app has no field for it any more)
        }

        // ------------------------------------------------------------ what the person chose
        private void fill(Dataset set) {
            List<AutofillId> ids = new ArrayList<>();
            List<AutofillValue> values = new ArrayList<>();
            for (int i = 0; i < set.getFieldIds().size(); i++) {
                AutofillValue value = (AutofillValue) set.getFieldValues().get(i);
                if (value == null) continue;
                AutofillId id = (AutofillId) set.getFieldIds().get(i);
                ids.add(id);
                values.add(value);
                mNow.put(id, value);
                mFilled.put(id, value);
            }
            if (set.getId() != null) mUsed.add(set.getId());
            Main.step(mKeeper.flattenToShortString() + " fills " + ids.size() + " fields");
            tell(c -> c.autofill(number, ids, values, false));
        }

        /** The app with the passwords wants to see the person first. */
        private void unlock(IntentSender by, int which) {
            Intent more = new Intent();
            more.putExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE, mContexts.get(mContexts.size() - 1).getStructure());
            if (mState != null) more.putExtra(AutofillManager.EXTRA_CLIENT_STATE, mState);
            tell(c -> c.authenticate(number, which, by, more, false));
        }

        void unlocked(Bundle data, int which) {
            Object result = data == null ? null : data.getParcelable(AutofillManager.EXTRA_AUTHENTICATION_RESULT);
            Main.step(mKeeper.flattenToShortString() + " was opened: " + (result == null ? "nothing" : result.getClass().getSimpleName()));
            if (data != null && data.getBundle(AutofillManager.EXTRA_CLIENT_STATE) != null) mState = data.getBundle(AutofillManager.EXTRA_CLIENT_STATE);
            if (result instanceof FillResponse response && which >> 16 < mAnswers.size()) {
                mAnswers.set(which >> 16, response);
                watch();
                if (known(mField)) show();
            } else if (result instanceof Dataset set) {
                fill(set);
            }
        }

        // ------------------------------------------------------------ keeping
        private String label() {
            Installed app = Installed.get(mKeeper.getPackageName());
            return String.valueOf(app.app.loadLabel(ActivityThread.currentApplication().getPackageManager()));
        }

        /** Whether the person has written something that the other app does not know. */
        private boolean isNew(SaveInfo save) {
            boolean changed = false;
            for (AutofillId id : fields(save)) {
                AutofillValue value = mNow.get(id);
                boolean empty = value == null || value.isEmpty(), needed = save.getRequiredIds() != null && Arrays.asList(save.getRequiredIds()).contains(id);
                if (empty && needed) return false;
                if (!empty && !value.equals(mFilled.get(id)) && !value.equals(mFirst.get(id))) changed = true;
            }
            if (!changed) return false;
            for (FillResponse one : mAnswers) if (one.getDatasets() != null) for (Dataset set : (List<Dataset>) one.getDatasets()) {
                boolean same = true;
                for (AutofillId id : fields(save)) {
                    int at = set.getFieldIds().indexOf(id);
                    same &= at >= 0 && Objects.equals(set.getFieldValues().get(at), mNow.get(id));
                }
                if (same) return false;
            }
            return true;
        }

        /** The person is done with the screen. */
        void commit() {
            SaveInfo save = save();
            if (mSaves || mEnded) return;
            hide();
            if (save == null || mContexts.isEmpty() || !isNew(save)) {
                end();
                return;
            }
            mSaves = true;
            question(save, 20);
        }

        /** (The screen with the fields closes just now, and the next one is not there yet.) */
        private void question(SaveInfo save, int tries) {
            Main.handler().postDelayed(() -> {
                Activity front = Activities.front();
                if (front == null || front.isFinishing() || front.getWindow().peekDecorView() == null || !front.hasWindowFocus() && tries > 1) {
                    if (tries > 1 && !mEnded) question(save, tries - 1);
                    else end();
                    return;
                }
                boolean hebrew = Installer.hebrew(), password = (save.getType() & SaveInfo.SAVE_DATA_TYPE_PASSWORD) != 0;
                String words = hebrew ? (password ? "לשמור את הסיסמה ב\u2068" : "לשמור את הפרטים ב\u2068") + label() + "\u2069?"
                        : (password ? "Save the password in " : "Save these details in ") + label() + "?";
                if (save.getDescription() != null) words += "\n\n" + save.getDescription();
                Installer.dialog(front).setMessage(words)
                        .setPositiveButton(hebrew ? "שמירה" : "Save", (dialog, button) -> keep(front))
                        .setNegativeButton(hebrew ? "לא" : "No", null)
                        .setOnDismissListener(dialog -> end()).show();
            }, 250);
        }

        private void keep(Activity front) {
            AutofillId[] ids = mNow.keySet().toArray(new AutofillId[0]);
            for (FillContext one : mContexts) {
                one.getStructure().sanitizeForParceling(false, null);
                AssistStructure.ViewNode[] nodes = one.findViewNodesByAutofillIds(ids);
                for (int i = 0; i < ids.length; i++) if (nodes[i] != null) nodes[i].updateAutofillValue(mNow.get(ids[i]));
            }
            SaveRequest question = new SaveRequest(new ArrayList<>(mContexts), mState, mUsed);
            Door.fill(mKeeper.getPackageName(), SAVE, in -> {
                in.writeTypedObject(mKeeper, 0);
                in.writeTypedObject(question, 0);
                in.writeStrongBinder(new ISaveCallback.Stub() {
                    @Override public void onSuccess(IntentSender next) {
                        Main.step(mKeeper.flattenToShortString() + " keeps what was written" + (next == null ? "" : ", and asks more"));
                        if (next != null) Main.post(() -> {
                            try {
                                front.startIntentSender(next, null, 0, 0, 0);
                            } catch (Exception e) {  // (IntentSender.SendIntentException, which the stubs do not name)
                                System.err.println("engine: the question of " + mKeeper.flattenToShortString() + " is not there any more");
                            }
                        });
                    }

                    @Override public void onFailure(CharSequence message) {
                        System.err.println("engine: " + mKeeper.flattenToShortString() + " keeps nothing: " + message);
                        if (message != null) Main.post(() -> Toast.makeText(ActivityThread.currentApplication(), message, Toast.LENGTH_LONG).show());
                    }
                });
            });
        }

        void end() {
            hide();
            mEnded = true;
            mSessions.remove(number, this);
        }
    }

    private interface Telling {
        void to(IAutoFillManagerClient client) throws Exception;
    }

    /** The app says where the list belongs, and here it is put there.  (The keys stay with the field.) */
    private static final class Presenter extends IAutofillWindowPresenter.Stub {
        private final View mLook;
        private final WindowManager mWindows = (WindowManager) ActivityThread.currentApplication().getSystemService(WindowManager.class);
        private boolean mThere, mAway;

        Presenter(View look) {
            mLook = look;
        }

        @Override public void show(WindowManager.LayoutParams p, Rect from, boolean fits, int direction) {
            Main.post(() -> {
                if (mAway) return;
                p.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
                p.format = android.graphics.PixelFormat.TRANSLUCENT;
                mLook.setLayoutDirection(direction);
                if (mThere) mWindows.updateViewLayout(mLook, p);
                else mWindows.addView(mLook, p);
                mThere = true;
            });
        }

        @Override public void hide(Rect from) {
            Main.post(this::away);
        }

        void away() {
            mAway = true;
            if (mThere) mWindows.removeViewImmediate(mLook);
            mThere = false;
        }
    }

    // ---------------------------------------------------------------- the app that keeps the passwords
    private static Keeper sKeeper;  // on the main thread

    /** Another app asks (Door.java), and `app` is truly the one that does. */
    static int asked(String app, int what, Parcel in) {
        ComponentName name = (ComponentName) in.readTypedObject(ComponentName.CREATOR);
        if (!name.equals(chosen()) || !name.getPackageName().equals(own())) throw new SecurityException(name + " is not what the person chose for passwords");
        if (what == FILL) {
            FillRequest question = (FillRequest) in.readTypedObject(FillRequest.CREATOR);
            IFillCallback answer = IFillCallback.Stub.asInterface(in.readStrongBinder());
            check(app, question.getFillContexts());
            keeper(name, keeper -> keeper.onFillRequest(question, answer));
        } else if (what == SAVE) {
            SaveRequest question = (SaveRequest) in.readTypedObject(SaveRequest.CREATOR);
            ISaveCallback answer = ISaveCallback.Stub.asInterface(in.readStrongBinder());
            check(app, question.getFillContexts());
            keeper(name, keeper -> keeper.onSaveRequest(question, answer));
        }
        return 0;
    }

    /** An app gets the passwords for the screen that it names.  So nobody may name that of another app. */
    private static void check(String app, List<FillContext> contexts) {
        for (FillContext one : contexts) {
            ComponentName screen = one.getStructure().getActivityComponent();
            if (screen == null || !app.equals(screen.getPackageName())) throw new SecurityException(app + " asks for the passwords of " + screen);
        }
    }

    private interface Question {
        void to(IAutoFillService keeper) throws Exception;
    }

    private static void keeper(ComponentName name, Question question) {
        Activities.given();
        Main.post(() -> {
            if (sKeeper == null || !sKeeper.name.equals(name)) {
                if (sKeeper != null) sKeeper.end();
                sKeeper = new Keeper(name);
                sKeeper.begin();
            }
            sKeeper.ask(question);
        });
    }

    /** Binds the AutofillService of this app, as the system does, and lets go of it a while after the last question. */
    private static final class Keeper extends IServiceConnection.Stub {
        private static final int REST = 60_000;
        final ComponentName name;
        private final List<Question> mLater = new ArrayList<>();
        private final Runnable mEnd = this::end;
        private IAutoFillService mService;

        Keeper(ComponentName name) {
            this.name = name;
        }

        void begin() {
            try {
                Workers.sThis.bindFrom(new Intent(SERVICE).setComponent(name), null, this, Context.BIND_AUTO_CREATE);
            } catch (Exception e) {
                System.err.println("engine: " + name + " does not begin: " + e);
            }
        }

        @Override public void connected(ComponentName which, IBinder service, android.app.IBinderSession session, boolean dead) {
            Main.post(() -> {
                if (dead || service == null || mService != null) return;
                mService = IAutoFillService.Stub.asInterface(service);
                say(keeper -> keeper.onConnectedStateChanged(true));
                for (Question one : mLater) say(one);
                mLater.clear();
            });
        }

        void ask(Question question) {
            Main.handler().removeCallbacks(mEnd);
            Main.handler().postDelayed(mEnd, REST);
            if (mService == null) mLater.add(question);
            else say(question);
        }

        private void say(Question question) {
            try {
                question.to(mService);
            } catch (Exception e) {
                System.err.println("engine: " + name + " does not hear a question: " + e);
            }
        }

        void end() {
            Main.handler().removeCallbacks(mEnd);
            if (sKeeper == this) sKeeper = null;
            if (mService != null) say(keeper -> keeper.onConnectedStateChanged(false));
            try {
                Workers.sThis.unbindService(this);
            } catch (Exception e) {
                System.err.println("engine: " + name + " does not end: " + e);
            }
        }
    }
}
