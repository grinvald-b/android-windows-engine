// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Phone;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** People in a file, as every phone and mail program writes them: vCard 2.1, 3.0 and 4.0 are read, 3.0 is written. */
final class Cards {
    static String write(List<People.Person> people) {
        StringBuilder out = new StringBuilder();
        for (People.Person person : people) {
            String name = clean(person.name);
            out.append("BEGIN:VCARD\r\nVERSION:3.0\r\nN:").append(name).append(";;;;\r\nFN:").append(name).append("\r\n");
            for (People.Way way : person.phones) {
                out.append("TEL;TYPE=").append(way.type == Phone.TYPE_HOME ? "HOME" : way.type == Phone.TYPE_WORK ? "WORK" : "CELL")
                        .append(':').append(clean(way.value)).append("\r\n");
            }
            for (People.Way way : person.mails) {
                out.append("EMAIL;TYPE=").append(way.type == Email.TYPE_WORK ? "WORK" : "HOME").append(':').append(clean(way.value)).append("\r\n");
            }
            if (!person.note.isEmpty()) out.append("NOTE:").append(clean(person.note)).append("\r\n");
            out.append("END:VCARD\r\n");
        }
        return out.toString();
    }

    private static String clean(String words) {
        return words.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r", "").replace("\n", "\\n");
    }

    static List<People.Person> read(byte[] file) {
        // (Each byte is one letter until the line says what its letters are.)
        String all = new String(file, StandardCharsets.ISO_8859_1);
        if (all.startsWith("\u00EF\u00BB\u00BF")) all = all.substring(3);
        List<People.Person> people = new ArrayList<>();
        People.Person person = null;
        String parts = "";
        for (String line : lines(all)) {
            int colon = colon(line);
            if (colon < 0) continue;
            String[] head = line.substring(0, colon).split(";");
            String what = head[0].substring(head[0].indexOf('.') + 1).trim().toUpperCase(Locale.ROOT);  // ("item1.TEL")
            String how = line.substring(0, colon).toUpperCase(Locale.ROOT), value = line.substring(colon + 1);
            if (what.equals("BEGIN") && value.trim().equalsIgnoreCase("VCARD")) {
                person = new People.Person();
                parts = "";
                continue;
            }
            if (person == null) continue;
            if (what.equals("END")) {
                if (person.name.isEmpty()) person.name = parts;
                if (!person.empty()) people.add(person);
                person = null;
                continue;
            }
            value = letters(value, how);
            switch (what) {
                case "FN": person.name = plain(value).trim(); break;
                case "N": parts = name(value); break;
                case "NOTE": person.note = plain(value).trim(); break;
                case "TEL": {
                    String number = plain(value).trim();
                    if (number.regionMatches(true, 0, "tel:", 0, 4)) number = number.substring(4);
                    int type = how.contains("FAX") ? Phone.TYPE_FAX_WORK : how.contains("CELL") ? Phone.TYPE_MOBILE : how.contains("WORK") ? Phone.TYPE_WORK
                            : how.contains("HOME") ? Phone.TYPE_HOME : Phone.TYPE_MOBILE;
                    if (!number.isEmpty()) person.phones.add(new People.Way(number, type, null));
                    break;
                }
                case "EMAIL": {
                    String mail = plain(value).trim();
                    if (!mail.isEmpty()) person.mails.add(new People.Way(mail, how.contains("WORK") ? Email.TYPE_WORK : Email.TYPE_HOME, null));
                    break;
                }
                default: break;
            }
        }
        return people;
    }

    /** Lines that were cut to be short are whole again. */
    private static List<String> lines(String all) {
        List<String> lines = new ArrayList<>();
        boolean goesOn = false;
        for (String line : all.split("\r\n|\n|\r")) {
            int last = lines.size() - 1;
            if (goesOn) {
                String before = lines.get(last);
                lines.set(last, before.substring(0, before.length() - 1) + line);
            } else if (last >= 0 && !line.isEmpty() && (line.charAt(0) == ' ' || line.charAt(0) == '\t')) {
                lines.set(last, lines.get(last) + line.substring(1));
            } else {
                lines.add(line);
            }
            String now = lines.get(lines.size() - 1);
            int colon = colon(now);
            goesOn = now.endsWith("=") && colon > 0 && now.substring(0, colon).toUpperCase(Locale.ROOT).contains("QUOTED-PRINTABLE");
        }
        return lines;
    }

    /** Where the value begins: a colon in quotes is part of what comes before it. */
    private static int colon(String line) {
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') quoted = !quoted;
            if (c == ':' && !quoted) return i;
        }
        return -1;
    }

    private static String letters(String value, String how) {
        byte[] bytes = value.getBytes(StandardCharsets.ISO_8859_1);
        if (how.contains("QUOTED-PRINTABLE")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int i = 0; i < bytes.length; i++) {
                int high = bytes[i] == '=' && i + 2 < bytes.length ? Character.digit(bytes[i + 1], 16) : -1;
                int low = high < 0 ? -1 : Character.digit(bytes[i + 2], 16);
                if (low < 0) {
                    out.write(bytes[i]);
                } else {
                    out.write(high * 16 + low);
                    i += 2;
                }
            }
            bytes = out.toByteArray();
        }
        Charset letters = StandardCharsets.UTF_8;
        java.util.regex.Matcher named = java.util.regex.Pattern.compile("CHARSET=\"?([A-Z0-9_:-]+)").matcher(how);
        if (named.find()) try {
            letters = Charset.forName(named.group(1));
        } catch (IllegalArgumentException e) {
            android.util.Log.w("Contacts", "unknown letters: " + named.group(1));
        }
        return new String(bytes, letters);
    }

    private static String plain(String value) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(++i);
                out.append(next == 'n' || next == 'N' ? '\n' : next);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** "Family;Given;Middle;Before;After", in the order in which it is said. */
    private static String name(String value) {
        String[] parts = value.split("(?<!\\\\);", -1);
        StringBuilder out = new StringBuilder();
        for (int at : new int[] {3, 1, 2, 0, 4}) if (at < parts.length && !parts[at].isBlank()) out.append(' ').append(plain(parts[at]).trim());
        return out.toString().trim();
    }

    private Cards() {}
}
