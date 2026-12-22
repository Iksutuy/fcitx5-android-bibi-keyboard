# Fcitx5-android × 青简

[English](README.md) | 简体中文

这是 [fcitx5-android](https://github.com/fcitx5-android/fcitx5-android) 的分支：在 Android 上把 [Fcitx5](https://github.com/fcitx/fcitx5) 输入法框架与 [青简](https://github.com/qingjian-team/qingjian) 本地引擎结合起来，提供本地智能中文输入。

**这份 README 属于 `fcitx5-qingjian` 分支（0.5.x 系列）。** `master` 分支保留旧的 v0.4.0 基线。0.4.x 与 0.5.x 两条线各有自己的 README 下载入口和 Release 说明；详见下方「分支与发布」。

## 项目简介

Fcitx5-android 将 Fcitx5 输入法框架及其引擎移植到 Android。本分支在此基础上增加：

- **青简本地引擎**：支持全拼与双拼；可选本地模型完成中文整句生成与基于前文的候选重排。输入内容和光标前文在设备本地处理，不上传。
- **BibiKeyboard 语音/AIDL 兼容**：处理 MIUI/Android 麦克风 AppOps 静音、SpeechRecognizer/AIDL 生命周期竞态与语音回退，同时保持正常键盘输入。
- **上游 Fcitx5-android 功能**：虚拟键盘、可展开候选视图、剪贴板管理、主题与动态取色、Emoji/符号选择器、插件系统、物理键盘悬浮候选面板，以及英文、中文（全拼/双拼/五笔/仓颉/注音/粤拼）、日文、韩文、越南文、泰文、僧伽罗文和 RIME 支持。

项目介绍参考：

- [Fcitx5](https://github.com/fcitx/fcitx5)：输入法框架及其引擎。
- [fcitx5-android](https://github.com/fcitx5-android/fcitx5-android)：本仓库所基于的 Android 移植版本。
- [青简 Qingjian](https://github.com/qingjian-team/qingjian)：本地智能输入法，主张「本地智能，精准成句」。青简核心以源码形式放在 `third_party/qingjian/`，再通过一个轻量 Fcitx addon/Bridge 接入 Android。

## 下载

当前 0.5.x 预发布（Latest 稳定版仍是 master 的 v0.4.0）：

- **[v0.5.8 — Fcitx5-BibiKeyboard-0.5.8-test-arm64-v8a.apk](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/download/v0.5.8/Fcitx5-BibiKeyboard-0.5.8-test-arm64-v8a.apk)**（arm64-v8a，测试签名）
- [发布页](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/tag/v0.5.8)

本分支只维护 GitHub Release 产物。请使用上方链接下载；本地自行构建的 Release 不保证与 CI 签名产物一致。

安装说明：

- 0.5.x 发布包使用测试签名。若已有安装包使用相同签名，可覆盖升级并保留应用数据；若系统拒绝升级，请先核对签名再考虑卸载。
- 安装后进入 **设置 → Fcitx → 青简**。模型列表会说明每个模型的用途、下载大小、限制和当前状态。
- 若空格键仍显示「拼音」，请在 **设置 → 输入法** 中启用并选择「青简」，或重新打开键盘。

## 青简模型

模型由应用按需从 [qingjian-team/qingjian-models](https://github.com/qingjian-team/qingjian-models) 下载，不随 APK 打包。

| 模型 | 用途 | 下载大小 | 输入限制与行为 |
|---|---|---:|---|
| 含章·通变（`hanzhang-tongbian`） | 生成并重排整句候选；适合较长句子，以及词库难以拼出的整句 | 42 MB | 至少需要 **6 个字母**（约 2 个音节）；`tian` 这类短输入不会调用生成。可用时会加入 `Generated` 候选。 |
| 知意·轻量（`zhiyi-feather`） | 读取光标前已上屏文字，重排本轮已有候选；省电档 | 43 MB | 候选窗口与前文范围随档位变化；可能保持原首选不变。 |
| 知意·均衡（`zhiyi-flash`） | 同样的前文重排能力；均衡档 | 175 MB | 窗口范围更大；可能保持原首选不变。 |
| 知意·高精（`zhiyi-pumpkin`） | 同样的前文重排能力；高精档 | 204 MB | 范围最大；隔离对照中推理更慢，请多等片刻再判断。 |

共同说明：

- 本地模型只在 **青简** 输入法的中文组句过程中运行，只处理本地候选，不上传输入或前文。
- 上下文默认保留 60 秒（0 表示当前会话内保留）。应用优先使用输入框提供的光标前文；取不到时回退到当前会话已上屏文字。敏感或密码输入框不提供前文。
- **`✦模型` 表示本轮有本地模型参与**（重排、选词或生成），**不保证首选一定改变，也不保证答案正确**。
- 例如：先上屏「这个苹果很」，再输入 `tian`，知意可以把「甜」前移到第一；先上屏「苹果真」，知意可能仍以「天」为首选但显示 `✦模型`，这是模型的排序结果，不是加载故障。含章·通变对 `tian` 这类短输入不会触发，因此没有模型标记。
- 设置页会说明每个模型的用途和测试方法，并显示当前选择是未安装、等待加载、已加载、本轮已参与还是加载失败。诊断日志使用脱敏事件（例如 `Qingjian model status:`），不会记录用户输入或前文。

## 分支与发布

| 分支 | 内容 | 发布线 |
|---|---|---|
| `fcitx5-qingjian` | 0.5.x 预发布：Fcitx5-android + 青简本地引擎与模型 | [v0.5.8](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/tag/v0.5.8) |
| `master` | v0.4.0 基线：Fcitx5-android + BibiKeyboard 语音/AIDL 修复；不含 0.5.x 青简集成 | [v0.4.0](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/tag/v0.4.0) |

GitHub 的 Releases 属于整个仓库，不能按分支过滤。本仓库通过分支持有的 README 链接、不同的 Release 说明和预发布标记区分两条发布线：`master` 为 v0.4.0 基线（Latest 稳定版），`fcitx5-qingjian` 的 0.5.x 以 pre-release 发布，当前为 v0.5.8。

## 构建与测试

当前 CI 环境使用 JDK 21、Android SDK/NDK 28.0.13004108、CMake 3.31.6 和 Rust 1.100.0；其余版本以仓库构建配置为准。

```bash
# 获取固定版本的青简数据（词库 + 语言模型）
./tools/fetch-qingjian-data.sh

# 构建 arm64-v8a Debug APK
./gradlew :app:assembleDebug -PbuildABI=arm64-v8a

# 运行青简 JVM 测试
ANDROID_HOME=/path/to/Android/Sdk ANDROID_SDK_ROOT=/path/to/Android/Sdk \
  ./gradlew :app:testDebugUnitTest --tests '*Qingjian*Test*'

# 运行 Rust bridge 测试
cargo test --manifest-path lib/qingjian/rust/Cargo.toml
```

签名 Release APK 由 GitHub Actions 的发布工作流从 `fcitx5-qingjian` 分支构建，请勿发布本地构建的未签名 Release。

## 来源与许可

- Fcitx5、fcitx5-android 及随包 Fcitx 库遵循各自上游许可（除非另有说明，为 GPL-3.0-or-later）。
- 青简引擎来自 [qingjian-team/qingjian](https://github.com/qingjian-team/qingjian)，源码以固定提交放在 `third_party/qingjian/`（提交见 [docs/qingjian/UPSTREAM.md](docs/qingjian/UPSTREAM.md)），许可为 GPL-3.0-or-later；只应用了已记录的小范围上游补丁。
- 青简模型单独下载：含章·通变为 GPL-3.0-or-later，知意为 Apache-2.0。详见 [qingjian-team/qingjian-models](https://github.com/qingjian-team/qingjian-models)。
- BibiKeyboard 的语音/AIDL 与剪贴板相关改动保留在本分支；参见 [UPSTREAM_SYNC.md](UPSTREAM_SYNC.md)、[FORK_KNOWLEDGE_BASE.md](FORK_KNOWLEDGE_BASE.md)、[docs/qingjian/README.md](docs/qingjian/README.md) 和 [docs/qingjian/LICENSES.md](docs/qingjian/LICENSES.md)。

## 相关链接

- [Fcitx5](https://github.com/fcitx/fcitx5)
- [fcitx5-android](https://github.com/fcitx5-android/fcitx5-android)
- [青简 Qingjian](https://github.com/qingjian-team/qingjian)
- [青简模型](https://github.com/qingjian-team/qingjian-models)
- [本分支的全部 Releases](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases)
- [青简接入说明](docs/qingjian/README.md)
