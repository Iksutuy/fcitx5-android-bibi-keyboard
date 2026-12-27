# IME 内新增常用语浮层与常用语面板条目预览/展开/间距 验收说明（2026-12-27）

分支：`fix/phrase-add-inpanel-overlay`（基于 `origin/master` `8ddfd7235` / v0.4.12.2）
预期版本：`fix(phrase)` → 0.4.12.3（微版本号策略，实际由发布脚本判定）
范围：仅常用语新增入口（替换上一版 Activity 浮窗为 IME 窗口内浮层）、面板条目预览/展开/间距、管理/搜索条目内容预览与相关测试/文档；不改 Monica/API、不改数据库 schema、不改版本号/发布文件。

## 一、IME 窗口内新增常用语浮层（不启动 Activity/Dialog）

### 行为与入口

- 面板 `PhraseWindow` 的 `+`（`onAdd`）直接调用 `openAddOverlay()`：校验当前分组存在；目标为未解锁的加密分组时提示 `phrase_add_unlock_required` 并进入既有面板内联解锁（不离开 IME）；否则调用 `FcitxInputMethodService.openPhraseAddOverlay(groupId, groups)`，**不调用 `startActivity`、不启动 `PhraseEditActivity`/`PhraseUnlockActivity`/AlertDialog**。
- 编辑已有条目仍走既有 `PhraseEditActivity`（`launchEditEntry`）；旧 `EXTRA_DIALOG_MODE` / `parseDialogMode` / `Theme.PhraseAddDialog` / `PhraseEditActivity.dialogMode` 路径已全部移除，`PhraseEditActivity` 只保留整页编辑；`PhraseManageActivity` 的新增/编辑保持原整页编辑行为。
- 打开浮层时 `InputView` 切回 Fcitx `KeyboardWindow`（键盘保持可见），卡片挂在 `keyboardView` 的工具栏与键盘之间（`windowManager.view` 之上），键盘窗口高度不被覆盖，宿主应用不会被黑色背景遮挡。
- `PhraseUiController` 新增独立的 `beginPhraseAddOverlayFlow/endPhraseAddOverlayFlow/isPhraseAddOverlayFlowActive` 计数：旧 `PhraseWindow.onDetached` 在浮层流程中跳过“关闭面板立即锁定”，保留已解锁加密会话供保存；锁屏/熄屏/切应用/键盘隐藏等会话锁定事件不受此保护。

### 卡片 UI 与主题

- `PhraseAddOverlayUi`：卡片标题（`phrase_add`）、标题/内容只读 `TextView`（主题化圆角描边，聚焦字段强调色 2dp 描边 + 末尾主题色光标；点击切换焦点，不依赖系统 EditText/IME）、分组横向 chip 行（`phrase_edit_group_label`）、错误文案行、取消/保存按钮（保存中显示 `phrase_add_saving` 并禁用按钮）。
- 所有颜色/圆角/描边来自当前键盘 `Theme` 经 `PhraseDialogStyle.palette(theme, keyRadiusDp, keyBorder)` 映射（卡片 `cardBackground`、字段 `fieldBackground`、强调 `accentBackground`、错误 `errorText` 等），不硬编码色值；`InputView` 在主题变化重建时随之重建。
- 点击卡片外部不会关闭浮层或丢失草稿；取消按钮/系统返回（键盘隐藏/失焦）才会关闭且不保存。卡片本身可点击消费触摸，不穿透到宿主应用。
- 分组 chip 点击只切换保存目标分组，保留草稿；目标加密组未解锁时保存被拒绝并提示 `phrase_add_unlock_required`，不清空草稿；保存成功后立即重新挂载 `PhraseWindow` 刷新目标分组条目，取消同理立即返回当前分组（不依赖下次打开面板）。

### 文本输入（中文/任意文本，不退化为 ASCII）

- 新增纯 JVM `PhraseAddDraftModel`/`PhraseAddOverlayController`：标题单行（丢弃 CR/LF、最多 120 码点）、内容多行（最多 8192 码点）、退格按 Unicode 码点删除（emoji 代理对不拆开）、Return 标题→内容/内容换行、字段切换、清空；校验复用 `PhraseEditPolicy.validateDraft` 与数据层规则。
- 新增 `PhraseAddOverlayInput` 进程内接收器桥（单一所有者、短锁保护；`beginClosing` 关闭期仍消费但丢弃）：`InputView` 打开浮层时注册、关闭/取消/锁定/窗口切换/键盘隐藏/InputView 生命周期清理时注销并清空草稿/视图。
- `FcitxInputMethodService.handleFcitxEvent` 最前面调用 `handlePhraseAddOverlayEvent`：
  - `CommitStringEvent`（含 Fcitx 拼音候选选中的 committed text）→ `consumeCommitText` 追加到当前字段；
  - `KeyEvent`：Backspace 删末尾码点、Return 换行/切字段；虚拟键盘 unicode 字符与物理键盘缓存事件的普通可打印字符追加到草稿；组合态内的退格/候选由 Fcitx 自己处理（不会进入此事件分支）；
  - `ClientPreeditEvent` / `DeleteSurroundingEvent` 直接消费，不写宿主 `InputConnection`；
  - `commitText(...)` 入口另有浮层守卫：`CommitAction` 等直提交文本只进草稿，绝不 `commitText` 给宿主。
- 物理键盘在 `onKeyDown/onKeyUp` 继续转发给 Fcitx 引擎（`forwardKeyEvent`），但 `forwardKeyEvent` 未消费时叠加 `PhraseAddOverlayInput.isActive()` 兜底返回 true，绝不走宿主 `super` 路径；拦截函数内无 `currentInputConnection`/`sendKeyEvent`/`deleteSurroundingText`/`sendDownUpKeyEvents`。
- 组合预编辑/候选 UI 仍由 `InputView`/`CandidatesView` 各自消费事件流渲染；宿主从未收到 composing text，关闭时 `beginClosing` 吞掉 Fcitx `reset()` 可能补发的提交，随后 `unregister` 并复位服务内组合状态跟踪。
- 草稿只存在内存 `StringBuilder` 与视图中，不写 Intent/SharedPreferences/日志/磁盘；关闭、保存、取消、锁定、IME detach、InputView 生命周期与锁屏/失焦/键盘隐藏均清空明文引用。

### 保存、安全与生命周期

- 保存：`PhraseAddOverlayController.prepareSave` 校验草稿、解析目标分组、判定加密组解锁状态；普通组走 `PhraseRepository.addPlainEntry`，已解锁加密组走 `PhraseVaultManager.addEncryptedEntry`（并 `touch` 续期），写入在 IO 线程；失败展示资源化错误（`PhraseException` → `PhraseErrorMessages`、`NOT_UNLOCKED` → 先解锁提示、其他 → `phrase_error_save`）且保留草稿；明文不落盘直到保存。
- 浮层打开期间在 IME 窗口设置 `FLAG_SECURE`；关闭/取消/锁定/窗口切换/生命周期清理时在输入桥已注销且无其他安全状态后清除；`PhraseWindow.updatePhraseWindowSecurity` 亦将 `PhraseAddOverlayInput.isActive()` 纳入安全判定，与内联解锁/加密展开保护协调。
- 锁监听（`PhraseSessionController.addLockListener`）在会话锁定/清理时立即清空浮层草稿/视图/输入桥，不重新挂载面板；`onWindowHidden`/`onFinishInputView`/`onFinishInput`/`onStartInput`/服务销毁/InputView 卸载替换均执行浮层生命周期清理；工具栏切换到剪贴板/表情/状态等非键盘窗口时服务会清理浮层避免卡片残留。
- 保存/取消关闭时先清空草稿与视图，输入桥保持关闭期消费，等待 Fcitx `reset()`（带 500ms 超时 + 50ms 宽限）后注销并重新挂载 `PhraseWindow` 立即刷新条目；迟到的保存结果通过代次校验丢弃，不会覆盖已关闭/新开的会话。

## 二、面板条目单行/加密预览遮罩

- 新增纯函数 `PhraseContentPreview`：
  - 普通分组折叠态：换行/Tab 合并为单个空格，单行显示；超过 128 个 Unicode 码点截断并追加 `…`，配合 `TextView` 的 `maxLines=1`/`ellipsize=END`；
  - 加密分组折叠态：内容 ≤2 个 Unicode 码点显示 `••••`（全遮罩，绝不完整显示）；>2 个码点只显示前 2 个码点 + `…`；
  - 展开态：`expanded(content)` 原样返回完整内容，仅在用户明确长按展开后使用；
  - 全部按 code point 截断，不拆开 emoji 代理对。
- 面板 `PhraseAdapter` 按当前选中分组是否加密调用折叠预览；`PhraseEntryUi.summaryView` 折叠态固定单行省略；加密折叠态设置 `contentDescription` 为“加密内容已隐藏 / Encrypted content hidden”。
- 管理页 `PhraseManageActivity` 与搜索页 `PhraseSearchActivity` 也改用 `PhraseContentPreview`（加密组/分支传 `encrypted=true`），条目摘要布局 `maxLines` 从 2 调整为 1；管理/搜索不提供长按展开，完整内容仍通过既有编辑页查看。
- 旧 `summarizePhraseContent` 保留给既有单元测试/兼容使用，生产面板不再调用（新逻辑统一走 `PhraseContentPreview`）。

## 三、条目统一尺寸、长按展开与间距

- `PhraseEntryUi`：折叠态条目由 `bind()` 显式写入 `LayoutParams.height`（基准 56dp，按系统 `fontScale` 等比放大，取 `maxOf(56dp, 56dp*fontScale)` 避免大字体裁切；展开态恢复 `WRAP_CONTENT`），并设置 `minimumHeight` 同步为折叠高度、标题/摘要均 `maxLines=1`、`minLines=1`、`ellipsize=END`；同一 fontScale 下空标题/空内容折叠高度一致；`PhraseAdapter.onCreateViewHolder` 固定 `MATCH_PARENT x WRAP_CONTENT`。展开态操作按钮最小触控高度 `48dp`。
- 长按条目：`PhraseWindow.onEntryLongPress` 校验分组/加密组解锁并 `touch` 后切换 `expandedEntryId`（一次只展开一个，再长按可收起）；展开态显示完整标题 + 完整内容（按 Unicode 码点/原样全文）以及“编辑 / 删除 / 收起”操作行。
- 编辑/删除能力保留：展开态编辑调用既有 `launchEditEntry`；删除调用既有 `confirmDeleteEntry` 二次确认；点“收起”或点击展开态条目主体仅收起；点击折叠条目仍执行填充，不会误触展开。
- 切换分组/锁定/非内容态/内联解锁/清空适配器/面板 detach 时重置 `expandedEntryId=null`，适配器清空已绑定文本与操作监听，避免明文残留。
- 列表间距：新增 `PhraseItemSpacingDecoration`（`getItemOffsets` 为每项底部预留 8dp），由 `PhraseUi` 的 `entryList.addItemDecoration` 注册；配合 `clipToPadding=false`，折叠/展开状态间距一致，卡片背景/圆角不互相覆盖，首尾卡片不被裁剪。

## 四、测试与文档

- 新增/更新 JVM 测试：
  - `PhraseAddDraftModelTest`：标题单行/换行丢弃/120 码点截断、内容多行/中文/emoji/8192 码点上限、退格按码点删除（代理对整体删除）、Return 焦点切换与换行、字段切换、清空、复用 `PhraseEditPolicy` 校验；
  - `PhraseAddOverlayControllerTest`：打开分组选择/回退、关闭后拒绝输入并清空、编辑清错/切字段/切分组、保存前校验与加密组未解锁/已解锁计划、保存中状态与失败/成功恢复；
  - `PhraseAddOverlayInputTest`：未激活不消费、注册后转发、所有者注销语义、关闭期消费但丢弃、释放/重新注册与测试清理；
  - `PhraseAddOverlayWiringTest`：`PhraseWindow` 新增入口不启动 Activity/Intent、编辑已有条目仍走编辑页、旧 dialogMode 路径已移除、服务端拦截位于正常 commit/forward 之前且拦截函数不触碰宿主连接、`commitText` 入口守卫、`InputView` 在键盘上方挂载/切回键盘/仓库与 vault 保存/FLAG_SECURE/生命周期清理、浮层 UI 读取键盘主题与控件文案、新增双语文案存在性；
  - `PhraseUiControllerTest`：新增浮层流程计数独立/嵌套/成对结束与测试清理；
  - 既有 `PhraseContentPreviewTest`、`PhraseEntryExpandWiringTest`、`PhraseInlineUnlockWiringTest`、`PhraseEntryUiTest` 等保持通过。
- 文档：本验收说明；KDoc/双语字符串已随源码更新。
- 未在本地运行 Gradle/编译（按约束禁止）；由云端 CI 编译/单元测试验证。

## 五、安全残余与未验证事项

- **加密内容折叠态最多展示前 2 个 Unicode 码点**（若内容本身 ≤2 码点则全遮罩）；这是为了在列表中区分条目而保留的最小前缀，仍可能泄露极短前缀信息；敏感内容请避免放在开头。加密折叠态在面板、管理页、搜索页均设置“加密内容已隐藏 / Encrypted content hidden”无障碍说明。长按展开加密条目的完整内容属于用户主动动作，展开期间明文驻留内存与视图，面板展开期间 IME 窗口开启 `FLAG_SECURE`，收起/切换分组/锁定/清空/面板 detach 会清空；但进程内存残余、系统截屏/录屏（仅 IME 窗口 `FLAG_SECURE`，宿主应用窗口与其他路径仍受平台限制）仍属平台限制。
- **加密标题未遮罩（I4 已接受残余）**：折叠态与展开态均完整显示条目标题；若用户把秘密写在标题中可能直接可见，**不声称标题已保护**。现有数据模型标题/内容分离，建议敏感信息放在内容中；后续如需可再评估标题折叠遮罩方案。
- 管理页/搜索页不提供长按展开，完整内容需进入既有编辑页；搜索页对加密分支仅展示前 2 码点+省略号，不泄露全文；管理/搜索的加密摘要同样设置“内容已隐藏”说明，并在清空/复用时清除 `contentDescription`。
- **真机未验证（新增浮层）**：Fcitx 拼音输入/候选选择/中文提交进入浮层、浮层卡片在真实键盘上方（工具栏与键盘之间）的位置/高度/小屏与横屏/刘海与导航栏适配、滚动内容与光标显示、分组 chip 触控、点击卡片外部不关闭、主题切换重建、`FLAG_SECURE` 生效与关闭清除、保存/取消后立即重新挂载面板刷新、加密组解锁会话保留/锁定/超时清理、IME detach/键盘隐藏/切应用清理、物理键盘路由、与宿主应用 `InputConnection` 零泄露（含 `CommitAction`/`ClientPreedit`/`DeleteSurrounding`）均需真机验收。
- **真机未验证（既有面板条目）**：长按手势与展开后滚动、RecyclerView 实际间距/裁剪/固定 56dp 高度在大字体下表现、面板展开加密条目期间 IME 窗口 `FLAG_SECURE` 截屏保护；待云端 CI 与真机手工验收。
