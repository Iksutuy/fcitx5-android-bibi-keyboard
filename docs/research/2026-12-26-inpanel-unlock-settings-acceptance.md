# 面板内安全解锁 + 常用语解锁设置页 验收说明（2026-12-26）

分支：`feat/inpanel-unlock-settings`（基于 `origin/master` v0.4.9 `c8bce7c7a`）
范围：仅常用语面板解锁路径、Fcitx 设置“常用语解锁”页与加密会话 TTL/关闭锁定接线；不改 Monica/API、不改数据库 schema、不新增迁移、不新增权限/网络。

## 一、需求与实现

### 1. 面板内安全解锁（密码路径不离开 IME）

- **入口**：`PhraseWindow.onGroupTabClicked`（锁定分组 tab）与 `onUnlockRequested`（锁定页“解锁”按钮）不再启动 `PhraseUnlockActivity`/不弹 `AlertDialog`，改为 `openInlineUnlock(groupId)`。
- **模式推导**（`PhraseInlineUnlockPolicy.modeFor`，复用 `PhraseVaultManager.passwordFallbackState`）：
  - `NOT_CONFIGURED_EMPTY` → `SETUP_PASSWORD`：空组无包装，面板内输入备用密码并调用 `initializeWithPassword`（“设置并解锁”）。
  - `CONFIGURED_FINGERPRINT` / `CONFIGURED_PASSWORD_ONLY` → `PASSWORD`：直接调用 `unlockWithPassword`。
  - `NOT_CONFIGURED_FINGERPRINT`（已有条目且无密码包装）→ `FINGERPRINT_ONLY`：隐藏密码键盘，提示“请先用指纹或锁屏验证解锁，然后在管理页设置备用密码”，仅提供指纹次要按钮。
- **安全键盘**：`PhraseUnlockKeyboard` + 纯布局 `PhraseUnlockKeyboardLayout`，自包含于 IME 面板：
  - 字母（Shift 切换大小写）/数字/符号三页切换、退格、取消、确认；
  - 覆盖全部 94 个可打印非空白 ASCII 字符（`PhraseUnlockKeyboardLayout.typeableChars()` 与 `33..126` 测试断言一致），不产生空白/控制字符；
  - 按键只回调 `PhraseWindow` → `PhraseInlineUnlockController`，不写 `InputConnection`/不提交文本到当前应用/不拉起系统输入法；
  - 颜色全部取自 `Theme`（`keyboardColor`/`keyBackgroundColor`/`keyTextColor`/`altKey*`/`accentKey*`/`keyPressHighlightColor`），圆角/间距/字号为常量，文案全部为双语资源。
- **页内状态**：`PhraseInlineUnlockUi` 显示标题、加密组名、掩码圆点（只渲染数量）、提示/错误、取消按钮、可选指纹次要按钮与安全键盘；通过 `PhraseUi.showInlineUnlock` 接入现有 `ViewAnimator`（新页 `PAGE_UNLOCK = 4`）。
- **状态机**：`PhraseInlineUnlockController`（纯 JVM）负责输入缓冲 `PhraseUnlockInputBuffer`（上限 64）、本地 `PhrasePasswordPolicy.validate` 校验、提交代次与 token 校验、冷却禁止输入、失败/取消/超时清理与迟到结果隔离。
- **错误/节流**：错误密码按 `passwordThrottleState` 展示剩余次数或冷却秒数并轮询冷却归零；空/过短/非法字符、`PHRASE` 其他 vault 错误分别展示既有双语错误资源。
- **生命周期清理**：取消、成功、失败提交、切换分组、指纹入口、无操作超时（`INLINE_IDLE_TIMEOUT_MS = 60s`）、`onSessionLocked`（锁屏/后台/切应用/键盘隐藏/焦点丢失等）、`onDetached`（面板卸载/IME 销毁）都会取消在途协程并清零密码缓冲；取消/超时/切换/指纹入口会调用 `PhraseVaultManager.lock(groupId)` 锁定在途/已建会话。提交成功后若状态机代次已失效（取消/切换后的迟到结果）则立即 `manager.lock(groupId)`，绝不刷新/展示。
- **指纹入口**：仅 `FINGERPRINT_ONLY` 模式显示“使用指纹解锁”次要按钮，调用既有 `launchUnlock` → 透明 `PhraseUnlockActivity`（系统 BiometricPrompt 只能经 Activity/系统弹窗，无法避免）。密码路径（`openInlineUnlock`/`submitInlineUnlock`/`PhraseInlineUnlockUi`/`PhraseUnlockKeyboard`/状态机）不引用 Activity、`AlertDialog`、`InputConnection` 或日志。
- **保留**：`PhraseUnlockActivity` 未修改，继续供 Edit/Search/Manage/Monica 等非面板入口使用；`PhraseActivityContract.unlockIntent` 仍存在。

### 2. Fcitx 设置独立“常用语解锁”页

- **路由/入口**：`SettingsRoute.PhraseUnlock` + `fragment<PhraseUnlockSettingsFragment, PhraseUnlock>`；`MainFragment` 的 Android 分类新增“常用语解锁”入口（图标 `ic_phrase_24`）。
- **页面**：`PhraseUnlockSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().phrase)`，沿用 ManagedPreference 架构自动渲染：
  - `解锁后自动锁定`：`PhraseAutoLockTimeout` 下拉（30 秒 / 1 分钟 / 5 分钟 / 15 分钟，默认 1 分钟），键 `phrase_auto_lock_timeout`；
  - `关闭常用语面板后立即锁定`：开关，默认开启，键 `phrase_lock_on_panel_close`，附关闭后的影响说明；
  - 安全分类：“管理备用密码”真实启动 `PhraseManageActivity`（在管理页选择加密分组设置/修改备用密码）；“锁屏或切换应用时立即锁定”为不可点击的固定展示项（会话控制器始终强制锁定，不可绕过）。
- **持久化与读取**：仅将枚举名与布尔值写入既有默认 `SharedPreferences`；`AppPrefs.Phrase` 注册为 provider 并加入 `syncToDeviceEncryptedStorage`。不保存密码/密钥/DEK/盐。IME 与设置页同进程，`PhraseVaultManager.getInstance` 通过 `timeoutMsProvider` 动态读取 `AppPrefs.getInstance().phrase.autoLockTimeout.getValue().timeoutMs`。
- **TTL 语义**：`PhraseVault` 新增 `timeoutMsProvider: () -> Long`（保留 `timeoutMs: Long` 兼容构造器）；每次 `isUnlocked`/`get`/`remainingTtlMs`/`touch`/`sweepExpired` 按当前设置重新计算。设置变更对当前会话按 `lastActivityMs` 立即生效（缩短可使现有会话立即过期，延长可延长现有会话），新会话直接采用新 TTL；被移除的过期会话不会因延长 TTL 而恢复。`PhraseSessionController.onTimeoutTick` 与面板 `lockWatchJob` 轮询沿用同一 TTL。
- **面板关闭开关**：`PhraseWindow.onDetached` 读取 `lockOnPanelClose`，经 `PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(setting, internalFlowActive)` 决定是否 `lockAll()`；`PhraseSessionController.onPanelClosed(vaultLocked, lockVault)` 在 `lockVault=false` 时走 `lockUiStateOnly`：清理 pending/选择/恢复、通知监听器与清 Monica 待交接秘密，但不丢弃 vault 会话、保留 tracked groups 以让 TTL 到期仍强制锁定。内部 Activity 流程（指纹/管理/搜索等）仍优先保护。
- **强制锁定不变**：锁屏/熄屏/设备锁定/切应用/后台/服务销毁仍由 `PhraseSessionController` 无条件 `lockAll()`；关闭面板开关只影响正常面板关闭。

## 二、改动文件

新增（main）：
- `app/src/main/java/org/fcitx/fcitx5/android/data/phrase/PhraseAutoLockTimeout.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInlineUnlock.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUnlockKeyboardLayout.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUnlockKeyboard.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInlineUnlockUi.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/PhraseUnlockSettingsFragment.kt`

修改（main）：
- `PhraseVault.kt`（动态 TTL provider + 兼容构造器）
- `PhraseVaultManager.kt`（`getInstance` 注入 AppPrefs TTL provider；KDoc）
- `PhraseSessionController.kt`（`onPanelClosed` 新增 `lockVault`；`lockUiStateOnly`）
- `AppPrefs.kt`（`Phrase` 分类、注册、设备加密存储同步）
- `PhraseWindow.kt`（面板内解锁接线、清理、关闭开关）
- `PhraseUi.kt`（解锁页加入状态切换器 + `showInlineUnlock`）
- `SettingsRoute.kt`、`MainFragment.kt`（新设置路由与首页入口）
- `values/strings.xml`、`values-zh-rCN/strings.xml`（20 个新双语键）

新增测试（JVM）：
- `input/phrase/PhraseInlineUnlockControllerTest.kt`（模式映射、状态机/token、缓冲 4–64/字符过滤、提交/取消/冷却/失败、指纹隔离、关闭锁定策略、冷却秒数）
- `input/phrase/PhraseUnlockKeyboardLayoutTest.kt`（ASCII 94 字符覆盖、三页切页/功能键、Shift 大小写、无重复）
- `input/phrase/PhraseInlineUnlockWiringTest.kt`（面板内密码路径无 Activity/AlertDialog/InputConnection/日志、指纹隔离、清理路径、设置页/路由/首页/偏好键/TTL 接线、字符串双语、无 Room/占位/硬编码颜色）
- `input/phrase/PhraseSessionPanelCloseTest.kt`（lockVault 默认/关闭/内部流程保护、UI 清理、TTL 超时仍锁定）
- `data/phrase/PhraseUnlockSettingsTest.kt`（选项/默认 60s 与 vault 默认一致/资源映射/偏好键）
- `data/phrase/crypto/PhraseVaultDynamicTimeoutTest.kt`（动态 TTL 当前/新会话、缩短过期与 sweep、touch、默认/固定构造器、非正值拒绝）

其他：`.gitignore` 增加 `docs/local/`（本地验收索引，不入 Git）；本文件为验收文档。

## 三、验证记录

- **未在本地运行 Gradle/编译/测试**（遵循任务要求：禁止本地 Gradle/编译，云端 PR 验证）。本机仅做源码/资源静态检查：`git diff` 复核、新增字符串在 `values`/`values-zh-rCN` 各 1 次且非空、新增测试引用的静态锚点存在、新文件无 `TODO(`/`FIXME`/`androidx.room`/`Migration(`/硬编码十六进制颜色/日志调用。
- **待云端 PR CI 验证**：Kotlin 编译、JVM 单测（上述新增+既有 Phrase 测试）、lint/静态检查、APK 构建（release 签名由仓库 CI 负责）。
- **未验证（需真机手工验收）**：
  - 面板内小键盘在典型/窄屏键盘高度下的实际高度与触控（4 行按键是否舒适、是否被窗口裁剪、横屏/分屏）；
  - IME 不收起、输入连接不被破坏、原键盘/候选/切换窗口无回归；
  - 指纹次要按钮触发系统 BiometricPrompt 的完整返回链路（解锁后恢复分组/条目）；
  - 锁屏/切应用/后台/键盘隐藏/窗口切换/超时/服务销毁下密码缓冲清理的真实时序；
  - 设置页在真实 Fcitx 设置导航中的显示、列表下拉与开关持久化、`syncToDeviceEncryptedStorage` 在 Android N+ 设备上的行为；
  - 实际 TTL 动态变化在面板轮询与 `onTimeoutTick` 中的端到端表现。

## 四、安全残余与已知限制

- **系统指纹弹窗仍存在**：`FINGERPRINT_ONLY` 的指纹次要按钮经透明 `PhraseUnlockActivity` 触发 `BiometricPrompt`，系统 UI/Activity 无法避免；密码输入路径不使用 Activity/AlertDialog。
- **面板内键盘字符范围**：覆盖全部 94 个可打印非空白 ASCII 字符；若用户先前通过管理页/系统键盘设置了含非 ASCII（如中文）或控制字符的备用密码，面板内键盘无法输入这些字符，需改用指纹/系统验证或管理页修改密码。该限制已写入 KDoc/验收说明。
- **内存中的密码字符**：密码提交后缓冲立即清零、局部 `CharArray` 在 `finally` 清零，但 Kotlin/Android GC、字符串拼接（错误文案不含密码）与 IME 进程内存转储仍属平台级残余；不写入 SharedPreferences/日志/Intent/剪贴板。
- **SharedPreferences**：仅保存枚举名/布尔值；`syncToDeviceEncryptedStorage` 同步这些非敏感配置。
- **节流/冷却状态**：仍为进程内 `PhrasePasswordThrottle`（既有实现），进程重启重置；未改变既有安全模型。
- **无真机/无输入法手势与软键盘验证**：所有 UI 高度、触控、IME 窗口动画与系统指纹交互均待真机验收。

## 五、回退

- 本分支改动集中在常用语模块与设置页；可通过 revert 本次提交回退到 v0.4.9 行为（面板恢复为启动 `PhraseUnlockActivity`，TTL 固定 60 秒，移除设置页入口与偏好项；无数据库/Room 迁移需要回滚）。
