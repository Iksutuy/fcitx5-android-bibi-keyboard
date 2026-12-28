# fcitx5-android

Android port of the [Fcitx5](https://github.com/fcitx/fcitx5) input method framework and engine.

[English](README.md) | [简体中文](README_ZH.md)

## BibiKeyboard fork

This fork builds on Fcitx5 for Android for daily input with BiBi Keyboard and Xiaomi HyperOS, adding:

- **Common phrases panel**: manage, search and fill common phrases from inside the keyboard, with groups and quick selection.
- **Local encrypted groups**: keep common phrases in on-device encrypted groups with fingerprint or custom-password unlock, an in-panel secure keyboard (opens on digits, with letters/symbols pages), automatic submit on a correct password, and an unlock-until-screen-off option; unlock behavior and auto-lock timing live on a dedicated settings page.
- **Monica password bridge**: connects the Monica password vault to the common phrases panel over AIDL. It requires the Monica fork and does not modify official Monica.
- **Voice input compatibility**: fallback and hardening for Android/MIUI background microphone restrictions and SpeechRecognizer/AIDL lifecycle races.
- **Pinyin and upstream sync**: offline pinyin typo correction, regional fuzzy presets and optional learning, while tracking upstream Fcitx5 for Android.
- **Handwriting input (optional plugin)**: draw one or multiple Chinese characters in the keyboard and pick from live candidates. The IME UI is built into the main app; ML Kit recognition and model downloads live in a separate optional plugin APK, so the main app adds no ML Kit dependency or network permission. Requires Google Play Services for model download; ML Kit is proprietary and the plugin is not part of F-Droid builds.

Common phrases and encrypted data stay on-device; `phrasedb` and unlock metadata are excluded from Android auto backup and device transfer. The Monica bridge adds no network permission.

## Download

Get the latest arm64-v8a test APK from [Releases](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases).

## Project status

### Supported languages

- English (with spell checking)
- Chinese
  - Pinyin, Shuangpin, Wubi, Cangjie and custom tables (built in via [fcitx5-chinese-addons](https://github.com/fcitx/fcitx5-chinese-addons))
  - Zhuyin/Bopomofo (via [Chewing plugin](./plugin/chewing))
  - Jyutping (via [Jyutping plugin](./plugin/jyutping/), powered by [libime-jyutping](https://github.com/fcitx/libime-jyutping))
- Vietnamese (via [UniKey plugin](./plugin/unikey), Telex, VNI and VIQR)
- Japanese (via [Anthy plugin](./plugin/anthy))
- Korean (via [Hangul plugin](./plugin/hangul))
- Sinhala (via [Sayura plugin](./plugin/sayura))
- Thai (via [Thai plugin](./plugin/thai))
- Rime (via [Rime plugin](./plugin/rime), custom schemas supported)

### Implemented features

- Virtual keyboard (layout customization pending)
- Expandable candidate view
- Clipboard management (plain text only)
- Themes (custom colors, background images and Android 12+ Monet dynamic color)
- Key press popups
- Long-press symbol picker
- Symbol and emoji pickers
- Plugin system for loading add-ons from other installed APKs
- Floating candidate panel with a physical keyboard
- Common phrases panel, local encrypted groups and the Monica AIDL password bridge
- Voice input compatibility and pinyin typo-correction enhancements
- Handwriting input via the optional ML Kit plugin (`plugin/handwriting-mlkit`)

### Planned features

- Customizable keyboard layouts
- More input methods via plugins

### Third-party notice

- `libs/monica-bridge-api` is a git submodule pinned to `Iksutuy/monica-bridge-api`, licensed under MIT; attribution and the full license text are in [NOTICE](NOTICE). This repository's `LICENSE` remains LGPL-2.1.

## Screenshots

|拼音, Material Light theme, key border enabled|自然码双拼, Pixel Dark theme, key border disabled|
|:-:|:-:|
|<img src="https://github.com/fcitx5-android/fcitx5-android/assets/13914967/bd429247-62d9-4c78-bab8-70ef3ce47588" width="360px">|<img src="https://github.com/fcitx5-android/fcitx5-android/assets/13914967/3ae969c1-7ed0-4f92-a5df-19dc8c90a8c3" width="360px">|

|Emoji picker, Pixel Light theme, key border enabled|Symbol picker, Material Dark theme, key border disabled|
|:-:|:-:|
|<img src="https://user-images.githubusercontent.com/13914967/202181845-6a5f6bb2-a877-468c-851a-fd7e66e64ed4.png" width="360px">|<img src="https://user-images.githubusercontent.com/13914967/202181861-dd253439-1d5e-4f5f-9535-934f28796a6b.png" width="360px">|

## Get involved

Trello kanban: https://trello.com/b/gftk6ZdV/kanban

Matrix Room: https://matrix.to/#/#fcitx5-android:mozilla.org

Discuss on Telegram: [@fcitx5_android_group](https://t.me/fcitx5_android_group) ([@fcitx5_android](https://t.me/fcitx5_android) originally)

## Build

### Dependencies

- Android SDK Platform & Build-Tools 36.
- Android NDK (Side by side) 28.0.13004108 & CMake 3.31.6, they can be installed using SDK Manager in Android Studio or `sdkmanager` command line.
- [KDE/extra-cmake-modules](https://github.com/KDE/extra-cmake-modules)
- GNU Gettext >= 0.20 (for `msgfmt` binary; or install `appstream` if you really have to use gettext <= 0.19.)

### How to set up development environment

<details>
<summary>Prerequisites for Windows</summary>

- Enable [Developer Mode](https://learn.microsoft.com/en-us/windows/apps/get-started/enable-your-device-for-development) so that symlinks can be created without administrator privilege.

- Enable symlink support for `git`:

    ```shell
    git config --global core.symlinks true
    ```

</details>

First, clone this repository and fetch all submodules:

```shell
git clone git@github.com:Iksutuy/fcitx5-android-bibi-keyboard.git
git submodule update --init --recursive
```

Install `extra-cmake-modules` and `gettext` with your system package manager:

```shell
# For Arch Linux (Arch has gettext in it's base meta package)
sudo pacman -S extra-cmake-modules

# For Debian/Ubuntu
sudo apt install extra-cmake-modules gettext

# For macOS
brew install extra-cmake-modules gettext

# For Windows, install MSYS2 and execute in its shell (UCRT64)
pacman -S mingw-w64-ucrt-x86_64-extra-cmake-modules mingw-w64-ucrt-x86_64-gettext
# then add C:\msys64\ucrt64\bin to PATH
```

Install Android SDK Platform, Android SDK Build-Tools, Android NDK and cmake via SDK Manager in Android Studio:

<details>
<summary>Detailed steps (screenshots)</summary>

**Note:** These screenshots are for references and the versions in them may be out of date.
The current recommended versions are recorded in [Versions.kt](build-logic/convention/src/main/kotlin/Versions.kt) file.

![Open SDK Manager](https://user-images.githubusercontent.com/13914967/202184493-3ee1546b-0a83-4cc9-9e41-d20b0904a0cf.png)

![Install SDK Platform](https://user-images.githubusercontent.com/13914967/202184534-340a9e7c-7c42-49bd-9cf5-1ec9dcafcf32.png)

![Install SDK Build-Tools](https://user-images.githubusercontent.com/13914967/202185945-0c7a9f39-1fcc-4018-9c81-b3d2bf1c2d3f.png)

![Install NDK](https://user-images.githubusercontent.com/13914967/202185601-0cf877ea-e148-4b88-bd2f-70533189b3d4.png)

![Install CMake](https://user-images.githubusercontent.com/13914967/202184655-3c1ab47c-432f-4bd7-a508-92096482de50.png)

</details>

### Trouble-shooting

- Android Studio indexing takes forever to complete and cosumes a lot of memory.

    Switch to "Project" view in the "Project" tool window (namely the file tree side bar), right click `lib/fcitx5/src/main/cpp/prebuilt` directory, then select "Mark Directory as > Excluded". You may also need to restart the IDE to interrupt ongoing indexing process.

- Gradle error: "No variants found for ':app'. Check build files to ensure at least one variant exists." or "[CXX1210] <whatever>/CMakeLists.txt debug|arm64-v8a : No compatible library found"

    Examine if there are environment variables set such as `_JAVA_OPTIONS` or `JAVA_TOOL_OPTIONS`. You might want to clear them (maybe in the startup script `studio.sh` of Android Studio), as some gradle plugin treats anything in stderr as errors and aborts.

## Nix

Appropriate Android SDK with NDK is available in the development shell.  The `gradlew` should work out-of-the-box, so you can install the app to your phone with `./gradlew installDebug` after applying the patch mentioned above. For development, you may want to install the unstable version of Android Studio, and point the project SDK path to `$ANDROID_SDK_ROOT` defined in the shell. Notice that Android Studio may generate wrong `local.properties` which sets the SDK location to `~/Android/SDK` (installed by SDK Manager). In such case, you need specify `sdk.dir` as the project SDK in that file manually, in case Android Studio sticks to the wrong global SDK.
