// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.print.PrintJob;
import android.print.PrintManager;
import android.print.pdf.PrintedPdfDocument;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Documents: a PDF that the app makes and shows, and the way to a printer. */
final class Paper {
    static final File PRINTED = new File("/data/sent/printed.pdf");  // where the printer of the test (tests/print.ps1) writes

    private static void must(boolean yes, String otherwise) {
        if (!yes) throw new AssertionError(otherwise);
    }

    /** The first page has red in its first quarter, the second one blue in its last. */
    private static void draw(PdfDocument.Page page, int number) {
        Canvas c = page.getCanvas();
        Paint p = new Paint();
        float w = page.getInfo().getPageWidth(), h = page.getInfo().getPageHeight();
        p.setColor(number == 0 ? Color.RED : Color.BLUE);
        if (number == 0) c.drawRect(w / 8, h / 8, w * 3 / 8, h * 3 / 8, p);
        else c.drawRect(w * 5 / 8, h * 5 / 8, w * 7 / 8, h * 7 / 8, p);
        p.setColor(Color.BLACK);
        p.setTextSize(24);
        c.drawText("שלום, עמוד " + (number + 1), w / 3, h / 2, p);
    }

    private static Bitmap picture(File file, int page, int pages) throws IOException {
        try (PdfRenderer all = new PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))) {
            must(pages == 0 || all.getPageCount() == pages, all.getPageCount() + " pages");
            try (PdfRenderer.Page one = all.openPage(page)) {
                Bitmap b = Bitmap.createBitmap(400, 400 * one.getHeight() / one.getWidth(), Bitmap.Config.ARGB_8888);
                b.eraseColor(Color.WHITE);
                one.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return b;
            }
        }
    }

    private static boolean near(int a, int b) {
        return Math.abs(Color.red(a) - Color.red(b)) < 40 && Math.abs(Color.green(a) - Color.green(b)) < 40 && Math.abs(Color.blue(a) - Color.blue(b)) < 40;
    }

    private static void look(File file) throws IOException {
        for (int i = 0; i < 2; i++) {
            Bitmap b = picture(file, i, 2);
            int first = b.getPixel(b.getWidth() / 4, b.getHeight() / 4), last = b.getPixel(b.getWidth() * 3 / 4, b.getHeight() * 3 / 4);
            must(near(first, i == 0 ? Color.RED : Color.WHITE) && near(last, i == 0 ? Color.WHITE : Color.BLUE),
                    "page " + (i + 1) + ": " + Integer.toHexString(first) + " and " + Integer.toHexString(last));
            int dark = 0;
            for (int y = b.getHeight() * 2 / 5; y < b.getHeight() * 3 / 5; y++) {
                for (int x = 0; x < b.getWidth(); x++) if (Color.red(b.getPixel(x, y)) < 100) dark++;
            }
            must(dark > 50, "page " + (i + 1) + " has no words: " + dark);
        }
    }

    static String documents(Activity a) throws Exception {
        PdfDocument all = new PdfDocument();
        for (int i = 0; i < 2; i++) {
            PdfDocument.Page page = all.startPage(new PdfDocument.PageInfo.Builder(595, 842, i + 1).create());
            draw(page, i);
            all.finishPage(page);
        }
        File file = new File(a.getCacheDir(), "two.pdf");
        try (FileOutputStream out = new FileOutputStream(file)) {
            all.writeTo(out);
        }
        all.close();
        look(file);
        return "2 pages, " + file.length() + " bytes";
    }

    private static final class Adapter extends PrintDocumentAdapter {
        private final Activity mActivity;
        PrintAttributes attributes;
        volatile boolean started, finished;

        Adapter(Activity a) {
            mActivity = a;
        }

        @Override public void onStart() {
            started = true;
        }

        @Override public void onLayout(PrintAttributes old, PrintAttributes now, CancellationSignal cancel, LayoutResultCallback callback, Bundle more) {
            attributes = now;
            callback.onLayoutFinished(new PrintDocumentInfo.Builder("two").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(2).build(), true);
        }

        @Override public void onWrite(PageRange[] pages, ParcelFileDescriptor to, CancellationSignal cancel, WriteResultCallback callback) {
            PrintedPdfDocument all = new PrintedPdfDocument(mActivity, attributes);
            for (int i = 0; i < 2; i++) {
                PdfDocument.Page page = all.startPage(i);
                draw(page, i);
                all.finishPage(page);
            }
            try (FileOutputStream out = new FileOutputStream(to.getFileDescriptor())) {
                all.writeTo(out);
            } catch (IOException e) {
                callback.onWriteFailed(e.toString());
                return;
            }
            all.close();
            callback.onWriteFinished(new PageRange[] {PageRange.ALL_PAGES});
        }

        @Override public void onFinish() {
            finished = true;
        }
    }

    static String print(Activity a) throws Exception {
        must(a.getPackageManager().hasSystemFeature("android.software.print"), "the phone cannot print");
        Adapter adapter = new Adapter(a);
        PrintJob[] job = new PrintJob[1];
        java.util.concurrent.CountDownLatch began = new java.util.concurrent.CountDownLatch(1);
        PrintManager printers = a.getSystemService(PrintManager.class);
        a.runOnUiThread(() -> {
            job[0] = printers.print("שני עמודים", adapter, null);
            began.countDown();
        });
        began.await();
        must(job[0] != null, "no job");
        for (int i = 0; i < 250 && !job[0].isCompleted() && !job[0].isFailed() && !job[0].isCancelled(); i++) Thread.sleep(100);
        must(job[0].isCompleted(), "the job: " + job[0].getInfo());
        must(printers.getPrintJobs().contains(job[0]), "it is not in the list");
        must(adapter.started && adapter.finished, "started " + adapter.started + ", finished " + adapter.finished);
        // The printer goes on writing after the last page.
        for (int i = 0;; i++) {
            try {
                look(PRINTED);
                break;
            } catch (IOException | SecurityException e) {
                if (i == 30) throw e;
                Thread.sleep(200);
            }
        }
        return adapter.attributes.getMediaSize() + ", " + adapter.attributes.getResolution() + ", " + adapter.attributes.getMinMargins() + ", " + PRINTED.length() + " bytes";
    }

    /** For a person to look at. */
    static String show(Activity a) throws Exception {
        Bitmap b = picture(PRINTED, 0, 0);
        int dark = 0;
        for (int y = 0; y < b.getHeight(); y++) for (int x = 0; x < b.getWidth(); x++) if (Color.red(b.getPixel(x, y)) < 100) dark++;
        a.runOnUiThread(() -> {
            ImageView view = new ImageView(a);
            view.setImageBitmap(b);
            view.setBackgroundColor(Color.GRAY);
            Dialog d = new Dialog(a, android.R.style.Theme_Material_Light_NoActionBar);
            d.setContentView(view);
            d.show();
        });
        must(dark > 300, "the page is empty: " + dark);
        return b.getWidth() + "x" + b.getHeight() + ", " + dark + " dark";
    }
}
