/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.utils.pressHighlightDrawable
import splitties.views.dsl.core.Ui

/**
 * 面板内安全键盘视图（自包含，不接入输入法输入连接）。
 *
 * 按键只回调 [PhraseInlineUnlockUi] 注入的字符/退格/确认/取消处理函数，不向当前应用提交任何
 * 文本、不弹出系统输入法、不离开 IME 窗口。字符集与布局由 [PhraseUnlockKeyboardLayout] 定义
 * （仅可打印非空白 ASCII；非 ASCII 密码使用“完整解锁页”出口）；颜色/边框/圆角/字号全部来自
 * [Theme]、主题按键配置（`ThemeManager.prefs` 的圆角与按键边距）以及 [PhraseUnlockKeyboardSizing]
 * 按当前可用高度计算的自适应尺寸，特殊键文案来自双语字符串资源。
 *
 * 自适应：根视图在尺寸变化（IME 键盘高度设置、旋转、分屏）时重新计算 [PhraseUnlockKeyboardMetrics]，
 * 行高、字号、内边距、圆角与间距按比例缩放并带可读最小值；按键文字使用 [AutoScaleTextView]
 * 等比缩放以适配较长的功能键文案，避免字符被裁切。初始页与 reset() 均回到
 * [PhraseUnlockKeyboardLayout.DEFAULT_MODE]（数字页），字母/符号页通过切页键切换。
 *
 * @param ctx 上下文。
 * @param theme 当前主题（背景、按键、强调色与文字色）。
 * @param onCharacter 字符键回调。
 * @param onBackspace 退格键回调。
 * @param onConfirm 确认键回调（仅 [confirmEnabled] 为 true 时触发）。
 * @param onCancel 取消键回调。
 */
class PhraseUnlockKeyboard(
    override val ctx: Context,
    private val theme: Theme,
    private val onCharacter: (Char) -> Unit,
    private val onBackspace: () -> Unit,
    private val onConfirm: () -> Unit,
    private val onCancel: () -> Unit,
) : Ui {

    private companion object {
        /** 禁用按键透明度。 */
        const val DISABLED_ALPHA = 0.4f
    }

    /** 当前字符页（默认数字页，由布局常量统一约定）。 */
    private var mode: PhraseUnlockKeyboardMode = PhraseUnlockKeyboardLayout.DEFAULT_MODE

    /**
     * 当前字符页的实际按键行数（字母/数字页 4 行，符号页 3 行）。
     *
     * 供外层 UI 按当前页计算最小键盘高度，避免符号页被按 4 行高估。
     */
    val currentRowCount: Int
        get() = PhraseUnlockKeyboardLayout.rowCount(mode)

    /** 字符页切换回调（切页后触发，外层 UI 用于重新分配键盘高度）。 */
    var onModeChanged: (() -> Unit)? = null

    /** 字母页是否处于 Shift 状态（输入一个字母后自动复位）。 */
    private var shifted: Boolean = false

    /** 字符/退格/Shift/切页键是否可点击。 */
    private var typingEnabled: Boolean = true

    /** 确认键是否可点击。 */
    private var confirmEnabled: Boolean = false

    /** 确认键文案（解锁 / 设置并解锁）。 */
    private var confirmLabelRes: Int = R.string.phrase_unlock

    /** 当前自适应尺寸；首次布局前为 null，由 [ensureMetrics] 提供最小尺寸兜底。 */
    private var metrics: PhraseUnlockKeyboardMetrics? = null

    /** 已创建的行容器与按键视图，用于尺寸变化/启用状态更新。 */
    private val rowViews = mutableListOf<LinearLayout>()
    private val keyViews = mutableListOf<Pair<AutoScaleTextView, PhraseUnlockKey>>()

    /** 行容器：竖直填满键盘区域。 */
    private val rowsContainer = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
    }

    override val root: View = object : LinearLayout(ctx) {
        init {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.keyboardColor)
            // 消费触摸事件，避免点击穿透到面板/输入视图手势区域。
            isClickable = true
        }

        /**
         * 可用高度/宽度变化时重新计算自适应尺寸并刷新全部按键。
         *
         * @param w 新宽度（像素）。
         * @param h 新高度（像素）。
         * @param oldw 旧宽度（像素）。
         * @param oldh 旧高度（像素）。
         */
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (h > 0) {
                metrics = computeMetrics(h)
                applyMetrics()
            }
        }
    }.apply {
        addView(
            rowsContainer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    init {
        rebuild()
    }

    /** 回到默认数字页并取消 Shift（进入新的解锁页/切换分组时调用）。 */
    fun reset() {
        val modeChanged = mode != PhraseUnlockKeyboardLayout.DEFAULT_MODE
        mode = PhraseUnlockKeyboardLayout.DEFAULT_MODE
        shifted = false
        rebuild()
        if (modeChanged) {
            onModeChanged?.invoke()
        }
    }

    /**
     * 设置确认键文案。
     *
     * @param labelRes 字符串资源 id（`phrase_unlock` 或 `phrase_password_set_and_unlock`）。
     */
    fun setConfirmLabel(@StringRes labelRes: Int) {
        if (confirmLabelRes == labelRes) return
        confirmLabelRes = labelRes
        rebuild()
    }

    /**
     * 控制字符/退格/Shift/切页键的可用性（提交中、冷却中禁用）。
     *
     * @param enabled true 表示可输入。
     */
    fun setTypingEnabled(enabled: Boolean) {
        if (typingEnabled == enabled) return
        typingEnabled = enabled
        applyEnabledState()
    }

    /**
     * 控制确认键可用性（空输入、不足 4 位、提交中、冷却中禁用）。
     *
     * @param enabled true 表示可提交。
     */
    fun setConfirmEnabled(enabled: Boolean) {
        if (confirmEnabled == enabled) return
        confirmEnabled = enabled
        applyEnabledState()
    }

    /**
     * 读取缩放后的密度（1sp 对应像素），用 `TypedValue.applyDimension` 兼容系统字体缩放。
     *
     * @return sp -> px 的换算系数。
     */
    private fun scaledDensity(): Float {
        val dm = ctx.resources.displayMetrics
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, dm)
            .coerceAtLeast(dm.density)
    }

    /**
     * 按给定高度计算自适应尺寸；圆角/边距上限读取主题按键配置（与现有键盘视觉一致）。
     *
     * @param heightPx 键盘可用高度（像素）。
     * @return 自适应尺寸。
     */
    private fun computeMetrics(heightPx: Int): PhraseUnlockKeyboardMetrics {
        val dm = ctx.resources.displayMetrics
        val prefs = ThemeManager.prefs
        val landscape = ctx.resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        val horizontalMarginDp = if (landscape) {
            prefs.keyHorizontalMarginLandscape.getValue()
        } else {
            prefs.keyHorizontalMargin.getValue()
        }
        val verticalMarginDp = if (landscape) {
            prefs.keyVerticalMarginLandscape.getValue()
        } else {
            prefs.keyVerticalMargin.getValue()
        }
        return PhraseUnlockKeyboardSizing.compute(
            availableHeightPx = heightPx,
            density = dm.density,
            scaledDensity = scaledDensity(),
            templateCornerRadiusDp = prefs.keyRadius.getValue(),
            templateKeyHorizontalMarginDp = horizontalMarginDp,
            templateKeyVerticalMarginDp = verticalMarginDp,
            rowCount = PhraseUnlockKeyboardLayout.rowCount(mode),
        )
    }

    /**
     * 首次布局前用最小高度计算兜底尺寸；已有真实布局尺寸后直接返回缓存。
     *
     * @return 当前生效的自适应尺寸。
     */
    private fun ensureMetrics(): PhraseUnlockKeyboardMetrics {
        metrics?.let { return it }
        val dm = ctx.resources.displayMetrics
        val minHeight = PhraseUnlockKeyboardSizing.minimumHeightPx(
            density = dm.density,
            scaledDensity = scaledDensity(),
            rowCount = PhraseUnlockKeyboardLayout.rowCount(mode),
        )
        return computeMetrics(minHeight).also { metrics = it }
    }

    /**
     * 取指定按键在当前尺寸下的字号（字符键用普通字号，其余用功能键字号）。
     *
     * @param key 按键模型。
     * @param metrics 当前自适应尺寸。
     * @return 字号（sp）。
     */
    private fun textSizeFor(key: PhraseUnlockKey, metrics: PhraseUnlockKeyboardMetrics): Float =
        if (key is PhraseUnlockKey.Glyph) metrics.normalTextSizeSp else metrics.specialTextSizeSp

    /** 按当前模式/Shift/文案重建全部按键行，并应用当前自适应尺寸。 */
    private fun rebuild() {
        rowsContainer.removeAllViews()
        rowViews.clear()
        keyViews.clear()
        // 切页（Symbols 3 行 vs 字母/数字 4 行）或重置后必须按当前页行数重算，
        // 不能沿用上一页的缓存尺寸；首次构建 root.height 为 0 时由 ensureMetrics 兜底。
        metrics = root.height.takeIf { it > 0 }?.let { computeMetrics(it) }
        val current = ensureMetrics()
        val rows = PhraseUnlockKeyboardLayout.rows(mode)
        rows.forEachIndexed { rowIndex, keys ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            keys.forEach { key ->
                val view = createKeyView(key, current)
                keyViews += view to key
                val params = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    1f,
                )
                row.addView(view, params)
            }
            rowViews += row
            val rowParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ).apply {
                topMargin = if (rowIndex == 0) 0 else current.rowGapPx
            }
            rowsContainer.addView(row, rowParams)
        }
        applyEnabledState()
        applyMetrics()
    }

    /** 按键样式（纯数据，避免多处重复 when 分支赋值）。 */
    private data class KeyStyle(
        val label: String,
        val background: Int,
        val foreground: Int,
    )

    /**
     * 计算按键的文案与主题颜色。
     *
     * @param key 按键模型。
     * @return 样式。
     */
    private fun styleFor(key: PhraseUnlockKey): KeyStyle = when (key) {
        is PhraseUnlockKey.Glyph -> KeyStyle(
            label = key.output(shifted).toString(),
            background = theme.keyBackgroundColor,
            foreground = theme.keyTextColor,
        )

        PhraseUnlockKey.Shift -> KeyStyle(
            label = ctx.getString(R.string.phrase_inline_key_shift),
            background = if (shifted) theme.accentKeyBackgroundColor else theme.altKeyBackgroundColor,
            foreground = if (shifted) theme.accentKeyTextColor else theme.altKeyTextColor,
        )

        PhraseUnlockKey.Backspace -> KeyStyle(
            label = ctx.getString(R.string.phrase_inline_key_backspace),
            background = theme.altKeyBackgroundColor,
            foreground = theme.altKeyTextColor,
        )

        is PhraseUnlockKey.SwitchMode -> KeyStyle(
            label = ctx.getString(
                when (key.mode) {
                    PhraseUnlockKeyboardMode.Letters -> R.string.phrase_inline_key_letters
                    PhraseUnlockKeyboardMode.Digits -> R.string.phrase_inline_key_digits
                    PhraseUnlockKeyboardMode.Symbols -> R.string.phrase_inline_key_symbols
                }
            ),
            background = theme.altKeyBackgroundColor,
            foreground = theme.altKeyTextColor,
        )

        PhraseUnlockKey.Cancel -> KeyStyle(
            label = ctx.getString(R.string.phrase_cancel),
            background = theme.altKeyBackgroundColor,
            foreground = theme.altKeyTextColor,
        )

        PhraseUnlockKey.Confirm -> KeyStyle(
            label = ctx.getString(confirmLabelRes),
            background = theme.accentKeyBackgroundColor,
            foreground = theme.accentKeyTextColor,
        )
    }

    /**
     * 创建单个按键视图；字号/内边距/圆角/边框取自自适应尺寸，文字使用等比缩放避免长文案裁切。
     *
     * @param key 按键模型。
     * @param metrics 当前自适应尺寸。
     * @return 主题化的可点击键。
     */
    private fun createKeyView(
        key: PhraseUnlockKey,
        metrics: PhraseUnlockKeyboardMetrics,
    ): AutoScaleTextView {
        val style = styleFor(key)
        return AutoScaleTextView(ctx).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
            scaleMode = AutoScaleTextView.Mode.Proportional
            isClickable = true
            isFocusable = false
            text = style.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeFor(key, metrics))
            setTextColor(style.foreground)
            setPadding(
                metrics.keyHorizontalPaddingPx,
                metrics.keyVerticalPaddingPx,
                metrics.keyHorizontalPaddingPx,
                metrics.keyVerticalPaddingPx,
            )
            background = GradientDrawable().apply {
                cornerRadius = metrics.keyCornerRadiusPx
                setColor(style.background)
                // 主题边框（dividerColor）提升按键边界识别度，浅色/深色主题均由 Theme 决定。
                setStroke(metrics.keyBorderWidthPx, theme.dividerColor)
            }
            foreground = pressHighlightDrawable(theme.keyPressHighlightColor)
            setOnClickListener { handleKey(key) }
        }
    }

    /** 将当前自适应尺寸应用到键盘内边距、行间距、按键边距/字号/内边距/圆角/边框。 */
    private fun applyMetrics() {
        val current = ensureMetrics()
        root.setPadding(
            current.keyboardPaddingPx,
            current.keyboardPaddingPx,
            current.keyboardPaddingPx,
            current.keyboardPaddingPx,
        )
        rowViews.forEachIndexed { index, row ->
            val params = row.layoutParams as? LinearLayout.LayoutParams ?: return@forEachIndexed
            val topMargin = if (index == 0) 0 else current.rowGapPx
            if (params.topMargin != topMargin) {
                params.topMargin = topMargin
                row.layoutParams = params
            }
        }
        keyViews.forEach { (view, key) ->
            val params = view.layoutParams as? LinearLayout.LayoutParams
            if (params != null &&
                (params.leftMargin != current.keyHorizontalMarginPx ||
                    params.rightMargin != current.keyHorizontalMarginPx)
            ) {
                params.leftMargin = current.keyHorizontalMarginPx
                params.rightMargin = current.keyHorizontalMarginPx
                view.layoutParams = params
            }
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeFor(key, current))
            view.setPadding(
                current.keyHorizontalPaddingPx,
                current.keyVerticalPaddingPx,
                current.keyHorizontalPaddingPx,
                current.keyVerticalPaddingPx,
            )
            (view.background as? GradientDrawable)?.apply {
                cornerRadius = current.keyCornerRadiusPx
                setStroke(current.keyBorderWidthPx, theme.dividerColor)
            }
        }
    }

    /** 根据 typingEnabled/confirmEnabled 更新每个按键的可用状态与透明度。 */
    private fun applyEnabledState() {
        keyViews.forEach { (view, key) ->
            val enabled = when (key) {
                PhraseUnlockKey.Cancel -> true
                PhraseUnlockKey.Confirm -> confirmEnabled
                else -> typingEnabled
            }
            view.isEnabled = enabled
            view.alpha = if (enabled) 1f else DISABLED_ALPHA
        }
    }

    /**
     * 处理按键点击；只在本地状态/回调内生效，不触碰输入连接。
     *
     * @param key 被点击的按键。
     */
    private fun handleKey(key: PhraseUnlockKey) {
        when (key) {
            is PhraseUnlockKey.Glyph -> {
                if (!typingEnabled) return
                onCharacter(key.output(shifted))
                if (shifted) {
                    shifted = false
                    rebuild()
                }
            }

            PhraseUnlockKey.Shift -> {
                if (!typingEnabled) return
                shifted = !shifted
                rebuild()
            }

            PhraseUnlockKey.Backspace -> {
                if (!typingEnabled) return
                onBackspace()
            }

            is PhraseUnlockKey.SwitchMode -> {
                if (!typingEnabled) return
                if (mode != key.mode) {
                    mode = key.mode
                    shifted = false
                    rebuild()
                    onModeChanged?.invoke()
                }
            }

            PhraseUnlockKey.Cancel -> onCancel()

            PhraseUnlockKey.Confirm -> if (confirmEnabled) onConfirm()
        }
    }
}
