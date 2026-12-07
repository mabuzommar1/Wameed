package app.wameed.downloads;

import java.net.URI;
import org.json.JSONObject;

/** Shared validation for Remote Config and FCM update announcements. */
final class UpdateNotice {
    final long versionCode;
    final String versionName, downloadUrl, notes;
    private UpdateNotice(long code, String name, String url, String notes) {
        this.versionCode = code; this.versionName = name; this.downloadUrl = url; this.notes = notes;
    }
    static UpdateNotice parse(String json, long installed, int sdk) {
        try {
            if (json == null || json.length() > 32768) return null;
            JSONObject value = new JSONObject(json);
            long code = Long.parseLong(String.valueOf(value.get("versionCode")));
            if (code <= installed || value.optInt("minSdk", 29) > sdk) return null;
            if (!"app.wameed.downloads".equals(value.optString("packageName", "app.wameed.downloads"))) return null;
            String name = value.getString("versionName").trim();
            String link = value.getString("downloadUrl");
            URI uri = new URI(link);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getFragment() != null || link.length() > 4096 || name.isEmpty() || name.length() > 80) return null;
            String notes = value.optString("notes", "");
            return new UpdateNotice(code, name, uri.toASCIIString(), notes.substring(0, Math.min(notes.length(), 2000)));
        } catch (Exception ignored) { return null; }
    }
}
