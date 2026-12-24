# 模糊音区域预设实测（M1.1）

- 日期：2026-12-24
- 代码：分支 `feat/pinyin-0.4.4-m0-m1`，harness 源码与 `scripts/pinyin_benchmark.py` 内嵌 `HARNESS_SOURCE` 一致（sha256 `db0cc4d5…`）
- 数据表：`app/src/main/res/raw/pinyin_fuzzy_presets.json`（5 套；`PRESET_KEYS` 10 个）
- 固定集：`docs/research/2026-12-23-pinyin-fixed-input-set.json`，66 条 / 9 类
- 构建：宿主 harness `/tmp/qingjian-m0m1-harness/pinyin_harness`，binary sha256 `728c2be7…`；默认 flags 见 `docs/research/2026-12-24-pinyin-baseline.json`

## 命令

```bash
python3 scripts/pinyin_benchmark.py run \
  --corpus docs/research/2026-12-23-pinyin-fixed-input-set.json \
  --harness /tmp/qingjian-m0m1-harness/pinyin_harness \
  --dict app/src/main/assets/usr/share/libime/sc.dict \
  --extra app/src/main/assets/usr/share/fcitx5/pinyin/chaizi.dict \
  --extra app/src/main/assets/usr/share/libime/extb.dict \
  --extra app/src/main/assets/usr/share/fcitx5/pinyin/dictionaries/qingjian.dict \
  --lm app/src/main/assets/usr/share/libime/zh_CN.lm \
  --fuzzy-preset <id> --json-out /tmp/<id>.json
```

## 结果

| 模式 | 总体 Top-1 | 总体 Top-5 | MRR | fuzzy 类 Top-1/Top-5 | 护栏违规 |
|---|---:|---:|---:|---:|---:|
| 默认（无预设） | 55/66 | 58/66 | 0.8535 | 3/10、5/10 | 0 |
| 川渝 `chuanyu` | 55/66 | 59/66 | 0.8615 | 8/10、8/10 | 2（`jinni→经历`、`nhao→良好`） |
| 两湖 `lianghu` | 52/66 | 56/66 | 0.8161 | 5/10、5/10 | 2（`jinni→经历`、`nhao→良好`） |
| 江浙沪 `jiangzhehu` | 59/66 | 61/66 | 0.9091 | 7/10、7/10 | 0 |
| 闽台 `mintai` | 59/66 | 61/66 | 0.9091 | 7/10、7/10 | 0 |
| 广东 `guangdong` | 54/66 | 58/66 | 0.8464 | 7/10、7/10 | 2（`jinni→经历`、`nhao→良好`） |

默认模式两次运行指标一致（Top-1 55/66、Top-5 58/66、MRR 0.8535、护栏 0 违规）。

## 结论与取舍

- 江浙沪/闽台在固定集上总体与 fuzzy 类均提升，且护栏 0 违规。
- 川渝/两湖/广东包含 `L_N`；用户主动启用后，`jinni` 会优先到「经历」、`nhao` 会优先到「良好」。2026-12-24 用户确认这是模糊音的预期取舍：**仅预设模式接受，默认模式仍要求护栏 0 违规**。该取舍写入 `README.md`/`README_ZH.md` 和架构决策。
- 预设为 opt-in；不选择预设时默认行为、固定集指标与基线完全一致。
- `--fuzzy-preset` 读取与 Android UI 相同的 JSON 数据表；未知预设 id 会以错误退出，不会静默回退默认模式。
