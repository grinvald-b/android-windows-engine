// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Wi-Fi or Bluetooth of the computer: its switch, and the networks around or the devices that belong to it.
 * It looks again every few seconds while it is on the screen, and not at all otherwise.
 */
final class Nets extends LinearLayout {
    private static final int OFTEN = 5000;
    private final Activity mActivity;
    private final boolean mWifi;
    private final Switch mSwitch;
    private final TextView mState;
    private final LinearLayout mList;
    private final Runnable mLook = this::look;
    private String mSeen = "", mJoins;
    private boolean mFirst = true, mChanges;

    Nets(Activity a, boolean wifi) {
        super(a);
        mActivity = a;
        mWifi = wifi;
        setOrientation(VERTICAL);
        LinearLayout card = Ui.card(a);
        mSwitch = new Switch(a);
        mSwitch.setClickable(false);
        mSwitch.setFocusable(false);
        LinearLayout head = Ui.item(a, Ui.tile(a, wifi ? R.drawable.wifi : R.drawable.bluetooth, 0xFF2F74E8, 38),
                a.getText(wifi ? R.string.wifi : R.string.bluetooth_short), null, mSwitch, v -> change());
        card.addView(head, Ui.wide());
        addView(card, Ui.margin(Ui.wide(), a, 0, 6, 0, 8));
        mState = Ui.text(a, "", 14, Tones.of(a, R.color.soft));
        Ui.pad(mState, 8, 4, 8, 8);
        addView(mState, Ui.wide());
        mList = Ui.card(a);
        mList.setVisibility(GONE);
        addView(mList, Ui.margin(Ui.wide(), a, 0, 2, 0, 8));
        LinearLayout more = Ui.card(a);
        more.addView(Ui.item(a, null, a.getText(wifi ? R.string.wifi_more : R.string.bluetooth_more), null, null,
                v -> SettingsActivity.openWindows(a, wifi ? "network-wifi" : "bluetooth")), Ui.wide());
        addView(more, Ui.margin(Ui.wide(), a, 0, 2, 0, 8));
    }

    /** (Also when the window is made small, or another screen covers this one.) */
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        look();
    }

    private boolean seen() {
        return isAttachedToWindow() && getWindowVisibility() == VISIBLE;
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(mLook);
    }

    private void change() {
        if (mChanges) return;
        mChanges = true;
        boolean on = !mSwitch.isChecked();
        mSwitch.setChecked(on);
        mState.setText(on ? R.string.turning_on : R.string.turning_off);
        Computer.ask(mActivity, mWifi ? "wifi" : "bluetooth", on ? "1" : "0", text -> {
            mChanges = false;
            mSeen = "";
            look();
            if (Computer.number(text) != (on ? 1 : 0)) Ui.message(mActivity, mActivity.getText(R.string.radio_refused));
        });
    }

    private void look() {
        removeCallbacks(mLook);
        if (!seen()) return;
        Computer.ask(mActivity, mWifi ? "wifi" : "bluetooth", null, radio -> {
            int on = Computer.number(radio);
            if (on != 1) {
                show(on, "");
                again();
                return;
            }
            Computer.ask(mActivity, mWifi ? mFirst ? "scan" : "networks" : "devices", null, list -> {
                mFirst = false;
                show(on, list);
                again();
            });
        });
    }

    private void again() {
        removeCallbacks(mLook);
        if (seen()) postDelayed(mLook, OFTEN);
    }

    private void show(int on, String list) {
        if (mChanges || (on + list + mJoins).equals(mSeen)) return;
        mSeen = on + list + mJoins;
        mSwitch.setChecked(on == 1);
        mSwitch.setEnabled(on >= 0);
        mList.removeAllViews();
        if (on == 1 && !list.equals("denied") && !list.equals("none")) {
            for (String line : list.split("\n")) {
                String[] parts = line.split("\t", -1);
                if (parts.length == 6 && mWifi) network(parts);
                if (parts.length == 3 && !mWifi) device(parts);
            }
        }
        boolean empty = mList.getChildCount() == 0;
        mList.setVisibility(empty ? GONE : VISIBLE);
        mState.setOnClickListener(null);
        mState.setClickable(false);
        if (on < 0) {
            mState.setText(mWifi ? R.string.wifi_none : R.string.bluetooth_none);
        } else if (on == 0) {
            mState.setText(mWifi ? R.string.wifi_off_note : R.string.bluetooth_off_note);
        } else if (list.equals("denied")) {
            mState.setText(R.string.wifi_denied);
            mState.setOnClickListener(v -> SettingsActivity.openWindows(mActivity, "privacy-location"));
        } else if (empty) {
            mState.setText(mWifi ? R.string.wifi_looking : R.string.bluetooth_empty);
        } else {
            mState.setText(mWifi ? R.string.wifi_list : R.string.bluetooth_list);
        }
    }

    private void add(int icon, int alpha, String name, CharSequence more, boolean on, View end, OnClickListener click) {
        ImageView picture = new ImageView(mActivity);
        picture.setImageResource(icon);
        picture.setImageTintList(android.content.res.ColorStateList.valueOf(Tones.of(mActivity, on ? R.color.accent : R.color.text)));
        picture.setImageAlpha(alpha);
        picture.setLayoutParams(new LayoutParams(Ui.dp(mActivity, 24), Ui.dp(mActivity, 24)));
        LinearLayout row = Ui.item(mActivity, picture, "\u2068" + name + "\u2069", more, end, click);
        if (on) row.setBackground(Ui.touch(mActivity, Tones.of(mActivity, R.color.accent_soft), 0));
        mList.addView(row, Ui.wide());
    }

    private void network(String[] n) {
        String id = n[0], name = n[1];
        int signal = Computer.number(n[2]), lock = Computer.number(n[3]);
        boolean known = n[4].equals("1"), on = n[5].equals("1");
        ImageView locked = null;
        if (lock > 0) {
            locked = new ImageView(mActivity);
            locked.setImageResource(R.drawable.lock);
            locked.setImageTintList(android.content.res.ColorStateList.valueOf(Tones.of(mActivity, R.color.soft)));
            locked.setLayoutParams(new LayoutParams(Ui.dp(mActivity, 18), Ui.dp(mActivity, 18)));
        }
        CharSequence more = id.equals(mJoins) ? mActivity.getText(R.string.connecting) : on ? mActivity.getText(R.string.connected)
                : known ? mActivity.getText(R.string.saved_network) : null;
        // (A weak one has a pale picture.)
        add(R.drawable.wifi, 90 + Math.max(0, Math.min(100, signal)) * 165 / 100, name, more, on, locked, v -> {
            if (mJoins != null) return;
            if (on) {
                Ui.dialog(mActivity).setMessage(mActivity.getString(R.string.leave_ask, "\u2068" + name + "\u2069"))
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.disconnect, (d, which) -> Computer.ask(mActivity, "leave", "1", text -> look())).show();
            } else if (lock == 2 && !known) {
                SettingsActivity.openWindows(mActivity, "network-wifi");  // (a network of a company, with names and certificates)
            } else if (lock > 0 && !known) {
                password(id, name, false);
            } else {
                join(id, name, null);
            }
        });
    }

    private void join(String id, String name, String password) {
        mJoins = id;
        mSeen = "";
        look();
        Computer.ask(mActivity, "join", password == null ? id : id + "\t" + password, text -> {
            mJoins = null;
            mSeen = "";
            look();
            if (text.equals("password")) password(id, name, password != null);
            else if (text.equals("windows")) SettingsActivity.openWindows(mActivity, "network-wifi");
            else if (!text.equals("ok")) Ui.message(mActivity, mActivity.getString(R.string.join_failed, "\u2068" + name + "\u2069"));
        });
    }

    private void password(String id, String name, boolean wrong) {
        if (mActivity.isFinishing() || !isAttachedToWindow()) return;
        EditText field = new EditText(mActivity);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setHint(R.string.net_password);
        field.setSingleLine();
        FrameLayout room = new FrameLayout(mActivity);
        Ui.pad(room, 20, 8, 20, 0);
        room.addView(field);
        AlertDialog dialog = Ui.dialog(mActivity).setTitle("\u2068" + name + "\u2069")
                .setMessage(wrong ? R.string.password_wrong : R.string.password_note).setView(room)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.connect, (d, which) -> join(id, name, field.getText().toString())).create();
        dialog.show();
        field.requestFocus();
    }

    private void device(String[] d) {
        boolean on = d[2].equals("1");
        int icon = switch (Computer.number(d[1])) {
            case 4 -> R.drawable.volume;
            case 2 -> R.drawable.apps;
            default -> R.drawable.bluetooth;
        };
        add(icon, 255, d[0], mActivity.getText(on ? R.string.connected : R.string.paired), on, null,
                v -> SettingsActivity.openWindows(mActivity, "bluetooth"));
    }
}
