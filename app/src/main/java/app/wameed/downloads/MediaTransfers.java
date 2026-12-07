package app.wameed.downloads;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import org.json.JSONArray;
import org.json.JSONObject;
import kotlin.Unit;

final class MediaTransfers {
    private static MediaTransfers instance;
    private final Context context;
    private final SharedPreferences history;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, JSONObject> jobs = new LinkedHashMap<>();
    private final java.util.Set<String> scheduled = new java.util.HashSet<>();
    private long lastProgressSave;
    private boolean engineReady;
    private boolean suspended;
    private long runGeneration;

    static synchronized MediaTransfers get(Context context) {
        if (instance == null) instance = new MediaTransfers(context.getApplicationContext());
        return instance;
    }

    private MediaTransfers(Context context) {
        this.context = context;
        history = context.getSharedPreferences("media_transfers", Context.MODE_PRIVATE);
        try {
            JSONArray stored = new JSONArray(history.getString("jobs", "[]"));
            for (int i = 0; i < stored.length(); i++) {
                JSONObject job = stored.getJSONObject(i);
                if (job.getInt("status") < 8) {
                    if (job.has("url") && job.has("option")) {
                        job.put("status", job.optBoolean("userPaused") ? 4 : 1);
                        job.remove("processing");
                        job.remove("error");
                    } else {
                        job.put("status", 16).put("error", "Download interrupted. Submit the link again.");
                    }
                }
                jobs.put(job.getString("id"), job);
            }
        } catch (org.json.JSONException ignored) {}
    }

    synchronized String enqueue(String url, String host, DownloadRequests.Option option, boolean unmetered) throws Exception {
        String id = "media-" + UUID.randomUUID();
        String type = option.audio ? "audio/mpeg" : "video/mp4";
        JSONObject job = new JSONObject().put("id", id).put("name", host)
            .put("created", System.currentTimeMillis()).put("type", type)
            .put("url", url).put("option", option.name()).put("unmetered", unmetered)
            .put("qualityProfile", option.name())
            .put("connections", 8).put("status", 1).put("bytes", 0).put("total", -1);
        jobs.put(id, job);
        if (!history.edit().putString("jobs", new JSONArray(jobs.values()).toString()).commit()) {
            jobs.remove(id);
            throw new IOException("Could not save the download request.");
        }
        return id;
    }

    synchronized void startPending() {
        if (suspended) return;
        for (JSONObject job : jobs.values()) {
            String id = job.optString("id");
            int status = job.optInt("status");
            if ((status != 1 && status != 4) || job.optBoolean("userPaused") || scheduled.contains(id)) continue;
            boolean unmetered = job.optBoolean("unmetered");
            String wait = connectionWait(unmetered);
            if (wait != null) {
                if (status != 4 || !wait.equals(job.optString("error"))) update(id, 4, wait);
                continue;
            }
            if (job.optLong("retryAfter") > System.currentTimeMillis()) continue;
            job.remove("error");
            job.remove("retryAfter");
            update(id, 1, null);
            scheduled.add(id);
            String url = job.optString("url");
            var option = DownloadRequests.Option.valueOf(job.optString("option"));
            String type = job.optString("type");
            long generation = runGeneration;
            worker.execute(() -> transfer(id, url, option, unmetered, type, generation));
        }
    }

    synchronized void allowWork() { suspended = false; }

    synchronized void suspendWork() {
        suspended = true;
        runGeneration++;
        save();
        if (converter != null) converter.destroy();
        for (String id : scheduled) YoutubeDL.INSTANCE.destroyProcessById(id);
    }

    private synchronized boolean canRun(String id, long generation) {
        return !suspended && generation == runGeneration && isActive(id);
    }

    private String connectionWait(boolean unmetered) {
        var connectivity = context.getSystemService(ConnectivityManager.class);
        var network = connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
        if (network == null || !network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            return "Waiting for internet…";
        if (unmetered && !network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            return "Waiting for an unmetered connection…";
        return null;
    }

    private void transfer(String id, String url, DownloadRequests.Option option, boolean unmetered, String type,
                          long generation) {
        File directory = partialDirectory(id);
        Uri published = null;
        boolean retry = false;
        try {
            synchronized (this) {
                if (!isActive(id)) return;
                if (!canRun(id, generation)) throw new IOException("Background transfer paused.");
                update(id, 2, null);
            }
            String wait = connectionWait(unmetered);
            if (wait != null) throw new IOException(wait);
            File[] leftovers = directory.listFiles();
            if (!directory.isDirectory() && !directory.mkdir()) throw new IOException("Could not create the download folder.");
            URI direct = URI.create(url);
            String directPath = direct.getPath().toLowerCase(java.util.Locale.ROOT);
            boolean directMedia = directPath.endsWith(".mp4") || directPath.endsWith(".mp3");
            URI instagram = null;
            File[] instagramParts = directory.listFiles((dir, name) -> name.endsWith(".source"));
            boolean hasInstagramParts = instagramParts != null && instagramParts.length > 0;
            if (!directMedia) reportConnections(id, "resolving", 0, "Resolving media source");
            boolean legacyOriginal;
            synchronized (this) { legacyOriginal = option == DownloadRequests.Option.ORIGINAL && !jobs.get(id).has("qualityProfile"); }
            try {
                InstagramMedia.Resolved source = InstagramMedia.resolveWithTitle(url, legacyOriginal ? -1 : option.audio ? 0 : option.height);
                if (source != null) {
                    instagram = source.url;
                    rememberTitle(id, source.title);
                }
            }
            catch (Exception e) {
                if (connectionWait(unmetered) != null || hasInstagramParts)
                    throw e;
                android.util.Log.d("WameedDownloads", "Instagram embed unavailable: " + e.getClass().getSimpleName());
            }
            File file;
            if (instagram == null && hasInstagramParts)
                throw new IOException("Temporary failure refreshing the Instagram video link.");
            if (directMedia) {
                String pathName = direct.getPath().substring(direct.getPath().lastIndexOf('/') + 1);
                rememberTitle(id, pathName.substring(0, pathName.length() - 4));
                File destination = new File(directory, directPath.endsWith(".mp3") ? "download.mp3" : "download.mp4");
                downloadHttp(id, direct, destination, null, generation, 0, 1);
                file = destination;
            } else if (instagram != null) {
                File destination = new File(directory, "Instagram-" + URI.create(url).getPath().replaceAll("[^A-Za-z0-9_-]", "_") + ".mp4");
                downloadHttp(id, instagram, destination, java.util.Collections.singletonMap("Referer", "https://www.instagram.com/"), generation, 0, 1);
                file = destination;
            } else {
                if (leftovers != null) for (File leftover : leftovers) {
                    String name = leftover.getName();
                    if (!name.endsWith(".part") && !name.endsWith(".ytdl") && !name.matches(".*\\.part(?:\\d+|-Frag\\d+)(?:\\.part)?")
                        && !name.endsWith(".source") && !name.matches(".*\\.seg[0-9]+") && !name.endsWith(".segments")
                        && !name.equals("resolved-info.json"))
                        leftover.delete();
                }
                prepareEngine();
                synchronized (this) { if (!isActive(id)) return; }
                if (!canRun(id, generation)) throw new IOException("Background transfer paused.");
                File resolved = extractProgressive(id, url, directory, option, generation);
                if (resolved != null) file = resolved;
                else {
                    extract(id, url, directory, option, generation);
                    File[] candidates = directory.listFiles(item -> item.isFile()
                        && item.getName().endsWith(option.audio ? ".mp3" : ".mp4") && !item.getName().startsWith("stream-"));
                    if (candidates == null || candidates.length == 0)
                        throw new IOException("No playable file was returned by the site.");
                    file = option.fast ? convert(id, candidates[0], option) : candidates[0];
                }
            }
            synchronized (this) {
                if (!isActive(id)) return;
                if (!canRun(id, generation)) throw new IOException("Background transfer paused.");
                jobs.get(id).put("processing", true);
            }
            if ((instagram != null || directMedia) && option.audio && (option.fast || !file.getName().endsWith(".mp3")))
                file = convert(id, file, option);
            if (!canRun(id, generation)) throw new IOException("Background transfer paused.");
            if (file.length() == 0) throw new IOException("No playable file was returned by the site.");
            String displayName = displayName(id, file);
            published = publish(file, type, displayName);
            try (var cursor = context.getContentResolver().query(published,
                new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) displayName = cursor.getString(0);
            } catch (RuntimeException ignored) { }
            synchronized (this) {
                JSONObject job = jobs.get(id);
                if (!canRun(id, generation)) {
                    context.getContentResolver().delete(published, null, null);
                    published = null;
                    throw new IOException("Background transfer paused.");
                } else {
                    job.put("status", 8).put("name", displayName).put("uri", published.toString()).put("bytes", file.length());
                    job.put("total", file.length()).put("progress", 100);
                    job.remove("processing");
                    job.remove("url");
                    save();
                    DownloadNotifications.finished(context, job, true);
                }
            }
            published = null;
        } catch (Exception e) {
            if (published != null) context.getContentResolver().delete(published, null, null);
            synchronized (this) {
                if (isActive(id)) {
                    var job = jobs.get(id);
                    String message = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
                    String wait = connectionWait(unmetered);
                    int attempts = job.optInt("attempts");
                    boolean paused = generation != runGeneration;
                    retry = paused || wait != null || (transientFailure(e, message));
                    if (retry) {
                        long delay = wait == null && !paused ? Math.min(300, 5L << Math.min(attempts, 6)) : 0;
                        try {
                            job.put("attempts", wait == null && !paused ? attempts + 1 : attempts);
                            job.put("retryAfter", System.currentTimeMillis() + delay * 1000);
                        }
                        catch (org.json.JSONException ignored) {}
                        job.remove("processing");
                        update(id, 4, wait != null ? wait : paused ? "Waiting to resume in background…"
                            : "Connection interrupted. Retrying automatically…");
                    } else {
                        job.remove("processing");
                        update(id, 16, errorMessage(e));
                        DownloadNotifications.finished(context, job, false);
                    }
                }
            }
            android.util.Log.w("WameedDownloads", "Media transfer failed: " + errorMessage(e));
        } finally {
            boolean retain;
            synchronized (this) {
                var job = jobs.get(id);
                retain = job != null && (retry || job.optBoolean("userPaused")
                    || (job.optInt("status") == 16 && job.has("url")));
            }
            if (!retain) {
                File[] files = directory.listFiles();
                if (files != null) for (File file : files) file.delete();
                directory.delete();
            }
            synchronized (this) {
                scheduled.remove(id);
            }
        }
    }

    private File partialDirectory(String id) {
        File legacy = new File(context.getCacheDir(), id);
        File durable = new File(context.getNoBackupFilesDir(), id);
        if (!durable.exists() && legacy.isDirectory() && !legacy.renameTo(durable)) return legacy;
        return durable;
    }

    private static boolean transientFailure(Exception error, String message) {
        return error instanceof java.net.SocketException || error instanceof java.net.SocketTimeoutException
            || error instanceof java.net.UnknownHostException || error instanceof java.io.EOFException
            || message.matches("(?s).*(timeout|timed out|connection (reset|closed)|unexpected end of stream|incomplete|unreachable|temporary failure|"
                + "remote end closed|no address associated with hostname|name or service not known|"
                + "temporary failure in name resolution|http error (408|429|500|502|503|504)).*");
    }

    private File extractProgressive(String id, String url, File directory, DownloadRequests.Option option, long generation) throws Exception {
        return extractProgressive(id, url, directory, option, generation, true);
    }
    private File extractProgressive(String id, String url, File directory, DownloadRequests.Option option, long generation, boolean allowCache) throws Exception {
        File metadata = new File(directory, "resolved-info.json");
        JSONObject info = null;
        if (allowCache && metadata.isFile()) try {
            JSONObject candidate = new JSONObject(Files.readString(metadata.toPath()));
            long age = System.currentTimeMillis() - candidate.optLong("_wameed_resolved_at");
            if (age >= 0 && age <= 120000 && normalizeMediaUrl(url).equals(candidate.optString("_wameed_url"))
                && option.name().equals(candidate.optString("_wameed_option"))) info = candidate;
        } catch (Exception ignored) {}
        boolean cached = info != null;
        if (info == null) {
        YoutubeDLRequest request = new YoutubeDLRequest(normalizeMediaUrl(url));
        request.addOption("--no-playlist");
        request.addOption("--dump-single-json");
        request.addOption("--skip-download");
        request.addOption("--no-check-formats");
        request.addOption("--socket-timeout", "15");
        request.addOption("--extractor-retries", "1");
        VideoQuality.configure(request, option);
        info = new JSONObject(YoutubeDL.INSTANCE.execute(request, id, (progress, eta, line) -> {
            if (!canRun(id, generation)) YoutubeDL.INSTANCE.destroyProcessById(id);
            return Unit.INSTANCE;
        }).getOut());
        // Reuse extraction if this is a manifest instead of fetching the page again.
        info.put("_wameed_resolved_at", System.currentTimeMillis()).put("_wameed_url", normalizeMediaUrl(url)).put("_wameed_option", option.name());
        Files.writeString(metadata.toPath(), info.toString());
        }
        synchronized (this) {
            JSONObject job = jobs.get(id);
            if (job != null) job.put("sourceCacheUsed", cached).put("qualityProfile", option.name())
                .put("selectedResolution", VideoQuality.resolution(info.optInt("width"), info.optInt("height")));
        }
        rememberTitle(id, info.optString("title"));
        try { return downloadResolved(id, info, directory, option, generation); }
        catch (IOException e) {
            // Some sites need the extractor's cookie handling or codec conversion.
            // Keep their original downloader available rather than regress a working link.
            String message = String.valueOf(e.getMessage());
            if (cached && (message.contains("HTTP error 401") || message.contains("HTTP error 403")))
                return extractProgressive(id, url, directory, option, generation, false);
            if (message.contains("HTTP error 401") || message.contains("HTTP error 403")
                || message.contains("Could not convert or merge")) {
                synchronized (this) { if (jobs.containsKey(id)) jobs.get(id).remove("processing"); }
                return null;
            }
            throw e;
        }
    }

    File downloadResolved(String id, JSONObject info, File directory, DownloadRequests.Option option, long generation) throws Exception {
        JSONArray formats = info.optJSONArray("requested_formats");
        if (formats == null) formats = new JSONArray().put(info);
        if (formats.length() == 0 || formats.length() > 2 || info.optBoolean("is_live") || info.optBoolean("has_drm")) return null;
        for (int i = 0; i < formats.length(); i++) {
            JSONObject format = formats.getJSONObject(i);
            if (!format.optString("protocol").equals("https") || !format.optString("url").startsWith("https://")
                || format.optBoolean("has_drm") || format.has("fragments")
                || !format.optString("ext").matches("mp4|mp3|m4a|webm|opus")) return null;
        }
        java.util.List<File> inputs = new java.util.ArrayList<>();
        for (int i = 0; i < formats.length(); i++) {
            JSONObject format = formats.getJSONObject(i);
            java.util.Map<String, String> headers = new java.util.HashMap<>();
            for (JSONObject source : new JSONObject[]{info, format}) {
                JSONObject supplied = source.optJSONObject("http_headers");
                if (supplied != null) {
                    var keys = supplied.keys();
                    while (keys.hasNext()) { String key = keys.next(); headers.put(key, supplied.getString(key)); }
                }
            }
            File output = new File(directory, "stream-" + i + "." + format.getString("ext"));
            downloadHttp(id, URI.create(format.getString("url")), output, headers, generation, i, formats.length());
            inputs.add(output);
        }
        if (!canRun(id, generation)) throw new IOException("Background transfer paused.");
        if (option.audio) {
            File input = inputs.get(inputs.size() - 1);
            if (input.getName().endsWith(".mp3") && !option.fast) return input;
            return convert(id, input, option);
        }
        File output = new File(directory, "media.mp4");
        if (inputs.size() == 1 && inputs.get(0).getName().endsWith(".mp4")) {
            Files.move(inputs.get(0).toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return output;
        }
        synchronized (this) { if (jobs.containsKey(id)) jobs.get(id).put("processing", true); }
        java.util.List<String> args = new java.util.ArrayList<>(java.util.List.of(
            new File(context.getApplicationInfo().nativeLibraryDir, "libffmpeg.so").getAbsolutePath(),
            "-y", "-nostdin", "-loglevel", "error"));
        for (File input : inputs) args.addAll(java.util.List.of("-i", input.getAbsolutePath()));
        args.addAll(java.util.List.of("-map", "0:v:0?", "-map", inputs.size() > 1 ? "1:a:0?" : "0:a:0?",
            "-c", "copy", "-movflags", "+faststart", output.getAbsolutePath()));
        runConverter(id, args);
        if (output.length() == 0) throw new IOException("Could not merge the media streams.");
        return output;
    }

    private void downloadHttp(String id, URI uri, File file, java.util.Map<String, String> headers,
                              long generation, int index, int streams) throws IOException {
        reportConnections(id, "connecting", 0, "Connecting to media server");
        boolean highParallelism = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
            .getBoolean("high_parallelism", false);
        SegmentedHttp.downloadWithHeaders(uri, file, 8, headers, () -> canRun(id, generation),
            (bytes, total) -> reportProgress(id, total > 0 ? (int)((index + (double)bytes / total) * 100 / streams) : 0,
                streams == 1 ? bytes : 0, streams == 1 ? total : -1),
            (mode, active, reason) -> reportConnections(id, mode, active, reason),
            uri.getHost() != null && (uri.getHost().endsWith(".cdninstagram.com") || uri.getHost().endsWith(".fbcdn.net")),
            highParallelism);
    }

    private synchronized void reportConnections(String id, String mode, int active, String reason) {
        JSONObject job = jobs.get(id);
        if (job == null) return;
        try {
            job.put("transferMode", mode).put("activeConnections", active)
                .put("peakConnections", Math.max(job.optInt("peakConnections"), active)).put("connectionNote", reason);
        } catch (org.json.JSONException ignored) {}
        android.util.Log.d("WameedSegments", mode + " active=" + active);
    }

    private void extract(String id, String url, File directory, DownloadRequests.Option option, long generation) throws Exception {
        File extracted = new File(directory, "resolved-info.json");
        YoutubeDLRequest request = extracted.isFile() ? new YoutubeDLRequest(java.util.Collections.emptyList())
            : new YoutubeDLRequest(normalizeMediaUrl(url));
        if (extracted.isFile()) request.addOption("--load-info-json", extracted.getAbsolutePath());
        request.addOption("--no-playlist");
        request.addOption("--newline");
        request.addOption("--socket-timeout", "25");
        request.addOption("--retries", "2");
        request.addOption("--extractor-retries", "3");
        request.addOption("--fragment-retries", "5");
        request.addOption("--continue");
        request.addOption("--concurrent-fragments", "8");
        synchronized (this) {
            JSONObject job = jobs.get(id);
            if (job != null) job.put("transferMode", "site").put("activeConnections", 0)
                .put("connectionNote", "Site-managed stream; parallel fragments when supported");
        }
        request.addOption("--restrict-filenames");
        request.addOption("-o", new File(directory, "%(title).90s.%(ext)s").getAbsolutePath());
        VideoQuality.configure(request, option);
        if (option.audio) {
            request.addOption("-x");
            request.addOption("--audio-format", "mp3");
        } else {
            request.addOption("--merge-output-format", "mp4");
            request.addOption("--recode-video", "mp4");
        }
        YoutubeDL.INSTANCE.execute(request, id, (progress, eta, line) -> {
            synchronized (this) {
                if (!canRun(id, generation)) YoutubeDL.INSTANCE.destroyProcessById(id);
                else if (progress >= 0) reportProgress(id, progress.intValue(), 0, -1);
            }
            return Unit.INSTANCE;
        });
    }

    static String normalizeMediaUrl(String url) {
        URI uri = URI.create(url);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
        if ((host.equals("tiktok.com") || host.equals("www.tiktok.com") || host.equals("m.tiktok.com"))
            && uri.getRawPath() != null && uri.getRawPath().matches("/@[^/]+/video/[0-9]+/?"))
            return "https://www.tiktok.com" + uri.getRawPath();
        // Short share URLs keep their query: the site may need it when redirecting.
        return url;
    }

    private synchronized void reportProgress(String id, int percent, long bytes, long total) {
        if (!isActive(id)) return;
        try {
            JSONObject job = jobs.get(id);
            job.put("bytes", bytes).put("total", total)
                .put("progress", Math.min(100, Math.max(0, percent)));
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastProgressSave >= 2000) {
                lastProgressSave = now;
                // The part files are the transfer checkpoints. UI snapshots should
                // not block every socket on a synchronous preferences disk write.
                history.edit().putString("jobs", new JSONArray(jobs.values()).toString()).apply();
            }
        } catch (org.json.JSONException ignored) {}
    }

    private Process converter;

    private File convert(String id, File input, DownloadRequests.Option option) throws Exception {
        if (!option.audio) throw new IOException("Video quality is selected from the source, not re-encoded on the phone.");
        synchronized (this) {
            if (!isActive(id)) throw new IOException("Download interrupted.");
            jobs.get(id).put("processing", true);
        }
        prepareEngine();
        String stem = input.getName().substring(0, input.getName().lastIndexOf('.'));
        String suffix = option.fast ? "-1.5x" : option.height > 0 ? "-" + option.height + "p" : "";
        File output = new File(input.getParentFile(), stem + suffix + (option.audio ? ".mp3" : ".mp4"));
        File nativeDir = new File(context.getApplicationInfo().nativeLibraryDir);
        java.util.List<String> args = new java.util.ArrayList<>(java.util.List.of(
            new File(nativeDir, "libffmpeg.so").getAbsolutePath(), "-y", "-nostdin",
            "-loglevel", "error", "-i", input.getAbsolutePath()));
        args.addAll(java.util.List.of("-vn", "-c:a", "libmp3lame", "-q:a", "4"));
        if (option.fast) args.addAll(java.util.List.of("-af", "atempo=1.5"));
        args.add(output.getAbsolutePath());
        runConverter(id, args);
        if (output.length() == 0) throw new IOException("Could not convert the media on this device.");
        return output;
    }

    private void runConverter(String id, java.util.List<String> args) throws Exception {
        File packages = new File(context.getNoBackupFilesDir(), "youtubedl-android/packages");
        ProcessBuilder builder = new ProcessBuilder(args).redirectErrorStream(true)
            .redirectOutput(new File("/dev/null"));
        builder.environment().put("LD_LIBRARY_PATH", new File(packages, "python/usr/lib") + ":"
            + new File(packages, "ffmpeg/usr/lib"));
        Process process;
        synchronized (this) {
            if (!isActive(id)) throw new IOException("Download canceled.");
            process = builder.start();
            converter = process;
        }
        try {
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.MINUTES))
                throw new IOException("Audio or video processing took too long. Try again.");
            if (process.exitValue() != 0) throw new IOException("Could not convert or merge the media on this device.");
        } finally {
            synchronized (this) { converter = null; }
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private void prepareEngine() throws Exception {
        if (engineReady) return;
        BundledExtractor.install(context);
        YoutubeDL.INSTANCE.init(context);
        FFmpeg.INSTANCE.init(context);
        // The wrapper sets LD_LIBRARY_PATH to the unpacked FFmpeg directory.
        File runtime = new File(context.getApplicationInfo().nativeLibraryDir, "libc++_shared.so");
        File ffmpegLibs = new File(context.getNoBackupFilesDir(), "youtubedl-android/packages/ffmpeg/usr/lib");
        Files.copy(runtime.toPath(), new File(ffmpegLibs, runtime.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
        engineReady = true;
    }

    private synchronized void rememberTitle(String id, String title) throws org.json.JSONException {
        JSONObject job = jobs.get(id);
        String safe = title.replaceAll("[\\p{Cc}/\\\\:*?\"<>|]", " ").trim();
        if (job == null || safe.isEmpty()) return;
        if (safe.codePointCount(0, safe.length()) > 220) safe = safe.substring(0, safe.offsetByCodePoints(0, 220));
        while (safe.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 220)
            safe = safe.substring(0, safe.offsetByCodePoints(safe.length(), -1));
        safe = safe.trim();
        job.put("sourceTitle", safe);
    }

    private synchronized String displayName(String id, File file) {
        JSONObject job = jobs.get(id);
        String title = job == null ? "" : job.optString("sourceTitle");
        if (title.isEmpty()) return file.getName();
        return title + file.getName().substring(file.getName().lastIndexOf('.'));
    }

    private Uri publish(File file, String type, String displayName) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, type);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Wameed/");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = context.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("Could not create the file in Downloads.");
        try {
            try (FileInputStream in = new FileInputStream(file);
                 OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new IOException("Could not open the download destination.");
                byte[] buffer = new byte[65536];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            context.getContentResolver().update(uri, values, null, null);
            return uri;
        } catch (Exception e) {
            context.getContentResolver().delete(uri, null, null);
            throw new IOException("Could not save the file in Downloads.", e);
        }
    }

    private static String errorMessage(Exception error) {
        String message = error.getMessage();
        String lower = message == null ? "" : message.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("no address associated") || lower.contains("name or service not known"))
            return "Could not resolve the media site's address. The download will retry automatically.";
        if (lower.contains("unable to extract") || lower.contains("unable to find video"))
            return "The site did not return a downloadable video. Try a public video link.";
        if (lower.contains("unsupported url")) return "This link is not supported.";
        if (lower.contains("cannot link executable") || lower.contains("failed to initialize") || lower.contains("libpython"))
            return "The download engine could not start on this device.";
        if (lower.contains("sign in") || lower.contains("log in") || lower.contains("login") || lower.contains("private"))
            return "The site requires sign-in or the post is private.";
        if (lower.contains("404") || lower.contains("not available")) return "The post is no longer available.";
        if (lower.contains("403") || lower.contains("429")) return "The site blocked the download. Try again later.";
        if (error instanceof java.net.SocketTimeoutException || lower.contains("timed out") || lower.contains("timeout"))
            return "The download stalled before the file was complete. Try again.";
        if (lower.contains("ssl") || lower.contains("certificate"))
            return "Could not connect securely to the site. Try another connection.";
        if (lower.contains("ffmpeg") || lower.contains("librubberband")) return "Could not convert the media on this device.";
        if (error instanceof IOException && message != null) return message;
        return "Could not download this media. Check the connection and try a public link.";
    }

    private synchronized boolean update(String id, int status, String error) {
        JSONObject job = jobs.get(id);
        if (job == null) return false;
        try {
            job.put("status", status);
            if (error != null) job.put("error", error);
        } catch (org.json.JSONException ignored) {}
        save();
        return true;
    }

    synchronized void appendTo(JSONArray result) {
        for (JSONObject job : jobs.values()) {
            try { result.put(new JSONObject(job.toString())); }
            catch (org.json.JSONException ignored) {}
        }
    }

    synchronized JSONObject current() {
        JSONObject queued = null;
        for (JSONObject job : jobs.values()) {
            if (job.optBoolean("userPaused")) continue;
            if (job.optInt("status") == 2) return copy(job);
            if (queued == null && job.optInt("status") < 8) queued = job;
        }
        return queued == null ? null : copy(queued);
    }

    private JSONObject copy(JSONObject job) {
        try { return new JSONObject(job.toString()); }
        catch (org.json.JSONException e) { throw new IllegalStateException(e); }
    }

    private boolean isActive(String id) {
        JSONObject job = jobs.get(id);
        return job != null && job.optInt("status") < 8 && !job.optBoolean("userPaused");
    }

    synchronized boolean pause(String id) throws IOException {
        JSONObject job = jobs.get(id);
        if (!isActive(id)) return false;
        boolean running = job.optInt("status") == 2;
        try {
            job.put("userPaused", true);
            job.remove("processing");
            job.remove("error");
            job.remove("retryAfter");
            update(id, 4, null);
        } catch (org.json.JSONException e) {
            throw new IOException("Could not pause download.", e);
        }
        if (running && converter != null) converter.destroy();
        if (scheduled.contains(id)) YoutubeDL.INSTANCE.destroyProcessById(id);
        return true;
    }

    synchronized boolean resume(String id) throws IOException {
        JSONObject job = jobs.get(id);
        if (job == null || !job.optBoolean("userPaused") || job.optInt("status") != 4) return false;
        if (scheduled.contains(id)) throw new IOException("انتظر لحظات حتى يكتمل الإيقاف المؤقت.");
        job.remove("userPaused");
        job.remove("retryAfter");
        job.remove("error");
        update(id, 1, null);
        return true;
    }

    synchronized void interrupt() {
        if (converter != null) converter.destroy();
        for (Map.Entry<String, JSONObject> entry : jobs.entrySet()) {
            if (entry.getValue().optInt("status") < 8 && !entry.getValue().optBoolean("userPaused")) {
                update(entry.getKey(), 16, "Download interrupted. Submit the link again.");
                DownloadNotifications.finished(context, entry.getValue(), false);
                YoutubeDL.INSTANCE.destroyProcessById(entry.getKey());
            }
        }
    }

    synchronized void remove(String id) {
        JSONObject job = jobs.get(id);
        if (job == null) return;
        if (job.optInt("status") == 2 && converter != null) converter.destroy();
        boolean cleanPartial = job.optInt("status") == 4 || job.optInt("status") == 16;
        String uri = job.optString("uri");
        if (!uri.isEmpty()) context.getContentResolver().delete(Uri.parse(uri), null, null);
        jobs.remove(id);
        if (cleanPartial && !scheduled.contains(id)) {
            File directory = partialDirectory(id);
            File[] files = directory.listFiles();
            if (files != null) for (File file : files) file.delete();
            directory.delete();
        }
        context.getSystemService(android.app.NotificationManager.class).cancel(id, 1);
        YoutubeDL.INSTANCE.destroyProcessById(id);
        save();
    }

    synchronized boolean requeue(String id) throws IOException {
        JSONObject job = jobs.get(id);
        if (job == null || job.optInt("status") != 16 || !job.has("url") || !job.has("option")) return false;
        if (scheduled.contains(id)) throw new IOException("The previous attempt is still stopping. Try again.");
        try {
            job.put("attempts", 0);
            job.remove("retryAfter");
            job.remove("processing");
            job.remove("error");
            update(id, 1, null);
            return true;
        } catch (org.json.JSONException e) { throw new IOException("Could not retry the download.", e); }
    }

    synchronized void retryStartFailed(String id) {
        update(id, 16, "Could not start the download. Try again.");
    }

    synchronized JSONObject completed(String id) {
        JSONObject job = jobs.get(id);
        return job != null && job.optInt("status") == 8 ? job : null;
    }

    private void save() {
        JSONArray result = new JSONArray();
        appendTo(result);
        history.edit().putString("jobs", result.toString()).commit();
    }
}

