// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Plugs, switches and lamps of the house: finds them in the network, turns them on and off, and dims them. */
public final class DevicesActivity extends Activity {
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mWork = Executors.newFixedThreadPool(6);
    private final List<Device> mDevices = new ArrayList<>();
    private final List<String> mTuya = new ArrayList<>();
    private LinearLayout mList;
    private TextView mLook;
    private ProgressBar mBusy;
    private boolean mLooking, mSeen;
    private int mTouched;  // answers that were asked for before the last touch are old

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            JSONArray all = new JSONArray(getPreferences(MODE_PRIVATE).getString("devices", "[]"));
            for (int i = 0; i < all.length(); i++) mDevices.add(Device.read(all.getJSONObject(i)));
        } catch (JSONException e) {
            // then the list is empty
        }
        LinearLayout body = Ui.page(this, getText(R.string.devices));
        LinearLayout buttons = Ui.row(this);
        mLook = Ui.button(this, R.string.look, true, v -> look());
        buttons.addView(mLook, Ui.rest());
        buttons.addView(Ui.button(this, R.string.add, false, v -> add()), Ui.margin(Ui.rest(), this, 10, 0, 0, 0));
        body.addView(buttons, Ui.margin(Ui.wide(), this, 0, 6, 0, 8));
        mBusy = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        mBusy.setIndeterminate(true);
        mBusy.setVisibility(View.INVISIBLE);
        body.addView(mBusy, Ui.wide());
        mList = Ui.column(this);
        body.addView(mList, Ui.wide());
        body.addView(Ui.text(this, getText(R.string.which), 13, getColor(R.color.soft)), Ui.margin(Ui.wide(), this, 8, 12, 8, 8));
        fill();
        String address = getIntent().getStringExtra("address");  // (more than one with spaces between them)
        if (address != null) for (String one : address.split(" ")) join(one, false);
        else if (mDevices.isEmpty()) look();
    }

    @Override protected void onResume() {
        super.onResume();
        mSeen = true;
        mAsk.run();
    }

    @Override protected void onPause() {
        super.onPause();
        mSeen = false;
        mMain.removeCallbacks(mAsk);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        mWork.shutdownNow();
    }

    /** Somebody may also press the button on the wall. */
    private final Runnable mAsk = new Runnable() {
        @Override public void run() {
            for (Device d : mDevices) ask(d);
            mMain.removeCallbacks(this);
            mMain.postDelayed(this, 5000);
        }
    };

    private void ask(Device device) {
        int touched = mTouched;
        mWork.execute(() -> {
            boolean there = device.parts != null;
            if (!there) {
                Device now = Device.find(device.address);
                there = now != null && now.id.equals(device.id);  // (the address may be another's by now)
                if (there) device.locked = now.locked;
            }
            if (there) device.ask();
            mMain.post(() -> {
                if (touched != mTouched || isDestroyed()) return;
                fill();
            });
        });
    }

    private void keep() {
        JSONArray all = new JSONArray();
        try {
            for (Device d : mDevices) all.put(d.write());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        getPreferences(MODE_PRIVATE).edit().putString("devices", all.toString()).apply();
    }

    // ---------------------------------------------------------------- new ones
    private void look() {
        if (mLooking) return;
        mLooking = true;
        mTuya.clear();
        mLook.setText(R.string.looking);
        mBusy.setVisibility(View.VISIBLE);
        new Thread(() -> {
            try {
                Finder.look((address, tuya) -> mMain.post(() -> {
                    if (isDestroyed()) return;
                    if (tuya == null) {
                        join(address, true);
                    } else if (!mTuya.contains(address)) {
                        mTuya.add(address);
                        fill();
                    }
                }));
            } catch (InterruptedException e) {
                // the end is the same
            }
            mMain.post(() -> {
                mLooking = false;
                mLook.setText(R.string.look);
                mBusy.setVisibility(View.INVISIBLE);
            });
        }, "look").start();
    }

    /** Takes the device at this address into the list, if there is one. */
    private void join(String address, boolean quiet) {
        mWork.execute(() -> {
            Device found = Device.find(address);
            if (found != null) found.ask();
            mMain.post(() -> {
                if (isDestroyed()) return;
                if (found == null) {
                    if (!quiet) Ui.message(this, getText(R.string.not_known));
                    return;
                }
                for (Device d : mDevices) {
                    if (!d.id.equals(found.id)) continue;
                    d.address = found.address;  // the router may have given it another one
                    d.kind = found.kind;
                    d.locked = found.locked;
                    d.parts = found.parts;
                    keep();
                    fill();
                    return;
                }
                mDevices.add(found);
                java.util.Collections.sort(mDevices, (a, b) -> String.valueOf(a.name).compareToIgnoreCase(String.valueOf(b.name)));
                keep();
                fill();
            });
        });
    }

    private void write(int title, String text, int type, java.util.function.Consumer<String> done) {
        EditText field = new EditText(this);
        field.setInputType(type);
        field.setText(text);
        field.setHint(title);
        field.setSingleLine();
        FrameLayout around = new FrameLayout(this);
        Ui.pad(around, 20, 12, 20, 0);
        around.addView(field);
        new AlertDialog.Builder(this).setView(around).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, (d, which) -> {
                    String written = field.getText().toString().trim();
                    if (!written.isEmpty()) done.accept(written);
                }).show();
        field.requestFocus();
    }

    private void add() {
        write(R.string.address, "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, words -> {
            Uri uri = Uri.parse(words.contains("://") ? words : "http://" + words);
            join(uri.getAuthority() == null ? words : uri.getAuthority(), false);
        });
    }

    // ---------------------------------------------------------------- the list
    private void fill() {
        if (mDragging) return;
        mList.removeAllViews();
        for (Device d : mDevices) mList.addView(card(d), Ui.margin(Ui.wide(), this, 0, 6, 0, 8));
        for (String address : mTuya) {
            LinearLayout card = Ui.card(this);
            card.addView(Ui.item(this, Ui.tile(this, R.drawable.power, 0xFF8B8996, 42), getText(R.string.tuya),
                    "\u2066" + address + "\u2069", null, v -> Ui.message(this, getText(R.string.tuya_note))));
            mList.addView(card, Ui.margin(Ui.wide(), this, 0, 6, 0, 8));
        }
        if (mList.getChildCount() == 0) {
            TextView none = Ui.text(this, getText(R.string.none), 16, getColor(R.color.soft));
            none.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            mList.addView(none, Ui.margin(Ui.wide(), this, 16, 40, 16, 40));
        }
    }

    private boolean mDragging;

    private View card(Device device) {
        LinearLayout card = Ui.card(this);
        List<Device.Part> parts = device.parts;
        boolean lamp = device.kind.equals(Device.WLED), on = false;
        if (parts != null) for (Device.Part p : parts) {
            lamp |= p.brightness >= 0;
            on |= p.on;
        }
        CharSequence more = parts == null ? getText(R.string.silent) : device.locked ? getText(R.string.locked)
                : "\u2066" + device.address + "\u2069";
        Device.Part one = parts != null && parts.size() == 1 ? parts.get(0) : null;
        LinearLayout head = Ui.item(this, Ui.tile(this, lamp ? R.drawable.bulb : R.drawable.power,
                        !on ? 0xFF8B8996 : lamp ? 0xFFF2A33A : 0xFF0F9D77, 42),
                "\u2068" + device.name + "\u2069", more, one == null ? null : toggle(device, one),
                v -> {
                    if (device.locked) page(device);
                    else menu(device);
                });
        head.setOnLongClickListener(v -> {
            menu(device);
            return true;
        });
        card.addView(head, Ui.wide());
        for (int i = 0; parts != null && i < parts.size(); i++) {
            Device.Part part = parts.get(i);
            if (one == null) {
                card.addView(Ui.item(this, null, getString(R.string.part, i + 1), null, toggle(device, part), null), Ui.wide());
            }
            if (part.brightness >= 0) card.addView(slider(device, part), Ui.margin(Ui.wide(), this, 12, 0, 12, 14));
        }
        return card;
    }

    private Switch toggle(Device device, Device.Part part) {
        Switch toggle = new Switch(this);
        toggle.setChecked(part.on);
        toggle.setContentDescription(device.name);
        toggle.setOnCheckedChangeListener((v, on) -> tell(device, () -> device.turn(part, on)));
        return toggle;
    }

    private SeekBar slider(Device device, Device.Part part) {
        SeekBar bar = new SeekBar(this);
        bar.setMin(1);
        bar.setMax(100);
        bar.setProgress(part.brightness);
        bar.setContentDescription(device.name);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int value, boolean byPerson) {
                if (byPerson && !mDragging) tell(device, () -> device.dim(part, value));  // (a key)
            }

            @Override public void onStartTrackingTouch(SeekBar b) {
                mDragging = true;
            }

            @Override public void onStopTrackingTouch(SeekBar b) {
                mDragging = false;
                int value = b.getProgress();
                tell(device, () -> device.dim(part, value));
            }
        });
        return bar;
    }

    private interface Order {
        void give() throws IOException;
    }

    private void tell(Device device, Order order) {
        int now = ++mTouched;
        mWork.execute(() -> {
            String wrong = null;
            try {
                order.give();
            } catch (IOException e) {
                wrong = String.valueOf(e.getMessage());
            }
            device.ask();
            boolean failed = wrong != null;
            mMain.post(() -> {
                if (isDestroyed() || now != mTouched) return;
                fill();
                if (failed) Ui.message(this, getText(R.string.did_not));
            });
        });
    }

    private void menu(Device device) {
        CharSequence[] words = {getText(R.string.new_name), getText(R.string.own_page), getText(R.string.remove_device)};
        new AlertDialog.Builder(this).setTitle("\u2068" + device.name + "\u2069").setItems(words, (d, which) -> {
            if (which == 1) {
                page(device);
            } else if (which == 2) {
                mDevices.remove(device);
                keep();
                fill();
            } else {
                write(R.string.new_name, device.name, InputType.TYPE_CLASS_TEXT, name -> {
                    device.name = name;
                    keep();
                    fill();
                });
            }
        }).show();
    }

    private void page(Device device) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://" + device.address + "/")));
        } catch (RuntimeException e) {
            Ui.message(this, String.valueOf(e.getMessage()));
        }
    }
}
