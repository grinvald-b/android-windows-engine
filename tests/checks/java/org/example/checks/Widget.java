// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;

/** A widget with a text that opens the app, a button and a list.  tests/phone.ps1 puts it on the home screen and touches it. */
public class Widget extends AppWidgetProvider {
    private static final String PRESSED = "org.example.checks.PRESSED", PLACED = "org.example.checks.PLACED";

    /** Offers it to the person, as apps do in their settings. */
    static void offer(Context c) {
        AppWidgetManager widgets = AppWidgetManager.getInstance(c);
        System.out.println("OFFER " + widgets.isRequestPinAppWidgetSupported() + " " + widgets.requestPinAppWidget(new ComponentName(c, Widget.class), null,
                PendingIntent.getBroadcast(c, 4, new Intent(PLACED, null, c, Widget.class), PendingIntent.FLAG_MUTABLE)));
    }

    static SharedPreferences kept(Context c) {
        return c.getSharedPreferences("widget", Context.MODE_PRIVATE);
    }

    static RemoteViews words(Context c, AppWidgetManager widgets, int id) {
        RemoteViews views = new RemoteViews(c.getPackageName(), R.layout.widget);
        int width = widgets.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH);
        views.setTextViewText(R.id.words, kept(c).getInt("count", 0) + " pressed, " + (width > 300 ? "wide" : width > 0 ? "narrow" : "no size")
                + ", " + kept(c).getString("last", "nothing"));
        return views;
    }

    @Override public void onUpdate(Context c, AppWidgetManager widgets, int[] ids) {
        for (int id : ids) {
            RemoteViews views = words(c, widgets, id);
            views.setOnClickPendingIntent(R.id.words, PendingIntent.getActivity(c, 1, new Intent(c, Asks.class).putExtra("only", "opened"), PendingIntent.FLAG_IMMUTABLE));
            views.setOnClickPendingIntent(R.id.more, PendingIntent.getBroadcast(c, 2, new Intent(PRESSED, null, c, Widget.class).putExtra("what", "button"),
                    PendingIntent.FLAG_IMMUTABLE));
            views.setRemoteAdapter(R.id.rows, new Intent(c, Rows.class).setData(Uri.parse("rows:" + id)));
            views.setPendingIntentTemplate(R.id.rows, PendingIntent.getBroadcast(c, 3, new Intent(PRESSED, null, c, Widget.class),
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            widgets.updateAppWidget(id, views);
        }
    }

    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager widgets, int id, Bundle options) {
        widgets.partiallyUpdateAppWidget(id, words(c, widgets, id));
    }

    @Override public void onEnabled(Context c) {
        kept(c).edit().clear().putBoolean("enabled", true).commit();
    }

    @Override public void onDisabled(Context c) {
        kept(c).edit().putBoolean("enabled", false).commit();
    }

    @Override public void onReceive(Context c, Intent intent) {
        if (PLACED.equals(intent.getAction())) {
            int id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0);
            System.out.println("OFFER taken " + (AppWidgetManager.getInstance(c).getAppWidgetInfo(id) != null));
            return;
        }
        if (!PRESSED.equals(intent.getAction())) {
            super.onReceive(c, intent);
            return;
        }
        kept(c).edit().putInt("count", kept(c).getInt("count", 0) + 1).putString("last", intent.getStringExtra("what")).commit();
        AppWidgetManager widgets = AppWidgetManager.getInstance(c);
        for (int id : widgets.getAppWidgetIds(new ComponentName(c, Widget.class))) widgets.partiallyUpdateAppWidget(id, words(c, widgets, id));
    }

    /** Its list. */
    public static final class Rows extends RemoteViewsService {
        @Override public RemoteViewsFactory onGetViewFactory(Intent intent) {
            return new RemoteViewsFactory() {
                @Override public void onCreate() {}

                @Override public void onDataSetChanged() {}

                @Override public void onDestroy() {}

                @Override public int getCount() {
                    return 20;
                }

                @Override public RemoteViews getViewAt(int at) {
                    RemoteViews row = new RemoteViews(getPackageName(), R.layout.widget_row);
                    row.setTextViewText(R.id.row, "row " + at);
                    row.setOnClickFillInIntent(R.id.row, new Intent().putExtra("what", "row-" + at));
                    return row;
                }

                @Override public RemoteViews getLoadingView() {
                    return null;
                }

                @Override public int getViewTypeCount() {
                    return 1;
                }

                @Override public long getItemId(int at) {
                    return at;
                }

                @Override public boolean hasStableIds() {
                    return true;
                }
            };
        }
    }

    /** Another one, which asks first what it shall say. */
    public static final class Asking extends AppWidgetProvider {
        static void show(Context c, int id) {
            String words = kept(c).getString("asked" + id, null);
            if (words == null) return;
            RemoteViews views = new RemoteViews(c.getPackageName(), R.layout.widget_row);
            views.setTextViewText(R.id.row, words);
            AppWidgetManager.getInstance(c).updateAppWidget(id, views);
        }

        @Override public void onUpdate(Context c, AppWidgetManager widgets, int[] ids) {
            for (int id : ids) show(c, id);
        }
    }

    /** What it asks; without a number of a widget it was opened by the text of the first one. */
    public static final class Asks extends Activity {
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            int id = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0);
            setResult(RESULT_CANCELED);
            Button yes = new Button(this);
            yes.setText(id == 0 ? "opened by a widget" : "choose this");
            yes.setOnClickListener(v -> {
                kept(this).edit().putString("asked" + id, "chosen for it").commit();
                Asking.show(this, id);
                setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id));
                finish();
            });
            setContentView(yes);
            System.out.println("PASS a widget opened the app for " + id);
        }
    }
}
