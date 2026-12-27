# 新增常用语浮窗与常用语面板条目预览/展开/间距 验收说明（2026-12-27）

分支：`feat/phrase-add-floating-dialog`（基于 `origin/master` `5dd926e0a`）
预期版本：`fix(phrase)` → 0.4.12.2（微版本号策略，实际由发布脚本判定）
范围：仅常用语新增入口浮窗、面板条目预览/展开/间距、管理/搜索条目内容预览与相关测试/文档；不改 Monica/API、不改数据库 schema、不改版本号/发布文件。

## 一、新增常用语底部浮窗

### 行为与入口

- `PhraseActivityContract` 新增仅布尔 extra `EXTRA_DIALOG_MODE` 与 `parseDialogMode(intent)`（默认 false）；`editIntent(..., dialogMode: Boolean = false)` 只写布尔 extra，不携带标题/内容/密码/密文/密钥。
- 面板 `PhraseWindow.launchEdit()`（`+` 新增）传 `dialogMode = true`；面板编辑入口与管理页新增/编辑入口显式 `dialogMode = false`，保持原整页编辑行为；Manage 等既有行为不变。
- `PhraseEditActivity` 仅当 `entryId == null && parseDialogMode(intent)` 时在 `super.onCreate` 前 `setTheme(R.style.Theme_PhraseAddDialog)`，复用原表单、校验、分组下拉、加密组解锁、草稿 holder、保存/取消/错误提示逻辑，不复制第二套保存实现。
- 启动前仍保留 `PhraseUiController.requestRestore` 与 `launchPhraseActivity`/`PhraseSessionController.onInternalActivityLaunched` 机制；保存成功仍写 `selectGroup`/`requestRestore` 并 `setResult(RESULT_OK)`，返回后 PhraseWindow 可刷新条目。

### 窗口与 UI

- `Theme.PhraseAddDialog`：父主题 `Theme.AppCompat.Dialog`，`windowIsFloating=true`、`windowBackground=@android:color/transparent`、`windowNoTitle=true`、`windowSoftInputMode=adjustResize|stateAlwaysVisible`、`backgroundDimEnabled=false`。
- 代码再次显式配置：`window.setGravity(Gravity.BOTTOM)`、`SOFT_INPUT_ADJUST_RESIZE | SOFT_INPUT_STATE_ALWAYS_VISIBLE`；`window.setLayout(MATCH_PARENT, WRAP_CONTENT)` 在 `setContentView`/`configureDialogLayout` **之后**设置，避免被 `PhoneWindow.generateLayout` 的主题默认值覆盖。透明根容器 + 可滚动卡片（`activity_phrase_edit.xml` 的 `phrase_edit_root/phrase_edit_scroll/phrase_edit_card`）；`ScrollView` 在浮窗模式包裹卡片高度，键盘上方可滚动。
- 防误关：浮窗主题设置 `android:windowCloseOnTouchOutside=false`，代码调用 `setFinishOnTouchOutside(false)`；点击浮窗外部不会静默结束/丢失已输入草稿，只允许取消按钮或系统返回显式关闭且不保存。
- 位置兜底：当前仅依赖浮窗主题 + `Gravity.BOTTOM` + `adjustResize`；**未额外注册 IME insets 监听**，不同 ROM/导航栏/横屏下的实际位置需真机验收（见第五节）。
- `PhraseDialogStyle.palette()` 从 `ThemeManager.activeTheme` 读取键盘配色：卡片 `keyboardColor`、描边 `keyShadowColor`、输入框 `keyBackgroundColor`/`keyTextColor`/`altKeyTextColor`/`dividerColor`、主按钮 `accentKeyBackgroundColor`/`accentKeyTextColor`、下拉 `popupBackgroundColor`/`popupTextColor`、按压 `keyPressHighlightColor`；圆角/描边跟随 `ThemeManager.prefs.keyRadius`/`keyBorder`。标题、标签、错误提示、按钮、下拉选中/弹层文字随主题刷新。
- 浮窗打开时自动 `requestFocus()` 标题并 `post` 调用 `InputMethodManager.showSoftInput`；`onWindowFocusChanged(true)` 时再重试一次（保留用户当前焦点），覆盖部分 ROM 首次 post 时窗口尚未获焦导致 `showSoftInput` 被忽略的情况；用户无需先点输入框，系统 Fcitx 键盘可见并可输入中文/符号。
- 浮窗模式注册 `ThemeManager.OnThemeChangeListener`，主题切换后重刷配色（`onDestroy` 注销）；主题重渲下拉适配器时按当前 `selectedGroupId`/`entryGroupId` 恢复选中项，不回到第一项。
- 取消/返回不保存：沿用现有取消按钮/系统返回与 `onStop` 清空字段；保存后关闭浮窗自身。**注意（I2）**：`PHRASE_INPUT_VIEW_RESTORE_ENABLED=false` 下不会自动重新挂载常用语面板，因此保存后**不会自动回到并刷新面板**；保存成功只写入 `PhraseUiController.selectGroup`/`requestRestore`（仅 id），用户**下一次手动打开面板**时由 `PhraseWindow.onAttached` 消费 restore 并刷新对应分组。取消/返回亦不保存，待恢复请求保留到下次手动打开面板消费。未改动全局恢复 flag 以保持焦点策略。
- `FLAG_SECURE`、`excludeFromRecents`、不把明文写入 Intent/日志/剪贴板/结果 extra 等安全约束保持；草稿 holder 与加密组解锁流程未改。
- **面板 IME 窗口截屏保护（C1）**：`PhraseWindow.updatePhraseWindowSecurity()` 统一维护 IME 窗口 `FLAG_SECURE`——内联解锁活跃（Opening/Ready/Failed）**或**面板中明确长按展开加密条目全文（`isEncryptedEntryExpanded()`）期间开启；收起展开条目/切换分组/锁定/清空/`onDetached`/InputView 生命周期释放时，按“非内联解锁”的当前展开态重新计算并清除（仅影响 Fcitx IME 窗口自身，不改变其他窗口策略）。渲染顺序为“先按内联解锁加保护，再重绑折叠列表，最后按实际展开态重算清除”，收起时先清空/重绑全文再清 `FLAG_SECURE`，避免短暂无保护帧。
- **浮窗布局类型（Critical 复审）**：`configureDialogLayout()` 保留父容器生成的 `FrameLayout.LayoutParams` 对象，仅修改 `width/height`，不得替换为通用 `ViewGroup.LayoutParams`（否则 FrameLayout 首次 layout 会 `ClassCastException`）；已在静态测试中断言该约束。
- 加密组未解锁时仍在保存前走现有解锁流程（浮窗 `onStop` 清空字段、草稿进 `PhraseEditDraftHolder`，解锁成功回填后重试保存）。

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
  - `PhraseContentPreviewTest`：普通短/长/多行/空/emoji，加密短/长/emoji/≤2 全遮罩/多行、展开全文；
  - `PhraseAddDialogWiringTest`：contract extra 默认/解析/构造、仅新增 `dialogMode=true` 与编辑 false、浮窗主题/窗口参数/IME/自动聚焦/主题读取/FLAG_SECURE/解锁草稿恢复接线、布局滚动、`PhraseDialogStyle` 配色映射（含 `ThemePreset` 行为断言）；
  - `PhraseEntryExpandWiringTest`：折叠单行/minHeight、展开操作与长按切换、编辑/删除/收起接线、切换分组/锁定/清空重置、ItemDecoration 间距、管理/搜索单行预览与加密遮罩接线、双语文案存在性。
- 文档：本验收说明；KDoc/双语字符串已随源码更新。
- 未在本地运行 Gradle/编译（按约束禁止）；由云端 CI 编译/单元测试验证。

## 五、安全残余与未验证事项

- **加密内容折叠态最多展示前 2 个 Unicode 码点**（若内容本身 ≤2 码点则全遮罩）；这是为了在列表中区分条目而保留的最小前缀，仍可能泄露极短前缀信息；敏感内容请避免放在开头。加密折叠态在面板、管理页、搜索页均设置“加密内容已隐藏 / Encrypted content hidden”无障碍说明。长按展开加密条目的完整内容属于用户主动动作，展开期间明文驻留内存与视图，面板展开期间 IME 窗口开启 `FLAG_SECURE`，收起/切换分组/锁定/清空/面板 detach 会清空；但进程内存残余、系统截屏/录屏（仅 IME 窗口 `FLAG_SECURE`，宿主应用窗口与其他路径仍受平台限制）仍属平台限制。
- **加密标题未遮罩（I4 已接受残余）**：折叠态与展开态均完整显示条目标题；若用户把秘密写在标题中可能直接可见，**不声称标题已保护**。现有数据模型标题/内容分离，建议敏感信息放在内容中；后续如需可再评估标题折叠遮罩方案。
- 管理页/搜索页不提供长按展开，完整内容需进入既有编辑页；搜索页对加密分支仅展示前 2 码点+省略号，不泄露全文；管理/搜索的加密摘要同样设置“内容已隐藏”说明，并在清空/复用时清除 `contentDescription`。
- **真机未验证**：浮窗在真实键盘上方的位置/高度/各 ROM `adjustResize` 行为（未注册额外 IME insets 监听）、键盘弹出时机与中文 Fcitx 输入（含 `onWindowFocusChanged` 重试）、主题切换实时响应/下拉选中项、安全区/导航栏/横屏、长按手势与展开后滚动、RecyclerView 实际间距/裁剪/固定 56dp 高度在大字体下表现、加密组解锁返回浮窗状态、面板展开加密条目期间 IME 窗口 `FLAG_SECURE` 截屏保护；待云端 CI 与真机手工验收。
