package app.wameed.downloads;

import android.content.Intent;
import android.net.Uri;
import android.util.Base64;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** Reads explicit media fields, never treating a handoff token as a media URL. */
final class PlayerDownloadLink {
    private static final int LIMIT = 32768;
    private static final String[] URL_FIELDS = {"url", "downloadUrl", "link", "source_url", "sourceUrl", "videoUrl", "video_url", "src"};
    private static final String[] WRAPPERS = {"payload", "data", "context", "media"};

    static boolean accepts(Intent intent) {
        Uri data = intent.getData();
        return Intent.ACTION_VIEW.equals(intent.getAction()) && data != null && data.isHierarchical()
            && "skplayer".equals(data.getScheme()) && "downfire-deep".equals(data.getHost())
            && data.toString().length() <= LIMIT;
    }

    static URI resolve(Intent intent) {
        if (!accepts(intent)) return null;
        Uri data = intent.getData();
        for (String field : URL_FIELDS) {
            URI result = unpack(data.getQueryParameter(field), 0);
            if (result != null) return result;
        }
        for (String field : WRAPPERS) {
            URI result = unpack(data.getQueryParameter(field), 0);
            if (result != null) return result;
        }
        for (String field : URL_FIELDS) {
            Object value = intent.getExtras() == null ? null : intent.getExtras().get(field);
            if (value instanceof String) {
                URI result = unpack((String) value, 0);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static URI unpack(String value, int depth) {
        if (value == null || value.length() > LIMIT || depth > 4) return null;
        value = value.trim();
        try {
            URI uri = new URI(value);
            if (value.length() <= 8192 && "https".equalsIgnoreCase(uri.getScheme())
                    && uri.getHost() != null && uri.getUserInfo() == null) return uri;
        } catch (Exception ignored) { }
        if (value.startsWith("{")) {
            try {
                JSONObject object = new JSONObject(value);
                for (String field : URL_FIELDS) {
                    Object entry = object.opt(field);
                    URI result = unpack(entry instanceof String ? (String) entry : null, depth + 1);
                    if (result != null) return result;
                }
                for (String field : WRAPPERS) {
                    Object entry = object.opt(field);
                    URI result = unpack(entry instanceof JSONObject || entry instanceof String ? entry.toString() : null, depth + 1);
                    if (result != null) return result;
                }
            } catch (Exception ignored) { }
            return null;
        }
        if (value.indexOf('%') >= 0) {
            String decoded = Uri.decode(value);
            if (!decoded.equals(value)) return unpack(decoded, depth + 1);
        }
        // Base64 is an encoding, not decryption. Opaque signed/encrypted envelopes stay unsupported.
        if (value.length() >= 8 && value.matches("[A-Za-z0-9_+/=-]+")) {
            try {
                String decoded = new String(Base64.decode(value, Base64.URL_SAFE | Base64.NO_WRAP), StandardCharsets.UTF_8);
                if (decoded.startsWith("{") || decoded.startsWith("https://")) return unpack(decoded, depth + 1);
            } catch (IllegalArgumentException ignored) { }
            try {
                String decoded = new String(Base64.decode(value, Base64.DEFAULT), StandardCharsets.UTF_8);
                if (decoded.startsWith("{") || decoded.startsWith("https://")) return unpack(decoded, depth + 1);
            } catch (IllegalArgumentException ignored) { }
        }
        return null;
    }
}
