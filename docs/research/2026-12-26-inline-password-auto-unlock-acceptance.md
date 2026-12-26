# 面板内“输入完整密码自动解锁”验收说明（2026-12-26）

分支：`fix/auto-submit-correct-password`（基于 `origin/master` v0.4.11 `a80276050`）
范围：仅常用语面板内解锁的输入/提交流程、备用密码长度 UX 元数据与提示文案；不改 Monica/API、不改 Room schema、不新增迁移、不新增权限/网络、不改指纹/完整解锁页路径。

## 一、需求与实现

### 1. 已知密码长度自动提交

- **长度元数据**：新增非敏感 UX 元数据存储 `PhrasePasswordLengthStore`（实现 `SharedPreferencesPhrasePasswordLengthStore`，独立文件 `phrase_unlock_metadata`，每分组一个 `password_length_<groupId>` 整型键）。**只保存 4–64 的密码 Unicode 码点数**（用 `Character.codePointCount`，与密码策略一致），不保存密码、哈希、盐、密钥或密文；不写 Room、不新增迁移。该 SharedPreferences 文件已加入 `full_backup_content.xml` 与 `data_extraction_rules.xml`（cloud backup + device transfer）排除，不随备份/迁移恢复。
- **记录/清理时机**（集中在 `PhraseVaultManager`，失败不影响解锁/改密结果）：
  - `initializeWithPassword`（空组初始化）在 `initializePasswordWrap` 写库成功后、`ensureActive()` 取消检查之前记录长度；
  - `setPasswordFallback`（设置/修改备用密码）在 `savePasswordWrap` 写库成功后、`ensureActive()` 取消检查之前记录/覆盖长度（写库后取消也不会残留旧长度）；
  - `unlockWithPassword` 成功后记录该次密码长度（用于旧密码兼容与异常元数据自愈）；
  - `clearPasswordFallback` 成功清除密码包装后清理长度；
  - 记录异常时尽力 `clear(groupId)` 清理旧值（不保留过期长度）；清理也失败时仅退化为手动提交，不影响解锁/改密结果。
- **读取**：`PhraseVaultManager.passwordLengthHint(groupId)` 只读元数据，读取异常/缺失/越界/非 Int 类型统一返回 null；面板打开时与 `passwordFallbackState` 同在 IO 线程读取。
- **自动提交判定**（纯状态机 `PhraseInlineUnlockController.autoSubmitIfLengthReached()`）：
  - 仅 `PASSWORD` 模式且 `Ready.expectedPasswordLength` 通过 4–64 范围校验；
  - 输入缓冲字符数**恰好等于**该长度时调用现有 `submit()` 一次；
  - `submit()` 进入 `submitting` 并清空缓冲，重复检查/继续输入均被拒绝，不会重复 KDF 或重复计失败；
  - 输入达到长度前的前缀不调用 `submit()`、不设置失败提示、不计失败次数；退格在达到长度前仍可改错；
  - **失败/disarm**：`completeFailure` 将 `expectedPasswordLength` 置空并切回手动解锁提示；元数据偏短导致自动提交错误前缀后只失败一次，用户可继续输入完整密码手动解锁，不会在缓冲清空后再次到该长度又自动提交并累计失败/冷却；
  - **偏长元数据/disarm**：手动提交的缓冲长度与 `expectedPasswordLength` 不一致时，`submit()` 在进入提交前立即解除自动提交，UI 不再显示“将自动解锁”；元数据偏长时用户输入实际长度后点“解锁”，失败/成功后按手动路径处理；
  - 成功解锁后 `unlockWithPassword` 会按实际密码长度重新记录元数据（自愈）；
  - 冷却、提交中、取消、切换分组都由既有 `cooldownRemainingMs`/`submitting`/`generation`/`attemptId` 防护，不重复提交、不接受迟到结果。
- **两条键盘路径统一**：屏幕安全键盘回调与物理键盘 `PhraseInlineHardwareAction.Input` 都进入 `PhraseWindow.onInlineCharacter`，该函数在确认 `vaultManager != null` 后输入并调用 `autoSubmitIfLengthReached()`，命中则走既有 `submitInlineUnlock(...)`（同一 `unlockWithPassword`/`initializeWithPassword` 与错误/节流处理）。手动“解锁”/Enter 仍保留。

### 2. 旧密码兼容（v0.4.9–v0.4.11 无长度元数据）

- 无元数据时 `expectedPasswordLength = null`，**不自动提交、不自动探测**；输入任意前缀不触发校验/失败/冷却，用户需点“解锁”（或物理 Enter）。
- 首次成功解锁（面板内手动解锁、完整解锁页或任何调用 `unlockWithPassword` 的路径）后由 `PhraseVaultManager` 记录长度；下一次打开面板即自动提交。
- 未采用“按前缀自动探测”方案：无安全方式在不增加失败次数/冷却风险的前提下确定前缀长度，简单安全方案优先。
- 旧密码用户看到的提示为 `phrase_inline_password_manual_hint`（明确需点“解锁”，成功后下次自动解锁）；已知长度时显示 `phrase_inline_password_auto_hint`。

### 3. SETUP 两轮确认（空加密组）

- 首轮保持手动点“下一步”（`submit()` 暂存到独立确认缓冲、进入 `confirming`）；不按长度自动推进，避免破坏两轮确认保护。
- 第二轮输入字符数**等于首轮长度**时 `autoSubmitIfLengthReached()` 自动调用 `submit()` 比较：
  - 一致：自动生成提交并调用 `initializeWithPassword`，无需再点“设置并解锁”；
  - 不一致：沿用现有 `PhraseInlineUnlockBuffer.matches` 常量时间比较，清空两轮、回到首轮并显示 `Mismatch` 提示重试；
  - 第二轮未达到首轮长度前不比较、不报错；达到前仍可退格改错，仍可用手动按钮提前比较（不一致同样提示重试）。
- 空组设置仍只允许无包装、`keyVersion=0`、无条目时初始化；确认保护与既有 `initializeWithPassword` 校验不变。

### 4. UI 与无障碍

- 解锁按钮/“设置并解锁”按钮保留，作为无障碍与手动兜底；正确密码已知长度时自动解锁为主路径。
- 提示文案（双语文案，`values` 与 `values-zh-rCN`）：
  - `phrase_inline_password_auto_hint`：说明输入完整密码自动解锁、也可点“解锁”；
  - `phrase_inline_password_manual_hint`：旧密码需点“解锁”，首次成功后下次自动解锁；
  - `phrase_inline_setup_confirm_hint`：第二轮一致自动解锁。
- 自动提交失败或手动提交长度与元数据不一致后，`autoSubmitArmed` 变为 false，提示切回 `phrase_inline_password_manual_hint`，偏短/偏长元数据不会继续显示“将自动解锁”；成功解锁后下次打开按新记录长度重新显示自动提示。
- 自动提交中继续显示 `phrase_inline_verifying`（“正在验证…”），输入键盘与确认键禁用；错误密码/剩余次数/冷却继续走既有错误文案；类型提示为可见 TextView 文本（TalkBack 可读），输入前缀时不渲染错误。
- 不改变指纹次要按钮、`FINGERPRINT_ONLY` 与“完整解锁页”出口的启动路径/行为；`phrase_password_unlock_hint` 仍由完整解锁页使用。

## 二、测试

纯 JVM（无 Robolectric）：

- `PhraseInlineUnlockControllerTest`：
  - 已知长度前缀不触发/不报错；达到长度自动提交一次；提交中重复检查/输入被拒；失败后缓冲为空、展示失败并解除自动提交；
  - 元数据偏短（记录 4、实际 8）：自动提交一次后失败，解除自动提交；随后手动输入完整 8 位可提交成功；
  - 元数据偏长：手动在非元数据长度提交时立即解除自动提交；
  - 退格在边界前可改错，改错后恰好达到长度仍自动提交一次；取消清空缓冲与自动提交上下文；
  - 未知长度不自动提交、手动提交可用；
  - 越界长度与 SETUP 模式的元数据忽略；
  - SETUP 第二轮达到首轮长度自动提交；同长度不一致自动比较失败、清空并回退首轮提示 Mismatch，重试可再自动提交；
  - 冷却、提交中、取消、切换分组不重复提交/拒绝迟到结果，冷却后不自动提交；
  - 旧 `openReady` 用例保持兼容（新增参数默认 null）。
- `PhraseVaultManagerTest`：
  - `initializeWithPassword` 记录长度；旧密码首次错误尝试不记录、成功解锁后记录并清零失败计数；
  - `setPasswordFallback` 设置/修改更新长度；`clearPasswordFallback` 清理长度；
  - **I1 集成**：短元数据（实际 8、记录 4）自动提交恰好计 1 次失败，失败后解除自动提交；手动 8 位密码成功并自愈记录为 8；
  - **I2 竞态**：`setPasswordFallback` 写库后取消仍记录新长度（旧长度不残留），新密码可用；`initializeWithPassword` 写库后取消仍记录新长度；记录抛异常时清理旧元数据（设置与初始化两条路径）；
  - 长度按 Unicode 码点计数（4 个 emoji 码点记录为 4，而非 8 个 UTF-16 Char）。
- `PhrasePasswordLengthStoreTest`（内存 fake `SharedPreferences`）：
  - 4–64 规范化；记录/覆盖/清理/按分组隔离；非法长度清理旧值；非 Int 篡改忽略；非正分组 id 不写入。
- `PhraseInlineUnlockWiringTest`：
  - 窗口读取 `passwordLengthHint` 并传入 `ready(expectedPasswordLength=...)`；`onInlineCharacter` 先判 `vaultManager != null` 再调用 `autoSubmitIfLengthReached()` 并走既有提交路径；屏幕/物理键盘都进入同一字符入口；
  - 控制器失败/手动长度不匹配 disarm；`Character.codePointCount` 长度口径；UI 区分自动/手动提示与 SETUP 确认提示；管理器的记录/清理/工厂接线；独立元数据文件、范围校验与类型校验静态检查；备份排除规则；
  - 新增双语文案键均存在于两个 locale。
- 既有静态检查（无 Room、无占位、无日志泄漏、无硬编码颜色）继续覆盖新增/修改的主源码文件。

## 三、未验证与安全残余

- **未在本地运行 Gradle/编译/测试**（按任务约束禁止）；上述 JVM 测试与静态接线需由云端 CI 编译运行确认。
- **无真机验证**：面板高度/焦点、自动提交瞬间的键盘状态、物理键盘长按/Enter、TalkBack 实际朗读需真机手工验收。
- 长度元数据是非秘密 UX 辅助：读取端把越界/非 Int 值视为未知并退化为手动提交；元数据缺失或损坏只会关闭自动提交。若本地应用私有存储被改写为另一个**合法**长度，最坏是在错误时机（如偏短的前缀）触发**一次**真实 `unlockWithPassword` 并计一次失败；失败或手动提交长度不匹配后自动提交会解除（disarm）并切回手动提示，不会循环自动提交；仍受失败次数/冷却约束，无法绕过 KDF/AES-GCM 或直接建立会话。元数据文件不参与备份/设备迁移，避免恢复出过期长度。
- 旧密码首次仍需手动解锁（无自动探测）；4 位密码本身强度不变，自动提交不会延长或缩短密码策略；每次错误完整密码仍计一次失败并触发既有冷却。
- 未修改指纹、完整解锁页、Monica/API、Room schema 或其他设置路径。
