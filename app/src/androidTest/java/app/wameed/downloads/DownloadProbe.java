package app.wameed.downloads;

import android.app.Instrumentation;
import android.os.Bundle;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import java.io.File;
import java.nio.file.Files;
import org.json.JSONArray;
import org.json.JSONObject;

/** Device-only checks: exercises the production transfer worker and verifies saved media. */
public final class DownloadProbe extends Instrumentation {
    private Bundle arguments;
    @Override public void onCreate(Bundle args) { arguments = args; start(); }
    @Override public void onStart() {
        if ("quality".equals(arguments.getString("mode"))) { QualityProbe.run(this); return; }
        if ("updates".equals(arguments.getString("mode"))) { UpdateProbe.run(this); return; }
        if ("segments".equals(arguments.getString("mode"))) { ParallelProbe.run(this, arguments); return; }
        JSONObject report = new JSONObject();
        int code = 0;
        try {
            var context = getTargetContext();
            String url = arguments.getString("url", "https://www.tiktok.com/@lamyse/video/7709854258362879239");
            var transfers = MediaTransfers.get(context);
            var prepare = MediaTransfers.class.getDeclaredMethod("prepareEngine");
            prepare.setAccessible(true);
            prepare.invoke(transfers);
            String mode = arguments.getString("mode", "probe");
            if (!mode.equals("local")) try {
                report.put("addresses", new JSONArray(java.util.Arrays.stream(
                    java.net.InetAddress.getAllByName("www.tiktok.com")).map(java.net.InetAddress::getHostAddress).toArray()));
            } catch (Exception e) { report.put("dnsError", e.toString()); }
            if (mode.equals("local")) {
                String canonical = "https://www.tiktok.com/@example/video/7709854258362879239";
                String tracked = "https://m.tiktok.com/@example/video/7709854258362879239?_r=1&share_item_id=7709854258362879239";
                if (!canonical.equals(MediaTransfers.normalizeMediaUrl(tracked))) throw new Exception("Canonical link check failed");
                String shortLink = "https://vt.tiktok.com/ZSpTeQFn9/?share=1";
                if (!shortLink.equals(MediaTransfers.normalizeMediaUrl(shortLink))) throw new Exception("Short-link redirect arguments lost");
                String other = "https://www.instagram.com/reel/Dfm_-XDs3uj/?test=1";
                if (!other.equals(MediaTransfers.normalizeMediaUrl(other))) throw new Exception("Unrelated platform link changed");
                String lookalike = "https://www.tiktok.com.example.org/@example/video/7709854258362879239?test=1";
                if (!lookalike.equals(MediaTransfers.normalizeMediaUrl(lookalike))) throw new Exception("Host validation failed");
                File engine = new File(context.getNoBackupFilesDir(), "youtubedl-android/yt-dlp/yt-dlp");
                long modified = engine.lastModified();
                BundledExtractor.install(context);
                if (engine.lastModified() != modified) throw new Exception("Unchanged extractor was reinstalled");
                YoutubeDLRequest request = new YoutubeDLRequest(java.util.Collections.emptyList());
                request.addOption("--version");
                String version = YoutubeDL.INSTANCE.execute(request, "engine-version", null).getOut().trim();
                if (!version.equals("2026.10.26")) throw new Exception("Old engine is still active: " + version);
                report.put("engineVersion", version).put("urlChecks", 4).put("idempotentInstall", true);
            } else if (mode.equals("probe")) {
                YoutubeDLRequest request = new YoutubeDLRequest(url);
                request.addOption("--verbose");
                request.addOption("--skip-download");
                request.addOption("--socket-timeout", "20");
                request.addOption("--retries", "0");
                var result = YoutubeDL.INSTANCE.execute(request, "tiktok-probe", null);
                report.put("output", result.getOut()).put("errorOutput", result.getErr());
            } else {
                var option = DownloadRequests.Option.valueOf(arguments.getString("option", "ORIGINAL"));
                String id = transfers.enqueue(url, java.net.URI.create(url).getHost(), option, false);
                transfers.startPending();
                long deadline = System.currentTimeMillis() + 240_000;
                JSONObject job = null;
                while (System.currentTimeMillis() < deadline) {
                    JSONArray jobs = new JSONArray();
                    transfers.appendTo(jobs);
                    for (int i = 0; i < jobs.length(); i++)
                        if (id.equals(jobs.getJSONObject(i).getString("id"))) job = jobs.getJSONObject(i);
                    if (job != null && job.optInt("status") >= 8) break;
                    Thread.sleep(1000);
                }
                report.put("job", job);
                if (job == null || job.optInt("status") != 8) throw new Exception("Transfer did not complete");
                android.net.Uri uri = android.net.Uri.parse(job.getString("uri"));
                try (var fd = context.getContentResolver().openFileDescriptor(uri, "r")) {
                    if (fd == null || fd.getStatSize() <= 0) throw new Exception("Saved file is empty");
                    report.put("savedBytes", fd.getStatSize());
                }
                var metadata = new android.media.MediaMetadataRetriever();
                try {
                    metadata.setDataSource(context, uri);
                    report.put("durationMs", metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
                    report.put("hasVideo", metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO));
                    report.put("hasAudio", metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO));
                } finally { metadata.release(); }
            }
            report.put("success", true);
        } catch (Throwable error) {
            try { report.put("success", false).put("failure", android.util.Log.getStackTraceString(error)); } catch (Exception ignored) {}
            code = -1;
        }
        try { Files.writeString(new File(getTargetContext().getFilesDir(), "download-probe.json").toPath(), report.toString(2)); }
        catch (Exception ignored) {}
        Bundle results = new Bundle(); results.putString("report", report.toString());
        finish(code, results);
    }
}
