// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.WindowManagerGlobal;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.TextView;

import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A test that uses an app by itself: touches what can be touched, each thing as
 * rarely as possible, writes into text fields, scrolls and goes back.  A crash
 * then says in the log what was touched last.
 */
final class Explore {
    private static final int PAUSE = 450, MOST_PICTURES = 8;
    /** What only a person may decide: agreements, money, calls, to delete an account, and to leave the app. */
    private static final Pattern NEVER = Pattern.compile("(?i).*(\\bagree|\\baccept|\\bconsent|\\bbuy\\b|purchase"
            + "|\\bexit\\b|\\bquit\\b|יציאה מהאפליקציה|\\bpay\\b|\\border\\b|donat|subscri|\\bcall\\b|delete (my )?account|מסכי|הסכמ|לאשר את התנאים|קני|רכיש|תשלום"
            + "|לשלם|הזמנה|תרומ|לתרום|מינוי|חייג|להתקשר|מחיקת חשבון).*", Pattern.DOTALL);

    /** Where such buttons are now: a touch of some place in a view must not meet them either. */
    private static final List<Rect> sNever = new ArrayList<>();

    private static final class Target {
        String name;
        float x, y;
        EditText editor;
        boolean text, writes;  // the exploring may write there; it is a place for text at all
    }

    private final Map<String, Integer> mTouched = new HashMap<>();
    private final Set<String> mScreens = new HashSet<>();
    /** What was touched on which screen, with what was chosen there: "next" is another thing on each page. */
    private final Set<String> mTried = new HashSet<>();
    private final String mPictures;
    private long mEnd;
    private final int mSeconds;
    private final Runnable mDone;
    private int mCount, mPictureCount, mBack;
    static boolean sWorks;

    /** @param how seconds, and where to put pictures: "30:/data/apps/name-x" */
    static void run(String how, Runnable done) {
        String[] parts = how.split(":", 2);
        sWorks = true;
        Device.Marks.read();
        new Explore(Integer.parseInt(parts[0]), parts.length > 1 ? parts[1] : null, done).step();
    }

    private Explore(int seconds, String pictures, Runnable done) {
        mSeconds = seconds;
        mEnd = SystemClock.uptimeMillis() + seconds * 1000L;
        mPictures = pictures;
        mDone = done;
    }

    private long mTold;
    private Map<String, Long> mSizes;
    private int mMeasured;

    private static Explore sMeasured;

    /** The step "memory": the same for an app that nobody touches, or between two parts of a test. */
    static void measure() {
        if (sMeasured == null) sMeasured = new Explore(0, null, null);
        sMeasured.memory();
    }

    /** In a long run: what became larger since the beginning, by what is in the memory. */
    private void memory() {
        for (int i = 0; i < 2; i++) {  // (what belongs to an object that is gone is given back on another thread)
            System.gc();
            System.runFinalization();
            SystemClock.sleep(300);
        }
        Map<String, Long> sizes = new HashMap<>();
        for (Class<?> one : new Class<?>[] {android.app.Activity.class, View.class, android.graphics.Bitmap.class, android.graphics.RenderNode.class,
                android.graphics.HardwareRenderer.class, android.view.Surface.class, android.view.SurfaceControl.class, WebView.class, android.graphics.Paint.class,
                android.graphics.Typeface.class, android.graphics.drawable.Drawable.class, android.content.res.AssetManager.class, Thread.class}) {
            sizes.put("#" + one.getSimpleName(), instances(one));
        }
        natives(sizes);
        mapped(sizes);
        Runtime machine = Runtime.getRuntime();
        sizes.put("(java objects)", (machine.totalMemory() - machine.freeMemory()) >> 10);
        sizes.put("(native objects)", android.os.Debug.getNativeHeapAllocatedSize() >> 10);
        sizes.put("(all)", android.os.Debug.getPss());
        try {  // (with what Windows' own parts hold: OpenGL, sound, the windows)
            for (String line : java.nio.file.Files.readAllLines(java.nio.file.Paths.get("/proc/self/status"))) {
                if (line.startsWith("VmData:")) sizes.put("(private, says Windows)", Long.parseLong(line.replaceAll("[^0-9]", "")));
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        if (mMeasured++ < 2) mSizes = sizes;  // (at the beginning everything is new)
        List<String> names = new ArrayList<>(sizes.keySet());
        names.sort(java.util.Comparator.comparingLong(one -> mSizes.getOrDefault(one, 0L) - sizes.get(one)));
        StringBuilder all = new StringBuilder("memory after " + mCount + " touches, " + WindowManagerGlobal.getInstance().getWindowViews().size() + " windows:");
        // What may be written is promised by Windows from the start, though most of it is never used: "=" before its name.
        List<String> promised = new ArrayList<>(names);
        promised.removeIf(one -> !one.startsWith("="));
        promised.sort(java.util.Comparator.comparingLong(one -> -sizes.get(one)));
        names.removeIf(one -> one.startsWith("#") || one.startsWith("(large") || one.startsWith("(place") || one.startsWith("="));
        for (String one : names.subList(0, Math.min(14, names.size()))) {
            all.append("\n  ").append(one).append(' ').append(sizes.get(one)).append(" KB, more by ").append(sizes.get(one) - mSizes.getOrDefault(one, 0L));
        }
        names.sort(java.util.Comparator.comparingLong(one -> -sizes.get(one)));
        all.append("\n  largest:");
        for (String one : names.subList(0, Math.min(16, names.size()))) all.append(' ').append(one).append(' ').append(sizes.get(one)).append(';');
        List<String> large = new ArrayList<>(sizes.keySet());
        large.removeIf(one -> !one.startsWith("(place of "));
        large.sort(java.util.Comparator.comparingLong(one -> -Long.parseLong(one.split(" ")[2])));
        all.append("\n  large places:");
        for (String one : large.subList(0, Math.min(14, large.size()))) all.append(' ').append(one).append(" x").append(sizes.get(one)).append(';');
        all.append("\n  promised:");
        for (String one : promised.subList(0, Math.min(10, promised.size()))) {
            all.append(' ').append(one.substring(1)).append(' ').append(sizes.get(one)).append(" (").append(sizes.get(one) - mSizes.getOrDefault(one, 0L)).append(");");
        }
        // What the process has of files for itself alone, by the folder and the kind of the file.
        Map<String, Long> copies = new HashMap<>();
        long whole = 0;
        for (Map.Entry<String, Long> one : sizes.entrySet()) {
            String name = one.getKey();
            if (name.startsWith("=")) whole += one.getValue();
            if (!name.startsWith("/")) continue;
            int second = name.indexOf('/', name.indexOf('/', 1) + 1), dot = name.lastIndexOf('.');
            copies.merge((second < 0 ? name : name.substring(0, second)) + (dot > second ? " *" + name.substring(dot) : ""), one.getValue(), Long::sum);
        }
        List<String> kinds = new ArrayList<>(copies.keySet());
        kinds.sort(java.util.Comparator.comparingLong(one -> -copies.get(one)));
        all.append("\n  copies of files:");
        for (String one : kinds.subList(0, Math.min(14, kinds.size()))) all.append(' ').append(one).append(' ').append(copies.get(one)).append(';');
        all.append("\n  may be written, in all: ").append(whole).append(" KB, and the heap has ").append(machine.maxMemory() >> 20).append(" MB at most");
        all.append("\n  objects: layers ").append(Layers.count());
        sizes.forEach((one, count) -> {
            if (one.startsWith("#") || one.startsWith("(large")) all.append(' ').append(one.substring(1)).append(' ').append(count).append(" (").append(count - mSizes.getOrDefault(one, 0L)).append(')');
        });
        // The threads, by their names without numbers: those of which there are several.
        Map<String, Integer> threads = new java.util.TreeMap<>();
        java.io.File[] tasks = new java.io.File("/proc/self/task").listFiles();
        for (java.io.File task : tasks == null ? new java.io.File[0] : tasks) {
            try {
                threads.merge(new String(java.nio.file.Files.readAllBytes(new java.io.File(task, "comm").toPath()),
                        java.nio.charset.StandardCharsets.UTF_8).trim().replaceAll("[0-9]+", "#"), 1, Integer::sum);
            } catch (java.io.IOException e) {
                threads.merge("(ended)", 1, Integer::sum);
            }
        }
        all.append("\n  threads:");
        threads.forEach((one, count) -> {
            if (count > 1) all.append(' ').append(one).append(" x").append(count).append(';');
        });
        // And where those of Java wait, by what kind of thread they are and the last calls that say something.
        Map<String, Integer> places = new java.util.TreeMap<>();
        Thread.getAllStackTraces().forEach((thread, calls) -> {
            StringBuilder place = new StringBuilder(thread.getClass().getName());
            int told = 0;
            for (StackTraceElement call : calls) {
                String type = call.getClassName();
                if (type.equals("java.lang.Object") || type.equals("java.lang.Thread") || type.startsWith("java.util.concurrent.locks.") || type.contains(".Unsafe")) continue;
                if (told++ < 4) place.append(" < ").append(type).append('.').append(call.getMethodName());
            }
            places.merge(place.toString(), 1, Integer::sum);
        });
        places.forEach((one, count) -> {
            if (count > 2) all.append("\n  waiting x").append(count).append(": ").append(one);
        });
        Native.tellMemory();
        Native.giveBack();
        Map<String, Long> after = new HashMap<>();
        mapped(after);
        String free = "[anon:scudo:primary]";
        all.append("\n  given back when asked: ").append(free).append(' ').append(sizes.get(free)).append(" KB, then ").append(after.get(free)).append(" KB");
        Native.tellMemory();
        Main.OUT.println(all);
        Main.OUT.flush();
    }

    /** What is in the memory and belongs to this process alone, by the name of its place. */
    private static void mapped(Map<String, Long> sizes) {
        String name = "", may = "";
        try {
            for (String line : java.nio.file.Files.readAllLines(java.nio.file.Paths.get("/proc/self/smaps"))) {
                // (no regular expression: each one is native memory of its own, and there are 100,000 lines)
                java.util.StringTokenizer words = new java.util.StringTokenizer(line);
                String first = words.nextToken();
                if (first.equals("Size:")) {
                    String size = words.nextToken();
                    if (may.startsWith("rw") && may.endsWith("p")) {
                        sizes.merge("=" + name, Long.parseLong(size), Long::sum);
                        if (Long.parseLong(size) >= 32768) sizes.merge("(place of " + size + " KB, " + name + ")", 1L, Long::sum);
                    }
                    if (name.equals("[anon:scudo:secondary]")) sizes.merge("(large pieces of " + size + " KB)", 1L, Long::sum);  // (each has a place of its own)
                } else if (first.equals("Private_Dirty:")) {
                    sizes.merge(name, Long.parseLong(words.nextToken()), Long::sum);
                } else if (first.contains("-")) {
                    may = words.nextToken();
                    for (int i = 0; i < 3; i++) words.nextToken();
                    name = words.hasMoreTokens() ? words.nextToken() : "without a name";
                }
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** How many objects of a class there are, those of its subclasses too. */
    private static long instances(Class<?> one) {
        try {
            return dalvik.system.VMDebug.countInstancesOfClasses(new Class[] {one}, true)[0];
        } catch (RuntimeException e) {
            throw new IllegalStateException(one.getName(), e);
        }
    }

    /** What native code holds, by the size of one piece, as Android's allocator says it. */
    private static void natives(Map<String, Long> sizes) {
        java.io.File file = new java.io.File(android.app.ActivityThread.currentApplication().getCacheDir(), "engine-memory.xml");
        try {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
                android.os.Debug.dumpNativeMallocInfo(out.getFD());
            }
            java.util.regex.Matcher piece = java.util.regex.Pattern.compile("<alloc size=\"(\\d+)\" count=\"(\\d+)\"")
                    .matcher(new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8));
            long all = 0;
            while (piece.find()) {
                long part = Long.parseLong(piece.group(1)) * Long.parseLong(piece.group(2));
                all += part;
                sizes.put("(pieces of " + piece.group(1) + " bytes)", part >> 10);
            }
            sizes.put("(pieces of all sizes)", all >> 10);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        } finally {
            file.delete();
        }
    }

    /**
     * All windows, those in front last.  A dialog that an activity shows while it is made is there
     * before the window of the activity itself, and is in front of it all the same.
     */
    private static List<View> windows() {
        List<View> all = new ArrayList<>((List<View>) WindowManagerGlobal.getInstance().getWindowViews());
        Map<View, Integer> places = new HashMap<>();
        for (int i = 0; i < all.size(); i++) {
            WindowManager.LayoutParams mine = (WindowManager.LayoutParams) all.get(i).getLayoutParams();
            int place = 2 * i + 1;
            for (int j = i + 1; j < all.size(); j++) {
                WindowManager.LayoutParams other = (WindowManager.LayoutParams) all.get(j).getLayoutParams();
                if (other.type == WindowManager.LayoutParams.TYPE_BASE_APPLICATION && mine.type > other.type
                        && other.token != null && other.token == mine.token) place = 2 * j + 2;
            }
            places.put(all.get(i), place);
        }
        all.sort(java.util.Comparator.comparing(places::get));
        return all;
    }

    private void step() {
        if (mCount == 0) mEnd = SystemClock.uptimeMillis() + mSeconds * 1000L;  // (it has only looked so far, and maybe waited for an app that is busy)
        long late = SystemClock.uptimeMillis() - mEnd;
        if (late < 6000 && Desktop.there() && Activities.sThis.minimized()) {
            // "Back" on its first screen put it away, as on a phone, and what is not seen cannot be touched: whoever uses it opens it again.
            Main.step("it was put away, and is taken to the front again");
            Desktop.front();
            Main.handler().postDelayed(this::step, 3 * PAUSE);
            return;
        }
        if (late > 0) {
            Main.OUT.println("explored: " + mCount + " touches, " + mTouched.size() + " things, " + mScreens.size() + " screens in " + mSeconds + " seconds");
            Main.OUT.flush();
            sWorks = false;
            if (mPictures != null) picture();  // where it came to: an app that draws everything itself has only one screen by its views
            if (mTouched.isEmpty() && Main.sVerbose) Watch.tell("the app shows nothing to touch");
            mDone.run();
            return;
        }
        if (mSeconds >= 300 && SystemClock.uptimeMillis() > mTold) {
            mTold = SystemClock.uptimeMillis() + 120_000;
            memory();
        }
        View top = null;
        for (View v : windows()) if (v.isShown() && v.getWidth() > 0) top = v;
        Activity front = Activities.front();
        String screen = front == null ? "" : front.getClass().getSimpleName();
        List<Target> all = new ArrayList<>();
        sNever.clear();
        if (top != null) collect(top, screen + "/", all, 0);
        if (top != null) errors(top, top);
        if (top != null && all.isEmpty()) {  // it draws everything itself, and finds out itself what was touched
            Rect place = new Rect();
            top.getGlobalVisibleRect(place);
            for (int i = 0; i < 9; i++) {
                int x = place.left + place.width() * (1 + i % 3 * 2) / 6, y = place.top + place.height() * (1 + i / 3 * 2) / 6;
                add(all, screen + "/place" + i, null, new Rect(x - 4, y - 4, x + 4, y + 4), false);
            }
        }
        StringBuilder names = new StringBuilder(screen);
        for (Target t : all) names.append(t.name);
        names.append(" look ").append(look());  // (a game, a page of the web or an introduction has the same parts on all its screens)
        mMoves = false;
        if (mStill < 3) {  // what changes with no touch at all is no other screen
            mStill++;
            mMoves = true;
            Main.handler().postDelayed(this::step, PAUSE);
            return;
        }
        if (mScreens.add(names.toString()) && mPictures != null && mPictureCount < MOST_PICTURES && mCount % 3 == 0) picture();

        Target best = null;
        int least = Integer.MAX_VALUE;
        for (Target t : all) {
            int n = mTouched.getOrDefault(t.name, 0);
            if (n < least) {
                least = n;
                best = t;
            }
        }
        StringBuilder chosen = new StringBuilder(names);
        if (top != null) chosen(top, chosen);
        for (Target t : all) {
            if (least == 0 || mTouched.get(t.name) >= 4 || mTried.contains(t.name + " on " + chosen)) continue;
            best = t;
            least = 0;
        }
        mCount++;
        if (best == null || least > 0 && mBack < 2) {  // all known here
            mBack++;
            if (mCount % 3 == 0) {
                swipe();
            } else {
                // Behind the last screen the app may end, and this test with it: so what was done is told before.
                Main.OUT.println("explored so far: " + mTouched.values().stream().mapToInt(Integer::intValue).sum() + " touches, "
                        + mTouched.size() + " things, " + mScreens.size() + " screens, nothing new here; back");
                Main.OUT.flush();
                Main.step("explore: back");
                key(KeyEvent.KEYCODE_BACK);
                // (An app that goes with this ends before anything else of it is touched.)
                Main.handler().postDelayed(this::step, 3 * PAUSE);
            }
            return;
        }
        mBack = 0;
        mTouched.merge(best.name, 1, Integer::sum);
        mTried.add(best.name + " on " + chosen);
        Main.step("explore: " + best.name);
        float x = best.x, y = best.y;
        Windows.touch(MotionEvent.ACTION_DOWN, x, y, SystemClock.uptimeMillis());
        Main.handler().postDelayed(() -> Windows.touch(MotionEvent.ACTION_UP, x, y, SystemClock.uptimeMillis()), 50);
        if (best.text) {
            EditText editor = best.editor;
            Main.handler().postDelayed(() -> {
                for (char c : "שלום abc 12".toCharArray()) {
                    // The tap or an earlier character can redirect focus to a different field.
                    if (editor != null && (!editor.isFocused() || !editor.hasWindowFocus() || !editor.isShown()
                            || !editor.isEnabled() || !mayType(editor.getInputType()))) {
                        Main.step("skipped typing after editor changed");
                        return;
                    }
                    Windows.type(c, SystemClock.uptimeMillis());
                }
            }, 250);
        }
        Main.handler().postDelayed(this::step, PAUSE);
    }

    /** What is chosen in this window. */
    private static void chosen(View v, StringBuilder all) {
        if (!v.isShown()) return;
        if (v instanceof android.widget.Checkable) all.append(((android.widget.Checkable) v).isChecked() ? '+' : '-');
        for (int i = 0; v instanceof ViewGroup && i < ((ViewGroup) v).getChildCount(); i++) chosen(((ViewGroup) v).getChildAt(i), all);
    }

    /** For a web page that looks wrong: its canvases, whether it has WebGL, and what it loaded. */
    static void web() {
        String script = "(() => {"
                + "const all = [...document.querySelectorAll('canvas')].map(k => {"
                + "  const r = k.getBoundingClientRect(); let middle;"
                + "  try { const x = k.getContext('2d'); middle = x ? [...x.getImageData(k.width / 2, k.height / 2, 1, 1).data].join() : 'not 2d' }"
                + "  catch (e) { middle = e.name }"
                + "  return k.width + 'x' + k.height + ' at ' + [r.x, r.y, r.width, r.height].map(Math.round) + ', the middle is ' + middle });"
                + "let why = 'none'; const k = document.createElement('canvas');"
                + "k.addEventListener('webglcontextcreationerror', e => why = 'none: ' + e.statusMessage);"
                + "const g = k.getContext('webgl');"
                + "const got = performance.getEntriesByType('resource').map(e => e.name.slice(0, 100) + ' ' + e.responseStatus + ' ' + e.decodedBodySize);"
                + "return [location.href, innerWidth + 'x' + innerHeight + ' of ' + devicePixelRatio, document.readyState,"
                + "  document.querySelectorAll('*').length + ' elements', 'WebGL: ' + (g ? g.getParameter(g.VERSION) : why),"
                + "  ...all, got.length + ' files', ...got.slice(-30)].join('\\n') })()";
        for (Object root : android.view.inspector.WindowInspector.getGlobalWindowViews()) web((View) root, script);
    }

    private static void web(View v, String script) {
        if (v instanceof WebView) {
            // (Its answer is a string of JavaScript, in quotation marks.)
            ((WebView) v).evaluateJavascript(script, said -> Main.step("web page: " + String.valueOf(said).replace("\\n", " | ")));
        }
        if (!(v instanceof ViewGroup)) return;
        for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) web(((ViewGroup) v).getChildAt(i), script);
    }

    private static final Pattern ERROR = Pattern.compile("(?is)\\s*(fatal |internal )?(error|exception|שגיאה|crash)[\\s!.:]*|.*(CANNOT LINK|has stopped|UnsatisfiedLink|Exception:).*");
    private final Set<String> mErrors = new HashSet<>();

    /** An app that goes on, but tells the person about an error, did not do what it should. */
    private void errors(View v, View window) {
        if (v.getVisibility() != View.VISIBLE) return;
        if (v instanceof TextView && ERROR.matcher(((TextView) v).getText()).matches()) {
            String all = String.valueOf(words(window, -12)).replace('\n', ' ');
            all = all.substring(0, Math.min(3000, all.length()));
            if (mErrors.add(all)) Main.OUT.println("shows an error: " + all);
        }
        if (!(v instanceof ViewGroup)) return;
        for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) errors(((ViewGroup) v).getChildAt(i), window);
    }

    private static void key(int code) {
        for (int action = 0; action < 2; action++) Windows.key(action, code, 0, 0, 0, SystemClock.uptimeMillis());
    }

    private void swipe() {
        Main.step("explore: scroll");
        mMoves = true;
        float x = Screen.sWidth / 2f, from = Screen.sHeight * 0.75f, far = Screen.sHeight * 0.5f;
        for (int i = 0; i <= 10; i++) {
            int n = i;
            Main.handler().postDelayed(() -> Windows.touch(n == 0 ? MotionEvent.ACTION_DOWN : n == 10 ? MotionEvent.ACTION_UP
                    : MotionEvent.ACTION_MOVE, x, from - far * Math.min(n, 9) / 9, SystemClock.uptimeMillis()), 16 * i);
        }
        Main.handler().postDelayed(this::step, 160 + PAUSE);
    }

    private static final int WIDE = 16, HIGH = 24, MOST_LOOKS = 60;
    private final List<int[]> mLooks = new ArrayList<>();
    private final List<Integer> mSame = new ArrayList<>();  // for each of them, of which screen it is
    private int mLook, mStill;
    private boolean mMoves = true;  // what is new now is of the screen before: it was scrolled, or moves by itself

    /** Which of the pictures seen until now this one is like: the same but for a clock or a mark. */
    private int look() {
        int[] sums = new int[WIDE * HIGH], counts = new int[WIDE * HIGH];
        synchronized (Layers.class) {
            Bitmap all = Windows.sPicture;
            if (all == null) return -1;
            int[] line = new int[all.getWidth()];
            for (int y = 0; y < all.getHeight(); y += 3) {
                all.getPixels(line, 0, line.length, 0, y, line.length, 1);
                for (int x = 0; x < line.length; x += 3) {
                    int at = y * HIGH / all.getHeight() * WIDE + x * WIDE / line.length, c = line[x];
                    sums[at] += (c >> 16 & 255) + (c >> 8 & 255) + (c & 255);
                    counts[at]++;
                }
            }
        }
        for (int i = 0; i < sums.length; i++) sums[i] /= 3 * Math.max(1, counts[i]);
        for (int i = 0; i < mLooks.size(); i++) {
            int other = 0, drawn = 0;  // (of what is drawn: a menu on a black screen has few places that can change)
            int[] was = mLooks.get(i);
            int ground = ground(sums), ground1 = ground(was);
            for (int j = 0; j < sums.length; j++) {
                if (Math.abs(sums[j] - was[j]) > 12) other++;
                if (Math.abs(sums[j] - ground) > 12 || Math.abs(was[j] - ground1) > 12) drawn++;
            }
            if (other < 8 || other * 8 < drawn) return mLook = mSame.get(i);
        }
        if (mLooks.size() >= MOST_LOOKS) return mLook;
        if (!mMoves) mLook = mLooks.size();
        mLooks.add(sums);
        mSame.add(mLook);
        return mLook;
    }

    /** How light the most of a picture is. */
    private static int ground(int[] all) {
        int[] many = new int[32];
        int best = 0;
        for (int one : all) if (++many[one / 8] > many[best]) best = one / 8;
        return best * 8 + 4;
    }

    private void picture() {
        Bitmap small;
        synchronized (Layers.class) {
            if (Windows.sPicture == null) return;
            small = Bitmap.createScaledBitmap(Windows.sPicture, Screen.sWidth / 2, Screen.sHeight / 2, true);
        }
        try (FileOutputStream out = new FileOutputStream(mPictures + ++mPictureCount + ".png")) {
            small.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (java.io.IOException e) {
            System.err.println("engine: no picture: " + e);
        }
    }

    // ---------------------------------------------------------------- what can be touched
    private static void add(List<Target> all, String name, CharSequence words, Rect place, boolean text) {
        add(all, name, words, place, text, text);
    }

    private static void add(List<Target> all, String name, CharSequence words, Rect place, boolean text, boolean writes) {
        Rect screen = new Rect(0, 0, Screen.sWidth, Screen.sHeight);
        if (!screen.intersect(place) || screen.width() < 4 || screen.height() < 4) return;
        if (words != null && NEVER.matcher(words).matches()) {
            sNever.add(screen);
            return;
        }
        if (words == null && sNever.stream().anyMatch(one -> Rect.intersects(one, screen))) return;  // (a place, not a button)
        Target t = new Target();
        String shown = words == null ? "" : words.toString().replace('\n', ' ');
        t.name = name + (shown.isEmpty() ? "" : " \"" + shown.substring(0, Math.min(30, shown.length())) + "\"");
        t.x = screen.exactCenterX();
        t.y = screen.exactCenterY();
        t.text = text;
        t.writes = writes;
        all.add(t);
    }

    /** All that is written in the window in front. */
    static String texts() {
        StringBuilder all = new StringBuilder();
        for (View v : windows()) {
            if (!v.isShown() || v.getWidth() == 0) continue;
            all.setLength(0);
            texts(v, all);
        }
        return all.toString().replace('\n', ' ');
    }

    private static void texts(View v, StringBuilder all) {
        if (!v.isShown()) return;
        if (v instanceof TextView && ((TextView) v).getText().length() > 0) all.append(((TextView) v).getText()).append(" | ");
        else if (v.isClickable() && v.getContentDescription() != null) all.append('[').append(v.getContentDescription()).append("] | ");
        AccessibilityNodeProvider nodes = nodes(v);
        if (nodes != null) texts(nodes, AccessibilityNodeProvider.HOST_VIEW_ID, all, new HashSet<>());
        for (int i = 0; v instanceof ViewGroup && i < ((ViewGroup) v).getChildCount(); i++) texts(((ViewGroup) v).getChildAt(i), all);
    }

    private static void texts(AccessibilityNodeProvider nodes, int id, StringBuilder all, Set<Integer> known) {
        AccessibilityNodeInfo node = known.size() > 3000 || !known.add(id) ? null : nodes.createAccessibilityNodeInfo(id);
        if (node == null) return;
        if (node.getText() != null && node.getText().length() > 0) all.append(node.getText()).append(" | ");
        if (node.getContentDescription() != null) all.append('[').append(node.getContentDescription()).append("] | ");
        for (int i = 0; i < node.getChildCount(); i++) texts(nodes, (int) (node.getChildId(i) >> 32), all, known);
    }

    /** The middle of what says just this in the window in front, or null. */
    static int[] find(String words) {
        int[] found = null;
        // (A page may have the name of its button.)
        for (boolean button : new boolean[] {true, false}) {
            for (View v : windows()) {
                int[] here = v.isShown() && v.getWidth() > 0 ? find(v, words, button) : null;
                if (here != null) found = here;
            }
            if (found != null) break;
        }
        return found;
    }

    private static int[] find(View v, String words, boolean button) {
        if (!v.isShown()) return null;
        boolean says = v instanceof TextView && (!button || v.isClickable()) && words.contentEquals(((TextView) v).getText())
                || v.isClickable() && v.getContentDescription() != null && words.contentEquals(v.getContentDescription());  // (a picture)
        if (says) {
            // Nobody can press what is outside of the part that a page shows.
            // (Both on the screen: a view that is turned tells its own places from another corner.)
            Rect seen = new Rect(), place = place(v), root = place(v.getRootView());
            if (v.getGlobalVisibleRect(seen)) {
                seen.offset(root.left, root.top);
                if (seen.contains(place.centerX(), place.centerY())) return new int[] {place.centerX(), place.centerY()};
            }
        }
        AccessibilityNodeProvider nodes = nodes(v);
        int[] found = nodes == null ? null : find(nodes, AccessibilityNodeProvider.HOST_VIEW_ID, words, button, false, new HashSet<>());
        for (int i = 0; v instanceof ViewGroup && found == null && i < ((ViewGroup) v).getChildCount(); i++) {
            found = find(((ViewGroup) v).getChildAt(i), words, button);
        }
        return found;
    }

    /** What draws itself but tells a screen reader of its parts (Compose, Flutter), or null. */
    private static AccessibilityNodeProvider nodes(View v) {
        if (!(v instanceof ViewGroup) || v instanceof android.widget.AdapterView || v instanceof WebView) return null;
        try {
            return v.getAccessibilityNodeProvider();
        } catch (RuntimeException e) {
            Main.step("explore: compose says " + e);
            return null;
        }
    }

    private static int[] find(AccessibilityNodeProvider nodes, int id, String words, boolean button, boolean inButton, Set<Integer> known) {
        AccessibilityNodeInfo node = known.size() > 3000 || !known.add(id) ? null : nodes.createAccessibilityNodeInfo(id);
        if (node == null) return null;
        inButton |= node.isClickable();
        boolean says = node.getText() != null && words.contentEquals(node.getText())
                || node.getContentDescription() != null && words.contentEquals(node.getContentDescription());
        if (says && (inButton || !button)) {
            Rect place = new Rect();
            node.getBoundsInScreen(place);
            if (!place.isEmpty() && new Rect(0, 0, Screen.sWidth, Screen.sHeight).contains(place.centerX(), place.centerY())) {
                return new int[] {place.centerX(), place.centerY()};
            }
        }
        int[] found = null;
        for (int i = 0; found == null && i < node.getChildCount(); i++) {
            found = find(nodes, (int) (node.getChildId(i) >> 32), words, button, inButton, known);
        }
        return found;
    }

    /** Watches a second of pictures nobody asked for: which views were drawn or placed anew in them, the innermost ones. */
    static void moves(java.util.function.Consumer<String> done) {
        final android.view.Choreographer clock = android.view.Choreographer.getInstance();
        final Map<View, int[]> moved = new java.util.IdentityHashMap<>();
        final Map<String, int[]> why = new java.util.TreeMap<>();
        final long end = android.os.SystemClock.uptimeMillis() + 1000;
        clock.postCallback(android.view.Choreographer.CALLBACK_INSETS_ANIMATION, new Runnable() {  // (after what moves, before the drawing)
             public void run() {
                Set<View> drawn = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()), placed
                        = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                for (View v : windows()) {
                    waiting(v, drawn, placed);
                    for (String one : why(v)) why.computeIfAbsent(one, x -> new int[1])[0]++;
                }
                Main.post(() -> {  // what still waits after the picture is hidden, and moves nothing
                    // (Some views ask for the next picture while they are drawn: they wait again, but in sight.)
                    drawn.removeIf(v -> v.isDirty() && !v.isShown());
                    placed.removeIf(v -> v.isLayoutRequested() && !v.isShown());
                    for (View v : drawn) if (innermost(v, drawn)) moved.computeIfAbsent(v, one -> new int[2])[0]++;
                    for (View v : placed) if (innermost(v, placed)) moved.computeIfAbsent(v, one -> new int[2])[1]++;
                });
                if (android.os.SystemClock.uptimeMillis() < end) clock.postCallback(android.view.Choreographer.CALLBACK_INSETS_ANIMATION, this, null);
            }
        }, null);
        Main.handler().postDelayed(() -> {
            StringBuilder all = new StringBuilder();
            moved.forEach((v, times) -> all.append("\n  drawn ").append(times[0]).append(" and placed ").append(times[1]).append(" times: ").append(v));
            why.forEach((what, times) -> all.append("\n  ").append(what).append(' ').append(times[0]).append(" times"));
            done.accept(all + moves());
        }, 1100);
    }

    /** What a window itself wants from its next picture, and views in it that are not in sight and wait. */
    private static List<String> why(View window) {
        List<String> all = new ArrayList<>();
        try {
            Object root = window.getParent();
            if (root == null) return all;
            for (String one : new String[] {"mLayoutRequested", "mFullRedrawNeeded", "mApplyInsetsRequested", "mIsAnimating", "mReportNextDraw",
                    "mForceNextWindowRelayout", "mPendingDragResizing", "mWindowAttributesChanged", "mInvalidateRootRequested"}) {
                java.lang.reflect.Field field = Native.field(root.getClass(), one);
                if (field.getBoolean(root)) all.add("the window: " + one);
            }
            if (!((Rect) Native.field(root.getClass(), "mDirty").get(root)).isEmpty()) all.add("the window: mDirty");
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        Set<View> drawn = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        waiting(window, drawn, drawn);
        for (View v : drawn) if (!v.isShown() && innermost(v, drawn)) all.add("hidden: " + v);
        return all;
    }

    private static void waiting(View v, Set<View> drawn, Set<View> placed) {
        if (v.isDirty()) drawn.add(v);
        if (v.isLayoutRequested()) placed.add(v);
        for (int i = 0; v instanceof ViewGroup && i < ((ViewGroup) v).getChildCount(); i++) waiting(((ViewGroup) v).getChildAt(i), drawn, placed);
    }

    private static boolean innermost(View v, Set<View> all) {
        for (int i = 0; v instanceof ViewGroup && i < ((ViewGroup) v).getChildCount(); i++) if (all.contains(((ViewGroup) v).getChildAt(i))) return false;
        return true;
    }

    /** What wants to be called for the next picture. */
    private static String moves() {
        StringBuilder all = new StringBuilder();
        try {
            for (Object one : (List<?>) Native.field(android.animation.AnimationHandler.class, "mAnimationCallbacks")
                    .get(android.animation.AnimationHandler.getInstance())) {
                all.append("\n  animator ").append(one);
                if (one instanceof android.animation.ObjectAnimator) all.append(" of ").append(((android.animation.ObjectAnimator) one).getTarget());
            }
            Object[] queues = (Object[]) Native.field(android.view.Choreographer.class, "mCallbackQueues").get(android.view.Choreographer.getInstance());
            for (int i = 0; i < queues.length; i++) {
                Object record = Native.field(queues[i].getClass(), "mHead").get(queues[i]);
                for (; record != null; record = Native.field(record.getClass(), "next").get(record)) {
                    all.append("\n  queue ").append(i).append(" ").append(Native.field(record.getClass(), "action").get(record));
                }
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        return all.toString();
    }

    /** The middle of a field for text in the window in front, counted from 1 as they are on the screen, or null. */
    static int[] field(int number) {
        View top = null;
        for (View v : windows()) if (v.isShown() && v.getWidth() > 0) top = v;
        List<Target> all = new ArrayList<>();
        if (top != null) collect(top, "", all, 0);
        all.removeIf(t -> !t.writes);
        all.sort(java.util.Comparator.<Target>comparingDouble(t -> t.y).thenComparingDouble(t -> t.x));
        return all.size() < number ? null : new int[] {(int) all.get(number - 1).x, (int) all.get(number - 1).y};
    }

    /** Whether what is typed now goes into a place for text. */
    static boolean writes() {
        for (View v : windows()) {
            View focus = v.hasWindowFocus() ? v.findFocus() : null;
            if (focus != null && focus.onCheckIsTextEditor()) return true;
        }
        return false;
    }

    private static CharSequence words(View v, int depth) {
        if (v.getContentDescription() != null) return v.getContentDescription();
        if (v instanceof TextView) return ((TextView) v).getText();
        if (!(v instanceof ViewGroup) || depth > 4) return null;
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            CharSequence part = words(((ViewGroup) v).getChildAt(i), depth + 1);
            if (part != null && part.length() > 0) all.append(all.length() > 0 ? " " : "").append(part);
        }
        return all;
    }

    /**
     * Where a view is on the screen, as it is seen.  (getLocationOnScreen tells where its corner 0,0 came
     * to, and that is another corner in one that is turned or mirrored, as arrows are in Hebrew.)
     */
    private static Rect place(View v) {
        Rect place = new Rect();
        v.getBoundsOnScreen(place);
        return place;
    }

    private static boolean mayType(int inputType) {
        return (inputType & android.text.InputType.TYPE_MASK_CLASS) != android.text.InputType.TYPE_CLASS_PHONE;
    }

    private static void collect(View v, String path, List<Target> all, int depth) {
        if (v.getVisibility() != View.VISIBLE || v.getWidth() == 0 || v.getHeight() == 0 || depth > 60) return;
        Rect place = place(v);
        String kind = v.getClass().getSimpleName();
        boolean game = v instanceof android.view.SurfaceView || v instanceof android.view.TextureView;
        if (v instanceof WebView || game) {
            // (only its own drawing: some places in it, and first down the middle, where a menu is)
            for (int i = 0; i < 4; i++) {
                int x = place.centerX(), y = place.top + place.height() * new int[] {54, 40, 62, 70}[i] / 100;
                add(all, path + kind + "middle" + i, null, new Rect(x - 4, y - 4, x + 4, y + 4), false);
            }
            for (int i = 0; i < 6; i++) {
                int x = place.left + place.width() * (1 + i % 2 * 2) / 4, y = place.top + place.height() * (1 + i / 2) / 4;
                add(all, path + kind + i, null, new Rect(x - 4, y - 4, x + 4, y + 4), false);
            }
            for (int i = 0; game && i < 4; i++) {  // the corners, where games have their buttons
                int x = i % 2 == 0 ? place.right - 60 : place.left + 60, y = i < 2 ? place.top + 40 : place.bottom - 40;
                add(all, path + kind + "corner" + i, null, new Rect(x - 4, y - 4, x + 4, y + 4), false);
            }
            return;
        }
        if (v instanceof ViewGroup && !(v instanceof android.widget.AdapterView)) {  // (Compose, whose class has another name in most apps)
            try {
                AccessibilityNodeProvider nodes = v.getAccessibilityNodeProvider();
                if (nodes != null) compose(nodes, AccessibilityNodeProvider.HOST_VIEW_ID, path + "compose", all, new HashSet<>());
            } catch (RuntimeException e) {
                Main.step("explore: compose says " + e);
            }
        }
        if (v.isEnabled() && (v.isClickable() || v.isLongClickable() || v.hasOnClickListeners())) {
            String id = "";
            try {
                if (v.getId() > 0) id = "#" + v.getResources().getResourceEntryName(v.getId());
            } catch (RuntimeException e) {
                // it has no name
            }
            int before = all.size();
            add(all, path + kind + id, v instanceof EditText ? field(v.getContentDescription(), ((EditText) v).getHint(), id.length() > 0, place) : words(v, 0), place,
                    // (Nothing where a phone number goes: it could be somebody's.)
                    v instanceof EditText && mayType(((EditText) v).getInputType()), v instanceof EditText);
            if (v instanceof EditText && all.size() > before) all.get(before).editor = (EditText) v;
            // The "yes" of a dialog is tried first: after "no" some apps show nothing more.
            if (v.getId() == android.R.id.button1 && all.size() > before) all.add(0, all.remove(before));
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), path, all, depth + 1);
        }
    }

    /** (A node can be the child of several, and a view of another kind has the number of the first one.) */
    private static void compose(AccessibilityNodeProvider nodes, int id, String path, List<Target> all, Set<Integer> known) {
        AccessibilityNodeInfo node = known.size() > 3000 || !known.add(id) ? null : nodes.createAccessibilityNodeInfo(id);
        if (node == null) return;
        if (node.isClickable() && node.isEnabled() || node.isEditable()) {
            Rect place = new Rect();
            node.getBoundsInScreen(place);
            CharSequence words = node.getContentDescription() != null ? node.getContentDescription() : node.getText();
            if (words == null) words = inside(nodes, node, 0);
            if (node.isEditable()) words = field(node.getContentDescription(), node.getHintText(), false, place);
            add(all, path, words, place, node.isEditable() && mayType(node.getInputType()), node.isEditable());
        }
        for (int i = 0; i < node.getChildCount(); i++) compose(nodes, (int) (node.getChildId(i) >> 32), path, all, known);
    }

    /** What a field is called: not by what is in it, for then it would be another one after each word. */
    private static CharSequence field(CharSequence description, CharSequence hint, boolean named, Rect place) {
        if (description != null && description.length() > 0) return description;
        if (hint != null && hint.length() > 0) return hint;
        return named ? null : "field at " + place.left + "," + place.top;
    }

    private static String inside(AccessibilityNodeProvider nodes, AccessibilityNodeInfo node, int depth) {
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < node.getChildCount() && depth < 4; i++) {
            AccessibilityNodeInfo child = nodes.createAccessibilityNodeInfo((int) (node.getChildId(i) >> 32));
            if (child == null) continue;
            if (child.getContentDescription() != null) all.append(child.getContentDescription()).append(' ');
            else if (child.getText() != null) all.append(child.getText()).append(' ');
            all.append(inside(nodes, child, depth + 1));
        }
        return all.toString();
    }
}
