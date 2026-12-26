/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * 物理键盘按键在面板内解锁页中的语义动作（纯数据，JVM 可测）。
 */
sealed interface PhraseInlineHardwareAction {
    /**
     * 输入一个可打印非空白 ASCII 字符。
     *
     * @property char 输入字符。
     */
    data class Input(val char: Char) : PhraseInlineHardwareAction

    /** 退格。 */
    data object Backspace : PhraseInlineHardwareAction

    /** 确认/提交（Enter）。 */
    data object Submit : PhraseInlineHardwareAction

    /** 仅消费、不产生动作（修饰键/非 ASCII/空白/重复/按键抬起等）。 */
    data object Consume : PhraseInlineHardwareAction
}

/**
 * 面板内解锁物理键盘路由策略（纯 JVM，无 Android 依赖）。
 *
 * 内联解锁激活期间，IME 服务会把所有物理按键先交给解锁页处理并消费，绝不转发到宿主应用/
 * 输入连接。仅当按键为 ACTION_DOWN 且面板内密码输入可用时：
 * - 退格键 → [PhraseInlineHardwareAction.Backspace]；
 * - 回车键 → [PhraseInlineHardwareAction.Submit]；
 * - 可打印非空白 ASCII（0x21..0x7E，含 Shift 后的大写/符号）→ [PhraseInlineHardwareAction.Input]；
 * - 其余（空白、非 ASCII、修饰键、按键抬起、仅指纹/Opening/Failed 状态）→ 消费但不动作。
 *
 * 非 ASCII 密码无法由物理/面板键盘在此输入，需使用解锁页的“完整解锁页”出口或指纹。
 */
object PhraseInlineUnlockHardwareInputPolicy {

    /** 可打印非空白 ASCII 下限（'!'）。 */
    private const val PRINTABLE_ASCII_MIN = 0x21

    /** 可打印非空白 ASCII 上限（'~'）。 */
    private const val PRINTABLE_ASCII_MAX = 0x7E

    /**
     * 解析一次物理按键事件为解锁页动作。
     *
     * @param isActionDown 是否为 ACTION_DOWN（抬起/长按重复事件仅消费）。
     * @param isBackspaceKey 是否为 DEL/FORWARD_DEL 键。
     * @param isSubmitKey 是否为 ENTER/NUMPAD_ENTER 键。
     * @param unicodeChar 按键产生的 Unicode 码点（已含 Shift 等修饰；无字符为 0）。
     * @param passwordEntryEnabled 当前状态是否允许面板内密码输入（仅指纹/Opening/Failed 为 false）。
     * @return 语义动作；任何情况下按键都应被 IME 服务消费。
     */
    fun resolve(
        isActionDown: Boolean,
        isBackspaceKey: Boolean,
        isSubmitKey: Boolean,
        unicodeChar: Int,
        passwordEntryEnabled: Boolean,
    ): PhraseInlineHardwareAction {
        if (!isActionDown || !passwordEntryEnabled) return PhraseInlineHardwareAction.Consume
        if (isBackspaceKey) return PhraseInlineHardwareAction.Backspace
        if (isSubmitKey) return PhraseInlineHardwareAction.Submit
        if (unicodeChar in PRINTABLE_ASCII_MIN..PRINTABLE_ASCII_MAX) {
            return PhraseInlineHardwareAction.Input(unicodeChar.toChar())
        }
        return PhraseInlineHardwareAction.Consume
    }
}
