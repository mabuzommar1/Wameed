package app.wameed.downloads;

import android.app.*;
import android.content.*;
import android.os.*;
import java.io.File;
import java.nio.file.Files;
import org.json.*;
import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.RemoteMessage;

/** Local processing tests. Does not claim a message was delivered through FCM. */
final class UpdateProbe {
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    static void run(Instrumentation test) {
        Context context = test.getTargetContext();
        var prefs = AppUpdates.state(context);
        var snapshot = new java.util.HashMap<String,Object>(prefs.getAll());
        JSONObject report = new JSONObject();
        Activity activity = null;
        try {
            long installed = AppUpdates.installed(context);
            JSONObject fixture = new JSONObject().put("versionCode", installed + 1).put("versionName", "TEST")
                .put("downloadUrl", "https://firebase.google.com/").put("notes", "اختبار محلي لتنبيه التحديث — ليس إصدارًا للنشر.");
            require(UpdateNotice.parse(fixture.toString(), installed, Build.VERSION.SDK_INT) != null, "New version rejected");
            int checks = 1;
            for (JSONObject invalid : new JSONObject[]{
                new JSONObject(fixture.toString()).put("versionCode", installed),
                new JSONObject(fixture.toString()).put("versionCode", installed - 1),
                new JSONObject(fixture.toString()).put("downloadUrl", "http://example.com/update.apk"),
                new JSONObject(fixture.toString()).put("downloadUrl", "https://user:password@example.com/update.apk"),
                new JSONObject(fixture.toString()).put("packageName", "other.application"),
                new JSONObject(fixture.toString()).put("minSdk", Build.VERSION.SDK_INT + 1),
                new JSONObject(fixture.toString()).put("versionCode", "not-a-number"), new JSONObject()}) {
                require(UpdateNotice.parse(invalid.toString(), installed, Build.VERSION.SDK_INT) == null, "Unsafe/old update accepted"); checks++;
            }
            report.put("validationChecks", checks);
            FirebaseApp app = FirebaseApp.getInstance();
            require(app.getOptions().getApplicationId().equals(context.getString(R.string.google_app_id)), "Firebase app ID mismatch");
            report.put("firebaseInitialized", true).put("projectId", app.getOptions().getProjectId());
            UpdateMessagingService.handle(context, new RemoteMessage.Builder("local-test")
                .addData("update", fixture.toString()).build());
            require(AppUpdates.cached(context) != null, "FCM data route did not cache notice");
            report.put("localMessageProcessed", true);
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            require(manager.getNotificationChannel(AppUpdates.CHANNEL) != null, "Update channel missing");
            boolean found = false;
            for (var notification : manager.getActiveNotifications()) if (notification.getId() == AppUpdates.NOTIFICATION) found = true;
            report.put("notificationVisible", found).put("notificationsAllowed", manager.areNotificationsEnabled());
            if (manager.areNotificationsEnabled()) require(found, "Update notification not posted");
            Intent intent = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            activity = test.startActivitySync(intent);
            test.waitForIdleSync();
            final Activity screen = activity;
            final boolean[] dialogVerified = {false};
            test.runOnMainSync(() -> {
                try {
                    var field = AppUpdates.class.getDeclaredField("dialogs"); field.setAccessible(true);
                    @SuppressWarnings("unchecked") var dialogs = (java.util.Map<Activity, AlertDialog>)field.get(null);
                    AlertDialog dialog = dialogs.get(screen);
                    require(dialog != null && dialog.isShowing(), "Cached update dialog not visible");
                    require("تحديث الآن".contentEquals(dialog.getButton(AlertDialog.BUTTON_POSITIVE).getText()), "Update button missing");
                    AppUpdates.fromIntent(screen, new Intent().putExtra("update", "{\"downloadUrl\":\"https://untrusted.invalid\"}"));
                    require(AppUpdates.cached(context).downloadUrl.equals("https://firebase.google.com/"), "Public launcher changed update URL");
                    dialogVerified[0] = true;
                } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
            });
            report.put("dialogAndButton", dialogVerified[0]).put("untrustedLauncherIgnored", true);
            var screenshot = test.getUiAutomation().takeScreenshot();
            if (screenshot != null) try (var out = new java.io.FileOutputStream(new File(context.getFilesDir(), "update-dialog-test.png"))) {
                screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out); screenshot.recycle();
            }
            report.put("remoteDeliveryTested", false).put("success", true);
        } catch (Throwable error) {
            try { report.put("success", false).put("failure", android.util.Log.getStackTraceString(error)); } catch (JSONException ignored) {}
        } finally {
            if (activity != null) {
                final Activity screen = activity;
                test.runOnMainSync(() -> { AppUpdates.dispose(screen); screen.finish(); });
            }
            context.getSystemService(NotificationManager.class).cancel(AppUpdates.NOTIFICATION);
            var editor = prefs.edit();
            for (String key : new String[]{"notice", "notifiedVersion", "dismissedVersion", "remindAfter"}) {
                Object value = snapshot.get(key);
                if (value == null) editor.remove(key); else if (value instanceof String) editor.putString(key, (String)value);
                else if (value instanceof Long) editor.putLong(key, (Long)value);
            }
            editor.commit();
        }
        try { Files.writeString(new File(context.getFilesDir(), "update-probe.json").toPath(), report.toString(2)); } catch (Exception ignored) {}
        Bundle results = new Bundle(); results.putString("report", report.toString()); test.finish(report.optBoolean("success") ? -1 : 0, results);
    }
}
