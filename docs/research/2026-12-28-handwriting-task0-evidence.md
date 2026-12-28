# 手写 Task 0 权限/构建证据（Option B，2026-12-28）

## 已确认（云端 + 产物静态检查）

- 实现分支：`feat/handwriting-plugin`，PR #52。
- 主应用不依赖 ML Kit；插件 `plugin/handwriting-mlkit` 独立持有 ML Kit 与模型下载。
- 云端 `test` pass（最新代码 run `52358118059`）：四个模块手写单测、Python 门禁测试与插件/主应用编译通过。
- 云端 Ubuntu release 构建 pass（最新 run `52358118055`）；主 APK 源/合并 manifest、主 APK 权限门禁与插件 APK 权限门禁均通过。
- 实测产物：
  - 主 APK：无 INTERNET/ACCESS_NETWORK_STATE，无 libdigitalink。
  - 插件 APK：含 INTERNET/ACCESS_NETWORK_STATE + WorkManager 合并权限（WAKE_LOCK/RECEIVE_BOOT_COMPLETED/FOREGROUND_SERVICE）及 libdigitalink。
- 权限脚本仅精确豁免 `plugin/handwriting-mlkit/src/main/AndroidManifest.xml` 的 INTERNET/ACCESS_NETWORK_STATE；33 个 Python 门禁测试通过；主 APK gate 未放宽。
- 新增插件 APK 权限自动门禁：`scripts/check_apk_permissions.py --handwriting-plugin` 只允许有界的 ML Kit/WorkManager 权限集合（INTERNET/ACCESS_NETWORK_STATE/WAKE_LOCK/RECEIVE_BOOT_COMPLETED/FOREGROUND_SERVICE/REQUEST_DELETE_PACKAGES + dynamic receiver 权限），任何其他权限失败；主 APK 门禁不变。33 个 APK 门禁 Python 测试通过，CI run `52358118055` 的 Ubuntu build 步骤已执行该门禁并 pass。

## 尚未完成（必须在真机/目标设备执行）

- GMS/Play Services 版本、模型下载、离线识别、多字 30+ 样本、延迟/CPU/内存/发热/电量基线；
- 插件与主应用同签名安装/发现/绑定、无插件/无 GMS/版本不匹配；
- 插件 merged manifest 的 WorkManager/ML Kit 组件与 F-Droid/闭源许可最终核对；
- 性能门槛/回归预算与 Task 7 发布前验收（阈值由 Task 0 基线与用户确认）。

## 结论

- Task 0 的**构建/权限/主 APK 干净性 gate 已通过**；**设备/GMS/模型/性能 gate 未通过（未执行）**。按计划未将本分支宣称为可发布或已验收。
