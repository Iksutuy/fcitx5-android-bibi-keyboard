# 手写输入性能/功耗测量 SOP（设备验收用）

> 状态：**SOP 已准备；测量与阈值确认尚未执行。** 阈值必须由 Task 0 基线与用户确认后写入，本文不预设“最优”数值。

## 设备信息（每次记录）

- 机型/SoC/Android 版本/屏幕刷新率；Google Play Services 版本；主应用版本/commit；插件版本；签名类型；网络状态（Wi‑Fi/移动网络/飞行模式）；亮度、后台应用、省电模式固定。
- 模型状态：未下载 / 下载中 / 已下载离线。

## 样本

- ≥30 条中文样本：单字 10 条、两字 10 条、5 字以上 10 条；记录书写时长、笔画数、字符数、Top‑1/Top‑5 是否命中；至少 3 轮，记录每次原始值与 p50/p95（不要只记录平均值）。
- 端到端延迟：从最后一次 `ACTION_UP` 到候选显示（包含 debounce；另记 debounce 后的纯识别耗时）。调试计数器只记耗时/请求数，不记笔画/候选。

## 场景

1. **键盘空闲**（手写关闭）；2. **手写窗空闲**（无笔迹）；3. **单次识别**；4. **连续多字识别**；5. **取消风暴**（快速书写/清空/隐藏，确认旧请求不提交）；6. **会话切换**（手写↔键盘、输入框切换、旋转/主题切换）；7. 模型下载（记录耗时、失败、流量/存储；原生下载不可取消，仅停止等待）。

## 命令模板

```bash
# 设备与包信息
adb shell getprop ro.product.model; adb shell getprop ro.build.version.release
adb shell dumpsys package com.google.android.gms | grep -m1 versionName
adb shell dumpsys package org.fcitx.fcitx5.android | grep -m1 versionName

# 内存/CPU/电量（每个场景前后各一次，固定时长，如 120s）
adb shell dumpsys meminfo org.fcitx.fcitx5.android
adb shell dumpsys meminfo org.fcitx.fcitx5.android.plugin.handwriting_mlkit
adb shell top -b -n 1 -o PID,%CPU,RES,ARGS | grep -i fcitx
adb shell dumpsys battery
adb shell dumpsys batterystats --reset   # 每个场景开始前重置，记录前后 partial wakelock/网络/传感器
adb shell dumpsys batterystats | grep -iE 'fcitx|handwriting|wake|partial' | head -40

# 轨迹（可选）：Perfetto，采集 10s 单次识别/连续书写
adb shell perfetto -c - --txt -o /data/misc/perfetto-traces/hw.perfetto-trace <<'CFG'
buffers { size_kb: 65536 }
data_sources { config { name: "linux.ftrace" } }
data_sources { config { name: "android.surfaceflinger.frametimeline" } }
duration_ms: 10000
CFG
```

## 门槛与判定（待用户确认）

- 可用性：模型下载成功、飞行模式离线识别成功、无崩溃、无笔迹/候选写入 logcat 或偏好、敏感字段强制键盘、连续 3 轮取消风暴无迟到提交。
- 请求计数：一次抬手/一段笔迹最多 1 个真实识别请求；取消/隐藏后 provider 不回调；单次识别不并发调用 recognizer。
- 性能/功耗：记录基线（键盘空闲、手写窗空闲、单次/连续识别、会话切换）；由 Task 0 基线与用户确认 p50/p95、CPU、内存、发热/电量回归预算；不达标则 Task 7 调优，禁止宣称“最优功耗”。
- 若门槛未确认或设备矩阵未完成：功能保持 PR/实验状态，不合并发布。
