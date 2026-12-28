# 手写插件 Provider 实现验收说明（Option B）

> 状态：**实现已完成；云端 PR #52 `test` 通过（含 `lib:common`、`lib:handwriting-mlkit`、`plugin:handwriting-mlkit`、app 手写单测）、Ubuntu release 构建与主 APK 权限门禁通过；独立静态评审通过；真机/真实 ML Kit/GMS 尚未验证。**
> 以下未打勾项仍须在目标设备实际执行；本文不伪造任何通过结果。

## 范围

- 主应用只做手写 UI + provider 客户端：
  - `app/.../input/handwriting/HandwritingProviderClient.kt`
  - `app/.../input/handwriting/HandwritingProviderPolicy.kt`
  - `app/.../input/handwriting/PluginHandwritingBackend.kt`
  - 主应用 **不依赖** `com.google.mlkit`，不新增网络权限。
- 共享协议与模型：`lib:common` 的 `common.handwriting` 包与 AIDL（`IHandwritingRecognitionProvider` 等）。
- ML Kit 后端：`lib:handwriting-mlkit`（仅插件依赖，ML Kit 类型不外泄）。
- 可选插件 APK：`plugin:handwriting-mlkit`（独立 applicationId、自定义 AIDL Service、自行声明网络权限）。
- UI（窗口/Canvas/Controller/候选栏/开关/隐私）已由 UI 分支合并到同一 PR；集成后 `test` 通过。

## 协议与关键契约

- 协议版本 `PROTOCOL_VERSION = 2`、`PROVIDER_ID = "handwriting-mlkit"`、Service action 后缀 `.plugin.HANDWRITING`，均以 AIDL 常量为单源。
- **会话隔离**：客户端每个 `HandwritingProviderSession` 生成非空 `sessionToken`（UUID），所有有状态 AIDL 调用携带 token；provider 按 token 创建独立 `ProviderSession`（独立 backend/队列/模型状态/close 生命周期），不同客户端的 `requestId`、`cancelWait`、下载与 `close` 互不影响。
- AIDL（v2）：
  - `recognize(long requestId, in String sessionToken, float[] xs, float[] ys, long[] ts, int[] strokeEnds, float width, float height, int mode, IHandwritingRecognitionCallback callback)`
  - `cancelWait(long requestId, in String sessionToken)`
  - `getModelState(int mode, in String sessionToken)`
  - `downloadModel(int mode, boolean wifiOnly, in String sessionToken, IHandwritingModelCallback callback)`
  - `close(in String sessionToken)`
  - `strokeEnds` 为严格递增的独占结束下标，最后一项等于点数；`mode` 为 `HandwritingMode.code`。
- **Provider 信任校验（C2）**：客户端只接受：
  - 包名 **精确等于** `HandwritingProtocol.pluginPackage(applicationId)`（release 为 `...handwriting_mlkit`，debug 主应用为 `...handwriting_mlkit.debug`）；
  - Service `exported=true`，且 `android:permission` 精确等于 `${applicationId}.permission.PLUGIN`；
  - `PackageManager.checkSignatures(candidatePackage, context.packageName) == SIGNATURE_MATCH`（与主应用同签名）。
  前缀碰撞包、重签名包、debug/release 错配均返回 `UNSUPPORTED`；不存在的服务返回 `PLUGIN_UNAVAILABLE`。签名级 PLUGIN 权限只校验调用方（主应用）到服务，不能证明服务来自可信插件，因此必须叠加签名与精确包名校验。
- **模型下载回调约定（I2）**：`downloadModel` 先发 `DOWNLOADING` 进度；成功只发一次 `READY`；失败只发 `onError`，**不再发终止状态**。客户端对非 READY 终止状态做防御性失败处理，不把错误丢弃。
- **回调抑制（I3）**：`cancelWait` 或 `close(token)` 之后 provider 不再向客户端回调；MainService 按 session 记录请求生命周期并抑制迟到回调（含 `cancelWait` 早于 backend 入队完成的竞态）。客户端仍按 token/requestId 忽略迟到回调作为第二道防线。
- **close 语义（I4/C1）**：`MlKitHandwritingBackend.close()` 幂等；待处理识别请求和在途模型下载立即以 `DISPOSED` 失败；在途真实识别允许完成后再关闭 engine；engine.close 在所有路径下**恰好调用一次**（含无在途工作立即关闭、识别结束后延迟关闭、下载中止后关闭）。close 之后的状态更新与回调全部抑制。
- **超时**：客户端会话对识别回调等待默认 15s、模型下载等待默认 10min（`HandwritingProviderSession.DEFAULT_*_TIMEOUT_MS`，测试可注入短值）；识别超时后移除 pending 并向 provider 发 `cancelWait(requestId, sessionToken)`，抛出 `RECOGNITION_FAILED`；下载超时抛出 `DOWNLOAD_FAILED`，迟到回调被忽略。
- **mode 检查顺序**：会话先 `ensureOpen()` 再判断 mode 是否支持（关闭的会话不会因不支持 mode 返回 `UNSUPPORTED`）；MainService 先校验 mode/ink，再创建或使用 session。
- `HandwritingMode.CHINESE_SIMPLIFIED(0, "zh-Hani-CN")`（另提供 `HandwritingMode.ChineseSimplified` 兼容别名，供 UI 分支使用）。
- `HandwritingRecognitionRequest.requestId: Long`（与 UI 分支 Controller 的 `Long` requestId 对齐；requestId 只在所属 session 内唯一）。
- `refreshModelState` 对无插件/版本不匹配/UNSUPPORTED/GMS 不可用不抛异常，只更新 `modelState` StateFlow；
  `recognize`/`downloadModel` 映射为 `HandwritingException(PLUGIN_UNAVAILABLE/UNSUPPORTED)`。
- 插件队列单线程串行真实识别；同一 session 内新请求覆盖旧排队请求并让在途请求立即停止等待、丢弃迟到结果。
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
  - 并显式镜像 ML Kit 19.0.0 传递依赖 WorkManager 2.7.0 的 `WAKE_LOCK`、`RECEIVE_BOOT_COMPLETED`、`FOREGROUND_SERVICE`，使插件专用权限在源 manifest 可见。
- Service `.MainService`：`exported=true`、`android:permission="${mainApplicationId}.permission.PLUGIN"`、intent-filter `${mainApplicationId}.plugin.HANDWRITING`。
  - **`hasService=false` 原因**：手写服务使用自定义 AIDL binder/action，不能继承 `FcitxPluginService`；旧 `FcitxPluginService` 用 Messenger 绑定并会覆盖/冲突。`plugin.xml` 设为 `false` 后主应用不会尝试 legacy Messenger 连接；插件仍通过 `plugin-base` 的 AboutActivity + `data-descriptor` 被主应用插件列表发现。
- `lib:plugin-base` 提供 AboutActivity（可被主应用插件列表发现）与 plugin.xml/aboutlibraries；`data-descriptor` 生成 `descriptor.json` 供 `DataManager.sync()` 加载。
- ML Kit `digital-ink-recognition:19.0.0` 的 POM 传递引入 `androidx.work:work-runtime:2.7.0`、`play-services-base/basement/tasks`、`digital-ink-common` 等，其 manifest 合并会向**插件 APK**注入 WorkManager 组件与权限（含 `WorkManagerInitializer` 等，以实际 `merged_manifest`/APK 为准）。**主 APK 不受影响**，必须在 CI/设备上实际核对插件合并 manifest。
- 许可证：ML Kit Digital Ink 使用 Google ML Kit Terms of Service（闭源）；已在根 `NOTICE` 增加插件专用说明；F-Droid 主应用构建不包含该插件，主 APK 保持离线可构建；插件 APK 单独分发，其 Release 说明/AboutActivity 需披露 ML Kit ToS 与 WorkManager/Play Services 影响。

### 权限门禁豁免（最小范围，已获 Lead 授权）

- `scripts/check_android_permissions.py` 新增单一 allowlist：
  `plugin/handwriting-mlkit/src/main/AndroidManifest.xml` 仅允许 `INTERNET` + `ACCESS_NETWORK_STATE`。
  该 manifest 内其他被禁权限（如 `ACCESS_WIFI_STATE`、`CHANGE_NETWORK_STATE`）仍会被拒绝；其他任何 manifest（含主 app、其他 lib/plugin）仍严格禁止网络权限。
- 单测覆盖：允许的两个权限、仍拒绝其他禁用权限、豁免不泄漏到其他 manifest，以及**真实插件 manifest 的权限集合必须是有界的**（网络白名单 + 显式镜像的 WorkManager 三项）；现有 33 个 Python 测试已在本机运行通过。
- 主 APK 的 merged manifest/APK 权限门禁脚本未改动，继续严格检查主 APK。
- CI `ci.yml` 单测步骤增加 `:lib:common`、`:lib:handwriting-mlkit`、`:plugin:handwriting-mlkit` 和 app 的 `*Handwriting*Test*`。

## 待执行的构建/静态检查（本机未运行）

```bash
# 1. 单测（CI）
./gradlew :lib:common:testDebugUnitTest --tests "*Handwriting*Test*"
./gradlew :lib:handwriting-mlkit:testDebugUnitTest --tests "*Handwriting*Test*"
./gradlew :plugin:handwriting-mlkit:testDebugUnitTest --tests "*Handwriting*Test*"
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
- [ ] **插件发现/安装**：装插件 APK；主应用插件列表可见 `handwriting_mlkit`，AboutActivity 打开且显示描述/许可；`dumpsys package` 可见插件 Service 带 `${applicationId}.plugin.HANDWRITING` 与 `${applicationId}.permission.PLUGIN`；安装前缀碰撞/不同签名测试包时主应用返回 `UNSUPPORTED` 且不绑定。
- [ ] **绑定与模型**：主应用打开手写，首次调用走 AIDL 绑定；握手协议版本为 2 且 sessionToken 随调用传递；状态从 `NOT_DOWNLOADED`；Wi-Fi Only 下载时状态 `DOWNLOADING` → `READY`；记录下载耗时/失败重试/存储占用；失败时只收到 `onError` 并显示失败状态。
- [ ] **离线识别**：模型下载后开飞行模式识别中文单字/两字/五字以上样本（≥30 条，记录候选与耗时）；连续多字候选可提交；迟到/取消结果不被提交；取消后 provider 不再回调（logcat/测试验证）。
- [ ] **多会话/多客户端隔离**：两个主应用/窗口或模拟两个 session 同时手写/下载/取消/关闭，互不影响 requestId、cancelWait、下载与 close；关闭一个 session 后另一个仍可识别（如可构造测试）。
- [ ] **GMS/失败路径**：禁用/卸载 Play Services 或模拟无 GMS 设备 → `GMS_UNAVAILABLE`；断网下载失败 → `FAILED` 可重试/取消等待；无崩溃、不误提交。
- [ ] **插件异常**：识别在途卸载/强停插件 → `PLUGIN_UNAVAILABLE`/`UNSUPPORTED` 状态、无崩溃、普通键盘仍可用；重装插件后可重新绑定；插件版本不匹配（旧 v1 协议测试包）→ `UNSUPPORTED`，不静默调用。
- [ ] **隐私/日志**：密码/可见密码/数字 PIN/敏感标记字段强制退出，笔迹/候选清空；检查 `logcat`、SharedPreferences、Intent、剪贴板无笔迹/候选写入。
- [ ] **生命周期/性能**：锁屏、旋转、分屏、切换应用、隐藏/重显窗口、销毁输入法服务；无泄漏/黑屏/卡死；记录延迟、CPU、内存、发热/电量基线；确认无常驻后台服务。
- [ ] **Manifest 审计**：主 APK merged manifest/APK 无 `INTERNET`/`ACCESS_NETWORK_STATE`、无 WorkManager/ML Kit 组件；插件 merged manifest 记录新增权限/组件及版本；确认 F-Droid 主应用构建不受影响。
- [ ] **插件发布合规**：在插件 Release 说明/About 披露 ML Kit ToS 与 WorkManager/Play Services 权限；确认不把 ML Kit 加入主应用依赖；确认 `NOTICE` 与 F-Droid 说明已发布。

## 未验证项（明确记录）

- 本机未运行 Gradle/Kotlin 编译、AIDL 编译、JVM 单测与插件打包（受计划/Lead 约束）；需以 PR CI 结果为准。
- 真实 ML Kit 识别、模型下载/离线、无 GMS 设备行为、队列延迟与并发下的真机表现尚未验证。
- 主应用插件发现/绑定/签名校验/精确包名校验、绑定死亡重连、版本不匹配路径尚未在真机验证（JVM 单测覆盖 session/backend/policy 逻辑，不覆盖 Android `PackageManager`/`ServiceConnection` 框架）。
- 插件 merged manifest 实际 WorkManager 权限/组件清单、插件 APK 的 ML Kit native 库打包、AboutActivity/aboutlibraries 资源合并尚未由 CI 产物核对。
- 主应用 UI 侧对 `UNSUPPORTED`/`PLUGIN_UNAVAILABLE` 的最终文案与交互由 UI 分支整合后验证。
- 性能/功耗、隐私策略与真机端到端测试（Task 0/2 其余项）待设备执行。

## 整合注意点（给 Lead）

1. UI 分支使用 `HandwritingMode.ChineseSimplified` 与 `HandwritingRecognitionRequest(requestId: Long)`：本分支已提供兼容别名与 Long requestId，AIDL 同步使用 `long requestId`。
2. 两分支都向 `gradle/libs.versions.toml` 添加了 `kotlinx-coroutines-test`（同版本 1.11.0），合并时保留一份即可。
3. UI 分支的 Controller 已对 `refreshModelState`/`recognize`/`downloadModel` 做 try/catch；本分支 `refreshModelState` 不因无插件/UNSUPPORTED 抛异常，状态经 StateFlow 暴露。
4. 权限门禁豁免最小化为单文件白名单；若后续新增需要网络权限的插件，必须另行评审，不得扩大本豁免。
5. 协议已升至 v2（新增 sessionToken）：旧 v1 插件 APK 会被握手拒绝并显示 `UNSUPPORTED`；升级主应用与插件需配套发布。


## 当前云端与 API 证据（已执行）

- PR #52：`feat/handwriting-plugin`；最新代码提交 `a7c2dac84`（GMS 错误码端到端修复）。
- 云端 `test` run `52350304899`：**pass**（含 `:lib:common`、`:lib:handwriting-mlkit`、`:plugin:handwriting-mlkit` 单测、app `Handwriting*Test`、androidTest 编译）。
- 云端 `build_pull_request (ubuntu-24.04)` run `52350304913`：**pass**；步骤包含源 manifest 权限门禁、主 app merged manifest 权限门禁、主 APK 权限门禁。macOS runner 本次排队 15 分钟后由 GitHub 取消（runner 未分配），Windows 构建仍在排队/运行，均不改变上述 Linux 证据；非必需检查。
- 下载该 run 的 Linux 产物后实测：
  - 主 APK（`app/...-release-unsigned.apk`）`aapt2 dump permissions` **无** `INTERNET`/`ACCESS_NETWORK_STATE`；`unzip -l` **无** `libdigitalink`/ML Kit 条目。
  - 插件 APK（`plugin/handwriting-mlkit/...-release-unsigned.apk`）权限含 `INTERNET`、`ACCESS_NETWORK_STATE`、`WAKE_LOCK`、`RECEIVE_BOOT_COMPLETED`、`FOREGROUND_SERVICE`、`REQUEST_DELETE_PACKAGES`；包含 `libdigitalink.so`。权限集合与 `scripts/test_check_android_permissions.py` 锁定范围一致。
  - 两个 APK 均为 **release unsigned**，设备安装需使用仓库正式签名/调试签名构建；当前未生成可安装产物，不当作已完成真机验收。
- 独立静态评审：provider/core 评审通过（GMS 状态回归已在 `4716b5522`/`a7c2dac84` 修复）；UI 评审通过。评审均无本地 Gradle/设备运行证据。
- 插件 APK 权限已纳入自动门禁（`--handwriting-plugin` 有界 allowlist，CI run `52358118055` pass）；插件合并 manifest 的 WorkManager 组件仍建议设备验证时用 `aapt2 dump xmltree`/`dumpsys package` 复核。
