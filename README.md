# VlogCam

A camera app for travel vlogging, tuned for the **Pixel 9a** (works on most Android 10+ phones).
It aims for the best footage the hardware can give a third‑party app, in daylight and at night,
and lets you switch off Google's image processing.

<p>
  <img src="docs/camera.png" width="620" alt="Video, LARP, LARP recording and photo modes">
  <img src="docs/settings.png" width="200" alt="Settings">
</p>

*(Screenshots are rendered off-device. The gradient stands in for the live viewfinder.)*

## Features

**Every camera on the phone**
- Rear ultrawide (.5), main (1x) and 2x lens buttons, pinch to zoom, and a selfie camera.
  On Pixels the ultrawide and main sensors sit behind one "logical" camera, so switching is seamless (like the stock app).
- Any extra cameras the phone lists separately, including USB/UVC cameras, are found and added automatically.

**Video**
- 4K / 1080p / 720p at 24 / 30 / 60 fps.
- **10‑bit HLG HDR** video when the lens supports it.
- Bitrate: Standard (phone default), High (about 80 Mb/s at 4K30) or Max (150–200 Mb/s at 4K).
- Stabilisation: Off / Standard / **Active** (the strongest EIS mode, also applied to the viewfinder), plus an OIS on/off switch.
- Night button: turns on Android's low‑light boost for video.
- **LARP** button (next to the resolution readout): records the main camera at 4K60 and the ultrawide at 4K30 *at the same time*, as two files. See below.
- Pause and resume, a recording timer, a live mic level meter, and support for USB‑C and Bluetooth mics.
- If the phone can't combine everything you asked for (for example 4K60 + HDR + Active stabilisation),
  the app falls back step by step and tells you exactly what changed. It never fails silently.

**LARP mode (main + ultrawide together)**
- Tap **LARP** to turn it on (it goes red), then use the record button as usual. Tap it again to go back.
- The viewfinder shows the ultrawide with a rectangle around what the main camera is recording. Zooming
  (pinch or lens buttons) zooms the main camera's file and shrinks the rectangle; the ultrawide always records its full view.
- Saves `VLOG_…_MAIN.mp4` and `VLOG_…_ULTRAWIDE.mp4` in HEVC at up to 200 and 150 Mb/s, both with the same soundtrack so they line up in an editor.
  That's about 2.5 GB a minute; long takes are split into parts before 4 GB.
- LARP checks the real speed when you turn it on. If the phone can't run 4K60 + 4K30 together (some accept it, then run at 30) it steps down and says so, and after a take it tells you if either file fell short of its frame rate.
- SDR only, with no electronic stabilisation, pause or tap to focus. The rectangle is worked out from the lens specs, so very close subjects can sit slightly off.

**Photo**
- JPEG, **Ultra HDR** JPEG, or **RAW (DNG) + JPEG**.
- Maximum‑resolution capture, max JPEG quality.
- Night button: uses Google's Night extension for multi‑frame low‑light photos.

**Processing control** (Settings → Image processing)

| Preset  | Noise reduction | Sharpening | HDR+ photo merge |
|---------|-----------------|------------|------------------|
| Pixel   | Google default / high quality | Google default / high quality | On (when available) |
| Natural | Minimal | Off | Off |
| Off     | Off | Off | Off |

These are set directly on every Camera2 capture request, so the Pixel's ISP really does skip those stages.

**Handy bits**
- Volume keys are the shutter.
- Tap to focus and meter. Long‑press locks AE/AF.
- Exposure compensation slider.
- Rule‑of‑thirds grid, a horizon level that lights up when straight, and an optional mirrored selfie video.
- The UI is locked to portrait but icons rotate with the phone, and footage is saved in the orientation you hold the phone.
- Everything is saved to `DCIM/VlogCam`. Tap the thumbnail to open the last shot.

## Install

Download `app-release.apk` from the latest **Build APK** run under this repo's *Actions* tab
(or build it yourself, see below), copy it to the phone and open it. You'll need to allow installing from that source.

## Build

Requires JDK 17+ and the Android SDK (platform 36).

```bash
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. Release builds are signed with
the key at `VLOGCAM_KEYSTORE` if set, otherwise this machine's debug key. On GitHub, put the base64-encoded keystore in a
`KEYSTORE_BASE64` repository secret so every build installs over the last one. Never commit the keystore.

## Honest limits

Some things only Google's own camera app can do:
- **Video Boost / Night Sight video** and GCam's HDR+ video pipeline are cloud‑based or private to Google's camera, so no third‑party app can use them.
- Pixels may limit third‑party apps to 12 MP stills, even on the 48 MP main sensor. VlogCam asks for the
  largest size the phone offers.
- Exactly which combinations of 4K60, HDR and stabilisation the 9a allows depends on the hardware. The
  settings screen dims anything the current lens doesn't support.
- The same goes for LARP: Android only promises apps two lenses at once at lower resolutions, so whether 4K60 + 4K30 runs is up to the phone.

## Tech

Kotlin · Jetpack Compose with Material 3 (wallpaper colours on Android 12+) · CameraX 1.5 (Camera2 interop for processing control, CameraX Extensions for Night/HDR) · DataStore.

Code layout:
- `camera/CameraEngine.kt`: lens discovery, capability detection, binding with fallbacks, recording and capture.
- `camera/LarpCamera.kt`: main + ultrawide capture, straight on Camera2 because CameraX can't use two rear lenses at once.
- `camera/CropRenderer.kt`, `camera/DualRecorder.kt`: the main camera's zoom, and encoding and saving both files.
- `ui/CameraScreen.kt`: the viewfinder and controls.
- `ui/SettingsScreen.kt`: the settings page.
- `data/`: the settings model and its persistence.
