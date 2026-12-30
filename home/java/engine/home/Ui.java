// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** The pieces that all screens are made of. */
final class Ui {
    /** A switch as new phones have it: a wide, full track, and a circle on it that grows when it is on. */
    static Switch toggle(Context c) {
        Switch s = new Switch(c);
        s.setTrackDrawable(new Toggle(c, false));
        s.setThumbDrawable(new Toggle(c, true));
        s.setSwitchMinWidth(dp(c, 52));
        return s;
    }

    /** One of the two parts of such a switch. */
    private static final class Toggle extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int mOn, mOff, mRing, mUnit;
        private final boolean mThumb;
        private boolean mIsOn, mUsable = true;

        Toggle(Context c, boolean thumb) {
            mThumb = thumb;
            mOn = Tones.of(c, thumb ? R.color.on_accent : R.color.accent);
            mRing = c.getColor(R.color.soft);
            mOff = thumb ? mRing : c.getColor(R.color.line);
            mUnit = dp(c, 1);
        }

        @Override public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(mIsOn ? mOn : mOff);
            if (!mUsable) mPaint.setAlpha(110);
            if (mThumb) {
                canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), mUnit * (mIsOn ? 12 : 8), mPaint);
                return;
            }
            float edge = mIsOn ? 0 : mUnit, round = b.height() / 2f;
            canvas.drawRoundRect(b.left + edge, b.top + edge, b.right - edge, b.bottom - edge, round, round, mPaint);
            if (mIsOn) return;
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(2 * mUnit);
            mPaint.setColor(mRing);
            if (!mUsable) mPaint.setAlpha(110);
            canvas.drawRoundRect(b.left + edge, b.top + edge, b.right - edge, b.bottom - edge, round, round, mPaint);
        }

        @Override public boolean isStateful() {
            return true;
        }

        @Override protected boolean onStateChange(int[] state) {
            boolean on = false, usable = false;
            for (int one : state) {
                on |= one == android.R.attr.state_checked;
                usable |= one == android.R.attr.state_enabled;
            }
            if (on == mIsOn && usable == mUsable) return false;
            mIsOn = on;
            mUsable = usable;
            invalidateSelf();
            return true;
        }

        /** The circle moves inside the track, whose ends are as round as it is. */
        @Override public boolean getPadding(android.graphics.Rect to) {
            to.set(8 * mUnit, 0, 8 * mUnit, 0);
            return true;
        }

        @Override public int getIntrinsicWidth() {
            return mUnit * (mThumb ? 32 : 52);
        }

        @Override public int getIntrinsicHeight() {
            return 32 * mUnit;
        }

        @Override public void setAlpha(int alpha) {}

        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}

        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    static int dp(Context c, float n) {
        return Math.round(n * c.getResources().getDisplayMetrics().density);
    }

    static Drawable round(Context c, int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radius));
        return d;
    }

    /** A background that shows a touch. */
    static Drawable touch(Context c, int color, float radius) {
        int wave = Color.alpha(color) < 40 ? 0x22808080 : Tones.of(c, R.color.accent) & 0xFFFFFF | 0x30000000;
        return new RippleDrawable(ColorStateList.valueOf(wave), round(c, color, radius), round(c, Color.WHITE, radius));
    }

    /**
     * A question to the person.  Its words go in the direction of the language: a dialog of Android itself
     * goes by the first letter, and "Windows" at the start of a Hebrew sentence turned all of it around.
     */
    static android.app.AlertDialog.Builder dialog(Context c) {
        return new android.app.AlertDialog.Builder(c) {
            @Override public android.app.AlertDialog create() {
                android.app.AlertDialog dialog = super.create();
                dialog.create();  // (makes its views)
                TextView words = dialog.findViewById(android.R.id.message);
                if (words != null) words.setTextDirection(View.TEXT_DIRECTION_LOCALE);
                return dialog;
            }
        };
    }

    static TextView text(Context c, CharSequence words, float size, int color) {
        TextView t = new TextView(c);
        t.setText(words);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        t.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        return t;
    }

    static TextView title(Context c, CharSequence words, float size) {
        TextView t = text(c, words, size, Tones.of(c, R.color.text));
        t.setTypeface(MEDIUM);
        return t;
    }

    static TextView line(TextView t, int lines) {
        t.setMaxLines(lines);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout.LayoutParams wide() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams rest() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    static LinearLayout.LayoutParams margin(LinearLayout.LayoutParams p, Context c, float start, float top, float end,
            float bottom) {
        p.setMarginStart(dp(c, start));
        p.setMarginEnd(dp(c, end));
        p.topMargin = dp(c, top);
        p.bottomMargin = dp(c, bottom);
        return p;
    }

    static void pad(View v, float start, float top, float end, float bottom) {
        Context c = v.getContext();
        v.setPaddingRelative(dp(c, start), dp(c, top), dp(c, end), dp(c, bottom));
    }

    /** A button with words. */
    static TextView button(Context c, int words, boolean strong, View.OnClickListener click) {
        TextView t = text(c, c.getText(words), 15, Tones.of(c, strong ? R.color.on_accent : R.color.accent));
        t.setTypeface(MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setTextAlignment(View.TEXT_ALIGNMENT_GRAVITY);
        t.setBackground(touch(c, Tones.of(c, strong ? R.color.accent : R.color.accent_soft), 14));
        t.setMinHeight(dp(c, 44));
        pad(t, 18, 8, 18, 8);
        t.setFocusable(true);
        t.setOnClickListener(click);
        return t;
    }

    /** A button that is only a picture. */
    static ImageView sign(Activity a, int icon, int words, View.OnClickListener click) {
        ImageView v = new ImageView(a);
        v.setImageResource(icon);
        v.setImageTintList(ColorStateList.valueOf(Tones.of(a, R.color.text)));
        v.setContentDescription(a.getText(words));
        v.setTooltipText(a.getText(words));
        v.setBackground(touch(a, Color.TRANSPARENT, 22));
        int inside = dp(a, 10);
        v.setPadding(inside, inside, inside, inside);
        v.setFocusable(true);
        v.setOnClickListener(click);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(a, 44), dp(a, 44)));
        return v;
    }

    /** A place to write in. */
    static EditText field(Context c, int hint, String text, int type) {
        EditText field = new EditText(c);
        field.setInputType(type);
        field.setHint(hint);
        field.setText(text);
        field.setTextSize(16);
        field.setTextColor(Tones.of(c, R.color.text));
        field.setHintTextColor(Tones.of(c, R.color.soft));
        field.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        field.setBackground(round(c, Tones.of(c, R.color.card), 14));
        field.setMinHeight(dp(c, 48));
        pad(field, 16, 8, 16, 8);
        return field;
    }

    /** A picture on a coloured square with round corners. */
    static ImageView tile(Context c, int icon, int color, float size) {
        ImageView v = new ImageView(c);
        v.setImageResource(icon);
        v.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {mix(color, Color.WHITE, 0.16f), mix(color, Color.BLACK, 0.06f)});
        d.setCornerRadius(dp(c, size * 0.29f));
        v.setBackground(d);
        int inside = dp(c, size * 0.24f);
        v.setPadding(inside, inside, inside, inside);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, size), dp(c, size)));
        return v;
    }

    static int mix(int a, int b, float part) {
        return Color.rgb(Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * part),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * part),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * part));
    }

    /** Cuts the corners of a view. */
    static void corners(View v, float radius) {
        int r = dp(v.getContext(), radius);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
        v.setClipToOutline(true);
    }

    static LinearLayout card(Context c) {
        LinearLayout l = column(c);
        l.setBackground(round(c, Tones.of(c, R.color.card), 20));
        corners(l, 20);
        return l;
    }

    /** One line of a card: a picture, words, and smaller words below them. */
    static LinearLayout item(Context c, View picture, CharSequence words, CharSequence more, View end,
            View.OnClickListener click) {
        LinearLayout row = row(c);
        pad(row, 16, 12, 16, 12);
        row.setMinimumHeight(dp(c, 60));
        if (picture != null) row.addView(picture);
        LinearLayout middle = column(c);
        middle.addView(line(text(c, words, 16, Tones.of(c, R.color.text)), 2));
        if (more != null && more.length() > 0) {
            middle.addView(text(c, more, 13, Tones.of(c, R.color.soft)), margin(wide(), c, 0, 2, 0, 0));
        }
        row.addView(middle, margin(rest(), c, picture == null ? 0 : 14, 0, end == null ? 0 : 10, 0));
        if (end != null) row.addView(end);
        if (click != null) {
            row.setBackground(touch(c, Tones.of(c, R.color.card), 0));
            row.setFocusable(true);
            row.setOnClickListener(click);
        }
        return row;
    }

    /** The bar at the top: back, and the name of the screen. */
    static LinearLayout bar(Activity a, CharSequence words) {
        LinearLayout bar = row(a);
        pad(bar, 8, 10, 16, 6);
        ImageView back = new ImageView(a);
        back.setImageResource(R.drawable.back);
        back.setImageTintList(ColorStateList.valueOf(Tones.of(a, R.color.text)));
        back.setContentDescription(a.getText(R.string.back));
        back.setBackground(touch(a, Color.TRANSPARENT, 22));
        int inside = dp(a, 10);
        back.setPadding(inside, inside, inside, inside);
        back.setFocusable(true);
        back.setOnClickListener(v -> a.finish());
        bar.addView(back, new LinearLayout.LayoutParams(dp(a, 44), dp(a, 44)));
        bar.addView(line(title(a, words, 21), 1), margin(rest(), a, 6, 0, 0, 0));
        return bar;
    }

    /** A screen with a bar and a column that scrolls; not wider than is good to read. */
    static LinearLayout page(Activity a, CharSequence words) {
        LinearLayout all = column(a), body = column(a);
        all.setBackgroundColor(Tones.of(a, R.color.bg));
        all.addView(bar(a, words));
        ScrollView scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        LinearLayout middle = row(a);
        middle.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        body.setMinimumWidth(dp(a, 100));
        pad(body, 16, 4, 16, 28);
        int width = a.getResources().getDisplayMetrics().widthPixels;
        middle.addView(body, new LinearLayout.LayoutParams(Math.min(width, dp(a, 720)),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(middle);
        all.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        insets(all);
        a.setContentView(all);
        return body;
    }

    /** Keeps the content away from bars and the keyboard. */
    static void insets(View v) {
        v.setOnApplyWindowInsetsListener((view, i) -> {
            android.graphics.Insets in = i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            view.setPadding(in.left, in.top, in.right, in.bottom);
            return WindowInsets.CONSUMED;
        });
    }

    static TextView heading(Context c, CharSequence words) {
        TextView t = title(c, words, 14);
        t.setTextColor(Tones.of(c, R.color.accent));
        pad(t, 6, 20, 6, 8);
        t.setAccessibilityHeading(true);
        return t;
    }

    static void message(Activity a, CharSequence words) {
        if (a.isFinishing() || a.isDestroyed()) return;
        dialog(a).setMessage(words).setPositiveButton(R.string.ok, null).show();
    }

    static String size(long bytes) {
        double n = bytes / 1048576.0;
        // (Numbers are written the same way in all languages here.)
        return n >= 1024 ? String.format(java.util.Locale.ROOT, "\u2066%.1f GB\u2069", n / 1024)
                : String.format(java.util.Locale.ROOT, n < 10 ? "\u2066%.1f MB\u2069" : "\u2066%.0f MB\u2069", n);
    }

    private Ui() {}
}
