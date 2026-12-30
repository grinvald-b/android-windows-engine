// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** One of the people: to call, to write to, to send to somebody. */
public final class PersonActivity extends Activity {
    private LinearLayout mBody;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        mBody = Ui.page(this, "");
    }

    /** (Also when the person comes back from changing it.) */
    @Override protected void onResume() {
        super.onResume();
        Uri uri = getIntent().getData();
        new Thread(() -> {
            People.Person person = null;
            try {
                person = uri == null ? null : People.read(getContentResolver(), uri);
            } catch (RuntimeException e) {
                android.util.Log.e("Contacts", "cannot read " + uri, e);
            }
            People.Person found = person;
            runOnUiThread(() -> show(found));
        }, "person").start();
    }

    private void show(People.Person person) {
        if (isDestroyed()) return;
        mBody.removeAllViews();
        if (person == null) {
            mBody.addView(Ui.text(this, getText(R.string.person_gone), 16, Tones.of(this, R.color.soft)), Ui.margin(Ui.wide(), this, 8, 30, 8, 0));
            return;
        }
        String name = !person.name.isEmpty() ? person.name : !person.phones.isEmpty() ? ContactsActivity.number(person.phones.get(0).value) : getString(R.string.no_name);
        LinearLayout top = Ui.column(this);
        top.setGravity(Gravity.CENTER_HORIZONTAL);
        top.addView(ContactsActivity.face(this, person.name, 88));
        TextView title = Ui.title(this, name, 24);
        title.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        top.addView(title, Ui.margin(Ui.wide(), this, 0, 12, 0, 0));
        mBody.addView(top, Ui.margin(Ui.wide(), this, 0, 8, 0, 16));

        LinearLayout does = Ui.row(this);
        does.setGravity(Gravity.CENTER);
        does.addView(Ui.button(this, R.string.edit, true, v -> startActivity(new Intent(this, PersonEditActivity.class).setData(person.uri))), space());
        does.addView(Ui.button(this, R.string.share, false, v -> share(person)), space());
        does.addView(Ui.button(this, R.string.delete, false, v -> delete(person, name)), space());
        mBody.addView(does, Ui.margin(Ui.wide(), this, 0, 0, 0, 18));

        if (!person.phones.isEmpty()) {
            LinearLayout card = Ui.card(this);
            for (People.Way way : person.phones) {
                View write = Ui.button(this, R.string.message, false, v -> open(new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", way.value, null))));
                card.addView(Ui.item(this, null, ContactsActivity.number(way.value), Phone.getTypeLabel(getResources(), way.type, way.label), write,
                        v -> open(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", way.value, null)))));
            }
            mBody.addView(card, Ui.margin(Ui.wide(), this, 0, 0, 0, 12));
        }
        if (!person.mails.isEmpty()) {
            LinearLayout card = Ui.card(this);
            for (People.Way way : person.mails) {
                card.addView(Ui.item(this, null, ContactsActivity.number(way.value), Email.getTypeLabel(getResources(), way.type, way.label), null,
                        v -> open(new Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", way.value, null)))));
            }
            mBody.addView(card, Ui.margin(Ui.wide(), this, 0, 0, 0, 12));
        }
        if (!person.note.isEmpty()) {
            LinearLayout card = Ui.card(this);
            TextView note = Ui.text(this, person.note, 16, Tones.of(this, R.color.text));
            note.setTextIsSelectable(true);
            Ui.pad(note, 16, 14, 16, 14);
            card.addView(note);
            mBody.addView(card, Ui.wide());
        }
    }

    private LinearLayout.LayoutParams space() {
        return Ui.margin(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), this, 4, 0, 4, 0);
    }

    private void open(Intent intent) {
        try {
            startActivity(intent);
        } catch (android.content.ActivityNotFoundException e) {
            Ui.message(this, getText(R.string.no_app));
        }
    }

    private void share(People.Person person) {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, words(person)), null));
    }

    private static String words(People.Person person) {
        StringBuilder all = new StringBuilder(person.name);
        for (List<People.Way> ways : List.of(person.phones, person.mails)) for (People.Way way : ways) all.append(all.length() == 0 ? "" : "\n").append(way.value);
        return all.toString();
    }

    private void delete(People.Person person, String name) {
        Ui.dialog(this).setMessage(getString(R.string.delete_person, name)).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, (d, which) -> new Thread(() -> {
                    int gone = getContentResolver().delete(person.uri, null, null);
                    runOnUiThread(() -> {
                        if (gone > 0) finish(); else Ui.message(this, getText(R.string.person_gone));
                    });
                }, "delete person").start()).show();
    }
}
