# fcitx5-android

[Fcitx5](https://github.com/fcitx/fcitx5) 输入法框架与引擎的 Android 移植版本。

[English](README.md) | 简体中文

## BibiKeyboard 分支

本分支在 Fcitx5 for Android 上游基础上维护，面向 BiBi Keyboard、小米澎湃OS 等日常输入场景，重点提供：

- **常用语面板**：在输入法键盘内管理、搜索和填充常用语，支持分组与快速选择。
- **本地加密分组**：常用语可保存在本机加密分组中，支持指纹、自定义密码、面板内安全键盘（默认数字页，可切换字母/符号页）、正确密码自动解锁，以及“解锁后直到熄屏”的自动锁定策略；可在独立设置页调整解锁方式和自动锁定时间。
- **Monica 密码桥**：通过 AIDL 将 Monica 密码库接入常用语面板，需配合 Monica fork 使用，不改变官方 Monica。
- **语音输入兼容**：针对 Android / MIUI 的后台麦克风限制与 SpeechRecognizer/AIDL 生命周期竞态提供回退和加固，改善 BiBi Keyboard 语音输入稳定性。
- **拼音与上游同步**：包含离线拼音错音纠错、区域模糊音预设、可选学习等增强，并持续同步官方 Fcitx5 for Android 上游。
- **手写输入（可选插件）**：可在键盘内直接书写单个或多个汉字并选择候选。手写界面内置于主应用；ML Kit 识别与模型下载由独立的手写插件 APK 提供，主应用不新增 ML Kit 依赖或网络权限。模型下载需要 Google Play 服务；ML Kit 为闭源组件，手写插件不包含在 F-Droid 构建中。

常用语与加密数据只保存在本机；`phrasedb` 及解锁元数据已从 Android 自动备份和设备迁移中排除。Monica 密码桥不新增网络权限。

## 下载

从 [Releases](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases) 下载最新的 arm64-v8a 测试 APK，或查看 [发布页](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases)。

## 项目状态

### 支持的语言

- 英语（支持拼写检查）
- 中文
  - 拼音、双拼、五笔、仓颉以及自定义码表（内置，由 [fcitx5-chinese-addons](https://github.com/fcitx/fcitx5-chinese-addons) 提供支持）
  - 注音/ㄅㄆㄇㄈ（Zhuyin/Bopomofo，通过 [Chewing 插件](./plugin/chewing)）
  - 粤拼（通过 [Jyutping 插件](./plugin/jyutping/)，由 [libime-jyutping](https://github.com/fcitx/libime-jyutping) 提供支持）
- 越南语（通过 [UniKey 插件](./plugin/unikey)，支持 Telex、VNI 和 VIQR）
- 日语（通过 [Anthy 插件](./plugin/anthy)）
- 韩语（通过 [Hangul 插件](./plugin/hangul)）
- 僧伽罗语（通过 [Sayura 插件](./plugin/sayura)）
- 泰语（通过 [Thai 插件](./plugin/thai)）
- 通用（通过 [RIME 插件](./plugin/rime)，支持导入自定义方案）

### 已实现的功能

- 虚拟键盘（布局暂不可自定义）
- 可展开的候选词视图
- 剪贴板管理（仅支持纯文本）
- 主题（自定义配色、背景图片，以及 Android 12 之后的动态取色，即 Monet 配色）
- 按键弹出预览
- 长按弹出键盘，方便输入符号
- 符号与 Emoji 选择器
- 插件系统，可从其他已安装的 APK 加载附加组件
- 使用物理键盘时显示悬浮候选词面板
- 常用语面板、本地加密分组与 Monica AIDL 密码桥
- 语音输入兼容与拼音纠错增强
- 通过可选 ML Kit 插件（`plugin/handwriting-mlkit`）提供手写输入

### 计划中的功能

- 可自定义的键盘布局
- 更多输入法（通过插件）

### 第三方声明

- `libs/monica-bridge-api` 是固定在 `Iksutuy/monica-bridge-api` 的 git submodule，采用 MIT License；归属与完整许可证文本见 [NOTICE](NOTICE)。本仓库的 `LICENSE` 为 LGPL-2.1。

## 截图

|拼音，Material Light 主题，启用按键边框|自然码双拼，Pixel Dark 主题，禁用按键边框|
|:-:|:-:|
|<img src="https://github.com/fcitx5-android/fcitx5-android/assets/13914967/bd429247-62d9-4c78-bab8-70ef3ce47588" width="360px">|<img src="https://github.com/fcitx5-android/fcitx5-android/assets/13914967/3ae969c1-7ed0-4f92-a5df-19dc8c90a8c3" width="360px">|

|Emoji 选择器，Pixel Light 主题，启用按键边框|符号选择器，Material Dark 主题，禁用按键边框|
|:-:|:-:|
|<img src="https://user-images.githubusercontent.com/13914967/202181845-6a5f6bb2-a877-468c-851a-fd7e66e64ed4.png" width="360px">|<img src="https://user-images.githubusercontent.com/13914967/202181861-dd253439-1d5e-4f5f-9535-934f28796a6b.png" width="360px">|

## 参与贡献

Trello 看板：https://trello.com/b/gftk6ZdV/kanban

Matrix 房间：https://matrix.to/#/#fcitx5-android:mozilla.org

在 Telegram 上讨论：[@fcitx5_android_group](https://t.me/fcitx5_android_group)（原为 [@fcitx5_android](https://t.me/fcitx5_android)）

## 构建

### 依赖

- Android SDK Platform 与 Build-Tools 36。
- Android NDK（Side by side）28.0.13004108 与 CMake 3.31.6，可通过 Android Studio 中的 SDK Manager 或 `sdkmanager` 命令行安装。
- [KDE/extra-cmake-modules](https://github.com/KDE/extra-cmake-modules)
- GNU Gettext >= 0.20（用于提供 `msgfmt` 可执行文件；如果确实只能使用 gettext <= 0.19，请安装 `appstream`。）

### 如何搭建开发环境

<details>
<summary>Windows 前置条件</summary>

- 启用[开发者模式](https://learn.microsoft.com/en-us/windows/apps/get-started/enable-your-device-for-development)，以便无需管理员权限即可创建符号链接。

- 为 `git` 启用符号链接支持：

    ```shell
    git config --global core.symlinks true
    ```

</details>

首先，克隆本仓库并拉取所有子模块：

```shell
git clone git@github.com:Iksutuy/fcitx5-android-bibi-keyboard.git
git submodule update --init --recursive
```

使用系统包管理器安装 `extra-cmake-modules` 和 `gettext`：

```shell
# Arch Linux（Arch 的 base 元包已包含 gettext）
sudo pacman -S extra-cmake-modules

# Debian/Ubuntu
sudo apt install extra-cmake-modules gettext

# macOS
brew install extra-cmake-modules gettext

# Windows：安装 MSYS2，并在其 UCRT64 shell 中执行
pacman -S mingw-w64-ucrt-x86_64-extra-cmake-modules mingw-w64-ucrt-x86_64-gettext
# 然后将 C:\msys64\ucrt64\bin 加入 PATH
```

在 Android Studio 的 SDK Manager 中安装 Android SDK Platform、Android SDK Build-Tools、Android NDK 和 cmake：

<details>
<summary>详细步骤（含截图）</summary>

**注意：** 这些截图仅供参考，其中的版本可能已经过时。
当前推荐的版本记录在 [Versions.kt](build-logic/convention/src/main/kotlin/Versions.kt) 文件中。

![打开 SDK Manager](https://user-images.githubusercontent.com/13914967/202184493-3ee1546b-0a83-4cc9-9e41-d20b0904a0cf.png)

![安装 SDK Platform](https://user-images.githubusercontent.com/13914967/202184534-340a9e7c-7c42-49bd-9cf5-1ec9dcafcf32.png)

![安装 SDK Build-Tools](https://user-images.githubusercontent.com/13914967/202185945-0c7a9f39-1fcc-4018-9c81-b3d2bf1c2d3f.png)

![安装 NDK](https://user-images.githubusercontent.com/13914967/202185601-0cf877ea-e148-4b88-bd2f-70533189b3d4.png)

![安装 CMake](https://user-images.githubusercontent.com/13914967/202184655-3c1ab47c-432f-4bd7-a508-92096482de50.png)

</details>

### 故障排查

- Android Studio 建立索引耗时极长，并占用大量内存。

    在“Project”工具窗口（即文件树侧边栏）中切换到“Project”视图，右键点击 `lib/fcitx5/src/main/cpp/prebuilt` 目录，然后选择“Mark Directory as > Excluded”。你可能还需要重启 IDE 来中断正在进行的索引过程。

- Gradle 报错："No variants found for ':app'. Check build files to ensure at least one variant exists." 或 "[CXX1210] <whatever>/CMakeLists.txt debug|arm64-v8a : No compatible library found"

    检查是否设置了 `_JAVA_OPTIONS` 或 `JAVA_TOOL_OPTIONS` 之类的环境变量。建议清除它们（可能位于 Android Studio 的启动脚本 `studio.sh` 中），因为某些 Gradle 插件会把 stderr 中的任何输出都当作错误并中止构建。

## Nix

开发 shell 中已提供合适的 Android SDK 及 NDK。`gradlew` 应当可以开箱即用，因此在应用上文提到的补丁后，你可以用 `./gradlew installDebug` 将应用安装到手机。开发时，你可能需要安装 Android Studio 的不稳定版本，并将项目 SDK 路径指向 shell 中定义的 `$ANDROID_SDK_ROOT`。注意，Android Studio 可能会生成错误的 `local.properties`，将 SDK 位置设置为 `~/Android/SDK`（由 SDK Manager 安装的位置）。这种情况下，你需要在该文件中手动将 `sdk.dir` 指定为项目 SDK，以免 Android Studio 一直沿用错误的全局 SDK。
