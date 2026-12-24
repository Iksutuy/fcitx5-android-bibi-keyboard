# Fcitx5 Pinyin 0.4.x 固定输入集与基线

- 初始日期：2026-12-23；最近更新：2026-12-24（M0.1 基线冻结）
- 初始分支：`feature/pinyin-0.4.2-typo-frequency`；当前分支：`feat/pinyin-0.4.4-m0-m1`
- 基线起点：`8f2ae2dde`（`origin/master` 的 0.4.3 + 官方上游同步）；M0-M1 实测代码：`3a55b6c6a`（libime `74e644c`、fcitx5-chinese-addons `0c8374a`）
- 历史 v0.4.1 基线：`0610fa4b476d65d066d93d37f16b3d7b962a43e8`
- 目标：0.4.x（Android；无联网；不引入本地神经模型）
- 本轮范围：M0.1 冻结时仅改评测资料与默认 fuzzy flags；后续 M0.2 CI、M1.1 预设、M1.2 `?` 标记已在本分支实现并提交（见 README 0.4.4 与 `docs/research/2026-12-24-pinyin-fuzzy-presets.md`）。

## 1. 结论摘要

- 固定输入集已落盘：`docs/research/2026-12-23-pinyin-fixed-input-set.json`（sha256 `4860d440…`），dev 集 **66 条 / 9 类**，另有 held-out 预留政策（不放入本文件）。
- 评测入口已落盘：`scripts/pinyin_benchmark.py`（仅标准库；内嵌 C++ 宿主 harness 源码，可选构建；可只消费 JSONL 结果）；默认 fuzzy flags 已与上游同步后的 Android 默认一致（`PartialFinal` 关闭）。
- 单元测试：`scripts/test_pinyin_benchmark.py`，**84 个测试通过**（命令见 §6）；另有 `scripts/test_check_pinyin_baseline.py`、`scripts/test_check_pinyin_context_scenario.py` 等门禁/矩阵测试。
- 当前 HEAD 基线**已实际刷新并运行（M3.1）**：新增 history/context/learn/carry/user-dict harness 能力后重建宿主 C++ harness，仍加载 sc.dict + chaizi.dict + extb.dict + qingjian.dict（sha256 `21d33ad0…`，4,939,613 bytes）+ zh_CN.lm；两次默认运行与 0.2/0.3/0.4 权重扫描指标一致：**Top-1 55/66、Top-5 58/66、MRR 0.8535、护栏 7/7**。详见 §5、`docs/research/2026-12-24-pinyin-baseline.json` 与 `docs/research/2026-12-24-pinyin-m3.1-context.md`。
- v0.4.1 历史基线见 §4；其数字来自旧 corpus 修订版（8 类、`hello` 当时仍计入护栏），与当前 JSON 不可直接按类别/护栏对比。

## 2. 固定输入集

文件：`docs/research/2026-12-23-pinyin-fixed-input-set.json`（`schema_version: 1`，`split: dev`）。

### 2.1 分类与规模

| 类别 | 数量 | 说明 |
|---|---:|---|
| `exact` | 13 | 精确词/合法完整拼音，含长输入、专名、领域词与多组最小对照 |
| `repeat_delete` | 9 | 多敲/重复字母；包含计划示例 `aishangnni`、`woainni`、`shangnni` |
| `omission` | 4 | 漏敲；`zhonguo`、`beijin`、`jintia`、`shng` |
| `transposition` | 5 | 相邻换位；`woxiagnqu`、`mingtain`、`mignti`、`womne`、`nihoa` |
| `neighbor_key` | 4 | QWERTY 邻键；`womem`、`woaimi`、`zhonggup`、`mingtiam` |
| `fuzzy` | 10 | 模糊音；覆盖 EN_ENG、IN_ING、Z_ZH、F_H、S_SH、C_CH、AN_ANG、L_N、V_U、VE_UE |
| `negative` | 8 | 反例/歧义：`jinni`、`fannao`、`nhao`、`womend`、`hello`、`shabi`、`xian`、`xi'an`；其中 `hello` 为 informational（`must_not_miscorrect=false`），其余 7 条为护栏 |
| `long_tail` | 12 | 生僻词与青简独有短语（`sc.dict` 未收录），标注 `rare-word` / `qingjian-only-phrase` |
| `substitution` | 1 | 元音替换；`nihooma`（`o→a` 路径，实际差异是元音替换而非多删 `o`） |

### 2.2 每条字段

- `id`：稳定唯一 ID（类别前缀）。
- `input`：仅小写 ASCII 字母与单引号分音（`xi'an`）。
- `category`：上述 9 类之一。
- `expected`：可接受的目标候选列表；评分取候选列表中首个命中项的 1-based 排名。
- `must_not_miscorrect`：true 表示反例/歧义护栏，当前共 7 条；Top-1 必须命中 `expected`（`expect_passthrough` 时允许保持原输入），且 Top-5 不得出现 `forbidden`。
- `expect_passthrough`：英文等严格透传场景；当前 JSON 中无用例将其设为 true。`hello` 已改为 informational，保留 `expected=["hello"]` 与 `strict-passthrough` 标签作为参考，但 `must_not_miscorrect=false`、`expect_passthrough=false`。
- `forbidden`：明确的误纠词（例如 `jinni` 的 `吉妮`/`吉尼`、`nhao` 的 `好`）。
- `required_fuzzy_flags`：模糊音用例依赖的 libime flag（仅 `fuzzy` 类）。
- `tags`、`notes`：用途、来源/计划示例、已知基线行为与上下文提醒。

### 2.3 选择原则

- 以计划中的样例为骨架，并为同一目标词补充最小对照（如 `aishangni`/`aishangnni`、`shangni`/`shangnni`、`womende`/`womend`）。
- 目标词均在青简或内置 `sc.dict` 中有依据，或由可验证的词典分段组成（如 `上你`）；不凭空编造候选。
- 反例护栏覆盖：合法跨音节双字母（`jinni`/`fannao`）、合法简拼（`nhao`/`womend`）、原样优先（`shabi`）、分段边界（`xian`/`xi'an`）。英文 `hello` 保留为 informational 观察项，不再计入护栏。
- 英文透传（`PinyinEngineConfig.EnglishPassthrough`，默认 false）是 opt-in 的 addon 行为，由 addon `testpinyin` 的 `testEnglishPassthrough` 覆盖；host harness 与固定集基线不开启该开关，`hello` 仍保持 informational。
- 长尾词区分“生僻词”（如 `饕餮`、`魑魅魍魉`）与“青简独有短语”（如 `坚持住`、`高速通信`、`干什么去`），用于观察词频权重对低频排序的影响。
- 预期目标来自语言/词典事实与明确护栏策略，不依据某一次运行结果倒推；基线未命中的条目如实保留并记录。

### 2.4 held-out 预留

`meta.held_out` 已定义：

- `status: reserved`，**不包含在本 JSON 中**；
- 使用与 `cases[]` 完全相同的 schema，顶层 `split` 设为 `heldout`；
- 建议至少 20 条，类别比例与 dev 接近，覆盖未见过的重复字母、漏敲、换位、邻键、模糊音、反例与长尾词；
- 存放于仓库外的私有文件或发布前单独收集；**不得用于调参/阈值选择**，只用于 0.4.x 验收；
- 通过同一命令改 `--corpus/--results` 运行，建议与 dev 分开报告。

## 3. 评测入口

### 3.1 入口与契约

`scripts/pinyin_benchmark.py` 提供：

- `validate`：校验收据 JSON schema 与唯一性。
- `report`：读取已保存的 JSONL 候选结果，输出 Top-1/Top-5/MRR/MRR@5、分类明细、误纠报告、延迟统计与 Top-1 misses。
- `run`：调用宿主 harness（stdin 输入、stdout JSONL），校验每个输入都有结果，然后评分。
- `scenario`：按 `input` 或 `input<TAB>selectText` 行运行 harness，用于记忆/上下文 A/B；支持 `--history-weight/--context/--learn/--carry-context/--user-dict`（默认关闭，见 `docs/research/2026-12-24-pinyin-m3.1-context.md`）。
- `build-harness`：将内嵌的 C++ harness 写入构建目录并编译（不写仓库）。
- `bootstrap`：从当前子模块工作树构建 Fcitx5Utils + libime 到 `/tmp`，再编译 harness。**注意：它构建的是当前子模块工作树，不是历史提交快照。**

结果 JSONL 契约（每行一个对象，候选按最优在前）：

```json
{"input": "aishangnni", "candidates": ["爱上你你", "爱上您", "..."],
 "last_key_ms": 1.23, "candidates_ms": 0.45,
 "final_response_ms": 1.68, "total_ms": 4.56}
```

计时字段可省略；缺少计时时报告明确显示 `Latency: not available in results`，不会伪造。

### 3.2 宿主 harness 配置（对齐 Android 默认）

harness 源码内嵌于脚本，加载顺序与 Fcitx5 Pinyin 一致：

- 字典层：`PinyinDictionary::SystemDict` 加载 `sc.dict`，随后 add/set `chaizi.dict`、`extb.dict`、`qingjian.dict`（对应 `loadBuiltInDict()` + `loadExtraDict()`）。
- 语言模型：`UserLanguageModel(zh_CN.lm)`；默认无 `user.dict`、无历史、无上下文词。可选实验 flag：`--history-weight W`（默认 0.2，校验 `0<W<=1`）、`--context WORD`（每行 `setContextWords`）、`--learn`（选中后 `learn()` 而非 `learnMemory()`）、`--carry-context`（跨行保留 `selectedWordsWithPinyin()`）、`--user-dict PATH`（加载 `PinyinDictionary::UserDict`）。固定集默认运行全部保持关闭。
- `PinyinIME`：`setNBest(2)`、`setWordCandidateLimit(15)`、`setPartialLongWordLimit(4)`、`setScoreFilter(1.0F)`。
- `PinyinCorrectionProfile(Qwerty)` + `Correction` flag（Android/iOS 默认）。
- fuzzy flags：`VE_UE`、`CommonTypo`、`AdvancedTypo`、`Letter`、`Inner`、`InnerShort`（`fcitx5-chinese-addons` 的 Android 默认 `FuzzyConfig`，`commonTypo` 同时开启 `CommonTypo` 与 `AdvancedTypo`）。上游同步后 `PartialFinal` 默认已为 false，harness 默认不再启用；`--fuzzy none` 会关闭上述默认 flags（`TypoCorrection` 仍由 `--typo` 独立控制）。
- 编辑级纠错：`TypoCorrection` 默认开启（对应 Fcitx `FuzzyConfig.typoCorrection` 默认 true，独立于其他 fuzzy 项）。`run --typo off` 仅关闭该 flag，保持其余默认配置用于 A/B；`run --typo default` 为默认。
- 每个输入新建 `PinyinContext`，`setMaxSentenceLength(35)`；逐字符 `type`，最后取 `candidatesToCursor()`（去重，最多 15 个）。场景行可选 `input<TAB>selectText`；启用 `--carry-context` 时下一行会用上一行成功选择的词/拼音作为上下文。

延迟定义：

- `last_key_ms`：最后一个键的 `type` 耗时（作为“首候选可用”的近似；libime 公共 API 不单独暴露首候选计时）。
- `candidates_ms`：完整 `candidatesToCursor()` 列表物化耗时。
- `final_response_ms`：`last_key_ms + candidates_ms`（末键到完整候选列表）。
- `total_ms`：该输入从新建 context 到候选列表的全部耗时（含新建 context 与所有按键）。
- 聚合使用 p50（中位数）、p95（nearest-rank）、mean、max；只统计结果中实际出现的字段。

### 3.3 构建与运行

宿主环境（本次验证于 Debian 13 trixie，x86_64，Intel i5-8600T 6 核，g++ 14.2.0，CMake 3.31.6，Ninja）：

- 需要 `cmake`、`g++`、`ninja`（可选）、ECM（`extra-cmake-modules`）、`libboost-iostreams-dev`、`libzstd-dev`，以及 fcitx5-utils 的基础依赖（如 `libintl`、`pthread`）。
- 本次为宿主构建补装了 `libboost-iostreams-dev libzstd-dev libboost-dev`（仅开发机；应用运行时仍无联网）。

构建 v0.4.1 基线所用子模块提交（**干净快照**）：

- fcitx5：`1e00551899f9d0fa5418d899f468b6e421401adf`（5.1.23~2）
- libime：`ecd23795ff7ea63a55a1b88fc4767946b999e102`（1.1.17~1；CMake project VERSION 1.1.16）
- libime 嵌套 kenlm：`4cb443e60b7bf2c0ddf3c745378f76cb59e254e5`

> **TypoCorrection 之后的构建说明**：当前脚本内嵌 harness 默认引用 `PinyinFuzzyFlag::TypoCorrection`。旧 clean libime 提交 `ecd23795` 没有这个枚举，因此用当前脚本对旧快照运行 `build-harness`/`bootstrap` 会**按预期编译失败**；v0.4.1 基线直接使用下方记录的旧 harness 二进制/旧结果即可，不要用当前脚本重建旧快照。下面这段干净快照命令是加入 `TypoCorrection` 之前的历史验证记录，保留用于说明基线来源。

当前工作树有并发 native 改动时，可这样生成干净快照并构建基线 harness（仓库根目录执行；`bootstrap` 的 `--repo-root` 指向快照目录；**仅历史记录，当前脚本不再能编译旧 `ecd23795` 快照**）：

```bash
mkdir -p /tmp/qingjian-clean-repo/lib/fcitx5/src/main/cpp/fcitx5 \
         /tmp/qingjian-clean-repo/lib/libime/src/main/cpp/libime \
         /tmp/qingjian-clean-repo/lib/libime/src/main/cpp/libime/src/libime/core/kenlm
git -C lib/fcitx5/src/main/cpp/fcitx5 archive 1e00551899f9d0fa5418d899f468b6e421401adf | tar -x -C /tmp/qingjian-clean-repo/lib/fcitx5/src/main/cpp/fcitx5
git -C lib/libime/src/main/cpp/libime archive ecd23795ff7ea63a55a1b88fc4767946b999e102 | tar -x -C /tmp/qingjian-clean-repo/lib/libime/src/main/cpp/libime
git -C lib/libime/src/main/cpp/libime/src/libime/core/kenlm archive 4cb443e60b7bf2c0ddf3c745378f76cb59e254e5 | tar -x -C /tmp/qingjian-clean-repo/lib/libime/src/main/cpp/libime/src/libime/core/kenlm
python3 scripts/pinyin_benchmark.py bootstrap --repo-root /tmp/qingjian-clean-repo --work-dir /tmp/qingjian-pinyin-bench-clean
```

常规构建与运行（仓库根目录执行；本次基线的 libime/Fcitx5Utils 前缀为 `/tmp/qingjian-bench/libime-prefix` 与 `/tmp/qingjian-bench/fcitx5-prefix`，harness 为 `/tmp/qingjian-bench/harness-script-build/pinyin_harness`）：

```bash
# 1) 构建宿主依赖与 harness（当前子模块工作树）
python3 scripts/pinyin_benchmark.py bootstrap --work-dir /tmp/qingjian-pinyin-bench

# 2) 运行固定集并保存原始 JSONL/JSON 报告
python3 scripts/pinyin_benchmark.py run \
  --corpus docs/research/2026-12-23-pinyin-fixed-input-set.json \
  --harness /tmp/qingjian-pinyin-bench/harness-build/pinyin_harness \
  --dict app/src/main/assets/usr/share/libime/sc.dict \
  --extra app/src/main/assets/usr/share/fcitx5/pinyin/chaizi.dict \
  --extra app/src/main/assets/usr/share/libime/extb.dict \
  --extra app/src/main/assets/usr/share/fcitx5/pinyin/dictionaries/qingjian.dict \
  --lm app/src/main/assets/usr/share/libime/zh_CN.lm \
  --results-out /tmp/qingjian-pinyin-bench/results.jsonl \
  --json-out /tmp/qingjian-pinyin-bench/report.json

# 3) 仅重算已保存结果（不需要 C++ 构建）
python3 scripts/pinyin_benchmark.py report \
  --corpus docs/research/2026-12-23-pinyin-fixed-input-set.json \
  --results /tmp/qingjian-pinyin-bench/results.jsonl
```

说明：

- `bootstrap` 默认构建的是**当前子模块工作树**；如果本地正在开发 native 改动，编译失败可能来自未完成的工作树，而不是评测脚本。基线复现应使用上面的干净提交快照（并包含 libime 的嵌套子模块 `src/libime/core/kenlm`，`git archive` 不会自动带上它）。
- 历史 v0.4.1 基线实际构建前缀位于 `/tmp/qingjian-bench/libime-prefix`、`/tmp/qingjian-bench/fcitx5-prefix`，harness 位于 `/tmp/qingjian-bench/harness-script-build/pinyin_harness`（该构建早于并发的 libime native 改动）。
- **当前 M3.1 基线（2026-12-24）**：复用 M2 的 native 前缀 `/tmp/qingjian-m2/native` 与 `/tmp/fcitx5-install`，用当前脚本 `build-harness` 重新编译 harness（产物 `/tmp/qingjian-m3/harness-build/pinyin_harness`，binary sha256 `77a33b66…`，source sha256 `4b92b0d3…`）；构建命令、binary/source sha、两次默认运行、0.2/0.3/0.4 权重扫描与延迟见 §5 和 `docs/research/2026-12-24-pinyin-baseline.json`。历史 M0-M1 构建记录保留在 git 历史与旧版 §5 中。
- **干净快照上的 `bootstrap` 已验证（加入 TypoCorrection 之前）**：以 `/tmp/qingjian-clean-repo`（fcitx5 `1e00551`、libime `ecd23795`、嵌套 kenlm `4cb443e` 的 archive 快照）运行 `bootstrap --repo-root /tmp/qingjian-clean-repo --work-dir /tmp/qingjian-pinyin-bench-clean` 成功，产物在 `/tmp/qingjian-pinyin-bench-clean/`。用该 harness 与原始 `qingjian.dict` 重跑固定集，66 条候选 Top-5 与基线逐条一致，指标完全一致（Top-1 42/66、Top-5 49/66、MRR 0.6811）。当前脚本默认引用 `TypoCorrection`，对这些旧快照会按预期编译失败；旧 harness 产物仍可用于复现基线。
- **v0.4.1 历史基线必须使用 `HEAD` 原始 `qingjian.dict`**：当时工作树中的 `app/src/main/assets/.../qingjian.dict` 曾被另一任务临时替换为带权重版本（5,633,925 bytes）。v0.4.1 基线命令应把 `--extra` 指向 `/tmp/qingjian-bench/qingjian-v0.4.1.dict`（从 `git show HEAD:app/src/main/assets/usr/share/fcitx5/pinyin/dictionaries/qingjian.dict` 提取，sha256 `21d33ad09cfe156965c482b70d82578fe2e383f3583c52ffd88061844d31f712`）。当前工作树已恢复该原始文件（4,939,613 bytes）。
- `--extra` 的顺序即字典层顺序：chaizi → extb → qingjian。若只测青简权重，不要省略 sc.dict，否则与 Android 候选环境不一致。
- 可选参数：`--fuzzy none|default`、`--correction none|qwerty`、`--typo default|off`、`--nbest`、`--word-limit`、`--long-word-limit`、`--max-candidates`、`--harness-arg`；实验不同配置时建议使用不同报告文件名并在文档/记忆中记录。`--fuzzy default` 对应当前 Android `FuzzyConfig`（不含 `PartialFinal`），`--fuzzy none` 关闭默认 fuzzy flags；`--typo` 独立控制 `TypoCorrection`。

## 4. v0.4.1 历史基线（实际运行）

> **历史记录**：本节数字在旧 corpus 修订版（sha256 `d5f64169…`，8 类，`repeat_delete` 10 条、无 `substitution`，`hello` 当时仍为 `must_not_miscorrect=true`）上运行。当前 JSON（sha256 `4860d440…`）已拆出 `substitution`、`repeat_delete` 为 9 条并将 `hello` 改为 informational；因此本节分类/护栏数字与当前 JSON 不同，仅作历史对照。

### 4.1 环境与复现标识

- 运行日期：2026-12-23（UTC）
- 代码基线：`0610fa4b476d65d066d93d37f16b3d7b962a43e8`（v0.4.1）；分支 `feature/pinyin-0.4.2-typo-frequency`
- libime：`ecd23795ff7ea63a55a1b88fc4767946b999e102`（干净源码构建，Release `-O2`）
- corpus SHA256：`d5f64169589b815a21cadb7ef12c3a5e9fa290edd896a46f346f7a2e0dae6c56`
- 基线 JSONL SHA256：`1d0b36e6a1fb9360c5c83bc04f265d389cc99337351a7a46c933709a819e234d`（保存在 `/tmp/qingjian-bench/baseline-v0.4.1-original.jsonl`）
- 配置：Android 默认 fuzzy + QWERTY correction；`nbest=2`、`wordLimit=15`、`longWordLimit=4`、`scoreFilter=1`、`maxSentenceLength=35`；无 user dict/history/上下文。
- 数据：仓库 `app/src/main/assets` 下 v0.4.1 的 `sc.dict`、`chaizi.dict`、`extb.dict`、`zh_CN.lm`；`qingjian.dict` 使用从 `HEAD` 提取的原始文件（sha256 `21d33ad09cfe156965c482b70d82578fe2e383f3583c52ffd88061844d31f712`，4,939,613 bytes）保存为 `/tmp/qingjian-bench/qingjian-v0.4.1.dict`。当时工作树 `qingjian.dict` 曾被并发任务临时替换为带权重版本（5,633,925 bytes），**不是本基线输入**；当前工作树已恢复原始文件。
- **基线 harness 版本**：本节数字由加入 `TypoCorrection` 之前的旧 harness（`/tmp/qingjian-bench/harness-script-build/pinyin_harness`）生成；当前脚本的默认 harness 已开启 `TypoCorrection`，不应用于重建本 v0.4.1 基线（旧 clean libime 缺枚举，编译会失败，属预期）。

### 4.2 总体指标

| 范围 | 用例数 | Top-1 | Top-5 | MRR | MRR@5 |
|---|---:|---:|---:|---:|---:|
| 全部 | 66 | 63.6% (42/66) | 74.2% (49/66) | 0.6811 | 0.6773 |
| 非护栏（`must_not_miscorrect=false`） | 58 | 60.3% (35/58) | 72.4% (42/58) | 0.6543 | 0.6500 |
| 护栏（`must_not_miscorrect=true`） | 8 | 87.5% (7/8) | 87.5% (7/8) | 0.8750 | 0.8750 |

### 4.3 分类明细

| 类别 | n | Top-1 | Top-5 | MRR | MRR@5 |
|---|---:|---:|---:|---:|---:|
| exact | 13 | 100.0% | 100.0% | 1.0000 | 1.0000 |
| repeat_delete | 10 | 0.0% | 50.0% | 0.2117 | 0.1867 |
| omission | 4 | 25.0% | 25.0% | 0.2500 | 0.2500 |
| transposition | 5 | 100.0% | 100.0% | 1.0000 | 1.0000 |
| neighbor_key | 4 | 100.0% | 100.0% | 1.0000 | 1.0000 |
| fuzzy | 10 | 20.0% | 30.0% | 0.2333 | 0.2333 |
| negative | 8 | 87.5% | 87.5% | 0.8750 | 0.8750 |
| long_tail | 12 | 83.3% | 91.7% | 0.8750 | 0.8750 |

### 4.4 关键观察（基线与预期差距）

- **重复/多敲字母是本轮最大缺口**：`repeat_delete` Top-1 为 0/10。实测：
  - `aishangnni` → Top-1 `爱上你你`，`爱上你` 第 6（Top-5 外）；
  - `woainni` → Top-1 `我爱你你`，`我爱你` 第 5；
  - `nihooma` → Top-1 `霓虹沤麻`，`你好吗` 未进 Top-5；
  - `nihaoo` → `你好哦`（`你好` 第 2）；`zhongguoo` → `中国区`（`中国` 第 3）；`jintiann` → `今天你`（`今天` 第 3）；
  - `zaijiaan` → `在甲胺`、`mingtiian` → `名推案`，目标词均未进 Top-5；
  - `shangnni` → `上您`，`上你` 第 12；`aishangnnni` → `爱上你你你`，`爱上你` 第 2。
- **漏敲**只有 `zhonguo`→`中国` 命中；`beijin`→`北进`、`jintia`→`近提案`、`shng`→`是能够` 均未命中，且目标词均不在 Top-5。
- **换位与邻键**当前由 libime 现有 typo/QWERTY 能力覆盖：5/5 与 4/4 Top-1。后续改造不得回退这两类。
- **模糊音**默认开启的 `jveding`（VE_UE）与 `dinwei`（CommonTypo 已含 `din→ding`）通过；其余 8 个依赖可选 flag 的用例 Top-1 均失败：`lenjing`→`了南京`、`zuangtai`→`钻杆太`、`kaiha`→`开虾`、`sijie`→`四家`、`cangcheng`→`苍城`、`banman`→`半满`、`lengli`→`冷厉`、`luse`→`卢瑟`。其中 `luse` 的目标「绿色」第 3，因此 fuzzy Top-5 为 3/10。
- **长尾**：`taotie`→`饕餮`、`chimeiwangliang`→`魑魅魍魉`、`qianquan`→`缱绻`、`xiehou`→`邂逅`、`yini`→`旖旎` 与全部青简独有短语（除 `ganzhemequ`）Top-1 命中；`pianxian`→`骗线`，目标 `翩跹/蹁跹` 第 2/3；`ganzhemequ`→`敢这么去`，`干什么去` 未进 Top-5。
- **反例/歧义**：7/8 通过——`jinni`→`金妮`（`吉妮/吉尼` 未进 Top-5）、`fannao`→`烦恼`、`nhao`→`你好`（未出现 `好`）、`womend`→`我们的`、`shabi`→`傻逼`、`xian`→`见`、`xi'an`→`西安`。唯一失败是 `hello`→`何鲁丽`：按本固定集的严格英文透传策略记为误纠/已知失败；没有 forbidden 命中。

### 4.5 延迟（宿主，3 次运行）

| 指标 | p50 (ms) 范围 | p95 (ms) 范围 | mean (run1) | max (run1) |
|---|---:|---:|---:|---:|
| final-key decode（首候选近似） | 3.123–6.211 | 5.938–12.760 | 6.939 | 16.588 |
| candidate-list materialization | 0.004–0.004 | 0.004–0.006 | 0.004 | 0.012 |
| final response（key + list） | 3.127–6.215 | 5.942–12.772 | 6.944 | 16.596 |
| full typing（all keys + list） | 21.215–44.352 | 44.407–94.848 | 51.064 | 186.393 |

三次重复运行：Top-1/Top-5/MRR 指标完全一致（42/66、49/66、0.6811、0.6773）；仅 `womend` 的等分低排名候选在第 2 次运行中顺序互换，不影响排名与指标。延迟波动较大（同机并发构建/负载导致 run3 明显更快），只能作为宿主参考，不能当作 Android 真机延迟。

## 5. 当前基线（2026-12-24，M3.1 刷新）

机器可读记录：`docs/research/2026-12-24-pinyin-baseline.json`。

- 代码：分支 `feat/pinyin-0.4.6-m3` @ `8fa0bf468`（基于 `origin/master` v0.4.5）；libime worktree/gitlink `2303028…`，fcitx5-chinese-addons worktree/gitlink `60089d8…`，嵌套 kenlm `4cb443e…`；harness 实际使用 fcitx5 worktree `1e005518…`（父仓 gitlink 为 `2ad804c…`，差异记录在基线 JSON）。
- 固定集：`docs/research/2026-12-23-pinyin-fixed-input-set.json`，sha256 `4860d440492d108fe0c77b1dd17ae34ffe12b3e46e3f7b9e007cbff218f4b4eb`，66 条 / 9 类。
- 资产：`sc.dict` `38b9ca9a…`、`chaizi.dict` `c4b77dc5…`、`extb.dict` `4bb85351…`、`qingjian.dict` `21d33ad0…`（4,939,613 bytes）、`zh_CN.lm` `3588b394…`。
- harness 重建：`build-harness --libime-prefix /tmp/qingjian-m2/native --fcitx-prefix /tmp/fcitx5-install --build-dir /tmp/qingjian-m3/harness-build`（复用 M2 native 前缀，未重跑 bootstrap）；内嵌/构建 source sha256 一致（`4b92b0d3…`），binary sha256 `77a33b66…`。默认 fuzzy flags 未变（typo flags 日志仍为 `7135233`）。
- 运行命令（两次默认运行 + 0.2/0.3/0.4 权重扫描，均 exit 0；结果在 `/tmp/qingjian-m3/bench/`，未提交）；完整命令见 `docs/research/2026-12-24-pinyin-m3.1-context.md` §2，sha256 记录在基线 JSON。
- 结果（两次默认运行与 0.2/0.3/0.4 扫描指标一致）：
  - 全部：**Top-1 55/66（83.3%）、Top-5 58/66（87.9%）、MRR 0.8535、MRR@5 0.8535**；
  - 非护栏：59 例，Top-1 48/59（81.4%）、Top-5 51/59（86.4%）、MRR 0.8362；
  - 护栏（7 条 `must_not_miscorrect=true`）：**7/7**，违规 0，`violations=[]`。
- 分类（Top-1 / Top-5）：`exact` 13/13、`repeat_delete` 9/9、`substitution` 1/1、`omission` 3/4、`transposition` 5/5、`neighbor_key` 4/4、`fuzzy` 3/10（Top-5 5/10）、`negative` 7/8（含 informational 的 `hello`）、`long_tail` 10/12（Top-5 11/12）。
- 历史权重扫描（`--history-weight 0.2/0.3/0.4`）：Top-1/Top-5/MRR/护栏完全一致；仅低排名顺序变化（如 `nihooma` 第 2/3 名，`jintian`/`jintiann` 第 8 名之后，`beijin`、`dinwei`、`sijie`、`lengli`、`womend`、`zhongdengqiangdu` 等），详见 `history_weight_sweep` 与 M3.1 文档。
- 延迟（宿主，M3.1 两次默认运行，ms）：final-key decode p50 9.602–11.543 / p95 16.852–17.946；candidate-list p50 0.005 / p95 0.008；final response p50 9.607–11.549 / p95 16.859–17.951；full typing p50 54.874–66.528 / p95 136.155–147.625。完整分位数见基线 JSON；宿主延迟受并发负载影响，仅作对比参考。
- 两次默认运行的候选列表仅在低排名同分候选顺序上不同（`sijie` 第 9 名之后、`womend` 第 4/5 名及之后）；Top-1/Top-5/MRR 与护栏一致。
- 已知限制：`beijin` 是合法拼音，当前 Top-1「北进」而非「北京」，`must_not_miscorrect=false`；`hello` 为 informational（`must_not_miscorrect=false`），当前 Top-1「何鲁丽」，即使关闭 fuzzy 仍会按 `he+l+lo` 解析；`fuzzy` 10 例仅 3 例 Top-1 命中，其余依赖默认未开启的 fuzzy flag 或编辑能力不足。详见 §7 与基线 JSON 的 `known_limitations`。

## 6. 自测

```bash
python3 scripts/test_pinyin_benchmark.py -v
```

本次结果：`Ran 84 tests ... OK`。测试覆盖：

- 固定集 schema/字段/类别/最小规模/计划必需输入/held-out 政策/最小对照；当前固定集显式校验为 66 条 / 9 类，`hello` 为 informational，`beijin` 为 known-limitation；
- schema 负例（重复 id/input、未知类别、空 expected、forbidden 与 expected 重叠、非法 input、未知 fuzzy flag、非 fuzzy 类携带 flag、held-out 缺失等）；
- JSONL 解析（空行/注释、非法 JSON、字段类型、重复输入、计时字段、空结果）；
- Top-1/Top-5/MRR/MRR@5、护栏误纠、forbidden 仅检查 Top-5、passthrough 空候选、缺失结果、候选去重、延迟统计与不可用时为 null；
- 人类可读报告与 JSON 输出；
- CLI `validate/report/run/scenario`（含 fake harness、缺失输入、非可执行 harness、`--results-out`/`--json-out`）；`run --typo default|off`、`run --fuzzy default|none` 透传与非法值拒绝；M3.1 上下文 flag 解析/旧 Namespace 兼容/场景 timing 保留；
- 内嵌 harness 源码关键配置契约（默认 fuzzy flags 不含 `PartialFinal`、`PinyinFuzzyFlag::TypoCorrection` 与 `--typo`、`--fuzzy` 帮助说明、M3.1 的 `--history-weight/--context/--learn/--carry-context/--user-dict`）与 `build-harness` 命令拼接；
- 基线文件 `docs/research/2026-12-24-pinyin-baseline.json` 的 corpus sha/分类数、git/submodule sha、harness 重建信息、指标/护栏/两次运行/延迟与 known limitation 记录一致性；
- 文档 `docs/research/2026-12-23-pinyin-fixed-input-set.md` 与当前 JSON/基线一致（66 条 / 9 类、当前指标、护栏、`must_not_miscorrect=false`、`beijin`/`hello` 说明）。

## 7. 已知限制与待确认

1. **宿主 harness ≠ Android 运行时**：未构建 APK/JNI，不包含用户词典、用户历史、预测上下文、自定义短语、标点/符号、UI 分页、Android 端输入事件节流；候选来自 libime `candidatesToCursor()`。`sc.dict`/`chaizi.dict`/`extb.dict`/`qingjian.dict` 与 `zh_CN.lm` 取自仓库 v0.4.1 资产。
2. **配置镜像**：已对齐 `PinyinEngine` 的 Android 默认（见 §3.2），包括上游同步后的 `PartialFinal=false` 与 `VE_UE`、`CommonTypo+AdvancedTypo`、`Letter`、`Inner`、`InnerShort`、`TypoCorrection`、QWERTY correction。若后续修改 `PinyinConfig` 默认值或 addon 加载顺序，需要同步 harness。
3. **并发改动**：v0.4.1 历史基线构建（2026-12-23 10:36 UTC）早于共享工作区中其他任务对 `lib/libime` 的未提交改动；当前 HEAD 基线（2026-12-24 00:23–00:27 UTC）在 libime/addon worktree 干净的状态下从当前子模块工作树重新执行 `bootstrap` 与 `build-harness`。`bootstrap` 默认构建当前子模块工作树；若工作树处于未完成状态，编译失败不代表固定集/脚本本身错误。
4. **候选并列次序**：等分候选在低排名可能因容器遍历顺序互换（当前两次运行观察到 `woxiagnqu` 第 3/4、`sijie` 第 9/10、`lengli` 第 9 名之后、`womend` 第 6–8 名互换），Top-1/Top-5/指标不受影响；若后续需要严格的逐名对比，应只比较 Top-1/Top-5/指标或先按分数排序。
5. **首候选延迟无法独立测量**：libime 公共 API 不暴露“仅首候选”解码时延；`last_key_ms` 作为近似，`final_response_ms` 为完整候选列表时延。`total_ms` 含每次新建 context 的开销，与复用 context 的 Android 路径略有差异。
6. **`hello` 已改为 informational**：旧版固定集曾把“英文输入不被转成中文”定义为护栏（`expect_passthrough=true`）；当前 JSON 中 `hello` 的 `must_not_miscorrect=false`、`expect_passthrough=false`，`tags` 含 `informational`/`known-limitation`，保留 `expected=["hello"]` 作为观察项。当前基线 Top-1 为「何鲁丽」；即使关闭 fuzzy，libime 仍会按 `he+l+lo` 解析，英文透传需后续功能单独设计、评估并更新固定集策略，不应静默删除该观察项。
7. **`shng` 依赖上下文**：该短简拼本身歧义大，保留为计划示例但标注 `context-dependent`，不应作为唯一验收门槛。
8. **`nhao`/`womend` 已是合法简拼**：基线通过来自现有 libime 解析，不是本轮纠错能力的证明；它们的作用是防止新增编辑纠错回退。
9. **`pianxian`/`ganzhemequ` 属排序敏感长尾**：目标来自词典条目/短语意图；是否可通过词频权重改善需要 A/B 验证，不能仅凭一次权重公式调整断言。
10. **held-out 尚未建立**：本文件只预留了政策与 schema；发布前应单独收集、单独跑，不得用 dev 集调参后反复“验证”。当前报告数字只代表 dev 集。
11. **宿主构建依赖**：`bootstrap`/`build-harness` 需要 C++ 工具链与 Boost iostreams、zstd、ECM 等开发包；这是开发机评测工具，不改变 Android 应用的无联网与离线约束。
12. **基线结果文件**：机器可读基线已入库为 `docs/research/2026-12-24-pinyin-baseline.json`；原始 JSONL/JSON 位于 `/tmp/m0m1-bench-final/`（会话临时目录），其 sha256 已写入基线 JSON。若需要长期追溯原始候选，建议在发布前归档到独立评测资料仓库/记忆库，而不是改产品资产。
13. **TypoCorrection、PartialFinal 与旧 clean 构建**：当前脚本 harness 默认加入 `PinyinFuzzyFlag::TypoCorrection`（Fcitx `typoCorrection` 默认 true），并提供 `run --typo off` 做 A/B；默认 fuzzy flags 已去掉 `PartialFinal`（上游 addon 默认 false），`--fuzzy none` 仍可关闭默认 fuzzy flags。旧 clean libime `ecd23795` 无 `TypoCorrection` 枚举，当前 harness 对旧前缀会编译失败（预期）；新 harness 需对包含 typo-core 改动的当前 libime 构建。v0.4.1 基线数字不重测、不改变，仍用旧 harness/旧结果。

## 8. 供后续 0.4.x 使用的验收建议（基于当前基线，待 lead 确认）

- 固定集 dev 与 held-out 分开报告；验收至少同时看总体 Top-1/Top-5/MRR、可选 fuzzy flag 用例、guardrails 0 新增误纠，以及 `exact`/`repeat_delete`/`substitution`/`transposition`/`neighbor_key` 不回退。
- 基线参考门槛（非硬性产品承诺，基于 2026-12-24 基线）：总体 Top-1 ≥ 55/66、Top-5 ≥ 58/66、MRR ≥ 0.8535；护栏 7/7、violation 0；`exact` 13/13、`repeat_delete` 9/9、`substitution` 1/1、`transposition` 5/5、`neighbor_key` 4/4 保持 100%；`omission` ≥ 3/4；`long_tail` Top-1 ≥ 10/12；`negative` 除 informational 的 `hello` 外不得新增失败；延迟在宿主上对比并记录，最终以 Android 真机体验为准。
- 所有新增/修改的纠错或权重逻辑，先在 `/tmp` 重新构建 harness（`bootstrap` 或带指定前缀的 `build-harness`），再重跑固定集；不要用旧 harness 二进制测新库。

## 9. 资料路径速查

- 固定集：`docs/research/2026-12-23-pinyin-fixed-input-set.json`
- 当前基线（机器可读）：`docs/research/2026-12-24-pinyin-baseline.json`
- 评测脚本：`scripts/pinyin_benchmark.py`
- 自测：`scripts/test_pinyin_benchmark.py`
- 本说明：`docs/research/2026-12-23-pinyin-fixed-input-set.md`
- 当前基线原始结果（临时）：`/tmp/qingjian-m3/bench/m31-default-results{1,2}.jsonl`、`m31-default-report{1,2}.json`、`m31-w{0.2,0.3,0.4}-*`
- 当前基线 harness（临时）：`/tmp/qingjian-m3/harness-build/pinyin_harness`
- M3.1 上下文场景集：`docs/research/2026-12-24-pinyin-context-scenarios.json`
- M3.1 上下文矩阵检查：`scripts/check_pinyin_context_scenario.py`、`scripts/test_check_pinyin_context_scenario.py`
- M3.1 实验记录：`docs/research/2026-12-24-pinyin-m3.1-context.md`
- 历史 v0.4.1 基线原始结果（临时）：`/tmp/qingjian-bench/baseline-v0.4.1-original.jsonl`、`/tmp/qingjian-bench/baseline-v0.4.1-original.json`
- 历史 v0.4.1 原始青简词典（临时）：`/tmp/qingjian-bench/qingjian-v0.4.1.dict`
- 历史 v0.4.1 harness（临时）：`/tmp/qingjian-bench/harness-script-build/pinyin_harness`
- 干净快照 bootstrap 验证产物（临时）：`/tmp/qingjian-pinyin-bench-clean/harness-build/pinyin_harness`

## 附录 A：0.4.2 历史实测结果（2026-12-23）

- 实现基线：libime 子模块 `c6cedff`（含 `PinyinFuzzyFlag::TypoCorrection` 与
  重复字母折叠/元音替换 follow-up；子模块分支 `fcitx5-android-0.4.2`）。
- 随包词典：`qingjian.dict` zero 权重版本，SHA-256 `21d33ad0…`，与 v0.4.1
  一致；全量 `-ln(freq+1)` 权重实验因 Top-5/MRR 退化不随包发布，仅保留
  `scripts/convert_qingjian_tsv.py --weight-mode log` 与文档记录。
- 评测 harness：`scripts/pinyin_benchmark.py` 当时的内嵌 harness（默认
  `--typo default`、`--fuzzy default`、`--correction qwerty`；当时默认仍含
  `PartialFinal`，当前脚本已移除）；使用仓库
  `sc.dict/chaizi.dict/extb.dict/zh_CN.lm` 与随包 zero 词典。
- 命令：
  ```bash
  python3 scripts/pinyin_benchmark.py run \
    --corpus docs/research/2026-12-23-pinyin-fixed-input-set.json \
    --harness /tmp/harness-current \
    --dict app/src/main/assets/usr/share/libime/sc.dict \
    --extra app/src/main/assets/usr/share/fcitx5/pinyin/chaizi.dict \
    --extra app/src/main/assets/usr/share/libime/extb.dict \
    --extra app/src/main/assets/usr/share/fcitx5/pinyin/dictionaries/qingjian.dict \
    --lm app/src/main/assets/usr/share/libime/zh_CN.lm \
    --json-out /tmp/qingjian-bench/final-042.report.json
  ```
- 结果（同一固定集，`--typo off` 对 `typo default`）：

| 配置 | Top-1 | Top-5 | MRR | MRR@5 | 护栏 |
|---|---:|---:|---:|---:|---:|
| typo 关闭（zero 词典） | 42/66 (63.6%) | 49/66 (74.2%) | 0.6811 | 0.6773 | 7/7 |
| typo 开启（zero 词典） | **55/66 (83.3%)** | **58/66 (87.9%)** | **0.8535** | **0.8535** | **7/7** |

- 分类（typo 开启）：exact 13/13、repeat_delete 9/9、substitution 1/1、
  omission 3/4、transposition 5/5、neighbor_key 4/4、fuzzy 3/10（Top-5 5/10）、
  negative 7/8（含 informational 的 hello）、long_tail 10/12（Top-5 11/12）。
- 本轮修复/验证：`aishangnni→爱上你`、`woainni→我爱你`、
  `nihooma→你好吗`（元音替换）、`aishangnnni→爱上你`（连续重复折叠）、
  `nihaoo/zhongguoo/jintiann/shangnni` 等重复字母场景；`jinni/fannao/nhao/
  womend/shabi/xian/xi'an` 无误纠。
- 已知限制（不伪装修复）：
  - `beijin` 是合法拼音，libime 原生产出「北进」；首轮只对严格非法输入
    做漏打插入纠错，故未强制改为「北京」，已标注 known-limitation。
  - `hello` 受 Android 默认 `Letter` 模糊影响返回中文候选，是基线既有产品
    行为；本轮未改，固定集已改为 informational（不计 must_not_miscorrect）。
  - `fuzzy` 10 例中 8 例依赖非默认可选 fuzzy flag（如 `lenjing`/`kaiha`），
    本轮未默认打开，避免潜在误纠；`nihooma` 由 repeat_delete 改归
    substitution（实际差异是元音替换而非多删 o）。
  - held-out 尚未收集；dev 集只用于回归，不用于继续调权重。权重 full-log
    A/B 见 `docs/qingjian-dictionary.md`。

## 7. 区域预设实测与护栏取舍

- 机器可读结果：`docs/research/2026-12-24-pinyin-fuzzy-presets.md` 与 `docs/research/2026-12-24-pinyin-baseline.json` 的 `run.preset_results`。
- 默认模式：Top-1 55/66、Top-5 58/66、MRR 0.8535、护栏 0 违规（两次运行一致）。
- 江浙沪/闽台：Top-1 59/66、Top-5 61/66、护栏 0 违规。
- 川渝/两湖/广东包含 `L_N`，用户主动启用预设时 `jinni→经历`、`nhao→良好`；这是已确认的 opt-in 预期取舍，默认模式不受影响。
