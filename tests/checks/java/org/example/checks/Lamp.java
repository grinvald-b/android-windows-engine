// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Buttons for the panel of the home screen: one that is on or off, one that asks something and one that opens a screen. */
public class Lamp extends TileService {
    private SharedPreferences kept() {
        return getSharedPreferences("lamp", MODE_PRIVATE);
    }

    private void show() {
        int touched = kept().getInt("touched", 0);
        Tile tile = getQsTile();
        tile.setState(touched % 2 == 1 ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setSubtitle("נוספה " + kept().getInt("added", 0) + " נגיעות " + touched);
        tile.updateTile();
    }

    @Override public void onTileAdded() {
        kept().edit().putInt("added", kept().getInt("added", 0) + 1).commit();
    }

    @Override public void onTileRemoved() {
        kept().edit().putInt("added", kept().getInt("added", 0) - 1).commit();
    }

    @Override public void onStartListening() {
        show();
    }

    @Override public void onClick() {
        kept().edit().putInt("touched", kept().getInt("touched", 0) + 1).commit();
        show();
    }

    public static final class Asks extends TileService {
        @Override public void onClick() {
            showDialog(new AlertDialog.Builder(this).setTitle("כמה אור?").setMessage("שאלה של כפתור, בלי שום מסך של האפליקציה")
                    .setPositiveButton("הרבה", null).create());
        }
    }

    public static final class Opens extends TileService {
        @Override public void onClick() {
            startActivityAndCollapse(PendingIntent.getActivity(this, 7, new Intent(this, SmallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE));
        }
    }
}
