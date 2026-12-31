// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.app.assist.AssistStructure;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.CancellationSignal;
import android.service.autofill.AutofillService;
import android.service.autofill.Dataset;
import android.service.autofill.FillCallback;
import android.service.autofill.FillContext;
import android.service.autofill.FillRequest;
import android.service.autofill.FillResponse;
import android.service.autofill.SaveCallback;
import android.service.autofill.SaveInfo;
import android.service.autofill.SaveRequest;
import android.text.InputType;
import android.view.View;
import android.view.autofill.AutofillId;
import android.view.autofill.AutofillManager;
import android.view.autofill.AutofillValue;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RemoteViews;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** An app that keeps names and secrets of other apps, for each app its own, and the screen on which one signs in.  (tests/passwords.ps1) */
public class Vault extends AutofillService {
    private static void find(AssistStructure.ViewNode node, Map<String, AssistStructure.ViewNode> found) {
        if (node.getAutofillHints() != null) for (String hint : node.getAutofillHints()) found.put(hint, node);
        for (int i = 0; i < node.getChildCount(); i++) find(node.getChildAt(i), found);
    }

    private static AssistStructure screen(List<FillContext> all, Map<String, AssistStructure.ViewNode> found) {
        AssistStructure screen = all.get(all.size() - 1).getStructure();
        for (int i = 0; i < screen.getWindowNodeCount(); i++) find(screen.getWindowNodeAt(i).getRootViewNode(), found);
        return screen;
    }

    private SharedPreferences kept() {
        return getSharedPreferences("vault", Context.MODE_PRIVATE);
    }

    @Override public void onFillRequest(FillRequest request, CancellationSignal signal, FillCallback answer) {
        Map<String, AssistStructure.ViewNode> found = new HashMap<>();
        String app = screen(request.getFillContexts(), found).getActivityComponent().getPackageName();
        AssistStructure.ViewNode name = found.get(View.AUTOFILL_HINT_USERNAME), secret = found.get(View.AUTOFILL_HINT_PASSWORD);
        android.util.Log.i("checks", "VAULT asked by " + app + ", fields " + found.keySet());
        if (name == null || secret == null) {
            answer.onSuccess(null);
            return;
        }
        FillResponse.Builder all = new FillResponse.Builder().setSaveInfo(new SaveInfo.Builder(SaveInfo.SAVE_DATA_TYPE_PASSWORD,
                new AutofillId[] {name.getAutofillId(), secret.getAutofillId()}).build());
        String knows = kept().getString(app + " name", null);
        if (knows != null) {
            RemoteViews look = new RemoteViews(getPackageName(), android.R.layout.simple_list_item_1);
            look.setTextViewText(android.R.id.text1, "Vault: " + knows);
            all.addDataset(new Dataset.Builder(look).setValue(name.getAutofillId(), AutofillValue.forText(knows))
                    .setValue(secret.getAutofillId(), AutofillValue.forText(kept().getString(app + " secret", ""))).build());
        }
        answer.onSuccess(all.build());
    }

    @Override public void onSaveRequest(SaveRequest request, SaveCallback answer) {
        Map<String, AssistStructure.ViewNode> found = new HashMap<>();
        String app = screen(request.getFillContexts(), found).getActivityComponent().getPackageName();
        AutofillValue name = found.get(View.AUTOFILL_HINT_USERNAME).getAutofillValue(), secret = found.get(View.AUTOFILL_HINT_PASSWORD).getAutofillValue();
        if (name == null || secret == null) {
            answer.onFailure("nothing was written");
            return;
        }
        kept().edit().putString(app + " name", name.getTextValue().toString()).putString(app + " secret", secret.getTextValue().toString()).commit();
        android.util.Log.i("checks", "VAULT keeps something of " + app);
        answer.onSuccess();
    }

    /** Two fields and a button that ends the screen, as when one is signed in. */
    static void sign(Activity in) {
        LinearLayout all = new LinearLayout(in);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setPadding(40, 40, 40, 40);
        EditText name = new EditText(in), secret = new EditText(in);
        name.setHint("name");
        name.setInputType(InputType.TYPE_CLASS_TEXT);
        name.setAutofillHints(View.AUTOFILL_HINT_USERNAME);
        secret.setHint("secret");
        secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secret.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
        Button go = new Button(in);
        go.setText("Sign in");
        go.setAllCaps(false);
        go.setOnClickListener(v -> {
            android.util.Log.i("checks", "SIGNED with " + name.getText() + " and " + secret.getText());
            in.getSystemService(AutofillManager.class).commit();
            all.removeAllViews();
        });
        // (Nothing has the keys at first, as on a phone.)
        all.setFocusableInTouchMode(true);
        all.addView(name);
        all.addView(secret);
        all.addView(go);
        in.setContentView(all);
        all.requestFocus();
        AutofillManager fills = in.getSystemService(AutofillManager.class);
        android.util.Log.i("checks", "FILLING is " + (fills != null && fills.isEnabled() ? "on" : "off"));
    }
}
