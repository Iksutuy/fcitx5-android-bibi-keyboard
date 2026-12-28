# 手写输入 UI/Controller（Option B 插件 provider）验收记录

- 日期：2026-12-28
- 分支/工作树：`feat/handwriting-plugin`（集成分支 `/root/Projects/.worktrees/handwriting-plugin`；PR #52 评审修复）
- 范围：主应用手写 UI/Controller/Canvas/候选/窗口/InputView/Service/StatusArea 开关与偏好、隐私/路由策略、纯 JVM 测试；**不包含**插件 provider/AIDL/ML Kit（由 `feat/handwriting-plugin-core` 提供）。
- 约束：按任务要求本机**未运行 Gradle/编译/单测**；以下“已验证”仅指代码静态检查与 diff 检查，“未验证”需云端 CI 与真机验收。
- 评审修复（PR #52，集成分支 `feat/handwriting-plugin`）：
  - **C1 无插件路径**：新增 `HandwritingPluginAvailability`/`PackageManagerHandwritingPluginProbe`，Controller 在初始化/刷新/窗口显示时探测插件；`MISSING`→`Error(PLUGIN_UNAVAILABLE)`、`INCOMPATIBLE`→`Error(UNSUPPORTED)`，并把后端 `HandwritingException` 的 `PLUGIN_UNAVAILABLE/UNSUPPORTED` 映射为对应错误；`HandwritingWindow` 正常无插件构造也通过探测走插件提示；`HandwritingStatusResolver` 对插件不可用/不支持/GMS 不可用不显示下载或重试按钮（避免失败循环），插件提示同时说明安装/启用插件与 Google Play 服务。
  - **I2 Canvas 缓存**：新增纯 JVM `HandwritingPathCache`，Canvas 按 stroke 列表对象身份（`===`）而非仅索引同步 Path；`MAX_STROKES` 淘汰最旧 stroke 导致索引前移时重置受影响 Path；补 `HandwritingPathCacheTest` 与缓冲身份测试。
  - **I3 外部清空重绘**：新增 `HandwritingInkRenderDetector`，`HandwritingUi.render` 检测笔迹身份/点数变化并调用 `canvas.invalidateInk()`；补 `HandwritingInkRenderDetectorTest` 与静态断言。
  - **I5 窗口 detach/重建路由**：`HandwritingWindow.onDetached` 回调 InputView 清理 `activeHandwritingWindow`；`routeHandwriting` 清理陈旧 active 引用；`InputView` 窗口隐藏/显示也清理陈旧引用；`FcitxInputMethodService.replaceInputView`（主题/配置重建）在输入视图可见时按 `enabled`+新鲜 EditorInfo 重新路由；`backToKeyboardFromHandwriting` 语义写入 KDoc（临时返回，下一次输入/重建按 enabled 重新进入手写）；补路由/静态生命周期断言。
  - **I6 TYPE_NULL/onStartInput**：`HandwritingPrivacyPolicy` 对 `TYPE_NULL (0)`/`inputType==0` fail-closed；`FcitxInputMethodService.onStartInput` 在更新 token 后立即调用 `InputView.onHandwritingStartInput` 清理/重定向已有手写窗口（敏感/TYPE_NULL/关闭/物理键盘/浮层→键盘；仍可用→替换新会话窗口）；补隐私/路由测试。
  - **Minor**：Canvas 多指主指针 `ACTION_POINTER_UP` 结束后，后续 `ACTION_UP` 不再误发 `onStrokeCancel`；Service 记录 `handwritingBackKeyHeld` 并消费 Back 抬起；`showTransientError` 通过 `TRANSIENT_ERROR_TIMEOUT_MS` 定时隐藏；模型卡片新增仅 Wi-Fi 开关与下载中取消入口；文档修正 `Switch` 实现说明；静态源码测试标注局限并由纯 JVM 行为测试补位。

## 交付清单

### 1. 纯逻辑与画布
- `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingInkBuffer.kt`
  - 多 stroke/多字缓冲；单 stroke 512 点、总 4096 点、最多 64 stroke 硬上限；超出 MAX_STROKES 丢弃最旧已完成 stroke；距离/时间采样；非有限坐标/负时间忽略；`ACTION_CANCEL`（`cancelStroke()`）只丢弃进行中 stroke；`undo/clear/snapshot()`；`snapshot()` 不接收 language、时间戳归一化、返回不可变快照；画布尺寸变化仅接受正有限值。
- `.../HandwritingCanvasMetrics.kt`：点数/采样/笔宽/帧合并/画布高度/圆角/候选栏/按钮高度等常量 + 纯 JVM `HandwritingFrameCoalescer`。
- `.../HandwritingCanvas.kt`：自定义 View；主题笔迹色注入；复用 Paint/Path；`historical*` 触点合并；`postInvalidateOnAnimation()` + 帧合并；仅 `isShown && windowVisible` 绘制；无 Bitmap/截图/日志；`ACTION_CANCEL` 取消当前 stroke；`undo/clear/hasInk`；`onSizeChanged` 上报尺寸。

### 2. Controller/状态机/策略/路由
- `.../HandwritingState.kt`：`Idle/Drawing/Recognizing/Candidates/Error/ModelRequired`。
- `.../HandwritingController.kt`：注入 `scope/backend/mode/pauseMs(默认 600)/clock/commit`；抬手 debounce 自动识别 + `recognizeNow()`；单个 conflated Channel + 单 worker 串行（同一时刻最多一个真实 `backend.recognize`）；新请求覆盖旧排队，旧/迟到结果按 requestId + generation 丢弃；错误保留笔迹；撤销/清空/取消/隐藏/销毁清理；敏感字段清空并拒绝；模型 StateFlow 观察/下载/失败重试/未就绪不调用 recognizer；候选提交成功清空、失败保留。
- `.../HandwritingRecognitionPolicy.kt`：默认/边界 pause、`canRecognize`（有笔迹 + 非敏感 + READY）。
- `.../HandwritingPrivacyPolicy.kt` + `HandwritingCommitPolicy`：`PhraseEditorKey.isPasswordOrSensitive` + `CapabilityFlags.has(Password)||has(Sensitive)`；未知 EditorInfo fail-closed；提交守卫校验 token/敏感/InputConnection/常用语浮层/非空文本。
- `.../HandwritingWindowRouter.kt`：纯 JVM 输入 enabled/敏感/editorInfoKnown/当前窗口/输入会话 token/物理键盘/常用语浮层，输出 `ShowHandwriting(replace)/ShowKeyboard/Clear`；`currentInputEditorInfo == null`、无 token fail-closed。

### 3. 窗口/UI
- `.../HandwritingWindow.kt`：`InputWindow.SimpleInputWindow`；每次 attach 独立 `SupervisorJob`/`CoroutineScope`/`HandwritingController`/`PluginHandwritingBackend(appContext)`；`onAttached` 清理 Fcitx 组合态/常用语浮层并开始会话；`onDetached`/`onWindowHidden` 幂等 release；`onWindowShown` 重建会话；提交走 `service.commitHandwriting(text)`；返回键盘/关闭手写回调；后端初始化失败显示插件/GMS 提示不崩溃。
- `.../HandwritingUi.kt`：ScrollView 可滚动（小屏/横屏）；候选栏 + 模型/错误卡片 + Canvas + 撤销/清空/识别/返回键盘/关闭手写按钮；模型未下载/下载中（含取消下载入口）/失败/不支持/GMS 不可用/插件未安装或不兼容提示/敏感提示/仅 Wi-Fi 开关（模型卡片内可切换并持久化到 `handwriting_wifi_only`，无需独立设置页）；全部颜色来自 Theme，文案来自双语资源，图标为现有/新增 drawable；无 Activity、无黑色全屏背景。
- `.../HandwritingCandidateBar.kt`：横向滚动候选，点击回调提交；Theme 色/圆角/间距常量。
- 新增图标：`ic_baseline_handwriting_24.xml`、`ic_baseline_close_24.xml`；默认/简体中文/繁体中文新增 20 条手写字符串。
- `HandwritingLanguage.kt`：偏好枚举（中文简体 → `HandwritingMode.ChineseSimplified`）。

### 4. 主应用接入
- `AppPrefs.kt`：`Handwriting` 分类：`handwriting_enabled=false`、`handwriting_wifi_only=true`、`handwriting_language=ChineseSimplified`；不存笔迹/候选。
- `StatusAreaEntry.kt`：`Android.Type.Handwriting`，支持 `active` 与 `toggleable`；`StatusAreaEntryUi.kt` 渲染真实平台 `android.widget.Switch`（非点击，根视图统一切换；使用 minSdk 23 的 `thumbTintList/trackTintList`，避免 service 非 AppCompat 上下文依赖 `SwitchCompat`）；`StatusAreaWindow.kt` 增加“手写输入”条目，切换持久化 enabled、刷新 active、敏感/未知 EditorInfo 显示提示并强制键盘、调用 `service.rerouteHandwritingWindow()`，不启动 Activity。
- `InputView.kt`：`startInput` 走纯 Router；`applyHandwritingRouteForToggle`、`onHandwritingWindowHidden/Shown`、`onHandwritingInputSuppressed`、`onHandwritingFinishInput`、`backToKeyboardFromHandwriting`、`releaseHandwritingForLifecycle`、`cleanupHandwritingForViewLifecycle(this)`；同会话复用窗口，不同 token/新会话重建；离开手写先释放再挂键盘。
- `FcitxInputMethodService.kt`：`commitHandwriting(text): Boolean` 守卫；`currentInputSessionToken()`（`InputSessionTracker.current()?.inputSessionId`）；`begin/endHandwritingSession`；`prepareHandwritingInputWindow()`（清组合态/关闭常用语浮层）；`rerouteHandwritingWindow`/`setHandwritingEnabled`/`currentInputAllowsHandwriting`；`onStartInputView` 重算 `CapabilityFlags.fromEditorInfo(info)`；`onWindowShown/Hidden`、`onFinishInputView/Input`、`onUnbindInput`、`onDestroy`、`replaceInputView` 清理/重建；物理键盘模式释放手写；Back best-effort 返回键盘；常用语浮层活跃时拒绝打开手写（Router）并拒绝提交（CommitPolicy）。
- `CapabilityFlag.kt`：新增 `CapabilityFlags.isPasswordInputType`（单一来源），`fromEditorInfo` 补 `TYPE_NUMBER_VARIATION_PASSWORD` → `Password`；`PhraseTarget.kt` 的 `PhraseEditorKey.isPasswordField` 改为委托该函数。
- `gradle/libs.versions.toml` + `app/build.gradle.kts`：新增 `kotlinx-coroutines-test` 测试依赖（`runTest` 使用）；未引入 ML Kit/插件依赖。

## 测试（已添加，未在本机运行）
- 纯 JVM：
  - `HandwritingCanvasMetricsTest`：常量与帧合并器。
  - `HandwritingInkBufferTest`：单/多 stroke/多字、采样、非法点、单条/总点数硬上限、MAX_STROKES 淘汰、撤销/清空、ACTION_CANCEL、快照不可变、尺寸兜底、时间归一化、`snapshot()` 无参。
  - `HandwritingControllerTest`（`runTest` + FakeHandwritingBackend）：不落笔不识别、debounce 边界、多字合并一个 Ink、显式识别、连续书写取消等待、在途排队/旧结果丢弃/最大并发=1、清空后迟到结果、错误保留笔迹与重试、撤销/清空、隐藏/重建/关闭、敏感密码/旧 flags、模型未下载阻止 recognizer、下载/失败重试、UNSUPPORTED 刷新、候选提交成功/失败保留、取消手势、返回清空、自定义 pause。
  - `HandwritingPrivacyPolicyTest`：密码/Web 密码/可见密码/数字 PIN、旧 Password/Sensitive flags、应用敏感标记、null fail-closed、OTP 未覆盖限制、提交守卫全条件、数字 PIN 单一来源。
  - `HandwritingWindowRouterTest`：启用/禁用/敏感/null EditorInfo/无 token/物理键盘/常用语浮层/同会话复用/token 变化重建/隐藏与结束清理。
  - `HandwritingPrefsTest`：默认值、持久化键集合、不存笔迹/候选。
- 静态接线（纯 JVM，不替代运行时）：
  - `HandwritingCanvasWiringTest`、`HandwritingControllerWiringTest`、`HandwritingWindowWiringTest`、`HandwritingStatusAreaWiringTest`。
- 未添加 Robolectric/androidTest（仓库现有 app 测试环境无 Robolectric）；窗口/StatusArea 运行时行为需 Robolectric/androidTest 或真机验证。

## 集成依赖（已合并 `feat/handwriting-plugin-core`）
本分支依赖的共享 API（由 core 分支提供，已合并）：
1. `lib/common` 包 `org.fcitx.fcitx5.android.common.handwriting.HandwritingModels.kt`：
   - `HandwritingMode.ChineseSimplified`（及 bcp47 `zh-Hani-CN`）
   - `HandwritingInkPoint(x,y,t)`、`HandwritingStroke(points)`、`HandwritingInk(strokes,width,height)`
   - `HandwritingCandidate(text)`、`HandwritingError`（`DOWNLOAD_FAILED/RECOGNITION_FAILED/CANCELLED/DISPOSED/PLUGIN_UNAVAILABLE/UNSUPPORTED`）、`HandwritingModelState`（6 值）
   - `HandwritingRecognitionRequest(requestId, ink, mode)`
   - `HandwritingBackend { val modelState: StateFlow<HandwritingModelState>; suspend refreshModelState(mode); suspend downloadModel(mode, wifiOnly); suspend recognize(request): List<HandwritingCandidate>; fun close() }`
2. 主 app 包 `org.fcitx.fcitx5.android.input.handwriting.PluginHandwritingBackend(context)`：实现 `HandwritingBackend`；无插件/未启用时 `refreshModelState` 映射为 `UNSUPPORTED`、`downloadModel`/`recognize` 抛 `HandwritingException(PLUGIN_UNAVAILABLE/UNSUPPORTED)`；应用层 `PackageManagerHandwritingPluginProbe` + Controller 错误映射将其区分为插件提示/不支持提示（无下载/重试按钮）；构造器异常仍由窗口 try/catch 兜底。
3. `kotlinx-coroutines-test` 版本 1.11.0；若另一代理在 catalog 中新增同名别名，合并时保留单一定义即可。

## 未验证/待真机验收
- [ ] 云端 CI 编译与全部 JVM 测试（当前本机未运行任何 Gradle/编译）。
- [ ] 与插件 Core/AIDL 合并后的集成编译（共享模型签名对齐）。
- [ ] 更多菜单真实 Switch 点击/持久化/敏感字段强制键盘/状态栏重绘。
- [ ] 手写窗口 attach/detach、返回键盘、关闭手写、Back、Home、锁屏、旋转、分屏、主题切换、InputView 替换、服务销毁的运行时生命周期。
- [ ] 画布触控/历史点/延迟/帧率/功耗；`ACTION_CANCEL` 真机路径；候选提交守卫（切字段/切应用/常用语浮层并发）。
- [ ] 插件安装/启用/无 GMS/模型未下载/下载中/失败/仅 Wi-Fi/飞行模式离线识别与重试。
- [ ] 密码/可见密码/数字 PIN/OTP 未覆盖限制的设备矩阵。

## 已知限制
- 纯数字 OTP 字段若无密码变体或敏感标记，系统输入类型无法区分，不承诺强制键盘（测试已锁定该行为）。
- 下载中提供“取消下载”入口：Controller 取消等待协程并由 `PluginHandwritingBackend` 将状态复位为 `NOT_DOWNLOADED`；底层插件下载 Task 是否可中止由插件负责，真机验收需确认取消后不会继续写入/误报状态。
- “返回键盘”会释放当前手写会话（笔迹不跨窗口保留）；`enabled` 保持 true，语义为临时切回键盘，下一次 `onStartInput`/`onStartInputView` 或 InputView 主题/配置重建会按 `enabled` 重新进入手写；长期停留在键盘需在更多菜单关闭手写开关。
- 无插件探测为 PackageManager 声明级预判（包名/exported/permission）；完整签名与握手校验仍由 provider 客户端负责，若不匹配则后端返回 `UNSUPPORTED`，UI 仍显示“插件或设备不可用”提示且不提供下载/重试按钮。
- 打开手写时调用 Fcitx `reset()` 清理组合态；若引擎在 reset 时提交 preedit，该既有行为未在真机验证是否会先落入宿主。


## 集成后 CI 与评审证据（已执行）

- PR #52 `feat/handwriting-plugin` 最新提交 `a7c2dac84`；云端 `test` run `52350304899` **pass**（app 手写单测、`:compileDebugAndroidTestKotlin` 等）。
- 云端 Ubuntu build run `52350304913` **pass**；主 APK 权限门禁通过，实测主 APK 无 `INTERNET`/`ACCESS_NETWORK_STATE`、无 `libdigitalink`（详见 [plugin acceptance](2026-12-28-handwriting-plugin-acceptance.md)）。
- 独立 UI 评审复核：C1 无插件提示/不循环下载、I2 Canvas stroke 身份缓存、I3 外部清空 invalidate、I5 detach/重建/返回、I6 TYPE_NULL/onStartInput fail-closed 均通过；`HandwritingControllerTest` 的 `backgroundScope` 根因已修复（前台 TestScope），云端测试通过。
- **仍未验证**：真机窗口 attach/detach、更多开关、返回/关闭/Back、主题切换、提交守卫、敏感/PIN/TYPE_NULL、无插件/GMS、模型下载/离线识别/取消、性能/功耗；静态 wiring 测试不能替代运行时验收。
- 非阻塞 Minor 记录：Wi-Fi-only 说明在状态卡与 CheckBox 重复、GMS 恢复无窗口内刷新入口、从 KawaiiBar 离开手写后 `enabled=true` 但停在键盘（KDoc 已说明）、`expectedHandwritingPluginPackage` 与协议 helper 重复、PackageManager 探测在主线程。
