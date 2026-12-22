// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.util.Log;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.stream.LongStream;

/**
 * Which behaviours of this Android version an app does not get, because it was
 * written for an older version, or because they are off for everybody.
 */
final class Compat {
    static long[] disabledFor(int targetSdk) {
        LongStream.Builder result = LongStream.builder();
        read(new File("/system/etc/compatconfig"), targetSdk, result);
        File[] modules = new File("/apex").listFiles();
        if (modules != null) {
            for (File module : modules) {
                if (module.getName().contains("@")) continue;  // the same again, with a version
                read(new File(module, "etc/compatconfig"), targetSdk, result);
            }
        }
        return result.build().sorted().distinct().toArray();
    }

    private static void read(File folder, int targetSdk, LongStream.Builder result) {
        File[] files = folder.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (!file.getName().endsWith(".xml")) continue;
            try (InputStream in = new FileInputStream(file)) {
                XmlPullParser xml = Xml.newPullParser();
                xml.setInput(in, null);
                for (int event; (event = xml.next()) != XmlPullParser.END_DOCUMENT;) {
                    if (event != XmlPullParser.START_TAG || !xml.getName().equals("compat-change")) continue;
                    int since = number(xml, "enableSinceTargetSdk", 0);
                    int after = number(xml, "enableAfterTargetSdk", -1);
                    if ("true".equals(xml.getAttributeValue(null, "disabled")) || targetSdk < since
                            || targetSdk <= after) {
                        result.add(Long.parseLong(xml.getAttributeValue(null, "id")));
                    }
                }
            } catch (java.io.IOException | org.xmlpull.v1.XmlPullParserException e) {
                Log.e("engine", "cannot read " + file, e);
            }
        }
    }

    private static int number(XmlPullParser xml, String name, int missing) {
        String value = xml.getAttributeValue(null, name);
        return value == null ? missing : Integer.parseInt(value);
    }

    private Compat() {}
}
