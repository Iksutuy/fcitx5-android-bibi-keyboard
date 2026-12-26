/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 面板内安全键盘的自适应尺寸快照（像素与 sp）。
 *
 * 纯数据，不引用 Android 视图；由 [PhraseUnlockKeyboardSizing.compute] 依据当前可用高度/宽度
 * 按比例生成，供 [PhraseUnlockKeyboard] 布局与字号使用。
 *
 * @property rowHeightPx 单行按键参考高度（像素）；布局时行按权重铺满可用高度，该值用于字号/圆角等推导。
 * @property normalTextSizeSp 普通字符键字号（sp）。
 * @property specialTextSizeSp 功能键/模式键字号（sp）。
 * @property keyCornerRadiusPx 按键圆角（像素）。
 * @property keyBorderWidthPx 按键边框宽度（像素）。
 * @property keyboardPaddingPx 键盘四周内边距（像素）。
 * @property rowGapPx 行间距（像素）。
 * @property keyHorizontalMarginPx 每个按键左右外边距（像素），相邻两键间距为其两倍。
 * @property keyHorizontalPaddingPx 按键文字左右内边距（像素）。
 * @property keyVerticalPaddingPx 按键文字上下内边距（像素）。
 * @property degraded 可用高度低于舒适最小值，已回退为最小尺寸；页面需要用滚动兜底。
 */
data class PhraseUnlockKeyboardMetrics(
    val rowHeightPx: Int,
    val normalTextSizeSp: Float,
    val specialTextSizeSp: Float,
    val keyCornerRadiusPx: Float,
    val keyBorderWidthPx: Int,
    val keyboardPaddingPx: Int,
    val rowGapPx: Int,
    val keyHorizontalMarginPx: Int,
    val keyHorizontalPaddingPx: Int,
    val keyVerticalPaddingPx: Int,
    val degraded: Boolean,
)

/**
 * 面板内安全键盘的自适应尺寸计算（纯 JVM，可单测）。
 *
 * 行高、字号、内边距、圆角与间距都随当前可用高度按比例缩放，且各有可读/可点击的最小值。
 * 字号换算使用缩放后的密度（sp -> px），因此系统字体放大时最小行高同步增大，避免字符被上下裁切；
 * 高度低于 [minimumHeightPx] 时返回 `degraded = true` 的最小尺寸，由 [PhraseInlineUnlockUi] 的滚动
 * 容器承接，保证按键不重叠、不被裁切。圆角/外边距以主题按键配置为上限，视觉与现有键盘一致。
 */
object PhraseUnlockKeyboardSizing {

    /**
     * 默认/最大键盘行数（默认数字页与字母页 4 行；符号页为 3 行）。
     *
     * 作为 [minimumHeightPx]/[compute] 的默认值，实际调用应传入
     * [PhraseUnlockKeyboardLayout.rowCount] 得到的当前页行数。
     */
    const val ROW_COUNT = 4

    /** 普通字符键最小字号（sp）。 */
    const val MIN_NORMAL_TEXT_SIZE_SP = 12f

    /** 普通字符键最大字号（sp）。 */
    const val MAX_NORMAL_TEXT_SIZE_SP = 22f

    /** 功能键字号相对普通键的比例。 */
    const val SPECIAL_TEXT_SIZE_RATIO = 0.72f

    /** 功能键最小字号（sp）。 */
    const val MIN_SPECIAL_TEXT_SIZE_SP = 10f

    /** 功能键最大字号（sp）。 */
    const val MAX_SPECIAL_TEXT_SIZE_SP = 16f

    /** 普通键字号占行高的比例（按 sp 换算后的像素计）。 */
    const val ROW_HEIGHT_TEXT_RATIO = 0.45f

    /** 字体行高相对字号的保守放大系数（`includeFontPadding = false` 时防止上下裁切）。 */
    const val TEXT_LINE_HEIGHT_RATIO = 1.3f

    /** 圆角占行高的比例。 */
    const val KEY_CORNER_RADIUS_RATIO = 0.18f

    /** 圆角最小下限（dp）；主题圆角更小时按主题取 0。 */
    const val MIN_KEY_CORNER_RADIUS_DP = 2f

    /** 边框宽度占行高比例。 */
    const val KEY_BORDER_WIDTH_RATIO = 0.03f

    /** 边框宽度下限（dp）。 */
    const val MIN_KEY_BORDER_WIDTH_DP = 1f

    /** 边框宽度上限（dp）。 */
    const val MAX_KEY_BORDER_WIDTH_DP = 2f

    /** 键盘内边距占可用高度的比例。 */
    const val KEYBOARD_PADDING_RATIO = 0.025f

    /** 键盘内边距下限（dp）。 */
    const val MIN_KEYBOARD_PADDING_DP = 2f

    /** 键盘内边距上限（dp）。 */
    const val MAX_KEYBOARD_PADDING_DP = 6f

    /** 行间距占行高的比例。 */
    const val ROW_GAP_RATIO = 0.10f

    /** 行间距下限（dp）。 */
    const val MIN_ROW_GAP_DP = 2f

    /** 按键左右外边距占行高的比例。 */
    const val KEY_HORIZONTAL_MARGIN_RATIO = 0.07f

    /** 按键左右外边距下限（dp）。 */
    const val MIN_KEY_HORIZONTAL_MARGIN_DP = 2f

    /** 按键文字上下内边距占行高的比例。 */
    const val KEY_VERTICAL_PADDING_RATIO = 0.08f

    /** 按键文字上下内边距下限（dp）。 */
    const val MIN_KEY_VERTICAL_PADDING_DP = 2f

    /** 按键文字上下内边距上限（dp）。 */
    const val MAX_KEY_VERTICAL_PADDING_DP = 8f

    /** 按键文字左右内边距占行高的比例。 */
    const val KEY_HORIZONTAL_PADDING_RATIO = 0.06f

    /** 按键文字左右内边距下限（dp）。 */
    const val MIN_KEY_HORIZONTAL_PADDING_DP = 2f

    /** 按键文字左右内边距上限（dp）。 */
    const val MAX_KEY_HORIZONTAL_PADDING_DP = 6f

    /** 将 dp 转为至少 1px 的像素值。 */
    private fun dpToPx(dp: Float, density: Float): Int =
        max(1, (dp * density).roundToInt())

    /**
     * 最小行高（像素）：最小普通字号按行高系数折算，加上上下最小内边距。
     *
     * @param density 显示密度（dp -> px）。
     * @param scaledDensity 缩放后的密度（sp -> px）。
     * @return 不会裁切最小字号的单行高度（像素）。
     */
    fun minimumRowHeightPx(density: Float, scaledDensity: Float): Int {
        require(density > 0f && scaledDensity > 0f) { "density must be positive" }
        val textHeight = MIN_NORMAL_TEXT_SIZE_SP * scaledDensity * TEXT_LINE_HEIGHT_RATIO
        val verticalPadding = 2 * dpToPx(MIN_KEY_VERTICAL_PADDING_DP, density)
        return ceil(textHeight + verticalPadding).toInt()
    }

    /**
     * 最小行间距（像素），由 dp 下限按显示密度换算（与 [minimumHeightPx] 公式一致）。
     *
     * @param density 显示密度（dp -> px）。
     * @return 最小行间距（像素）。
     */
    fun minimumRowGapPx(density: Float): Int {
        require(density > 0f) { "density must be positive" }
        return dpToPx(MIN_ROW_GAP_DP, density)
    }

    /**
     * 键盘不裁切字符所需的最小高度（像素）：上下最小内边距 + 行间距 + 行数 × 最小行高。
     *
     * @param density 显示密度（dp -> px）。
     * @param scaledDensity 缩放后的密度（sp -> px）。
     * @param rowCount 行数。
     * @return 最小键盘高度（像素）。
     */
    fun minimumHeightPx(
        density: Float,
        scaledDensity: Float,
        rowCount: Int = ROW_COUNT,
    ): Int {
        require(density > 0f && scaledDensity > 0f) { "density must be positive" }
        require(rowCount > 0) { "rowCount must be positive" }
        val minPadding = dpToPx(MIN_KEYBOARD_PADDING_DP, density)
        val minRowGap = minimumRowGapPx(density)
        val rowHeight = minimumRowHeightPx(density, scaledDensity)
        return 2 * minPadding + (rowCount - 1) * minRowGap + rowCount * rowHeight
    }

    /**
     * 计算自适应尺寸。
     *
     * @param availableHeightPx 键盘可用高度（像素）。
     * @param density 显示密度（dp -> px）。
     * @param scaledDensity 缩放后的密度（sp -> px）。
     * @param templateCornerRadiusDp 主题按键圆角（dp），作为圆角上限。
     * @param templateKeyHorizontalMarginDp 主题按键水平外边距（dp），作为按键左右间距上限。
     * @param templateKeyVerticalMarginDp 主题按键垂直外边距（dp），作为行间距上限。
     * @param rowCount 行数。
     * @return 自适应尺寸；可用高度不足时 `degraded = true` 并返回最小尺寸。
     */
    fun compute(
        availableHeightPx: Int,
        density: Float,
        scaledDensity: Float,
        templateCornerRadiusDp: Int,
        templateKeyHorizontalMarginDp: Int,
        templateKeyVerticalMarginDp: Int,
        rowCount: Int = ROW_COUNT,
    ): PhraseUnlockKeyboardMetrics {
        require(density > 0f && scaledDensity > 0f) { "density must be positive" }
        require(rowCount > 0) { "rowCount must be positive" }
        val minHeight = minimumHeightPx(density, scaledDensity, rowCount)
        val minPadding = dpToPx(MIN_KEYBOARD_PADDING_DP, density)
        val minRowGap = minimumRowGapPx(density)
        val minRowHeight = minimumRowHeightPx(density, scaledDensity)

        var degraded = availableHeightPx < minHeight
        var padding = if (degraded) {
            minPadding
        } else {
            (availableHeightPx * KEYBOARD_PADDING_RATIO).roundToInt().coerceIn(
                minPadding,
                dpToPx(MAX_KEYBOARD_PADDING_DP, density),
            )
        }
        val estimatedRow = max(0, (availableHeightPx - 2 * padding) / rowCount)
        val maxRowGap = max(minRowGap, dpToPx(templateKeyVerticalMarginDp.toFloat(), density))
        var rowGap = if (degraded) {
            minRowGap
        } else {
            (estimatedRow * ROW_GAP_RATIO).roundToInt().coerceIn(minRowGap, maxRowGap)
        }
        val usable = availableHeightPx - 2 * padding - (rowCount - 1) * rowGap
        var rowHeight = if (usable > 0) usable / rowCount else 0
        if (rowHeight < minRowHeight) {
            // 高度刚好卡在最小值附近时比例参数可能把行高压到最小行高以下：整体回退到最小尺寸。
            degraded = true
            padding = minPadding
            rowGap = minRowGap
            rowHeight = minRowHeight
        }
        val scaledRowHeight = rowHeight / scaledDensity
        val normalTextSizeSp = (scaledRowHeight * ROW_HEIGHT_TEXT_RATIO)
            .coerceIn(MIN_NORMAL_TEXT_SIZE_SP, MAX_NORMAL_TEXT_SIZE_SP)
        val specialTextSizeSp = (normalTextSizeSp * SPECIAL_TEXT_SIZE_RATIO)
            .coerceIn(MIN_SPECIAL_TEXT_SIZE_SP, MAX_SPECIAL_TEXT_SIZE_SP)

        // 主题圆角允许为 0（直角键），因此这里不使用 dpToPx 的 1px 下限。
        val templateRadiusPx = max(0, (templateCornerRadiusDp * density).roundToInt())
        val minRadiusPx = min(dpToPx(MIN_KEY_CORNER_RADIUS_DP, density), templateRadiusPx)
        val cornerRadiusPx = (rowHeight * KEY_CORNER_RADIUS_RATIO)
            .coerceIn(minRadiusPx.toFloat(), templateRadiusPx.toFloat())

        val borderWidthPx = (rowHeight * KEY_BORDER_WIDTH_RATIO).roundToInt().coerceIn(
            dpToPx(MIN_KEY_BORDER_WIDTH_DP, density),
            dpToPx(MAX_KEY_BORDER_WIDTH_DP, density),
        )

        val minKeyHorizontalMargin = dpToPx(MIN_KEY_HORIZONTAL_MARGIN_DP, density)
        val maxKeyHorizontalMargin = max(
            minKeyHorizontalMargin,
            dpToPx(templateKeyHorizontalMarginDp.toFloat(), density),
        )
        val keyHorizontalMarginPx = if (degraded) {
            minKeyHorizontalMargin
        } else {
            (rowHeight * KEY_HORIZONTAL_MARGIN_RATIO).roundToInt()
                .coerceIn(minKeyHorizontalMargin, maxKeyHorizontalMargin)
        }

        val minKeyVerticalPadding = dpToPx(MIN_KEY_VERTICAL_PADDING_DP, density)
        // 预留实际文字行高后，上下内边距不能超过剩余空间的一半，确保任何缩放/取整下文字都不被裁切。
        val textHeightPx = normalTextSizeSp * scaledDensity * TEXT_LINE_HEIGHT_RATIO
        val maxVerticalPaddingByText = ((rowHeight - textHeightPx) / 2).toInt()
            .coerceAtLeast(minKeyVerticalPadding)
        val maxKeyVerticalPadding = min(
            dpToPx(MAX_KEY_VERTICAL_PADDING_DP, density),
            maxVerticalPaddingByText,
        ).coerceAtLeast(minKeyVerticalPadding)
        val keyVerticalPaddingPx = (rowHeight * KEY_VERTICAL_PADDING_RATIO).roundToInt()
            .coerceIn(minKeyVerticalPadding, maxKeyVerticalPadding)
        val keyHorizontalPaddingPx = (rowHeight * KEY_HORIZONTAL_PADDING_RATIO).roundToInt().coerceIn(
            dpToPx(MIN_KEY_HORIZONTAL_PADDING_DP, density),
            dpToPx(MAX_KEY_HORIZONTAL_PADDING_DP, density),
        )

        return PhraseUnlockKeyboardMetrics(
            rowHeightPx = rowHeight,
            normalTextSizeSp = normalTextSizeSp,
            specialTextSizeSp = specialTextSizeSp,
            keyCornerRadiusPx = cornerRadiusPx,
            keyBorderWidthPx = borderWidthPx,
            keyboardPaddingPx = padding,
            rowGapPx = rowGap,
            keyHorizontalMarginPx = keyHorizontalMarginPx,
            keyHorizontalPaddingPx = keyHorizontalPaddingPx,
            keyVerticalPaddingPx = keyVerticalPaddingPx,
            degraded = degraded,
        )
    }
}

/**
 * 面板内解锁页（滚动容器 + 键盘）的纯 JVM 高度分配。
 *
 * 面板高度由 IME 窗口高度决定；除键盘外的标题/操作/提示等占用称为 chrome。键盘高度取
 * `max(panelHeight - chromeHeight, minimumKeyboardHeight)`：
 * - 空间充足时键盘恰好铺满剩余高度，消除底部无意义空白；
 * - 空间不足时键盘保持最小可用高度（不裁切字符），内容超出面板后由滚动容器滚动查看。
 */
object PhraseInlineUnlockLayoutSizing {

    /**
     * 计算键盘应占高度（像素）。
     *
     * @param panelHeightPx 解锁页可用面板高度（像素）。
     * @param chromeHeightPx 除键盘本体外可见内容占用高度（像素，含各外边距与键盘上边距）。
     * @param minimumKeyboardHeightPx 键盘不裁切字符所需的最小高度（像素）。
     * @return 键盘高度（像素），不小于 [minimumKeyboardHeightPx]。
     */
    fun keyboardHeightPx(
        panelHeightPx: Int,
        chromeHeightPx: Int,
        minimumKeyboardHeightPx: Int,
    ): Int {
        require(minimumKeyboardHeightPx > 0) { "minimumKeyboardHeightPx must be positive" }
        val remaining = panelHeightPx - chromeHeightPx
        return max(remaining, minimumKeyboardHeightPx)
    }
}
