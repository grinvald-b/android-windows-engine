// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.Manifest;
import android.app.Activity;
import android.app.SearchManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Message;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Patterns;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** The browser: Chromium as Android has it, with tabs, bookmarks, history and downloads. */
public final class BrowserActivity extends Activity {
    private static final int FILES = 1, WEB_PERMISSION = 2, PLACE_PERMISSION = 3;
    private static final int FILL = ViewGroup.LayoutParams.MATCH_PARENT, FIT = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int[] COLORS = {0xFF2F74E8, 0xFF0F9D77, 0xFFE2683C, 0xFF8E4EC6, 0xFFD6457A, 0xFF1A8FA8, 0xFFB7791F};

    private static final class Tab {
        WebView web;        // null: not loaded since the start of the browser
        String url, title;  // url null: the start page
        int progress = 100;
        boolean desktop, failed;
        volatile boolean sent;  // an app opened it, and the person did nothing in it yet
        volatile boolean touched;  // whether the page that comes now was asked for by a touch
        android.graphics.Bitmap icon;  // of the site
        final java.util.Map<Object, android.app.AlertDialog> asks = new java.util.LinkedHashMap<>();  // what it asks the person, by what it is about
    }

    private final List<Tab> mTabs = new ArrayList<>();
    private Tab mTab;
    private Visits mHistory, mMarks, mOpen;
    private FrameLayout mAll, mPlace;
    private LinearLayout mStrip, mFind, mTop;
    private HorizontalScrollView mStripScroll;
    private EditText mAddress, mFindText;
    private TextView mFindCount, mCount, mSay;
    private ImageView mBack, mForward, mReload, mLock;
    private ProgressBar mProgress;
    private ScrollView mSuggest;
    private View mPanel, mStart, mFull;
    private WebChromeClient.CustomViewCallback mFullEnds;
    private ValueCallback<Uri[]> mFiles;
    private PermissionRequest mAsked;
    private Runnable mPlaceAnswer;
    private String mAgent;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        mHistory = new Visits(this, "history");
        mMarks = new Visits(this, "bookmarks");
        mOpen = new Visits(this, "tabs");
        mAgent = WebSettings.getDefaultUserAgent(this);
        build();
        for (Visits.Page page : mOpen.pages) {
            Tab tab = new Tab();
            tab.url = page.url;
            tab.title = page.title;
            mTabs.add(tab);
        }
        if (!open(getIntent())) {
            int at = getPreferences(MODE_PRIVATE).getInt("tab", 0);
            show(mTabs.isEmpty() ? add(null) : mTabs.get(Math.max(0, Math.min(at, mTabs.size() - 1))));
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        open(intent);
    }

    private boolean open(Intent intent) {
        String url = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) url = intent.getDataString();
        if (Intent.ACTION_WEB_SEARCH.equals(intent.getAction())) url = address(String.valueOf(intent.getStringExtra(SearchManager.QUERY)));
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return false;
        closePanel();
        if (intent.getBooleanExtra(Site.OPEN, false)) {  // from the home screen: like an app, it is still where it was
            for (Tab tab : mTabs) {
                if (tab.url == null || !Visits.host(tab.url).equals(Visits.host(url))) continue;
                show(tab);
                return true;
            }
        }
        Tab tab = add(url);
        tab.sent = true;
        show(tab);
        return true;
    }

    // ---------------------------------------------------------------- the frame around the page
    private boolean wide() {
        return getResources().getConfiguration().screenWidthDp >= 640;
    }

    private ImageView icon(int picture, int words, View.OnClickListener click) {
        ImageView v = new ImageView(this);
        v.setImageResource(picture);
        v.setImageTintList(ColorStateList.valueOf(Tones.of(this, R.color.text)));
        v.setBackground(Ui.touch(this, Color.TRANSPARENT, 20));
        int inside = Ui.dp(this, 9);
        v.setPadding(inside, inside, inside, inside);
        v.setContentDescription(getText(words));
        v.setTooltipText(getText(words));
        v.setFocusable(true);
        v.setOnClickListener(click);
        v.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)));
        return v;
    }

    private void build() {
        LinearLayout column = Ui.column(this);
        column.setBackgroundColor(Tones.of(this, R.color.bg));
        mAll = new FrameLayout(this);
        mPlace = new FrameLayout(this);

        mStrip = Ui.row(this);
        Ui.pad(mStrip, 8, 6, 8, 0);
        mStripScroll = new HorizontalScrollView(this);
        mStripScroll.setHorizontalScrollBarEnabled(false);
        mStripScroll.addView(mStrip);
        column.addView(mStripScroll, Ui.wide());

        mTop = Ui.row(this);
        Ui.pad(mTop, 6, 6, 6, 6);
        mBack = icon(R.drawable.back, R.string.go_back, v -> back());
        mForward = icon(R.drawable.forward, R.string.go_forward, v -> { if (mTab.web != null) mTab.web.goForward(); });
        mReload = icon(R.drawable.reload, R.string.reload, v -> reload());
        mTop.addView(mBack);
        mTop.addView(mForward);
        mTop.addView(mReload);

        LinearLayout box = Ui.row(this);
        box.setBackground(Ui.round(this, Tones.of(this, R.color.card), 22));
        Ui.pad(box, 6, 0, 6, 0);
        mLock = icon(R.drawable.lock, R.string.secure, v -> say(getString(safe() ? R.string.secure : R.string.not_secure)));
        box.addView(mLock, new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)));
        mAddress = new EditText(this);
        mAddress.setBackground(null);
        mAddress.setSingleLine(true);
        mAddress.setTextSize(15);
        mAddress.setTextColor(Tones.of(this, R.color.text));
        mAddress.setHintTextColor(Tones.of(this, R.color.soft));
        mAddress.setHint(R.string.address);
        mAddress.setSelectAllOnFocus(true);
        mAddress.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        mAddress.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        Ui.pad(mAddress, 6, 0, 6, 0);
        mAddress.setOnFocusChangeListener((v, has) -> {
            address();
            if (has) mAddress.selectAll(); else mSuggest.setVisibility(View.GONE);
        });
        mAddress.setOnEditorActionListener((v, action, event) -> {
            if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
            String words = mAddress.getText().toString().trim();
            if (!words.isEmpty()) load(address(words));
            return true;
        });
        mAddress.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (mAddress.hasFocus()) suggest(s.toString());
            }
        });
        box.addView(mAddress, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1));
        mTop.addView(box, Ui.margin(Ui.rest(), this, 4, 0, 4, 0));

        mCount = Ui.title(this, "1", 13);
        mCount.setGravity(Gravity.CENTER);
        mCount.setTextAlignment(View.TEXT_ALIGNMENT_GRAVITY);
        android.graphics.drawable.GradientDrawable border = new android.graphics.drawable.GradientDrawable();
        border.setCornerRadius(Ui.dp(this, 7));
        border.setStroke(Ui.dp(this, 2), Tones.of(this, R.color.text));
        mCount.setBackground(border);
        mCount.setTooltipText(getText(R.string.tabs));
        mCount.setFocusable(true);
        mCount.setOnClickListener(v -> tabs());
        mTop.addView(mCount, Ui.margin(new LinearLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 26)), this, 8, 0, 8, 0));
        mTop.addView(icon(R.drawable.more, R.string.menu, this::menu));
        column.addView(mTop, Ui.wide());

        mProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        mProgress.setProgressTintList(ColorStateList.valueOf(Tones.of(this, R.color.accent)));
        mProgress.setProgressBackgroundTintList(ColorStateList.valueOf(Tones.of(this, R.color.line)));
        column.addView(mProgress, new LinearLayout.LayoutParams(FILL, Ui.dp(this, 3)));

        FrameLayout middle = new FrameLayout(this);
        middle.addView(mPlace, new FrameLayout.LayoutParams(FILL, FILL));
        mSuggest = new ScrollView(this);
        mSuggest.setVisibility(View.GONE);
        mSuggest.setElevation(Ui.dp(this, 6));
        middle.addView(mSuggest, new FrameLayout.LayoutParams(FILL, FIT));
        mSay = Ui.text(this, "", 14, Tones.of(this, R.color.bg));
        mSay.setBackground(Ui.round(this, Tones.of(this, R.color.text), 14));
        mSay.setVisibility(View.GONE);
        mSay.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Ui.pad(mSay, 18, 12, 18, 12);
        FrameLayout.LayoutParams low = new FrameLayout.LayoutParams(FIT, FIT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        low.setMargins(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 20));
        middle.addView(mSay, low);
        column.addView(middle, new LinearLayout.LayoutParams(FILL, 0, 1));

        buildFind();
        column.addView(mFind, Ui.wide());
        mAll.addView(column, new FrameLayout.LayoutParams(FILL, FILL));
        Ui.insets(mAll);
        setContentView(mAll);
        fit();
    }

    /** What there is room for. */
    private void fit() {
        boolean wide = wide();
        mStripScroll.setVisibility(wide ? View.VISIBLE : View.GONE);
        mCount.setVisibility(wide ? View.GONE : View.VISIBLE);
        mForward.setVisibility(wide ? View.VISIBLE : View.GONE);
        mReload.setVisibility(wide ? View.VISIBLE : View.GONE);
    }

    @Override public void onConfigurationChanged(Configuration now) {
        super.onConfigurationChanged(now);
        fit();
        bar();
        if (mTab != null && mTab.url == null) show(mTab);
    }

    private boolean safe() {
        return mTab.url != null && mTab.url.startsWith("https://");
    }

    private void address() {
        String url = mTab == null || mTab.url == null ? "" : mTab.url;
        if (!mAddress.hasFocus() && !url.isEmpty()) {
            url = url.replaceFirst("^https?://(www\\.)?", "");
            if (url.endsWith("/") && url.indexOf('/') == url.length() - 1) url = url.substring(0, url.length() - 1);
        }
        if (!mAddress.getText().toString().equals(url)) mAddress.setText(url);
        // An address reads from left to right in every language.
        mAddress.setTextDirection(url.isEmpty() ? View.TEXT_DIRECTION_LOCALE : View.TEXT_DIRECTION_LTR);
        mAddress.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
    }

    /** Shows the state of the tab. */
    private String mShown;  // in the title of the window

    private void bar() {
        if (mTab == null) return;
        if (!mAddress.hasFocus()) address();
        boolean loads = mTab.progress < 100;
        mLock.setVisibility(mTab.url == null ? View.GONE : View.VISIBLE);
        mLock.setImageResource(safe() ? R.drawable.lock : R.drawable.info);
        mLock.setImageTintList(ColorStateList.valueOf(getColor(safe() ? R.color.good : R.color.bad)));
        mReload.setImageResource(loads ? R.drawable.stop : R.drawable.reload);
        mReload.setContentDescription(getText(loads ? R.string.stop : R.string.reload));
        boolean back = mTab.web != null && mTab.web.canGoBack() || mTab.url != null;
        mBack.setAlpha(back ? 1 : 0.35f);
        mForward.setAlpha(mTab.web != null && mTab.web.canGoForward() ? 1 : 0.35f);
        mProgress.setVisibility(loads ? View.VISIBLE : View.INVISIBLE);
        mProgress.setProgress(mTab.progress);
        mCount.setText(String.valueOf(mTabs.size()));
        mCount.setContentDescription(getText(R.string.tabs) + ": " + mTabs.size());
        setTitle(mTab.title == null || mTab.url == null ? getText(R.string.browser) : mTab.title);
        String now = mTab.url == null ? null : mTab.title;
        if (!java.util.Objects.equals(now, mShown)) {
            mShown = now;
            setTaskDescription(new android.app.ActivityManager.TaskDescription(now));
        }
        if (wide()) strip();
    }

    private String title(Tab tab) {
        return tab.url == null ? getString(R.string.new_tab) : tab.title == null || tab.title.isEmpty() ? Visits.host(tab.url) : tab.title;
    }

    private void strip() {
        mStrip.removeAllViews();
        for (Tab tab : mTabs) {
            boolean now = tab == mTab;
            LinearLayout chip = Ui.row(this);
            Ui.pad(chip, 12, 0, 4, 0);
            chip.setBackground(Ui.touch(this, now ? Tones.of(this, R.color.card) : Color.TRANSPARENT, 13));
            chip.setFocusable(true);
            chip.setSelected(now);
            chip.setOnClickListener(v -> show(tab));
            TextView name = Ui.line(Ui.text(this, title(tab), 13, Tones.of(this, now ? R.color.text : R.color.soft)), 1);
            if (now) name.setTypeface(Ui.MEDIUM);
            name.setTextDirection(View.TEXT_DIRECTION_ANY_RTL);
            chip.addView(name, new LinearLayout.LayoutParams(Ui.dp(this, 140), FIT));
            ImageView close = icon(R.drawable.stop, R.string.close_tab, v -> close(tab));
            int inside = Ui.dp(this, 8);
            close.setPadding(inside, inside, inside, inside);
            chip.addView(close, new LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 32)));
            mStrip.addView(chip, Ui.margin(new LinearLayout.LayoutParams(FIT, Ui.dp(this, 38)), this, 0, 0, 4, 0));
        }
        mStrip.addView(icon(R.drawable.plus, R.string.new_tab, v -> show(add(null))));
    }

    private final Runnable mQuiet = () -> mSay.setVisibility(View.GONE);

    private void say(CharSequence words) {
        mSay.setText(words);
        mSay.setVisibility(View.VISIBLE);
        mSay.removeCallbacks(mQuiet);
        mSay.postDelayed(mQuiet, 5000);
    }

    // ---------------------------------------------------------------- tabs
    private Tab add(String url) {
        Tab tab = new Tab();
        tab.url = url;
        mTabs.add(mTab == null ? mTabs.size() : mTabs.indexOf(mTab) + 1, tab);
        return tab;
    }

    /** Now the person sees this one, and only its questions. */
    private void front(Tab tab) {
        if (mTab == tab) return;
        if (mTab != null) {
            if (mTab.web != null) mTab.web.onPause();
            for (android.app.AlertDialog one : mTab.asks.values()) one.dismiss();
        }
        mTab = tab;
        if (tab != null) for (android.app.AlertDialog one : tab.asks.values()) one.show();
    }

    /** A page asks the person.  They see that together with the page, and not over another one. */
    private android.app.AlertDialog ask(Tab tab, Object about, android.app.AlertDialog.Builder question, int yesWord, Runnable yes, int noWord, Runnable no) {
        Runnable refused = () -> {
            if (tab.asks.remove(about) != null) no.run();
        };
        android.app.AlertDialog dialog = question.setPositiveButton(yesWord, (d, w) -> {
            if (tab.asks.remove(about) != null) yes.run();
        }).setNegativeButton(noWord, (d, w) -> refused.run()).setOnCancelListener(d -> refused.run()).create();
        take(tab, about);
        tab.asks.put(about, dialog);
        if (tab == mTab) dialog.show();
        return dialog;
    }

    /** The page does not want to know any more. */
    private static void take(Tab tab, Object about) {
        android.app.AlertDialog dialog = tab.asks.remove(about);
        if (dialog != null) dialog.dismiss();
    }

    private void show(Tab tab) {
        endFind();
        front(tab);
        mAddress.clearFocus();
        mPlace.removeAllViews();
        mStart = null;
        if (tab.url == null) {
            mStart = start();
            mPlace.addView(mStart, new FrameLayout.LayoutParams(FILL, FILL));
        } else {
            boolean first = tab.web == null;
            if (first) make(tab);
            mPlace.addView(tab.web, new FrameLayout.LayoutParams(FILL, FILL));
            tab.web.onResume();
            if (first) tab.web.loadUrl(tab.url);
            tab.web.requestFocus();
        }
        bar();
    }

    private void close(Tab tab) {
        int at = mTabs.indexOf(tab);
        mTabs.remove(tab);
        if (tab == mTab) {
            front(null);
            show(mTabs.isEmpty() ? add(null) : mTabs.get(Math.max(0, at - 1)));
        }
        if (tab.web != null) tab.web.destroy();
        bar();
    }

    private void load(String url) {
        mTab.url = url;
        mTab.title = null;
        mSuggest.setVisibility(View.GONE);
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(mAddress.getWindowToken(), 0);
        if (mTab.web == null || mTab.web.getParent() == null) {
            boolean old = mTab.web != null;
            show(mTab);
            if (old) mTab.web.loadUrl(url);
        } else {
            mAddress.clearFocus();
            mTab.web.loadUrl(url);
            mTab.web.requestFocus();
        }
        bar();
    }

    private void reload() {
        if (mTab.web == null) return;
        if (mTab.progress < 100) {
            mTab.web.stopLoading();
        } else {
            WebView web = mTab.web;
            WebView.clearClientCertPreferences(() -> web.post(web::reload));  // (whoever chose none, or the wrong one, is asked again)
        }
    }

    /** False: there is nothing to go back to. */
    private boolean back() {
        if (mTab.web != null && mTab.url != null && mTab.web.canGoBack()) {
            mTab.web.goBack();
            return true;
        }
        if (mTab.url == null) return false;
        if (mTab.web != null) mTab.web.destroy();
        mTab.web = null;
        mTab.url = mTab.title = null;
        mTab.progress = 100;
        show(mTab);
        return true;
    }

    /** An address, or a search for the words. */
    private static String address(String words) {
        if (words.matches("(?i)https?://\\S+")) return words;
        if (words.indexOf(' ') < 0 && (Patterns.WEB_URL.matcher(words).matches() || words.matches("(?i)localhost(:\\d+)?(/.*)?"))) {
            return (words.startsWith("localhost") ? "http://" : "https://") + words;
        }
        return "https://www.google.com/search?q=" + Uri.encode(words);
    }

    private String agent(boolean desktop) {
        // This is a browser and not a page inside of another app, so it says what Chrome does, and its own name.
        String agent = mAgent.replace("; wv", "").replace("Version/4.0 ", "").replaceAll(" Build/[^;)]*", "");
        if (desktop) agent = agent.replaceFirst("\\([^)]*\\)", "(Windows NT 10.0; Win64; x64)");
        if (desktop || getResources().getConfiguration().smallestScreenWidthDp >= 600) agent = agent.replace(" Mobile ", " ");
        return agent + " AndroidEngine/1";
    }

    private void make(Tab tab) {
        WebView web = tab.web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setSupportMultipleWindows(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setAllowFileAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setUserAgentString(agent(tab.desktop));
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        // (Its background stays white: a page that says nothing of colors is written for that, with black letters,
        // and one that knows the dark has its own.)
        web.setWebViewClient(new Client(tab));
        web.setWebChromeClient(new Chrome(tab));
        web.setDownloadListener((url, agent, disposition, type, length) -> download(web, url, agent, disposition, type));
        web.setFindListener((at, count, done) -> mFindCount.setText(count == 0 ? "0" : (at + 1) + "/" + count));
        web.setOnLongClickListener(v -> hold(web));
        web.addJavascriptInterface(new Printer(tab), "enginePrinter");
    }

    /** window.print() of a page does nothing in a WebView, so the page gets this one. */
    private static final String PRINTS = "if(window.enginePrinter)window.print=function(){enginePrinter.print()}";

    private final class Printer {
        private final Tab mOf;

        Printer(Tab tab) {
            mOf = tab;
        }

        @android.webkit.JavascriptInterface public void print() {
            runOnUiThread(() -> {
                if (mOf == mTab && hasWindowFocus()) BrowserActivity.this.print();
            });
        }
    }

    private android.print.PrintJob mPrints;

    private void print() {
        if (mTab.web == null) return;
        if (mPrints != null && !mPrints.isCompleted() && !mPrints.isFailed() && !mPrints.isCancelled()) return;  // one at a time
        String name = title(mTab).isEmpty() ? getString(R.string.new_tab) : title(mTab);
        mPrints = getSystemService(android.print.PrintManager.class).print(name, mTab.web.createPrintDocumentAdapter(name),
                new android.print.PrintAttributes.Builder().setMinMargins(new android.print.PrintAttributes.Margins(400, 400, 400, 400)).build());
    }

    private final class Client extends WebViewClient {
        private final Tab mOf;

        Client(Tab tab) {
            mOf = tab;
        }

        /** (Hears of forms that are sent too, which shouldOverrideUrlLoading does not.) */
        @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            if (request.isForMainFrame() && !request.isRedirect()) {
                mOf.touched = request.hasGesture();
                if (mOf.touched) mOf.sent = false;
            }
            return null;
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String scheme = String.valueOf(request.getUrl().getScheme());
            switch (scheme) {
                case "http": case "https":
                    return belongs(mOf, view, request);
                case "about": case "data": case "blob": case "javascript":
                    return false;
                default:
                    // (Without a touch too: whoever says yes on the telephone touches nothing here, and then the page calls the app.
                    // The person is asked then.)
                    if (!request.isForMainFrame() || mOf != mTab || mOf.asks.containsKey(OUTSIDE)) return true;
                    // A site that is asked by a touch may send on to the app, as those do where people say who they are.
                    // Android forgets the touch on the way.
                    boolean touched = request.hasGesture() || request.isRedirect() && mOf.touched;
                    if (touched || !String.valueOf(view.getUrl()).equals(mNoApps)) outside(mOf, view, request.getUrl().toString(), touched);
                    return true;
            }
        }

        @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
            if (mOf.url == null || !Visits.host(mOf.url).equals(Visits.host(url))) mOf.icon = null;
            mOf.url = url;
            mOf.progress = 5;
            view.evaluateJavascript(PRINTS, null);
            if (mOf == mTab) bar();
        }

        /** A router, or a site that wants a name before it shows anything. */
        @Override public void onReceivedHttpAuthRequest(WebView view, android.webkit.HttpAuthHandler handler, String host, String realm) {
            if (mOf != mTab || isFinishing()) {
                handler.cancel();
                return;
            }
            android.widget.LinearLayout all = Ui.column(BrowserActivity.this);
            Ui.pad(all, 22, 8, 22, 0);
            android.widget.EditText name = new android.widget.EditText(BrowserActivity.this), secret = new android.widget.EditText(BrowserActivity.this);
            name.setHint(R.string.user_name);
            name.setSingleLine();
            secret.setHint(R.string.password);
            secret.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            all.addView(name);
            all.addView(secret);
            boolean safe = String.valueOf(view.getUrl()).startsWith("https:");
            android.app.AlertDialog dialog = ask(mOf, handler, Ui.dialog(BrowserActivity.this).setMessage(getString(safe ? R.string.sign_in_to : R.string.sign_in_open, "\u2068" + host + "\u2069")).setView(all),
                    R.string.sign_in, () -> handler.proceed(name.getText().toString(), secret.getText().toString()), android.R.string.cancel, handler::cancel);
            name.requestFocus();  // (after a touch Android gives it to nobody: what is typed first would go nowhere)
            secret.setOnEditorActionListener((v, action, key) -> dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick());
        }

        /** The site wants a certificate that says who somebody is; the person chooses one of Windows. */
        @Override public void onReceivedClientCertRequest(WebView view, android.webkit.ClientCertRequest request) {
            if (mOf != mTab || isFinishing()) {
                request.ignore();
                return;
            }
            android.security.KeyChain.choosePrivateKeyAlias(BrowserActivity.this, alias -> {
                java.security.PrivateKey key = null;
                java.security.cert.X509Certificate[] all = null;
                try {
                    if (alias != null) {
                        key = android.security.KeyChain.getPrivateKey(BrowserActivity.this, alias);
                        all = android.security.KeyChain.getCertificateChain(BrowserActivity.this, alias);
                    }
                } catch (android.security.KeyChainException | InterruptedException e) {
                    android.util.Log.e("browser", "the certificate cannot be used", e);
                }
                java.security.PrivateKey own = key;
                java.security.cert.X509Certificate[] chain = all;
                // (Without one the site says what it wants to say then.)
                view.post(() -> {
                    if (own == null || chain == null) request.cancel(); else request.proceed(own, chain);
                });
            }, request.getKeyTypes(), request.getPrincipals(), request.getHost(), request.getPort(), null);
        }

        @Override public void doUpdateVisitedHistory(WebView view, String url, boolean again) {
            mOf.url = url;
            if (!again && url.startsWith("http")) mHistory.add(url, null);
            if (mOf == mTab) bar();
        }

        @Override public void onPageFinished(WebView view, String url) {
            mOf.progress = 100;
            view.evaluateJavascript(PRINTS, null);
            if (mOf == mTab) bar();
        }

        @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            handler.cancel();
            if (mOf == mTab) say(getString(R.string.bad_certificate, "\u2068" + Visits.host(error.getUrl()) + "\u2069"));
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            mOf.web = null;
            view.destroy();
            if (mOf == mTab && !mOf.failed) {
                mOf.failed = true;  // once: it may happen again and again
                show(mOf);
                say(getText(R.string.tab_stopped));
            }
            return true;
        }
    }

    private final class Chrome extends WebChromeClient {
        private final Tab mOf;

        Chrome(Tab tab) {
            mOf = tab;
        }

        @Override public void onProgressChanged(WebView view, int now) {
            mOf.progress = now;
            if (mOf == mTab) {
                mProgress.setProgress(now);
                if (now >= 100) bar();
            }
        }

        @Override public void onReceivedIcon(WebView view, android.graphics.Bitmap icon) {
            mOf.icon = icon;
        }

        @Override public void onReceivedTitle(WebView view, String title) {
            mOf.title = title;
            if (view.getUrl() != null) mHistory.name(view.getUrl(), title);
            if (mOf == mTab || wide()) bar();
        }

        @Override public boolean onCreateWindow(WebView view, boolean dialog, boolean touched, Message result) {
            if (!touched) return false;  // a window that nobody asked for
            Tab tab = add("about:blank");
            make(tab);
            ((WebView.WebViewTransport) result.obj).setWebView(tab.web);
            result.sendToTarget();
            // (Not through show(): the page comes by itself.)
            front(tab);
            mPlace.removeAllViews();
            mPlace.addView(tab.web, new FrameLayout.LayoutParams(FILL, FILL));
            tab.web.requestFocus();
            bar();
            return true;
        }

        @Override public void onCloseWindow(WebView view) {
            close(mOf);
        }

        @Override public void onShowCustomView(View view, CustomViewCallback callback) {
            if (mFull != null) {
                callback.onCustomViewHidden();
                return;
            }
            mFull = view;
            mFullEnds = callback;
            view.setBackgroundColor(Color.BLACK);
            mAll.addView(view, new FrameLayout.LayoutParams(FILL, FILL));
            WindowInsetsController bars = getWindow().getInsetsController();
            if (bars != null) bars.hide(WindowInsets.Type.systemBars());
        }

        @Override public void onHideCustomView() {
            endFull();
        }

        @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams wanted) {
            if (mFiles != null) mFiles.onReceiveValue(null);
            mFiles = callback;
            Intent intent = wanted.createIntent();
            List<String> types = new ArrayList<>();
            for (String one : wanted.getAcceptTypes()) {
                String type = one.startsWith(".") ? android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(one.substring(1)) : one;
                if (type != null && type.indexOf('/') > 0) types.add(type);
            }
            intent.setType(types.size() == 1 ? types.get(0) : "*/*");
            if (types.size() > 1) intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, wanted.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
            try {
                startActivityForResult(intent, FILES);
            } catch (ActivityNotFoundException e) {
                mFiles = null;
                return false;
            }
            return true;
        }

        @Override public void onPermissionRequest(PermissionRequest request) {
            StringBuilder names = new StringBuilder();
            for (String one : request.getResources()) {
                int word = one.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE) ? R.string.camera
                        : one.equals(PermissionRequest.RESOURCE_AUDIO_CAPTURE) ? R.string.microphone : 0;
                if (word != 0) names.append(names.length() == 0 ? "" : ", ").append(getText(word));
            }
            if (names.length() == 0 || mOf != mTab) {
                request.deny();
                return;
            }
            may(mOf, request, request.getOrigin().getHost(), names, () -> {
                mAsked = request;
                requestPermissions(needs(request), WEB_PERMISSION);
            }, request::deny);
        }

        @Override public void onPermissionRequestCanceled(PermissionRequest request) {
            take(mOf, request);
        }

        @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
            may(mOf, PLACE_PERMISSION, Visits.host(origin), getText(R.string.location), () -> {
                mPlaceAnswer = () -> callback.invoke(origin, granted(Manifest.permission.ACCESS_COARSE_LOCATION), false);
                requestPermissions(new String[] {Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION}, PLACE_PERMISSION);
            }, () -> callback.invoke(origin, false, false));
        }

        @Override public void onGeolocationPermissionsHidePrompt() {
            take(mOf, PLACE_PERMISSION);
        }
    }

    private static String[] needs(PermissionRequest request) {
        List<String> names = new ArrayList<>();
        for (String one : request.getResources()) {
            if (one.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) names.add(Manifest.permission.CAMERA);
            if (one.equals(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) names.add(Manifest.permission.RECORD_AUDIO);
        }
        return names.toArray(new String[0]);
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void may(Tab tab, Object about, String site, CharSequence what, Runnable yes, Runnable no) {
        ask(tab, about, Ui.dialog(this).setMessage(getString(R.string.may_use, "\u2068" + site + "\u2069", what)), R.string.allow, yes, R.string.block, no);
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (request == WEB_PERMISSION && mAsked != null) {
            List<String> give = new ArrayList<>();
            for (String one : mAsked.getResources()) {
                if (one.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE) && granted(Manifest.permission.CAMERA)
                        || one.equals(PermissionRequest.RESOURCE_AUDIO_CAPTURE) && granted(Manifest.permission.RECORD_AUDIO)) give.add(one);
            }
            if (give.isEmpty()) mAsked.deny(); else mAsked.grant(give.toArray(new String[0]));
            mAsked = null;
        }
        if (request == PLACE_PERMISSION && mPlaceAnswer != null) {
            mPlaceAnswer.run();
            mPlaceAnswer = null;
        }
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        if (request != FILES || mFiles == null) return;
        List<Uri> chosen = new ArrayList<>();
        if (code == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) chosen.add(clip.getItemAt(i).getUri());
            else if (data.getData() != null) chosen.add(data.getData());
        }
        mFiles.onReceiveValue(chosen.isEmpty() ? null : chosen.toArray(new Uri[0]));
        mFiles = null;
    }

    private void endFull() {
        if (mFull == null) return;
        mAll.removeView(mFull);
        mFull = null;
        mFullEnds.onCustomViewHidden();
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) bars.show(WindowInsets.Type.systemBars());
    }

    // ---------------------------------------------------------------- links and files
    /** An address for another app. */
    private static final String OUTSIDE = "outside";  // whether it may open: a page has one question at a time
    private String mNoApps;  // the page that got "no" for an answer, and may not ask again by itself

    /** The app that opens the addresses of this site (framework/java/engine/Links.java says which may), or null. */
    private android.content.pm.ActivityInfo app(String url) {
        android.content.pm.ResolveInfo found = url == null ? null : getPackageManager().resolveActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        return found == null || found.filter == null || found.filter.countDataAuthorities() == 0
                || found.activityInfo.packageName.equals(getPackageName()) ? null : found.activityInfo;
    }

    /**
     * An address of a site that is also an app: that opens, as at the end of signing in.  Only on the way that the person
     * began, by a touch here or in the app that sent them; and whoever is already at that site stays there.
     */
    private boolean belongs(Tab tab, WebView from, WebResourceRequest request) {
        if (!request.isForMainFrame() || tab != mTab) return false;
        if (!request.hasGesture() && !(request.isRedirect() && (tab.touched || tab.sent))) return false;
        android.content.pm.ActivityInfo app = app(request.getUrl().toString());
        if (app == null) return false;
        String here = from.getUrl();
        if (here != null && request.getUrl().getHost() != null && !here.equals(request.getUrl().toString())
                && request.getUrl().getHost().equals(Uri.parse(here).getHost())) return false;
        android.util.Log.i("browser", "an address of " + app.packageName + ": " + request.getUrl().getHost());
        startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl()).addCategory(Intent.CATEGORY_BROWSABLE)
                .setClassName(app.packageName, app.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        return true;
    }

    private void outside(Tab tab, WebView from, String url, boolean touched) {
        Intent intent;
        try {
            intent = url.startsWith("intent:") ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME) : new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        } catch (java.net.URISyntaxException e) {
            return;
        }
        // A page may name an app, but not a screen that the app keeps for itself.
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        intent.setComponent(null);
        intent.setSelector(null);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String instead = intent.getStringExtra("browser_fallback_url");
        intent.removeExtra("browser_fallback_url");
        Runnable go = () -> {
            try {
                startActivity(intent);
            } catch (ActivityNotFoundException | SecurityException e) {
                if (instead != null && instead.startsWith("http")) from.loadUrl(instead);
                else say(getText(R.string.no_app_for));
            }
        };
        if (getPackageManager().resolveActivity(intent, 0) == null) {  // nothing to ask about
            android.util.Log.w("browser", "a page calls an app that is not here: " + intent.getScheme());
            if (instead != null && instead.startsWith("http")) from.loadUrl(instead);
            else if (touched) say(getText(R.string.no_app_for));
            return;
        }
        android.util.Log.i("browser", "a page calls " + intent.getScheme() + (touched ? "" : ", and nobody touched it: the person is asked"));
        if (touched) {
            go.run();
            return;
        }
        ask(tab, OUTSIDE, Ui.dialog(this).setMessage(R.string.open_app_ask), R.string.open, go, R.string.cancel, () -> mNoApps = from.getUrl());
    }

    private void download(WebView web, String url, String agent, String disposition, String type) {
        String name = Fetch.name(url, disposition, type);
        Ui.dialog(this).setMessage(getString(R.string.download_ask, "\u2068" + name + "\u2069"))
                .setPositiveButton(R.string.save, (d, w) -> {
                    say(getString(R.string.download_start, "\u2068" + name + "\u2069"));
                    Fetch.start(web, url, agent, name, (file, error) -> {
                        if (isDestroyed()) return;
                        say(error == null ? getString(R.string.download_done, "\u2068" + file + "\u2069") : getString(R.string.download_failed, error));
                    });
                }).setNegativeButton(R.string.cancel, null).show();
    }

    /** A long press on a link or a picture. */
    private boolean hold(WebView web) {
        WebView.HitTestResult hit = web.getHitTestResult();
        int kind = hit.getType();
        String url = hit.getExtra();
        boolean picture = kind == WebView.HitTestResult.IMAGE_TYPE || kind == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE;
        if (url == null || !picture && kind != WebView.HitTestResult.SRC_ANCHOR_TYPE) return false;
        CharSequence[] words = {getText(R.string.open_new_tab), getText(R.string.copy_link), getText(R.string.share), getText(R.string.save_picture)};
        if (!picture) words = java.util.Arrays.copyOf(words, 3);
        Ui.dialog(this).setTitle(url.length() > 90 ? url.substring(0, 90) + "…" : url).setItems(words, (d, which) -> {
            switch (which) {
                case 0: show(add(url)); break;
                case 1: copy(url); break;
                case 2: share(url); break;
                default: download(web, url, web.getSettings().getUserAgentString(), null, picture && url.startsWith("data:") ? null : "image/*");
            }
        }).show();
        return true;
    }

    private void copy(String url) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("", url));
    }

    private void share(String url) {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null));
    }

    // ---------------------------------------------------------------- the menu and what it opens
    private void menu(View at) {
        PopupMenu menu = new PopupMenu(this, at);
        String url = mTab.url;
        item(menu, R.string.new_tab, () -> show(add(null)));
        if (!wide() && mTab.web != null) {
            if (mTab.web.canGoForward()) item(menu, R.string.go_forward, () -> mTab.web.goForward());
            item(menu, mTab.progress < 100 ? R.string.stop : R.string.reload, this::reload);
        }
        if (url != null) {
            boolean marked = mMarks.find(url) != null;
            item(menu, marked ? R.string.remove_bookmark : R.string.add_bookmark, () -> {
                if (marked) mMarks.remove(url); else mMarks.add(url, title(mTab));
                mMarks.save();
            });
        }
        item(menu, R.string.bookmarks, () -> list(R.string.bookmarks, mMarks));
        item(menu, R.string.history, () -> list(R.string.history, mHistory));
        if (url != null) {
            item(menu, R.string.find, this::find);
            android.view.MenuItem desktop = item(menu, R.string.desktop_site, () -> {
                mTab.desktop = !mTab.desktop;
                mTab.web.getSettings().setUserAgentString(agent(mTab.desktop));
                mTab.web.reload();
            });
            desktop.setCheckable(true);
            desktop.setChecked(mTab.desktop);
            if (mTab.web != null && url.startsWith("http")) {
                item(menu, R.string.add_home, () -> Site.add(this, mTab.web, url, title(mTab), mTab.icon, COLORS[Math.floorMod(Visits.host(url).hashCode(), COLORS.length)]));
            }
            item(menu, R.string.copy_link, () -> copy(url));
            item(menu, R.string.share, () -> share(url));
            item(menu, R.string.print, this::print);
            item(menu, R.string.open_in_windows, () -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).putExtra("engine.windows", true)));
        }
        item(menu, R.string.clear_history, this::clear);
        menu.show();
    }

    private android.view.MenuItem item(PopupMenu menu, int words, Runnable run) {
        android.view.MenuItem item = menu.getMenu().add(words);
        item.setOnMenuItemClickListener(i -> {
            run.run();
            return true;
        });
        return item;
    }

    private void clear() {
        Ui.dialog(this).setMessage(R.string.clear_history_ask).setPositiveButton(R.string.clear, (d, w) -> {
            mHistory.set(new ArrayList<>());
            mHistory.save();
            CookieManager.getInstance().removeAllCookies(null);
            WebStorage.getInstance().deleteAllData();
            for (Tab tab : mTabs) {
                if (tab.web == null) continue;
                tab.web.clearCache(true);
                tab.web.clearHistory();
            }
            if (mTab.url == null) show(mTab);
        }).setNegativeButton(R.string.cancel, null).show();
    }

    private ImageView letter(String url, float size) {
        String host = Visits.host(url);
        ImageView v = Ui.tile(this, R.drawable.globe, COLORS[Math.floorMod(host.hashCode(), COLORS.length)], size);
        String first = host.isEmpty() ? "" : host.substring(0, host.offsetByCodePoints(0, 1)).toUpperCase(java.util.Locale.ROOT);
        if (!first.isEmpty() && Character.isLetterOrDigit(first.codePointAt(0))) {
            v.setImageDrawable(new Letter(first));
            v.setPadding(0, 0, 0, 0);
        }
        return v;
    }

    /** One letter, in the middle. */
    static final class Letter extends android.graphics.drawable.Drawable {
        private final String mText;
        private final android.graphics.Paint mPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        Letter(String text) {
            mText = text;
            mPaint.setColor(Color.WHITE);
            mPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            mPaint.setTextAlign(android.graphics.Paint.Align.CENTER);
        }

        @Override public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect r = getBounds();
            mPaint.setTextSize(r.height() * 0.5f);
            canvas.drawText(mText, r.exactCenterX(), r.exactCenterY() - (mPaint.ascent() + mPaint.descent()) / 2, mPaint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    private View start() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout middle = Ui.row(this);
        middle.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        LinearLayout body = Ui.column(this);
        Ui.pad(body, 18, 34, 18, 30);
        ImageView globe = Ui.tile(this, R.drawable.globe, 0xFF4B6CF0, 72);
        LinearLayout.LayoutParams center = new LinearLayout.LayoutParams(Ui.dp(this, 72), Ui.dp(this, 72));
        center.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(globe, center);
        TextView search = Ui.text(this, getText(R.string.address), 16, Tones.of(this, R.color.soft));
        search.setBackground(Ui.touch(this, Tones.of(this, R.color.card), 26));
        search.setGravity(Gravity.CENTER_VERTICAL);
        search.setMinHeight(Ui.dp(this, 52));
        Ui.pad(search, 22, 0, 22, 0);
        search.setFocusable(true);
        search.setOnClickListener(v -> type());
        body.addView(search, Ui.margin(Ui.wide(), this, 0, 26, 0, 0));
        if (!mMarks.pages.isEmpty()) body.addView(tiles(R.string.bookmarks, mMarks));
        List<Visits.Page> recent = new ArrayList<>();
        List<String> hosts = new ArrayList<>();
        for (Visits.Page page : mHistory.pages) {
            if (hosts.contains(Visits.host(page.url)) || recent.size() == 6) continue;
            hosts.add(Visits.host(page.url));
            recent.add(page);
        }
        if (!recent.isEmpty()) {
            body.addView(Ui.heading(this, getText(R.string.recent)));
            LinearLayout card = Ui.card(this);
            for (Visits.Page page : recent) card.addView(line(page, null), Ui.wide());
            body.addView(card, Ui.wide());
        }
        int width = getResources().getDisplayMetrics().widthPixels;
        middle.addView(body, new LinearLayout.LayoutParams(Math.min(width, Ui.dp(this, 660)), FIT));
        scroll.addView(middle);
        return scroll;
    }

    private View tiles(int words, Visits of) {
        LinearLayout all = Ui.column(this);
        all.addView(Ui.heading(this, getText(words)));
        int columns = Math.max(4, Math.min(7, getResources().getConfiguration().screenWidthDp / 88));
        LinearLayout row = null;
        for (int i = 0; i < Math.min(of.pages.size(), columns * 2); i++) {
            Visits.Page page = of.pages.get(i);
            if (i % columns == 0) {
                row = Ui.row(this);
                row.setWeightSum(columns);
                all.addView(row, Ui.wide());
            }
            LinearLayout cell = Ui.column(this);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setBackground(Ui.touch(this, Color.TRANSPARENT, 16));
            Ui.pad(cell, 4, 10, 4, 10);
            cell.addView(letter(page.url, 48));
            TextView name = Ui.line(Ui.text(this, page.title, 12, Tones.of(this, R.color.text)), 1);
            name.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            cell.addView(name, Ui.margin(Ui.wide(), this, 0, 6, 0, 0));
            cell.setFocusable(true);
            cell.setOnClickListener(v -> load(page.url));
            row.addView(cell, Ui.rest());
        }
        return all;
    }

    private LinearLayout line(Visits.Page page, View end) {
        return Ui.item(this, letter(page.url, 36), page.title, "\u2066" + Visits.host(page.url) + "\u2069", end, v -> {
            closePanel();
            load(page.url);
        });
    }

    private void type() {
        mAddress.requestFocus();
        mAddress.selectAll();
        getSystemService(InputMethodManager.class).showSoftInput(mAddress, 0);
    }

    private void suggest(String words) {
        List<Visits.Page> pages = mMarks.like(words, 3);
        for (Visits.Page page : mHistory.like(words, 6)) {
            boolean same = false;
            for (Visits.Page other : pages) same |= other.url.equals(page.url);
            if (!same && pages.size() < 6) pages.add(page);
        }
        String now = mTab.url;
        pages.removeIf(page -> page.url.equals(now));
        mSuggest.removeAllViews();
        if (pages.isEmpty() || words.equals(now)) {
            mSuggest.setVisibility(View.GONE);
            return;
        }
        LinearLayout card = Ui.column(this);
        card.setBackgroundColor(Tones.of(this, R.color.card));
        for (Visits.Page page : pages) card.addView(line(page, null), Ui.wide());
        mSuggest.addView(card);
        mSuggest.setVisibility(View.VISIBLE);
    }

    /** A screen over the page, with a bar. */
    private LinearLayout panel(int words, View extra) {
        closePanel();
        LinearLayout all = Ui.column(this);
        all.setBackgroundColor(Tones.of(this, R.color.bg));
        all.setClickable(true);
        LinearLayout bar = Ui.row(this);
        Ui.pad(bar, 8, 10, 12, 6);
        bar.addView(icon(R.drawable.back, R.string.close, v -> closePanel()));
        bar.addView(Ui.line(Ui.title(this, getText(words), 21), 1), Ui.margin(Ui.rest(), this, 6, 0, 0, 0));
        if (extra != null) bar.addView(extra);
        all.addView(bar, Ui.wide());
        ScrollView scroll = new ScrollView(this);
        LinearLayout middle = Ui.row(this), body = Ui.column(this);
        middle.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        Ui.pad(body, 16, 4, 16, 28);
        int width = getResources().getDisplayMetrics().widthPixels;
        middle.addView(body, new LinearLayout.LayoutParams(Math.min(width, Ui.dp(this, 720)), FIT));
        scroll.addView(middle);
        all.addView(scroll, new LinearLayout.LayoutParams(FILL, 0, 1));
        mPanel = all;
        mAddress.clearFocus();
        mAll.addView(all, new FrameLayout.LayoutParams(FILL, FILL));
        return body;
    }

    private boolean closePanel() {
        if (mPanel == null) return false;
        mAll.removeView(mPanel);
        mPanel = null;
        return true;
    }

    private void list(int words, Visits of) {
        LinearLayout body = panel(words, null);
        if (of.pages.isEmpty()) {
            TextView none = Ui.text(this, getText(R.string.empty_list), 15, Tones.of(this, R.color.soft));
            Ui.pad(none, 6, 30, 6, 0);
            body.addView(none);
            return;
        }
        LinearLayout card = null;
        String day = null;
        java.text.DateFormat days = java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG);
        for (Visits.Page page : of.pages.subList(0, Math.min(200, of.pages.size()))) {
            String on = of == mHistory ? days.format(new java.util.Date(page.time)) : "";
            if (card == null || !on.equals(day)) {
                if (!on.isEmpty()) body.addView(Ui.heading(this, on));
                card = Ui.card(this);
                body.addView(card, Ui.wide());
                day = on;
            }
            LinearLayout in = card;
            View[] line = new View[1];
            line[0] = line(page, icon(R.drawable.stop, R.string.delete, v -> {
                of.remove(page.url);
                of.save();
                in.removeView(line[0]);
            }));
            card.addView(line[0], Ui.wide());
        }
    }

    private void tabs() {
        LinearLayout body = panel(R.string.tabs, icon(R.drawable.plus, R.string.new_tab, v -> {
            closePanel();
            show(add(null));
        }));
        for (Tab tab : new ArrayList<>(mTabs)) {
            LinearLayout card = Ui.card(this);
            if (tab == mTab) card.setBackground(Ui.round(this, Tones.of(this, R.color.accent_soft), 20));
            LinearLayout line = Ui.item(this, tab.url == null ? Ui.tile(this, R.drawable.plus, 0xFF55607A, 40) : letter(tab.url, 40), title(tab),
                    tab.url == null ? null : "\u2066" + Visits.host(tab.url) + "\u2069", icon(R.drawable.stop, R.string.close_tab, v -> {
                        close(tab);
                        tabs();
                    }), v -> {
                        closePanel();
                        show(tab);
                    });
            line.setBackground(Ui.touch(this, Color.TRANSPARENT, 20));
            card.addView(line, Ui.wide());
            body.addView(card, Ui.margin(Ui.wide(), this, 0, 5, 0, 5));
        }
    }

    // ---------------------------------------------------------------- finding words
    private void buildFind() {
        mFind = Ui.row(this);
        mFind.setBackgroundColor(Tones.of(this, R.color.card));
        Ui.pad(mFind, 14, 4, 6, 4);
        mFindText = new EditText(this);
        mFindText.setBackground(null);
        mFindText.setSingleLine(true);
        mFindText.setTextSize(15);
        mFindText.setTextColor(Tones.of(this, R.color.text));
        mFindText.setHintTextColor(Tones.of(this, R.color.soft));
        mFindText.setHint(R.string.find);
        mFindText.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        mFindText.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (mTab != null && mTab.web != null && mFind.getVisibility() == View.VISIBLE) mTab.web.findAllAsync(s.toString());
            }
        });
        mFindText.setOnEditorActionListener((v, action, event) -> {
            if ((event == null || event.getAction() == KeyEvent.ACTION_DOWN) && mTab.web != null) mTab.web.findNext(true);
            return true;
        });
        mFind.addView(mFindText, new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1));
        mFindCount = Ui.text(this, "", 13, Tones.of(this, R.color.soft));
        mFind.addView(mFindCount, Ui.margin(new LinearLayout.LayoutParams(FIT, FIT), this, 6, 0, 6, 0));
        mFind.addView(icon(R.drawable.up, R.string.previous, v -> { if (mTab.web != null) mTab.web.findNext(false); }));
        mFind.addView(icon(R.drawable.down, R.string.next, v -> { if (mTab.web != null) mTab.web.findNext(true); }));
        mFind.addView(icon(R.drawable.stop, R.string.close, v -> endFind()));
        mFind.setVisibility(View.GONE);
    }

    private void find() {
        if (mTab.web == null) return;
        mFind.setVisibility(View.VISIBLE);
        mFindText.requestFocus();
        mFindText.selectAll();
        getSystemService(InputMethodManager.class).showSoftInput(mFindText, 0);
    }

    private boolean endFind() {
        if (mFind.getVisibility() != View.VISIBLE) return false;
        mFind.setVisibility(View.GONE);
        mFindText.setText("");
        mFindCount.setText("");
        if (mTab != null && mTab.web != null) mTab.web.clearMatches();
        return true;
    }

    // ---------------------------------------------------------------- keys
    @Override public void onBackPressed() {
        if (mFull != null) {
            endFull();
            return;
        }
        if (closePanel() || endFind()) return;
        if (mAddress.hasFocus() && mTab.web != null) {
            mAddress.clearFocus();
            mTab.web.requestFocus();
            return;
        }
        if (!back()) moveTaskToBack(true);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int key = e.getKeyCode();
        boolean control = e.isCtrlPressed(), known = true;
        Runnable run = null;
        if (control && key == KeyEvent.KEYCODE_T) run = () -> show(add(null));
        else if (control && key == KeyEvent.KEYCODE_W) run = () -> close(mTab);
        else if (control && key == KeyEvent.KEYCODE_L) run = this::type;
        else if (control && key == KeyEvent.KEYCODE_F) run = this::find;
        else if (control && key == KeyEvent.KEYCODE_R || key == KeyEvent.KEYCODE_F5) run = this::reload;
        else if (control && key == KeyEvent.KEYCODE_H) run = () -> list(R.string.history, mHistory);
        else if (control && key == KeyEvent.KEYCODE_TAB) {
            int n = mTabs.size(), at = mTabs.indexOf(mTab);
            run = () -> show(mTabs.get(Math.floorMod(at + (e.isShiftPressed() ? -1 : 1), n)));
        } else if (e.isAltPressed() && key == KeyEvent.KEYCODE_DPAD_LEFT) run = this::back;
        else if (e.isAltPressed() && key == KeyEvent.KEYCODE_DPAD_RIGHT) run = () -> { if (mTab.web != null) mTab.web.goForward(); };
        else known = false;
        if (!known) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) run.run();
        return true;
    }

    // ---------------------------------------------------------------- its life
    @Override protected void onPause() {
        super.onPause();
        List<Visits.Page> open = new ArrayList<>();
        int at = 0;
        for (Tab tab : mTabs) {
            if (tab.url == null || !tab.url.startsWith("http")) continue;
            if (tab == mTab) at = open.size();
            open.add(new Visits.Page(tab.url, tab.title, 0));
        }
        mOpen.set(open);
        mOpen.save();
        mHistory.save();
        getPreferences(MODE_PRIVATE).edit().putInt("tab", at).apply();
        CookieManager.getInstance().flush();
    }

    @Override protected void onDestroy() {
        for (Tab tab : mTabs) if (tab.web != null) tab.web.destroy();
        super.onDestroy();
    }
}
