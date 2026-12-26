# 面板内安全解锁 + 常用语解锁设置页 验收说明（2026-12-26）

分支：`feat/inpanel-unlock-settings`（基于 `origin/master` v0.4.9 `c8bce7c7a`）
范围：仅常用语面板解锁路径、Fcitx 设置“常用语解锁”页与加密会话 TTL/关闭锁定接线；不改 Monica/API、不改数据库 schema、不新增迁移、不新增权限/网络。

## 一、需求与实现

### 1. 面板内安全解锁（密码路径不离开 IME）

- **入口**：`PhraseWindow.onGroupTabClicked`（锁定分组 tab）与 `onUnlockRequested`（锁定页“解锁”按钮）不再启动 `PhraseUnlockActivity`/不弹 `AlertDialog`，改为 `openInlineUnlock(groupId)`。
- **模式推导**（`PhraseInlineUnlockPolicy.modeFor`，复用 `PhraseVaultManager.passwordFallbackState`）：
  - `NOT_CONFIGURED_EMPTY` → `SETUP_PASSWORD`：空组无包装，面板内输入备用密码并需二次输入确认（两轮一致才调用 `initializeWithPassword`；不一致清空两轮并回到首轮提示）；首轮确认键文案为“下一步”，第二轮为“设置并解锁”。
  - `CONFIGURED_FINGERPRINT` / `CONFIGURED_PASSWORD_ONLY` → `PASSWORD`：直接调用 `unlockWithPassword`。
  - `NOT_CONFIGURED_FINGERPRINT`（已有条目且无密码包装）→ `FINGERPRINT_ONLY`：隐藏密码键盘，提示“请先用指纹或锁屏验证解锁，然后在管理页设置备用密码”，提供指纹与“完整解锁页”入口。
- **指纹入口（I3）**：`PhraseInlineUnlockPolicy.showsFingerprint(PhrasePasswordFallbackState)` 定义 `CONFIGURED_FINGERPRINT` 与 `NOT_CONFIGURED_FINGERPRINT` 均显示指纹次要按钮；`Ready.fingerprintAvailable` 由窗口按 fallback 传入，密码仍是面板内主路径（密码模式仍可输入/提交）。
- **完整解锁页出口（I4）**：非 Idle（Opening/Failed/Ready）始终显示“使用完整解锁页”按钮；点击清空缓冲、退出内联状态并启动既有透明 `PhraseUnlockActivity`，用于非 ASCII 密码/需要系统完整解锁的场景。SETUP 提示明确面板键盘仅支持可打印 ASCII，其他字符请使用完整解锁页。密码提交路径本身不启动 Activity，仅指纹/完整解锁页两个次要出口显式启动。
- **安全键盘**：`PhraseUnlockKeyboard` + 纯布局 `PhraseUnlockKeyboardLayout`，自包含于 IME 面板：
  - 默认数字页（初始进入与 `reset()` 后显示 `PhraseUnlockKeyboardLayout.DEFAULT_MODE` = Digits）；仍可切到字母（Shift 切换大小写）/符号页；退格、取消、确认；字符集、自动解锁与两轮确认不变；
  - 覆盖全部 94 个可打印非空白 ASCII 字符（`PhraseUnlockKeyboardLayout.typeableChars()` 与 `33..126` 测试断言一致），不产生空白/控制字符；
  - 按键只回调 `PhraseWindow` → `PhraseInlineUnlockController`，不写 `InputConnection`/不提交文本到当前应用/不拉起系统输入法；
  - 颜色全部取自 `Theme`（`keyboardColor`/`keyBackgroundColor`/`keyTextColor`/`altKey*`/`accentKey*`/`keyPressHighlightColor`/`dividerColor` 边框），圆角/间距/字号为常量，文案全部为双语资源；错误提示使用 `popupBackgroundColor`/`popupTextColor` 主题配对保证对比度。
  - 掩码超过 24 个字符时显示 24 个圆点加省略号（`phrase_inline_mask_ellipsis`），避免长密码撑爆掩码行。
- **页内状态**：`PhraseInlineUnlockUi` 显示标题、加密组名、掩码圆点（只渲染数量）、提示/错误、取消按钮、指纹与“完整解锁页”次要按钮（操作行）与安全键盘；通过 `PhraseUi.showInlineUnlock` 接入现有 `ViewAnimator`（新页 `PAGE_UNLOCK = 4`）。
- **状态机**：`PhraseInlineUnlockController`（纯 JVM）负责输入缓冲 `PhraseUnlockInputBuffer`（上限 64）、本地 `PhrasePasswordPolicy.validate` 校验、提交代次与 token 校验、冷却禁止输入、失败/取消/超时清理与迟到结果隔离。
- **错误/节流**：错误密码按 `passwordThrottleState` 展示剩余次数或冷却秒数并轮询冷却归零；空/过短/非法字符、两次输入不一致（`Mismatch`）、读取超时（`Timeout`）、`PHRASE` 其他 vault 错误分别展示对应双语错误资源；提交中显示“正在验证…”提示。
- **生命周期清理**：取消、成功、失败提交、切换分组、指纹/完整解锁页入口、无操作超时（`INLINE_IDLE_TIMEOUT_MS = 60s`）、`onSessionLocked`（锁屏/后台/切应用/键盘隐藏/焦点丢失等）、`onDetached`（面板卸载/IME 销毁）都会取消在途协程并清零密码缓冲；取消/超时/切换/次要出口会调用 `PhraseVaultManager.lock(groupId)` 锁定在途/已建会话。提交成功后若状态机代次已失效（取消/切换后的迟到结果）则立即 `manager.lock(groupId)`，绝不刷新/展示。
- **Opening 超时/早退（M2）**：`INLINE_LOOKUP_TIMEOUT_MS = 10s` 限制读取解锁方式；超时进入 `Failed(Timeout)` 并显示文案，用户可取消/完整解锁页。分组切换/卸载/外部解锁早退调用 `cancelOpening(token, groupId)`，只取消匹配 token 的 Opening，不误清新一轮状态、不误锁 vault；外部解锁时刷新条目。
- **物理键盘拦截（I5）**：`PhraseInlineUnlockHardwareInputPolicy` 将可打印非空白 ASCII（0x21–0x7E）/DEL·FORWARD_DEL/ENTER·NUMPAD_ENTER 分别映射为输入/退格/提交，其余按键仅消费；`PhraseInlineUnlockHardwareInput` 为进程内单一所有者桥，带生命周期释放回调与已消费 keyCode 跟踪（长按 repeat/迟到 key-up 也消费，`repeatCount > 0` 不重复输入/提交）；`PhraseWindow.onAttached` 注册、`onDetached` 注销，由 Service/InputView 生命周期清理兜底。`FcitxInputMethodService.onKeyDown/onKeyUp` 最前面调用 `dispatch(event)`，返回 true 直接返回 true，绝不进入 `forwardKeyEvent`/Fcitx 引擎/宿主 `InputConnection`。
- **FLAG_SECURE（M4）**：内联解锁激活期间为 Fcitx IME 窗口设置 `FLAG_SECURE`，Idle/取消/成功/卸载时清除；不影响其他窗口或系统截图能力，仅降低 IME 解锁页被截屏/录屏捕获的风险。
- **指纹/完整解锁页入口**：`CONFIGURED_FINGERPRINT` 与 `FINGERPRINT_ONLY` 显示“使用指纹解锁”次要按钮，所有非 Idle 状态显示“使用完整解锁页”按钮；二者调用既有 `launchUnlock` → 透明 `PhraseUnlockActivity`（系统 BiometricPrompt/系统键盘非 ASCII 输入只能经 Activity 完成，无法避免）。面板内密码提交路径（`openInlineUnlock`/`submitInlineUnlock`/`PhraseInlineUnlockUi`/`PhraseUnlockKeyboard`/状态机）不直接启动 Activity、不引用 `AlertDialog`/`InputConnection` 或日志。
- **保留**：`PhraseUnlockActivity` 未修改，继续供 Edit/Search/Manage/Monica 等非面板入口使用；`PhraseActivityContract.unlockIntent` 仍存在。

### 2. Fcitx 设置独立“常用语解锁”页

- **路由/入口**：`SettingsRoute.PhraseUnlock` + `fragment<PhraseUnlockSettingsFragment, PhraseUnlock>`；`MainFragment` 的 Android 分类新增“常用语解锁”入口（图标 `ic_phrase_24`）。
- **页面**：`PhraseUnlockSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().phrase)`，沿用 ManagedPreference 架构自动渲染：
  - `解锁后自动锁定`：`PhraseAutoLockTimeout` 下拉（30 秒 / 1 分钟 / 5 分钟 / 15 分钟，默认 1 分钟；**后续整改见第八节：默认改为“直到熄屏”**），键 `phrase_auto_lock_timeout`；
  - `关闭常用语面板后立即锁定`：开关，默认开启，键 `phrase_lock_on_panel_close`，附关闭后的影响说明；
  - 安全分类：“管理备用密码”真实启动 `PhraseManageActivity`（在管理页选择加密分组设置/修改备用密码）；“锁屏或切换应用时立即锁定”为不可点击的固定展示项（会话控制器始终强制锁定，不可绕过）。
- **持久化与读取**：仅将枚举名与布尔值写入既有默认 `SharedPreferences`；`AppPrefs.Phrase` 注册为 provider 并加入 `syncToDeviceEncryptedStorage`。不保存密码/密钥/DEK/盐。IME 与设置页同进程，`PhraseVaultManager.getInstance` 通过 `timeoutMsProvider` 动态读取 `AppPrefs.getInstance().phrase.autoLockTimeout.getValue().timeoutMs`。
- **TTL 语义**：`PhraseVault` 新增 `timeoutMsProvider: () -> Long`（保留 `timeoutMs: Long` 兼容构造器）；每次 `isUnlocked`/`get`/`remainingTtlMs`/`touch`/`sweepExpired` 按当前设置重新计算。设置变更对当前会话按 `lastActivityMs` 立即生效（缩短可使现有会话立即过期，延长可延长现有会话），新会话直接采用新 TTL；被移除的过期会话不会因延长 TTL 而恢复。`PhraseSessionController.onTimeoutTick` 与面板 `lockWatchJob` 轮询沿用同一 TTL。
- **面板关闭开关**：`PhraseWindow.onDetached` 读取 `lockOnPanelClose`，经 `PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(setting, internalFlowActive)` 决定是否 `lockAll()`；`PhraseSessionController.onPanelClosed(vaultLocked, lockVault)` 在 `lockVault=false` 时走 `lockUiStateOnly`：清理 pending/选择/恢复、通知监听器与清 Monica 待交接秘密，但不丢弃 vault 会话、保留 tracked groups 以让 TTL 到期仍强制锁定。内部 Activity 流程（指纹/管理/搜索等）仍优先保护。
- **强制锁定不变**：有限超时模式下锁屏/熄屏/设备锁定/切应用/后台/服务销毁仍由 `PhraseSessionController` 无条件 `lockAll()`；关闭面板开关只影响正常面板关闭（“直到熄屏”模式见第八节）。

## 二、改动文件

新增（main）：
- `app/src/main/java/org/fcitx/fcitx5/android/data/phrase/PhraseAutoLockTimeout.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInlineUnlock.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUnlockKeyboardLayout.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUnlockKeyboard.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInlineUnlockUi.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInlineUnlockHardwareInputPolicy.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInlineUnlockHardwareInput.kt`
- `app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/PhraseUnlockSettingsFragment.kt`

修改（main）：
- `PhraseVault.kt`（动态 TTL provider + 兼容构造器）
- `PhraseVaultManager.kt`（`getInstance` 注入 AppPrefs TTL provider；KDoc）
- `PhraseSessionController.kt`（`onPanelClosed` 新增 `lockVault`；`lockUiStateOnly`；I2 新增 `restoreTtlMsProvider`/`restoreTtlMsFor` 动态恢复保护 TTL）
- `FcitxInputMethodService.kt`（I2 注入恢复 TTL provider；I5 在 `onKeyDown/onKeyUp` 最前派发内联解锁物理按键；I6 `cleanupPhraseInlineUnlockForViewLifecycle` 在 replace/onDestroy 清理）
- `InputView.kt`（I6 `onDetachedFromWindow` 调用 Service 级生命周期清理）
- `AppPrefs.kt`（`Phrase` 分类、注册、设备加密存储同步）
- `PhraseWindow.kt`（面板内解锁接线、清理、关闭开关；I1 二次确认/失败处理、I3 指纹可用性、I4 完整解锁页出口、I5 物理键盘、I6 释放回调/挂载前无条件清理、M2 超时/早退、M4 FLAG_SECURE）
- `PhraseUi.kt`（解锁页加入状态切换器 + `showInlineUnlock`）
- `SettingsRoute.kt`、`MainFragment.kt`（新设置路由与首页入口）
- `values/strings.xml`、`values-zh-rCN/strings.xml`（26 个新双语键）

新增测试（JVM）：
- `input/phrase/PhraseInlineUnlockControllerTest.kt`（模式映射、状态机/token、缓冲 4–64/字符过滤、SETUP 两轮确认/不一致重置/取消清除、提交/取消/冷却/失败、指纹策略与可用性、Opening 取消、关闭锁定策略、冷却秒数）
- `input/phrase/PhraseUnlockKeyboardLayoutTest.kt`（ASCII 94 字符覆盖、三页切页/功能键、Shift 大小写、无重复）
- `input/phrase/PhraseInlineUnlockHardwareInputPolicyTest.kt`（可打印 ASCII/退格/Enter/非 ASCII/空白/抬起/密码不可用路由策略）
- `input/phrase/PhraseInlineUnlockConsumedKeysTest.kt`（已消费 keyCode 跟踪、长按 repeat、key-up 消费与释放、多键/清理）
- `input/phrase/PhraseSessionRestoreTtlTest.kt`（`restoreTtlMsFor` 纯函数、5/15 分钟延长、动态 provider、过期后不再保护面板关闭）
- `input/phrase/PhraseInlineUnlockWiringTest.kt`（密码路径无 Activity/AlertDialog/InputConnection/日志、指纹/完整解锁页隔离、清理路径、物理键盘拦截与顺序、FLAG_SECURE、Opening 超时/早退、恢复 TTL provider、设置页/路由/首页/偏好键/TTL 接线、字符串双语、无 Room/占位/硬编码颜色）
- `input/phrase/PhraseSessionPanelCloseTest.kt`（lockVault 默认/关闭/内部流程保护、UI 清理、TTL 超时仍锁定）
- `data/phrase/PhraseUnlockSettingsTest.kt`（选项/默认 60s 与 vault 默认一致/资源映射/偏好键）
- `data/phrase/crypto/PhraseVaultDynamicTimeoutTest.kt`（动态 TTL 当前/新会话、缩短过期与 sweep、touch、默认/固定构造器、非正值拒绝）

其他：`.gitignore` 增加 `docs/local/`（本地验收索引，不入 Git）；本文件为验收文档。

## 三、验证记录

- **未在本地运行 Gradle/编译/测试**（遵循任务要求：禁止本地 Gradle/编译，云端 PR 验证）。本机仅做源码/资源静态检查：`git diff` 复核、新增字符串在 `values`/`values-zh-rCN` 各 1 次且非空、新增测试引用的静态锚点存在、新文件无 `TODO(`/`FIXME`/`androidx.room`/`Migration(`/硬编码十六进制颜色/日志调用。
- **本轮复审修复静态检查**：新增 6 个双语键均双语非空；`PhraseInlineUnlockUi`/`PhraseUnlockKeyboard`/`PhraseInlineUnlock.kt`/布局文件无 `PhraseUnlockActivity`/`PhraseActivityContract`/`startActivity`/`AlertDialog`/`InputConnection`/`commitText`/日志引用；wiring 断言（物理键盘顺序、FLAG_SECURE、Opening 超时/取消、恢复 TTL、UI 文案/回调）经脚本模拟全部通过；括号/花括号平衡检查通过。
- **待云端 PR CI 验证**：Kotlin 编译、JVM 单测（上述新增+既有 Phrase 测试）、lint/静态检查、APK 构建（release 签名由仓库 CI 负责）。
- **未验证（需真机手工验收）**：
  - 面板内小键盘在典型/窄屏键盘高度下的实际高度与触控（4 行按键是否舒适、是否被窗口裁剪、横屏/分屏）；
  - IME 不收起、输入连接不被破坏、原键盘/候选/切换窗口无回归；
  - 指纹次要按钮触发系统 BiometricPrompt 的完整返回链路（解锁后恢复分组/条目）；
  - 锁屏/切应用/后台/键盘隐藏/窗口切换/超时/服务销毁下密码缓冲清理的真实时序；
  - 设置页在真实 Fcitx 设置导航中的显示、列表下拉与开关持久化、`syncToDeviceEncryptedStorage` 在 Android N+ 设备上的行为；
  - 实际 TTL 动态变化在面板轮询与 `onTimeoutTick` 中的端到端表现。

## 四、安全残余与已知限制

- **系统指纹弹窗仍存在**：`CONFIGURED_FINGERPRINT`/`FINGERPRINT_ONLY` 的指纹次要按钮与所有模式的“完整解锁页”出口经透明 `PhraseUnlockActivity` 触发系统 UI/BiometricPrompt；密码提交路径本身不启动 Activity/AlertDialog。
- **面板内键盘字符范围与非 ASCII 出口（已接受限制）**：覆盖全部 94 个可打印非空白 ASCII 字符，**不支持任意 Unicode**；若用户先前通过管理页/系统键盘设置了含非 ASCII（如中文）或控制字符的备用密码，面板内/物理键盘无法输入这些字符，需使用“使用完整解锁页”出口（或指纹/管理页修改密码）。该限制经 Lead 复审接受（见第六节），已写入 KDoc/验收说明与 SETUP 提示文案。
- **物理键盘拦截边界**：IME `onKeyDown/onKeyUp` 在内联解锁激活时消费事件，并对已消费 keyCode 的 repeat/key-up 继续消费；系统级组合键/导航键由 Android 框架优先处理，不在本层拦截承诺内；新按键在未激活时由 handler 返回 false 走原引擎路径。
- **FLAG_SECURE 边界**：仅作用于 Fcitx IME 窗口自身且仅解锁期间，不改变其他窗口/系统截图能力；无法防止已授权 root/调试/进程内存转储。
- **内存中的密码字符**：密码提交后缓冲立即清零、局部 `CharArray` 在 `finally` 清零，但 Kotlin/Android GC、字符串拼接（错误文案不含密码）与 IME 进程内存转储仍属平台级残余；不写入 SharedPreferences/日志/Intent/剪贴板。
- **SharedPreferences**：仅保存枚举名/布尔值；`syncToDeviceEncryptedStorage` 同步这些非敏感配置。
- **节流/冷却状态**：仍为进程内 `PhrasePasswordThrottle`（既有实现），进程重启重置；未改变既有安全模型。
- **无真机/无输入法手势与软键盘验证**：所有 UI 高度、触控、IME 窗口动画与系统指纹交互均待真机验收。

## 五、Lead 复审修复清单（I1–I6 / M1–M6）

- **I1 空组设置密码二次确认**：`Ready.confirming` + 控制器独立确认缓冲 `setupPasswordBuffer`；首轮通过策略后暂存并进入确认阶段（确认键“下一步”），第二轮逐字符比较；不一致清空两轮、回到首轮并提示 `Mismatch`；一致才提交；取消/失败/重开/成功均清零确认缓冲。
- **I2 动态恢复保护 TTL**：`PhraseSessionController.restoreTtlMsProvider` + `restoreTtlMsFor(autoLockTimeoutMs) = max(60s, autoLock TTL)`；`pruneExpiredRestore` 动态读取；IME 服务注入基于 `AppPrefs.phrase.autoLockTimeout` 的 provider；更新 60 秒相关 KDoc。
- **I3 指纹入口**：`showsFingerprint(fallback)` 对 `CONFIGURED_FINGERPRINT`/`NOT_CONFIGURED_FINGERPRINT` 为 true；`Ready.fingerprintAvailable` 由窗口按 fallback 传入并在 UI/处理器使用；密码主路径保留。
- **I4 非 ASCII 明确出口**：新增“使用完整解锁页”按钮（非 Idle 始终显示，操作行含指纹按钮）；SETUP 提示改为 ASCII 限制说明；`onInlineFullUnlockRequested` 走既有 `launchUnlock`；更新 KDoc/文档中“完全隔离”旧表述。
- **I5 物理键盘拦截**：新增纯策略 `PhraseInlineUnlockHardwareInputPolicy` 与进程内桥 `PhraseInlineUnlockHardwareInput`；`PhraseWindow` 注册/注销/处理，`FcitxInputMethodService.onKeyDown/onKeyUp` 最前面消费；新增策略单测与接线测试断言。
- **M1 掩码 24+**：超过 24 圆点追加省略号文案。
- **M2 Opening 超时/早退**：`INLINE_LOOKUP_TIMEOUT_MS` + `withTimeoutOrNull` → `Failed(Timeout)`；`cancelOpening(token, groupId)` 用于切换/卸载/外部解锁早退；外部解锁刷新条目。
- **M3 对比度**：按键增加 `dividerColor` 主题边框；错误提示改为 `popupBackgroundColor`/`popupTextColor` 圆角样式。
- **M4 FLAG_SECURE**：`updateInlineUnlockWindowSecurity` 激活时加 flags、Idle/放弃/卸载时无条件清除；不再依赖窗口实例布尔标记。
- **M5 旧测试/文案**：更新指纹/完整解锁页隔离测试与 KDoc，保留既有 Activity 接线测试；`PhraseFillWiringTest` 旧断言已在上一提交修复。
- **M6 提交中状态**：`Ready.submitting` 显示 `phrase_inline_verifying`（“正在验证…”）；SETUP 第二轮/提交中确认键保持“设置并解锁”，不退回“下一步”。
- **I6 生命周期清理**：新增 Service 级 `cleanupPhraseInlineUnlockForViewLifecycle`：无条件 `PhraseInlineUnlockHardwareInput.releaseActive()` 调用旧 `PhraseWindow` 释放回调（注销锁监听、取消全部协程、`abandonInlineUnlock(lockGroup = true)` 清零密码缓冲并锁组、清空明文引用/关闭对话框），并**无条件**清除 IME 窗口 `FLAG_SECURE`。调用点：`InputView.onDetachedFromWindow`（带 `this` 当前视图校验，避免迟到旧视图误清新状态）、`replaceInputView`（新建前）、`onDestroy`、`PhraseWindow.onAttached`（挂载/注册前无条件清理）。旧 `PhraseWindow` 释放回调通过 `PhraseInlineUnlockHardwareInput.register(..., onRelease = ...)` 注册，不依赖 `onDetached`。新增 wiring 静态测试覆盖替换/清理顺序与释放路径。
- **I5 key-up/长按边界**：`PhraseInlineUnlockConsumedKeys` 记录已消费 keyCode；`dispatch` 在调用 handler 前先消费已跟踪按键的 repeat down/up 并在 ACTION_UP 释放，`releaseActive`/`unregister` 保留跟踪集合，确保 Enter 提交后回到 Idle 或视图替换后的 key-up 不转发给宿主应用；handler 只路由 `repeatCount == 0` 的首次 ACTION_DOWN。
- **默认 fingerprintAvailable KDoc**：明确默认仅按 mode（`FINGERPRINT_ONLY`）推导；`CONFIGURED_FINGERPRINT` 映射为 PASSWORD 时必须由窗口按 fallback 显式传入 true；更新策略/状态/ready KDoc。
- **旧 60s KDoc**：`PhraseVaultPolicy`、`PhraseAppBackgroundObserver` 等会话 TTL 注释统一为“默认 60 秒，实际由设置动态决定”；pending handle 固定 60 秒语义保持不变并保留说明。
- **仍未验证**：与第三节相同，需云端 CI 与真机验收（新增物理键盘路由/长按 key-up/FLAG_SECURE/生命周期清理/两轮确认/完整解锁页/动态恢复 TTL 端到端）。

## 六、验收结论与已接受限制

- **验收结论（复审后）**：I1–I6 与 M1–M6 修复均已完成；面板内密码主路径不启动 Activity/AlertDialog，指纹与“完整解锁页”为显式次要出口；物理键盘在内联解锁期间由 IME 消费，长按 repeat 与 key-up 通过已消费 keyCode 跟踪避免转发；InputView 卸载/替换、Service 销毁与窗口挂载均经 Service 级生命周期清理桥、解锁状态与 FLAG_SECURE。代码已 push，待云端 CI 重跑与真机验收。
- **已接受限制（I4，经 Lead 复审接受）**：面板内安全键盘与物理键盘仅支持可打印非空白 ASCII（`0x21..0x7E`），**不支持任意 Unicode**。含非 ASCII（如中文）或其他非面板可输入字符的备用密码，必须使用“使用完整解锁页”出口（既有透明 Activity + 系统键盘）、指纹（如已配置）或管理页修改密码。该限制已在 KDoc、SETUP 提示文案与验收文档中明确记录，不声称面板内可输入任意 Unicode；后续如需支持面板内非 ASCII 输入应另立需求。
- **其余残余**见第四节（系统指纹/完整解锁页 Activity、内存残余、节流状态、IME 窗口 FLAG_SECURE 仅保护本轮 IME 窗口等）。

## 七、回退

- 本分支改动集中在常用语模块与设置页；可通过 revert 本次提交回退到 v0.4.9 行为（面板恢复为启动 `PhraseUnlockActivity`，TTL 固定 60 秒，移除设置页入口与偏好项；无数据库/Room 迁移需要回滚）。

## 八、2026-12-26 后续整改：自适应键盘与“直到熄屏”（分支 `fix/unlock-adaptive-screen-off`）

用户真机截图反馈：面板内解锁键盘按键被上下裁切、行高太小、底部大块空白、“使用完整解锁页”按钮布局不合理；并要求按键随 IME 键盘高度自适应缩放、发布说明排版改进、解锁一次直到熄屏才锁定。

### 1. 自适应安全键盘

- **纯 JVM 尺寸计算**：新增 `input/phrase/PhraseUnlockKeyboardMetrics.kt`：
  - `PhraseUnlockKeyboardSizing.compute` 按当前可用高度计算行高、普通/功能键字号（sp，按 `scaledDensity` 换算）、按键圆角、边框、键盘内边距、行间距、按键外边距与文字内边距；字号/行高/圆角均有可读/可见最小值，高度不足时返回 `degraded = true` 的最小尺寸；
  - 主题按键配置（`ThemeManager.prefs` 的 `keyRadius`、`keyHorizontalMargin*`、`keyVerticalMargin*`）作为圆角/间距上限，与现有键盘视觉一致；
  - `PhraseInlineUnlockLayoutSizing.keyboardHeightPx` 按 `max(面板高度 - 标题/提示等占用, 键盘最小高度)` 分配键盘高度。
- **键盘视图**（`PhraseUnlockKeyboard`）：根视图在 `onSizeChanged`（IME 键盘高度设置、旋转、分屏）重新计算并应用自适应尺寸；按键改用项目 `AutoScaleTextView`（`Mode.Proportional`）等比缩放，长功能键文案（如“设置并解锁”/“Set and unlock”）不裁切；去除固定 18sp/13sp、固定圆角/固定间距硬编码。
- **解锁页布局**（`PhraseInlineUnlockUi`）：
  - 根视图改为 `ScrollView(fillViewport = true)`，内容竖直排列；
  - “使用完整解锁页”移入标题栏紧凑按钮，指纹按钮改为标题栏下方紧凑次要行（仅可用时显示）；不再有键盘下方按钮行与底部大块空白；
  - 键盘显示时由布局监听按面板剩余高度铺满；面板高度不足时键盘保持最小可用高度、页面可滚动查看，不重叠不裁字；键盘隐藏时用占位视图撑满面板；
  - 除根/内容容器外，额外监听标题、指纹行、掩码、提示、错误等 chrome 子视图的布局变化，并在 `showMask/showHint/showError/showKeyboard/showFingerprint/showFullUnlock` 后调度重算：修复 `ScrollView(fillViewport)` 把 content 撑到视口高度时长提示变短提示不触发 content 边界变化、底部空白残留的问题；
  - 标题栏紧凑按钮最小触控目标 `ACTION_TOUCH_TARGET_DP = 40dp`（`minimumWidth/minimumHeight`），视觉仍为 12sp 紧凑按钮，点击区落在 32–48dp 范围；
  - 键盘行数由 `PhraseUnlockKeyboardLayout.rowCount(mode)` 传入 `minimumHeightPx/compute`：字母/数字页 4 行、符号页 3 行；`ROW_COUNT = 4` 定义为默认/最大行数，布局测试断言各页 `rowCount(mode) == rows(mode).size`、字母/数字页与最大值等于 `ROW_COUNT`；`PhraseInlineUnlockUi` 的最小高度读取 `keyboard.currentRowCount`（按当前页，Symbols 不按 4 行高估），切页/重置由 `onModeChanged` 触发重算，键盘 `rebuild()` 同时按当前页与当前高度刷新 metrics；`minimumRowGapPx` 公开并与行数线性测试共用同一公式（每增一行增加“最小行高 + 最小行间距”）。
- **纯 JVM 测试**：`input/phrase/PhraseUnlockKeyboardMetricsTest.kt`（最小高度/最小尺寸、高度充足比例缩放、略小高度不裁切、不足降级、字体缩放、圆角主题上限、单调性、行数线性/行数一致性、键盘高度分配）；`PhraseUnlockKeyboardLayoutTest` 断言各页行数与真实 `rows.size` 及 `ROW_COUNT` 默认/最大值一致；wiring 测试补充自适应组件/主题配置/滚动兜底/完整解锁页位置/chrome 布局监听/触控目标/行数来源与当前页最小高度静态断言。
- **未验证（真机）**：典型/极小屏幕与横屏/分屏/大字体下键盘实际观感与触控、`ScrollView` 与 IME 面板手势是否冲突、滚动后按键可达性、键盘高度设置变更/旋转时重新布局时序；需真机手工验收。

### 2. 解锁直到熄屏

- **设置模型**（`PhraseAutoLockTimeout`）：新增 `UNTIL_SCREEN_OFF`（`timeoutMs = PhraseVaultPolicy.NO_TIMEOUT_MS = Long.MAX_VALUE`）并设为默认；保留 30 秒/1 分钟/5 分钟/15 分钟。`PhraseVaultPolicy.remainingTtlMs` 对无限值恒返回正值，`sweepExpired`/`onTimeoutTick` 不会因时间到期锁定；`shouldLockOnEvent(event, timeoutMs)` 在无限模式仅熄屏/设备锁屏/用户主动锁定为 true（面板关闭/IME 隐藏为 false）。
- **控制器策略**（`PhraseSessionLockPolicy`）：`shouldLockVault` 在“直到熄屏”下仅 `SCREEN_OFF`/`DEVICE_LOCKED`/`SERVICE_DESTROYED` 丢弃 vault 会话；`PANEL_CLOSED`/`KEYBOARD_HIDDEN`/`APP_BACKGROUNDED`/`FOCUS_LOST`/`INPUT_UNBOUND`/`TIMEOUT`/`ACTIVITY_TARGET_MISMATCH`/`RESTORE_EXPIRED`/`APP_SWITCHED`/`SELF_APP_INPUT`/`UNSUPPORTED_INPUT_TARGET` 只走 `lockUiStateOnly`（清理 pending/恢复/选择与界面明文、不调用 `vault.lockAll()`）。其他超时模式保持所有事件锁定。
- **通知与窗口状态（C1）**：`PhraseSessionController.addLockListener` 回调改为 `(PhraseLockReason, vaultLocked: Boolean)`；`lockUiStateOnly` 通知 `vaultLocked=false`，真正 `lockAll` 路径通知 `true`。`PhraseWindow.onSessionLocked(reason, vaultWasLocked)` 不再假设 vault 已锁：按 `vaultManager.isUnlocked(selected.id)` 与 `PhraseSessionLockPolicy.shouldMarkEncryptedGroupLocked` 决定是否显示锁定页，仍解锁的加密分组重新 `refresh()` 条目；`MonicaBridgeSession.clearAll()` 仅在 `PhraseSessionLockPolicy.shouldForceClearSecrets(reason)`（熄屏/设备锁屏/服务销毁）时调用，其他原因保留控制器已设置的外部授权握手（服务与窗口共用该判定）。`lockUiStateOnly` 在非内部 Activity 流程/非外部授权期间调用 `vault.cancelPendingUnlocks()`，避免 pending 解锁上下文随 UI 离开继续存活；内部流程/外部授权期间保留 pending（见安全残余）。
- **面板关闭**：`PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose` 增加 `autoLockTimeout` 参数并委托 `PhraseSessionLockPolicy.effectiveLockOnPanelClose` 收敛重复策略；`PhraseWindow.onDetached` 传入设置实时值，“直到熄屏”下不调用 `lockAll()`（仅 `cancelUnlock()` 清 pending + UI 状态清理）。
- **恢复保护 TTL**：`PhraseSessionController.restoreTtlMsFor` 对无限 TTL 收敛回基础 60 秒，避免内部 Activity 恢复保护永不过期。
- **设置页**：`AppPrefs.Phrase` 的自动锁定默认改为 `UNTIL_SCREEN_OFF`；“关闭常用语面板后立即锁定”通过 `enableUiOn` 在“直到熄屏”下禁用并在摘要中说明被忽略；`PhraseUnlockSettingsFragment` 的固定安全提示标题/摘要按当前模式动态切换（直到熄屏仅熄屏/锁屏等锁定；其他模式含切换应用/面板关闭/TTL 到期）。
- **服务接线**：`FcitxInputMethodService` 向 `PhraseSessionController` 注入 `autoLockTimeoutProvider`（读取 `AppPrefs.phrase.autoLockTimeout`）。
- **测试**：`PhraseUnlockSettingsTest`（新选项/默认/无限/有限回归/文案资源）、`PhraseVaultDynamicTimeoutTest`（无限 TTL 不因时间过期、默认设置经 provider、有限与无限切换）、`PhraseVaultPolicyTest`（无限事件策略/剩余 TTL）、`PhraseSessionControllerTest`（直到熄屏下仅安全事件锁定、切应用/后台不锁、timeout tick 不锁、有限模式回归、策略映射、`vaultLocked=false/true` 通知、pending 清理与活动流程/外部授权保留、强制清理/UI 锁定态策略）、`PhraseSessionPanelCloseTest`（直到熄屏禁用面板关闭锁定、lockVault=false 清 pending）、`PhraseSessionRestoreTtlTest`（无限 TTL 收敛回 60 秒）、wiring 测试（AppPrefs/设置页/服务注入/策略/窗口通知分支/`clearAll` 守卫/chrome 布局监听/触控目标/行数来源静态接线）。
- **安全残余（用户显式选择或默认接受）**：选择“直到熄屏”后，设备未熄屏期间解锁会话（DEK）一直保留在进程内存中；他人在设备已解锁状态下可直接访问加密分组内容，应用进后台/切应用也不会清掉会话（清理界面明文、待填充状态与未被内部流程/外部授权保护的 pending 解锁上下文）。该模式不改变其他超时选项的原有安全行为；如设备借出/共享场景需更短锁定，请手动选择 30 秒/1/5/15 分钟。显式锁定以 `PhraseVaultManager.lockAll()` 为准；`PhraseVaultManager.cancelUnlock()` **只丢弃 pending 解锁上下文**（Cipher/handle），不会锁定已解锁会话，不构成锁定事件。UI-only 清理在非内部 Activity 流程/非外部授权期间会调用 `cancelPendingUnlocks()`；若内部流程或外部授权握手正在进行而保留 pending，该 pending 解锁上下文最多残留至既有 60 秒 TTL（或流程结束），这是避免取消正在使用的外部授权/解锁 handle 的残余风险。
- **未验证（真机）**：熄屏广播、Keyguard 锁定、切应用/后台、面板关闭、服务销毁在真实系统上的时序与设置切换即时生效；默认“直到熄屏”下的长期会话与界面重载、键盘隐藏/切应用后的面板重新显示（条目 refresh 与锁定页判定）；大字体/极小高度/长提示转短提示后的真实布局与 40dp 触控目标手感。

### 3. 发布说明排版（`scripts/auto_release.py`）

- 每个提交的中文 `ZH:` 行不再合并成一整行：单条 ZH 行保持 `中文：...` 嵌套 bullet，多条 ZH 行拆成多个独立 bullet；发布说明与 CHANGELOG 均按 新增/变更/修复 等分节；标题与列表间补空行。
- `scripts/test_auto_release.py` 增加多条 ZH 行拆分与渲染断言，并通过 `python3 scripts/test_auto_release.py` 验证。
- README 增加 Release notes 格式模板说明；不修改已发布 tag、`VERSION` 或自动发布策略。
