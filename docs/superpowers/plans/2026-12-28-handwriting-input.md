# 手写输入（ML Kit Digital Ink）实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 subagent-driven-development（推荐）或 executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法来跟踪进度。

**目标：** 在 Fcitx5 Android 主应用内加入可选的本地手写输入：工具栏“更多”开关打开后在同一 IME 窗口显示手写画布、实时笔迹、连写多字识别、候选提交、撤销/清空/返回键盘和模型管理。

**架构：** 新增 `:lib:handwriting-mlkit` 模块封装 ML Kit Digital Ink 与模型状态，应用侧新增 `HandwritingWindow`/`HandwritingCanvas`/`HandwritingController`/候选栏；`StatusAreaWindow` 的开关控制 `SimpleInputWindow` 手写窗口；不使用 Activity；识别只在空闲 debounce/显式按钮后串行单飞执行，过期结果按代次丢弃。

**技术栈：** Kotlin、Android、Google ML Kit Digital Ink Recognition (`com.google.mlkit:digital-ink-recognition:19.0.0`，实现前确认 Google Maven 最新可用版本)、Google Play Services 模型下载、Kotlin Coroutines/`kotlinx-coroutines-test`、JUnit 4、现有 Gradle/Theme/Preference/InputView 架构。

**规格：** `docs/superpowers/specs/2026-12-28-handwriting-input-design.md`

## 全局约束

- 基于 `origin/master` 的 `plan/handwriting-input` 工作树；首期为**主应用内置可选 addon**；若 D0 不接受内置 ML Kit manifest 影响，停止并改插件协议，不偷偷引入权限。
- 不启动 `Activity`/`Dialog`；手写窗口必须在现有 IME 窗口内，用户不离开宿主应用；不写黑色全屏背景。
- 不新增危险权限；**先审计** ML Kit 19.0.0 合并产生的 `INTERNET`/`ACCESS_NETWORK_STATE`/WorkManager 组件（`WAKE_LOCK`/`RECEIVE_BOOT_COMPLETED`/`FOREGROUND_SERVICE`/`WorkManagerInitializer` 等），并确认 F-Droid/闭源依赖影响（D0）；记录到 Task 0 并由用户确认；不静默接受。
- 所有颜色/圆角/文字尺寸来自当前 `Theme`/资源；无硬编码用户文案/颜色；新增 KDoc/SPDX/双语字符串/图标资源。
- 本机不运行 Gradle/编译；Kotlin 编译、单测由 PR 云端 CI 执行；GMS 模型下载、触控/延迟/功耗/旋转/分屏在目标设备验收。
- 先写失败测试再实现（TDD）；每个任务独立提交；不混无关改动；不改 Monica/API/Room schema。
- 版本评估：`feat(handwriting): ...` 合并后按当前策略为 patch（预计 `0.4.13`）；通过 CI、独立评审、设备验收后再发布；不把过程语写入 README/Release notes。
- 文档落盘：更新 `docs/local/api-index.md`、`docs/local/changes.md`（gitignored）与验收文档；不伪造真机结果。

## 审查重点（Review Focus）

1. **GMS/模型不可用**：开关打开、模型未下载、下载中/失败/取消、飞行模式、无 GMS 时，应显示明确状态并可重试/返回；不崩溃、不调用未就绪 recognizer、不误提交文本。
2. **敏感输入与隐私**：密码、可见密码、数字 PIN、App 标记的敏感输入/切换应用时，强制退出并清理笔迹/候选；笔画/候选不写日志、SharedPreferences、Intent、剪贴板；不能把候选写入常用语浮层/宿主。
3. **多字与异步竞态**：一次连续书写多字只发一个有效请求；抬手空闲/显式按钮触发；连续书写、撤销、清空、切窗、切应用后迟到候选不得提交；同一时刻最多一个真实 `recognize` 在途。
4. **性能/功耗**：落笔不识别、无 Bitmap/截图、单飞串行、采样/点数硬上限、帧合并、`ACTION_CANCEL` 清理、仅可见时绘制、隐藏/锁屏释放 recognizer、无常驻后台服务。
5. **IME 生命周期/窗口**：更多开关、返回键盘、Back/Home、锁屏、旋转、主题切换、InputView 替换、服务销毁后窗口/后端/协程一致；不出现空画布、卡死、黑背景或宿主泄漏；`commitText` 与常用语浮层不冲突。

---

## Task 0：GMS/ML Kit/权限 gate（设备验证，先于生产实现）

**交付物：** `docs/research/2026-12-28-handwriting-mlkit-spike.md`：目标设备、GMS/Play Services 版本、模型下载/离线识别、多字样本、延迟/CPU/内存/发热/电量基线、合并 manifest 清单、F-Droid/许可影响、D0/D1/D3 决定；**此任务不写生产代码**。

**执行方式（不得依赖本机 Gradle）：**
- 在临时分支/模块 `spike/handwriting-standalone` 建一个最小 Android 测试 app（不进入主 APK；CI 上传 debug APK），或使用独立的 instrumentation 测试 app；记录 CI run/artifact 路径。安装到目标小米设备（GMS 可用），另测一台无 GMS/禁用 Play Services 的设备或模拟器。
- 固定 30+ 条中文样本：单字 10 条、两字 10 条、五字以上 10 条；记录书写/标签/候选/耗时；原始数据放 `docs/research/assets/2026-12-28-handwriting/`（不含个人信息）。

**通过判据：**
- [ ] 确认目标设备上 `zh-Hani-CN` 模型可下载（记录耗时、失败/重试、存储占用）；GMS 缺失/下载失败/取消/飞行模式均有可观察失败，不崩溃。
- [ ] 模型下载后飞行模式可离线识别；至少 30 条样本记录完成；连续多字样本候选可提交；记录 p50/p95、CPU、内存、发热/电量基线。
- [ ] 记录 ML Kit 合并 manifest 的新增权限/组件和 GMS/许可约束；确认 D0（内置接受 manifest 变化，或改插件 provider）；未确认前不进入 Task 1。
- [ ] 验证模型/Play Services 许可与隐私；确认不新增危险权限、不把笔画/候选上传或写日志。
- [ ] 任一 gate 失败：停止并重新评估 MyScript/本地模型/插件方案；不得把未验证路径当成通过。

## Task 1：模块、依赖与纯手写模型

**交付物：** `:lib:handwriting-mlkit` 可编译、应用层不暴露 ML Kit 类型；数据/语言/候选/模型状态模型与测试。

**文件：**
- 修改 `settings.gradle.kts`：`include(":lib:handwriting-mlkit")`。
- 修改 `gradle/libs.versions.toml`：新增 `mlkit-digital-ink = "com.google.mlkit:digital-ink-recognition:19.0.0"`、`kotlinx-coroutines-test`（若现有目录缺失）；核对 Google Maven 解析。
- 新增 `lib/handwriting-mlkit/build.gradle.kts`：`lib-convention`；`implementation(libs.mlkit.digital.ink)`；`implementation(libs.kotlinx.coroutines)`；`testImplementation(libs.junit)`/`kotlinx-coroutines-test`；不依赖 `:lib:common`（自包含）。
- 新增 `lib/handwriting-mlkit/src/main/java/org/fcitx/fcitx5/android/common/handwriting/HandwritingModels.kt`：
  - `enum class HandwritingLanguage(val bcp47: String)`：`ChineseSimplified("zh-Hani-CN")`；预留 `English("en")`、`Japanese("ja")`。
  - `data class HandwritingInkPoint(val x: Float, val y: Float, val t: Long)`（构造校验有限坐标/非负时间）。
  - `data class HandwritingStroke(val points: List<HandwritingInkPoint>)`（非空；总点数上限由 buffer/policy 约束）。
  - `data class HandwritingInk(val strokes: List<HandwritingStroke>, val width: Float, val height: Float)`。
  - `data class HandwritingCandidate(val text: String)`；`enum class HandwritingModelState { READY, NOT_DOWNLOADED, DOWNLOADING, FAILED, UNSUPPORTED, GMS_UNAVAILABLE }`；`enum class HandwritingError { DOWNLOAD_FAILED, RECOGNITION_FAILED, CANCELLED, DISPOSED }`。
  - `interface HandwritingBackend`：`suspend fun recognize(ink, language): List<HandwritingCandidate>`、`suspend fun modelState(language): HandwritingModelState`、`suspend fun downloadModel(language, wifiOnly: Boolean)`、`fun close()`。
- 新增 `HandwritingModelsTest.kt`：语言 tag、空 stroke/非法坐标/负时间拒绝、候选/状态、fake 后端接口。

**步骤：**
- [ ] 写 `HandwritingModelsTest`（失败断言/实现前测试），推送 PR/CI 确认失败。
- [ ] 实现模型、模块与依赖，CI 运行 `:lib:handwriting-mlkit:testDebugUnitTest --tests '*HandwritingModelsTest'` 通过。
- [ ] CI 编译模块，commit `feat(handwriting): add handwriting models and mlkit module`。

## Task 2：ML Kit 后端与模型状态

**交付物：** `MlKitHandwritingBackend` 只通过 `HandwritingBackend` 暴露；模型查询/下载/错误/关闭可测试；Task 0 设备验证通过。

**文件：**
- `MlKitHandwritingBackend.kt`（实际 ML Kit 调用薄适配器；注入 `LanguageResolver`/`RecognizerFactory`/`ModelRepository` 便于 fake 测试）：
  - `DigitalInkRecognitionModelIdentifier.fromLanguageTag(language.bcp47)`（异常/空值映射 `UNSUPPORTED`，不崩溃）；构造 `DigitalInkRecognitionModel`；`RemoteModelManager`。
  - `modelState` 使用缓存 + 可观察 `StateFlow<HandwritingModelState>`/回调；`RemoteModelManager.isModelDownloaded` 的 Task 可等待，不阻塞主线程；GMS 缺失/Play Services 不可用映射 `GMS_UNAVAILABLE`。
  - `downloadModel(wifiOnly)`：`DownloadConditions.Builder()`，`wifiOnly` 时 `requireWifi()`；重复调用合并；记录 `DOWNLOADING`/`READY`/`FAILED`/`GMS_UNAVAILABLE`；**原生下载 Task 不能取消**，协程取消仅停止等待并丢弃迟到回调。
  - `recognize`：构造 ML Kit `Ink`（`Ink.Stroke.builder().addPoint(Ink.Point.create(x, y, t))`；`t` 相对同一会话首点；无 `InkPoint` 类）；`RecognitionContext.Builder().setWritingArea(WritingArea(width, height))`，高度取 Task 0 确认的单行书写带高度；`DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build())`；**单线程队列串行化实际 ML Kit 调用**（出队前检查代次、过期请求直接丢弃；不并发调用 recognizer；executor 只做串行调度，不等于 ML Kit 内部线程）；映射候选；`close()` 关闭 recognizer/清任务/关闭 executor；在途任务期间不直接 close，忽略/等待回调后释放；在途取消后不返回结果。
- `MlKitCandidateMapper.kt`（纯函数：输入 `List<String>`/内部 DTO，不暴露 ML Kit `RecognitionResult`；去空/去重/上限/顺序保持）；`MlKitBackendStateTest.kt`、`MlKitCandidateMapperTest.kt`（fake `LanguageResolver`/`RecognizerFactory`/`ModelRepository`，不要求真实模型）；真实 ML Kit 调用只放在 backend 边界，GMS/模型/识别用 androidTest/设备验收。
- `app/build.gradle.kts` 加 `implementation(project(":lib:handwriting-mlkit"))`（Task 5 起使用）。

**步骤：**
- [ ] 写 mapper/state 失败测试，CI 失败。
- [ ] 实现 mapper/模型状态/下载等待/异常映射，测试通过。
- [ ] 实现 backend 并用 fake/静态测试验证调用/关闭/并发；CI 编译通过。
- [ ] 用 Task 0 设备验证下载/离线/失败/取消/重试，记录证据；确认 recognizer 单例复用/关闭生命周期；commit `feat(handwriting): add mlkit handwriting backend`。

## Task 3：笔迹缓冲与 Canvas

**交付物：** 多字多 stroke 不丢、点数/采样受控、`ACTION_CANCEL` 清理；Canvas 实时显示主题笔迹且不截图/不 Bitmap。

**文件：**
- `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingInkBuffer.kt`：
  - `beginStroke/addPoint(x,y,t)/endStroke/undo/clear/snapshot()`；距离/时间采样；`MAX_POINTS_PER_STROKE`、`MAX_TOTAL_POINTS`、`MAX_STROKES` 显式常量（初值 512/4096/64，测试固定）；非有限坐标忽略；空 stroke 丢弃；`snapshot()` 返回不可变数据，不接收 language。
- `HandwritingCanvasMetrics.kt`：笔宽/采样距离/点上限/重绘策略常量，纯 JVM 可测。
- `HandwritingCanvas.kt`：自定义 View；`Paint`/`Path` 复用、主题笔迹色、`ACTION_DOWN/MOVE/UP/CANCEL`、历史触点合并（`MotionEvent.historical*`）、`postInvalidateOnAnimation` 帧合并、`undo`/`clear`/`hasInk`；`isShown`/`onWindowVisibilityChanged` 控制仅可见时绘制；不持有后端；不创建 Bitmap。
- `HandwritingInkBufferTest.kt`（单/多 stroke、多字、撤销/清空、非法点、上限、快照不可变）；`HandwritingCanvasMetricsTest.kt`；`HandwritingCanvasWiringTest.kt`（Theme/无 Bitmap/无日志/`ACTION_CANCEL`）。

**步骤：**
- [ ] 写 buffer/metrics 失败测试，CI 失败；实现，测试通过。
- [ ] 写 Canvas 静态测试并实现 View，CI 编译通过；commit `feat(handwriting): add ink buffer and themed canvas`。

## Task 4：Controller、异步单飞与隐私策略

**交付物：** 状态机/隐私/debounce/串行单飞/迟到结果清理全部 JVM 测试；不依赖 Android UI/ML Kit 类型。

**文件：**
- `HandwritingState.kt`：`Idle/Drawing/Recognizing/Candidates/Error/ModelRequired`。
- `HandwritingController.kt`：
  - 注入 `scope`、`backend`、`language`、`pauseMs`（默认值由 Task 0 确认；代码初值 600L，可配置）、`clock`；`onStrokeStart/Move/End/Undo/Clear/RecognizeNow/CandidateSelected/Back/EditorInfoChanged/ModelRequested/WindowHidden/WindowShown`。
  - 空闲 debounce 后提交；`Mutex` 串行化真实 `recognize`，新请求在旧请求完成前排队/等待，不并发启动 native；代次 token 丢弃迟到结果；新落笔/撤销/清空/隐藏取消等待；候选提交回调由窗口执行，然后清空；错误保留笔迹。
  - `HandwritingRecognitionPolicy`（纯函数/参数：pause、上限）；`HandwritingPrivacyPolicy`：接收 `EditorInfo` + 新鲜 `CapabilityFlags`，使用 `has(Password)||has(Sensitive)`；不调用不存在的 `hasAny`；复用 `PhraseEditorKey.isPasswordOrSensitive`；识别 `TYPE_NUMBER_VARIATION_PASSWORD`；敏感时取消/清空/拒绝。
- `HandwritingControllerTest.kt`（fake backend + `runTest`）：不落笔识别；抬手 debounce 一次；多字多 stroke 一个 Ink；pause 边界（小于/大于）；显式识别按钮；连续书写取消旧等待；旧请求未完成新请求排队；迟到结果丢弃；候选清空；错误保留；撤销/清空/隐藏/销毁；敏感字段/数字 PIN/可见密码；模型未下载/下载失败/关闭。
- `HandwritingPrivacyPolicyTest.kt`；`HandwritingControllerWiringTest.kt`（无 Activity/SharedPreferences/日志；只调用 backend）。

**步骤：**
- [ ] 写 policy/controller 失败测试，CI 失败。
- [ ] 实现最小状态机/串行单飞/隐私，测试通过；commit `feat(handwriting): add recognition controller and privacy policy`。

## Task 5：手写窗口/候选栏与 InputView 生命周期

**交付物：** 同 IME 窗口手写 UI + 候选提交 + 返回键盘；不启动 Activity；服务级清理覆盖 InputView 替换/主题变化/销毁；后端/协程生命周期正确。

**文件：**
- `HandwritingWindow.kt`：**`SimpleInputWindow`**（保留 KawaiiBar 工具栏和“更多”入口）；**每次 attach 拥有自己的 `SupervisorJob`/Controller/Backend**；`onCreateView` 返回 UI；`onAttached` 清理 Fcitx 组合态、关闭常用语浮层、注册生命周期；`onDetached`/`onWindowHidden` 调用幂等 `release()`；`onWindowShown` 按需重建；`close()` 与在途任务安全。**`InputWindow` 没有 `onWindowHidden/onWindowShown` 钩子**：由 `FcitxInputMethodService.onWindowHidden/onWindowShown` → `InputView` → 当前手写窗路由调用；`onDetached` 与隐藏清理需幂等、顺序可测。
- `HandwritingWindowRouter.kt`（纯 JVM）：输入 `enabled`、敏感 flags、当前窗口/`InputSessionTracker.current()?.inputSessionId`、物理键盘/浮层状态，输出 `ShowHandwriting/ShowKeyboard/Clear`；`onStartInput`/`onStartInputView` 用新鲜 `EditorInfo` 重算；`currentInputEditorInfo == null` 时 fail-closed 回键盘；补 `HandwritingWindowRouterTest`。
- `HandwritingUi.kt`/`HandwritingCandidateBar.kt`：Canvas + 候选条 + 撤销/清空/识别/返回键盘/模型下载/错误状态；Theme 背景、笔迹色、候选色、按钮色、圆角、错误色；新增/复用明确 drawable；无硬编码文案。
- 修改 `InputView.kt`：`openHandwritingWindow()`/切换；`InputView.onDetachedFromWindow`、`replaceInputView`、服务 `onDestroy` 调用 `service.cleanupHandwritingForViewLifecycle(sourceInputView)`；`HandwritingWindow` 以 source 校验避免旧视图误伤新视图。
- 修改 `FcitxInputMethodService.kt`：`onWindowHidden`/`onWindowShown`/`onFinishInput`/`onUnbindInput`/`onDestroy` 调用清理/重建；新增 `commitHandwriting(text): Boolean`：复用 `InputSessionTracker.current()?.inputSessionId`（或只读 helper）作为 token；窗口打开时捕获 token；提交瞬间校验 token/非敏感/`currentInputConnection` 非空/常用语浮层未激活；失败返回 false，窗口保留笔迹/不提交；`onKeyDown` 的 Back 仅 best-effort；常用语浮层活跃时拒绝打开手写。
- 测试：`HandwritingWindowWiringTest`（标注 Robolectric/androidTest：直接 attach、无 Activity、提交守卫路径、release/cleanup、InputView 替换、常用语冲突拒绝、主题/无黑背景）；`HandwritingWindowRouterTest`、`HandwritingLifecycleTest`（纯状态/行为，JVM 可跑）；不把 StatusArea 开关断言放这里（Task 6）；不把源码字符串扫描当成运行时通过。
- 设备：画布/候选/返回/提交/隐藏恢复；记录。

**步骤：**
- [ ] 写窗口/生命周期 wiring 失败测试，CI 失败。
- [ ] 实现窗口/UI/InputView/Service 集成，CI 编译/测试通过；commit `feat(handwriting): add in-IME handwriting window`。
- [ ] 设备验证并记录；未通过则回到 Task 4/5 修复。

## Task 6：工具栏“更多”开关、偏好与模型卡片

**交付物：** 更多菜单中真实开关，持久化 `enabled`，模型下载/重试/仅 Wi-Fi 在手写窗口卡片；开关状态、敏感字段强制键盘；不新增独立设置页。

**文件：**
- 修改 `AppPrefs.kt`：`Handwriting` 分类：`enabled`（默认 false）、`wifiOnly`（默认 true）、`language`（默认 ChineseSimplified）；不存笔迹/候选。
- 修改 `StatusAreaEntry.kt`：新增 `StatusAreaEntry.Android.Type.Handwriting` 并支持 active/selected 状态（当前 `Android` 固定 active=false，需扩展或新增 Toggle 类型）；`StatusAreaAdapter.kt`/`StatusAreaEntryUi.kt` 渲染真实 `Switch`；`StatusAreaWindow.kt` 添加条目：点击/切换时根据 `service.currentInputEditorInfo` + 新鲜 `CapabilityFlags` 判断敏感；敏感则强制 `attachWindow(KeyboardWindow)` 并清理；否则 `enabled` 更新并切换/返回；不启动 Activity；不通过 `moreButton` 之外新增入口；窗口内提供“返回键盘/关闭手写”可见路径。
- 修改 `InputView.startInput` 与 `FcitxInputMethodService.onStartInputView`：`enabled` 且非敏感 → 进入 `HandwritingWindow`；敏感或 EditorInfo 未知 → 强制 `KeyboardWindow`；`onStartInputView` 重新计算 `CapabilityFlags.fromEditorInfo(info)`；物理键盘模式/当前输入类型按 D1；`currentInputEditorInfo == null` fail-closed。
- 修改 `FcitxInputMethodService`/`CapabilityFlags`：补 `TYPE_NUMBER_VARIATION_PASSWORD`；`PhraseEditorKey.isPasswordField` 同步复用 `CapabilityFlags.fromEditorInfo` 同一判定（单一来源）；`HandwritingPrivacyPolicy` 使用新鲜 EditorInfo/复用 `PhraseEditorKey.isPasswordOrSensitive`；验证码只按 App 标记，未覆盖时写入已知限制；补两者对同一 EditorInfo 结论一致的测试。
- 图标/双语字符串：手写、识别、撤销、清空、返回键盘、模型下载/重试/仅 Wi-Fi/失败/敏感禁用；drawable 明确列出（可复用现有图标，缺的 SVG 新增）；所有 Theme 字段列出（笔迹、画布背景、候选背景、按钮、错误/禁用）。
- 测试：`HandwritingPrefsTest`（内存 SharedPreferences fake）；`HandwritingStatusAreaWiringTest`（标注需 Robolectric 或 androidTest：开关、不 startActivity、敏感强制键盘、关闭恢复、持久化、active 刷新）；`HandwritingPrivacyPolicyTest` 补数字 PIN/可见密码/旧 flags/OTP 未覆盖限制/`onStartInputView` 重算；纯路由决策放 `HandwritingWindowRouterTest`。

**步骤：**
- [ ] 写 prefs/status/privacy 失败测试，CI 失败。
- [ ] 实现 AppPrefs/Entry/Adapter/Ui/Window 切换/模型卡片/privacy 修复，测试通过。
- [ ] 设备：更多开关、重启保持、模型下载/失败/重试、密码/PIN 强制键盘、常用语不冲突；commit `feat(handwriting): add more-menu toggle and model card`。

## Task 7：性能/功耗、验收与发布

**交付物：** 设备基线/优化结果/验收文档/README 更新；云端 CI + 独立评审通过后发布。

- [ ] 设备矩阵（目标小米 GMS + 无 GMS/禁用 Play Services）：模型下载/离线、单/多字准确率、p50/p95、CPU、内存、发热/电量、空闲基线；使用 `adb shell dumpsys meminfo`、`dumpsys battery`/Battery Historian、Perfetto 等记录；分别测键盘空闲、手写窗空闲、单次识别、连续多字、取消风暴、**每次输入会话 attach/release 与模型状态缓存命中开销**，记录每段请求数；样本/命令/基线写入验收文档，门槛由 Task 0 与用户确认。
- [ ] 根据数据调整 `pauseMs`、采样距离/点数上限/帧合并；确认串行单飞/隐藏释放/重连重建；不得以未测数值宣称最优。
- [ ] 验收 `docs/research/2026-12-28-handwriting-acceptance.md`：功能、隐私/权限/WorkManager manifest、GMS/模型许可、性能数据、已知限制（首期中文、ML Kit 非开源、连写准确率波动）、未验证项。
- [ ] 云端 CI：`:lib:handwriting-mlkit:testDebugUnitTest`、`:app:testDebugUnitTest`、`:app:compileDebugAndroidTestKotlin`、APK；独立 review；按 `feat(handwriting)` 发布（预计 `0.4.13`，以实际版本策略为准）；PR/Release 说明双语分节，README 只写用户可见功能；确认 `docs/releases/v0.4.13.md` 自动生成或补充。
- [ ] 更新 `docs/local/api-index.md`/`changes.md`/记忆库；不要将未验证项写成已通过；发布说明按实际生成/补充 `docs/releases/v0.4.13.md`；如需 F-Droid 变体按 D0 处理。
- [ ] 最后确认 Task 0/2/5/6 设备证据与性能结果；通过后合并发布。

---

## 依赖与风险

- **ML Kit 权限/WorkManager**：ML Kit 19.0.0 AAR/POM 会合并 `INTERNET`、`ACCESS_NETWORK_STATE`、`androidx.work` 相关组件（`WAKE_LOCK`/`RECEIVE_BOOT_COMPLETED`/`FOREGROUND_SERVICE`/`WorkManagerInitializer` 等）。Task 0 必须实际检查合并 manifest，并由用户确认 D0；不接受则改 `lib:common` AIDL + `plugin:handwriting-mlkit` 插件 provider（主 APK 不放 ML Kit）。
- **模型**：ML Kit 非开源；模型经 Play Services 下载；离线识别；模型大小/延迟以 Task 0 实测为准；下载 Task 不能真正取消。
- **插件化**：首期内置；独立插件需新增 provider AIDL（可参考 Fcitx17 `IHandwritingRecognitionProvider`），不在本计划内。
- **参考**：[Fcitx17 手写分支](https://github.com/GravityblueX/fcitx5-android-personal)、[ML Kit Digital Ink](https://developers.google.com/ml-kit/vision/digital-ink-recognition)、[模型列表](https://developers.google.com/ml-kit/vision/digital-ink-recognition/base-models)、[安装路径](https://developers.google.com/ml-kit/tips/installation-paths)。仅参考架构，不复制个人分支包名/签名/行为。


---

## Option B 架构变更（用户已确认）

D0 已决：**主应用只做手写 UI；ML Kit 后端在独立 `plugin/handwriting-mlkit` APK**。以下变更覆盖前文 Task 1/2 的内置描述：

- **主应用**：不添加 `com.google.mlkit` 依赖、不合并 ML Kit/WorkManager 权限；保留 `HandwritingBackend` 接口；新增 `PluginHandwritingBackend`/`HandwritingProviderClient`，绑定 `plugin:handwriting-mlkit` 的 AIDL 服务；无插件/插件版本不匹配时显示“安装/启用手写插件”，功能禁用但不影响普通键盘。
- **协议**：在 `lib/common/src/main/aidl/org/fcitx/fcitx5/android/common/handwriting/` 新增版本化 AIDL（`IHandwritingRecognitionProvider`、`IHandwritingRecognitionCallback`、`IHandwritingModelCallback`、请求/响应/候选 Parcelable）。协议含 `protocolVersion`、`providerId`、`supportedModes`、`recognize(requestId, ink, mode, writingArea, callback)`、`getModelState(mode)`、`downloadModel(mode, wifiOnly, callback)`、`cancelWait(requestId)`/释放；请求带 `requestId`/代次，插件队列出队前丢弃过期请求；原生下载/识别仍不可中止，只停止等待/丢弃结果。插件与主应用同签名并走现有插件 API/权限（`${mainApplicationId}.plugin.SERVICE` / signature 权限）。
- **插件**：新增 `plugin/handwriting-mlkit`（applicationId 独立，`plugin-app-convention`/`plugin-base`，`hasService=false`（手写使用自定义 AIDL binder/action，避免被旧的 `FcitxPluginService` Messenger 连接覆盖）、`plugin.xml`、`descriptor`、`MainService`）；内部使用 `lib/handwriting-mlkit`（ML Kit 依赖、模型下载、串行队列、识别映射）。插件 manifest 自行承担 `INTERNET`/`ACCESS_NETWORK_STATE` 与 WorkManager 组件；主 APK/F-Droid 不受影响。插件安装/启用/版本不匹配状态由主应用显示。
- **Task 0 gate** 改为：用插件 APK 验证模型下载/离线/无 GMS；同时检查主 APK 合并 manifest **没有**新增 ML Kit/WorkManager 权限；插件 manifest 记录新增权限/组件与闭源许可影响；用户已选 B，不再要求确认 built-in。
- **Task 1** 增加 `lib:common` AIDL/Parcelable 与协议版本测试；主应用 `PluginHandwritingBackend` fake/AIDL 映射测试；**不**把 ML Kit 加到 app。
- **Task 2** 改为插件内 ML Kit 后端 + `plugin/handwriting-mlkit` 服务/绑定；主应用 fake provider 测试；真实模型在插件 APK 设备验收。
- Task 3-7 的手写 UI/Controller/Canvas/开关/隐私/性能/发布计划不变；发布物为主 APK + 独立手写插件 APK（插件仅 GMS 渠道，主 APK 保持 F-Droid 兼容）。
