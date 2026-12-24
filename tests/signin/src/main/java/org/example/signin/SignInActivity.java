// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.signin;

import android.app.Activity;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CredentialOption;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.GetCredentialException;

import com.google.android.libraries.identity.googleid.GetGoogleIdOption;
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption;

/** The two ways that apps let people in with Google: the button, and the accounts that are offered by themselves. */
public class SignInActivity extends Activity {
    // (Of nobody: only a real app has a number that Google knows, and only after the person signed in it is asked.)
    private static final String APP = "1234567890-example.apps.googleusercontent.com";
    private TextView mSaid;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setFitsSystemWindows(true);
        mSaid = new TextView(this);
        all.addView(button("Google button", new GetSignInWithGoogleOption.Builder(APP).build()));
        all.addView(button("Google accounts", new GetGoogleIdOption.Builder().setServerClientId(APP).setFilterByAuthorizedAccounts(false).build()));
        all.addView(mSaid);
        setContentView(all);
    }

    private Button button(String name, CredentialOption option) {
        Button b = new Button(this);
        b.setText(name);
        b.setOnClickListener(v -> {
            say(name + ": asked");
            CredentialManager.create(this).getCredentialAsync(this, new GetCredentialRequest.Builder().addCredentialOption(option).build(),
                    new CancellationSignal(), getMainExecutor(), new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                        @Override public void onResult(GetCredentialResponse response) {
                            say(name + ": " + response.getCredential().getType());
                        }

                        @Override public void onError(GetCredentialException e) {
                            say(name + ": " + e.getType() + ": " + e.getMessage());
                        }
                    });
        });
        return b;
    }

    private void say(String words) {
        mSaid.setText(words);
        System.out.println("SIGNIN " + words);
    }
}
