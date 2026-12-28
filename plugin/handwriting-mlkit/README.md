# Handwriting ML Kit provider plugin

Optional add-on APK for Fcitx5 for Android handwriting input (Option B).

## What it does

- Implements `IHandwritingRecognitionProvider` (AIDL v2) and hosts Google ML Kit Digital Ink Recognition (`zh-Hani-CN` first).
- Handles model state queries/downloads through Google Play Services and offline recognition after the model is downloaded.
- Keeps ML Kit, `INTERNET`, `ACCESS_NETWORK_STATE` and the merged WorkManager permissions **inside this plugin APK only**. The main keyboard app contains no ML Kit dependency and no network permission.

## Requirements

- Main app and plugin built with the same signing key (debug main pairs with `.debug` plugin; release with release).
- Google Play Services available on the device for model download. Recognition works offline after the model is downloaded.
- Android 6.0+ (minSdk 23), release builds are signed with the repository's formal release key.

## Install for testing

1. Build and install the main app (debug or release) and this plugin with matching signing keys:
   ```bash
   ./gradlew :app:assembleDebug
   ./gradlew :assembleDebugPlugins
   ```
2. Enable handwriting from the keyboard toolbar **More → Handwriting**.
3. On first use download the Chinese model (Wi-Fi-only is the default), then draw strokes in the handwriting window. Lift the pen and wait for the debounce, or tap Recognize to trigger immediately.

## Privacy / limits

- Ink points and candidates are exchanged only between the main app and this plugin over a signature-protected local Binder; no ink/candidate data is logged or uploaded.
- Passwords, visible passwords, numeric PIN fields and fields flagged sensitive by the app force the normal keyboard. Pure numeric OTP fields that are not marked sensitive by the app are a documented limitation.
- A model download cannot be cancelled at the Play Services level; closing the window stops waiting and discards the result.
- ML Kit model download requires network access; recognition after download is offline.

## Release asset

Starting with the follow-up release workflow, the signed plugin APK is published with the main app release as `Fcitx5-BibiKeyboard-Handwriting-Plugin-<version>.apk`. For the existing `v0.4.13` release, the `Handwriting Plugin Asset` workflow can attach the signed plugin asset to that tag; the main and plugin APKs must be signed with the same repository release key.

## Licensing / distribution

- ML Kit Digital Ink Recognition is proprietary and subject to Google ML Kit terms; AndroidX WorkManager is Apache-2.0. See the repository [NOTICE](../../NOTICE).
- The plugin APK is distributed separately from the main keyboard APK and is **not** part of F-Droid main-app builds.
- This repository's license remains as stated in the root `LICENSE`; third-party components remain under their own licenses.

## Verification status

- Cloud unit tests and Ubuntu release build passed in PR #52; the main APK was verified to have no network permission and no ML Kit native libraries.
- Device/GMS/model/performance acceptance is tracked in `docs/research/2026-12-28-handwriting-plugin-acceptance.md`; do not claim device verification before completing it.
