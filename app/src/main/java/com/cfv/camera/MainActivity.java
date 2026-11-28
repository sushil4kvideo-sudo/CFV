package com.cfv.camera;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.graphics.SurfaceTexture;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

public final class MainActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final int REQUEST_CAMERA = 10;
    private static final int REQUEST_AUDIO = 11;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextureView preview;
    private PortraitPreviewFrame previewFrame;
    private TextView timer;
    private TextView status;
    private TextView lensMacro;
    private TextView lensWide;
    private TextView lensMain;
    private TextView lensTele;
    private TextView videoLabel;
    private TextView lastVideo;
    private RecordButtonView recordButton;
    private CameraIconView flashButton;
    private CameraIconView stabilizationButton;
    private CameraIconView aspectButton;
    private CameraIconView microphoneButton;
    private CameraIconView resolutionButton;
    private CameraIconView switchButton;
    private CameraIconView settingsButton;
    private GridOverlay gridOverlay;
    private CameraController camera;
    private CameraController.Config config = new CameraController.Config();

    private boolean recording;
    private boolean flashOn;
    private boolean audioPermissionPending;
    private boolean gridEnabled = true;
    private float maxZoom = 1f;
    private float downX;
    private float downY;
    private boolean scaling;
    private long recordingStartedAt;
    private Uri lastVideoUri;

    private final Runnable timerTick = new Runnable() {
        @Override public void run() {
            if (!recording || timer == null) return;
            long seconds = (SystemClock.elapsedRealtime() - recordingStartedAt) / 1000L;
            timer.setText(String.format(Locale.US, "%02d:%02d",
                    seconds / 60L, seconds % 60L));
            ui.postDelayed(this, 250L);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        hideSystemUi();
        setContentView(R.layout.activity_main);

        previewFrame = findViewById(R.id.previewFrame);
        preview = findViewById(R.id.preview);
        timer = findViewById(R.id.timer);
        status = findViewById(R.id.recordStatus);
        recordButton = findViewById(R.id.record);
        flashButton = findViewById(R.id.flash);
        stabilizationButton = findViewById(R.id.stabilization);
        aspectButton = findViewById(R.id.aspectRatio);
        microphoneButton = findViewById(R.id.microphone);
        resolutionButton = findViewById(R.id.resolution);
        settingsButton = findViewById(R.id.settings);
        switchButton = findViewById(R.id.switchCamera);
        lensMacro = findViewById(R.id.lensMacro);
        lensWide = findViewById(R.id.lensWide);
        lensMain = findViewById(R.id.lensMain);
        lensTele = findViewById(R.id.lensTele);
        videoLabel = findViewById(R.id.videoLabel);
        lastVideo = findViewById(R.id.lastVideo);

        gridOverlay = new GridOverlay();
        previewFrame.addView(gridOverlay, 1, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        gridOverlay.setVisibility(View.VISIBLE);

        camera = new CameraController(this, new CameraController.Listener() {
            @Override public void onCameraReady(float zoom, boolean hasFlash) {
                ui.post(() -> {
                    maxZoom = Math.max(1f, zoom);
                    flashButton.setVisibility(hasFlash ? View.VISIBLE : View.INVISIBLE);
                    flashButton.setEnabled(hasFlash);
                    stabilizationButton.setActive(config.stabilization);
                    microphoneButton.setActive(config.audioEnabled);
                    updateResolutionGlyph();
                    refreshLensControls();
                    status.setText("● READY");
                    status.setVisibility(View.GONE);
                });
            }

            @Override public void onRecordingStarted() {
                ui.post(() -> {
                    recording = true;
                    recordingStartedAt = SystemClock.elapsedRealtime();
                    recordButton.setRecording(true);
                    recordButton.setContentDescription("Stop video recording");
                    timer.setText("00:00");
                    timer.setVisibility(View.VISIBLE);
                    videoLabel.setText("REC");
                    videoLabel.setTextColor(0xFFFF5252);
                    ui.removeCallbacks(timerTick);
                    ui.post(timerTick);
                    setLensControlsEnabled(false);
                });
            }

            @Override public void onRecordingStopped(Uri uri) {
                ui.post(() -> {
                    recording = false;
                    ui.removeCallbacks(timerTick);
                    recordButton.setRecording(false);
                    recordButton.setContentDescription("Start video recording");
                    timer.setVisibility(View.GONE);
                    videoLabel.setText("VIDEO");
                    videoLabel.setTextColor(0xFF18D4CA);
                    setLensControlsEnabled(true);
                    if (uri != null) {
                        lastVideoUri = uri;
                        lastVideo.setText("▶");
                        Toast.makeText(MainActivity.this,
                                "Video saved to Movies/CFV", Toast.LENGTH_SHORT).show();
                    }
                });
            }

            @Override public void onError(String message) {
                ui.post(() -> {
                    status.setText("● CAMERA ERROR");
                    status.setVisibility(View.VISIBLE);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        });

        recordButton.setOnClickListener(v -> onRecordPressed());
        switchButton.setOnClickListener(v -> {
            if (recording) return;
            flashOn = false;
            flashButton.setActive(false);
            camera.setFlashlight(false);
            camera.switchCamera();
        });
        flashButton.setOnClickListener(v -> {
            if (!camera.hasFlash()) return;
            flashOn = !flashOn;
            camera.setFlashlight(flashOn);
            flashButton.setActive(flashOn);
        });
        stabilizationButton.setOnClickListener(v -> {
            if (recording) return;
            config.stabilization = !config.stabilization;
            stabilizationButton.setActive(config.stabilization);
            camera.applyConfig(config);
        });
        aspectButton.setOnClickListener(v ->
                Toast.makeText(this, "The live viewfinder is locked to 9:16.", Toast.LENGTH_SHORT).show());
        microphoneButton.setOnClickListener(v -> {
            if (recording) return;
            config.audioEnabled = !config.audioEnabled;
            microphoneButton.setActive(config.audioEnabled);
            camera.applyConfig(config);
            Toast.makeText(this, config.audioEnabled ? "Microphone enabled" : "Recording without audio",
                    Toast.LENGTH_SHORT).show();
        });
        resolutionButton.setOnClickListener(v -> showResolutionPicker());
        settingsButton.setOnClickListener(v -> showSettings());

        lensMacro.setOnClickListener(v -> {
            if (camera.supportsLens("0.5x")) selectLens("0.5x");
            else Toast.makeText(this, "Macro/ultra-wide lens is not exposed by this camera.", Toast.LENGTH_SHORT).show();
        });
        lensWide.setOnClickListener(v -> selectLens("0.5x"));
        lensMain.setOnClickListener(v -> selectLens("1x"));
        lensTele.setOnClickListener(v -> selectLens("2x"));
        lastVideo.setOnClickListener(v -> openLastVideo());

        preview.setSurfaceTextureListener(this);
        ScaleGestureDetector detector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                        scaling = true;
                        return true;
                    }
                    @Override public boolean onScale(ScaleGestureDetector d) {
                        float zoom = Math.max(1f, Math.min(maxZoom,
                                camera.getZoom() * d.getScaleFactor()));
                        camera.setZoom(zoom);
                        return true;
                    }
                });
        preview.setOnTouchListener((view, event) -> {
            detector.onTouchEvent(event);
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                downX = event.getX();
                downY = event.getY();
                scaling = false;
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_UP) {
                if (!scaling && !recording &&
                        Math.abs(event.getX() - downX) < 24f &&
                        Math.abs(event.getY() - downY) < 24f) {
                    camera.focusAt(event.getX(), event.getY(), preview.getWidth(), preview.getHeight());
                }
                scaling = false;
                return true;
            }
            return true;
        });

        updateResolutionGlyph();
        refreshLensControls();
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openPreviewIfReady();
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
        }
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    private void updateResolutionGlyph() {
        if (resolutionButton != null) {
            String active = camera == null ? config.resolution : camera.getActiveResolutionLabel();
            resolutionButton.setResolutionText(active, config.frameRate);
        }
    }

    private void refreshLensControls() {
        if (camera == null) return;
        boolean wide = camera.supportsLens("0.5x");
        boolean tele = camera.supportsLens("2x") || maxZoom >= 2f;
        lensWide.setEnabled(wide);
        lensWide.setAlpha(wide ? 1f : 0.35f);
        lensMacro.setEnabled(wide);
        lensMacro.setAlpha(wide ? 1f : 0.35f);
        lensTele.setEnabled(tele);
        lensTele.setAlpha(tele ? 1f : 0.45f);
        String selected = camera.getSelectedLensLabel();
        setLensSelected(selected == null ? "1x" : selected);
    }

    private void setLensControlsEnabled(boolean enabled) {
        lensMacro.setEnabled(enabled && camera.supportsLens("0.5x"));
        lensWide.setEnabled(enabled && camera.supportsLens("0.5x"));
        lensMain.setEnabled(enabled);
        lensTele.setEnabled(enabled && (camera.supportsLens("2x") || maxZoom >= 2f));
        switchButton.setEnabled(enabled);
        resolutionButton.setEnabled(enabled);
    }

    private void setLensSelected(String label) {
        int selected = 0xFF18D4CA;
        int normal = 0xFFFFFFFF;
        lensWide.setTextColor("0.5x".equals(label) ? selected : normal);
        lensMain.setTextColor("1x".equals(label) ? selected : normal);
        lensTele.setTextColor("2x".equals(label) ? selected : normal);
        lensMacro.setTextColor("0.5x".equals(label) ? selected : normal);
    }

    private void selectLens(String label) {
        if (recording) return;
        if (!camera.supportsLens(label) && !("2x".equals(label) && maxZoom >= 2f)) {
            Toast.makeText(this, "This lens is not available on the current camera.", Toast.LENGTH_SHORT).show();
            return;
        }
        camera.selectLens(label);
        setLensSelected(label);
    }

    private void showResolutionPicker() {
        if (recording) return;
        String[] values = camera.getAvailableResolutions("9:16", config.hevc);
        if (values == null || values.length == 0) {
            Toast.makeText(this, "No supported video sizes were reported.", Toast.LENGTH_SHORT).show();
            return;
        }
        int selected = 0;
        String active = camera.getActiveResolutionLabel();
        for (int i = 0; i < values.length; i++) if (values[i].equals(active)) selected = i;
        new AlertDialog.Builder(this)
                .setTitle("Video resolution")
                .setSingleChoiceItems(values, selected, (dialog, which) -> {
                    config.aspectRatio = "9:16";
                    config.resolution = values[which];
                    camera.applyConfig(config);
                    updateResolutionGlyph();
                    dialog.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void onRecordPressed() {
        if (recording) {
            camera.stopRecording();
            return;
        }
        if (config.audioEnabled &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            audioPermissionPending = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_AUDIO);
            return;
        }
        camera.startRecording();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == REQUEST_CAMERA) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                openPreviewIfReady();
            } else {
                status.setText("CAMERA PERMISSION REQUIRED");
                status.setVisibility(View.VISIBLE);
                Toast.makeText(this, "Allow camera access to use CFV.", Toast.LENGTH_LONG).show();
            }
        } else if (code == REQUEST_AUDIO && audioPermissionPending) {
            audioPermissionPending = false;
            if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) {
                config.audioEnabled = false;
                microphoneButton.setActive(false);
                camera.applyConfig(config);
                Toast.makeText(this, "Microphone denied. Recording without audio.", Toast.LENGTH_LONG).show();
            }
            camera.startRecording();
        }
    }

    private void showSettings() {
        if (recording) {
            Toast.makeText(this, "Stop recording before changing settings.", Toast.LENGTH_SHORT).show();
            return;
        }
        CameraController.Config draft = camera.getConfigCopy();
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(22, 8, 22, 8);

        String[] resolutions = camera.getAvailableResolutions("9:16", draft.hevc);
        if (resolutions.length == 0) resolutions = new String[]{camera.getActiveResolutionLabel()};
        Spinner resolution = addSpinner(content, "Resolution", resolutions, draft.resolution);
        String[] rates = camera.getAvailableFrameRates();
        Spinner fps = addSpinner(content, "Frame rate", rates, String.valueOf(draft.frameRate));
        String[] codecs = camera.getAvailableCodecs("9:16", draft.resolution, draft.frameRate);
        Spinner codec = addSpinner(content, "Video codec", codecs,
                draft.hevc ? "H.265 / HEVC" : "H.264 / AVC");
        CheckBox audio = addCheck(content, "Record audio (AAC)", draft.audioEnabled);
        CheckBox stabilization = addCheck(content, "Video stabilization", draft.stabilization);
        CheckBox automatic = addCheck(content, "Automatic video bitrate", draft.automaticBitrate);
        TextView bitrateText = addLabel(content,
                "Manual video bitrate: " + (draft.videoBitrate / 1000000f) + " Mbps");
        SeekBar bitrate = new SeekBar(this);
        bitrate.setMax(80);
        bitrate.setProgress(Math.max(1, Math.min(80, draft.videoBitrate / 1000000)));
        content.addView(bitrate, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bitrate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                bitrateText.setText("Manual video bitrate: " + Math.max(1, p) + " Mbps");
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        CheckBox grid = addCheck(content, "Grid overlay", gridEnabled);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Video settings").setView(scroll)
                .setNegativeButton("Cancel", null).setPositiveButton("Apply", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    draft.aspectRatio = "9:16";
                    draft.resolution = String.valueOf(resolution.getSelectedItem());
                    draft.frameRate = Integer.parseInt(String.valueOf(fps.getSelectedItem()));
                    draft.hevc = String.valueOf(codec.getSelectedItem()).startsWith("H.265");
                    draft.audioEnabled = audio.isChecked();
                    draft.stabilization = stabilization.isChecked();
                    draft.automaticBitrate = automatic.isChecked();
                    draft.videoBitrate = Math.max(1, bitrate.getProgress()) * 1000000;
                    gridEnabled = grid.isChecked();
                    gridOverlay.setVisibility(gridEnabled ? View.VISIBLE : View.GONE);
                    config = draft;
                    flashButton.setActive(flashOn);
                    stabilizationButton.setActive(config.stabilization);
                    microphoneButton.setActive(config.audioEnabled);
                    camera.applyConfig(config);
                    updateResolutionGlyph();
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private TextView addLabel(LinearLayout parent, String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(0xFF202020);
        label.setTextSize(14);
        label.setPadding(0, 14, 0, 2);
        parent.addView(label);
        return label;
    }

    private Spinner addSpinner(LinearLayout parent, String label, String[] values, String selected) {
        addLabel(parent, label);
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, values);
        spinner.setAdapter(adapter);
        int index = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(selected)) { index = i; break; }
        }
        spinner.setSelection(index);
        parent.addView(spinner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return spinner;
    }

    private CheckBox addCheck(LinearLayout parent, String label, boolean checked) {
        CheckBox check = new CheckBox(this);
        check.setText(label);
        check.setTextColor(0xFF202020);
        check.setChecked(checked);
        parent.addView(check);
        return check;
    }

    private void openLastVideo() {
        if (lastVideoUri == null) {
            Toast.makeText(this, "Your recorded videos will appear here.", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(lastVideoUri, "video/mp4");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "No video player is available.", Toast.LENGTH_SHORT).show();
        }
    }

    private void openPreviewIfReady() {
        if (camera != null && preview != null && preview.isAvailable()
                && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            camera.open(preview);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        openPreviewIfReady();
    }

    @Override protected void onPause() {
        ui.removeCallbacks(timerTick);
        if (camera != null) camera.close();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (camera != null) camera.release();
        super.onDestroy();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        openPreviewIfReady();
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
        if (camera != null) camera.configureTransform(width, height);
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) { return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) { }

    private final class GridOverlay extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        GridOverlay() {
            super(MainActivity.this);
            setWillNotDraw(false);
            paint.setColor(0x88FFFFFF);
            paint.setStrokeWidth(1.2f);
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            canvas.drawLine(w / 3f, 0, w / 3f, h, paint);
            canvas.drawLine(w * 2f / 3f, 0, w * 2f / 3f, h, paint);
            canvas.drawLine(0, h / 3f, w, h / 3f, paint);
            canvas.drawLine(0, h * 2f / 3f, w, h * 2f / 3f, paint);
        }
    }
}
