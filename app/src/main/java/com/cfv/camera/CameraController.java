package com.cfv.camera;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.OutputConfiguration;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

final class CameraController {
    interface Listener {
        void onCameraReady(float maxZoom, boolean hasFlash);
        void onRecordingStarted();
        void onRecordingStopped(Uri uri);
        void onError(String message);
    }

    static final class Config {
        String aspectRatio = "9:16";
        String resolution = "1080p";
        int frameRate = 30;
        boolean hevc;
        boolean audioEnabled = true;
        int audioBitrate = 128000;
        int audioSampleRate = 48000;
        boolean automaticBitrate = true;
        int videoBitrate = 12000000;
        boolean stabilization = false;
        int exposureCompensation;
        Config copy() {
            Config c = new Config();
            c.aspectRatio = aspectRatio;
            c.resolution = resolution;
            c.frameRate = frameRate;
            c.hevc = hevc;
            c.audioEnabled = audioEnabled;
            c.audioBitrate = audioBitrate;
            c.audioSampleRate = audioSampleRate;
            c.automaticBitrate = automaticBitrate;
            c.videoBitrate = videoBitrate;
            c.stabilization = stabilization;
            c.exposureCompensation = exposureCompensation;
            return c;
        }
    }

    private static final class LensChoice {
        final String label;
        final String physicalId;
        LensChoice(String label, String physicalId) { this.label = label; this.physicalId = physicalId; }
    }

    private final ArrayList<LensChoice> lensChoices = new ArrayList<>();
    private String selectedPhysicalId;
    private String selectedLensLabel = "1x";

    private final Context context;
    private final CameraManager manager;
    private final Listener listener;
    private HandlerThread thread;
    private Handler handler;
    private TextureView textureView;
    private CameraDevice device;
    private CameraCaptureSession session;
    private CaptureRequest.Builder previewBuilder;
    private CaptureRequest.Builder recordBuilder;
    private CameraCharacteristics characteristics;
    private CameraCharacteristics streamCharacteristics;
    private String cameraId;
    private String defaultCameraId;
    private int desiredFacing = CameraCharacteristics.LENS_FACING_BACK;
    private Size videoSize;
    private Size previewSize;
    private Surface previewSurface;
    private MediaRecorder recorder;
    private ParcelFileDescriptor outputDescriptor;
    private Uri outputUri;
    private Config config = new Config();
    private boolean lifecycleActive;
    private boolean opening;
    private boolean recording;
    private boolean recorderStarted;
    private boolean flashAvailable;
    private boolean flashlightOn;
    private float maxZoom = 1f;
    private volatile float currentZoom = 1f;

    CameraController(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        startThread();
    }

    private void startThread() {
        if (thread != null) return;
        thread = new HandlerThread("CFV-Camera");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    private void post(Runnable runnable) {
        Handler h = handler;
        if (h != null) h.post(runnable);
    }

    void open(TextureView view) {
        textureView = view;
        lifecycleActive = true;
        startThread();
        post(this::openCameraInternal);
    }

    void close() {
        lifecycleActive = false;
        post(() -> closeCameraResources());
    }

    void release() {
        lifecycleActive = false;
        Handler h = handler;
        if (h != null) {
            h.post(() -> {
                closeCameraResources();
                if (thread != null) {
                    thread.quitSafely();
                    thread = null;
                    handler = null;
                }
            });
        }
    }

    void switchCamera() {
        post(() -> {
            if (recording) return;
            desiredFacing = desiredFacing == CameraCharacteristics.LENS_FACING_BACK
                    ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
            selectedPhysicalId = null;
            streamCharacteristics = null;
            selectedLensLabel = "1x";
            currentZoom = 1f;
            closeCameraResources();
            if (lifecycleActive) openCameraInternal();
        });
    }

    void applyConfig(Config newConfig) {
        Config copy = newConfig.copy();
        post(() -> {
            boolean streamChanged = !config.aspectRatio.equals(copy.aspectRatio)
                    || !config.resolution.equals(copy.resolution);
            config = copy;
            if (!lifecycleActive || recording) return;
            if (streamChanged) {
                closeCameraResources();
                openCameraInternal();
            } else {
                if (previewBuilder != null) applyControls(previewBuilder);
                updateRepeating();
            }
        });
    }

    Config getConfigCopy() { return config.copy(); }
    boolean hasFlash() { return flashAvailable; }
    float getZoom() { return currentZoom; }

    String getActiveResolutionLabel() {
        return videoSize == null ? config.resolution : resolutionLabelForSize(videoSize);
    }

    boolean hasStabilization() {
        if (characteristics == null) return false;
        int[] eis = characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
        int[] ois = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
        return contains(eis, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
                || contains(ois, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
    }

    boolean hasExposureCompensation() {
        if (characteristics == null) return false;
        Range<Integer> range = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
        return range != null && (range.getLower() != 0 || range.getUpper() != 0);
    }

    boolean hasOppositeCamera() {
        try {
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics c = manager.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing != desiredFacing) return true;
            }
        } catch (CameraAccessException ignored) { }
        return false;
    }

    String[] getAvailableLensLabels() {
        ArrayList<String> labels = new ArrayList<>();
        for (LensChoice choice : lensChoices) if (!labels.contains(choice.label)) labels.add(choice.label);
        if (maxZoom >= 2f && !labels.contains("2x")) labels.add("2x");
        if (!labels.contains("1x")) labels.add(0, "1x");
        return labels.toArray(new String[0]);
    }

    boolean supportsLens(String label) {
        if ("1x".equals(label)) return true;
        if ("2x".equals(label) && maxZoom >= 2f) return true;
        for (LensChoice choice : lensChoices) if (choice.label.equals(label)) return true;
        return false;
    }

    String getSelectedLensLabel() { return selectedLensLabel; }

    void selectLens(String label) {
        post(() -> {
            if (recording || !lifecycleActive || !supportsLens(label)) return;
            LensChoice choice = null;
            for (LensChoice item : lensChoices) if (item.label.equals(label)) { choice = item; break; }
            if (choice == null && "2x".equals(label)) {
                selectedPhysicalId = null;
                streamCharacteristics = characteristics;
                selectedLensLabel = "2x";
                currentZoom = Math.min(maxZoom, 2f);
                try {
                    configureStreamSizes();
                    if (session != null) {
                        try { session.stopRepeating(); } catch (Exception ignored) { }
                        session.close();
                        session = null;
                    }
                    createPreviewSession();
                } catch (Exception e) {
                    reportError("Could not switch to 2x: " + safeMessage(e));
                }
                return;
            }
            String physicalId = choice == null ? null : choice.physicalId;
            try {
                if (physicalId == null && "1x".equals(label)) {
                    selectedPhysicalId = null;
                    streamCharacteristics = characteristics;
                    selectedLensLabel = "1x";
                    currentZoom = 1f;
                } else if (physicalId != null && Build.VERSION.SDK_INT >= 28) {
                    selectedPhysicalId = physicalId;
                    streamCharacteristics = manager.getCameraCharacteristics(physicalId);
                    selectedLensLabel = label;
                    currentZoom = 1f;
                } else {
                    return;
                }
                configureStreamSizes();
                if (session != null) {
                    try { session.stopRepeating(); } catch (Exception ignored) { }
                    session.close();
                    session = null;
                }
                createPreviewSession();
            } catch (Exception e) {
                selectedPhysicalId = null;
                streamCharacteristics = characteristics;
                selectedLensLabel = "1x";
                try { configureStreamSizes(); } catch (Exception ignored) { }
                createPreviewSession();
                reportError("Could not switch to " + label + " lens: " + safeMessage(e));
            }
        });
    }

    private void discoverPhysicalLenses() {
        lensChoices.clear();
        lensChoices.add(new LensChoice("1x", null));
        selectedPhysicalId = null;
        selectedLensLabel = "1x";
        currentZoom = 1f;
        if (Build.VERSION.SDK_INT < 28 || characteristics == null) return;
        try {
            float[] main = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            if (main == null || main.length == 0 || main[0] <= 0f) return;
            for (String physicalId : characteristics.getPhysicalCameraIds()) {
                try {
                    CameraCharacteristics physical = manager.getCameraCharacteristics(physicalId);
                    Integer facing = physical.get(CameraCharacteristics.LENS_FACING);
                    if (facing != null && facing != desiredFacing) continue;
                    float[] focal = physical.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                    if (focal == null || focal.length == 0 || focal[0] <= 0f) continue;
                    float ratio = focal[0] / main[0];
                    String label = ratio <= 0.78f ? "0.5x" : (ratio >= 1.35f ? "2x" : null);
                    if (label == null) continue;
                    boolean duplicate = false;
                    for (LensChoice existing : lensChoices) if (existing.label.equals(label)) duplicate = true;
                    if (!duplicate) lensChoices.add(new LensChoice(label, physicalId));
                } catch (CameraAccessException | IllegalArgumentException ignored) { }
            }
        } catch (RuntimeException ignored) { }
    }

    int getExposureMin() {
        if (characteristics == null) return -6;
        Range<Integer> range = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
        return range == null ? 0 : range.getLower();
    }

    int getExposureMax() {
        if (characteristics == null) return 6;
        Range<Integer> range = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
        return range == null ? 0 : range.getUpper();
    }

    void configureTransform(int width, int height) {
        if (textureView == null || previewSize == null || width <= 0 || height <= 0) return;
        int rotation = videoOrientationHint();
        float bufferWidth = previewSize.getWidth();
        float bufferHeight = previewSize.getHeight();
        float centerX = bufferWidth / 2f;
        float centerY = bufferHeight / 2f;
        Matrix matrix = new Matrix();
        matrix.setRotate(rotation, centerX, centerY);
        RectF rotatedBounds = new RectF(0f, 0f, bufferWidth, bufferHeight);
        matrix.mapRect(rotatedBounds);
        float scale = Math.max(width / rotatedBounds.width(), height / rotatedBounds.height());
        matrix.postScale(scale, scale, centerX, centerY);
        matrix.postTranslate(width / 2f - centerX, height / 2f - centerY);
        CameraCharacteristics active = streamCharacteristics != null ? streamCharacteristics : characteristics;
        Integer facing = active == null ? null : active.get(CameraCharacteristics.LENS_FACING);
        if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
            matrix.postScale(-1f, 1f, width / 2f, height / 2f);
        }
        textureView.setTransform(matrix);
    }

    private void openCameraInternal() {
        if (!lifecycleActive || opening || device != null || textureView == null || !textureView.isAvailable()) return;
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            reportError("Camera permission is required.");
            return;
        }
        try {
            cameraId = defaultCameraId = findCameraId(desiredFacing);
            if (cameraId == null) {
                reportError("No usable camera was found.");
                return;
            }
            characteristics = manager.getCameraCharacteristics(cameraId);
            streamCharacteristics = characteristics;
            discoverPhysicalLenses();
            flashAvailable = Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
            maxZoom = 1f;
            Float reportedZoom = characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            if (reportedZoom != null) maxZoom = Math.max(1f, reportedZoom);
            currentZoom = Math.min(currentZoom, maxZoom);
            configureStreamSizes();
            SurfaceTexture texture = textureView.getSurfaceTexture();
            if (texture == null) return;
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            configureTransform(textureView.getWidth(), textureView.getHeight());

            opening = true;
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    opening = false;
                    if (!lifecycleActive) {
                        camera.close();
                        return;
                    }
                    device = camera;
                    createPreviewSession();
                }
                @Override public void onDisconnected(CameraDevice camera) {
                    opening = false;
                    if (recording) finishRecording(false);
                    camera.close();
                    if (device == camera) device = null;
                    reportError("Camera disconnected.");
                }
                @Override public void onError(CameraDevice camera, int error) {
                    opening = false;
                    if (recording) finishRecording(false);
                    camera.close();
                    if (device == camera) device = null;
                    reportError("Camera failed to open (error " + error + ").");
                }
            }, handler);
        } catch (CameraAccessException | SecurityException | IllegalStateException e) {
            opening = false;
            reportError("Camera initialization failed: " + safeMessage(e));
        }
    }

    private String findCameraId(int facing) throws CameraAccessException {
        String fallback = null;
        String logicalFallback = null;
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics candidate = manager.getCameraCharacteristics(id);
            Integer actual = candidate.get(CameraCharacteristics.LENS_FACING);
            if (actual == null || actual != facing) continue;
            if (fallback == null) fallback = id;
            if (Build.VERSION.SDK_INT >= 28) {
                int[] capabilities = candidate.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
                if (contains(capabilities,
                        CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)) {
                    logicalFallback = id;
                    break;
                }
            }
        }
        if (logicalFallback != null) return logicalFallback;
        if (fallback != null) return fallback;
        String[] ids = manager.getCameraIdList();
        if (ids.length > 0) {
            CameraCharacteristics first = manager.getCameraCharacteristics(ids[0]);
            Integer actual = first.get(CameraCharacteristics.LENS_FACING);
            if (actual != null) desiredFacing = actual;
            return ids[0];
        }
        return null;
    }

    private Size chooseVideoSize(Size[] sizes, String aspect, String resolution) {
        if (sizes == null || sizes.length == 0) return null;
        float wantedRatio = streamAspect(aspect);
        int wantedShortEdge = targetHeight(resolution);
        Size bestMatch = null;
        Size bestFallback = null;
        double bestMatchError = Double.MAX_VALUE;
        double bestFallbackScore = Double.MAX_VALUE;
        for (Size size : sizes) {
            int width = size.getWidth();
            int height = size.getHeight();
            if (width <= 0 || height <= 0) continue;
            int shortEdge = Math.min(width, height);
            int longEdge = Math.max(width, height);
            float ratio = (float) longEdge / (float) shortEdge;
            double ratioError = Math.abs(ratio - wantedRatio);
            double resolutionError = Math.abs(shortEdge - wantedShortEdge);
            double fallbackScore = ratioError * 100000.0 + resolutionError;
            if (fallbackScore < bestFallbackScore) {
                bestFallbackScore = fallbackScore;
                bestFallback = size;
            }
            if (ratioError <= wantedRatio * 0.03f && resolutionError < bestMatchError) {
                bestMatchError = resolutionError;
                bestMatch = size;
            }
        }
        return bestMatch != null ? bestMatch : bestFallback;
    }

    private Size choosePreviewSize(Size[] sizes, Size target) {
        if (sizes == null || target == null) return null;
        float ratio = (float) target.getWidth() / target.getHeight();
        Size best = null;
        double bestScore = Double.MAX_VALUE;
        for (Size size : sizes) {
            double score = Math.abs((float) size.getWidth() / size.getHeight() - ratio) * 100000.0
                    + Math.abs(size.getHeight() - target.getHeight());
            if (score < bestScore) {
                best = size;
                bestScore = score;
            }
        }
        return best;
    }

    private float streamAspect(String aspect) {
        if ("4:3".equals(aspect)) return 4f / 3f;
        if ("1:1".equals(aspect)) return 1f;
        return 16f / 9f;
    }

    private int targetHeight(String resolution) {
        if ("480p".equals(resolution)) return 480;
        if ("720p".equals(resolution)) return 720;
        if ("1440p".equals(resolution)) return 1440;
        if ("4K".equals(resolution)) return 2160;
        return 1080;
    }

    private int videoOrientationHint() {
        int sensorOrientation = 90;
        CameraCharacteristics active = streamCharacteristics != null ? streamCharacteristics : characteristics;
        if (active != null) {
            Integer value = active.get(CameraCharacteristics.SENSOR_ORIENTATION);
            if (value != null) sensorOrientation = value;
        }
        int displayDegrees = 0;
        try {
            android.view.WindowManager wm = (android.view.WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                int rotation = wm.getDefaultDisplay().getRotation();
                if (rotation == Surface.ROTATION_90) displayDegrees = 90;
                else if (rotation == Surface.ROTATION_180) displayDegrees = 180;
                else if (rotation == Surface.ROTATION_270) displayDegrees = 270;
            }
        } catch (Exception ignored) { }
        Integer facing = active == null ? null : active.get(CameraCharacteristics.LENS_FACING);
        if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
            return (sensorOrientation + displayDegrees) % 360;
        }
        return (sensorOrientation - displayDegrees + 360) % 360;
    }

    private void configureStreamSizes() throws CameraAccessException {
        CameraCharacteristics active = streamCharacteristics != null
                ? streamCharacteristics : characteristics;
        if (active == null) throw new IllegalStateException("Camera characteristics are unavailable.");
        android.hardware.camera2.params.StreamConfigurationMap map =
                active.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) throw new IllegalStateException("Camera output configuration is unavailable.");
        Size[] outputs = map.getOutputSizes(MediaRecorder.class);
        if (outputs == null || outputs.length == 0) {
            throw new IllegalStateException("This camera has no video recording output.");
        }
        videoSize = chooseVideoSize(outputs, config.aspectRatio, config.resolution);
        if (videoSize == null) throw new IllegalStateException("No supported video size was found.");
        config.resolution = resolutionLabelForSize(videoSize);
        previewSize = choosePreviewSize(
                map.getOutputSizes(android.graphics.SurfaceTexture.class), videoSize);
        if (previewSize == null) previewSize = videoSize;
        if (textureView != null && textureView.getSurfaceTexture() != null) {
            textureView.getSurfaceTexture().setDefaultBufferSize(
                    previewSize.getWidth(), previewSize.getHeight());
        }
        if (textureView != null) configureTransform(textureView.getWidth(), textureView.getHeight());
    }

    private void createConfiguredCaptureSession(List<Surface> surfaces,
            CameraCaptureSession.StateCallback callback, Handler callbackHandler)
            throws CameraAccessException {
        if (Build.VERSION.SDK_INT >= 28 && selectedPhysicalId != null) {
            ArrayList<OutputConfiguration> outputs = new ArrayList<>();
            for (Surface surface : surfaces) {
                OutputConfiguration output = new OutputConfiguration(surface);
                output.setPhysicalCameraId(selectedPhysicalId);
                outputs.add(output);
            }
            device.createCaptureSessionByOutputConfigurations(outputs, callback, callbackHandler);
        } else {
            device.createCaptureSession(surfaces, callback, callbackHandler);
        }
    }

    private boolean fallbackToLogicalCamera() {
        if (selectedPhysicalId == null || characteristics == null) return false;
        selectedPhysicalId = null;
        selectedLensLabel = "1x";
        streamCharacteristics = characteristics;
        currentZoom = 1f;
        try {
            configureStreamSizes();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void createPreviewSession() {
        if (device == null || textureView == null || !textureView.isAvailable()) return;
        try {
            if (previewSurface != null) previewSurface.release();
            previewSurface = new Surface(textureView.getSurfaceTexture());
            previewBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewBuilder.addTarget(previewSurface);
            applyControls(previewBuilder);
            createConfiguredCaptureSession(Collections.singletonList(previewSurface),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession configured) {
                            if (device == null || !lifecycleActive) {
                                configured.close();
                                return;
                            }
                            session = configured;
                            try {
                                session.setRepeatingRequest(previewBuilder.build(), null, handler);
                                configureTransform(textureView.getWidth(), textureView.getHeight());
                                Listener l = listener;
                                if (l != null) l.onCameraReady(maxZoom, flashAvailable);
                            } catch (CameraAccessException e) {
                                reportError("Could not start preview: " + safeMessage(e));
                            }
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession failed) {
                            failed.close();
                            if (fallbackToLogicalCamera()) {
                                createPreviewSession();
                                return;
                            }
                            reportError("Camera preview session could not be configured.");
                        }
                    }, handler);
        } catch (CameraAccessException | IllegalStateException e) {
            reportError("Preview setup failed: " + safeMessage(e));
        }
    }

    void startRecording() { post(this::startRecordingInternal); }

    private void startRecordingInternal() {
        if (recording || device == null || videoSize == null || !lifecycleActive) {
            reportError("Camera is not ready to record.");
            return;
        }
        if (config.audioEnabled &&
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            reportError("Microphone permission is required for audio recording.");
            return;
        }
        try {
            prepareRecorder();
            if (session != null) {
                try { session.stopRepeating(); } catch (Exception ignored) { }
                session.close();
                session = null;
            }
            if (previewSurface != null) previewSurface.release();
            previewSurface = new Surface(textureView.getSurfaceTexture());
            Surface recorderSurface = recorder.getSurface();
            recordBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            recordBuilder.addTarget(previewSurface);
            recordBuilder.addTarget(recorderSurface);
            applyControls(recordBuilder);
            Range<Integer> range = selectFpsRange(config.frameRate);
            if (range != null) recordBuilder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range);
            createConfiguredCaptureSession(Arrays.asList(previewSurface, recorderSurface),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession configured) {
                            if (device == null || !lifecycleActive) {
                                configured.close();
                                finishRecording(false);
                                return;
                            }
                            session = configured;
                            try {
                                session.setRepeatingRequest(recordBuilder.build(), null, handler);
                                recorder.start();
                                recorderStarted = true;
                                recording = true;
                                Listener l = listener;
                                if (l != null) l.onRecordingStarted();
                            } catch (Exception e) {
                                reportError("Recording could not start: " + safeMessage(e));
                                finishRecording(true);
                            }
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession failed) {
                            failed.close();
                            if (fallbackToLogicalCamera()) {
                                reportError("This physical lens cannot record the selected format. Switched back to 1x; tap record again.");
                            } else {
                                reportError("Recording session configuration failed.");
                            }
                            finishRecording(true);
                        }
                    }, handler);
        } catch (Exception e) {
            cleanupRecorderAndPendingFile(false);
            reportError("Recorder setup failed: " + safeMessage(e));
            createPreviewSession();
        }
    }

    private void prepareRecorder() throws IOException {
        String filename = "CFV_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/CFV");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        outputUri = context.getContentResolver().insert(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
        if (outputUri == null) throw new IOException("Could not create a Movies/CFV media entry.");
        outputDescriptor = context.getContentResolver().openFileDescriptor(outputUri, "w");
        if (outputDescriptor == null) throw new IOException("Could not open the output video file.");
        recorder = new MediaRecorder();
        if (config.audioEnabled) recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
        recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        if (config.audioEnabled) {
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioChannels(1);
            recorder.setAudioSamplingRate(config.audioSampleRate);
            recorder.setAudioEncodingBitRate(config.audioBitrate);
        }
        recorder.setVideoEncoder(config.hevc ? MediaRecorder.VideoEncoder.HEVC : MediaRecorder.VideoEncoder.H264);
        recorder.setVideoSize(videoSize.getWidth(), videoSize.getHeight());
        recorder.setVideoFrameRate(config.frameRate);
        int bitrate = config.automaticBitrate ? automaticVideoBitrate() : config.videoBitrate;
        recorder.setVideoEncodingBitRate(Math.max(1000000, bitrate));
        recorder.setOrientationHint(videoOrientationHint());
        recorder.setOutputFile(outputDescriptor.getFileDescriptor());
        recorder.prepare();
    }

    private int automaticVideoBitrate() {
        double pixels = (double) videoSize.getWidth() * videoSize.getHeight();
        double factor = config.hevc ? 0.065 : 0.105;
        return (int) Math.min(80000000L,
                Math.max(1500000L, pixels * config.frameRate * factor));
    }

    void stopRecording() { post(() -> finishRecording(true)); }

    private void finishRecording(boolean restorePreview) {
        if (recorder == null && outputUri == null) return;
        boolean success = false;
        if (session != null) {
            try { session.stopRepeating(); } catch (Exception ignored) { }
        }
        if (recorder != null && recorderStarted) {
            try {
                recorder.stop();
                success = true;
            } catch (RuntimeException ignored) {
                success = false;
            }
        }
        recording = false;
        recorderStarted = false;
        cleanupRecorderOnly();
        Uri completed = null;
        if (success && outputUri != null && fileHasContent(outputUri)) {
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                context.getContentResolver().update(outputUri, values, null, null);
                completed = outputUri;
            } catch (Exception ignored) {
                deletePendingFile();
            }
        } else {
            deletePendingFile();
        }
        outputUri = null;
        if (session != null) {
            session.close();
            session = null;
        }
        recordBuilder = null;
        Listener l = listener;
        if (l != null) l.onRecordingStopped(completed);
        if (restorePreview && lifecycleActive && device != null) createPreviewSession();
    }

    private boolean fileHasContent(Uri uri) {
        try (android.database.Cursor cursor = context.getContentResolver().query(
                uri, new String[]{MediaStore.MediaColumns.SIZE}, null, null, null)) {
            return cursor != null && cursor.moveToFirst() && cursor.getLong(0) > 4096L;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void cleanupRecorderOnly() {
        if (recorder != null) {
            try { recorder.reset(); } catch (Exception ignored) { }
            try { recorder.release(); } catch (Exception ignored) { }
            recorder = null;
        }
        if (outputDescriptor != null) {
            try { outputDescriptor.close(); } catch (IOException ignored) { }
            outputDescriptor = null;
        }
    }

    private void cleanupRecorderAndPendingFile(boolean keepFile) {
        cleanupRecorderOnly();
        if (!keepFile) deletePendingFile();
        outputUri = null;
        recording = false;
        recorderStarted = false;
    }

    private void deletePendingFile() {
        if (outputUri != null) {
            try { context.getContentResolver().delete(outputUri, null, null); } catch (Exception ignored) { }
        }
        outputUri = null;
    }

    private void closeCameraResources() {
        if (recorder != null || outputUri != null) finishRecording(false);
        if (session != null) {
            try { session.stopRepeating(); } catch (Exception ignored) { }
            session.close();
            session = null;
        }
        if (previewSurface != null) {
            previewSurface.release();
            previewSurface = null;
        }
        if (device != null) {
            device.close();
            device = null;
        }
        opening = false;
        previewBuilder = null;
        recordBuilder = null;
        characteristics = null;
        streamCharacteristics = null;
        videoSize = null;
        previewSize = null;
        flashAvailable = false;
        flashlightOn = false;
    }

    void setFlashlight(boolean enabled) {
        post(() -> {
            flashlightOn = enabled && flashAvailable;
            CaptureRequest.Builder builder = recording ? recordBuilder : previewBuilder;
            if (builder != null) applyControls(builder);
            updateRepeating();
        });
    }

    void setZoom(float zoom) {
        currentZoom = Math.max(1f, Math.min(maxZoom, zoom));
        post(() -> {
            CaptureRequest.Builder builder = recording ? recordBuilder : previewBuilder;
            if (builder == null) return;
            applyZoom(builder);
            updateRepeating();
        });
    }

    private void applyZoom(CaptureRequest.Builder builder) {
        if (characteristics == null || selectedPhysicalId != null) return;
        Rect active = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (active == null) return;
        float ratio = Math.max(1f, Math.min(maxZoom, currentZoom));
        int width = Math.max(1, (int) (active.width() / ratio));
        int height = Math.max(1, (int) (active.height() / ratio));
        int left = active.left + (active.width() - width) / 2;
        int top = active.top + (active.height() - height) / 2;
        builder.set(CaptureRequest.SCALER_CROP_REGION, new Rect(left, top, left + width, top + height));
    }

    void focusAt(float x, float y, int viewWidth, int viewHeight) {
        post(() -> {
            CaptureRequest.Builder builder = recording ? recordBuilder : previewBuilder;
            if (builder == null || session == null || characteristics == null ||
                    viewWidth <= 0 || viewHeight <= 0) return;
            Rect active = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (active == null) return;
            int sx = active.left + Math.round((x / viewWidth) * active.width());
            int sy = active.top + Math.round((y / viewHeight) * active.height());
            int boxW = Math.max(100, active.width() / 12);
            int boxH = Math.max(100, active.height() / 12);
            int left = Math.max(active.left, Math.min(active.right - boxW, sx - boxW / 2));
            int top = Math.max(active.top, Math.min(active.bottom - boxH, sy - boxH / 2));
            MeteringRectangle area = new MeteringRectangle(
                    new Rect(left, top, left + boxW, top + boxH), MeteringRectangle.METERING_WEIGHT_MAX);
            try {
                Integer maxAf = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
                Integer maxAe = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE);
                if (maxAf != null && maxAf > 0) {
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, new MeteringRectangle[]{area});
                }
                if (maxAe != null && maxAe > 0) {
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, new MeteringRectangle[]{area});
                }
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
                session.capture(builder.build(), new CameraCaptureSession.CaptureCallback() {
                    @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest request,
                                                              TotalCaptureResult result) {
                        try {
                            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
                            builder.set(CaptureRequest.CONTROL_AF_MODE,
                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                            s.setRepeatingRequest(builder.build(), null, handler);
                        } catch (CameraAccessException ignored) { }
                    }
                }, handler);
            } catch (CameraAccessException | IllegalStateException ignored) { }
        });
    }

    private void applyControls(CaptureRequest.Builder builder) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
        Range<Integer> exposure = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
        if (exposure != null) {
            int value = Math.max(exposure.getLower(),
                    Math.min(exposure.getUpper(), config.exposureCompensation));
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, value);
        }
        if (flashAvailable) {
            builder.set(CaptureRequest.FLASH_MODE, flashlightOn
                    ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
        }
        if (config.stabilization) {
            int[] eis = characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
            if (contains(eis, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)) {
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON);
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF);
            } else {
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
                int[] ois = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        contains(ois, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                                ? CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                                : CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF);
            }
        } else {
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF);
        }
        applyZoom(builder);
    }

    private boolean contains(int[] values, int wanted) {
        if (values == null) return false;
        for (int value : values) if (value == wanted) return true;
        return false;
    }

    private void updateRepeating() {
        CaptureRequest.Builder builder = recording ? recordBuilder : previewBuilder;
        if (builder == null || session == null) return;
        try { session.setRepeatingRequest(builder.build(), null, handler); }
        catch (CameraAccessException | IllegalStateException e) {
            reportError("Could not update camera controls.");
        }
    }

    private Range<Integer> selectFpsRange(int fps) {
        if (characteristics == null) return null;
        Range<Integer>[] ranges = characteristics.get(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null) return null;
        Range<Integer> best = null;
        int bestWidth = Integer.MAX_VALUE;
        for (Range<Integer> range : ranges) {
            if (range.getLower() <= fps && range.getUpper() >= fps) {
                int width = range.getUpper() - range.getLower();
                if (width < bestWidth) {
                    best = range;
                    bestWidth = width;
                }
                if (width == 0) return range;
            }
        }
        return best;
    }

    String[] getAvailableFrameRates() {
        ArrayList<String> values = new ArrayList<>();
        if (videoSize != null) {
            String mime = config.hevc ? "video/hevc" : "video/avc";
            for (int fps : new int[]{24, 25, 30, 60}) {
                if (selectFpsRange(fps) != null && hasVideoEncoder(mime, videoSize, fps)) {
                    values.add(String.valueOf(fps));
                }
            }
        }
        if (values.isEmpty()) values.add("30");
        return values.toArray(new String[0]);
    }

    String[] getAvailableAspectRatios() { return new String[]{"9:16"}; }

    private boolean hasAspect(Size[] sizes, float wantedRatio) {
        if (sizes == null) return false;
        for (Size size : sizes) {
            float ratio = Math.max((float) size.getWidth() / size.getHeight(),
                    (float) size.getHeight() / size.getWidth());
            if (Math.abs(ratio - wantedRatio) <= wantedRatio * 0.03f) return true;
        }
        return false;
    }

    String[] getAvailableResolutions(String aspect, boolean hevc) {
        CameraCharacteristics active = streamCharacteristics != null ? streamCharacteristics : characteristics;
        if (active == null) return new String[]{config.resolution};
        android.hardware.camera2.params.StreamConfigurationMap map =
                active.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return new String[]{getActiveResolutionLabel()};
        Size[] outputs = map.getOutputSizes(MediaRecorder.class);
        ArrayList<String> values = new ArrayList<>();
        String mime = hevc ? "video/hevc" : "video/avc";
        for (String item : new String[]{"480p", "720p", "1080p", "1440p", "4K"}) {
            Size size = findExactVideoSize(outputs, aspect, item);
            if (size != null && hasVideoEncoder(mime, size, config.frameRate)) values.add(item);
        }
        if (values.isEmpty()) values.add(getActiveResolutionLabel());
        return values.toArray(new String[0]);
    }

    String[] getAvailableCodecs(String aspect, String resolution, int fps) {
        ArrayList<String> values = new ArrayList<>();
        Size size = findExactVideoSizeForSettings(aspect, resolution);
        if (size != null && hasVideoEncoder("video/avc", size, fps)) values.add("H.264 / AVC");
        if (size != null && hasVideoEncoder("video/hevc", size, fps)) values.add("H.265 / HEVC");
        if (values.isEmpty()) values.add("H.264 / AVC");
        return values.toArray(new String[0]);
    }

    private Size chooseVideoSizeForSettings(String aspect, String resolution) {
        CameraCharacteristics active = streamCharacteristics != null ? streamCharacteristics : characteristics;
        if (active == null) return null;
        android.hardware.camera2.params.StreamConfigurationMap map =
                active.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return null;
        return findExactVideoSize(map.getOutputSizes(MediaRecorder.class), aspect, resolution);
    }

    private Size findExactVideoSizeForSettings(String aspect, String resolution) {
        return chooseVideoSizeForSettings(aspect, resolution);
    }

    private Size findExactVideoSize(Size[] sizes, String aspect, String resolution) {
        if (sizes == null) return null;
        float wantedRatio = streamAspect(aspect);
        int wantedLongEdge = targetHeight(resolution);
        int tolerance = Math.max(32, Math.round(wantedLongEdge * 0.05f));
        Size best = null;
        int bestDifference = Integer.MAX_VALUE;
        for (Size size : sizes) {
            float ratio = Math.max((float) size.getWidth() / size.getHeight(),
                    (float) size.getHeight() / size.getWidth());
            if (Math.abs(ratio - wantedRatio) > wantedRatio * 0.03f) continue;
            int shortEdge = Math.min(size.getWidth(), size.getHeight());
            int difference = Math.abs(shortEdge - wantedLongEdge);
            if (difference <= tolerance && difference < bestDifference) {
                best = size;
                bestDifference = difference;
            }
        }
        return best;
    }

    private String resolutionLabelForSize(Size size) {
        int shortEdge = Math.min(size.getWidth(), size.getHeight());
        String bestLabel = "1080p";
        int bestDifference = Integer.MAX_VALUE;
        String[] labels = new String[]{"480p", "720p", "1080p", "1440p", "4K"};
        for (String label : labels) {
            int difference = Math.abs(shortEdge - targetHeight(label));
            if (difference < bestDifference) {
                bestDifference = difference;
                bestLabel = label;
            }
        }
        return bestLabel;
    }

    private boolean hasVideoEncoder(String mime, Size size, int fps) {
        if (size == null) return false;
        try {
            MediaCodecList codecs = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            MediaFormat format = MediaFormat.createVideoFormat(mime, size.getWidth(), size.getHeight());
            format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            String encoderName = codecs.findEncoderForFormat(format);
            if (encoderName == null) return false;
            for (MediaCodecInfo info : codecs.getCodecInfos()) {
                if (!info.isEncoder() || !info.getName().equals(encoderName)) continue;
                MediaCodecInfo.VideoCapabilities caps =
                        info.getCapabilitiesForType(mime).getVideoCapabilities();
                return caps.areSizeAndRateSupported(size.getWidth(), size.getHeight(), fps);
            }
        } catch (Exception ignored) { }
        return false;
    }

    private void reportError(String message) {
        Listener l = listener;
        if (l != null) l.onError(message);
    }

    private String safeMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.trim().isEmpty()
                ? e.getClass().getSimpleName() : message;
    }
}
