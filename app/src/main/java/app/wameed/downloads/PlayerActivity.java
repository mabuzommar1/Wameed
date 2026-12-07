package app.wameed.downloads;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.VideoView;
import java.util.Locale;

public final class PlayerActivity extends Activity {
    private static final int ACCENT = 0xffffcd26;
    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    private final Handler handler = new Handler(Looper.getMainLooper());
    private VideoView video;
    private Button play;
    private SeekBar timeline;
    private TextView time;
    private MediaPlayer player;
    private Button speedButton;
    private float speed = 1f;
    private float brightness = -1f;
    private int position;
    private boolean ready;
    private boolean dragging;
    private boolean resumed;
    private boolean autoPlay = true;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (!resumed || !ready) return;
            if (!dragging) showTime(video.getCurrentPosition());
            handler.postDelayed(this, 300);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri uri = getIntent().getData();
        if (uri == null || !"content".equals(uri.getScheme())) { finish(); return; }
        if (state != null) {
            position = state.getInt("position");
            autoPlay = state.getBoolean("play");
            speed = state.getFloat("speed", 1f);
            brightness = state.getFloat("brightness", -1f);
        }
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        applyBrightness();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff151515);
        int gap = dp(getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE ? 7 : 16);
        root.setPadding(gap, gap, gap, gap);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(gap + safe.left, gap + safe.top, gap + safe.right, gap + safe.bottom);
                return WindowInsets.CONSUMED;
            });
        }

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        Button close = new Button(this);
        close.setText("رجوع");
        close.setOnClickListener(view -> finish());
        header.addView(close);
        String name = getIntent().getStringExtra("name");
        TextView title = label(name == null || name.isEmpty() ? "مشغّل وميض" : name, 17);
        title.setMaxLines(2);
        title.setPadding(gap, 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(header);

        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        video = new VideoView(this);
        stage.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        String mime = getIntent().getStringExtra("mime");
        if (mime != null && mime.startsWith("audio/")) {
            TextView icon = label("♫", 60);
            icon.setTextColor(0xffffcd26);
            icon.setGravity(Gravity.CENTER);
            stage.addView(icon, new FrameLayout.LayoutParams(-1, -1));
        }
        timeline = new SeekBar(this);
        tint(timeline);
        timeline.setContentDescription("موضع التشغيل");
        timeline.setEnabled(false);
        root.addView(timeline, new LinearLayout.LayoutParams(-1, -2));
        time = label("جاري تجهيز الملف…", 14);
        time.setGravity(Gravity.CENTER);
        root.addView(time);
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        root.addView(controls);
        play = control(controls, "تشغيل", true);
        play.setEnabled(false);
        play.setOnClickListener(view -> {
            autoPlay = !video.isPlaying();
            if (autoPlay) {
                if (video.getDuration() > 0 && video.getCurrentPosition() >= video.getDuration()) video.seekTo(0);
                startPlayback();
            } else video.pause();
            updateButton();
        });
        speedButton = control(controls, speedLabel(speed), false);
        speedButton.setContentDescription("سرعة التشغيل " + speedLabel(speed));
        speedButton.setOnClickListener(view -> showSpeeds());
        Button rotate = control(controls, "تدوير", false);
        rotate.setContentDescription("تدوير الشاشة");
        rotate.setOnClickListener(view -> {
            boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            setRequestedOrientation(landscape ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        });
        Button levels = control(controls, "الصوت والإضاءة", false);
        LinearLayout sliders = new LinearLayout(this);
        sliders.setOrientation(LinearLayout.VERTICAL);
        sliders.setVisibility(android.view.View.GONE);
        root.addView(sliders);
        AudioManager audio = getSystemService(AudioManager.class);
        SeekBar volume = addLevel(sliders, "الصوت", audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            audio.getStreamVolume(AudioManager.STREAM_MUSIC),
            value -> audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0));
        levels.setOnClickListener(view -> {
            boolean show = sliders.getVisibility() != android.view.View.VISIBLE;
            if (show) volume.setProgress(audio.getStreamVolume(AudioManager.STREAM_MUSIC));
            sliders.setVisibility(show ? android.view.View.VISIBLE : android.view.View.GONE);
        });
        int defaultBrightness = android.provider.Settings.System.getInt(getContentResolver(),
            android.provider.Settings.System.SCREEN_BRIGHTNESS, 128);
        addLevel(sliders, "الإضاءة", 100, brightness < 0 ? Math.round(defaultBrightness * 100f / 255) : Math.round(brightness * 100),
            value -> {
                brightness = Math.max(.02f, value / 100f);
                applyBrightness();
            });
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            public void onStopTrackingTouch(SeekBar bar) { dragging = false; }
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!ready || !fromUser) return;
                video.seekTo(value);
                showTime(value);
            }
        });
        video.setOnPreparedListener(player -> {
            this.player = player;
            ready = true;
            timeline.setMax(Math.max(0, video.getDuration()));
            timeline.setEnabled(timeline.getMax() > 0);
            play.setEnabled(true);
            video.seekTo(position);
            showTime(position);
            if (resumed && autoPlay) startPlayback();
            updateButton();
            handler.removeCallbacks(refresh);
            handler.post(refresh);
        });
        video.setOnCompletionListener(player -> {
            autoPlay = false;
            showTime(timeline.getMax());
            updateButton();
        });
        video.setOnErrorListener((player, what, extra) -> {
            ready = false;
            this.player = null;
            play.setEnabled(false);
            timeline.setEnabled(false);
            time.setText("تعذّر تشغيل هذا الملف");
            return true;
        });
        setContentView(root);
        video.setVideoURI(uri);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (ready && autoPlay) startPlayback();
        handler.removeCallbacks(refresh);
        handler.post(refresh);
    }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(refresh);
        if (ready) {
            position = video.getCurrentPosition();
            video.pause();
        }
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("position", ready && resumed ? video.getCurrentPosition() : position);
        state.putBoolean("play", autoPlay);
        state.putFloat("speed", speed);
        state.putFloat("brightness", brightness);
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(refresh);
        if (video != null) video.stopPlayback();
        super.onDestroy();
    }

    private void showTime(int value) {
        timeline.setProgress(value);
        time.setText(clock(value) + " / " + clock(timeline.getMax()));
    }

    private void startPlayback() {
        video.start();
        applySpeed();
    }

    private void applySpeed() {
        if (player == null || !video.isPlaying()) return;
        try {
            player.setPlaybackParams(player.getPlaybackParams().setSpeed(speed));
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            speed = 1f;
            android.widget.Toast.makeText(this, "سرعة التشغيل غير مدعومة لهذا الملف", android.widget.Toast.LENGTH_SHORT).show();
        }
        speedButton.setText(speedLabel(speed));
        speedButton.setContentDescription("سرعة التشغيل " + speedLabel(speed));
    }

    private void showSpeeds() {
        PopupMenu menu = new PopupMenu(this, speedButton);
        for (int i = 0; i < SPEEDS.length; i++) menu.getMenu().add(0, i, i, speedLabel(SPEEDS[i]));
        menu.setOnMenuItemClickListener(item -> {
            speed = SPEEDS[item.getItemId()];
            speedButton.setText(speedLabel(speed));
            speedButton.setContentDescription("سرعة التشغيل " + speedLabel(speed));
            applySpeed();
            return true;
        });
        menu.show();
    }

    private void applyBrightness() {
        var attributes = getWindow().getAttributes();
        attributes.screenBrightness = brightness;
        getWindow().setAttributes(attributes);
    }

    private Button control(LinearLayout row, String text, boolean primary) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(12);
        button.setPadding(dp(4), 0, dp(4), 0);
        button.setBackgroundTintList(ColorStateList.valueOf(primary ? ACCENT : 0xff303030));
        button.setTextColor(primary ? Color.BLACK : Color.WHITE);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1);
        params.setMarginEnd(dp(4));
        row.addView(button, params);
        return button;
    }

    private SeekBar addLevel(LinearLayout panel, String name, int max, int current, java.util.function.IntConsumer changed) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(label(name, 14), new LinearLayout.LayoutParams(dp(65), -2));
        SeekBar slider = new SeekBar(this);
        tint(slider);
        slider.setContentDescription(name);
        slider.setMax(max);
        slider.setProgress(current);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser) changed.accept(value);
            }
        });
        row.addView(slider, new LinearLayout.LayoutParams(0, dp(42), 1));
        panel.addView(row);
        return slider;
    }

    private void tint(SeekBar slider) {
        var accent = ColorStateList.valueOf(ACCENT);
        slider.setProgressTintList(accent);
        slider.setThumbTintList(accent);
    }

    private static String speedLabel(float value) {
        return new java.text.DecimalFormat("0.##", java.text.DecimalFormatSymbols.getInstance(Locale.ROOT)).format(value) + "×";
    }
    private void updateButton() { play.setText(autoPlay ? "إيقاف مؤقت" : "تشغيل"); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(String text, int size) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(Color.WHITE);
        return label;
    }
    private static String clock(int millis) {
        int seconds = millis / 1000;
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
