package app.wameed.downloads;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import java.util.regex.*;

/** Durable part files are checkpoints; reuse them only with a stable validator. */
final class SegmentedHttp {
    interface Progress { void update(long bytes, long total); }
    interface Monitor { void update(String mode, int activeConnections, String reason); }
    private static final Monitor SILENT = (mode, active, reason) -> {};
    private static final Pattern RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
    private static final class RangeRejected extends IOException {}
    private static HttpURLConnection open(URI uri, Map<String, String> headers) throws IOException {
        HttpURLConnection c = (HttpURLConnection) uri.toURL().openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(15000);
        c.setRequestProperty("Accept-Encoding", "identity");
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) Chrome/131.0.0.0 Mobile Safari/537.36");
        if (headers != null) for (Map.Entry<String, String> header : headers.entrySet()) {
            if (!header.getKey().equalsIgnoreCase("Range") && !header.getKey().equalsIgnoreCase("Accept-Encoding") && !header.getKey().equalsIgnoreCase("If-Range")) c.setRequestProperty(header.getKey(), header.getValue());
        }
        return c;
    }
    private static void check(BooleanSupplier active) throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Download interrupted.");
    }
    static void download(URI uri, File target, int count, String referer, BooleanSupplier active, Progress progress) throws IOException {
        downloadWithHeaders(uri, target, count, referer == null ? null : Collections.singletonMap("Referer", referer), active, progress);
    }
    static void downloadWithHeaders(URI uri, File target, int count, Map<String, String> headers, BooleanSupplier active, Progress progress) throws IOException {
        downloadWithHeaders(uri, target, count, headers, active, progress, SILENT);
    }
    static void downloadWithHeaders(URI uri, File target, int count, Map<String, String> headers, BooleanSupplier active, Progress progress, Monitor monitor) throws IOException {
        downloadWithHeaders(uri, target, count, headers, active, progress, monitor, false);
    }
    // Sample-checked resume is restricted by the caller to immutable media CDNs.
    // Arbitrary mutable HTTP resources still require a server validator to resume.
    static void downloadWithHeaders(URI uri, File target, int count, Map<String, String> headers, BooleanSupplier active, Progress progress, Monitor monitor, boolean immutableMedia) throws IOException {
        downloadWithHeaders(uri, target, count, headers, active, progress, monitor, immutableMedia, false);
    }

    static void downloadWithHeaders(URI uri, File target, int count, Map<String, String> headers,
                                    BooleanSupplier active, Progress progress, Monitor monitor,
                                    boolean immutableMedia, boolean highParallelism) throws IOException {
        check(active);
        progress = throttled(progress);
        HttpURLConnection probe = open(uri, headers);
        probe.setRequestProperty("Range", "bytes=0-65535");
        long probeStarted = System.nanoTime();
        long total; String validator; boolean ranges;
        byte[] prefix = new byte[0];
        try {
            int code = probe.getResponseCode();
            if (code != 200 && code != 206) throw new IOException("HTTP error " + code);
            if (code == 200) {
                monitor.update("single", 1, "Server does not support HTTP ranges");
                try { copySingle(probe, target, active, progress); }
                finally { monitor.update("single", 0, "Server does not support HTTP ranges"); }
                return;
            }
            Matcher m = RANGE.matcher(Objects.toString(probe.getHeaderField("Content-Range"), ""));
            ranges = code == 206 && m.matches() && m.group(1).equals("0");
            total = ranges ? Long.parseLong(m.group(3)) : probe.getContentLengthLong();
            String etag = probe.getHeaderField("ETag");
            validator = etag != null && !etag.startsWith("W/") ? etag : probe.getHeaderField("Last-Modified");
            if (ranges && total > 0) {
                int expected = (int)Math.min(65536, Long.parseLong(m.group(2)) + 1);
                try (InputStream in = probe.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[16384];
                    while (bytes.size() < expected) {
                        check(active); int n = in.read(buffer, 0, Math.min(buffer.length, expected - bytes.size()));
                        if (n < 0) throw new EOFException("Incomplete download probe");
                        bytes.write(buffer, 0, n);
                    }
                    prefix = bytes.toByteArray();
                }
            }
        } finally { probe.disconnect(); }
        if (!ranges || total <= 0) {
            monitor.update("single", 1, "Server does not support HTTP ranges");
            try { single(uri, target, headers, active, progress); }
            finally { monitor.update("single", 0, "Server does not support HTTP ranges"); }
            return;
        }
        if (prefix.length == total) {
            try (FileOutputStream out = new FileOutputStream(target)) { out.write(prefix); out.getFD().sync(); }
            monitor.update("direct", 1, "Small file completed in initial request");
            monitor.update("direct", 0, "Small file completed in initial request"); progress.update(total, total); return;
        }
        int preferredConnections = connectionsFor(total, count, prefix.length, System.nanoTime() - probeStarted);
        if (highParallelism && preferredConnections == 8 && total >= 32L * 1024 * 1024)
            preferredConnections = 16;
        count = preferredConnections;
        File meta = new File(target + ".segments");
        Properties old = new Properties();
        if (meta.isFile()) try (InputStream in = new FileInputStream(meta)) { old.load(in); }
        String oldIdentity = old.getProperty("identity", "");
        String[] legacy = oldIdentity.split("\n");
        boolean compatible = false;
        if (legacy.length == 4) try {
            int priorCount = Integer.parseInt(legacy[3]);
            compatible = Long.parseLong(legacy[1]) == total && sourceKey(URI.create(legacy[0])).equals(sourceKey(uri))
                && (priorCount == 1 || priorCount == 4 || priorCount == 8 || priorCount == 16);
            if (compatible && (validator != null && validator.equals(legacy[2]) || validator == null && immutableMedia)) count = priorCount;
        } catch (RuntimeException ignored) {}
        String signature = digest(prefix);
        String identity = sourceKey(uri) + "\n" + total + "\n" + (validator != null ? validator : immutableMedia ? signature : UUID.randomUUID()) + "\n" + count;
        boolean reuse = identity.equals(oldIdentity);
        if (validator == null && immutableMedia && compatible
            && (!old.containsKey("prefixHash") || signature.equals(old.getProperty("prefixHash")))) {
            reuse = validateSaved(uri, target, count, total, headers, active, monitor);
        }
        if (!reuse) {
            for (int i=0;i<16;i++) Files.deleteIfExists(new File(target + ".seg" + i).toPath());
        }
        if (compatible && Boolean.parseBoolean(old.getProperty("preferSingle", "false"))) preferredConnections = 1;
        if (!compatible) old.remove("preferSingle");
        if (!identity.equals(oldIdentity)) {
            old.setProperty("identity", identity); old.setProperty("prefixHash", signature);
            File tmp = new File(meta + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { old.store(out, "Wameed resume"); out.getFD().sync(); }
            Files.move(tmp.toPath(), meta.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        File head = new File(target + ".seg0");
        if (head.length() < prefix.length && prefix.length <= total / count)
            try (FileOutputStream out = new FileOutputStream(head)) { out.write(prefix); }
        // Existing checkpoints retain their byte boundaries, even when a
        // faster single-connection strategy is selected on the current network.
        int workers = Math.min(count, preferredConnections);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        List<Future<?>> tasks = new ArrayList<>(); AtomicLong received = new AtomicLong(); AtomicBoolean failed = new AtomicBoolean();
        AtomicInteger connections = new AtomicInteger();
        final int parallelism = workers;
        Monitor workerMonitor = (mode, activeCount, reason) -> monitor.update(parallelism == 1 ? "direct" : mode, activeCount,
            parallelism == 1 ? "Adaptive single-connection transfer" : reason);
        BooleanSupplier running = () -> active.getAsBoolean() && !failed.get();
        final long size = total; final String tag = validator; final Progress updates = progress;
        IOException failure = null;
        try {
            for (int i=0;i<count;i++) {
                final long start = total*i/count, end = total*(i+1)/count-1;
                final File part = new File(target + ".seg" + i);
                if (part.length() > end-start+1) Files.delete(part.toPath());
                received.addAndGet(part.length());
                tasks.add(pool.submit(() -> { part(uri, part, start, end, size, tag, headers, running, received, updates, connections, workerMonitor, immutableMedia); return null; }));
            }
            for (Future<?> task : tasks) task.get();
        } catch (ExecutionException e) { failure = e.getCause() instanceof IOException ? (IOException)e.getCause() : new IOException(e.getCause()); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); failure = new IOException(e); }
        finally {
            failed.set(true); pool.shutdownNow();
            try { if (!pool.awaitTermination(35, TimeUnit.SECONDS)) throw new IOException("Download workers still stopping."); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
        }
        if (failure instanceof RangeRejected) {
            monitor.update("single", 1, "Server rejected parallel ranges");
            try { single(uri, target, headers, active, progress); }
            finally { monitor.update("single", 0, "Server rejected parallel ranges"); }
            return;
        }
        if (failure != null) {
            String message = String.valueOf(failure.getMessage()).toLowerCase(Locale.ROOT);
            if (workers > 1 && active.getAsBoolean()
                && message.matches("(?s).*(429|503|timeout|timed out|connection reset|connection closed).*")) {
                old.setProperty("preferSingle", "true");
                File tmp = new File(meta + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    old.store(out, "Wameed resume");
                    out.getFD().sync();
                }
                Files.move(tmp.toPath(), meta.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            throw failure;
        }
        check(active);
        if (count == 1) {
            File part = new File(target + ".seg0");
            if (part.length() != total) throw new EOFException("Incomplete direct download");
            try (RandomAccessFile completed = new RandomAccessFile(part, "rw")) {
                completed.getFD().sync();
            }
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            progress.update(total, total);
            return;
        }
        File merged = new File(target + ".merge");
        try (FileOutputStream out = new FileOutputStream(merged)) {
            byte[] buffer = new byte[65536];
            for (int i=0;i<count;i++) try (InputStream in = new FileInputStream(target + ".seg" + i)) {
                int n; while ((n=in.read(buffer))!=-1) { check(active); out.write(buffer,0,n); }
            }
            out.getFD().sync();
        }
        if (merged.length()!=total) throw new EOFException("Incomplete merged download");
        Files.move(merged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        progress.update(total,total);
    }
    private static void part(URI uri, File file, long start, long end, long total, String tag, Map<String, String> headers,
                             BooleanSupplier active, AtomicLong received, Progress progress, AtomicInteger connections, Monitor monitor, boolean immutableMedia) throws IOException {
        for (int attempt=0;;attempt++) {
            check(active); long existing=file.length(), position=start+existing;
            if (position>end) return;
            if (attempt > 0 && tag == null && immutableMedia && !validatePiece(uri, file, start, total, headers, active))
                throw new IOException("Temporary failure: media changed while resuming.");
            HttpURLConnection c=open(uri,headers);
            c.setRequestProperty("Range","bytes="+position+"-"+end);
            if (tag != null) c.setRequestProperty("If-Range",tag);
            synchronized (connections) {
                monitor.update("parallel", connections.incrementAndGet(), tag == null ? "Fresh segments; server has no resume validator" : "Resumable segments");
            }
            try {
                int code=c.getResponseCode();
                if (code==200 || code==416) throw new RangeRejected();
                if (code!=206) throw new IOException("HTTP error "+code);
                Matcher m=RANGE.matcher(Objects.toString(c.getHeaderField("Content-Range"),""));
                String current=tag == null ? null : c.getHeaderField(tag.startsWith("\"") ? "ETag" : "Last-Modified");
                if (!m.matches() || Long.parseLong(m.group(1))!=position || Long.parseLong(m.group(2))>end || Long.parseLong(m.group(2))<position
                    || Long.parseLong(m.group(3))!=total || (current!=null && !tag.equals(current))) throw new RangeRejected();
                try (InputStream in=c.getInputStream(); FileOutputStream out=new FileOutputStream(file,true)) {
                    byte[] b=new byte[65536]; long remaining=Long.parseLong(m.group(2))-position+1;
                    while (remaining>0) {
                        check(active); int n=in.read(b,0,(int)Math.min(b.length,remaining));
                        if(n<0) throw new EOFException("Incomplete HTTP segment");
                        out.write(b,0,n); remaining-=n; progress.update(received.addAndGet(n),total);
                    }
                    if (file.length() == end-start+1) return;
                    attempt = -1;
                }
            } catch (RangeRejected e) { throw e; }
            catch (IOException e) { if(attempt>=2 || tag == null && !immutableMedia) throw e; check(active); }
            finally {
                c.disconnect();
                synchronized (connections) {
                    monitor.update("parallel", connections.decrementAndGet(), tag == null ? "Fresh segments; server has no resume validator" : "Resumable segments");
                }
            }
        }
    }
    private static void single(URI uri, File target, Map<String, String> headers, BooleanSupplier active, Progress progress) throws IOException {
        HttpURLConnection c=open(uri,headers);
        try {
            if(c.getResponseCode()!=200) throw new IOException("HTTP error "+c.getResponseCode());
            copySingle(c, target, active, progress);
        } finally {c.disconnect();}
    }
    private static void copySingle(HttpURLConnection c, File target, BooleanSupplier active, Progress progress) throws IOException {
            File tmp=new File(target+".single");
            long total=c.getContentLengthLong(), bytes=0;
            try(InputStream in=c.getInputStream(); FileOutputStream out=new FileOutputStream(tmp)) {
                byte[] b=new byte[65536]; int n;
                while((n=in.read(b))!=-1) {check(active);out.write(b,0,n);bytes+=n;progress.update(bytes,total);}
                out.getFD().sync();
            }
            if(total>=0 && bytes!=total) throw new EOFException("Incomplete HTTP download");
            check(active); Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING);
    }

    static int connectionsFor(long total, int requested) {
        return connectionsFor(total, requested, 0, 0);
    }

    static int connectionsFor(long total, int requested, int sampleBytes, long sampleNanos) {
        if (requested == 16) return (int)Math.min(16, total);
        if (requested <= 1 || total <= 4L * 1024 * 1024) return 1;
        // Include request setup in the sample. Small estimated transfers
        // avoid the extra connection setup and assembly overhead.
        if (sampleBytes > 0 && sampleNanos > 0) {
            double estimatedSeconds = (double) total / sampleBytes * sampleNanos / 1_000_000_000d;
            if (estimatedSeconds <= 3.0) return 1;
        }
        return total < 16L * 1024 * 1024 ? 4 : 8;
    }
    private static String sourceKey(URI uri) {
        return uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath();
    }
    private static String digest(byte[] bytes) throws IOException {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder(); for (byte b : hash) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
    }
    private static Progress throttled(Progress target) {
        AtomicLong last = new AtomicLong(); AtomicBoolean busy = new AtomicBoolean();
        return (bytes, total) -> {
            long now = System.nanoTime();
            if (bytes != total && now - last.get() < 200000000L || !busy.compareAndSet(false, true)) return;
            try { last.set(now); target.update(bytes, total); } finally { busy.set(false); }
        };
    }
    private static boolean validateSaved(URI uri, File target, int count, long total, Map<String,String> headers,
                                         BooleanSupplier active, Monitor monitor) throws IOException {
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(count, 4));
        List<Future<Boolean>> results = new ArrayList<>(); AtomicInteger connections = new AtomicInteger();
        try {
            for (int i=0;i<count;i++) {
                File file = new File(target + ".seg" + i); long start = total*i/count, end = total*(i+1)/count;
                if (file.length() > end-start) return false;
                if (file.length() == 0) continue;
                results.add(pool.submit(() -> {
                    synchronized(connections) { monitor.update("checking", connections.incrementAndGet(), "Checking saved media boundaries"); }
                    try { return validatePiece(uri, file, start, total, headers, active); }
                    finally { synchronized(connections) { monitor.update("checking", connections.decrementAndGet(), "Checking saved media boundaries"); } }
                }));
            }
            for (Future<Boolean> result : results) if (!result.get()) return false;
            return true;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RangeRejected) return false;
            throw e.getCause() instanceof IOException ? (IOException)e.getCause() : new IOException(e.getCause());
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
        finally { pool.shutdownNow(); try { pool.awaitTermination(35, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
    }
    private static boolean validatePiece(URI uri, File file, long start, long total, Map<String,String> headers, BooleanSupplier active) throws IOException {
        int size = (int)Math.min(16384, file.length());
        if (size == 0) return true;
        try (RandomAccessFile local = new RandomAccessFile(file, "r")) {
            for (long position : new long[]{0, Math.max(0, file.length()-size)}) {
                byte[] expected = new byte[size]; local.seek(position); local.readFully(expected);
                if (!Arrays.equals(expected, readRange(uri, start+position, size, total, headers, active))) return false;
            }
        }
        return true;
    }
    private static byte[] readRange(URI uri, long start, int length, long total, Map<String,String> headers, BooleanSupplier active) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        while (result.size() < length) {
            check(active); long offset = start + result.size();
            HttpURLConnection c = open(uri, headers); c.setRequestProperty("Range", "bytes="+offset+"-"+(start+length-1));
            try {
                int code = c.getResponseCode(); if (code == 200 || code == 416) throw new RangeRejected();
                if (code != 206) throw new IOException("HTTP error " + code);
                Matcher match = RANGE.matcher(Objects.toString(c.getHeaderField("Content-Range"), ""));
                if (!match.matches() || Long.parseLong(match.group(1)) != offset || Long.parseLong(match.group(3)) != total) throw new RangeRejected();
                long returnedEnd = Long.parseLong(match.group(2));
                if (returnedEnd < offset || returnedEnd >= start+length) throw new RangeRejected();
                long remaining = returnedEnd-offset+1;
                try(InputStream in=c.getInputStream()) {
                    byte[] buffer=new byte[16384];
                    while(remaining>0) { check(active); int n=in.read(buffer,0,(int)Math.min(buffer.length,remaining)); if(n<0)throw new EOFException("Incomplete resume check"); result.write(buffer,0,n); remaining-=n; }
                }
            } finally { c.disconnect(); }
        }
        return result.toByteArray();
    }
}
