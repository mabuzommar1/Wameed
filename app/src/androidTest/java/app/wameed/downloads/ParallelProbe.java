package app.wameed.downloads;

import android.app.Instrumentation;
import android.os.Bundle;
import java.io.*;
import java.net.URI;
import java.nio.file.Files;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import org.json.*;

/** USB-local fixture only. Trust is pinned to the test certificate in this test APK. */
final class ParallelProbe {
    static void run(Instrumentation test, Bundle args) {
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(15000);
                StringBuilder dump = new StringBuilder();
                for (java.util.Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
                    if (!entry.getKey().getName().contains("pool-") && !entry.getKey().getName().contains("DownloadProbe")) continue;
                    dump.append(entry.getKey().getName()).append('\n');
                    for (StackTraceElement frame : entry.getValue()) dump.append(frame).append('\n');
                }
                Files.writeString(new File(test.getTargetContext().getFilesDir(), "parallel-stacks.txt").toPath(), dump.toString());
            } catch (Exception ignored) {}
        });
        watchdog.setDaemon(true); watchdog.start();
        JSONObject report = new JSONObject();
        SSLSocketFactory original = HttpsURLConnection.getDefaultSSLSocketFactory();
        String id = null;
        File directory = new File(test.getTargetContext().getCacheDir(), "parallel-probe-" + System.nanoTime());
        directory.mkdir();
        MediaTransfers transfers = MediaTransfers.get(test.getTargetContext());
        android.os.PowerManager.WakeLock testLock = test.getTargetContext().getSystemService(android.os.PowerManager.class)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Wameed:LocalVerification");
        testLock.acquire(180000);
        try {
            KeyStore keys = KeyStore.getInstance(KeyStore.getDefaultType()); keys.load(null);
            try (InputStream in = test.getContext().getAssets().open("fixture-cert.pem")) {
                keys.setCertificateEntry("fixture", CertificateFactory.getInstance("X.509").generateCertificate(in));
            }
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); trust.init(keys);
            SSLContext tls = SSLContext.getInstance("TLS"); tls.init(null, trust.getTrustManagers(), null);
            HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
            String base = "https://localhost:18443";
            byte[] expected = new byte[4 * 1024 * 1024]; for (int i = 0; i < expected.length; i++) expected[i] = (byte)(i % 251);
            long singleMs = 0, parallelMs = 0;
            for (String mode : new String[]{"single", "novalidator"}) {
                File output = new File(directory, mode); AtomicInteger peak = new AtomicInteger();
                long begin = android.os.SystemClock.elapsedRealtime();
                SegmentedHttp.downloadWithHeaders(URI.create(base + "/" + mode), output, mode.equals("single") ? 8 : 16, null, () -> true, (a,b) -> {},
                    (kind, active, reason) -> peak.accumulateAndGet(active, Math::max));
                long duration = android.os.SystemClock.elapsedRealtime() - begin;
                if (!Arrays.equals(expected, Files.readAllBytes(output.toPath()))) throw new AssertionError("Byte mismatch: " + mode);
                if (!mode.equals("single") && peak.get() < 8) throw new AssertionError("Expected parallel requests: " + peak.get());
                if (mode.equals("single")) singleMs = duration;
                if (mode.equals("novalidator")) parallelMs = duration;
                report.put(mode, new JSONObject().put("peakConnections", peak.get()).put("durationMs", duration).put("bytes", output.length()));
            }
            report.put("controlledSpeedup", (double)singleMs / parallelMs);
            // Explicit immutable-CDN mode: retain checkpoints without a server ETag,
            // but validate saved part boundaries before using them on the retry.
            File resumed = new File(directory, "sampled-resume");
            java.util.concurrent.atomic.AtomicBoolean active = new java.util.concurrent.atomic.AtomicBoolean(true);
            try {
                SegmentedHttp.downloadWithHeaders(URI.create(base + "/novalidator"), resumed, 8, null, active::get,
                    (bytes,total) -> { if (bytes > 1048576) active.set(false); }, (mode, count, reason) -> {}, true);
                throw new AssertionError("Expected interruption");
            } catch (IOException expectedFailure) {}
            long saved = 0; for (int i=0;i<8;i++) saved += new File(resumed + ".seg" + i).length();
            if (saved == 0 || saved >= expected.length) throw new AssertionError("Invalid saved checkpoint size: " + saved);
            java.util.concurrent.atomic.AtomicBoolean checked = new java.util.concurrent.atomic.AtomicBoolean();
            SegmentedHttp.downloadWithHeaders(URI.create(base + "/novalidator"), resumed, 8, null, () -> true,
                (bytes,total) -> {}, (mode, count, reason) -> { if (mode.equals("checking")) checked.set(true); }, true);
            requireBytes(expected, resumed);
            if (!checked.get()) throw new AssertionError("Saved pieces were not checked");
            report.put("sampledResumeRetainedBytes", saved).put("sampledResumeChecks", true);
            if (args.getBoolean("merge", true)) {
                id = transfers.enqueue(base + "/video", "Local parallel test", DownloadRequests.Option.ORIGINAL, false);
                transfers.allowWork();
                var prepare = MediaTransfers.class.getDeclaredMethod("prepareEngine"); prepare.setAccessible(true); prepare.invoke(transfers);
                var generation = MediaTransfers.class.getDeclaredField("runGeneration"); generation.setAccessible(true);
                JSONObject info = new JSONObject().put("requested_formats", new JSONArray()
                    .put(new JSONObject().put("protocol", "https").put("url", base + "/video").put("ext", "mp4"))
                    .put(new JSONObject().put("protocol", "https").put("url", base + "/audio").put("ext", "m4a")));
                File merged = transfers.downloadResolved(id, info, directory, DownloadRequests.Option.ORIGINAL, generation.getLong(transfers));
                android.media.MediaMetadataRetriever metadata = new android.media.MediaMetadataRetriever();
                try {
                    metadata.setDataSource(merged.getAbsolutePath());
                    if (!"yes".equals(metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                        || !"yes".equals(metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)))
                        throw new AssertionError("Merged media missing a track");
                    report.put("mergedDurationMs", metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
                } finally { metadata.release(); }
                JSONArray jobs = new JSONArray(); transfers.appendTo(jobs);
                for (int i=0;i<jobs.length();i++) if (jobs.getJSONObject(i).getString("id").equals(id)) {
                    int peak = jobs.getJSONObject(i).optInt("peakConnections");
                    if (peak < 1) throw new AssertionError("Resolved media did not report a connection");
                    report.put("resolvedStreamsPeak", peak);
                }
            }
            report.put("success", true);
        } catch (Throwable error) {
            try { report.put("success", false).put("failure", android.util.Log.getStackTraceString(error)); } catch (JSONException ignored) {}
        } finally {
            if (testLock.isHeld()) testLock.release();
            HttpsURLConnection.setDefaultSSLSocketFactory(original);
            if (id != null) transfers.remove(id);
            File[] files = directory.listFiles(); if (files != null) for (File file : files) file.delete(); directory.delete();
        }
        try { Files.writeString(new File(test.getTargetContext().getFilesDir(), "parallel-probe.json").toPath(), report.toString(2)); } catch (IOException | JSONException ignored) {}
        Bundle result = new Bundle(); result.putString("report", report.toString()); test.finish(report.optBoolean("success") ? -1 : 0, result);
    }
    private static void requireBytes(byte[] expected, File file) throws Exception {
        if (!Arrays.equals(expected, Files.readAllBytes(file.toPath()))) throw new AssertionError("Resumed media mismatch");
    }
}
