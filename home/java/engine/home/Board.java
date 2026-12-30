// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;

/** The widgets on the home screen: as many beside each other as there is room for, above the apps. */
final class Board extends ScrollView {
    static final int CONFIGURE = 41;
    private static final int HOST = 1, CELL = 76, GAP = 8, EDGE = 16;  // dp

    private final Activity mActivity;
    private final AppWidgetManager mWidgets;
    private final AppWidgetHost mHost;
    private final SharedPreferences mSizes;
    private final Flow mFlow;
    private static int sAsks;  // the widget whose app this process asked what it shall show
    private boolean mSearching;

    Board(Activity a) {
        super(a);
        mActivity = a;
        mWidgets = AppWidgetManager.getInstance(a);
        mSizes = a.getSharedPreferences("widgets", Context.MODE_PRIVATE);
        mFlow = new Flow(a);
        setVerticalScrollBarEnabled(false);
        addView(mFlow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        mHost = new AppWidgetHost(a.getApplicationContext(), HOST) {
            @Override protected AppWidgetHostView onCreateView(Context context, int id, AppWidgetProviderInfo info) {
                return new Shown(context);
            }

            @Override public void onAppWidgetRemoved(int id) {
                fill();  // (the app is gone)
            }
        };
        int asks = mSizes.getInt("asks", 0);
        if (asks != 0 && asks != sAsks) {  // (the home screen that asked has ended: nobody can say yes any more)
            mSizes.edit().remove("asks").apply();
            mHost.deleteAppWidgetId(asks);
        }
        fill();
    }

    /** The person sees the home screen, or not any more. */
    void listen(boolean on) {
        if (on) mHost.startListening(); else mHost.stopListening();
    }

    /** While the person searches for an app there is only that. */
    void searching(boolean on) {
        mSearching = on;
        show();
    }

    private void show() {
        setVisibility(mFlow.getChildCount() == 0 || mSearching ? GONE : VISIBLE);
    }

    private void fill() {
        mFlow.removeAllViews();
        int asks = mSizes.getInt("asks", 0);
        for (int id : mHost.getAppWidgetIds()) if (id != asks) add(id);
        show();
    }

    private void add(int id) {
        AppWidgetProviderInfo info = mWidgets.getAppWidgetInfo(id);
        if (info == null) return;
        AppWidgetHostView view = mHost.createView(mActivity, id, info);
        view.setContentDescription(info.loadLabel(mActivity.getPackageManager()));
        Ui.corners(view, 20);
        mFlow.addView(view);
    }

    // ---------------------------------------------------------------- one more, one less
    void add(ComponentName provider) {
        int id = mHost.allocateAppWidgetId();
        if (!mWidgets.bindAppWidgetIdIfAllowed(id, provider)) {
            mHost.deleteAppWidgetId(id);
            Ui.message(mActivity, mActivity.getText(R.string.widget_fails));
            return;
        }
        AppWidgetProviderInfo info = mWidgets.getAppWidgetInfo(id);
        final boolean may = (info.widgetFeatures & AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) != 0
                && (info.widgetFeatures & AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE) != 0;
        if (info.configure != null && !may) {
            sAsks = id;
            mSizes.edit().putInt("asks", id).apply();
            mHost.startAppWidgetConfigureActivityForResult(mActivity, id, 0, CONFIGURE, null);
        } else {
            add(id);
            show();
        }
    }

    /** The person chose what a new widget shows, or went back without that: then there is none. */
    void configured(boolean good) {
        int id = mSizes.getInt("asks", 0);
        if (id == 0) return;  // (it was there before)
        mSizes.edit().remove("asks").apply();
        if (!good) mHost.deleteAppWidgetId(id);
        fill();
    }

    private void remove(AppWidgetHostView view) {
        mHost.deleteAppWidgetId(view.getAppWidgetId());
        mSizes.edit().remove(String.valueOf(view.getAppWidgetId())).apply();
        mFlow.removeView(view);
        show();
    }

    // ---------------------------------------------------------------- how large
    static int cells(int dp) {
        return Math.max(1, (dp + GAP + CELL - 1) / CELL);
    }

    /** What the app wants, in cells. */
    static int[] wants(Context c, AppWidgetProviderInfo info) {
        float unit = c.getResources().getDisplayMetrics().density;
        return new int[] {info.targetCellWidth > 0 ? info.targetCellWidth : cells(Math.round(info.minWidth / unit)),
                info.targetCellHeight > 0 ? info.targetCellHeight : cells(Math.round(info.minHeight / unit))};
    }

    private int[] size(AppWidgetHostView view) {
        String kept = mSizes.getString(String.valueOf(view.getAppWidgetId()), null);
        if (kept == null) return wants(mActivity, view.getAppWidgetInfo());
        int comma = kept.indexOf(',');
        return new int[] {Integer.parseInt(kept.substring(0, comma)), Integer.parseInt(kept.substring(comma + 1))};
    }

    private void resize(AppWidgetHostView view, int wider, int higher) {
        int[] size = size(view);
        mSizes.edit().putString(String.valueOf(view.getAppWidgetId()), (Math.min(size[0], mFlow.columns()) + wider) + "," + (size[1] + higher)).apply();
        mFlow.requestLayout();
    }

    private void menu(AppWidgetHostView view) {
        AppWidgetProviderInfo info = view.getAppWidgetInfo();
        float unit = getResources().getDisplayMetrics().density;
        int[] size = size(view);
        final int columns = Math.min(size[0], mFlow.columns());
        final boolean wide = (info.resizeMode & AppWidgetProviderInfo.RESIZE_HORIZONTAL) != 0, high = (info.resizeMode & AppWidgetProviderInfo.RESIZE_VERTICAL) != 0;
        final int leastWidth = info.minResizeWidth > 0 ? Math.min(info.minResizeWidth, info.minWidth) : info.minWidth;
        final int leastHeight = info.minResizeHeight > 0 ? Math.min(info.minResizeHeight, info.minHeight) : info.minHeight;
        List<CharSequence> words = new ArrayList<>();
        List<Runnable> does = new ArrayList<>();
        if (wide && columns < mFlow.columns()) {
            words.add(mActivity.getText(R.string.wider));
            does.add(() -> resize(view, 1, 0));
        }
        if (wide && columns > cells(Math.round(leastWidth / unit))) {
            words.add(mActivity.getText(R.string.narrower));
            does.add(() -> resize(view, -1, 0));
        }
        if (high && size[1] < 6) {
            words.add(mActivity.getText(R.string.higher));
            does.add(() -> resize(view, 0, 1));
        }
        if (high && size[1] > cells(Math.round(leastHeight / unit))) {
            words.add(mActivity.getText(R.string.lower));
            does.add(() -> resize(view, 0, -1));
        }
        if (info.configure != null && (info.widgetFeatures & AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE) != 0) {
            words.add(mActivity.getText(R.string.widget_settings));
            does.add(() -> mHost.startAppWidgetConfigureActivityForResult(mActivity, view.getAppWidgetId(), 0, CONFIGURE, null));
        }
        words.add(mActivity.getText(R.string.unpin));
        does.add(() -> remove(view));
        Ui.dialog(mActivity).setTitle(view.getContentDescription())
                .setItems(words.toArray(new CharSequence[0]), (dialog, which) -> does.get(which).run()).show();
    }

    /** At most half of the screen: the apps are there too. */
    @Override protected void onMeasure(int width, int height) {
        int most = getRootView().getHeight() / 2;
        if (most == 0) most = getResources().getDisplayMetrics().heightPixels / 2;
        super.onMeasure(width, MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST));
    }

    /** One of them.  What it shows is of its app and takes every touch, so a long one is seen before that. */
    private final class Shown extends AppWidgetHostView {
        private final Runnable mLong = () -> {
            mHeld = true;
            menu(this);
        };
        private boolean mHeld;
        private float mX, mY;

        Shown(Context context) {
            super(context);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mHeld = false;
                    mX = event.getX();
                    mY = event.getY();
                    if ((event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0) mLong.run();
                    else postDelayed(mLong, ViewConfiguration.getLongPressTimeout());
                    break;
                case MotionEvent.ACTION_MOVE:
                    int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    if (Math.abs(event.getX() - mX) > slop || Math.abs(event.getY() - mY) > slop) removeCallbacks(mLong);
                    break;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(mLong);
                    break;
            }
            if (mHeld) {  // (the view below it hears that this touch is not for it)
                event = MotionEvent.obtain(event);
                event.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(event);
                event.recycle();
                return true;
            }
            super.dispatchTouchEvent(event);
            return true;
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            removeCallbacks(mLong);
        }
    }

    /** They stand in cells, one after the other. */
    private final class Flow extends ViewGroup {
        Flow(Context c) {
            super(c);
        }

        /** How many cells are in one line. */
        int columns() {
            int width = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
            return columns(width);
        }

        private int columns(int width) {
            return Math.max(1, (width - 2 * Ui.dp(mActivity, EDGE) + Ui.dp(mActivity, GAP)) / Ui.dp(mActivity, CELL));
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            final int width = MeasureSpec.getSize(widthSpec);
            setMeasuredDimension(width, place(width, false));
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            place(right - left, true);
        }

        private int place(int width, boolean now) {
            final int edge = Ui.dp(mActivity, EDGE), gap = Ui.dp(mActivity, GAP), columns = columns(width);
            final float cell = (width - 2 * edge + gap) / (float) columns;  // (the room that is left goes to all)
            final int line = Ui.dp(mActivity, CELL);
            final boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            int column = 0, y = gap, high = 0;
            for (int i = 0; i < getChildCount(); i++) {
                Shown one = (Shown) getChildAt(i);
                int[] size = size(one);
                final int wide = Math.min(size[0], columns), w = Math.round(wide * cell) - gap, h = size[1] * line - gap;
                if (column > 0 && column + wide > columns) {
                    column = 0;
                    y += high;
                    high = 0;
                }
                if (now) {
                    int x = edge + Math.round(column * cell);
                    if (rtl) x = width - x - w;
                    one.layout(x, y, x + w, y + h);
                    tell(one, w, h);
                } else {
                    one.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
                }
                column += wide;
                high = Math.max(high, h + gap);
            }
            return getChildCount() == 0 ? 0 : y + high;
        }

        /** The app draws it for its size.  (The engine says it on only if it is another one.) */
        private void tell(AppWidgetHostView one, int w, int h) {
            float unit = getResources().getDisplayMetrics().density;
            android.util.SizeF size = new android.util.SizeF(w / unit, h / unit);
            if (size.equals(one.getTag(R.id.widget_size))) return;
            one.setTag(R.id.widget_size, size);
            post(() -> one.updateAppWidgetSize(new Bundle(), List.of(size)));
        }
    }

    /** Where nothing is, a long press shows what can be there. */
    static void background(View v, Runnable widgets) {
        v.setOnLongClickListener(w -> {
            widgets.run();
            return true;
        });
        v.setOnContextClickListener(w -> {
            widgets.run();
            return true;
        });
    }

    /** What it looks like, for the list of them. */
    static View preview(Activity a, AppWidgetProviderInfo info) {
        android.graphics.drawable.Drawable picture = info.loadPreviewImage(a, 0);
        if (picture == null && info.previewLayout != 0) {
            try {
                View view = new android.widget.RemoteViews(info.provider.getPackageName(), info.previewLayout).apply(a, new android.widget.FrameLayout(a));
                view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                return view;
            } catch (RuntimeException e) {  // (of another app: RemoteViews.ActionException, InflateException)
                System.err.println("home: " + info.provider + " has no preview: " + e);
            }
        }
        if (picture == null) picture = info.loadIcon(a, 0);
        android.widget.ImageView view = new android.widget.ImageView(a);
        view.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        view.setImageDrawable(picture);
        view.setBackgroundColor(Color.TRANSPARENT);
        return view;
    }
}
