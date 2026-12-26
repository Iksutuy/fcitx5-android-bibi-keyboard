/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.utils.pressHighlightDrawable
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.setPaddingDp

/**
 * 面板内安全键盘视图（自包含，不接入输入法输入连接）。
 *
 * 按键只回调 [PhraseInlineUnlockUi] 注入的字符/退格/确认/取消处理函数，不向当前应用提交任何
 * 文本、不弹出系统输入法、不离开 IME 窗口。字符集与布局由 [PhraseUnlockKeyboardLayout] 定义
 * （仅可打印非空白 ASCII；非 ASCII 密码使用“完整解锁页”出口）；颜色/边框/圆角/字号全部来自
 * [Theme] 与常量，特殊键文案来自双语字符串资源。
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
        /** 普通字符键字号（sp）。 */
        const val KEY_TEXT_SIZE_SP = 18f

        /** 功能键/模式键字号（sp）。 */
        const val SPECIAL_KEY_TEXT_SIZE_SP = 13f

        /** 按键圆角（dp），与常用语标签页圆角风格一致。 */
        const val KEY_CORNER_RADIUS_DP = 6

        /** 按键主题边框宽度（dp）；颜色取自主题 dividerColor。 */
        const val KEY_BORDER_WIDTH_DP = 1

        /** 按键左右间距（dp）。 */
        const val KEY_GAP_DP = 3

        /** 行间距（dp）。 */
        const val ROW_GAP_DP = 4

        /** 键盘内边距（dp）。 */
        const val KEYBOARD_PADDING_DP = 4

        /** 禁用按键透明度。 */
        const val DISABLED_ALPHA = 0.4f
    }

    /** 当前字符页。 */
    private var mode: PhraseUnlockKeyboardMode = PhraseUnlockKeyboardMode.Letters

    /** 字母页是否处于 Shift 状态（输入一个字母后自动复位）。 */
    private var shifted: Boolean = false

    /** 字符/退格/Shift/切页键是否可点击。 */
    private var typingEnabled: Boolean = true

    /** 确认键是否可点击。 */
    private var confirmEnabled: Boolean = false

    /** 确认键文案（解锁 / 设置并解锁）。 */
    private var confirmLabelRes: Int = R.string.phrase_unlock

    /** 已创建按键视图与模型，用于切换启用状态。 */
    private val keyViews = mutableListOf<Pair<TextView, PhraseUnlockKey>>()

    /** 行容器：竖直填满键盘区域。 */
    private val rowsContainer = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
    }

    override val root: View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(theme.keyboardColor)
        setPaddingDp(
            KEYBOARD_PADDING_DP,
            KEYBOARD_PADDING_DP,
            KEYBOARD_PADDING_DP,
            KEYBOARD_PADDING_DP,
        )
        // 消费触摸事件，避免点击穿透到面板/输入视图手势区域。
        isClickable = true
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

    /** 回到字母页并取消 Shift（进入新的解锁页/切换分组时调用）。 */
    fun reset() {
        mode = PhraseUnlockKeyboardMode.Letters
        shifted = false
        rebuild()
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

    /** 按当前模式/Shift/文案重建全部按键行。 */
    private fun rebuild() {
        rowsContainer.removeAllViews()
        keyViews.clear()
        val rows = PhraseUnlockKeyboardLayout.rows(mode)
        rows.forEachIndexed { rowIndex, keys ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            keys.forEach { key ->
                val view = createKeyView(key)
                keyViews += view to key
                val params = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    1f,
                ).apply {
                    leftMargin = ctx.dp(KEY_GAP_DP)
                    rightMargin = ctx.dp(KEY_GAP_DP)
                }
                row.addView(view, params)
            }
            val rowParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ).apply {
                topMargin = if (rowIndex == 0) 0 else ctx.dp(ROW_GAP_DP)
            }
            rowsContainer.addView(row, rowParams)
        }
        applyEnabledState()
    }

    /** 按键样式（纯数据，避免多处重复 when 分支赋值）。 */
    private data class KeyStyle(
        val label: String,
        val background: Int,
        val foreground: Int,
        val textSizeSp: Float,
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
            textSizeSp = KEY_TEXT_SIZE_SP,
        )

        PhraseUnlockKey.Shift -> KeyStyle(
            label = ctx.getString(R.string.phrase_inline_key_shift),
            background = if (shifted) theme.accentKeyBackgroundColor else theme.altKeyBackgroundColor,
            foreground = if (shifted) theme.accentKeyTextColor else theme.altKeyTextColor,
            textSizeSp = SPECIAL_KEY_TEXT_SIZE_SP,
        )

        PhraseUnlockKey.Backspace -> KeyStyle(
            label = ctx.getString(R.string.phrase_inline_key_backspace),
            background = theme.altKeyBackgroundColor,
            foreground = theme.altKeyTextColor,
            textSizeSp = SPECIAL_KEY_TEXT_SIZE_SP,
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
            textSizeSp = SPECIAL_KEY_TEXT_SIZE_SP,
        )

        PhraseUnlockKey.Cancel -> KeyStyle(
            label = ctx.getString(R.string.phrase_cancel),
            background = theme.altKeyBackgroundColor,
            foreground = theme.altKeyTextColor,
            textSizeSp = SPECIAL_KEY_TEXT_SIZE_SP,
        )

        PhraseUnlockKey.Confirm -> KeyStyle(
            label = ctx.getString(confirmLabelRes),
            background = theme.accentKeyBackgroundColor,
            foreground = theme.accentKeyTextColor,
            textSizeSp = SPECIAL_KEY_TEXT_SIZE_SP,
        )
    }

    /**
     * 创建单个按键视图。
     *
     * @param key 按键模型。
     * @return 主题化的可点击键。
     */
    private fun createKeyView(key: PhraseUnlockKey): TextView {
        val style = styleFor(key)
        return TextView(ctx).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
            isClickable = true
            isFocusable = false
            text = style.label
            textSize = style.textSizeSp
            setTextColor(style.foreground)
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(KEY_CORNER_RADIUS_DP).toFloat()
                setColor(style.background)
                // 主题边框（dividerColor）提升按键边界识别度，浅色/深色主题均由 Theme 决定。
                setStroke(ctx.dp(KEY_BORDER_WIDTH_DP), theme.dividerColor)
            }
            foreground = pressHighlightDrawable(theme.keyPressHighlightColor)
            setOnClickListener { handleKey(key) }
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
                }
            }

            PhraseUnlockKey.Cancel -> onCancel()

            PhraseUnlockKey.Confirm -> if (confirmEnabled) onConfirm()
        }
    }
}
