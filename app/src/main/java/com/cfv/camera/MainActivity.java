package com.cfv.camera;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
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
import android.widget.Button;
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
    private TextView timer;
    private TextView status;
    private TextView zoomLabel;
    private Button recordButton;
    private Button flashButton;
    private Button switchButton;
    private SeekBar zoomSlider;
    private GridOverlay gridOverlay;
    private CameraController camera;
    private CameraController.Config config = new CameraController.Config();
    private boolean recording;
    private boolean flashOn;
    private boolean audioPermissionPending;
    private boolean gridEnabled;
    private float maxZoom = 1f;
    private float downX;
    private float downY;
    private boolean scaling;
    private long recordingStartedAt;
    private final Runnable timerTick = new Runnable() {
        @Override public void run() {
            if (!recording) return;
            long seconds = (SystemClock.elapsedRealtime() - recordingStartedAt) / 1000L;
            timer.setText(String.format(Locale.US, "%02d:%02d", seconds / 60L, seconds % 60L));
            ui.postDelayed(this, 250L);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        setContentView(R.layout.activity_main);
        preview = findViewById(R.id.preview);
        timer = findViewById(R.id.timer);
        status = findViewById(R.id.recordStatus);
        zoomLabel = findViewById(R.id.zoomLabel);
        recordButton = findViewById(R.id.record);
        flashButton = findViewById(R.id.flash);
        switchButton = findViewById(R.id.switchCamera);
        zoomSlider = findViewById(R.id.zoomSlider);

        FrameLayout root = findViewById(R.id.root);
        gridOverlay = new GridOverlay();
        root.addView(gridOverlay, 1, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        gridOverlay.setVisibility(View.GONE);

        camera = new CameraController(this, new CameraController.Listener() {
            @Override public void onCameraReady(float zoom, boolean hasFlash) {
                ui.post(() -> {
                    maxZoom = Math.max(1f, zoom);
                    flashButton.setVisibility(hasFlash ? View.VISIBLE : View.GONE);
                    switchButton.setVisibility(camera.hasOppositeCamera() ? View.VISIBLE : View.GONE);
                    updateZoomLabel(1f + (maxZoom - 1f) * zoomSlider.getProgress() / 100f);
                    status.setText("● READY");
                    status.setTextColor(0xFFFFFFFF);
                });
            }
            @Override public void onRecordingStarted() {
                ui.post(() -> {
                    recording = true;
                    recordingStartedAt = SystemClock.elapsedRealtime();
                    recordButton.setText("STOP");
                    recordButton.setBackground(roundButton(0xFF8E0000));
                    status.setText("● RECORDING");
                    status.setTextColor(0xFFFF5252);
                    timer.setText("00:00");
                    ui.removeCallbacks(timerTick);
                    ui.post(timerTick);
                });
            }
            @Override public void onRecordingStopped(Uri uri) {
                ui.post(() -> {
                    recording = false;
                    ui.removeCallbacks(timerTick);
                    recordButton.setText("REC");
                    recordButton.setBackground(roundButton(0xFFE53935));
                    timer.setText("00:00");
                    status.setText("● READY");
                    status.setTextColor(0xFFFFFFFF);
                    if (uri != null) Toast.makeText(MainActivity.this,
                            "Saved to Movies/CFV", Toast.LENGTH_SHORT).show();
                });
            }
            @Override public void onError(String message) {
                ui.post(() -> {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    if (!recording) status.setText("● CAMERA ERROR");
                });
            }
        });

        recordButton.setBackground(roundButton(0xFFE53935));
        flashButton.setEnabled(false);
        recordButton.setOnClickListener(v -> onRecordPressed());
        switchButton.setOnClickListener(v -> {
            if (recording) return;
            flashOn = false;
            flashButton.setText("⚡");
            camera.switchCamera();
        });
        flashButton.setOnClickListener(v -> {
            if (!camera.hasFlash()) return;
            flashOn = !flashOn;
            camera.setFlashlight(flashOn);
            flashButton.setText(flashOn ? "⚡ ON" : "⚡");
        });
        findViewById(R.id.settings).setOnClickListener(v -> showSettings());

        zoomSlider.setMax(100);
        zoomSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                float zoom = 1f + (maxZoom - 1f) * progress / 100f;
                updateZoomLabel(zoom);
                if (fromUser) camera.setZoom(zoom);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });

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
                        int progress = maxZoom <= 1f ? 0 :
                                Math.round((zoom - 1f) * 100f / (maxZoom - 1f));
                        zoomSlider.setProgress(Math.max(0, Math.min(100, progress)));
                        updateZoomLabel(zoom);
                        return true;
                    }
                });
        preview.setSurfaceTextureListener(this);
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

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openPreviewIfReady();
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
        }
    }

    private GradientDrawable roundButton(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color);
        drawable.setStroke(4, 0xFFFFFFFF);
        return drawable;
    }

    private void updateZoomLabel(float zoom) {
        zoomLabel.setText(String.format(Locale.US, "%.1f×", zoom));
    }

    private void openPreviewIfReady() {
        if (preview != null && preview.isAvailable() &&
                checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            camera.open(preview);
        }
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
                Toast.makeText(this, "Allow camera access to use CFV.", Toast.LENGTH_LONG).show();
            }
        } else if (code == REQUEST_AUDIO && audioPermissionPending) {
            audioPermissionPending = false;
            if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) {
                config.audioEnabled = false;
                Toast.makeText(this, "Microphone denied. Recording without audio.", Toast.LENGTH_LONG).show();
                camera.applyConfig(config);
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

        Spinner aspect = addSpinner(content, "Aspect ratio",
                new String[]{"9:16", "16:9", "4:3", "1:1"}, draft.aspectRatio);
        String[] resolutions = camera.getAvailableResolutions(draft.aspectRatio, draft.hevc);
        if (resolutions.length == 0) resolutions = new String[]{camera.getActiveResolutionLabel()};
        Spinner resolution = addSpinner(content, "Resolution", resolutions, draft.resolution);
        String[] rates = camera.getAvailableFrameRates();
        if (rates.length == 0) rates = new String[]{"30"};
        Spinner fps = addSpinner(content, "Frame rate", rates, String.valueOf(draft.frameRate));
        String[] codecs = camera.getAvailableCodecs(draft.aspectRatio, draft.resolution, draft.frameRate);
        Spinner codec = addSpinner(content, "Video codec", codecs,
                draft.hevc ? "H.265 / HEVC" : "H.264 / AVC");

        CheckBox audio = addCheck(content, "Record audio (AAC)", draft.audioEnabled);
        Spinner audioBitrate = addSpinner(content, "Audio bitrate",
                new String[]{"96 kbps", "128 kbps", "192 kbps", "256 kbps"},
                (draft.audioBitrate / 1000) + " kbps");
        Spinner audioSampleRate = addSpinner(content, "Audio sample rate",
                new String[]{"44100 Hz", "48000 Hz"}, draft.audioSampleRate + " Hz");

        CheckBox automatic = addCheck(content, "Automatic video bitrate", draft.automaticBitrate);
        TextView bitrateText = addLabel(content,
                "Manual video bitrate: " + (draft.videoBitrate / 1000000f) + " Mbps");
        SeekBar bitrate = new SeekBar(this);
        bitrate.setMax(80);
        bitrate.setProgress(Math.max(1, Math.min(80, draft.videoBitrate / 1000000)));
        content.addView(bitrate, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bitrate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int p, boolean user) {
                bitrateText.setText("Manual video bitrate: " + Math.max(1, p) + " Mbps");
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });

        CheckBox stabilization = addCheck(content,
                "Automatic stabilization (OIS/EIS)", draft.stabilization);
        stabilization.setVisibility(camera.hasStabilization() ? View.VISIBLE : View.GONE);
        CheckBox grid = addCheck(content, "Grid overlay", gridEnabled);
        int minExposure = camera.getExposureMin();
        int maxExposure = camera.getExposureMax();
        TextView exposureText = addLabel(content,
                "Exposure compensation: " + draft.exposureCompensation);
        SeekBar exposure = new SeekBar(this);
        exposure.setMax(Math.max(1, maxExposure - minExposure));
        exposure.setProgress(Math.max(0, Math.min(exposure.getMax(),
                draft.exposureCompensation - minExposure)));
        content.addView(exposure, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (!camera.hasExposureCompensation()) {
            exposureText.setVisibility(View.GONE);
            exposure.setVisibility(View.GONE);
        }
        exposure.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int p, boolean user) {
                exposureText.setText("Exposure compensation: " + (minExposure + p));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Video settings").setView(scroll)
                .setNegativeButton("Cancel", null).setPositiveButton("Apply", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    draft.aspectRatio = String.valueOf(aspect.getSelectedItem());
                    draft.resolution = String.valueOf(resolution.getSelectedItem());
                    draft.frameRate = Integer.parseInt(String.valueOf(fps.getSelectedItem()));
                    draft.hevc = String.valueOf(codec.getSelectedItem()).startsWith("H.265");
                    draft.audioEnabled = audio.isChecked();
                    draft.audioBitrate = parseKbps(String.valueOf(audioBitrate.getSelectedItem())) * 1000;
                    draft.audioSampleRate = String.valueOf(audioSampleRate.getSelectedItem()).startsWith("48000")
                            ? 48000 : 44100;
                    draft.automaticBitrate = automatic.isChecked();
                    draft.videoBitrate = Math.max(1, bitrate.getProgress()) * 1000000;
                    draft.stabilization = stabilization.isChecked();
                    draft.exposureCompensation = minExposure + exposure.getProgress();
                    gridEnabled = grid.isChecked();
                    gridOverlay.setVisibility(gridEnabled ? View.VISIBLE : View.GONE);
                    config = draft;
                    camera.applyConfig(config);
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private int parseKbps(String text) {
        try { return Integer.parseInt(text.split(" ")[0]); }
        catch (Exception ignored) { return 128; }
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
