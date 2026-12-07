package app.wameed.downloads;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Properties;

/** Installs the verified, APK-bundled extractor on both fresh installs and upgrades. */
final class BundledExtractor {
    static void install(Context context) throws Exception {
        Properties metadata = new Properties();
        try (var in = context.getAssets().open("extractor/version.properties")) { metadata.load(in); }
        String digest = metadata.getProperty("sha256");
        long size = Long.parseLong(metadata.getProperty("size"));
        File folder = new File(context.getNoBackupFilesDir(), "youtubedl-android/yt-dlp");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Could not create the extractor directory.");
        File target = new File(folder, "yt-dlp");
        var saved = context.getSharedPreferences("extractor", Context.MODE_PRIVATE);
        if (digest.equals(saved.getString("bundledSha256", "")) && target.length() == size) return;
        AtomicFile atomic = new AtomicFile(target);
        FileOutputStream out = null;
        try {
            out = atomic.startWrite();
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            long copied = 0;
            try (var in = context.getAssets().open("extractor/yt-dlp")) {
                byte[] bytes = new byte[32 * 1024];
                for (int n; (n = in.read(bytes)) != -1;) { out.write(bytes, 0, n); hash.update(bytes, 0, n); copied += n; }
            }
            StringBuilder actual = new StringBuilder();
            for (byte b : hash.digest()) actual.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            if (copied != size || !digest.contentEquals(actual)) throw new IOException("The bundled download engine is incomplete.");
            atomic.finishWrite(out);
            out = null;
            if (!saved.edit().putString("bundledSha256", digest).putString("version", metadata.getProperty("version")).commit())
                throw new IOException("Could not save the download engine version.");
        } catch (Exception error) {
            if (out != null) atomic.failWrite(out);
            throw error;
        }
    }
}
