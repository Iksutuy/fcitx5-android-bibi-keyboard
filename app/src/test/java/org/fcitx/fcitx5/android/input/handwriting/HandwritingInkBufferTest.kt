/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/**
 * 笔迹缓冲的纯 JVM 测试：多 stroke/多字、采样与点数硬上限、MAX_STROKES 策略、撤销/清空、
 * ACTION_CANCEL 语义与快照不可变性（不接收 language）。
 */
class HandwritingInkBufferTest {

    private fun buffer(
        maxPointsPerStroke: Int = HandwritingCanvasMetrics.MAX_POINTS_PER_STROKE,
        maxTotalPoints: Int = HandwritingCanvasMetrics.MAX_TOTAL_POINTS,
        maxStrokes: Int = HandwritingCanvasMetrics.MAX_STROKES,
        sampleMinDistancePx: Float = HandwritingCanvasMetrics.SAMPLE_MIN_DISTANCE_PX,
        sampleMinIntervalMs: Long = HandwritingCanvasMetrics.SAMPLE_MIN_INTERVAL_MS,
    ): HandwritingInkBuffer = HandwritingInkBuffer(
        maxPointsPerStroke = maxPointsPerStroke,
        maxTotalPoints = maxTotalPoints,
        maxStrokes = maxStrokes,
        sampleMinDistancePx = sampleMinDistancePx,
        sampleMinIntervalMs = sampleMinIntervalMs,
    )

    @Test
    fun `single stroke snapshot keeps points and canvas size`() {
        val inkBuffer = buffer()
        inkBuffer.updateCanvasSize(320f, 140f)
        assertTrue(inkBuffer.beginStroke(10f, 20f, 1000L))
        assertTrue(inkBuffer.addPoint(20f, 20f, 1020L))
        assertTrue(inkBuffer.endStroke())
        val ink = inkBuffer.snapshot()
        assertNotNull(ink)
        assertEquals(1, ink!!.strokes.size)
        assertEquals(2, ink.strokes[0].points.size)
        assertEquals(320f, ink.width)
        assertEquals(140f, ink.height)
        // snapshot() 不接收 language；时间戳应从同一会话首个点起归一化
        assertEquals(0L, ink.strokes[0].points[0].t)
        assertEquals(20L, ink.strokes[0].points[1].t)
    }

    @Test
    fun `multiple strokes and characters stay in one snapshot`() {
        val inkBuffer = buffer()
        assertTrue(inkBuffer.beginStroke(0f, 0f, 100L))
        assertTrue(inkBuffer.addPoint(10f, 0f, 120L))
        assertTrue(inkBuffer.endStroke())
        assertTrue(inkBuffer.beginStroke(30f, 0f, 200L))
        assertTrue(inkBuffer.addPoint(40f, 0f, 220L))
        assertTrue(inkBuffer.endStroke())
        val ink = inkBuffer.snapshot()!!
        assertEquals(2, ink.strokes.size)
        assertEquals(2, ink.strokes[0].points.size)
        assertEquals(2, ink.strokes[1].points.size)
        assertEquals(0L, ink.strokes[0].points[0].t)
        assertEquals(100L, ink.strokes[1].points[0].t)
        assertEquals(2, inkBuffer.strokeCount)
        assertEquals(4, inkBuffer.pointCount)
    }

    @Test
    fun `sampling drops too close or too fast points but keeps first point`() {
        val inkBuffer = buffer(sampleMinDistancePx = 2f, sampleMinIntervalMs = 10L)
        assertTrue(inkBuffer.beginStroke(0f, 0f, 0L))
        assertFalse(inkBuffer.addPoint(1f, 0f, 20L)) // distance < 2px
        assertFalse(inkBuffer.addPoint(5f, 0f, 5L)) // dt < 10ms
        assertTrue(inkBuffer.addPoint(5f, 0f, 10L))
        assertTrue(inkBuffer.endStroke())
        assertEquals(2, inkBuffer.snapshot()!!.strokes[0].points.size)
    }

    @Test
    fun `non finite coordinates and negative timestamps are ignored`() {
        val inkBuffer = buffer()
        assertFalse(inkBuffer.beginStroke(Float.NaN, 0f, 0L))
        assertFalse(inkBuffer.beginStroke(0f, Float.POSITIVE_INFINITY, 0L))
        assertFalse(inkBuffer.beginStroke(0f, 0f, -1L))
        assertTrue(inkBuffer.beginStroke(0f, 0f, 0L))
        assertFalse(inkBuffer.addPoint(Float.NaN, 1f, 20L))
        assertFalse(inkBuffer.addPoint(5f, 5f, -5L))
        assertTrue(inkBuffer.addPoint(5f, 5f, 20L))
        assertTrue(inkBuffer.endStroke())
        assertEquals(2, inkBuffer.snapshot()!!.strokes[0].points.size)
    }

    @Test
    fun `per stroke point limit is a hard cap`() {
        val inkBuffer = buffer(maxPointsPerStroke = 3, sampleMinDistancePx = 0f, sampleMinIntervalMs = 0L)
        assertTrue(inkBuffer.beginStroke(0f, 0f, 0L))
        assertTrue(inkBuffer.addPoint(1f, 0f, 1L))
        assertTrue(inkBuffer.addPoint(2f, 0f, 2L))
        assertFalse(inkBuffer.addPoint(3f, 0f, 3L))
        assertFalse(inkBuffer.addPoint(4f, 0f, 4L))
        assertTrue(inkBuffer.endStroke())
        assertEquals(3, inkBuffer.snapshot()!!.strokes[0].points.size)
    }

    @Test
    fun `total point limit is a hard cap across strokes`() {
        val inkBuffer = buffer(
            maxPointsPerStroke = 10,
            maxTotalPoints = 4,
            sampleMinDistancePx = 0f,
            sampleMinIntervalMs = 0L,
        )
        assertTrue(inkBuffer.beginStroke(0f, 0f, 0L))
        assertTrue(inkBuffer.addPoint(1f, 0f, 1L))
        assertTrue(inkBuffer.addPoint(2f, 0f, 2L))
        assertTrue(inkBuffer.addPoint(3f, 0f, 3L))
        assertFalse(inkBuffer.addPoint(4f, 0f, 4L)) // total cap reached
        assertTrue(inkBuffer.endStroke())
        assertFalse(inkBuffer.beginStroke(10f, 10f, 10L)) // cannot start a new stroke either
        assertEquals(4, inkBuffer.pointCount)
        assertNull(inkBuffer.snapshot()!!.strokes.getOrNull(1))
    }

    @Test
    fun `max strokes drops oldest completed stroke to keep newest ink`() {
        val inkBuffer = buffer(maxStrokes = 2, sampleMinDistancePx = 0f, sampleMinIntervalMs = 0L)
        for (i in 0 until 2) {
            assertTrue(inkBuffer.beginStroke(i.toFloat(), 0f, i * 100L))
            assertTrue(inkBuffer.endStroke())
        }
        val beforeTrim = inkBuffer.renderingStrokes()
        // 第三个 stroke 开始时最旧的已完成 stroke 被丢弃
        assertTrue(inkBuffer.beginStroke(9f, 9f, 300L))
        assertTrue(inkBuffer.endStroke())
        val afterTrim = inkBuffer.renderingStrokes()
        assertTrue("remaining older stroke keeps list identity", beforeTrim[1] === afterTrim[0])
        assertTrue("new stroke has a new list identity", afterTrim[1] !== beforeTrim[1])
        assertTrue("dropped stroke list is gone", beforeTrim[0] !== afterTrim[0])
        val ink = inkBuffer.snapshot()!!
        assertEquals(2, ink.strokes.size)
        assertEquals(1f, ink.strokes[0].points[0].x)
        assertEquals(9f, ink.strokes[1].points[0].x)
        assertEquals(2, inkBuffer.pointCount)
    }

    @Test
    fun `active stroke counts toward max strokes and is committed on next begin`() {
        val inkBuffer = buffer(maxStrokes = 2, sampleMinDistancePx = 0f, sampleMinIntervalMs = 0L)
        assertTrue(inkBuffer.beginStroke(0f, 0f, 0L))
        assertTrue(inkBuffer.endStroke())
        assertTrue(inkBuffer.beginStroke(1f, 0f, 100L))
        // 未 end 直接开始新 stroke：旧的 active 先被提交，再为新 stroke 腾位置（丢弃最旧的 0）
        assertTrue(inkBuffer.beginStroke(2f, 0f, 200L))
        assertTrue(inkBuffer.endStroke())
        val ink = inkBuffer.snapshot()!!
        assertEquals(2, ink.strokes.size)
        assertEquals(1f, ink.strokes[0].points[0].x)
        assertEquals(2f, ink.strokes[1].points[0].x)
    }

    @Test
    fun `undo removes active stroke first then completed strokes`() {
        val inkBuffer = buffer(sampleMinDistancePx = 0f, sampleMinIntervalMs = 0L)
        assertTrue(inkBuffer.beginStroke(0f, 0f, 0L))
        assertTrue(inkBuffer.endStroke())
        assertTrue(inkBuffer.beginStroke(10f, 0f, 100L))
        assertTrue(inkBuffer.addPoint(11f, 0f, 110L))
        // 撤销当前正在写的 stroke
        assertTrue(inkBuffer.undo())
        assertEquals(1, inkBuffer.strokeCount)
        assertEquals(1, inkBuffer.pointCount)
        // 再撤销已完成 stroke
        assertTrue(inkBuffer.undo())
        assertFalse(inkBuffer.undo())
        assertEquals(0, inkBuffer.strokeCount)
        assertNull(inkBuffer.snapshot())
    }

    @Test
    fun `action cancel discards only the in-progress stroke`() {
        val inkBuffer = buffer(sampleMinDistancePx = 0f, sampleMinIntervalMs = 0L)
        assertTrue(inkBuffer.beginStroke(0f, 0f, 0L))
        assertTrue(inkBuffer.endStroke())
        assertTrue(inkBuffer.beginStroke(10f, 10f, 100L))
        assertTrue(inkBuffer.addPoint(12f, 12f, 120L))
        assertTrue(inkBuffer.cancelStroke())
        // 已完成的 stroke 保留，半截笔迹不进入识别/快照
        val ink = inkBuffer.snapshot()!!
        assertEquals(1, ink.strokes.size)
        assertEquals(0f, ink.strokes[0].points[0].x)
        assertEquals(1, inkBuffer.pointCount)
        assertFalse(inkBuffer.cancelStroke())
    }

    @Test
    fun `clear resets buffer and snapshot returns null`() {
        val inkBuffer = buffer()
        assertTrue(inkBuffer.beginStroke(0f, 0f, 0L))
        assertTrue(inkBuffer.addPoint(10f, 0f, 20L))
        assertTrue(inkBuffer.endStroke())
        inkBuffer.clear()
        assertEquals(0, inkBuffer.strokeCount)
        assertFalse(inkBuffer.hasInk)
        assertNull(inkBuffer.snapshot())
    }

    @Test
    fun `snapshot is immutable after further edits`() {
        val inkBuffer = buffer()
        assertTrue(inkBuffer.beginStroke(0f, 0f, 0L))
        assertTrue(inkBuffer.addPoint(10f, 0f, 20L))
        assertTrue(inkBuffer.endStroke())
        val snap = inkBuffer.snapshot()!!
        val firstStroke = snap.strokes[0]
        val pointX = firstStroke.points[0].x
        assertTrue(inkBuffer.beginStroke(50f, 50f, 100L))
        assertTrue(inkBuffer.addPoint(60f, 50f, 120L))
        assertTrue(inkBuffer.endStroke())
        inkBuffer.clear()
        assertEquals(1, snap.strokes.size)
        assertEquals(2, snap.strokes[0].points.size)
        assertEquals(pointX, snap.strokes[0].points[0].x)
    }

    @Test
    fun `invalid canvas size falls back to previous positive size`() {
        val inkBuffer = buffer()
        inkBuffer.updateCanvasSize(200f, 100f)
        inkBuffer.updateCanvasSize(Float.NaN, 50f)
        inkBuffer.updateCanvasSize(0f, 50f)
        inkBuffer.updateCanvasSize(-1f, -1f)
        assertTrue(inkBuffer.beginStroke(1f, 1f, 0L))
        assertTrue(inkBuffer.endStroke())
        val ink = inkBuffer.snapshot()!!
        assertEquals(200f, ink.width)
        assertEquals(100f, ink.height)
    }

    @Test
    fun `timestamps are monotonic and normalized per snapshot`() {
        val inkBuffer = buffer(sampleMinDistancePx = 0f, sampleMinIntervalMs = 0L)
        assertTrue(inkBuffer.beginStroke(0f, 0f, 500L))
        // 乱序时间被钳制到上一点时间，避免负增量
        assertTrue(inkBuffer.addPoint(5f, 0f, 400L))
        assertTrue(inkBuffer.endStroke())
        val ink = inkBuffer.snapshot()!!
        assertEquals(0L, ink.strokes[0].points[0].t)
        assertEquals(0L, ink.strokes[0].points[1].t)
    }

    @Test
    fun `render strokes includes active stroke for live drawing`() {
        val inkBuffer = buffer(sampleMinDistancePx = 0f, sampleMinIntervalMs = 0L)
        assertTrue(inkBuffer.beginStroke(0f, 0f, 0L))
        assertTrue(inkBuffer.addPoint(10f, 0f, 10L))
        val live = inkBuffer.renderingStrokes()
        assertEquals(1, live.size)
        assertEquals(2, live[0].size)
        assertTrue(inkBuffer.endStroke())
        assertEquals(1, inkBuffer.renderingStrokes().size)
    }

    @Test
    fun `snapshot has no language argument in public API`() {
        val methods = HandwritingInkBuffer::class.java.methods.filter { it.name == "snapshot" }
        assertEquals(1, methods.size)
        assertEquals(0, methods[0].parameterCount)
        val reference = AtomicReference<String>()
        reference.set(methods[0].returnType.name)
        assertTrue(reference.get().endsWith("HandwritingInk"))
    }
}
