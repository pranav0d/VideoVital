# VideoVitals — Video Reaction Tracker

An Android app that plays a video while measuring the viewer's physiological and
emotional response with the [PresageTech SmartSpectra](https://physiology.presagetech.com/)
SDK. It records pulse rate, breathing rate, and facial expression once per second,
tags each reading with the video's playback time, and lets you review the full
timeline afterward — tapping any moment seeks the video back to it.

The viewer's camera feed is never shown on screen. The front camera runs only so
the SDK can read vitals from the face.

## How it works

The app uses the device's front camera to capture the viewer's face while a video
plays. The SmartSpectra SDK analyzes the camera frames and emits three kinds of
metric:

- **Pulse rate** (bpm) — derived from subtle color changes in the face.
- **Breathing rate** (bpm) — derived from chest/torso motion.
- **Expression** — the dominant facial expression (Happy, Sad, Fear, Angry,
  Surprise, Disgust, Contempt, Neutral) and its confidence.

A one-second sampler combines the latest value of each metric into a single
`MetricSample`, tagged with the current video position. Measurement starts the
moment you press **Start Measuring** and runs continuously — including before the
video begins — so a baseline is captured as well as the reaction during playback.

## Features

- Plays a video from any direct video URL (`.mp4` recommended; `.webm`/`.ogv`
  support varies by device).
- Live readout of pulse, breathing, and expression.
- Per-second timeline of all three metrics, each tied to the video timestamp.
- Tap any timeline row to seek the video to that moment.
- Camera preview is kept invisible so the viewer's face is never displayed.

## Requirements

- Android Studio (recent version) with Kotlin support.
- A physical Android device with a front-facing camera. The SDK needs a real
  camera; it does not work on the emulator.
- A SmartSpectra API key from PresageTech.
- Internet access on the device (for streaming the video and for the SDK).

## Setup

1. Clone or open the project in Android Studio.

2. Add your SmartSpectra API key. In `MainActivity.kt`, replace the placeholder in
   the companion object:

   ```kotlin
   const val API_KEY = "YOUR_SMARTSPECTRA_API_KEY"
   ```

3. Add the SmartSpectra SDK dependency in `app/build.gradle` (use the version
   provided by PresageTech for your account):

   ```gradle
   implementation 'com.presagetech:smartspectra:<version>'
   ```

4. Confirm the manifest permissions and application flags described below.

5. Build and run on a physical device.

## AndroidManifest configuration

Add the permissions and application flags. Camera is required by the SDK;
internet is required for streaming. Cleartext and hardware acceleration help video
playback on a wider range of devices and sources.

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.CAMERA" />

<application
    android:usesCleartextTraffic="true"
    android:hardwareAccelerated="true"
    ... >
```

## Usage

1. Launch the app. The status pill reads **Idle**.
2. (Optional) Paste a direct video URL into the input field and press **Load**.
   A default sample video is pre-filled.
3. Press **Start Measuring**. Grant the camera permission when prompted. The SDK
   begins capturing and, if a video is loaded, playback starts. The status pill
   moves to **Running** and the sample counter starts climbing.
4. Sit facing the front camera in good lighting and stay reasonably still while
   the video plays.
5. Press **Stop** (the same button) when finished.
6. Press **Show Timeline** to review every recorded second: time, pulse,
   breathing, and expression. Tap any row to jump the video to that moment.

## Choosing a video

`VideoView` plays **H.264 MP4** most reliably across devices. WebM (VP8/VP9)
works on many modern devices but not all, and Ogg/Theora (`.ogv`) is largely
unsupported. If the video area is black or the status pill shows a
`Video error: what=1 extra=-1010`, the format is the cause — switch to an MP4.

Note that Wikimedia Commons only hosts open formats (`.ogv`, `.webm`) and never
native MP4, so a small MP4 is easiest to source from a generic test-video host.

## Important limitations

- **The app measures the viewer, not the video.** Emotion and vitals come from
  the person's face in front of the camera, not from the content on screen.
- **Pulse and breathing need time to converge.** The SmartSpectra SDK typically
  needs roughly 20–30+ seconds of continuous, stable face capture before pulse and
  breathing rates appear. Early timeline rows will show `--` for these columns even
  when everything is working correctly. Use a video at least this long for
  meaningful cardio/breathing data. Expression updates much faster.
- **Capture quality matters.** Poor lighting, large distance from the camera, or
  movement will degrade or prevent readings. Watch the **Validation** pill for the
  SDK's assessment of capture validity.
- **Data is in-memory only.** Recorded samples are not persisted; they are cleared
  at the start of each new measurement session and lost when the app closes.

## Project structure

The app is a single `MainActivity.kt` that builds its entire UI programmatically
(no XML layouts). Key parts:

- **`MetricSample`** — data class holding one timestamped snapshot of all metrics.
- **`bindSdk()`** — observes the SDK's metric, status, validation, and error
  streams and updates the latest-value fields and live labels.
- **`sampler`** — a `Handler`-driven loop that records one `MetricSample` per
  second while measuring.
- **`buildUi()`** — constructs the status pills, video input, `VideoView`, metric
  cards, control buttons, and the results container.
- **`showResults()`** — renders the per-second timeline with tap-to-seek.

## Credits

Vitals and expression measurement powered by the PresageTech SmartSpectra SDK.
Sample videos are sourced from public, openly licensed test content.

## Video
https://www.youtube.com/watch?v=NF8YN6BT-Zo
