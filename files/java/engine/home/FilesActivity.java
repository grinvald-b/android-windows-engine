// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StrictMode;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.format.DateUtils;
import android.util.LruCache;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The files that all apps share: to look at, to open, to put in order, and to bring from Windows. */
public final class FilesActivity extends Activity {
    private static final File TOP = Environment.getExternalStorageDirectory();
    /** Folders that every phone has, so apps count on them. */
    private static final Map<String, Integer> KNOWN = Map.of("Download", R.string.downloads, "Documents", R.string.documents,
            "Pictures", R.string.pictures, "DCIM", R.string.camera_roll, "Music", R.string.music, "Movies", R.string.movies);
    private static final int BRING = 1;

    private interface Job {
        void run() throws IOException;
    }

    /** What is told of a file is read once, away from the screen. */
    private static final class Entry {
        File file;
        String name, more;
        boolean folder;
        long size, time;
    }

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mWork = Executors.newSingleThreadExecutor(), mPictures = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> mSmall = new LruCache<String, Bitmap>(8 << 20) {
        @Override protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };
    private final Map<String, int[]> mPlaces = new HashMap<>();  // where the list was, by folder
    private final Rows mRows = new Rows();
    private List<Entry> mShown = new ArrayList<>();
    private File mFolder = TOP, mHeld;  // (held: to be copied or moved)
    private boolean mMoves;
    private int mReads;
    private TextView mTitle, mSpace, mEmpty, mPaste;
    private LinearLayout mPasteRow;
    private ListView mList;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        // The engine reads a file for the app that it is given to, which gets a copy: nobody needs the right to the place.
        StrictMode.setVmPolicy(StrictMode.VmPolicy.LAX);
        LinearLayout all = Ui.column(this), bar = Ui.bar(this, "");
        all.setBackgroundColor(Tones.of(this, R.color.bg));
        bar.getChildAt(0).setOnClickListener(v -> onBackPressed());
        mTitle = (TextView) bar.getChildAt(1);
        bar.addView(sign(R.drawable.plus, R.string.new_folder, v -> newFolder()));
        bar.addView(sign(R.drawable.more, R.string.sort, this::sort));
        all.addView(bar);

        LinearLayout top = Ui.row(this);
        Ui.pad(top, 18, 2, 16, 10);
        mSpace = Ui.text(this, "", 13, Tones.of(this, R.color.soft));
        top.addView(mSpace, Ui.rest());
        top.addView(Ui.button(this, R.string.from_windows, false, v -> bring()));
        all.addView(top);

        mList = new ListView(this);
        mList.setDivider(null);
        mList.setClipToPadding(false);
        mList.setAdapter(mRows);
        Ui.pad(mList, 12, 0, 12, 16);
        mEmpty = Ui.text(this, "", 16, Tones.of(this, R.color.soft));
        mEmpty.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        mEmpty.setVisibility(View.GONE);
        Ui.pad(mEmpty, 30, 60, 30, 0);
        FrameLayout middle = new FrameLayout(this);
        middle.addView(mList);
        middle.addView(mEmpty);
        all.addView(middle, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        mPasteRow = Ui.row(this);
        mPasteRow.setBackgroundColor(Tones.of(this, R.color.card));
        mPasteRow.setVisibility(View.GONE);
        Ui.pad(mPasteRow, 16, 10, 16, 10);
        mPaste = Ui.line(Ui.button(this, R.string.paste, true, v -> paste()), 1);
        mPasteRow.addView(mPaste, Ui.rest());
        mPasteRow.addView(Ui.button(this, R.string.cancel, false, v -> hold(null, false)), Ui.margin(
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), this, 10, 0, 0, 0));
        all.addView(mPasteRow);
        Ui.insets(all);
        setContentView(all);
        // (What another app sends when nobody has chosen a folder yet.)
        if (String.valueOf(getIntent().getAction()).startsWith(Intent.ACTION_SEND)) mFolder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        go(getIntent());
    }

    private ImageView sign(int icon, int words, View.OnClickListener click) {
        ImageView v = new ImageView(this);
        v.setImageResource(icon);
        v.setImageTintList(ColorStateList.valueOf(Tones.of(this, R.color.text)));
        v.setContentDescription(getText(words));
        v.setTooltipText(getText(words));
        v.setBackground(Ui.touch(this, Color.TRANSPARENT, 22));
        int inside = Ui.dp(this, 10);
        v.setPadding(inside, inside, inside, inside);
        v.setFocusable(true);
        v.setOnClickListener(click);
        v.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)));
        return v;
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        go(intent);
    }

    private void go(Intent intent) {
        if (Intent.ACTION_SEND.equals(intent.getAction()) || Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            show(mFolder);
            if (intent.getClipData() != null) take(intent);
            return;
        }
        boolean downloads = "android.intent.action.VIEW_DOWNLOADS".equals(intent.getAction());
        File named = downloads ? Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) : named(intent.getData());
        show(named != null ? named : mFolder);
    }

    /** The folder that another app wants to be seen, in the ways of Android's own files app; null if there is no such folder. */
    private static File named(Uri uri) {
        if (uri == null) return null;
        String path = null;
        if ("file".equals(uri.getScheme())) {
            path = uri.getPath();
        } else if ("com.android.externalstorage.documents".equals(uri.getAuthority())) {
            List<String> parts = uri.getPathSegments();  // root/primary, document/primary:Download, tree/primary:/document/primary:Download
            String id = parts.size() < 2 || parts.size() % 2 != 0 ? "" : parts.get(parts.size() - 1);
            path = id.equals("primary") && parts.get(0).equals("root") ? TOP.getPath()
                    : id.startsWith("primary:") ? TOP.getPath() + "/" + id.substring("primary:".length()) : null;
        }
        if (path == null) return null;
        try {
            File folder = new File(path).getCanonicalFile(), top = TOP.getCanonicalFile();
            if (!folder.isDirectory() || !folder.toPath().startsWith(top.toPath())) return null;
            return new File(TOP, top.toPath().relativize(folder.toPath()).toString());
        } catch (IOException e) {
            android.util.Log.w("Files", "no folder at " + uri, e);
            return null;
        }
    }

    /** Another app may have put something there meanwhile. */
    @Override public void onWindowFocusChanged(boolean here) {
        super.onWindowFocusChanged(here);
        if (here) read();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        mWork.shutdown();  // (what has begun is done to its end)
        mPictures.shutdownNow();
    }

    @Override public void onBackPressed() {
        if (mFolder.equals(TOP)) finish();
        else show(mFolder.getParentFile());
    }

    // ---------------------------------------------------------------- the list
    private String title(File file) {
        Integer words = TOP.equals(file.getParentFile()) ? KNOWN.get(file.getName()) : null;
        return file.equals(TOP) ? getString(R.string.phone_files) : words != null ? getString(words) : file.getName();
    }

    private void show(File folder) {
        View first = mList.getChildAt(0);
        mPlaces.put(mFolder.getPath(), new int[] {mList.getFirstVisiblePosition(), first == null ? 0 : first.getTop() - mList.getPaddingTop()});
        mFolder = folder;
        mTitle.setText(title(folder));
        mShown = new ArrayList<>();
        mRows.notifyDataSetChanged();
        mEmpty.setVisibility(View.GONE);
        read();
    }

    private void read() {
        File folder = mFolder;
        int turn = ++mReads;
        String order = getPreferences(MODE_PRIVATE).getString("order", "name");
        new Thread(() -> {
            File[] found = folder.listFiles((f, name) -> !name.startsWith("."));
            List<Entry> all = new ArrayList<>();
            if (found != null) for (File file : found) all.add(entry(file));
            Collator words = Collator.getInstance();
            Comparator<Entry> by = (a, b) -> words.compare(a.name, b.name);
            if (order.equals("time")) by = Comparator.comparingLong((Entry e) -> -e.time).thenComparing(by);
            if (order.equals("size")) by = Comparator.comparingLong((Entry e) -> -e.size).thenComparing(by);
            Collections.sort(all, Comparator.comparing((Entry e) -> !e.folder).thenComparing(by));
            String space = getString(R.string.free, Ui.size(TOP.getUsableSpace()), Ui.size(TOP.getTotalSpace()));
            mMain.post(() -> {
                if (turn != mReads || isDestroyed()) return;
                boolean first = mShown.isEmpty();
                mShown = all;
                mRows.notifyDataSetChanged();
                int[] place = mPlaces.get(folder.getPath());
                if (first && place != null) mList.setSelectionFromTop(place[0], place[1]);
                mSpace.setText(space);
                mEmpty.setText(found == null ? R.string.cannot_read : R.string.empty_folder);
                mEmpty.setVisibility(all.isEmpty() ? View.VISIBLE : View.GONE);
            });
        }, "read").start();
    }

    private Entry entry(File file) {
        Entry e = new Entry();
        e.file = file;
        e.name = title(file);
        e.folder = file.isDirectory();
        e.time = file.lastModified();
        e.size = e.folder ? 0 : file.length();
        String time = DateUtils.formatDateTime(this, e.time, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_ALL);
        String[] inside = e.folder ? file.list((f, name) -> !name.startsWith(".")) : null;
        e.more = !e.folder ? size(e.size) + " · " + time : inside == null ? time : getResources().getQuantityString(R.plurals.things, inside.length, inside.length) + " · " + time;
        return e;
    }

    /** (Ui.size() begins with tenths of MB.) */
    private static String size(long bytes) {
        return bytes >= 100 << 10 ? Ui.size(bytes) : bytes < 1024 ? "\u2066" + bytes + " B\u2069"
                : String.format(Locale.ROOT, "\u2066%d KB\u2069", bytes / 1024);
    }

    private void sort(View from) {
        PopupMenu menu = new PopupMenu(this, from);
        String[] keys = {"name", "time", "size"};
        int[] words = {R.string.by_name, R.string.by_time, R.string.by_size};
        String now = getPreferences(MODE_PRIVATE).getString("order", "name");
        for (int i = 0; i < 3; i++) menu.getMenu().add(1, i, i, words[i]).setChecked(keys[i].equals(now));
        menu.getMenu().setGroupCheckable(1, true, true);
        menu.setOnMenuItemClickListener(item -> {
            getPreferences(MODE_PRIVATE).edit().putString("order", keys[item.getItemId()]).apply();
            read();
            return true;
        });
        menu.show();
    }

    private static String type(File file) {
        String name = file.getName();
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        return type == null ? "application/octet-stream" : type;
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() {
            return mShown.size();
        }

        @Override public Entry getItem(int at) {
            return mShown.get(at);
        }

        @Override public long getItemId(int at) {
            return at;
        }

        @Override public View getView(int at, View old, ViewGroup parent) {
            Entry e = getItem(at);
            String type = e.folder ? "" : type(e.file);
            boolean picture = type.startsWith("image/");
            int icon = e.folder ? R.drawable.folder : picture ? R.drawable.image : type.startsWith("audio/") ? R.drawable.music
                    : type.startsWith("video/") ? R.drawable.film : type.equals("application/vnd.android.package-archive") ? R.drawable.apps : R.drawable.file;
            int color = e.folder ? 0xFF2F9BE8 : picture ? 0xFF1E9E6A : type.startsWith("audio/") ? 0xFFE8508B
                    : type.startsWith("video/") ? 0xFFE0663A : type.equals("application/vnd.android.package-archive") ? 0xFF5B4BE0 : 0xFF6B7690;
            ImageView tile = Ui.tile(FilesActivity.this, icon, color, 42);
            if (picture) small(e, tile);
            ImageView more = sign(R.drawable.more, R.string.details, v -> menu(e, v));
            more.setContentDescription(getString(R.string.menu_of, e.name));
            LinearLayout row = Ui.item(FilesActivity.this, tile, e.name, e.more, more, v -> open(e));
            // (An English name with a bracket at its end, in a Hebrew list.)
            ((ViewGroup) row.getChildAt(1)).getChildAt(0).setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            Ui.pad(row, 12, 9, 4, 9);
            row.setBackground(Ui.touch(FilesActivity.this, 0x01808080, 16));
            row.setOnLongClickListener(v -> menu(e, more));
            row.setOnContextClickListener(v -> menu(e, more));
            row.setOnTouchListener((v, event) -> event.getActionMasked() == MotionEvent.ACTION_DOWN
                    && (event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0 && menu(e, more));
            return row;
        }
    }

    /** The picture itself in place of its sign. */
    private void small(Entry e, ImageView tile) {
        String key = e.file.getPath() + e.time;
        Bitmap known = mSmall.get(key);
        if (known != null) {
            put(tile, known);
            return;
        }
        int px = Ui.dp(this, 42);
        mPictures.execute(() -> {
            BitmapFactory.Options how = new BitmapFactory.Options();
            how.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(e.file.getPath(), how);
            how.inSampleSize = 1;
            while (Math.min(how.outWidth, how.outHeight) / (how.inSampleSize * 2) >= px) how.inSampleSize *= 2;
            how.inJustDecodeBounds = false;
            Bitmap made = BitmapFactory.decodeFile(e.file.getPath(), how);
            if (made == null) return;  // (not a picture, whatever its name says: the sign stays)
            mSmall.put(key, made);
            mMain.post(() -> put(tile, made));
        });
    }

    private static void put(ImageView tile, Bitmap picture) {
        tile.setImageTintList(null);
        tile.setPadding(0, 0, 0, 0);
        tile.setScaleType(ImageView.ScaleType.CENTER_CROP);
        tile.setImageBitmap(picture);
        Ui.corners(tile, 12);
    }

    // ---------------------------------------------------------------- one file
    private void open(Entry e) {
        if (e.folder) {
            show(e.file);
            return;
        }
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(e.file), type(e.file));
        try {
            startActivity(view);
        } catch (android.content.ActivityNotFoundException none) {
            startActivity(Intent.createChooser(view, getText(R.string.open_with)));
        }
    }

    private boolean menu(Entry e, View from) {
        PopupMenu menu = new PopupMenu(this, from);
        boolean fixed = TOP.equals(e.file.getParentFile()) && (KNOWN.containsKey(e.file.getName()) || e.file.getName().equals("Android"));
        List<Runnable> does = new ArrayList<>();
        add(menu, does, R.string.open, () -> open(e));
        if (!e.folder) {
            Uri uri = Uri.fromFile(e.file);
            String type = type(e.file);
            add(menu, does, R.string.open_with, () -> startActivity(Intent.createChooser(
                    new Intent(Intent.ACTION_VIEW).setDataAndType(uri, type), getText(R.string.open_with))));
            add(menu, does, R.string.share, () -> startActivity(Intent.createChooser(
                    new Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri), null)));
        }
        add(menu, does, R.string.copy, () -> hold(e.file, false));
        if (!fixed) {
            add(menu, does, R.string.move, () -> hold(e.file, true));
            add(menu, does, R.string.rename, () -> rename(e.file));
            add(menu, does, R.string.delete, () -> Ui.dialog(this)
                    .setMessage(getString(R.string.delete_sure, "\u2068" + e.name + "\u2069")).setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete, (d, which) -> work(() -> Work.delete(e.file))).show());
        }
        menu.setOnMenuItemClickListener(item -> {
            does.get(item.getItemId()).run();
            return true;
        });
        menu.show();
        return true;
    }

    private static void add(PopupMenu menu, List<Runnable> does, int words, Runnable run) {
        menu.getMenu().add(0, does.size(), does.size(), words);
        does.add(run);
    }

    private void hold(File file, boolean moves) {
        mHeld = file;
        mMoves = moves;
        mPasteRow.setVisibility(file == null ? View.GONE : View.VISIBLE);
        if (file != null) mPaste.setText(getString(R.string.paste, "\u2068" + file.getName() + "\u2069"));
    }

    private void paste() {
        File from = mHeld, folder = mFolder;
        boolean moves = mMoves;
        if (Work.inside(folder, from)) {
            Ui.message(this, getText(R.string.inside));
            return;
        }
        hold(null, false);
        if (moves && folder.equals(from.getParentFile())) return;  // it is there
        work(() -> {
            File to = Work.free(folder, from.getName());
            if (moves) Work.move(from, to); else Work.copy(from, to);
        });
    }

    // ---------------------------------------------------------------- names
    private void ask(int hint, String text, int yes, java.util.function.Consumer<String> done) {
        EditText field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setHint(hint);
        field.setSingleLine();
        field.setText(text);
        int dot = text.lastIndexOf('.');
        field.setSelection(0, dot > 0 ? dot : text.length());
        FrameLayout around = new FrameLayout(this);
        Ui.pad(around, 20, 12, 20, 0);
        around.addView(field);
        Ui.dialog(this).setView(around).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(yes, (d, which) -> {
                    String name = field.getText().toString().trim();
                    if (name.isEmpty()) return;
                    if (name.indexOf('/') >= 0 || name.equals(".") || name.equals("..")) Ui.message(this, getText(R.string.name_bad));
                    else if (new File(mFolder, name).exists()) Ui.message(this, getText(R.string.name_there));
                    else done.accept(name);
                }).show();
        field.requestFocus();
    }

    private void newFolder() {
        File folder = mFolder;
        ask(R.string.folder_name, "", R.string.create, name -> work(() -> Files.createDirectory(new File(folder, name).toPath())));
    }

    private void rename(File file) {
        ask(R.string.file_name, file.getName(), R.string.rename, name -> work(() -> Work.move(file, new File(file.getParentFile(), name))));
    }

    // ---------------------------------------------------------------- from Windows
    private void bring() {
        startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), BRING);
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (request != BRING || code != RESULT_OK || data == null) return;
        take(data);
    }

    /** Copies what an answer or another app gives into the folder that is open. */
    private void take(Intent data) {
        List<Uri> chosen = new ArrayList<>();
        ClipData many = data.getClipData();
        if (many != null) for (int i = 0; i < many.getItemCount(); i++) chosen.add(many.getItemAt(i).getUri());
        else if (data.getData() != null) chosen.add(data.getData());
        File folder = mFolder;
        work(() -> {
            for (Uri uri : chosen) {
                File to = Work.free(folder, name(uri));
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException(to.getName());
                    Files.copy(in, to.toPath());
                } catch (IOException e) {
                    Files.deleteIfExists(to.toPath());  // (half of it)
                    throw e;
                }
            }
        });
    }

    private String name(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return new File(c.getString(0)).getName();
        }
        return new File(String.valueOf(uri.getLastPathSegment())).getName();
    }

    /** One after the other; the list shows how it is afterwards. */
    private void work(Job job) {
        mSpace.setText(R.string.working);
        mWork.execute(() -> {
            String said = null;
            try {
                job.run();
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("Files", e);
                said = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String words = said;
            mMain.post(() -> {
                if (isDestroyed()) return;
                read();
                if (words != null) Ui.message(this, getString(R.string.did_not_work, words));
            });
        });
    }
}
