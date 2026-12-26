# 默认数字页与四段微版本发布策略 验收说明（2026-12-26）

分支：`fix/digit-default-micro-version`（基于 `origin/master` v0.4.12 `bde7d3701`）
范围：仅面板内解锁键盘默认页、发布规划/版本号映射与相关文档/测试；不改 Monica/API，不改数据库 schema，不改键盘字符集、自动解锁或两轮确认逻辑。

## 一、密码界面默认数字页

- `PhraseUnlockKeyboardLayout.DEFAULT_MODE` 固定为 `PhraseUnlockKeyboardMode.Digits`。
- `PhraseUnlockKeyboard` 初始 `mode` 与 `reset()` 都使用 `PhraseUnlockKeyboardLayout.DEFAULT_MODE`；进入新的解锁页/切换分组后默认显示数字页（0–9 第一行）。
- 字母页（Shift 切换大小写）与符号页仍通过切页键进入；94 个可打印非空白 ASCII 覆盖、退格/取消/确认、自动解锁、两轮确认与密码字符集均未改动。
- 测试：`PhraseUnlockKeyboardLayoutTest` 新增 `default page is digits`；`PhraseInlineUnlockWiringTest` 增加静态断言（初始页/reset 使用 `DEFAULT_MODE`、布局默认值为 `Digits`、解锁状态变化调用 `keyboard.reset()`）。
- 文档：`docs/research/2026-12-26-inpanel-unlock-settings-acceptance.md` 与中英文 README 的常用语验证状态已说明默认数字页。

## 二、微版本号策略

### 版本格式与 bump 规则

- `VERSION`、标签与发布说明路径同时支持 `X.Y.Z` 与四段 `X.Y.Z.M`（`micro` 缺省为 0，输出时省略零 micro）。
- `scripts/auto_release.py`：
  - `fix:` / `perf:` → micro：`0.4.12` → `0.4.12.1`，`0.4.12.1` → `0.4.12.2`；
  - `feat:` → patch 并去除 micro：`0.4.12.1` → `0.4.13`；
  - breaking（`!` 或 `BREAKING CHANGE:`）→ major；major 为 0 时按 0.x 规则升 minor，并受 `bumpCeiling` 限制；
  - `docs`/`chore`/`ci`/`test`/`refactor`/`build` 单独不触发发布；
  - 保留 `release-config.json` 的 `versionLine: "0.4"` 与 `bumpCeiling: "patch"` 语义：`feat` 与 breaking 被 cap 到 patch（留在 `0.4.x`），`fix` 为 micro；`bumpCeiling` 新增支持 `micro`，未配置 ceiling 且存在 `versionLine` 时默认仍为 patch。
- 旧 3 段版本/标签/历史兼容：`parse_semver` 返回 4 元组（3 段 micro=0），`latest_release_tag`、`nearest_tag`、`version_commit_baseline`、`plan`、`verify_manual_release`、`apply_plan` 均支持 4 段；`v0.4.12.1` 这类同线微版本不视为版本线边界。
- 发布产物路径与工作流：`VERSION`、`CHANGELOG.md`、`docs/releases/vX.Y.Z.md` / `docs/releases/vX.Y.Z.M.md`、tag `vX.Y.Z` / `vX.Y.Z.M`、APK 文件名、`auto-release.yml` 的 tag/notes/commit 路径与手动 `release_version` 输入均按版本输出拼接，兼容 4 段；`fdroid.yml` 的 versionCode fallback 同步改为新公式并支持 micro 段。

### Android versionCode 映射

基础值：`major * 10_000_000 + minor * 100_000 + patch * 100 + micro`；最终值：`base * 10 + abi_id`（ABI 1–4，未知为 0）。`build-logic/convention/src/main/kotlin/Versions.kt` 的 `versionCode`/`calculateVersionCode` 与 Python `version_code` 保持一致。

| 版本 | 基础 versionCode | arm64-v8a 最终值 | 旧公式基础值（对比） |
| --- | ---: | ---: | ---: |
| `0.4.12` | 401,200 | 4,012,002 | 103,012 |
| `0.4.12.1` | 401,201 | 4,012,012 | — |
| `0.4.12.2` | 401,202 | 4,012,022 | — |
| `0.4.13` | 401,300 | 4,013,002 | 103,013 |
| `0.5.0` | 500,000 | 5,000,002 | 104,000 |
| `0.10.0` | 1,000,000 | 10,000,002 | 109,000 |
| `1.0.0` | 10,000,000 | 100,000,002 | 1,000,000 |

- 单调性：上述顺序严格递增；新公式对所有已发布 3 段版本都大于旧公式（例如 0.4.12 基础码 103,012 / arm64 1,030,122 → 401,200 / 4,012,002）。
- 分段上限：minor 00–99、patch 000–999、micro 00–99，基础码上限 `Int.MAX_VALUE / 10 = 214,748,364`，保证 `* 10 + abi_id` 不溢出 32 位有符号整数；越界时 Python 抛 `ValueError`、Kotlin 抛 `IllegalArgumentException`，避免静默碰撞。
- 回归测试：`scripts/test_auto_release.py` 覆盖 3/4 段解析、bump、版本线/ceiling、真实 git 仓库的 `0.4.12 → 0.4.12.1`、`0.4.12.1 → 0.4.12.2`、`0.4.12.1 → 0.4.13`、手动重发 4 段版本、版本路径与 F-Droid fallback；`build-logic/.../VersionsTest.kt` 更新 3 段值并新增 4 段区分、旧码比较、越界保护。

### 本 PR 发布预期

- 最终提交信息为 `fix(phrase): ...` 且带独立 `ZH:` 段落；合并后 auto-release 在 v0.4.12 之后看到 `fix` 提交，`bumpCeiling: patch` 下取 micro，应生成 `v0.4.12.1`（`docs/releases/v0.4.12.1.md`）。
- 本 PR 未手工修改 `VERSION`（仍为 `0.4.12`）、未创建 tag、未执行发布、未 push。

## 三、验证与未验证项

已运行（本地）：

- `python3 scripts/test_auto_release.py`：68 tests，OK。
- `python3 -m py_compile scripts/auto_release.py scripts/test_auto_release.py`：通过。

未运行/待云端或真机验证：

- 本地禁止 Gradle/编译：未运行 `./gradlew -p build-logic :convention:test`（`VersionsTest`）与 `./gradlew :app:testDebugUnitTest`（`PhraseUnlockKeyboardLayoutTest`、`PhraseInlineUnlockWiringTest` 等）；需云端 CI 验证编译与 Kotlin 测试。
- 真机未验证：IME 面板内安全键盘默认数字页的实际显示/触控、字母/符号切页、自适应高度、横屏/分屏与自动解锁/两轮确认端到端。
- 未实际触发 auto-release/F-Droid workflow；仅通过单测验证规划与路径拼接，实际 tag/Release 需合并后由 CI 执行。
