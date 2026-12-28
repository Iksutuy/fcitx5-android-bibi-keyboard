# 手写输入（ML Kit Digital Ink）设计规格

## 目标

在 Fcitx5 Android 主应用内提供可选的本地手写输入：

- 在工具栏“更多”中提供“手写输入”开关，持久化并即时切换键盘/手写窗口；
- 用户可直接在键盘区域手写，落笔时显示笔迹；
- 一次可连续书写多字，停顿/抬手后一次识别，返回候选并提交到当前输入框；也提供显式“识别”按钮；
- 识别在设备本地完成；仅在首次使用/用户触发时通过 Google Play Services 下载模型；
- 界面、笔迹、候选和按钮使用当前键盘 `Theme`；
- 默认走中文模型 `zh-Hani-CN`，识别与下载异步、可取消协程等待、可释放，避免常驻和每笔识别。

## 非目标（首期）

- 不做独立插件 APK 的跨进程手写 UI；首期作为主应用内置可选 addon，预留 `HandwritingBackend` 接口供以后接插件/AIDL。
- 不做云端识别、不做自训练模型、不做 OCR 图片识别。
- 不做逐字硬切分；多字由一次连续笔迹请求交给 ML Kit 处理。

## 关键产品决策（实现前确认）

**D0（内置 vs 插件 + 发布渠道）**：内置 ML Kit 会让主 APK 合并 ML Kit AAR 的 normal 权限（`INTERNET`、`ACCESS_NETWORK_STATE`）以及 WorkManager 相关组件（`WAKE_LOCK`、`RECEIVE_BOOT_COMPLETED`、`FOREGROUND_SERVICE`、`WorkManagerInitializer` 等），且 ML Kit 为专有闭源依赖，可能使 F-Droid 构建不符合渠道要求。参考 Fcitx17 stage0 文档建议主应用只做 UI、ML Kit 放插件 APK。本计划默认**主应用内置**以尽快交付，仅面向含 GMS 的 GitHub Release；若主 APK 不接受这些权限/组件、或必须保留 F-Droid 渠道，则改为插件 provider 方案（AIDL + `plugin/handwriting-mlkit` APK），工作量和发布物增加。Task 0 必须记录合并 manifest、F-Droid/许可影响，并取得用户确认；未确认前不进入 Task 1。

**D1（开关语义）**：`handwriting.enabled` 是持久化的模式开关：开启后非敏感输入会话显示手写窗口，关闭后恢复普通键盘；新输入会话若仍开启且非敏感则进入手写；密码/敏感字段强制键盘；首期不自动进入物理键盘模式。开关在主键盘工具栏“更多”中可见并可关闭。

**D2（返回/多字触发）**：手写窗口是 `SimpleInputWindow`，保留 KawaiiBar 工具栏与“更多”入口，窗口内提供“返回键盘”按钮作为主路径（只临时切回键盘，不改 `enabled`），并提供“关闭手写”按钮（置 `enabled=false`）；系统 Back 只作 best-effort，不承诺一定被 IME 截获。连字采用抬手后空闲 debounce 自动识别（时长由 Task 0 实测确定，初值 600ms，可配置）并提供显式“识别”按钮；不按每笔/每个字切分。

**D3（IME 会话语义/路由）**：新增纯逻辑 `HandwritingWindowRouter`：每次 `onStartInput`/`onStartInputView` 用新鲜 `EditorInfo` 重新判断；`enabled` 且非敏感、非物理键盘、无常用语浮层时进入手写窗口；敏感字段/关闭开关/切到宿主时强制 `KeyboardWindow` 并清空；`onFinishInput`/锁屏/隐藏取消并清理。提交使用 `commitHandwriting(text)`：复用 `InputSessionTracker.current()?.inputSessionId` 作为会话 token，核对同一输入会话 token、非敏感、IC 非空、常用语浮层未激活，返回 Boolean；识别结果迟到时不得提交。

## 架构

```text
StatusAreaWindow（更多）
  └─ Handwriting toggle (AppPrefs.handwriting.enabled)
       └─ InputView/WindowManager
            └─ HandwritingWindow（SimpleInputWindow，同 IME 窗口，无 Activity）
                 ├─ HandwritingCanvas（笔迹显示/采集，Theme，历史触点/帧合并）
                 ├─ HandwritingController（状态机、debounce、单飞串行、代次取消）
                 ├─ HandwritingCandidateBar（候选/提交/清空/撤销/返回/识别）
                 └─ HandwritingBackend
                      └─ MlKitHandwritingBackend（lib:handwriting-mlkit）
                           ├─ RemoteModelManager（模型检查/下载）
                           └─ DigitalInkRecognizer（离线识别）
```

### 关键接口

- `HandwritingLanguage`：首期 `ChineseSimplified("zh-Hani-CN")`，预留 `English`/`Japanese`。
- `HandwritingInkPoint(x: Float, y: Float, t: Long)`、`HandwritingStroke(points)`、`HandwritingInk(strokes, width, height)`（`t` 是自同一识别会话首个点起的毫秒；`WritingArea` 高度取 Task 0 确认的单行书写带高度）。
- `HandwritingCandidate(text: String)`、`HandwritingModelState`（`READY/NOT_DOWNLOADED/DOWNLOADING/FAILED/UNSUPPORTED/GMS_UNAVAILABLE`）、`HandwritingError`（含 `DOWNLOAD_FAILED`/`RECOGNITION_FAILED`/`CANCELLED`/`DISPOSED`）。
- `HandwritingBackend`：`suspend recognize(ink, language)`、`suspend modelState(language)`、`suspend downloadModel(language, wifiOnly)`、`fun close()`；UI/Controller 不依赖 ML Kit 类型。**取消不是中止 ML Kit 底层任务**：取消仅停止等待并丢弃迟到结果；`MlKitHandwritingBackend` 内部用单线程队列串行化实际 ML Kit 调用，出队前校验代次，保证不并发调用 recognizer；`close()` 不在 `recognize` 进行中直接关闭底层资源（等待/忽略回调后释放）。
- `HandwritingInkBuffer`：`beginStroke/addPoint/endStroke/undo/clear/snapshot()`；限制坐标点/采样距离/总点数，`snapshot()` 不接收 language。
- `HandwritingController`：`Idle/Drawing/Recognizing/Candidates/Error/ModelRequired`；注入 `scope`、`backend`、`pauseMs`、`clock`、`language`；单飞 `Mutex`/串行队列，保证同一时刻最多一个真实 `recognize` 在途；请求代次 token；只在空闲/显式识别按钮后识别；保存/隐私/生命周期清理。
- `HandwritingPrivacyPolicy`：接收当前 `EditorInfo` + 新鲜 `CapabilityFlags`，并复用现有 `PhraseEditorKey.isPasswordOrSensitive`/`KawaiiBarComponent` 的密码/敏感判定语义；只使用 `CapabilityFlags.has(CapabilityFlag.Password)`/`has(CapabilityFlag.Sensitive)`（不假设存在 `hasAny`）；扩展 `CapabilityFlags.fromEditorInfo` 对 `TYPE_NUMBER_VARIATION_PASSWORD` 的识别；在 `onStartInputView` 重新计算 flags；敏感时强制退出/清空。验证码/OTP 若未被 App 标记为敏感或未被现有规则覆盖，不保证禁用；此限制写入验收文档，不声称可靠识别。

## 行为约定

- 打开：更多开关打开 → 若当前字段敏感，拒绝并回键盘；若模型 Ready，显示手写窗口；若未下载，显示模型下载状态/按钮；下载失败显示可重试错误，不崩溃、不把笔迹传给宿主。
- 手写：手指/触控笔按下移动实时画线；抬手不立刻清空；停顿 `pauseMs`（Task 0 实测确定，初值 600ms）触发一次识别；显式“识别”按钮可立即提交当前笔迹；新笔迹/撤销/清空会取消旧等待；识别中继续书写不阻塞绘制，但新请求排队串行，不并发启动 native 识别。
- 多字：把当前画布全部 strokes 作为一个 `Ink`；不按单字切分；候选按后端返回顺序展示；点击候选 `service.commitText` 提交，提交后清空画布并回到可继续书写状态。
- 撤销/清空：撤销最后一条 stroke；清空取消在途识别；返回按钮退出到手写前的键盘窗口；无候选/失败保留笔迹以便重试或撤销。
- 切窗/隐藏/锁屏/失焦/服务销毁/敏感字段：取消等待、清空草稿与笔迹、释放或保留后端按策略；模型下载只停止等待（native 下载可能继续完成）；`onWindowHidden` 释放 recognizer，重新显示时重建；`cleanupHandwritingForViewLifecycle(sourceInputView)` 处理 InputView 替换/主题变化/销毁。**生命周期归属**：`HandwritingWindow` 每次 attach 拥有自己的 controller/backend，`onWindowHidden`/`onDetached` 幂等 `release()`；`onWindowShown` 按需创建；服务清理只释放当前窗口，不保留失效 backend。
- 隐私：笔画与候选不写日志/SharedPreferences/Intent/剪贴板；模型下载仅由 Play Services 处理；不新增危险权限；密码字段禁用手写并回退键盘；不把候选写入常用语浮层（打开手写前关闭/拒绝浮层）。
- 性能：不使用 Bitmap；不在落笔中识别；每段笔迹只发一次请求；单飞串行；采样/点数上限；`postInvalidateOnAnimation`/历史触点/帧合并；仅可见时绘制；释放 recognizer；不常驻服务。

## 失败模式

- GMS/Play Services 不可用或模型下载失败：显示明确错误与重试/返回；功能不可用但不影响普通键盘；保留诊断状态，不上传笔迹。
- 模型未下载：不得直接调用识别；显示下载入口。
- 识别超时/异常/取消：丢弃迟到结果（代次校验 + 单飞），保留/清理笔迹按状态决定，不提交文本。
- 进程被杀/旋转/主题切换：窗口重建，清空在途请求与草稿；不恢复未提交笔迹；InputView 替换后旧后端/协程不得再回调。
- 输入框切换为密码/其他应用：立即取消、清空并强制退出/禁用；不复用旧笔迹；`onStartInputView` 重新计算敏感 flags。

## 验收

- 云端 CI：编译、JVM 状态机/模型/隐私/接线测试通过；androidTest 编译（模型下载/仪器测试由设备验收）。
- 目标小米 GMS 设备：模型下载一次；飞行模式离线识别；单字/多字准确率与 p50/p95 延迟；切换开关/键盘返回/撤销/清空/Back/切应用/锁屏/旋转/密码输入框；CPU/电量/内存基线；至少 30 条多字样本；GMS 缺失/下载失败/离线错误路径。
- 已知限制：ML Kit 模型非开源、依赖 GMS 下载；首期仅中文模型；连写准确率随书体和设备性能变化；内置 ML Kit 的 manifest 权限/WorkManager 影响需确认（D0）。
