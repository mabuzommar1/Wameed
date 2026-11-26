package app.wameed.downloads;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Toast;
import com.google.android.gms.ads.*;
import com.google.android.ump.*;

final class BannerAds {
    private final Activity activity;
    private final LinearLayout container;
    private final ConsentInformation consent;
    private AdView ad;
    private boolean home = true;
    private boolean loaded;
    private boolean destroyed;
    private boolean loading;
    private boolean paused;

    BannerAds(Activity activity, LinearLayout parent) {
        this.activity = activity;
        consent = UserMessagingPlatform.getConsentInformation(activity);
        container = new LinearLayout(activity);
        container.setGravity(Gravity.CENTER);
        container.setBackgroundColor(0xfffafafa);
        int gap = Math.round(12 * activity.getResources().getDisplayMetrics().density);
        container.setPadding(0, gap, 0, gap);
        container.setVisibility(View.GONE);
        parent.addView(container, new LinearLayout.LayoutParams(-1, -2));
    }

    void start() {
        if (destroyed) return;
        consent.requestConsentInfoUpdate(activity, new ConsentRequestParameters.Builder().build(),
            () -> UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity, error -> requestAd()),
            error -> requestAd());
    }

    private void requestAd() {
        if (destroyed || loading || !consent.canRequestAds()) return;
        loading = true;
        MobileAds.initialize(activity, status -> activity.runOnUiThread(() -> {
            if (destroyed) return;
            ad = new AdView(activity);
            ad.setAdSize(AdSize.BANNER);
            boolean debug = (activity.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            ad.setAdUnitId(debug ? "ca-app-pub-3940256099942544/6300978111"
                : "ca-app-pub-7281323779944158/2310577256");
            ad.setAdListener(new AdListener() {
                @Override public void onAdLoaded() {
                    loaded = true;
                    updateVisibility();
                    android.util.Log.i("WameedAds", "Banner loaded");
                }
                @Override public void onAdFailedToLoad(LoadAdError error) {
                    loaded = false;
                    updateVisibility();
                    android.util.Log.w("WameedAds", "Banner unavailable: " + error.getCode());
                }
            });
            container.addView(ad);
            ad.loadAd(new AdRequest.Builder().build());
            if (paused) ad.pause();
        }));
    }

    void setHome(boolean value) {
        home = value;
        updateVisibility();
    }

    private void updateVisibility() {
        container.setVisibility(home && loaded && !destroyed && consent.canRequestAds()
            ? View.VISIBLE : View.GONE);
    }

    void pause() {
        paused = true;
        if (ad != null) ad.pause();
    }

    void resume() {
        paused = false;
        if (ad != null) ad.resume();
    }

    void showPrivacy() {
        if (consent.getPrivacyOptionsRequirementStatus() != ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED) {
            Toast.makeText(activity, "لا توجد خيارات خصوصية مطلوبة حاليًا", Toast.LENGTH_SHORT).show();
            return;
        }
        UserMessagingPlatform.showPrivacyOptionsForm(activity, error -> {
            updateVisibility();
            requestAd();
        });
    }

    void destroy() {
        destroyed = true;
        if (ad != null) ad.destroy();
    }
}
