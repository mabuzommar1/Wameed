package app.wameed.downloads;

import com.yausername.youtubedl_android.YoutubeDLRequest;

final class VideoQuality {
    static void configure(YoutubeDLRequest request, DownloadRequests.Option option) {
        request.addOption("-f", option.audio ? "bestaudio/best" : "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b");
        if (!option.audio && option.height > 0) {
            // 'res' is the shorter image edge, so portrait and landscape receive
            // the same quality preference. If absent, yt-dlp picks the nearest
            // available source; no frames are upscaled or re-encoded locally.
            request.addOption("--format-sort", "res:" + option.height);
            request.addOption("--format-sort-force");
        }
    }
    static int resolution(int width, int height) {
        return width > 0 && height > 0 ? Math.min(width, height) : Math.max(width, height);
    }
    static boolean prefer(int candidate, int current, int desired) {
        if (current <= 0) return candidate > 0;
        if (candidate <= 0) return false;
        if (desired <= 0) return candidate > current;
        if (candidate <= desired && current > desired) return true;
        if (candidate > desired && current <= desired) return false;
        return candidate <= desired ? candidate > current : candidate < current;
    }
}
