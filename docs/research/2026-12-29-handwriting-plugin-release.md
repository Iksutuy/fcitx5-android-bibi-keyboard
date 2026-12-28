# 手写插件发布资产说明

## 目标

主应用 `v0.4.13` 已发布，但原 `auto-release.yml` 只构建主 APK，插件 APK 未进入 Release。本变更补齐插件分发：

- `auto-release.yml`：同时构建 `:app:assembleRelease` 与 `:plugin:handwriting-mlkit:assembleRelease`，复制为 `Fcitx5-BibiKeyboard-Handwriting-Plugin-<version>.apk`，分别执行主 APK/插件 APK 权限门禁，随 Release 上传两个 APK。
- 新手动工作流 `handwriting-plugin-asset.yml`：输入已有 tag（默认 `v0.4.13`），从该 tag 构建、签名、校验插件 APK 并上传到该 Release；用于给已发布的 `v0.4.13` 补传资产，不移动 tag、不重发主 APK。
- 两个 APK 使用同一组仓库签名 secrets；缺少 `SIGN_KEY_BASE64` 时工作流拒绝发布。
- 插件仍为可选 GMS/ML Kit 分发物，不进入 F-Droid 主应用构建。

## 验证

- 本机仅验证 YAML 可解析；GitHub Actions 的签名构建/上传需合并后在云端执行。
- 触发补传：`gh workflow run handwriting-plugin-asset.yml -f tag=v0.4.13`（需仓库写权限与 release secrets）。
- 设备/GMS/模型/性能验收仍按既有 `docs/research/2026-12-28-handwriting-*` 文档执行；上传资产不代表设备验收通过。
