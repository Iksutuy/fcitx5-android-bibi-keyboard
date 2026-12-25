# 常用语面板 + 本地加密分组 + Monica 密码桥 验收记录

- 日期：2026-12-25（计划 Task 10）
- 仓库 / 分支：`Iksutuy/fcitx5-android-bibi-keyboard` / `feat/common-phrases-monica`（PR #41，Draft，base `master`）
- 基线：`1e5ee7069a07a554b1168a0e347205a9600a1ba6`（`chore(release): v0.4.6`；GitHub Release `v0.4.6`）
- 代码 HEAD：`88fa8160a10abb0fd68aa176708df6a9f2141fcf`（`build(phrase): configure trusted Monica bridge release certificate pin`；Fcitx release pin 已配置，PR 检查在记录生成时 pending）；此前已落地 `0ec791c92908da64b2346db4dc06ba039022f547`（Task 5 browser/WebView 强目标修复；其 CI test/Nix 已 success，平台构建见 §1.1）；已完成云端验证的实现 HEAD 为 `3c447f6d08c08f2dd193469743247f84c8410241`（21 commits：7 `feat` / 11 `fix` / 3 `test`，无 `BREAKING` 标记）；本验收文档为随后的 docs-only 提交
- 协议子模块：`libs/monica-bridge-api` @ `8caa6f4382d389f0bd783581818b72c404085087`（`Iksutuy/monica-bridge-api`，MIT）
- Monica fork：`Iksutuy/Monica` / `feat/ime-bridge`，HEAD `392038c7c4e6a68f64291d11b23a89df6b178000`（基线 `V1.0.335-26121712-02` / `284bb68`，GPL-3.0）
- 关联：计划 `/root/Projects/oss-maintenance-memory/plans/2026-12-24-common-phrases-monica-plan.md`、架构 `/root/Projects/oss-maintenance-memory/plans/2026-12-24-common-phrases-monica-architecture.md`、任务记忆 `/root/Projects/oss-maintenance-memory/entries/`（`*common-phrases-monica*`、`*monica-imebridge-task8*`、`*monica-data-isolation-audit*`）。
- **结论：用户已授权 Lead 处理 `ZH:` 门禁、合并与发布（Fcitx `0.4.7`，merge 触发 auto-release）；发布前仍需完成签名验证、当前 HEAD CI 与文档门禁。用户明确不做真机验证，Biometric/Keystore/Binder/迁移/焦点恢复作为已接受文档化残余，不宣称通过；`:bridge` 同 UID 继承 Monica `INTERNET` 边界已接受。PR #41 目前仍为 Draft，尚未合并/打 tag/发布。**

## 0. 证据口径

- `[云端运行]`：当前 HEAD 上的 GitHub Actions 运行，附 run id / job 结论。
- `[本地历史运行]`：本地禁止 Gradle 之前记录的测试；只作历史证据，不替代当前 HEAD 云端验证。
- `[静态检查]`：脚本、源码或 XML 检查；不是编译、单测或运行时通过。
- `[评审记录]`：独立评审与修复记录；不等于设备验收通过。
- `[未验证]`：无设备、无环境或未执行。

本记录不把静态检查、评审或编译通过写成真机/运行时通过；未勾选项保持未勾选。

## 1. 云端 CI 证据

### 1.1 Fcitx PR #41（HEAD `3c447f6d0`）

验证命令：`gh pr checks 41 --repo Iksutuy/fcitx5-android-bibi-keyboard`（2026-12-25）；PR 状态 `OPEN`、`isDraft=true`、`mergeStateStatus=UNSTABLE`。

| workflow / run | job | 结论 |
| --- | --- | --- |
| CI / [51728956442](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/actions/runs/51728956442) | `pr-title` | pass |
| 同上 | `test` | pass（10m15s） |
| Nix / [51728956446](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/actions/runs/51728956446) | `develop` | pass |
| Pull Request / [51728956492](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/actions/runs/51728956492) | `build_pull_request (ubuntu-24.04)` | pass |
| 同上 | `build_pull_request (windows-2025)` | pass |
| 同上 | `build_pull_request (macos-15-intel)` | pass |
| 同上 | `build_pull_request (macos-26)` | **cancelled（job）/ workflow 因该 job 失败**；无 failed step、`runner_name` 为空，无代码失败证据；仍不记为通过 |

- `test` job 过滤包含 `--tests "*Phrase*Test*"`、`--tests "*PendingPhraseFillTest*"`、`--tests "*PhraseBackupRulesTest*"`、`--tests "*MonicaBridge*Test*"`（见 `.github/workflows/ci.yml`），同时保留既有 `Asrkb`、`Speech`、`VoiceInputRouting`、`PinyinFuzzyPresets`、`PinyinLearningBackupRules`、`FcitxRawConfigStore` 等过滤。
- 本任务按 Lead 约束**未在本地运行 Gradle/编译**；上述云端运行对应实现 HEAD `3c447f6d0`。后续 Task 5 修复提交 `0ec791c92` 的 CI `test`（run `51765844481`）与 Nix `develop`（run `51765844534`）已 success，`Pull Request` 构建（run `51765844612`）在记录生成时 in_progress。当前代码 HEAD `88fa8160a`（release pin 提交）的 PR 检查在记录生成时 **pending**（runs `51767863374` / `51767863404` / `51767863440`，`pr-title` pass）；合并前需确认结果；`macos-26` 需基础设施/调度重跑后才能关闭。

### 1.2 Monica fork

验证命令：`gh run view 51753197619 --repo Iksutuy/Monica`。

- `IME Bridge CI` run [51753197619](https://github.com/Iksutuy/Monica/actions/runs/51753197619)，HEAD `392038c`，`conclusion=success`；5 个 job 全部 success：
  - Compile and run IME bridge unit tests（113 tests）
  - Compile imeBridge variant
  - IME regression unit tests
  - Lint debug
  - Assemble debug APK
- 真机/仪器测试、真实迁移、专用签名构建与证书 pin 未执行（见 §3、§9）。

### 1.3 `monica-bridge-api`

- 仓库**无 CI workflow**（`gh run list --repo Iksutuy/monica-bridge-api` 为空）；Memory 记录评审后 JVM 测试 48 个，本轮未重跑（本地禁止 Gradle）。
- 固定 commit `8caa6f4` 同时被 Fcitx 与 Monica fork 的 submodule 引用；协议 v1 冻结；未打 tag、未发布。

## 2. 任务 / 门禁矩阵

| 任务/门禁 | 已完成 | 验证证据 | 独立评审结论 | 明确未验证 / 限制 |
| --- | --- | --- | --- | --- |
| Task 0（spike/门禁） | 0.4 数据隔离只读审计完成；用户决定 bridge 用独立 `:bridge` 进程、v1 只支持本地库、认证矩阵与迁移边界；0.3 许可证清单已记录 | `[评审记录]` `/root/Projects/oss-maintenance-memory/entries/2026-12-24-monica-data-isolation-audit.md`；Task 7 协议向量 `[本地历史运行]` | 审计为只读静态审计；**0.3 许可证/安全人工评审未完成** | **0.1 真机焦点恢复未执行/按未通过处理**（无设备）；0.2 官方 Monica inline autofill 真机检查未跑；0.5 双向签名/Android Keystore 真机 spike 挂起；API 23–29 真机未验证 |
| Task 1（本地数据层） | `phrasedb` Room 数据层、校验与仓库策略；提交 `704a200dd`、`2a0cb5cda` | `[本地历史运行]` `PhraseRepositoryPolicyTest` 37/37、`PhraseValidatorTest` 6/6、当时 CI 白名单 117 tests / 0 failures；`[云端运行]` PR #41 `test` pass | **通过**：无 Critical/Important；1 个 Important + Minor 已修复（`2a0cb5cda`） | Room instrumented 12 用例仅编译未运行；真机数据库未验证 |
| Task 2（加密与解锁会话） | AES-256-GCM、Keystore KEK/DEK、解锁会话与管理器；提交 `d8499cd48`、`670870ce3`、`3bd12d98a`；`androidx.biometric` pin `1.1.0`（1.4.0 需 compileSdk 36.1） | `[本地历史运行]` Task 2 58 tests（10+10+12+26）；`[云端运行]` PR #41 `test` pass | **第二轮通过**：首轮无 Critical，3 个 Important + Minor 已修复 | **真机 Android Keystore/硬件密钥、Biometric/设备凭据（API 30+）、auth-per-use、60s 超时、进程重启、密钥失效均未验证**；API<30 无设备凭据回退（仅强生物）；密钥失效重建流程未实现（见 §3） |
| Task 3（面板/工具栏） | 常用语面板、工具栏入口、最小真实 `commitPhrase`；提交 `335263c7e`、`a657673ef` | `[静态检查]` XML/源码断言；`[云端运行]` PR #41 `test` 与构建 pass | **有条件通过**：3 个 Important + 2 个 Minor 已修复；第二轮通过 | 真机面板/触控/焦点/锁屏/息屏未验证；无本地编译 |
| Task 4（Activities） | 编辑/搜索/管理/解锁 Activities 与面板接线；提交 `519b78b31`、`b99b630d5`、`06746569a` | `[静态检查]`；`[云端运行]` PR #41 `test` pass | **第二轮评审通过**：3 Critical + 4 Important 关闭（静态评审；云端 `06746569a` 及后续 `test` pass） | 真机解锁/编辑/搜索/管理/锁屏/息屏未验证；**密钥失效重建 API/按钮缺失**（仅 fail-closed 错误提示）；认证器能力未真机验证 |
| Task 5（IME 目标绑定/锁定） | 目标绑定填充、待填队列、锁定/恢复生命周期；提交 `4f441640e`、`e14d6b74e`、`7d35a345c`；后续 Task 5 修复 `0ec791c92`（browser/WebView 强目标）已落地 | `[云端运行]` PR #41 `test` 在 `7d35a345c` 与实现 HEAD `3c447f6d0` 通过（含 `*Phrase*Test*`、`PendingPhraseFillTest`）；`0ec791c92` 检查 pending（§1.1） | **第二轮评审通过**（默认 `flag=false`；`flag=true` 隐藏路径在 `7d35a345c` 修复后通过） | **真机 InputConnection 身份、焦点恢复、`ACTION_SCREEN_OFF`、Biometric 时序、Keystore 解锁返回未验证**；**`PHRASE_INPUT_VIEW_RESTORE_ENABLED=false`，面板自动恢复关闭**；restore TTL 60s / pending 30s；未跟踪加密组超时通知限制；UnlockActivity 后台边界 |
| Task 6（备份/隐私/CI） | `phrasedb` 四个数据库文件在 cloud-backup/device-transfer/full-backup 排除；CI 过滤与 README 隐私说明；提交 `d5583c413` | `[本地历史运行]` `PhraseBackupRulesTest` 2/2、联合 48 tests / 0 failures；`python3 scripts/check_android_permissions.py` OK（17 manifests）；`[云端运行]` PR #41 `test` pass | **独立评审通过**：无 Critical/Important，Minor 已记录 | 真机备份/设备迁移检查未跑；测试只解析 XML 配置；无 adb 设备 |
| Task 7（MIT 协议模块） | `monica-bridge-api` v1：16 个 AIDL、canonical、15 条向量、48 JVM tests；提交 `328beca`、`8caa6f4`；两消费方 pin 同一 commit | `[本地历史运行]` 48 tests（memory）；API 仓库无 CI | **通过**：无 Critical；3 个 Important（文档/规范）+ Minor 已修复 | 未打 tag/未发布；无 CI；Android Keystore/Binder 真机属下游范围；最终安全/法律人工评审未完成 |
| Task 8（Monica fork） | `:bridge` 独立进程服务、认证、白名单、设置、迁移/许可证文档；HEAD `392038c` | `[云端运行]` run 51753197619 5/5 success（113 tests、compile imeBridge、IME regression、lint、assembleDebug） | **终审通过（本轮代码/CI）**：C-1/C-2/I-1..I-10 关闭；残余仅真机/仪器/迁移/协议签名成本等已记录（见 §3、§9） | **真机 BiometricPrompt/Keystore 成功路径、`MonicaImeBridgeServiceTest` 仪器测试、真实迁移、设置页设备行为、lzh 回退翻译未验证**；`assembleImeBridge` 专用签名构建与证书 pin 由 Lead 本地执行中（结果待确认）；`assembleDebug` 不等于真机安装/运行；**真机未跑，不宣称通过（用户已接受残余）** |
| Task 9（Fcitx Monica 客户端） | 客户端、搜索/设置、信任校验、外部授权与填充；AIDL 库模块；提交 `08bcdf9b0`..`3c447f6d0` | `[云端运行]` PR #41 `test` + ubuntu/windows/macos-15 构建 pass；`[静态检查]` XML、权限、无敏感日志/剪贴板/网络类 | **Lead 确认评审通过**；Critical/Important/Minor 修复在 `1554ac05f`，后续测试编译修复至 `3c447f6d0` | **真机 Binder/AIDL、证书 pin、身份密钥、双向握手、配对、外部授权页、取消/过期/锁屏、无 fork 场景未验证**；**自动恢复面板关闭，授权/搜索后需手动重新打开 Fcitx 键盘/面板**；pending secret 30s；Fcitx release pin 已在 `gradle.properties` 配置（`88fa8160a`），fork 本地签名构建/证书核对进行中；真机门禁按用户决策为已接受残余 |
| Task 10（验收/文档/版本） | 本验收记录、README/README_ZH 验证状态与第三方声明、根 `NOTICE`、记忆库 Task 10 条目与索引、版本评估（仅结论） | `git diff --check`；`python3 scripts/test_search.py -v`；云端 run 证据引用 | 待 Lead / 用户审阅 | 所有真机、最终安全/许可证前置条件、发布签名 pin、用户授权与发布动作均未完成 |

## 3. 关键未验证与已知限制

1. **无设备导致的核心门禁**：BiometricPrompt（API 30+ 强生物/设备凭据、API 26–29 强生物）、Android Keystore 硬件密钥与 auth-per-use、Binder/AIDL 真实往返、Monica 官方备份迁移、IME 焦点恢复/`InputConnection` 身份、屏幕关闭/锁屏/切应用/进程重启、系统 Autofill 重选均未在真机验证。当前环境无 adb 设备、无 `/dev/kvm`。用户明确不做真机验证，以上作为已接受的文档化残余记录，不宣称真机通过。
2. **Task 5 恢复开关**：`PHRASE_INPUT_VIEW_RESTORE_ENABLED=false`（`PhraseInputPolicies.kt`）；`InputView.startInput` 始终回退 `KeyboardWindow`。Task 0.1 真机 spike 未通过前不得开启。目标绑定填充、手动打开面板与显式确认路径的真机验收按用户决策为已接受残余（不宣称通过）。
3. **Task 9 自动恢复限制**：即使完成 Monica 授权/搜索，也不会自动恢复常用语面板；用户需手动重新打开 Fcitx 键盘/面板，随后按原宿主目标校验/确认，pending secret 30 秒内有效。设置页已按此说明引导。
4. **Task 8 真机测试未跑（用户已接受残余）**：`MonicaImeBridgeServiceTest` 仪器测试未落地；真实本地库迁移、设置页已安装 IME/证书解析、lzh 英文结构回退翻译均未验证。`assembleImeBridge` 专用签名构建与最终 APK 证书 pin 由 Lead 本地一次性执行中（见 §5/§9，结果待确认）。云端 113 个 JVM/Robolectric 测试通过不等于真机通过。
5. **密钥失效重建缺口**：`KEY_INVALIDATED` 等只展示 fail-closed 错误，不自动重建；“用户确认清空加密条目 + 重置 wrappedDek/keyVersion”尚无组合 API/按钮（Task 2/4 memory 记录）。
6. **API<30 无设备凭据回退**：API 26–29 仅强生物；无强生物/无安全锁屏不可用，不静默降级为明文。
7. **隐私边界**：备份排除有 XML 解析测试且无 `INTERNET`/`QUERY_ALL_PACKAGES`；但**设备端备份/迁移检查未执行**；`FLAG_SECURE`/`excludeFromRecents` 由静态与 wiring 测试覆盖。敏感 Activity 不进入最近任务。
8. **构建/发布缺口**：`macos-26` job 被取消（非通过）；API 仓库无 CI；`imeBridge` 本地签名构建/证书核对进行中（Lead）；Fcitx release pin 已配置（`88fa8160a`）；当前 HEAD `88fa8160a` PR 检查 pending；Fcitx release workflow 只在 push `master` 触发，当前分支未合并。
9. **评审状态**：Task 4/5 第二轮评审通过、Task 6 独立评审通过（无 Critical/Important，Minor 已记录）、Task 8 终审通过（本轮代码/CI：C-1/C-2/I-1..I-10 关闭；残余真机/仪器/迁移/协议签名成本等已记录）；最终安全/许可证评审为**有条件通过（静态，无 Critical，5 个 Important）**，Important #3 的 MIT 第三方归属/NOTICE 已补（静态），其余前置条件以评审记录/Lead 汇总为准；用户已接受无真机验证为残余（不宣称通过），`:bridge` INTERNET 边界已接受，签名/CI/文档门禁见 §9。
10. **发布自动化翻译门禁**：`scripts/auto_release.py` 的 `require_translations` 要求纳入发布的每个 commit body 带 `ZH:` 行；当前分支 22 个实现/测试提交均缺 `ZH:` 行（含 Task 5 修复 `0ec791c92`；仅 docs 提交带 `ZH:`；按当前 HEAD 核对）。用户已授权 Lead 处理该门禁（补 ZH、带 `ZH:` 的 squash 合并或 `release-config.json` 的 `translationOverrides`）；执行后需确认 release planning 通过，否则无法发布。
11. **`:bridge` 网络权限边界（用户已接受）**：Monica fork 宿主应用声明 `INTERNET`，其 `:bridge` 进程继承该权限；Fcitx 应用本身无 `INTERNET`（静态检查通过）。用户已接受同 UID 继承该边界，不再要求权限级隔离；需在 release notes 说明。
12. **浏览器/WebView 强目标修复**：Task 5 修复提交 `0ec791c92`（browser/WebView 强目标）已落地；CI `test`/Nix 已 success，平台构建见 §1.1；复审/真机验证未闭环（真机为已接受残余）。
13. **最终安全/许可证评审的前置条件**：Important #3 NOTICE 已补（静态）；`:bridge` INTERNET 边界已接受；`imeBridge` 本地签名构建/证书核对进行中；WebView 修复已落地；`ZH:` 门禁与合并/发布由 Lead 按授权处理；Task 8 真机/仪器/迁移为已接受残余。签名/CI/文档门禁完成前不得发布；详见 §5、§9。

## 4. Task 10 验收矩阵（计划原样，未满足不勾选）

- [ ] 普通组：新增/编辑/删除/搜索/新建组/条目三字段；空组/长文本/中文/emoji；组删除级联。
  - 现状：JVM 策略/校验/UI 逻辑测试覆盖；无真机 CRUD/界面验收。
- [ ] 加密组：首次创建（seed）/解锁指纹/设备凭据（API 30+）/取消/失败/无硬件/API<30 无回退/密钥失效/60s 超时/面板关闭/屏幕关闭/重启进程；锁定后无明文。
  - 现状：JVM crypto/vault/manager 测试覆盖纯逻辑与 TTL；真机 Biometric/Keystore/重启/密钥失效未验证；密钥失效重建流程缺失。
- [ ] 面板内直接指纹恢复：API 30+ 至少 2 个 OEM/系统；Task 0 失败则走已批准回退并记录。
  - 现状：Task 0.1 未执行，按失败回退；`PHRASE_INPUT_VIEW_RESTORE_ENABLED=false`；未真机验收。
- [ ] Monica：官方内联自动填充（不回归）；fork 同包安装/官方备份迁移（第二设备测试导入；无第二设备时导出测试+真实备份 → 校验 → 卸载官方 → 安装 fork → 先导入测试备份 → 再导入真实备份）/白名单/双向签名握手/配对/每调用函数签名/响应签名/跨方法重放拒绝/授权/搜索/取 secret/填充/取消/过期/锁屏/卸载；主应用/IME 已解锁仍要求桥认证；证书/公钥变化拒绝；无 fork 场景；错误签名/协议错误；卸载/安装后 AutofillService 重置引导复选。
  - 现状：JVM/Robolectric 测试与云端编译通过；真机安装、Binder、迁移、Autofill 回归与外部授权未验证；迁移仅覆盖本地库。
- [ ] 隐私：备份排除（解析 XML + 设备备份检查如可用）；无网络权限；日志/剪贴板/Intent 不含 secret；截图限制已记录。
  - 现状：XML 解析测试 2/2、权限脚本 OK、静态扫描/`FLAG_SECURE` 记录；设备备份检查未跑。
- [ ] 回归：现有单元测试、剪贴板、工具栏、inline autofill、pinyin 相关门禁全部通过。
  - 现状：PR #41 `test` 与 ubuntu/windows/macos-15 构建 pass；macos-26 cancelled；真机 inline autofill/pinyin 相关门禁未执行。
- [ ] 独立代码审查（每任务）与最终安全/许可证评审；记录未修复 Minor；签名协议单独安全评审（canonical/跨方法/重放/配对/响应验签）。
  - 现状：Task 4/5 第二轮评审通过、Task 6 独立评审通过、Task 8 终审通过（本轮代码/CI，C-1/C-2/I-1..I-10 关闭）；最终安全/许可证评审为**有条件通过（静态，无 Critical，5 个 Important）**，Important #3 的 MIT NOTICE 已补（静态），其余前置条件以评审记录/Lead 汇总为准；Task 8 残余真机/仪器/迁移/协议签名成本等已记录；用户已接受无真机验证为残余；签名/CI/文档门禁见 §9。
- [ ] 发布前用户授权；Fcitx 与 fork 分别打 tag/发版，release notes 说明权限、GPL、限制和回退；不把 fork 当作官方 Monica。
  - 现状：用户已授权 Lead 处理 `ZH:` 门禁、合并与发布（Fcitx `0.4.7`，merge 触发 auto-release）；尚未打 tag/发布；release notes 尚未生成，需说明 `:bridge` INTERNET 边界、GPL、无真机残余、限制、回退；fork 独立版本/发布另行处理；不把 fork 当官方 Monica。

## 5. 许可证、fork 与签名声明

- **Fcitx 仓库**：LGPL-2.1（`LICENSE`）；本轮改动未复制 Monica GPL-3.0 的 Kotlin/AIDL 源码。Fcitx 只引用独立 MIT 协议仓库 `Iksutuy/monica-bridge-api` 的 submodule（`libs/monica-bridge-api` @ `8caa6f4`），并按 MIT 契约实现自己的客户端；`lib/monica-bridge-api` 为编译该子模块的本地包装模块，不是复制修改的协议源码。根目录新增 `NOTICE` 记录该 MIT 归属、submodule 固定 commit、版权与许可证文本/链接；未修改 LGPL-2.1 `LICENSE` 主体，未修改 API 仓库/pin。
- **Monica fork**：基于 `Monica-Pass/Monica` 的 GPL-3.0 衍生修改（保留原版权与许可证），新增 `:bridge` 服务、认证、白名单、设置、`imeBridge` 构建变体与文档；对外分发修改版二进制时须履行 GPL-3.0 源码提供义务。**它不是官方 Monica 发布版本**，不得以官方名义发布。包名保持 `takagi.ru.monica` 以便同包名迁移，但签名证书不同。
- **签名**：fork `imeBridge` 构建使用仓库外专用 keystore（`/root/Projects/monica-signing/monica-imebridge-release.jks`，不提交），证书 SHA-256 `D2:92:C7:1C:EA:0C:5C:72:8E:7C:F3:FC:21:80:2E:2D:68:52:E9:7F:FA:69:9F:07:74:9D:41:37:A9:5F:98:30`；未配置签名时 `assembleImeBridge`/打包任务失败快检。Fcitx 侧 release 通过 `MONICA_BRIDGE_RELEASE_CERT_SHA256`（或 Gradle 属性 `monicaBridgeReleaseCertSha256`）pin 该证书；debug 仅信任调试证书；release 缺失/非法 pin 时客户端 fail-closed。**Fcitx 已在 `gradle.properties` 配置 `monicaBridgeReleaseCertSha256=D2:92:...`（提交 `88fa8160a`）；Lead 正在本地一次性执行 `:app:assembleImeBridge` 并核对最终 APK 证书 SHA-256；keystore 不离开本机，不把密钥上传 GitHub Secrets；本记录生成时结果待确认，不宣称签名验证已通过。**
- **人工评审**：最终安全/许可证评审为**有条件通过（静态，无 Critical，5 个 Important）**；签名协议专项评审与未修复 Minor 记录按评审记录/Lead 汇总确认；本记录不替代法律意见。

### 最终安全/许可证评审（2026-12-25，静态）

- 结论：**有条件通过（静态）**；无 Critical，5 个 Important。
- **Important #3（MIT 第三方归属/NOTICE）**：已在本分支根新增 `NOTICE`（`monica-bridge-api` MIT、submodule 固定 `8caa6f4382d389f0bd783581818b72c404085087`、版权与完整 MIT 文本/链接）；未修改 LGPL-2.1 `LICENSE` 主体、未修改 API 仓库/pin；静态处理，不等于其余 Important 关闭。
- **前置条件/待决项（状态更新，不写成全部已通过）**：
  - `:bridge` 继承 Monica `INTERNET`（同 UID）：用户已接受；Fcitx 无 `INTERNET`，不再要求权限级隔离。
  - `imeBridge` 本地一次性签名构建/证书 SHA-256 核对：Lead 进行中；Fcitx release pin 已配置（`88fa8160a`）；结果待确认。
  - 浏览器/WebView 强目标修复：Task 5 提交 `0ec791c92` 已落地；CI `test`/Nix success，平台构建见 §1.1；真机为已接受残余。
  - `ZH:` 门禁与合并即发布风险：已授权 Lead 处理；merge 触发 auto-release 0.4.7；发布前仍需完成签名/CI/文档门禁。
  - Task 8 终审为代码/CI 通过；真机/仪器/迁移按用户决策为已接受残余，不宣称通过。
- **其余 Important**：其余 4 项的具体清单与闭环状态以最终评审记录/Lead 汇总为准；本记录未将其写成已通过。

## 6. 数据迁移与 ZIP 边界

- 官方 Monica 的加密备份（`.enc.zip`）在 v1 **只覆盖本地密码库**；KeePass、MDBX、Bitwarden 来源后置，不包含在 ZIP 迁移范围内，也不得声称已迁移。
- 文档流程（`/root/Projects/monica-imebridge/docs/ime-bridge/README.md`）：官方应用导出加密备份 → 保留原安装直到验证 → 卸载官方（同包名不同签名不能覆盖安装，卸载会清数据）→ 安装 fork → 用相同主密码导入 → 验证旧记录/搜索/单条密码读取/新建 → 重新选择系统 AutofillService。
- 计划内的第二设备/无第二设备替代流程（导出测试备份 + 真实备份 → 校验 → 卸载官方 → 安装 fork → 先导入测试备份 → 再导入真实备份）**尚未在真机执行**（用户明确不做真机验证，作为已接受残余）；本地 Room 投影不等于真实 ZIP 迁移。
- 其他密码源（KeePass/MDBX/Bitwarden）需后续单独说明/手工迁移；当前不返回假数据，不声称由 ZIP 覆盖。

## 7. 回退方案

1. **功能开关回退（发布前）**：保持 `PHRASE_INPUT_VIEW_RESTORE_ENABLED=false`；Monica 桥设置默认关闭，关闭开关并移除 allowlist/本地配对后客户端不可用；无 fork/未授权/证书不匹配时显示明确不可用状态，不提供假列表。无需改数据路径。
2. **版本回退（若未来发布后出问题）**：回退 PR 或使用上一版 `v0.4.6`；常用语使用独立 `phrasedb`，不触碰 `ClipboardDatabase`/`ClipboardManager` 数据路径。注意 Android 降级需卸载，且 `phrasedb` 已被有意排除出备份，降级/卸载会丢失本地常用语和加密组；优先通过修复补丁发布而非降级。
3. **Monica fork 回退**：迁移前保留官方加密备份；回退时卸载 fork → 重新安装官方 → 导入备份（其他来源需手工迁移）；卸载/安装会清空系统 AutofillService 选择，需用户重新选择并复选引导。因签名不同，不能就地覆盖安装。
4. **密钥/凭据失效**：当前 fail-closed，不自动清库、不自动重建密钥；无“删除并重建”重置流程，需作为后续产品决策/实现补上，不能把卸载重装当作自动恢复手段。
5. **配置/签名回退**：Fcitx release 必须显式配置 fork 证书 pin；未配置时 fail-closed；fork 未配置专用签名时 `assembleImeBridge` 构建失败，不影响 debug/release 既有构建。

## 8. 版本评估（仅结论，不修改版本文件、不发布）

### 8.1 Fcitx

- 当前 `VERSION=0.4.6`；`release-config.json`：`versionLine=0.4`、`bumpCeiling=patch`、`tagPrefix=v`；规则文档 `docs/repository-management.md`：`feat` → minor，`fix`/`perf` → patch，breaking → major（0.x 时降到 minor）；`versionLine` 限定在 0.4 线，`bumpCeiling` 封顶 bump。
- 分支相对 `v0.4.6` 有 **7 个 `feat`、11 个 `fix`、3 个 `test`，无 breaking**；新增常用语数据层/加密组/面板/Activities/IME 目标绑定/Monica 客户端，属于**功能级（语义 minor）变更**；但与现有剪贴板、工具栏、数据路径兼容，无对外 API/数据格式破坏，兼容性影响为补充型。安全敏感度高；真机门禁按用户决策为已接受残余（不宣称通过）。
- **按仓库当前配置的独立判定：下一个应使用 `0.4.7`（patch）**。原因：`versionLine=0.4` + `bumpCeiling=patch` 将 `feat` 的 minor 计算封顶为 patch；`scripts/auto_release.py` 会以 `v0.4.6` 为最后一个 0.4 线 release tag 计算下一 patch；计划亦预期 0.4.7。
- **不建议直接升 `0.5.0`**：仓库已有 `v0.5.1`–`v0.5.9` 的 qingjian 0.5.x 预发布线（`v0.5.9` 在 `fcitx5-qingjian`），且历史上已有 `chore(release): v0.5.0` 提交；直接升 0.5.0 会与既有 0.5 线冲突。如产品要语义 minor，需用户单独批准并同步修改 `versionLine`/版本配置，处理与既有 0.5.x 的关系。
- **发布决定（2026-12-25）**：用户已授权 Lead 处理 `ZH:` 门禁、合并与发布；merge 会触发 auto-release，按 **0.4.7**。发布前仍需完成签名验证、当前 HEAD CI 与文档门禁；真机门禁按用户决策为已接受残余，不再作为发布阻断。当前 PR 仍为 Draft、尚未合并/打 tag/发布。

### 8.2 Monica fork（单独版本）

- 版本基线：`baseVersionName=1.0.335`、`appVersionCode=12`（官方 `versionCode` 有意冻结以支持同签名回退；fork 签名不同，迁移仍需卸载重装），现有基线标签 `V1.0.335-26121712-02`；**不修改其版本文件**。
- 建议：使用**独立预发布标识**，例如 tag `V1.0.335-imebridge.1`（或沿用构建日期/序号格式的 `V1.0.335-26121712-02-imebridge.1`），versionName 加 `-imebridge.1` 后缀；不重用官方 tag/Release，不发到官方渠道，发布说明明确 GPL-3.0 修改版、桥来源、同包名不同签名、仅本地库迁移与未验证范围。最终命名由维护者确认。

### 8.3 `monica-bridge-api`（关联记录）

- 当前未打 tag、无 CI，仅以 commit `8caa6f4` pin；若需首个公开版本，memory 建议 `1.0.0`（协议 v1 契约），评审前可用 `0.1.0` 预发布；是否发布由维护者/Lead 决定，本任务不执行发布。

## 9. 合并/发布授权、已知残余与后续

**用户决策（2026-12-25）：**

- 接受 `:bridge` 与主应用同 UID 继承 Monica `INTERNET` 的边界（Fcitx 应用本身无 `INTERNET`）；不再要求权限级隔离。
- 签名验证由 Lead 执行本地一次性专用签名构建：keystore 不离开本机，不把密钥上传 GitHub Secrets；正在运行 `:app:assembleImeBridge` 并核对证书 SHA-256；Fcitx 已在 `gradle.properties` 配置 release pin `monicaBridgeReleaseCertSha256=D2:92...`（提交 `88fa8160a`）。结果待确认。
- 用户已授权 Lead 处理 `ZH:` 门禁、合并与发布；发布前仍需等待签名验证、CI 与文档门禁完成；merge 会触发 auto-release，按 `0.4.7`。
- 用户明确不做真机验证，接受无设备门禁（Biometric/Keystore/Binder/迁移/焦点恢复）为文档化残余；不宣称真机通过。

**发布前仍必须完成（未完成）：**

- [ ] 签名验证结果：Lead 本地 `:app:assembleImeBridge` 构建与最终 APK 证书 SHA-256 核对（进行中/待确认）；Fcitx release pin 已配置（`88fa8160a`），需确认构建证书与 pin 一致。
- [ ] 当前代码 HEAD `88fa8160a` 的 CI/PR 检查（记录生成时 pending，runs `51767863374` / `51767863404` / `51767863440`）；`0ec791c92` 的 CI `test`/Nix 已 success，平台构建见 §1.1；`macos-26` 需重跑/确认。
- [ ] `ZH:` 门禁：22 个实现/测试提交缺 `ZH:`（含 `0ec791c92`；docs 提交带）；Lead 已获授权处理（补 ZH、带 `ZH:` 的 squash 或 `translationOverrides`）；执行后需确认 release planning 通过。
- [ ] release notes：仍待生成；需说明 `:bridge` INTERNET 边界、GPL-3.0/MIT/LGPL、仅本地库迁移、无真机残余、自动恢复关闭、回退方案、签名与版本说明。
- [ ] Fcitx 合并/发布执行：PR #41 合并到 `master` 触发 auto-release（按 `0.4.7`），由 Lead 按授权执行；尚未合并、打 tag 或发布。
- [ ] fork/API 后续：fork 独立预发布版本（建议 `V1.0.335-imebridge.1`）与发布、API 仓库 `8caa6f4` 的 tag/CI 决定仍单独处理；不把 fork 当官方 Monica。
- [ ] 其他：密钥失效重建流程产品决策；Task 5 `PHRASE_INPUT_VIEW_RESTORE_ENABLED` 保持 false（除非未来真机 spike）；`lzh` 翻译人工补齐；Task 8 残余（真机/仪器/迁移/协议签名成本）已记录。

**已接受残余 / 状态说明（不宣称通过、按用户决策不作为发布阻断）：**

- 无设备真机验证：Biometric/设备凭据/Keystore、Binder/AIDL、Monica 官方备份迁移、IME 焦点/`InputConnection`、屏幕关闭/锁屏/切应用/进程重启、系统 Autofill 重选均未执行；用户已接受为文档化残余。
- `:bridge` 继承 Monica `INTERNET`（同 UID）；Fcitx 无 `INTERNET`；不再要求权限级隔离。
- 迁移仅覆盖本地密码库；KeePass/MDBX/Bitwarden 后置。
- Task 9 自动恢复面板仍关闭（授权/搜索后手动重新打开）；pending secret 30s。
- 最终安全/许可证评审：有条件通过（静态），无 Critical，5 个 Important；Important #3 `NOTICE` 已补（静态）；其余 4 项以最终评审记录/Lead 汇总为准；本记录未将其写成已通过。
- 评审：Task 4/5 第二轮、Task 6 独立、Task 8 终审（本轮代码/CI）、Task 9 评审已通过；Task 8 真机/仪器/迁移未跑（已接受残余）。

**后续（发布后，如需要）：**

- 若未来做真机验证，按计划 Task 10 矩阵补 Biometric/Keystore/Binder/迁移/焦点证据；当前用户明确不做。
- KeePass/MDBX/Bitwarden 迁移、密钥失效重置流程、lzh 翻译、API 仓库 CI/tag、fork 发布/签名细节按后续任务处理。
- `macos-26` CI 重跑与 API 仓库 CI 决定。

## 10. 证据索引

- 计划/架构：`/root/Projects/oss-maintenance-memory/plans/2026-12-24-common-phrases-monica-plan.md`、同目录 `...-architecture.md`
- 任务记忆：`/root/Projects/oss-maintenance-memory/entries/2026-12-24-common-phrases-monica-task1.md`、`task2`、`task3`、`task4`、`task6`、`...monica-imebridge-task8.md`、`2026-12-25-common-phrases-monica-task5.md`、`...task9.md`、`...task10.md`、`2026-12-24-monica-data-isolation-audit.md`
- 代码/配置：`.github/workflows/ci.yml`、`app/src/main/java/org/fcitx/fcitx5/android/{data/phrase,data/monica,input/phrase,ui/phrase}/`、`lib/monica-bridge-api/`、`libs/monica-bridge-api/`、`app/build.gradle.kts`、`gradle.properties`、`release-config.json`、`docs/repository-management.md`
- 云端：PR #41 <https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/pull/41>；runs `51728956442` / `51728956446` / `51728956492`（`3c447f6d0`）；`0ec791c92` CI `test`/Nix success（`51765844481` / `51765844534`），平台构建 `51765844612` in_progress；`88fa8160a` PR 检查 pending（`51767863374` / `51767863404` / `51767863440`）；fork run `51753197619`；API commit `8caa6f4382d389f0bd783581818b72c404085087`
- 许可证：`LICENSE`（Fcitx LGPL-2.1）；根 `NOTICE`（`monica-bridge-api` MIT 归属、固定 commit `8caa6f4` 与许可证文本/链接）；fork 根 `LICENSE`（GPL-3.0）；`libs/monica-bridge-api/LICENSE`（MIT）
