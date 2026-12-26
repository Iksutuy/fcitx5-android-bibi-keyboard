/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面板内安全键盘自适应尺寸计算（纯 JVM）测试。
 *
 * 覆盖：最小行高/最小键盘高度随字号缩放、空间充足时字号/行高随高度自适应并铺满可用高度、
 * 空间不足时降级为最小尺寸而不裁切字符、圆角受主题上限与比例共同约束、以及解锁页键盘高度
 * 分配（铺满剩余空间 / 不足时保持最小高度由滚动兜底）。
 */
class PhraseUnlockKeyboardMetricsTest {

    /** 以 density=3、fontScale=1 的常见情况计算像素尺寸。 */
    private fun compute(
        availableHeightDp: Int,
        density: Float = 3f,
        fontScale: Float = 1f,
        radiusDp: Int = 4,
        horizontalMarginDp: Int = 3,
        verticalMarginDp: Int = 7,
    ): PhraseUnlockKeyboardMetrics = PhraseUnlockKeyboardSizing.compute(
        availableHeightPx = (availableHeightDp * density).toInt(),
        density = density,
        scaledDensity = density * fontScale,
        templateCornerRadiusDp = radiusDp,
        templateKeyHorizontalMarginDp = horizontalMarginDp,
        templateKeyVerticalMarginDp = verticalMarginDp,
    )

    /** 断言给定尺寸下文字行高不会超过按键行高（含上下内边距）。 */
    private fun assertTextFits(m: PhraseUnlockKeyboardMetrics, scaledDensity: Float) {
        val required = PhraseUnlockKeyboardSizing.MIN_NORMAL_TEXT_SIZE_SP *
            scaledDensity * PhraseUnlockKeyboardSizing.TEXT_LINE_HEIGHT_RATIO +
            2 * m.keyVerticalPaddingPx
        assertTrue(
            "row height ${m.rowHeightPx}px must fit text requirement ${required}px",
            m.rowHeightPx >= required,
        )
    }

    /** 最小键盘高度与最小尺寸计算一致，字符不被裁切。 */
    @Test
    fun `minimum keyboard height matches minimal metrics`() {
        val minHeight = PhraseUnlockKeyboardSizing.minimumHeightPx(3f, 3f)
        val m = PhraseUnlockKeyboardSizing.compute(
            availableHeightPx = minHeight,
            density = 3f,
            scaledDensity = 3f,
            templateCornerRadiusDp = 4,
            templateKeyHorizontalMarginDp = 3,
            templateKeyVerticalMarginDp = 7,
        )
        assertTrue("exact minimum height must use minimal (degraded) metrics", m.degraded)
        assertEquals(PhraseUnlockKeyboardSizing.minimumRowHeightPx(3f, 3f), m.rowHeightPx)
        assertEquals(PhraseUnlockKeyboardSizing.MIN_NORMAL_TEXT_SIZE_SP, m.normalTextSizeSp, 0.001f)
        assertEquals(PhraseUnlockKeyboardSizing.MIN_SPECIAL_TEXT_SIZE_SP, m.specialTextSizeSp, 0.001f)
        val used = 2 * m.keyboardPaddingPx +
            (PhraseUnlockKeyboardSizing.ROW_COUNT - 1) * m.rowGapPx +
            PhraseUnlockKeyboardSizing.ROW_COUNT * m.rowHeightPx
        assertEquals(minHeight, used)
        assertTextFits(m, 3f)
    }

    /** 高度充足时字号/行高/内边距按比例放大，且按键总面积不超过可用高度（铺满不溢出）。 */
    @Test
    fun `tall panel scales keys with available height without overflow`() {
        val m = compute(availableHeightDp = 400)
        assertFalse(m.degraded)
        assertEquals(275, m.rowHeightPx)
        assertEquals(PhraseUnlockKeyboardSizing.MAX_NORMAL_TEXT_SIZE_SP, m.normalTextSizeSp, 0.001f)
        assertEquals(15.84f, m.specialTextSizeSp, 0.05f)
        assertEquals(18, m.keyboardPaddingPx)
        assertEquals(21, m.rowGapPx)
        assertEquals(9, m.keyHorizontalMarginPx)
        val used = 2 * m.keyboardPaddingPx +
            (PhraseUnlockKeyboardSizing.ROW_COUNT - 1) * m.rowGapPx +
            PhraseUnlockKeyboardSizing.ROW_COUNT * m.rowHeightPx
        assertTrue("used $used px must fit in 1200 px", used <= 1200)
        assertTextFits(m, 3f)
    }

    /** 略高于最小值的高度不降级、不裁切文字，并尽量用满可用高度。 */
    @Test
    fun `small sufficient height stays unclipped and fills panel`() {
        val m = compute(availableHeightDp = 100)
        assertFalse(m.degraded)
        val minRow = PhraseUnlockKeyboardSizing.minimumRowHeightPx(3f, 3f)
        assertTrue(m.rowHeightPx >= minRow)
        assertTrue(
            "text size must not fall below readable floor",
            m.normalTextSizeSp >= PhraseUnlockKeyboardSizing.MIN_NORMAL_TEXT_SIZE_SP,
        )
        assertTrue(m.specialTextSizeSp >= PhraseUnlockKeyboardSizing.MIN_SPECIAL_TEXT_SIZE_SP)
        val used = 2 * m.keyboardPaddingPx +
            (PhraseUnlockKeyboardSizing.ROW_COUNT - 1) * m.rowGapPx +
            PhraseUnlockKeyboardSizing.ROW_COUNT * m.rowHeightPx
        assertTrue("used $used px must fit in 300 px", used <= 300)
        assertTextFits(m, 3f)
    }

    /** 可用高度低于最小值时降级为最小尺寸（页面滚动兜底），字号不缩小到可读下限以下。 */
    @Test
    fun `insufficient height degrades to minimum instead of clipping text`() {
        val m = compute(availableHeightDp = 60)
        assertTrue(m.degraded)
        assertEquals(PhraseUnlockKeyboardSizing.minimumRowHeightPx(3f, 3f), m.rowHeightPx)
        assertEquals(PhraseUnlockKeyboardSizing.MIN_NORMAL_TEXT_SIZE_SP, m.normalTextSizeSp, 0.001f)
        assertEquals(PhraseUnlockKeyboardSizing.MIN_SPECIAL_TEXT_SIZE_SP, m.specialTextSizeSp, 0.001f)
        assertEquals(6, m.keyboardPaddingPx)
        assertEquals(6, m.rowGapPx)
        assertEquals(6, m.keyHorizontalMarginPx)
        val minHeight = PhraseUnlockKeyboardSizing.minimumHeightPx(3f, 3f)
        val used = 2 * m.keyboardPaddingPx +
            (PhraseUnlockKeyboardSizing.ROW_COUNT - 1) * m.rowGapPx +
            PhraseUnlockKeyboardSizing.ROW_COUNT * m.rowHeightPx
        assertEquals(minHeight, used)
        assertTrue("minimum content taller than 180 px panel should scroll", used > 180)
        assertTextFits(m, 3f)
    }

    /** 系统字体放大时最小行高/最小高度同步增大，文字仍不裁切。 */
    @Test
    fun `font scale grows minimum row height and keyboard minimum`() {
        val normalMin = PhraseUnlockKeyboardSizing.minimumHeightPx(3f, 3f)
        val largeMin = PhraseUnlockKeyboardSizing.minimumHeightPx(3f, 4.5f)
        assertTrue("fontScale 1.5 must require more height", largeMin > normalMin)
        assertTrue(
            "min row height for fontScale 1.5 must fit 12sp at 1.3x line height",
            PhraseUnlockKeyboardSizing.minimumRowHeightPx(3f, 4.5f) >= 12f * 4.5f * 1.3f,
        )
        val m = compute(availableHeightDp = 100, fontScale = 1.5f)
        assertTrue(m.degraded)
        assertEquals(83, m.rowHeightPx)
        assertEquals(12f, m.normalTextSizeSp, 0.001f)
        assertTextFits(m, 4.5f)
    }

    /** 圆角随行高按比例计算，并受主题圆角上限约束（主题为 0 时保持 0）。 */
    @Test
    fun `corner radius follows row height bounded by theme`() {
        val zero = compute(availableHeightDp = 400, radiusDp = 0)
        assertEquals(0f, zero.keyCornerRadiusPx, 0.001f)

        val default = compute(availableHeightDp = 400, radiusDp = 4)
        assertEquals(12f, default.keyCornerRadiusPx, 0.001f)

        val large = compute(availableHeightDp = 400, radiusDp = 12)
        assertEquals(36f, large.keyCornerRadiusPx, 0.001f)

        val small = compute(availableHeightDp = 100, radiusDp = 4)
        assertTrue("small keys must not exceed theme radius", small.keyCornerRadiusPx <= 12f)
        assertTrue(
            "small keys keep a visible minimum radius",
            small.keyCornerRadiusPx >= 6f,
        )
    }

    /** 更高可用高度下字号与行高单调不减（自适应方向正确）。 */
    @Test
    fun `text size and row height are monotonic in available height`() {
        val heights = listOf(60, 80, 100, 140, 200, 400)
        val metrics = heights.map { compute(availableHeightDp = it) }
        metrics.zipWithNext { lower, higher ->
            assertTrue(higher.rowHeightPx >= lower.rowHeightPx)
            assertTrue(higher.normalTextSizeSp >= lower.normalTextSizeSp)
            assertTrue(higher.specialTextSizeSp >= lower.specialTextSizeSp)
        }
    }

    /** 行数变化时最小高度按真实公式（每增一行增加一个行高 + 一个行间距）线性增长。 */
    @Test
    fun `minimum height scales with row count`() {
        val density = 3f
        val scaledDensity = 3f
        val rowHeight = PhraseUnlockKeyboardSizing.minimumRowHeightPx(density, scaledDensity)
        val rowGap = PhraseUnlockKeyboardSizing.minimumRowGapPx(density)
        val three = PhraseUnlockKeyboardSizing.minimumHeightPx(density, scaledDensity, rowCount = 3)
        val four = PhraseUnlockKeyboardSizing.minimumHeightPx(density, scaledDensity, rowCount = 4)
        val five = PhraseUnlockKeyboardSizing.minimumHeightPx(density, scaledDensity, rowCount = 5)
        assertEquals("one extra row adds row height plus row gap", rowHeight + rowGap, five - four)
        assertEquals("row count growth must stay linear", 2 * (rowHeight + rowGap), five - three)
    }

    /** 空间充足时键盘恰好铺满剩余面板高度（消除底部空白）。 */
    @Test
    fun `keyboard height fills remaining panel height`() {
        assertEquals(
            360,
            PhraseInlineUnlockLayoutSizing.keyboardHeightPx(
                panelHeightPx = 600,
                chromeHeightPx = 240,
                minimumKeyboardHeightPx = 180,
            ),
        )
    }

    /** 空间不足时键盘保持最小高度，由外层滚动容器承接（不压缩、不裁切）。 */
    @Test
    fun `keyboard keeps minimum height when panel is too small`() {
        assertEquals(
            180,
            PhraseInlineUnlockLayoutSizing.keyboardHeightPx(
                panelHeightPx = 300,
                chromeHeightPx = 240,
                minimumKeyboardHeightPx = 180,
            ),
        )
        assertEquals(
            180,
            PhraseInlineUnlockLayoutSizing.keyboardHeightPx(
                panelHeightPx = 420,
                chromeHeightPx = 240,
                minimumKeyboardHeightPx = 180,
            ),
        )
        assertEquals(
            180,
            PhraseInlineUnlockLayoutSizing.keyboardHeightPx(
                panelHeightPx = 0,
                chromeHeightPx = 500,
                minimumKeyboardHeightPx = 180,
            ),
        )
    }

    /** 最小键盘高度非正数是调用方错误，必须快速失败。 */
    @Test(expected = IllegalArgumentException::class)
    fun `non positive minimum keyboard height is rejected`() {
        PhraseInlineUnlockLayoutSizing.keyboardHeightPx(600, 240, 0)
    }
}
