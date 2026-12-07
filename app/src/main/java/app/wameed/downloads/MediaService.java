package app.wameed.downloads;

import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import java.net.URI;

public final class MediaService extends Service {
    static volatile boolean running;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable check = new Runnable() {
        @Override public void run() {
            var transfers = MediaTransfers.get(MediaService.this);
            transfers.startPending();
            var job = transfers.current();
            if (job == null) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelfResult(latestStartId);
                return;
            }
            String snapshot = job.toString();
            if (!snapshot.equals(lastSnapshot)) {
                getSystemService(NotificationManager.class).notify(DownloadNotifications.ACTIVE,
                    DownloadNotifications.active(MediaService.this, job));
                lastSnapshot = snapshot;
            }
            handler.postDelayed(this, 1000);
        }
    };

    private String lastSnapshot;
    private int latestStartId;
    private PowerManager.WakeLock wakeLock;
    private final ConnectivityManager.NetworkCallback connection = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
            MediaTransfers.get(MediaService.this).startPending();
        }

        @Override public void onLost(Network network) {
            MediaTransfers.get(MediaService.this).startPending();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(connection, handler);
    }

    static void enqueue(Context context, URI uri, DownloadRequests.Option option, boolean unmetered) throws Exception {
        MediaTransfers transfers = MediaTransfers.get(context);
        String id = transfers.enqueue(uri.toASCIIString(), uri.getHost(), option, unmetered);
        try {
            startTransfers(context);
        } catch (RuntimeException e) {
            transfers.remove(id);
            throw e;
        }
    }

    static void startTransfers(Context context) {
        TransferRecovery.schedule(context);
        if (!TransferJob.schedule(context))
            context.startForegroundService(new Intent(context, MediaService.class));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        running = true;
        lastSnapshot = null;
        latestStartId = startId;
        startForeground(DownloadNotifications.ACTIVE,
            DownloadNotifications.active(this, MediaTransfers.get(this).current()));
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Wameed:Downloads");
            wakeLock.acquire(java.util.concurrent.TimeUnit.HOURS.toMillis(6));
        }
        MediaTransfers.get(this).allowWork();
        MediaTransfers.get(this).startPending();
        handler.removeCallbacks(check);
        handler.postDelayed(check, 1000);
        return START_REDELIVER_INTENT;
    }

    @Override public void onTimeout(int startId, int fgsType) {
        MediaTransfers.get(this).suspendWork();
        TransferRecovery.schedule(this);
        stopSelf();
    }

    @Override public void onDestroy() {
        running = false;
        MediaTransfers.get(this).suspendWork();
        if (MediaTransfers.get(this).current() != null) TransferRecovery.schedule(this);
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(connection);
        handler.removeCallbacks(check);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}

