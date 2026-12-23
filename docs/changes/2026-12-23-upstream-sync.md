# 2026-12-23 上游同步变更记录

## 问题与目标

official `fcitx5-android/fcitx5-android` master 更新到 `c190bae9f`（`Update fcitx5 submodules and prebuilt`），fork `Iksutuy/fcitx5-android-bibi-keyboard` 需要合并上游改动与最新子模块特性，同时保留 fork 的语音/AIDL、拼音 typo 纠错、构建与发布基础设施。

## 基线

- fork `origin/master`：`22c89169e`（`v0.4.2`，`VERSION=0.4.2`）。
- official `master`：`c190bae9f`，领先 fork 1 个提交，仅更新 5 个子模块指针。
- BryceWG `upstream/master`：`df8e03243`，已是 fork 祖先。
- 本地 `master` 原为浅克隆 `b6204c746`，落后 85；已 fast-forward 到 `origin/master`。
- 同步分支：`chore/sync-upstream-20261223`。

## 改动

1. 子模块 fork 分支 `fcitx5-android-0.4.2` 合并 official pin 并推送：
   - `Iksutuy/libime`：merge `7bb7094`；解决 `test/testpinyincontext.cpp` 追加测试冲突（上游 partial-score/truncation 测试在前，fork typo 测试在后，双方全部保留）→ `74e644cb3220e0b98427dd9c07b62cb2b712cbf8`。
   - `Iksutuy/fcitx5-chinese-addons`：merge `eee44d8`（自动合并，无冲突）→ `1c39abe9b059773df5acb05d3a14a60cd49e31bf`。
2. 主仓 merge `official/master`（`43de7f025`）：
   - `fcitx5` `2ad804c`、`prebuilt` `5c9a08c`、`fcitx5-lua` `89340b5` 直接采用 official；
   - `libime`、`fcitx5-chinese-addons` gitlink 指向上述 fork merge commit；
   - `plugin/jyutping/libime-jyutping` 从 `6943567` 更新到 `f501b826`：official `c190bae9` 更新 libime 到 `7bb7094` 后，旧 jyutping pin 与新的 `SegmentGraph`/LRU 接口不兼容，Ubuntu 与 Nix 构建失败；`f501b826` 含上游修复 `223beaf5a`（Fix build against libime lrucache change）。
   - `.gitmodules` 保留 Iksutuy fork URL。
3. 文档：更新 `UPSTREAM_SYNC.md`、`CHANGELOG.md` `[Unreleased]`，新增本记录。
4. 未修改 `VERSION`、未打 tag、未执行发布。

## 验证

- `git merge-base --is-ancestor official/master HEAD`：通过。
- `git merge-base --is-ancestor upstream/master HEAD`：通过。
- 子模块内 ancestry：libime `7bb7094` 是 `74e644c` 祖先；chinese-addons `eee44d8` 是 `1c39abe` 祖先。
- `git diff --shortstat official/master..HEAD`：108 files changed, +16637/-53（77 个 fork 新增文件仍存在）。
- 关键文件核对：`VERSION` 逻辑、`BaseKeyboard` 语音手势、`AsrkbSpeechClient`/`VoiceInputRouting`、发布脚本仍在。
- 本地命令结果见完成记录（Python 脚本测试、Android 单测/构建与 PR CI 结果）。

## 版本判定

当前最新发布 `v0.4.2`。本次仅为上游子模块同步（性能/字典/符号与依赖更新），无 fork 对外 API 或行为破坏；按 `release-config.json`（`versionLine=0.4`、`bumpCeiling=patch`）下一版本建议 `0.4.3`。仅评估，不修改版本文件、不发布。

## 授权与未决项

- 用户明确要求将上游合并到本分支；仓库流程要求通过同步分支 + PR，CI 通过后合并。
- BryceWG 开放 PR #3（`feature/rustclipsync-v1`，未合并）不属于 `upstream/master`，本次未合并；如需该特性需单独确认。
- 本地无完整 C++ 依赖工具链时，子模块原生构建以 PR CI 为准；如失败则停止并请用户裁决。
