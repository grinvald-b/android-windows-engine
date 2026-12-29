// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Bundle;
import android.os.ServiceSpecificException;
import android.system.keystore2.KeyDescriptor;
import android.system.keystore2.KeyMetadata;

import java.util.HexFormat;

/**
 * The app "KeyChain" of a phone: certificates by which a person says who they are, for all apps.  Here they are those of
 * Windows (runtime/certificates.cc).  An app asks for one, the person chooses in the window of Windows, and from then on the
 * app has a key of Android that signs with it.
 */
final class Certificates {
    static final ComponentName NAME = new ComponentName("com.android.keychain", "com.android.keychain.KeyChainService");
    private static final String SERVICE = "android.security.IKeyChainService", CHOOSER = "com.android.keychain.CHOOSER";
    private static final int GRANT = 1, NOT_FOUND = 7;
    private static final int LONGEST = 200_000;  // of the names whom a site trusts

    static boolean means(Intent intent) {
        return intent.getComponent() == null ? SERVICE.equals(intent.getAction()) : intent.getComponent().equals(NAME);
    }

    static ResolveInfo found() {
        ServiceInfo info = new ServiceInfo();
        info.packageName = NAME.getPackageName();
        info.name = NAME.getClassName();
        info.exported = info.enabled = true;
        info.applicationInfo = new ApplicationInfo(Packages.sThis.mApp);
        info.applicationInfo.packageName = info.packageName;
        info.applicationInfo.flags |= ApplicationInfo.FLAG_SYSTEM;
        ResolveInfo found = new ResolveInfo();
        found.serviceInfo = info;
        return found;
    }

    /** KeyChain takes this off from what it is told of a key, and what is left is the number (GRANT_ALIAS_PREFIX there). */
    private static final String PREFIX = "ks2_keychain_grant_id:";

    /** IKeyChainService.  The name of a certificate is the number of its key. */
    static final class Service {
        String requestPrivateKey(String alias) {
            return get(alias) == null ? null : PREFIX + alias;
        }

        byte[] getCertificate(String alias) {
            KeyMetadata one = get(alias);
            return one == null ? null : one.certificate;
        }

        byte[] getCaCertificates(String alias) {
            KeyMetadata one = get(alias);
            return one == null ? null : one.certificateChain;
        }

        boolean isUserSelectable(String alias) {
            return true;
        }
    }

    /** Null: the person did not give it to this app. */
    private static KeyMetadata get(String alias) {
        if (alias == null || !alias.matches("[89a-f][0-9a-f]{15}")) return null;
        KeyDescriptor key = new KeyDescriptor();
        key.domain = GRANT;
        key.nspace = Long.parseUnsignedLong(alias, 16);
        try {
            return Services.of(android.system.keystore2.IKeystoreService.class).getKeyEntry(key).metadata;
        } catch (ServiceSpecificException e) {
            if (e.errorCode == NOT_FOUND) return null;
            throw e;
        }
    }

    /** KeyChain.choosePrivateKeyAlias.  False: it is another intent. */
    static boolean open(Intent intent, Pick.Result result) {
        if (!CHOOSER.equals(intent.getAction())) return false;
        Bundle extras = intent.getExtras();
        String[] kinds = extras == null ? null : extras.getStringArray("key_types");
        StringBuilder by = new StringBuilder();
        if (extras != null && extras.get("issuers") instanceof Iterable<?> all) {
            for (Object one : all) if (one instanceof byte[] name) by.append(HexFormat.of().formatHex(name)).append(';');
        }
        // (Then the person sees all of them, and the site says whether it takes the one that was chosen.)
        if (by.length() > LONGEST) by.setLength(0);
        android.net.Uri site = extras == null ? null : (android.net.Uri) extras.getParcelable("uri");
        String host = site == null || site.getAuthority() == null ? "" : site.getAuthority();
        new Thread(() -> {
            String alias = Shell.words("certificate", host, kinds == null ? "" : String.join(";", kinds), by.toString(), Installer.hebrew() ? "iw" : "");
            Main.step("a certificate for " + host + ": " + (alias.isEmpty() ? "none" : "chosen"));
            NotHere.leave(intent, alias.isEmpty() ? null : alias, result);
        }, "engine certificate").start();
        return true;
    }

    private Certificates() {}
}
