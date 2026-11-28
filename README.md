# CFV — Compact Video Camera

CFV is a native, video-only Android camera. It starts directly in the camera preview and records MP4 video to Movies/CFV.

## Design

- Java and the Android SDK only; no AndroidX, AppCompat, Compose, external camera SDK, analytics, ads, or network permission.
- Camera2 preview and recording with MediaRecorder.
- Screenshot-inspired video-only interface with a portrait 9:16 preview frame, framing grid, lens selector, top controls, teal VIDEO label, and a dedicated record button.
- Logical multi-camera discovery with physical-camera output routing for exposed hidden lenses; falls back to the logical 1x stream when the HAL rejects a physical output session.
- Portrait 9:16 is the default. The app uses supported camera output sizes and rotation metadata rather than stretching frames.
- AVC is the default codec; HEVC is offered only when an encoder reports support for the selected size and frame rate.
- Resolution and frame-rate lists are filtered using camera output sizes, AE target ranges, and encoder capabilities.
- Audio uses AAC and requests microphone permission only when audio is enabled and recording starts.
- MediaStore pending entries are published only after a successful recorder stop and a non-empty output check.
- Release builds enable R8 and resource shrinking.

## Build

Requirements: JDK 17, Android SDK Platform 35, Android Build Tools 35.0.0, Gradle 8.7.

Run: gradle --no-daemon :app:assembleRelease

APK output: app/build/outputs/apk/release/app-release.apk

## Hardware notes

Available sizes, FPS, zoom, flash, OIS/EIS, exposure range, and HEVC depend on the camera HAL and hardware encoder. CFV does not advertise 1440p, 4K, 60 FPS, 120 FPS, HEVC, flash, or stabilization unless the corresponding capability is reported.

The camera HAL exposes a finite set of video output sizes. CFV selects the closest native size for the requested aspect/resolution and never stretches frames. Some devices may not offer an exact requested aspect ratio or all resolution/FPS combinations. Hidden physical lenses are available only when the logical camera exposes their IDs and supports physical output configurations.

The 1 MB APK goal is aspirational. CI measures the release artifact size rather than assuming a target size.

## Verification status

GitHub Actions verifies compilation, R8 processing, and APK packaging. Real camera preview, microphone capture, stabilization, front-camera orientation, and playback still require testing on physical devices; these behaviors cannot be validated by a hosted build runner.
