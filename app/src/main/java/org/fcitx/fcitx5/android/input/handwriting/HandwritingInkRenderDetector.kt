/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

/**
 * 检测 Controller 笔迹数据是否相对上次渲染发生变化（纯 JVM）。
 *
 * 用于 HandwritingUi.render：提交成功/敏感清理/窗口隐藏等外部清空不会经过 Canvas 触摸事件，
 * 必须由 UI 检测变化后调用 [HandwritingCanvas.invalidateInk] 让画布重绘/清掉旧 Path。
 *
 * 身份用 `===`（stroke 列表对象本身）比较，点数用数值比较；既覆盖追加/清空，也覆盖
 * MAX_STROKES 淘汰最旧 stroke 后索引复用但身份变化的情况。
 */
class HandwritingInkRenderDetector {

    private var tokens: List<Any> = emptyList()
    private var pointCounts: IntArray = IntArray(0)

    /**
     * 与上次记录比较并更新缓存。
     *
     * @param currentTokens 当前 stroke 身份 token 列表。
     * @param currentPointCounts 当前每个 stroke 的点数，长度必须一致。
     * @return 相对上次是否发生变化；首次传入非空或点数变化返回 true。
     */
    fun hasInkChanged(currentTokens: List<Any>, currentPointCounts: IntArray): Boolean {
        require(currentTokens.size == currentPointCounts.size) {
            "tokens.size=${currentTokens.size} != counts.size=${currentPointCounts.size}"
        }
        var changed = currentTokens.size != tokens.size || pointCounts.size != currentPointCounts.size
        if (!changed) {
            for (i in currentTokens.indices) {
                if (tokens[i] !== currentTokens[i] || pointCounts[i] != currentPointCounts[i]) {
                    changed = true
                    break
                }
            }
        }
        if (changed) {
            tokens = currentTokens.toList()
            pointCounts = currentPointCounts.copyOf()
        }
        return changed
    }

    /** 清空缓存（窗口释放/隐藏时调用）。 */
    fun reset() {
        tokens = emptyList()
        pointCounts = IntArray(0)
    }
}
