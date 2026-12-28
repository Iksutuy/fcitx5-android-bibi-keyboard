/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画布/笔迹常量的纯 JVM 测试。
 *
 * 验证点数/采样/笔宽/帧合并常量存在、取值合理且帧合并器按最小间隔合并重绘请求（不依赖 Android）。
 */
class HandwritingCanvasMetricsTest {

    @Test
    fun `ink limits are explicit and bounded`() {
        assertTrue(HandwritingCanvasMetrics.MAX_POINTS_PER_STROKE in 64..2048)
        assertTrue(HandwritingCanvasMetrics.MAX_TOTAL_POINTS >= HandwritingCanvasMetrics.MAX_POINTS_PER_STROKE)
        assertTrue(HandwritingCanvasMetrics.MAX_TOTAL_POINTS in 1024..16384)
        assertTrue(HandwritingCanvasMetrics.MAX_STROKES in 16..256)
        assertTrue(HandwritingCanvasMetrics.SAMPLE_MIN_DISTANCE_PX > 0f)
        assertTrue(HandwritingCanvasMetrics.SAMPLE_MIN_INTERVAL_MS > 0L)
        assertTrue(HandwritingCanvasMetrics.STROKE_WIDTH_DP > 0f)
        assertTrue(HandwritingCanvasMetrics.FRAME_MIN_INTERVAL_MS > 0L)
        assertTrue(HandwritingCanvasMetrics.CANVAS_HEIGHT_DP > 0)
        assertTrue(HandwritingCanvasMetrics.CANVAS_CORNER_RADIUS_DP > 0)
        assertTrue(HandwritingCanvasMetrics.TRANSIENT_ERROR_TIMEOUT_MS in 500L..10_000L)
    }

    @Test
    fun `frame coalescer emits first frame then merges within interval`() {
        val coalescer = HandwritingFrameCoalescer(minIntervalMs = 16L)
        assertTrue(coalescer.shouldInvalidate(1000L))
        assertFalse(coalescer.shouldInvalidate(1001L))
        assertFalse(coalescer.shouldInvalidate(1015L))
        assertTrue(coalescer.shouldInvalidate(1016L))
        assertFalse(coalescer.shouldInvalidate(1020L))
    }

    @Test
    fun `frame coalescer resets and handles non-monotonic timestamps`() {
        val coalescer = HandwritingFrameCoalescer(minIntervalMs = 16L)
        assertTrue(coalescer.shouldInvalidate(100L))
        coalescer.reset()
        assertTrue(coalescer.shouldInvalidate(101L))
        assertTrue(coalescer.shouldInvalidate(10L))
    }

    @Test
    fun `frame coalescer uses metrics default interval`() {
        val coalescer = HandwritingFrameCoalescer()
        assertTrue(coalescer.shouldInvalidate(0L))
        assertFalse(coalescer.shouldInvalidate(HandwritingCanvasMetrics.FRAME_MIN_INTERVAL_MS - 1L))
        assertTrue(coalescer.shouldInvalidate(HandwritingCanvasMetrics.FRAME_MIN_INTERVAL_MS))
        assertEquals(16L, HandwritingCanvasMetrics.FRAME_MIN_INTERVAL_MS)
    }
}
