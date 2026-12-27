/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import androidx.annotation.ColorInt
import org.fcitx.fcitx5.android.data.theme.Theme

/**
 * IME 内新增常用语浮层使用的键盘主题配色映射。
 *
 * 所有颜色都来自当前键盘 [Theme]，不包含硬编码色值；浮层只负责把这些角色应用到卡片、
 * 只读字段、按钮、分组 chip 与错误提示，视觉风格与键盘本体保持一致。
 *
 * @property cardBackground 卡片背景：键盘本体底色。
 * @property cardBorder 卡片描边：键盘按键阴影/边框色。
 * @property cardBorderEnabled 是否绘制卡片描边（跟随键盘 keyBorder 设置）。
 * @property fieldBackground 输入框背景：普通按键底色。
 * @property fieldStroke 输入框描边：键盘分隔线。
 * @property fieldText 输入框文字：按键文字色。
 * @property fieldHint 输入框 hint：次要按键文字色。
 * @property titleText 标题文字色。
 * @property labelText 字段标签文字色。
 * @property accentBackground 主按钮背景：强调按键底色。
 * @property accentText 主按钮文字：强调按键文字色。
 * @property secondaryBackground 次按钮背景：普通按键底色。
 * @property secondaryText 次按钮文字：普通按键文字色。
 * @property popupBackground 下拉弹层背景：候选/弹窗背景色。
 * @property popupText 下拉弹层文字：弹窗文字色。
 * @property errorText 错误提示文字色：强调按键底色。
 * @property ripple 按压高亮色：键盘按键按压高亮。
 * @property keyRadiusDp 卡片/控件圆角（dp）：跟随键盘 keyRadius 设置。
 */
data class PhraseDialogPalette(
    @ColorInt val cardBackground: Int,
    @ColorInt val cardBorder: Int,
    val cardBorderEnabled: Boolean,
    @ColorInt val fieldBackground: Int,
    @ColorInt val fieldStroke: Int,
    @ColorInt val fieldText: Int,
    @ColorInt val fieldHint: Int,
    @ColorInt val titleText: Int,
    @ColorInt val labelText: Int,
    @ColorInt val accentBackground: Int,
    @ColorInt val accentText: Int,
    @ColorInt val secondaryBackground: Int,
    @ColorInt val secondaryText: Int,
    @ColorInt val popupBackground: Int,
    @ColorInt val popupText: Int,
    @ColorInt val errorText: Int,
    @ColorInt val ripple: Int,
    val keyRadiusDp: Int,
)

/** 新增常用语浮窗的主题映射工具（纯函数，便于 JVM 单元测试）。 */
object PhraseDialogStyle {

    /**
     * 把键盘主题映射为浮窗配色。
     *
     * @param theme 当前键盘主题（调用方传入 [org.fcitx.fcitx5.android.data.theme.ThemeManager.activeTheme]）。
     * @param keyRadiusDp 键盘圆角偏好（dp）。
     * @param keyBorder 键盘是否开启描边偏好。
     * @return 浮窗配色。
     */
    fun palette(theme: Theme, keyRadiusDp: Int, keyBorder: Boolean): PhraseDialogPalette =
        PhraseDialogPalette(
            cardBackground = theme.keyboardColor,
            cardBorder = theme.keyShadowColor,
            cardBorderEnabled = keyBorder,
            fieldBackground = theme.keyBackgroundColor,
            fieldStroke = theme.dividerColor,
            fieldText = theme.keyTextColor,
            fieldHint = theme.altKeyTextColor,
            titleText = theme.keyTextColor,
            labelText = theme.keyTextColor,
            accentBackground = theme.accentKeyBackgroundColor,
            accentText = theme.accentKeyTextColor,
            secondaryBackground = theme.keyBackgroundColor,
            secondaryText = theme.keyTextColor,
            popupBackground = theme.popupBackgroundColor,
            popupText = theme.popupTextColor,
            errorText = theme.accentKeyBackgroundColor,
            ripple = theme.keyPressHighlightColor,
            keyRadiusDp = keyRadiusDp,
        )
}
