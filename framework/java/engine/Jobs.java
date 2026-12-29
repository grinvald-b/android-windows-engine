// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.IServiceConnection;
import android.app.Notification;
import android.app.job.IJobCallback;
import android.app.job.IJobService;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobWorkItem;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ParceledListSlice;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Base64;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IJobScheduler: work that apps ask to be done later.  A computer has power, so
 * only the time and the network matter.  The list is kept when the app ends (Alarms.java).
 */
@Kin.Shared
final class Jobs {
    private static final int MOST = 3;  // at a time; the others wait
    private static final int DONE = 1;  // RESULT_SUCCESS

    private final class Job {
        final String space;
        final JobInfo info;
        final ArrayDeque<JobWorkItem> work = new ArrayDeque<>();
        final Map<Integer, JobWorkItem> given = new LinkedHashMap<>();
        long time;
        int failures, nextWork = 1;
        boolean gone;
        JobParameters parameters;
        IJobService service;
        IServiceConnection connection;

        Job(String space, JobInfo info) {
            this.space = space;
            this.info = info;
        }
    }

    private final Packages mPackages;
    private final List<Job> mJobs = new ArrayList<>();

    static Jobs sThis;

    Jobs(Packages packages) {
        mPackages = packages;
        sThis = this;
    }

    private Job find(String space, int id) {
        for (Job job : mJobs) {
            if (job.info.getId() == id && java.util.Objects.equals(job.space, space)) return job;
        }
        return null;
    }

    /** Is one at work now? */
    synchronized boolean works() {
        for (Job job : mJobs) if (job.connection != null) return true;
        return false;
    }

    private void plan(Job job, long delay) {
        job.time = SystemClock.uptimeMillis() + delay;
        if (mBegan) Main.handler().postDelayed(this::look, delay);
        Alarms.changed();
    }

    private boolean mBegan;

    /** The app is there. */
    synchronized void begin() {
        mBegan = true;
        long now = SystemClock.uptimeMillis();
        for (Job job : mJobs) Main.handler().postDelayed(this::look, Math.max(0, job.time - now));
    }

    // ---------------------------------------------------------------- the list, for the time without the app
    /** When the next one wants to begin, as a time of the clock, or 0. */
    synchronized long next() {
        long first = 0;
        for (Job job : mJobs) {
            long time = Alarms.clock(job.time);
            if (first == 0 || time < first) first = time;
        }
        return first;
    }

    synchronized List<String> keep() {
        List<String> lines = new ArrayList<>();
        for (Job job : mJobs) {
            Parcel out = Parcel.obtain();
            try {
                out.writeString(job.space);
                out.writeInt(job.failures);
                job.info.writeToParcel(out, 0);
                if (out.hasBinders() || out.hasFileDescriptors()) continue;  // (it means something of this process)
                lines.add(Alarms.clock(job.time) + " " + Base64.encodeToString(out.marshall(), Base64.NO_WRAP));
            } finally {
                out.recycle();
            }
        }
        return lines;
    }

    synchronized void restore(String line) {
        int space = line.indexOf(' ');
        byte[] kept = Base64.decode(line.substring(space + 1), 0);
        Parcel in = Parcel.obtain();
        try {
            in.unmarshall(kept, 0, kept.length);
            in.setDataPosition(0);
            String where = in.readString();
            int failures = in.readInt();
            Job job = new Job(where, (JobInfo) JobInfo.CREATOR.createFromParcel(in));
            job.failures = failures;
            job.time = SystemClock.uptimeMillis() + Math.max(0, Long.parseLong(line.substring(0, space)) - System.currentTimeMillis());
            mJobs.add(job);
        } finally {
            in.recycle();
        }
    }

    /** Starts what is due. */
    private synchronized void look() {
        int running = 0;
        for (Job job : mJobs) if (job.connection != null) running++;
        long now = SystemClock.uptimeMillis();
        for (Job job : new ArrayList<>(mJobs)) {
            if (job.connection != null || job.time > now) continue;
            if (running >= MOST) return;  // the end of another one comes back here
            if (job.info.getRequiredNetwork() != null && !Connection.isOnline()) {
                plan(job, 5000);
                continue;
            }
            running++;
            start(job);
        }
    }

    private void start(Job job) {
        Callback callback = new Callback(job);
        job.parameters = new JobParameters(callback, job.space, job.info.getId(), job.info.getExtras(),
                job.info.getTransientExtras(), job.info.getClipData(), job.info.getClipGrantFlags(), false,
                job.info.isExpedited(), job.info.isUserInitiated(), null, null, Connection.current());
        job.connection = new IServiceConnection.Stub() {
            @Override public void connected(ComponentName name, IBinder service, android.app.IBinderSession session,
                    boolean dead) {
                synchronized (Jobs.this) {
                    if (job.service != null || job.connection != this || service == null) return;
                    job.service = IJobService.Stub.asInterface(service);
                }
                job.service.startJob(job.parameters);
            }
        };
        Intent intent = new Intent().setComponent(job.info.getService());
        try {
            int bound = Workers.sThis.bindService(null, null, intent, null, job.connection, Context.BIND_AUTO_CREATE,
                    mPackages.mPackage.packageName, 0);
            if (bound == 0) ended(job, false);
        } catch (RemoteException e) {
            throw new IllegalStateException(e);
        }
    }

    private void ended(Job job, boolean again) {
        synchronized (this) {
            if (job.connection == null) return;
            IServiceConnection connection = job.connection;
            job.connection = null;
            job.service = null;
            try {
                Workers.sThis.unbindService(connection);
            } catch (RemoteException e) {
                throw new IllegalStateException(e);
            }
            if (!job.gone) {
                if (again || !job.work.isEmpty()) {
                    long wait = job.info.getInitialBackoffMillis();
                    job.failures++;
                    plan(job, Math.min(job.info.getBackoffPolicy() == JobInfo.BACKOFF_POLICY_LINEAR
                            ? wait * job.failures : wait << Math.min(job.failures - 1, 20), 5 * 3600 * 1000L));
                } else if (job.info.isPeriodic()) {
                    job.failures = 0;
                    plan(job, job.info.getIntervalMillis());
                } else {
                    mJobs.remove(job);
                }
            }
            Alarms.changed();
        }
        Main.post(this::look);
    }

    private final class Callback extends IJobCallback.Stub {
        private final Job mJob;

        Callback(Job job) {
            mJob = job;
        }

        @Override public void acknowledgeStartMessage(int id, boolean ongoing) {
            if (!ongoing) ended(mJob, false);
        }

        @Override public void acknowledgeStopMessage(int id, boolean again) {
            ended(mJob, again);
        }

        @Override public void jobFinished(int id, boolean again) {
            ended(mJob, again);
        }

        @Override public void handleAbandonedJob(int id) {
            ended(mJob, false);
        }

        @Override public JobWorkItem dequeueWork(int id) {
            synchronized (Jobs.this) {
                JobWorkItem item = mJob.work.poll();
                if (item != null) {
                    mJob.given.put(item.getWorkId(), item);
                    return item;
                }
                if (!mJob.given.isEmpty()) return null;
            }
            Main.post(() -> ended(mJob, false));
            return null;
        }

        @Override public boolean completeWork(int id, int work) {
            synchronized (Jobs.this) {
                return mJob.given.remove(work) != null;
            }
        }

        @Override public void setNotification(int id, int notice, Notification what, int policy) {
            Notices.post(null, notice, what);
        }

        @Override public void acknowledgeGetTransferredDownloadBytesMessage(int id, int work, long bytes) {}

        @Override public void acknowledgeGetTransferredUploadBytesMessage(int id, int work, long bytes) {}

        @Override public void updateEstimatedNetworkBytes(int id, JobWorkItem item, long down, long up) {}

        @Override public void updateTransferredNetworkBytes(int id, JobWorkItem item, long down, long up) {}
    }

    // ---------------------------------------------------------------- what apps ask
    synchronized int schedule(String space, JobInfo info) {
        ComponentName name = info.getService();
        if (mPackages.first(Packages.SERVICE, new Intent().setComponent(name), null, 0) == null) {
            throw new IllegalArgumentException("No such service " + name);
        }
        cancel(space, info.getId());
        Job job = new Job(space, info);
        mJobs.add(job);
        plan(job, info.getMinLatencyMillis());
        return DONE;
    }

    synchronized int enqueue(String space, JobInfo info, JobWorkItem item) {
        Job job = find(space, info.getId());
        if (job == null || !job.info.equals(info)) {
            ArrayDeque<JobWorkItem> before = job == null ? null : job.work;
            schedule(space, info);
            job = find(space, info.getId());
            if (before != null) job.work.addAll(before);
        }
        item.setWorkId(job.nextWork++);
        job.work.add(item);
        return DONE;
    }

    synchronized void cancel(String space, int id) {
        Job job = find(space, id);
        if (job == null) return;
        job.gone = true;
        mJobs.remove(job);
        Alarms.changed();
        if (job.service == null) return;
        job.service.stopJob(job.parameters);
    }

    synchronized void cancelAll() {
        for (Job job : new ArrayList<>(mJobs)) cancel(job.space, job.info.getId());
    }

    synchronized void cancelAllInNamespace(String space) {
        for (Job job : new ArrayList<>(mJobs)) {
            if (java.util.Objects.equals(job.space, space)) cancel(space, job.info.getId());
        }
    }

    synchronized Map<String, ParceledListSlice> getAllPendingJobs() {
        Map<String, ParceledListSlice> out = new LinkedHashMap<>();
        for (Job job : mJobs) out.computeIfAbsent(job.space, this::getAllPendingJobsInNamespace);
        return out;
    }

    synchronized ParceledListSlice getAllPendingJobsInNamespace(String space) {
        List<JobInfo> out = new ArrayList<>();
        for (Job job : mJobs) if (java.util.Objects.equals(job.space, space)) out.add(job.info);
        return new ParceledListSlice(out);
    }

    synchronized JobInfo getPendingJob(String space, int id) {
        Job job = find(space, id);
        return job == null ? null : job.info;
    }

    boolean canRunUserInitiatedJobs(String name) {
        return true;
    }

    boolean hasRunUserInitiatedJobsPermission(String name, int user) {
        return true;
    }
}
