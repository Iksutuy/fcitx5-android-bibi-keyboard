# 手写输入 UI/Controller（Option B 插件 provider）验收记录

- 日期：2026-12-28
- 分支/工作树：`feat/handwriting-plugin-ui`（worktree `.worktrees/handwriting-plugin-ui`）
- 范围：主应用手写 UI/Controller/Canvas/候选/窗口/InputView/Service/StatusArea 开关与偏好、隐私/路由策略、纯 JVM 测试；**不包含**插件 provider/AIDL/ML Kit（由 `feat/handwriting-plugin-core` 提供）。
- 约束：按任务要求本机**未运行 Gradle/编译/单测**；以下“已验证”仅指代码静态检查与 diff 检查，“未验证”需云端 CI 与真机验收。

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
- `.../HandwritingUi.kt`：ScrollView 可滚动（小屏/横屏）；候选栏 + 模型/错误卡片 + Canvas + 撤销/清空/识别/返回键盘/关闭手写按钮；模型未下载/下载中/失败/不支持/GMS 不可用/插件提示/敏感提示/仅 Wi-Fi 说明；全部颜色来自 Theme，文案来自双语资源，图标为现有/新增 drawable；无 Activity、无黑色全屏背景。
- `.../HandwritingCandidateBar.kt`：横向滚动候选，点击回调提交；Theme 色/圆角/间距常量。
- 新增图标：`ic_baseline_handwriting_24.xml`、`ic_baseline_close_24.xml`；默认/简体中文/繁体中文新增 20 条手写字符串。
- `HandwritingLanguage.kt`：偏好枚举（中文简体 → `HandwritingMode.ChineseSimplified`）。

### 4. 主应用接入
- `AppPrefs.kt`：`Handwriting` 分类：`handwriting_enabled=false`、`handwriting_wifi_only=true`、`handwriting_language=ChineseSimplified`；不存笔迹/候选。
- `StatusAreaEntry.kt`：`Android.Type.Handwriting`，支持 `active` 与 `toggleable`；`StatusAreaEntryUi.kt` 渲染真实 `SwitchCompat`（非点击，根视图统一切换）；`StatusAreaWindow.kt` 增加“手写输入”条目，切换持久化 enabled、刷新 active、敏感/未知 EditorInfo 显示提示并强制键盘、调用 `service.rerouteHandwritingWindow()`，不启动 Activity。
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

## 集成依赖（合并 `feat/handwriting-plugin-core` 后云端编译）
本分支引用但**尚未在本分支定义**的共享 API（由另一代理提供）：
1. `lib/common` 包 `org.fcitx.fcitx5.android.common.handwriting.HandwritingModels.kt`：
   - `HandwritingMode.ChineseSimplified`（及 bcp47 `zh-Hani-CN`）
   - `HandwritingInkPoint(x,y,t)`、`HandwritingStroke(points)`、`HandwritingInk(strokes,width,height)`
   - `HandwritingCandidate(text)`、`HandwritingError`（`DOWNLOAD_FAILED/RECOGNITION_FAILED/CANCELLED/DISPOSED`）、`HandwritingModelState`（6 值）
   - `HandwritingRecognitionRequest(requestId, ink, mode)`
   - `HandwritingBackend { val modelState: StateFlow<HandwritingModelState>; suspend refreshModelState(mode); suspend downloadModel(mode, wifiOnly); suspend recognize(request): List<HandwritingCandidate>; fun close() }`
2. 主 app 包 `org.fcitx.fcitx5.android.input.handwriting.PluginHandwritingBackend(context)`：必须实现 `HandwritingBackend`；无插件/未启用/无 GMS 时不应在构造器崩溃（当前窗口已 try/catch 并显示“安装/启用插件 + Google Play 服务”提示），并应通过 `modelState` 报告 `GMS_UNAVAILABLE`/`UNSUPPORTED`/`NOT_DOWNLOADED` 等状态。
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
- 模型下载无原生取消 API；UI 在 `DOWNLOADING` 时隐藏下载按钮，退出窗口由会话释放停止等待（底层下载可能继续，由插件负责）。
- “返回键盘”会释放当前手写会话（笔迹不跨窗口保留）；`enabled` 保持 true，下次进入输入会话/重新开启时再进入手写。
- 打开手写时调用 Fcitx `reset()` 清理组合态；若引擎在 reset 时提交 preedit，该既有行为未在真机验证是否会先落入宿主。
