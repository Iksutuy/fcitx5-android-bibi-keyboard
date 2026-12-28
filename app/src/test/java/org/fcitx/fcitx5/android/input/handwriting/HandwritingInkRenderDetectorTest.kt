/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HandwritingInkRenderDetector] 纯 JVM 行为测试。
 *
 * 覆盖：首次笔迹/追加/外部清空/身份替换（淘汰最旧）都能驱动 HandwritingCanvas.invalidateInk，
 * 相同数据不重复 invalidate。
 */
class HandwritingInkRenderDetectorTest {

    @Test
    fun `detects initial ink append external clear and identity replacement`() {
        val detector = HandwritingInkRenderDetector()
        val strokeA = Any()
        val strokeB = Any()

        assertFalse(detector.hasInkChanged(emptyList(), intArrayOf()))
        assertTrue(detector.hasInkChanged(listOf(strokeA), intArrayOf(1)))
        assertFalse(detector.hasInkChanged(listOf(strokeA), intArrayOf(1)))

        // 点数追加
        assertTrue(detector.hasInkChanged(listOf(strokeA), intArrayOf(2)))
        assertFalse(detector.hasInkChanged(listOf(strokeA), intArrayOf(2)))

        // 外部清空（提交/敏感/隐藏）
        assertTrue(detector.hasInkChanged(emptyList(), intArrayOf()))
        assertFalse(detector.hasInkChanged(emptyList(), intArrayOf()))

        // 数量相同但身份替换（MAX_STROKES 淘汰最旧）
        detector.hasInkChanged(listOf(strokeA, strokeB), intArrayOf(2, 2))
        assertTrue(detector.hasInkChanged(listOf(strokeB, Any()), intArrayOf(2, 2)))
    }

    @Test
    fun `reset clears remembered state`() {
        val detector = HandwritingInkRenderDetector()
        val strokeA = Any()
        assertTrue(detector.hasInkChanged(listOf(strokeA), intArrayOf(1)))
        detector.reset()
        assertTrue(detector.hasInkChanged(listOf(strokeA), intArrayOf(1)))
    }
}
