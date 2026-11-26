package app.wameed.downloads;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.text.format.Formatter;
import org.json.JSONObject;

final class DownloadNotifications {
    static final int REQUEST = 43;
    static final int ACTIVE = 41;
    private static final String CHANNEL = "media_transfers";
    private static final String RESULTS = "media_results";

    static boolean requestPermission(Activity activity) {
        if (Build.VERSION.SDK_INT < 33 || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED) return false;
        var settings = activity.getSharedPreferences("downloads", Context.MODE_PRIVATE);
        if (settings.getBoolean("asked_notifications", false)) return false;
        settings.edit().putBoolean("asked_notifications", true).apply();
        activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST);
        return true;
    }

    private static Notification.Builder builder(Context context, String channel) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(channel, "Downloads",
            CHANNEL.equals(channel) ? NotificationManager.IMPORTANCE_LOW : NotificationManager.IMPORTANCE_DEFAULT));
        Intent target = new Intent(context, MainActivity.class).putExtra("open_files", true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(context, 0, target,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context, channel).setContentIntent(open).setOnlyAlertOnce(true);
    }

    static Notification active(Context context, JSONObject job) {
        Notification.Builder result = builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true)
            .setContentTitle(job == null ? "Wameed Downloads" : job.optString("name"));
        if (job == null) return result.setContentText("Preparing download…").setProgress(100, 0, true).build();
        int percent = job.optInt("progress", -1);
        if (job.optInt("status") == 4)
            return result.setContentText(job.optString("error")).setProgress(100, Math.max(0, percent), percent < 0).build();
        long bytes = job.optLong("bytes");
        long total = job.optLong("total");
        if (job.optBoolean("processing"))
            return result.setContentText("Converting or saving…").setProgress(100, 0, true).build();
        String detail = percent < 0 ? "Preparing download…" : "Downloading · " + percent + "%";
        if (total > 0)
            detail = Formatter.formatFileSize(context, bytes) + " / " + Formatter.formatFileSize(context, total)
                + " · " + percent + "%";
        if (job.optString("transferMode").equals("parallel"))
            detail += " · " + job.optInt("activeConnections") + " connections";
        else if (job.optString("transferMode").equals("single")) detail += " · Single connection (server limit)";
        return result.setContentText(detail).setProgress(100, Math.max(0, percent), percent < 0).build();
    }

    static void finished(Context context, JSONObject job, boolean success) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return;
        String detail = success ? job.optString("name") + " · " + Formatter.formatFileSize(context, job.optLong("bytes"))
            : job.optString("error", "Could not finish the download.");
        manager.notify(job.optString("id"), 1, builder(context, RESULTS)
            .setSmallIcon(success ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_notify_error)
            .setContentTitle(success ? "Download complete" : "Download failed")
            .setContentText(detail).setStyle(new Notification.BigTextStyle().bigText(detail)).setAutoCancel(true).build());
    }
}
