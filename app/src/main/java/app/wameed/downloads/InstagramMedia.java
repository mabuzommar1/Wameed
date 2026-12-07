package app.wameed.downloads;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;

final class InstagramMedia {
    private static final Pattern POST = Pattern.compile("^/(reel|reels|p|tv)/([A-Za-z0-9_-]{5,32})/?$");
    private static final Pattern VIDEO = Pattern.compile("\\x22video_url\\x22\\s*:\\s*(\\x22https://[^\\x22]+\\x22)");
    private static final Pattern VERSIONS = Pattern.compile("\\x22video_versions\\x22\\s*:\\s*(\\[[^\\]]{1,200000}\\])");

    static URI resolve(String input) throws Exception {
        return resolve(input, -1);
    }
    static URI resolve(String input, int preferredResolution) throws Exception {
        Resolved media = resolveWithTitle(input, preferredResolution);
        return media == null ? null : media.url;
    }

    static final class Resolved {
        final URI url;
        final String title;

        Resolved(URI url, String title) {
            this.url = url;
            this.title = title;
        }
    }

    static Resolved resolveWithTitle(String input, int preferredResolution) throws Exception {
        URI post = URI.create(input);
        String host = post.getHost().toLowerCase(Locale.ROOT);
        if (!host.equals("instagram.com") && !host.equals("www.instagram.com") && !host.equals("m.instagram.com")) return null;
        Matcher path = POST.matcher(post.getPath());
        if (!path.matches()) return null;
        String kind = path.group(1).equals("reels") ? "reel" : path.group(1);
        HttpURLConnection connection = connect(URI.create("https://www.instagram.com/" + kind + "/" + path.group(2) + "/embed/"));
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("User-Agent", "curl/8.13.0");
        connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        try (InputStream in = connection.getInputStream()) {
            ByteArrayOutputStream html = new ByteArrayOutputStream();
            byte[] bytes = new byte[16384];
            int nextCheck = 64 * 1024;
            for (int size; (size = in.read(bytes)) != -1; ) {
                if (html.size() + size > 4 * 1024 * 1024) break;
                html.write(bytes, 0, size);
                if (html.size() >= nextCheck) {
                    nextCheck = html.size() + 64 * 1024;
                    String partial = decodePage(html);
                    if (preferredResolution < 0 || VERSIONS.matcher(partial).find()) {
                        URI video = selectFromPage(partial, preferredResolution);
                        if (video != null) return new Resolved(video, pageTitle(partial));
                    }
                }
            }
            String page = decodePage(html);
            URI video = selectFromPage(page, preferredResolution);
            return video == null ? null : new Resolved(video, pageTitle(page));
        } finally {
            connection.disconnect();
        }
    }

    private static String pageTitle(String page) {
        Matcher tags = Pattern.compile("<meta\\s+[^>]*>", Pattern.CASE_INSENSITIVE).matcher(page);
        Pattern title = Pattern.compile("(?:property|name)\\s*=\\s*['\"]og:title['\"]", Pattern.CASE_INSENSITIVE);
        Pattern content = Pattern.compile("\\scontent\\s*=\\s*(['\"])(.*?)\\1", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        while (tags.find()) {
            String tag = tags.group();
            Matcher value = content.matcher(tag);
            if (!title.matcher(tag).find() || !value.find()) continue;
            String name = android.text.Html.fromHtml(value.group(2), android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim();
            if (!name.equalsIgnoreCase("Instagram")) return name;
        }
        return "";
    }

    private static String decodePage(ByteArrayOutputStream html) {
        // The embed serializes its media data inside a JSON string.
        String page = new String(html.toByteArray(), StandardCharsets.UTF_8);
        return page.replace("\\\"", "\"").replaceAll("\\\\+/", "/").replace("\\\\u", "\\u");
    }

    static URI selectFromPage(String decoded, int preferredResolution) {
            if (preferredResolution < 0) {
                URI original = originalVideo(decoded);
                if (original != null) return original;
            }
            Matcher versions = VERSIONS.matcher(decoded);
            while (versions.find()) try {
                JSONArray entries = new JSONArray(versions.group(1));
                URI selected = null; int resolution = -1;
                for (int i=0;i<entries.length();i++) {
                    var entry = entries.getJSONObject(i);
                    URI candidate = URI.create(entry.getString("url").replace("&amp;", "&"));
                    if (!cdn(candidate) || !candidate.getPath().toLowerCase(Locale.ROOT).endsWith(".mp4")) continue;
                    int next = VideoQuality.resolution(entry.optInt("width"), entry.optInt("height"));
                    if (selected == null || VideoQuality.prefer(next, resolution, preferredResolution)) { selected = candidate; resolution = next; }
                }
                if (selected != null) return selected;
            } catch (IllegalArgumentException | org.json.JSONException ignored) {}
            return originalVideo(decoded);
    }
    private static URI originalVideo(String decoded) {
            Matcher video = VIDEO.matcher(decoded);
            while (video.find()) {
                try {
                    URI candidate = URI.create(new JSONArray("[" + video.group(1) + "]").getString(0).replace("&amp;", "&"));
                    if (cdn(candidate) && candidate.getPath().toLowerCase(Locale.ROOT).endsWith(".mp4")) return candidate;
                } catch (IllegalArgumentException | org.json.JSONException ignored) {}
            }
            return null;
    }

    private static boolean cdn(URI uri) {
        if (uri.getHost() == null || uri.getUserInfo() != null || !"https".equalsIgnoreCase(uri.getScheme())) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return host.endsWith(".cdninstagram.com") || host.endsWith(".fbcdn.net");
    }

    interface Progress { void update(long bytes, long total); }

    static void download(URI uri, File destination, BooleanSupplier active, Progress progress) throws IOException {
        if (!cdn(uri)) throw new IOException("Invalid Instagram media URL.");
        File first = new File(destination.getPath() + ".part0");
        Chunk probe;
        try (FileOutputStream out = new FileOutputStream(first, false)) {
            probe = fetch(uri, 0, 0, 131071, out, active, (bytes, total) -> {});
        }
        if (probe.size < Math.min(probe.total, 131072))
            throw new IOException("Instagram returned an incomplete video probe.");
        if (probe.size == probe.total) {
            java.nio.file.Files.move(first.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            progress.update(probe.total, probe.total);
            return;
        }
        long total = probe.total;
        File fingerprint = new File(destination.getPath() + ".source");
        String identity = total + "\n" + probe.size + "\n" + digest(first);
        if (!fingerprint.isFile() || !new String(java.nio.file.Files.readAllBytes(fingerprint.toPath()), StandardCharsets.UTF_8).equals(identity)) {
            for (int i = 1; i <= 4; i++) new File(destination.getPath() + ".part" + i).delete();
            java.nio.file.Files.write(fingerprint.toPath(), identity.getBytes(StandardCharsets.UTF_8));
        }
        var executor = java.util.concurrent.Executors.newFixedThreadPool(4);
        var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        var received = new java.util.concurrent.atomic.AtomicLong(probe.size);
        long span = (total - probe.size + 3) / 4;
        try {
            for (int i = 0; i < 4; i++) {
                long start = probe.size + i * span;
                if (start >= total) break;
                long end = Math.min(total, start + span);
                File piece = new File(destination.getPath() + ".part" + (i + 1));
                futures.add(executor.submit(() -> {
                    downloadPart(uri, piece, start, end, total, received, active, progress);
                    return null;
                }));
            }
            for (var future : futures) future.get();
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof IOException) throw (IOException) e.getCause();
            throw new IOException("Could not download video parts.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Download interrupted.", e);
        } finally {
            executor.shutdownNow();
            try { executor.awaitTermination(35, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        try (FileOutputStream out = new FileOutputStream(destination)) {
            for (int i = 0; i <= futures.size(); i++)
                java.nio.file.Files.copy(new File(destination.getPath() + ".part" + i).toPath(), out);
        }
        if (destination.length() != total) throw new IOException("Instagram returned an incomplete video.");
    }

    private static String digest(File file) throws IOException {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(java.nio.file.Files.readAllBytes(file.toPath()));
            return android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
    }

    private static void downloadPart(URI uri, File piece, long start, long end, long total,
                                     java.util.concurrent.atomic.AtomicLong received, BooleanSupplier active,
                                     Progress progress) throws IOException {
        try (FileOutputStream out = new FileOutputStream(piece, true)) {
            long existing = out.getChannel().size();
            if (existing > end - start) {
                out.getChannel().truncate(0);
                existing = 0;
            }
            progress.update(received.addAndGet(existing), total);
            long position = start + existing;
            int retries = 0;
            while (position < end) {
                if (!active.getAsBoolean() || Thread.currentThread().isInterrupted())
                    throw new IOException("Download interrupted.");
                Chunk chunk;
                try {
                    chunk = fetch(uri, position, position - start, Math.min(end - 1, position + 524287),
                        out, active, (bytes, size) -> {});
                } catch (IOException e) {
                    if (++retries >= 3) throw e;
                    continue;
                }
                if (chunk.total != total) throw new IOException("Instagram changed the video during download.");
                position += chunk.size;
                retries = 0;
                progress.update(received.addAndGet(chunk.size), total);
            }
        }
    }

    private static final class Chunk {
        final long total, size;
        Chunk(long total, long size) { this.total = total; this.size = size; }
    }

    private static Chunk fetch(URI uri, long offset, long localOffset, long requestedEnd, FileOutputStream out,
                               BooleanSupplier active, Progress progress) throws IOException {
        HttpURLConnection connection = connect(uri);
        connection.setRequestProperty("Referer", "https://www.instagram.com/");
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Connection", "close");
        connection.setRequestProperty("Range", "bytes=" + offset + "-" + requestedEnd);
        try {
            int status = connection.getResponseCode();
            if (status != 206 && (status != 200 || offset != 0)) throw new IOException("Instagram could not serve this video.");
            String type = connection.getContentType();
            if (type == null || !(type.startsWith("video/") || type.startsWith("application/octet-stream")))
                throw new IOException("Instagram did not return a video.");
            long expected = connection.getContentLengthLong();
            long fullSize = expected, copied = 0;
            if (status == 206) {
                String range = connection.getHeaderField("Content-Range");
                Matcher m = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)").matcher(range == null ? "" : range);
                if (!m.matches() || Long.parseLong(m.group(1)) != offset) throw new IOException("Invalid video range.");
                long end = Long.parseLong(m.group(2));
                fullSize = Long.parseLong(m.group(3));
                if (end < offset || end > requestedEnd || end >= fullSize) throw new IOException("Invalid video range.");
                expected = end - offset + 1;
            }
            try (InputStream in = connection.getInputStream()) {
                byte[] bytes = new byte[65536];
                while (expected < 0 || copied < expected) {
                    if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Download canceled.");
                    int limit = expected < 0 ? bytes.length : (int) Math.min(bytes.length, expected - copied);
                    int size = in.read(bytes, 0, limit);
                    if (size == -1) break;
                    out.write(bytes, 0, size);
                    copied += size;
                    if (fullSize > 0) progress.update(offset + copied, fullSize);
                }
            } catch (java.net.SocketTimeoutException e) {
                if (fullSize > 0 && copied > 0 && copied <= expected && active.getAsBoolean())
                    return new Chunk(fullSize, copied);
                throw e;
            }
            if (copied == 0 || (expected >= 0 && expected != copied)) throw new IOException("Instagram returned an incomplete video.");
            return new Chunk(fullSize < 0 ? copied : fullSize, copied);
        } catch (IOException e) {
            out.getChannel().truncate(localOffset);
            out.getChannel().position(localOffset);
            throw e;
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection connect(URI uri) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36");
        return connection;
    }
}

