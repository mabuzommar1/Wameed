package app.wameed.downloads;

public final class WameedApp extends android.app.Application {
    @Override public void onCreate() {
        super.onCreate();
        AppUpdates.initialize(this);
    }
}
