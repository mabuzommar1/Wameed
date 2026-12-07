package app.wameed.downloads;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import android.widget.FrameLayout;
import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URI;

public class MainActivity extends Activity {
    private static final String PAGE = "file:///android_asset/index.html";
    private WebView web;
    private DownloadManager downloads;
    private SharedPreferences saved;
    private MediaTransfers media;
    private BannerAds bannerAds;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        downloads = getSystemService(DownloadManager.class);
        saved = getSharedPreferences("downloads", MODE_PRIVATE);
        media = MediaTransfers.get(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xffffcd26);
        web = new WebView(this);
        web.setBackgroundColor(0xffffcd26);
        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        layout.addView(web, new android.widget.LinearLayout.LayoutParams(-1, 0, 1));
        bannerAds = new BannerAds(this, layout);
        root.addView(layout, new FrameLayout.LayoutParams(-1, -1));
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return WindowInsets.CONSUMED;
            });

        }
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.setWebChromeClient(new android.webkit.WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "AndroidDownloads");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return true; }
            @Override public void onPageFinished(WebView view, String url) { openFiles(getIntent()); }
        });
        setContentView(root);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            root.post(() -> {
                android.view.WindowInsetsController controller = root.getWindowInsetsController();
                if (controller != null) {
                    int appearance = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(appearance, appearance);
                }
            });
        }
        web.loadUrl(PAGE);
        AppUpdates.fromIntent(this, getIntent());
        root.post(() -> DownloadNotifications.requestPermission(this));
        root.post(() -> bannerAds.start());
    }
    @Override protected void onResume() {
        super.onResume();
        if (bannerAds != null) bannerAds.resume();
        AppUpdates.check(this, false);
        if (media != null && media.current() != null) {
            TransferRecovery.schedule(this);
            var connectivity = getSystemService(android.net.ConnectivityManager.class);
            var capabilities = connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
            if (capabilities != null && capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                try { MediaService.startTransfers(this); }
                catch (RuntimeException e) { android.util.Log.w("WameedDownloads", "Pending transfers await system scheduling"); }
            }
        }
    }
    @Override protected void onPause() {
        if (bannerAds != null) bannerAds.pause();
        super.onPause();
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openFiles(intent);
        AppUpdates.fromIntent(this, intent);
    }

    private void openFiles(Intent intent) {
        if (PAGE.equals(web.getUrl()) && intent.getBooleanExtra("open_files", false)) {
            intent.removeExtra("open_files");
            web.evaluateJavascript("show('files')", null);
        }
    }
    static URI https(String input) throws Exception {
        if (input == null || input.length() > 8192) throw new Exception("Enter a valid HTTPS URL.");
        URI uri = new URI(input.trim());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null)
            throw new Exception("Enter a valid HTTPS URL.");
        return uri;
    }
    private JSONObject record(Cursor c) throws Exception {
        return new JSONObject()
            .put("id", c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)))
            .put("name", c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)))
            .put("status", c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)))
            .put("bytes", c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)))
            .put("total", c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)))
            .put("type", c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE)))
            .put("reason", c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)))
            .put("created", c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP)));
    }
    public final class Bridge {
        @JavascriptInterface public String pauseMedia(String id) {
            try { return media.pause(id) ? "{\"ok\":true}" : "{\"ok\":false}"; }
            catch (Exception e) { return "{\"error\":" + JSONObject.quote(DownloadRequests.error(e)) + "}"; }
        }
        @JavascriptInterface public String resumeMedia(String id) {
            try {
                if (!media.resume(id)) return "{\"ok\":false}";
                try { MediaService.startTransfers(MainActivity.this); }
                catch (RuntimeException e) { media.pause(id); throw e; }
                return "{\"ok\":true}";
            } catch (Exception e) { return "{\"error\":" + JSONObject.quote(DownloadRequests.error(e)) + "}"; }
        }
        @JavascriptInterface public String versionName() {
            try {
                return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (android.content.pm.PackageManager.NameNotFoundException error) {
                return "";
            }
        }
        @JavascriptInterface public void adsPage(String page) { runOnUiThread(() -> bannerAds.setHome("home".equals(page))); }
        @JavascriptInterface public void adPrivacy() { runOnUiThread(() -> bannerAds.showPrivacy()); }
        @JavascriptInterface public String videoQuality() { return DownloadRequests.videoOption(MainActivity.this).name(); }
        @JavascriptInterface public void setVideoQuality(String quality) {
            if ("SMART".equals(quality) || "ORIGINAL".equals(quality)) saved.edit().putString("video_quality", quality).apply();
        }
        @JavascriptInterface public void checkUpdates() { runOnUiThread(() -> AppUpdates.check(MainActivity.this, true)); }
        @JavascriptInterface public String retryMedia(String id) {
            try {
                if (!media.requeue(id)) return "{\"needsLink\":true}";
                try {
                    MediaService.startTransfers(MainActivity.this);
                } catch (RuntimeException e) {
                    media.retryStartFailed(id);
                    throw e;
                }
                runOnUiThread(() -> {
                    getSystemService(android.app.NotificationManager.class).cancel(id, 1);
                    DownloadNotifications.requestPermission(MainActivity.this);
                });
                return "{\"ok\":true}";
            } catch (Exception e) {
                return "{\"error\":" + JSONObject.quote(DownloadRequests.error(e)) + "}";
            }
        }

        @JavascriptInterface public String retryDirect(long id) {
            if (!saved.getBoolean("job:" + id, false)) return "{\"needsLink\":true}";
            try (Cursor c = downloads.query(new DownloadManager.Query().setFilterById(id))) {
                if (c == null || !c.moveToFirst() || c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    != DownloadManager.STATUS_FAILED) return "{\"needsLink\":true}";
                String url = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_URI));
                if (url == null || url.isEmpty()) return "{\"needsLink\":true}";
                var option = "audio/mpeg".equals(c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE)))
                    ? DownloadRequests.Option.AUDIO : DownloadRequests.Option.ORIGINAL;
                DownloadRequests.enqueue(MainActivity.this, url, option);
                remove(id);
                return "{\"ok\":true}";
            } catch (Exception e) {
                return "{\"error\":" + JSONObject.quote(DownloadRequests.error(e)) + "}";
            }
        }

        @JavascriptInterface public String enqueue(String input, String format) {
            try {
                DownloadRequests.enqueue(MainActivity.this, input, DownloadRequests.Option.valueOf(format));
                runOnUiThread(() -> DownloadNotifications.requestPermission(MainActivity.this));
                return "{\"ok\":true}";
            } catch (Exception e) {
                return "{\"error\":" + JSONObject.quote(DownloadRequests.error(e)) + "}";
            }
        }
        @JavascriptInterface public String jobs() {
            JSONArray result = new JSONArray();
            try (Cursor c = downloads.query(new DownloadManager.Query())) {
                while (c != null && c.moveToNext()) {
                    JSONObject row = record(c);
                    if (saved.getBoolean("job:" + row.getLong("id"), false)) result.put(row);
                }
            } catch (Exception ignored) {}
            media.appendTo(result);
            return result.toString();
        }
        @JavascriptInterface public void removeMedia(String id) { media.remove(id); }
        @JavascriptInterface public void openMedia(String id) {
            JSONObject item = media.completed(id);
            if (item != null) openFile(Uri.parse(item.optString("uri")), item.optString("type"), item.optString("name"));
        }
        @JavascriptInterface public void remove(long id) {
            if (!saved.getBoolean("job:" + id, false)) return;
            if (downloads.remove(id) >= 0) saved.edit().remove("job:" + id).apply();
        }
        @JavascriptInterface public void open(long id) {
            if (!saved.getBoolean("job:" + id, false)) return;
            Uri uri = downloads.getUriForDownloadedFile(id);
            if (uri == null) return;
            openFile(uri, downloads.getMimeTypeForDownloadedFile(id), "");
        }
        private void openFile(Uri uri, String type, String name) {
            runOnUiThread(() -> {
                try {
                    Intent view = new Intent(MainActivity.this, PlayerActivity.class)
                        .setData(uri).putExtra("mime", type).putExtra("name", name);
                    startActivity(view);
                } catch (Exception e) { Toast.makeText(MainActivity.this, "تعذّر فتح الملف", Toast.LENGTH_SHORT).show(); }
            });
        }
        @JavascriptInterface public void browse(String link) {
            try {
                Uri uri = Uri.parse(https(link).toASCIIString());
                runOnUiThread(() -> {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); }
                    catch (Exception e) { Toast.makeText(MainActivity.this, "No browser is available.", Toast.LENGTH_SHORT).show(); }
                });
            } catch (Exception ignored) {}
        }
        @JavascriptInterface public boolean wifiOnly() { return saved.getBoolean("wifi", false); }
        @JavascriptInterface public boolean highParallelism() { return saved.getBoolean("high_parallelism", false); }
        @JavascriptInterface public void setHighParallelism(boolean enabled) {
            saved.edit().putBoolean("high_parallelism", enabled).apply();
        }
        @JavascriptInterface public void setWifiOnly(boolean wifi) { saved.edit().putBoolean("wifi", wifi).apply(); }
        @JavascriptInterface public String paste() {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0 || clip.getItemAt(0).getText() == null) return "";
            return clip.getItemAt(0).getText().toString().trim();
        }
    }
    @Override protected void onDestroy() {
        if (bannerAds != null) bannerAds.destroy();
        AppUpdates.dispose(this);
        web.removeJavascriptInterface("AndroidDownloads"); web.destroy(); super.onDestroy();
    }
}

