# Lossless MP4 Cut for Android

Lossless MP4 Cut, shown as `无损MP4剪切` in Chinese, is a small Android app for trimming MP4 videos without re-encoding. It removes one or more selected time ranges from a video and keeps the remaining parts in the original container/codec format.

- Application ID: `com.betterappsforyou.LosslessMp4Cut`
- Developer: `BetterToolsForYou`

## Features

- Select an MP4 file from Android storage.
- Preview the selected video in-app.
- Scrub the video progress bar and see the current timestamp and duration.
- Add multiple cut ranges. Each range describes the part to remove.
- Enter cut points with minute and second fields. Empty fields are treated as `0`, making repeated edits easier.
- Save the result as a new file under `Movies/LosslessMp4Cut`.
- Optionally replace the original video when Android grants write access.
- Preserve the source stream properties, including resolution, frame rate, codec, and track parameters.
- Follow the system language with English and Chinese UI resources.

Example: if `DCIM/1.mp4` is 40 seconds long and you add cut ranges `0-10` and `30-40`, the exported video keeps only `10-30`.

## App Guide

The `AppGuide` directory contains store-listing and README guide artwork based on the current app UI.

| Select Video | Set Cut Ranges |
| --- | --- |
| ![Select an MP4 video](AppGuide/01-select-video.png) | ![Set ranges to remove](AppGuide/02-set-cut-ranges.png) |

| Preview and Cut | Replace Original |
| --- | --- |
| ![Preview and start lossless cutting](AppGuide/03-preview-and-cut.png) | ![Replace the original video](AppGuide/04-replace-original.png) |

## How It Works

The app uses mp4parser to cut at the MP4 container/sample level. It does not decode or re-encode the video, so exports are fast and avoid quality loss.

For decodability, cut boundaries may be aligned to nearby video sync samples/keyframes. If a source video has sparse keyframes, the actual cut point can differ slightly from the exact second entered in the UI.

## Storage Notes

Android storage access is controlled by the system file picker. Public media locations such as `DCIM`, `Movies`, and `Download` are supported through Android's document/media APIs.

The app intentionally does not access other apps' `Android/data` directories because Android 11+ restricts those paths for third-party apps.

Replacing the original file depends on the selected provider granting write access. On supported media files, the app writes with truncate mode so the original file is truly overwritten instead of leaving stale bytes at the end.

## Build

Create a local `keystore.properties` file with the release signing values, then run:

```powershell
.\gradlew.bat bundleRelease assembleRelease
```

Release artifacts are generated under:

```text
app/build/outputs/apk/release/app-release.apk
app/build/outputs/bundle/release/app-release.aab
```
