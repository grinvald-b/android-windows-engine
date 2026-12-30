// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Intents.Insert;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Writes a new one, or changes one.  Another app may begin it with a name, a phone or an email. */
public final class PersonEditActivity extends Activity {
    /** The fields of all phones, or of all emails. */
    private final class Ways {
        final int hint, input, type;
        final LinearLayout all = Ui.column(PersonEditActivity.this);
        final List<EditText> fields = new ArrayList<>();
        final List<People.Way> old = new ArrayList<>();

        Ways(int hint, int input, int type) {
            this.hint = hint;
            this.input = input;
            this.type = type;
        }

        EditText add(People.Way way) {
            EditText field = ContactsActivity.field(PersonEditActivity.this, hint, way.value, input);
            field.setTextDirection(View.TEXT_DIRECTION_LTR);
            fields.add(field);
            old.add(way);
            all.addView(field, Ui.margin(Ui.wide(), PersonEditActivity.this, 0, 0, 0, 10));
            return field;
        }

        void to(List<People.Way> list) {
            list.clear();
            for (int i = 0; i < fields.size(); i++) {
                String value = fields.get(i).getText().toString().trim();
                if (!value.isEmpty()) list.add(new People.Way(value, old.get(i).type, old.get(i).label));
            }
        }
    }

    private People.Person mPerson;
    private EditText mName, mNote;
    private Ways mPhones, mMails;
    private TextView mSave;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        boolean old = intent.getData() != null && !Intent.ACTION_INSERT.equals(intent.getAction()) && !Intent.ACTION_INSERT_OR_EDIT.equals(intent.getAction());
        LinearLayout body = Ui.page(this, getText(old ? R.string.edit_person : R.string.new_person));
        if (!old) {
            People.Person person = new People.Person();
            person.name = said(intent, Insert.NAME);
            person.note = said(intent, Insert.NOTES);
            for (String one : new String[] {Insert.PHONE, Insert.SECONDARY_PHONE, Insert.TERTIARY_PHONE}) {
                if (!said(intent, one).isEmpty()) person.phones.add(new People.Way(said(intent, one), Phone.TYPE_MOBILE, null));
            }
            for (String one : new String[] {Insert.EMAIL, Insert.SECONDARY_EMAIL, Insert.TERTIARY_EMAIL}) {
                if (!said(intent, one).isEmpty()) person.mails.add(new People.Way(said(intent, one), Email.TYPE_HOME, null));
            }
            show(body, person);
            return;
        }
        Uri uri = intent.getData();
        new Thread(() -> {
            People.Person found = null;
            try {
                found = People.read(getContentResolver(), uri);
            } catch (RuntimeException e) {
                android.util.Log.e("Contacts", "cannot read " + uri, e);
            }
            People.Person person = found;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (person != null) show(body, person);
                else body.addView(Ui.text(this, getText(R.string.person_gone), 16, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 8, 30, 8, 0));
            });
        }, "person").start();
    }

    private static String said(Intent intent, String what) {
        CharSequence words = intent.getCharSequenceExtra(what);
        return words == null ? "" : words.toString().trim();
    }

    private void show(LinearLayout body, People.Person person) {
        mPerson = person;
        int words = InputType.TYPE_CLASS_TEXT;
        mName = ContactsActivity.field(this, R.string.person_name, person.name, words | InputType.TYPE_TEXT_VARIATION_PERSON_NAME | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        mNote = ContactsActivity.field(this, R.string.person_note, person.note, words | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        mPhones = new Ways(R.string.person_phone, InputType.TYPE_CLASS_PHONE, Phone.TYPE_MOBILE);
        mMails = new Ways(R.string.person_mail, words | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, Email.TYPE_HOME);
        for (People.Way way : person.phones) mPhones.add(way);
        for (People.Way way : person.mails) mMails.add(way);
        if (person.phones.isEmpty()) mPhones.add(new People.Way("", mPhones.type, null));
        if (person.mails.isEmpty()) mMails.add(new People.Way("", mMails.type, null));
        body.addView(mName, Ui.margin(Ui.wide(), this, 0, 8, 0, 10));
        body.addView(mPhones.all, Ui.wide());
        body.addView(more(R.string.one_more_phone, mPhones));
        body.addView(mMails.all, Ui.wide());
        body.addView(more(R.string.one_more_mail, mMails));
        body.addView(mNote, Ui.margin(Ui.wide(), this, 0, 0, 0, 18));
        mSave = Ui.button(this, R.string.save, true, v -> save());
        body.addView(mSave, Ui.wide());
        if (person.name.isEmpty()) mName.requestFocus();
    }

    private View more(int words, Ways ways) {
        TextView t = Ui.text(this, getText(words), 14, Tones.of(this, R.color.accent));
        t.setTypeface(Ui.MEDIUM);
        Ui.pad(t, 16, 2, 16, 14);
        t.setFocusable(true);
        t.setOnClickListener(v -> ways.add(new People.Way("", ways.type, null)).requestFocus());
        return t;
    }

    private void save() {
        mPerson.name = mName.getText().toString().trim();
        mPerson.note = mNote.getText().toString().trim();
        mPhones.to(mPerson.phones);
        mMails.to(mPerson.mails);
        if (mPerson.empty()) {
            Ui.message(this, getText(R.string.write_something));
            return;
        }
        mSave.setEnabled(false);  // (once)
        new Thread(() -> {
            try {
                Uri uri = People.save(getContentResolver(), mPerson);
                runOnUiThread(() -> {
                    setResult(RESULT_OK, new Intent().setData(uri));
                    finish();
                });
            } catch (Exception e) {
                android.util.Log.e("Contacts", "not saved", e);
                runOnUiThread(() -> {
                    mSave.setEnabled(true);
                    Ui.message(this, getString(R.string.not_done, String.valueOf(e.getMessage())));
                });
            }
        }, "save person").start();
    }
}
