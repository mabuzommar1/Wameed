package app.wameed.downloads;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.remoteconfig.FirebaseRemoteConfig;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings;
import java.util.Collections;

final class AppUpdates {
    static final String CHANNEL = "app_updates";
    static final String TOPIC = "wameed_updates";
    static final String KEY = "wameed_update";
    static final int NOTIFICATION = 240;
    private static final long DAY = 86400000L;
    private static final java.util.Set<Activity> checking = Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private static final java.util.Set<Activity> manualPending = Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<Activity, AlertDialog> dialogs = new java.util.WeakHashMap<>();

    static android.content.SharedPreferences state(Context context) {
        return context.getSharedPreferences("app_updates", Context.MODE_PRIVATE);
    }
    static long installed(Context context) {
        try { return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).getLongVersionCode(); }
        catch (PackageManager.NameNotFoundException e) { return Long.MAX_VALUE; }
    }
    static void initialize(Context context) {
        context.getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT));
        FirebaseRemoteConfig config = FirebaseRemoteConfig.getInstance();
        config.setConfigSettingsAsync(new FirebaseRemoteConfigSettings.Builder().setMinimumFetchIntervalInSeconds(21600).setFetchTimeoutInSeconds(12).build());
        config.setDefaultsAsync(Collections.singletonMap(KEY, "{}"));
        subscribe(context);
    }
    static void subscribe(Context context) {
        Context app = context.getApplicationContext();
        FirebaseMessaging.getInstance().subscribeToTopic(TOPIC).addOnCompleteListener(task ->
            state(app).edit().putBoolean("topicSubscribed", task.isSuccessful()).apply());
        FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task ->
            state(app).edit().putBoolean("tokenReady", task.isSuccessful()).apply());
    }
    static UpdateNotice cached(Context context) {
        return UpdateNotice.parse(state(context).getString("notice", "{}"), installed(context), Build.VERSION.SDK_INT);
    }
    static void receive(Context context, String json) {
        UpdateNotice notice = UpdateNotice.parse(json, installed(context), Build.VERSION.SDK_INT);
        if (notice == null) return;
        UpdateNotice current = cached(context);
        if (current != null && current.versionCode > notice.versionCode) return;
        state(context).edit().putString("notice", json).apply();
        if (state(context).getLong("notifiedVersion", 0) != notice.versionCode) {
            if (announce(context, "تحديث وميض " + notice.versionName, "نسخة جديدة متاحة. اضغط لعرض التحديث."))
                state(context).edit().putLong("notifiedVersion", notice.versionCode).apply();
        }
    }
    static boolean announce(Context context, String title, String body) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return false;
        Intent intent = new Intent(context, MainActivity.class).putExtra("check_updates", true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(context, NOTIFICATION, intent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        manager.notify(NOTIFICATION, new Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title == null ? "وميض" : title).setContentText(body == null ? "" : body)
            .setStyle(new Notification.BigTextStyle().bigText(body == null ? "" : body))
            .setContentIntent(open).setAutoCancel(true).build());
        return true;
    }
    static void check(Activity activity, boolean manual) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (checking.contains(activity)) { if (manual) manualPending.add(activity); return; }
        checking.add(activity);
        if (cached(activity) == null) activity.getSystemService(NotificationManager.class).cancel(NOTIFICATION);
        else show(activity, manual);
        FirebaseRemoteConfig config = FirebaseRemoteConfig.getInstance();
        if (manual) {
            Toast.makeText(activity, "جارٍ البحث عن تحديث…", Toast.LENGTH_SHORT).show();
            config.fetch(0).continueWithTask(task -> {
                if (!task.isSuccessful()) throw task.getException() == null ? new IllegalStateException("Fetch failed") : task.getException();
                return config.activate();
            }).addOnCompleteListener(task -> complete(activity, task.isSuccessful(), true));
        } else config.fetchAndActivate().addOnCompleteListener(task -> complete(activity, task.isSuccessful(), false));
    }
    private static void complete(Activity activity, boolean success, boolean manual) {
        checking.remove(activity);
        boolean repeatManual = manualPending.remove(activity);
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (repeatManual && !manual) { check(activity, true); return; }
        if (success) receive(activity, FirebaseRemoteConfig.getInstance().getString(KEY));
        if (cached(activity) != null) show(activity, manual);
        else if (manual) Toast.makeText(activity, success ? "أنت تستخدم أحدث إصدار متاح." : "تعذّر فحص التحديثات. تأكد من اتصال الإنترنت.", Toast.LENGTH_LONG).show();
    }
    static void fromIntent(Activity activity, Intent intent) {
        // Launcher intents are public: only trusted FCM service/Remote Config may
        // store an update URL. A notification tap can request a trusted fetch.
        if (intent.getBooleanExtra("check_updates", false) || intent.hasExtra("google.message_id") || intent.hasExtra("gcm.message_id")) {
            intent.removeExtra("check_updates"); check(activity, true);
        }
    }
    private static void show(Activity activity, boolean manual) {
        UpdateNotice notice = cached(activity);
        if (notice == null || activity.isFinishing() || activity.isDestroyed() || dialogs.containsKey(activity)) return;
        long now = System.currentTimeMillis();
        if (!manual && state(activity).getLong("dismissedVersion", 0) == notice.versionCode
            && state(activity).getLong("remindAfter", 0) > now) return;
        AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle("تحديث وميض " + notice.versionName)
            .setMessage(notice.notes.isEmpty() ? "نسخة جديدة من وميض متاحة." : notice.notes)
            .setPositiveButton("تحديث الآن", (d, which) -> {
                try { activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(notice.downloadUrl))); }
                catch (ActivityNotFoundException e) { Toast.makeText(activity, "لا يوجد تطبيق لفتح رابط التحديث.", Toast.LENGTH_LONG).show(); }
            })
            .setNegativeButton("لاحقًا", (d, which) -> {}).create();
        dialogs.put(activity, dialog);
        dialog.setOnDismissListener(d -> {
            dialogs.remove(activity);
            state(activity).edit().putLong("dismissedVersion", notice.versionCode).putLong("remindAfter", now + DAY).apply();
        });
        dialog.show();
    }
    static void dispose(Activity activity) {
        checking.remove(activity);
        manualPending.remove(activity);
        AlertDialog dialog = dialogs.remove(activity);
        if (dialog != null) { dialog.setOnDismissListener(null); dialog.dismiss(); }
    }
}
