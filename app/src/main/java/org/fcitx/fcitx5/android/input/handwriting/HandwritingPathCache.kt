/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

/**
 * [HandwritingCanvas] 的 Path 增量缓存规划器（纯 JVM，便于单元测试）。
 *
 * 按 stroke 对象身份（`===`）而不是只按索引记录已渲染点数：当 [HandwritingInkBuffer] 因
 * `MAX_STROKES` 淘汰最旧 stroke 导致索引整体前移时，新索引上的 stroke 身份不同，必须重置对应
 * Path 并从头渲染，避免把两条不同笔迹拼接到同一条 Path。
 *
 * 用法：每帧把当前 stroke 列表的身份 token 与点数传入 [sync]，得到每个索引的操作；Canvas 按
 * 操作重置/追加 Path。缓存自身维护“已渲染点数”，调用方不需要额外保存。
 */
class HandwritingPathCache {

    /**
     * 单个索引的同步计划。
     *
     * @property needsReset 是否必须清空该索引的 Path 并从头渲染。
     * @property alreadyRendered 已在 Path 中的点数（重置后为 0）。
     * @property pointCount 当前 stroke 的目标点数。
     */
    data class Step(
        val needsReset: Boolean,
        val alreadyRendered: Int,
        val pointCount: Int,
    )

    private val tokens = ArrayList<Any?>()
    private val renderedCounts = ArrayList<Int>()

    /**
     * 计算当前帧每个索引的同步计划并更新内部缓存。
     *
     * @param tokens 当前 stroke 列表的身份 token（通常就是 stroke 列表对象本身，用 `===` 比较）。
     * @param pointCounts 每个 stroke 的点数，长度必须与 [tokens] 相同。
     * @return 与 [tokens] 等长的同步计划。
     */
    fun sync(tokens: List<Any>, pointCounts: IntArray): List<Step> {
        require(tokens.size == pointCounts.size) {
            "tokens.size=${tokens.size} != pointCounts.size=${pointCounts.size}"
        }
        while (this.tokens.size > tokens.size) {
            this.tokens.removeAt(this.tokens.lastIndex)
            renderedCounts.removeAt(renderedCounts.lastIndex)
        }
        while (this.tokens.size < tokens.size) {
            this.tokens.add(null)
            renderedCounts.add(0)
        }
        val steps = ArrayList<Step>(tokens.size)
        for (i in tokens.indices) {
            val token = tokens[i]
            val pointCount = pointCounts[i]
            var alreadyRendered = renderedCounts[i]
            var needsReset = false
            if (this.tokens[i] !== token) {
                this.tokens[i] = token
                needsReset = true
                alreadyRendered = 0
            }
            if (pointCount < alreadyRendered) {
                needsReset = true
                alreadyRendered = 0
            }
            renderedCounts[i] = pointCount
            steps.add(Step(needsReset, alreadyRendered, pointCount))
        }
        return steps
    }

    /** 清空缓存；调用方清空所有 Path 时必须同步调用。 */
    fun clear() {
        tokens.clear()
        renderedCounts.clear()
    }

    /** 当前缓存的 stroke 数量。 */
    val size: Int get() = tokens.size
}
