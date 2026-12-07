package app.wameed.downloads;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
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
    private boolean consentChecking;
    private boolean initialized;
    private int failures;
    private long retryAt;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable retry = this::start;
    private final ConnectivityManager connectivity;
    private Network validatedNetwork;
    private final ConnectivityManager.NetworkCallback connection = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
            if (destroyed) return;
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                onLost(network);
                return;
            }
            if (network.equals(validatedNetwork)) return;
            validatedNetwork = network;
            retryAt = 0;
            handler.removeCallbacks(retry);
            start();
        }

        @Override public void onLost(Network network) {
            if (network.equals(validatedNetwork)) validatedNetwork = null;
        }
    };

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
        connectivity = activity.getSystemService(ConnectivityManager.class);
        connectivity.registerDefaultNetworkCallback(connection, handler);
    }

    void start() {
        if (destroyed || paused || !home || loaded || loading || consentChecking) return;
        if (SystemClock.elapsedRealtime() < retryAt) {
            scheduleRetry();
            return;
        }
        if (initialized && consent.canRequestAds()) {
            requestAd();
            return;
        }
        consentChecking = true;
        consent.requestConsentInfoUpdate(activity, new ConsentRequestParameters.Builder().build(),
            () -> {
                if (destroyed) return;
                if (paused || !home) { consentChecking = false; return; }
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity, error -> {
                    consentChecking = false;
                    if (consent.canRequestAds()) requestAd();
                    else if (error != null) failed("Consent form unavailable");
                });
            },
            error -> {
                consentChecking = false;
                if (consent.canRequestAds()) requestAd();
                else failed("Consent connection unavailable");
            });
    }

    private void requestAd() {
        if (destroyed || paused || !home || loaded || loading || !consent.canRequestAds()) return;
        loading = true;
        if (initialized) {
            ad.loadAd(new AdRequest.Builder().build());
            return;
        }
        MobileAds.initialize(activity, status -> activity.runOnUiThread(() -> {
            if (destroyed) return;
            initialized = true;
            ad = new AdView(activity);
            ad.setAdSize(AdSize.BANNER);
            boolean debug = (activity.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            ad.setAdUnitId(debug ? "ca-app-pub-3940256099942544/6300978111"
                : "ca-app-pub-7281323779944158/2310577256");
            ad.setAdListener(new AdListener() {
                @Override public void onAdLoaded() {
                    loading = false;
                    loaded = true;
                    failures = 0;
                    retryAt = 0;
                    handler.removeCallbacks(retry);
                    updateVisibility();
                    android.util.Log.i("WameedAds", "Banner loaded");
                }
                @Override public void onAdFailedToLoad(LoadAdError error) {
                    loading = false;
                    loaded = false;
                    updateVisibility();
                    failed("Banner unavailable (" + error.getCode() + "): " + error.getMessage());
                }
            });
            container.addView(ad);
            if (paused || !home) {
                loading = false;
                ad.pause();
            } else ad.loadAd(new AdRequest.Builder().build());
        }));
    }

    private void failed(String reason) {
        if (destroyed) return;
        long delay = Math.min(120000L, 30000L << Math.min(failures++, 2));
        retryAt = SystemClock.elapsedRealtime() + delay;
        android.util.Log.w("WameedAds", reason + "; retry in " + delay / 1000 + " seconds");
        scheduleRetry();
    }

    private void scheduleRetry() {
        handler.removeCallbacks(retry);
        if (!destroyed && !paused && home)
            handler.postDelayed(retry, Math.max(0, retryAt - SystemClock.elapsedRealtime()));
    }

    void setHome(boolean value) {
        home = value;
        updateVisibility();
        if (home) {
            if (ad != null && !paused) ad.resume();
            start();
        } else {
            handler.removeCallbacks(retry);
            if (ad != null) ad.pause();
        }
    }

    private void updateVisibility() {
        container.setVisibility(home && loaded && !destroyed && consent.canRequestAds()
            ? View.VISIBLE : View.GONE);
    }

    void pause() {
        paused = true;
        handler.removeCallbacks(retry);
        if (ad != null) ad.pause();
    }

    void resume() {
        paused = false;
        if (ad != null && home) ad.resume();
        start();
    }

    void showPrivacy() {
        if (consent.getPrivacyOptionsRequirementStatus() != ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED) {
            Toast.makeText(activity, "لا توجد خيارات خصوصية مطلوبة حاليًا", Toast.LENGTH_SHORT).show();
            return;
        }
        UserMessagingPlatform.showPrivacyOptionsForm(activity, error -> {
            updateVisibility();
            start();
        });
    }

    void destroy() {
        destroyed = true;
        connectivity.unregisterNetworkCallback(connection);
        handler.removeCallbacks(retry);
        if (ad != null) ad.destroy();
    }
}
