package app.wameed.downloads;

import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;
import java.net.URI;
import java.util.Locale;
import java.util.UUID;

final class DownloadRequests {
    enum Option {
        SMART("Video · Balanced source (720p when available)", false, 720, false),
        ORIGINAL("Video · Original quality", false, 0, false),
        SMALL("Video · 480p source when available", false, 480, false),
        HIGH("Video · 1080p source when available", false, 1080, false),
        AUDIO("Audio · Normal (1×)", true, 0, false),
        FAST("Audio · Fast (1.5×)", true, 0, true);

        final String label;
        final boolean audio;
        final int height;
        final boolean fast;

        Option(String label, boolean audio, int height, boolean fast) {
            this.label = label;
            this.audio = audio;
            this.height = height;
            this.fast = fast;
        }
    }
    private DownloadRequests() {}
    static Option videoOption(Context context) {
        return "ORIGINAL".equals(context.getSharedPreferences("downloads", Context.MODE_PRIVATE).getString("video_quality", "SMART"))
            ? Option.ORIGINAL : Option.SMART;
    }

    static String error(Exception e) {
        return e.getMessage() == null ? "Could not start the download." : e.getMessage();
    }

    static void enqueue(Context context, String input, Option option) throws Exception {
        SharedPreferences saved = context.getSharedPreferences("downloads", Context.MODE_PRIVATE);
        URI uri = MainActivity.https(input);
        MediaService.enqueue(context, uri, option, saved.getBoolean("wifi", false));
    }
}
