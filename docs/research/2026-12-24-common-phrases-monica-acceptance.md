# 常用语面板 + 本地加密分组 + Monica 密码桥 验收记录

- 日期：2026-12-25（计划 Task 10；post-release 文档更新同日）
- 仓库 / 分支：`Iksutuy/fcitx5-android-bibi-keyboard`；实现分支 `feat/common-phrases-monica`（PR #41 **已合并**，squash merge `b0ad3f60b`）；v0.4.7 已发布；本 post-release 文档更新位于 `docs/v0.4.7-release-status`（基于 `master` `3abff78f1`，docs-only，待 Lead 处理 PR）
- 基线：`1e5ee7069a07a554b1168a0e347205a9600a1ba6`（`chore(release): v0.4.6`；上一版 GitHub Release `v0.4.6`）
- PR #41：已合并（squash merge commit `b0ad3f60b3cd5d03eb292dfd33b6f1d7dc93d671`，mergedAt `2026-12-25T13:46:50Z`）；合并前最终 PR head `0300102c34fe04d0d8b674c7ba52787d7fcb9c62`。代码实现 HEAD：`88fa8160a10abb0fd68aa176708df6a9f2141fcf`（release pin 提交）；此前已落地 `0ec791c92908da64b2346db4dc06ba039022f547`（Task 5 browser/WebView 强目标修复）；历史云端验证实现 HEAD 为 `3c447f6d08c08f2dd193469743247f84c8410241`（21 commits：7 `feat` / 11 `fix` / 3 `test`，无 `BREAKING` 标记）
- 协议子模块：`libs/monica-bridge-api` @ `8caa6f4382d389f0bd783581818b72c404085087`（`Iksutuy/monica-bridge-api`，MIT）
- Monica fork：`Iksutuy/Monica` / `feat/ime-bridge`，构建 commit `dea1f8e66e11465b7431cf869196dd80bc19f920`（签名验证 workflow 修复与预发布构建；Task 8 CI 证据在 `392038c7c4e6a68f64291d11b23a89df6b178000`；基线 `V1.0.335-26121712-02` / `284bb68`，GPL-3.0）；**非官方预发布 `V1.0.335-imebridge.1` 已发布**（prerelease、非 draft，`publishedAt=2026-12-25T14:26:50Z`；tag commit `da2de3068fc906212cfb3c66a15d18aafdbe1520` 仅文档；assets `Monica-Android-arm64-v8a-1.0.335-26122512-01.APK` 与 `Monica-Android-armeabi-v7a-1.0.335-26122512-01.APK`；Fcitx v0.4.7 发布时 fork 尚未发布）。
- 关联：计划 `/root/Projects/oss-maintenance-memory/plans/2026-12-24-common-phrases-monica-plan.md`、架构 `/root/Projects/oss-maintenance-memory/plans/2026-12-24-common-phrases-monica-architecture.md`、任务记忆 `/root/Projects/oss-maintenance-memory/entries/`（`*common-phrases-monica*`、`*monica-imebridge-task8*`、`*monica-data-isolation-audit*`）。
- **结论（2026-12-25 post-release）：PR #41 已合并（squash merge `b0ad3f60b`，mergedAt `2026-12-25T13:46:50Z`）；Auto Release run `51794652099` success，release commit `3abff78f1`（`chore(release): v0.4.7`），tag `v0.4.7`，`VERSION=0.4.7`，GitHub Release <https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/tag/v0.4.7>，asset `Fcitx5-BibiKeyboard-0.4.7-test-arm64-v8a.apk`（60,554,795 bytes）。合并前最终 head `0300102c3` 的检查：`pr-title`/`test`/`develop`/ubuntu/windows pass；macOS-15-intel / macOS-26 jobs cancelled（未记为通过）。Monica fork 签名 run `51790078574` 仍为红 run（`Build and verify signed imeBridge APK` 失败，verify step exit 1；artifact `17851257303`，两 ABI），已按“红 run + Lead 本机 apksigner 独立校验 armv7/arm64 证书 SHA-256 `d292c71c...` 与 pin 一致 + Lead 接受”记录，不声称 workflow 绿灯；临时 GitHub Secrets 4 个已删除（keystore 曾临时上传，后续评估轮换）。无真机验证、无设备门禁（Biometric/Keystore/Binder/迁移/焦点恢复）与仅本地库迁移残余仍作为已接受残余保留，本记录不声称真机通过。Fcitx v0.4.7 发布时 Monica fork/API 未发布；post-release 期间 Monica fork 已发布非官方预发布 `V1.0.335-imebridge.1`（见 §8.2），`monica-bridge-api` 仍未打 tag/未发布（tags 0 / releases 0）。`Publish` workflow 在合并后因 GitHub Packages 401 失败（非 release gate，不影响 Release 产物）。**

## 0. 证据口径

- `[云端运行]`：当前 HEAD 上的 GitHub Actions 运行，附 run id / job 结论。
- `[本地历史运行]`：本地禁止 Gradle 之前记录的测试；只作历史证据，不替代当前 HEAD 云端验证。
- `[静态检查]`：脚本、源码或 XML 检查；不是编译、单测或运行时通过。
- `[评审记录]`：独立评审与修复记录；不等于设备验收通过。
- `[未验证]`：无设备、无环境或未执行。

本记录不把静态检查、评审或编译通过写成真机/运行时通过；未勾选项保持未勾选。

## 1. 云端 CI 证据

### 1.1 Fcitx PR #41（已合并；合并前最终 head `0300102c3`）

验证命令：`gh pr view 41 --repo Iksutuy/fcitx5-android-bibi-keyboard`、`gh pr checks 41 --repo Iksutuy/fcitx5-android-bibi-keyboard`、`gh run view 51794652099 --repo Iksutuy/fcitx5-android-bibi-keyboard`（2026-12-25）。PR 状态 `MERGED`，`mergedAt=2026-12-25T13:46:50Z`，squash merge commit `b0ad3f60b3cd5d03eb292dfd33b6f1d7dc93d671`，合并前最终 head `0300102c34fe04d0d8b674c7ba52787d7fcb9c62`；合并消息含 `ZH:`（迁移/GPL/MIT/LGPL/INTERNET/无真机残余/回退/pin），由 Lead 按用户授权执行。

合并前最终检查（head `0300102c3`）：

| workflow / run | job | 结论 |
| --- | --- | --- |
| CI / [51793615945](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/actions/runs/51793615945) | `pr-title` | pass |
| 同上 | `test` | pass（7m46s） |
| Nix / [51793615809](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/actions/runs/51793615809) | `develop` | pass（9m16s） |
| Pull Request / [51793615798](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/actions/runs/51793615798) | `build_pull_request (ubuntu-24.04)` | pass（10m22s） |
| 同上 | `build_pull_request (windows-2025)` | pass（12m8s） |
| 同上 | `build_pull_request (macos-15-intel)` | **cancelled（job 取消；未记为通过）** |
| 同上 | `build_pull_request (macos-26)` | **cancelled（同上）** |

- Pull Request run `51793615798` 的 workflow conclusion 为 `failure`（由 macOS-15-intel/macOS-26 job 取消导致）；不记为通过。
- 合并前历史检查（head `62e2d476e`）：runs `51791220299`（CI：`pr-title`/`test` pass）、`51791220337`（Nix：`develop` pass）、`51791220387`（Pull Request：ubuntu pass；windows 当时 pending；macos-15-intel/macos-26 jobs cancelled（基础设施，无 steps/runner））；不作为最终 head 的通过证据。
- 合并后发布：Auto Release run [51794652099](https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/actions/runs/51794652099) **success**（push `b0ad3f60b`）→ release commit `3abff78f14a07dfd9b63a80ad8b4eeb64de54877`（`chore(release): v0.4.7`）、tag `v0.4.7`（annotated tag object `cc9c3678a`）、`VERSION=0.4.7`、release notes `docs/releases/v0.4.7.md`；GitHub Release <https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/tag/v0.4.7> 已发布（`publishedAt=2026-12-25T13:54:51Z`，非 draft、非 prerelease），asset `Fcitx5-BibiKeyboard-0.4.7-test-arm64-v8a.apk`（60,554,795 bytes）。
- 合并后 push 工作流：CI、Nix、Build ARM64-v8a APK success；`Publish` run `51794652146` 失败（`:lib:*:publish` 向 GitHub Packages 返回 401 Unauthorized，非 release gate，不影响 GitHub Release 产物）。
- 合并后发布提交 `3abff78f1` 的 push 工作流：CI、Nix、Build ARM64-v8a APK、Auto Release 均 success。
- `test` job 过滤包含 `--tests "*Phrase*Test*"`、`--tests "*PendingPhraseFillTest*"`、`--tests "*PhraseBackupRulesTest*"`、`--tests "*MonicaBridge*Test*"`（见 `.github/workflows/ci.yml`），同时保留既有 `Asrkb`、`Speech`、`VoiceInputRouting`、`PinyinFuzzyPresets`、`PinyinLearningBackupRules`、`FcitxRawConfigStore` 等过滤。
- 本任务按 Lead 约束**未在本地运行 Gradle/编译**；上述运行对应合并前最终 PR head `0300102c3`（代码实现 HEAD `88fa8160a` 的 release pin 提交；含 `0ec791c92` Task 5 修复）。PR 已合并，不再有“当前检查在跑”的状态；macOS job cancelled 与 `Publish` 401 均如实记录，不按“PR 全检查绿/所有工作流绿”表述。

### 1.2 Monica fork

验证命令：`gh run view 51753197619 --repo Iksutuy/Monica`、`gh release view V1.0.335-imebridge.1 --repo Iksutuy/Monica`。

- `IME Bridge CI` run [51753197619](https://github.com/Iksutuy/Monica/actions/runs/51753197619)，HEAD `392038c`，`conclusion=success`；5 个 job 全部 success：
  - Compile and run IME bridge unit tests（113 tests）
  - Compile imeBridge variant
  - IME regression unit tests
  - Lint debug
  - Assemble debug APK
- 预发布构建 commit `dea1f8e66e11465b7431cf869196dd80bc19f920`（CI 签名验证 workflow 修复）；专项签名 run [51790078574](https://github.com/Iksutuy/Monica/actions/runs/51790078574) 为 **failure**（HEAD `dea1f8e`；`Build and verify signed imeBridge APK` job 失败，verify step exit 1；artifact `17851257303`），按“红 run + 独立证书校验 + Lead 接受”记录（§5 #2），不声称 workflow 绿灯。
- 真机/仪器测试、真实迁移未执行（见 §3、§9）；**post-release（2026-12-25T14:26:50Z）发布非官方预发布 `V1.0.335-imebridge.1`**（prerelease、非 draft；tag commit `da2de30` 仅文档；assets `Monica-Android-arm64-v8a-1.0.335-26122512-01.APK` 42,241,140 bytes、`Monica-Android-armeabi-v7a-1.0.335-26122512-01.APK` 39,159,532 bytes）；Fcitx v0.4.7 发布时 fork 尚未发布。

### 1.3 `monica-bridge-api`

- 仓库**无 CI workflow**（`gh run list --repo Iksutuy/monica-bridge-api` 为空）；Memory 记录评审后 JVM 测试 48 个，本轮未重跑（本地禁止 Gradle）。
- 固定 commit `8caa6f4` 同时被 Fcitx 与 Monica fork 的 submodule 引用；协议 v1 冻结；**未打 tag、未发布**（2026-12-25 核对：GitHub tags/releases 均为 0）。

## 2. 任务 / 门禁矩阵

| 任务/门禁 | 已完成 | 验证证据 | 独立评审结论 | 明确未验证 / 限制 |
| --- | --- | --- | --- | --- |
| Task 0（spike/门禁） | 0.4 数据隔离只读审计完成；用户决定 bridge 用独立 `:bridge` 进程、v1 只支持本地库、认证矩阵与迁移边界；0.3 许可证清单已记录 | `[评审记录]` `/root/Projects/oss-maintenance-memory/entries/2026-12-24-monica-data-isolation-audit.md`；Task 7 协议向量 `[本地历史运行]` | 审计为只读静态审计；**0.3 许可证/安全人工评审未完成** | **0.1 真机焦点恢复未执行/按未通过处理**（无设备）；0.2 官方 Monica inline autofill 真机检查未跑；0.5 双向签名/Android Keystore 真机 spike 挂起；API 23–29 真机未验证 |
| Task 1（本地数据层） | `phrasedb` Room 数据层、校验与仓库策略；提交 `704a200dd`、`2a0cb5cda` | `[本地历史运行]` `PhraseRepositoryPolicyTest` 37/37、`PhraseValidatorTest` 6/6、当时 CI 白名单 117 tests / 0 failures；`[云端运行]` PR #41 `test` pass | **通过**：无 Critical/Important；1 个 Important + Minor 已修复（`2a0cb5cda`） | Room instrumented 12 用例仅编译未运行；真机数据库未验证 |
| Task 2（加密与解锁会话） | AES-256-GCM、Keystore KEK/DEK、解锁会话与管理器；提交 `d8499cd48`、`670870ce3`、`3bd12d98a`；`androidx.biometric` pin `1.1.0`（1.4.0 需 compileSdk 36.1） | `[本地历史运行]` Task 2 58 tests（10+10+12+26）；`[云端运行]` PR #41 `test` pass | **第二轮通过**：首轮无 Critical，3 个 Important + Minor 已修复 | **真机 Android Keystore/硬件密钥、Biometric/设备凭据（API 30+）、auth-per-use、60s 超时、进程重启、密钥失效均未验证**；API<30 无设备凭据回退（仅强生物）；密钥失效重建流程未实现（见 §3） |
| Task 3（面板/工具栏） | 常用语面板、工具栏入口、最小真实 `commitPhrase`；提交 `335263c7e`、`a657673ef` | `[静态检查]` XML/源码断言；`[云端运行]` PR #41 `test` 与构建 pass | **有条件通过**：3 个 Important + 2 个 Minor 已修复；第二轮通过 | 真机面板/触控/焦点/锁屏/息屏未验证；无本地编译 |
| Task 4（Activities） | 编辑/搜索/管理/解锁 Activities 与面板接线；提交 `519b78b31`、`b99b630d5`、`06746569a` | `[静态检查]`；`[云端运行]` PR #41 `test` pass | **第二轮评审通过**：3 Critical + 4 Important 关闭（静态评审；云端 `06746569a` 及后续 `test` pass） | 真机解锁/编辑/搜索/管理/锁屏/息屏未验证；**密钥失效重建 API/按钮缺失**（仅 fail-closed 错误提示）；认证器能力未真机验证 |
| Task 5（IME 目标绑定/锁定） | 目标绑定填充、待填队列、锁定/恢复生命周期；提交 `4f441640e`、`e14d6b74e`、`7d35a345c`；后续 Task 5 修复 `0ec791c92`（browser/WebView 强目标）已落地 | `[云端运行]` PR #41 `test` 在 `7d35a345c` 与实现 HEAD `3c447f6d0` 通过（含 `*Phrase*Test*`、`PendingPhraseFillTest`）；`0ec791c92` 已随 PR #41 合并（§1.1） | **第二轮评审通过**（默认 `flag=false`；`flag=true` 隐藏路径在 `7d35a345c` 修复后通过） | **真机 InputConnection 身份、焦点恢复、`ACTION_SCREEN_OFF`、Biometric 时序、Keystore 解锁返回未验证**；**`PHRASE_INPUT_VIEW_RESTORE_ENABLED=false`，面板自动恢复关闭**；restore TTL 60s / pending 30s；未跟踪加密组超时通知限制；UnlockActivity 后台边界 |
| Task 6（备份/隐私/CI） | `phrasedb` 四个数据库文件在 cloud-backup/device-transfer/full-backup 排除；CI 过滤与 README 隐私说明；提交 `d5583c413` | `[本地历史运行]` `PhraseBackupRulesTest` 2/2、联合 48 tests / 0 failures；`python3 scripts/check_android_permissions.py` OK（17 manifests）；`[云端运行]` PR #41 `test` pass | **独立评审通过**：无 Critical/Important，Minor 已记录 | 真机备份/设备迁移检查未跑；测试只解析 XML 配置；无 adb 设备 |
| Task 7（MIT 协议模块） | `monica-bridge-api` v1：16 个 AIDL、canonical、15 条向量、48 JVM tests；提交 `328beca`、`8caa6f4`；两消费方 pin 同一 commit | `[本地历史运行]` 48 tests（memory）；API 仓库无 CI | **通过**：无 Critical；3 个 Important（文档/规范）+ Minor 已修复 | 未打 tag/未发布；无 CI；Android Keystore/Binder 真机属下游范围；最终安全/法律人工评审为有条件通过（静态，见 §5） |
| Task 8（Monica fork） | `:bridge` 独立进程服务、认证、白名单、设置、迁移/许可证文档；Task 8 证据 HEAD `392038c`；构建 commit `dea1f8e`（签名验证 workflow 修复）；预发布 tag commit `da2de30`（仅文档） | `[云端运行]` run 51753197619 5/5 success（113 tests、compile imeBridge、IME regression、lint、assembleDebug）；签名 run 51790078574 failure（verify exit 1） | **终审通过（本轮代码/CI）**：C-1/C-2/I-1..I-10 关闭；残余仅真机/仪器/迁移/协议签名成本等已记录（见 §3、§9） | **真机 BiometricPrompt/Keystore 成功路径、`MonicaImeBridgeServiceTest` 仪器测试、真实迁移、设置页设备行为、lzh 回退翻译未验证**；专用签名 run `51790078574` 红 run（verify exit 1，artifact `17851257303`，两 ABI）+ Lead 独立证书校验接受；**fork 非官方预发布 `V1.0.335-imebridge.1` 已发布（prerelease；Fcitx v0.4.7 发布时未发布）**；`assembleDebug` 不等于真机安装/运行；**真机未跑，不宣称通过（用户已接受残余）** |
| Task 9（Fcitx Monica 客户端） | 客户端、搜索/设置、信任校验、外部授权与填充；AIDL 库模块；提交 `08bcdf9b0`..`3c447f6d0` | `[云端运行]` 历史实现 head `3c447f6d0` 的 PR #41 `test` + ubuntu/windows/macos-15 构建 pass；`[静态检查]` XML、权限、无敏感日志/剪贴板/网络类 | **Lead 确认评审通过**；Critical/Important/Minor 修复在 `1554ac05f`，后续测试编译修复至 `3c447f6d0` | **真机 Binder/AIDL、证书 pin、身份密钥、双向握手、配对、外部授权页、取消/过期/锁屏、无 fork 场景未验证**；**自动恢复面板关闭，授权/搜索后需手动重新打开 Fcitx 键盘/面板**；pending secret 30s；Fcitx release pin 已在 `gradle.properties` 配置（`88fa8160a`）；签名 run `51790078574` 红 run（verify exit 1）+ 独立证书校验 + Lead 接受，fork 非官方预发布已发布；真机门禁按用户决策为已接受残余 |
| Task 10（验收/文档/版本） | 本验收记录、README/README_ZH 发布状态与第三方声明、根 `NOTICE`、记忆库 Task 10 条目与索引、版本评估与 v0.4.7 发布后文档更新 | `gh pr view` / `gh pr checks` / `gh run view` / `gh release view` 证据；`git diff --check`；记忆库 `scripts/test_search.py -v`（memory 仓库内） | Lead 已审阅并执行合并/发布；本 post-release 文档更新待 Lead 处理 PR | 真机/仪器/迁移残余仍未验证（已接受）；Fcitx 已合并且 v0.4.7 已发布；Monica fork 非官方预发布已发布、API 仍未发布；`Publish` workflow 401 失败记录在案 |

## 3. 关键未验证与已知限制

1. **无设备导致的核心门禁**：BiometricPrompt（API 30+ 强生物/设备凭据、API 26–29 强生物）、Android Keystore 硬件密钥与 auth-per-use、Binder/AIDL 真实往返、Monica 官方备份迁移、IME 焦点恢复/`InputConnection` 身份、屏幕关闭/锁屏/切应用/进程重启、系统 Autofill 重选均未在真机验证。当前环境无 adb 设备、无 `/dev/kvm`。用户明确不做真机验证，以上作为已接受的文档化残余记录，不宣称真机通过。
2. **Task 5 恢复开关**：`PHRASE_INPUT_VIEW_RESTORE_ENABLED=false`（`PhraseInputPolicies.kt`）；`InputView.startInput` 始终回退 `KeyboardWindow`。Task 0.1 真机 spike 未通过前不得开启。目标绑定填充、手动打开面板与显式确认路径的真机验收按用户决策为已接受残余（不宣称通过）。
3. **Task 9 自动恢复限制**：即使完成 Monica 授权/搜索，也不会自动恢复常用语面板；用户需手动重新打开 Fcitx 键盘/面板，随后按原宿主目标校验/确认，pending secret 30 秒内有效。设置页已按此说明引导。
4. **Task 8 真机测试未跑（用户已接受残余）**：`MonicaImeBridgeServiceTest` 仪器测试未落地；真实本地库迁移、设置页已安装 IME/证书解析、lzh 英文结构回退翻译均未验证。签名 run `51790078574`（Iksutuy/Monica，HEAD `dea1f8e`）的签名构建成功（artifact `17851257303`，两 ABI），但 `Build and verify signed imeBridge APK` job 失败、verify step 仍 exit 1（未输出证书/可能 apksigner 路径或 APK 查找；不再修/重跑）；Lead 用本机 apksigner 独立校验 armv7/arm64 证书 SHA-256 `d292c71c...` 与 pin 一致，按“红 run + 独立证书校验通过，由 Lead 接受”记录（不声称 workflow 绿灯）；临时 GitHub Secrets 4 个已删除，keystore 曾临时上传，后续评估轮换。**Monica fork 已发布非官方预发布 `V1.0.335-imebridge.1`（prerelease；Fcitx v0.4.7 发布时未发布）**；云端 113 个 JVM/Robolectric 测试通过不等于真机通过。
5. **密钥失效重建缺口**：`KEY_INVALIDATED` 等只展示 fail-closed 错误，不自动重建；“用户确认清空加密条目 + 重置 wrappedDek/keyVersion”尚无组合 API/按钮（Task 2/4 memory 记录）。
6. **API<30 无设备凭据回退**：API 26–29 仅强生物；无强生物/无安全锁屏不可用，不静默降级为明文。
7. **隐私边界**：备份排除有 XML 解析测试且无 `INTERNET`/`QUERY_ALL_PACKAGES`；但**设备端备份/迁移检查未执行**；`FLAG_SECURE`/`excludeFromRecents` 由静态与 wiring 测试覆盖。敏感 Activity 不进入最近任务。
8. **构建/发布状态**：PR #41 已合并（squash merge `b0ad3f60b`，mergedAt `2026-12-25T13:46:50Z`）；合并前最终 head `0300102c3` 检查 `pr-title`/`test`/`develop`/ubuntu/windows pass，macOS-15-intel/macOS-26 jobs cancelled（未记为通过）；Auto Release run `51794652099` success → release commit `3abff78f1`、tag `v0.4.7`、GitHub Release 与 asset `Fcitx5-BibiKeyboard-0.4.7-test-arm64-v8a.apk`（§1.1）；合并后 `Publish` run `51794652146` 因 GitHub Packages 401 失败（非 release gate）；API 仓库无 CI、未发版；Monica fork 签名 run `51790078574` 红 run（verify exit 1，artifact `17851257303`）按独立证书校验（`d292c71c...` 与 pin 一致）+ Lead 接受记录（不声称 workflow 绿灯），fork 已发布非官方预发布 `V1.0.335-imebridge.1`（prerelease；Fcitx v0.4.7 发布时未发布）；临时 GitHub Secrets 4 个已删除，评估轮换；Fcitx release pin 已配置（`88fa8160a`）。
9. **评审状态**：Task 4/5 第二轮评审通过、Task 6 独立评审通过（无 Critical/Important，Minor 已记录）、Task 8 终审通过（本轮代码/CI：C-1/C-2/I-1..I-10 关闭；残余真机/仪器/迁移/协议签名成本等已记录）；最终安全/许可证评审为**有条件通过（静态，无 Critical，5 个 Important）**；Important 闭环见 §5（#1 WebView 已修复并由 Task5 reviewer 通过；#2 以红 run + 独立证书校验 + Lead 接受关闭，非绿 run；#3 NOTICE 已补；#4 docs 已随 PR #41 合并（head `0300102c3`）；#5 INTERNET 已接受）；用户已接受无真机验证为残余（不宣称通过）；Fcitx PR 已合并并发布 v0.4.7；Monica fork 非官方预发布已发布，API 仍未发布（§9）。
10. **发布自动化翻译门禁（已解决）**：`scripts/auto_release.py` 的 `require_translations` 要求纳入发布的每个 commit body 带 `ZH:` 行；发布前 22 个实现/测试提交缺 `ZH:`（含 `0ec791c92`；docs 提交带 `ZH:`）。Lead 按用户授权使用带 `ZH:` 的 squash merge（merge commit `b0ad3f60b`）满足门禁；Auto Release run `51794652099` success，release planning 通过并发布 v0.4.7，release notes 含 ZH 全文。
11. **`:bridge` 网络权限边界（用户已接受）**：Monica fork 宿主应用声明 `INTERNET`，其 `:bridge` 进程继承该权限；Fcitx 应用本身无 `INTERNET`（静态检查通过）。用户已接受同 UID 继承该边界，不再要求权限级隔离；已在 release notes（`docs/releases/v0.4.7.md`）说明。
12. **浏览器/WebView 强目标修复**：Task 5 修复提交 `0ec791c92`（browser/WebView 强目标）已落地并经 Task5 reviewer 通过；PR #41 已合并（最终 head `0300102c3`，macOS jobs cancelled；§1.1）；真机验证为已接受残余。
13. **最终安全/许可证评审 Important 闭环**：#1 WebView 已修复（Task5 reviewer 通过）；#2 以红 run（run `51790078574`，verify exit 1）+ 独立证书校验（armv7/arm64 `d292c71c...` 与 pin 一致）+ Lead 接受关闭，非 workflow 绿灯；#3 NOTICE 已补；#4 docs 已随 PR #41 合并（head `0300102c3`）；#5 `:bridge` INTERNET 已接受。临时 GitHub Secrets 4 个已删除（keystore 曾临时上传，后续评估轮换）。剩余为真机/仪器/迁移残余（用户已接受）、API 未发布、secrets 轮换评估与后续真机验证；Fcitx 合并/发布已完成；Monica fork 非官方预发布已发布（不宣称稳定/官方）；详见 §5、§9。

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
  - 现状：PR #41 已合并；合并前最终 head `0300102c3` 检查 `pr-title`/`test`/`develop`/ubuntu/windows pass，macOS-15-intel/macOS-26 jobs cancelled（未记为通过）；真机 inline autofill/pinyin 相关门禁未执行（已接受残余）。
- [ ] 独立代码审查（每任务）与最终安全/许可证评审；记录未修复 Minor；签名协议单独安全评审（canonical/跨方法/重放/配对/响应验签）。
  - 现状：Task 4/5 第二轮评审通过、Task 6 独立评审通过、Task 8 终审通过（本轮代码/CI，C-1/C-2/I-1..I-10 关闭）；最终安全/许可证评审为**有条件通过（静态，无 Critical，5 个 Important）**，Important #1-#5 闭环见 §5（#2 以红 run + 独立证书校验 + Lead 接受关闭，非绿 run；#4 docs 已随 PR #41 合并（head `0300102c3`））；Task 8 残余真机/仪器/迁移/协议签名成本等已记录；用户已接受无真机验证为残余；Fcitx 已合并并发布 v0.4.7，Monica fork/API 未发布（§9）。
- [ ] 发布前用户授权；Fcitx 与 fork 分别打 tag/发版，release notes 说明权限、GPL、限制和回退；不把 fork 当作官方 Monica。
  - 现状：Fcitx 用户授权已执行：PR #41 已合并（squash merge `b0ad3f60b`），Auto Release run `51794652099` success，v0.4.7 已发布（release commit `3abff78f1`、tag `v0.4.7`、Release + asset `Fcitx5-BibiKeyboard-0.4.7-test-arm64-v8a.apk`），release notes `docs/releases/v0.4.7.md` 已包含 `:bridge` INTERNET、GPL/MIT/LGPL、仅本地库迁移、无真机残余、回退与 pin；签名按“红 run + 独立证书校验 + Lead 接受”关闭（非 workflow 绿灯）；README “开发中”已在本 post-release docs 更新中移除。Monica fork 已发布非官方预发布 `V1.0.335-imebridge.1`（prerelease、非官方；release notes `docs/ime-bridge/RELEASE_NOTES.md`）；API 仓库无 tag/Release；该项因 fork 仅非官方预发布、API 未发版保持未勾选；不把 fork 当官方 Monica。

## 5. 许可证、fork 与签名声明

- **Fcitx 仓库**：LGPL-2.1（`LICENSE`）；本轮改动未复制 Monica GPL-3.0 的 Kotlin/AIDL 源码。Fcitx 只引用独立 MIT 协议仓库 `Iksutuy/monica-bridge-api` 的 submodule（`libs/monica-bridge-api` @ `8caa6f4`），并按 MIT 契约实现自己的客户端；`lib/monica-bridge-api` 为编译该子模块的本地包装模块，不是复制修改的协议源码。根目录新增 `NOTICE` 记录该 MIT 归属、submodule 固定 commit、版权与许可证文本/链接；未修改 LGPL-2.1 `LICENSE` 主体，未修改 API 仓库/pin。
- **Monica fork**：基于 `Monica-Pass/Monica` 的 GPL-3.0 衍生修改（保留原版权与许可证），新增 `:bridge` 服务、认证、白名单、设置、`imeBridge` 构建变体与文档；对外分发修改版二进制时须履行 GPL-3.0 源码提供义务。**它不是官方 Monica 发布版本**，不得以官方名义发布。包名保持 `takagi.ru.monica` 以便同包名迁移，但签名证书不同。当前 fork 已发布非官方预发布 `V1.0.335-imebridge.1`（prerelease；构建 commit `dea1f8e`，tag commit `da2de30` 仅文档）；Fcitx v0.4.7 发布时 fork 尚未发布。
- **签名**：fork `imeBridge` 构建使用仓库外专用 keystore（`/root/Projects/monica-signing/monica-imebridge-release.jks`，不提交），证书 SHA-256 `D2:92:C7:1C:EA:0C:5C:72:8E:7C:F3:FC:21:80:2E:2D:68:52:E9:7F:FA:69:9F:07:74:9D:41:37:A9:5F:98:30`；未配置签名时 `assembleImeBridge`/打包任务失败快检。Fcitx 侧 release 通过 `MONICA_BRIDGE_RELEASE_CERT_SHA256`（或 Gradle 属性 `monicaBridgeReleaseCertSha256`）pin 该证书；debug 仅信任调试证书；release 缺失/非法 pin 时客户端 fail-closed。**Fcitx 已在 `gradle.properties` 配置 `monicaBridgeReleaseCertSha256=D2:92:...`（提交 `88fa8160a`）；实际签名流程使用 GitHub encrypted Secrets 临时上传 keystore 执行云端签名构建（用户授权），临时 GitHub Secrets 4 个已删除（keystore 曾临时上传，后续评估轮换），并非“keystore 不离开本机”。此前 runs `51780850108`/`51786840344` 的签名构建成功（artifact `17849689163`）；最终 run `51790078574` 签名构建再次成功（artifact `17851257303`，两 ABI），但 `Verify APK certificate SHA-256` 仍 exit 1（未输出证书/可能 apksigner 路径或 APK 查找；不再修/重跑）。Lead 用本机 apksigner 独立校验 armv7/arm64 证书 SHA-256 `d292c71c...` 与 pin 一致（release-gate 已核对两 ABI）；按“红 run + 独立证书校验通过，由 Lead 接受”记录，不声称 workflow 绿灯。**
- **人工评审**：最终安全/许可证评审为**有条件通过（静态，无 Critical，5 个 Important）**；Important #1-#5 闭环见下；未修复 Minor 记录以评审记录为准；本记录不替代法律意见。

### 最终安全/许可证评审 Important 闭环（2026-12-25）

- 结论：**有条件通过（静态）**；无 Critical，5 个 Important。
- **#1 浏览器/WebView 强目标**：Task 5 提交 `0ec791c92` 修复，Task5 reviewer 通过。
- **#2 签名验证**：已关闭（红 run + 独立证书校验 + Lead 接受，非绿 run）；run `51790078574` 签名构建成功（artifact `17851257303`，两 ABI），但 verify step 仍 exit 1（未输出证书/可能 apksigner 路径或 APK 查找；不再修/重跑）；Lead 本机 apksigner 校验 armv7/arm64 证书 SHA-256 `d292c71c...` 与 pin 一致；临时 GitHub Secrets 4 个已删除，keystore 曾临时上传，后续评估轮换。
- **#3 MIT 第三方归属/NOTICE**：已在本分支根新增 `NOTICE`（`monica-bridge-api` MIT、submodule 固定 `8caa6f4382d389f0bd783581818b72c404085087`、版权与完整 MIT 文本/链接）；README/README_ZH/验收文档已引用；未修改 LGPL-2.1 `LICENSE` 主体、未修改 API 仓库/pin。
- **#4 docs**：已随 PR #41 合并（合并前最终 head `0300102c3`）；本 post-release README/验收文档更新位于 `docs/v0.4.7-release-status`（基于 `master` `3abff78f1`，docs-only，待 Lead 处理 PR）。
- **#5 `:bridge` 继承 `INTERNET`**：用户已接受（Fcitx 无 `INTERNET`；不要求权限级隔离）。
- **剩余残余**：真机/仪器/迁移（用户明确不做真机验证，接受为文档化残余）；Fcitx 合并/发布与 release notes 已完成（`b0ad3f60b`、`3abff78f1`、tag `v0.4.7`、`docs/releases/v0.4.7.md`）；Monica fork 已发布非官方预发布 `V1.0.335-imebridge.1`；`monica-bridge-api` 未打 tag/未发布 Release；签名已按红 run + 独立证书校验接受，临时 Secrets 已删除，轮换评估列为后续；后续真机验证与 API 仓库 CI/tag 仍待处理。

## 6. 数据迁移与 ZIP 边界

- 官方 Monica 的加密备份（`.enc.zip`）在 v1 **只覆盖本地密码库**；KeePass、MDBX、Bitwarden 来源后置，不包含在 ZIP 迁移范围内，也不得声称已迁移。
- 文档流程（`/root/Projects/monica-imebridge/docs/ime-bridge/README.md`）：官方应用导出加密备份 → 保留原安装直到验证 → 卸载官方（同包名不同签名不能覆盖安装，卸载会清数据）→ 安装 fork → 用相同主密码导入 → 验证旧记录/搜索/单条密码读取/新建 → 重新选择系统 AutofillService。
- 计划内的第二设备/无第二设备替代流程（导出测试备份 + 真实备份 → 校验 → 卸载官方 → 安装 fork → 先导入测试备份 → 再导入真实备份）**尚未在真机执行**（用户明确不做真机验证，作为已接受残余）；本地 Room 投影不等于真实 ZIP 迁移。
- 其他密码源（KeePass/MDBX/Bitwarden）需后续单独说明/手工迁移；当前不返回假数据，不声称由 ZIP 覆盖。

## 7. 回退方案

1. **功能开关回退（发布后仍适用）**：保持 `PHRASE_INPUT_VIEW_RESTORE_ENABLED=false`；Monica 桥设置默认关闭，关闭开关并移除 allowlist/本地配对后客户端不可用；无 fork/未授权/证书不匹配时显示明确不可用状态，不提供假列表。无需改数据路径。
2. **版本回退（发布后）**：当前发布为 `v0.4.7`；回退 PR 或使用上一版 `v0.4.6`；常用语使用独立 `phrasedb`，不触碰 `ClipboardDatabase`/`ClipboardManager` 数据路径。注意 Android 降级需卸载，且 `phrasedb` 已被有意排除出备份，降级/卸载会丢失本地常用语和加密组；优先通过修复补丁发布而非降级。
3. **Monica fork 回退**：迁移前保留官方加密备份；回退时卸载 fork → 重新安装官方 → 导入备份（其他来源需手工迁移）；卸载/安装会清空系统 AutofillService 选择，需用户重新选择并复选引导。因签名不同，不能就地覆盖安装。
4. **密钥/凭据失效**：当前 fail-closed，不自动清库、不自动重建密钥；无“删除并重建”重置流程，需作为后续产品决策/实现补上，不能把卸载重装当作自动恢复手段。
5. **配置/签名回退**：Fcitx release 必须显式配置 fork 证书 pin；未配置时 fail-closed；fork 未配置专用签名时 `assembleImeBridge` 构建失败，不影响 debug/release 既有构建。

## 8. 版本评估与发布结果

### 8.1 Fcitx

- 发布前 `VERSION=0.4.6`；发布后 `VERSION=0.4.7`（release commit `3abff78f1`）；`release-config.json`：`versionLine=0.4`、`bumpCeiling=patch`、`tagPrefix=v`；规则文档 `docs/repository-management.md`：`feat` → minor，`fix`/`perf` → patch，breaking → major（0.x 时降到 minor）；`versionLine` 限定在 0.4 线，`bumpCeiling` 封顶 bump。
- `3c447f6d0` 的 21 个实现提交含 **7 个 `feat`、11 个 `fix`、3 个 `test`，无 breaking**；后续 `0ec791c92`（fix）与 `88fa8160a`（build）及 docs 提交不改变 0.4.7 结论；新增常用语数据层/加密组/面板/Activities/IME 目标绑定/Monica 客户端，属于**功能级（语义 minor）变更**；但与现有剪贴板、工具栏、数据路径兼容，无对外 API/数据格式破坏，兼容性影响为补充型。安全敏感度高；真机门禁按用户决策为已接受残余（不宣称通过）。
- **按仓库当前配置的独立判定：下一个应使用 `0.4.7`（patch）**。原因：`versionLine=0.4` + `bumpCeiling=patch` 将 `feat` 的 minor 计算封顶为 patch；`scripts/auto_release.py` 会以 `v0.4.6` 为最后一个 0.4 线 release tag 计算下一 patch；计划亦预期 0.4.7。
- **不建议直接升 `0.5.0`**：仓库已有 `v0.5.1`–`v0.5.9` 的 qingjian 0.5.x 预发布线（`v0.5.9` 在 `fcitx5-qingjian`），且历史上已有 `chore(release): v0.5.0` 提交；直接升 0.5.0 会与既有 0.5 线冲突。如产品要语义 minor，需用户单独批准并同步修改 `versionLine`/版本配置，处理与既有 0.5.x 的关系。
- **发布决定与结果（2026-12-25）**：PR #41 已合并（squash merge `b0ad3f60b`，合并前最终 head `0300102c3`；`pr-title`/`test`/`develop`/ubuntu/windows pass，macOS-15-intel/macOS-26 jobs cancelled）；Auto Release run `51794652099` success → release commit `3abff78f1`、tag `v0.4.7`、`VERSION=0.4.7`、GitHub Release 与 asset `Fcitx5-BibiKeyboard-0.4.7-test-arm64-v8a.apk`、release notes `docs/releases/v0.4.7.md`。签名按“红 run（run `51790078574`，verify exit 1）+ 独立证书校验通过（armv7/arm64 `d292c71c...` 与 pin 一致），由 Lead 接受”关闭（不声称 workflow 绿灯；临时 GitHub Secrets 4 个已删除，后续评估轮换）；`ZH:` 门禁由带 `ZH:` 的 squash merge 满足。真机门禁为已接受残余；README “开发中”已在 post-release docs 更新中移除；Monica fork/API 未发布。

### 8.2 Monica fork（单独版本）

- 版本基线：`baseVersionName=1.0.335`、`appVersionCode=12`（官方 `versionCode` 有意冻结以支持同签名回退；fork 签名不同，迁移仍需卸载重装），现有基线标签 `V1.0.335-26121712-02`；**不修改其版本文件**。
- 建议：使用**独立预发布标识**，例如 tag `V1.0.335-imebridge.1`（或沿用构建日期/序号格式的 `V1.0.335-26121712-02-imebridge.1`），versionName 加 `-imebridge.1` 后缀；不重用官方 tag/Release，不发到官方渠道，发布说明明确 GPL-3.0 修改版、桥来源、同包名不同签名、仅本地库迁移与未验证范围。最终命名由维护者确认。
- 当前发布状态（2026-12-25T14:26:50Z）：**非官方预发布 `V1.0.335-imebridge.1` 已发布**（prerelease、非 draft；tag commit `da2de30` 仅文档，构建 commit `dea1f8e`；assets `Monica-Android-arm64-v8a-1.0.335-26122512-01.APK` 42,241,140 bytes 与 `Monica-Android-armeabi-v7a-1.0.335-26122512-01.APK` 39,159,532 bytes；release notes `docs/ime-bridge/RELEASE_NOTES.md`）；签名 run `51790078574` 为红 run，按独立校验 + Lead 接受记录；Fcitx v0.4.7 发布时 fork 尚未发布；不声称真机通过。

### 8.3 `monica-bridge-api`（关联记录）

- 当前未打 tag、无 CI，仅以 commit `8caa6f4` pin；2026-12-25 核对 GitHub tags/releases 均为 0，仍未发布；若需首个公开版本，memory 建议 `1.0.0`（协议 v1 契约），评审前可用 `0.1.0` 预发布；是否发布由维护者/Lead 决定，本任务不执行发布。

## 9. 合并/发布授权、已知残余与后续

**状态（2026-12-25 post-release）：**

- PR #41 已合并（squash merge `b0ad3f60b3cd5d03eb292dfd33b6f1d7dc93d671`，`mergedAt=2026-12-25T13:46:50Z`）；合并前最终 head `0300102c3` 检查 `pr-title`/`test`/`develop`/ubuntu/windows pass，macOS-15-intel/macOS-26 jobs cancelled（未记为通过）；代码实现 HEAD `88fa8160a`。
- Auto Release run `51794652099` **success**：release commit `3abff78f1`（`chore(release): v0.4.7`）、tag `v0.4.7`、`VERSION=0.4.7`、GitHub Release <https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/tag/v0.4.7>、asset `Fcitx5-BibiKeyboard-0.4.7-test-arm64-v8a.apk`（60,554,795 bytes）、release notes `docs/releases/v0.4.7.md`。
- README/README_ZH 与验收记录已在本 `docs/v0.4.7-release-status`（基于 `master` `3abff78f1`，docs-only）更新：移除“（开发中）/in development”，标注 v0.4.7 已发布并链接 Release；该 docs 分支仅本地提交，待 Lead 处理 PR/push。
- 合并后 `Publish` run `51794652146` 因 GitHub Packages 401 Unauthorized 失败（非 release gate）；合并后 CI/Nix/Build ARM64-v8a APK success；发布提交 `3abff78f1` 的 push 工作流 CI/Nix/Build ARM64-v8a APK/Auto Release success。
- **Monica fork 已发布非官方预发布 `V1.0.335-imebridge.1`（prerelease；Fcitx v0.4.7 发布时未发布）；`monica-bridge-api` 无 tag/无 CI/未发布**；签名 run `51790078574` 仍为红 run，按独立证书校验 + Lead 接受记录，不声称 workflow 绿灯。

**用户决策（2026-12-25）：**

- 接受 `:bridge` 与主应用同 UID 继承 Monica `INTERNET` 的边界（Fcitx 本身无 `INTERNET`）；不再要求权限级隔离。
- 签名验证使用 GitHub encrypted Secrets 临时上传 keystore 执行云端签名构建（用户授权）；临时 GitHub Secrets 4 个已删除（keystore 曾临时上传，后续评估轮换）；不是“keystore 不离开本机”。Fcitx release pin `monicaBridgeReleaseCertSha256=D2:92...`（提交 `88fa8160a`）。最终 run `51790078574` 签名构建成功（artifact `17851257303`，两 ABI），但 verify step 仍 exit 1（未输出证书/可能 apksigner 路径或 APK 查找；不再修/重跑）；Lead 本机 apksigner 独立校验 armv7/arm64 证书 SHA-256 `d292c71c...` 与 pin 一致；按“红 run + 独立证书校验通过，由 Lead 接受”记录，不声称 workflow 绿灯。
- 用户明确不做真机验证，接受无设备门禁（Biometric/Keystore/Binder/迁移/焦点恢复）为文档化残余；不宣称真机通过。
- README/README_ZH 的“（开发中）/in development”已在本 post-release docs 更新中移除。

**发布后待办 / 未发布项：**

- [x] PR #41 合并与 v0.4.7 发布（Lead 按用户授权执行）：squash merge（带 `ZH:` 消息，`b0ad3f60b`）→ Auto Release `51794652099` success；`ZH:` 门禁满足，release planning 通过。
- [x] release notes：`docs/releases/v0.4.7.md` 已生成，包含 `:bridge` INTERNET、GPL-3.0/MIT/LGPL、仅本地库迁移、无真机残余、自动恢复关闭、回退方案、签名与版本说明。
- [ ] 本 post-release docs 分支（`docs/v0.4.7-release-status`）push 与 PR：仅本地提交，待 Lead 处理。
- [ ] API 后续：`monica-bridge-api` 仍未打 tag、无 CI、未发布，tag/CI 决定单独处理；fork 已发布非官方预发布 `V1.0.335-imebridge.1`（后续 stable/官方边界另行决定）；不把 fork 当官方 Monica。
- [ ] 其他：密钥失效重建流程产品决策；Task 5 `PHRASE_INPUT_VIEW_RESTORE_ENABLED` 保持 false（除非未来真机 spike）；`lzh` 翻译人工补齐；Task 8 残余（真机/仪器/迁移/协议签名成本）已记录；secrets 轮换评估；`Publish` 401 后续评估。
- [ ] 真机/仪器/迁移验证：用户明确不做；维持已接受残余，不宣称通过。

**已接受残余 / 状态说明（不宣称通过、按用户决策不作为发布阻断）：**

- 无设备真机验证：Biometric/设备凭据/Keystore、Binder/AIDL、Monica 官方备份迁移、IME 焦点/`InputConnection`、屏幕关闭/锁屏/切应用/进程重启、系统 Autofill 重选均未执行；用户已接受为文档化残余。
- `:bridge` 继承 Monica `INTERNET`（同 UID）；Fcitx 无 `INTERNET`；不再要求权限级隔离。
- 迁移仅覆盖本地密码库；KeePass/MDBX/Bitwarden 后置。
- Task 9 自动恢复面板仍关闭（授权/搜索后手动重新打开）；pending secret 30s。
- 签名：红 run（Iksutuy/Monica run `51790078574`，`Build and verify signed imeBridge APK` 失败、verify exit 1；签名构建成功 artifact `17851257303`，两 ABI）+ Lead 本机 apksigner 独立校验 armv7/arm64 证书 SHA-256 `d292c71c...` 与 pin 一致，由 Lead 接受；不声称 workflow 绿灯；临时 GitHub Secrets 4 个已删除（keystore 曾临时上传，后续评估轮换）。
- PR 检查：PR #41 已合并；合并前最终 head `0300102c3`：`pr-title`/`test`/`develop`/ubuntu/windows pass，macOS-15-intel/macOS-26 jobs cancelled（未记为通过）；历史 head `62e2d476e`（windows pending、macOS jobs cancelled）与 `ab0186b1e` 记录保留，不作为最终 head 通过证据。
- 最终安全/许可证评审：有条件通过（静态），无 Critical，5 个 Important；Important 闭环：#1 WebView 由 `0ec791c92` 修复并经 Task5 reviewer 通过；#2 已关闭（红 run + 独立证书校验 + Lead 接受，非 workflow 绿灯）；#3 MIT NOTICE 已补；#4 docs 已随 PR #41 合并（head `0300102c3`）；#5 INTERNET 已接受。未修复 Minor 记录以评审记录为准。
- 评审：Task 4/5 第二轮、Task 6 独立、Task 8 终审（本轮代码/CI）、Task 9 评审已通过；Task 8 真机/仪器/迁移未跑（已接受残余）。

**后续（发布后，如需要）：**

- README/README_ZH 的“（开发中）/in development”已在本 post-release docs 更新中移除（`docs/v0.4.7-release-status`）。
- 评估轮换临时上传过的 keystore/签名凭据（临时 GitHub Secrets 4 个已删除）。
- 若未来做真机验证，按计划 Task 10 矩阵补 Biometric/Keystore/Binder/迁移/焦点证据；当前用户明确不做。
- KeePass/MDBX/Bitwarden 迁移、密钥失效重置流程、lzh 翻译、API 仓库 CI/tag、fork 发布/签名细节按后续任务处理。
- `monica-bridge-api` 仍未发布；未来发布按 §8.3 处理；Monica fork 预发布 `V1.0.335-imebridge.1` 已发布，后续 stable/官方边界按 §8.2 处理；`Publish` 401（GitHub Packages 凭据）与 macOS CI 重跑另行评估。

## 10. 证据索引

- 计划/架构：`/root/Projects/oss-maintenance-memory/plans/2026-12-24-common-phrases-monica-plan.md`、同目录 `...-architecture.md`
- 任务记忆：`/root/Projects/oss-maintenance-memory/entries/2026-12-24-common-phrases-monica-task1.md`、`task2`、`task3`、`task4`、`task6`、`...monica-imebridge-task8.md`、`2026-12-25-common-phrases-monica-task5.md`、`...task9.md`、`...task10.md`、`2026-12-24-monica-data-isolation-audit.md`
- 代码/配置：`.github/workflows/ci.yml`、`app/src/main/java/org/fcitx/fcitx5/android/{data/phrase,data/monica,input/phrase,ui/phrase}/`、`lib/monica-bridge-api/`、`libs/monica-bridge-api/`、`app/build.gradle.kts`、`gradle.properties`、`release-config.json`、`docs/repository-management.md`
- 云端：PR #41 <https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/pull/41>（**已合并**，squash merge `b0ad3f60b`，合并前最终 head `0300102c3`）；合并前最终检查 runs `51793615945`（CI）/`51793615809`（Nix）/`51793615798`（Pull Request：ubuntu/windows pass，macOS jobs cancelled）；Auto Release run `51794652099` success；release commit `3abff78f1`，tag `v0.4.7`，Release <https://github.com/Iksutuy/fcitx5-android-bibi-keyboard/releases/tag/v0.4.7>，asset `Fcitx5-BibiKeyboard-0.4.7-test-arm64-v8a.apk`（60,554,795 bytes）；合并后 `Publish` run `51794652146` 401 失败（非 release gate）；发布提交 push runs `51795587670`/`51795587691`/`51795587701`/`51795587706` success；历史 head `62e2d476e` runs `51791220299`/`51791220337`/`51791220387`；历史实现 HEAD `3c447f6d0` runs `51728956442`/`51728956446`/`51728956492`；签名 runs `51780850108`/`51786840344`（artifact `17849689163`）；最终 run `51790078574`（Iksutuy/Monica，HEAD `dea1f8e`）红 run（verify exit 1；artifact `17851257303`，两 ABI）；Lead 本机 apksigner 独立校验 armv7/arm64 证书 `d292c71c...` 与 pin 一致（红 run + 独立证书校验由 Lead 接受，不声称 workflow 绿灯）；临时 GitHub Secrets 4 个已删除；fork run `51753197619`；fork 非官方预发布 `V1.0.335-imebridge.1`（prerelease、非 draft，2026-12-25T14:26:50Z；tag `da2de30` 仅文档，构建 `dea1f8e`，assets 两 ABI）；API commit `8caa6f4382d389f0bd783581818b72c404085087`，未打 tag/未发布（tags 0 / releases 0）；post-release docs 分支 `docs/v0.4.7-release-status`（基于 `3abff78f1`）
- 许可证：`LICENSE`（Fcitx LGPL-2.1）；根 `NOTICE`（`monica-bridge-api` MIT 归属、固定 commit `8caa6f4` 与许可证文本/链接）；fork 根 `LICENSE`（GPL-3.0）；`libs/monica-bridge-api/LICENSE`（MIT）

## v0.4.7 真机反馈与 v0.4.8 OEM Keystore 修复（记录中）

- 用户在 Xiaomi HyperOS（Android 16 / API 36）安装 release v0.4.7 后，点击“解锁加密分组”出现“加密密钥不可用”弹窗；设备日志未包含 App 内部异常文本。
- 根因假设：部分小米/OPPO Keymaster 在 `setInvalidatedByBiometricEnrollment(true)` 时抛出 `ProviderException: Keystore key generation failed`；旧实现由 `RuntimeException` → `KEY_CREATION_FAILED` → `KEY_UNAVAILABLE` 展示该弹窗（有公开同类案例，但本机堆栈未取得）。
- 修复：`PhraseKeygenFallbackPolicy` 仅对支持该失效标志的 API 24+ 的 `ProviderException` 降级重试一次（关闭该标志）；API 23 不重试；二次失败仍 fail-closed；已有 alias 不进入生成路径。
- 安全残余：Android Keystore 会把多种 `KeyStoreException` 包装为 `ProviderException`，无法仅按类型精确区分；降级成功的 KEK 在新增/删除生物识别时不会自动失效。该残余按已接受风险记录；仍满足 API 30+ 强生物/设备凭据与 API 23–29 仅强生物识别的认证参数（不改变常用语加密分组的认证器矩阵；常用语加密分组不提供主密码回退）。
- 未验证：无真机/仪器测试；需用户在安装 v0.4.8 后验证指纹解锁。若仍失败，需要 `adb logcat` 中 `AndroidKeyStore`/`ProviderException`/`UserNotAuthenticatedException` 原始堆栈以区分 Keystore 创建失败与 Cipher.init 失败。

## 11. 常用语备用密码解锁扩展（2026-12-25，独立分支 `feat/phrase-password-fallback`）

- 基线：`origin/master` v0.4.8 `7f18449be`；实现提交 `3e9ec46f4`（`feat(phrase): add password fallback for encrypted phrase group`），复审修复提交 `e1d818244`（`fix(phrase): harden password fallback cancellation, dialog races and schema gate`）；PR #44；未修改 release 配置、未触碰 Task 8/Monica。
- 范围：为固定加密常用语组增加**备用密码**解锁与设置/修改/移除；不改动指纹/设备凭据解锁链路、不改变现有加密条目格式与 AAD，不增加明文降级。
- 数据与加密：
  - 密码规则：4–64 个 Unicode 码点、任意非空白字符；空白字符一律拒绝（不 trim）；未配对的 Unicode 代理项返回 `PASSWORD_INVALID_CHARACTER`（不静默替换成不同字节）。纯逻辑在 `PhrasePasswordPolicy`，JVM 单测覆盖长度/码点/空白/非法代理项/节流边界。
  - KDF：`PhrasePasswordKdf` 用纯 Kotlin/JCA 实现 PBKDF2-HMAC-SHA256（`Mac("HmacSHA256")`），避免 `SecretKeyFactory` 的 API 26+ 限制；输出 32 字节 AES-256 KEK。默认迭代 `210_000`（合法范围 `10_000..1_000_000`），每次随机 16 字节 salt，迭代次数入库；解锁时使用库中存储值。
  - 密码包装：用现有 `PhraseCrypto`（AES-256-GCM）包装 DEK，AAD 独立 domain `phrasedb:v1:group-password:<groupId>:<keyVersion>`；与指纹包装共享 `keyVersion`，修改/清除密码不改 `keyVersion`、不重写指纹包装。密码只以 `CharArray` 传入管理器并在 `finally` 清零；KDF 临时字节尽力清零（JVM/`SecretKeySpec` 副本无法绝对擦除，KDoc 已如实说明）；密码不写 Intent/SharedPreferences/日志/备份。仓库校验密码 nonce 必须 12 字节、包装密文至少 48 字节（32B DEK + 16B GCM 标签）。
  - 数据模型：`PhrasePasswordWrap`（密文/nonce/salt/迭代次数，按内容比较、脱敏 `toString`）；`PhraseGroupSecret.passwordWrap`；Room `phrasedb` v1→v2 仅向 `phrase_group` 追加 4 个可空列 `passwordWrappedDek`/`passwordWrapNonce`/`passwordSalt`/`passwordIterations`；迁移为 4 条 `ALTER TABLE ADD COLUMN`，不启用破坏性迁移。**`2.json` 以云端 KSP 实际生成结果为准**：CI `test` 作业上传 `room-schemas` artifact，并用 `git status --porcelain -- app/schemas/` 门禁校验 KSP 重新生成后工作区是否变化；本地不手写/不自证 identityHash。PR #44 CI run `51828864183` 的 `room-schemas` artifact 中 KSP 生成的 `2.json` 与仓库提交文件逐字节一致，`identityHash = c1bf52e9fce3292f0f20fb8ca85db73b`（v1 `1.json` 亦一致）；该 run 的 unit tests 因一次仓库回归失败，修复后由后续 CI 重跑确认。最终代码 head `abc34892e` 的 CI run `51831290157` **success**：JVM 单测通过、`room-schemas` 上传成功、`Verify Room schema export is committed` 通过、`Compile Android instrumented tests`（`compileDebugAndroidTestKotlin`）编译通过。
  - 状态机：`NOT_CONFIGURED_EMPTY`（空加密组，可纯密码初始化）/`NOT_CONFIGURED_FINGERPRINT`（已有指纹包装未设密码，只能先指纹解锁后在管理页设置）/`CONFIGURED_FINGERPRINT`（指纹+密码双包装）/`CONFIGURED_PASSWORD_ONLY`（纯密码组，`keyVersion=1`、`wrappedDek=null`、`passwordWrap!=null`）。纯密码组清除备用密码会孤立 DEK，仓库/管理器 fail-closed 拒绝；只有指纹包装仍完整时才允许清除。密码-only 组的指纹路径因 `keyVersion` 非 0 自动 fail-closed；不提供错误密码提示以泄露细节。
  - 失败节流：按分组、仅内存；允许 5 次失败（`remainingAttempts = (5 - failed).coerceAtLeast(0)`，初始 5、4 次失败后 1、第 5 次失败后 0 并冷却），第 5 次失败后开始 30 秒冷却，之后每次翻倍、封顶 300 秒；**仅成功密码解锁/纯密码初始化清零**；指纹/设备凭据解锁成功、设置/修改/移除备用密码、锁定均不清零；进程重启不保留（残余风险）。冷却期间不执行 KDF、即使密码正确也不放行，且不因锁定而重置，避免反复锁定绕过。
- UI：
  - 解锁页初始读取密码状态：纯密码组直接显示密码面板；其余显示“选择解锁方式”（主按钮为指纹/锁屏验证，另一按钮为“使用/设置备用密码”）。空组可从解锁页设置并初始化纯密码组；已有指纹包装未设密码时仅显示“请先用指纹或锁屏验证解锁，然后在管理页设置”提示，不在解锁页提供绕过。
  - 密码面板：密码/确认框均 `textPassword` 掩码、`importantForAutofill=no`、`saveEnabled=false`、`freezesText=false`；本地校验格式与两次一致后调用管理器；显示剩余次数与冷却倒计时；密码面板可见时 `onPause`/`onStop`/离屏/返回/销毁清空输入并取消在途任务，取消时调用 `vaultManager.lock(groupId)` 使管理器在提交前 fail-closed；管理器在 KDF 后、重读元数据后、写库后提交会话前调用 `currentCoroutineContext().ensureActive()`；成功走统一成功路径，不写 Intent。
  - 管理页：仅在选中加密组且会话已解锁时显示“设置/修改备用密码”；对话框支持设置/修改，`CONFIGURED_FINGERPRINT` 时提供移除并二次确认；新增 `passwordSaving`/`passwordSaveJob`/`passwordRemoveJob` 保护：保存中禁用 positive/negative/neutral、输入框与 IME Done，并 `setCancelable(false)` 禁止返回/点外部关闭；移除前取消保存并二次确认；`onPause`/`onStop`/`onDestroy` 取消在途操作、关闭密码对话框并清空输入；密码对话框与所有管理对话框 Window 设置 `FLAG_SECURE`；会话过期/锁定 fail-closed 刷新锁定态。
  - 新增字符串全部同时落在 `values/strings.xml` 与 `values-zh-rCN/strings.xml`；新增布局无硬编码用户文案。
- 测试与静态验证：
  - 新增/更新 JVM 测试：`PhrasePasswordPolicyTest`（含非法代理项）、`PhrasePasswordKdfTest`（RFC/NIST 及中文固定向量）、`PhraseCryptoTest`（passwordWrap AAD 独立 domain/非法参数）、`PhraseUnlockMessagesTest`、`PhraseRepositoryPolicyTest`（密码包装策略/fail-closed/防御性拷贝/共享 keyVersion/非 12 字节 nonce 与短密文拒绝）、`PhraseVaultManagerTest`（状态机、纯密码初始化/解锁、错误密码、节流、KDF 后取消 gate、写库后取消 gate、节流重置边界、锁定竞态、状态变更）、`PhrasePasswordWiringTest`（UI 接线/掩码/无明文 Intent/资源双语/管理页竞态保护/取消锁与 ensureActive/CI schema 门禁/迁移 fixture 与真实 1.json 一致；**不再断言手写 identityHash**）。
  - 新增 `app/src/androidTest/.../PhraseDatabaseMigrationTest.kt`：从 `androidTest/assets/.../1.json` 读取真实 v1 schema（不手写 SQL/hash）构造数据库，用 v2 Room + `MIGRATION_1_2` 打开，验证旧数据/密文保留、新密码列为 NULL，并执行迁移后 `savePasswordWrap`/`clearPasswordWrap` 与空组 `initializePasswordWrap`；新增 `PhrasePasswordDaoTest.kt` 覆盖 `initializePasswordWrap`/`updatePasswordWrap`/`clearPasswordWrap` 运行时行为。**需要 Android 设备/模拟器，未运行**。
  - 本机硬约束禁止运行 Gradle/编译/单测，因此以上 Kotlin 测试、androidTest、Room 迁移、UI 交互、Keystore/Biometric 与真机流程**均未在本地执行**；仅做了 XML/JSON 解析、字符串 key 双语存在性、schema/实体/迁移/DAO 字段一致性、SPDX/空白、无密码写入 Intent/SharedPreferences/日志的静态脚本/文本检查。JVM 测试由云端 PR #44 CI 执行（run `51831290157` **通过**）；androidTest 仅由 CI 编译通过，**未在设备运行**；迁移执行、DAO 运行时行为、真机 UI/Biometric/Keystore 仍待设备验证。
- 已知限制/残余风险：
  - 4 位密码的离线暴力风险显著高于指纹/设备凭据；PBKDF2-HMAC-SHA256 非内存硬 KDF，210k 迭代只能提高成本，不能替代强密码。密码格式允许 4 位是产品可用性取舍，需在发布说明/设置说明中提示使用更长密码。
  - 纯密码组没有指纹包装；忘记密码无法恢复 DEK/条目（仓库 fail-closed，不提供绕过/重置假实现）。已有指纹包装的组必须先通过指纹/设备凭据解锁后才能在管理页设置备用密码。
  - 失败节流仅进程内存，进程重启/应用被杀后归零；节流不持久化到磁盘。
  - `EditText`/系统 IME 内部可能短暂保留 Editable/输入法缓冲；KDF 临时数组与字符数组会尽力清零，但 JVM/GC/`SecretKeySpec` 副本无法绝对保证擦除；本实现通过掩码/禁用保存/自动填充/不创建 String 中间副本来降低残留。
  - 解锁页新增密码面板与 Android 软键盘/系统 BiometricPrompt 的交互（焦点、键盘显示/隐藏、旋转、返回键）未做设备验证；当前按现有 `Theme.PhraseUnlock`/`stateAlwaysHidden` 实现。
  - Room v2 schema 通过 CI KSP 生成 artifact + git diff 门禁核对（run `51831290157` 通过）；迁移测试仅编译未在设备执行，需设备验证；迁移 fixture 的 v1 schema 来自真实 `1.json` 的 androidTest asset（wiring test 校验与仓库 schema 一致）。
  - 取消/后台已知行为：Unlock 取消/onPause 会立即 `lock(groupId)`；`initializeWithPassword` 若在写库后取消，密码包装可能已落库但不会建立会话，之后可正常用该密码解锁；Manage 保存若在写库后取消同样可能已改密但不弹成功提示。节流仅在成功密码解锁/纯密码初始化时清零，指纹解锁、改密、移除、锁定均不清零。
  - 未做 release 版本号评估/发布操作；由 Lead 按项目版本规则另行判断。
