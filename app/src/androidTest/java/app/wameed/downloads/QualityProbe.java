package app.wameed.downloads;

import android.app.Instrumentation;
import android.os.Bundle;
import com.yausername.youtubedl_android.*;
import java.io.File;
import java.nio.file.Files;
import org.json.*;

/** Exercises source choices using the production policy and bundled extractor offline. */
final class QualityProbe {
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    static void run(Instrumentation test) {
        JSONObject report = new JSONObject();
        android.content.Context context = test.getTargetContext();
        android.os.PowerManager.WakeLock lock = context.getSystemService(android.os.PowerManager.class)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Wameed:QualityVerification");
        lock.acquire(120000);
        File metadata = new File(context.getCacheDir(), "quality-probe.json");
        var preferences = context.getSharedPreferences("downloads", 0);
        String saved = preferences.getString("video_quality", null);
        try {
            preferences.edit().remove("video_quality").commit();
            require(DownloadRequests.videoOption(context) == DownloadRequests.Option.SMART, "Balanced default missing");
            preferences.edit().putString("video_quality", "ORIGINAL").commit();
            require(DownloadRequests.videoOption(context) == DownloadRequests.Option.ORIGINAL, "Highest-quality override missing");
            JSONArray variants = new JSONArray()
                .put(new JSONObject().put("url", "https://video.cdninstagram.com/portrait720.mp4").put("width", 720).put("height", 1280))
                .put(new JSONObject().put("url", "https://video.cdninstagram.com/portrait1080.mp4").put("width", 1080).put("height", 1920));
            String page = new JSONObject().put("video_versions", variants).toString();
            require(InstagramMedia.selectFromPage(page,720).getPath().equals("/portrait720.mp4"), "Portrait source preference failed");
            require(InstagramMedia.selectFromPage(page,0).getPath().equals("/portrait1080.mp4"), "Highest Instagram source failed");
            String legacyPage = new JSONObject(page).put("video_url", "https://video.cdninstagram.com/legacy.mp4").toString().replace("\\/", "/");
            require(InstagramMedia.selectFromPage(legacyPage,-1).getPath().equals("/legacy.mp4"), "Legacy pending source changed");
            require(InstagramMedia.selectFromPage("{\"video_url\":\"https://video.cdninstagram.com/only.mp4\"}",720).getPath().equals("/only.mp4"), "Single-source fallback failed");
            require(InstagramMedia.selectFromPage("{\"video_versions\":[{\"url\":\"https://untrusted.invalid/video.mp4\",\"width\":720,\"height\":1280}]}",720)==null, "Untrusted CDN accepted");
            var transfers = MediaTransfers.get(context);
            var prepare = MediaTransfers.class.getDeclaredMethod("prepareEngine"); prepare.setAccessible(true); prepare.invoke(transfers);
            JSONArray formats = new JSONArray();
            for (int[] entry : new int[][]{{360,100000},{720,400000},{1080,800000},{2160,1600000}}) {
                formats.put(new JSONObject().put("format_id", "p"+entry[0]).put("width",entry[0]*16/9).put("height",entry[0])
                    .put("filesize",entry[1]).put("url","https://fixtures.invalid/p"+entry[0]+".mp4")
                    .put("ext","mp4").put("protocol","https").put("vcodec","avc1.64001f").put("acodec","mp4a.40.2").put("fps",30));
            }
            JSONObject info = new JSONObject().put("id","quality-fixture").put("title","quality-fixture")
                .put("extractor","generic").put("extractor_key","Generic").put("webpage_url","https://fixtures.invalid/video").put("formats",formats);
            Files.writeString(metadata.toPath(),info.toString());
            JSONObject choices = new JSONObject();
            for (DownloadRequests.Option option : new DownloadRequests.Option[]{DownloadRequests.Option.SMART,DownloadRequests.Option.ORIGINAL,DownloadRequests.Option.SMALL,DownloadRequests.Option.HIGH}) {
                YoutubeDLRequest request = new YoutubeDLRequest(java.util.Collections.emptyList());
                request.addOption("--load-info-json",metadata.getAbsolutePath());request.addOption("--simulate");
                request.addOption("--skip-download");request.addOption("--no-check-formats");request.addOption("--print","%(format_id)s");
                VideoQuality.configure(request,option);
                String selected = YoutubeDL.INSTANCE.execute(request,"quality-probe",null).getOut().trim();
                String expected = option==DownloadRequests.Option.SMART?"p720":option==DownloadRequests.Option.ORIGINAL?"p2160":option==DownloadRequests.Option.SMALL?"p360":"p1080";
                require(expected.equals(selected), option.name()+" selected "+selected);
                choices.put(option.name(),selected);
            }
            report.put("sourceSelections",choices).put("instagramVariants",true).put("portraitHandled",true)
                .put("singleSourcePreserved",true).put("qualityPreference",true).put("internetSpeedMeasured",false).put("success",true);
        } catch(Throwable error) { try{report.put("success",false).put("failure",android.util.Log.getStackTraceString(error));}catch(JSONException ignored){} }
        finally {
            var editor = preferences.edit(); if(saved==null)editor.remove("video_quality");else editor.putString("video_quality",saved);editor.commit();
            metadata.delete();if(lock.isHeld())lock.release();
        }
        try{Files.writeString(new File(context.getFilesDir(),"quality-probe-result.json").toPath(),report.toString(2));}catch(Exception ignored){}
        Bundle result=new Bundle();result.putString("report",report.toString());test.finish(report.optBoolean("success")?-1:0,result);
    }
}
