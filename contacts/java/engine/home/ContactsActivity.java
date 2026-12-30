// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Contacts;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The people of the phone: to look for, to add, to bring from a file and to keep in one.  Other apps let the person choose one here. */
public final class ContactsActivity extends Activity {
    private static final int BRING = 1, KEEP = 2, MOST = 32 << 20;
    private static final int[] COLORS = {0xFF5B6CF0, 0xFF12A594, 0xFFE0527A, 0xFFE07B39, 0xFF8E57D9, 0xFF2F8FD8};

    private interface Job {
        void run() throws Exception;
    }

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mWork = Executors.newSingleThreadExecutor();
    private final Rows mRows = new Rows();
    private final ContentObserver mChanges = new ContentObserver(mMain) {
        @Override public void onChange(boolean self) {
            read();
        }
    };
    private List<People.Line> mShown = new ArrayList<>();
    private String mWords = "", mKind = Contacts.CONTENT_ITEM_TYPE;
    private boolean mChooses;
    private int mReads;
    private TextView mEmpty;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String action = getIntent().getAction();
        mChooses = Intent.ACTION_PICK.equals(action) || Intent.ACTION_GET_CONTENT.equals(action);
        if (mChooses) mKind = kind(getIntent().resolveType(this));

        LinearLayout all = Ui.column(this), bar = Ui.bar(this, getText(mChooses ? R.string.choose_person : R.string.contacts));
        all.setBackgroundColor(Tones.of(this, R.color.bg));
        bar.addView(sign(this, R.drawable.plus, R.string.new_person, v -> startActivity(new Intent(this, PersonEditActivity.class))));
        if (!mChooses) bar.addView(sign(this, R.drawable.more, R.string.more, this::more));
        all.addView(bar);

        EditText find = field(this, R.string.find_person, "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        find.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        find.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override public void afterTextChanged(Editable s) {
                mWords = s.toString().trim();
                read();
            }
        });
        all.addView(find, Ui.margin(Ui.wide(), this, 16, 2, 16, 8));

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setClipToPadding(false);
        list.setItemsCanFocus(true);  // (for the keys of a computer)
        list.setAdapter(mRows);
        Ui.pad(list, 12, 0, 12, 16);
        mEmpty = Ui.text(this, "", 16, Tones.of(this, R.color.soft));
        mEmpty.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        Ui.pad(mEmpty, 30, 60, 30, 0);
        FrameLayout middle = new FrameLayout(this);
        middle.addView(list);
        middle.addView(mEmpty);
        all.addView(middle, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Ui.insets(all);
        setContentView(all);
        list.requestFocus();
        getContentResolver().registerContentObserver(ContactsContract.AUTHORITY_URI, true, mChanges);
        read();
        if (Intent.ACTION_VIEW.equals(action) && getIntent().getData() != null && state == null) bring(getIntent().getData());
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        getContentResolver().unregisterContentObserver(mChanges);
        mWork.shutdown();  // (what has begun is done to its end)
    }

    /** What another app wants of them. */
    private static String kind(String type) {
        if (type == null) return Contacts.CONTENT_ITEM_TYPE;
        return type.equals(Phone.CONTENT_TYPE) || type.equals(Phone.CONTENT_ITEM_TYPE) ? Phone.CONTENT_ITEM_TYPE
                : type.equals(Email.CONTENT_TYPE) || type.equals(Email.CONTENT_ITEM_TYPE) ? Email.CONTENT_ITEM_TYPE : Contacts.CONTENT_ITEM_TYPE;
    }

    // ---------------------------------------------------------------- pieces that the three screens share
    static ImageView sign(Activity a, int icon, int words, View.OnClickListener click) {
        ImageView v = new ImageView(a);
        v.setImageResource(icon);
        v.setImageTintList(ColorStateList.valueOf(Tones.of(a, R.color.text)));
        v.setContentDescription(a.getText(words));
        v.setTooltipText(a.getText(words));
        v.setBackground(Ui.touch(a, Color.TRANSPARENT, 22));
        int inside = Ui.dp(a, 10);
        v.setPadding(inside, inside, inside, inside);
        v.setFocusable(true);
        v.setOnClickListener(click);
        v.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a, 44), Ui.dp(a, 44)));
        return v;
    }

    static EditText field(Context c, int hint, String text, int type) {
        EditText field = new EditText(c);
        field.setInputType(type);
        field.setHint(hint);
        field.setText(text);
        field.setTextSize(16);
        field.setTextColor(Tones.of(c, R.color.text));
        field.setHintTextColor(Tones.of(c, R.color.soft));
        field.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        field.setBackground(Ui.round(c, Tones.of(c, R.color.card), 14));
        field.setMinHeight(Ui.dp(c, 48));
        Ui.pad(field, 16, 8, 16, 8);
        return field;
    }

    /** The first letter of a name in a circle, whose colour is always the same for that name. */
    static TextView face(Context c, String name, float size) {
        TextView v = new TextView(c);
        v.setText(name == null || name.isEmpty() ? "?" : new String(Character.toChars(Character.toUpperCase(name.codePointAt(0)))));
        v.setTextColor(Color.WHITE);
        v.setTextSize(size * 0.42f);
        v.setTypeface(Ui.MEDIUM);
        v.setGravity(Gravity.CENTER);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        v.setBackground(Ui.round(c, COLORS[Math.floorMod(String.valueOf(name).hashCode(), COLORS.length)], size / 2));
        v.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(c, size), Ui.dp(c, size)));
        return v;
    }

    /** Numbers go from left to right in every language. */
    static String number(String number) {
        return number == null ? "" : "\u2066" + number + "\u2069";
    }

    // ---------------------------------------------------------------- the list
    private void read() {
        if (mWork.isShutdown()) return;
        int turn = ++mReads;
        String words = mWords;
        work(() -> {
            if (turn != mReads) return;  // (more was typed meanwhile)
            List<People.Line> found = People.list(getContentResolver(), words, mKind);
            mMain.post(() -> {
                if (turn != mReads || isDestroyed()) return;
                mShown = found;
                mRows.notifyDataSetChanged();
                mEmpty.setText(words.isEmpty() ? R.string.no_people : R.string.nobody_found);
                mEmpty.setVisibility(found.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    /** Away from the screen; what goes wrong is told. */
    private void work(Job job) {
        mWork.execute(() -> {
            try {
                job.run();
            } catch (Exception e) {
                android.util.Log.e("Contacts", "not done", e);
                mMain.post(() -> Ui.message(this, getString(R.string.not_done, String.valueOf(e.getMessage()))));
            }
        });
    }

    private void chosen(People.Line line) {
        if (mChooses) {
            setResult(RESULT_OK, new Intent().setData(line.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            finish();
        } else {
            startActivity(new Intent(this, PersonActivity.class).setData(line.uri));
        }
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() {
            return mShown.size();
        }

        @Override public Object getItem(int at) {
            return mShown.get(at);
        }

        @Override public long getItemId(int at) {
            return at;
        }

        @Override public View getView(int at, View old, ViewGroup parent) {
            People.Line line = mShown.get(at);
            Context c = ContactsActivity.this;
            String name = line.name == null ? getString(R.string.no_name) : line.name;
            boolean itself = line.more == null || line.more.equals(name);
            return Ui.item(c, face(c, line.name, 42), name, itself ? null : number(line.more), null, v -> chosen(line));
        }
    }

    // ---------------------------------------------------------------- files
    private void more(View from) {
        PopupMenu menu = new PopupMenu(this, from);
        menu.getMenu().add(0, BRING, 0, R.string.bring_people);
        menu.getMenu().add(0, KEEP, 1, R.string.keep_people);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == BRING) {
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                        .putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"text/x-vcard", "text/vcard"}), BRING);
            } else {
                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/x-vcard")
                        .putExtra(Intent.EXTRA_TITLE, "contacts.vcf"), KEEP);
            }
            return true;
        });
        menu.show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if (request == BRING) bring(data.getData());
        if (request == KEEP) keep(data.getData());
    }

    private void bring(Uri file) {
        work(() -> {
            byte[] text;
            try (InputStream in = getContentResolver().openInputStream(file)) {
                text = in.readNBytes(MOST);
            }
            List<People.Person> people = Cards.read(text);
            mMain.post(() -> {
                if (isDestroyed()) return;
                if (people.isEmpty()) {
                    Ui.message(this, getText(R.string.no_cards));
                    return;
                }
                Ui.dialog(this).setMessage(getString(R.string.bring_sure, people.size())).setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.save, (d, which) -> work(() -> {
                            People.add(getContentResolver(), people);
                            mMain.post(() -> Ui.message(this, getString(R.string.brought, people.size())));
                        })).show();
            });
        });
    }

    private void keep(Uri file) {
        work(() -> {
            List<People.Person> people = People.read(getContentResolver());
            try (OutputStream out = getContentResolver().openOutputStream(file, "wt")) {
                out.write(Cards.write(people).getBytes(StandardCharsets.UTF_8));
            }
            mMain.post(() -> Ui.message(this, getString(R.string.kept_people, people.size())));
        });
    }
}
