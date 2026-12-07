package app.wameed.downloads;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import org.json.JSONObject;

public final class UpdateMessagingService extends FirebaseMessagingService {
    @Override public void onNewToken(String token) {
        AppUpdates.subscribe(this);
    }
    @Override public void onMessageReceived(RemoteMessage message) {
        handle(this, message);
    }
    static void handle(android.content.Context context, RemoteMessage message) {
        String json = message.getData().get("update");
        if (json == null && message.getData().containsKey("versionCode")) json = new JSONObject(message.getData()).toString();
        if (json != null) {
            AppUpdates.receive(context, json);
            return;
        }
        RemoteMessage.Notification notification = message.getNotification();
        if (notification != null) AppUpdates.announce(context, notification.getTitle(), notification.getBody());
    }
}
