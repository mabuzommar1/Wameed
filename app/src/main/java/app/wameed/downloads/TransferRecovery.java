package app.wameed.downloads;

import android.app.job.*;
import android.content.*;
import android.os.*;

/** Persisted, network-constrained recovery; Android chooses the execution time. */
public final class TransferRecovery extends JobService {
    private static final int ID = 418;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private JobParameters params;
    static void schedule(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(ID) != null) return;
        scheduler.schedule(new JobInfo.Builder(ID, new ComponentName(context, TransferRecovery.class))
            .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(15 * 60 * 1000L).build());
    }
    private final Runnable tick = new Runnable() {
        public void run() {
            if (params == null) return;
            if (MediaService.running || TransferJob.active) { finish(); return; }
            MediaTransfers transfers = MediaTransfers.get(TransferRecovery.this);
            transfers.allowWork();
            transfers.startPending();
            if (transfers.current() == null) { finish(); return; }
            getSystemService(android.app.NotificationManager.class).notify(DownloadNotifications.ACTIVE,
                DownloadNotifications.active(TransferRecovery.this, transfers.current()));
            handler.postDelayed(this, 1000);
        }
    };
    private void finish() {
        JobParameters previous = params; params = null;
        if (previous != null) jobFinished(previous, false);
    }
    @Override public boolean onStartJob(JobParameters p) {
        params = p; handler.post(tick); return true;
    }
    @Override public boolean onStopJob(JobParameters p) {
        handler.removeCallbacks(tick); params = null;
        if (!MediaService.running && !TransferJob.active) MediaTransfers.get(this).suspendWork();
        return true;
    }
}
