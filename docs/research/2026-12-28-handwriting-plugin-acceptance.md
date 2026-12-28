# 手写插件 Provider 实现验收说明（Option B）

> 状态：**实现已完成本地提交；本机未运行 Gradle/编译/单测（按计划与 Lead 约束），真机尚未验证。**
> 以下打勾项均须在云端 CI 与目标设备实际执行后再勾选；本文不伪造任何通过结果。

## 范围

- 主应用只做手写 UI + provider 客户端：
  - `app/.../input/handwriting/HandwritingProviderClient.kt`
  - `app/.../input/handwriting/PluginHandwritingBackend.kt`
  - 主应用 **不依赖** `com.google.mlkit`，不新增网络权限。
- 共享协议与模型：`lib:common` 的 `common.handwriting` 包与 AIDL（`IHandwritingRecognitionProvider` 等）。
- ML Kit 后端：`lib:handwriting-mlkit`（仅插件依赖，ML Kit 类型不外泄）。
- 可选插件 APK：`plugin:handwriting-mlkit`（独立 applicationId、自定义 AIDL Service、自行声明网络权限）。
- UI（窗口/Canvas/Controller/候选栏/开关/隐私）由另一分支实现，本提交未改动。

## 协议与关键契约

- 协议版本 `PROTOCOL_VERSION = 1`、`PROVIDER_ID = "handwriting-mlkit"`、Service action 后缀 `.plugin.HANDWRITING`，均以 AIDL 常量为单源。
- AIDL：
  - `recognize(long requestId, float[] xs, float[] ys, long[] ts, int[] strokeEnds, float width, float height, int mode, IHandwritingRecognitionCallback callback)`
  - `cancelWait(long requestId)`, `getModelState(int mode)`, `downloadModel(int mode, boolean wifiOnly, IHandwritingModelCallback callback)`, `close()`
  - `strokeEnds` 为严格递增的独占结束下标，最后一项等于点数；`mode` 为 `HandwritingMode.code`。
- `HandwritingMode.CHINESE_SIMPLIFIED(0, "zh-Hani-CN")`（另提供 `HandwritingMode.ChineseSimplified` 兼容别名，供 UI 分支使用）。
- `HandwritingRecognitionRequest.requestId: Long`（与 UI 分支 Controller 的 `Long` requestId 对齐）。
- `refreshModelState` 对无插件/版本不匹配/UNSUPPORTED/GMS 不可用不抛异常，只更新 `modelState` StateFlow；
  `recognize`/`downloadModel` 映射为 `HandwritingException(PLUGIN_UNAVAILABLE/UNSUPPORTED)`。
- 插件队列单线程串行真实识别；新请求覆盖旧排队请求并让在途请求立即停止等待、丢弃迟到结果；`close()` 不在途直接关闭 ML Kit engine，待当前调用结束后释放。
- 异常/回调/日志不含笔迹点或候选文本；未新增 SharedPreferences/Intent/剪贴板写入。

## Manifest 与权限

### 主应用（必须保持离线）

- 源 manifest 仅新增 `<queries>` 中 `${applicationId}.plugin.HANDWRITING`，用于 PackageManager 查询插件 Service；未新增权限。
- `app` 依赖中无 `com.google.mlkit` / `androidx.work`。
- 既有 `${applicationId}.permission.PLUGIN`（signature）用于绑定插件 Service；主应用已持有该权限。

### 插件 APK（自行承担网络/ML Kit/WorkManager）

- `plugin/handwriting-mlkit/src/main/AndroidManifest.xml` 显式声明：
  - `android.permission.INTERNET`
  - `android.permission.ACCESS_NETWORK_STATE`
- Service `.MainService`：`exported=true`、`android:permission="${mainApplicationId}.permission.PLUGIN"`、intent-filter `${mainApplicationId}.plugin.HANDWRITING`，不声明 `.plugin.SERVICE`（避免 `FcitxPluginService` Messenger 冲突）；`plugin.xml` 的 `hasService=false`。
- `lib:plugin-base` 提供 AboutActivity（可被主应用插件列表发现）与 plugin.xml/aboutlibraries；`data-descriptor` 生成 `descriptor.json` 供 `DataManager.sync()` 加载。
- ML Kit `digital-ink-recognition:19.0.0` 的 POM 传递引入 `androidx.work:work-runtime:2.7.0`、`play-services-base/basement/tasks`、`digital-ink-common:16.0.0` 等，其 manifest 合并会向**插件 APK**注入 WorkManager 组件与权限（可能包括 `WAKE_LOCK`、`RECEIVE_BOOT_COMPLETED`、`FOREGROUND_SERVICE`、`WorkManagerInitializer` 等，以实际 `merged_manifest` 为准）。**主 APK 不受影响**，但必须在 CI/设备上实际核对插件合并 manifest。
- 许可证：ML Kit Digital Ink 使用 Google ML Kit Terms of Service（闭源）；插件 AboutActivity 的 aboutlibraries 会收集 POM 中声明的 ML Kit ToS。发布插件时需在插件 Release 说明/第三方声明中披露该影响；本提交未修改根 `NOTICE`（主应用不含 ML Kit）。

### 权限门禁豁免（最小范围，已获 Lead 授权）

- `scripts/check_android_permissions.py` 新增单一 allowlist：
  `plugin/handwriting-mlkit/src/main/AndroidManifest.xml` 仅允许 `INTERNET` + `ACCESS_NETWORK_STATE`。
  该 manifest 内其他被禁权限（如 `ACCESS_WIFI_STATE`、`CHANGE_NETWORK_STATE`）仍会被拒绝；其他任何 manifest（含主 app、其他 lib/plugin）仍严格禁止网络权限。
- 新增单测覆盖：允许的两个权限、仍拒绝其他禁用权限、豁免不泄漏到其他 manifest；现有 32 个 Python 测试已在本机运行通过。
- 主 APK 的 merged manifest/APK 权限门禁脚本未改动，继续严格检查主 APK。
- CI `ci.yml` 单测步骤增加 `:lib:common`、`:lib:handwriting-mlkit` 的 `*Handwriting*Test*`，以及 app 的 `*Handwriting*Test*`。

## 待执行的构建/静态检查（本机未运行）

```bash
# 1. 单测（CI）
./gradlew :lib:common:testDebugUnitTest --tests "*Handwriting*Test*"
./gradlew :lib:handwriting-mlkit:testDebugUnitTest --tests "*Handwriting*Test*"
./gradlew :app:testDebugUnitTest --tests "*Handwriting*Test*"

# 2. 插件/主应用构建（PR CI）
./gradlew :app:assembleRelease
./gradlew :assembleReleasePlugins

# 3. 权限门禁
python3 scripts/test_check_android_permissions.py
mapfile -t manifests < <(find app lib plugin -name AndroidManifest.xml \
  -not -path '*/build/*' -not -path '*/third_party/*' | sort)
python3 scripts/check_android_permissions.py "${manifests[@]}"

# 4. 主 APK 不得含网络权限/ML Kit/WorkManager
AAPT2=$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | sort -V | tail -1)
"$AAPT2" dump permissions app/build/outputs/apk/release/*.apk
./gradlew :app:dependencies --configuration releaseRuntimeClasspath | grep -iE 'mlkit|androidx.work'   # 期望无输出
unzip -l app/build/outputs/apk/release/*.apk | grep -i 'libdigitalink'   # 期望无输出

# 5. 插件 APK 权限/依赖（确认网络权限与 WorkManager/ML Kit 仅存在于插件）
"$AAPT2" dump permissions plugin/handwriting-mlkit/build/outputs/apk/release/*.apk
unzip -l plugin/handwriting-mlkit/build/outputs/apk/release/*.apk | grep -i 'libdigitalink'
# 核对插件 merged manifest 中的 WorkManager 组件/权限
find plugin/handwriting-mlkit/build/intermediates -path '*merged_manifest*release*AndroidManifest.xml' -type f
```

## Task 0 / Task 2 设备验收步骤（待执行）

前置：主应用与插件使用同一正式签名（debug 构建同一 debug 密钥；**禁止**用临时/调试签名冒充发布签名）；记录设备型号、Android 版本、GMS/Play Services 版本、主应用版本、插件版本、APK/commit 标识。

- [ ] **无插件基线**：只装主应用，普通键盘正常；打开手写开关/窗口显示不可用/安装插件提示（`modelState=UNSUPPORTED`），不崩溃、不影响输入法切换；`adb logcat` 无笔迹/候选；`aapt2 dump permissions` 主 APK 无 `INTERNET`/`ACCESS_NETWORK_STATE`。
- [ ] **插件发现/安装**：装插件 APK；主应用插件列表可见 `handwriting_mlkit`，AboutActivity 打开且显示描述/许可；`dumpsys package` 可见插件 Service 带 `${applicationId}.plugin.HANDWRITING` 与 `${applicationId}.permission.PLUGIN`。
- [ ] **绑定与模型**：主应用打开手写，首次调用走 AIDL 绑定；状态从 `NOT_DOWNLOADED`；Wi-Fi Only 下载时状态 `DOWNLOADING` → `READY`；记录下载耗时/失败重试/存储占用。
- [ ] **离线识别**：模型下载后开飞行模式识别中文单字/两字/五字以上样本（≥30 条，记录候选与耗时）；连续多字候选可提交；迟到/取消结果不被提交。
- [ ] **GMS/失败路径**：禁用/卸载 Play Services 或模拟无 GMS 设备 → `GMS_UNAVAILABLE`；断网下载失败 → `FAILED` 可重试/取消等待；无崩溃、不误提交。
- [ ] **插件异常**：识别在途卸载/强停插件 → `PLUGIN_UNAVAILABLE`/`UNSUPPORTED` 状态、无崩溃、普通键盘仍可用；重装插件后可重新绑定；插件版本不匹配（如构造旧协议测试包）→ `UNSUPPORTED`，不静默调用。
- [ ] **隐私/日志**：密码/可见密码/数字 PIN/敏感标记字段强制退出，笔迹/候选清空；检查 `logcat`、SharedPreferences、Intent、剪贴板无笔迹/候选写入。
- [ ] **生命周期/性能**：锁屏、旋转、分屏、切换应用、隐藏/重显窗口、销毁输入法服务；无泄漏/黑屏/卡死；记录延迟、CPU、内存、发热/电量基线；确认无常驻后台服务。
- [ ] **Manifest 审计**：主 APK merged manifest/APK 无 `INTERNET`/`ACCESS_NETWORK_STATE`、无 WorkManager/ML Kit 组件；插件 merged manifest 记录新增权限/组件及版本；确认 F-Droid 主应用构建不受影响；
- [ ] **插件发布合规**：在插件 Release 说明/第三方声明披露 ML Kit ToS 与 WorkManager/Play Services 权限；确认不把 ML Kit 加入主应用依赖。

## 未验证项（明确记录）

- 本机未运行 Gradle/Kotlin 编译、AIDL 编译、JVM 单测与插件打包（受计划/Lead 约束）；需以 PR CI 结果为准。
- 真实 ML Kit 识别、模型下载/离线、无 GMS 设备行为、队列延迟与并发下的真机表现尚未验证。
- 主应用插件发现/绑定/签名权限校验、绑定死亡重连、版本不匹配路径尚未在真机验证（JVM 单测覆盖 session/backend 逻辑，不覆盖 Android `PackageManager`/`ServiceConnection` 框架）。
- 插件 merged manifest 实际 WorkManager 权限/组件清单、插件 APK 的 ML Kit native 库打包、AboutActivity/aboutlibraries 资源合并尚未由 CI 产物核对。
- 主应用 UI 侧对 `UNSUPPORTED`/`PLUGIN_UNAVAILABLE` 的最终文案与交互由 UI 分支整合后验证。
- 性能/功耗、隐私策略与真机端到端测试（Task 0/2 其余项）待设备执行。

## 整合注意点（给 Lead）

1. UI 分支使用 `HandwritingMode.ChineseSimplified` 与 `HandwritingRecognitionRequest(requestId: Long)`：本分支已提供兼容别名与 Long requestId，AIDL 同步使用 `long requestId`。
2. 两分支都向 `gradle/libs.versions.toml` 添加了 `kotlinx-coroutines-test`（同版本 1.11.0），合并时保留一份即可。
3. UI 分支的 Controller 已对 `refreshModelState`/`recognize`/`downloadModel` 做 try/catch；本分支 `refreshModelState` 不因无插件/UNSUPPORTED 抛异常，状态经 StateFlow 暴露。
4. 权限门禁豁免最小化为单文件白名单；若后续新增需要网络权限的插件，必须另行评审，不得扩大本豁免。
5. 插件协议版本/Provider ID 单源在 AIDL；变更签名需同步 `HandwritingProtocol` 与双端实现并提升 `PROTOCOL_VERSION`。
