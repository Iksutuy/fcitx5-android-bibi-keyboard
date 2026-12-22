# Fcitx5-android × Qingjian

[简体中文](README_ZH.md) | English

A fork of [fcitx5-android](https://github.com/fcitx5-android/fcitx5-android) that combines the [Fcitx5](https://github.com/fcitx/fcitx5) input method framework with the [Qingjian](https://github.com/qingjian-team/qingjian) local engine for intelligent Chinese input on Android.

**This README belongs to the `fcitx5-qingjian` branch (0.5.x series).** The `master` branch keeps the older v0.4.0 baseline. The 0.4.x and 0.5.x lines have separate README links and release entries; see [Branches and releases](#branches-and-releases).

## What this project is

Fcitx5-android brings the Fcitx5 framework and its input engines to Android. This fork adds:

- **Qingjian local engine**: full Pinyin and Shuangpin input with local neural models for Chinese sentence generation and context-aware candidate reranking. Text and surrounding context stay on the device.
- **BibiKeyboard voice/AIDL compatibility**: fixes for MIUI/Android microphone AppOps silencing, SpeechRecognizer/AIDL lifecycle races, and safe voice fallback while preserving normal keyboard input.
- **Upstream Fcitx5-android features**: virtual keyboard, expandable candidate view, clipboard management, themes and dynamic color, emoji/symbol pickers, plugin support, physical-keyboard floating candidates, and support for English, Chinese (Pinyin/Shuangpin/Wubi/Cangjie/Zhuyin/Jyutping), Japanese, Korean, Vietnamese, Thai, Sinhala, and RIME.

Project introduction references:

- [Fcitx5](https://github.com/fcitx/fcitx5) — the input method framework and its engines.
- [fcitx5-android](https://github.com/fcitx5-android/fcitx5-android) — the Android port this repository is based on.
- [Qingjian](https://github.com/qingjian-team/qingjian) — local intelligent input method; “本地智能，精准成句” (local intelligence, accurate sentence composition). The engine is vendored under `third_party/qingjian/` and integrated through a thin Fcitx addon/Bridge.

## Download

Current 0.5.x pre-release (Latest stable remains v0.4.0 on master):

- **[v0.5.8 — Fcitx5-BibiKeyboard-0.5.8-test-arm64-v8a.apk](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/download/v0.5.8/Fcitx5-BibiKeyboard-0.5.8-test-arm64-v8a.apk)** (arm64-v8a, test-signed)
- [Release page](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/tag/v0.5.8)

Only GitHub Releases are maintained for this fork. Use the asset linked above; local release builds can differ from the CI-signed artifact.

Installation notes:

- The 0.5.x releases are test-signed. Updating over an existing build with the same signing certificate preserves app data; if Android rejects the update, compare the certificate before uninstalling.
- After installing, open **Settings → Fcitx → Qingjian**. The model list explains each model’s purpose, download size, limits, and current status.
- If the space bar still says “拼音”, enable and select “青简” in **Settings → Input methods**, or reopen the keyboard.

## Qingjian models

Models are downloaded on demand from [qingjian-team/qingjian-models](https://github.com/qingjian-team/qingjian-models); weights are not bundled in the APK.

| Model | Purpose | Download | Input limits and behavior |
|---|---|---:|---|
| 含章·通变 (`hanzhang-tongbian`) | Generates and reranks whole-sentence candidates; useful for longer sentences and words the dictionary cannot compose | 42 MB | Needs at least **6 letters** (about 2 syllables); shorter input such as `tian` does not call generation. Adds `Generated` candidates when available. |
| 知意·轻量 (`zhiyi-feather`) | Reranks existing candidates using text already before the caret; saver tier | 43 MB | Candidate window and context range scale with the tier; may keep the same top candidate. |
| 知意·均衡 (`zhiyi-flash`) | Same context reranking; balanced tier | 175 MB | Same behavior with a larger tier window; may keep the same top candidate. |
| 知意·高精 (`zhiyi-pumpkin`) | Same context reranking; high-precision tier | 204 MB | Largest tier range; slower in isolated comparisons — wait longer before judging. |

Common behavior:

- Local models run only while composing Chinese in the **青简 (Qingjian)** input method. They work on local candidates and do not upload input or surrounding text.
- Context memory defaults to 60 seconds (0 keeps it for the current session). The app first uses the application-provided text before the caret; if unavailable, it falls back to text committed in the current session. Sensitive/password fields do not provide surrounding text.
- **`✦模型` means the local model participated in this round** (reranking, selection, or generation). It does **not** guarantee that the top candidate changes, and it is not a correctness guarantee.
- Example: after committing `这个苹果很`, typing `tian` can move `甜` to the first candidate with 知意. After `苹果真`, 知意 may still keep `天` first while showing `✦模型`; that is the model’s ranking result, not a load failure. For `含章·通变`, `tian` is below the minimum length and will not show a model marker.
- The settings page explains each model and its test steps. It also shows whether the selected model is missing, loading, loaded, participated in the current round, or failed. Logs use redacted events such as `Qingjian model status:` and never include user input or preceding text.

## Branches and releases

| Branch | Content | Release line |
|---|---|---|
| `fcitx5-qingjian` | 0.5.x pre-release: Fcitx5-android + Qingjian local engine and models | [v0.5.8](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/tag/v0.5.8) |
| `master` | v0.4.0 baseline: Fcitx5-android + BibiKeyboard voice/AIDL fixes; no 0.5.x Qingjian integration | [v0.4.0](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/tag/v0.4.0) |

GitHub Releases belong to the whole repository and cannot be filtered by branch. This project keeps the release lines distinguishable through branch-specific README links, release notes, and pre-release metadata: `master` documents the v0.4.0 baseline (Latest stable), while `fcitx5-qingjian` distributes 0.5.x as pre-releases, currently v0.5.8.

## Build and test

Requirements are recorded in the repository’s build setup. The current CI uses JDK 21, Android SDK/NDK 28.0.13004108, CMake 3.31.6, and Rust 1.100.0.

```bash
# Fetch pinned Qingjian data (dictionary + language model)
./tools/fetch-qingjian-data.sh

# Debug arm64-v8a APK
./gradlew :app:assembleDebug -PbuildABI=arm64-v8a

# JVM unit tests for Qingjian
ANDROID_HOME=/path/to/Android/Sdk ANDROID_SDK_ROOT=/path/to/Android/Sdk \
  ./gradlew :app:testDebugUnitTest --tests '*Qingjian*Test*'

# Rust bridge tests
cargo test --manifest-path lib/qingjian/rust/Cargo.toml
```

Signed release APKs are built by the GitHub Actions release workflow from the `fcitx5-qingjian` branch. Do not publish a locally built unsigned release.

## Attribution and licenses

- Fcitx5, fcitx5-android, and the bundled Fcitx libraries are distributed under their respective upstream licenses (GPL-3.0-or-later unless stated otherwise).
- The Qingjian engine is vendored from [qingjian-team/qingjian](https://github.com/qingjian-team/qingjian), pinned to the commit documented in [docs/qingjian/UPSTREAM.md](docs/qingjian/UPSTREAM.md), and is GPL-3.0-or-later. Only documented small upstream patches are applied.
- Qingjian models are downloaded separately: 含章·通变 is GPL-3.0-or-later; 知意 is Apache-2.0. See [qingjian-team/qingjian-models](https://github.com/qingjian-team/qingjian-models).
- The BibiKeyboard voice/AIDL and clipboard work remains part of this fork. See [UPSTREAM_SYNC.md](UPSTREAM_SYNC.md), [FORK_KNOWLEDGE_BASE.md](FORK_KNOWLEDGE_BASE.md), [docs/qingjian/README.md](docs/qingjian/README.md), and [docs/qingjian/LICENSES.md](docs/qingjian/LICENSES.md).

## Links

- [Fcitx5](https://github.com/fcitx/fcitx5)
- [fcitx5-android](https://github.com/fcitx5-android/fcitx5-android)
- [Qingjian](https://github.com/qingjian-team/qingjian)
- [Qingjian models](https://github.com/qingjian-team/qingjian-models)
- [All releases of this fork](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases)
- [Qingjian integration notes](docs/qingjian/README.md)
