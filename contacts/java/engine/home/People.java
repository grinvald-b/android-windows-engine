// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Note;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.CommonDataKinds.StructuredName;
import android.provider.ContactsContract.Contacts;
import android.provider.ContactsContract.Data;
import android.provider.ContactsContract.RawContacts;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The people of the phone.  Android's own keeper has them, so every app that is allowed sees the same ones.  Never on the main thread. */
final class People {
    /** A phone or an email: Android numbers what it is (at home, at work), or has words of the person for it. */
    static final class Way {
        String value;
        int type;
        String label;

        Way(String value, int type, String label) {
            this.value = value;
            this.type = type;
            this.label = label;
        }
    }

    static final class Person {
        long id, raw;
        Uri uri;
        String name = "", note = "";
        final List<Way> phones = new ArrayList<>(), mails = new ArrayList<>();

        boolean empty() {
            return name.isEmpty() && phones.isEmpty() && mails.isEmpty();
        }
    }

    /** One line of the list. */
    static final class Line {
        String name, more;
        Uri uri;
    }

    private static final int TOGETHER = 40;  // people in one transaction

    /** All of them, or those whose name or number begins so.  `kind`: whole people, or each phone or each email of theirs. */
    static List<Line> list(ContentResolver all, String words, String kind) {
        List<Line> found = new ArrayList<>();
        if (!Contacts.CONTENT_ITEM_TYPE.equals(kind)) {
            boolean mail = Email.CONTENT_ITEM_TYPE.equals(kind);
            Uri top = mail ? Email.CONTENT_URI : Phone.CONTENT_URI, from = mail ? Email.CONTENT_FILTER_URI : Phone.CONTENT_FILTER_URI;
            try (Cursor c = all.query(words.isEmpty() ? top : Uri.withAppendedPath(from, Uri.encode(words)),
                    new String[] {Data._ID, Data.DISPLAY_NAME_PRIMARY, Data.DATA1}, null, null, Data.SORT_KEY_PRIMARY)) {
                while (c != null && c.moveToNext()) {
                    Line line = new Line();
                    line.uri = ContentUris.withAppendedId(top, c.getLong(0));
                    line.name = c.getString(1);
                    line.more = c.getString(2);
                    found.add(line);
                }
            }
            return found;
        }
        Map<Long, String> phones = new HashMap<>();
        try (Cursor c = all.query(Phone.CONTENT_URI, new String[] {Phone.CONTACT_ID, Phone.NUMBER}, null, null, Phone._ID)) {
            while (c != null && c.moveToNext()) phones.putIfAbsent(c.getLong(0), c.getString(1));
        }
        try (Cursor c = all.query(words.isEmpty() ? Contacts.CONTENT_URI : Uri.withAppendedPath(Contacts.CONTENT_FILTER_URI, Uri.encode(words)),
                new String[] {Contacts._ID, Contacts.LOOKUP_KEY, Contacts.DISPLAY_NAME_PRIMARY}, null, null, Contacts.SORT_KEY_PRIMARY)) {
            while (c != null && c.moveToNext()) {
                Line line = new Line();
                line.uri = Contacts.getLookupUri(c.getLong(0), c.getString(1));
                line.name = c.getString(2);
                line.more = phones.get(c.getLong(0));
                found.add(line);
            }
        }
        return found;
    }

    /** One of them with all that is shown here, or null if there is no such person now. */
    static Person read(ContentResolver all, Uri uri) {
        Person person = new Person();
        try (Cursor c = all.query(uri, new String[] {Contacts._ID, Contacts.LOOKUP_KEY}, null, null, null)) {
            if (c == null || !c.moveToFirst()) return null;
            person.id = c.getLong(0);
            person.uri = Contacts.getLookupUri(person.id, c.getString(1));
        }
        try (Cursor c = all.query(Data.CONTENT_URI, new String[] {Data.RAW_CONTACT_ID, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3},
                Data.CONTACT_ID + "=?", new String[] {Long.toString(person.id)}, Data._ID)) {
            while (c != null && c.moveToNext()) add(person, c, 0);
        }
        return person;
    }

    /** All of them, each whole. */
    static List<Person> read(ContentResolver all) {
        Map<Long, Person> found = new java.util.LinkedHashMap<>();
        try (Cursor c = all.query(Data.CONTENT_URI, new String[] {Data.CONTACT_ID, Data.RAW_CONTACT_ID, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3},
                null, null, Data.SORT_KEY_PRIMARY + "," + Data._ID)) {
            while (c != null && c.moveToNext()) add(found.computeIfAbsent(c.getLong(0), id -> new Person()), c, 1);
        }
        found.values().removeIf(Person::empty);
        return new ArrayList<>(found.values());
    }

    private static void add(Person person, Cursor c, int from) {
        if (person.raw == 0) person.raw = c.getLong(from);
        String kind = c.getString(from + 1), value = c.getString(from + 2);
        if (value == null || value.isEmpty()) return;
        if (kind.equals(StructuredName.CONTENT_ITEM_TYPE) && person.name.isEmpty()) person.name = value;
        if (kind.equals(Note.CONTENT_ITEM_TYPE) && person.note.isEmpty()) person.note = value;
        if (kind.equals(Phone.CONTENT_ITEM_TYPE)) person.phones.add(new Way(value, c.getInt(from + 3), c.getString(from + 4)));
        if (kind.equals(Email.CONTENT_ITEM_TYPE)) person.mails.add(new Way(value, c.getInt(from + 3), c.getString(from + 4)));
    }

    /** Keeps a new person, or one that read() gave and that was changed.  Its address. */
    static Uri save(ContentResolver all, Person person) throws Exception {
        ArrayList<ContentProviderOperation> work = new ArrayList<>();
        if (person.raw != 0) {
            // Only what is shown is written again; a picture, an address or what an app put there stays.
            work.add(ContentProviderOperation.newDelete(Data.CONTENT_URI).withSelection(Data.CONTACT_ID + "=? AND " + Data.MIMETYPE + " IN (?,?,?,?)",
                    new String[] {Long.toString(person.id), StructuredName.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE,
                            Note.CONTENT_ITEM_TYPE}).build());
        }
        write(person, work);
        ContentProviderResult[] done = all.applyBatch(ContactsContract.AUTHORITY, work);
        Uri raw = person.raw != 0 ? ContentUris.withAppendedId(RawContacts.CONTENT_URI, person.raw) : done[0].uri;
        return RawContacts.getContactLookupUri(all, raw);
    }

    /** Many new ones at once. */
    static void add(ContentResolver all, List<Person> people) throws Exception {
        for (int from = 0; from < people.size(); from += TOGETHER) {
            ArrayList<ContentProviderOperation> work = new ArrayList<>();
            for (Person person : people.subList(from, Math.min(people.size(), from + TOGETHER))) write(person, work);
            all.applyBatch(ContactsContract.AUTHORITY, work);
        }
    }

    private static void write(Person person, List<ContentProviderOperation> work) {
        int at = work.size();
        // (No account: they are of this phone.)
        if (person.raw == 0) work.add(ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                .withValue(RawContacts.ACCOUNT_TYPE, null).withValue(RawContacts.ACCOUNT_NAME, null).build());
        if (!person.name.isEmpty()) work.add(row(person, at, StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, person.name).build());
        for (Way way : person.phones) work.add(way(row(person, at, Phone.CONTENT_ITEM_TYPE), way));
        for (Way way : person.mails) work.add(way(row(person, at, Email.CONTENT_ITEM_TYPE), way));
        if (!person.note.isEmpty()) work.add(row(person, at, Note.CONTENT_ITEM_TYPE).withValue(Note.NOTE, person.note).build());
    }

    private static ContentProviderOperation.Builder row(Person person, int at, String kind) {
        ContentProviderOperation.Builder row = ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.MIMETYPE, kind);
        return person.raw != 0 ? row.withValue(Data.RAW_CONTACT_ID, person.raw) : row.withValueBackReference(Data.RAW_CONTACT_ID, at);
    }

    private static ContentProviderOperation way(ContentProviderOperation.Builder row, Way way) {
        return row.withValue(Data.DATA1, way.value).withValue(Data.DATA2, way.type).withValue(Data.DATA3, way.label).build();
    }

    private People() {}
}
