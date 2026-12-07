package app.wameed.downloads;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;

public final class TransferJob extends JobService {
    static volatile boolean active;
    private static final int JOB_ID = 417;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private JobParameters running;
    private String last;

    static boolean schedule(Context context) {
        if (Build.VERSION.SDK_INT < 34) return false;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(JOB_ID) != null) return true;
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(context, TransferJob.class))
            .setRequiredNetwork(new NetworkRequest.Builder()
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build())
            .setUserInitiated(true)
            .build();
        try {
            return scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS;
        } catch (IllegalStateException | SecurityException e) {
            return false;
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            JobParameters params = running;
            if (params == null) return;
            MediaTransfers transfers = MediaTransfers.get(TransferJob.this);
            transfers.startPending();
            JSONObject item = transfers.current();
            if (item == null) {
                active = false;
        running = null;
                jobFinished(params, false);
                return;
            }
            String state = item.toString();
            if (!state.equals(last)) {
                setNotification(params, DownloadNotifications.ACTIVE,
                    DownloadNotifications.active(TransferJob.this, item), JOB_END_NOTIFICATION_POLICY_REMOVE);
                last = state;
            }
            handler.postDelayed(this, 1000);
        }
    };

    @Override public boolean onStartJob(JobParameters params) {
        active = true;
        running = params;
        last = null;
        MediaTransfers transfers = MediaTransfers.get(this);
        setNotification(params, DownloadNotifications.ACTIVE,
            DownloadNotifications.active(this, transfers.current()), JOB_END_NOTIFICATION_POLICY_REMOVE);
        transfers.allowWork();
        handler.post(tick);
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        handler.removeCallbacks(tick);
        active = false;
        running = null;
        MediaTransfers transfers = MediaTransfers.get(this);
        transfers.suspendWork();
        return transfers.current() != null;
    }
}

