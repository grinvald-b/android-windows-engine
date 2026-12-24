// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.IntentSender;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ICancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.ILayoutResultCallback;
import android.print.IPrintDocumentAdapter;
import android.print.IPrintDocumentAdapterObserver;
import android.print.IPrintJobStateChangeListener;
import android.print.IWriteResultCallback;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.print.PrintJobId;
import android.print.PrintJobInfo;
import android.print.PrintManager;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IPrintManager: an app prints on the printers of Windows (runtime/print.cc).
 *
 * On a phone the print spooler shows a page with a list of printers.  Here Windows shows its own window for
 * that, and only then the app is asked to lay its document out, for the paper that the person chose.
 * What the app writes is a PDF, and its pages go to the printer as pictures of up to 300 dots an inch.
 */
final class Print {
    private static final String DIALOG = "android.print.PRINT_DIALOG";
    private static final int DOTS = 300;
    private static final long PATIENCE = 10 * 60_000;  // for an app that lays out or writes

    private static final class Job {
        PrintJobInfo info;
        IPrintDocumentAdapter adapter;
        IntentSender dialog;
        boolean stopped;  // the app takes it back, or its screen is gone
        // What the app answered to the last question.
        boolean answered;
        String error;
        PrintDocumentInfo document;
        PageRange[] written;
    }

    /** The person, or the app, does not want it any more. */
    private static final class Stopped extends Exception {}

    private static final Map<PrintJobId, Job> sJobs = new LinkedHashMap<>();
    private static final Map<IBinder, IPrintJobStateChangeListener> sListeners = new HashMap<>();

    // ---------------------------------------------------------------- IPrintManager

    Bundle print(String name, IPrintDocumentAdapter adapter, PrintAttributes wanted, String app, int appId, int user) {
        Job job = new Job();
        job.adapter = adapter;
        job.info = new PrintJobInfo();
        job.info.setId(new PrintJobId());
        job.info.setLabel(name);
        job.info.setAppId(appId);
        job.info.setCopies(1);
        job.info.setCreationTime(System.currentTimeMillis());
        job.info.setAttributes(wanted != null ? wanted : new PrintAttributes.Builder().build());
        job.info.setState(PrintJobInfo.STATE_CREATED);
        Intent open = new Intent(DIALOG, Uri.fromParts("printjob", job.info.getId().flattenToString(), null));
        job.dialog = new IntentSender(Broadcasts.sThis.getIntentSenderWithFeature(ActivityManager.INTENT_SENDER_ACTIVITY, app, null, null,
                null, 0, new Intent[] {open}, null, PendingIntent.FLAG_IMMUTABLE, null, user));
        synchronized (sJobs) {
            sJobs.put(job.info.getId(), job);
        }
        Bundle result = new Bundle();
        result.putParcelable(PrintManager.EXTRA_PRINT_JOB, new PrintJobInfo(job.info));
        result.putParcelable(PrintManager.EXTRA_PRINT_DIALOG_INTENT, job.dialog);
        return result;
    }

    List<PrintJobInfo> getPrintJobInfos(int appId, int user) {
        List<PrintJobInfo> result = new ArrayList<>();
        synchronized (sJobs) {
            for (Job job : sJobs.values()) result.add(new PrintJobInfo(job.info));
        }
        return result;
    }

    PrintJobInfo getPrintJobInfo(PrintJobId id, int appId, int user) {
        synchronized (sJobs) {
            Job job = sJobs.get(id);
            return job == null ? null : new PrintJobInfo(job.info);
        }
    }

    void cancelPrintJob(PrintJobId id, int appId, int user) {
        synchronized (sJobs) {
            Job job = sJobs.get(id);
            if (job == null) return;
            job.stopped = true;
            sJobs.notifyAll();
        }
    }

    void addPrintJobStateChangeListener(IPrintJobStateChangeListener listener, int appId, int user) {
        synchronized (sJobs) {
            sListeners.put(listener.asBinder(), listener);
        }
    }

    void removePrintJobStateChangeListener(IPrintJobStateChangeListener listener, int user) {
        synchronized (sJobs) {
            sListeners.remove(listener.asBinder());
        }
    }

    private static void state(Job job, int state) {
        List<IPrintJobStateChangeListener> all;
        synchronized (sJobs) {
            job.info.setState(state);
            all = new ArrayList<>(sListeners.values());
        }
        Main.step("printing: " + PrintJobInfo.stateToString(state));
        for (IPrintJobStateChangeListener one : all) {
            try {
                one.onPrintJobStateChanged(job.info.getId());
            } catch (Exception e) {
                System.err.println("engine: the app does not hear of its printing: " + e);
            }
        }
    }

    // ---------------------------------------------------------------- the work

    /** What PrintManager opens after print().  False: it is another intent. */
    static boolean open(Intent intent) {
        if (!DIALOG.equals(intent.getAction()) || intent.getData() == null) return false;
        Job job;
        synchronized (sJobs) {
            job = sJobs.get(PrintJobId.unflattenFromString(intent.getData().getSchemeSpecificPart()));
        }
        if (job == null || job.dialog == null) return false;
        Broadcasts.sThis.cancelIntentSender(job.dialog.getTarget());
        job.dialog = null;  // (once is enough)
        new Thread(() -> run(job), "print").start();
        return true;
    }

    private static void run(Job job) {
        boolean began = false, good = false;
        int end = PrintJobInfo.STATE_FAILED;
        File written = Shell.own("print.pdf"), picture = Shell.own("print.page");  // (no other app reads them)
        try {
            job.adapter.setObserver(new IPrintDocumentAdapterObserver.Stub() {
                @Override public void onDestroy() {
                    synchronized (sJobs) {
                        job.stopped = true;
                        sJobs.notifyAll();
                    }
                }
            });
            job.adapter.start();
            PrintAttributes wanted = job.info.getAttributes();
            PrintAttributes.MediaSize asked = wanted.getMediaSize();
            String[] said = Shell.ask("printer", job.info.getLabel().replace('\0', ' '), asked != null && !asked.isPortrait() ? "1" : "0").split(" ");
            began = true;
            int[] paper = new int[said.length];
            for (int i = 0; i < said.length; i++) paper[i] = Integer.parseInt(said[i]);
            state(job, PrintJobInfo.STATE_QUEUED);
            PrintAttributes attributes = attributes(paper, wanted);
            synchronized (sJobs) {
                job.info.setAttributes(attributes);
            }
            Bundle how = new Bundle();
            how.putBoolean(PrintDocumentAdapter.EXTRA_PRINT_PREVIEW, false);
            job.answered = false;
            job.adapter.layout(new PrintAttributes.Builder().build(), attributes, new Laid(job), how, 1);
            await(job, "layout");
            int count = job.document.getPageCount();  // (-1: the app does not know)
            int first = Math.max(paper[8], 1) - 1, last = paper[9] == 0 ? Integer.MAX_VALUE : paper[9] - 1;
            if (count > 0) last = Math.min(last, count - 1);
            if (first > last) throw new IOException("there is no page " + (first + 1) + " of " + count);
            PageRange[] pages = {first == 0 && (last == Integer.MAX_VALUE || last == count - 1) ? PageRange.ALL_PAGES : new PageRange(first, last)};
            synchronized (sJobs) {
                job.info.setDocumentInfo(job.document);
                job.info.setPages(pages);
            }
            job.answered = false;
            job.adapter.write(pages, ParcelFileDescriptor.open(written, ParcelFileDescriptor.MODE_READ_WRITE
                    | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE), new Written(job), 2);  // (the app's side closes it)
            await(job, "write");
            state(job, PrintJobInfo.STATE_STARTED);
            int printed = send(job, written, picture, paper, first, last);
            if (printed == 0) throw new IOException("the app wrote none of the pages");
            Main.step("printed " + printed + " pages");
            good = true;
            end = PrintJobInfo.STATE_COMPLETED;
        } catch (Stopped e) {
            end = PrintJobInfo.STATE_CANCELED;
        } catch (Exception e) {
            boolean no = e.getCause() instanceof ErrnoException error && error.errno == OsConstants.ECANCELED;
            if (no) end = PrintJobInfo.STATE_CANCELED;
            else android.util.Log.e("PrintManager", "the document is not printed", e);
        }
        try {
            if (began) Shell.ask("printed", good ? "1" : "0");
        } catch (IllegalStateException e) {
            android.util.Log.e("PrintManager", "the printer does not end the document", e);
            end = PrintJobInfo.STATE_FAILED;
        }
        written.delete();
        picture.delete();
        try {
            job.adapter.finish();
        } catch (Exception e) {
            System.err.println("engine: the app does not hear that the printing ended: " + e);
        }
        if (end == PrintJobInfo.STATE_FAILED) tell();
        state(job, end);
    }

    /** The app is not told why, so the person is. */
    private static void tell() {
        Activity front = Activities.front();
        if (front == null) return;
        boolean he = Installer.hebrew();
        Main.post(() -> Toast.makeText(front, he ? "ההדפסה לא הצליחה" : "It could not be printed", Toast.LENGTH_LONG).show());
    }

    /** Waits for the answer of the app. */
    private static void await(Job job, String what) throws Exception {
        long until = System.currentTimeMillis() + PATIENCE;
        synchronized (sJobs) {
            while (!job.answered && !job.stopped) {
                long left = until - System.currentTimeMillis();
                if (left <= 0) throw new IOException("the app does not answer: " + what);
                sJobs.wait(left);
            }
            if (job.stopped) throw new Stopped();
            if (job.error != null) throw new IOException(what + ": " + job.error);
        }
    }

    private static void answer(Job job, Runnable what) {
        synchronized (sJobs) {
            what.run();
            job.answered = true;
            sJobs.notifyAll();
        }
    }

    private static final class Laid extends ILayoutResultCallback.Stub {
        private final Job mJob;

        Laid(Job job) {
            mJob = job;
        }

        @Override public void onLayoutStarted(ICancellationSignal cancel, int sequence) {}

        @Override public void onLayoutFinished(PrintDocumentInfo info, boolean changed, int sequence) {
            answer(mJob, () -> mJob.document = info);
        }

        @Override public void onLayoutFailed(CharSequence error, int sequence) {
            answer(mJob, () -> mJob.error = "failed: " + error);
        }

        @Override public void onLayoutCanceled(int sequence) {
            answer(mJob, () -> mJob.stopped = true);
        }
    }

    private static final class Written extends IWriteResultCallback.Stub {
        private final Job mJob;

        Written(Job job) {
            mJob = job;
        }

        @Override public void onWriteStarted(ICancellationSignal cancel, int sequence) {}

        @Override public void onWriteFinished(PageRange[] pages, int sequence) {
            answer(mJob, () -> mJob.written = pages);
        }

        @Override public void onWriteFailed(CharSequence error, int sequence) {
            answer(mJob, () -> mJob.error = "failed: " + error);
        }

        @Override public void onWriteCanceled(int sequence) {
            answer(mJob, () -> mJob.stopped = true);
        }
    }

    /** The paper of Windows in the words of Android, whose unit is a thousandth of an inch. */
    private static PrintAttributes attributes(int[] paper, PrintAttributes wanted) {
        int across = paper[0], down = paper[1];
        int width = Math.round(paper[2] * 1000f / across), height = Math.round(paper[3] * 1000f / down);
        PrintAttributes.MediaSize size = null;
        for (Object known : PrintAttributes.MediaSize.getAllPredefinedSizes()) {
            PrintAttributes.MediaSize one = (PrintAttributes.MediaSize) known;
            PrintAttributes.MediaSize turned = width > height ? one.asLandscape() : one.asPortrait();
            if (Math.abs(turned.getWidthMils() - width) <= 30 && Math.abs(turned.getHeightMils() - height) <= 30) size = turned;
        }
        if (size == null) size = new PrintAttributes.MediaSize("windows", width + "x" + height, width, height);
        // No less than what the printer leaves white, and what the app wants.
        PrintAttributes.Margins app = wanted.getMinMargins() != null ? wanted.getMinMargins() : PrintAttributes.Margins.NO_MARGINS;
        PrintAttributes.Margins margins = new PrintAttributes.Margins(Math.max(app.getLeftMils(), paper[4] * 1000 / across),
                Math.max(app.getTopMils(), paper[5] * 1000 / down),
                Math.max(app.getRightMils(), Math.max(paper[2] - paper[4] - paper[6], 0) * 1000 / across),
                Math.max(app.getBottomMils(), Math.max(paper[3] - paper[5] - paper[7], 0) * 1000 / down));
        return new PrintAttributes.Builder().setMediaSize(size).setMinMargins(margins)
                .setResolution(new PrintAttributes.Resolution("windows", "Windows", Math.min(across, DOTS), Math.min(down, DOTS)))
                .setColorMode(paper[10] == 1 && wanted.getColorMode() != PrintAttributes.COLOR_MODE_MONOCHROME
                        ? PrintAttributes.COLOR_MODE_COLOR : PrintAttributes.COLOR_MODE_MONOCHROME).build();
    }

    /** Sends the wanted pages to the printer; returns how many. */
    private static int send(Job job, File from, File picture, int[] paper, int first, int last) throws Exception {
        int width = Math.round((float) paper[2] * Math.min(paper[0], DOTS) / paper[0]);
        int height = Math.round((float) paper[3] * Math.min(paper[1], DOTS) / paper[1]);
        int printed = 0;
        ByteBuffer bytes = ByteBuffer.allocateDirect(width * height * 4);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try (PdfRenderer document = new PdfRenderer(ParcelFileDescriptor.open(from, ParcelFileDescriptor.MODE_READ_ONLY))) {
            int at = 0;
            for (PageRange range : job.written) {  // the file has only these, one after the other
                for (int page = range.getStart(); page <= range.getEnd() && at < document.getPageCount(); page++, at++) {
                    if (page < first || page > last) continue;
                    synchronized (sJobs) {
                        if (job.stopped) throw new Stopped();
                    }
                    bitmap.eraseColor(Color.WHITE);
                    try (PdfRenderer.Page one = document.openPage(at)) {
                        one.render(bitmap, null, fit(one.getWidth(), one.getHeight(), width, height), PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                    }
                    bytes.rewind();
                    bitmap.copyPixelsToBuffer(bytes);
                    bytes.rewind();
                    try (FileOutputStream out = new FileOutputStream(picture)) {
                        while (bytes.hasRemaining()) out.getChannel().write(bytes);
                    }
                    Shell.ask("page", picture.getPath(), String.valueOf(width), String.valueOf(height));
                    printed++;
                }
            }
        } finally {
            bitmap.recycle();
        }
        return printed;
    }

    /** All of a page in the middle of the paper, turned if that lies the other way. */
    private static Matrix fit(int width, int height, int toWidth, int toHeight) {
        Matrix m = new Matrix();
        if (width > height != toWidth > toHeight && width != height) {
            m.postRotate(90);
            m.postTranslate(height, 0);
            int was = width;
            width = height;
            height = was;
        }
        float scale = Math.min((float) toWidth / width, (float) toHeight / height);
        m.postScale(scale, scale);
        m.postTranslate((toWidth - width * scale) / 2, (toHeight - height * scale) / 2);
        return m;
    }
}
