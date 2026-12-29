// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.signin;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.TextView;

import androidx.security.crypto.EncryptedFile;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import com.google.crypto.tink.Aead;
import com.google.crypto.tink.KeyTemplates;
import com.google.crypto.tink.aead.AeadConfig;
import com.google.crypto.tink.integration.android.AndroidKeysetManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;

/**
 * Secrets as most apps keep them: with the libraries of Google that close them by a key of the phone.  "do=write" writes them,
 * "do=read" is a later start of the app.  The libraries go on without the key of the phone when it does not work, and only
 * say so in the log; so this asks them whether they have it.
 */
public class VaultActivity extends Activity {
    static final String SECRET = "a secret that no file may show";

    private interface Attempt { String run() throws Exception; }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        TextView said = new TextView(this);
        said.setFitsSystemWindows(true);
        setContentView(said);
        boolean write = "write".equals(getIntent().getStringExtra("do"));
        said.append(one("preferences", () -> preferences(write)));
        said.append(one("file", () -> file(write)));
        said.append(one("tink", () -> tink(write)));
        said.append(one("all", () -> "done"));
    }

    private String one(String name, Attempt what) {
        String line;
        try {
            line = name + " says " + what.run() + "\n";
        } catch (Throwable e) {
            line = name + " fails " + e.toString().replace('\n', ' ') + "\n";
        }
        try (FileOutputStream out = openFileOutput("vault.txt", MODE_APPEND)) {
            out.write(line.getBytes());
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        return line;
    }

    private MasterKey master() throws Exception {
        MasterKey key = new MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build();
        if (!key.isKeyStoreBacked()) throw new IllegalStateException("no key of the phone");
        return key;
    }

    private String preferences(boolean write) throws Exception {
        SharedPreferences all = EncryptedSharedPreferences.create(this, "vault", master(),
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
        if (write && !all.edit().clear().putString("secret", SECRET).putInt("number", 42).commit()) return "it did not write";
        return SECRET.equals(all.getString("secret", null)) && all.getInt("number", 0) == 42 && all.getAll().size() == 2 ? "good" : "other things: " + all.getAll();
    }

    private String file(boolean write) throws Exception {
        File place = new File(getFilesDir(), "vault.bin");
        if (write) Files.deleteIfExists(place.toPath());
        EncryptedFile file = new EncryptedFile.Builder(this, place, master(), EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB).build();
        byte[] text = SECRET.repeat(1000).getBytes();
        if (write) try (OutputStream out = file.openFileOutput()) { out.write(text); }
        try (InputStream in = file.openFileInput()) {
            return java.util.Arrays.equals(in.readAllBytes(), text) ? "good" : "other things";
        }
    }

    private String tink(boolean write) throws Exception {
        AeadConfig.register();
        AndroidKeysetManager keys = new AndroidKeysetManager.Builder().withSharedPref(this, "keys", "tink")
                .withKeyTemplate(KeyTemplates.get("AES256_GCM")).withMasterKeyUri("android-keystore://tink_master").build();
        // Without its key this library tries whether what it has is a key that was never closed, and once in a while the
        // closed one looks like that.  So it does not always say no here: whether the secret opens is what counts.
        boolean kept = keys.isUsingKeystore();
        if (write && !kept) return "no key of the phone";
        Aead aead = keys.getKeysetHandle().getPrimitive(Aead.class);
        File place = new File(getFilesDir(), "tink.bin");
        if (write) Files.write(place.toPath(), aead.encrypt(SECRET.getBytes(), "for this".getBytes()));
        if (!SECRET.equals(new String(aead.decrypt(Files.readAllBytes(place.toPath()), "for this".getBytes())))) return "other things";
        try {
            aead.decrypt(Files.readAllBytes(place.toPath()), "for that".getBytes());
            return "it opens for something else, too";
        } catch (java.security.GeneralSecurityException e) {
            return kept ? "good" : "it opens without the key of the phone";
        }
    }
}
