/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

/**
 * 手写画布、笔迹缓冲与窗口 UI 共享的常量（纯 JVM，可在单测中直接断言）。
 *
 * 点数/采样/笔宽/帧合并等取值集中在此，Canvas、Buffer、Controller 与 UI 只引用常量，
 * 不在各处硬编码；采样与点数上限为硬上限，避免异常输入导致内存/识别耗时失控。
 */
object HandwritingCanvasMetrics {
    /** 单条 stroke 最大点数（硬上限）。 */
    const val MAX_POINTS_PER_STROKE = 512

    /** 整个笔迹缓冲最大总点数（硬上限，包含进行中的 stroke）。 */
    const val MAX_TOTAL_POINTS = 4096

    /** 最多保留的已完成 stroke 数；超过时丢弃最旧的已完成 stroke。 */
    const val MAX_STROKES = 64

    /** 相邻采样点最小距离（像素）；小于该距离的点被采样丢弃。 */
    const val SAMPLE_MIN_DISTANCE_PX = 2f

    /** 相邻采样点最小时间间隔（毫秒）；小于该间隔的点被采样丢弃。 */
    const val SAMPLE_MIN_INTERVAL_MS = 8L

    /** 画布笔迹宽度（dp）。 */
    const val STROKE_WIDTH_DP = 3.5f

    /** 画布固定高度（dp）；窗口整体可滚动，避免小屏/横屏被截断。 */
    const val CANVAS_HEIGHT_DP = 140

    /** 画布圆角（dp）。 */
    const val CANVAS_CORNER_RADIUS_DP = 12

    /** 候选栏高度（dp）。 */
    const val CANDIDATE_HEIGHT_DP = 44

    /** 操作按钮栏高度（dp）。 */
    const val ACTION_BAR_HEIGHT_DP = 40

    /** 帧合并最小间隔（毫秒）；与 `postInvalidateOnAnimation` 配合合并重绘。 */
    const val FRAME_MIN_INTERVAL_MS = 16L

    /** 画布尺寸未知时的兜底值（像素）；保证 [HandwritingInk] 的 width/height 为正有限值。 */
    const val CANVAS_SIZE_FALLBACK_PX = 1f

    /** 按钮禁用态透明度。 */
    const val DISABLED_ALPHA = 0.4f

    /** 状态文本最大行数，超出时保留在可滚动窗口内。 */
    const val STATUS_MAX_LINES = 3

    /** 候选提交失败等临时错误提示的自动消失时间（毫秒）。 */
    const val TRANSIENT_ERROR_TIMEOUT_MS = 2500L
}

/**
 * 纯 JVM 的帧合并器：在最小间隔内只允许一次重绘请求。
 *
 * Canvas 在 MOVE 事件中调用 [shouldInvalidate] 决定是否 `postInvalidateOnAnimation`；
 * UP/CANCEL/UNDO/CLEAR 会先 [reset] 并强制重绘，避免丢失最后一帧。时间由 MotionEvent 的
 * eventTime 提供，便于纯 JVM 测试。
 *
 * @param minIntervalMs 两次重绘请求的最小间隔（毫秒）。
 */
class HandwritingFrameCoalescer(
    private val minIntervalMs: Long = HandwritingCanvasMetrics.FRAME_MIN_INTERVAL_MS,
) {
    /** 上次允许重绘的时间；`Long.MIN_VALUE` 表示尚未重绘。 */
    private var lastInvalidateMs: Long = Long.MIN_VALUE

    /**
     * 判断本次是否允许触发重绘。
     *
     * @param nowMs 当前事件时间（毫秒）。
     * @return 允许重绘返回 true，并记录本次时间；被合并返回 false。
     */
    fun shouldInvalidate(nowMs: Long): Boolean {
        if (lastInvalidateMs == Long.MIN_VALUE ||
            nowMs < lastInvalidateMs ||
            nowMs - lastInvalidateMs >= minIntervalMs
        ) {
            lastInvalidateMs = nowMs
            return true
        }
        return false
    }

    /** 重置合并窗口，使下一次请求必然触发重绘。 */
    fun reset() {
        lastInvalidateMs = Long.MIN_VALUE
    }
}
