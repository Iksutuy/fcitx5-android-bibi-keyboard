/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.common.handwriting.HandwritingInk
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInkPoint
import org.fcitx.fcitx5.android.common.handwriting.HandwritingStroke
import kotlin.math.hypot

/**
 * 手写笔迹缓冲（纯 JVM、非线程安全，只在主线程读写）。
 *
 * 支持多 stroke、多字连写：每次落笔开始一条 stroke，抬手结束；可撤销最后一条 stroke、清空、
 * 处理 `ACTION_CANCEL`（丢弃进行中的半截 stroke）。采样按距离与时间双重阈值丢点；单条 stroke
 * 点数、总点数与 stroke 数为硬上限；超过 `MAX_STROKES` 时丢弃最旧的已完成 stroke 以保留最近
 * 书写内容。快照 [snapshot] 返回不可变数据并做时间归一化，不接收 language（语言由 Controller
 * 在识别请求中指定）。
 *
 * @param maxPointsPerStroke 单条 stroke 点数上限。
 * @param maxTotalPoints 总点数上限（包含进行中的 stroke）。
 * @param maxStrokes 最多保留的已完成 stroke 数。
 * @param sampleMinDistancePx 采样最小距离（像素）。
 * @param sampleMinIntervalMs 采样最小时间间隔（毫秒）。
 */
class HandwritingInkBuffer(
    private val maxPointsPerStroke: Int = HandwritingCanvasMetrics.MAX_POINTS_PER_STROKE,
    private val maxTotalPoints: Int = HandwritingCanvasMetrics.MAX_TOTAL_POINTS,
    private val maxStrokes: Int = HandwritingCanvasMetrics.MAX_STROKES,
    private val sampleMinDistancePx: Float = HandwritingCanvasMetrics.SAMPLE_MIN_DISTANCE_PX,
    private val sampleMinIntervalMs: Long = HandwritingCanvasMetrics.SAMPLE_MIN_INTERVAL_MS,
) {
    /** 已完成的 stroke（按时间顺序）。 */
    private val completedStrokes = ArrayDeque<MutableList<HandwritingInkPoint>>()

    /** 当前进行中的 stroke；未落笔/已结束为 null。 */
    private var activeStroke: MutableList<HandwritingInkPoint>? = null

    /** 当前总点数（已完成 + 进行中）。 */
    private var totalPoints: Int = 0

    /** 画布宽度（像素）；默认兜底正值，避免识别请求尺寸非法。 */
    private var canvasWidth: Float = HandwritingCanvasMetrics.CANVAS_SIZE_FALLBACK_PX

    /** 画布高度（像素）。 */
    private var canvasHeight: Float = HandwritingCanvasMetrics.CANVAS_SIZE_FALLBACK_PX

    /** 当前可见 stroke 数（已完成 + 进行中非空）。 */
    val strokeCount: Int
        get() = completedStrokes.size + if (activeStroke?.isNotEmpty() == true) 1 else 0

    /** 当前总点数。 */
    val pointCount: Int
        get() = totalPoints

    /** 是否存在任何笔迹。 */
    val hasInk: Boolean
        get() = totalPoints > 0

    /**
     * 更新画布尺寸（像素）；非法/非正值被忽略，保留上一次有效尺寸。
     *
     * @param width 画布宽度。
     * @param height 画布高度。
     */
    fun updateCanvasSize(width: Float, height: Float) {
        if (width.isFinite() && height.isFinite() && width > 0f && height > 0f) {
            canvasWidth = width
            canvasHeight = height
        }
    }

    /**
     * 开始一条新 stroke。
     *
     * 若已有进行中的 stroke，先按 [endStroke] 提交；超出总点数上限时拒绝新 stroke；
     * 已完成 stroke 数达到上限时丢弃最旧的一条，为新 stroke 腾出空间。
     *
     * @param x 起点 x（像素）。
     * @param y 起点 y（像素）。
     * @param t 事件时间（毫秒，非负）。
     * @return 成功开始返回 true；非法点或达到总点数上限返回 false。
     */
    fun beginStroke(x: Float, y: Float, t: Long): Boolean {
        if (!isValidPoint(x, y, t)) return false
        if (activeStroke != null) endStroke()
        if (totalPoints >= maxTotalPoints) return false
        while (completedStrokes.size >= maxStrokes) {
            val removed = completedStrokes.removeFirst()
            totalPoints -= removed.size
        }
        // 丢弃旧 stroke 后可能已腾出点数空间；若仍满则拒绝。
        if (totalPoints >= maxTotalPoints) return false
        activeStroke = mutableListOf(HandwritingInkPoint(x, y, t))
        totalPoints += 1
        return true
    }

    /**
     * 向当前 stroke 追加一个点。
     *
     * 坐标非有限、时间为负、无进行中 stroke、超过单条/总点数上限或未满足采样阈值时丢弃该点。
     * 时间戳按单调不减钳制，防止乱序事件产生负时间增量。
     *
     * @param x 点 x（像素）。
     * @param y 点 y（像素）。
     * @param t 事件时间（毫秒，非负）。
     * @return 实际加入返回 true；被忽略返回 false。
     */
    fun addPoint(x: Float, y: Float, t: Long): Boolean {
        val stroke = activeStroke ?: return false
        if (!isValidPoint(x, y, t)) return false
        if (stroke.size >= maxPointsPerStroke || totalPoints >= maxTotalPoints) return false
        val last = stroke.last()
        val dt = (t - last.t).coerceAtLeast(0L)
        val distance = hypot(x - last.x, y - last.y)
        if (distance < sampleMinDistancePx || dt < sampleMinIntervalMs) return false
        val pointTime = maxOf(t, last.t)
        stroke.add(HandwritingInkPoint(x, y, pointTime))
        totalPoints += 1
        return true
    }

    /**
     * 结束当前 stroke 并提交为已完成 stroke。
     *
     * @return 确实结束了一条非空 stroke 返回 true。
     */
    fun endStroke(): Boolean {
        val stroke = activeStroke ?: return false
        activeStroke = null
        if (stroke.isEmpty()) return false
        completedStrokes.addLast(stroke)
        return true
    }

    /**
     * 取消进行中的 stroke（对应 Android `ACTION_CANCEL`）：丢弃半截笔迹，不触发识别，
     * 已完成的 stroke 保持不变。
     *
     * @return 存在进行中的 stroke 并被丢弃返回 true。
     */
    fun cancelStroke(): Boolean {
        val stroke = activeStroke ?: return false
        activeStroke = null
        totalPoints -= stroke.size
        return stroke.isNotEmpty()
    }

    /**
     * 撤销最后一次绘制：进行中的 stroke 优先被丢弃；否则移除最后一条已完成 stroke。
     *
     * @return 确实移除了笔迹返回 true。
     */
    fun undo(): Boolean {
        activeStroke?.let { stroke ->
            activeStroke = null
            totalPoints -= stroke.size
            return stroke.isNotEmpty()
        }
        val removed = completedStrokes.removeLastOrNull() ?: return false
        totalPoints -= removed.size
        return true
    }

    /** 清空全部笔迹（完成/进行中）与点数计数。 */
    fun clear() {
        completedStrokes.clear()
        activeStroke = null
        totalPoints = 0
    }

    /**
     * 生成不可变识别快照。
     *
     * 只包含非空 stroke；时间戳归一化为相对同一快照首个点的毫秒数；不接收 language。
     * 没有笔迹时返回 null。
     *
     * @return 不可变 [HandwritingInk]；无笔迹返回 null。
     */
    fun snapshot(): HandwritingInk? {
        val strokes = ArrayList<HandwritingStroke>(completedStrokes.size + 1)
        for (stroke in completedStrokes) {
            if (stroke.isNotEmpty()) strokes.add(HandwritingStroke(stroke.toList()))
        }
        activeStroke?.takeIf { it.isNotEmpty() }?.let { strokes.add(HandwritingStroke(it.toList())) }
        if (strokes.isEmpty()) return null
        val baseT = strokes.first().points.first().t
        val normalized = strokes.map { stroke ->
            HandwritingStroke(
                stroke.points.map { point ->
                    HandwritingInkPoint(
                        x = point.x,
                        y = point.y,
                        t = (point.t - baseT).coerceAtLeast(0L),
                    )
                }
            )
        }
        return HandwritingInk(
            strokes = normalized,
            width = canvasWidth,
            height = canvasHeight,
        )
    }

    /**
     * 返回供 Canvas 实时绘制的只读视图（包含进行中的 stroke）。
     *
     * 返回的列表元素是内部可变列表的引用，调用方只能读取且不得在绘制期间修改；需要不可变数据时
     * 使用 [snapshot]。
     *
     * @return 按时间顺序的 stroke 点列表。
     */
    fun renderingStrokes(): List<List<HandwritingInkPoint>> {
        val result = ArrayList<List<HandwritingInkPoint>>(completedStrokes.size + 1)
        for (stroke in completedStrokes) {
            if (stroke.isNotEmpty()) result.add(stroke)
        }
        activeStroke?.takeIf { it.isNotEmpty() }?.let { result.add(it) }
        return result
    }

    /** 校验坐标有限且时间非负。 */
    private fun isValidPoint(x: Float, y: Float, t: Long): Boolean =
        x.isFinite() && y.isFinite() && t >= 0L
}
